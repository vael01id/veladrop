import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import type { DesktopConfig } from './config';
import { classifyFileCategory, detectLocalIps, isGenuineLanIp, isTailscaleIp, uniqueFilePath } from './config';
import { createThumbnailBase64, guessMime, isImageMime } from './mime';
import {
  HEADERS,
  PATHS,
  type BatchAnnouncePayload,
  type BatchCancelPayload,
  type PairRequestPayload,
  type PairRespondPayload,
  type PeerClipboardRequest,
  type PeerClipboardResponse,
  type TransferVia,
  type UploadResponse,
} from '../shared/ipc';

export interface IncomingUploadBatchMeta {
  batchId: string;
  index: number;
  total: number;
  totalBytes: number;
}

export interface IncomingUploadStart {
  transferId: string;
  fromId: string;
  filename: string;
  mime: string;
  sizeBytes: number;
  via: TransferVia;
  savedFolder: string;
  batch?: IncomingUploadBatchMeta;
}

export interface IncomingUploadProgress {
  transferId: string;
  receivedBytes: number;
  totalBytes: number;
  pct: number;
  batch?: IncomingUploadBatchMeta;
}

export interface IncomingUploadComplete {
  transferId: string;
  fromId: string;
  filename: string;
  mime: string;
  savedPath: string;
  savedDir: string;
  savedFolder: string;
  sizeBytes: number;
  via: TransferVia;
  thumbBase64?: string;
  batch?: IncomingUploadBatchMeta;
}

export interface IncomingBatchAnnounceEvent {
  payload: BatchAnnouncePayload;
  via: TransferVia;
}

export interface IncomingClipboardEvent {
  transferId: string;
  fromId: string;
  fromName: string;
  text: string;
  passive?: boolean;
  hash?: string;
  via: TransferVia;
}

export interface IncomingClipboardImageEvent {
  transferId: string;
  fromId: string;
  mime: string;
  hash: string;
  computedHash: string;
  bytes: Buffer;
  via: TransferVia;
}

const MAX_CLIPBOARD_IMAGE_BYTES = 12 * 1024 * 1024;

function safeCompare(a: string, b: string): boolean {
  if (!a || !b) return false;
  const bufA = Buffer.from(a, 'utf8');
  const bufB = Buffer.from(b, 'utf8');
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function decodeHeaderFilename(raw: string | undefined): string {
  if (!raw) return `beam-${Date.now()}.bin`;
  try {
    return decodeURIComponent(raw);
  } catch {
    return raw;
  }
}

function cleanRemoteIp(remoteAddress: string | undefined): string {
  return (remoteAddress || '').replace(/^::ffff:/, '');
}

function detectViaFromSocket(remoteAddress: string | undefined): TransferVia {
  const addr = cleanRemoteIp(remoteAddress);
  const parts = addr.split('.').map(Number);
  if (parts.length === 4 && parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127) {
    return 'direct_tailscale';
  }
  return 'direct_lan';
}

function stripDataUriPrefix(raw: string | undefined): string | undefined {
  if (!raw) return undefined;
  const trimmed = raw.trim();
  if (!trimmed) return undefined;
  const cleaned = trimmed.replace(/^data:[^;]+;base64,/i, '');
  return cleaned || undefined;
}

function parseOptionalNonNegInt(raw: string): number | undefined {
  if (!raw) return undefined;
  const n = Number.parseInt(raw, 10);
  return Number.isFinite(n) && n >= 0 ? n : undefined;
}

function readJsonBody(req: http.IncomingMessage, maxBytes = 1024 * 1024): Promise<string> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    let size = 0;
    req.on('data', (chunk: Buffer) => {
      size += chunk.length;
      if (size <= maxBytes) chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

export class LocalHttpReceiver extends EventEmitter {
  private server: http.Server | null = null;
  private activeUploads = new Map<
    string,
    { batchId?: string; transferId: string; abort: () => void }
  >();
  private skippedTransferIds = new Set<string>();
  private cancelledBatchIds = new Set<string>();
  private abortedTransferIds = new Map<string, number>(); // bounded (max 64, 2-min TTL)
  private static readonly ABORTED_MAX = 64;
  private static readonly ABORTED_TTL_MS = 120_000;

  constructor(
    private readonly config: DesktopConfig,
    private readonly resolvePeerSecret: (senderId: string) => string | null,
    private readonly shouldSortByCategory: () => boolean
  ) {
    super();
  }

  public start(): Promise<void> {
    return new Promise((resolve, reject) => {
      const server = http.createServer((req, res) => {
        this.handleRequest(req, res).catch((err) => {
          if (!res.headersSent) {
            res.writeHead(500, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: String(err) }));
          }
        });
      });

      server.on('error', (err) => {
        console.error('[receiver] HTTP error:', err.message);
        reject(err);
      });

      server.listen(this.config.httpPort, '0.0.0.0', () => {
        this.server = server;
        resolve();
      });
    });
  }

  public stop(): void {
    for (const active of this.activeUploads.values()) {
      active.abort();
    }
    this.activeUploads.clear();
    if (this.server) {
      this.server.close();
      this.server = null;
    }
  }

  private pruneAbortedTransfers(now = Date.now()): void {
    for (const [id, ts] of this.abortedTransferIds.entries()) {
      if (now - ts > LocalHttpReceiver.ABORTED_TTL_MS) {
        this.abortedTransferIds.delete(id);
      }
    }
    while (this.abortedTransferIds.size > LocalHttpReceiver.ABORTED_MAX) {
      const oldest = this.abortedTransferIds.keys().next().value;
      if (!oldest) break;
      this.abortedTransferIds.delete(oldest);
    }
  }

  public isTransferAborted(transferId: string): boolean {
    if (!transferId) return false;
    const ts = this.abortedTransferIds.get(transferId);
    if (ts === undefined) return false;
    if (Date.now() - ts > LocalHttpReceiver.ABORTED_TTL_MS) {
      this.abortedTransferIds.delete(transferId);
      return false;
    }
    return true;
  }

  public isBatchCancelled(batchId?: string): boolean {
    return Boolean(batchId && this.cancelledBatchIds.has(batchId));
  }

  public markTransferAborted(transferId: string): void {
    if (!transferId) return;
    const now = Date.now();
    // Record BEFORE destroying/closing active socket so IOException/aborted handlers stay silent!
    this.abortedTransferIds.delete(transferId);
    this.abortedTransferIds.set(transferId, now);
    this.pruneAbortedTransfers(now);
    this.skippedTransferIds.add(transferId);
    if (this.skippedTransferIds.size > 240) {
      const oldest = this.skippedTransferIds.values().next().value;
      if (oldest) this.skippedTransferIds.delete(oldest);
    }
    const active = this.activeUploads.get(transferId);
    if (active) active.abort();
  }

  public markTransferSkipped(transferId: string): void {
    this.markTransferAborted(transferId);
  }

  public markBatchCancelled(batchId: string): void {
    if (!batchId) return;
    this.cancelledBatchIds.add(batchId);
    if (this.cancelledBatchIds.size > 80) {
      const oldest = this.cancelledBatchIds.values().next().value;
      if (oldest) this.cancelledBatchIds.delete(oldest);
    }
    const matching = Array.from(this.activeUploads.values()).filter((a) => a.batchId === batchId);
    for (const active of matching) {
      this.markTransferAborted(active.transferId);
    }
  }

  private getHeader(req: http.IncomingMessage, name: string): string {
    const val = req.headers[name.toLowerCase()];
    return (Array.isArray(val) ? val[0] : val || '').trim();
  }

  private getSenderId(req: http.IncomingMessage): string {
    return this.getHeader(req, HEADERS.senderId) || this.getHeader(req, 'X-Vela-Sender-Id');
  }

  private checkPeerAuth(senderId: string, providedToken: string): boolean {
    if (!providedToken) return false;
    const peerSecret = senderId ? this.resolvePeerSecret(senderId) : null;
    if (peerSecret && safeCompare(providedToken, peerSecret)) {
      return true;
    }
    if (this.config.token && safeCompare(providedToken, this.config.token)) {
      return true;
    }
    return false;
  }

  private async handleRequest(req: http.IncomingMessage, res: http.ServerResponse): Promise<void> {
    const pathname = (req.url || '/').split('?')[0];

    if (req.method === 'GET' && pathname === PATHS.health) {
      const live = detectLocalIps();
      const lanIp = isGenuineLanIp(live.lanIp)
        ? live.lanIp
        : isGenuineLanIp(this.config.lanIp)
          ? this.config.lanIp
          : '';
      const tailscaleIp = isTailscaleIp(live.tailscaleIp)
        ? live.tailscaleIp
        : isTailscaleIp(this.config.tailscaleIp)
          ? this.config.tailscaleIp
          : '';
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: true,
          service: 'vela-desktop',
          deviceId: this.config.deviceId,
          name: this.config.name,
          lanIp,
          tailscaleIp,
        })
      );
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.pairRequest) {
      await this.handlePairRequest(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.pairRespond) {
      await this.handlePairRespond(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.pairUnpair) {
      await this.handlePairUnpair(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.batchAnnounce) {
      await this.handleBatchAnnounce(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.batchCancel) {
      await this.handleBatchCancel(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.peerUpload) {
      const fromId = this.getSenderId(req);
      const token = this.getHeader(req, HEADERS.token);
      if (!this.checkPeerAuth(fromId, token)) {
        res.writeHead(401, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
        return;
      }
      await this.handleUpload(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.peerClipboard) {
      await this.handleClipboard(req, res);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.peerClipboardImage) {
      await this.handleClipboardImage(req, res);
      return;
    }

    res.writeHead(404, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: false, error: 'Not found' }));
  }

  private async handlePairRequest(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 64 * 1024);
    let parsed: Partial<PairRequestPayload>;
    try {
      parsed = JSON.parse(raw) as Partial<PairRequestPayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }

    if (!parsed.requestId || !parsed.fromId || !parsed.code || !parsed.secret) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing pairing fields' }));
      return;
    }

    const remoteIp = cleanRemoteIp(req.socket.remoteAddress);
    const remoteIsTs = isTailscaleIp(remoteIp);
    const rawLan =
      parsed.fromLanIp && parsed.fromLanIp !== '0.0.0.0' && !isTailscaleIp(parsed.fromLanIp)
        ? parsed.fromLanIp
        : remoteIsTs
          ? ''
          : remoteIp;
    const rawTs =
      parsed.fromTailscaleIp && isTailscaleIp(parsed.fromTailscaleIp)
        ? parsed.fromTailscaleIp
        : parsed.fromLanIp && isTailscaleIp(parsed.fromLanIp)
          ? parsed.fromLanIp
          : remoteIsTs
            ? remoteIp
            : '';

    const payload: PairRequestPayload = {
      requestId: parsed.requestId,
      fromId: parsed.fromId,
      fromName: (parsed.fromName || parsed.fromId).slice(0, 48),
      fromKind:
        parsed.fromKind === 'phone' || parsed.fromKind === 'server' ? parsed.fromKind : 'pc',
      fromLanIp: rawLan,
      fromTailscaleIp: rawTs,
      fromHttpPort: parsed.fromHttpPort || 3103,
      accentColor: parsed.accentColor || '#0A59F7',
      code: parsed.code,
      secret: parsed.secret,
    };

    this.emit('pair_request', payload, { remoteIp, remoteIsTs });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  }

  private async handlePairRespond(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 64 * 1024);
    let parsed: Partial<PairRespondPayload>;
    try {
      parsed = JSON.parse(raw) as Partial<PairRespondPayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }

    if (!parsed.requestId || !parsed.fromId || typeof parsed.accepted !== 'boolean') {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing response fields' }));
      return;
    }

    const remoteIp = cleanRemoteIp(req.socket.remoteAddress);
    const remoteIsTs = isTailscaleIp(remoteIp);
    const rawLan =
      parsed.fromLanIp && parsed.fromLanIp !== '0.0.0.0' && !isTailscaleIp(parsed.fromLanIp)
        ? parsed.fromLanIp
        : remoteIsTs
          ? ''
          : remoteIp;
    const rawTs =
      parsed.fromTailscaleIp && isTailscaleIp(parsed.fromTailscaleIp)
        ? parsed.fromTailscaleIp
        : parsed.fromLanIp && isTailscaleIp(parsed.fromLanIp)
          ? parsed.fromLanIp
          : remoteIsTs
            ? remoteIp
            : '';

    const payload: PairRespondPayload = {
      requestId: parsed.requestId,
      fromId: parsed.fromId,
      fromName: (parsed.fromName || parsed.fromId).slice(0, 48),
      fromKind:
        parsed.fromKind === 'phone' || parsed.fromKind === 'server' ? parsed.fromKind : 'pc',
      fromLanIp: rawLan,
      fromTailscaleIp: rawTs,
      fromHttpPort: parsed.fromHttpPort || 3103,
      accentColor: parsed.accentColor || '#0A59F7',
      accepted: parsed.accepted,
    };

    this.emit('pair_respond', payload, { remoteIp, remoteIsTs });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  }

  private async handlePairUnpair(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 16 * 1024);
    let fromId = this.getHeader(req, HEADERS.senderId);
    try {
      const parsed = JSON.parse(raw) as { fromId?: string };
      if (parsed.fromId) fromId = parsed.fromId;
    } catch {
      // Optional body
    }
    const token = this.getHeader(req, HEADERS.token);
    if (!this.checkPeerAuth(fromId, token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
      return;
    }
    if (fromId) {
      this.emit('pair_unpair', fromId);
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  }

  private async handleBatchAnnounce(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const headerSender = this.getSenderId(req);
    const token = this.getHeader(req, HEADERS.token);
    const raw = await readJsonBody(req, 512 * 1024);
    let parsed: Partial<BatchAnnouncePayload>;
    try {
      parsed = JSON.parse(raw) as Partial<BatchAnnouncePayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }
    const fromId = headerSender || String(parsed.fromId || '').trim();
    if (!this.checkPeerAuth(fromId, token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }

    const batchId = String(parsed.batchId || '').trim() || crypto.randomUUID();
    const rawItems = Array.isArray(parsed.items) ? parsed.items : [];
    const items = rawItems.map((it, idx) => {
      const filename = String(it?.filename || `file-${idx + 1}`).trim() || `file-${idx + 1}`;
      const mime = String(it?.mime || '').trim() || guessMime(filename);
      const kind =
        it?.kind === 'image' || it?.kind === 'file' || it?.kind === 'clipboard'
          ? it.kind
          : isImageMime(mime, filename)
            ? 'image'
            : 'file';
      const thumb = stripDataUriPrefix(it?.thumbBase64);
      return {
        index: typeof it?.index === 'number' && it.index >= 0 ? it.index : idx,
        transferId: String(it?.transferId || '').trim() || crypto.randomUUID(),
        filename,
        mime,
        kind,
        sizeBytes: Math.max(0, Number(it?.sizeBytes || 0)),
        ...(thumb ? { thumbBase64: thumb } : {}),
      };
    });

    const totalFiles = Math.max(items.length, Number(parsed.totalFiles || 0));
    const totalBytes = Math.max(
      items.reduce((sum, it) => sum + it.sizeBytes, 0),
      Number(parsed.totalBytes || 0)
    );

    const payload: BatchAnnouncePayload = {
      batchId,
      fromId,
      fromName: String(parsed.fromName || fromId),
      totalFiles,
      totalBytes,
      items,
    };

    this.emit('batch_announce', {
      payload,
      via: detectViaFromSocket(req.socket.remoteAddress),
    } satisfies IncomingBatchAnnounceEvent);

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, batchId }));
  }

  private async handleBatchCancel(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const headerSender = this.getSenderId(req);
    const token = this.getHeader(req, HEADERS.token);
    const raw = await readJsonBody(req, 32 * 1024);
    let parsed: Partial<BatchCancelPayload> = {};
    try {
      if (raw.trim()) parsed = JSON.parse(raw) as Partial<BatchCancelPayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }
    const fromId = headerSender || String(parsed.fromId || '').trim();
    if (!this.checkPeerAuth(fromId, token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }

    const batchId = String(parsed.batchId || '').trim();
    const scope = parsed.scope === 'item' ? 'item' : 'all';
    const transferId = parsed.transferId ? String(parsed.transferId).trim() : undefined;

    if (transferId) {
      this.markTransferAborted(transferId);
    }
    if (scope === 'all' && batchId) {
      this.markBatchCancelled(batchId);
    }

    if (batchId || transferId) {
      this.emit('batch_cancel', {
        batchId,
        fromId,
        scope,
        ...(transferId ? { transferId } : {}),
        ...(parsed.reason ? { reason: String(parsed.reason) } : {}),
      } satisfies BatchCancelPayload);
    }

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, batchId, ...(transferId ? { transferId } : {}) }));
  }

  private async handleUpload(req: http.IncomingMessage, res: http.ServerResponse): Promise<void> {
    const transferId = this.getHeader(req, HEADERS.transferId) || crypto.randomUUID();
    const rawFilename = decodeHeaderFilename(this.getHeader(req, HEADERS.filename));
    const fromId = this.getSenderId(req) || 'peer';
    const mime = this.getHeader(req, HEADERS.mime) || guessMime(rawFilename);
    const totalBytes = Math.max(0, Number(req.headers['content-length'] || 0));
    const via = detectViaFromSocket(req.socket.remoteAddress);

    const rawBatchId = this.getHeader(req, HEADERS.batchId);
    const rawBatchTotal = parseOptionalNonNegInt(this.getHeader(req, HEADERS.batchTotal));
    const rawBatchIndex = parseOptionalNonNegInt(this.getHeader(req, HEADERS.batchIndex));
    const rawBatchTotalBytes = parseOptionalNonNegInt(this.getHeader(req, HEADERS.batchTotalBytes));
    const batch: IncomingUploadBatchMeta | undefined =
      rawBatchId && rawBatchTotal && rawBatchTotal > 1
        ? {
            batchId: rawBatchId,
            index: rawBatchIndex ?? 0,
            total: rawBatchTotal,
            totalBytes: rawBatchTotalBytes ?? totalBytes,
          }
        : undefined;

    // 409 Conflict race guard: reject uploads already aborted/skipped or belonging to a cancelled batch
    if (
      this.isTransferAborted(transferId) ||
      this.skippedTransferIds.has(transferId) ||
      (batch && this.cancelledBatchIds.has(batch.batchId))
    ) {
      req.resume();
      res.writeHead(409, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          transferId,
          filename: rawFilename,
          savedPath: '',
          sizeBytes: 0,
          via,
          error: 'Transfer skipped or batch cancelled',
        } satisfies UploadResponse)
      );
      return;
    }

    req.pause();
    const baseDropLabel = path.basename(this.config.dropDir) || 'Vela';
    let targetDir: string;
    let savedFolder: string;
    if (this.shouldSortByCategory()) {
      const category = classifyFileCategory(rawFilename, mime);
      targetDir = path.join(this.config.dropDir, category);
      savedFolder = `${baseDropLabel}/${category}`;
    } else {
      targetDir = this.config.dropDir;
      savedFolder = baseDropLabel;
    }

    const { finalName, finalPath } = uniqueFilePath(targetDir, rawFilename);
    const writeStream = fs.createWriteStream(finalPath);

    this.emit('upload_start', {
      transferId,
      fromId,
      filename: finalName,
      mime,
      sizeBytes: totalBytes,
      via,
      savedFolder,
      ...(batch ? { batch } : {}),
    } satisfies IncomingUploadStart);

    await new Promise<void>((resolve) => {
      let receivedBytes = 0;
      let lastEmit = 0;
      let finished = false;
      let abortedByCancel = false;

      const cleanupActive = () => {
        if (this.activeUploads.get(transferId)?.abort === abortFromCancel) {
          this.activeUploads.delete(transferId);
        }
      };

      const abortFromCancel = () => {
        if (finished) return;
        finished = true;
        abortedByCancel = true;
        cleanupActive();
        writeStream.destroy();
        fs.unlink(finalPath, () => {});
        if (!res.headersSent) {
          res.writeHead(409, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: false,
              transferId,
              filename: finalName,
              savedPath: '',
              savedFolder,
              sizeBytes: receivedBytes,
              via,
              error: 'Transfer cancelled',
            } satisfies UploadResponse)
          );
        }
        req.destroy();
        resolve();
      };

      this.activeUploads.set(transferId, {
        batchId: batch?.batchId,
        transferId,
        abort: abortFromCancel,
      });

      const fail = (errMsg: string, statusCode = 500) => {
        if (finished) return;
        finished = true;
        cleanupActive();
        writeStream.destroy();
        fs.unlink(finalPath, () => {});
        if (
          !abortedByCancel &&
          !this.isTransferAborted(transferId) &&
          !this.skippedTransferIds.has(transferId) &&
          !(batch && this.cancelledBatchIds.has(batch.batchId))
        ) {
          this.emit('upload_error', { transferId, error: errMsg, ...(batch ? { batch } : {}) });
        }
        if (!res.headersSent) {
          const payload: UploadResponse = {
            ok: false,
            transferId,
            filename: finalName,
            savedPath: '',
            savedFolder,
            sizeBytes: receivedBytes,
            via,
            error: errMsg,
          };
          res.writeHead(statusCode, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(payload));
        }
        resolve();
      };

      req.on('data', (chunk: Buffer) => {
        if (finished) return;
        receivedBytes += chunk.length;
        const now = Date.now();
        if (now - lastEmit >= 45) {
          lastEmit = now;
          const pct =
            totalBytes > 0 ? Math.min(99, Math.round((receivedBytes / totalBytes) * 100)) : 0;
          this.emit('upload_progress', {
            transferId,
            receivedBytes,
            totalBytes: totalBytes || receivedBytes,
            pct,
            ...(batch ? { batch } : {}),
          } satisfies IncomingUploadProgress);
        }
      });

      req.on('aborted', () => fail('Client aborted upload', 499));
      req.on('error', (err) => fail(err.message));
      writeStream.on('error', (err) => fail(err.message));

      writeStream.on('finish', () => {
        if (finished) return;
        finished = true;
        cleanupActive();

        // Race guard: if aborted/skipped/cancelled right as stream finished, unlink and return 409
        if (
          this.isTransferAborted(transferId) ||
          this.skippedTransferIds.has(transferId) ||
          (batch && this.cancelledBatchIds.has(batch.batchId))
        ) {
          fs.unlink(finalPath, () => {});
          if (!res.headersSent) {
            res.writeHead(409, { 'Content-Type': 'application/json' });
            res.end(
              JSON.stringify({
                ok: false,
                transferId,
                filename: finalName,
                savedPath: '',
                savedFolder,
                sizeBytes: 0,
                via,
                error: 'Transfer skipped or batch cancelled',
              } satisfies UploadResponse)
            );
          }
          resolve();
          return;
        }

        const thumbBase64 = isImageMime(mime, finalName)
          ? createThumbnailBase64(finalPath)
          : undefined;

        this.emit('upload_complete', {
          transferId,
          fromId,
          filename: finalName,
          mime,
          savedPath: finalPath,
          savedDir: targetDir,
          savedFolder,
          sizeBytes: receivedBytes,
          via,
          thumbBase64,
          ...(batch ? { batch } : {}),
        } satisfies IncomingUploadComplete);

        const payload: UploadResponse = {
          ok: true,
          transferId,
          filename: finalName,
          savedPath: finalPath,
          savedFolder,
          sizeBytes: receivedBytes,
          via,
        };
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify(payload));
        resolve();
      });

      req.pipe(writeStream);
      req.resume();
    });
  }

  private async handleClipboard(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const via = detectViaFromSocket(req.socket.remoteAddress);
    const token = this.getHeader(req, HEADERS.token);
    const headerSender = this.getSenderId(req);
    const contentType = this.getHeader(req, 'content-type').toLowerCase();
    const isJsonPayload = contentType.includes('application/json');

    const raw = await readJsonBody(req, 1024 * 1024);
    let transferId: string = crypto.randomUUID();
    let fromId = headerSender || '';
    let fromName = 'Peer';
    let text = isJsonPayload ? '' : raw;
    let passive: boolean | undefined;
    let hash: string | undefined;

    try {
      const parsed = JSON.parse(raw) as Partial<PeerClipboardRequest>;
      if (parsed && typeof parsed === 'object') {
        if (parsed.transferId) transferId = parsed.transferId;
        if (parsed.fromId) fromId = parsed.fromId;
        if (parsed.fromName) fromName = parsed.fromName;
        if (typeof parsed.passive === 'boolean') passive = parsed.passive;
        if (typeof parsed.hash === 'string') hash = parsed.hash;
        text = typeof parsed.text === 'string' ? parsed.text : '';
      }
    } catch {
      // Only fall back to plain text when not explicitly application/json
      if (!isJsonPayload) {
        text = raw;
      }
    }

    if (!this.checkPeerAuth(fromId, token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, transferId, error: 'Device not paired' }));
      return;
    }

    if (!text) {
      const payload: PeerClipboardResponse = {
        ok: false,
        transferId,
        error: 'Empty clipboard payload',
      };
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(payload));
      return;
    }

    this.emit('clipboard', {
      transferId,
      fromId: fromId || 'peer',
      fromName,
      text,
      passive,
      hash,
      via,
    } satisfies IncomingClipboardEvent);

    const payload: PeerClipboardResponse = { ok: true, transferId };
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(payload));
  }

  private async handleClipboardImage(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const via = detectViaFromSocket(req.socket.remoteAddress);
    const token = this.getHeader(req, HEADERS.token);
    const fromId = this.getSenderId(req);

    if (!this.checkPeerAuth(fromId, token)) {
      req.resume();
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }

    const declaredLen = Number(req.headers['content-length'] || 0);
    if (Number.isFinite(declaredLen) && declaredLen > MAX_CLIPBOARD_IMAGE_BYTES) {
      req.resume();
      res.writeHead(413, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Clipboard image exceeds 12 MB limit' }));
      return;
    }

    const mime =
      this.getHeader(req, HEADERS.mime) ||
      this.getHeader(req, 'content-type').split(';')[0].trim() ||
      'image/png';
    const transferId = this.getHeader(req, HEADERS.transferId) || crypto.randomUUID();
    const headerHash = this.getHeader(req, HEADERS.clipHash).toLowerCase();

    let rawBytes: Buffer;
    try {
      rawBytes = await new Promise<Buffer>((resolve, reject) => {
        const chunks: Buffer[] = [];
        let total = 0;
        let done = false;
        req.on('data', (chunk: Buffer) => {
          if (done) return;
          total += chunk.length;
          if (total > MAX_CLIPBOARD_IMAGE_BYTES) {
            done = true;
            req.pause();
            reject(new Error('PAYLOAD_TOO_LARGE'));
            return;
          }
          chunks.push(chunk);
        });
        req.on('end', () => {
          if (done) return;
          done = true;
          resolve(Buffer.concat(chunks, total));
        });
        req.on('error', (err) => {
          if (done) return;
          done = true;
          reject(err);
        });
        req.on('aborted', () => {
          if (done) return;
          done = true;
          reject(new Error('ABORTED'));
        });
      });
    } catch (err) {
      const msg = (err as Error)?.message || '';
      if (msg === 'PAYLOAD_TOO_LARGE') {
        if (!res.writableEnded) {
          res.writeHead(413, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: 'Clipboard image exceeds 12 MB limit' }));
        }
        req.destroy();
        return;
      }
      if (!res.writableEnded) {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: 'Failed to read image payload' }));
      }
      return;
    }

    if (rawBytes.length === 0) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Empty image payload' }));
      return;
    }

    const computedHash = crypto.createHash('sha256').update(rawBytes).digest('hex');
    const hash = /^[a-f0-9]{64}$/.test(headerHash) ? headerHash : computedHash;

    this.emit('clipboard_image', {
      transferId,
      fromId: fromId || 'peer',
      mime,
      hash,
      computedHash,
      bytes: rawBytes,
      via,
    } satisfies IncomingClipboardImageEvent);

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, hash }));
  }
}
