import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { isTailscaleIp, type DesktopConfig } from './config';
import {
  createMicroThumbnailBase64,
  createThumbnailBase64,
  guessMime,
  isImageMime,
  isVideoMime,
} from './mime';
import type { SignalingClient } from './signaling';
import {
  HEADERS,
  PATHS,
  type BatchAnnounceItem,
  type BatchAnnouncePayload,
  type BatchCancelPayload,
  type DeviceRecord,
  type OutgoingBatchState,
  type OutgoingTransferState,
  type PeerClipboardRequest,
  type TransferVia,
  type UploadResponse,
  type WsBeamClipboardMessage,
  type WsBeamCompleteMessage,
  type WsBeamPrepareMessage,
  type WsBeamProgressMessage,
} from '../shared/ipc';

interface StreamAttemptResult {
  via: TransferVia;
  response: UploadResponse;
}

const LARGE_SINGLE_FILE_BYTES = 2 * 1024 * 1024;
const MAX_PREFLIGHT_THUMBS = 12;
const MAX_PREFLIGHT_BUDGET_MS = 45;
const MAX_PREFLIGHT_THUMB_BYTES = 34 * 1024;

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

export class BeamSender {
  private readonly keepAliveAgent = new http.Agent({
    keepAlive: true,
    maxSockets: 4,
    keepAliveMsecs: 15_000,
  });

  // Guarded outgoing clear timers (fixes file #1 wiping file #2's active progress!)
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
    }) => void
  ) {}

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

    // 1. Match active single-file upload by transferId (supports batchId === "" single-file 2-way cancel!)
    if (
      incomingTransferId &&
      this.activeSingleTransferId &&
      incomingTransferId === this.activeSingleTransferId
    ) {
      this.skippedTransferIds.add(incomingTransferId);
      if (this.activeSingleAbort && !this.activeSingleAbort.signal.aborted) {
        this.activeSingleAbort.abort(new Error('Transfer cancelled by receiver'));
      }
      return true;
    }

    // 2. Match active batch upload by EITHER batchId OR transferId (including 1-file batches where receiver has no batchId!)
    const activeId = this.currentBatchId;
    const matchesBatchId = Boolean(activeId && incomingBatchId && incomingBatchId === activeId);
    const matchesBatchItem = Boolean(
      activeId &&
        incomingTransferId &&
        (incomingTransferId === this.activeItemTransferId ||
          this.activeBatchTransferIds.has(incomingTransferId))
    );
    if (!matchesBatchId && !matchesBatchItem) return false;

    const scope = payload.scope === 'item' ? 'item' : 'all';
    if (scope === 'item' && this.activeBatchTransferIds.size > 1) {
      const tid = incomingTransferId || this.activeItemTransferId;
      if (tid) this.skippedTransferIds.add(tid);
      if (
        tid &&
        tid === this.activeItemTransferId &&
        this.activeItemAbort &&
        !this.activeItemAbort.signal.aborted
      ) {
        this.activeItemAbort.abort(new Error('Item skipped by receiver'));
      }
      return true;
    }

    if (incomingTransferId) this.skippedTransferIds.add(incomingTransferId);
    if (this.activeItemAbort && !this.activeItemAbort.signal.aborted) {
      this.activeItemAbort.abort(new Error('Transfer cancelled by receiver'));
    }
    if (this.activeBatchAbort && !this.activeBatchAbort.signal.aborted) {
      this.activeBatchAbort.abort(new Error('Transfer cancelled by receiver'));
    }
    return true;
  }

  public async cancelActiveOutgoingSingle(transferId?: string): Promise<{ ok: boolean }> {
    const tid = (transferId || this.activeSingleTransferId || this.activeItemTransferId || '').trim();
    if (!tid) return { ok: false };

    if (this.activeSingleTransferId && tid === this.activeSingleTransferId) {
      this.skippedTransferIds.add(tid);
      const target = this.activeSingleTarget;
      if (this.activeSingleAbort && !this.activeSingleAbort.signal.aborted) {
        this.activeSingleAbort.abort(new Error('Transfer cancelled by user'));
      }
      if (target) {
        void this.postBatchJson(
          target,
          PATHS.batchCancel,
          {
            batchId: '',
            fromId: this.config.deviceId,
            scope: 'item',
            transferId: tid,
            reason: 'user_cancelled',
          } satisfies BatchCancelPayload,
          1200
        ).catch(() => {});
      }
      return { ok: true };
    }

    if (this.currentBatchId && this.activeBatchTransferIds.has(tid)) {
      if (this.activeBatchTransferIds.size <= 1) {
        return this.cancelActiveOutgoingBatch(this.currentBatchId);
      }
      return this.cancelActiveBatchItem(this.currentBatchId, tid);
    }
    return { ok: false };
  }

  public async cancelActiveBatchItem(
    batchId?: string,
    transferId?: string
  ): Promise<{ ok: boolean }> {
    const activeId = this.currentBatchId;
    if (!activeId) return { ok: false };
    if (batchId && batchId !== activeId) return { ok: false };

    const tid = transferId || this.activeItemTransferId;
    if (!tid) return { ok: false };

    this.skippedTransferIds.add(tid);
    if (
      tid === this.activeItemTransferId &&
      this.activeItemAbort &&
      !this.activeItemAbort.signal.aborted
    ) {
      this.activeItemAbort.abort(new Error('Item skipped by user'));
    }

    const target = this.activeBatchTarget;
    if (target) {
      const payload: BatchCancelPayload = {
        batchId: activeId,
        fromId: this.config.deviceId,
        scope: 'item',
        transferId: tid,
        reason: 'user_skipped',
      };
      void this.postBatchJson(target, PATHS.batchCancel, payload, 1200).catch(() => {});
    }
    return { ok: true };
  }

  public async cancelActiveOutgoingBatch(batchId?: string): Promise<{ ok: boolean }> {
    const activeId = this.currentBatchId;
    if (!activeId) return { ok: false };
    if (batchId && batchId !== activeId) return { ok: false };

    const target = this.activeBatchTarget;
    if (this.activeItemAbort && !this.activeItemAbort.signal.aborted) {
      this.activeItemAbort.abort(new Error('Batch cancelled by user'));
    }
    if (this.activeBatchAbort && !this.activeBatchAbort.signal.aborted) {
      this.activeBatchAbort.abort(new Error('Batch cancelled by user'));
    }

    if (target) {
      const payload: BatchCancelPayload = {
        batchId: this.activeBatchTransferIds.size > 1 ? activeId : '',
        fromId: this.config.deviceId,
        scope: 'all',
        ...(this.activeItemTransferId ? { transferId: this.activeItemTransferId } : {}),
        reason: 'user_cancelled',
      };
      void this.postBatchJson(target, PATHS.batchCancel, payload, 1200).catch(() => {});
    }
    return { ok: true };
  }

  public async sendBatch(
    target: DeviceRecord & { route?: string },
    filePaths: string[]
  ): Promise<{ ok: boolean; error?: string }> {
    const entries: Array<{
      index: number;
      transferId: string;
      filePath: string;
      filename: string;
      mime: string;
      kind: 'image' | 'file';
      sizeBytes: number;
      thumbBase64?: string;
    }> = [];

    for (const fp of filePaths) {
      try {
        const st = fs.statSync(fp);
        if (!st.isFile()) continue;
        const filename = path.basename(fp);
        const mime = guessMime(filename);
        const kind = isImageMime(mime, filename) ? 'image' : 'file';
        entries.push({
          index: entries.length,
          transferId: crypto.randomUUID(),
          filePath: fp,
          filename,
          mime,
          kind,
          sizeBytes: st.size,
        });
      } catch {
        // Skip unreadable path
      }
    }

    if (!entries.length) return { ok: false, error: 'No valid files provided' };

    const isMulti = entries.length > 1;
    const totalBytes = entries.reduce((sum, e) => sum + e.sizeBytes, 0);
    const showBatchCapsule = isMulti || totalBytes > LARGE_SINGLE_FILE_BYTES;

    // Small single file: delegate to sendFile (which uses guarded clear timer)
    if (!isMulti && !showBatchCapsule) {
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

    // Pre-flight micro-thumbnails + POST /beam/batch-announce for multi-file batches (<40KB & <50ms)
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
        await this.postBatchJson(target, PATHS.batchAnnounce, announcePayload, 1200).catch(() => {});
      }
    }

    const meter = new ThroughputMeter();
    const endpoints = this.buildUploadEndpoints(target);
    let cumulativeCompletedBytes = 0;
    let skippedBytesTotal = 0;
    let lastError = '';
    let anySucceeded = false;

    for (let i = 0; i < entries.length; i += 1) {
      if (abortCtrl.signal.aborted) break;
      const item = entries[i];

      // Skip immediately if already marked skipped ahead of time (rapid consecutive skips)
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

      for (const ep of endpoints) {
        if (abortCtrl.signal.aborted || itemAbort.signal.aborted) break;
        try {
          const response = await this.streamToEndpoint({
            url: ep.url,
            filePath: item.filePath,
            sizeBytes: item.sizeBytes,
            transferId: item.transferId,
            filename: item.filename,
            mime: item.mime,
            targetId: target.deviceId,
            authToken: this.authTokenFor(target, ep.via),
            connectTimeoutMs: ep.timeoutMs,
            signal: itemAbort.signal,
            batchHeaders: isMulti
              ? {
                  [HEADERS.batchId]: batchId,
                  [HEADERS.batchIndex]: String(item.index),
                  [HEADERS.batchTotal]: String(entries.length),
                  [HEADERS.batchTotalBytes]: String(totalBytes),
                }
              : undefined,
            onProgress: (itemSentBytes) => {
              if (itemAbort.signal.aborted || abortCtrl.signal.aborted) return;
              const effectiveTotal = Math.max(1, totalBytes - skippedBytesTotal);
              const aggSent = Math.min(effectiveTotal, cumulativeCompletedBytes + itemSentBytes);
              batchState.sentBytes = aggSent;
              batchState.pct = Math.min(99, Math.round((aggSent / effectiveTotal) * 100));
              batchState.via = ep.via;
              batchState.speedMBps = meter.record(aggSent);
              this.emitOutgoingBatch(batchState);
            },
          });
          result = { via: ep.via, response };
          break;
        } catch (err) {
          itemError = (err as Error).message || String(err);
          // 409 Conflict from receiver means this item was already skipped/cancelled on receiver
          if (itemError.includes('HTTP 409')) {
            this.skippedTransferIds.add(item.transferId);
            itemAbort.abort(new Error('Skipped by receiver'));
            break;
          }
          if (abortCtrl.signal.aborted || itemAbort.signal.aborted) break;
        }
      }

      abortCtrl.signal.removeEventListener('abort', onOuterAbort);
      if (this.activeItemAbort === itemAbort) {
        this.activeItemAbort = null;
        this.activeItemTransferId = null;
      }

      if (abortCtrl.signal.aborted) break;

      // Per-item skip: advance immediately to i + 1 without breaking outer batch loop!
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

    if (abortCtrl.signal.aborted || (!anySucceeded && (batchState.skippedCount || 0) === entries.length)) {
      batchState.status = 'cancelled';
      batchState.completedAt = Date.now();
      this.emitOutgoingBatch(batchState);
      this.scheduleClearOutgoingBatch(batchId, 1100);
      return { ok: false, error: 'Cancelled' };
    }

    if (anySucceeded && batchState.completedCount + (batchState.skippedCount || 0) === entries.length) {
      batchState.status = 'complete';
      batchState.pct = 100;
      batchState.sentBytes = Math.max(0, totalBytes - skippedBytesTotal);
      batchState.completedAt = Date.now();
      this.emitOutgoingBatch(batchState);
      this.scheduleClearOutgoingBatch(batchId, 3400);
      return { ok: true };
    }

    batchState.status = anySucceeded ? 'complete' : 'error';
    batchState.error = lastError || undefined;
    batchState.completedAt = Date.now();
    this.emitOutgoingBatch(batchState);
    this.scheduleClearOutgoingBatch(batchId, anySucceeded ? 3400 : 3000);
    return anySucceeded ? { ok: true } : { ok: false, error: lastError || 'Transfer failed' };
  }

  private authTokenFor(target: DeviceRecord, via: TransferVia): string {
    if (via === 'homeserver_vault') return this.config.token;
    return this.resolvePeerSecret(target.deviceId) || this.config.token;
  }

  public async sendFile(target: DeviceRecord, filePath: string): Promise<{ ok: boolean; error?: string }> {
    let stat: fs.Stats;
    try {
      stat = fs.statSync(filePath);
      if (!stat.isFile()) return { ok: false, error: 'Selected path is not a file' };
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

    const endpoints = this.buildUploadEndpoints(target);
    let lastError = 'Device unreachable or unpaired';
    let result: StreamAttemptResult | null = null;
    let cancelled = false;

    for (const ep of endpoints) {
      if (singleAbort.signal.aborted || this.skippedTransferIds.has(transferId)) {
        cancelled = true;
        break;
      }
      try {
        const response = await this.streamToEndpoint({
          url: ep.url,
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
        if (singleAbort.signal.aborted || e.statusCode === 409 || this.skippedTransferIds.has(transferId)) {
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

  public async sendClipboard(target: DeviceRecord, text: string): Promise<{ ok: boolean; error?: string }> {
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

    if (!delivered && this.config.vaultUrls.length > 0) {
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

    outgoing.pct = 100;
    outgoing.sentBytes = outgoing.sizeBytes;
    outgoing.via = via;
    outgoing.status = delivered ? 'complete' : 'error';
    if (!delivered) outgoing.error = 'Target unreachable';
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
      error: delivered ? undefined : 'Target unreachable',
    });

    this.scheduleClearOutgoing(transferId, delivered ? 3400 : 2800);
    return delivered ? { ok: true } : { ok: false, error: 'Target unreachable' };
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
    const attempts: Array<{ url: string; connectTimeoutMs: number }> = [];
    const preferTs = target.route === 'tailscale' || !target.lanIp;
    if (preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerClipboardImage}`,
        connectTimeoutMs: 5000,
      });
    }
    if (target.lanIp && target.httpPort) {
      attempts.push({
        url: `http://${target.lanIp}:${target.httpPort}${PATHS.peerClipboardImage}`,
        connectTimeoutMs: 850,
      });
    }
    if (!preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerClipboardImage}`,
        connectTimeoutMs: 5000,
      });
    }

    for (const attempt of attempts) {
      try {
        await this.postBuffer(
          attempt.url,
          imageBytes,
          {
            'Content-Type': mime,
            'Content-Length': String(imageBytes.length),
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
            [HEADERS.mime]: mime,
            [HEADERS.clipHash]: hash,
          },
          8000,
          attempt.connectTimeoutMs
        );
        return true;
      } catch {
        // Try next route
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

  private buildUploadEndpoints(
    target: DeviceRecord & { route?: string }
  ): Array<{ url: string; via: TransferVia; timeoutMs: number }> {
    const list: Array<{ url: string; via: TransferVia; timeoutMs: number }> = [];

    if (!target.alwaysOn && (target.online || target.paired)) {
      const preferTs = target.route === 'tailscale' || !target.lanIp;
      if (preferTs && target.tailscaleIp && target.httpPort) {
        list.push({
          url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerUpload}`,
          via: 'direct_tailscale',
          timeoutMs: 5000,
        });
      }
      if (target.lanIp && target.httpPort) {
        list.push({
          url: `http://${target.lanIp}:${target.httpPort}${PATHS.peerUpload}`,
          via: 'direct_lan',
          timeoutMs: 850,
        });
      }
      if (!preferTs && target.tailscaleIp && target.httpPort) {
        list.push({
          url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerUpload}`,
          via: 'direct_tailscale',
          timeoutMs: 5000,
        });
      }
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
    filePath: string;
    sizeBytes: number;
    transferId: string;
    filename: string;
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
      let settled = false;
      let connected = false;

      const fileStream = fs.createReadStream(opts.filePath, { highWaterMark: 256 * 1024 });

      const req = http.request(
        {
          hostname: parsed.hostname,
          port: parsed.port || 80,
          path: `${parsed.pathname}${parsed.search}`,
          method: 'POST',
          agent: this.keepAliveAgent,
          headers: {
            'Content-Type': 'application/octet-stream',
            'Content-Length': String(opts.sizeBytes),
            [HEADERS.token]: opts.authToken,
            [HEADERS.transferId]: opts.transferId,
            [HEADERS.filename]: encodeHeaderFilename(opts.filename),
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.targetId]: opts.targetId,
            [HEADERS.mime]: opts.mime,
            ...(opts.batchHeaders || {}),
          },
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', () => {
            if (settled) return;
            settled = true;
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
        }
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
          socket.on('connect', () => {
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
  ): Promise<{ ok: boolean; via: TransferVia }> {
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    const authToken = this.authTokenFor(target, 'direct_lan');
    const attempts: Array<{ url: string; via: TransferVia; timeoutMs: number }> = [];
    const preferTs = target.route === 'tailscale' || !target.lanIp;
    if (preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerClipboard}`,
        via: 'direct_tailscale',
        timeoutMs: 5000,
      });
    }
    if (target.lanIp && target.httpPort) {
      attempts.push({
        url: `http://${target.lanIp}:${target.httpPort}${PATHS.peerClipboard}`,
        via: 'direct_lan',
        timeoutMs: 850,
      });
    }
    if (!preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${PATHS.peerClipboard}`,
        via: 'direct_tailscale',
        timeoutMs: 5000,
      });
    }

    for (const attempt of attempts) {
      try {
        await this.postBuffer(
          attempt.url,
          payload,
          {
            'Content-Type': 'application/json',
            'Content-Length': String(payload.length),
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
          },
          attempt.timeoutMs,
          attempt.timeoutMs
        );
        return { ok: true, via: attempt.via };
      } catch {
        // Fall through
      }
    }
    return { ok: false, via: 'direct_lan' };
  }

  private async postBatchJson(
    target: DeviceRecord & { route?: string },
    endpointPath: string,
    body: object,
    timeoutMs = 1200
  ): Promise<boolean> {
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    const authToken = this.authTokenFor(target, 'direct_lan');
    const attempts: Array<{ url: string; timeoutMs: number }> = [];
    const preferTs = target.route === 'tailscale' || !target.lanIp;
    const lanTimeoutMs = Math.min(timeoutMs, 850);
    const tsTimeoutMs = Math.max(timeoutMs, 5000);
    if (preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${endpointPath}`,
        timeoutMs: tsTimeoutMs,
      });
    }
    if (target.lanIp && target.httpPort) {
      attempts.push({
        url: `http://${target.lanIp}:${target.httpPort}${endpointPath}`,
        timeoutMs: lanTimeoutMs,
      });
    }
    if (!preferTs && target.tailscaleIp && target.httpPort) {
      attempts.push({
        url: `http://${target.tailscaleIp}:${target.httpPort}${endpointPath}`,
        timeoutMs: tsTimeoutMs,
      });
    }

    for (const attempt of attempts) {
      try {
        await this.postBuffer(
          attempt.url,
          payload,
          {
            'Content-Type': 'application/json',
            'Content-Length': String(payload.length),
            [HEADERS.senderId]: this.config.deviceId,
            [HEADERS.token]: authToken,
          },
          attempt.timeoutMs,
          attempt.timeoutMs
        );
        return true;
      } catch {
        // Try next route
      }
    }
    return false;
  }

  private postBuffer(
    url: string,
    payload: Buffer,
    headers: Record<string, string>,
    timeoutMs = 2000,
    connectTimeoutMs?: number
  ): Promise<void> {
    return new Promise((resolve, reject) => {
      const parsed = new URL(url);
      let settled = false;
      let connected = false;
      const done = (err?: Error) => {
        if (settled) return;
        settled = true;
        if (connectTimer) clearTimeout(connectTimer);
        if (err) reject(err);
        else resolve();
      };

      const req = http.request(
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
        (res) => {
          res.resume();
          if ((res.statusCode || 500) >= 200 && (res.statusCode || 500) < 300) {
            done();
          } else {
            done(new Error(`HTTP ${res.statusCode}`));
          }
        }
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
          socket.once('connect', () => {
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
