export type DeviceKind = "pc" | "phone" | "server";

export type TransferKind = "file" | "image" | "clipboard";

export type TransferVia = "direct_lan" | "direct_tailscale" | "homeserver_vault";

export const PORTS = {
  homeserver: 3101,
  desktop: 3102,
  android: 3103,
  discoveryUdp: 3105,
  desktopHttps: 3112,
  androidHttps: 3113,
  httpsPortOffset: 10,
} as const;

export const CHUNK_THRESHOLD_BYTES = 25 * 1024 * 1024;
export const CHUNK_SIZE_BYTES = 4 * 1024 * 1024;
export const GUEST_MODE_DURATION_MS = 10 * 60 * 1000;
export const WEB_DROP_DURATION_MS = 15 * 60 * 1000;
export const SMALL_OUTGOING_PORTAL_MAX_BYTES = 8 * 1024 * 1024;

export const DISCOVERY_MULTICAST_ADDR = "239.255.42.99";

export const BLE_COMPANY_ID = 0xfb01;
export const BLE_PAYLOAD_LEN = 18;
export const BLE_MAGIC_0 = 0x56; // 'V'
export const BLE_MAGIC_1 = 0x4c; // 'L'
export const BLE_FLAG_IS_PC = 0x01;
export const BLE_FLAG_HAS_PAIRED = 0x02;
export const BLE_FLAG_HAS_LAN_IPV4 = 0x04;
export const BLE_DEFAULT_TX_POWER = -59;
export const NFC_HCE_AID = "F056454C4144524F50"; // F0 + "VELADROP"

export const PATHS = {
  wsBeam: "/ws/beam",
  health: "/health",
  authCert: "/auth/cert",
  devices: "/api/devices",
  peerUpload: "/beam/upload",
  peerUploadStatus: "/beam/upload-status",
  peerUploadChunk: "/beam/upload-chunk",
  peerClipboard: "/beam/clipboard",
  peerClipboardImage: "/beam/clipboard-image",
  clipboardSync: "/clipboard/sync",
  clipboardImage: "/clipboard/image",
  batchAnnounce: "/beam/batch-announce",
  batchCancel: "/beam/batch-cancel",
  peerCancel: "/beam/cancel",
  vaultUpload: "/api/vault/upload",
  pairRequest: "/pair/request",
  pairRespond: "/pair/respond",
  pairUnpair: "/pair/unpair",
  webDrop: "/drop",
  webDropAuth: "/drop/auth",
  webDropFiles: "/drop/files",
  webDropDownload: "/drop/download",
  webDropUpload: "/drop/upload",
  guestRequest: "/guest/request",
} as const;

export const HEADERS = {
  token: "X-Vela-Token",
  dropToken: "X-Vela-Drop-Token",
  transferId: "X-Vela-Transfer-Id",
  filename: "X-Vela-Filename",
  fileName: "X-Vela-File-Name",
  relPath: "X-Vela-Rel-Path",
  senderId: "X-Vela-Sender",
  targetId: "X-Vela-Target",
  mime: "X-Vela-Mime",
  mimeType: "X-Vela-Mime-Type",
  totalSize: "X-Vela-Total-Size",
  chunkOffset: "X-Vela-Chunk-Offset",
  chunkLength: "X-Vela-Chunk-Length",
  chunkSha256: "X-Vela-Chunk-Sha256",
  receivedBytes: "X-Vela-Received-Bytes",
  batchId: "X-Vela-Batch-Id",
  batchIndex: "X-Vela-Batch-Index",
  batchTotal: "X-Vela-Batch-Total",
  batchTotalBytes: "X-Vela-Batch-Total-Bytes",
  clipHash: "X-Vela-Clip-Hash",
} as const;

export function isValidCertFingerprint(fp: unknown): fp is string {
  return typeof fp === "string" && /^[0-9a-f]{64}$/i.test(fp.trim());
}

export function normalizeCertFingerprint(fp: unknown): string {
  return isValidCertFingerprint(fp) ? fp.trim().toLowerCase() : "";
}

/**
 * Extracts a single clean http(s) URL for Instant Link Handoff.
 * Rejects javascript:, file:, data:, multi-line text, whitespace inside URL,
 * invalid/empty hostnames, or non-URL prose.
 */
export function extractSingleHandoffUrl(text: string): string | null {
  if (!text || typeof text !== "string") return null;
  const trimmed = text.trim();
  if (!trimmed || trimmed.length > 2048) return null;
  if (/[\s\r\n\x00-\x1f]/.test(trimmed)) return null;
  if (!/^https?:\/\//i.test(trimmed)) return null;

  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return null;
  }

  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;
  const host = parsed.hostname.toLowerCase();
  if (!host) return null;
  const isIpv4 = /^(\d{1,3}\.){3}\d{1,3}$/.test(host);
  const isLocal = host === "localhost";
  const isDomain =
    host.includes(".") &&
    !host.startsWith(".") &&
    !host.endsWith(".") &&
    /^[a-z0-9.-]+$/.test(host) &&
    host.split(".").every((label) => label.length > 0 && !label.startsWith("-") && !label.endsWith("-"));

  if (!isIpv4 && !isLocal && !isDomain) return null;
  return parsed.toString();
}

/**
 * Strict path-traversal sanitizer for X-Vela-Rel-Path.
 * Rejects any path containing `..` segments, Windows drive letters (`C:`),
 * NTFS alternate data streams (`:`), or null bytes (`\0`) by returning `""`.
 * Normalizes backslashes, strips leading slashes and `.`/empty segments.
 */
export function sanitizeRelPath(raw: string): string {
  if (!raw || typeof raw !== "string") return "";
  let decoded = raw;
  try {
    decoded = decodeURIComponent(raw);
  } catch {
    decoded = raw;
  }
  if (decoded.includes("\0")) return "";

  const normalized = decoded.replace(/\\/g, "/").trim();
  if (!normalized) return "";
  if (/^[a-zA-Z]:/.test(normalized)) return "";

  const stripped = normalized.replace(/^\/+/, "");
  if (!stripped) return "";

  const rawParts = stripped.split("/");
  const cleanParts: string[] = [];

  for (const part of rawParts) {
    const trimmed = part.trim();
    if (!trimmed || trimmed === ".") continue;
    if (trimmed === "..") return "";
    if (trimmed.includes(":")) return "";
    const safe = trimmed
      .replace(/[<>:"/\\|?*\x00-\x1f]/g, "_")
      .replace(/[. ]+$/, "")
      .trim()
      .slice(0, 120);
    if (!safe || safe === "." || safe === "..") return "";
    cleanParts.push(safe);
    if (cleanParts.length > 16) return "";
  }

  return cleanParts.join("/");
}

export interface DeviceRecord {
  deviceId: string;
  name: string;
  kind: DeviceKind;
  online: boolean;
  paired?: boolean;
  alwaysOn?: boolean;
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  httpsPort?: number;
  certFingerprint?: string;
  guestMode?: boolean;
  guestExpiresInSec?: number;
  rttMs: number | null;
  lastSeen: number;
  accentColor: string;
}

export interface PairedDeviceRecord {
  deviceId: string;
  name: string;
  kind: DeviceKind;
  sharedSecret: string;
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  httpsPort?: number;
  certFingerprint?: string;
  accentColor: string;
  pairedAt: number;
}

export interface DiscoveryBeacon {
  type: "vela_beacon" | "vela_probe";
  deviceId: string;
  name: string;
  kind: DeviceKind;
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  httpsPort?: number;
  certFingerprint?: string;
  guestMode?: boolean;
  guestExpiresInSec?: number;
  accentColor: string;
  ts: number;
}

export interface PairRequestPayload {
  requestId: string;
  fromId: string;
  fromName: string;
  fromKind: DeviceKind;
  fromLanIp: string;
  fromTailscaleIp: string;
  fromHttpPort: number;
  fromHttpsPort?: number;
  httpsPort?: number;
  certFingerprint?: string;
  accentColor: string;
  code: string;
  secret: string;
}

export interface PairRespondPayload {
  requestId: string;
  fromId: string;
  fromName: string;
  fromKind: DeviceKind;
  fromLanIp: string;
  fromTailscaleIp: string;
  fromHttpPort: number;
  fromHttpsPort?: number;
  httpsPort?: number;
  certFingerprint?: string;
  accentColor: string;
  accepted: boolean;
}

export interface PendingPairRequest {
  requestId: string;
  direction: "incoming" | "outgoing";
  peerId: string;
  peerName: string;
  peerKind: DeviceKind;
  peerLanIp: string;
  peerTailscaleIp: string;
  peerHttpPort: number;
  peerHttpsPort?: number;
  peerCertFingerprint?: string;
  accentColor: string;
  code: string;
  createdAt: number;
}

export interface AuthCertResponse {
  ok: boolean;
  deviceId: string;
  httpsPort: number;
  certFingerprint: string;
  error?: string;
}

export interface UploadStatusResponse {
  ok: boolean;
  transferId: string;
  receivedBytes: number;
  totalSize: number;
  completed: boolean;
  error?: string;
}

export interface UploadChunkResponse {
  ok: boolean;
  transferId: string;
  receivedBytes: number;
  totalSize?: number;
  completed?: boolean;
  filename?: string;
  savedPath?: string;
  savedFolder?: string;
  via?: TransferVia;
  error?: string;
}

export interface WsHelloMessage {
  type: "hello";
  deviceId: string;
  name: string;
  kind: DeviceKind;
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  httpsPort?: number;
  certFingerprint?: string;
  accentColor?: string;
}

export interface WsPingMessage {
  type: "ping";
  ts: number;
  rttMs?: number;
}

export interface WsPongMessage {
  type: "pong";
  ts: number;
  serverTs: number;
}

export interface WsDevicesMessage {
  type: "devices";
  devices: DeviceRecord[];
  serverTs: number;
}

export interface WsBeamPrepareMessage {
  type: "beam_prepare";
  transferId: string;
  fromId: string;
  fromName: string;
  toId: string;
  kind: TransferKind;
  filename: string;
  mime: string;
  sizeBytes: number;
  thumbBase64?: string;
  textPreview?: string;
}

export interface WsBeamProgressMessage {
  type: "beam_progress";
  transferId: string;
  fromId: string;
  toId: string;
  sentBytes: number;
  totalBytes: number;
  pct: number;
}

export interface WsBeamCompleteMessage {
  type: "beam_complete";
  transferId: string;
  fromId: string;
  toId: string;
  filename: string;
  savedPath: string;
  savedFolder?: string;
  autoOpened?: boolean;
  via: TransferVia;
  ok: boolean;
  error?: string;
}

export interface WsBeamClipboardMessage {
  type: "beam_clipboard";
  transferId: string;
  fromId: string;
  fromName: string;
  toId?: string;
  text: string;
  passive?: boolean;
  hash?: string;
}

export type WsMessage =
  | WsHelloMessage
  | WsPingMessage
  | WsPongMessage
  | WsDevicesMessage
  | WsBeamPrepareMessage
  | WsBeamProgressMessage
  | WsBeamCompleteMessage
  | WsBeamClipboardMessage;

export interface UploadResponse {
  ok: boolean;
  transferId: string;
  filename: string;
  savedPath: string;
  savedFolder?: string;
  autoOpened?: boolean;
  sizeBytes: number;
  via: TransferVia;
  error?: string;
}

export interface PeerClipboardRequest {
  transferId: string;
  fromId: string;
  fromName: string;
  text: string;
  passive?: boolean;
  hash?: string;
}

export interface PeerClipboardResponse {
  ok: boolean;
  transferId: string;
  error?: string;
}

export interface BatchAnnounceItem {
  index: number;
  transferId: string;
  filename: string;
  relPath?: string;
  mime: string;
  kind: TransferKind;
  sizeBytes: number;
  thumbBase64?: string;
}

export interface BatchAnnouncePayload {
  batchId: string;
  fromId: string;
  fromName: string;
  totalFiles: number;
  totalBytes: number;
  items: BatchAnnounceItem[];
}

export type BatchCancelScope = "item" | "all";

export interface BatchCancelPayload {
  batchId?: string;
  fromId: string;
  scope?: BatchCancelScope;
  transferId?: string;
  reason?: string;
}

export interface GuestRequestPayload {
  transferId: string;
  fromDeviceId: string;
  fromName: string;
  fromPlatform?: DeviceKind | string;
  fileName: string;
  fileSize: number;
  mimeType?: string;
}

export interface GuestRequestResponse {
  ok: boolean;
  accepted?: boolean;
  guestToken?: string;
  httpsPort?: number;
  certFingerprint?: string;
  error?: string;
}

export interface PendingGuestRequest {
  requestId: string;
  transferId: string;
  fromDeviceId: string;
  fromName: string;
  fromPlatform: string;
  fileName: string;
  fileSize: number;
  mimeType: string;
  createdAt: number;
}

export interface WebDropSharedFile {
  id: string;
  name: string;
  sizeBytes: number;
  mime: string;
}

export interface WebDropSessionSnapshot {
  active: boolean;
  url: string;
  pin: string;
  qrSvg: string;
  expiresAt: number | null;
  sharedFiles: WebDropSharedFile[];
}
