use serde::{Deserialize, Serialize};

pub const PORT_DESKTOP: u16 = 3102;
pub const PORT_ANDROID: u16 = 3103;
pub const PORT_DISCOVERY_UDP: u16 = 3105;
pub const DISCOVERY_MULTICAST_ADDR: &str = "239.255.42.99";

pub mod paths {
    pub const HEALTH: &str = "/health";
    pub const PEER_UPLOAD: &str = "/beam/upload";
    pub const PEER_CLIPBOARD: &str = "/beam/clipboard";
    pub const PEER_CLIPBOARD_IMAGE: &str = "/beam/clipboard-image";
    pub const BATCH_ANNOUNCE: &str = "/beam/batch-announce";
    pub const BATCH_CANCEL: &str = "/beam/batch-cancel";
    pub const PAIR_REQUEST: &str = "/pair/request";
    pub const PAIR_RESPOND: &str = "/pair/respond";
    pub const PAIR_UNPAIR: &str = "/pair/unpair";
    pub const GUEST_REQUEST: &str = "/guest/request";
}

pub mod headers {
    pub const TOKEN: &str = "x-vela-token";
    pub const TRANSFER_ID: &str = "x-vela-transfer-id";
    pub const FILENAME: &str = "x-vela-filename";
    pub const REL_PATH: &str = "x-vela-rel-path";
    pub const SENDER_ID: &str = "x-vela-sender";
    pub const SENDER_ID_ALT: &str = "x-vela-sender-id";
    pub const TARGET_ID: &str = "x-vela-target";
    pub const MIME: &str = "x-vela-mime";
    pub const BATCH_ID: &str = "x-vela-batch-id";
    pub const BATCH_INDEX: &str = "x-vela-batch-index";
    pub const BATCH_TOTAL: &str = "x-vela-batch-total";
    pub const BATCH_TOTAL_BYTES: &str = "x-vela-batch-total-bytes";
    pub const CLIP_HASH: &str = "x-vela-clip-hash";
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PeerRoute {
    Lan,
    Tailscale,
    Offline,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRecord {
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub online: bool,
    #[serde(default)]
    pub paired: bool,
    #[serde(default)]
    pub always_on: bool,
    #[serde(default)]
    pub lan_ip: String,
    #[serde(default)]
    pub tailscale_ip: String,
    pub http_port: u16,
    pub rtt_ms: Option<u64>,
    pub last_seen: u64,
    #[serde(default = "default_accent")]
    pub accent_color: String,
}

fn default_accent() -> String {
    "#0A59F7".to_string()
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
    #[serde(default = "default_accent")]
    pub accent_color: String,
    pub paired_at: u64,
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
    #[serde(default = "default_accent")]
    pub accent_color: String,
    pub ts: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub guest_mode: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub guest_expires_in_sec: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HealthResponse {
    pub ok: bool,
    #[serde(default)]
    pub service: String,
    pub device_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub lan_ip: String,
    #[serde(default)]
    pub tailscale_ip: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub guest_mode: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub guest_expires_in_sec: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairRequestPayload {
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
    #[serde(default = "default_android_port")]
    pub from_http_port: u16,
    #[serde(default = "default_accent")]
    pub accent_color: String,
    pub code: String,
    pub secret: String,
}

fn default_android_port() -> u16 {
    PORT_ANDROID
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
    #[serde(default = "default_android_port")]
    pub from_http_port: u16,
    #[serde(default = "default_accent")]
    pub accent_color: String,
    pub accepted: bool,
}

#[derive(Debug, Clone)]
pub struct PendingPairRequest {
    pub request_id: String,
    pub direction: PairDirection,
    pub peer_id: String,
    pub peer_name: String,
    pub peer_kind: DeviceKind,
    pub peer_lan_ip: String,
    pub peer_tailscale_ip: String,
    pub peer_http_port: u16,
    pub accent_color: String,
    pub code: String,
    pub secret: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairDirection {
    Incoming,
    Outgoing,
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
    pub size_bytes: u64,
    pub via: TransferVia,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerClipboardRequest {
    #[serde(default)]
    pub transfer_id: String,
    #[serde(default)]
    pub from_id: String,
    #[serde(default)]
    pub from_name: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub passive: Option<bool>,
    #[serde(default)]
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
    #[serde(default)]
    pub index: usize,
    #[serde(default)]
    pub transfer_id: String,
    #[serde(default)]
    pub filename: String,
    #[serde(default)]
    pub mime: String,
    #[serde(default)]
    pub kind: Option<TransferKind>,
    #[serde(default)]
    pub size_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchAnnouncePayload {
    #[serde(default)]
    pub batch_id: String,
    #[serde(default)]
    pub from_id: String,
    #[serde(default)]
    pub from_name: String,
    #[serde(default)]
    pub total_files: usize,
    #[serde(default)]
    pub total_bytes: u64,
    #[serde(default)]
    pub items: Vec<BatchAnnounceItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchCancelPayload {
    #[serde(default)]
    pub batch_id: Option<String>,
    #[serde(default)]
    pub from_id: String,
    #[serde(default)]
    pub scope: Option<String>,
    #[serde(default)]
    pub transfer_id: Option<String>,
    #[serde(default)]
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GuestRequestPayload {
    pub transfer_id: String,
    pub from_device_id: String,
    #[serde(default)]
    pub from_name: String,
    #[serde(default)]
    pub from_platform: Option<String>,
    pub file_name: String,
    pub file_size: u64,
    #[serde(default)]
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
    pub error: Option<String>,
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct PendingGuestRequest {
    pub request_id: String,
    pub transfer_id: String,
    pub from_device_id: String,
    pub from_name: String,
    pub file_name: String,
    pub file_size: u64,
    pub created_at: u64,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn beacon_serializes_camel_case() {
        let b = DiscoveryBeacon {
            msg_type: "vela_beacon".into(),
            device_id: "pc-1234".into(),
            name: "Arch Box".into(),
            kind: DeviceKind::Pc,
            lan_ip: "192.168.1.50".into(),
            tailscale_ip: "100.64.0.10".into(),
            http_port: PORT_DESKTOP,
            accent_color: "#0A59F7".into(),
            ts: 1700000000000,
            guest_mode: None,
            guest_expires_in_sec: None,
        };
        let v = serde_json::to_value(&b).unwrap();
        assert_eq!(v["type"], "vela_beacon");
        assert_eq!(v["deviceId"], "pc-1234");
        assert_eq!(v["lanIp"], "192.168.1.50");
        assert_eq!(v["tailscaleIp"], "100.64.0.10");
        assert_eq!(v["httpPort"], 3102);
        assert_eq!(v["kind"], "pc");
    }

    #[test]
    fn pair_request_roundtrip() {
        let json = r##"{
          "requestId":"req-1",
          "fromId":"android-abc",
          "fromName":"Pixel",
          "fromKind":"phone",
          "fromLanIp":"192.168.1.40",
          "fromTailscaleIp":"",
          "fromHttpPort":3103,
          "accentColor":"#0A59F7",
          "code":"123-456",
          "secret":"sec-xyz"
        }"##;
        let parsed: PairRequestPayload = serde_json::from_str(json).unwrap();
        assert_eq!(parsed.request_id, "req-1");
        assert_eq!(parsed.from_kind, DeviceKind::Phone);
        assert_eq!(parsed.from_http_port, 3103);
        assert_eq!(parsed.code, "123-456");
    }
}
