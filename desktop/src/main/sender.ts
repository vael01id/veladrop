import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import { isTailscaleIp, sanitizeFilename, type DesktopConfig } from './config';
import {
  createMicroThumbnailBase64,
  createThumbnailBase64,
  guessMime,
  isImageMime,
  isVideoMime,
} from './mime';
import type { SignalingClient } from './signaling';
import {
  getPinnedHttpsAgent,
  isTlsPinMismatchError,
  pinnedHttpsGetJson,
  sha256Hex,
} from './tls';
import {
  CHUNK_SIZE_BYTES,
  CHUNK_THRESHOLD_BYTES,
  HEADERS,
  PATHS,
  PORTS,
  normalizeCertFingerprint,
  sanitizeRelPath,
  type BatchAnnounceItem,
  type BatchAnnouncePayload,
  type BatchCancelPayload,
  type DeviceRecord,
  type GuestRequestPayload,
  type GuestRequestResponse,
  type OutgoingBatchState,
  type OutgoingTransferState,
  type PeerClipboardRequest,
  type TransferVia,
  type UploadChunkResponse,
  type UploadResponse,
  type UploadStatusResponse,
  type WsBeamClipboardMessage,
  type WsBeamCompleteMessage,
  type WsBeamPrepareMessage,
  type WsBeamProgressMessage,
} from '../shared/ipc';

export interface PeerTlsInfo {
  httpsPort: number;
  certFingerprint: string;
}

export interface ExpandedUploadEntry {
  filePath: string;
  filename: string;
  relPath?: string;
  sizeBytes: number;
}

interface StreamAttemptResult {
  via: TransferVia;
  response: UploadResponse;
}

interface DirectEndpoint {
  host: string;
  port: number;
  url: string;
  via: TransferVia;
  timeoutMs: number;
  certFingerprint?: string;
}

const LARGE_SINGLE_FILE_BYTES = 2 * 1024 * 1024;
const MAX_PREFLIGHT_THUMBS = 12;
const MAX_PREFLIGHT_BUDGET_MS = 45;
const MAX_PREFLIGHT_THUMB_BYTES = 34 * 1024;
const SKIPPED_FOLDER_ENTRIES = new Set(['.vela-partial', '.ds_store', 'thumbs.db', 'desktop.ini']);

class ThroughputMeter {
  private samples: Array<{ ts: number; bytes: number }> = [];

  public record(totalBytes: number): number {
    const now = Date.now();
    this.samples.push({ ts: now, bytes: totalBytes });
    const cutoff = now - 1200;
    while (this.samples.length > 2 && this.samples[0].ts < cutoff) {
      this.samples.shift();
    }
    if (this.samples.length < 2) return 0;
    const first = this.samples[0];
    const dtSec = Math.max(0.05, (now - first.ts) / 1000);
    const deltaBytes = Math.max(0, totalBytes - first.bytes);
    return Math.round((deltaBytes / (1024 * 1024) / dtSec) * 10) / 10;
  }
}

function encodeHeaderFilename(filename: string): string {
  if (/^[\x20-\x7e]+$/.test(filename) && !/[%\\]/.test(filename)) {
    return filename;
  }
  return encodeURIComponent(filename);
}

function sleepAbortable(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(new Error('Batch cancelled'));
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new Error('Batch cancelled'));
    };
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

export function expandPathsForTransfer(inputPaths: string[]): ExpandedUploadEntry[] {
  const out: ExpandedUploadEntry[] = [];

  const walkDir = (rootDir: string, rootName: string, currentDir: string, depth: number): void => {
    if (depth > 14) return;
    let dirents: fs.Dirent[];
    try {
      dirents = fs
        .readdirSync(currentDir, { withFileTypes: true })
        .sort((a, b) => a.name.localeCompare(b.name));
    } catch {
      return;
    }
    for (const d of dirents) {
      if (SKIPPED_FOLDER_ENTRIES.has(d.name.toLowerCase())) continue;
      const full = path.join(currentDir, d.name);
      try {
        const lstat = fs.lstatSync(full);
        if (lstat.isSymbolicLink()) continue;
        if (lstat.isDirectory()) {
          walkDir(rootDir, rootName, full, depth + 1);
        } else if (lstat.isFile()) {
          const relFromRoot = path.relative(rootDir, full).replace(/\\/g, '/');
          const cleanRel = sanitizeRelPath(`${rootName}/${relFromRoot}`);
          if (!cleanRel) continue;
          out.push({
            filePath: full,
            filename: path.basename(full),
            relPath: cleanRel,
            sizeBytes: lstat.size,
          });
        }
      } catch {
        // Skip unreadable entry
      }
    }
  };

  for (const fp of inputPaths) {
    try {
      const lstat = fs.lstatSync(fp);
      if (lstat.isSymbolicLink()) continue;
      if (lstat.isFile()) {
        out.push({
          filePath: fp,
          filename: path.basename(fp),
          sizeBytes: lstat.size,
        });
      } else if (lstat.isDirectory()) {
        const rootName = sanitizeFilename(path.basename(fp));
        walkDir(fp, rootName, fp, 0);
      }
    } catch {
      // Skip unreadable path
    }
  }

  return out;
}

export class BeamSender {
  private readonly keepAliveAgent = new http.Agent({
    keepAlive: true,
    maxSockets: 4,
    keepAliveMsecs: 15_000,
  });

  // Guarded outgoing clear timers
  private currentOutgoingId: string | null = null;
  private clearOutgoingTimer: NodeJS.Timeout | null = null;
  private currentBatchId: string | null = null;
  private clearBatchTimer: NodeJS.Timeout | null = null;

  private activeBatchAbort: AbortController | null = null;
  private activeItemAbort: AbortController | null = null;
  private activeItemTransferId: string | null = null;
  private activeBatchTransferIds = new Set<string>();
  private skippedTransferIds = new Set<string>();
  private activeBatchTarget: (DeviceRecord & { route?: string }) | null = null;

  private activeSingleTransferId: string | null = null;
  private activeSingleAbort: AbortController | null = null;
  private activeSingleTarget: DeviceRecord | null = null;

  private readonly chunkThresholdBytes: number;
  private readonly chunkSizeBytes: number;

  constructor(
    private readonly config: DesktopConfig,
    private readonly signaling: SignalingClient,
    private readonly resolvePeerSecret: (deviceId: string) => string | null,
    private readonly onOutgoingUpdate: (state: OutgoingTransferState | null) => void,
    private readonly onOutgoingBatchUpdate: (state: OutgoingBatchState | null) => void,
    private readonly onHistoryAdd: (entry: {
      id: string;
      peer: DeviceRecord;
      kind: 'file' | 'image' | 'clipboard';
      filename: string;
      sizeBytes: number;
      via: TransferVia;
      savedPath?: string;
      savedFolder?: string;
      textPreview?: string;
      thumbBase64?: string;
      ok: boolean;
      error?: string;
    }) => void,
    private readonly resolvePeerTls: (deviceId: string) => PeerTlsInfo | null = () => null,
    private readonly ensurePeerTlsPin: (
      target: DeviceRecord & { route?: string }
    ) => Promise<PeerTlsInfo | null> = async () => null,
    options?: { chunkThresholdBytes?: number; chunkSizeBytes?: number }
  ) {
    this.chunkThresholdBytes = options?.chunkThresholdBytes ?? CHUNK_THRESHOLD_BYTES;
    this.chunkSizeBytes = options?.chunkSizeBytes ?? CHUNK_SIZE_BYTES;
  }

  private async resolveTransportTls(
    target: DeviceRecord & { route?: string }
  ): Promise<PeerTlsInfo | null> {
    const existing = this.resolvePeerTls(target.deviceId);
    if (existing?.certFingerprint) return existing;
    const inlineFp = normalizeCertFingerprint(target.certFingerprint);
    if (inlineFp) {
      return {
        httpsPort: target.httpsPort || target.httpPort + PORTS.httpsPortOffset,
        certFingerprint: inlineFp,
      };
    }
    if (target.paired) {
      return this.ensurePeerTlsPin(target);
    }
    return null;
  }

  private emitOutgoing(state: OutgoingTransferState): void {
    if (this.clearOutgoingTimer) {
      clearTimeout(this.clearOutgoingTimer);
      this.clearOutgoingTimer = null;
    }
    this.currentOutgoingId = state.transferId;
    this.onOutgoingUpdate({ ...state });
  }

  private scheduleClearOutgoing(expectedTransferId: string, delayMs: number): void {
    if (this.clearOutgoingTimer) {
      clearTimeout(this.clearOutgoingTimer);
      this.clearOutgoingTimer = null;
    }
    this.clearOutgoingTimer = setTimeout(() => {
      this.clearOutgoingTimer = null;
      if (this.currentOutgoingId === expectedTransferId) {
        this.currentOutgoingId = null;
        this.onOutgoingUpdate(null);
      }
    }, delayMs);
  }

  private emitOutgoingBatch(state: OutgoingBatchState): void {
    if (this.clearBatchTimer) {
      clearTimeout(this.clearBatchTimer);
      this.clearBatchTimer = null;
    }
    this.currentBatchId = state.batchId;
    this.onOutgoingBatchUpdate({ ...state });
  }

  private scheduleClearOutgoingBatch(expectedBatchId: string, delayMs: number): void {
    if (this.clearBatchTimer) {
      clearTimeout(this.clearBatchTimer);
      this.clearBatchTimer = null;
    }
    this.clearBatchTimer = setTimeout(() => {
      this.clearBatchTimer = null;
      if (this.currentBatchId === expectedBatchId) {
        this.currentBatchId = null;
        this.onOutgoingBatchUpdate(null);
      }
    }, delayMs);
  }

  public async sendBatchCancelToPeer(
    target: DeviceRecord & { route?: string },
    payload: BatchCancelPayload
  ): Promise<boolean> {
    return this.postBatchJson(target, PATHS.batchCancel, payload, 1200).catch(() => false);
  }

  public handleRemoteBatchCancel(payload: BatchCancelPayload): boolean {
    const incomingBatchId = (payload.batchId || '').trim();
    const incomingTransferId = (payload.transferId || '').trim();

    if (
      incomingTransferId &&
      this.activeSingleTransferId &&
      this.activeSingleTransferId === incomingTransferId
    ) {
      this.skippedTransferIds.add(incomingTransferId);
      if (this.activeSingleAbort && !this.activeSingleAbort.signal.aborted) {
        this.activeSingleAbort.abort(new Error(payload.reason || 'Cancelled by receiver'));
      }
      return true;
    }

    const matchesBatch = Boolean(
      this.currentBatchId && incomingBatchId && this.currentBatchId === incomingBatchId
    );
    const matchesTransfer = Boolean(
      incomingTransferId && this.activeBatchTransferIds.has(incomingTransferId)
    );
    if (!matchesBatch && !matchesTransfer) return false;

    if (payload.scope === 'item' && incomingTransferId) {
      this.skippedTransferIds.add(incomingTransferId);
      if (this.activeItemTransferId === incomingTransferId && this.activeItemAbort) {
        this.activeItemAbort.abort(new Error(payload.reason || 'Skipped by receiver'));
      }
      return true;
    }

    if (this.activeBatchAbort && !this.activeBatchAbort.signal.aborted) {
      this.activeBatchAbort.abort(new Error(payload.reason || 'Cancelled by receiver'));
    }
    if (this.activeItemAbort && !this.activeItemAbort.signal.aborted) {
      this.activeItemAbort.abort(new Error(payload.reason || 'Cancelled by receiver'));
    }
    return true;
  }

  public async cancelActiveOutgoingSingle(transferId?: string): Promise<{ ok: boolean }> {
    const tid = transferId || this.activeSingleTransferId;
    if (!tid || tid !== this.activeSingleTransferId) return { ok: false };
    this.skippedTransferIds.add(tid);
    const target = this.activeSingleTarget;
    if (this.activeSingleAbort && !this.activeSingleAbort.signal.aborted) {
      this.activeSingleAbort.abort(new Error('Cancelled by sender'));
    }
    if (target) {
      const payload: BatchCancelPayload = {
        batchId: '',
        fromId: this.config.deviceId,
        scope: 'item',
        transferId: tid,
        reason: 'Cancelled by sender',
      };
      void this.postBatchJson(target, PATHS.batchCancel, payload, 1200).catch(() => {});
    }
    return { ok: true };
  }

  public async cancelActiveBatchItem(
    batchId?: string,
    transferId?: string
  ): Promise<{ ok: boolean }> {
    if (!this.activeBatchAbort || !this.currentBatchId) return { ok: false };
    if (batchId && batchId !== this.currentBatchId) return { ok: false };
    const tid = transferId || this.activeItemTransferId;
    if (!tid) return { ok: false };
    this.skippedTransferIds.add(tid);
    if (this.activeItemTransferId === tid && this.activeItemAbort) {
      this.activeItemAbort.abort(new Error('Skipped by sender'));
    }
    if (this.activeBatchTarget) {
      const payload: BatchCancelPayload = {
        batchId: this.currentBatchId,
        fromId: this.config.deviceId,
        scope: 'item',
        transferId: tid,
        reason: 'Skipped by sender',
      };
      void this.postBatchJson(this.activeBatchTarget, PATHS.batchCancel, payload, 1200).catch(
        () => {}
      );
    }
    return { ok: true };
  }

  public async cancelActiveOutgoingBatch(batchId?: string): Promise<{ ok: boolean }> {
    if (!this.activeBatchAbort || !this.currentBatchId) return { ok: false };
    if (batchId && batchId !== this.currentBatchId) return { ok: false };
    const activeBid = this.currentBatchId;
    const target = this.activeBatchTarget;
    this.activeBatchAbort.abort(new Error('Cancelled by sender'));
    if (this.activeItemAbort && !this.activeItemAbort.signal.aborted) {
      this.activeItemAbort.abort(new Error('Cancelled by sender'));
    }
    if (target) {
      const payload: BatchCancelPayload = {
        batchId: activeBid,
        fromId: this.config.deviceId,
        scope: 'all',
        reason: 'Cancelled by sender',
      };
      void this.postBatchJson(target, PATHS.batchCancel, payload, 1200).catch(() => {});
    }
    return { ok: true };
  }

  public async sendBatch(
    target: DeviceRecord & { route?: string },
    filePaths: string[]
  ): Promise<{ ok: boolean; error?: string }> {
    const expanded = expandPathsForTransfer(filePaths);
    const entries = expanded.map((e, index) => {
      const mime = guessMime(e.filename);
      const kind: 'image' | 'file' = isImageMime(mime, e.filename) ? 'image' : 'file';
      return {
        index,
        transferId: crypto.randomUUID(),
        filePath: e.filePath,
        filename: e.filename,
        relPath: e.relPath,
        mime,
        kind,
        sizeBytes: e.sizeBytes,
        thumbBase64: undefined as string | undefined,
      };
    });

    if (!entries.length) return { ok: false, error: 'No valid files provided' };

    const hasRelPath = entries.some((e) => Boolean(e.relPath));
    const isMulti = entries.length > 1;
    const totalBytes = entries.reduce((sum, e) => sum + e.sizeBytes, 0);
    const showBatchCapsule =
      isMulti || hasRelPath || totalBytes > LARGE_SINGLE_FILE_BYTES || totalBytes > this.chunkThresholdBytes;

    // Small single non-folder file: delegate to sendFile
    if (!showBatchCapsule) {
      return this.sendFile(target, entries[0].filePath);
    }

    const batchId = crypto.randomUUID();
    const abortCtrl = new AbortController();
    this.activeBatchAbort = abortCtrl;
    this.activeItemAbort = null;
    this.activeItemTransferId = null;
    this.activeBatchTransferIds = new Set(entries.map((e) => e.transferId));
    this.skippedTransferIds.clear();
    this.activeBatchTarget = target;

    const batchState: OutgoingBatchState = {
      batchId,
      toId: target.deviceId,
      toName: target.name,
      totalFiles: entries.length,
      totalBytes,
      sentBytes: 0,
      pct: 0,
      speedMBps: 0,
      currentIndex: 0,
      currentFilename: entries[0].filename,
      activeItemTransferId: entries[0].transferId,
      completedCount: 0,
      skippedCount: 0,
      status: 'sending',
      startedAt: Date.now(),
    };
    this.emitOutgoingBatch(batchState);

    let tlsInfo = await this.resolveTransportTls(target);

    if (isMulti) {
      const thumbDeadline = Date.now() + MAX_PREFLIGHT_BUDGET_MS;
      let thumbBytesUsed = 0;
      let thumbCount = 0;
      for (const item of entries) {
        if (thumbCount >= MAX_PREFLIGHT_THUMBS) break;
        const remainingMs = thumbDeadline - Date.now();
        if (remainingMs <= 4) break;
        if (item.kind === 'image' || isVideoMime(item.mime, item.filename)) {
          thumbCount += 1;
          const b64 = await createMicroThumbnailBase64(item.filePath, Math.min(18, remainingMs));
          if (b64 && thumbBytesUsed + b64.length <= MAX_PREFLIGHT_THUMB_BYTES) {
            item.thumbBase64 = b64;
            thumbBytesUsed += b64.length;
          }
        }
      }

      const announceItems: BatchAnnounceItem[] = entries.map((e) => ({
        index: e.index,
        transferId: e.transferId,
        filename: e.filename,
        ...(e.relPath ? { relPath: e.relPath } : {}),
        mime: e.mime,
        kind: e.kind,
        sizeBytes: e.sizeBytes,
        ...(e.thumbBase64 ? { thumbBase64: e.thumbBase64 } : {}),
      }));

      const announcePayload: BatchAnnouncePayload = {
        batchId,
        fromId: this.config.deviceId,
        fromName: this.config.name,
        totalFiles: entries.length,
        totalBytes,
        items: announceItems,
      };

      if (!abortCtrl.signal.aborted) {
        try {
          await this.postBatchJson(target, PATHS.batchAnnounce, announcePayload, 1200, tlsInfo);
        } catch (err) {
          if (isTlsPinMismatchError(err)) {
            if (this.activeBatchAbort === abortCtrl) {
              this.activeBatchAbort = null;
              this.activeBatchTransferIds.clear();
              this.activeBatchTarget = null;
            }
            batchState.status = 'error';
            batchState.error = (err as Error).message;
            batchState.completedAt = Date.now();
            this.emitOutgoingBatch(batchState);
            this.scheduleClearOutgoingBatch(batchId, 3400);
            return { ok: false, error: (err as Error).message };
          }
        }
      }
    }

    const meter = new ThroughputMeter();
    let endpoints = this.buildUploadEndpoints(target, tlsInfo);
    let cumulativeCompletedBytes = 0;
    let skippedBytesTotal = 0;
    let lastError = '';
    let anySucceeded = false;
    let fatalPinMismatch = false;

    for (let i = 0; i < entries.length; i += 1) {
      if (abortCtrl.signal.aborted || fatalPinMismatch) break;
      const item = entries[i];

      if (this.skippedTransferIds.has(item.transferId)) {
        skippedBytesTotal += item.sizeBytes;
        batchState.skippedCount = (batchState.skippedCount || 0) + 1;
        const effectiveTotal = Math.max(0, totalBytes - skippedBytesTotal);
        batchState.totalBytes = effectiveTotal;
        batchState.pct =
          effectiveTotal > 0
            ? Math.min(99, Math.round((cumulativeCompletedBytes / effectiveTotal) * 100))
            : 100;
        this.emitOutgoingBatch(batchState);
        continue;
      }

      const itemAbort = new AbortController();
      const onOuterAbort = () => itemAbort.abort(abortCtrl.signal.reason);
      abortCtrl.signal.addEventListener('abort', onOuterAbort, { once: true });
      this.activeItemAbort = itemAbort;
      this.activeItemTransferId = item.transferId;

      batchState.currentIndex = i;
      batchState.currentFilename = item.filename;
      batchState.activeItemTransferId = item.transferId;
      this.emitOutgoingBatch(batchState);

      if (!isMulti) {
        const thumbB64 = item.kind === 'image' ? createThumbnailBase64(item.filePath) : undefined;
        item.thumbBase64 = thumbB64;
        this.signaling.send({
          type: 'beam_prepare',
          transferId: item.transferId,
          fromId: this.config.deviceId,
          fromName: this.config.name,
          toId: target.deviceId,
          kind: item.kind,
          filename: item.filename,
          mime: item.mime,
          sizeBytes: item.sizeBytes,
          ...(thumbB64 ? { thumbBase64: thumbB64 } : {}),
        } satisfies WsBeamPrepareMessage);
      }

      let result: StreamAttemptResult | null = null;
      let itemError = 'Device unreachable or unpaired';

      const batchHeaders: Record<string, string> | undefined = isMulti
        ? {
            [HEADERS.batchId]: batchId,
            [HEADERS.batchIndex]: String(item.index),
            [HEADERS.batchTotal]: String(entries.length),
            [HEADERS.batchTotalBytes]: String(totalBytes),
          }
        : undefined;

      const reportItemProgress = (itemSentBytes: number, via: TransferVia) => {
        if (itemAbort.signal.aborted || abortCtrl.signal.aborted) return;
        const effectiveTotal = Math.max(1, totalBytes - skippedBytesTotal);
        const aggSent = Math.min(effectiveTotal, cumulativeCompletedBytes + itemSentBytes);
        batchState.sentBytes = aggSent;
        batchState.pct = Math.min(99, Math.round((aggSent / effectiveTotal) * 100));
        batchState.via = via;
        batchState.speedMBps = meter.record(aggSent);
        this.emitOutgoingBatch(batchState);
      };

      // Resumable 4 MB chunked transfer for files > threshold when peer supports pinned TLS
      if (item.sizeBytes > this.chunkThresholdBytes && tlsInfo?.certFingerprint) {
        try {
          result = await this.sendFileChunked({
            target,
            tlsInfo,
            filePath: item.filePath,
            sizeBytes: item.sizeBytes,
            transferId: item.transferId,
            filename: item.filename,
            relPath: item.relPath,
            mime: item.mime,
            authToken: this.authTokenFor(target, 'direct_lan'),
            signal: itemAbort.signal,
            batchHeaders,
            onProgress: reportItemProgress,
          });
        } catch (err) {
          itemError = (err as Error).message || String(err);
          if (isTlsPinMismatchError(err)) {
            fatalPinMismatch = true;
            lastError = itemError;
          } else if (itemError.includes('HTTP 409')) {
            this.skippedTransferIds.add(item.transferId);
            itemAbort.abort(new Error('Skipped by receiver'));
          }
        }
      } else {
        for (let attemptIdx = 0; attemptIdx < endpoints.length; attemptIdx += 1) {
          const ep = endpoints[attemptIdx];
          if (abortCtrl.signal.aborted || itemAbort.signal.aborted) break;
          try {
            const response = await this.streamToEndpoint({
              url: ep.url,
              certFingerprint: ep.certFingerprint,
              filePath: item.filePath,
              sizeBytes: item.sizeBytes,
              transferId: item.transferId,
              filename: item.filename,
              relPath: item.relPath,
              mime: item.mime,
              targetId: target.deviceId,
              authToken: this.authTokenFor(target, ep.via),
              connectTimeoutMs: ep.timeoutMs,
              signal: itemAbort.signal,
              batchHeaders,
              onProgress: (itemSentBytes) => reportItemProgress(itemSentBytes, ep.via),
            });
            result = { via: ep.via, response };
            break;
          } catch (err) {
            itemError = (err as Error).message || String(err);
            if (isTlsPinMismatchError(err)) {
              fatalPinMismatch = true;
              lastError = itemError;
              break;
            }
            if (itemError.includes('HTTP 426') && !tlsInfo) {
              const upgraded = await this.ensurePeerTlsPin(target);
              if (upgraded?.certFingerprint) {
                tlsInfo = upgraded;
                endpoints = this.buildUploadEndpoints(target, tlsInfo);
                if (item.sizeBytes > this.chunkThresholdBytes) {
                  try {
                    result = await this.sendFileChunked({
                      target,
                      tlsInfo,
                      filePath: item.filePath,
                      sizeBytes: item.sizeBytes,
                      transferId: item.transferId,
                      filename: item.filename,
                      relPath: item.relPath,
                      mime: item.mime,
                      authToken: this.authTokenFor(target, 'direct_lan'),
                      signal: itemAbort.signal,
                      batchHeaders,
                      onProgress: reportItemProgress,
                    });
                    break;
                  } catch (chunkErr) {
                    itemError = (chunkErr as Error).message || String(chunkErr);
                    if (isTlsPinMismatchError(chunkErr)) {
                      fatalPinMismatch = true;
                      lastError = itemError;
                    }
                    break;
                  }
                }
                attemptIdx = -1;
                continue;
              }
            }
            if (itemError.includes('HTTP 409')) {
              this.skippedTransferIds.add(item.transferId);
              itemAbort.abort(new Error('Skipped by receiver'));
              break;
            }
            if (abortCtrl.signal.aborted || itemAbort.signal.aborted) break;
          }
        }
      }

      abortCtrl.signal.removeEventListener('abort', onOuterAbort);
      if (this.activeItemAbort === itemAbort) {
        this.activeItemAbort = null;
        this.activeItemTransferId = null;
      }

      if (abortCtrl.signal.aborted || fatalPinMismatch) break;

      if (itemAbort.signal.aborted || this.skippedTransferIds.has(item.transferId)) {
        skippedBytesTotal += item.sizeBytes;
        batchState.skippedCount = (batchState.skippedCount || 0) + 1;
        const effectiveTotal = Math.max(0, totalBytes - skippedBytesTotal);
        batchState.totalBytes = effectiveTotal;
        batchState.sentBytes = Math.min(effectiveTotal, cumulativeCompletedBytes);
        batchState.pct =
          effectiveTotal > 0
            ? Math.min(99, Math.round((cumulativeCompletedBytes / effectiveTotal) * 100))
            : 100;
        this.emitOutgoingBatch(batchState);
        continue;
      }

      if (result && result.response.ok) {
        anySucceeded = true;
        cumulativeCompletedBytes += item.sizeBytes;
        const effectiveTotal = Math.max(0, totalBytes - skippedBytesTotal);
        batchState.completedCount += 1;
        batchState.sentBytes = cumulativeCompletedBytes;
        batchState.pct =
          effectiveTotal > 0
            ? Math.min(100, Math.round((cumulativeCompletedBytes / effectiveTotal) * 100))
            : 100;
        batchState.via = result.via;
        batchState.speedMBps = meter.record(cumulativeCompletedBytes);
        this.emitOutgoingBatch(batchState);

        if (!isMulti && result.via !== 'homeserver_vault') {
          this.signaling.send({
            type: 'beam_complete',
            transferId: item.transferId,
            fromId: this.config.deviceId,
            toId: target.deviceId,
            filename: result.response.filename || item.filename,
            savedPath: result.response.savedPath || '',
            ...(result.response.savedFolder ? { savedFolder: result.response.savedFolder } : {}),
            via: result.via,
            ok: true,
          } satisfies WsBeamCompleteMessage);
        }

        this.onHistoryAdd({
          id: item.transferId,
          peer: target,
          kind: item.kind,
          filename: item.filename,
          sizeBytes: item.sizeBytes,
          via: result.via,
          savedPath: item.filePath,
          savedFolder: result.response.savedFolder,
          thumbBase64: item.thumbBase64,
          ok: true,
        });
      } else {
        lastError = itemError;
        this.onHistoryAdd({
          id: item.transferId,
          peer: target,
          kind: item.kind,
          filename: item.filename,
          sizeBytes: item.sizeBytes,
          via: 'direct_lan',
          savedPath: item.filePath,
          thumbBase64: item.thumbBase64,
          ok: false,
          error: itemError,
        });
      }
    }

    if (this.activeBatchAbort === abortCtrl) {
      this.activeBatchAbort = null;
      this.activeItemAbort = null;
      this.activeItemTransferId = null;
      this.activeBatchTransferIds.clear();
      this.activeBatchTarget = null;
    }

    if (
      !fatalPinMismatch &&
      (abortCtrl.signal.aborted ||
        (!anySucceeded && (batchState.skippedCount || 0) === entries.length))
    ) {
      batchState.status = 'cancelled';
      batchState.completedAt = Date.now();
      this.emitOutgoingBatch(batchState);
      this.scheduleClearOutgoingBatch(batchId, 1100);
      return { ok: false, error: 'Cancelled' };
    }

    if (
      !fatalPinMismatch &&
      anySucceeded &&
      batchState.completedCount + (batchState.skippedCount || 0) === entries.length
    ) {
      batchState.status = 'complete';
      batchState.pct = 100;
      batchState.sentBytes = Math.max(0, totalBytes - skippedBytesTotal);
      batchState.completedAt = Date.now();
      this.emitOutgoingBatch(batchState);
      this.scheduleClearOutgoingBatch(batchId, 3400);
      return { ok: true };
    }

    batchState.status = !fatalPinMismatch && anySucceeded ? 'complete' : 'error';
    batchState.error = lastError || undefined;
    batchState.completedAt = Date.now();
    this.emitOutgoingBatch(batchState);
    this.scheduleClearOutgoingBatch(batchId, anySucceeded && !fatalPinMismatch ? 3400 : 3000);
    return anySucceeded && !fatalPinMismatch
      ? { ok: true }
      : { ok: false, error: lastError || 'Transfer failed' };
  }

  private authTokenFor(target: DeviceRecord, via: TransferVia): string {
    if (via === 'homeserver_vault') return this.config.token;
    return this.resolvePeerSecret(target.deviceId) || this.config.token;
  }

  public async sendFile(
    target: DeviceRecord & { route?: string },
    filePath: string
  ): Promise<{ ok: boolean; error?: string }> {
    let stat: fs.Stats;
    try {
      stat = fs.statSync(filePath);
      if (stat.isDirectory()) {
        return this.sendBatch(target, [filePath]);
      }
      if (!stat.isFile()) return { ok: false, error: 'Selected path is not a file' };
    } catch (err) {
      return { ok: false, error: `Cannot read file: ${(err as Error).message}` };
    }

    if (stat.size > this.chunkThresholdBytes) {
      return this.sendBatch(target, [filePath]);
    }

    const transferId = crypto.randomUUID();
    const filename = path.basename(filePath);
    const mime = guessMime(filename);
    const isImg = isImageMime(mime, filename);
    const kind = isImg ? 'image' : 'file';
    const thumbBase64 = isImg ? createThumbnailBase64(filePath) : undefined;
    const sizeBytes = stat.size;

    const outgoing: OutgoingTransferState = {
      transferId,
      toId: target.deviceId,
      toName: target.name,
      kind,
      filename,
      sizeBytes,
      sentBytes: 0,
      pct: 0,
      status: 'sending',
      startedAt: Date.now(),
    };
    this.emitOutgoing(outgoing);

    const prepareMsg: WsBeamPrepareMessage = {
      type: 'beam_prepare',
      transferId,
      fromId: this.config.deviceId,
      fromName: this.config.name,
      toId: target.deviceId,
      kind,
      filename,
      mime,
      sizeBytes,
      ...(thumbBase64 ? { thumbBase64 } : {}),
    };
    this.signaling.send(prepareMsg);

    const singleAbort = new AbortController();
    this.activeSingleTransferId = transferId;
    this.activeSingleAbort = singleAbort;
    this.activeSingleTarget = target;

    let tlsInfo = await this.resolveTransportTls(target);
    let endpoints = this.buildUploadEndpoints(target, tlsInfo);
    let lastError = 'Device unreachable or unpaired';
    let result: StreamAttemptResult | null = null;
    let cancelled = false;

    for (let idx = 0; idx < endpoints.length; idx += 1) {
      const ep = endpoints[idx];
      if (singleAbort.signal.aborted || this.skippedTransferIds.has(transferId)) {
        cancelled = true;
        break;
      }
      try {
        const response = await this.streamToEndpoint({
          url: ep.url,
          certFingerprint: ep.certFingerprint,
          filePath,
          sizeBytes,
          transferId,
          filename,
          mime,
          targetId: target.deviceId,
          authToken: this.authTokenFor(target, ep.via),
          connectTimeoutMs: ep.timeoutMs,
          signal: singleAbort.signal,
          onProgress: (sentBytes, pct) => {
            if (singleAbort.signal.aborted) return;
            outgoing.sentBytes = sentBytes;
            outgoing.pct = pct;
            outgoing.via = ep.via;
            this.emitOutgoing(outgoing);

            const progressMsg: WsBeamProgressMessage = {
              type: 'beam_progress',
              transferId,
              fromId: this.config.deviceId,
              toId: target.deviceId,
              sentBytes,
              totalBytes: sizeBytes,
              pct,
            };
            this.signaling.send(progressMsg);
          },
        });
        result = { via: ep.via, response };
        break;
      } catch (err) {
        const e = err as Error & { statusCode?: number };
        if (isTlsPinMismatchError(err)) {
          lastError = e.message;
          break;
        }
        if (e.message.includes('HTTP 426') && !tlsInfo) {
          const upgraded = await this.ensurePeerTlsPin(target);
          if (upgraded?.certFingerprint) {
            tlsInfo = upgraded;
            endpoints = this.buildUploadEndpoints(target, tlsInfo);
            idx = -1;
            continue;
          }
        }
        if (
          singleAbort.signal.aborted ||
          e.statusCode === 409 ||
          e.message.includes('HTTP 409') ||
          this.skippedTransferIds.has(transferId)
        ) {
          cancelled = true;
          break;
        }
        lastError = e.message || String(err);
      }
    }

    if (this.activeSingleTransferId === transferId) {
      this.activeSingleTransferId = null;
      this.activeSingleAbort = null;
      this.activeSingleTarget = null;
    }

    if (cancelled) {
      outgoing.status = 'cancelled';
      outgoing.error = undefined;
      this.emitOutgoing(outgoing);
      this.scheduleClearOutgoing(transferId, 900);
      return { ok: false, error: 'Cancelled' };
    }

    if (result && result.response.ok) {
      outgoing.sentBytes = sizeBytes;
      outgoing.pct = 100;
      outgoing.via = result.via;
      outgoing.status = 'complete';
      this.emitOutgoing(outgoing);

      if (result.via !== 'homeserver_vault') {
        const completeMsg: WsBeamCompleteMessage = {
          type: 'beam_complete',
          transferId,
          fromId: this.config.deviceId,
          toId: target.deviceId,
          filename: result.response.filename || filename,
          savedPath: result.response.savedPath || '',
          ...(result.response.savedFolder ? { savedFolder: result.response.savedFolder } : {}),
          via: result.via,
          ok: true,
        };
        this.signaling.send(completeMsg);
      }

      this.onHistoryAdd({
        id: transferId,
        peer: target,
        kind,
        filename,
        sizeBytes,
        via: result.via,
        savedPath: filePath,
        savedFolder: result.response.savedFolder,
        thumbBase64,
        ok: true,
      });

      this.scheduleClearOutgoing(transferId, 3400);
      return { ok: true };
    }

    outgoing.status = 'error';
    outgoing.error = lastError;
    this.emitOutgoing(outgoing);

    this.onHistoryAdd({
      id: transferId,
      peer: target,
      kind,
      filename,
      sizeBytes,
      via: 'direct_lan',
      savedPath: filePath,
      thumbBase64,
      ok: false,
      error: lastError,
    });

    this.scheduleClearOutgoing(transferId, 3000);
    return { ok: false, error: lastError };
  }

  public async sendGuestFile(
    target: DeviceRecord & { route?: string },
    filePath: string
  ): Promise<{ ok: boolean; error?: string }> {
    let stat: fs.Stats;
    try {
      stat = fs.statSync(filePath);
      if (!stat.isFile()) return { ok: false, error: 'Select a single file for Guest Share' };
    } catch (err) {
      return { ok: false, error: `Cannot read file: ${(err as Error).message}` };
    }

    const transferId = crypto.randomUUID();
    const filename = path.basename(filePath);
    const mime = guessMime(filename);
    const isImg = isImageMime(mime, filename);
    const kind = isImg ? 'image' : 'file';
    const thumbBase64 = isImg ? createThumbnailBase64(filePath) : undefined;
    const sizeBytes = stat.size;

    const reqPayload: GuestRequestPayload = {
      transferId,
      fromDeviceId: this.config.deviceId,
      fromName: this.config.name,
      fromPlatform: 'pc',
      fileName: filename,
      fileSize: sizeBytes,
      mimeType: mime,
    };

    const guestHost = target.lanIp || target.tailscaleIp;
    if (!guestHost || !target.httpPort) {
      return { ok: false, error: 'Guest device unreachable' };
    }

    const approval = await new Promise<GuestRequestResponse>((resolve) => {
      const body = Buffer.from(JSON.stringify(reqPayload), 'utf8');
      const req = http.request(
        {
          hostname: guestHost,
          port: target.httpPort,
          path: PATHS.guestRequest,
          method: 'POST',
          agent: false,
          headers: {
            Connection: 'close',
            'Content-Type': 'application/json',
            'Content-Length': String(body.length),
          },
          timeout: 48_000,
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', () => {
            try {
              const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')) as GuestRequestResponse;
              resolve(parsed);
            } catch {
              resolve({ ok: false, accepted: false, error: `HTTP ${res.statusCode}` });
            }
          });
        }
      );
      req.on('timeout', () => {
        req.destroy();
        resolve({ ok: false, accepted: false, error: 'Guest request timed out' });
      });
      req.on('error', (err) => resolve({ ok: false, accepted: false, error: err.message }));
      req.end(body);
    });

    const fp = normalizeCertFingerprint(approval.certFingerprint);
    if (!approval.ok || !approval.accepted || !approval.guestToken || !fp) {
      return { ok: false, error: approval.error || 'Guest request declined' };
    }

    const httpsPort = approval.httpsPort || target.httpPort + PORTS.httpsPortOffset;
    const tlsInfo: PeerTlsInfo = { httpsPort, certFingerprint: fp };

    const outgoing: OutgoingTransferState = {
      transferId,
      toId: target.deviceId,
      toName: target.name,
      kind,
      filename,
      sizeBytes,
      sentBytes: 0,
      pct: 0,
      status: 'sending',
      startedAt: Date.now(),
    };
    this.emitOutgoing(outgoing);

    const abortCtrl = new AbortController();
    this.activeSingleTransferId = transferId;
    this.activeSingleAbort = abortCtrl;
    this.activeSingleTarget = target;

    try {
      let result: StreamAttemptResult;
      if (sizeBytes > this.chunkThresholdBytes) {
        result = await this.sendFileChunked({
          target,
          tlsInfo,
          filePath,
          sizeBytes,
          transferId,
          filename,
          mime,
          authToken: approval.guestToken,
          signal: abortCtrl.signal,
          onProgress: (sentBytes, via) => {
            outgoing.sentBytes = sentBytes;
            outgoing.pct = sizeBytes > 0 ? Math.min(99, Math.round((sentBytes / sizeBytes) * 100)) : 99;
            outgoing.via = via;
            this.emitOutgoing(outgoing);
          },
        });
      } else {
        const ep = this.buildDirectEndpoints(target, PATHS.peerUpload, tlsInfo)[0];
        if (!ep) throw new Error('Guest HTTPS endpoint unavailable');
        const response = await this.streamToEndpoint({
          url: ep.url,
          certFingerprint: tlsInfo.certFingerprint,
          filePath,
          sizeBytes,
          transferId,
          filename,
          mime,
          targetId: target.deviceId,
          authToken: approval.guestToken,
          connectTimeoutMs: ep.timeoutMs,
          signal: abortCtrl.signal,
          onProgress: (sentBytes, pct) => {
            outgoing.sentBytes = sentBytes;
            outgoing.pct = pct;
            outgoing.via = ep.via;
            this.emitOutgoing(outgoing);
          },
        });
        result = { via: ep.via, response };
      }

      outgoing.sentBytes = sizeBytes;
      outgoing.pct = 100;
      outgoing.via = result.via;
      outgoing.status = 'complete';
      this.emitOutgoing(outgoing);
      this.onHistoryAdd({
        id: transferId,
        peer: target,
        kind,
        filename,
        sizeBytes,
        via: result.via,
        savedPath: filePath,
        savedFolder: result.response.savedFolder,
        thumbBase64,
        ok: true,
      });
      this.scheduleClearOutgoing(transferId, 3400);
      return { ok: true };
    } catch (err) {
      const msg = (err as Error).message || 'Guest transfer failed';
      outgoing.status = 'error';
      outgoing.error = msg;
      this.emitOutgoing(outgoing);
      this.scheduleClearOutgoing(transferId, 3000);
      return { ok: false, error: msg };
    } finally {
      if (this.activeSingleTransferId === transferId) {
        this.activeSingleTransferId = null;
        this.activeSingleAbort = null;
        this.activeSingleTarget = null;
      }
    }
  }

  public async sendFileChunked(opts: {
    target: DeviceRecord & { route?: string };
    tlsInfo: PeerTlsInfo;
    filePath: string;
    sizeBytes: number;
    transferId: string;
    filename: string;
    relPath?: string;
    mime: string;
    authToken: string;
    signal?: AbortSignal;
    batchHeaders?: Record<string, string>;
    onProgress: (sentBytes: number, via: TransferVia) => void;
  }): Promise<StreamAttemptResult> {
    const routes = this.buildDirectHostRoutes(opts.target, opts.tlsInfo.httpsPort);
    if (!routes.length) {
      throw new Error('No direct route available for chunked upload');
    }

    const authHeaders = {
      Authorization: `Bearer ${opts.authToken}`,
      [HEADERS.token]: opts.authToken,
      [HEADERS.senderId]: this.config.deviceId,
    };

    const fd = fs.openSync(opts.filePath, 'r');
    const backoffs = [250, 750, 1500];
    let routeIdx = 0;
    let offset = 0;
    let needStatusSync = true;
    let transportErrors = 0;
    let hashRetries = 0;
    const maxTransportErrors = Math.max(4, routes.length * 3);

    try {
      while (true) {
        if (opts.signal?.aborted) {
          throw new Error('Batch cancelled');
        }
        const route = routes[routeIdx];

        if (needStatusSync) {
          try {
            const st = await pinnedHttpsGetJson<UploadStatusResponse>(
              route.host,
              route.port,
              `${PATHS.peerUploadStatus}?transferId=${encodeURIComponent(opts.transferId)}`,
              opts.tlsInfo.certFingerprint,
              authHeaders,
              route.timeoutMs
            );
            if (st.status === 401 || st.status === 400) {
              throw new Error(`HTTP ${st.status}: ${st.raw.slice(0, 140)}`);
            }
            if (st.status !== 200 || !st.data?.ok) {
              throw new Error(`HTTP ${st.status}: status query failed`);
            }
            if (st.data.completed) {
              opts.onProgress(opts.sizeBytes, route.via);
              return {
                via: route.via,
                response: {
                  ok: true,
                  transferId: opts.transferId,
                  filename: opts.filename,
                  savedPath: '',
                  sizeBytes: opts.sizeBytes,
                  via: route.via,
                },
              };
            }
            offset = Math.min(opts.sizeBytes, Math.max(0, Number(st.data.receivedBytes || 0)));
            opts.onProgress(offset, route.via);
            needStatusSync = false;
            transportErrors = 0;
          } catch (err) {
            if (isTlsPinMismatchError(err)) throw err;
            if ((err as Error).message.startsWith('HTTP 401') || (err as Error).message.startsWith('HTTP 400')) {
              throw err;
            }
            transportErrors += 1;
            if (transportErrors > maxTransportErrors) throw err;
            routeIdx = (routeIdx + 1) % routes.length;
            await sleepAbortable(backoffs[Math.min(transportErrors - 1, backoffs.length - 1)], opts.signal);
            continue;
          }
        }

        const remaining = opts.sizeBytes - offset;
        if (remaining <= 0) {
          return {
            via: route.via,
            response: {
              ok: true,
              transferId: opts.transferId,
              filename: opts.filename,
              savedPath: '',
              sizeBytes: opts.sizeBytes,
              via: route.via,
            },
          };
        }

        const chunkLen = Math.min(this.chunkSizeBytes, remaining);
        const chunkBuf = Buffer.allocUnsafe(chunkLen);
        let readTotal = 0;
        while (readTotal < chunkLen) {
          const n = fs.readSync(fd, chunkBuf, readTotal, chunkLen - readTotal, offset + readTotal);
          if (n <= 0) break;
          readTotal += n;
        }
        const slice = readTotal === chunkLen ? chunkBuf : chunkBuf.subarray(0, readTotal);
        const chunkSha256 = sha256Hex(slice);

        try {
          const res = await this.postSingleChunk({
            host: route.host,
            port: route.port,
            certFingerprint: opts.tlsInfo.certFingerprint,
            chunk: slice,
            chunkSha256,
            offset,
            totalSize: opts.sizeBytes,
            transferId: opts.transferId,
            filename: opts.filename,
            relPath: opts.relPath,
            mime: opts.mime,
            targetId: opts.target.deviceId,
            authToken: opts.authToken,
            connectTimeoutMs: route.timeoutMs,
            signal: opts.signal,
            batchHeaders: opts.batchHeaders,
            onChunkProgress: (sentInChunk) => {
              opts.onProgress(offset + sentInChunk, route.via);
            },
          });

          if (res.status >= 200 && res.status < 300 && res.data?.ok) {
            transportErrors = 0;
            hashRetries = 0;
            offset =
              typeof res.data.receivedBytes === 'number'
                ? res.data.receivedBytes
                : offset + slice.length;
            opts.onProgress(offset, route.via);

            if (res.data.completed || offset >= opts.sizeBytes) {
              return {
                via: route.via,
                response: {
                  ok: true,
                  transferId: opts.transferId,
                  filename: res.data.filename || opts.filename,
                  savedPath: res.data.savedPath || '',
                  savedFolder: res.data.savedFolder,
                  sizeBytes: opts.sizeBytes,
                  via: route.via,
                },
              };
            }
            continue;
          }

          if (res.status === 409) {
            if (res.data?.error === 'offset_mismatch' && typeof res.data.receivedBytes === 'number') {
              offset = Math.min(opts.sizeBytes, Math.max(0, res.data.receivedBytes));
              opts.onProgress(offset, route.via);
              continue;
            }
            throw new Error(`HTTP 409: ${res.data?.error || 'Transfer cancelled'}`);
          }

          if (res.status === 422) {
            hashRetries += 1;
            if (hashRetries > 3) {
              throw new Error('HTTP 422: chunk_hash_mismatch');
            }
            if (typeof res.data?.receivedBytes === 'number') {
              offset = Math.min(opts.sizeBytes, Math.max(0, res.data.receivedBytes));
            }
            continue;
          }

          if (res.status === 401 || res.status === 400) {
            throw new Error(`HTTP ${res.status}: ${res.raw.slice(0, 140)}`);
          }

          throw new Error(`HTTP ${res.status}: ${res.raw.slice(0, 140)}`);
        } catch (err) {
          if (isTlsPinMismatchError(err)) throw err;
          const msg = (err as Error).message || '';
          if (
            opts.signal?.aborted ||
            msg.includes('HTTP 409') ||
            msg.includes('HTTP 401') ||
            msg.includes('HTTP 400') ||
            msg.includes('HTTP 422')
          ) {
            throw err;
          }
          // Network/socket failure mid-chunk -> backoff + LAN<->Tailscale failover + status resume!
          transportErrors += 1;
          if (transportErrors > maxTransportErrors) throw err;
          routeIdx = (routeIdx + 1) % routes.length;
          needStatusSync = true;
          await sleepAbortable(backoffs[Math.min(transportErrors - 1, backoffs.length - 1)], opts.signal);
        }
      }
    } finally {
      try {
        fs.closeSync(fd);
      } catch {
        // Ignore close error
      }
    }
  }

  private postSingleChunk(opts: {
    host: string;
    port: number;
    certFingerprint: string;
    chunk: Buffer;
    chunkSha256: string;
    offset: number;
    totalSize: number;
    transferId: string;
    filename: string;
    relPath?: string;
    mime: string;
    targetId: string;
    authToken: string;
    connectTimeoutMs: number;
    signal?: AbortSignal;
    batchHeaders?: Record<string, string>;
    onChunkProgress: (sentInChunk: number) => void;
  }): Promise<{ status: number; data: UploadChunkResponse | null; raw: string }> {
    return new Promise((resolve, reject) => {
      if (opts.signal?.aborted) {
        reject(new Error('Batch cancelled'));
        return;
      }

      const agent = getPinnedHttpsAgent(opts.certFingerprint);
      let settled = false;
      let connected = false;
      let destroyed = false;

      const encodedName = encodeHeaderFilename(opts.filename);
      const req = https.request(
        {
          hostname: opts.host,
          port: opts.port,
          path: PATHS.peerUploadChunk,
          method: 'POST',
          agent,
          headers: {
            'Content-Type': 'application/octet-stream',
            'Content-Length': String(opts.chunk.length),
            Authorization: `Bearer ${opts.authToken}`,
            [HEADERS.token]: opts.authToken,
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.targetId]: opts.targetId,
            [HEADERS.transferId]: opts.transferId,
            [HEADERS.fileName]: encodedName,
            [HEADERS.filename]: encodedName,
            ...(opts.relPath ? { [HEADERS.relPath]: encodeURIComponent(opts.relPath) } : {}),
            [HEADERS.mimeType]: opts.mime,
            [HEADERS.mime]: opts.mime,
            [HEADERS.totalSize]: String(opts.totalSize),
            [HEADERS.chunkOffset]: String(opts.offset),
            [HEADERS.chunkLength]: String(opts.chunk.length),
            [HEADERS.chunkSha256]: opts.chunkSha256,
            ...(opts.batchHeaders || {}),
          },
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', () => {
            if (settled) return;
            settled = true;
            clearTimeout(connectTimer);
            opts.signal?.removeEventListener('abort', onAbort);
            const raw = Buffer.concat(chunks).toString('utf8');
            let data: UploadChunkResponse | null = null;
            try {
              data = JSON.parse(raw) as UploadChunkResponse;
            } catch {
              data = null;
            }
            resolve({ status: res.statusCode || 500, data, raw });
          });
          res.on('error', (err) => fail(err));
        }
      );

      const fail = (err: Error) => {
        if (settled) return;
        settled = true;
        destroyed = true;
        clearTimeout(connectTimer);
        opts.signal?.removeEventListener('abort', onAbort);
        req.destroy();
        reject(err);
      };

      const onAbort = () => fail(new Error('Batch cancelled'));
      opts.signal?.addEventListener('abort', onAbort, { once: true });

      const connectTimer = setTimeout(() => {
        if (!connected) {
          fail(new Error(`Connect timeout (${opts.connectTimeoutMs}ms) -> ${opts.host}:${opts.port}`));
        }
      }, opts.connectTimeoutMs);

      req.on('socket', (socket) => {
        if (!socket.connecting) {
          connected = true;
          clearTimeout(connectTimer);
        } else {
          socket.once('secureConnect', () => {
            connected = true;
            clearTimeout(connectTimer);
          });
        }
      });

      req.on('error', (err) => fail(err));

      // Stream buffer in 256 KB slices for smooth progress updates
      const sliceSize = 256 * 1024;
      let written = 0;
      let lastEmit = 0;
      const writeNext = () => {
        while (!destroyed && !settled && written < opts.chunk.length) {
          const end = Math.min(opts.chunk.length, written + sliceSize);
          const part = opts.chunk.subarray(written, end);
          written = end;
          const ok = req.write(part);
          const now = Date.now();
          if (now - lastEmit >= 45 || written >= opts.chunk.length) {
            lastEmit = now;
            opts.onChunkProgress(written);
          }
          if (!ok) {
            req.once('drain', writeNext);
            return;
          }
        }
        if (!destroyed && !settled) {
          req.end();
        }
      };

      writeNext();
    });
  }

  public async sendClipboard(
    target: DeviceRecord & { route?: string },
    text: string
  ): Promise<{ ok: boolean; error?: string }> {
    const clean = text.trim();
    if (!clean) return { ok: false, error: 'Clipboard is empty' };

    const transferId = crypto.randomUUID();
    const preview = clean.length > 90 ? `${clean.slice(0, 90)}…` : clean;
    const isVault = Boolean(target.alwaysOn);

    const outgoing: OutgoingTransferState = {
      transferId,
      toId: target.deviceId,
      toName: target.name,
      kind: 'clipboard',
      filename: preview,
      sizeBytes: Buffer.byteLength(clean, 'utf8'),
      sentBytes: 0,
      pct: 30,
      status: 'sending',
      startedAt: Date.now(),
    };
    this.emitOutgoing(outgoing);

    let via: TransferVia = 'direct_lan';
    let delivered = false;
    let pinError: string | undefined;

    const hash = crypto.createHash('sha256').update(clean, 'utf8').digest('hex');

    if (!isVault && (target.online || target.paired)) {
      const directResult = await this.postClipboardDirect(target, {
        transferId,
        fromId: this.config.deviceId,
        fromName: this.config.name,
        text: clean,
        passive: false,
        hash,
      });
      if (directResult.ok) {
        delivered = true;
        via = directResult.via;
      } else if (directResult.error?.includes('TLS_PIN_MISMATCH')) {
        pinError = directResult.error;
      } else {
        const wsMsg: WsBeamClipboardMessage = {
          type: 'beam_clipboard',
          transferId,
          fromId: this.config.deviceId,
          fromName: this.config.name,
          toId: target.deviceId,
          text: clean,
          passive: false,
          hash,
        };
        if (this.signaling.send(wsMsg)) {
          delivered = true;
          via = this.signaling.route === 'tailscale' ? 'direct_tailscale' : 'direct_lan';
        }
      }
    }

    if (!delivered && !pinError && this.config.vaultUrls.length > 0) {
      const noteName = `clipboard-${new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)}.txt`;
      const buf = Buffer.from(clean, 'utf8');
      for (const base of this.config.vaultUrls) {
        try {
          await this.postBuffer(`${base}${PATHS.vaultUpload}`, buf, {
            [HEADERS.token]: this.config.token,
            [HEADERS.transferId]: transferId,
            [HEADERS.filename]: noteName,
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.targetId]: target.deviceId,
            [HEADERS.mime]: 'text/plain; charset=utf-8',
            'Content-Length': String(buf.length),
          });
          via = 'homeserver_vault';
          delivered = true;
          break;
        } catch {
          // Try next vault URL
        }
      }
    }

    const errMsg = pinError || 'Target unreachable';
    outgoing.pct = 100;
    outgoing.sentBytes = outgoing.sizeBytes;
    outgoing.via = via;
    outgoing.status = delivered ? 'complete' : 'error';
    if (!delivered) outgoing.error = errMsg;
    this.emitOutgoing(outgoing);

    this.onHistoryAdd({
      id: transferId,
      peer: target,
      kind: 'clipboard',
      filename: preview,
      sizeBytes: outgoing.sizeBytes,
      via,
      textPreview: preview,
      ok: delivered,
      error: delivered ? undefined : errMsg,
    });

    this.scheduleClearOutgoing(transferId, delivered ? 3400 : 2800);
    return delivered ? { ok: true } : { ok: false, error: errMsg };
  }

  public async sendPassiveClipboard(
    peers: DeviceRecord[],
    text: string,
    hash: string
  ): Promise<void> {
    const transferId = crypto.randomUUID();
    if (this.signaling.state === 'connected') {
      const msg: WsBeamClipboardMessage = {
        type: 'beam_clipboard',
        transferId,
        fromId: this.config.deviceId,
        fromName: this.config.name,
        toId: 'all',
        text,
        passive: true,
        hash,
      };
      this.signaling.send(msg);
      return;
    }

    await Promise.all(
      peers
        .filter((p) => p.online && p.paired && p.deviceId !== this.config.deviceId)
        .map((peer) =>
          this.postClipboardDirect(peer, {
            transferId,
            fromId: this.config.deviceId,
            fromName: this.config.name,
            text,
            passive: true,
            hash,
          })
        )
    );
  }

  public async sendPassiveClipboardImage(
    peers: DeviceRecord[],
    imageBytes: Buffer,
    hash: string,
    mime = 'image/png'
  ): Promise<void> {
    if (!imageBytes.length || imageBytes.length > 12 * 1024 * 1024) return;
    await Promise.all(
      peers
        .filter((p) => p.online && p.paired && p.deviceId !== this.config.deviceId)
        .map((peer) => this.postClipboardImageDirect(peer, imageBytes, hash, mime))
    );
  }

  private async postClipboardImageDirect(
    target: DeviceRecord & { route?: string },
    imageBytes: Buffer,
    hash: string,
    mime: string
  ): Promise<boolean> {
    const authToken = this.authTokenFor(target, 'direct_lan');
    let tlsInfo = await this.resolveTransportTls(target);
    let attempts = this.buildDirectEndpoints(target, PATHS.peerClipboardImage, tlsInfo);

    for (let idx = 0; idx < attempts.length; idx += 1) {
      const attempt = attempts[idx];
      try {
        await this.postBuffer(
          attempt.url,
          imageBytes,
          {
            'Content-Type': mime,
            'Content-Length': String(imageBytes.length),
            Authorization: `Bearer ${authToken}`,
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
            [HEADERS.mime]: mime,
            [HEADERS.mimeType]: mime,
            [HEADERS.clipHash]: hash,
          },
          8000,
          attempt.timeoutMs,
          attempt.certFingerprint
        );
        return true;
      } catch (err) {
        if (isTlsPinMismatchError(err)) return false;
        if ((err as Error).message.includes('HTTP 426') && !tlsInfo) {
          const upgraded = await this.ensurePeerTlsPin(target);
          if (upgraded?.certFingerprint) {
            tlsInfo = upgraded;
            attempts = this.buildDirectEndpoints(target, PATHS.peerClipboardImage, tlsInfo);
            idx = -1;
            continue;
          }
        }
      }
    }
    return false;
  }

  public async postJsonToPeer(
    target: { lanIp: string; tailscaleIp?: string; httpPort: number; route?: string },
    pathname: string,
    body: object,
    extraHeaders: Record<string, string> = {},
    preferTailscale = false
  ): Promise<{ ok: boolean; status?: number; error?: string }> {
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    const tsFirst =
      preferTailscale ||
      target.route === 'tailscale' ||
      !target.lanIp ||
      isTailscaleIp(target.lanIp);
    const orderedRaw = tsFirst
      ? [target.tailscaleIp, target.lanIp]
      : [target.lanIp, target.tailscaleIp];
    const hosts = Array.from(new Set(orderedRaw.filter((h): h is string => Boolean(h))));
    let lastErr = 'Unreachable';
    let lastStatus: number | undefined;
    for (const host of hosts) {
      const timeoutMs = isTailscaleIp(host) ? 5000 : 850;
      try {
        await this.postBuffer(
          `http://${host}:${target.httpPort}${pathname}`,
          payload,
          {
            'Content-Type': 'application/json',
            'Content-Length': String(payload.length),
            ...extraHeaders,
          },
          timeoutMs,
          timeoutMs
        );
        return { ok: true };
      } catch (err) {
        lastErr = (err as Error).message || String(err);
        const match = /^HTTP (\d{3})/.exec(lastErr);
        if (match) lastStatus = Number(match[1]);
      }
    }
    return { ok: false, ...(lastStatus ? { status: lastStatus } : {}), error: lastErr };
  }

  private buildDirectHostRoutes(
    target: DeviceRecord & { route?: string },
    port: number
  ): Array<{ host: string; port: number; via: TransferVia; timeoutMs: number }> {
    const routes: Array<{ host: string; port: number; via: TransferVia; timeoutMs: number }> = [];
    const preferTs = target.route === 'tailscale' || !target.lanIp;
    if (preferTs && target.tailscaleIp && port) {
      routes.push({ host: target.tailscaleIp, port, via: 'direct_tailscale', timeoutMs: 5000 });
    }
    if (target.lanIp && port) {
      routes.push({ host: target.lanIp, port, via: 'direct_lan', timeoutMs: 850 });
    }
    if (!preferTs && target.tailscaleIp && port) {
      routes.push({ host: target.tailscaleIp, port, via: 'direct_tailscale', timeoutMs: 5000 });
    }
    return routes;
  }

  private buildDirectEndpoints(
    target: DeviceRecord & { route?: string },
    pathname: string,
    tlsInfo: PeerTlsInfo | null
  ): DirectEndpoint[] {
    const useTls = Boolean(tlsInfo?.certFingerprint);
    const scheme = useTls ? 'https' : 'http';
    const port = useTls ? tlsInfo!.httpsPort : target.httpPort;
    const routes = this.buildDirectHostRoutes(target, port);
    return routes.map((r) => ({
      host: r.host,
      port: r.port,
      url: `${scheme}://${r.host}:${r.port}${pathname}`,
      via: r.via,
      timeoutMs: r.timeoutMs,
      ...(useTls ? { certFingerprint: tlsInfo!.certFingerprint } : {}),
    }));
  }

  private buildUploadEndpoints(
    target: DeviceRecord & { route?: string },
    tlsInfo: PeerTlsInfo | null
  ): Array<{ url: string; via: TransferVia; timeoutMs: number; certFingerprint?: string }> {
    const list: Array<{ url: string; via: TransferVia; timeoutMs: number; certFingerprint?: string }> = [];

    if (!target.alwaysOn && (target.online || target.paired)) {
      list.push(...this.buildDirectEndpoints(target, PATHS.peerUpload, tlsInfo));
    }

    for (const vaultBase of this.config.vaultUrls) {
      list.push({
        url: `${vaultBase}${PATHS.vaultUpload}`,
        via: 'homeserver_vault',
        timeoutMs: vaultBase.includes('100.') ? 3500 : 2000,
      });
    }

    return list;
  }

  private streamToEndpoint(opts: {
    url: string;
    certFingerprint?: string;
    filePath: string;
    sizeBytes: number;
    transferId: string;
    filename: string;
    relPath?: string;
    mime: string;
    targetId: string;
    authToken: string;
    connectTimeoutMs: number;
    signal?: AbortSignal;
    batchHeaders?: Record<string, string>;
    onProgress: (sentBytes: number, pct: number) => void;
  }): Promise<UploadResponse> {
    return new Promise((resolve, reject) => {
      if (opts.signal?.aborted) {
        reject(new Error('Batch cancelled'));
        return;
      }

      const parsed = new URL(opts.url);
      const isHttps = parsed.protocol === 'https:';
      let settled = false;
      let connected = false;

      const fileStream = fs.createReadStream(opts.filePath, { highWaterMark: 256 * 1024 });
      const encodedName = encodeHeaderFilename(opts.filename);
      const headers: Record<string, string> = {
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(opts.sizeBytes),
        Authorization: `Bearer ${opts.authToken}`,
        [HEADERS.token]: opts.authToken,
        [HEADERS.transferId]: opts.transferId,
        [HEADERS.filename]: encodedName,
        [HEADERS.fileName]: encodedName,
        ...(opts.relPath ? { [HEADERS.relPath]: encodeURIComponent(opts.relPath) } : {}),
        [HEADERS.senderId]: this.config.deviceId,
        [HEADERS.targetId]: opts.targetId,
        [HEADERS.mime]: opts.mime,
        [HEADERS.mimeType]: opts.mime,
        ...(opts.batchHeaders || {}),
      };

      const onResponse = (res: http.IncomingMessage) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          if (settled) return;
          settled = true;
          clearTimeout(connectTimer);
          opts.signal?.removeEventListener('abort', onAbort);
          const raw = Buffer.concat(chunks).toString('utf8');
          if ((res.statusCode || 500) >= 200 && (res.statusCode || 500) < 300) {
            try {
              const json = JSON.parse(raw) as UploadResponse;
              resolve(json);
            } catch {
              resolve({
                ok: true,
                transferId: opts.transferId,
                filename: opts.filename,
                savedPath: '',
                sizeBytes: opts.sizeBytes,
                via: 'direct_lan',
              });
            }
          } else {
            reject(new Error(`HTTP ${res.statusCode}: ${raw.slice(0, 140)}`));
          }
        });
      };

      const req = isHttps
        ? https.request(
            {
              hostname: parsed.hostname,
              port: parsed.port || 443,
              path: `${parsed.pathname}${parsed.search}`,
              method: 'POST',
              agent: opts.certFingerprint
                ? getPinnedHttpsAgent(opts.certFingerprint)
                : undefined,
              headers,
            },
            onResponse
          )
        : http.request(
            {
              hostname: parsed.hostname,
              port: parsed.port || 80,
              path: `${parsed.pathname}${parsed.search}`,
              method: 'POST',
              agent: this.keepAliveAgent,
              headers,
            },
            onResponse
          );

      const fail = (err: Error) => {
        if (settled) return;
        settled = true;
        clearTimeout(connectTimer);
        opts.signal?.removeEventListener('abort', onAbort);
        fileStream.destroy();
        req.destroy();
        reject(err);
      };

      const onAbort = () => fail(new Error('Batch cancelled'));
      opts.signal?.addEventListener('abort', onAbort, { once: true });

      const connectTimer = setTimeout(() => {
        if (!connected) {
          fail(new Error(`Connect timeout (${opts.connectTimeoutMs}ms) -> ${parsed.host}`));
        }
      }, opts.connectTimeoutMs);

      req.on('socket', (socket) => {
        if (!socket.connecting) {
          connected = true;
          clearTimeout(connectTimer);
        } else {
          socket.once(isHttps ? 'secureConnect' : 'connect', () => {
            connected = true;
            clearTimeout(connectTimer);
          });
        }
      });

      req.on('error', (err) => {
        clearTimeout(connectTimer);
        fail(err);
      });

      let sentBytes = 0;
      let lastEmit = 0;
      fileStream.on('data', (chunk: string | Buffer) => {
        sentBytes += typeof chunk === 'string' ? Buffer.byteLength(chunk) : chunk.length;
        const now = Date.now();
        if (now - lastEmit >= 50 || sentBytes >= opts.sizeBytes) {
          lastEmit = now;
          const pct =
            opts.sizeBytes > 0 ? Math.min(99, Math.round((sentBytes / opts.sizeBytes) * 100)) : 100;
          opts.onProgress(sentBytes, pct);
        }
      });

      fileStream.on('error', (err) => {
        clearTimeout(connectTimer);
        fail(err);
      });

      fileStream.pipe(req);
    });
  }

  private async postClipboardDirect(
    target: DeviceRecord & { route?: string },
    body: PeerClipboardRequest
  ): Promise<{ ok: boolean; via: TransferVia; error?: string }> {
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    const authToken = this.authTokenFor(target, 'direct_lan');
    let tlsInfo = await this.resolveTransportTls(target);
    let attempts = this.buildDirectEndpoints(target, PATHS.peerClipboard, tlsInfo);

    for (let idx = 0; idx < attempts.length; idx += 1) {
      const attempt = attempts[idx];
      try {
        await this.postBuffer(
          attempt.url,
          payload,
          {
            'Content-Type': 'application/json',
            'Content-Length': String(payload.length),
            Authorization: `Bearer ${authToken}`,
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
          },
          attempt.timeoutMs,
          attempt.timeoutMs,
          attempt.certFingerprint
        );
        return { ok: true, via: attempt.via };
      } catch (err) {
        if (isTlsPinMismatchError(err)) {
          return { ok: false, via: attempt.via, error: (err as Error).message };
        }
        if ((err as Error).message.includes('HTTP 426') && !tlsInfo) {
          const upgraded = await this.ensurePeerTlsPin(target);
          if (upgraded?.certFingerprint) {
            tlsInfo = upgraded;
            attempts = this.buildDirectEndpoints(target, PATHS.peerClipboard, tlsInfo);
            idx = -1;
            continue;
          }
        }
      }
    }
    return { ok: false, via: 'direct_lan' };
  }

  private async postBatchJson(
    target: DeviceRecord & { route?: string },
    endpointPath: string,
    body: object,
    timeoutMs = 1200,
    preResolvedTls?: PeerTlsInfo | null
  ): Promise<boolean> {
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    const authToken = this.authTokenFor(target, 'direct_lan');
    const tlsInfo =
      preResolvedTls !== undefined ? preResolvedTls : await this.resolveTransportTls(target);
    const attempts = this.buildDirectEndpoints(target, endpointPath, tlsInfo);

    for (const attempt of attempts) {
      const reqTimeout =
        attempt.via === 'direct_tailscale'
          ? Math.max(timeoutMs, 5000)
          : Math.min(timeoutMs, 850);
      try {
        await this.postBuffer(
          attempt.url,
          payload,
          {
            'Content-Type': 'application/json',
            'Content-Length': String(payload.length),
            Authorization: `Bearer ${authToken}`,
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
          },
          reqTimeout,
          reqTimeout,
          attempt.certFingerprint
        );
        return true;
      } catch (err) {
        if (isTlsPinMismatchError(err)) throw err;
      }
    }
    return false;
  }

  private postBuffer(
    url: string,
    payload: Buffer,
    headers: Record<string, string>,
    timeoutMs = 2000,
    connectTimeoutMs?: number,
    certFingerprint?: string
  ): Promise<void> {
    return new Promise((resolve, reject) => {
      const parsed = new URL(url);
      const isHttps = parsed.protocol === 'https:';
      let settled = false;
      let connected = false;
      const done = (err?: Error) => {
        if (settled) return;
        settled = true;
        if (connectTimer) clearTimeout(connectTimer);
        if (err) reject(err);
        else resolve();
      };

      const onRes = (res: http.IncomingMessage) => {
        res.resume();
        if ((res.statusCode || 500) >= 200 && (res.statusCode || 500) < 300) {
          done();
        } else {
          done(new Error(`HTTP ${res.statusCode}`));
        }
      };

      const req = isHttps
        ? https.request(
            {
              hostname: parsed.hostname,
              port: parsed.port || 443,
              path: parsed.pathname,
              method: 'POST',
              agent: certFingerprint ? getPinnedHttpsAgent(certFingerprint) : false,
              headers: {
                ...headers,
              },
              timeout: timeoutMs,
            },
            onRes
          )
        : http.request(
            {
              hostname: parsed.hostname,
              port: parsed.port || 80,
              path: parsed.pathname,
              method: 'POST',
              agent: false,
              headers: {
                Connection: 'close',
                ...headers,
              },
              timeout: timeoutMs,
            },
            onRes
          );

      const connectTimer =
        connectTimeoutMs && connectTimeoutMs > 0
          ? setTimeout(() => {
              if (!connected) {
                req.destroy(new Error(`Connect timeout (${connectTimeoutMs}ms)`));
              }
            }, connectTimeoutMs)
          : null;

      req.on('socket', (socket) => {
        if (!socket.connecting) {
          connected = true;
          if (connectTimer) clearTimeout(connectTimer);
        } else {
          socket.once(isHttps ? 'secureConnect' : 'connect', () => {
            connected = true;
            if (connectTimer) clearTimeout(connectTimer);
          });
        }
      });

      req.on('timeout', () => {
        req.destroy(new Error('Request timeout'));
      });
      req.on('error', (err) => done(err));
      req.end(payload);
    });
  }
}
