use crate::config::{
    detect_local_ips, ensure_unique_path, is_genuine_lan_ip, is_tailscale_ip, DesktopConfig,
};
use crate::mime::{classify_file_category, create_thumbnail_base64, guess_mime, is_image_mime};
use crate::protocol::*;
use crate::tls::{build_server_tls_config, safe_compare_str, sha256_hex, TlsIdentity};
use crate::webdrop::{
    estimate_zip_total_bytes, render_web_drop_html, stream_zip_entries, PinVerifyError,
    WebDropManager, ZipSourceFile,
};
use axum::body::Body;
use axum::extract::{Extension, Path as AxumPath, Query, State};
use axum::http::{HeaderMap, HeaderName, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::Router;
use futures_util::StreamExt;
use hyper_util::rt::TokioIo;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::SeekFrom;
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, RwLock};
use tokio::io::{AsyncSeekExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::{mpsc, oneshot};
use tokio_rustls::TlsAcceptor;
use tokio_util::io::ReaderStream;
use tower::ServiceExt;

const PARTIAL_TTL_MS: u64 = 24 * 60 * 60 * 1000;
const UPLOAD_STREAM_IDLE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(20);
const COMPLETED_MAX: usize = 256;

#[derive(Debug, Clone, Copy)]
pub struct IsTls(pub bool);

#[derive(Debug, Clone, Copy)]
pub struct PeerAddr(pub SocketAddr);

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IncomingUploadBatchMeta {
    pub batch_id: String,
    pub index: usize,
    pub total: usize,
    pub total_bytes: u64,
}

#[derive(Debug)]
pub enum ReceiverEvent {
    UploadStart {
        transfer_id: String,
        from_id: String,
        from_name: Option<String>,
        filename: String,
        mime: String,
        kind: TransferKind,
        size_bytes: u64,
        via: TransferVia,
        batch: Option<IncomingUploadBatchMeta>,
    },
    UploadProgress {
        transfer_id: String,
        received_bytes: u64,
        size_bytes: u64,
        pct: u8,
        batch_id: Option<String>,
    },
    UploadComplete {
        transfer_id: String,
        from_id: String,
        from_name: Option<String>,
        filename: String,
        mime: String,
        kind: TransferKind,
        size_bytes: u64,
        saved_path: String,
        saved_folder: String,
        thumb_base64: Option<String>,
        via: TransferVia,
        batch: Option<IncomingUploadBatchMeta>,
    },
    UploadError {
        transfer_id: String,
        error: String,
        batch_id: Option<String>,
    },
    BatchAnnounce {
        payload: BatchAnnouncePayload,
        via: TransferVia,
    },
    BatchCancel(BatchCancelPayload),
    PairRequest {
        payload: PairRequestPayload,
        remote_ip: String,
        remote_is_ts: bool,
    },
    PairRespond {
        payload: PairRespondPayload,
        remote_ip: String,
        remote_is_ts: bool,
    },
    PairUnpair(String),
    Clipboard {
        transfer_id: String,
        from_id: String,
        from_name: String,
        text: String,
        passive: bool,
        hash: Option<String>,
        via: TransferVia,
    },
    WebDropClipboard {
        transfer_id: String,
        text: String,
        via: TransferVia,
    },
    ClipboardImage {
        transfer_id: String,
        from_id: String,
        mime: String,
        hash: String,
        computed_hash: String,
        bytes: Vec<u8>,
        via: TransferVia,
    },
    GuestPrompt {
        request: PendingGuestRequest,
        responder: oneshot::Sender<bool>,
    },
    MirroredNotification {
        from_id: String,
        from_name: String,
        payload: crate::continuity::MirroredNotificationPayload,
    },
    ContinuityCaptureUpload {
        transfer_id: String,
        from_id: String,
        from_name: String,
        mode: String,
        filename: String,
        mime: String,
        size_bytes: u64,
        saved_path: String,
        saved_folder: String,
        thumb_base64: Option<String>,
        clipboard_bytes: Vec<u8>,
        via: TransferVia,
    },
    LocalTabHandoff {
        record: Option<crate::tab_handoff::TabHandoffRecord>,
        should_forward: bool,
    },
    RemoteTabHandoff {
        from_id: String,
        from_name: String,
        payload: crate::tab_handoff::TabHandoffPayload,
    },
    WirelessAdbHint {
        payload: crate::wireless_adb::WirelessAdbHintPayload,
    },
    WebcamUpdated {
        snapshot: crate::webcam::WebcamSnapshot,
    },
    RemoteDesktopUpdated {
        snapshot: crate::remote_desktop::RemoteDesktopSnapshot,
    },
}

#[derive(Debug, Clone)]
struct EphemeralGuestGrant {
    token: String,
    from_device_id: String,
    from_name: String,
    expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PartialUploadMeta {
    transfer_id: String,
    sender_id: String,
    from_name: Option<String>,
    filename: String,
    rel_path: Option<String>,
    mime: String,
    total_size: u64,
    batch: Option<IncomingUploadBatchMeta>,
    created_at: u64,
}

#[derive(Debug, Clone)]
struct CompletedTransferInfo {
    total_size: u64,
    filename: String,
    saved_path: String,
    saved_folder: String,
    via: TransferVia,
}

pub struct ReceiverShared {
    pub config: DesktopConfig,
    pub drop_dir: Arc<RwLock<PathBuf>>,
    pub tls_identity: TlsIdentity,
    pub web_drop: Arc<WebDropManager>,
    pub tab_handoff: Arc<crate::tab_handoff::TabHandoffManager>,
    pub webcam: Arc<crate::webcam::WebcamManager>,
    pub remote_desktop: Arc<crate::remote_desktop::RemoteDesktopManager>,
    pub event_tx: mpsc::UnboundedSender<ReceiverEvent>,
    resolve_peer_by_id: Arc<dyn Fn(&str) -> Option<PairedDeviceRecord> + Send + Sync>,
    resolve_peer_by_token: Arc<dyn Fn(&str) -> Option<PairedDeviceRecord> + Send + Sync>,
    should_sort_by_category: Arc<dyn Fn() -> bool + Send + Sync>,
    get_guest_status: Arc<dyn Fn() -> (bool, u64) + Send + Sync>,

    aborted_transfers: RwLock<HashSet<String>>,
    skipped_transfers: RwLock<HashSet<String>>,
    cancelled_batches: RwLock<HashSet<String>>,
    active_chunk_locks: RwLock<HashSet<String>>,
    started_chunk_transfers: RwLock<HashSet<String>>,
    partial_meta: RwLock<HashMap<String, PartialUploadMeta>>,
    completed_transfers: RwLock<HashMap<String, CompletedTransferInfo>>,
    completed_order: RwLock<Vec<String>>,
    ephemeral_guest_grants: RwLock<HashMap<String, EphemeralGuestGrant>>,
}

impl ReceiverShared {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        config: DesktopConfig,
        drop_dir: Arc<RwLock<PathBuf>>,
        tls_identity: TlsIdentity,
        web_drop: Arc<WebDropManager>,
        event_tx: mpsc::UnboundedSender<ReceiverEvent>,
        resolve_peer_by_id: impl Fn(&str) -> Option<PairedDeviceRecord> + Send + Sync + 'static,
        resolve_peer_by_token: impl Fn(&str) -> Option<PairedDeviceRecord> + Send + Sync + 'static,
        should_sort_by_category: impl Fn() -> bool + Send + Sync + 'static,
        get_guest_status: impl Fn() -> (bool, u64) + Send + Sync + 'static,
    ) -> Arc<Self> {
        let tab_handoff = Arc::new(crate::tab_handoff::TabHandoffManager::new(
            config.tab_handoff_enabled,
            config.tab_handoff_token.clone(),
        ));
        let webcam = Arc::new(crate::webcam::WebcamManager::new());
        let remote_desktop = Arc::new(crate::remote_desktop::RemoteDesktopManager::new());
        let s = Arc::new(Self {
            config,
            drop_dir,
            tls_identity,
            web_drop,
            tab_handoff,
            webcam,
            remote_desktop,
            event_tx,
            resolve_peer_by_id: Arc::new(resolve_peer_by_id),
            resolve_peer_by_token: Arc::new(resolve_peer_by_token),
            should_sort_by_category: Arc::new(should_sort_by_category),
            get_guest_status: Arc::new(get_guest_status),
            aborted_transfers: RwLock::new(HashSet::new()),
            skipped_transfers: RwLock::new(HashSet::new()),
            cancelled_batches: RwLock::new(HashSet::new()),
            active_chunk_locks: RwLock::new(HashSet::new()),
            started_chunk_transfers: RwLock::new(HashSet::new()),
            partial_meta: RwLock::new(HashMap::new()),
            completed_transfers: RwLock::new(HashMap::new()),
            completed_order: RwLock::new(Vec::new()),
            ephemeral_guest_grants: RwLock::new(HashMap::new()),
        });
        s.cleanup_stale_partials(PARTIAL_TTL_MS);
        s
    }

    pub fn current_drop_dir(&self) -> PathBuf {
        self.drop_dir.read().unwrap().clone()
    }

    pub fn partial_dir(&self) -> PathBuf {
        self.current_drop_dir().join(".vela-partial")
    }

    fn safe_transfer_key(transfer_id: &str) -> String {
        let cleaned: String = transfer_id
            .chars()
            .map(|c| {
                if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                    c
                } else {
                    '_'
                }
            })
            .take(96)
            .collect();
        if cleaned.is_empty() {
            sha256_hex(transfer_id.as_bytes())[..16].to_string()
        } else {
            cleaned
        }
    }

    fn part_path(&self, transfer_id: &str) -> PathBuf {
        self.partial_dir()
            .join(format!("{}.part", Self::safe_transfer_key(transfer_id)))
    }

    fn meta_path(&self, transfer_id: &str) -> PathBuf {
        self.partial_dir()
            .join(format!("{}.meta.json", Self::safe_transfer_key(transfer_id)))
    }

    pub fn cleanup_stale_partials(&self, max_age_ms: u64) {
        let dir = self.partial_dir();
        let Ok(entries) = fs::read_dir(&dir) else {
            return;
        };
        let now = std::time::SystemTime::now();
        for entry in entries.flatten() {
            let path = entry.path();
            let name = entry.file_name().to_string_lossy().into_owned();
            if !name.ends_with(".part") && !name.ends_with(".meta.json") {
                continue;
            }
            if let Ok(meta) = entry.metadata() {
                if let Ok(mtime) = meta.modified() {
                    if let Ok(elapsed) = now.duration_since(mtime) {
                        if elapsed.as_millis() as u64 > max_age_ms {
                            let _ = fs::remove_file(path);
                        }
                    }
                }
            }
        }
    }

    fn cleanup_partial_files(&self, transfer_id: &str) {
        self.partial_meta.write().unwrap().remove(transfer_id);
        self.started_chunk_transfers
            .write()
            .unwrap()
            .remove(transfer_id);
        let _ = fs::remove_file(self.part_path(transfer_id));
        let _ = fs::remove_file(self.meta_path(transfer_id));
    }

    fn load_partial_meta(&self, transfer_id: &str) -> Option<PartialUploadMeta> {
        if let Some(m) = self.partial_meta.read().unwrap().get(transfer_id) {
            return Some(m.clone());
        }
        let raw = fs::read_to_string(self.meta_path(transfer_id)).ok()?;
        let parsed: PartialUploadMeta = serde_json::from_str(&raw).ok()?;
        if parsed.transfer_id == transfer_id {
            self.partial_meta
                .write()
                .unwrap()
                .insert(transfer_id.to_string(), parsed.clone());
            Some(parsed)
        } else {
            None
        }
    }

    fn save_partial_meta(&self, meta: &PartialUploadMeta) {
        self.partial_meta
            .write()
            .unwrap()
            .insert(meta.transfer_id.clone(), meta.clone());
        let _ = fs::create_dir_all(self.partial_dir());
        if let Ok(json) = serde_json::to_string(meta) {
            let _ = fs::write(self.meta_path(&meta.transfer_id), json);
        }
    }

    fn record_completed(&self, transfer_id: String, info: CompletedTransferInfo) {
        let mut map = self.completed_transfers.write().unwrap();
        let mut order = self.completed_order.write().unwrap();
        map.insert(transfer_id.clone(), info);
        order.retain(|id| id != &transfer_id);
        order.push(transfer_id);
        while order.len() > COMPLETED_MAX {
            let oldest = order.remove(0);
            map.remove(&oldest);
        }
    }

    pub fn mark_transfer_aborted(&self, transfer_id: &str) {
        self.aborted_transfers
            .write()
            .unwrap()
            .insert(transfer_id.to_string());
        self.cleanup_partial_files(transfer_id);
    }

    pub fn mark_transfer_skipped(&self, transfer_id: &str) {
        self.skipped_transfers
            .write()
            .unwrap()
            .insert(transfer_id.to_string());
        self.mark_transfer_aborted(transfer_id);
    }

    pub fn mark_batch_cancelled(&self, batch_id: &str) {
        self.cancelled_batches
            .write()
            .unwrap()
            .insert(batch_id.to_string());
        let tids: Vec<String> = self
            .partial_meta
            .read()
            .unwrap()
            .iter()
            .filter(|(_, m)| {
                m.batch
                    .as_ref()
                    .map(|b| b.batch_id == batch_id)
                    .unwrap_or(false)
            })
            .map(|(k, _)| k.clone())
            .collect();
        for tid in tids {
            self.cleanup_partial_files(&tid);
        }
    }

    pub fn is_transfer_aborted(&self, transfer_id: &str) -> bool {
        self.aborted_transfers.read().unwrap().contains(transfer_id)
            || self.skipped_transfers.read().unwrap().contains(transfer_id)
    }

    pub fn is_batch_cancelled(&self, batch_id: Option<&str>) -> bool {
        batch_id
            .map(|b| self.cancelled_batches.read().unwrap().contains(b))
            .unwrap_or(false)
    }

    fn prune_expired_guest_grants(&self) {
        let now = now_ms();
        self.ephemeral_guest_grants
            .write()
            .unwrap()
            .retain(|_, g| now <= g.expires_at);
    }

    fn authenticate_guest_token(
        &self,
        headers: &HeaderMap,
        transfer_id: &str,
        consume_immediately: bool,
    ) -> Option<EphemeralGuestGrant> {
        if transfer_id.is_empty() {
            return None;
        }
        self.prune_expired_guest_grants();
        let provided = get_auth_token(headers);
        if provided.is_empty() {
            return None;
        }
        let mut grants = self.ephemeral_guest_grants.write().unwrap();
        let grant = grants.get(transfer_id)?.clone();
        if !safe_compare_str(&provided, &grant.token) {
            return None;
        }
        if consume_immediately {
            grants.remove(transfer_id);
        }
        Some(grant)
    }

    fn consume_guest_grant(&self, transfer_id: &str) {
        self.ephemeral_guest_grants
            .write()
            .unwrap()
            .remove(transfer_id);
    }

    fn authenticate_peer(
        &self,
        headers: &HeaderMap,
        body_from_id: Option<&str>,
    ) -> (bool, String, Option<PairedDeviceRecord>) {
        let provided = get_auth_token(headers);
        let sender_id = {
            let h = get_sender_id(headers);
            if !h.is_empty() {
                h
            } else {
                body_from_id.unwrap_or("").trim().to_string()
            }
        };
        if provided.is_empty() {
            return (false, sender_id, None);
        }
        if !sender_id.is_empty() {
            if let Some(peer) = (self.resolve_peer_by_id)(&sender_id) {
                if safe_compare_str(&provided, &peer.shared_secret) {
                    return (true, peer.device_id.clone(), Some(peer));
                }
            }
        }
        if let Some(peer) = (self.resolve_peer_by_token)(&provided) {
            return (true, peer.device_id.clone(), Some(peer));
        }
        if !self.config.token.is_empty() && safe_compare_str(&provided, &self.config.token) {
            let sid = if sender_id.is_empty() {
                "peer".to_string()
            } else {
                sender_id
            };
            return (true, sid, None);
        }
        (false, sender_id, None)
    }

    fn tls_required_response(
        &self,
        is_tls: bool,
        peer: Option<&PairedDeviceRecord>,
        always_require_tls: bool,
    ) -> Option<Response> {
        if is_tls {
            return None;
        }
        let peer_has_tls = peer
            .map(|p| {
                p.cert_fingerprint
                    .as_deref()
                    .map(|s| !s.is_empty())
                    .unwrap_or(false)
                    || p.https_port.unwrap_or(0) > 0
            })
            .unwrap_or(false);
        if !always_require_tls && !peer_has_tls {
            return None;
        }
        Some(json_resp(
            StatusCode::UPGRADE_REQUIRED,
            serde_json::json!({
                "ok": false,
                "error": "tls_required",
                "httpsPort": self.config.https_port,
            }),
        ))
    }

    fn resolve_destination(
        &self,
        raw_filename: &str,
        raw_rel_path: &str,
        mime: &str,
    ) -> Result<(PathBuf, String, String), &'static str> {
        let drop_dir = self.current_drop_dir();
        let base_label = drop_dir
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| {
                let s = drop_dir.to_string_lossy();
                let trimmed = s.trim_end_matches(['\\', '/']);
                if trimmed.is_empty() {
                    "Vela".to_string()
                } else {
                    trimmed.to_string()
                }
            });

        if !raw_rel_path.is_empty() {
            let clean_rel = sanitize_rel_path(raw_rel_path);
            if clean_rel.is_empty() {
                return Err("invalid_rel_path");
            }
            let parts: Vec<&str> = clean_rel.split('/').collect();
            let leaf = parts.last().copied().unwrap_or("beam-file").to_string();
            let dir_parts = &parts[..parts.len().saturating_sub(1)];
            if !dir_parts.is_empty() {
                let mut target_dir = drop_dir.clone();
                for seg in dir_parts {
                    target_dir.push(seg);
                }
                if !target_dir.starts_with(&drop_dir) {
                    return Err("invalid_rel_path");
                }
                let saved_folder = format!("{}/{}", base_label, dir_parts.join("/"));
                return Ok((target_dir, leaf, saved_folder));
            }
            if (self.should_sort_by_category)() {
                let cat = classify_file_category(&leaf, mime);
                return Ok((drop_dir.join(cat), leaf, format!("{base_label}/{cat}")));
            }
            return Ok((drop_dir, leaf, base_label));
        }

        let safe_name = sanitize_filename(raw_filename);
        if (self.should_sort_by_category)() {
            let cat = classify_file_category(&safe_name, mime);
            return Ok((
                drop_dir.join(cat),
                safe_name,
                format!("{base_label}/{cat}"),
            ));
        }
        Ok((drop_dir, safe_name, base_label))
    }
}

fn get_header(headers: &HeaderMap, name: &str) -> String {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
        .unwrap_or("")
        .to_string()
}

fn get_sender_id(headers: &HeaderMap) -> String {
    let a = get_header(headers, headers::SENDER_ID);
    if !a.is_empty() {
        a
    } else {
        get_header(headers, headers::SENDER_ID_ALT)
    }
}

fn get_auth_token(headers: &HeaderMap) -> String {
    let auth = get_header(headers, "authorization");
    if auth.len() > 7 && auth[..7].eq_ignore_ascii_case("bearer ") {
        let b = auth[7..].trim();
        if !b.is_empty() {
            return b.to_string();
        }
    }
    get_header(headers, headers::TOKEN)
}

fn decode_header_filename(raw: &str) -> String {
    if raw.is_empty() {
        return "beam-file".to_string();
    }
    percent_encoding::percent_decode_str(raw)
        .decode_utf8()
        .map(|s| s.into_owned())
        .unwrap_or_else(|_| raw.to_string())
}

fn clean_remote_ip(addr: SocketAddr) -> String {
    match addr.ip() {
        IpAddr::V4(v4) => v4.to_string(),
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                v4.to_string()
            } else {
                v6.to_string()
            }
        }
    }
}

fn detect_via_from_ip(ip: &str) -> TransferVia {
    if is_tailscale_ip(ip) {
        TransferVia::DirectTailscale
    } else {
        TransferVia::DirectLan
    }
}

fn json_resp(status: StatusCode, val: serde_json::Value) -> Response {
    let mut res = (status, axum::Json(val)).into_response();
    res.headers_mut().insert(
        axum::http::header::CACHE_CONTROL,
        HeaderValue::from_static("no-store"),
    );
    res
}

pub fn build_router(state: Arc<ReceiverShared>) -> Router {
    Router::new()
        .route(paths::HEALTH, get(handle_health))
        .route(paths::WEB_DROP, get(handle_web_drop_page))
        .route(paths::WEB_DROP_AUTH, post(handle_web_drop_auth))
        .route(paths::WEB_DROP_FILES, get(handle_web_drop_files))
        .route(
            &format!("{}/{{id}}", paths::WEB_DROP_DOWNLOAD),
            get(handle_web_drop_download),
        )
        .route(
            paths::WEB_DROP_DOWNLOAD_ALL,
            get(handle_web_drop_download_all),
        )
        .route(paths::WEB_DROP_UPLOAD, post(handle_web_drop_upload))
        .route(paths::WEB_DROP_CLIPBOARD, post(handle_web_drop_clipboard))
        .route(paths::GUEST_REQUEST, post(handle_guest_request))
        .route(paths::AUTH_CERT, get(handle_auth_cert))
        .route(paths::PAIR_REQUEST, post(handle_pair_request))
        .route(paths::PAIR_RESPOND, post(handle_pair_respond))
        .route(paths::PAIR_UNPAIR, post(handle_pair_unpair))
        .route(paths::BATCH_ANNOUNCE, post(handle_batch_announce))
        .route(paths::BATCH_CANCEL, post(handle_batch_cancel))
        .route(paths::PEER_CANCEL, post(handle_batch_cancel))
        .route(paths::PEER_UPLOAD_STATUS, get(handle_upload_status))
        .route(paths::PEER_UPLOAD_CHUNK, post(handle_upload_chunk))
        .route(paths::PEER_UPLOAD, post(handle_peer_upload))
        .route(paths::PEER_CLIPBOARD, post(handle_clipboard))
        .route(paths::CLIPBOARD_SYNC, post(handle_clipboard))
        .route(paths::PEER_CLIPBOARD_IMAGE, post(handle_clipboard_image))
        .route(paths::CLIPBOARD_IMAGE, post(handle_clipboard_image))
        .route(paths::CONTINUITY_INPUT, post(handle_continuity_input))
        .route(
            paths::CONTINUITY_NOTIFICATION,
            post(handle_continuity_notification),
        )
        .route(
            paths::CONTINUITY_CAPTURE_UPLOAD,
            post(handle_continuity_capture_upload),
        )
        .route(paths::CONTINUITY_TAB, post(handle_continuity_tab))
        .route(paths::CONTINUITY_ADB_HINT, post(handle_continuity_adb_hint))
        .route(
            paths::CONTINUITY_WEBCAM_CONTROL,
            post(handle_continuity_webcam_control),
        )
        .route(
            paths::CONTINUITY_REMOTE_START,
            post(handle_continuity_remote_start),
        )
        .route(
            paths::CONTINUITY_REMOTE_STOP,
            post(handle_continuity_remote_stop),
        )
        .route(
            paths::CONTINUITY_REMOTE_STATUS,
            get(handle_continuity_remote_status),
        )
        .route(
            paths::LOCAL_TAB_HANDOFF,
            get(handle_local_tab_handoff_get)
                .post(handle_local_tab_handoff_post)
                .delete(handle_local_tab_handoff_delete)
                .options(handle_local_tab_handoff_options),
        )
        .fallback(|| async {
            json_resp(
                StatusCode::NOT_FOUND,
                serde_json::json!({ "ok": false, "error": "Not found" }),
            )
        })
        .with_state(state)
}

pub async fn start_dual_servers(
    state: Arc<ReceiverShared>,
) -> Result<(u16, u16), String> {
    let http_addr = SocketAddr::from(([0, 0, 0, 0], state.config.http_port));
    let https_addr = SocketAddr::from(([0, 0, 0, 0], state.config.https_port));

    let http_listener = TcpListener::bind(http_addr)
        .await
        .map_err(|e| format!("HTTP bind {http_addr} failed: {e}"))?;
    let https_listener = TcpListener::bind(https_addr)
        .await
        .map_err(|e| format!("HTTPS bind {https_addr} failed: {e}"))?;

    let actual_http = http_listener.local_addr().map(|a| a.port()).unwrap_or(state.config.http_port);
    let actual_https = https_listener.local_addr().map(|a| a.port()).unwrap_or(state.config.https_port);

    let tls_cfg = build_server_tls_config(&state.tls_identity)?;
    let tls_acceptor = TlsAcceptor::from(tls_cfg);
    let router = build_router(state);

    // HTTP server task
    let http_router = router.clone();
    tokio::spawn(async move {
        loop {
            let Ok((stream, peer_addr)) = http_listener.accept().await else {
                continue;
            };
            let _ = stream.set_nodelay(true);
            let app = http_router.clone();
            tokio::spawn(async move {
                let svc = hyper::service::service_fn(move |mut req: hyper::Request<hyper::body::Incoming>| {
                    req.extensions_mut().insert(PeerAddr(peer_addr));
                    req.extensions_mut().insert(IsTls(false));
                    let app = app.clone();
                    async move { app.oneshot(req.map(Body::new)).await }
                });
                let _ = hyper::server::conn::http1::Builder::new()
                    .serve_connection(TokioIo::new(stream), svc)
                    .await;
            });
        }
    });

    // HTTPS server task
    tokio::spawn(async move {
        loop {
            let Ok((stream, peer_addr)) = https_listener.accept().await else {
                continue;
            };
            let _ = stream.set_nodelay(true);
            let acceptor = tls_acceptor.clone();
            let app = router.clone();
            tokio::spawn(async move {
                let Ok(tls_stream) = acceptor.accept(stream).await else {
                    return;
                };
                let svc = hyper::service::service_fn(move |mut req: hyper::Request<hyper::body::Incoming>| {
                    req.extensions_mut().insert(PeerAddr(peer_addr));
                    req.extensions_mut().insert(IsTls(true));
                    let app = app.clone();
                    async move { app.oneshot(req.map(Body::new)).await }
                });
                let _ = hyper::server::conn::http1::Builder::new()
                    .serve_connection(TokioIo::new(tls_stream), svc)
                    .await;
            });
        }
    });

    Ok((actual_http, actual_https))
}

async fn handle_health(State(st): State<Arc<ReceiverShared>>) -> Response {
    let (live_lan, live_ts) = detect_local_ips();
    let lan_ip = if is_genuine_lan_ip(&live_lan) {
        live_lan
    } else if is_genuine_lan_ip(&st.config.lan_ip) {
        st.config.lan_ip.clone()
    } else {
        String::new()
    };
    let tailscale_ip = if is_tailscale_ip(&live_ts) {
        live_ts
    } else if is_tailscale_ip(&st.config.tailscale_ip) {
        st.config.tailscale_ip.clone()
    } else {
        String::new()
    };
    let (guest_active, guest_sec) = (st.get_guest_status)();
    let mut obj = serde_json::json!({
        "ok": true,
        "service": "vela-desktop",
        "deviceId": st.config.device_id,
        "name": st.config.name,
        "lanIp": lan_ip,
        "tailscaleIp": tailscale_ip,
        "httpsPort": st.config.https_port,
        "certFingerprint": st.tls_identity.cert_fingerprint,
        "guestMode": guest_active,
    });
    if guest_active {
        obj["guestExpiresInSec"] = serde_json::json!(guest_sec);
    }
    json_resp(StatusCode::OK, obj)
}

async fn handle_web_drop_page(State(st): State<Arc<ReceiverShared>>) -> Response {
    let html = render_web_drop_html(&st.config.name, st.web_drop.is_active());
    (
        StatusCode::OK,
        [
            (axum::http::header::CONTENT_TYPE, "text/html; charset=utf-8"),
            (axum::http::header::CACHE_CONTROL, "no-store"),
        ],
        html,
    )
        .into_response()
}

#[derive(Deserialize)]
struct WebDropAuthBody {
    pin: Option<String>,
}

async fn handle_web_drop_auth(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    body: axum::body::Bytes,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let Ok(parsed) = serde_json::from_slice::<WebDropAuthBody>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
        );
    };
    let pin = parsed.pin.unwrap_or_default();
    match st.web_drop.verify_pin(&pin, &clean_remote_ip(addr)) {
        Ok(session_token) => json_resp(
            StatusCode::OK,
            serde_json::json!({
                "ok": true,
                "sessionToken": session_token,
                "deviceName": st.config.name,
                "sharedFiles": st.web_drop.list_shared_files(),
            }),
        ),
        Err(PinVerifyError::Inactive) => json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        ),
        Err(PinVerifyError::RateLimited) => json_resp(
            StatusCode::TOO_MANY_REQUESTS,
            serde_json::json!({ "ok": false, "error": "too_many_attempts" }),
        ),
        Err(PinVerifyError::InvalidPin) => json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "invalid_pin" }),
        ),
    }
}

#[derive(Deserialize, Default)]
struct TokenQuery {
    token: Option<String>,
    #[serde(rename = "transferId")]
    transfer_id: Option<String>,
}

fn extract_web_drop_token(headers: &HeaderMap, query: Option<&TokenQuery>) -> String {
    let sess = get_header(headers, headers::DROP_SESSION);
    if !sess.is_empty() {
        return sess;
    }
    let h = get_header(headers, headers::DROP_TOKEN);
    if !h.is_empty() {
        return h;
    }
    query
        .and_then(|q| q.token.as_deref())
        .map(str::trim)
        .unwrap_or("")
        .to_string()
}

async fn handle_web_drop_files(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
    Query(query): Query<TokenQuery>,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let tok = extract_web_drop_token(&headers, Some(&query));
    if !st.web_drop.verify_token(&tok) {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "files": st.web_drop.list_shared_files() }),
    )
}

async fn handle_web_drop_download(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
    Query(query): Query<TokenQuery>,
    AxumPath(raw_id): AxumPath<String>,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let tok = extract_web_drop_token(&headers, Some(&query));
    if !st.web_drop.verify_token(&tok) {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    let file_id = percent_encoding::percent_decode_str(&raw_id)
        .decode_utf8()
        .map(|s| s.trim().to_string())
        .unwrap_or(raw_id);
    let Some(rec) = st.web_drop.get_shared_file(&file_id) else {
        return json_resp(
            StatusCode::NOT_FOUND,
            serde_json::json!({ "ok": false, "error": "File not found" }),
        );
    };
    let Ok(file) = tokio::fs::File::open(&rec.file_path).await else {
        return json_resp(
            StatusCode::NOT_FOUND,
            serde_json::json!({ "ok": false, "error": "File unavailable" }),
        );
    };
    let len = file.metadata().await.map(|m| m.len()).unwrap_or(rec.size_bytes);
    let safe_header_name = rec.name.replace(['"', '\\', '\r', '\n'], "_");
    let encoded_name = percent_encoding::utf8_percent_encode(
        &rec.name,
        percent_encoding::NON_ALPHANUMERIC,
    );
    let disp = format!("attachment; filename=\"{safe_header_name}\"; filename*=UTF-8''{encoded_name}");
    let stream = ReaderStream::new(file);
    let mut resp = Response::new(Body::from_stream(stream));
    *resp.status_mut() = StatusCode::OK;
    if let Ok(v) = HeaderValue::from_str(&rec.mime) {
        resp.headers_mut().insert(axum::http::header::CONTENT_TYPE, v);
    }
    if let Ok(v) = HeaderValue::from_str(&len.to_string()) {
        resp.headers_mut().insert(axum::http::header::CONTENT_LENGTH, v);
    }
    if let Ok(v) = HeaderValue::from_str(&disp) {
        resp.headers_mut()
            .insert(axum::http::header::CONTENT_DISPOSITION, v);
    }
    resp.headers_mut()
        .insert(axum::http::header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    resp
}

async fn handle_web_drop_upload(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let tok = extract_web_drop_token(&headers, None);
    if !st.web_drop.verify_token(&tok) {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    handle_upload_stream(st, addr, headers, body, "web-drop".to_string(), Some("Web Drop".to_string())).await
}

async fn handle_web_drop_download_all(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
    Query(query): Query<TokenQuery>,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let tok = extract_web_drop_token(&headers, Some(&query));
    if !st.web_drop.verify_token(&tok) {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    let files = st.web_drop.list_shared_files_internal();
    if files.is_empty() {
        return json_resp(
            StatusCode::NOT_FOUND,
            serde_json::json!({ "ok": false, "error": "No shared files" }),
        );
    }
    let sources: Vec<ZipSourceFile> = files
        .into_iter()
        .map(|f| ZipSourceFile {
            name: f.name,
            file_path: f.file_path,
        })
        .collect();
    let est_total = estimate_zip_total_bytes(&sources);
    let stream = stream_zip_entries(sources);
    let mut resp = Response::new(Body::from_stream(stream));
    *resp.status_mut() = StatusCode::OK;
    resp.headers_mut().insert(
        axum::http::header::CONTENT_TYPE,
        HeaderValue::from_static("application/zip"),
    );
    resp.headers_mut().insert(
        axum::http::header::CONTENT_DISPOSITION,
        HeaderValue::from_static("attachment; filename=\"vela-drop.zip\""),
    );
    resp.headers_mut().insert(
        axum::http::header::CACHE_CONTROL,
        HeaderValue::from_static("no-store"),
    );
    if let Ok(v) = HeaderValue::from_str(&est_total.to_string()) {
        resp.headers_mut()
            .insert(HeaderName::from_static("x-vela-total-bytes"), v);
    }
    resp
}

#[derive(Debug, Deserialize)]
struct WebDropClipboardBody {
    text: String,
}

async fn handle_web_drop_clipboard(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    Query(query): Query<TokenQuery>,
    body: Body,
) -> Response {
    if !st.web_drop.is_active() {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "web_drop_inactive" }),
        );
    }
    let tok = extract_web_drop_token(&headers, Some(&query));
    if !st.web_drop.verify_token(&tok) {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    let remote_ip = clean_remote_ip(addr);
    if !st.web_drop.check_clipboard_rate_limit(&remote_ip) {
        return json_resp(
            StatusCode::TOO_MANY_REQUESTS,
            serde_json::json!({ "ok": false, "error": "too_many_requests" }),
        );
    }

    const MAX_RAW_BODY: usize = MAX_WEB_DROP_CLIPBOARD_BYTES + 8 * 1024;
    let mut raw = Vec::new();
    let mut stream = body.into_data_stream();
    while let Some(chunk_res) = stream.next().await {
        let Ok(chunk) = chunk_res else {
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": "invalid_body" }),
            );
        };
        if raw.len().saturating_add(chunk.len()) > MAX_RAW_BODY {
            return json_resp(
                StatusCode::PAYLOAD_TOO_LARGE,
                serde_json::json!({ "ok": false, "error": "payload_too_large" }),
            );
        }
        raw.extend_from_slice(&chunk);
    }

    let Ok(parsed) = serde_json::from_slice::<WebDropClipboardBody>(&raw) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "invalid_json" }),
        );
    };
    if parsed.text.len() > MAX_WEB_DROP_CLIPBOARD_BYTES {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "clipboard_too_large" }),
        );
    }
    if parsed.text.trim().is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "empty_text" }),
        );
    }

    let len = parsed.text.len();
    let transfer_id = uuid::Uuid::new_v4().to_string();
    let via = detect_via_from_ip(&remote_ip);
    let _ = st.event_tx.send(ReceiverEvent::WebDropClipboard {
        transfer_id,
        text: parsed.text,
        via,
    });

    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "length": len }),
    )
}

async fn handle_guest_request(
    State(st): State<Arc<ReceiverShared>>,
    body: axum::body::Bytes,
) -> Response {
    let (guest_active, _) = (st.get_guest_status)();
    if !guest_active {
        return json_resp(
            StatusCode::FORBIDDEN,
            serde_json::to_value(GuestRequestResponse {
                ok: false,
                accepted: Some(false),
                guest_token: None,
                https_port: None,
                cert_fingerprint: None,
                error: Some("guest_mode_off".to_string()),
            })
            .unwrap(),
        );
    }

    let Ok(parsed) = serde_json::from_slice::<GuestRequestPayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
        );
    };
    let transfer_id = parsed.transfer_id.trim().to_string();
    let from_device_id = parsed.from_device_id.trim().to_string();
    let from_name: String = if parsed.from_name.trim().is_empty() {
        from_device_id.clone()
    } else {
        parsed.from_name.trim().chars().take(48).collect()
    };
    let file_name: String = parsed.file_name.trim().chars().take(180).collect();
    if transfer_id.is_empty() || from_device_id.is_empty() || file_name.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing guest request fields" }),
        );
    }
    let mime_type = parsed
        .mime_type
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| guess_mime(&file_name).to_string());

    let (tx, rx) = oneshot::channel::<bool>();
    let req = PendingGuestRequest {
        request_id: uuid::Uuid::new_v4().to_string(),
        transfer_id: transfer_id.clone(),
        from_device_id: from_device_id.clone(),
        from_name: from_name.clone(),
        from_platform: parsed.from_platform.unwrap_or_else(|| "device".to_string()),
        file_name,
        file_size: parsed.file_size,
        mime_type,
        created_at: now_ms(),
    };
    let _ = st.event_tx.send(ReceiverEvent::GuestPrompt {
        request: req,
        responder: tx,
    });

    let accepted = tokio::time::timeout(std::time::Duration::from_secs(60), rx)
        .await
        .ok()
        .and_then(Result::ok)
        .unwrap_or(false);

    if !accepted {
        return json_resp(
            StatusCode::OK,
            serde_json::to_value(GuestRequestResponse {
                ok: false,
                accepted: Some(false),
                guest_token: None,
                https_port: None,
                cert_fingerprint: None,
                error: Some("declined".to_string()),
            })
            .unwrap(),
        );
    }

    st.prune_expired_guest_grants();
    let mut tok_bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut tok_bytes);
    let guest_token = hex::encode(tok_bytes);
    st.ephemeral_guest_grants.write().unwrap().insert(
        transfer_id,
        EphemeralGuestGrant {
            token: guest_token.clone(),
            from_device_id,
            from_name,
            expires_at: now_ms() + 5 * 60 * 1000,
        },
    );

    json_resp(
        StatusCode::OK,
        serde_json::to_value(GuestRequestResponse {
            ok: true,
            accepted: Some(true),
            guest_token: Some(guest_token),
            https_port: Some(st.config.https_port),
            cert_fingerprint: Some(st.tls_identity.cert_fingerprint.clone()),
            error: None,
        })
        .unwrap(),
    )
}

async fn handle_auth_cert(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
) -> Response {
    let (ok, _, _) = st.authenticate_peer(&headers, None);
    if !ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    json_resp(
        StatusCode::OK,
        serde_json::to_value(AuthCertResponse {
            ok: true,
            device_id: st.config.device_id.clone(),
            https_port: st.config.https_port,
            cert_fingerprint: st.tls_identity.cert_fingerprint.clone(),
            error: None,
        })
        .unwrap(),
    )
}

async fn handle_pair_request(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    body: axum::body::Bytes,
) -> Response {
    let Ok(mut parsed) = serde_json::from_slice::<PairRequestPayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
        );
    };
    if parsed.request_id.is_empty()
        || parsed.from_id.is_empty()
        || parsed.code.is_empty()
        || parsed.secret.is_empty()
    {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing pairing fields" }),
        );
    }

    let remote_ip = clean_remote_ip(addr);
    let remote_is_ts = is_tailscale_ip(&remote_ip);
    let raw_lan = if !parsed.from_lan_ip.is_empty()
        && parsed.from_lan_ip != "0.0.0.0"
        && !is_tailscale_ip(&parsed.from_lan_ip)
    {
        parsed.from_lan_ip.clone()
    } else if remote_is_ts {
        String::new()
    } else {
        remote_ip.clone()
    };
    let raw_ts = if is_tailscale_ip(&parsed.from_tailscale_ip) {
        parsed.from_tailscale_ip.clone()
    } else if is_tailscale_ip(&parsed.from_lan_ip) {
        parsed.from_lan_ip.clone()
    } else if remote_is_ts {
        remote_ip.clone()
    } else {
        String::new()
    };
    let https_port = parsed
        .https_port
        .filter(|&p| p > 0)
        .or_else(|| parsed.from_https_port.filter(|&p| p > 0));
    let fp = normalize_cert_fingerprint(parsed.cert_fingerprint.as_deref());

    parsed.from_name = if parsed.from_name.is_empty() {
        parsed.from_id.clone()
    } else {
        parsed.from_name.chars().take(48).collect()
    };
    parsed.from_lan_ip = raw_lan;
    parsed.from_tailscale_ip = raw_ts;
    if parsed.from_http_port == 0 {
        parsed.from_http_port = ports::ANDROID;
    }
    parsed.from_https_port = https_port;
    parsed.https_port = https_port;
    parsed.cert_fingerprint = if fp.is_empty() { None } else { Some(fp) };

    let _ = st.event_tx.send(ReceiverEvent::PairRequest {
        payload: parsed,
        remote_ip,
        remote_is_ts,
    });
    json_resp(
        StatusCode::OK,
        serde_json::json!({
            "ok": true,
            "httpsPort": st.config.https_port,
            "certFingerprint": st.tls_identity.cert_fingerprint,
        }),
    )
}

async fn handle_pair_respond(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    body: axum::body::Bytes,
) -> Response {
    let Ok(mut parsed) = serde_json::from_slice::<PairRespondPayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
        );
    };
    if parsed.request_id.is_empty() || parsed.from_id.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing response fields" }),
        );
    }

    let remote_ip = clean_remote_ip(addr);
    let remote_is_ts = is_tailscale_ip(&remote_ip);
    let raw_lan = if !parsed.from_lan_ip.is_empty()
        && parsed.from_lan_ip != "0.0.0.0"
        && !is_tailscale_ip(&parsed.from_lan_ip)
    {
        parsed.from_lan_ip.clone()
    } else if remote_is_ts {
        String::new()
    } else {
        remote_ip.clone()
    };
    let raw_ts = if is_tailscale_ip(&parsed.from_tailscale_ip) {
        parsed.from_tailscale_ip.clone()
    } else if is_tailscale_ip(&parsed.from_lan_ip) {
        parsed.from_lan_ip.clone()
    } else if remote_is_ts {
        remote_ip.clone()
    } else {
        String::new()
    };
    let https_port = parsed
        .https_port
        .filter(|&p| p > 0)
        .or_else(|| parsed.from_https_port.filter(|&p| p > 0));
    let fp = normalize_cert_fingerprint(parsed.cert_fingerprint.as_deref());

    parsed.from_name = if parsed.from_name.is_empty() {
        parsed.from_id.clone()
    } else {
        parsed.from_name.chars().take(48).collect()
    };
    parsed.from_lan_ip = raw_lan;
    parsed.from_tailscale_ip = raw_ts;
    if parsed.from_http_port == 0 {
        parsed.from_http_port = ports::ANDROID;
    }
    parsed.from_https_port = https_port;
    parsed.https_port = https_port;
    parsed.cert_fingerprint = if fp.is_empty() { None } else { Some(fp) };

    let _ = st.event_tx.send(ReceiverEvent::PairRespond {
        payload: parsed,
        remote_ip,
        remote_is_ts,
    });
    json_resp(
        StatusCode::OK,
        serde_json::json!({
            "ok": true,
            "httpsPort": st.config.https_port,
            "certFingerprint": st.tls_identity.cert_fingerprint,
        }),
    )
}

#[derive(Deserialize, Default)]
struct UnpairBody {
    #[serde(rename = "fromId")]
    from_id: Option<String>,
}

async fn handle_pair_unpair(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let parsed: UnpairBody = serde_json::from_slice(&body).unwrap_or_default();
    let (ok, sender_id, _) = st.authenticate_peer(&headers, parsed.from_id.as_deref());
    if !ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Unauthorized" }),
        );
    }
    if !sender_id.is_empty() {
        let _ = st.event_tx.send(ReceiverEvent::PairUnpair(sender_id));
    }
    json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
}

async fn handle_batch_announce(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let Ok(mut parsed) = serde_json::from_slice::<BatchAnnouncePayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
        );
    };
    let (ok, sender_id, _) = st.authenticate_peer(&headers, Some(&parsed.from_id));
    if !ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if parsed.batch_id.trim().is_empty() || parsed.items.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing batch announce fields" }),
        );
    }
    parsed.items.truncate(500);
    for (idx, it) in parsed.items.iter_mut().enumerate() {
        if it.transfer_id.is_empty() {
            it.transfer_id = format!("{}-{}", parsed.batch_id, idx);
        }
        if it.mime.is_empty() {
            it.mime = guess_mime(&it.filename).to_string();
        }
        if let Some(ref rel) = it.rel_path {
            let clean = sanitize_rel_path(rel);
            it.rel_path = if clean.is_empty() { None } else { Some(clean) };
        }
        if let Some(ref th) = it.thumb_base64 {
            if let Some((_, raw_b64)) = th.split_once(";base64,") {
                it.thumb_base64 = Some(raw_b64.to_string());
            }
        }
    }
    parsed.from_id = if sender_id.is_empty() {
        "peer".to_string()
    } else {
        sender_id
    };
    if parsed.total_bytes == 0 {
        parsed.total_bytes = parsed.items.iter().map(|i| i.size_bytes).sum();
    }
    parsed.total_files = parsed.total_files.max(parsed.items.len());
    let batch_id = parsed.batch_id.clone();

    let _ = st.event_tx.send(ReceiverEvent::BatchAnnounce {
        payload: parsed,
        via: detect_via_from_ip(&clean_remote_ip(addr)),
    });
    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "batchId": batch_id }),
    )
}

async fn handle_batch_cancel(
    State(st): State<Arc<ReceiverShared>>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let mut parsed: BatchCancelPayload = if body.is_empty() {
        BatchCancelPayload {
            batch_id: None,
            from_id: String::new(),
            scope: None,
            transfer_id: None,
            reason: None,
        }
    } else {
        match serde_json::from_slice(&body) {
            Ok(p) => p,
            Err(_) => {
                return json_resp(
                    StatusCode::BAD_REQUEST,
                    serde_json::json!({ "ok": false, "error": "Invalid JSON" }),
                );
            }
        }
    };
    let (ok, sender_id, _) = st.authenticate_peer(&headers, Some(&parsed.from_id));
    if !ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    let scope = if parsed.scope.as_deref() == Some("item") {
        "item".to_string()
    } else {
        "all".to_string()
    };
    if let Some(ref tid) = parsed.transfer_id {
        if !tid.is_empty() {
            st.mark_transfer_aborted(tid);
        }
    }
    if scope == "all" {
        if let Some(ref bid) = parsed.batch_id {
            if !bid.is_empty() {
                st.mark_batch_cancelled(bid);
            }
        }
    }
    parsed.from_id = sender_id;
    parsed.scope = Some(scope);
    let bid_out = parsed.batch_id.clone().unwrap_or_default();
    let tid_out = parsed.transfer_id.clone();

    if parsed.batch_id.is_some() || parsed.transfer_id.is_some() {
        let _ = st.event_tx.send(ReceiverEvent::BatchCancel(parsed));
    }
    let mut obj = serde_json::json!({ "ok": true, "batchId": bid_out });
    if let Some(tid) = tid_out {
        obj["transferId"] = serde_json::json!(tid);
    }
    json_resp(StatusCode::OK, obj)
}

async fn handle_upload_status(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    Query(query): Query<TokenQuery>,
) -> Response {
    let transfer_id = query
        .transfer_id
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| get_header(&headers, headers::TRANSFER_ID));

    let (auth_ok, _, peer) = st.authenticate_peer(&headers, None);
    let guest = if !auth_ok {
        st.authenticate_guest_token(&headers, &transfer_id, false)
    } else {
        None
    };
    if !auth_ok && guest.is_none() {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), true) {
        return resp;
    }
    if transfer_id.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing transferId" }),
        );
    }

    if let Some(done) = st.completed_transfers.read().unwrap().get(&transfer_id).cloned() {
        let mut resp = json_resp(
            StatusCode::OK,
            serde_json::to_value(UploadStatusResponse {
                ok: true,
                transfer_id,
                received_bytes: done.total_size,
                total_size: done.total_size,
                completed: true,
                error: None,
            })
            .unwrap(),
        );
        if let Ok(v) = HeaderValue::from_str(&done.total_size.to_string()) {
            resp.headers_mut()
                .insert(HeaderName::from_static(headers::RECEIVED_BYTES), v);
        }
        return resp;
    }

    let received_bytes = fs::metadata(st.part_path(&transfer_id))
        .map(|m| m.len())
        .unwrap_or(0);
    let total_size = st
        .load_partial_meta(&transfer_id)
        .map(|m| m.total_size)
        .unwrap_or(0);
    let mut resp = json_resp(
        StatusCode::OK,
        serde_json::to_value(UploadStatusResponse {
            ok: true,
            transfer_id,
            received_bytes,
            total_size,
            completed: false,
            error: None,
        })
        .unwrap(),
    );
    if let Ok(v) = HeaderValue::from_str(&received_bytes.to_string()) {
        resp.headers_mut()
            .insert(HeaderName::from_static(headers::RECEIVED_BYTES), v);
    }
    resp
}

fn parse_batch_meta(headers: &HeaderMap, fallback_size: u64) -> Option<IncomingUploadBatchMeta> {
    let bid = get_header(headers, headers::BATCH_ID);
    let total: usize = get_header(headers, headers::BATCH_TOTAL).parse().ok()?;
    if bid.is_empty() || total <= 1 {
        return None;
    }
    let index: usize = get_header(headers, headers::BATCH_INDEX)
        .parse()
        .unwrap_or(0);
    let total_bytes: u64 = get_header(headers, headers::BATCH_TOTAL_BYTES)
        .parse()
        .unwrap_or(fallback_size);
    Some(IncomingUploadBatchMeta {
        batch_id: bid,
        index,
        total,
        total_bytes,
    })
}

async fn handle_upload_chunk(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let transfer_id = get_header(&headers, headers::TRANSFER_ID);
    let (auth_ok, auth_sender, peer) = st.authenticate_peer(&headers, None);
    let guest = if !auth_ok {
        st.authenticate_guest_token(&headers, &transfer_id, false)
    } else {
        None
    };
    if !auth_ok && guest.is_none() {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), true) {
        return resp;
    }

    let sender_id = if auth_ok {
        auth_sender
    } else {
        guest.as_ref().unwrap().from_device_id.clone()
    };
    let from_name = guest.as_ref().map(|g| g.from_name.clone());
    let raw_filename = decode_header_filename(&{
        let a = get_header(&headers, headers::FILE_NAME);
        if !a.is_empty() {
            a
        } else {
            get_header(&headers, headers::FILENAME)
        }
    });
    let raw_rel_path = get_header(&headers, headers::REL_PATH);
    let mime = {
        let a = get_header(&headers, headers::MIME_TYPE);
        let b = get_header(&headers, headers::MIME);
        if !a.is_empty() {
            a
        } else if !b.is_empty() {
            b
        } else {
            guess_mime(&raw_filename).to_string()
        }
    };
    let total_size: Option<u64> = get_header(&headers, headers::TOTAL_SIZE).parse().ok();
    let offset: Option<u64> = get_header(&headers, headers::CHUNK_OFFSET).parse().ok();
    let declared_len: Option<u64> = get_header(&headers, headers::CHUNK_LENGTH).parse().ok();
    let expected_sha256 = get_header(&headers, headers::CHUNK_SHA256).to_ascii_lowercase();
    let via = detect_via_from_ip(&clean_remote_ip(addr));

    let (Some(total_size), Some(offset)) = (total_size.filter(|&v| v > 0), offset) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing or invalid chunk headers" }),
        );
    };
    if transfer_id.is_empty() || !is_valid_cert_fingerprint(&expected_sha256) {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing or invalid chunk headers" }),
        );
    }

    let dest = match st.resolve_destination(&raw_filename, &raw_rel_path, &mime) {
        Ok(d) => d,
        Err(e) => {
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": e }),
            );
        }
    };
    let batch = parse_batch_meta(&headers, total_size);

    if st.is_transfer_aborted(&transfer_id)
        || st.is_batch_cancelled(batch.as_ref().map(|b| b.batch_id.as_str()))
    {
        st.cleanup_partial_files(&transfer_id);
        return json_resp(
            StatusCode::CONFLICT,
            serde_json::to_value(UploadChunkResponse {
                ok: false,
                transfer_id,
                received_bytes: 0,
                total_size: None,
                completed: None,
                filename: None,
                saved_path: None,
                saved_folder: None,
                via: None,
                error: Some("Transfer skipped or batch cancelled".to_string()),
            })
            .unwrap(),
        );
    }

    if let Some(done) = st.completed_transfers.read().unwrap().get(&transfer_id).cloned() {
        return json_resp(
            StatusCode::OK,
            serde_json::to_value(UploadChunkResponse {
                ok: true,
                transfer_id,
                received_bytes: done.total_size,
                total_size: Some(done.total_size),
                completed: Some(true),
                filename: Some(done.filename),
                saved_path: Some(done.saved_path),
                saved_folder: Some(done.saved_folder),
                via: Some(done.via),
                error: None,
            })
            .unwrap(),
        );
    }

    {
        let mut locks = st.active_chunk_locks.write().unwrap();
        if !locks.insert(transfer_id.clone()) {
            return json_resp(
                StatusCode::CONFLICT,
                serde_json::to_value(UploadChunkResponse {
                    ok: false,
                    transfer_id,
                    received_bytes: offset,
                    total_size: None,
                    completed: None,
                    filename: None,
                    saved_path: None,
                    saved_folder: None,
                    via: None,
                    error: Some("concurrent_chunk_in_flight".to_string()),
                })
                .unwrap(),
            );
        }
    }

    struct ChunkLockGuard {
        st: Arc<ReceiverShared>,
        tid: String,
    }
    impl Drop for ChunkLockGuard {
        fn drop(&mut self) {
            self.st.active_chunk_locks.write().unwrap().remove(&self.tid);
        }
    }
    let _guard = ChunkLockGuard {
        st: st.clone(),
        tid: transfer_id.clone(),
    };

    let _ = fs::create_dir_all(st.partial_dir());
    let part_path = st.part_path(&transfer_id);
    let current_size = fs::metadata(&part_path).map(|m| m.len()).unwrap_or(0);

    if offset != current_size {
        let mut resp = json_resp(
            StatusCode::CONFLICT,
            serde_json::to_value(UploadChunkResponse {
                ok: false,
                transfer_id,
                received_bytes: current_size,
                total_size: Some(total_size),
                completed: Some(false),
                filename: None,
                saved_path: None,
                saved_folder: None,
                via: None,
                error: Some("offset_mismatch".to_string()),
            })
            .unwrap(),
        );
        if let Ok(v) = HeaderValue::from_str(&current_size.to_string()) {
            resp.headers_mut()
                .insert(HeaderName::from_static(headers::RECEIVED_BYTES), v);
        }
        return resp;
    }

    let kind = if is_image_mime(&mime, &dest.1) {
        TransferKind::Image
    } else {
        TransferKind::File
    };

    let is_first_chunk = st
        .started_chunk_transfers
        .write()
        .unwrap()
        .insert(transfer_id.clone());
    if is_first_chunk {
        st.save_partial_meta(&PartialUploadMeta {
            transfer_id: transfer_id.clone(),
            sender_id: sender_id.clone(),
            from_name: from_name.clone(),
            filename: dest.1.clone(),
            rel_path: if raw_rel_path.is_empty() {
                None
            } else {
                Some(raw_rel_path.clone())
            },
            mime: mime.clone(),
            total_size,
            batch: batch.clone(),
            created_at: now_ms(),
        });
        let _ = st.event_tx.send(ReceiverEvent::UploadStart {
            transfer_id: transfer_id.clone(),
            from_id: sender_id.clone(),
            from_name: from_name.clone(),
            filename: dest.1.clone(),
            mime: mime.clone(),
            kind,
            size_bytes: total_size,
            via,
            batch: batch.clone(),
        });
    }

    let mut file = match tokio::fs::OpenOptions::new()
        .create(true)
        .write(true)
        .open(&part_path)
        .await
    {
        Ok(f) => f,
        Err(e) => {
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "error": format!("Failed to open part file: {e}") }),
            );
        }
    };
    if let Err(e) = file.seek(SeekFrom::Start(offset)).await {
        return json_resp(
            StatusCode::INTERNAL_SERVER_ERROR,
            serde_json::json!({ "ok": false, "error": format!("Seek failed: {e}") }),
        );
    }

    let mut hasher = Sha256::new();
    let mut written: u64 = 0;
    let mut last_emit = now_ms();
    let mut stream = body.into_data_stream();

    while let Some(chunk_res) = match tokio::time::timeout(UPLOAD_STREAM_IDLE_TIMEOUT, stream.next()).await {
        Ok(item) => item,
        Err(_) => {
            let _ = file.set_len(offset).await;
            return json_resp(
                StatusCode::REQUEST_TIMEOUT,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "receivedBytes": offset, "error": "stream_timeout" }),
            );
        }
    } {
        if st.is_transfer_aborted(&transfer_id)
            || st.is_batch_cancelled(batch.as_ref().map(|b| b.batch_id.as_str()))
        {
            drop(file);
            st.cleanup_partial_files(&transfer_id);
            return json_resp(
                StatusCode::CONFLICT,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "receivedBytes": 0, "error": "aborted" }),
            );
        }
        let Ok(bytes) = chunk_res else {
            let _ = file.set_len(offset).await;
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "receivedBytes": offset, "error": "stream_error" }),
            );
        };
        if offset + written + bytes.len() as u64 > total_size {
            let _ = file.set_len(offset).await;
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "receivedBytes": offset, "error": "chunk_exceeds_total" }),
            );
        }
        if file.write_all(&bytes).await.is_err() {
            let _ = file.set_len(offset).await;
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "receivedBytes": offset, "error": "write_failed" }),
            );
        }
        hasher.update(&bytes);
        written += bytes.len() as u64;

        let now = now_ms();
        if now.saturating_sub(last_emit) >= 60 {
            last_emit = now;
            let cur = offset + written;
            let pct = ((cur as f64 / total_size as f64) * 100.0).min(99.0) as u8;
            let _ = st.event_tx.send(ReceiverEvent::UploadProgress {
                transfer_id: transfer_id.clone(),
                received_bytes: cur,
                size_bytes: total_size,
                pct,
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
        }
    }

    let _ = file.flush().await;
    let actual_sha = hex::encode(hasher.finalize());
    let len_mismatch = declared_len.map(|d| d != written).unwrap_or(false);
    if len_mismatch || !safe_compare_str(&actual_sha, &expected_sha256) {
        let _ = file.set_len(offset).await;
        let _ = file.flush().await;
        return json_resp(
            StatusCode::UNPROCESSABLE_ENTITY,
            serde_json::to_value(UploadChunkResponse {
                ok: false,
                transfer_id,
                received_bytes: offset,
                total_size: Some(total_size),
                completed: Some(false),
                filename: None,
                saved_path: None,
                saved_folder: None,
                via: None,
                error: Some("chunk_hash_mismatch".to_string()),
            })
            .unwrap(),
        );
    }
    drop(file);

    let new_size = offset + written;
    if new_size < total_size {
        let pct = ((new_size as f64 / total_size as f64) * 100.0).min(99.0) as u8;
        let _ = st.event_tx.send(ReceiverEvent::UploadProgress {
            transfer_id: transfer_id.clone(),
            received_bytes: new_size,
            size_bytes: total_size,
            pct,
            batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
        });
        return json_resp(
            StatusCode::OK,
            serde_json::to_value(UploadChunkResponse {
                ok: true,
                transfer_id,
                received_bytes: new_size,
                total_size: Some(total_size),
                completed: Some(false),
                filename: None,
                saved_path: None,
                saved_folder: None,
                via: Some(via),
                error: None,
            })
            .unwrap(),
        );
    }

    // Final chunk complete -> atomically promote .part to destination!
    let final_path = ensure_unique_path(&dest.0, &dest.1);
    if fs::rename(&part_path, &final_path).is_err() {
        if let Err(e) = fs::copy(&part_path, &final_path) {
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "error": format!("Finalize failed: {e}") }),
            );
        }
        let _ = fs::remove_file(&part_path);
    }
    let _ = fs::remove_file(st.meta_path(&transfer_id));
    st.partial_meta.write().unwrap().remove(&transfer_id);
    st.started_chunk_transfers
        .write()
        .unwrap()
        .remove(&transfer_id);
    if guest.is_some() {
        st.consume_guest_grant(&transfer_id);
    }

    let final_filename = final_path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(&dest.1)
        .to_string();
    let saved_path_str = final_path.to_string_lossy().into_owned();
    let thumb_base64 = if kind == TransferKind::Image {
        create_thumbnail_base64(&final_path)
    } else {
        None
    };

    st.record_completed(
        transfer_id.clone(),
        CompletedTransferInfo {
            total_size,
            filename: final_filename.clone(),
            saved_path: saved_path_str.clone(),
            saved_folder: dest.2.clone(),
            via,
        },
    );

    let _ = st.event_tx.send(ReceiverEvent::UploadComplete {
        transfer_id: transfer_id.clone(),
        from_id: sender_id,
        from_name,
        filename: final_filename.clone(),
        mime,
        kind,
        size_bytes: total_size,
        saved_path: saved_path_str.clone(),
        saved_folder: dest.2.clone(),
        thumb_base64,
        via,
        batch,
    });

    json_resp(
        StatusCode::OK,
        serde_json::to_value(UploadChunkResponse {
            ok: true,
            transfer_id,
            received_bytes: total_size,
            total_size: Some(total_size),
            completed: Some(true),
            filename: Some(final_filename),
            saved_path: Some(saved_path_str),
            saved_folder: Some(dest.2),
            via: Some(via),
            error: None,
        })
        .unwrap(),
    )
}

async fn handle_peer_upload(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let transfer_id = get_header(&headers, headers::TRANSFER_ID);
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if auth_ok {
        if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
            return resp;
        }
        return handle_upload_stream(st, addr, headers, body, sender_id, None).await;
    }

    if let Some(grant) = st.authenticate_guest_token(&headers, &transfer_id, is_tls) {
        if !is_tls {
            return json_resp(
                StatusCode::UPGRADE_REQUIRED,
                serde_json::json!({
                    "ok": false,
                    "error": "tls_required",
                    "httpsPort": st.config.https_port,
                }),
            );
        }
        return handle_upload_stream(
            st,
            addr,
            headers,
            body,
            grant.from_device_id,
            Some(grant.from_name),
        )
        .await;
    }

    json_resp(
        StatusCode::UNAUTHORIZED,
        serde_json::json!({ "ok": false, "error": "Device not paired" }),
    )
}

async fn handle_upload_stream(
    st: Arc<ReceiverShared>,
    addr: SocketAddr,
    headers: HeaderMap,
    body: Body,
    sender_id: String,
    from_name: Option<String>,
) -> Response {
    let transfer_id = {
        let h = get_header(&headers, headers::TRANSFER_ID);
        if h.is_empty() {
            uuid::Uuid::new_v4().to_string()
        } else {
            h
        }
    };
    let raw_filename = decode_header_filename(&{
        let a = get_header(&headers, headers::FILE_NAME);
        if !a.is_empty() {
            a
        } else {
            get_header(&headers, headers::FILENAME)
        }
    });
    let raw_rel_path = get_header(&headers, headers::REL_PATH);
    let mime = {
        let a = get_header(&headers, headers::MIME_TYPE);
        let b = get_header(&headers, headers::MIME);
        if !a.is_empty() {
            a
        } else if !b.is_empty() {
            b
        } else {
            guess_mime(&raw_filename).to_string()
        }
    };
    let declared_size: u64 = get_header(&headers, "content-length")
        .parse()
        .or_else(|_| get_header(&headers, headers::TOTAL_SIZE).parse())
        .unwrap_or(0);
    let batch = parse_batch_meta(&headers, declared_size);
    let via = detect_via_from_ip(&clean_remote_ip(addr));

    let (target_dir, leaf_name, saved_folder) =
        match st.resolve_destination(&raw_filename, &raw_rel_path, &mime) {
            Ok(d) => d,
            Err(e) => {
                return json_resp(
                    StatusCode::BAD_REQUEST,
                    serde_json::json!({ "ok": false, "error": e }),
                );
            }
        };

    if st.is_transfer_aborted(&transfer_id)
        || st.is_batch_cancelled(batch.as_ref().map(|b| b.batch_id.as_str()))
    {
        return json_resp(
            StatusCode::CONFLICT,
            serde_json::json!({ "ok": false, "transferId": transfer_id, "error": "aborted" }),
        );
    }

    let kind = if is_image_mime(&mime, &leaf_name) {
        TransferKind::Image
    } else {
        TransferKind::File
    };
    let final_path = ensure_unique_path(&target_dir, &leaf_name);
    let final_filename = final_path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(&leaf_name)
        .to_string();

    let _ = st.event_tx.send(ReceiverEvent::UploadStart {
        transfer_id: transfer_id.clone(),
        from_id: sender_id.clone(),
        from_name: from_name.clone(),
        filename: final_filename.clone(),
        mime: mime.clone(),
        kind,
        size_bytes: declared_size,
        via,
        batch: batch.clone(),
    });

    let mut file = match tokio::fs::File::create(&final_path).await {
        Ok(f) => f,
        Err(e) => {
            let _ = st.event_tx.send(ReceiverEvent::UploadError {
                transfer_id: transfer_id.clone(),
                error: format!("Create file failed: {e}"),
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "error": format!("Create file failed: {e}") }),
            );
        }
    };

    let mut received: u64 = 0;
    let mut last_emit = now_ms();
    let mut stream = body.into_data_stream();

    while let Some(chunk_res) = match tokio::time::timeout(UPLOAD_STREAM_IDLE_TIMEOUT, stream.next()).await {
        Ok(item) => item,
        Err(_) => {
            drop(file);
            let _ = fs::remove_file(&final_path);
            let _ = st.event_tx.send(ReceiverEvent::UploadError {
                transfer_id: transfer_id.clone(),
                error: "Upload timed out".to_string(),
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
            return json_resp(
                StatusCode::REQUEST_TIMEOUT,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "error": "Upload timed out" }),
            );
        }
    } {
        if st.is_transfer_aborted(&transfer_id)
            || st.is_batch_cancelled(batch.as_ref().map(|b| b.batch_id.as_str()))
        {
            drop(file);
            let _ = fs::remove_file(&final_path);
            return json_resp(
                StatusCode::CONFLICT,
                serde_json::json!({ "ok": false, "transferId": transfer_id, "error": "aborted" }),
            );
        }
        let Ok(bytes) = chunk_res else {
            drop(file);
            let _ = fs::remove_file(&final_path);
            let _ = st.event_tx.send(ReceiverEvent::UploadError {
                transfer_id: transfer_id.clone(),
                error: "Upload stream interrupted".to_string(),
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": "Stream interrupted" }),
            );
        };
        if let Err(e) = file.write_all(&bytes).await {
            drop(file);
            let _ = fs::remove_file(&final_path);
            let _ = st.event_tx.send(ReceiverEvent::UploadError {
                transfer_id: transfer_id.clone(),
                error: format!("Disk write error: {e}"),
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "error": format!("Disk write error: {e}") }),
            );
        }
        received += bytes.len() as u64;
        let now = now_ms();
        if now.saturating_sub(last_emit) >= 60 {
            last_emit = now;
            let pct = if declared_size > 0 {
                ((received as f64 / declared_size as f64) * 100.0).min(99.0) as u8
            } else {
                50
            };
            let _ = st.event_tx.send(ReceiverEvent::UploadProgress {
                transfer_id: transfer_id.clone(),
                received_bytes: received,
                size_bytes: declared_size.max(received),
                pct,
                batch_id: batch.as_ref().map(|b| b.batch_id.clone()),
            });
        }
    }

    let _ = file.flush().await;
    drop(file);

    let final_size = declared_size.max(received);
    let saved_path_str = final_path.to_string_lossy().into_owned();
    let thumb_base64 = if kind == TransferKind::Image {
        create_thumbnail_base64(&final_path)
    } else {
        None
    };

    let _ = st.event_tx.send(ReceiverEvent::UploadComplete {
        transfer_id: transfer_id.clone(),
        from_id: sender_id,
        from_name,
        filename: final_filename.clone(),
        mime,
        kind,
        size_bytes: final_size,
        saved_path: saved_path_str.clone(),
        saved_folder: saved_folder.clone(),
        thumb_base64,
        via,
        batch,
    });

    json_resp(
        StatusCode::OK,
        serde_json::to_value(UploadResponse {
            ok: true,
            transfer_id,
            filename: final_filename,
            saved_path: saved_path_str,
            saved_folder: Some(saved_folder),
            auto_opened: Some(false),
            size_bytes: final_size,
            via,
            error: None,
        })
        .unwrap(),
    )
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PartialClipboardBody {
    transfer_id: Option<String>,
    from_id: Option<String>,
    from_name: Option<String>,
    text: Option<String>,
    passive: Option<bool>,
    hash: Option<String>,
}

async fn handle_clipboard(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    if body.len() > 1024 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Clipboard payload exceeds 1 MB" }),
        );
    }
    let via = detect_via_from_ip(&clean_remote_ip(addr));
    let ct = get_header(&headers, "content-type").to_ascii_lowercase();
    let is_json = ct.contains("application/json");
    let raw = String::from_utf8_lossy(&body).into_owned();

    let mut transfer_id = uuid::Uuid::new_v4().to_string();
    let mut body_from_id = String::new();
    let mut from_name = "Peer".to_string();
    let mut text = if is_json { String::new() } else { raw.clone() };
    let mut passive = false;
    let mut hash: Option<String> = None;

    if let Ok(parsed) = serde_json::from_str::<PartialClipboardBody>(&raw) {
        if let Some(tid) = parsed.transfer_id.filter(|s| !s.is_empty()) {
            transfer_id = tid;
        }
        if let Some(fid) = parsed.from_id {
            body_from_id = fid;
        }
        if let Some(fnm) = parsed.from_name.filter(|s| !s.is_empty()) {
            from_name = fnm;
        }
        if let Some(p) = parsed.passive {
            passive = p;
        }
        hash = parsed.hash;
        text = parsed.text.unwrap_or_default();
    }

    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, Some(&body_from_id));
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "transferId": transfer_id, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if text.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::to_value(PeerClipboardResponse {
                ok: false,
                transfer_id,
                error: Some("Empty clipboard payload".to_string()),
            })
            .unwrap(),
        );
    }

    let _ = st.event_tx.send(ReceiverEvent::Clipboard {
        transfer_id: transfer_id.clone(),
        from_id: if sender_id.is_empty() {
            "peer".to_string()
        } else {
            sender_id
        },
        from_name,
        text,
        passive,
        hash,
        via,
    });

    json_resp(
        StatusCode::OK,
        serde_json::to_value(PeerClipboardResponse {
            ok: true,
            transfer_id,
            error: None,
        })
        .unwrap(),
    )
}

async fn handle_clipboard_image(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let via = detect_via_from_ip(&clean_remote_ip(addr));
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.len() > MAX_CLIPBOARD_IMAGE_BYTES {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Clipboard image exceeds 12 MB limit" }),
        );
    }
    if body.is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Empty image payload" }),
        );
    }
    let mime = {
        let a = get_header(&headers, headers::MIME_TYPE);
        let b = get_header(&headers, headers::MIME);
        let c = get_header(&headers, "content-type")
            .split(';')
            .next()
            .unwrap_or("")
            .trim()
            .to_string();
        if !a.is_empty() {
            a
        } else if !b.is_empty() {
            b
        } else if !c.is_empty() {
            c
        } else {
            "image/png".to_string()
        }
    };
    let transfer_id = {
        let h = get_header(&headers, headers::TRANSFER_ID);
        if h.is_empty() {
            uuid::Uuid::new_v4().to_string()
        } else {
            h
        }
    };
    let computed_hash = sha256_hex(&body);
    let header_hash = get_header(&headers, headers::CLIP_HASH).to_ascii_lowercase();
    let hash = if is_valid_cert_fingerprint(&header_hash) {
        header_hash
    } else {
        computed_hash.clone()
    };

    let _ = st.event_tx.send(ReceiverEvent::ClipboardImage {
        transfer_id,
        from_id: if sender_id.is_empty() {
            "peer".to_string()
        } else {
            sender_id
        },
        mime,
        hash: hash.clone(),
        computed_hash,
        bytes: body.to_vec(),
        via,
    });

    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "hash": hash }),
    )
}

async fn handle_continuity_input(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    if body.len() > 16 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Input payload exceeds 16 KB" }),
        );
    }
    let (auth_ok, _sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    let payload: crate::continuity::ContinuityInputPayload = match serde_json::from_slice(&body) {
        Ok(p) => p,
        Err(_) => {
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": "Invalid input payload" }),
            );
        }
    };
    let events = match payload.into_sanitized_events() {
        Ok(evs) => evs,
        Err(msg) => {
            return json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": msg }),
            );
        }
    };
    let count = events.len();
    let _ = tokio::task::spawn_blocking(move || {
        crate::win32_native::inject_continuity_input(&events);
    })
    .await;

    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "applied": count }),
    )
}

async fn handle_continuity_notification(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    if body.len() > 16 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Notification payload exceeds 16 KB" }),
        );
    }
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    let payload: crate::continuity::MirroredNotificationPayload =
        match serde_json::from_slice(&body) {
            Ok(p) => p,
            Err(_) => {
                return json_resp(
                    StatusCode::BAD_REQUEST,
                    serde_json::json!({ "ok": false, "error": "Invalid notification payload" }),
                );
            }
        };
    if payload.key.trim().is_empty() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Missing notification key" }),
        );
    }
    let from_id = if sender_id.is_empty() {
        peer.as_ref()
            .map(|p| p.device_id.clone())
            .unwrap_or_else(|| "peer".to_string())
    } else {
        sender_id
    };
    let from_name = peer
        .as_ref()
        .map(|p| p.name.clone())
        .unwrap_or_else(|| "Phone".to_string());

    let _ = st.event_tx.send(ReceiverEvent::MirroredNotification {
        from_id,
        from_name,
        payload,
    });

    json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
}

async fn handle_continuity_capture_upload(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let via = detect_via_from_ip(&clean_remote_ip(addr));
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.is_empty() || body.len() > crate::continuity::MAX_CAPTURE_UPLOAD_BYTES {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Invalid capture image size" }),
        );
    }
    let mode_raw = get_header(&headers, headers::CAPTURE_MODE);
    let mode = crate::continuity::sanitize_capture_mode(&mode_raw).unwrap_or("photo");
    let raw_mime = get_header(&headers, headers::MIME);
    let content_type = get_header(&headers, "content-type");
    let mime = if is_image_mime(&raw_mime, "") {
        raw_mime
    } else if is_image_mime(&content_type, "") {
        content_type
            .split(';')
            .next()
            .unwrap_or("image/jpeg")
            .trim()
            .to_string()
    } else if mode == "sketch" {
        "image/png".to_string()
    } else {
        "image/jpeg".to_string()
    };
    let ext = if mime.contains("png") {
        "png"
    } else if mime.contains("webp") {
        "webp"
    } else {
        "jpg"
    };
    let raw_name = get_header(&headers, headers::FILENAME);
    let default_prefix = match mode {
        "document" => "Vela-Scan",
        "sketch" => "Vela-Sketch",
        _ => "Vela-Photo",
    };
    let filename = if !raw_name.is_empty() {
        let safe = sanitize_filename(&raw_name);
        if safe.is_empty() {
            format!("{default_prefix}-{}.{ext}", now_ms())
        } else {
            safe
        }
    } else {
        format!("{default_prefix}-{}.{ext}", now_ms())
    };
    let transfer_id = {
        let h = get_header(&headers, headers::CAPTURE_REQUEST_ID);
        if h.is_empty() {
            uuid::Uuid::new_v4().to_string()
        } else {
            h
        }
    };
    let from_id = if sender_id.is_empty() {
        peer.as_ref()
            .map(|p| p.device_id.clone())
            .unwrap_or_else(|| "peer".to_string())
    } else {
        sender_id
    };
    let from_name = peer
        .as_ref()
        .map(|p| p.name.clone())
        .unwrap_or_else(|| "Phone".to_string());

    let drop_root = st.current_drop_dir();
    let sort_cat = (st.should_sort_by_category)();
    let (target_dir, saved_folder) = if sort_cat {
        let cat = classify_file_category(&filename, &mime);
        (drop_root.join(cat), cat.to_string())
    } else {
        (drop_root.clone(), String::new())
    };
    let _ = fs::create_dir_all(&target_dir);
    let dest = ensure_unique_path(&target_dir, &filename);
    let bytes_vec = body.to_vec();
    if let Err(err) = tokio::fs::write(&dest, &bytes_vec).await {
        return json_resp(
            StatusCode::INTERNAL_SERVER_ERROR,
            serde_json::json!({ "ok": false, "error": format!("Failed to save capture: {err}") }),
        );
    }
    let saved_path = dest.to_string_lossy().into_owned();
    let final_filename = dest
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or(filename);
    let thumb_base64 = create_thumbnail_base64(&dest);
    let size_bytes = bytes_vec.len() as u64;

    let _ = st.event_tx.send(ReceiverEvent::ContinuityCaptureUpload {
        transfer_id: transfer_id.clone(),
        from_id,
        from_name,
        mode: mode.to_string(),
        filename: final_filename,
        mime,
        size_bytes,
        saved_path: saved_path.clone(),
        saved_folder,
        thumb_base64,
        clipboard_bytes: bytes_vec,
        via,
    });

    json_resp(
        StatusCode::OK,
        serde_json::json!({
            "ok": true,
            "transferId": transfer_id,
            "savedPath": saved_path,
        }),
    )
}

fn attach_extension_cors(headers: &HeaderMap, mut resp: Response) -> Response {
    let origin = get_header(headers, "origin");
    if crate::tab_handoff::is_allowed_extension_origin(&origin) {
        if let Ok(val) = HeaderValue::from_str(&origin) {
            resp.headers_mut()
                .insert(HeaderName::from_static("access-control-allow-origin"), val);
            resp.headers_mut().insert(
                HeaderName::from_static("access-control-allow-methods"),
                HeaderValue::from_static("GET, POST, DELETE, OPTIONS"),
            );
            resp.headers_mut().insert(
                HeaderName::from_static("access-control-allow-headers"),
                HeaderValue::from_static("Content-Type, X-Vela-Ext-Token, Authorization"),
            );
            resp.headers_mut().insert(
                HeaderName::from_static("vary"),
                HeaderValue::from_static("Origin"),
            );
        }
    }
    resp
}

fn extract_ext_token(headers: &HeaderMap) -> String {
    let direct = get_header(headers, headers::EXT_TOKEN);
    if !direct.is_empty() {
        return direct;
    }
    let auth = get_header(headers, "authorization");
    if let Some(rest) = auth.strip_prefix("Bearer ").or_else(|| auth.strip_prefix("bearer ")) {
        return rest.trim().to_string();
    }
    String::new()
}

fn verify_local_tab_request(
    st: &ReceiverShared,
    addr: SocketAddr,
    headers: &HeaderMap,
) -> Result<(), Response> {
    if !addr.ip().is_loopback() {
        return Err(attach_extension_cors(
            headers,
            json_resp(
                StatusCode::FORBIDDEN,
                serde_json::json!({ "ok": false, "error": "Loopback access only" }),
            ),
        ));
    }
    let origin = get_header(headers, "origin");
    if !origin.is_empty() && !crate::tab_handoff::is_allowed_extension_origin(&origin) {
        return Err(json_resp(
            StatusCode::FORBIDDEN,
            serde_json::json!({ "ok": false, "error": "Origin not allowed" }),
        ));
    }
    let token = extract_ext_token(headers);
    if !st.tab_handoff.verify_token(&token) {
        return Err(attach_extension_cors(
            headers,
            json_resp(
                StatusCode::UNAUTHORIZED,
                serde_json::json!({ "ok": false, "error": "Invalid extension token" }),
            ),
        ));
    }
    Ok(())
}

async fn handle_local_tab_handoff_options(
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
) -> Response {
    if !addr.ip().is_loopback() {
        return StatusCode::FORBIDDEN.into_response();
    }
    let origin = get_header(&headers, "origin");
    if !origin.is_empty() && !crate::tab_handoff::is_allowed_extension_origin(&origin) {
        return StatusCode::FORBIDDEN.into_response();
    }
    attach_extension_cors(&headers, StatusCode::NO_CONTENT.into_response())
}

async fn handle_local_tab_handoff_get(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = verify_local_tab_request(&st, addr, &headers) {
        return resp;
    }
    let enabled = st.tab_handoff.is_enabled();
    let local_tab = st.tab_handoff.active_local_tab();
    let remote_tab = st.tab_handoff.active_remote_tab();
    attach_extension_cors(
        &headers,
        json_resp(
            StatusCode::OK,
            serde_json::json!({
                "ok": true,
                "enabled": enabled,
                "deviceName": st.config.name,
                "localTab": local_tab,
                "remoteTab": remote_tab,
            }),
        ),
    )
}

async fn handle_local_tab_handoff_post(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    if let Err(resp) = verify_local_tab_request(&st, addr, &headers) {
        return resp;
    }
    if body.len() > 16 * 1024 {
        return attach_extension_cors(
            &headers,
            json_resp(
                StatusCode::PAYLOAD_TOO_LARGE,
                serde_json::json!({ "ok": false, "error": "Payload too large" }),
            ),
        );
    }
    let Ok(payload) = serde_json::from_slice::<crate::tab_handoff::TabHandoffPayload>(&body) else {
        return attach_extension_cors(
            &headers,
            json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": "Invalid tab handoff payload" }),
            ),
        );
    };
    match st
        .tab_handoff
        .update_local_tab(&st.config.device_id, &st.config.name, payload)
    {
        Ok((record, should_forward)) => {
            let _ = st.event_tx.send(ReceiverEvent::LocalTabHandoff {
                record: record.clone(),
                should_forward,
            });
            attach_extension_cors(
                &headers,
                json_resp(
                    StatusCode::OK,
                    serde_json::json!({
                        "ok": true,
                        "localTab": record,
                        "remoteTab": st.tab_handoff.active_remote_tab(),
                    }),
                ),
            )
        }
        Err(msg) => attach_extension_cors(
            &headers,
            json_resp(
                StatusCode::BAD_REQUEST,
                serde_json::json!({ "ok": false, "error": msg }),
            ),
        ),
    }
}

async fn handle_local_tab_handoff_delete(
    State(st): State<Arc<ReceiverShared>>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = verify_local_tab_request(&st, addr, &headers) {
        return resp;
    }
    let clear_payload = crate::tab_handoff::TabHandoffPayload {
        url: String::new(),
        title: String::new(),
        browser: String::new(),
        timestamp: now_ms(),
        cleared: true,
    };
    if let Ok((_, should_forward)) =
        st.tab_handoff
            .update_local_tab(&st.config.device_id, &st.config.name, clear_payload)
    {
        let _ = st.event_tx.send(ReceiverEvent::LocalTabHandoff {
            record: None,
            should_forward,
        });
    }
    attach_extension_cors(&headers, json_resp(StatusCode::OK, serde_json::json!({ "ok": true })))
}

async fn handle_continuity_tab(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.len() > 16 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Tab payload too large" }),
        );
    }
    let Ok(payload) = serde_json::from_slice::<crate::tab_handoff::TabHandoffPayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid tab handoff payload" }),
        );
    };
    let from_id = if sender_id.is_empty() {
        peer.as_ref()
            .map(|p| p.device_id.clone())
            .unwrap_or_else(|| "peer".to_string())
    } else {
        sender_id
    };
    let from_name = peer
        .as_ref()
        .map(|p| p.name.clone())
        .unwrap_or_else(|| "Device".to_string());
    if !payload.cleared && crate::tab_handoff::sanitize_tab_url(&payload.url).is_none() {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Only http:// and https:// URLs are supported" }),
        );
    }
    let _ = st.event_tx.send(ReceiverEvent::RemoteTabHandoff {
        from_id,
        from_name,
        payload,
    });
    json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
}

async fn handle_continuity_adb_hint(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.len() > 4 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Payload too large" }),
        );
    }
    let mut payload = serde_json::from_slice::<crate::wireless_adb::WirelessAdbHintPayload>(&body)
        .unwrap_or(crate::wireless_adb::WirelessAdbHintPayload {
            ip: String::new(),
            port: 0,
            from_id: String::new(),
            service_kind: String::new(),
            instance_name: String::new(),
        });
    if payload.ip.trim().is_empty() {
        payload.ip = clean_remote_ip(addr);
    }
    if payload.from_id.trim().is_empty() {
        payload.from_id = if sender_id.is_empty() {
            peer.as_ref()
                .map(|p| p.device_id.clone())
                .unwrap_or_else(|| "peer".to_string())
        } else {
            sender_id
        };
    }
    let _ = st
        .event_tx
        .send(ReceiverEvent::WirelessAdbHint { payload });
    json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
}

async fn handle_continuity_webcam_control(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.len() > 8 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Payload too large" }),
        );
    }
    let Ok(payload) = serde_json::from_slice::<crate::webcam::WebcamControlPayload>(&body) else {
        return json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Invalid webcam control payload" }),
        );
    };
    let from_id = if sender_id.is_empty() {
        peer.as_ref()
            .map(|p| p.device_id.clone())
            .unwrap_or_else(|| "peer".to_string())
    } else {
        sender_id
    };
    let from_name = peer
        .as_ref()
        .map(|p| p.name.clone())
        .unwrap_or_else(|| "Phone".to_string());

    let tx = st.event_tx.clone();
    let on_update: Arc<dyn Fn(crate::webcam::WebcamSnapshot) + Send + Sync> =
        Arc::new(move |snapshot| {
            let _ = tx.send(ReceiverEvent::WebcamUpdated { snapshot });
        });

    match payload.action.trim().to_ascii_lowercase().as_str() {
        "start" => {
            let tls_cfg = match build_server_tls_config(&st.tls_identity) {
                Ok(c) => c,
                Err(e) => {
                    return json_resp(
                        StatusCode::INTERNAL_SERVER_ERROR,
                        serde_json::json!({ "ok": false, "error": e }),
                    );
                }
            };
            match st
                .webcam
                .start_session(
                    tls_cfg,
                    from_id,
                    from_name,
                    payload.width.unwrap_or(crate::webcam::DEFAULT_WEBCAM_WIDTH),
                    payload.height.unwrap_or(crate::webcam::DEFAULT_WEBCAM_HEIGHT),
                    payload.fps.unwrap_or(crate::webcam::DEFAULT_WEBCAM_FPS),
                    payload.facing.unwrap_or_else(|| "back".to_string()),
                    on_update,
                )
                .await
            {
                Ok(info) => json_resp(
                    StatusCode::OK,
                    serde_json::json!({
                        "ok": true,
                        "sessionId": info.session_id,
                        "streamPort": info.stream_port,
                        "sessionToken": info.session_token,
                        "width": info.width,
                        "height": info.height,
                        "fps": info.fps,
                        "bitrateKbps": info.bitrate_kbps,
                        "facing": info.facing,
                    }),
                ),
                Err(err) => json_resp(
                    StatusCode::CONFLICT,
                    serde_json::json!({ "ok": false, "error": err }),
                ),
            }
        }
        "stop" => {
            let snap = st.webcam.stop_session(None);
            let _ = st.event_tx.send(ReceiverEvent::WebcamUpdated { snapshot: snap });
            json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
        }
        "status" => {
            let snap = st.webcam.update_status_from_peer(&payload);
            let _ = st.event_tx.send(ReceiverEvent::WebcamUpdated { snapshot: snap });
            json_resp(StatusCode::OK, serde_json::json!({ "ok": true }))
        }
        _ => json_resp(
            StatusCode::BAD_REQUEST,
            serde_json::json!({ "ok": false, "error": "Unsupported webcam action" }),
        ),
    }
}

async fn handle_continuity_remote_start(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    Extension(PeerAddr(addr)): Extension<PeerAddr>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let (auth_ok, sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    if body.len() > 8 * 1024 {
        return json_resp(
            StatusCode::PAYLOAD_TOO_LARGE,
            serde_json::json!({ "ok": false, "error": "Payload too large" }),
        );
    }
    let req: crate::remote_desktop::RemoteDesktopStartRequest = if body.is_empty() {
        Default::default()
    } else {
        match serde_json::from_slice(&body) {
            Ok(p) => p,
            Err(_) => {
                return json_resp(
                    StatusCode::BAD_REQUEST,
                    serde_json::json!({ "ok": false, "error": "Invalid remote desktop start payload" }),
                );
            }
        }
    };

    let from_id = if sender_id.is_empty() {
        peer.as_ref()
            .map(|p| p.device_id.clone())
            .unwrap_or_else(|| "peer".to_string())
    } else {
        sender_id
    };
    let from_name = peer
        .as_ref()
        .map(|p| p.name.clone())
        .unwrap_or_else(|| "Phone".to_string());

    let peer_ip = addr.ip().to_string();
    let route = if is_tailscale_ip(&peer_ip) {
        "tailscale".to_string()
    } else {
        "lan".to_string()
    };

    let tls_cfg = match build_server_tls_config(&st.tls_identity) {
        Ok(c) => c,
        Err(e) => {
            return json_resp(
                StatusCode::INTERNAL_SERVER_ERROR,
                serde_json::json!({ "ok": false, "error": e }),
            );
        }
    };

    let tx = st.event_tx.clone();
    let on_update: Arc<dyn Fn(crate::remote_desktop::RemoteDesktopSnapshot) + Send + Sync> =
        Arc::new(move |snapshot| {
            let _ = tx.send(ReceiverEvent::RemoteDesktopUpdated { snapshot });
        });

    match st
        .remote_desktop
        .start_session(tls_cfg, from_id, from_name, route, req, on_update)
        .await
    {
        Ok(info) => json_resp(
            StatusCode::OK,
            serde_json::json!({
                "ok": true,
                "sessionId": info.session_id,
                "streamPort": info.stream_port,
                "sessionToken": info.session_token,
                "route": info.route,
                "quality": info.quality,
                "monitorIndex": info.monitor_index,
                "monitors": info.monitors,
                "width": info.width,
                "height": info.height,
                "fps": info.fps,
                "bitrateKbps": info.bitrate_kbps,
            }),
        ),
        Err(err) => json_resp(
            StatusCode::CONFLICT,
            serde_json::json!({ "ok": false, "error": err }),
        ),
    }
}

async fn handle_continuity_remote_stop(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> Response {
    let (auth_ok, _sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    let req: crate::remote_desktop::RemoteDesktopStopRequest = if body.is_empty() {
        Default::default()
    } else {
        serde_json::from_slice(&body).unwrap_or_default()
    };
    let snap = st
        .remote_desktop
        .stop_session(req.session_id.as_deref(), None);
    let _ = st
        .event_tx
        .send(ReceiverEvent::RemoteDesktopUpdated { snapshot: snap.clone() });
    json_resp(
        StatusCode::OK,
        serde_json::json!({ "ok": true, "status": snap }),
    )
}

async fn handle_continuity_remote_status(
    State(st): State<Arc<ReceiverShared>>,
    Extension(IsTls(is_tls)): Extension<IsTls>,
    headers: HeaderMap,
) -> Response {
    let (auth_ok, _sender_id, peer) = st.authenticate_peer(&headers, None);
    if !auth_ok {
        return json_resp(
            StatusCode::UNAUTHORIZED,
            serde_json::json!({ "ok": false, "error": "Device not paired" }),
        );
    }
    if let Some(resp) = st.tls_required_response(is_tls, peer.as_ref(), false) {
        return resp;
    }
    let snap = st.remote_desktop.snapshot();
    let monitors = crate::remote_desktop::list_monitors();
    json_resp(
        StatusCode::OK,
        serde_json::json!({
            "ok": true,
            "status": snap,
            "monitors": monitors,
        }),
    )
}
