export type DeviceKind = "pc" | "phone" | "server";

export type TransferKind = "file" | "image" | "clipboard";

export type TransferVia = "direct_lan" | "direct_tailscale" | "homeserver_vault";

export const PORTS = {
  homeserver: 3101,
  desktop: 3102,
  android: 3103,
  discoveryUdp: 3105,
} as const;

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
  devices: "/api/devices",
  peerUpload: "/beam/upload",
  peerClipboard: "/beam/clipboard",
  peerClipboardImage: "/beam/clipboard-image",
  batchAnnounce: "/beam/batch-announce",
  batchCancel: "/beam/batch-cancel",
  vaultUpload: "/api/vault/upload",
  pairRequest: "/pair/request",
  pairRespond: "/pair/respond",
  pairUnpair: "/pair/unpair",
} as const;

export const HEADERS = {
  token: "X-Vela-Token",
  transferId: "X-Vela-Transfer-Id",
  filename: "X-Vela-Filename",
  senderId: "X-Vela-Sender",
  targetId: "X-Vela-Target",
  mime: "X-Vela-Mime",
  batchId: "X-Vela-Batch-Id",
  batchIndex: "X-Vela-Batch-Index",
  batchTotal: "X-Vela-Batch-Total",
  batchTotalBytes: "X-Vela-Batch-Total-Bytes",
  clipHash: "X-Vela-Clip-Hash",
} as const;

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
  accentColor: string;
  code: string;
  createdAt: number;
}

export interface WsHelloMessage {
  type: "hello";
  deviceId: string;
  name: string;
  kind: DeviceKind;
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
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
