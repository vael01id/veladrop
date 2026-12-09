import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import zlib from 'node:zlib';
import {
  app,
  BrowserWindow,
  clipboard,
  dialog,
  globalShortcut,
  ipcMain,
  Menu,
  nativeImage,
  nativeTheme,
  powerMonitor,
  screen,
  shell,
  Tray,
} from 'electron';
import {
  classifyFileCategory,
  detectLocalIps,
  isGenuineLanIp,
  isTailscaleIp,
  loadConfig,
  loadPairedDevices,
  savePairedDevices,
  saveUserPreference,
  type DesktopConfig,
} from './config';
import {
  BleProximityEngine,
  computeDeviceIdHashHex,
  decodeBleBeacon,
  encodeBleBeaconHex,
  type DecodedBleBeacon,
} from './bleProximity';
import { LanDiscovery } from './discovery';
import { createDragIcon, isImageMime } from './mime';
import { PeerProber } from './prober';
import {
  LocalHttpReceiver,
  type IncomingBatchAnnounceEvent,
  type IncomingClipboardImageEvent,
  type IncomingUploadComplete,
  type IncomingUploadProgress,
  type IncomingUploadStart,
} from './receiver';
import { BeamSender, type PeerTlsInfo } from './sender';
import { SignalingClient } from './signaling';
import {
  destroyPinnedHttpsAgents,
  ensureTlsIdentity,
  pinnedHttpsGetJson,
  type TlsIdentity,
} from './tls';
import { createTrayIcon } from './trayIcon';
import { WebDropManager } from './webdrop';
import { Win32Helper } from './win32';
import {
  GUEST_MODE_DURATION_MS,
  HEADERS,
  PATHS,
  PORTS,
  extractSingleHandoffUrl,
  normalizeCertFingerprint,
  type AuthCertResponse,
  type BatchCancelPayload,
  type BleProximityStatus,
  type DemoIngestPreview,
  type DesktopStateSnapshot,
  type DeviceKind,
  type DeviceRecord,
  type EnrichedDevice,
  type GuestRequestPayload,
  type IncomingBatchItemState,
  type IncomingBatchState,
  type IncomingCapsuleState,
  type InteractiveRect,
  type OutgoingBatchState,
  type OutgoingTransferState,
  type OverlayMode,
  type PairedDeviceRecord,
  type PairRequestPayload,
  type PairRespondPayload,
  type PassiveNotice,
  type PeerRoute,
  type PendingGuestRequest,
  type PendingPairRequest,
  type TransferHistoryItem,
  type TransferKind,
  type WsBeamClipboardMessage,
  type WsBeamCompleteMessage,
  type WsBeamPrepareMessage,
  type WsBeamProgressMessage,
} from '../shared/ipc';

const OVERLAY_HEIGHT = 520;
const PROBE_HEIGHT = 68;
const POPOVER_WIDTH = 396;
const POPOVER_HEIGHT = 640;

function parseThemeFlag(argv: string[]): 'dark' | 'light' | null {
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--theme=dark' || arg === '--theme=light') {
      return arg.slice('--theme='.length) as 'dark' | 'light';
    }
    if (arg === '--theme' && (argv[i + 1] === 'dark' || argv[i + 1] === 'light')) {
      return argv[i + 1] as 'dark' | 'light';
    }
  }
  return null;
}

interface HealthProbeResult {
  ok: true;
  rttMs: number;
  deviceId: string;
  name: string;
  service: string;
  lanIp?: string;
  tailscaleIp?: string;
  httpsPort?: number;
  certFingerprint?: string;
}

function httpGetHealth(host: string, port: number, timeoutMs = 2500): Promise<HealthProbeResult | null> {
  return new Promise((resolve) => {
    if (!host || !port) {
      resolve(null);
      return;
    }
    const start = Date.now();
    let settled = false;
    const finish = (val: HealthProbeResult | null) => {
      if (settled) return;
      settled = true;
      resolve(val);
    };

    const req = http.get(
      {
        hostname: host,
        port,
        path: PATHS.health,
        timeout: timeoutMs,
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          if ((res.statusCode || 500) !== 200) {
            finish(null);
            return;
          }
          try {
            const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')) as {
              ok?: boolean;
              deviceId?: string;
              name?: string;
              service?: string;
              lanIp?: string;
              tailscaleIp?: string;
              httpsPort?: number;
              certFingerprint?: string;
            };
            if (!parsed.ok || !parsed.deviceId) {
              finish(null);
              return;
            }
            const parsedFp = normalizeCertFingerprint(parsed.certFingerprint);
            finish({
              ok: true,
              rttMs: Math.max(1, Date.now() - start),
              deviceId: String(parsed.deviceId),
              name: String(parsed.name || parsed.deviceId),
              service: String(parsed.service || ''),
              ...(typeof parsed.lanIp === 'string' ? { lanIp: parsed.lanIp.trim() } : {}),
              ...(typeof parsed.tailscaleIp === 'string'
                ? { tailscaleIp: parsed.tailscaleIp.trim() }
                : {}),
              ...(typeof parsed.httpsPort === 'number' && parsed.httpsPort > 0
                ? { httpsPort: parsed.httpsPort }
                : {}),
              ...(parsedFp ? { certFingerprint: parsedFp } : {}),
            });
          } catch {
            finish(null);
          }
        });
      }
    );

    req.on('timeout', () => {
      req.destroy();
      finish(null);
    });
    req.on('error', () => finish(null));
  });
}

function probeHostPortsParallel(
  host: string,
  ports: number[],
  timeoutMs: number
): Promise<{ health: HealthProbeResult; port: number } | null> {
  if (!host || ports.length === 0) return Promise.resolve(null);
  return new Promise((resolve) => {
    let remaining = ports.length;
    let settled = false;
    for (const port of ports) {
      void httpGetHealth(host, port, timeoutMs).then((health) => {
        if (settled) return;
        if (health) {
          settled = true;
          resolve({ health, port });
          return;
        }
        remaining -= 1;
        if (remaining <= 0) {
          settled = true;
          resolve(null);
        }
      });
    }
  });
}

function httpCheckPairedAuth(
  host: string,
  port: number,
  senderId: string,
  senderName: string,
  token: string,
  timeoutMs = 5000
): Promise<'paired' | 'unpaired' | 'error'> {
  return new Promise((resolve) => {
    if (!host || !port || !token) {
      resolve('unpaired');
      return;
    }
    const payload = Buffer.from(
      JSON.stringify({
        transferId: 'pair-check',
        fromId: senderId,
        fromName: senderName || 'PC',
        text: '',
        passive: true,
      }),
      'utf8'
    );
    let settled = false;
    const finish = (val: 'paired' | 'unpaired' | 'error') => {
      if (settled) return;
      settled = true;
      resolve(val);
    };
    const req = http.request(
      {
        hostname: host,
        port,
        path: PATHS.peerClipboard,
        method: 'POST',
        agent: false,
        headers: {
          Connection: 'close',
          'Content-Type': 'application/json',
          'Content-Length': String(payload.length),
          Authorization: `Bearer ${token}`,
          [HEADERS.senderId]: senderId,
          [HEADERS.token]: token,
        },
        timeout: timeoutMs,
      },
      (res) => {
        res.resume();
        const code = res.statusCode || 500;
        if (code === 401) {
          finish('unpaired');
        } else if (code === 400 || code === 426 || (code >= 200 && code < 300)) {
          finish('paired');
        } else {
          finish('error');
        }
      }
    );
    req.on('timeout', () => {
      req.destroy();
      finish('error');
    });
    req.on('error', () => finish('error'));
    req.end(payload);
  });
}

export function makeDemoThumbnailBase64(width = 160, height = 160): string {
  const crc32 = (buf: Buffer): number => {
    let c = 0xffffffff;
    for (let i = 0; i < buf.length; i += 1) {
      c ^= buf[i];
      for (let k = 0; k < 8; k += 1) c = (c >>> 1) ^ (0xedb88320 & -(c & 1));
    }
    return (c ^ 0xffffffff) >>> 0;
  };
  const chunk = (type: string, data: Buffer): Buffer => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length, 0);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body), 0);
    return Buffer.concat([len, body, crc]);
  };
  const raw = Buffer.alloc((width * 4 + 1) * height);
  for (let y = 0; y < height; y += 1) {
    const row = y * (width * 4 + 1);
    raw[row] = 0;
    const v = y / height;
    for (let x = 0; x < width; x += 1) {
      const idx = row + 1 + x * 4;
      const u = x / width;
      const ridge = 0.62 + 0.09 * Math.sin(u * 5.0) + 0.03 * Math.cos(u * 12.0);
      if (v < ridge) {
        const sun = Math.exp(-((u - 0.68) ** 2 + (v - 0.34) ** 2) * 18);
        raw[idx] = Math.min(255, Math.round(136 + 98 * v + 80 * sun));
        raw[idx + 1] = Math.min(255, Math.round(176 + 56 * v + 52 * sun));
        raw[idx + 2] = Math.min(255, Math.round(238 + 16 * sun));
      } else {
        raw[idx] = Math.round(48 + 30 * (v - ridge));
        raw[idx + 1] = Math.round(68 + 36 * (v - ridge));
        raw[idx + 2] = Math.round(108 + 42 * (v - ridge));
      }
      raw[idx + 3] = 255;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  const png = Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw)),
    chunk('IEND', Buffer.alloc(0)),
  ]);
  return png.toString('base64');
}

function sha256Hex(data: string | Buffer): string {
  return typeof data === 'string'
    ? crypto.createHash('sha256').update(data, 'utf8').digest('hex')
    : crypto.createHash('sha256').update(data).digest('hex');
}

async function httpsGetPinnedHealth(
  host: string,
  httpsPort: number,
  expectedFingerprint: string,
  timeoutMs = 2500
): Promise<HealthProbeResult | null> {
  if (!host || !httpsPort || !expectedFingerprint) return null;
  const start = Date.now();
  try {
    const res = await pinnedHttpsGetJson<{
      ok?: boolean;
      deviceId?: string;
      name?: string;
      service?: string;
      lanIp?: string;
      tailscaleIp?: string;
      httpsPort?: number;
      certFingerprint?: string;
    }>(host, httpsPort, PATHS.health, expectedFingerprint, {}, timeoutMs);
    const parsed = res.data;
    if (res.status !== 200 || !parsed?.ok || !parsed.deviceId) return null;
    const parsedFp = normalizeCertFingerprint(parsed.certFingerprint);
    return {
      ok: true,
      rttMs: Math.max(1, Date.now() - start),
      deviceId: String(parsed.deviceId),
      name: String(parsed.name || parsed.deviceId),
      service: String(parsed.service || ''),
      ...(typeof parsed.lanIp === 'string' ? { lanIp: parsed.lanIp.trim() } : {}),
      ...(typeof parsed.tailscaleIp === 'string' ? { tailscaleIp: parsed.tailscaleIp.trim() } : {}),
      ...(typeof parsed.httpsPort === 'number' && parsed.httpsPort > 0
        ? { httpsPort: parsed.httpsPort }
        : { httpsPort }),
      ...(parsedFp ? { certFingerprint: parsedFp } : { certFingerprint: expectedFingerprint }),
    };
  } catch {
    return null;
  }
}

function httpGetAuthCert(
  host: string,
  port: number,
  selfDeviceId: string,
  sharedSecret: string,
  timeoutMs = 2500
): Promise<AuthCertResponse | null> {
  return new Promise((resolve) => {
    if (!host || !port || !sharedSecret) {
      resolve(null);
      return;
    }
    let settled = false;
    const finish = (val: AuthCertResponse | null) => {
      if (settled) return;
      settled = true;
      resolve(val);
    };
    const req = http.get(
      {
        hostname: host,
        port,
        path: PATHS.authCert,
        timeout: timeoutMs,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [HEADERS.token]: sharedSecret,
          [HEADERS.senderId]: selfDeviceId,
        },
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          if ((res.statusCode || 500) !== 200) {
            finish(null);
            return;
          }
          try {
            const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')) as Partial<AuthCertResponse>;
            const fp = normalizeCertFingerprint(parsed.certFingerprint);
            if (!parsed.ok || !parsed.deviceId || !parsed.httpsPort || !fp) {
              finish(null);
              return;
            }
            finish({
              ok: true,
              deviceId: String(parsed.deviceId),
              httpsPort: Number(parsed.httpsPort),
              certFingerprint: fp,
            });
          } catch {
            finish(null);
          }
        });
        res.on('error', () => finish(null));
      }
    );
    req.on('timeout', () => {
      req.destroy();
      finish(null);
    });
    req.on('error', () => finish(null));
  });
}

function generateSixDigitCode(): string {
  const n = crypto.randomInt(100000, 1000000);
  const s = String(n);
  return `${s.slice(0, 3)}-${s.slice(3)}`;
}

interface InternalPairPending {
  request: PendingPairRequest;
  secret: string;
  preferredRoute?: 'lan' | 'tailscale';
}

class VelaApp {
  private config: DesktopConfig;
  private tlsIdentity: TlsIdentity;
  private win32 = new Win32Helper();
  private discovery: LanDiscovery;
  private signaling: SignalingClient;
  private receiver: LocalHttpReceiver;
  private sender: BeamSender;
  private prober = new PeerProber();
  private tlsUpgradeInFlight = new Map<string, Promise<PeerTlsInfo | null>>();

  private overlayWin: BrowserWindow | null = null;
  private popoverWin: BrowserWindow | null = null;
  private tray: Tray | null = null;

  private pairedMap = new Map<string, PairedDeviceRecord>();
  private discoveredPeers = new Map<string, DeviceRecord>();
  private signalingPeers = new Map<string, DeviceRecord>();
  private httpReachablePeers = new Map<
    string,
    { online: boolean; route: PeerRoute; rttMs: number; name?: string; tsIp?: string; lastChecked: number }
  >();
  private rawDevices: DeviceRecord[] = [];
  private enrichedDevices: EnrichedDevice[] = [];
  private activeTargetId: string | null = null;

  private pendingPair: InternalPairPending | null = null;
  private pendingPairTimer: NodeJS.Timeout | null = null;

  private webDrop: WebDropManager;
  private guestModeExpiresAt: number | null = null;
  private guestModeTimer: NodeJS.Timeout | null = null;
  private pendingGuest: {
    request: PendingGuestRequest;
    resolve: (accepted: boolean) => void;
    timer: NodeJS.Timeout;
  } | null = null;

  private activeIncoming: IncomingCapsuleState | null = null;
  private activeIncomingBatch: IncomingBatchState | null = null;
  private activeOutgoing: OutgoingTransferState | null = null;
  private activeOutgoingBatch: OutgoingBatchState | null = null;
  private batchPeelTimers = new Map<string, NodeJS.Timeout>();
  private batchSpeedSamples: Array<{ ts: number; bytes: number }> = [];
  private batchSavedDirs = new Set<string>();
  private lastBatchProgressBroadcast = 0;
  private passiveNotice: PassiveNotice | null = null;
  private passiveNoticeTimer: NodeJS.Timeout | null = null;
  private demoIngest: DemoIngestPreview | null = null;

  private history: TransferHistoryItem[] = [];
  private overlayMode: OverlayMode = 'idle';
  private themeOverride: 'dark' | 'light' | null = parseThemeFlag(process.argv);
  private isDarkTheme = this.themeOverride
    ? this.themeOverride === 'dark'
    : nativeTheme.shouldUseDarkColors;
  private captureBackdrop = false;
  private onNativeThemeUpdated = () => {
    if (
      this.captureBackdrop ||
      this.themeOverride ||
      process.argv.includes('--capture-popover')
    ) {
      return;
    }
    this.isDarkTheme = nativeTheme.shouldUseDarkColors;
    this.updateTrayMenu();
    this.broadcastState();
  };
  private dragArmed = false;
  private armDisarmTimer: NodeJS.Timeout | null = null;
  private portalOpenedByDrag = false;
  private dragLeaveTimer: NodeJS.Timeout | null = null;
  private overlayHideTimer: NodeJS.Timeout | null = null;
  private clipboardDebounceTimer: NodeJS.Timeout | null = null;

  // Authoritative main-process 25ms cursor hit-tester & incoming auto-dismiss timer
  private interactiveRects: InteractiveRect[] = [];
  private hitTestTimer: NodeJS.Timeout | null = null;
  private lastOverlayClickable = false;
  private cursorOverCard = false;
  private incomingClosing = false;
  private incomingAutoDismissMs = 4000;
  private incomingDismissTimer: NodeJS.Timeout | null = null;
  private incomingCloseFinalizeTimer: NodeJS.Timeout | null = null;
  private incomingDismissRemainingMs = 0;
  private incomingDismissStartedAt = 0;

  // Passive 2-way clipboard sync state (400ms poll + 1.8s echo guard)
  private autoClipboardSync: boolean;
  private autoOpenReceived: boolean;
  private sortByCategory: boolean;
  private bleProximityEnabled: boolean;
  private bleStatus: BleProximityStatus = 'unavailable';
  private bleStatusDetail = '';
  private bleEngine: BleProximityEngine;
  private bleNonce = crypto.randomBytes(2).readUInt16BE(0);
  private bleAdvertiseHex = '';
  private proximityLockedDeviceId: string | null = null;
  private proximityLockClearTimer: NodeJS.Timeout | null = null;
  private blePruneTimer: NodeJS.Timeout | null = null;
  private startOnLogin: boolean;
  private clipboardPollTimer: NodeJS.Timeout | null = null;
  private lastObservedClipHash = '';
  private lastIncomingClipHash = '';
  private lastIncomingClipAt = 0;
  private lastObservedClipBitmapHash = '';
  private lastObservedClipImageHash = '';
  private recentClipImageHashes = new Map<string, number>();
  private seenClipboardIds = new Set<string>();
  private sentTransferIds = new Set<string>();
  private isShuttingDown = false;
  private screenMetricsBound = false;

  private completedTransferIds = new Set<string>();
  private demoSwipeX?: number;
  private demoMinimized?: boolean;

  private dialogOpen = false;
  private probeTimer: NodeJS.Timeout | null = null;
  private reachabilityTimer: NodeJS.Timeout | null = null;
  private ipWatchTimer: NodeJS.Timeout | null = null;
  private wakeReconnectDebounce: NodeJS.Timeout | null = null;
  private onSystemWake = () => {
    this.handleNetworkOrWakeChange('power');
  };

  constructor() {
    this.config = loadConfig();
    this.tlsIdentity = ensureTlsIdentity(
      this.config.tlsCertPath,
      this.config.tlsKeyPath,
      this.config.deviceId
    );
    this.autoClipboardSync = this.config.autoClipboardSync;
    this.autoOpenReceived = this.config.autoOpenReceived;
    this.sortByCategory = this.config.sortByCategory;
    this.bleProximityEnabled = this.config.bleProximityEnabled;
    this.bleEngine = new BleProximityEngine({ selfDeviceId: this.config.deviceId });
    this.startOnLogin = this.config.startOnLogin;
    this.activeTargetId = this.config.activeTargetId;

    const loadedPaired = loadPairedDevices(this.config.pairedPath).sort(
      (a, b) => (b.pairedAt || 0) - (a.pairedAt || 0)
    );
    let prunedOnLoad = false;
    for (const p of loadedPaired) {
      let dupOfExisting = false;
      for (const kept of this.pairedMap.values()) {
        if (this.isDuplicatePairedRecord(kept, p)) {
          dupOfExisting = true;
          prunedOnLoad = true;
          if (this.activeTargetId === p.deviceId) {
            this.activeTargetId = kept.deviceId;
          }
          break;
        }
      }
      if (!dupOfExisting) {
        this.pairedMap.set(p.deviceId, p);
      }
    }
    if (prunedOnLoad) {
      savePairedDevices(this.config.pairedPath, Array.from(this.pairedMap.values()));
      if (this.activeTargetId) {
        saveUserPreference(this.config.configPath, { activeTargetId: this.activeTargetId });
      }
    }

    this.webDrop = new WebDropManager(() => this.broadcastState());
    this.discovery = new LanDiscovery(
      this.config,
      this.tlsIdentity.certFingerprint,
      () => this.getGuestStatus()
    );
    this.signaling = new SignalingClient(this.config);
    this.receiver = new LocalHttpReceiver(
      this.config,
      this.tlsIdentity,
      (senderId) => this.pairedMap.get(senderId) ?? null,
      (token) => this.findPairedByToken(token),
      () => this.sortByCategory,
      this.webDrop,
      {
        getGuestStatus: () => this.getGuestStatus(),
        onGuestRequest: (req) => this.handleIncomingGuestRequest(req),
      }
    );
    this.sender = new BeamSender(
      this.config,
      this.signaling,
      (deviceId) => this.pairedMap.get(deviceId)?.sharedSecret ?? null,
      (outState) => {
        if (outState?.transferId) {
          this.sentTransferIds.add(outState.transferId);
          if (this.sentTransferIds.size > 100) {
            const first = this.sentTransferIds.values().next().value;
            if (first) this.sentTransferIds.delete(first);
          }
        }
        this.activeOutgoing = outState;
        this.syncHitTester();
        this.broadcastState();
      },
      (batchState) => {
        this.activeOutgoingBatch = batchState;
        this.syncHitTester();
        this.broadcastState();
      },
      (entry) => {
        this.pushHistory({
          id: entry.id,
          direction: 'out',
          peerId: entry.peer.deviceId,
          peerName: entry.peer.name,
          kind: entry.kind,
          filename: entry.filename,
          sizeBytes: entry.sizeBytes,
          via: entry.via,
          savedPath: entry.savedPath,
          savedFolder: entry.savedFolder,
          textPreview: entry.textPreview,
          thumbBase64: entry.thumbBase64,
          ok: entry.ok,
          error: entry.error,
          timestamp: Date.now(),
        });
      },
      (deviceId) => this.resolvePeerTls(deviceId),
      (target) => this.ensurePeerTlsPin(target)
    );

    this.rebuildDeviceList(false);
  }

  private findPairedByToken(providedToken: string): PairedDeviceRecord | null {
    if (!providedToken) return null;
    const providedBuf = Buffer.from(providedToken, 'utf8');
    for (const peer of this.pairedMap.values()) {
      if (!peer.sharedSecret) continue;
      const secretBuf = Buffer.from(peer.sharedSecret, 'utf8');
      if (secretBuf.length === providedBuf.length && crypto.timingSafeEqual(secretBuf, providedBuf)) {
        return peer;
      }
    }
    return null;
  }

  private resolvePeerTls(deviceId: string): PeerTlsInfo | null {
    const peer = this.pairedMap.get(deviceId);
    const fp = normalizeCertFingerprint(peer?.certFingerprint);
    if (!peer || !fp) return null;
    return {
      httpsPort: peer.httpsPort || peer.httpPort + PORTS.httpsPortOffset,
      certFingerprint: fp,
    };
  }

  private async ensurePeerTlsPin(
    target: DeviceRecord & { route?: string }
  ): Promise<PeerTlsInfo | null> {
    const existing = this.resolvePeerTls(target.deviceId);
    if (existing) return existing;

    const inflight = this.tlsUpgradeInFlight.get(target.deviceId);
    if (inflight) return inflight;

    const job = (async (): Promise<PeerTlsInfo | null> => {
      const paired = this.pairedMap.get(target.deviceId);
      if (!paired || !paired.sharedSecret) return null;
      const httpPort = paired.httpPort || target.httpPort || PORTS.android;
      const preferTs = target.route === 'tailscale' || !paired.lanIp;
      const candidateHosts = Array.from(
        new Set(
          (preferTs
            ? [paired.tailscaleIp || target.tailscaleIp, paired.lanIp || target.lanIp]
            : [paired.lanIp || target.lanIp, paired.tailscaleIp || target.tailscaleIp]
          ).filter((h): h is string => Boolean(h))
        )
      );

      for (const host of candidateHosts) {
        const timeoutMs = isTailscaleIp(host) ? 4000 : 1200;
        const authCert = await httpGetAuthCert(
          host,
          httpPort,
          this.config.deviceId,
          paired.sharedSecret,
          timeoutMs
        );
        if (!authCert || authCert.deviceId !== paired.deviceId) continue;
        const fp = normalizeCertFingerprint(authCert.certFingerprint);
        if (!fp) continue;
        const httpsPort = authCert.httpsPort || httpPort + PORTS.httpsPortOffset;

        // Cryptographically verify peer HTTPS server owns this exact cert before pinning
        const verified = await httpsGetPinnedHealth(host, httpsPort, fp, timeoutMs);
        if (!verified || verified.deviceId !== paired.deviceId) continue;

        paired.certFingerprint = fp;
        paired.httpsPort = httpsPort;
        this.persistPaired();
        this.prober.clearCache();
        this.rebuildDeviceList(true);
        console.log(
          `[Vela] Locked TLS pin for ${paired.name} (${paired.deviceId}) on :${httpsPort}`
        );
        return { httpsPort, certFingerprint: fp };
      }
      return null;
    })();

    this.tlsUpgradeInFlight.set(target.deviceId, job);
    try {
      return await job;
    } finally {
      if (this.tlsUpgradeInFlight.get(target.deviceId) === job) {
        this.tlsUpgradeInFlight.delete(target.deviceId);
      }
    }
  }

  private getGuestStatus(): { active: boolean; expiresInSec: number } {
    if (this.guestModeExpiresAt === null) return { active: false, expiresInSec: 0 };
    const remainingMs = this.guestModeExpiresAt - Date.now();
    if (remainingMs <= 0) {
      this.setGuestMode(false);
      return { active: false, expiresInSec: 0 };
    }
    return { active: true, expiresInSec: Math.ceil(remainingMs / 1000) };
  }

  private setGuestMode(enabled: boolean): { active: boolean; expiresAt: number | null } {
    if (this.guestModeTimer) {
      clearTimeout(this.guestModeTimer);
      this.guestModeTimer = null;
    }
    if (enabled) {
      this.guestModeExpiresAt = Date.now() + GUEST_MODE_DURATION_MS;
      this.guestModeTimer = setTimeout(() => {
        this.guestModeTimer = null;
        this.guestModeExpiresAt = null;
        this.resolvePendingGuest(false);
        this.broadcastState();
      }, GUEST_MODE_DURATION_MS);
    } else {
      this.guestModeExpiresAt = null;
      this.resolvePendingGuest(false);
    }
    if (!process.argv.includes('--capture-popover') && !process.argv.includes('--capture-only')) {
      this.discovery.scanNow();
    }
    this.broadcastState();
    return { active: this.guestModeExpiresAt !== null, expiresAt: this.guestModeExpiresAt };
  }

  private resolvePendingGuest(accepted: boolean, expectedRequestId?: string): boolean {
    const cur = this.pendingGuest;
    if (!cur) return false;
    if (expectedRequestId && cur.request.requestId !== expectedRequestId) return false;
    clearTimeout(cur.timer);
    this.pendingGuest = null;
    cur.resolve(accepted);
    this.syncHitTester();
    this.broadcastState();
    return true;
  }

  private handleIncomingGuestRequest(req: GuestRequestPayload): Promise<boolean> {
    if (!this.getGuestStatus().active) return Promise.resolve(false);
    if (this.pendingGuest) {
      this.resolvePendingGuest(false);
    }
    return new Promise<boolean>((resolve) => {
      const requestId = crypto.randomUUID();
      const pending: PendingGuestRequest = {
        requestId,
        transferId: req.transferId,
        fromDeviceId: req.fromDeviceId,
        fromName: req.fromName,
        fromPlatform: String(req.fromPlatform || 'device'),
        fileName: req.fileName,
        fileSize: req.fileSize,
        mimeType: req.mimeType || 'application/octet-stream',
        createdAt: Date.now(),
      };
      const timer = setTimeout(() => {
        this.resolvePendingGuest(false, requestId);
      }, 45_000);
      this.pendingGuest = { request: pending, resolve, timer };
      const overlay = this.ensureOverlayWindow();
      if (!overlay.isDestroyed()) {
        this.repositionOverlay();
        this.showOverlaySafely(overlay);
      }
      this.syncHitTester();
      this.broadcastState();
    });
  }

  private buildSelfRecord(): DeviceRecord {
    return {
      deviceId: this.config.deviceId,
      name: this.config.name,
      kind: 'pc',
      online: true,
      paired: false,
      lanIp: this.config.lanIp,
      tailscaleIp: this.config.tailscaleIp,
      httpPort: this.config.httpPort,
      httpsPort: this.config.httpsPort,
      certFingerprint: this.tlsIdentity.certFingerprint,
      rttMs: 0,
      lastSeen: Date.now(),
      accentColor: this.config.accentColor,
    };
  }

  private isDuplicatePairedRecord(a: PairedDeviceRecord, b: PairedDeviceRecord): boolean {
    if (a.deviceId === b.deviceId) return false;
    const tsA = (a.tailscaleIp || '').trim();
    const tsB = (b.tailscaleIp || '').trim();
    if (tsA && tsB && tsA === tsB) return true;
    const nameA = (a.name || '').trim();
    const nameB = (b.name || '').trim();
    const lanA = (a.lanIp || '').trim();
    const lanB = (b.lanIp || '').trim();
    return Boolean(
      nameA && nameB && nameA === nameB && lanA && lanB && lanA === lanB && a.httpPort === b.httpPort
    );
  }

  private pruneDuplicatePairedPeers(keeper: PairedDeviceRecord): boolean {
    let removed = false;
    for (const [id, other] of Array.from(this.pairedMap.entries())) {
      if (this.isDuplicatePairedRecord(keeper, other)) {
        this.pairedMap.delete(id);
        this.httpReachablePeers.delete(id);
        if (this.activeTargetId === id) {
          this.activeTargetId = keeper.deviceId;
        }
        removed = true;
      }
    }
    if (removed) {
      this.prober.clearCache();
    }
    return removed;
  }

  private upsertPairedDevice(record: PairedDeviceRecord): void {
    this.pruneDuplicatePairedPeers(record);
    this.pairedMap.set(record.deviceId, record);
    this.persistPaired();
  }

  private persistPaired(): void {
    savePairedDevices(this.config.pairedPath, Array.from(this.pairedMap.values()));
    this.syncBleAdvertising(false);
  }

  private rebuildDeviceList(emit = true): void {
    const merged = new Map<string, DeviceRecord>();
    merged.set(this.config.deviceId, this.buildSelfRecord());

    // 1. All persisted paired devices (offline by default until beacon/signaling confirms online)
    for (const paired of this.pairedMap.values()) {
      merged.set(paired.deviceId, {
        deviceId: paired.deviceId,
        name: paired.name,
        kind: paired.kind,
        online: false,
        paired: true,
        lanIp: paired.lanIp,
        tailscaleIp: paired.tailscaleIp,
        httpPort: paired.httpPort,
        ...(paired.httpsPort ? { httpsPort: paired.httpsPort } : {}),
        ...(paired.certFingerprint ? { certFingerprint: paired.certFingerprint } : {}),
        rttMs: null,
        lastSeen: paired.pairedAt,
        accentColor: paired.accentColor,
      });
    }

    // 2. Overlay live signaling peers (optional custom server)
    for (const dev of this.signalingPeers.values()) {
      if (dev.deviceId === this.config.deviceId) continue;
      const pairedRec = this.pairedMap.get(dev.deviceId);
      const isPaired = Boolean(pairedRec);
      const prev = merged.get(dev.deviceId);
      merged.set(dev.deviceId, {
        ...dev,
        paired: isPaired,
        lanIp: dev.lanIp || prev?.lanIp || '',
        tailscaleIp: dev.tailscaleIp || prev?.tailscaleIp || '',
        ...(pairedRec?.httpsPort ? { httpsPort: pairedRec.httpsPort } : {}),
        ...(pairedRec?.certFingerprint ? { certFingerprint: pairedRec.certFingerprint } : {}),
      });
    }

    // 3. Overlay live UDP LAN auto-discovered peers (always freshest LAN IP/port)
    let pairedMetadataChanged = false;
    for (const dev of this.discoveredPeers.values()) {
      if (dev.deviceId === this.config.deviceId) continue;
      const pairedRec = this.pairedMap.get(dev.deviceId);
      const isPaired = Boolean(pairedRec);
      if (pairedRec) {
        if (
          pairedRec.lanIp !== dev.lanIp ||
          pairedRec.httpPort !== dev.httpPort ||
          pairedRec.name !== dev.name ||
          (dev.tailscaleIp && pairedRec.tailscaleIp !== dev.tailscaleIp)
        ) {
          pairedRec.lanIp = dev.lanIp;
          pairedRec.httpPort = dev.httpPort;
          pairedRec.name = dev.name;
          if (dev.tailscaleIp) pairedRec.tailscaleIp = dev.tailscaleIp;
          pairedMetadataChanged = true;
        }
      }
      merged.set(dev.deviceId, {
        ...dev,
        online: true,
        paired: isPaired,
        // Never allow unauthenticated UDP beacons to overwrite a pinned certFingerprint!
        ...(pairedRec
          ? {
              httpsPort: pairedRec.httpsPort,
              certFingerprint: pairedRec.certFingerprint,
            }
          : {}),
      });
    }
    if (pairedMetadataChanged) {
      this.persistPaired();
    }

    // 4. Overlay HTTP /health reachability for Tailscale / manual-IP paired peers (including when stale LAN entry exists)
    for (const [peerId, reach] of this.httpReachablePeers.entries()) {
      const existing = merged.get(peerId);
      if (!existing || !existing.paired || !reach.online) continue;
      if (this.discoveredPeers.has(peerId)) {
        const prevEnriched = this.enrichedDevices.find((d) => d.deviceId === peerId);
        if (prevEnriched?.online && prevEnriched.route === 'lan') continue;
      }
      merged.set(peerId, {
        ...existing,
        name: reach.name || existing.name,
        tailscaleIp: reach.tsIp || existing.tailscaleIp,
        online: true,
        rttMs: reach.rttMs,
        lastSeen: reach.lastChecked,
      });
    }

    // Ensure activeTargetId points to a valid paired device if available
    if (this.activeTargetId && !this.pairedMap.has(this.activeTargetId)) {
      this.activeTargetId = null;
    }
    if (!this.activeTargetId) {
      const firstOnlinePaired = Array.from(merged.values()).find(
        (d) => d.paired && d.online && d.deviceId !== this.config.deviceId
      );
      const firstPaired = Array.from(merged.values()).find(
        (d) => d.paired && d.deviceId !== this.config.deviceId
      );
      this.activeTargetId = firstOnlinePaired?.deviceId ?? firstPaired?.deviceId ?? null;
    }

    this.rawDevices = Array.from(merged.values());
    this.enrichedDevices = this.prober.enrichCached(this.rawDevices, this.config.deviceId).map((dev) => {
      if (this.discoveredPeers.has(dev.deviceId) && dev.online && dev.route === 'lan') return dev;
      const reach = this.httpReachablePeers.get(dev.deviceId);
      if (reach?.online) {
        return { ...dev, online: true, route: reach.route, probeRttMs: reach.rttMs, rttMs: reach.rttMs };
      }
      return dev;
    });
    if (emit) {
      this.updateTrayMenu();
      this.broadcastState();
    }
  }

  public async start(): Promise<void> {
    const captureOnly = process.argv.includes('--capture-only');
    const capturePopover = process.argv.includes('--capture-popover');
    const captureIdx = process.argv.indexOf('--capture-dir');
    const captureDir = captureIdx >= 0 ? process.argv[captureIdx + 1] : undefined;

    this.wireNetworkEvents();
    this.wireIpc();
    nativeTheme.on('updated', this.onNativeThemeUpdated);

    if (capturePopover && captureDir) {
      this.themeOverride = null;
      this.isDarkTheme = true;
      const selfRec: DeviceRecord = {
        ...this.buildSelfRecord(),
        name: 'Workstation PC',
        lanIp: '192.168.1.24',
        tailscaleIp: '100.64.0.10',
      };
      const demoPhone: DeviceRecord = {
        deviceId: 'demo-phone',
        name: 'Android Phone',
        kind: 'phone',
        online: true,
        paired: true,
        lanIp: '192.168.1.42',
        tailscaleIp: '100.64.0.18',
        httpPort: PORTS.android,
        rttMs: 4,
        lastSeen: Date.now(),
        accentColor: '#BAE6FD',
      };
      const demoTablet: DeviceRecord = {
        deviceId: 'demo-tablet',
        name: 'Tablet Pro',
        kind: 'pc',
        online: true,
        paired: true,
        lanIp: '',
        tailscaleIp: '100.64.0.22',
        httpPort: PORTS.desktop,
        rttMs: 18,
        lastSeen: Date.now(),
        accentColor: '#BAE6FD',
      };
      const demoNearby: DeviceRecord = {
        deviceId: 'demo-nearby',
        name: 'Studio Laptop',
        kind: 'pc',
        online: true,
        paired: false,
        lanIp: '192.168.1.58',
        tailscaleIp: '',
        httpPort: PORTS.desktop,
        rttMs: 7,
        lastSeen: Date.now(),
        accentColor: '#BAE6FD',
      };
      this.rawDevices = [selfRec, demoPhone, demoTablet, demoNearby];
      this.activeTargetId = demoPhone.deviceId;
      this.proximityLockedDeviceId = demoPhone.deviceId;
      this.bleProximityEnabled = true;
      this.bleStatus = 'available';
      this.autoClipboardSync = true;
      this.autoOpenReceived = false;
      this.sortByCategory = true;
      this.startOnLogin = false;
      this.enrichedDevices = [
        { ...selfRec, route: 'lan', probeRttMs: 0 },
        { ...demoPhone, route: 'lan', probeRttMs: 4 },
        { ...demoTablet, route: 'tailscale', probeRttMs: 18 },
        { ...demoNearby, route: 'lan', probeRttMs: 7 },
      ];
      const thumbB64 = makeDemoThumbnailBase64(160, 160);
      this.history = [
        {
          id: 'cap-hist-1',
          direction: 'in',
          peerId: demoPhone.deviceId,
          peerName: demoPhone.name,
          kind: 'image',
          filename: 'Celestial_Dawn_042.png',
          sizeBytes: 3_420_000,
          via: 'direct_lan',
          savedPath: path.join(this.config.dropDir, 'Images', 'Celestial_Dawn_042.png'),
          savedFolder: 'Images',
          thumbBase64: thumbB64,
          ok: true,
          timestamp: Date.now() - 120_000,
        },
        {
          id: 'cap-hist-2',
          direction: 'in',
          peerId: demoPhone.deviceId,
          peerName: demoPhone.name,
          kind: 'clipboard',
          filename: 'https://vela.local/share/design-tokens',
          textPreview: 'https://vela.local/share/design-tokens',
          sizeBytes: 38,
          via: 'direct_lan',
          ok: true,
          timestamp: Date.now() - 480_000,
        },
        {
          id: 'cap-hist-3',
          direction: 'out',
          peerId: demoTablet.deviceId,
          peerName: demoTablet.name,
          kind: 'file',
          filename: 'Launch_Cut_60fps.mp4',
          sizeBytes: 48_600_000,
          via: 'direct_tailscale',
          savedPath: path.join(this.config.dropDir, 'Videos', 'Launch_Cut_60fps.mp4'),
          savedFolder: 'Videos',
          ok: true,
          timestamp: Date.now() - 1_500_000,
        },
      ];
      this.createPopoverWindow();
      setTimeout(() => void this.runPopoverCaptureSequence(captureDir), 900);
      return;
    }

    if (captureOnly && captureDir) {
      // Isolated UI capture mode with realistic dark desktop backdrop & paired demo peers
      this.isDarkTheme = true;
      this.captureBackdrop = true;
      const demoPeer: DeviceRecord = {
        deviceId: 'demo-phone',
        name: 'Android Phone',
        kind: 'phone',
        online: true,
        paired: true,
        lanIp: '127.0.0.1',
        tailscaleIp: '',
        httpPort: 3103,
        rttMs: 4,
        lastSeen: Date.now(),
        accentColor: '#BAE6FD',
      };
      const demoPeer2: DeviceRecord = {
        deviceId: 'demo-tablet',
        name: 'MatePad Pro',
        kind: 'pc',
        online: true,
        paired: true,
        lanIp: '127.0.0.2',
        tailscaleIp: '',
        httpPort: 3102,
        rttMs: 6,
        lastSeen: Date.now(),
        accentColor: '#BAE6FD',
      };
      this.rawDevices = [this.buildSelfRecord(), demoPeer, demoPeer2];
      this.activeTargetId = demoPeer.deviceId;
      this.enrichedDevices = this.rawDevices.map((d) => ({
        ...d,
        route: 'lan',
        probeRttMs: d.rttMs,
      }));
      this.createWindows();
      setTimeout(() => void this.runCaptureSequence(captureDir, true), 1100);
      return;
    }

    await this.receiver.start().catch((err) => {
      console.error('[Vela] Receiver failed to bind port', this.config.httpPort, err);
    });

    this.createWindows();
    this.createTray();
    this.registerShortcuts();
    if (this.startOnLogin) {
      this.applyLoginItemSetting(true);
    }
    this.startPassiveClipboardSync();
    this.startWin32DragWatcher();
    this.discovery.start();
    this.signaling.start();

    this.probeTimer = setInterval(() => {
      void this.refreshProbes();
    }, 10000);
    void this.refreshProbes();

    this.reachabilityTimer = setInterval(() => {
      void this.pollManualPeersReachability();
    }, 8000);
    setTimeout(() => void this.pollManualPeersReachability(), 1500);

    // Instant wake-from-sleep / unlock-screen / local IP change reconnect (<1s instead of 8-10s)
    powerMonitor.on('resume', this.onSystemWake);
    powerMonitor.on('unlock-screen', this.onSystemWake);
    this.ipWatchTimer = setInterval(() => {
      const live = detectLocalIps();
      if (live.lanIp !== this.config.lanIp || live.tailscaleIp !== this.config.tailscaleIp) {
        this.handleNetworkOrWakeChange('ip-change');
      }
    }, 3000);

    if (process.argv.includes('--show-portal')) {
      setTimeout(() => this.openPortal('manual'), 600);
    } else if (process.argv.includes('--show-popover') || process.argv.includes('--show-radar')) {
      setTimeout(() => this.showPopover(true), 600);
    }

    if (captureDir) {
      setTimeout(() => void this.runCaptureSequence(captureDir, false), 1600);
    }
  }

  private async runCaptureSequence(outDir: string, includeIncomingAndQuit: boolean): Promise<void> {
    try {
      fs.mkdirSync(outDir, { recursive: true });
      const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
      const waitUntil = (t0: number, targetMs: number) =>
        wait(Math.max(0, targetMs - (Date.now() - t0)));
      const snap = async (filename: string) => {
        if (!this.overlayWin || this.overlayWin.isDestroyed()) return;
        const img = await this.overlayWin.webContents.capturePage();
        fs.writeFileSync(path.join(outDir, filename), img.toPNG());
        console.log(`[Vela] Captured ${filename}`);
      };

      if (includeIncomingAndQuit) {
        // v11 Phase A 4-Frame Proof Suite over dark backdrop:
        // gl.POINTS 26 stardust motes + Calm 3-Beat Outgoing Completion Portal Swallow
        this.activeIncoming = null;
        this.activeIncomingBatch = null;
        this.activeOutgoing = null;
        this.activeOutgoingBatch = null;
        this.demoSwipeX = undefined;

        // 1. Open Celestial Dome proving 2nd WebGL2 gl.POINTS pass (26 stardust motes + early-out dome)
        this.openPortal('manual');
        await wait(880);
        await snap('v11-pc-stardust-points.png');

        // Smoothly close portal & settle renderer before starting 3-beat outgoing swallow sequence
        this.closePortal();
        await wait(620);

        // 2. Drive real production 100% Complete "Sent" pill -> 1000ms hold -> Beat 1 (0-240ms) -> Beat 2 (240-580ms) -> Beat 3 (580-880ms)
        const now = Date.now();
        this.activeOutgoingBatch = {
          batchId: 'qa-out-v11',
          toId: 'demo-phone',
          toName: 'Android Phone',
          via: 'direct_lan',
          totalFiles: 5,
          totalBytes: 26_400_000,
          sentBytes: 26_400_000,
          pct: 100,
          speedMBps: 0,
          currentIndex: 4,
          currentFilename: 'IMG_4092_Studio.ARW',
          completedCount: 5,
          status: 'complete',
          startedAt: now - 1600,
          completedAt: now,
        };
        const tOut = Date.now();
        this.syncHitTester();
        this.broadcastState();

        // Beat 1 (1000..1240ms): Celestial Portal open above steady "Sent" pill (pearl checkmark at top: 86px)
        await waitUntil(tOut, 1215);
        await snap('v11-pc-outgoing-beat1-portal.png');

        // Beat 2 (1240..1580ms): "Sent" pill funneling UP via WebGL2 S-curve Genie into surging open dome
        await waitUntil(tOut, 1455);
        await snap('v11-pc-outgoing-beat2-swallow.png');

        // Beat 3 (1580..1880ms): Pill completely swallowed & gone, Celestial Portal dome smoothly collapsing
        await waitUntil(tOut, 1710);
        await snap('v11-pc-outgoing-beat3-collapse.png');

        // v12 Proof Capture: Left-of-center 26px Celestial Perimeter Pill (clockwise 12-o'clock stroke + closed dome!)
        const thumbB64 = makeDemoThumbnailBase64(160, 160);
        this.activeIncoming = null;
        this.activeOutgoing = null;
        this.activeOutgoingBatch = null;
        this.demoSwipeX = undefined;
        this.demoMinimized = true;
        this.incomingClosing = false;
        this.activeIncomingBatch = {
          batchId: 'qa-batch-v12-pill',
          fromId: 'demo-phone',
          fromName: 'Android Phone',
          via: 'direct_lan',
          totalFiles: 5,
          totalBytes: 26_400_000,
          receivedBytes: 12_672_000,
          pct: 48,
          speedMBps: 24.5,
          currentIndex: 1,
          completedCount: 1,
          failedCount: 0,
          saveDir: this.config.dropDir,
          status: 'receiving',
          startedAt: Date.now() - 4000,
          items: [
            {
              index: 0,
              transferId: 'qa-b12-0',
              filename: 'IMG_20261208_Dawn.png',
              mime: 'image/png',
              kind: 'image',
              sizeBytes: 4_200_000,
              receivedBytes: 4_200_000,
              pct: 100,
              thumbBase64: thumbB64,
              status: 'complete',
            },
            {
              index: 1,
              transferId: 'qa-b12-1',
              filename: 'IMG_4092_Studio.ARW',
              mime: 'image/x-sony-arw',
              kind: 'image',
              sizeBytes: 8_450_000,
              receivedBytes: 5_239_000,
              pct: 62,
              thumbBase64: thumbB64,
              status: 'receiving',
            },
            {
              index: 2,
              transferId: 'qa-b12-2',
              filename: 'Clip_042_4K60.mts',
              mime: 'video/mp2t',
              kind: 'file',
              sizeBytes: 5_600_000,
              receivedBytes: 0,
              pct: 0,
              status: 'queued',
            },
            {
              index: 3,
              transferId: 'qa-b12-3',
              filename: 'Q4_Design_Deck.pdf',
              mime: 'application/pdf',
              kind: 'file',
              sizeBytes: 4_820_000,
              receivedBytes: 0,
              pct: 0,
              status: 'queued',
            },
            {
              index: 4,
              transferId: 'qa-b12-4',
              filename: 'Release_Assets.zip',
              mime: 'application/zip',
              kind: 'file',
              sizeBytes: 3_330_000,
              receivedBytes: 0,
              pct: 0,
              status: 'queued',
            },
          ],
        };
        this.activateCapsuleMode();
        await wait(620);
        await snap('v12-pc-perimeter-pill.png');

        // v12 Addendum Proof Capture: Simplified 1-tap AirDrop/HarmonyOS Celestial Pair Card
        this.demoMinimized = undefined;
        this.activeIncomingBatch = null;
        this.overlayMode = 'idle';
        this.setPendingPair({
          request: {
            requestId: 'qa-pair-v12',
            direction: 'incoming',
            peerId: 'demo-phone',
            peerName: 'Android Phone',
            peerKind: 'phone',
            peerLanIp: '192.168.1.42',
            peerTailscaleIp: '',
            peerHttpPort: PORTS.android,
            accentColor: '#38bdf8',
            code: '482-910',
            createdAt: Date.now(),
          },
          secret: 'demo-capture-only',
        });
        await wait(620);
        await snap('v12-pc-pair-card.png');

        this.setPendingPair(null);
        this.shutdown();
        app.quit();
        return;
      }

      // Live non-quitting capture fallback
      this.openPortal('manual');
      await wait(900);
      await snap('v9-pc-portal-pills.png');
      this.closePortal();
    } catch (err) {
      console.error('[Vela] Capture error:', err);
      if (includeIncomingAndQuit) {
        this.shutdown();
        app.quit();
      }
    }
  }

  private async runPopoverCaptureSequence(outDir: string): Promise<void> {
    try {
      fs.mkdirSync(outDir, { recursive: true });
      const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
      const snapPopover = async (filename: string) => {
        if (!this.popoverWin || this.popoverWin.isDestroyed()) return;
        const img = await this.popoverWin.webContents.capturePage();
        fs.writeFileSync(path.join(outDir, filename), img.toPNG());
        console.log(`[Vela] Captured ${filename}`);
      };

      this.showPopover(true);
      await wait(700);
      await snapPopover('popover-dark.png');

      if (this.popoverWin && !this.popoverWin.isDestroyed()) {
        await this.popoverWin.webContents.executeJavaScript(`
          (() => {
            const body = document.querySelector('.popover-body');
            if (body) body.scrollTop = body.scrollHeight;
            const copyBtn = document.querySelector('[data-qa-copy-btn="cap-hist-2"]');
            if (copyBtn instanceof HTMLElement) copyBtn.click();
          })();
        `);
        await wait(320);
        await snapPopover('popover-dark-bottom.png');
      }

      this.isDarkTheme = false;
      this.broadcastState();
      if (this.popoverWin && !this.popoverWin.isDestroyed()) {
        await this.popoverWin.webContents.executeJavaScript(`
          (() => {
            const body = document.querySelector('.popover-body');
            if (body) body.scrollTop = 0;
          })();
        `);
      }
      await wait(450);
      await snapPopover('popover-light.png');

      if (this.popoverWin && !this.popoverWin.isDestroyed()) {
        await this.popoverWin.webContents.executeJavaScript(`
          (() => {
            const body = document.querySelector('.popover-body');
            if (body) body.scrollTop = body.scrollHeight;
            const copyBtn = document.querySelector('[data-qa-copy-btn="cap-hist-2"]');
            if (copyBtn instanceof HTMLElement) copyBtn.click();
          })();
        `);
        await wait(320);
        await snapPopover('popover-light-bottom.png');
      }
    } catch (err) {
      console.error('[Vela] Popover capture error:', err);
    } finally {
      this.shutdown();
      app.quit();
    }
  }

  private handleNetworkOrWakeChange(reason: string): void {
    if (this.isShuttingDown || process.argv.includes('--capture-only')) return;
    if (this.wakeReconnectDebounce) clearTimeout(this.wakeReconnectDebounce);
    this.wakeReconnectDebounce = setTimeout(() => {
      this.wakeReconnectDebounce = null;
      if (this.isShuttingDown) return;
      const live = detectLocalIps();
      const prevLan = this.config.lanIp;
      const prevTs = this.config.tailscaleIp;
      this.config.lanIp = live.lanIp;
      this.config.tailscaleIp = live.tailscaleIp;
      if (prevLan !== live.lanIp || prevTs !== live.tailscaleIp) {
        console.log(
          `[Vela] Network change (${reason}): lan=${live.lanIp || 'none'} ts=${live.tailscaleIp || 'none'}`
        );
      }
      if (!live.lanIp && this.discoveredPeers.size > 0) {
        this.discoveredPeers.clear();
      }
      this.prober.clearCache();
      this.rebuildDeviceList(true);
      if (!process.argv.includes('--capture-popover')) {
      this.discovery.scanNow();
    }
      void this.pollManualPeersReachability();
      void this.refreshProbes();
    }, 300);
  }

  public shutdown(): void {
    this.isShuttingDown = true;
    nativeTheme.removeListener('updated', this.onNativeThemeUpdated);
    powerMonitor.removeListener('resume', this.onSystemWake);
    powerMonitor.removeListener('unlock-screen', this.onSystemWake);
    globalShortcut.unregisterAll();
    if (this.probeTimer) clearInterval(this.probeTimer);
    if (this.reachabilityTimer) clearInterval(this.reachabilityTimer);
    if (this.ipWatchTimer) clearInterval(this.ipWatchTimer);
    if (this.wakeReconnectDebounce) clearTimeout(this.wakeReconnectDebounce);
    if (this.clipboardPollTimer) clearInterval(this.clipboardPollTimer);
    if (this.clipboardDebounceTimer) clearTimeout(this.clipboardDebounceTimer);
    if (this.overlayHideTimer) clearTimeout(this.overlayHideTimer);
    if (this.dragLeaveTimer) clearTimeout(this.dragLeaveTimer);
    if (this.armDisarmTimer) clearTimeout(this.armDisarmTimer);
    if (this.passiveNoticeTimer) clearTimeout(this.passiveNoticeTimer);
    if (this.pendingPairTimer) clearTimeout(this.pendingPairTimer);
    if (this.guestModeTimer) clearTimeout(this.guestModeTimer);
    this.resolvePendingGuest(false);
    this.webDrop.stop();
    if (this.proximityLockClearTimer) clearTimeout(this.proximityLockClearTimer);
    if (this.blePruneTimer) clearInterval(this.blePruneTimer);
    this.clearBatchPeelTimers();
    this.clearIncomingDismissTimers();
    this.stopHitTester();
    this.win32.sendBleStop();
    this.win32.stop();
    this.discovery.stop();
    this.signaling.stop();
    this.receiver.stop();
    destroyPinnedHttpsAgents();
    this.tray?.destroy();
  }

  // =========================================================
  // BULLETPROOF MAIN-PROCESS CURSOR HIT-TESTER (25ms)
  // Fixes all Desktop Incoming Card & Pair Request button clicks
  // regardless of which Windows app currently holds focus!
  // =========================================================
  private needsInteractiveHitTest(): boolean {
    if (this.overlayMode === 'portal' || this.dragArmed) return false;
    return Boolean(
      this.activeIncoming ||
        this.activeIncomingBatch ||
        this.pendingPair?.request.direction === 'incoming' ||
        this.pendingGuest ||
        this.activeOutgoing ||
        this.activeOutgoingBatch
    );
  }

  private hasVisibleOverlayContent(): boolean {
    return Boolean(
      this.captureBackdrop ||
        this.overlayMode === 'portal' ||
        this.dragArmed ||
        this.activeIncoming ||
        this.activeIncomingBatch ||
        this.activeOutgoing ||
        this.activeOutgoingBatch ||
        this.pendingPair ||
        this.pendingGuest ||
        this.passiveNotice
    );
  }

  private cancelOverlayHide(): void {
    if (this.overlayHideTimer) {
      clearTimeout(this.overlayHideTimer);
      this.overlayHideTimer = null;
    }
  }

  private scheduleOverlayHide(delayMs = 520): void {
    if (this.captureBackdrop || process.argv.includes('--capture-only')) return;
    this.cancelOverlayHide();
    this.overlayHideTimer = setTimeout(() => {
      this.overlayHideTimer = null;
      if (this.isShuttingDown || this.hasVisibleOverlayContent()) return;
      if (this.overlayWin && !this.overlayWin.isDestroyed()) {
        this.overlayWin.setFocusable(false);
        this.overlayWin.setAlwaysOnTop(true, 'floating');
        this.overlayWin.setIgnoreMouseEvents(true);
        this.lastOverlayClickable = false;
        if (this.overlayWin.isVisible()) {
          this.overlayWin.hide();
        }
      }
    }, delayMs);
  }

  private showOverlaySafely(win: BrowserWindow): void {
    if (win.isDestroyed()) return;
    this.cancelOverlayHide();
    win.setAlwaysOnTop(true, 'pop-up-menu');
    if (!win.isVisible()) {
      win.setIgnoreMouseEvents(true);
      this.lastOverlayClickable = false;
      win.showInactive();
    } else {
      // Force next pollCursorHitTest() to re-apply Win32 WS_EX_TRANSPARENT cleanly after setBounds/z-order updates
      this.lastOverlayClickable = false;
    }
    win.moveTop();
  }

  private syncHitTester(): void {
    if (!this.overlayWin || this.overlayWin.isDestroyed()) return;
    if (this.overlayMode === 'portal' || this.dragArmed) {
      this.cancelOverlayHide();
      this.stopHitTester();
      this.overlayWin.setIgnoreMouseEvents(false);
      this.lastOverlayClickable = true;
      return;
    }

    if (this.needsInteractiveHitTest()) {
      this.showOverlaySafely(this.overlayWin);
      this.startHitTester();
      this.pollCursorHitTest();
    } else {
      this.stopHitTester();
      this.interactiveRects = [];
      // ALWAYS enforce non-focusable click-through & revert z-order unconditionally so stale state can NEVER leave an invisible blocker!
      this.overlayWin.setFocusable(false);
      this.overlayWin.setAlwaysOnTop(true, 'floating');
      this.overlayWin.setIgnoreMouseEvents(true);
      this.lastOverlayClickable = false;
      if (!this.hasVisibleOverlayContent()) {
        this.scheduleOverlayHide(520);
      }
    }
  }

  private startHitTester(): void {
    if (this.hitTestTimer) return;
    this.hitTestTimer = setInterval(() => this.pollCursorHitTest(), 25);
  }

  private stopHitTester(): void {
    if (this.hitTestTimer) {
      clearInterval(this.hitTestTimer);
      this.hitTestTimer = null;
    }
    if (this.cursorOverCard) {
      this.cursorOverCard = false;
      this.resumeIncomingAutoDismiss();
    }
  }

  private pollCursorHitTest(): void {
    if (!this.overlayWin || this.overlayWin.isDestroyed()) return;
    if (this.overlayMode === 'portal' || this.dragArmed) return;

    const cursor = screen.getCursorScreenPoint();
    const bounds = this.overlayWin.getBounds();
    const cx = cursor.x - bounds.x;
    const cy = cursor.y - bounds.y;

    const validRects = this.interactiveRects.filter((r) => r.width >= 20 && r.height >= 16);
    const rects: InteractiveRect[] =
      validRects.length > 0
        ? [...validRects]
        : [
            {
              x: Math.round(bounds.width / 2 - 210),
              y: 68,
              width: 420,
              height: 180,
            },
          ];

    // Guarantee incoming Pair or Guest Share Card is always clickable even during initial emerge animation
    if (this.pendingPair?.request.direction === 'incoming' || this.pendingGuest) {
      rects.push({
        x: Math.round(bounds.width / 2 - 176),
        y: 74,
        width: 352,
        height: 156,
      });
    }

    // Guarantee settled Single/Batch completed incoming card buttons (Open, Copy, Folder, Drag)
    // remain hit-testable even if renderer rect measurement lags behind emerge/transition!
    if (
      !this.incomingClosing &&
      ((this.activeIncoming && this.activeIncoming.status !== 'receiving') ||
        (this.activeIncomingBatch && this.activeIncomingBatch.status !== 'receiving'))
    ) {
      rects.push({
        x: Math.round(bounds.width / 2 - 180),
        y: 78,
        width: 360,
        height: 84,
      });
    }

    const pad = 14;
    const inside = rects.some(
      (r) =>
        cx >= r.x - pad &&
        cx <= r.x + r.width + pad &&
        cy >= r.y - pad &&
        cy <= r.y + r.height + pad
    );

    if (inside !== this.lastOverlayClickable) {
      this.lastOverlayClickable = inside;
      if (inside) {
        this.overlayWin.setFocusable(true);
        this.overlayWin.setIgnoreMouseEvents(false);
      } else {
        this.overlayWin.setFocusable(false);
        this.overlayWin.setIgnoreMouseEvents(true);
      }
    }

    // Authoritative main-process hover state (never stuck when setIgnoreMouseEvents flips!)
    const overCard = Boolean(
      (this.activeIncoming || this.activeIncomingBatch) && !this.incomingClosing && inside
    );
    if (overCard !== this.cursorOverCard) {
      this.cursorOverCard = overCard;
      if (overCard) {
        this.pauseIncomingAutoDismiss();
      } else {
        this.resumeIncomingAutoDismiss();
      }
      this.broadcastState();
    }
  }

  private clearBatchPeelTimers(): void {
    for (const timer of this.batchPeelTimers.values()) {
      clearTimeout(timer);
    }
    this.batchPeelTimers.clear();
  }

  private clearIncomingDismissTimers(): void {
    if (this.incomingDismissTimer) {
      clearTimeout(this.incomingDismissTimer);
      this.incomingDismissTimer = null;
    }
    if (this.incomingCloseFinalizeTimer) {
      clearTimeout(this.incomingCloseFinalizeTimer);
      this.incomingCloseFinalizeTimer = null;
    }
    this.incomingDismissRemainingMs = 0;
    this.incomingDismissStartedAt = 0;
  }

  private getDismissableIncomingTarget(): { id: string; durationMs: number } | null {
    const batch = this.activeIncomingBatch;
    if (batch) {
      if (batch.status === 'complete' || batch.status === 'cancelled' || batch.status === 'error') {
        return { id: batch.batchId, durationMs: batch.status === 'cancelled' ? 2000 : 4500 };
      }
      return null;
    }
    const inc = this.activeIncoming;
    if (inc && (inc.status === 'complete' || inc.status === 'error')) {
      const durationMs = inc.status === 'error' ? 5000 : this.autoOpenReceived ? 2400 : 4000;
      return { id: inc.transferId, durationMs };
    }
    return null;
  }

  private scheduleIncomingAutoDismiss(): void {
    if (process.argv.includes('--capture-only')) return;
    const target = this.getDismissableIncomingTarget();
    if (!target) return;

    if (this.incomingDismissTimer) {
      clearTimeout(this.incomingDismissTimer);
      this.incomingDismissTimer = null;
    }
    if (this.incomingCloseFinalizeTimer) {
      clearTimeout(this.incomingCloseFinalizeTimer);
      this.incomingCloseFinalizeTimer = null;
    }

    this.incomingAutoDismissMs = target.durationMs;
    this.incomingDismissRemainingMs = target.durationMs;
    this.incomingClosing = false;

    if (!this.cursorOverCard) {
      const targetId = target.id;
      this.incomingDismissStartedAt = Date.now();
      this.incomingDismissTimer = setTimeout(() => {
        this.incomingDismissTimer = null;
        this.beginIncomingClose(targetId);
      }, target.durationMs);
    }
  }

  private pauseIncomingAutoDismiss(): void {
    if (!this.incomingDismissTimer) return;
    clearTimeout(this.incomingDismissTimer);
    this.incomingDismissTimer = null;
    const elapsed = Math.max(0, Date.now() - this.incomingDismissStartedAt);
    this.incomingDismissRemainingMs = Math.max(900, this.incomingDismissRemainingMs - elapsed);
  }

  private resumeIncomingAutoDismiss(): void {
    if (process.argv.includes('--capture-only')) return;
    const target = this.getDismissableIncomingTarget();
    if (!target || this.incomingClosing || this.cursorOverCard) return;
    if (this.incomingDismissTimer) return;

    const remaining =
      this.incomingDismissRemainingMs > 0 ? this.incomingDismissRemainingMs : target.durationMs;
    this.incomingDismissRemainingMs = remaining;
    this.incomingDismissStartedAt = Date.now();
    const targetId = target.id;
    this.incomingDismissTimer = setTimeout(() => {
      this.incomingDismissTimer = null;
      this.beginIncomingClose(targetId);
    }, remaining);
  }

  private beginIncomingClose(targetId?: string): void {
    const activeId = this.activeIncomingBatch?.batchId || this.activeIncoming?.transferId;
    if (!activeId) return;
    if (targetId && activeId !== targetId) return;
    if (this.incomingClosing) return;

    // If dismissing a single file while still streaming, execute true 2-way cancel + abortedTransferIds guard!
    if (
      !this.activeIncomingBatch &&
      this.activeIncoming &&
      this.activeIncoming.status === 'receiving'
    ) {
      this.cancelIncomingSingleLocal(this.activeIncoming.transferId, true);
      return;
    }

    if (this.incomingDismissTimer) {
      clearTimeout(this.incomingDismissTimer);
      this.incomingDismissTimer = null;
    }
    this.incomingClosing = true;
    this.cursorOverCard = false;
    this.broadcastState();

    if (this.incomingCloseFinalizeTimer) clearTimeout(this.incomingCloseFinalizeTimer);
    this.incomingCloseFinalizeTimer = setTimeout(() => {
      this.incomingCloseFinalizeTimer = null;
      this.dismissCapsule(activeId);
    }, 560);
  }

  private armDragProbe(): void {
    if (this.overlayMode === 'portal') return;
    if (this.armDisarmTimer) {
      clearTimeout(this.armDisarmTimer);
      this.armDisarmTimer = null;
    }
    this.dragArmed = true;
    this.stopHitTester();
    if (this.overlayWin && !this.overlayWin.isDestroyed()) {
      const display = screen.getPrimaryDisplay();
      const { x, y, width } = display.bounds;
      const probeW = Math.round(width * 0.7);
      const probeX = x + Math.round(width * 0.15);
      this.cancelOverlayHide();
      // Only cover the centered 15%-85% portal lip (never top-left app menus or top-right window controls!)
      this.overlayWin.setFocusable(false);
      this.overlayWin.setBounds({ x: probeX, y, width: probeW, height: PROBE_HEIGHT });
      this.overlayWin.setIgnoreMouseEvents(false);
      this.lastOverlayClickable = true;
      this.overlayWin.setAlwaysOnTop(true, 'screen-saver');
      this.overlayWin.moveTop();
      this.overlayWin.showInactive();
    }
    this.armDisarmTimer = setTimeout(() => {
      this.armDisarmTimer = null;
      this.disarmDragProbe();
    }, 650);
  }

  private disarmDragProbe(): void {
    if (this.armDisarmTimer) {
      clearTimeout(this.armDisarmTimer);
      this.armDisarmTimer = null;
    }
    if (!this.dragArmed) return;
    this.dragArmed = false;
    if (this.overlayMode !== 'portal' && this.overlayWin && !this.overlayWin.isDestroyed()) {
      this.overlayWin.setFocusable(false);
      this.overlayWin.setAlwaysOnTop(true, 'floating');
      this.overlayWin.setIgnoreMouseEvents(true);
      this.lastOverlayClickable = false;
      this.repositionOverlay();
      if (this.overlayMode === 'idle' && !this.hasVisibleOverlayContent()) {
        this.cancelOverlayHide();
        if (this.overlayWin.isVisible()) {
          this.overlayWin.hide();
        }
      }
      this.syncHitTester();
    }
  }

  private syncBleAdvertising(force = false): void {
    if (process.argv.includes('--capture-only')) return;
    if (!this.bleProximityEnabled) {
      this.bleAdvertiseHex = '';
      this.clearProximityLock(false);
      this.win32.sendBleStop();
      return;
    }

    const detected = detectLocalIps();
    const activeLan = detected.lanIp || this.config.lanIp;
    if (activeLan && activeLan !== this.config.lanIp) {
      this.config.lanIp = activeLan;
    }
    const hex = encodeBleBeaconHex({
      deviceId: this.config.deviceId,
      isPc: true,
      hasPairedPeers: this.pairedMap.size > 0,
      lanIp: activeLan,
      httpPort: this.config.httpPort,
      nonce: this.bleNonce,
    });
    if (force || hex !== this.bleAdvertiseHex) {
      this.bleAdvertiseHex = hex;
      this.win32.sendBleAdvertise(hex);
    }
  }

  private clearProximityLock(emit = true): void {
    if (this.proximityLockClearTimer) {
      clearTimeout(this.proximityLockClearTimer);
      this.proximityLockClearTimer = null;
    }
    if (this.proximityLockedDeviceId !== null) {
      this.proximityLockedDeviceId = null;
      if (emit) this.broadcastState();
    }
  }

  private handleBleStatus(status: BleProximityStatus, detail: string): void {
    if (this.bleStatus === status && this.bleStatusDetail === detail) return;
    this.bleStatus = status;
    this.bleStatusDetail = detail;
    if (status !== 'available') {
      this.clearProximityLock(false);
    }
    this.broadcastState();
  }

  private handleBleSeen(rssi: number, hex36: string): void {
    if (!this.bleProximityEnabled) return;
    const beacon = decodeBleBeacon(hex36);
    if (!beacon) return;
    const ev = this.bleEngine.ingest(beacon, rssi, Date.now());
    if (ev && ev.triggered && ev.state === 'PROXIMITY_LOCKED') {
      void this.handleBleProximityLocked(beacon);
    }
  }

  private async handleBleProximityLocked(beacon: DecodedBleBeacon): Promise<void> {
    // 1. Check paired peers by 6-byte SHA-256 prefix
    let matchedPaired: PairedDeviceRecord | null = null;
    for (const p of this.pairedMap.values()) {
      if (computeDeviceIdHashHex(p.deviceId) === beacon.deviceIdHash) {
        matchedPaired = p;
        break;
      }
    }

    if (matchedPaired) {
      if (beacon.hasValidLanIpv4 && beacon.lanIp) {
        matchedPaired.lanIp = beacon.lanIp;
        if (beacon.httpPort > 0) matchedPaired.httpPort = beacon.httpPort;
        const existingDisc = this.discoveredPeers.get(matchedPaired.deviceId);
        this.discoveredPeers.set(matchedPaired.deviceId, {
          deviceId: matchedPaired.deviceId,
          name: matchedPaired.name,
          kind: matchedPaired.kind,
          online: true,
          paired: true,
          lanIp: beacon.lanIp,
          tailscaleIp: existingDisc?.tailscaleIp || matchedPaired.tailscaleIp || '',
          httpPort: beacon.httpPort > 0 ? beacon.httpPort : matchedPaired.httpPort,
          rttMs: existingDisc?.rttMs ?? 4,
          lastSeen: Date.now(),
          accentColor: matchedPaired.accentColor,
        });
      }
      this.activeTargetId = matchedPaired.deviceId;
      this.proximityLockedDeviceId = matchedPaired.deviceId;
      saveUserPreference(this.config.configPath, { activeTargetId: matchedPaired.deviceId });
      if (this.proximityLockClearTimer) clearTimeout(this.proximityLockClearTimer);
      this.proximityLockClearTimer = setTimeout(() => {
        this.proximityLockClearTimer = null;
        this.proximityLockedDeviceId = null;
        this.broadcastState();
      }, 60_000);
      this.rebuildDeviceList(true);
      return;
    }

    // 2. Unpaired peer: probe GET http://<lanIp>:<httpPort>/health then auto-send POST /pair/request
    if (this.pendingPair || !beacon.hasValidLanIpv4 || !beacon.lanIp || !beacon.httpPort) {
      return;
    }
    const health = await httpGetHealth(beacon.lanIp, beacon.httpPort, 2000);
    if (!health || health.deviceId === this.config.deviceId || this.pairedMap.has(health.deviceId)) {
      return;
    }
    if (this.pendingPair) return;
    await this.pairByIp(`${beacon.lanIp}:${beacon.httpPort}`);
  }

  private setBleProximityEnabled(enabled: boolean): void {
    this.bleProximityEnabled = enabled;
    saveUserPreference(this.config.configPath, { bleProximityEnabled: enabled });
    this.syncBleAdvertising(true);
    this.updateTrayMenu();
    this.broadcastState();
  }

  private startWin32DragWatcher(): void {
    this.win32.setBleHandlers(
      (status, detail) => this.handleBleStatus(status, detail),
      (rssi, hex36) => this.handleBleSeen(rssi, hex36)
    );
    this.win32.setClipboardChangedHandler(() => {
      if (this.clipboardDebounceTimer) clearTimeout(this.clipboardDebounceTimer);
      this.clipboardDebounceTimer = setTimeout(() => {
        this.clipboardDebounceTimer = null;
        this.checkClipboardForPassiveSync();
      }, 120);
    });
    this.win32.startDragWatcher(
      () => {
        if (this.dragLeaveTimer) {
          clearTimeout(this.dragLeaveTimer);
          this.dragLeaveTimer = null;
        }
        if (this.overlayMode === 'portal') return;
        this.armDragProbe();
      },
      () => {
        this.disarmDragProbe();
        if (!this.portalOpenedByDrag || this.overlayMode !== 'portal') return;
        if (this.dragLeaveTimer) clearTimeout(this.dragLeaveTimer);
        this.dragLeaveTimer = setTimeout(() => {
          this.dragLeaveTimer = null;
          if (this.portalOpenedByDrag && this.overlayMode === 'portal') {
            this.closePortal();
          }
        }, 150);
      }
    );
    this.syncBleAdvertising(true);
    if (this.blePruneTimer) clearInterval(this.blePruneTimer);
    this.blePruneTimer = setInterval(() => {
      this.bleEngine.prune(Date.now());
      if (this.bleProximityEnabled) {
        this.syncBleAdvertising(false);
      }
    }, 5000);
  }

  private recordClipImageHash(hash: string): void {
    if (!hash) return;
    const now = Date.now();
    this.recentClipImageHashes.delete(hash);
    this.recentClipImageHashes.set(hash, now);
    for (const [k, ts] of this.recentClipImageHashes) {
      if (now - ts > 15_000) this.recentClipImageHashes.delete(k);
    }
    while (this.recentClipImageHashes.size > 32) {
      const oldest = this.recentClipImageHashes.keys().next().value;
      if (!oldest) break;
      this.recentClipImageHashes.delete(oldest);
    }
  }

  private isRecentClipImageHash(hash: string): boolean {
    if (!hash) return false;
    const ts = this.recentClipImageHashes.get(hash);
    if (ts === undefined) return false;
    if (Date.now() - ts > 15_000) {
      this.recentClipImageHashes.delete(hash);
      return false;
    }
    return true;
  }

  private snapshotCurrentClipboardImage(): void {
    try {
      const formats = clipboard.availableFormats();
      if (!formats.some((f) => f.toLowerCase().startsWith('image/'))) return;
      const img = clipboard.readImage();
      if (img.isEmpty()) return;
      const bmp = img.toBitmap();
      if (bmp.length > 0) {
        const bmpHash = sha256Hex(bmp);
        this.lastObservedClipBitmapHash = bmpHash;
        this.recordClipImageHash(bmpHash);
      }
      const png = img.toPNG();
      if (png.length > 0 && png.length <= 12 * 1024 * 1024) {
        const pngHash = sha256Hex(png);
        this.lastObservedClipImageHash = pngHash;
        this.recordClipImageHash(pngHash);
      }
    } catch {
      // Ignore transient clipboard lock errors
    }
  }

  private startPassiveClipboardSync(): void {
    try {
      const initial = clipboard.readText();
      if (initial) this.lastObservedClipHash = sha256Hex(initial);
    } catch {
      // Ignore initial clipboard read errors
    }
    this.snapshotCurrentClipboardImage();

    // Event-driven via Win32 GetClipboardSequenceNumber() (zero main-thread bitmap polling!).
    // Lightweight text-only fallback ONLY if the native helper is unavailable.
    if (!this.win32.isAvailable()) {
      this.clipboardPollTimer = setInterval(() => {
        this.checkClipboardForPassiveSync(true);
      }, 1500);
    }
  }

  private checkClipboardForPassiveSync(textOnly = false): void {
    if (!this.autoClipboardSync) return;
    const hasOnlinePaired = this.rawDevices.some(
      (d) => d.paired && d.online && d.deviceId !== this.config.deviceId
    );
    if (this.signaling.state !== 'connected' && !hasOnlinePaired) return;

    // 1. Passive Text Clipboard Sync
    try {
      const text = clipboard.readText();
      if (text && text.trim() && Buffer.byteLength(text, 'utf8') <= 512 * 1024) {
        const hash = sha256Hex(text);
        if (hash !== this.lastObservedClipHash) {
          if (hash === this.lastIncomingClipHash && Date.now() - this.lastIncomingClipAt < 1800) {
            this.lastObservedClipHash = hash;
          } else {
            this.lastObservedClipHash = hash;
            void this.sender.sendPassiveClipboard(this.rawDevices, text, hash);
          }
        }
      }
    } catch {
      // Ignore transient text clipboard lock
    }

    // 2. Passive Image Clipboard Sync (direct LAN/Tailscale to paired peers, capped at 12 MB)
    if (textOnly || !hasOnlinePaired) return;
    try {
      const formats = clipboard.availableFormats();
      const hasImage = formats.some((f) => f.toLowerCase().startsWith('image/'));
      if (!hasImage) {
        this.lastObservedClipBitmapHash = '';
        return;
      }
      const img = clipboard.readImage();
      if (img.isEmpty()) return;
      const bmp = img.toBitmap();
      if (!bmp.length) return;
      const bmpHash = sha256Hex(bmp);
      if (bmpHash === this.lastObservedClipBitmapHash) return;
      this.lastObservedClipBitmapHash = bmpHash;
      if (this.isRecentClipImageHash(bmpHash)) return;

      const png = img.toPNG();
      if (!png.length || png.length > 12 * 1024 * 1024) return;
      const pngHash = sha256Hex(png);
      if (pngHash === this.lastObservedClipImageHash || this.isRecentClipImageHash(pngHash)) {
        this.lastObservedClipImageHash = pngHash;
        return;
      }
      this.lastObservedClipImageHash = pngHash;
      this.recordClipImageHash(bmpHash);
      this.recordClipImageHash(pngHash);
      void this.sender.sendPassiveClipboardImage(this.rawDevices, png, pngHash, 'image/png');
    } catch {
      // Ignore transient image clipboard lock
    }
  }

  private getRendererUrl(hash: string): string {
    const query = this.themeOverride ? `?theme=${this.themeOverride}` : '';
    const devUrl = process.env.VITE_DEV_SERVER_URL;
    if (devUrl) return `${devUrl}${query}#${hash}`;
    const indexPath = path.resolve(__dirname, '../dist/index.html');
    return `file://${indexPath.replace(/\\/g, '/')}${query}#${hash}`;
  }

  private getPreloadPath(): string {
    return path.resolve(__dirname, 'preload.cjs');
  }

  private getAppIconPath(): string | undefined {
    const candidates: string[] = [];
    if (typeof process.resourcesPath === 'string' && process.resourcesPath.length > 0) {
      candidates.push(path.join(process.resourcesPath, 'assets', 'vela.ico'));
    }
    candidates.push(
      path.resolve(__dirname, '../assets/vela.ico'),
      path.resolve(__dirname, '../assets/vela-icon-256.png'),
      path.resolve(process.cwd(), 'assets/vela.ico')
    );
    return candidates.find((p) => fs.existsSync(p));
  }

  private createOverlayWindow(): BrowserWindow {
    if (this.overlayWin && !this.overlayWin.isDestroyed()) {
      return this.overlayWin;
    }
    const display = screen.getPrimaryDisplay();
    const { x, y, width } = display.bounds;

    const win = new BrowserWindow({
      width,
      height: OVERLAY_HEIGHT,
      x,
      y,
      icon: this.getAppIconPath(),
      transparent: true,
      frame: false,
      alwaysOnTop: true,
      skipTaskbar: true,
      hasShadow: false,
      resizable: false,
      movable: false,
      focusable: false,
      show: false,
      backgroundColor: '#00000000',
      webPreferences: {
        preload: this.getPreloadPath(),
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: false,
        backgroundThrottling: false,
      },
    });
    this.overlayWin = win;
    win.setAlwaysOnTop(true, 'floating');
    win.setIgnoreMouseEvents(true);
    this.lastOverlayClickable = false;
    void win.loadURL(this.getRendererUrl('overlay'));
    win.webContents.on('console-message', (_e, level, msg) => {
      if (level >= 2) console.error(`[overlay console:${level}] ${msg}`);
    });
    win.webContents.on('render-process-gone', (_e, details) => {
      console.error(`[Vela] overlay render-process-gone (${details.reason}) — recreating`);
      if (this.isShuttingDown) return;
      if (this.overlayWin === win) this.overlayWin = null;
      if (!win.isDestroyed()) {
        try {
          win.destroy();
        } catch {
          // Ignore destroy errors
        }
      }
      setTimeout(() => {
        if (this.isShuttingDown) return;
        this.createOverlayWindow();
        this.syncHitTester();
        this.broadcastState();
      }, 200);
    });
    win.on('closed', () => {
      if (this.overlayWin === win) this.overlayWin = null;
    });
    win.once('ready-to-show', () => {
      if (!win.isDestroyed()) {
        if (this.hasVisibleOverlayContent()) {
          this.showOverlaySafely(win);
        }
        this.syncHitTester();
        this.broadcastState();
      }
    });
    return win;
  }

  private createPopoverWindow(): BrowserWindow {
    if (this.popoverWin && !this.popoverWin.isDestroyed()) {
      return this.popoverWin;
    }
    const win = new BrowserWindow({
      width: POPOVER_WIDTH,
      height: POPOVER_HEIGHT,
      icon: this.getAppIconPath(),
      transparent: true,
      frame: false,
      alwaysOnTop: true,
      skipTaskbar: true,
      hasShadow: false,
      resizable: false,
      show: false,
      backgroundColor: '#00000000',
      webPreferences: {
        preload: this.getPreloadPath(),
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: false,
      },
    });
    this.popoverWin = win;
    void win.loadURL(this.getRendererUrl('popover'));
    win.webContents.on('console-message', (_e, level, msg) => {
      if (level >= 2) console.error(`[popover console:${level}] ${msg}`);
    });
    win.webContents.on('render-process-gone', (_e, details) => {
      console.error(`[Vela] popover render-process-gone (${details.reason}) — recreating`);
      if (this.isShuttingDown) return;
      const wasVisible = !win.isDestroyed() && win.isVisible();
      if (this.popoverWin === win) this.popoverWin = null;
      if (!win.isDestroyed()) {
        try {
          win.destroy();
        } catch {
          // Ignore destroy errors
        }
      }
      setTimeout(() => {
        if (this.isShuttingDown) return;
        this.createPopoverWindow();
        if (wasVisible) {
          this.showPopover(false);
        } else {
          this.broadcastState();
        }
      }, 200);
    });
    win.on('closed', () => {
      if (this.popoverWin === win) this.popoverWin = null;
    });
    win.on('blur', () => {
      if (
        !this.dialogOpen &&
        !process.argv.includes('--show-popover') &&
        !process.argv.includes('--show-radar') &&
        !process.argv.includes('--capture-popover')
      ) {
        if (!win.isDestroyed()) win.hide();
      }
    });
    win.webContents.on('did-finish-load', () => {
      this.broadcastState();
    });
    return win;
  }

  private ensureOverlayWindow(): BrowserWindow {
    if (!this.overlayWin || this.overlayWin.isDestroyed()) {
      return this.createOverlayWindow();
    }
    return this.overlayWin;
  }

  private createWindows(): void {
    this.createOverlayWindow();
    this.createPopoverWindow();
    if (!this.screenMetricsBound) {
      this.screenMetricsBound = true;
      screen.on('display-metrics-changed', () => this.repositionOverlay());
    }
  }

  private repositionOverlay(): void {
    const display = screen.getPrimaryDisplay();
    const { x, y, width } = display.bounds;
    this.overlayWin?.setBounds({
      x,
      y,
      width,
      height: OVERLAY_HEIGHT,
    });
  }

  private createTray(): void {
    this.tray = new Tray(createTrayIcon(true));
    this.tray.setToolTip('Vela');
    this.updateTrayMenu();
    this.tray.on('click', () => this.togglePopover());
  }

  private updateTrayMenu(): void {
    if (!this.tray) return;
    const pairedOnline = this.enrichedDevices.filter(
      (d) => d.paired && d.online && d.deviceId !== this.config.deviceId
    ).length;
    const nearbyUnpaired = this.enrichedDevices.filter(
      (d) => !d.paired && d.online && d.deviceId !== this.config.deviceId
    ).length;
    const statusLabel =
      pairedOnline > 0
        ? `LAN Ready · ${pairedOnline} paired online`
        : nearbyUnpaired > 0
          ? `LAN Discovery · ${nearbyUnpaired} nearby (unpaired)`
          : 'LAN Discovery Active · Waiting for devices';

    const menu = Menu.buildFromTemplate([
      { label: statusLabel, enabled: false },
      { type: 'separator' },
      { label: 'Open Top Portal (Ctrl+Shift+B)', click: () => this.openPortal('manual') },
      { label: 'Vela Panel & Pairing', click: () => this.showPopover(false) },
      { label: 'Scan Nearby Devices', click: () => this.discovery.scanNow() },
      { type: 'separator' },
      {
        label: 'Auto Clipboard Sync',
        type: 'checkbox',
        checked: this.autoClipboardSync,
        click: (item) => this.setAutoClipboardSync(item.checked),
      },
      {
        label: 'Auto-Open Saved Folder',
        type: 'checkbox',
        checked: this.autoOpenReceived,
        click: (item) => this.setAutoOpenReceived(item.checked),
      },
      {
        label: 'Auto-Sort by File Category',
        type: 'checkbox',
        checked: this.sortByCategory,
        click: (item) => this.setSortByCategory(item.checked),
      },
      {
        label: 'BLE Proximity',
        type: 'checkbox',
        checked: this.bleProximityEnabled,
        click: (item) => this.setBleProximityEnabled(item.checked),
      },
      {
        label: 'Start on Windows Login',
        type: 'checkbox',
        checked: this.startOnLogin,
        click: (item) => this.setStartOnLogin(item.checked),
      },
      {
        label: `Open Downloads Folder`,
        click: () => void shell.openPath(this.config.dropDir),
      },
      { type: 'separator' },
      {
        label: 'Quit Vela',
        click: () => {
          this.shutdown();
          app.quit();
        },
      },
    ]);
    this.tray.setContextMenu(menu);
    this.tray.setImage(createTrayIcon(pairedOnline > 0 || this.discovery.active));
  }

  private setStartOnLogin(enabled: boolean): void {
    this.startOnLogin = enabled;
    saveUserPreference(this.config.configPath, { startOnLogin: enabled });
    this.applyLoginItemSetting(enabled);
    this.updateTrayMenu();
    this.broadcastState();
  }

  private setAutoOpenReceived(enabled: boolean): void {
    this.autoOpenReceived = enabled;
    saveUserPreference(this.config.configPath, { autoOpenReceived: enabled });
    this.updateTrayMenu();
    this.broadcastState();
  }

  private setSortByCategory(enabled: boolean): void {
    this.sortByCategory = enabled;
    saveUserPreference(this.config.configPath, { sortByCategory: enabled });
    this.updateTrayMenu();
    this.broadcastState();
  }

  private applyLoginItemSetting(enabled: boolean): void {
    if (process.argv.includes('--capture-only') || process.argv.includes('--capture-popover')) {
      return;
    }
    try {
      app.setLoginItemSettings({
        openAtLogin: enabled,
        path: process.execPath,
        args: [`"${path.resolve(__dirname, 'main.cjs')}"`],
        name: 'Vela',
      });
    } catch (err) {
      console.warn('[Vela] Login item registration failed:', (err as Error).message);
    }
  }

  private setAutoClipboardSync(enabled: boolean): void {
    this.autoClipboardSync = enabled;
    saveUserPreference(this.config.configPath, { autoClipboardSync: enabled });
    if (enabled) {
      try {
        const cur = clipboard.readText();
        if (cur) this.lastObservedClipHash = sha256Hex(cur);
      } catch {
        // Ignore
      }
      this.snapshotCurrentClipboardImage();
    }
    this.updateTrayMenu();
    this.broadcastState();
  }

  private registerShortcuts(): void {
    globalShortcut.register('CommandOrControl+Shift+B', () => {
      if (this.overlayMode === 'portal') {
        this.closePortal();
      } else {
        this.openPortal('manual');
      }
    });
  }

  private openPortal(source: 'drag' | 'manual'): void {
    this.dragArmed = false;
    if (this.armDisarmTimer) {
      clearTimeout(this.armDisarmTimer);
      this.armDisarmTimer = null;
    }
    this.portalOpenedByDrag = source === 'drag';
    this.overlayMode = 'portal';
    this.stopHitTester();
    const overlay = this.ensureOverlayWindow();
    if (!overlay.isDestroyed()) {
      this.repositionOverlay();
      this.cancelOverlayHide();
      overlay.setFocusable(source === 'manual');
      overlay.setIgnoreMouseEvents(false);
      this.lastOverlayClickable = true;
      overlay.setAlwaysOnTop(true, 'floating');
      overlay.showInactive();
    }
    if (!globalShortcut.isRegistered('Escape')) {
      globalShortcut.register('Escape', () => this.closePortal());
    }
    this.broadcastState();
  }

  private closePortal(): void {
    this.dragArmed = false;
    this.portalOpenedByDrag = false;
    if (this.armDisarmTimer) {
      clearTimeout(this.armDisarmTimer);
      this.armDisarmTimer = null;
    }
    if (this.dragLeaveTimer) {
      clearTimeout(this.dragLeaveTimer);
      this.dragLeaveTimer = null;
    }
    if (globalShortcut.isRegistered('Escape')) {
      globalShortcut.unregister('Escape');
    }
    if (this.overlayMode === 'portal') {
      this.overlayMode = this.activeIncoming || this.activeIncomingBatch ? 'capsule' : 'idle';
    }
    if (this.overlayWin && !this.overlayWin.isDestroyed()) {
      this.overlayWin.setFocusable(false);
      this.overlayWin.setIgnoreMouseEvents(true);
      this.lastOverlayClickable = false;
    }
    this.syncHitTester();
    this.broadcastState();
  }

  private activateCapsuleMode(): void {
    this.dragArmed = false;
    this.portalOpenedByDrag = false;
    this.incomingClosing = false;
    this.overlayMode = 'capsule';
    const overlay = this.ensureOverlayWindow();
    if (!overlay.isDestroyed()) {
      this.repositionOverlay();
      this.showOverlaySafely(overlay);
      if (!this.needsInteractiveHitTest()) {
        overlay.setIgnoreMouseEvents(true);
        this.lastOverlayClickable = false;
      }
    }
    this.syncHitTester();
    if (this.getDismissableIncomingTarget()) {
      this.scheduleIncomingAutoDismiss();
    } else {
      this.clearIncomingDismissTimers();
    }
    this.broadcastState();
  }

  private dismissCapsule(targetId?: string): void {
    const matchesBatch =
      this.activeIncomingBatch && (!targetId || this.activeIncomingBatch.batchId === targetId);
    const matchesSingle =
      this.activeIncoming && (!targetId || this.activeIncoming.transferId === targetId);
    if (targetId && !matchesBatch && !matchesSingle) {
      return;
    }
    this.clearIncomingDismissTimers();
    this.incomingClosing = false;
    this.cursorOverCard = false;
    if (matchesBatch || !targetId) {
      this.clearBatchPeelTimers();
      this.activeIncomingBatch = null;
      this.batchSpeedSamples = [];
      this.batchSavedDirs.clear();
    }
    if (matchesSingle || !targetId) {
      this.activeIncoming = null;
    }
    if (this.overlayMode === 'capsule' && !this.activeIncoming && !this.activeIncomingBatch) {
      this.overlayMode = 'idle';
    }
    this.syncHitTester();
    this.broadcastState();
  }

  private showPassiveNotice(text: string): void {
    if (this.passiveNoticeTimer) clearTimeout(this.passiveNoticeTimer);
    this.passiveNotice = { id: crypto.randomUUID(), text };
    const overlay = this.ensureOverlayWindow();
    if (!overlay.isDestroyed()) {
      this.repositionOverlay();
      this.showOverlaySafely(overlay);
      if (!this.needsInteractiveHitTest()) {
        overlay.setIgnoreMouseEvents(true);
        this.lastOverlayClickable = false;
      }
    }
    this.broadcastState();
    this.passiveNoticeTimer = setTimeout(() => {
      this.passiveNotice = null;
      this.passiveNoticeTimer = null;
      this.syncHitTester();
      this.broadcastState();
    }, 1450);
  }

  public showPopover(centered = false): void {
    const win =
      !this.popoverWin || this.popoverWin.isDestroyed()
        ? this.createPopoverWindow()
        : this.popoverWin;
    const display = screen.getPrimaryDisplay();
    const wa = display.workArea;

    let posX: number;
    let posY: number;
    if (centered) {
      posX = Math.round(wa.x + (wa.width - POPOVER_WIDTH) / 2);
      posY = Math.round(wa.y + (wa.height - POPOVER_HEIGHT) / 2);
    } else {
      const cursor = screen.getCursorScreenPoint();
      posX = Math.min(
        wa.x + wa.width - POPOVER_WIDTH - 12,
        Math.max(wa.x + 12, Math.round(cursor.x - POPOVER_WIDTH / 2))
      );
      posY = wa.y + wa.height - POPOVER_HEIGHT - 12;
    }

    if (!process.argv.includes('--capture-popover')) {
      this.discovery.scanNow();
    }
    const present = () => {
      if (win.isDestroyed()) return;
      win.setPosition(posX, posY, false);
      win.show();
      win.focus();
      this.broadcastState();
    };
    if (win.webContents.isLoading()) {
      win.once('ready-to-show', present);
      win.webContents.once('did-finish-load', () => {
        if (!win.isDestroyed() && !win.isVisible()) present();
      });
    } else {
      present();
    }
  }

  private togglePopover(): void {
    if (!this.popoverWin || this.popoverWin.isDestroyed()) {
      this.showPopover(false);
      return;
    }
    if (this.popoverWin.isVisible()) {
      this.popoverWin.hide();
    } else {
      this.showPopover(false);
    }
  }

  private findDevice(deviceId: string): EnrichedDevice | DeviceRecord | undefined {
    return (
      this.enrichedDevices.find((d) => d.deviceId === deviceId) ||
      this.rawDevices.find((d) => d.deviceId === deviceId)
    );
  }

  private getPeerName(deviceId: string, fallbackName?: string): string {
    const found = this.findDevice(deviceId);
    if (found) return found.name;
    const paired = this.pairedMap.get(deviceId);
    if (paired) return paired.name;
    return fallbackName || deviceId;
  }

  // =========================================================
  // PAIRING WORKFLOW (6-DIGIT CODE + PER-PEER SHARED SECRET)
  // =========================================================
  private setPendingPair(pending: InternalPairPending | null): void {
    if (this.pendingPairTimer) {
      clearTimeout(this.pendingPairTimer);
      this.pendingPairTimer = null;
    }
    this.pendingPair = pending;
    if (pending) {
      this.pendingPairTimer = setTimeout(() => {
        this.pendingPair = null;
        this.pendingPairTimer = null;
        this.syncHitTester();
        this.broadcastState();
      }, 60_000);
      if (pending.request.direction === 'incoming') {
        const overlay = this.ensureOverlayWindow();
        if (!overlay.isDestroyed()) {
          this.repositionOverlay();
          this.showOverlaySafely(overlay);
        }
      }
    }
    this.syncHitTester();
    this.broadcastState();
  }

  private async requestPair(
    deviceId: string
  ): Promise<{ ok: boolean; code?: string; error?: string }> {
    const peer = this.findDevice(deviceId);
    if (!peer || (!peer.lanIp && !peer.tailscaleIp) || !peer.httpPort) {
      return { ok: false, error: 'Device is not reachable' };
    }

    // Manual pair explicitly clears any BLE proximity cooldown for this peer
    this.bleEngine.clearCooldown(computeDeviceIdHashHex(peer.deviceId));

    const requestId = crypto.randomUUID();
    const code = generateSixDigitCode();
    const secret = crypto.randomBytes(32).toString('hex');

    const payload: PairRequestPayload = {
      requestId,
      fromId: this.config.deviceId,
      fromName: this.config.name,
      fromKind: 'pc',
      fromLanIp: this.config.lanIp,
      fromTailscaleIp: this.config.tailscaleIp,
      fromHttpPort: this.config.httpPort,
      fromHttpsPort: this.config.httpsPort,
      httpsPort: this.config.httpsPort,
      certFingerprint: this.tlsIdentity.certFingerprint,
      accentColor: this.config.accentColor,
      code,
      secret,
    };

    this.setPendingPair({
      request: {
        requestId,
        direction: 'outgoing',
        peerId: peer.deviceId,
        peerName: peer.name,
        peerKind: peer.kind,
        peerLanIp: peer.lanIp,
        peerTailscaleIp: peer.tailscaleIp,
        peerHttpPort: peer.httpPort,
        ...(peer.httpsPort ? { peerHttpsPort: peer.httpsPort } : {}),
        ...(peer.certFingerprint ? { peerCertFingerprint: peer.certFingerprint } : {}),
        accentColor: peer.accentColor,
        code,
        createdAt: Date.now(),
      },
      secret,
    });

    const peerRoute = 'route' in peer ? peer.route : undefined;
    const preferTs = peerRoute === 'tailscale' || !peer.lanIp;
    const res = await this.sender.postJsonToPeer(peer, PATHS.pairRequest, payload, {}, preferTs);
    if (!res.ok) {
      this.setPendingPair(null);
      return { ok: false, error: res.error || 'Could not contact peer' };
    }
    return { ok: true, code };
  }

  private async pairByIp(
    rawAddress: string
  ): Promise<{
    ok: boolean;
    code?: string;
    peerName?: string;
    alreadyPaired?: boolean;
    message?: string;
    error?: string;
  }> {
    const cleaned = (rawAddress || '')
      .trim()
      .replace(/^https?:\/\//i, '')
      .split('/')[0]
      .trim();
    if (!cleaned) {
      return { ok: false, error: 'Enter a valid IP address (e.g. 100.x.y.z)' };
    }

    let host = cleaned;
    let explicitPort: number | null = null;
    const colonIdx = cleaned.lastIndexOf(':');
    if (colonIdx > 0) {
      host = cleaned.slice(0, colonIdx).trim();
      const parsedPort = Number(cleaned.slice(colonIdx + 1).trim());
      if (!Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65535) {
        return { ok: false, error: 'Invalid port number' };
      }
      explicitPort = parsedPort;
    }

    if (!host || !/^[a-zA-Z0-9.-]+$/.test(host)) {
      return { ok: false, error: 'Invalid IP address or hostname' };
    }

    const targetIsTs = isTailscaleIp(host);
    const isLocalLan = /^(192\.168\.|10\.|172\.(1[6-9]|2\d|3[01])\.|127\.)/.test(host);
    const probeTimeoutMs = targetIsTs || !isLocalLan ? 5000 : 2500;

    // Probe Android (:3103) & Desktop (:3102) in PARALLEL with 1 automatic quick retry on cold DERP/4G-5G timeout
    const candidatePorts = explicitPort ? [explicitPort] : [PORTS.android, PORTS.desktop];
    let probed = await probeHostPortsParallel(host, candidatePorts, probeTimeoutMs);
    if (!probed) {
      probed = await probeHostPortsParallel(host, candidatePorts, probeTimeoutMs);
    }

    if (!probed) {
      return { ok: false, error: `Could not reach Vela at ${cleaned}` };
    }

    const { health, port } = probed;
    if (health.deviceId === this.config.deviceId) {
      return { ok: false, error: 'Cannot pair with this PC itself' };
    }

    const peerKind: DeviceKind =
      health.service === 'vela-android'
        ? 'phone'
        : health.service === 'vela-desktop'
          ? 'pc'
          : port === PORTS.android
            ? 'phone'
            : 'pc';

    const existingPaired = this.pairedMap.get(health.deviceId);
    const existingDiscovered = this.discoveredPeers.get(health.deviceId);
    this.bleEngine.clearCooldown(computeDeviceIdHashHex(health.deviceId));
    const peerLanIp = targetIsTs
      ? (health.lanIp && isGenuineLanIp(health.lanIp) ? health.lanIp : '') ||
        existingDiscovered?.lanIp ||
        existingPaired?.lanIp ||
        ''
      : host;
    const peerTailscaleIp = targetIsTs
      ? host
      : (health.tailscaleIp && isTailscaleIp(health.tailscaleIp) ? health.tailscaleIp : '') ||
        existingDiscovered?.tailscaleIp ||
        existingPaired?.tailscaleIp ||
        '';

    // Smart reconnect when peer is already paired locally: update IP, mark online, verify remote auth (re-pair on 401)
    if (existingPaired) {
      if (targetIsTs) {
        existingPaired.tailscaleIp = host;
        if (health.lanIp && isGenuineLanIp(health.lanIp)) {
          existingPaired.lanIp = health.lanIp;
        }
      } else {
        existingPaired.lanIp = host;
        if (health.tailscaleIp && isTailscaleIp(health.tailscaleIp)) {
          existingPaired.tailscaleIp = health.tailscaleIp;
        }
      }
      existingPaired.httpPort = port;
      existingPaired.name = health.name || existingPaired.name;
      this.persistPaired();

      this.httpReachablePeers.set(health.deviceId, {
        online: true,
        route: targetIsTs ? 'tailscale' : 'lan',
        rttMs: health.rttMs,
        name: health.name,
        tsIp: targetIsTs ? host : existingPaired.tailscaleIp,
        lastChecked: Date.now(),
      });
      this.activeTargetId = health.deviceId;
      saveUserPreference(this.config.configPath, { activeTargetId: health.deviceId });
      this.rebuildDeviceList(true);

      const authStatus = await httpCheckPairedAuth(
        host,
        port,
        this.config.deviceId,
        this.config.name,
        existingPaired.sharedSecret,
        probeTimeoutMs
      );
      if (authStatus !== 'unpaired') {
        if (!existingPaired.certFingerprint && health.certFingerprint) {
          const dev = this.findDevice(health.deviceId);
          if (dev) void this.ensurePeerTlsPin(dev);
        }
        const routeLabel = targetIsTs ? 'Tailscale' : 'LAN';
        const message = `Connected to ${health.name} via ${routeLabel}`;
        this.showPassiveNotice(message);
        return { ok: true, peerName: health.name, alreadyPaired: true, message };
      }
      // Remote returned 401 (unpaired on remote side) -> fall through to send fresh 1-tap pair request!
    }

    const requestId = crypto.randomUUID();
    const code = generateSixDigitCode();
    const secret = crypto.randomBytes(32).toString('hex');

    const payload: PairRequestPayload = {
      requestId,
      fromId: this.config.deviceId,
      fromName: this.config.name,
      fromKind: 'pc',
      fromLanIp: this.config.lanIp,
      fromTailscaleIp: this.config.tailscaleIp,
      fromHttpPort: this.config.httpPort,
      fromHttpsPort: this.config.httpsPort,
      httpsPort: this.config.httpsPort,
      certFingerprint: this.tlsIdentity.certFingerprint,
      accentColor: this.config.accentColor,
      code,
      secret,
    };

    this.setPendingPair({
      request: {
        requestId,
        direction: 'outgoing',
        peerId: health.deviceId,
        peerName: health.name,
        peerKind,
        peerLanIp,
        peerTailscaleIp,
        peerHttpPort: port,
        ...(health.httpsPort ? { peerHttpsPort: health.httpsPort } : {}),
        ...(health.certFingerprint ? { peerCertFingerprint: health.certFingerprint } : {}),
        accentColor: existingPaired?.accentColor || '#0A59F7',
        code,
        createdAt: Date.now(),
      },
      secret,
      preferredRoute: targetIsTs ? 'tailscale' : 'lan',
    });

    const res = await this.sender.postJsonToPeer(
      {
        lanIp: targetIsTs ? '' : host,
        tailscaleIp: targetIsTs ? host : '',
        httpPort: port,
        route: targetIsTs ? 'tailscale' : 'lan',
      },
      PATHS.pairRequest,
      payload,
      {},
      targetIsTs
    );
    if (!res.ok) {
      this.setPendingPair(null);
      return { ok: false, error: res.error || `Could not send pair request to ${health.name}` };
    }
    return { ok: true, code, peerName: health.name };
  }

  private async respondPair(
    requestId: string,
    accepted: boolean
  ): Promise<{ ok: boolean; error?: string }> {
    const current = this.pendingPair;
    if (!current || (requestId && current.request.requestId !== requestId)) {
      if (!accepted && current) {
        this.setPendingPair(null);
        this.rebuildDeviceList(true);
      }
      return { ok: false, error: 'Pair request expired' };
    }

    const req = current.request;
    if (req.direction === 'outgoing') {
      // Allow user to cancel an outgoing pending pair cleanly so they can retry immediately
      this.setPendingPair(null);
      this.rebuildDeviceList(true);
      return { ok: true };
    }

    if (accepted) {
      const existing = this.pairedMap.get(req.peerId);
      const lanCandidate =
        req.peerLanIp && !isTailscaleIp(req.peerLanIp) ? req.peerLanIp : '';
      const tsCandidate =
        req.peerTailscaleIp && isTailscaleIp(req.peerTailscaleIp)
          ? req.peerTailscaleIp
          : isTailscaleIp(req.peerLanIp)
            ? req.peerLanIp
            : '';

      const peerFp =
        normalizeCertFingerprint(req.peerCertFingerprint) ||
        normalizeCertFingerprint(existing?.certFingerprint);
      const peerHttpsPort =
        req.peerHttpsPort ||
        existing?.httpsPort ||
        (peerFp ? req.peerHttpPort + PORTS.httpsPortOffset : undefined);

      this.upsertPairedDevice({
        deviceId: req.peerId,
        name: req.peerName,
        kind: req.peerKind,
        sharedSecret: current.secret,
        lanIp: lanCandidate || existing?.lanIp || '',
        tailscaleIp: tsCandidate || existing?.tailscaleIp || '',
        httpPort: req.peerHttpPort,
        ...(peerHttpsPort ? { httpsPort: peerHttpsPort } : {}),
        ...(peerFp ? { certFingerprint: peerFp } : {}),
        accentColor: req.accentColor,
        pairedAt: Date.now(),
      });
      this.activeTargetId = req.peerId;
      saveUserPreference(this.config.configPath, { activeTargetId: req.peerId });
    } else {
      this.bleEngine.triggerCooldown(computeDeviceIdHashHex(req.peerId), Date.now());
    }

    const respPayload: PairRespondPayload = {
      requestId,
      fromId: this.config.deviceId,
      fromName: this.config.name,
      fromKind: 'pc',
      fromLanIp: this.config.lanIp,
      fromTailscaleIp: this.config.tailscaleIp,
      fromHttpPort: this.config.httpPort,
      fromHttpsPort: this.config.httpsPort,
      httpsPort: this.config.httpsPort,
      certFingerprint: this.tlsIdentity.certFingerprint,
      accentColor: this.config.accentColor,
      accepted,
    };

    this.setPendingPair(null);
    this.rebuildDeviceList(true);

    const latestPeer = this.findDevice(req.peerId);
    const preferTs = current.preferredRoute === 'tailscale' || !req.peerLanIp;
    const res = await this.sender.postJsonToPeer(
      {
        lanIp: req.peerLanIp || latestPeer?.lanIp || '',
        tailscaleIp: req.peerTailscaleIp || latestPeer?.tailscaleIp || '',
        httpPort: req.peerHttpPort || latestPeer?.httpPort || PORTS.android,
        route: preferTs ? 'tailscale' : undefined,
      },
      PATHS.pairRespond,
      respPayload,
      {},
      preferTs
    );

    if (accepted) {
      this.showPassiveNotice(`Paired with ${req.peerName}`);
      void this.pollManualPeersReachability();
      void this.refreshProbes();
    }
    return res.ok ? { ok: true } : { ok: true, error: res.error };
  }

  private async unpairDevice(deviceId: string): Promise<{ ok: boolean }> {
    const existing = this.pairedMap.get(deviceId);
    if (!existing) return { ok: true };

    this.pairedMap.delete(deviceId);
    this.persistPaired();
    if (this.activeTargetId === deviceId) {
      this.activeTargetId = null;
      saveUserPreference(this.config.configPath, { activeTargetId: null });
    }
    this.rebuildDeviceList(true);

    const peer = this.findDevice(deviceId) || existing;
    void this.sender.postJsonToPeer(
      {
        lanIp: peer.lanIp,
        tailscaleIp: peer.tailscaleIp,
        httpPort: peer.httpPort,
      },
      PATHS.pairUnpair,
      { fromId: this.config.deviceId },
      {
        [HEADERS.senderId]: this.config.deviceId,
        [HEADERS.token]: existing.sharedSecret,
      }
    );
    return { ok: true };
  }

  private wireNetworkEvents(): void {
    this.discovery.on('status', () => {
      this.updateTrayMenu();
      this.broadcastState();
    });

    this.discovery.on('peers', (peers: DeviceRecord[]) => {
      this.discoveredPeers.clear();
      for (const p of peers) {
        this.discoveredPeers.set(p.deviceId, p);
      }
      this.rebuildDeviceList(true);
      void this.refreshProbes();
    });

    this.signaling.on('status', () => {
      this.updateTrayMenu();
      this.broadcastState();
    });

    this.signaling.on('devices', (devices: DeviceRecord[]) => {
      this.signalingPeers.clear();
      for (const d of devices) {
        this.signalingPeers.set(d.deviceId, d);
      }
      this.rebuildDeviceList(true);
      void this.refreshProbes();
    });

    this.signaling.on('beam_prepare', (msg: WsBeamPrepareMessage) => {
      if (
        msg.toId !== this.config.deviceId ||
        msg.fromId === this.config.deviceId ||
        this.sentTransferIds.has(msg.transferId) ||
        this.receiver.isTransferAborted(msg.transferId) ||
        !this.pairedMap.has(msg.fromId)
      ) {
        return;
      }

      if (
        this.completedTransferIds.has(msg.transferId) ||
        (this.activeIncoming?.transferId === msg.transferId &&
          this.activeIncoming.status === 'complete')
      ) {
        if (
          this.activeIncoming?.transferId === msg.transferId &&
          msg.thumbBase64 &&
          !this.activeIncoming.thumbBase64
        ) {
          this.activeIncoming.thumbBase64 = msg.thumbBase64;
          this.broadcastState();
        }
        return;
      }

      const baseDropLabel = path.basename(this.config.dropDir) || 'Vela';
      const defaultSavedFolder = this.sortByCategory
        ? `${baseDropLabel}/${classifyFileCategory(msg.filename, msg.mime)}`
        : baseDropLabel;

      this.activeIncoming = {
        transferId: msg.transferId,
        fromId: msg.fromId,
        fromName: msg.fromName || this.getPeerName(msg.fromId),
        kind: msg.kind,
        filename: msg.filename,
        mime: msg.mime,
        sizeBytes: msg.sizeBytes,
        receivedBytes: 0,
        pct: 0,
        via: 'direct_lan',
        thumbBase64: msg.thumbBase64,
        textPreview: msg.textPreview,
        savedFolder: defaultSavedFolder,
        status: 'receiving',
        startedAt: Date.now(),
      };
      this.activateCapsuleMode();
    });

    this.signaling.on('beam_progress', (msg: WsBeamProgressMessage) => {
      if (
        msg.toId !== this.config.deviceId ||
        msg.fromId === this.config.deviceId ||
        this.sentTransferIds.has(msg.transferId) ||
        this.receiver.isTransferAborted(msg.transferId)
      ) {
        return;
      }
      if (this.activeIncoming && this.activeIncoming.transferId === msg.transferId) {
        this.activeIncoming.receivedBytes = Math.max(
          this.activeIncoming.receivedBytes,
          msg.sentBytes
        );
        this.activeIncoming.pct = Math.max(this.activeIncoming.pct, msg.pct);
        this.broadcastState();
      }
    });

    this.signaling.on('beam_complete', (msg: WsBeamCompleteMessage) => {
      if (
        msg.toId !== this.config.deviceId ||
        msg.fromId === this.config.deviceId ||
        this.sentTransferIds.has(msg.transferId) ||
        this.receiver.isTransferAborted(msg.transferId) ||
        !this.pairedMap.has(msg.fromId)
      ) {
        return;
      }
      if (!this.activeIncoming || this.activeIncoming.transferId !== msg.transferId) return;

      this.activeIncoming.via = msg.via;
      if (msg.savedPath && !this.activeIncoming.savedPath) {
        this.activeIncoming.savedPath = msg.savedPath;
      }
      if (msg.savedFolder) {
        this.activeIncoming.savedFolder = msg.savedFolder;
      }
      if (msg.ok) {
        const alreadyComplete = this.activeIncoming.status === 'complete';
        this.activeIncoming.pct = 100;
        this.activeIncoming.status = 'complete';
        if (!alreadyComplete) {
          this.activeIncoming.completedAt = Date.now();
        }
      } else {
        this.activeIncoming.status = 'error';
        this.activeIncoming.error = msg.error || 'Transfer failed';
      }
      this.activateCapsuleMode();
    });

    this.signaling.on('beam_clipboard', (msg: WsBeamClipboardMessage) => {
      if (msg.fromId === this.config.deviceId || !this.pairedMap.has(msg.fromId)) return;
      const targetedToUs =
        !msg.toId ||
        msg.toId === 'all' ||
        msg.toId === '*' ||
        msg.toId === this.config.deviceId;
      if (!targetedToUs) return;

      this.handleIncomingClipboard({
        transferId: msg.transferId,
        fromId: msg.fromId,
        fromName: msg.fromName,
        text: msg.text,
        passive: Boolean(msg.passive),
        hash: msg.hash,
        via: this.signaling.route === 'tailscale' ? 'direct_tailscale' : 'direct_lan',
      });
    });

    // Pairing events on Local HTTP Receiver
    this.receiver.on(
      'pair_request',
      (payload: PairRequestPayload, meta?: { remoteIp?: string; remoteIsTs?: boolean }) => {
        if (payload.fromId === this.config.deviceId) return;
        const remoteIsTs =
          meta?.remoteIsTs ?? (!payload.fromLanIp && Boolean(payload.fromTailscaleIp));

        if (!remoteIsTs && payload.fromLanIp) {
          // Only upsert genuine non-Tailscale LAN peers into discoveredPeers (never poison LAN map with Tailscale!)
          const prevDisc = this.discoveredPeers.get(payload.fromId);
          this.discoveredPeers.set(payload.fromId, {
            deviceId: payload.fromId,
            name: payload.fromName || prevDisc?.name || payload.fromId,
            kind: payload.fromKind,
            online: true,
            paired: this.pairedMap.has(payload.fromId),
            lanIp: payload.fromLanIp || prevDisc?.lanIp || '',
            tailscaleIp: payload.fromTailscaleIp || prevDisc?.tailscaleIp || '',
            httpPort: payload.fromHttpPort || prevDisc?.httpPort || PORTS.android,
            rttMs: prevDisc?.rttMs ?? 4,
            lastSeen: Date.now(),
            accentColor: payload.accentColor || prevDisc?.accentColor || '#0A59F7',
          });
        } else {
          // Record Tailscale reachability cleanly in httpReachablePeers instead of LAN discoveredPeers
          const tsIp =
            (meta?.remoteIp && isTailscaleIp(meta.remoteIp) ? meta.remoteIp : '') ||
            payload.fromTailscaleIp ||
            '';
          this.httpReachablePeers.set(payload.fromId, {
            online: true,
            route: 'tailscale',
            rttMs: 30,
            name: payload.fromName,
            tsIp,
            lastChecked: Date.now(),
          });
        }

        const reqHttpsPort = payload.httpsPort || payload.fromHttpsPort;
        const reqFp = normalizeCertFingerprint(payload.certFingerprint);
        this.rebuildDeviceList(false);
        this.setPendingPair({
          request: {
            requestId: payload.requestId,
            direction: 'incoming',
            peerId: payload.fromId,
            peerName: payload.fromName,
            peerKind: payload.fromKind,
            peerLanIp: remoteIsTs ? '' : payload.fromLanIp,
            peerTailscaleIp: payload.fromTailscaleIp,
            peerHttpPort: payload.fromHttpPort,
            ...(reqHttpsPort ? { peerHttpsPort: reqHttpsPort } : {}),
            ...(reqFp ? { peerCertFingerprint: reqFp } : {}),
            accentColor: payload.accentColor,
            code: payload.code,
            createdAt: Date.now(),
          },
          secret: payload.secret,
          preferredRoute: remoteIsTs ? 'tailscale' : 'lan',
        });
      }
    );

    this.receiver.on(
      'pair_respond',
      (payload: PairRespondPayload, meta?: { remoteIp?: string; remoteIsTs?: boolean }) => {
        const cur = this.pendingPair;
        if (!cur || cur.request.requestId !== payload.requestId) return;

        if (payload.accepted) {
          const existing = this.pairedMap.get(payload.fromId);
          const remoteIsTs = Boolean(meta?.remoteIsTs || cur.preferredRoute === 'tailscale');
          const lanCandidate =
            payload.fromLanIp && !isTailscaleIp(payload.fromLanIp)
              ? payload.fromLanIp
              : cur.request.peerLanIp && !isTailscaleIp(cur.request.peerLanIp)
                ? cur.request.peerLanIp
                : '';
          const tsCandidate =
            payload.fromTailscaleIp && isTailscaleIp(payload.fromTailscaleIp)
              ? payload.fromTailscaleIp
              : meta?.remoteIp && isTailscaleIp(meta.remoteIp)
                ? meta.remoteIp
                : isTailscaleIp(payload.fromLanIp)
                  ? payload.fromLanIp
                  : cur.request.peerTailscaleIp && isTailscaleIp(cur.request.peerTailscaleIp)
                    ? cur.request.peerTailscaleIp
                    : '';

          const peerHttpPort = payload.fromHttpPort || cur.request.peerHttpPort;
          const peerFp =
            normalizeCertFingerprint(payload.certFingerprint) ||
            normalizeCertFingerprint(cur.request.peerCertFingerprint) ||
            normalizeCertFingerprint(existing?.certFingerprint);
          const peerHttpsPort =
            payload.httpsPort ||
            payload.fromHttpsPort ||
            cur.request.peerHttpsPort ||
            existing?.httpsPort ||
            (peerFp ? peerHttpPort + PORTS.httpsPortOffset : undefined);

          this.upsertPairedDevice({
            deviceId: payload.fromId,
            name: payload.fromName,
            kind: payload.fromKind,
            sharedSecret: cur.secret,
            lanIp: lanCandidate || existing?.lanIp || '',
            tailscaleIp: tsCandidate || existing?.tailscaleIp || '',
            httpPort: peerHttpPort,
            ...(peerHttpsPort ? { httpsPort: peerHttpsPort } : {}),
            ...(peerFp ? { certFingerprint: peerFp } : {}),
            accentColor: payload.accentColor,
            pairedAt: Date.now(),
          });
          if (remoteIsTs && tsCandidate) {
            this.httpReachablePeers.set(payload.fromId, {
              online: true,
              route: 'tailscale',
              rttMs: 30,
              name: payload.fromName,
              tsIp: tsCandidate,
              lastChecked: Date.now(),
            });
          }
          this.activeTargetId = payload.fromId;
          saveUserPreference(this.config.configPath, { activeTargetId: payload.fromId });
          this.setPendingPair(null);
          this.rebuildDeviceList(true);
          this.showPassiveNotice(`Paired with ${payload.fromName}`);
          void this.pollManualPeersReachability();
          void this.refreshProbes();
        } else {
          this.setPendingPair(null);
          this.showPassiveNotice(`${payload.fromName} declined pairing`);
        }
      }
    );

    this.receiver.on('pair_unpair', (peerId: string) => {
      if (this.pairedMap.delete(peerId)) {
        this.persistPaired();
        if (this.activeTargetId === peerId) {
          this.activeTargetId = null;
          saveUserPreference(this.config.configPath, { activeTargetId: null });
        }
        this.rebuildDeviceList(true);
      }
    });

    // Local HTTP Receiver events (direct LAN / Tailscale uploads & v8 batch sync from paired peers)
    this.receiver.on('batch_announce', (ev: IncomingBatchAnnounceEvent) => {
      const { payload, via } = ev;
      if (payload.totalFiles <= 1) return;
      this.clearBatchPeelTimers();
      this.clearIncomingDismissTimers();
      this.incomingClosing = false;
      this.activeIncoming = null;
      this.batchSpeedSamples = [{ ts: Date.now(), bytes: 0 }];
      this.batchSavedDirs.clear();

      const items: IncomingBatchItemState[] = payload.items.map((it, idx) => ({
        index: typeof it.index === 'number' ? it.index : idx,
        transferId: it.transferId,
        filename: it.filename,
        mime: it.mime,
        kind: it.kind,
        sizeBytes: it.sizeBytes,
        receivedBytes: 0,
        pct: 0,
        thumbBase64: it.thumbBase64,
        status: 'queued',
      }));

      this.activeIncomingBatch = {
        batchId: payload.batchId,
        fromId: payload.fromId,
        fromName: payload.fromName || this.getPeerName(payload.fromId),
        via,
        totalFiles: Math.max(payload.totalFiles, items.length),
        totalBytes: payload.totalBytes,
        receivedBytes: 0,
        pct: 0,
        speedMBps: 0,
        currentIndex: 0,
        completedCount: 0,
        failedCount: 0,
        saveDir: this.config.dropDir,
        status: 'receiving',
        items,
        startedAt: Date.now(),
      };
      this.activateCapsuleMode();
    });

    this.receiver.on('batch_cancel', (payload: BatchCancelPayload) => {
      // 2-way cancel: if we are currently the SENDER for this batchId or single transferId, route to BeamSender!
      if (this.sender.handleRemoteBatchCancel(payload)) {
        return;
      }
      const batchId = (payload.batchId || '').trim();
      const transferId = (payload.transferId || '').trim();
      const scope = payload.scope === 'item' ? 'item' : 'all';

      if (batchId && this.activeIncomingBatch?.batchId === batchId) {
        if (scope === 'item') {
          this.skipIncomingBatchItemLocal(batchId, transferId || undefined, false);
        } else {
          this.cancelIncomingBatchLocal(batchId, false);
        }
        return;
      }

      if (transferId) {
        if (this.activeIncomingBatch?.items.some((it) => it.transferId === transferId)) {
          this.skipIncomingBatchItemLocal(this.activeIncomingBatch.batchId, transferId, false);
        } else {
          this.cancelIncomingSingleLocal(transferId, false);
        }
      }
    });

    this.receiver.on('upload_start', (ev: IncomingUploadStart) => {
      if (
        this.receiver.isTransferAborted(ev.transferId) ||
        (ev.batch && this.receiver.isBatchCancelled(ev.batch.batchId))
      ) {
        return;
      }
      if (ev.batch && ev.batch.total > 1) {
        this.handleBatchUploadStart(ev);
        return;
      }

      const existing =
        this.activeIncoming && this.activeIncoming.transferId === ev.transferId
          ? this.activeIncoming
          : null;
      if (existing && existing.status === 'complete') return;

      this.activeIncoming = {
        transferId: ev.transferId,
        fromId: ev.fromId,
        fromName: ev.fromNameOverride || existing?.fromName || this.getPeerName(ev.fromId),
        kind: existing?.kind || (isImageMime(ev.mime, ev.filename) ? 'image' : 'file'),
        filename: ev.filename,
        mime: ev.mime,
        sizeBytes: ev.sizeBytes || existing?.sizeBytes || 0,
        receivedBytes: 0,
        pct: 1,
        via: ev.via,
        thumbBase64: existing?.thumbBase64,
        savedFolder: ev.savedFolder,
        status: 'receiving',
        startedAt: existing?.startedAt || Date.now(),
      };
      this.activateCapsuleMode();
    });

    this.receiver.on('upload_progress', (ev: IncomingUploadProgress) => {
      if (
        this.receiver.isTransferAborted(ev.transferId) ||
        (ev.batch && this.receiver.isBatchCancelled(ev.batch.batchId))
      ) {
        return;
      }
      if (ev.batch && this.activeIncomingBatch?.batchId === ev.batch.batchId) {
        this.handleBatchUploadProgress(ev);
        return;
      }
      if (this.activeIncoming && this.activeIncoming.transferId === ev.transferId) {
        this.activeIncoming.receivedBytes = ev.receivedBytes;
        if (ev.totalBytes > 0) this.activeIncoming.sizeBytes = ev.totalBytes;
        this.activeIncoming.pct = ev.pct;
        this.broadcastState();
      }
    });

    this.receiver.on('upload_complete', (ev: IncomingUploadComplete) => {
      if (
        this.receiver.isTransferAborted(ev.transferId) ||
        (ev.batch && this.receiver.isBatchCancelled(ev.batch.batchId))
      ) {
        fs.unlink(ev.savedPath, () => {});
        return;
      }
      if (ev.batch && this.activeIncomingBatch?.batchId === ev.batch.batchId) {
        this.handleBatchUploadComplete(ev);
        return;
      }

      this.completedTransferIds.add(ev.transferId);
      if (this.completedTransferIds.size > 60) {
        const first = this.completedTransferIds.values().next().value;
        if (first) this.completedTransferIds.delete(first);
      }

      this.win32.refreshExplorer(ev.savedDir);

      if (isImageMime(ev.mime, ev.filename)) {
        void this.autoCopyReceivedImage(ev.savedPath);
      } else if (ev.mime.startsWith('text/') && ev.sizeBytes > 0 && ev.sizeBytes <= 256 * 1024) {
        try {
          const txt = fs.readFileSync(ev.savedPath, 'utf8');
          if (txt.length > 0) {
            const hash = sha256Hex(txt);
            this.lastIncomingClipHash = hash;
            this.lastObservedClipHash = hash;
            this.lastIncomingClipAt = Date.now();
            clipboard.writeText(txt);
          }
        } catch {
          void this.win32.copyFilesToClipboard([ev.savedPath]);
        }
      } else {
        void this.win32.copyFilesToClipboard([ev.savedPath]);
      }

      const existing =
        this.activeIncoming && this.activeIncoming.transferId === ev.transferId
          ? this.activeIncoming
          : null;

      const kind: TransferKind =
        existing?.kind || (isImageMime(ev.mime, ev.filename) ? 'image' : 'file');
      const thumb = ev.thumbBase64 || existing?.thumbBase64;
      const fromName = ev.fromNameOverride || existing?.fromName || this.getPeerName(ev.fromId);

      this.activeIncoming = {
        transferId: ev.transferId,
        fromId: ev.fromId,
        fromName,
        kind,
        filename: ev.filename,
        mime: ev.mime,
        sizeBytes: ev.sizeBytes,
        receivedBytes: ev.sizeBytes,
        pct: 100,
        via: ev.via,
        thumbBase64: thumb,
        savedPath: ev.savedPath,
        savedFolder: ev.savedFolder,
        status: 'complete',
        startedAt: existing?.startedAt || Date.now(),
        completedAt: Date.now(),
      };

      const isPlainTextFile =
        ev.mime.startsWith('text/') || /\.(txt|md|log|csv|json|xml|yaml|yml)$/i.test(ev.filename);
      if (
        this.autoOpenReceived &&
        !isPlainTextFile &&
        !process.argv.includes('--capture-only') &&
        ev.savedPath &&
        fs.existsSync(ev.savedPath)
      ) {
        const pathToReveal = ev.savedPath;
        setTimeout(() => {
          if (fs.existsSync(pathToReveal)) {
            shell.showItemInFolder(pathToReveal);
          }
        }, 550);
      }

      this.pushHistory({
        id: ev.transferId,
        direction: 'in',
        peerId: ev.fromId,
        peerName: fromName,
        kind,
        filename: ev.filename,
        sizeBytes: ev.sizeBytes,
        via: ev.via,
        savedPath: ev.savedPath,
        savedFolder: ev.savedFolder,
        thumbBase64: thumb,
        ok: true,
        timestamp: Date.now(),
      });

      this.activateCapsuleMode();
    });

    this.receiver.on(
      'upload_error',
      (ev: { transferId: string; error: string; batch?: { batchId: string; index: number } }) => {
        // Bounded abortedTransferIds guard: NEVER show error card or revive zombie card after cancel!
        if (
          this.receiver.isTransferAborted(ev.transferId) ||
          (ev.batch && this.receiver.isBatchCancelled(ev.batch.batchId))
        ) {
          return;
        }
        if (ev.batch && this.activeIncomingBatch?.batchId === ev.batch.batchId) {
          this.handleBatchUploadError(ev.batch.batchId, ev.transferId, ev.batch.index, ev.error);
          return;
        }
        if (this.activeIncoming && this.activeIncoming.transferId === ev.transferId) {
          this.activeIncoming.status = 'error';
          this.activeIncoming.error = ev.error;
          this.scheduleIncomingAutoDismiss();
          this.broadcastState();
        }
      }
    );

    this.receiver.on('clipboard', (ev) => {
      this.handleIncomingClipboard({
        transferId: ev.transferId,
        fromId: ev.fromId,
        fromName: ev.fromName,
        text: ev.text,
        passive: Boolean(ev.passive),
        hash: ev.hash,
        via: ev.via,
      });
    });

    this.receiver.on('clipboard_image', (ev: IncomingClipboardImageEvent) => {
      this.handleIncomingClipboardImage(ev);
    });
  }

  private computeBatchSpeedMBps(totalReceivedBytes: number): number {
    const now = Date.now();
    this.batchSpeedSamples.push({ ts: now, bytes: totalReceivedBytes });
    const cutoff = now - 1200;
    while (this.batchSpeedSamples.length > 2 && this.batchSpeedSamples[0].ts < cutoff) {
      this.batchSpeedSamples.shift();
    }
    if (this.batchSpeedSamples.length < 2) return 0;
    const first = this.batchSpeedSamples[0];
    const dtSec = Math.max(0.05, (now - first.ts) / 1000);
    const delta = Math.max(0, totalReceivedBytes - first.bytes);
    return Math.round((delta / (1024 * 1024) / dtSec) * 10) / 10;
  }

  private findOrCreateBatchItem(
    batch: IncomingBatchState,
    transferId: string,
    index: number,
    defaults: Partial<IncomingBatchItemState>
  ): IncomingBatchItemState {
    let item =
      batch.items.find((it) => it.transferId === transferId) ||
      batch.items.find((it) => it.index === index);
    if (!item) {
      item = {
        index,
        transferId,
        filename: defaults.filename || `File ${index + 1}`,
        mime: defaults.mime || 'application/octet-stream',
        kind: defaults.kind || 'file',
        sizeBytes: defaults.sizeBytes || 0,
        receivedBytes: 0,
        pct: 0,
        status: 'queued',
      };
      batch.items.push(item);
      batch.items.sort((a, b) => a.index - b.index);
    }
    return item;
  }

  private resolvePeerRecordForNotify(peerId: string): (DeviceRecord & { route?: string }) | null {
    const live = this.findDevice(peerId);
    if (live && (live.lanIp || live.tailscaleIp) && live.httpPort) {
      return live;
    }
    const paired = this.pairedMap.get(peerId);
    if (paired && (paired.lanIp || paired.tailscaleIp) && paired.httpPort) {
      return {
        deviceId: paired.deviceId,
        name: paired.name,
        kind: paired.kind,
        online: true,
        paired: true,
        lanIp: paired.lanIp,
        tailscaleIp: paired.tailscaleIp,
        httpPort: paired.httpPort,
        rttMs: null,
        lastSeen: Date.now(),
        accentColor: paired.accentColor,
      };
    }
    return null;
  }

  private skipIncomingBatchItemLocal(
    batchId: string,
    transferId: string | undefined,
    notifySender: boolean
  ): { ok: boolean } {
    const batch = this.activeIncomingBatch;
    if (!batch || batch.batchId !== batchId) return { ok: false };

    const targetItem =
      (transferId ? batch.items.find((it) => it.transferId === transferId) : undefined) ||
      batch.items.find(
        (it) => it.status === 'receiving' || it.status === 'queued' || it.status === 'peeling'
      );
    if (!targetItem) return { ok: false };

    // Immediately abort active socket + delete partial file + record 409 skip guard
    this.receiver.markTransferSkipped(targetItem.transferId);

    const peelKey = `${batchId}:${targetItem.transferId}`;
    const peelTimer = this.batchPeelTimers.get(peelKey);
    if (peelTimer) {
      clearTimeout(peelTimer);
      this.batchPeelTimers.delete(peelKey);
    }

    // Optimistic 0ms pop so next queued card springs forward immediately
    if (targetItem.status !== 'complete' && targetItem.status !== 'skipped') {
      targetItem.status = 'skipped';
      targetItem.receivedBytes = 0;
      targetItem.pct = 0;
      batch.skippedCount = (batch.skippedCount || 0) + 1;
    }

    if (notifySender) {
      const senderPeer = this.resolvePeerRecordForNotify(batch.fromId);
      if (senderPeer) {
        void this.sender.sendBatchCancelToPeer(senderPeer, {
          batchId,
          fromId: this.config.deviceId,
          scope: 'item',
          transferId: targetItem.transferId,
          reason: 'receiver_skipped',
        });
      }
    }

    this.recomputeBatchAggregates(batch);
    const hasRemaining = batch.items.some(
      (it) => it.status === 'queued' || it.status === 'receiving' || it.status === 'peeling'
    );
    if (!hasRemaining) {
      if (batch.completedCount > 0) {
        batch.status = 'complete';
        batch.pct = 100;
        batch.completedAt = Date.now();
        this.activateCapsuleMode();
      } else {
        this.dismissCapsule(batchId);
      }
    } else {
      const nextActive = batch.items.find(
        (it) => it.status === 'receiving' || it.status === 'queued'
      );
      if (nextActive) batch.currentIndex = nextActive.index;
      this.broadcastState();
    }
    return { ok: true };
  }

  private cancelIncomingSingleLocal(transferId: string, notifySender: boolean): { ok: boolean } {
    const tid = (transferId || this.activeIncoming?.transferId || '').trim();
    if (!tid) return { ok: false };

    const inc = this.activeIncoming && this.activeIncoming.transferId === tid ? this.activeIncoming : null;
    // Record into bounded abortedTransferIds BEFORE tearing down the HTTP socket!
    this.receiver.markTransferAborted(tid);

    if (notifySender && inc?.fromId) {
      const senderPeer = this.resolvePeerRecordForNotify(inc.fromId);
      if (senderPeer) {
        void this.sender.sendBatchCancelToPeer(senderPeer, {
          batchId: '',
          fromId: this.config.deviceId,
          scope: 'item',
          transferId: tid,
          reason: 'receiver_cancelled',
        });
      }
    }

    if (inc) {
      this.dismissCapsule(tid);
    }
    return { ok: true };
  }

  private cancelIncomingBatchLocal(batchId: string, notifySender: boolean): { ok: boolean } {
    const batch = this.activeIncomingBatch;
    if (!batch || batch.batchId !== batchId) return { ok: false };

    this.receiver.markBatchCancelled(batchId);
    this.clearBatchPeelTimers();

    for (const item of batch.items) {
      if (item.status === 'queued' || item.status === 'receiving' || item.status === 'peeling') {
        item.status = 'cancelled';
        item.receivedBytes = 0;
        item.pct = 0;
      }
    }

    if (notifySender) {
      const senderPeer = this.resolvePeerRecordForNotify(batch.fromId);
      if (senderPeer) {
        void this.sender.sendBatchCancelToPeer(senderPeer, {
          batchId,
          fromId: this.config.deviceId,
          scope: 'all',
          reason: 'receiver_cancelled',
        });
      }
    }

    this.recomputeBatchAggregates(batch);
    if (batch.completedCount >= 1) {
      batch.status = 'cancelled';
      batch.completedAt = Date.now();
      this.activateCapsuleMode();
    } else {
      this.dismissCapsule(batch.batchId);
    }
    return { ok: true };
  }

  private recomputeBatchAggregates(batch: IncomingBatchState): void {
    const activeItems = batch.items.filter(
      (it) => it.status !== 'skipped' && it.status !== 'cancelled'
    );
    const received = activeItems.reduce((sum, it) => sum + Math.max(0, it.receivedBytes), 0);
    const activeTotal = activeItems.reduce((sum, it) => sum + Math.max(0, it.sizeBytes), 0);
    const total = activeTotal > 0 ? activeTotal : batch.totalBytes;
    batch.totalBytes = total;
    batch.receivedBytes = received;
    batch.pct =
      total > 0
        ? Math.min(batch.status === 'complete' ? 100 : 99, Math.round((received / total) * 100))
        : batch.totalFiles > 0
          ? Math.round((batch.completedCount / batch.totalFiles) * 100)
          : 0;
    batch.speedMBps = this.computeBatchSpeedMBps(received);
  }

  private handleBatchUploadStart(ev: IncomingUploadStart): void {
    const meta = ev.batch!;
    let isNewBatch = false;
    if (!this.activeIncomingBatch || this.activeIncomingBatch.batchId !== meta.batchId) {
      isNewBatch = true;
      this.clearBatchPeelTimers();
      this.clearIncomingDismissTimers();
      this.incomingClosing = false;
      this.activeIncoming = null;
      this.batchSpeedSamples = [{ ts: Date.now(), bytes: 0 }];
      this.batchSavedDirs.clear();

      const placeholderItems: IncomingBatchItemState[] = Array.from(
        { length: meta.total },
        (_, idx) => ({
          index: idx,
          transferId: idx === meta.index ? ev.transferId : `${meta.batchId}-${idx}`,
          filename: idx === meta.index ? ev.filename : `Queued item ${idx + 1}`,
          mime: idx === meta.index ? ev.mime : 'application/octet-stream',
          kind:
            idx === meta.index && isImageMime(ev.mime, ev.filename) ? 'image' : 'file',
          sizeBytes: idx === meta.index ? ev.sizeBytes : 0,
          receivedBytes: 0,
          pct: 0,
          status: 'queued',
        })
      );

      this.activeIncomingBatch = {
        batchId: meta.batchId,
        fromId: ev.fromId,
        fromName: this.getPeerName(ev.fromId),
        via: ev.via,
        totalFiles: meta.total,
        totalBytes: meta.totalBytes,
        receivedBytes: 0,
        pct: 0,
        speedMBps: 0,
        currentIndex: meta.index,
        completedCount: 0,
        failedCount: 0,
        saveDir: this.config.dropDir,
        status: 'receiving',
        items: placeholderItems,
        startedAt: Date.now(),
      };
    }

    const batch = this.activeIncomingBatch;
    batch.via = ev.via;
    batch.currentIndex = meta.index;
    const item = this.findOrCreateBatchItem(batch, ev.transferId, meta.index, {
      filename: ev.filename,
      mime: ev.mime,
      kind: isImageMime(ev.mime, ev.filename) ? 'image' : 'file',
      sizeBytes: ev.sizeBytes,
    });
    if (item.status === 'skipped' || item.status === 'cancelled') return;
    item.transferId = ev.transferId;
    item.filename = ev.filename;
    item.mime = ev.mime;
    item.kind = isImageMime(ev.mime, ev.filename) ? 'image' : 'file';
    if (ev.sizeBytes > 0) item.sizeBytes = ev.sizeBytes;
    item.savedFolder = ev.savedFolder;
    item.status = 'receiving';
    item.pct = Math.max(1, item.pct);

    if (isNewBatch || this.overlayMode !== 'capsule') {
      this.activateCapsuleMode();
    } else {
      this.broadcastState();
    }
  }

  private handleBatchUploadProgress(ev: IncomingUploadProgress): void {
    const batch = this.activeIncomingBatch;
    if (!batch || !ev.batch || batch.batchId !== ev.batch.batchId) return;
    const item =
      batch.items.find((it) => it.transferId === ev.transferId) ||
      batch.items.find((it) => it.index === ev.batch!.index);
    if (!item || item.status === 'skipped' || item.status === 'cancelled') return;

    item.receivedBytes = ev.receivedBytes;
    if (ev.totalBytes > 0) item.sizeBytes = ev.totalBytes;
    item.pct = ev.pct;
    this.recomputeBatchAggregates(batch);

    const now = Date.now();
    if (now - this.lastBatchProgressBroadcast >= 55) {
      this.lastBatchProgressBroadcast = now;
      this.broadcastState();
    }
  }

  private maybeFinalizeBatch(batch: IncomingBatchState): void {
    const remaining = batch.items.some(
      (it) => it.status === 'queued' || it.status === 'receiving' || it.status === 'peeling'
    );
    if (
      !remaining ||
      batch.completedCount + (batch.skippedCount || 0) + batch.failedCount >= batch.totalFiles
    ) {
      if (batch.completedCount > 0) {
        batch.status = 'complete';
        batch.pct = 100;
        batch.completedAt = Date.now();
        this.activateCapsuleMode();
      } else {
        this.dismissCapsule(batch.batchId);
      }
    } else {
      const nextActive = batch.items.find(
        (it) => it.status === 'receiving' || it.status === 'queued'
      );
      if (nextActive) batch.currentIndex = nextActive.index;
      this.broadcastState();
    }
  }

  private handleBatchUploadComplete(ev: IncomingUploadComplete): void {
    const batch = this.activeIncomingBatch;
    if (!batch || !ev.batch || batch.batchId !== ev.batch.batchId) return;

    this.completedTransferIds.add(ev.transferId);
    this.win32.refreshExplorer(ev.savedDir);
    if (ev.savedDir) {
      this.batchSavedDirs.add(ev.savedDir);
      batch.saveDir = this.batchSavedDirs.size === 1 ? ev.savedDir : this.config.dropDir;
    }

    const item = this.findOrCreateBatchItem(batch, ev.transferId, ev.batch.index, {
      filename: ev.filename,
      mime: ev.mime,
      kind: isImageMime(ev.mime, ev.filename) ? 'image' : 'file',
      sizeBytes: ev.sizeBytes,
    });
    if (item.status === 'skipped' || item.status === 'cancelled') return;
    item.filename = ev.filename;
    item.sizeBytes = ev.sizeBytes;
    item.receivedBytes = ev.sizeBytes;
    item.pct = 100;
    item.savedPath = ev.savedPath;
    item.savedFolder = ev.savedFolder;
    if (ev.thumbBase64) item.thumbBase64 = ev.thumbBase64;
    item.status = 'peeling';

    this.recomputeBatchAggregates(batch);

    this.pushHistory({
      id: ev.transferId,
      direction: 'in',
      peerId: ev.fromId,
      peerName: batch.fromName,
      kind: item.kind,
      filename: ev.filename,
      sizeBytes: ev.sizeBytes,
      via: ev.via,
      savedPath: ev.savedPath,
      savedFolder: ev.savedFolder,
      thumbBase64: item.thumbBase64,
      ok: true,
      timestamp: Date.now(),
    });

    this.broadcastState();

    // 1-by-1 peel-off: brief ~170ms checkmark flash -> glide out -> spring next card forward
    const batchId = batch.batchId;
    const itemKey = `${batchId}:${item.transferId}`;
    const prevTimer = this.batchPeelTimers.get(itemKey);
    if (prevTimer) clearTimeout(prevTimer);
    const peelTimer = setTimeout(() => {
      this.batchPeelTimers.delete(itemKey);
      const curBatch = this.activeIncomingBatch;
      if (!curBatch || curBatch.batchId !== batchId) return;
      if (item.status === 'peeling') {
        item.status = 'complete';
        curBatch.completedCount += 1;
        this.recomputeBatchAggregates(curBatch);
        this.maybeFinalizeBatch(curBatch);
      }
    }, 175);
    this.batchPeelTimers.set(itemKey, peelTimer);
  }

  private handleBatchUploadError(
    batchId: string,
    transferId: string,
    index: number,
    error: string
  ): void {
    const batch = this.activeIncomingBatch;
    if (!batch || batch.batchId !== batchId) return;
    const item =
      batch.items.find((it) => it.transferId === transferId) ||
      batch.items.find((it) => it.index === index);
    if (
      item &&
      item.status !== 'complete' &&
      item.status !== 'error' &&
      item.status !== 'skipped' &&
      item.status !== 'cancelled'
    ) {
      item.status = 'error';
      item.error = error;
      batch.failedCount += 1;
      this.maybeFinalizeBatch(batch);
    }
  }

  private handleIncomingClipboard(opts: {
    transferId: string;
    fromId: string;
    fromName: string;
    text: string;
    passive: boolean;
    hash?: string;
    via: 'direct_lan' | 'direct_tailscale' | 'homeserver_vault';
  }): void {
    if (opts.passive && !this.autoClipboardSync) return;
    if (this.seenClipboardIds.has(opts.transferId)) return;
    this.seenClipboardIds.add(opts.transferId);
    if (this.seenClipboardIds.size > 80) {
      const first = this.seenClipboardIds.values().next().value;
      if (first) this.seenClipboardIds.delete(first);
    }

    const hash = opts.hash || sha256Hex(opts.text);
    if (opts.passive && hash === this.lastObservedClipHash) return;

    this.lastIncomingClipHash = hash;
    this.lastObservedClipHash = hash;
    this.lastIncomingClipAt = Date.now();
    clipboard.writeText(opts.text);

    const peerName = opts.fromName || this.getPeerName(opts.fromId);
    const handoffUrl = extractSingleHandoffUrl(opts.text);

    if (opts.passive && !handoffUrl) {
      this.showPassiveNotice(`Clipboard synced from ${peerName}`);
      return;
    }

    const preview = opts.text.length > 120 ? `${opts.text.slice(0, 120)}…` : opts.text;
    this.activeIncoming = {
      transferId: opts.transferId,
      fromId: opts.fromId,
      fromName: peerName,
      kind: 'clipboard',
      filename: 'Clipboard synced',
      mime: 'text/plain',
      sizeBytes: Buffer.byteLength(opts.text, 'utf8'),
      receivedBytes: Buffer.byteLength(opts.text, 'utf8'),
      pct: 100,
      via: opts.via,
      textPreview: preview,
      fullText: opts.text,
      status: 'complete',
      startedAt: Date.now(),
      completedAt: Date.now(),
    };

    this.pushHistory({
      id: opts.transferId,
      direction: 'in',
      peerId: opts.fromId,
      peerName,
      kind: 'clipboard',
      filename: preview,
      sizeBytes: this.activeIncoming.sizeBytes,
      via: opts.via,
      textPreview: preview,
      ok: true,
      timestamp: Date.now(),
    });

    this.activateCapsuleMode();
  }

  private handleIncomingClipboardImage(ev: IncomingClipboardImageEvent): void {
    if (!this.autoClipboardSync) return;
    if (this.seenClipboardIds.has(ev.transferId)) return;
    this.seenClipboardIds.add(ev.transferId);
    if (this.seenClipboardIds.size > 80) {
      const first = this.seenClipboardIds.values().next().value;
      if (first) this.seenClipboardIds.delete(first);
    }

    if (
      this.isRecentClipImageHash(ev.hash) ||
      this.isRecentClipImageHash(ev.computedHash) ||
      ev.hash === this.lastObservedClipImageHash ||
      ev.computedHash === this.lastObservedClipImageHash
    ) {
      return;
    }

    const img = nativeImage.createFromBuffer(ev.bytes);
    if (img.isEmpty()) return;

    // Record incoming hashes + pre-write bitmap hash BEFORE writing to Windows clipboard
    this.recordClipImageHash(ev.hash);
    this.recordClipImageHash(ev.computedHash);
    this.lastObservedClipImageHash = ev.computedHash;
    const preBmp = img.toBitmap();
    if (preBmp.length > 0) {
      const preBmpHash = sha256Hex(preBmp);
      this.lastObservedClipBitmapHash = preBmpHash;
      this.recordClipImageHash(preBmpHash);
    }

    clipboard.writeImage(img);

    // CRITICAL Windows CF_DIB echo-loop guard: Windows re-encodes clipboard DIB pixels,
    // so read back immediately and record BOTH post-write toBitmap() AND toPNG() hashes!
    try {
      const readBack = clipboard.readImage();
      if (!readBack.isEmpty()) {
        const rbBmp = readBack.toBitmap();
        if (rbBmp.length > 0) {
          const rbBmpHash = sha256Hex(rbBmp);
          this.lastObservedClipBitmapHash = rbBmpHash;
          this.recordClipImageHash(rbBmpHash);
        }
        const rbPng = readBack.toPNG();
        if (rbPng.length > 0) {
          const rbPngHash = sha256Hex(rbPng);
          this.lastObservedClipImageHash = rbPngHash;
          this.recordClipImageHash(rbPngHash);
        }
      }
    } catch {
      // Pre-write hashes already recorded
    }

    const peerName = this.getPeerName(ev.fromId);
    this.showPassiveNotice(`Image copied from ${peerName}`);
  }

  private async autoCopyReceivedImage(savedPath: string): Promise<boolean> {
    if (!savedPath || !fs.existsSync(savedPath)) return false;
    const win32Ok = await this.win32.copyImageFileToClipboard(savedPath);
    if (win32Ok) {
      this.snapshotCurrentClipboardImage();
      return true;
    }
    try {
      const img = nativeImage.createFromPath(savedPath);
      if (!img.isEmpty()) {
        clipboard.writeImage(img);
        this.snapshotCurrentClipboardImage();
        return true;
      }
    } catch {
      // Fallback below
    }
    const fileOk = await this.win32.copyFilesToClipboard([savedPath]);
    if (fileOk) return true;
    clipboard.writeText(savedPath);
    return true;
  }

  private pushHistory(item: TransferHistoryItem): void {
    this.history = [item, ...this.history.filter((h) => h.id !== item.id)].slice(0, 25);
    this.broadcastState();
  }

  private async pollManualPeersReachability(): Promise<void> {
    if (process.argv.includes('--capture-only')) return;
    let changed = false;
    // Poll all paired peers with tailscaleIp/lanIp UNLESS already confirmed online on LAN (handles stale UDP entries!)
    const candidates = Array.from(this.pairedMap.values()).filter((p) => {
      if (!p.tailscaleIp && !p.lanIp) return false;
      if (this.discoveredPeers.has(p.deviceId)) {
        const enriched = this.enrichedDevices.find((d) => d.deviceId === p.deviceId);
        if (enriched?.online && enriched.route === 'lan') return false;
      }
      return true;
    });

    let pairedMetadataDirty = false;

    await Promise.all(
      candidates.map(async (paired) => {
        const port = paired.httpPort || (paired.kind === 'phone' ? PORTS.android : PORTS.desktop);
        const pinnedFp = normalizeCertFingerprint(paired.certFingerprint);
        const httpsPort = paired.httpsPort || port + PORTS.httpsPortOffset;
        let hit: { route: PeerRoute; health: HealthProbeResult } | null = null;

        // Fast-fail LAN probe (850ms) & Tailscale probe (4000ms) in parallel.
        // Once pinned, strictly probe over pinned HTTPS (never downgrade to plaintext HTTP!).
        const probeHost = (host: string, timeoutMs: number): Promise<HealthProbeResult | null> =>
          pinnedFp
            ? httpsGetPinnedHealth(host, httpsPort, pinnedFp, timeoutMs)
            : httpGetHealth(host, port, timeoutMs);

        const [lanHit, tsHit] = await Promise.all([
          paired.lanIp && isGenuineLanIp(paired.lanIp)
            ? probeHost(paired.lanIp, 850)
            : Promise.resolve(null),
          paired.tailscaleIp && isTailscaleIp(paired.tailscaleIp)
            ? probeHost(paired.tailscaleIp, 4000)
            : Promise.resolve(null),
        ]);

        const validLan = lanHit && lanHit.deviceId === paired.deviceId ? lanHit : null;
        const validTs = tsHit && tsHit.deviceId === paired.deviceId ? tsHit : null;

        if (validLan) {
          hit = { route: 'lan', health: validLan };
        } else if (validTs) {
          hit = { route: 'tailscale', health: validTs };
        }

        const prev = this.httpReachablePeers.get(paired.deviceId);
        if (hit) {
          // Smooth TLS upgrade for legacy unpinned paired peers when /health advertises certFingerprint
          if (!pinnedFp && hit.health.certFingerprint) {
            const dev = this.findDevice(paired.deviceId);
            if (dev) {
              void this.ensurePeerTlsPin(dev);
            }
          }
          // Self-healing LAN & Tailscale IP sync from /health for verified paired peers
          if (
            hit.health.lanIp &&
            isGenuineLanIp(hit.health.lanIp) &&
            paired.lanIp !== hit.health.lanIp
          ) {
            paired.lanIp = hit.health.lanIp;
            pairedMetadataDirty = true;
            changed = true;
          }
          if (
            hit.health.tailscaleIp &&
            isTailscaleIp(hit.health.tailscaleIp) &&
            paired.tailscaleIp !== hit.health.tailscaleIp
          ) {
            paired.tailscaleIp = hit.health.tailscaleIp;
            pairedMetadataDirty = true;
            changed = true;
          }
          if (hit.health.name && paired.name !== hit.health.name) {
            paired.name = hit.health.name;
            pairedMetadataDirty = true;
            changed = true;
          }
          if (pairedMetadataDirty && this.pruneDuplicatePairedPeers(paired)) {
            changed = true;
          }

          const next = {
            online: true,
            route: hit.route,
            rttMs: hit.health.rttMs,
            name: hit.health.name,
            tsIp: paired.tailscaleIp || prev?.tsIp || '',
            lastChecked: Date.now(),
          };
          if (
            !prev ||
            !prev.online ||
            prev.route !== next.route ||
            Math.abs(prev.rttMs - next.rttMs) >= 4
          ) {
            changed = true;
          }
          this.httpReachablePeers.set(paired.deviceId, next);
        } else if (prev?.online) {
          this.httpReachablePeers.delete(paired.deviceId);
          changed = true;
        }
      })
    );

    if (pairedMetadataDirty) {
      this.persistPaired();
    }

    // Clean out entries for unpaired peers or peers confirmed online on LAN
    for (const id of Array.from(this.httpReachablePeers.keys())) {
      const confirmedLan =
        this.discoveredPeers.has(id) &&
        Boolean(this.enrichedDevices.find((d) => d.deviceId === id && d.online && d.route === 'lan'));
      if (!this.pairedMap.has(id) || confirmedLan) {
        this.httpReachablePeers.delete(id);
      }
    }

    if (changed) {
      this.rebuildDeviceList(true);
    }
  }

  private async refreshProbes(): Promise<void> {
    if (!this.rawDevices.length) return;
    const probed = await this.prober.probeDevices(this.rawDevices, this.config.deviceId);
    this.enrichedDevices = probed.map((dev) => {
      if (this.discoveredPeers.has(dev.deviceId) && dev.online && dev.route === 'lan') return dev;
      const reach = this.httpReachablePeers.get(dev.deviceId);
      if (reach?.online) {
        return { ...dev, online: true, route: reach.route, probeRttMs: reach.rttMs, rttMs: reach.rttMs };
      }
      return dev;
    });
    this.updateTrayMenu();
    this.broadcastState();
  }

  private buildSnapshot(): DesktopStateSnapshot {
    const selfRecord =
      this.rawDevices.find((d) => d.deviceId === this.config.deviceId) || this.buildSelfRecord();

    return {
      connectionState: this.signaling.state,
      signalingRoute: this.signaling.route,
      serverRttMs: this.signaling.rttMs,
      discoveryActive: this.discovery.active,
      selfDevice: selfRecord,
      devices: this.enrichedDevices,
      pairedDeviceIds: Array.from(this.pairedMap.keys()),
      activeTargetId: this.activeTargetId,
      pendingPairRequest: this.pendingPair?.request ?? null,
      pendingGuestRequest: this.pendingGuest?.request ?? null,
      webDrop: this.webDrop.getSnapshot(
        detectLocalIps().lanIp || this.config.lanIp || '127.0.0.1',
        this.config.httpPort
      ),
      guestModeExpiresAt: this.getGuestStatus().active ? this.guestModeExpiresAt : null,
      activeIncoming: this.activeIncoming,
      activeIncomingBatch: this.activeIncomingBatch,
      activeOutgoing: this.activeOutgoing,
      activeOutgoingBatch: this.activeOutgoingBatch,
      passiveNotice: this.passiveNotice,
      history: this.history,
      dropDir: this.config.dropDir,
      autoClipboardSync: this.autoClipboardSync,
      autoOpenReceived: this.autoOpenReceived,
      sortByCategory: this.sortByCategory,
      bleProximityEnabled: this.bleProximityEnabled,
      startOnLogin: this.startOnLogin,
      bleStatus: this.bleStatus,
      bleStatusDetail: this.bleStatusDetail,
      proximityLockedDeviceId: this.proximityLockedDeviceId,
      overlayMode: this.overlayMode,
      isDarkTheme: this.isDarkTheme,
      captureBackdrop: this.captureBackdrop,
      cursorOverCard: this.cursorOverCard,
      incomingClosing: this.incomingClosing,
      incomingAutoDismissMs: this.incomingAutoDismissMs,
      demoIngest: this.demoIngest,
      ...(this.demoSwipeX !== undefined ? { demoSwipeX: this.demoSwipeX } : {}),
      ...(this.demoMinimized !== undefined ? { demoMinimized: this.demoMinimized } : {}),
    };
  }

  private broadcastState(): void {
    const snapshot = this.buildSnapshot();
    for (const win of [this.overlayWin, this.popoverWin]) {
      if (win && !win.isDestroyed()) {
        win.webContents.send('vela:state', snapshot);
      }
    }
  }

  private wireIpc(): void {
    ipcMain.handle('vela:get-state', () => this.buildSnapshot());

    ipcMain.on('vela:overlay-ignore-mouse', (_event, ignore: boolean) => {
      if (!this.overlayWin || this.overlayWin.isDestroyed()) return;
      if (this.overlayMode === 'portal' || this.dragArmed) {
        this.overlayWin.setIgnoreMouseEvents(false);
        this.lastOverlayClickable = true;
        return;
      }
      if (this.needsInteractiveHitTest()) {
        this.pollCursorHitTest();
        return;
      }
      this.lastOverlayClickable = !ignore;
      if (ignore) {
        this.overlayWin.setIgnoreMouseEvents(true);
      } else {
        this.overlayWin.setIgnoreMouseEvents(false);
      }
    });

    ipcMain.on('vela:set-interactive-rects', (_event, rects: InteractiveRect[]) => {
      this.interactiveRects = Array.isArray(rects) ? rects : [];
      if (this.needsInteractiveHitTest()) {
        this.pollCursorHitTest();
      }
    });

    ipcMain.on('vela:confirm-file-drag', () => {
      if (this.armDisarmTimer) {
        clearTimeout(this.armDisarmTimer);
        this.armDisarmTimer = null;
      }
      this.dragArmed = false;
      if (this.overlayMode !== 'portal') {
        this.openPortal('drag');
      }
    });

    ipcMain.on('vela:portal-drop', () => {
      this.portalOpenedByDrag = false;
      if (this.dragLeaveTimer) {
        clearTimeout(this.dragLeaveTimer);
        this.dragLeaveTimer = null;
      }
    });

    ipcMain.on('vela:open-portal', () => this.openPortal('manual'));
    ipcMain.on('vela:close-portal', () => this.closePortal());
    ipcMain.on('vela:begin-incoming-close', (_event, transferId?: string) =>
      this.beginIncomingClose(transferId)
    );
    ipcMain.on('vela:dismiss-capsule', (_event, transferId?: string) =>
      this.dismissCapsule(transferId)
    );
    ipcMain.on('vela:hide-popover', () => this.popoverWin?.hide());
    ipcMain.on('vela:refresh-discovery', () => {
      if (!process.argv.includes('--capture-popover')) {
      this.discovery.scanNow();
    }
      void this.pollManualPeersReachability();
      void this.refreshProbes();
    });

    ipcMain.handle('vela:request-pair', async (_event, deviceId: string) =>
      this.requestPair(deviceId)
    );

    ipcMain.handle('vela:pair-by-ip', async (_event, rawAddress: string) =>
      this.pairByIp(rawAddress)
    );

    ipcMain.handle(
      'vela:respond-pair',
      async (_event, args: { requestId: string; accepted: boolean }) =>
        this.respondPair(args.requestId, Boolean(args.accepted))
    );

    ipcMain.handle('vela:unpair-device', async (_event, deviceId: string) =>
      this.unpairDevice(deviceId)
    );

    ipcMain.handle('vela:set-active-target', (_event, deviceId: string) => {
      if (this.pairedMap.has(deviceId)) {
        this.activeTargetId = deviceId;
        saveUserPreference(this.config.configPath, { activeTargetId: deviceId });
        this.broadcastState();
      }
    });

    ipcMain.handle('vela:set-auto-clipboard-sync', (_event, enabled: boolean) => {
      this.setAutoClipboardSync(Boolean(enabled));
      return this.autoClipboardSync;
    });

    ipcMain.handle('vela:set-auto-open-received', (_event, enabled: boolean) => {
      this.setAutoOpenReceived(Boolean(enabled));
      return this.autoOpenReceived;
    });

    ipcMain.handle('vela:set-sort-by-category', (_event, enabled: boolean) => {
      this.setSortByCategory(Boolean(enabled));
      return this.sortByCategory;
    });

    ipcMain.handle('vela:set-ble-proximity-enabled', (_event, enabled: boolean) => {
      this.setBleProximityEnabled(Boolean(enabled));
      return this.bleProximityEnabled;
    });

    ipcMain.handle('vela:set-start-on-login', (_event, enabled: boolean) => {
      this.setStartOnLogin(Boolean(enabled));
      return this.startOnLogin;
    });

    ipcMain.handle(
      'vela:send-files',
      async (_event, args: { targetId: string; filePaths: string[] }) => {
        const target = this.findDevice(args.targetId);
        if (!target || !target.paired) {
          return { ok: false, error: 'Pair with a nearby device first' };
        }
        const valid = (args.filePaths || []).filter((p) => p && fs.existsSync(p));
        if (!valid.length) return { ok: false, error: 'No valid files provided' };
        return this.sender.sendBatch(target, valid);
      }
    );

    ipcMain.handle('vela:pick-and-send-files', async (_event, args: { targetId: string }) => {
      const target = this.findDevice(args.targetId);
      if (!target || !target.paired) {
        return { ok: false, error: 'Pair with a nearby device first' };
      }

      this.dialogOpen = true;
      try {
        const result = await dialog.showOpenDialog({
          title: `Send to ${target.name}`,
          properties: ['openFile', 'multiSelections'],
        });
        if (result.canceled || !result.filePaths.length) return { ok: false, error: 'Cancelled' };
        return this.sender.sendBatch(target, result.filePaths);
      } finally {
        this.dialogOpen = false;
      }
    });

    ipcMain.handle('vela:pick-and-send-folder', async (_event, args: { targetId: string }) => {
      const target = this.findDevice(args.targetId);
      if (!target || !target.paired) {
        return { ok: false, error: 'Pair with a nearby device first' };
      }

      this.dialogOpen = true;
      try {
        const result = await dialog.showOpenDialog({
          title: `Send folder to ${target.name}`,
          properties: ['openDirectory', 'multiSelections'],
        });
        if (result.canceled || !result.filePaths.length) return { ok: false, error: 'Cancelled' };
        return this.sender.sendBatch(target, result.filePaths);
      } finally {
        this.dialogOpen = false;
      }
    });

    ipcMain.handle(
      'vela:skip-incoming-batch-item',
      (_event, args: { batchId: string; transferId: string }) =>
        this.skipIncomingBatchItemLocal(args.batchId, args.transferId, true)
    );

    ipcMain.handle('vela:cancel-incoming-batch', (_event, batchId: string) =>
      this.cancelIncomingBatchLocal(batchId, true)
    );

    ipcMain.handle('vela:cancel-incoming-single', (_event, transferId: string) =>
      this.cancelIncomingSingleLocal(transferId, true)
    );

    ipcMain.handle(
      'vela:skip-outgoing-batch-item',
      async (_event, args?: { batchId?: string; transferId?: string }) =>
        this.sender.cancelActiveBatchItem(args?.batchId, args?.transferId)
    );

    ipcMain.handle('vela:cancel-outgoing-batch', async (_event, batchId?: string) =>
      this.sender.cancelActiveOutgoingBatch(batchId)
    );

    ipcMain.handle('vela:cancel-outgoing-single', async (_event, transferId?: string) =>
      this.sender.cancelActiveOutgoingSingle(transferId)
    );

    ipcMain.handle(
      'vela:send-clipboard',
      async (_event, args: { targetId: string; customText?: string }) => {
        const target = this.findDevice(args.targetId);
        if (!target || !target.paired) {
          return { ok: false, error: 'Pair with a nearby device first' };
        }
        const text = args.customText !== undefined ? args.customText : clipboard.readText();
        return this.sender.sendClipboard(target, text);
      }
    );

    ipcMain.handle('vela:get-clipboard-preview', () => {
      const text = clipboard.readText().trim();
      return text.length > 72 ? `${text.slice(0, 72)}…` : text;
    });

    ipcMain.handle('vela:copy-file', async (_event, savedPath: string) => {
      if (!savedPath || !fs.existsSync(savedPath)) return false;
      if (isImageMime('', savedPath)) {
        return this.autoCopyReceivedImage(savedPath);
      }
      const copied = await this.win32.copyFilesToClipboard([savedPath]);
      if (copied) return true;
      clipboard.writeText(savedPath);
      return true;
    });

    ipcMain.handle(
      'vela:copy-item',
      async (_event, payload: { kind: TransferKind; savedPath?: string; text?: string }) => {
        if (process.argv.includes('--capture-popover')) return true;
        if (payload.kind === 'clipboard' && payload.text) {
          const hash = sha256Hex(payload.text);
          this.lastIncomingClipHash = hash;
          this.lastObservedClipHash = hash;
          this.lastIncomingClipAt = Date.now();
          clipboard.writeText(payload.text);
          return true;
        }
        if (payload.savedPath && fs.existsSync(payload.savedPath)) {
          if (payload.kind === 'image' || isImageMime('', payload.savedPath)) {
            return this.autoCopyReceivedImage(payload.savedPath);
          }
          const ok = await this.win32.copyFilesToClipboard([payload.savedPath]);
          if (ok) return true;
          clipboard.writeText(payload.savedPath);
          return true;
        }
        if (payload.text) {
          clipboard.writeText(payload.text);
          return true;
        }
        return false;
      }
    );

    ipcMain.handle('vela:open-path', async (_event, savedPath: string) => {
      if (savedPath && fs.existsSync(savedPath)) {
        await shell.openPath(savedPath);
      }
    });

    ipcMain.handle('vela:open-external-url', async (_event, rawUrl: string) => {
      const safeUrl = extractSingleHandoffUrl(rawUrl);
      if (!safeUrl) return false;
      try {
        await shell.openExternal(safeUrl);
        return true;
      } catch {
        return false;
      }
    });

    ipcMain.handle('vela:start-web-drop', () => {
      this.webDrop.start();
      return this.webDrop.getSnapshot(
        detectLocalIps().lanIp || this.config.lanIp || '127.0.0.1',
        this.config.httpPort
      );
    });

    ipcMain.handle('vela:stop-web-drop', () => {
      this.webDrop.stop();
      return this.webDrop.getSnapshot(
        detectLocalIps().lanIp || this.config.lanIp || '127.0.0.1',
        this.config.httpPort
      );
    });

    ipcMain.handle('vela:pick-web-drop-files', async () => {
      this.dialogOpen = true;
      try {
        const result = await dialog.showOpenDialog({
          title: 'Share files to Web Drop browser',
          properties: ['openFile', 'multiSelections'],
        });
        if (!result.canceled && result.filePaths.length) {
          this.webDrop.addSharedFiles(result.filePaths);
        }
      } finally {
        this.dialogOpen = false;
      }
      return this.webDrop.getSnapshot(
        detectLocalIps().lanIp || this.config.lanIp || '127.0.0.1',
        this.config.httpPort
      );
    });

    ipcMain.handle('vela:remove-web-drop-file', (_event, fileId: string) => {
      this.webDrop.removeSharedFile(String(fileId || ''));
      return this.webDrop.getSnapshot(
        detectLocalIps().lanIp || this.config.lanIp || '127.0.0.1',
        this.config.httpPort
      );
    });

    ipcMain.handle('vela:set-guest-mode', (_event, enabled: boolean) =>
      this.setGuestMode(Boolean(enabled))
    );

    ipcMain.handle(
      'vela:respond-guest-request',
      (_event, args: { requestId: string; accepted: boolean }) => ({
        ok: this.resolvePendingGuest(Boolean(args.accepted), args.requestId),
      })
    );

    ipcMain.handle('vela:pick-and-send-guest-file', async (_event, args: { deviceId: string }) => {
      const target = this.findDevice(args.deviceId);
      if (!target || (!target.lanIp && !target.tailscaleIp)) {
        return { ok: false, error: 'Guest device unreachable' };
      }
      this.dialogOpen = true;
      let pickedPath = '';
      try {
        const result = await dialog.showOpenDialog({
          title: `Send Guest file to ${target.name}`,
          properties: ['openFile'],
        });
        if (result.canceled || !result.filePaths.length) {
          return { ok: false, error: 'Cancelled' };
        }
        pickedPath = result.filePaths[0];
      } finally {
        this.dialogOpen = false;
      }
      return this.sender.sendGuestFile(target, pickedPath);
    });

    ipcMain.handle('vela:reveal-in-folder', (_event, savedPath: string) => {
      if (savedPath && fs.existsSync(savedPath)) {
        shell.showItemInFolder(savedPath);
      } else {
        void shell.openPath(this.config.dropDir);
      }
    });

    ipcMain.handle('vela:open-drop-folder', async () => {
      await shell.openPath(this.config.dropDir);
    });

    ipcMain.on('vela:start-drag', (event, savedPath: string) => {
      if (!savedPath || !fs.existsSync(savedPath)) return;
      event.sender.startDrag({
        file: savedPath,
        icon: createDragIcon(savedPath),
      });
    });
  }
}

const isCaptureOnly =
  process.argv.includes('--capture-only') || process.argv.includes('--capture-popover');
const gotLock = isCaptureOnly || app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  let instance: VelaApp | null = null;

  app.on('second-instance', () => {
    instance?.showPopover(false);
  });

  app.whenReady().then(async () => {
    instance = new VelaApp();
    await instance.start();
  });

  app.on('window-all-closed', () => {
    // Keep alive in system tray on Windows
  });

  app.on('before-quit', () => {
    instance?.shutdown();
  });
}
