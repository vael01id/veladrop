import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import type { DesktopConfig } from './config';
import {
  classifyFileCategory,
  detectLocalIps,
  isGenuineLanIp,
  isTailscaleIp,
  uniqueFilePath,
} from './config';
import { createThumbnailBase64, guessMime, isImageMime } from './mime';
import type { TlsIdentity } from './tls';
import { renderWebDropHtml, type WebDropManager } from './webdrop';
import {
  HEADERS,
  PATHS,
  PORTS,
  normalizeCertFingerprint,
  sanitizeRelPath,
  type AuthCertResponse,
  type BatchAnnouncePayload,
  type BatchCancelPayload,
  type GuestRequestPayload,
  type GuestRequestResponse,
  type PairRequestPayload,
  type PairRespondPayload,
  type PairedDeviceRecord,
  type PeerClipboardRequest,
  type PeerClipboardResponse,
  type TransferVia,
  type UploadChunkResponse,
  type UploadResponse,
  type UploadStatusResponse,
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
  fromNameOverride?: string;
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
  fromNameOverride?: string;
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

interface PartialUploadMeta {
  transferId: string;
  filename: string;
  relPath?: string;
  mime: string;
  totalSize: number;
  batch?: IncomingUploadBatchMeta;
  updatedAt: number;
}

interface CompletedTransferInfo {
  totalSize: number;
  filename: string;
  savedPath: string;
  savedFolder: string;
  completedAt: number;
}

interface EphemeralGuestGrant {
  token: string;
  transferId: string;
  fromDeviceId: string;
  fromName: string;
  expiresAt: number;
}

export interface GuestReceiverCallbacks {
  getGuestStatus: () => { active: boolean; expiresInSec: number };
  onGuestRequest: (req: GuestRequestPayload) => Promise<boolean>;
}

const MAX_CLIPBOARD_IMAGE_BYTES = 12 * 1024 * 1024;
const PARTIAL_TTL_MS = 24 * 60 * 60 * 1000;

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

function safeTransferKey(transferId: string): string {
  return transferId.replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 96) || 'transfer';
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

function moveFileAtomically(src: string, dest: string): void {
  try {
    fs.renameSync(src, dest);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException)?.code;
    if (code === 'EXDEV') {
      fs.copyFileSync(src, dest);
      fs.unlinkSync(src);
      return;
    }
    throw err;
  }
}

export class LocalHttpReceiver extends EventEmitter {
  private server: http.Server | null = null;
  private httpsServer: https.Server | null = null;
  private activeUploads = new Map<
    string,
    { batchId?: string; transferId: string; abort: () => void }
  >();
  private activeChunkLocks = new Set<string>();
  private startedChunkTransfers = new Set<string>();
  private partialMetaMap = new Map<string, PartialUploadMeta>();
  private completedTransfers = new Map<string, CompletedTransferInfo>();
  private ephemeralGuestGrants = new Map<string, EphemeralGuestGrant>(); // keyed by transferId, never persisted
  private skippedTransferIds = new Set<string>();
  private cancelledBatchIds = new Set<string>();
  private abortedTransferIds = new Map<string, number>(); // bounded (max 64, 2-min TTL)
  private static readonly ABORTED_MAX = 64;
  private static readonly ABORTED_TTL_MS = 120_000;
  private static readonly COMPLETED_MAX = 128;

  constructor(
    private readonly config: DesktopConfig,
    private readonly tlsIdentity: TlsIdentity,
    private readonly resolvePeerById: (senderId: string) => PairedDeviceRecord | null,
    private readonly resolvePeerByToken: (token: string) => PairedDeviceRecord | null,
    private readonly shouldSortByCategory: () => boolean,
    private readonly webDrop?: WebDropManager,
    private readonly guestCallbacks?: GuestReceiverCallbacks
  ) {
    super();
  }

  public getPartialDir(): string {
    return path.join(this.config.dropDir, '.vela-partial');
  }

  private getPartPath(transferId: string): string {
    return path.join(this.getPartialDir(), `${safeTransferKey(transferId)}.part`);
  }

  private getMetaPath(transferId: string): string {
    return path.join(this.getPartialDir(), `${safeTransferKey(transferId)}.meta.json`);
  }

  public cleanupStalePartials(maxAgeMs = PARTIAL_TTL_MS): void {
    const dir = this.getPartialDir();
    try {
      if (!fs.existsSync(dir)) return;
      const now = Date.now();
      for (const name of fs.readdirSync(dir)) {
        if (!name.endsWith('.part') && !name.endsWith('.meta.json')) continue;
        const full = path.join(dir, name);
        try {
          const st = fs.statSync(full);
          if (now - st.mtimeMs > maxAgeMs) {
            fs.unlinkSync(full);
          }
        } catch {
          // Ignore per-file cleanup errors
        }
      }
    } catch {
      // Ignore directory read errors
    }
  }

  private cleanupPartialFiles(transferId: string): void {
    this.partialMetaMap.delete(transferId);
    this.startedChunkTransfers.delete(transferId);
    fs.unlink(this.getPartPath(transferId), () => {});
    fs.unlink(this.getMetaPath(transferId), () => {});
  }

  private loadPartialMeta(transferId: string): PartialUploadMeta | null {
    const mem = this.partialMetaMap.get(transferId);
    if (mem) return mem;
    const metaPath = this.getMetaPath(transferId);
    try {
      if (!fs.existsSync(metaPath)) return null;
      const parsed = JSON.parse(fs.readFileSync(metaPath, 'utf8')) as PartialUploadMeta;
      if (parsed && parsed.transferId === transferId) {
        this.partialMetaMap.set(transferId, parsed);
        return parsed;
      }
    } catch {
      // Ignore corrupt sidecar
    }
    return null;
  }

  private savePartialMeta(meta: PartialUploadMeta): void {
    this.partialMetaMap.set(meta.transferId, meta);
    try {
      fs.mkdirSync(this.getPartialDir(), { recursive: true });
      fs.writeFileSync(this.getMetaPath(meta.transferId), JSON.stringify(meta), 'utf8');
    } catch {
      // Non-fatal sidecar write
    }
  }

  private recordCompletedTransfer(transferId: string, info: CompletedTransferInfo): void {
    this.completedTransfers.delete(transferId);
    this.completedTransfers.set(transferId, info);
    while (this.completedTransfers.size > LocalHttpReceiver.COMPLETED_MAX) {
      const oldest = this.completedTransfers.keys().next().value;
      if (!oldest) break;
      this.completedTransfers.delete(oldest);
    }
  }

  public async start(): Promise<void> {
    this.cleanupStalePartials();

    const startHttp = new Promise<void>((resolve, reject) => {
      const server = http.createServer((req, res) => {
        this.handleRequest(req, res, false).catch((err) => {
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

    const startHttps = new Promise<void>((resolve, reject) => {
      const server = https.createServer(
        {
          key: this.tlsIdentity.keyPem,
          cert: this.tlsIdentity.certPem,
          minVersion: 'TLSv1.2',
        },
        (req, res) => {
          this.handleRequest(req, res, true).catch((err) => {
            if (!res.headersSent) {
              res.writeHead(500, { 'Content-Type': 'application/json' });
              res.end(JSON.stringify({ ok: false, error: String(err) }));
            }
          });
        }
      );

      server.on('error', (err) => {
        console.error('[receiver] HTTPS error:', err.message);
        reject(err);
      });

      server.listen(this.config.httpsPort, '0.0.0.0', () => {
        this.httpsServer = server;
        resolve();
      });
    });

    await Promise.all([startHttp, startHttps]);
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
    if (this.httpsServer) {
      this.httpsServer.close();
      this.httpsServer = null;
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
    this.ephemeralGuestGrants.delete(transferId);
    this.cleanupPartialFiles(transferId);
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
    for (const [tid, meta] of Array.from(this.partialMetaMap.entries())) {
      if (meta.batch?.batchId === batchId) {
        this.cleanupPartialFiles(tid);
      }
    }
  }

  private getHeader(req: http.IncomingMessage, name: string): string {
    const val = req.headers[name.toLowerCase()];
    return (Array.isArray(val) ? val[0] : val || '').trim();
  }

  private getSenderId(req: http.IncomingMessage): string {
    return this.getHeader(req, HEADERS.senderId) || this.getHeader(req, 'X-Vela-Sender-Id');
  }

  private getAuthToken(req: http.IncomingMessage): string {
    const auth = this.getHeader(req, 'authorization');
    if (auth.toLowerCase().startsWith('bearer ')) {
      const bearer = auth.slice(7).trim();
      if (bearer) return bearer;
    }
    return this.getHeader(req, HEADERS.token);
  }

  private pruneExpiredGuestGrants(): void {
    const now = Date.now();
    for (const [tid, g] of Array.from(this.ephemeralGuestGrants.entries())) {
      if (now > g.expiresAt) {
        this.ephemeralGuestGrants.delete(tid);
      }
    }
  }

  private authenticateGuestToken(
    req: http.IncomingMessage,
    transferId: string,
    consumeImmediately: boolean
  ): EphemeralGuestGrant | null {
    if (!transferId) return null;
    this.pruneExpiredGuestGrants();
    const providedToken = this.getAuthToken(req);
    if (!providedToken) return null;
    const grant = this.ephemeralGuestGrants.get(transferId);
    if (!grant) return null;
    if (!safeCompare(providedToken, grant.token)) return null;
    if (consumeImmediately) {
      this.ephemeralGuestGrants.delete(transferId);
    }
    return grant;
  }

  private authenticatePeer(
    req: http.IncomingMessage,
    bodyFromId?: string
  ): { ok: boolean; senderId: string; peer: PairedDeviceRecord | null } {
    const providedToken = this.getAuthToken(req);
    const senderId = this.getSenderId(req) || (bodyFromId || '').trim();
    if (!providedToken) {
      return { ok: false, senderId, peer: null };
    }
    if (senderId) {
      const peer = this.resolvePeerById(senderId);
      if (peer && safeCompare(providedToken, peer.sharedSecret)) {
        return { ok: true, senderId: peer.deviceId, peer };
      }
    }
    const byToken = this.resolvePeerByToken(providedToken);
    if (byToken) {
      return { ok: true, senderId: byToken.deviceId, peer: byToken };
    }
    if (this.config.token && safeCompare(providedToken, this.config.token)) {
      return { ok: true, senderId: senderId || 'peer', peer: null };
    }
    return { ok: false, senderId, peer: null };
  }

  private rejectIfTlsRequired(
    isTls: boolean,
    peer: PairedDeviceRecord | null,
    res: http.ServerResponse,
    req: http.IncomingMessage,
    alwaysRequireTls = false
  ): boolean {
    if (isTls) return false;
    const peerSupportsTls = Boolean(peer?.certFingerprint || peer?.httpsPort);
    if (!alwaysRequireTls && !peerSupportsTls) return false;
    req.resume();
    res.writeHead(426, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify({
        ok: false,
        error: 'tls_required',
        httpsPort: this.config.httpsPort,
      })
    );
    return true;
  }

  private resolveDestination(
    rawFilename: string,
    rawRelPathHeader: string,
    mime: string
  ): { ok: true; targetDir: string; leafName: string; savedFolder: string } | { ok: false; error: string } {
    const baseDropLabel = path.basename(this.config.dropDir) || 'Vela';

    if (rawRelPathHeader) {
      const cleanRel = sanitizeRelPath(rawRelPathHeader);
      if (!cleanRel) {
        return { ok: false, error: 'invalid_rel_path' };
      }
      const parts = cleanRel.split('/');
      const leafName = parts[parts.length - 1];
      const dirParts = parts.slice(0, -1);
      if (dirParts.length > 0) {
        const dropRoot = path.resolve(this.config.dropDir);
        const targetDir = path.resolve(dropRoot, ...dirParts);
        if (targetDir !== dropRoot && !targetDir.startsWith(dropRoot + path.sep)) {
          return { ok: false, error: 'invalid_rel_path' };
        }
        return {
          ok: true,
          targetDir,
          leafName,
          savedFolder: `${baseDropLabel}/${dirParts.join('/')}`,
        };
      }
      // Single-segment relPath without subdirectory behaves like regular file
      if (this.shouldSortByCategory()) {
        const category = classifyFileCategory(leafName, mime);
        return {
          ok: true,
          targetDir: path.join(this.config.dropDir, category),
          leafName,
          savedFolder: `${baseDropLabel}/${category}`,
        };
      }
      return {
        ok: true,
        targetDir: this.config.dropDir,
        leafName,
        savedFolder: baseDropLabel,
      };
    }

    if (this.shouldSortByCategory()) {
      const category = classifyFileCategory(rawFilename, mime);
      return {
        ok: true,
        targetDir: path.join(this.config.dropDir, category),
        leafName: rawFilename,
        savedFolder: `${baseDropLabel}/${category}`,
      };
    }

    return {
      ok: true,
      targetDir: this.config.dropDir,
      leafName: rawFilename,
      savedFolder: baseDropLabel,
    };
  }

  private async handleRequest(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    isTls: boolean
  ): Promise<void> {
    const parsedUrl = new URL(req.url || '/', 'http://localhost');
    const pathname = parsedUrl.pathname;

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
      const guest = this.guestCallbacks?.getGuestStatus() ?? { active: false, expiresInSec: 0 };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: true,
          service: 'vela-desktop',
          deviceId: this.config.deviceId,
          name: this.config.name,
          lanIp,
          tailscaleIp,
          httpsPort: this.config.httpsPort,
          certFingerprint: this.tlsIdentity.certFingerprint,
          guestMode: guest.active,
          ...(guest.active ? { guestExpiresInSec: Math.max(0, Math.round(guest.expiresInSec)) } : {}),
        })
      );
      return;
    }

    // Zero-Install Offline Web Drop routes
    if (req.method === 'GET' && pathname === PATHS.webDrop) {
      const html = renderWebDropHtml({
        deviceName: this.config.name,
        active: Boolean(this.webDrop?.isActive()),
      });
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
      });
      res.end(html);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.webDropAuth) {
      await this.handleWebDropAuth(req, res);
      return;
    }

    if (req.method === 'GET' && pathname === PATHS.webDropFiles) {
      this.handleWebDropFiles(req, res, parsedUrl);
      return;
    }

    if (
      req.method === 'GET' &&
      pathname.startsWith(`${PATHS.webDropDownload}/`)
    ) {
      this.handleWebDropDownload(req, res, parsedUrl, pathname.slice(PATHS.webDropDownload.length + 1));
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.webDropUpload) {
      await this.handleWebDropUpload(req, res);
      return;
    }

    // Everyone for 10 Minutes — Guest Share approval endpoint
    if (req.method === 'POST' && pathname === PATHS.guestRequest) {
      await this.handleGuestRequest(req, res);
      return;
    }

    if (req.method === 'GET' && pathname === PATHS.authCert) {
      const auth = this.authenticatePeer(req);
      if (!auth.ok) {
        res.writeHead(401, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
        return;
      }
      const payload: AuthCertResponse = {
        ok: true,
        deviceId: this.config.deviceId,
        httpsPort: this.config.httpsPort,
        certFingerprint: this.tlsIdentity.certFingerprint,
      };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(payload));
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

    if (
      req.method === 'POST' &&
      (pathname === PATHS.batchCancel || pathname === PATHS.peerCancel)
    ) {
      await this.handleBatchCancel(req, res);
      return;
    }

    if (
      (req.method === 'GET' || req.method === 'HEAD') &&
      pathname === PATHS.peerUploadStatus
    ) {
      await this.handleUploadStatus(req, res, parsedUrl, isTls);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.peerUploadChunk) {
      await this.handleUploadChunk(req, res, isTls);
      return;
    }

    if (req.method === 'POST' && pathname === PATHS.peerUpload) {
      const transferId = this.getHeader(req, HEADERS.transferId);
      const auth = this.authenticatePeer(req);
      if (auth.ok) {
        if (this.rejectIfTlsRequired(isTls, auth.peer, res, req, false)) return;
        await this.handleUpload(req, res, auth.senderId);
        return;
      }
      const guestGrant = this.authenticateGuestToken(req, transferId, isTls);
      if (guestGrant) {
        if (!isTls) {
          req.resume();
          res.writeHead(426, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({ ok: false, error: 'tls_required', httpsPort: this.config.httpsPort })
          );
          return;
        }
        await this.handleUpload(req, res, guestGrant.fromDeviceId, guestGrant.fromName);
        return;
      }
      req.resume();
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }

    if (
      req.method === 'POST' &&
      (pathname === PATHS.peerClipboard || pathname === PATHS.clipboardSync)
    ) {
      await this.handleClipboard(req, res, isTls);
      return;
    }

    if (
      req.method === 'POST' &&
      (pathname === PATHS.peerClipboardImage || pathname === PATHS.clipboardImage)
    ) {
      await this.handleClipboardImage(req, res, isTls);
      return;
    }

    res.writeHead(404, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: false, error: 'Not found' }));
  }

  private async handleWebDropAuth(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    if (!this.webDrop || !this.webDrop.isActive()) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'web_drop_inactive' }));
      return;
    }
    const raw = await readJsonBody(req, 16 * 1024);
    let pin = '';
    try {
      const parsed = JSON.parse(raw) as { pin?: string };
      pin = String(parsed.pin || '');
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }
    const check = this.webDrop.verifyPin(pin, cleanRemoteIp(req.socket.remoteAddress));
    if (!check.ok) {
      const code = check.error === 'web_drop_inactive' ? 403 : check.rateLimited ? 429 : 401;
      res.writeHead(code, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: check.error }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify({
        ok: true,
        sessionToken: check.sessionToken,
        deviceName: this.config.name,
        sharedFiles: this.webDrop.listSharedFiles(),
      })
    );
  }

  private getWebDropToken(req: http.IncomingMessage, parsedUrl?: URL): string {
    return (
      this.getHeader(req, HEADERS.dropToken) ||
      (parsedUrl?.searchParams.get('token') || '').trim()
    );
  }

  private handleWebDropFiles(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    parsedUrl: URL
  ): void {
    if (!this.webDrop || !this.webDrop.isActive()) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'web_drop_inactive' }));
      return;
    }
    const tok = this.getWebDropToken(req, parsedUrl);
    if (!this.webDrop.verifyToken(tok)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify({ ok: true, files: this.webDrop.listSharedFiles() }));
  }

  private handleWebDropDownload(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    parsedUrl: URL,
    rawId: string
  ): void {
    if (!this.webDrop || !this.webDrop.isActive()) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'web_drop_inactive' }));
      return;
    }
    const tok = this.getWebDropToken(req, parsedUrl);
    if (!this.webDrop.verifyToken(tok)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
      return;
    }
    const fileId = decodeURIComponent(rawId || '').trim();
    const rec = this.webDrop.getSharedFile(fileId);
    if (!rec) {
      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'File not found' }));
      return;
    }
    try {
      const stat = fs.statSync(rec.filePath);
      const safeHeaderName = rec.name.replace(/["\\\r\n]/g, '_');
      res.writeHead(200, {
        'Content-Type': rec.mime || 'application/octet-stream',
        'Content-Length': String(stat.size),
        'Content-Disposition': `attachment; filename="${safeHeaderName}"; filename*=UTF-8''${encodeURIComponent(rec.name)}`,
        'Cache-Control': 'no-store',
      });
      const stream = fs.createReadStream(rec.filePath);
      stream.on('error', () => {
        if (!res.writableEnded) res.end();
      });
      stream.pipe(res);
    } catch {
      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'File unavailable' }));
    }
  }

  private async handleWebDropUpload(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    if (!this.webDrop || !this.webDrop.isActive()) {
      req.resume();
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'web_drop_inactive' }));
      return;
    }
    const tok = this.getWebDropToken(req);
    if (!this.webDrop.verifyToken(tok)) {
      req.resume();
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
      return;
    }
    await this.handleUpload(req, res, 'web-drop', 'Web Drop');
  }

  private async handleGuestRequest(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const guestStatus = this.guestCallbacks?.getGuestStatus() ?? { active: false, expiresInSec: 0 };
    if (!this.guestCallbacks || !guestStatus.active) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          accepted: false,
          error: 'guest_mode_off',
        } satisfies GuestRequestResponse)
      );
      return;
    }

    const raw = await readJsonBody(req, 32 * 1024);
    let parsed: Partial<GuestRequestPayload>;
    try {
      parsed = JSON.parse(raw) as Partial<GuestRequestPayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }

    const transferId = String(parsed.transferId || '').trim();
    const fromDeviceId = String(parsed.fromDeviceId || '').trim();
    const fromName = String(parsed.fromName || fromDeviceId || 'Guest').trim().slice(0, 48);
    const fileName = String(parsed.fileName || '').trim().slice(0, 180);
    const fileSize = Math.max(0, Number(parsed.fileSize || 0));
    const mimeType = String(parsed.mimeType || guessMime(fileName || 'file.bin'));

    if (!transferId || !fromDeviceId || !fileName) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing guest request fields' }));
      return;
    }

    const accepted = await this.guestCallbacks.onGuestRequest({
      transferId,
      fromDeviceId,
      fromName,
      fromPlatform: String(parsed.fromPlatform || 'device'),
      fileName,
      fileSize,
      mimeType,
    });

    if (!accepted) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          accepted: false,
          error: 'declined',
        } satisfies GuestRequestResponse)
      );
      return;
    }

    this.pruneExpiredGuestGrants();
    const guestToken = crypto.randomBytes(32).toString('hex');
    this.ephemeralGuestGrants.set(transferId, {
      token: guestToken,
      transferId,
      fromDeviceId,
      fromName,
      expiresAt: Date.now() + 5 * 60 * 1000,
    });

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify({
        ok: true,
        accepted: true,
        guestToken,
        httpsPort: this.config.httpsPort,
        certFingerprint: this.tlsIdentity.certFingerprint,
      } satisfies GuestRequestResponse)
    );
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

    const fromHttpPort = parsed.fromHttpPort || 3103;
    const rawHttpsPort =
      typeof parsed.httpsPort === 'number' && parsed.httpsPort > 0
        ? parsed.httpsPort
        : typeof parsed.fromHttpsPort === 'number' && parsed.fromHttpsPort > 0
          ? parsed.fromHttpsPort
          : undefined;
    const certFingerprint = normalizeCertFingerprint(parsed.certFingerprint);

    const payload: PairRequestPayload = {
      requestId: parsed.requestId,
      fromId: parsed.fromId,
      fromName: (parsed.fromName || parsed.fromId).slice(0, 48),
      fromKind:
        parsed.fromKind === 'phone' || parsed.fromKind === 'server' ? parsed.fromKind : 'pc',
      fromLanIp: rawLan,
      fromTailscaleIp: rawTs,
      fromHttpPort,
      ...(rawHttpsPort ? { fromHttpsPort: rawHttpsPort, httpsPort: rawHttpsPort } : {}),
      ...(certFingerprint ? { certFingerprint } : {}),
      accentColor: parsed.accentColor || '#0A59F7',
      code: parsed.code,
      secret: parsed.secret,
    };

    this.emit('pair_request', payload, { remoteIp, remoteIsTs });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify({
        ok: true,
        httpsPort: this.config.httpsPort,
        certFingerprint: this.tlsIdentity.certFingerprint,
      })
    );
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

    const fromHttpPort = parsed.fromHttpPort || 3103;
    const rawHttpsPort =
      typeof parsed.httpsPort === 'number' && parsed.httpsPort > 0
        ? parsed.httpsPort
        : typeof parsed.fromHttpsPort === 'number' && parsed.fromHttpsPort > 0
          ? parsed.fromHttpsPort
          : undefined;
    const certFingerprint = normalizeCertFingerprint(parsed.certFingerprint);

    const payload: PairRespondPayload = {
      requestId: parsed.requestId,
      fromId: parsed.fromId,
      fromName: (parsed.fromName || parsed.fromId).slice(0, 48),
      fromKind:
        parsed.fromKind === 'phone' || parsed.fromKind === 'server' ? parsed.fromKind : 'pc',
      fromLanIp: rawLan,
      fromTailscaleIp: rawTs,
      fromHttpPort,
      ...(rawHttpsPort ? { fromHttpsPort: rawHttpsPort, httpsPort: rawHttpsPort } : {}),
      ...(certFingerprint ? { certFingerprint } : {}),
      accentColor: parsed.accentColor || '#0A59F7',
      accepted: parsed.accepted,
    };

    this.emit('pair_respond', payload, { remoteIp, remoteIsTs });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify({
        ok: true,
        httpsPort: this.config.httpsPort,
        certFingerprint: this.tlsIdentity.certFingerprint,
      })
    );
  }

  private async handlePairUnpair(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 16 * 1024);
    let bodyFromId = '';
    try {
      const parsed = JSON.parse(raw) as { fromId?: string };
      if (parsed.fromId) bodyFromId = parsed.fromId;
    } catch {
      // Optional body
    }
    const auth = this.authenticatePeer(req, bodyFromId);
    if (!auth.ok) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Unauthorized' }));
      return;
    }
    if (auth.senderId) {
      this.emit('pair_unpair', auth.senderId);
    }
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  }

  private async handleBatchAnnounce(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 512 * 1024);
    let parsed: Partial<BatchAnnouncePayload>;
    try {
      parsed = JSON.parse(raw) as Partial<BatchAnnouncePayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }

    const auth = this.authenticatePeer(req, parsed.fromId);
    if (!auth.ok) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }

    const batchId = String(parsed.batchId || '').trim();
    const rawItems = Array.isArray(parsed.items) ? parsed.items : [];
    if (!batchId || rawItems.length === 0) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing batch announce fields' }));
      return;
    }

    const items = rawItems.slice(0, 500).map((it, idx) => {
      const filename = String(it?.filename || `file-${idx + 1}`);
      const mime = String(it?.mime || guessMime(filename));
      const kind: 'image' | 'file' | 'clipboard' =
        it?.kind === 'image' || isImageMime(mime, filename)
          ? 'image'
          : it?.kind === 'clipboard'
            ? 'clipboard'
            : 'file';
      const thumbBase64 = stripDataUriPrefix(
        typeof it?.thumbBase64 === 'string' ? it.thumbBase64 : undefined
      );
      const cleanRel = typeof it?.relPath === 'string' ? sanitizeRelPath(it.relPath) : '';
      return {
        index: typeof it?.index === 'number' && it.index >= 0 ? it.index : idx,
        transferId: String(it?.transferId || `${batchId}-${idx}`),
        filename,
        ...(cleanRel ? { relPath: cleanRel } : {}),
        mime,
        kind,
        sizeBytes: Math.max(0, Number(it?.sizeBytes || 0)),
        ...(thumbBase64 ? { thumbBase64 } : {}),
      };
    });

    const totalBytes = Math.max(
      0,
      Number(parsed.totalBytes || items.reduce((sum, i) => sum + i.sizeBytes, 0))
    );

    this.emit('batch_announce', {
      payload: {
        batchId,
        fromId: auth.senderId || 'peer',
        fromName: String(parsed.fromName || auth.senderId || 'Peer').slice(0, 48),
        totalFiles: Math.max(items.length, Number(parsed.totalFiles || items.length)),
        totalBytes,
        items,
      },
      via: detectViaFromSocket(req.socket.remoteAddress),
    } satisfies IncomingBatchAnnounceEvent);

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, batchId }));
  }

  private async handleBatchCancel(
    req: http.IncomingMessage,
    res: http.ServerResponse
  ): Promise<void> {
    const raw = await readJsonBody(req, 32 * 1024);
    let parsed: Partial<BatchCancelPayload> = {};
    try {
      if (raw.trim()) parsed = JSON.parse(raw) as Partial<BatchCancelPayload>;
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid JSON' }));
      return;
    }
    const auth = this.authenticatePeer(req, parsed.fromId);
    if (!auth.ok) {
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
        fromId: auth.senderId,
        scope,
        ...(transferId ? { transferId } : {}),
        ...(parsed.reason ? { reason: String(parsed.reason) } : {}),
      } satisfies BatchCancelPayload);
    }

    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, batchId, ...(transferId ? { transferId } : {}) }));
  }

  private async handleUploadStatus(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    parsedUrl: URL,
    isTls: boolean
  ): Promise<void> {
    const transferId = (
      parsedUrl.searchParams.get('transferId') || this.getHeader(req, HEADERS.transferId)
    ).trim();
    const auth = this.authenticatePeer(req);
    const guestGrant = !auth.ok ? this.authenticateGuestToken(req, transferId, false) : null;
    if (!auth.ok && !guestGrant) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }
    if (this.rejectIfTlsRequired(isTls, auth.peer, res, req, true)) return;

    if (!transferId) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing transferId' }));
      return;
    }

    const done = this.completedTransfers.get(transferId);
    if (done) {
      const payload: UploadStatusResponse = {
        ok: true,
        transferId,
        receivedBytes: done.totalSize,
        totalSize: done.totalSize,
        completed: true,
      };
      res.writeHead(200, {
        'Content-Type': 'application/json',
        [HEADERS.receivedBytes]: String(done.totalSize),
      });
      res.end(req.method === 'HEAD' ? undefined : JSON.stringify(payload));
      return;
    }

    let receivedBytes = 0;
    const partPath = this.getPartPath(transferId);
    try {
      if (fs.existsSync(partPath)) {
        receivedBytes = fs.statSync(partPath).size;
      }
    } catch {
      receivedBytes = 0;
    }
    const meta = this.loadPartialMeta(transferId);
    const payload: UploadStatusResponse = {
      ok: true,
      transferId,
      receivedBytes,
      totalSize: meta?.totalSize ?? 0,
      completed: false,
    };
    res.writeHead(200, {
      'Content-Type': 'application/json',
      [HEADERS.receivedBytes]: String(receivedBytes),
    });
    res.end(req.method === 'HEAD' ? undefined : JSON.stringify(payload));
  }

  private async handleUploadChunk(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    isTls: boolean
  ): Promise<void> {
    const transferId = this.getHeader(req, HEADERS.transferId);
    const auth = this.authenticatePeer(req);
    const guestGrant = !auth.ok ? this.authenticateGuestToken(req, transferId, false) : null;
    if (!auth.ok && !guestGrant) {
      req.resume();
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }
    if (this.rejectIfTlsRequired(isTls, auth.peer, res, req, true)) return;
    const effectiveSenderId = auth.ok ? auth.senderId : guestGrant!.fromDeviceId;
    const fromNameOverride = guestGrant ? guestGrant.fromName : undefined;
    const rawFilename = decodeHeaderFilename(
      this.getHeader(req, HEADERS.fileName) || this.getHeader(req, HEADERS.filename)
    );
    const rawRelPath = this.getHeader(req, HEADERS.relPath);
    const mime =
      this.getHeader(req, HEADERS.mimeType) ||
      this.getHeader(req, HEADERS.mime) ||
      guessMime(rawFilename);
    const totalSize = parseOptionalNonNegInt(this.getHeader(req, HEADERS.totalSize));
    const offset = parseOptionalNonNegInt(this.getHeader(req, HEADERS.chunkOffset));
    const declaredChunkLength = parseOptionalNonNegInt(this.getHeader(req, HEADERS.chunkLength));
    const expectedSha256 = this.getHeader(req, HEADERS.chunkSha256).toLowerCase();
    const via = detectViaFromSocket(req.socket.remoteAddress);

    if (
      !transferId ||
      totalSize === undefined ||
      totalSize <= 0 ||
      offset === undefined ||
      !/^[0-9a-f]{64}$/.test(expectedSha256)
    ) {
      req.resume();
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Missing or invalid chunk headers' }));
      return;
    }

    const dest = this.resolveDestination(rawFilename, rawRelPath, mime);
    if (!dest.ok) {
      req.resume();
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: dest.error }));
      return;
    }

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
            totalBytes: rawBatchTotalBytes ?? totalSize,
          }
        : undefined;

    if (
      this.isTransferAborted(transferId) ||
      this.skippedTransferIds.has(transferId) ||
      (batch && this.cancelledBatchIds.has(batch.batchId))
    ) {
      req.resume();
      this.cleanupPartialFiles(transferId);
      res.writeHead(409, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          transferId,
          receivedBytes: 0,
          error: 'Transfer skipped or batch cancelled',
        } satisfies UploadChunkResponse)
      );
      return;
    }

    if (this.activeChunkLocks.has(transferId)) {
      req.resume();
      res.writeHead(409, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          transferId,
          receivedBytes: offset,
          error: 'concurrent_chunk_in_flight',
        } satisfies UploadChunkResponse)
      );
      return;
    }

    // Already completed (e.g. final 200 lost over network)
    const alreadyDone = this.completedTransfers.get(transferId);
    if (alreadyDone) {
      req.resume();
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: true,
          transferId,
          receivedBytes: alreadyDone.totalSize,
          totalSize: alreadyDone.totalSize,
          completed: true,
          filename: alreadyDone.filename,
          savedPath: alreadyDone.savedPath,
          savedFolder: alreadyDone.savedFolder,
          via,
        } satisfies UploadChunkResponse)
      );
      return;
    }

    fs.mkdirSync(this.getPartialDir(), { recursive: true });
    const partPath = this.getPartPath(transferId);
    let currentPartSize = 0;
    try {
      if (fs.existsSync(partPath)) {
        currentPartSize = fs.statSync(partPath).size;
      }
    } catch {
      currentPartSize = 0;
    }

    if (offset !== currentPartSize) {
      req.resume();
      res.writeHead(409, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          transferId,
          error: 'offset_mismatch',
          receivedBytes: currentPartSize,
        } satisfies UploadChunkResponse)
      );
      return;
    }

    req.pause();
    this.activeChunkLocks.add(transferId);

    if (!this.startedChunkTransfers.has(transferId)) {
      this.startedChunkTransfers.add(transferId);
      this.emit('upload_start', {
        transferId,
        fromId: effectiveSenderId || 'peer',
        ...(fromNameOverride ? { fromNameOverride } : {}),
        filename: dest.leafName,
        mime,
        sizeBytes: totalSize,
        via,
        savedFolder: dest.savedFolder,
        ...(batch ? { batch } : {}),
      } satisfies IncomingUploadStart);
    }

    this.savePartialMeta({
      transferId,
      filename: dest.leafName,
      ...(rawRelPath ? { relPath: sanitizeRelPath(rawRelPath) } : {}),
      mime,
      totalSize,
      ...(batch ? { batch } : {}),
      updatedAt: Date.now(),
    });

    const hasher = crypto.createHash('sha256');
    const writeStream = fs.createWriteStream(partPath, { flags: 'a' });

    await new Promise<void>((resolve) => {
      let chunkWritten = 0;
      let lastEmit = 0;
      let finished = false;
      let abortedByCancel = false;

      const cleanupActive = () => {
        this.activeChunkLocks.delete(transferId);
        if (this.activeUploads.get(transferId)?.abort === abortFromCancel) {
          this.activeUploads.delete(transferId);
        }
      };

      const rollbackToOffset = () => {
        try {
          if (fs.existsSync(partPath)) {
            fs.truncateSync(partPath, offset);
          }
        } catch {
          // Best-effort truncate
        }
      };

      const abortFromCancel = () => {
        if (finished) return;
        finished = true;
        abortedByCancel = true;
        cleanupActive();
        writeStream.destroy();
        this.cleanupPartialFiles(transferId);
        if (!res.headersSent) {
          res.writeHead(409, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: false,
              transferId,
              receivedBytes: 0,
              error: 'Transfer cancelled',
            } satisfies UploadChunkResponse)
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

      const failChunk = (statusCode: number, error: string, emitError = false) => {
        if (finished) return;
        finished = true;
        cleanupActive();
        writeStream.destroy();
        rollbackToOffset();
        if (emitError && !abortedByCancel && !this.isTransferAborted(transferId)) {
          this.emit('upload_error', { transferId, error, ...(batch ? { batch } : {}) });
        }
        if (!res.headersSent) {
          res.writeHead(statusCode, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: false,
              transferId,
              error,
              receivedBytes: offset,
            } satisfies UploadChunkResponse)
          );
        }
        resolve();
      };

      req.on('data', (chunk: Buffer) => {
        if (finished) return;
        hasher.update(chunk);
        chunkWritten += chunk.length;
        const now = Date.now();
        if (now - lastEmit >= 45) {
          lastEmit = now;
          const totalReceived = offset + chunkWritten;
          const pct = Math.min(99, Math.round((totalReceived / totalSize) * 100));
          this.emit('upload_progress', {
            transferId,
            receivedBytes: totalReceived,
            totalBytes: totalSize,
            pct,
            ...(batch ? { batch } : {}),
          } satisfies IncomingUploadProgress);
        }
      });

      req.on('aborted', () => failChunk(499, 'client_aborted', false));
      req.on('error', (err) => failChunk(500, err.message, false));
      writeStream.on('error', (err) => failChunk(500, err.message, true));

      writeStream.on('finish', () => {
        if (finished) return;
        finished = true;
        cleanupActive();

        if (
          this.isTransferAborted(transferId) ||
          this.skippedTransferIds.has(transferId) ||
          (batch && this.cancelledBatchIds.has(batch.batchId))
        ) {
          this.cleanupPartialFiles(transferId);
          if (!res.headersSent) {
            res.writeHead(409, { 'Content-Type': 'application/json' });
            res.end(
              JSON.stringify({
                ok: false,
                transferId,
                receivedBytes: 0,
                error: 'Transfer skipped or batch cancelled',
              } satisfies UploadChunkResponse)
            );
          }
          resolve();
          return;
        }

        const computedSha256 = hasher.digest('hex').toLowerCase();
        const lengthMismatch =
          declaredChunkLength !== undefined && chunkWritten !== declaredChunkLength;

        if (lengthMismatch || computedSha256 !== expectedSha256) {
          rollbackToOffset();
          if (!res.headersSent) {
            res.writeHead(422, { 'Content-Type': 'application/json' });
            res.end(
              JSON.stringify({
                ok: false,
                transferId,
                error: 'chunk_hash_mismatch',
                receivedBytes: offset,
              } satisfies UploadChunkResponse)
            );
          }
          resolve();
          return;
        }

        const newSize = offset + chunkWritten;
        if (newSize > totalSize) {
          rollbackToOffset();
          if (!res.headersSent) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(
              JSON.stringify({
                ok: false,
                transferId,
                error: 'chunk_exceeds_total_size',
                receivedBytes: offset,
              } satisfies UploadChunkResponse)
            );
          }
          resolve();
          return;
        }

        if (newSize < totalSize) {
          const pct = Math.min(99, Math.round((newSize / totalSize) * 100));
          this.emit('upload_progress', {
            transferId,
            receivedBytes: newSize,
            totalBytes: totalSize,
            pct,
            ...(batch ? { batch } : {}),
          } satisfies IncomingUploadProgress);

          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: true,
              transferId,
              receivedBytes: newSize,
              totalSize,
              completed: false,
            } satisfies UploadChunkResponse)
          );
          resolve();
          return;
        }

        // newSize === totalSize: finalize atomically!
        try {
          const { finalName, finalPath } = uniqueFilePath(dest.targetDir, dest.leafName);
          moveFileAtomically(partPath, finalPath);
          this.partialMetaMap.delete(transferId);
          this.startedChunkTransfers.delete(transferId);
          this.ephemeralGuestGrants.delete(transferId);
          fs.unlink(this.getMetaPath(transferId), () => {});

          this.recordCompletedTransfer(transferId, {
            totalSize: newSize,
            filename: finalName,
            savedPath: finalPath,
            savedFolder: dest.savedFolder,
            completedAt: Date.now(),
          });

          const thumbBase64 = isImageMime(mime, finalName)
            ? createThumbnailBase64(finalPath)
            : undefined;

          this.emit('upload_complete', {
            transferId,
            fromId: effectiveSenderId || 'peer',
            ...(fromNameOverride ? { fromNameOverride } : {}),
            filename: finalName,
            mime,
            savedPath: finalPath,
            savedDir: dest.targetDir,
            savedFolder: dest.savedFolder,
            sizeBytes: newSize,
            via,
            thumbBase64,
            ...(batch ? { batch } : {}),
          } satisfies IncomingUploadComplete);

          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: true,
              transferId,
              receivedBytes: newSize,
              totalSize,
              completed: true,
              filename: finalName,
              savedPath: finalPath,
              savedFolder: dest.savedFolder,
              via,
            } satisfies UploadChunkResponse)
          );
        } catch (err) {
          this.emit('upload_error', {
            transferId,
            error: (err as Error).message,
            ...(batch ? { batch } : {}),
          });
          if (!res.headersSent) {
            res.writeHead(500, { 'Content-Type': 'application/json' });
            res.end(
              JSON.stringify({
                ok: false,
                transferId,
                receivedBytes: offset,
                error: (err as Error).message,
              } satisfies UploadChunkResponse)
            );
          }
        }
        resolve();
      });

      req.pipe(writeStream);
      req.resume();
    });
  }

  private async handleUpload(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    authenticatedSenderId: string,
    fromNameOverride?: string
  ): Promise<void> {
    const transferId = this.getHeader(req, HEADERS.transferId) || crypto.randomUUID();
    const rawFilename = decodeHeaderFilename(
      this.getHeader(req, HEADERS.fileName) || this.getHeader(req, HEADERS.filename)
    );
    const rawRelPath = this.getHeader(req, HEADERS.relPath);
    const fromId = authenticatedSenderId || this.getSenderId(req) || 'peer';
    const mime =
      this.getHeader(req, HEADERS.mimeType) ||
      this.getHeader(req, HEADERS.mime) ||
      guessMime(rawFilename);
    const totalBytes = Math.max(0, Number(req.headers['content-length'] || 0));
    const via = detectViaFromSocket(req.socket.remoteAddress);

    const dest = this.resolveDestination(rawFilename, rawRelPath, mime);
    if (!dest.ok) {
      req.resume();
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: false,
          transferId,
          filename: rawFilename,
          savedPath: '',
          sizeBytes: 0,
          via,
          error: dest.error,
        } satisfies UploadResponse)
      );
      return;
    }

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
          filename: dest.leafName,
          savedPath: '',
          sizeBytes: 0,
          via,
          error: 'Transfer skipped or batch cancelled',
        } satisfies UploadResponse)
      );
      return;
    }

    req.pause();
    const { finalName, finalPath } = uniqueFilePath(dest.targetDir, dest.leafName);
    const writeStream = fs.createWriteStream(finalPath);

    this.emit('upload_start', {
      transferId,
      fromId,
      ...(fromNameOverride ? { fromNameOverride } : {}),
      filename: finalName,
      mime,
      sizeBytes: totalBytes,
      via,
      savedFolder: dest.savedFolder,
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
              savedFolder: dest.savedFolder,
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
            savedFolder: dest.savedFolder,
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
                savedFolder: dest.savedFolder,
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
          ...(fromNameOverride ? { fromNameOverride } : {}),
          filename: finalName,
          mime,
          savedPath: finalPath,
          savedDir: dest.targetDir,
          savedFolder: dest.savedFolder,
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
          savedFolder: dest.savedFolder,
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
    res: http.ServerResponse,
    isTls: boolean
  ): Promise<void> {
    const via = detectViaFromSocket(req.socket.remoteAddress);
    const contentType = this.getHeader(req, 'content-type').toLowerCase();
    const isJsonPayload = contentType.includes('application/json');

    const raw = await readJsonBody(req, 1024 * 1024);
    let transferId: string = crypto.randomUUID();
    let bodyFromId = '';
    let fromName = 'Peer';
    let text = isJsonPayload ? '' : raw;
    let passive: boolean | undefined;
    let hash: string | undefined;

    try {
      const parsed = JSON.parse(raw) as Partial<PeerClipboardRequest>;
      if (parsed && typeof parsed === 'object') {
        if (parsed.transferId) transferId = parsed.transferId;
        if (parsed.fromId) bodyFromId = parsed.fromId;
        if (parsed.fromName) fromName = parsed.fromName;
        if (typeof parsed.passive === 'boolean') passive = parsed.passive;
        if (typeof parsed.hash === 'string') hash = parsed.hash;
        text = typeof parsed.text === 'string' ? parsed.text : '';
      }
    } catch {
      if (!isJsonPayload) {
        text = raw;
      }
    }

    const auth = this.authenticatePeer(req, bodyFromId);
    if (!auth.ok) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, transferId, error: 'Device not paired' }));
      return;
    }
    if (this.rejectIfTlsRequired(isTls, auth.peer, res, req, false)) return;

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
      fromId: auth.senderId || 'peer',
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
    res: http.ServerResponse,
    isTls: boolean
  ): Promise<void> {
    const via = detectViaFromSocket(req.socket.remoteAddress);
    const auth = this.authenticatePeer(req);
    if (!auth.ok) {
      req.resume();
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Device not paired' }));
      return;
    }
    if (this.rejectIfTlsRequired(isTls, auth.peer, res, req, false)) return;

    const declaredLen = Number(req.headers['content-length'] || 0);
    if (Number.isFinite(declaredLen) && declaredLen > MAX_CLIPBOARD_IMAGE_BYTES) {
      req.resume();
      res.writeHead(413, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Clipboard image exceeds 12 MB limit' }));
      return;
    }

    const mime =
      this.getHeader(req, HEADERS.mimeType) ||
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
      fromId: auth.senderId || 'peer',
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

export { PORTS };
