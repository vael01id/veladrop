import type {
  DeviceRecord,
  PairedDeviceRecord,
  PendingGuestRequest,
  PendingPairRequest,
  TransferKind,
  TransferVia,
  WebDropSessionSnapshot as BaseWebDropSessionSnapshot,
} from '../../../shared/protocol';

export * from '../../../shared/protocol';

export interface WebDropSessionSnapshot extends BaseWebDropSessionSnapshot {
  tailscaleUrl?: string;
  tailscaleQrSvg?: string;
}

export type PeerRoute = 'lan' | 'tailscale' | 'vault' | 'offline';

export interface EnrichedDevice extends DeviceRecord {
  route: PeerRoute;
  probeRttMs: number | null;
}

export interface InteractiveRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface IncomingCapsuleState {
  transferId: string;
  fromId: string;
  fromName: string;
  kind: TransferKind;
  filename: string;
  mime: string;
  sizeBytes: number;
  receivedBytes: number;
  pct: number;
  via: TransferVia;
  thumbBase64?: string;
  savedPath?: string;
  savedFolder?: string;
  textPreview?: string;
  fullText?: string;
  status: 'receiving' | 'complete' | 'error';
  error?: string;
  startedAt: number;
  completedAt?: number;
}

export interface OutgoingTransferState {
  transferId: string;
  toId: string;
  toName: string;
  kind: TransferKind;
  filename: string;
  sizeBytes: number;
  sentBytes: number;
  pct: number;
  via?: TransferVia;
  status: 'sending' | 'complete' | 'cancelled' | 'error';
  error?: string;
  startedAt: number;
}

export type BatchItemStatus =
  | 'queued'
  | 'receiving'
  | 'peeling'
  | 'complete'
  | 'skipped'
  | 'error'
  | 'cancelled';

export interface IncomingBatchItemState {
  index: number;
  transferId: string;
  filename: string;
  mime: string;
  kind: TransferKind;
  sizeBytes: number;
  receivedBytes: number;
  pct: number;
  thumbBase64?: string;
  savedPath?: string;
  savedFolder?: string;
  status: BatchItemStatus;
  error?: string;
}

export interface IncomingBatchState {
  batchId: string;
  fromId: string;
  fromName: string;
  via: TransferVia;
  totalFiles: number;
  totalBytes: number;
  receivedBytes: number;
  pct: number;
  speedMBps: number;
  currentIndex: number;
  completedCount: number;
  skippedCount?: number;
  failedCount: number;
  saveDir: string;
  status: 'receiving' | 'complete' | 'cancelled' | 'error';
  items: IncomingBatchItemState[];
  startedAt: number;
  completedAt?: number;
}

export interface OutgoingBatchState {
  batchId: string;
  toId: string;
  toName: string;
  via?: TransferVia;
  totalFiles: number;
  totalBytes: number;
  sentBytes: number;
  pct: number;
  speedMBps: number;
  currentIndex: number;
  currentFilename: string;
  activeItemTransferId?: string;
  completedCount: number;
  skippedCount?: number;
  status: 'sending' | 'complete' | 'cancelled' | 'error';
  error?: string;
  startedAt: number;
  completedAt?: number;
}

export interface MirroredNotification {
  id: string;
  key: string;
  fromId: string;
  fromName: string;
  packageName: string;
  appName: string;
  title: string;
  text: string;
  timestamp: number;
  otpCode?: string;
  canReply: boolean;
  replyHint?: string;
  receivedAt: number;
  ttlMs?: number;
}

export interface TabHandoffRecord {
  fromId: string;
  fromName: string;
  url: string;
  title: string;
  host: string;
  browser: string;
  updatedAt: number;
  expiresAt: number;
}

export interface TabHandoffSnapshot {
  enabled: boolean;
  token: string;
  localEndpoint: string;
  localTab?: TabHandoffRecord;
  remoteTab?: TabHandoffRecord;
}

export interface WirelessAdbEndpoint {
  instanceName: string;
  serviceKind: 'pairing' | 'connect' | string;
  ip: string;
  port: number;
  lastSeen: number;
}

export interface WirelessAdbQrSession {
  serviceName: string;
  password: string;
  payload: string;
  qrSvg: string;
  expiresAt: number;
}

export interface WirelessAdbSnapshot {
  enabled: boolean;
  autoConnect: boolean;
  adbAvailable: boolean;
  adbPath?: string;
  status:
    | 'disabled'
    | 'scanning'
    | 'ready'
    | 'pairing'
    | 'connecting'
    | 'connected'
    | 'adb_missing'
    | 'error'
    | string;
  statusDetail?: string;
  connectedDevices: string[];
  discoveredConnect: WirelessAdbEndpoint[];
  discoveredPairing: WirelessAdbEndpoint[];
  qrSession?: WirelessAdbQrSession;
  lastError?: string;
}

export interface WebcamSnapshot {
  active: boolean;
  status: 'idle' | 'starting' | 'streaming' | 'stopping' | 'error' | string;
  backend: 'mf_virtual_camera' | 'directshow' | 'v4l2loopback' | 'unsupported' | string;
  driverRegistered: boolean;
  driverHint?: string;
  peerId?: string;
  peerName?: string;
  sessionId?: string;
  facing: 'back' | 'front' | string;
  rotation: number;
  mirrorH?: boolean;
  width: number;
  height: number;
  fps: number;
  decodedFps: number;
  hwDecode: boolean;
  error?: string;
}

export interface PassiveNotice {
  id: string;
  text: string;
}

export interface TransferHistoryItem {
  id: string;
  direction: 'in' | 'out';
  peerId: string;
  peerName: string;
  kind: TransferKind;
  filename: string;
  sizeBytes: number;
  via: TransferVia;
  savedPath?: string;
  savedFolder?: string;
  textPreview?: string;
  thumbBase64?: string;
  ok: boolean;
  error?: string;
  timestamp: number;
}

export interface DemoIngestPreview {
  id: number;
  label: string;
  ext: string;
  isImage: boolean;
  startX: number;
  startY: number;
  previewDataUrl?: string;
}

export interface NativeDragPreview {
  id: number;
  label: string;
  ext: string;
  count: number;
  isImage: boolean;
  previewDataUrl?: string;
  x: number;
  y: number;
}

export type OverlayMode = 'idle' | 'portal' | 'capsule';
export type BleProximityStatus = 'available' | 'disabled' | 'unavailable';

export type UpdateStatus =
  | 'idle'
  | 'checking'
  | 'up_to_date'
  | 'available'
  | 'downloading'
  | 'verifying'
  | 'ready_to_install'
  | 'error';

export interface UpdateStateSnapshot {
  status: UpdateStatus;
  currentVersion: string;
  latestVersion?: string;
  releaseName?: string;
  releaseUrl?: string;
  publishedAt?: string;
  assetName?: string;
  assetUrl?: string;
  assetSizeBytes?: number;
  sha256Expected?: string;
  downloadedBytes?: number;
  downloadPct?: number;
  lastCheckedAt?: number;
  dismissedVersion?: string;
  error?: string;
}

export interface DesktopStateSnapshot {
  connectionState: 'connecting' | 'connected' | 'reconnecting' | 'offline';
  signalingRoute: 'lan' | 'tailscale' | null;
  serverRttMs: number | null;
  discoveryActive: boolean;
  selfDevice: DeviceRecord;
  devices: EnrichedDevice[];
  pairedDeviceIds: string[];
  activeTargetId: string | null;
  pendingPairRequest: PendingPairRequest | null;
  pendingGuestRequest: PendingGuestRequest | null;
  webDrop: WebDropSessionSnapshot;
  guestModeExpiresAt: number | null;
  activeIncoming: IncomingCapsuleState | null;
  activeIncomingBatch: IncomingBatchState | null;
  activeOutgoing: OutgoingTransferState | null;
  activeOutgoingBatch: OutgoingBatchState | null;
  passiveNotice: PassiveNotice | null;
  history: TransferHistoryItem[];
  dropDir: string;
  defaultDropDir?: string;
  autoClipboardSync: boolean;
  autoOpenReceived: boolean;
  sortByCategory: boolean;
  bleProximityEnabled: boolean;
  startOnLogin: boolean;
  bleStatus: BleProximityStatus;
  bleStatusDetail?: string;
  proximityLockedDeviceId: string | null;
  overlayMode: OverlayMode;
  isDarkTheme: boolean;
  captureBackdrop?: boolean;
  cursorOverCard: boolean;
  incomingClosing: boolean;
  incomingAutoDismissMs: number;
  demoIngest: DemoIngestPreview | null;
  demoSwipeX?: number;
  demoMinimized?: boolean;
  nativeDragPreview?: NativeDragPreview | null;
  appVersion?: string;
  platform?: 'windows' | 'linux' | 'macos' | string;
  autoCheckUpdates?: boolean;
  updateState?: UpdateStateSnapshot;
  soundEnabled?: boolean;
  soundVolume?: number;
  clipboardSoundEnabled?: boolean;
  mirroredNotifications?: MirroredNotification[];
  tabHandoff?: TabHandoffSnapshot;
  wirelessAdb?: WirelessAdbSnapshot;
  webcam?: WebcamSnapshot;
}

export interface VelaApi {
  getState: () => Promise<DesktopStateSnapshot>;
  onState: (cb: (state: DesktopStateSnapshot) => void) => () => void;
  onNativeDragPreview?: (cb: (preview: NativeDragPreview) => void) => () => void;
  onNativeDragMove?: (cb: (pos: { x: number; y: number }) => void) => () => void;
  onNativeDragDrop?: (cb: (preview: NativeDragPreview) => void) => () => void;
  onNativeDragLeave?: (cb: () => void) => () => void;
  setOverlayIgnoreMouse: (ignore: boolean) => void;
  setInteractiveRects: (rects: InteractiveRect[]) => void;
  confirmFileDrag: () => void;
  closePortal: () => void;
  openPortal: () => void;
  beginIncomingClose: (transferId?: string) => void;
  dismissCapsule: (transferId?: string) => void;
  notifyPortalDrop: () => void;
  sendFiles: (targetId: string, filePaths: string[]) => Promise<{ ok: boolean; error?: string }>;
  pickAndSendFiles: (targetId: string) => Promise<{ ok: boolean; error?: string }>;
  pickAndSendFolder: (targetId: string) => Promise<{ ok: boolean; error?: string }>;
  skipIncomingBatchItem: (batchId: string, transferId: string) => Promise<{ ok: boolean }>;
  cancelIncomingBatch: (batchId: string) => Promise<{ ok: boolean }>;
  cancelIncomingSingle: (transferId: string) => Promise<{ ok: boolean }>;
  skipOutgoingBatchItem: (batchId?: string, transferId?: string) => Promise<{ ok: boolean }>;
  cancelOutgoingBatch: (batchId?: string) => Promise<{ ok: boolean }>;
  cancelOutgoingSingle: (transferId?: string) => Promise<{ ok: boolean }>;
  sendClipboard: (targetId: string, customText?: string) => Promise<{ ok: boolean; error?: string }>;
  requestPair: (deviceId: string) => Promise<{ ok: boolean; code?: string; error?: string }>;
  pairByIp: (
    rawAddress: string
  ) => Promise<{
    ok: boolean;
    code?: string;
    peerName?: string;
    alreadyPaired?: boolean;
    message?: string;
    error?: string;
  }>;
  respondPair: (requestId: string, accepted: boolean) => Promise<{ ok: boolean; error?: string }>;
  unpairDevice: (deviceId: string) => Promise<{ ok: boolean }>;
  setActiveTarget: (deviceId: string) => Promise<void>;
  refreshDiscovery: () => void;
  setAutoClipboardSync: (enabled: boolean) => Promise<boolean>;
  setAutoOpenReceived: (enabled: boolean) => Promise<boolean>;
  setSortByCategory: (enabled: boolean) => Promise<boolean>;
  setBleProximityEnabled: (enabled: boolean) => Promise<boolean>;
  setStartOnLogin: (enabled: boolean) => Promise<boolean>;
  setAutoCheckUpdates: (enabled: boolean) => Promise<boolean>;
  setSoundEnabled: (enabled: boolean) => Promise<boolean>;
  setSoundVolume: (volume: number) => Promise<number>;
  setClipboardSoundEnabled: (enabled: boolean) => Promise<boolean>;
  checkForUpdates: (force?: boolean) => Promise<UpdateStateSnapshot>;
  installUpdate: () => Promise<{ ok: boolean; error?: string }>;
  dismissUpdate: (version: string) => Promise<{ ok: boolean }>;
  getClipboardPreview: () => Promise<string>;
  copyFile: (savedPath: string) => Promise<boolean>;
  copyItem: (payload: {
    kind: TransferKind;
    savedPath?: string;
    text?: string;
    suppressSync?: boolean;
  }) => Promise<boolean>;
  openPath: (savedPath: string) => Promise<void>;
  openExternalUrl: (url: string) => Promise<boolean>;
  revealInFolder: (savedPath: string) => Promise<void>;
  openDropFolder: () => Promise<void>;
  pickDropDir: () => Promise<{ ok: boolean; dropDir?: string; cancelled?: boolean; error?: string }>;
  resetDropDir: () => Promise<{ ok: boolean; dropDir?: string; error?: string }>;
  startWebDrop: () => Promise<WebDropSessionSnapshot>;
  stopWebDrop: () => Promise<WebDropSessionSnapshot>;
  pickWebDropFiles: () => Promise<WebDropSessionSnapshot>;
  removeWebDropFile: (fileId: string) => Promise<WebDropSessionSnapshot>;
  setGuestMode: (enabled: boolean) => Promise<{ active: boolean; expiresAt: number | null }>;
  respondGuestRequest: (requestId: string, accepted: boolean) => Promise<{ ok: boolean }>;
  pickAndSendGuestFile: (deviceId: string) => Promise<{ ok: boolean; error?: string }>;
  startDrag: (savedPath: string) => void;
  getFilePaths: (files: File[]) => string[];
  hidePopover: () => void;
  dismissNotification: (fromId: string, key: string) => Promise<{ ok: boolean; error?: string }>;
  replyNotification: (
    fromId: string,
    key: string,
    replyText: string
  ) => Promise<{ ok: boolean; error?: string }>;
  copyNotificationOtp: (
    fromId: string,
    key: string,
    otp: string
  ) => Promise<{ ok: boolean; error?: string }>;
  requestContinuityCapture: (
    targetId: string,
    mode: 'photo' | 'document' | 'sketch'
  ) => Promise<{ ok: boolean; error?: string }>;
  setTabHandoffEnabled: (enabled: boolean) => Promise<boolean>;
  regenerateTabHandoffToken: () => Promise<string>;
  openTabHandoff: () => Promise<{ ok: boolean; error?: string }>;
  dismissTabHandoff: () => Promise<{ ok: boolean; error?: string }>;
  setWirelessAdbEnabled: (enabled: boolean) => Promise<WirelessAdbSnapshot>;
  setWirelessAdbAutoConnect: (enabled: boolean) => Promise<WirelessAdbSnapshot>;
  wirelessAdbStartQr: () => Promise<WirelessAdbQrSession>;
  wirelessAdbCancelQr: () => Promise<WirelessAdbSnapshot>;
  wirelessAdbPairCode: (address: string, code: string) => Promise<{ ok: boolean; error?: string }>;
  wirelessAdbConnect: (address?: string) => Promise<{ ok: boolean; error?: string }>;
  wirelessAdbDisconnect: () => Promise<{ ok: boolean; error?: string }>;
  wirelessAdbScan: () => Promise<WirelessAdbSnapshot>;
  wirelessAdbGrantSecureSettings: (serial?: string) => Promise<{ ok: boolean; error?: string }>;
  webcamStart: (
    targetId: string,
    opts?: { facing?: string; width?: number; height?: number; fps?: number }
  ) => Promise<{ ok: boolean; error?: string }>;
  webcamStop: () => Promise<{ ok: boolean; error?: string }>;
  webcamSwitchCamera: () => Promise<WebcamSnapshot>;
  webcamRotate: () => Promise<WebcamSnapshot>;
  webcamToggleMirror: () => Promise<WebcamSnapshot>;
  webcamRegisterDriver: () => Promise<{ ok: boolean; error?: string }>;
  webcamUnregisterDriver: () => Promise<{ ok: boolean; error?: string }>;
}

export type { PairedDeviceRecord, PendingPairRequest };

declare global {
  interface Window {
    vela: VelaApi;
  }
}
