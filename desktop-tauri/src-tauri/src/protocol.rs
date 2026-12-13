use serde::{Deserialize, Serialize};
use url::Url;

pub mod ports {
    pub const HOMESERVER: u16 = 3101;
    pub const DESKTOP: u16 = 3102;
    pub const ANDROID: u16 = 3103;
    pub const DISCOVERY_UDP: u16 = 3105;
    pub const DESKTOP_HTTPS: u16 = 3112;
    pub const ANDROID_HTTPS: u16 = 3113;
    pub const HTTPS_PORT_OFFSET: u16 = 10;
}

pub const CHUNK_THRESHOLD_BYTES: u64 = 25 * 1024 * 1024;
pub const CHUNK_SIZE_BYTES: usize = 4 * 1024 * 1024;
pub const GUEST_MODE_DURATION_MS: u64 = 10 * 60 * 1000;
pub const WEB_DROP_DURATION_MS: u64 = 15 * 60 * 1000;
pub const MAX_WEB_DROP_CLIPBOARD_BYTES: usize = 64 * 1024;
pub const SMALL_OUTGOING_PORTAL_MAX_BYTES: u64 = 8 * 1024 * 1024;
pub const MAX_CLIPBOARD_IMAGE_BYTES: usize = 12 * 1024 * 1024;
pub const DISCOVERY_MULTICAST_ADDR: &str = "239.255.42.99";

pub mod paths {
    pub const WS_BEAM: &str = "/ws/beam";
    pub const HEALTH: &str = "/health";
    pub const AUTH_CERT: &str = "/auth/cert";
    pub const DEVICES: &str = "/api/devices";
    pub const PEER_UPLOAD: &str = "/beam/upload";
    pub const PEER_UPLOAD_STATUS: &str = "/beam/upload-status";
    pub const PEER_UPLOAD_CHUNK: &str = "/beam/upload-chunk";
    pub const PEER_CLIPBOARD: &str = "/beam/clipboard";
    pub const PEER_CLIPBOARD_IMAGE: &str = "/beam/clipboard-image";
    pub const CLIPBOARD_SYNC: &str = "/clipboard/sync";
    pub const CLIPBOARD_IMAGE: &str = "/clipboard/image";
    pub const BATCH_ANNOUNCE: &str = "/beam/batch-announce";
    pub const BATCH_CANCEL: &str = "/beam/batch-cancel";
    pub const PEER_CANCEL: &str = "/beam/cancel";
    pub const VAULT_UPLOAD: &str = "/api/vault/upload";
    pub const PAIR_REQUEST: &str = "/pair/request";
    pub const PAIR_RESPOND: &str = "/pair/respond";
    pub const PAIR_UNPAIR: &str = "/pair/unpair";
    pub const WEB_DROP: &str = "/drop";
    pub const WEB_DROP_AUTH: &str = "/drop/auth";
    pub const WEB_DROP_FILES: &str = "/drop/files";
    pub const WEB_DROP_DOWNLOAD: &str = "/drop/download";
    pub const WEB_DROP_DOWNLOAD_ALL: &str = "/drop/download-all";
    pub const WEB_DROP_UPLOAD: &str = "/drop/upload";
    pub const WEB_DROP_CLIPBOARD: &str = "/drop/clipboard";
    pub const GUEST_REQUEST: &str = "/guest/request";
    pub const CONTINUITY_INPUT: &str = "/continuity/input";
    pub const CONTINUITY_NOTIFICATION: &str = "/continuity/notification";
    pub const CONTINUITY_NOTIFICATION_ACTION: &str = "/continuity/notification/action";
    pub const CONTINUITY_CAPTURE_REQUEST: &str = "/continuity/capture/request";
    pub const CONTINUITY_CAPTURE_UPLOAD: &str = "/continuity/capture/upload";
    pub const CONTINUITY_TAB: &str = "/continuity/tab";
    pub const CONTINUITY_ADB_HINT: &str = "/continuity/adb-hint";
    pub const CONTINUITY_ADB_DISCOVER: &str = "/continuity/adb-discover";
    pub const CONTINUITY_WEBCAM_REQUEST: &str = "/continuity/webcam/request";
    pub const CONTINUITY_WEBCAM_CONTROL: &str = "/continuity/webcam/control";
    pub const CONTINUITY_REMOTE_START: &str = "/continuity/remote/start";
    pub const CONTINUITY_REMOTE_STOP: &str = "/continuity/remote/stop";
    pub const CONTINUITY_REMOTE_STATUS: &str = "/continuity/remote/status";
    pub const LOCAL_TAB_HANDOFF: &str = "/local/tab-handoff";
}

pub mod headers {
    pub const TOKEN: &str = "x-vela-token";
    pub const DROP_TOKEN: &str = "x-vela-drop-token";
    pub const DROP_SESSION: &str = "x-vela-drop-session";
    pub const TRANSFER_ID: &str = "x-vela-transfer-id";
    pub const FILENAME: &str = "x-vela-filename";
    pub const FILE_NAME: &str = "x-vela-file-name";
    pub const REL_PATH: &str = "x-vela-rel-path";
    pub const SENDER_ID: &str = "x-vela-sender";
    pub const SENDER_ID_ALT: &str = "x-vela-sender-id";
    pub const TARGET_ID: &str = "x-vela-target";
    pub const MIME: &str = "x-vela-mime";
    pub const MIME_TYPE: &str = "x-vela-mime-type";
    pub const TOTAL_SIZE: &str = "x-vela-total-size";
    pub const CHUNK_OFFSET: &str = "x-vela-chunk-offset";
    pub const CHUNK_LENGTH: &str = "x-vela-chunk-length";
    pub const CHUNK_SHA256: &str = "x-vela-chunk-sha256";
    pub const RECEIVED_BYTES: &str = "x-vela-received-bytes";
    pub const BATCH_ID: &str = "x-vela-batch-id";
    pub const BATCH_INDEX: &str = "x-vela-batch-index";
    pub const BATCH_TOTAL: &str = "x-vela-batch-total";
    pub const BATCH_TOTAL_BYTES: &str = "x-vela-batch-total-bytes";
    pub const CLIP_HASH: &str = "x-vela-clip-hash";
    pub const CAPTURE_MODE: &str = "x-vela-capture-mode";
    pub const CAPTURE_REQUEST_ID: &str = "x-vela-request-id";
    pub const EXT_TOKEN: &str = "x-vela-ext-token";
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum DeviceKind {
    Pc,
    Phone,
    Server,
}

impl Default for DeviceKind {
    fn default() -> Self {
        Self::Pc
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TransferKind {
    File,
    Image,
    Clipboard,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TransferVia {
    DirectLan,
    DirectTailscale,
    HomeserverVault,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum PeerRoute {
    Lan,
    Tailscale,
    Vault,
    Offline,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum OverlayMode {
    Idle,
    Portal,
    Capsule,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum BleProximityStatus {
    Available,
    Disabled,
    Unavailable,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ConnectionState {
    Connecting,
    Connected,
    Reconnecting,
    Offline,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SignalingRoute {
    Lan,
    Tailscale,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum BatchItemStatus {
    Queued,
    Receiving,
    Peeling,
    Complete,
    Skipped,
    Error,
    Cancelled,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRecord {
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub online: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub paired: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub always_on: Option<bool>,
    pub lan_ip: String,
    pub tailscale_ip: String,
    pub http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub guest_mode: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub guest_expires_in_sec: Option<u64>,
    pub rtt_ms: Option<u64>,
    pub last_seen: u64,
    pub accent_color: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EnrichedDevice {
    #[serde(flatten)]
    pub device: DeviceRecord,
    pub route: PeerRoute,
    pub probe_rtt_ms: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDeviceRecord {
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub shared_secret: String,
    #[serde(default)]
    pub lan_ip: String,
    #[serde(default)]
    pub tailscale_ip: String,
    pub http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(default = "default_accent_color")]
    pub accent_color: String,
    #[serde(default)]
    pub paired_at: u64,
}

fn default_accent_color() -> String {
    "#0A59F7".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveryBeacon {
    #[serde(rename = "type")]
    pub msg_type: String,
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    #[serde(default)]
    pub lan_ip: String,
    #[serde(default)]
    pub tailscale_ip: String,
    pub http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub guest_mode: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub guest_expires_in_sec: Option<u64>,
    #[serde(default = "default_accent_color")]
    pub accent_color: String,
    #[serde(default)]
    pub ts: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairRequestPayload {
    pub request_id: String,
    pub from_id: String,
    pub from_name: String,
    #[serde(default)]
    pub from_kind: DeviceKind,
    #[serde(default)]
    pub from_lan_ip: String,
    #[serde(default)]
    pub from_tailscale_ip: String,
    #[serde(default)]
    pub from_http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub from_https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(default = "default_accent_color")]
    pub accent_color: String,
    pub code: String,
    pub secret: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairRespondPayload {
    pub request_id: String,
    pub from_id: String,
    #[serde(default)]
    pub from_name: String,
    #[serde(default)]
    pub from_kind: DeviceKind,
    #[serde(default)]
    pub from_lan_ip: String,
    #[serde(default)]
    pub from_tailscale_ip: String,
    #[serde(default)]
    pub from_http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub from_https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(default = "default_accent_color")]
    pub accent_color: String,
    pub accepted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PendingPairRequest {
    pub request_id: String,
    pub direction: String, // "incoming" | "outgoing"
    pub peer_id: String,
    pub peer_name: String,
    pub peer_kind: DeviceKind,
    pub peer_lan_ip: String,
    pub peer_tailscale_ip: String,
    pub peer_http_port: u16,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_cert_fingerprint: Option<String>,
    pub accent_color: String,
    pub code: String,
    pub created_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthCertResponse {
    pub ok: bool,
    pub device_id: String,
    pub https_port: u16,
    pub cert_fingerprint: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadStatusResponse {
    pub ok: bool,
    pub transfer_id: String,
    pub received_bytes: u64,
    pub total_size: u64,
    pub completed: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadChunkResponse {
    pub ok: bool,
    pub transfer_id: String,
    pub received_bytes: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub total_size: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub completed: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub filename: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_folder: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub via: Option<TransferVia>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadResponse {
    pub ok: bool,
    pub transfer_id: String,
    pub filename: String,
    pub saved_path: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_folder: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auto_opened: Option<bool>,
    pub size_bytes: u64,
    pub via: TransferVia,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerClipboardRequest {
    pub transfer_id: String,
    pub from_id: String,
    pub from_name: String,
    pub text: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub passive: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hash: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerClipboardResponse {
    pub ok: bool,
    pub transfer_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchAnnounceItem {
    pub index: usize,
    pub transfer_id: String,
    pub filename: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rel_path: Option<String>,
    pub mime: String,
    pub kind: TransferKind,
    pub size_bytes: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub thumb_base64: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchAnnouncePayload {
    pub batch_id: String,
    pub from_id: String,
    pub from_name: String,
    pub total_files: usize,
    pub total_bytes: u64,
    pub items: Vec<BatchAnnounceItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchCancelPayload {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub batch_id: Option<String>,
    #[serde(default)]
    pub from_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub scope: Option<String>, // "item" | "all"
    #[serde(skip_serializing_if = "Option::is_none")]
    pub transfer_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GuestRequestPayload {
    pub transfer_id: String,
    pub from_device_id: String,
    pub from_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub from_platform: Option<String>,
    pub file_name: String,
    pub file_size: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mime_type: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GuestRequestResponse {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub accepted: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub guest_token: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub https_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cert_fingerprint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PendingGuestRequest {
    pub request_id: String,
    pub transfer_id: String,
    pub from_device_id: String,
    pub from_name: String,
    pub from_platform: String,
    pub file_name: String,
    pub file_size: u64,
    pub mime_type: String,
    pub created_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebDropSharedFile {
    pub id: String,
    pub name: String,
    pub size_bytes: u64,
    pub mime: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebDropSessionSnapshot {
    pub active: bool,
    pub url: String,
    pub pin: String,
    pub qr_svg: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tailscale_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tailscale_qr_svg: Option<String>,
    pub expires_at: Option<u64>,
    pub shared_files: Vec<WebDropSharedFile>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InteractiveRect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IncomingCapsuleState {
    pub transfer_id: String,
    pub from_id: String,
    pub from_name: String,
    pub kind: TransferKind,
    pub filename: String,
    pub mime: String,
    pub size_bytes: u64,
    pub received_bytes: u64,
    pub pct: u8,
    pub via: TransferVia,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub thumb_base64: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_folder: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub text_preview: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub full_text: Option<String>,
    pub status: String, // "receiving" | "complete" | "error"
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub started_at: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub completed_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OutgoingTransferState {
    pub transfer_id: String,
    pub to_id: String,
    pub to_name: String,
    pub kind: TransferKind,
    pub filename: String,
    pub size_bytes: u64,
    pub sent_bytes: u64,
    pub pct: u8,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub via: Option<TransferVia>,
    pub status: String, // "sending" | "complete" | "cancelled" | "error"
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub started_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IncomingBatchItemState {
    pub index: usize,
    pub transfer_id: String,
    pub filename: String,
    pub mime: String,
    pub kind: TransferKind,
    pub size_bytes: u64,
    pub received_bytes: u64,
    pub pct: u8,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub thumb_base64: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_folder: Option<String>,
    pub status: BatchItemStatus,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IncomingBatchState {
    pub batch_id: String,
    pub from_id: String,
    pub from_name: String,
    pub via: TransferVia,
    pub total_files: usize,
    pub total_bytes: u64,
    pub received_bytes: u64,
    pub pct: u8,
    #[serde(rename = "speedMBps")]
    pub speed_mbps: f64,
    pub current_index: usize,
    pub completed_count: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skipped_count: Option<usize>,
    pub failed_count: usize,
    pub save_dir: String,
    pub status: String, // "receiving" | "complete" | "cancelled" | "error"
    pub items: Vec<IncomingBatchItemState>,
    pub started_at: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub completed_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OutgoingBatchState {
    pub batch_id: String,
    pub to_id: String,
    pub to_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub via: Option<TransferVia>,
    pub total_files: usize,
    pub total_bytes: u64,
    pub sent_bytes: u64,
    pub pct: u8,
    #[serde(rename = "speedMBps")]
    pub speed_mbps: f64,
    pub current_index: usize,
    pub current_filename: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub active_item_transfer_id: Option<String>,
    pub completed_count: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skipped_count: Option<usize>,
    pub status: String, // "sending" | "complete" | "cancelled" | "error"
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub started_at: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub completed_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PassiveNotice {
    pub id: String,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferHistoryItem {
    pub id: String,
    pub direction: String, // "in" | "out"
    pub peer_id: String,
    pub peer_name: String,
    pub kind: TransferKind,
    pub filename: String,
    pub size_bytes: u64,
    pub via: TransferVia,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved_folder: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub text_preview: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub thumb_base64: Option<String>,
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub timestamp: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DemoIngestPreview {
    pub id: u64,
    pub label: String,
    pub ext: String,
    pub is_image: bool,
    pub start_x: f64,
    pub start_y: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub preview_data_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeDragPreview {
    pub id: u64,
    pub label: String,
    pub ext: String,
    pub count: usize,
    pub is_image: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub preview_data_url: Option<String>,
    pub x: f64,
    pub y: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateStateSnapshot {
    pub status: String, // "idle" | "checking" | "up_to_date" | "available" | "downloading" | "verifying" | "ready_to_install" | "error"
    pub current_version: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub latest_version: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub release_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub release_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub published_at: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub asset_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub asset_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub asset_size_bytes: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sha256_expected: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub downloaded_bytes: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub download_pct: Option<u8>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_checked_at: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub dismissed_version: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl UpdateStateSnapshot {
    pub fn initial(
        current_version: String,
        last_checked_at: Option<u64>,
        dismissed_version: Option<String>,
    ) -> Self {
        Self {
            status: "idle".to_string(),
            current_version,
            latest_version: None,
            release_name: None,
            release_url: None,
            published_at: None,
            asset_name: None,
            asset_url: None,
            asset_size_bytes: None,
            sha256_expected: None,
            downloaded_bytes: None,
            download_pct: None,
            last_checked_at,
            dismissed_version,
            error: None,
        }
    }
}

pub fn current_platform() -> &'static str {
    #[cfg(windows)]
    {
        "windows"
    }
    #[cfg(target_os = "linux")]
    {
        "linux"
    }
    #[cfg(target_os = "macos")]
    {
        "macos"
    }
    #[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
    {
        "unknown"
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopStateSnapshot {
    pub connection_state: ConnectionState,
    pub signaling_route: Option<SignalingRoute>,
    pub server_rtt_ms: Option<u64>,
    pub discovery_active: bool,
    pub self_device: DeviceRecord,
    pub devices: Vec<EnrichedDevice>,
    pub paired_device_ids: Vec<String>,
    pub active_target_id: Option<String>,
    pub pending_pair_request: Option<PendingPairRequest>,
    pub pending_guest_request: Option<PendingGuestRequest>,
    pub web_drop: WebDropSessionSnapshot,
    pub guest_mode_expires_at: Option<u64>,
    pub active_incoming: Option<IncomingCapsuleState>,
    pub active_incoming_batch: Option<IncomingBatchState>,
    pub active_outgoing: Option<OutgoingTransferState>,
    pub active_outgoing_batch: Option<OutgoingBatchState>,
    pub passive_notice: Option<PassiveNotice>,
    pub history: Vec<TransferHistoryItem>,
    pub drop_dir: String,
    pub default_drop_dir: String,
    pub auto_clipboard_sync: bool,
    pub auto_open_received: bool,
    pub sort_by_category: bool,
    pub ble_proximity_enabled: bool,
    pub start_on_login: bool,
    pub ble_status: BleProximityStatus,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ble_status_detail: Option<String>,
    pub proximity_locked_device_id: Option<String>,
    pub overlay_mode: OverlayMode,
    pub is_dark_theme: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub capture_backdrop: Option<bool>,
    pub cursor_over_card: bool,
    pub incoming_closing: bool,
    pub incoming_auto_dismiss_ms: u64,
    pub demo_ingest: Option<DemoIngestPreview>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub demo_swipe_x: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub demo_minimized: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub native_drag_preview: Option<NativeDragPreview>,
    pub app_version: String,
    pub platform: String,
    pub auto_check_updates: bool,
    pub sound_enabled: bool,
    pub sound_volume: u8,
    pub clipboard_sound_enabled: bool,
    pub update_state: UpdateStateSnapshot,
    #[serde(default)]
    pub mirrored_notifications: Vec<crate::continuity::MirroredNotification>,
    #[serde(default)]
    pub tab_handoff: crate::tab_handoff::TabHandoffSnapshot,
    #[serde(default)]
    pub wireless_adb: crate::wireless_adb::WirelessAdbSnapshot,
    #[serde(default)]
    pub webcam: crate::webcam::WebcamSnapshot,
    #[serde(default)]
    pub phone_mirror: crate::phone_mirror::PhoneMirrorSnapshot,
    #[serde(default)]
    pub universal_control: crate::universal_control::UniversalControlSnapshot,
    #[serde(default)]
    pub remote_desktop: crate::remote_desktop::RemoteDesktopSnapshot,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CopyItemPayload {
    pub kind: TransferKind,
    #[serde(default)]
    pub saved_path: Option<String>,
    #[serde(default)]
    pub text: Option<String>,
    #[serde(default)]
    pub suppress_sync: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OkResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DropDirResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub drop_dir: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cancelled: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RequestPairResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairByIpResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub already_paired: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GuestModeResult {
    pub active: bool,
    pub expires_at: Option<u64>,
}

pub fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn is_valid_cert_fingerprint(fp: &str) -> bool {
    let t = fp.trim();
    t.len() == 64 && t.bytes().all(|b| b.is_ascii_hexdigit())
}

pub fn normalize_cert_fingerprint(fp: Option<&str>) -> String {
    match fp {
        Some(s) if is_valid_cert_fingerprint(s) => s.trim().to_ascii_lowercase(),
        _ => String::new(),
    }
}

pub fn extract_single_handoff_url(text: &str) -> Option<String> {
    let trimmed = text.trim();
    if trimmed.is_empty() || trimmed.len() > 2048 {
        return None;
    }
    if trimmed
        .chars()
        .any(|c| c.is_whitespace() || (c as u32) < 0x20)
    {
        return None;
    }
    let lower_prefix = trimmed.get(..8).unwrap_or(trimmed).to_ascii_lowercase();
    if !lower_prefix.starts_with("http://") && !lower_prefix.starts_with("https://") {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return None;
    }
    let host = parsed.host_str()?.to_ascii_lowercase();
    if host.is_empty() {
        return None;
    }
    let is_ipv4 = host.parse::<std::net::Ipv4Addr>().is_ok();
    let is_local = host == "localhost";
    let is_domain = host.contains('.')
        && !host.starts_with('.')
        && !host.ends_with('.')
        && host
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'.' || b == b'-')
        && host
            .split('.')
            .all(|l| !l.is_empty() && !l.starts_with('-') && !l.ends_with('-'));
    if !is_ipv4 && !is_local && !is_domain {
        return None;
    }
    Some(parsed.to_string())
}

pub fn sanitize_rel_path(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    let decoded = percent_encoding::percent_decode_str(raw)
        .decode_utf8()
        .map(|s| s.into_owned())
        .unwrap_or_else(|_| raw.to_string());
    if decoded.contains('\0') {
        return String::new();
    }
    let normalized = decoded.replace('\\', "/");
    let normalized = normalized.trim();
    if normalized.is_empty() {
        return String::new();
    }
    let bytes = normalized.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        return String::new();
    }
    let stripped = normalized.trim_start_matches('/');
    if stripped.is_empty() {
        return String::new();
    }

    let mut clean_parts: Vec<String> = Vec::new();
    for part in stripped.split('/') {
        let trimmed = part.trim();
        if trimmed.is_empty() || trimmed == "." {
            continue;
        }
        if trimmed == ".." || trimmed.contains(':') {
            return String::new();
        }
        let replaced: String = trimmed
            .chars()
            .map(|c| {
                if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*')
                    || (c as u32) < 0x20
                {
                    '_'
                } else {
                    c
                }
            })
            .collect();
        let trimmed_end = replaced.trim_end_matches(|c| c == '.' || c == ' ').trim();
        let safe: String = trimmed_end.chars().take(120).collect();
        if safe.is_empty() || safe == "." || safe == ".." {
            return String::new();
        }
        clean_parts.push(safe);
        if clean_parts.len() > 16 {
            return String::new();
        }
    }
    clean_parts.join("/")
}

pub fn sanitize_filename(raw: &str) -> String {
    let base_raw = raw
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or("beam-file");
    let cleaned: String = base_raw
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*')
                || (c as u32) < 0x20
            {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_end_matches(|c| c == '.' || c == ' ');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        format!("beam-{}.bin", now_ms())
    } else {
        trimmed.chars().take(180).collect()
    }
}
