use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use notify_rust::Notification;
use sha2::{Digest, Sha256};
use tokio::sync::{mpsc, oneshot, watch, RwLock};

use crate::config::{
    apply_autostart, detect_local_ips, is_genuine_lan_ip, is_tailscale_ip, load_config,
    load_paired_devices, save_paired_devices, save_stored_config, AppConfig,
};
use crate::protocol::{
    BatchAnnouncePayload, BatchCancelPayload, DeviceKind, DeviceRecord, DiscoveryBeacon,
    HealthResponse, PairDirection, PairRequestPayload, PairRespondPayload, PairedDeviceRecord,
    PeerRoute, PendingGuestRequest, PendingPairRequest, TransferKind, TransferVia,
};
use crate::sender;

pub const GUEST_MODE_DURATION_MS: u64 = 10 * 60 * 1000;

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[derive(Debug, Clone)]
pub struct EnrichedDevice {
    pub record: DeviceRecord,
    pub route: PeerRoute,
}

#[derive(Debug, Clone)]
pub struct ActiveTransferView {
    pub transfer_key: String,
    pub direction: &'static str,
    pub peer_name: String,
    pub filename: String,
    pub pct: u8,
    pub total_bytes: u64,
    pub batch_index: Option<usize>,
    pub batch_total: Option<usize>,
    pub is_image: bool,
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct HistoryItem {
    pub id: String,
    pub direction: &'static str,
    pub peer_name: String,
    pub kind: TransferKind,
    pub filename: String,
    pub size_bytes: u64,
    pub via: TransferVia,
    pub saved_path: Option<String>,
    pub text_preview: Option<String>,
    pub ok: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone)]
pub struct HealthInfo {
    pub device_id: String,
    pub name: String,
    pub lan_ip: String,
    pub tailscale_ip: String,
    pub http_port: u16,
    pub accent_color: String,
}

#[derive(Debug, Clone)]
pub struct UiSnapshot {
    pub self_name: String,
    pub lan_ip: String,
    pub tailscale_ip: String,
    pub http_port: u16,
    pub drop_dir: String,
    pub devices: Vec<EnrichedDevice>,
    pub active_target_id: Option<String>,
    pub pending_pair: Option<PendingPairRequest>,
    pub active_transfer: Option<ActiveTransferView>,
    pub history: Vec<HistoryItem>,
    pub auto_clipboard_sync: bool,
    pub auto_open_received: bool,
    pub sort_by_category: bool,
    pub start_on_login: bool,
    pub dark_theme: Option<bool>,
    pub notice: Option<String>,
    pub paired_online_count: usize,
    pub guest_mode_expires_at: Option<u64>,
    pub pending_guest: Option<PendingGuestRequest>,
}

#[derive(Debug, Clone)]
pub enum UiEvent {
    StateUpdated(UiSnapshot),
    SetClipboardText(String),
    SetClipboardImagePng(Vec<u8>),
    SetClipboardFiles(Vec<String>),
    TogglePortal,
    BeamTriggered {
        label: String,
        ext: String,
        count: usize,
        path: Option<PathBuf>,
    },
    ShowWindow,
    ToggleWindow,
    QuitApp,
}

struct ReachabilityEntry {
    route: PeerRoute,
    rtt_ms: u64,
    name: String,
    ts_ip: String,
    last_checked: Instant,
}

struct EngineInner {
    config: AppConfig,
    paired: HashMap<String, PairedDeviceRecord>,
    discovered: HashMap<String, DeviceRecord>,
    reachability: HashMap<String, ReachabilityEntry>,
    pending_pair: Option<PendingPairRequest>,
    active_transfer: Option<ActiveTransferView>,
    active_cancel: Option<watch::Sender<bool>>,
    history: Vec<HistoryItem>,
    aborted_transfers: HashMap<String, Instant>,
    cancelled_batches: HashSet<String>,
    seen_clip_ids: HashSet<String>,
    last_observed_clip_hash: String,
    last_incoming_clip_hash: String,
    last_incoming_clip_at: Option<Instant>,
    recent_image_hashes: HashMap<String, Instant>,
    notice: Option<(String, Instant)>,
    guest_mode_expires_at: Option<u64>,
    guest_gen: u64,
    pending_guest: Option<PendingGuestRequest>,
    pending_guest_tx: Option<oneshot::Sender<bool>>,
    guest_tokens: HashMap<String, Instant>,
}

pub struct AppEngine {
    inner: RwLock<EngineInner>,
    ui_tx: async_channel::Sender<UiEvent>,
    scan_tx: RwLock<Option<mpsc::Sender<()>>>,
}

impl AppEngine {
    pub fn new(ui_tx: async_channel::Sender<UiEvent>) -> Arc<Self> {
        let config = load_config();
        let paired_list = load_paired_devices(&config.paired_path);
        let mut paired = HashMap::new();
        for p in paired_list {
            paired.insert(p.device_id.clone(), p);
        }

        Arc::new(Self {
            inner: RwLock::new(EngineInner {
                config,
                paired,
                discovered: HashMap::new(),
                reachability: HashMap::new(),
                pending_pair: None,
                active_transfer: None,
                active_cancel: None,
                history: Vec::new(),
                aborted_transfers: HashMap::new(),
                cancelled_batches: HashSet::new(),
                seen_clip_ids: HashSet::new(),
                last_observed_clip_hash: String::new(),
                last_incoming_clip_hash: String::new(),
                last_incoming_clip_at: None,
                recent_image_hashes: HashMap::new(),
                notice: None,
                guest_mode_expires_at: None,
                guest_gen: 0,
                pending_guest: None,
                pending_guest_tx: None,
                guest_tokens: HashMap::new(),
            }),
            ui_tx,
            scan_tx: RwLock::new(None),
        })
    }

    pub async fn set_scan_sender(&self, tx: mpsc::Sender<()>) {
        *self.scan_tx.write().await = Some(tx);
    }

    pub fn ui_sender(&self) -> async_channel::Sender<UiEvent> {
        self.ui_tx.clone()
    }

    pub fn notify_beam(&self, paths: &[PathBuf]) {
        if let Some(first) = paths.first() {
            let label = first
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_else(|| "file".to_string());
            let ext = first
                .extension()
                .map(|e| e.to_string_lossy().to_uppercase())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "FILE".to_string());
            let _ = self.ui_tx.try_send(UiEvent::BeamTriggered {
                label,
                ext: ext.chars().take(5).collect(),
                count: paths.len(),
                path: Some(first.clone()),
            });
        }
    }

    pub async fn trigger_scan(&self) {
        if let Some(tx) = self.scan_tx.read().await.clone() {
            let _ = tx.send(()).await;
        }
        self.flash_notice("Scanning local network…").await;
    }

    pub async fn self_device_id(&self) -> String {
        self.inner.read().await.config.stored.device_id.clone()
    }

    pub async fn config_token(&self) -> String {
        self.inner.read().await.config.stored.token.clone()
    }

    pub async fn http_port(&self) -> u16 {
        self.inner.read().await.config.stored.http_port
    }

    pub async fn health_info(&self) -> HealthInfo {
        let inner = self.inner.read().await;
        HealthInfo {
            device_id: inner.config.stored.device_id.clone(),
            name: inner.config.stored.name.clone(),
            lan_ip: inner.config.lan_ip.clone(),
            tailscale_ip: inner.config.tailscale_ip.clone(),
            http_port: inner.config.stored.http_port,
            accent_color: inner.config.stored.accent_color.clone(),
        }
    }

    pub async fn storage_prefs(&self) -> (String, bool) {
        let inner = self.inner.read().await;
        (
            inner.config.stored.drop_dir.clone(),
            inner.config.stored.sort_by_category,
        )
    }

    pub async fn resolve_peer_secret(&self, device_id: &str) -> Option<String> {
        self.inner
            .read()
            .await
            .paired
            .get(device_id)
            .map(|p| p.shared_secret.clone())
    }

    pub async fn is_paired(&self, device_id: &str) -> bool {
        self.inner.read().await.paired.contains_key(device_id)
    }

    pub async fn pending_pair(&self) -> Option<PendingPairRequest> {
        self.inner.read().await.pending_pair.clone()
    }

    pub async fn build_beacon(&self, msg_type: &str) -> DiscoveryBeacon {
        let (lan, ts) = detect_local_ips();
        let mut inner = self.inner.write().await;
        if !lan.is_empty() {
            inner.config.lan_ip = lan;
        }
        if !ts.is_empty() {
            inner.config.tailscale_ip = ts;
        }
        let (guest_active, guest_rem) = guest_status_from(inner.guest_mode_expires_at);
        if !guest_active && inner.guest_mode_expires_at.is_some() {
            inner.guest_mode_expires_at = None;
        }
        DiscoveryBeacon {
            msg_type: msg_type.to_string(),
            device_id: inner.config.stored.device_id.clone(),
            name: inner.config.stored.name.clone(),
            kind: DeviceKind::Pc,
            lan_ip: inner.config.lan_ip.clone(),
            tailscale_ip: inner.config.tailscale_ip.clone(),
            http_port: inner.config.stored.http_port,
            accent_color: inner.config.stored.accent_color.clone(),
            ts: now_ms(),
            guest_mode: if guest_active { Some(true) } else { None },
            guest_expires_in_sec: guest_rem,
        }
    }

    pub async fn set_guest_mode(self: &Arc<Self>, enabled: bool) {
        let gen = {
            let mut inner = self.inner.write().await;
            inner.guest_gen = inner.guest_gen.wrapping_add(1);
            if enabled {
                inner.guest_mode_expires_at = Some(now_ms() + GUEST_MODE_DURATION_MS);
            } else {
                inner.guest_mode_expires_at = None;
                inner.pending_guest = None;
                if let Some(tx) = inner.pending_guest_tx.take() {
                    let _ = tx.send(false);
                }
            }
            inner.guest_gen
        };
        if enabled {
            let eng = Arc::clone(self);
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(GUEST_MODE_DURATION_MS)).await;
                let should_clear = {
                    let mut inner = eng.inner.write().await;
                    if inner.guest_gen == gen && inner.guest_mode_expires_at.is_some() {
                        inner.guest_mode_expires_at = None;
                        inner.pending_guest = None;
                        if let Some(tx) = inner.pending_guest_tx.take() {
                            let _ = tx.send(false);
                        }
                        true
                    } else {
                        false
                    }
                };
                if should_clear {
                    eng.emit_snapshot().await;
                }
            });
            self.flash_notice("Everyone can send for 10m").await;
        } else {
            self.flash_notice("Everyone mode turned off").await;
        }
        if let Some(tx) = self.scan_tx.read().await.clone() {
            let _ = tx.send(()).await;
        }
        self.emit_snapshot().await;
    }

    pub async fn guest_mode_status(&self) -> (bool, Option<u64>) {
        let mut inner = self.inner.write().await;
        let (active, rem) = guest_status_from(inner.guest_mode_expires_at);
        if !active && inner.guest_mode_expires_at.is_some() {
            inner.guest_mode_expires_at = None;
        }
        (active, rem)
    }

    pub async fn request_guest_approval(
        &self,
        req: PendingGuestRequest,
    ) -> oneshot::Receiver<bool> {
        let (tx, rx) = oneshot::channel::<bool>();
        let title = format!("Incoming file from {}", req.from_name);
        let body = req.file_name.clone();
        {
            let mut inner = self.inner.write().await;
            if let Some(old_tx) = inner.pending_guest_tx.take() {
                let _ = old_tx.send(false);
            }
            inner.pending_guest = Some(req);
            inner.pending_guest_tx = Some(tx);
        }
        self.send_desktop_notification(&title, &body);
        let _ = self.ui_tx.send(UiEvent::ShowWindow).await;
        self.emit_snapshot().await;
        rx
    }

    pub async fn resolve_guest_request(&self, request_id: &str, accepted: bool) {
        let mut inner = self.inner.write().await;
        let matches = inner
            .pending_guest
            .as_ref()
            .is_some_and(|p| p.request_id == request_id);
        if !matches {
            return;
        }
        inner.pending_guest = None;
        if let Some(tx) = inner.pending_guest_tx.take() {
            let _ = tx.send(accepted);
        }
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn issue_guest_token(&self) -> String {
        let token = uuid::Uuid::new_v4().to_string();
        let mut inner = self.inner.write().await;
        inner
            .guest_tokens
            .retain(|_, ts| ts.elapsed() < Duration::from_secs(300));
        inner.guest_tokens.insert(token.clone(), Instant::now());
        token
    }

    pub async fn verify_guest_token(&self, token: &str) -> bool {
        let mut inner = self.inner.write().await;
        inner
            .guest_tokens
            .retain(|_, ts| ts.elapsed() < Duration::from_secs(300));
        inner.guest_tokens.contains_key(token)
    }

    pub async fn known_discovered_ips(&self) -> Vec<String> {
        self.inner
            .read()
            .await
            .discovered
            .values()
            .filter(|d| !d.lan_ip.is_empty())
            .map(|d| d.lan_ip.clone())
            .collect()
    }

    pub async fn discovered_count(&self) -> usize {
        self.inner.read().await.discovered.len()
    }

    pub async fn upsert_discovered_peer(&self, record: DeviceRecord) -> bool {
        let mut inner = self.inner.write().await;
        let is_new = !inner.discovered.contains_key(&record.device_id);
        let mut paired_dirty = false;
        if let Some(p) = inner.paired.get_mut(&record.device_id) {
            if p.lan_ip != record.lan_ip
                || p.http_port != record.http_port
                || p.name != record.name
                || (!record.tailscale_ip.is_empty() && p.tailscale_ip != record.tailscale_ip)
            {
                p.lan_ip = record.lan_ip.clone();
                p.http_port = record.http_port;
                p.name = record.name.clone();
                if !record.tailscale_ip.is_empty() {
                    p.tailscale_ip = record.tailscale_ip.clone();
                }
                paired_dirty = true;
            }
        }
        if paired_dirty {
            let list: Vec<_> = inner.paired.values().cloned().collect();
            save_paired_devices(&inner.config.paired_path, &list);
        }
        inner.discovered.insert(record.device_id.clone(), record);
        drop(inner);
        self.emit_snapshot().await;
        is_new
    }

    pub async fn prune_stale_discovered(&self, max_age_ms: u64) {
        let now = now_ms();
        let mut inner = self.inner.write().await;
        let before = inner.discovered.len();
        inner
            .discovered
            .retain(|_, d| now.saturating_sub(d.last_seen) <= max_age_ms);
        if inner.discovered.len() != before {
            drop(inner);
            self.emit_snapshot().await;
        }
    }

    pub async fn tailscale_poll_candidates(&self) -> Vec<PairedDeviceRecord> {
        let inner = self.inner.read().await;
        inner
            .paired
            .values()
            .filter(|p| {
                (!p.tailscale_ip.is_empty() || !p.lan_ip.is_empty())
                    && !inner.discovered.contains_key(&p.device_id)
            })
            .cloned()
            .collect()
    }

    pub async fn set_http_reachability(
        &self,
        device_id: &str,
        _online: bool,
        route: PeerRoute,
        rtt_ms: u64,
        health: HealthResponse,
    ) {
        let mut inner = self.inner.write().await;
        if let Some(p) = inner.paired.get_mut(device_id) {
            if !health.name.is_empty() {
                p.name = health.name.clone();
            }
            if is_tailscale_ip(&health.tailscale_ip) {
                p.tailscale_ip = health.tailscale_ip.clone();
            }
            if is_genuine_lan_ip(&health.lan_ip) {
                p.lan_ip = health.lan_ip.clone();
            }
        }
        inner.reachability.insert(
            device_id.to_string(),
            ReachabilityEntry {
                route,
                rtt_ms,
                name: health.name,
                ts_ip: health.tailscale_ip,
                last_checked: Instant::now(),
            },
        );
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn clear_http_reachability(&self, device_id: &str) {
        let mut inner = self.inner.write().await;
        if inner.reachability.remove(device_id).is_some() {
            drop(inner);
            self.emit_snapshot().await;
        }
    }

    pub async fn update_paired_endpoint(&self, dev: &DeviceRecord) {
        let mut inner = self.inner.write().await;
        if let Some(p) = inner.paired.get_mut(&dev.device_id) {
            p.lan_ip = dev.lan_ip.clone();
            if !dev.tailscale_ip.is_empty() {
                p.tailscale_ip = dev.tailscale_ip.clone();
            }
            p.http_port = dev.http_port;
            p.name = dev.name.clone();
            let list: Vec<_> = inner.paired.values().cloned().collect();
            save_paired_devices(&inner.config.paired_path, &list);
        }
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn save_new_paired(&self, rec: PairedDeviceRecord) {
        let mut inner = self.inner.write().await;
        let id = rec.device_id.clone();
        inner.paired.insert(id.clone(), rec);
        inner.config.stored.active_target_id = Some(id);
        let list: Vec<_> = inner.paired.values().cloned().collect();
        save_paired_devices(&inner.config.paired_path, &list);
        save_stored_config(&inner.config.config_path, &inner.config.stored);
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn set_pending_pair(&self, pending: Option<PendingPairRequest>) {
        self.inner.write().await.pending_pair = pending;
        self.emit_snapshot().await;
    }

    pub async fn on_incoming_pair_request(&self, payload: PairRequestPayload) {
        let code = payload.code.clone();
        let name = payload.from_name.clone();
        self.set_pending_pair(Some(PendingPairRequest {
            request_id: payload.request_id,
            direction: PairDirection::Incoming,
            peer_id: payload.from_id,
            peer_name: payload.from_name,
            peer_kind: payload.from_kind,
            peer_lan_ip: payload.from_lan_ip,
            peer_tailscale_ip: payload.from_tailscale_ip,
            peer_http_port: payload.from_http_port,
            accent_color: payload.accent_color,
            code: payload.code,
            secret: payload.secret,
        }))
        .await;
        self.send_desktop_notification(
            &format!("Pair request from {name}"),
            &format!("Code: {code}"),
        );
        let _ = self.ui_tx.send(UiEvent::ShowWindow).await;
    }

    pub async fn on_incoming_pair_respond(&self, payload: PairRespondPayload) {
        let pending_opt = self.inner.read().await.pending_pair.clone();
        let Some(pending) = pending_opt else {
            return;
        };
        if pending.request_id != payload.request_id {
            return;
        }
        if payload.accepted {
            let rec = PairedDeviceRecord {
                device_id: payload.from_id,
                name: if payload.from_name.is_empty() {
                    pending.peer_name
                } else {
                    payload.from_name
                },
                kind: payload.from_kind,
                shared_secret: pending.secret,
                lan_ip: payload.from_lan_ip,
                tailscale_ip: payload.from_tailscale_ip,
                http_port: payload.from_http_port,
                accent_color: payload.accent_color,
                paired_at: now_ms(),
            };
            let peer_name = rec.name.clone();
            self.save_new_paired(rec).await;
            self.set_pending_pair(None).await;
            self.flash_notice(&format!("Paired with {peer_name}")).await;
        } else {
            self.set_pending_pair(None).await;
            self.flash_notice("Pair request declined").await;
        }
    }

    pub async fn on_incoming_unpair(&self, from_id: &str) {
        let mut inner = self.inner.write().await;
        if inner.paired.remove(from_id).is_some() {
            if inner.config.stored.active_target_id.as_deref() == Some(from_id) {
                inner.config.stored.active_target_id = None;
                save_stored_config(&inner.config.config_path, &inner.config.stored);
            }
            let list: Vec<_> = inner.paired.values().cloned().collect();
            save_paired_devices(&inner.config.paired_path, &list);
        }
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn unpair_local(&self, device_id: &str) {
        self.on_incoming_unpair(device_id).await;
    }

    pub async fn set_active_target(&self, device_id: &str) {
        let mut inner = self.inner.write().await;
        inner.config.stored.active_target_id = Some(device_id.to_string());
        save_stored_config(&inner.config.config_path, &inner.config.stored);
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn set_bool_setting(&self, key: &str, val: bool) {
        let mut inner = self.inner.write().await;
        match key {
            "auto_clipboard_sync" => inner.config.stored.auto_clipboard_sync = val,
            "auto_open_received" => inner.config.stored.auto_open_received = val,
            "sort_by_category" => inner.config.stored.sort_by_category = val,
            "start_on_login" => {
                inner.config.stored.start_on_login = val;
                apply_autostart(val);
            }
            "dark_theme" => inner.config.stored.dark_theme = Some(val),
            _ => {}
        }
        save_stored_config(&inner.config.config_path, &inner.config.stored);
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn set_theme_preference(&self, dark: Option<bool>) {
        let mut inner = self.inner.write().await;
        inner.config.stored.dark_theme = dark;
        save_stored_config(&inner.config.config_path, &inner.config.stored);
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn find_device(&self, device_id: &str) -> Option<DeviceRecord> {
        let snap = self.build_snapshot().await;
        snap.devices
            .into_iter()
            .find(|d| d.record.device_id == device_id)
            .map(|d| d.record)
    }

    pub async fn active_target_device(&self) -> Option<DeviceRecord> {
        let snap = self.build_snapshot().await;
        if let Some(ref tid) = snap.active_target_id {
            if let Some(d) = snap.devices.iter().find(|d| &d.record.device_id == tid) {
                return Some(d.record.clone());
            }
        }
        snap.devices
            .into_iter()
            .find(|d| d.record.paired && d.record.online)
            .map(|d| d.record)
    }

    pub async fn online_paired_devices(&self) -> Vec<DeviceRecord> {
        let snap = self.build_snapshot().await;
        snap.devices
            .into_iter()
            .filter(|d| d.record.paired && d.record.online)
            .map(|d| d.record)
            .collect()
    }

    pub async fn mark_transfer_aborted(&self, transfer_id: &str) {
        let mut inner = self.inner.write().await;
        inner
            .aborted_transfers
            .insert(transfer_id.to_string(), Instant::now());
        inner
            .aborted_transfers
            .retain(|_, t| t.elapsed() < Duration::from_secs(120));
    }

    pub async fn mark_batch_cancelled(&self, batch_id: &str) {
        self.inner
            .write()
            .await
            .cancelled_batches
            .insert(batch_id.to_string());
    }

    pub async fn is_aborted_or_cancelled(&self, transfer_id: &str, batch_id: Option<&str>) -> bool {
        let inner = self.inner.read().await;
        if inner
            .aborted_transfers
            .get(transfer_id)
            .map(|t| t.elapsed() < Duration::from_secs(120))
            .unwrap_or(false)
        {
            return true;
        }
        if let Some(bid) = batch_id {
            if inner.cancelled_batches.contains(bid) {
                return true;
            }
        }
        false
    }

    pub async fn on_batch_announce(&self, payload: BatchAnnouncePayload) {
        let name = if payload.from_name.is_empty() {
            self.peer_name(&payload.from_id).await
        } else {
            payload.from_name
        };
        let mut inner = self.inner.write().await;
        inner.active_transfer = Some(ActiveTransferView {
            transfer_key: payload.batch_id,
            direction: "Receiving",
            peer_name: name,
            filename: format!("{} files", payload.total_files),
            pct: 0,
            total_bytes: payload.total_bytes,
            batch_index: Some(1),
            batch_total: if payload.total_files > 1 {
                Some(payload.total_files)
            } else {
                None
            },
            is_image: false,
        });
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn on_batch_cancel(&self, _payload: BatchCancelPayload) {
        self.inner.write().await.active_transfer = None;
        self.emit_snapshot().await;
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn on_upload_start(
        &self,
        transfer_id: &str,
        from_id: &str,
        filename: &str,
        total_bytes: u64,
        _via: TransferVia,
        batch_id: Option<&str>,
        batch_index: Option<usize>,
        batch_total: Option<usize>,
        is_image: bool,
    ) {
        let peer_name = self.peer_name(from_id).await;
        self.inner.write().await.active_transfer = Some(ActiveTransferView {
            transfer_key: batch_id.unwrap_or(transfer_id).to_string(),
            direction: "Receiving",
            peer_name,
            filename: filename.to_string(),
            pct: 0,
            total_bytes,
            batch_index,
            batch_total,
            is_image,
        });
        self.emit_snapshot().await;
    }

    pub async fn on_upload_progress(&self, _transfer_id: &str, received: u64, total: u64, pct: u8) {
        let mut inner = self.inner.write().await;
        if let Some(ref mut t) = inner.active_transfer {
            t.pct = if total > 0 {
                pct
            } else if received > 0 {
                50
            } else {
                0
            };
        }
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn on_upload_error(&self, _transfer_id: &str) {
        self.inner.write().await.active_transfer = None;
        self.emit_snapshot().await;
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn on_upload_complete(
        &self,
        transfer_id: &str,
        from_id: &str,
        filename: &str,
        _mime: &str,
        saved_path: &str,
        _saved_folder: &str,
        size_bytes: u64,
        via: TransferVia,
        is_img: bool,
        _batch_id: Option<&str>,
    ) {
        let peer_name = self.peer_name(from_id).await;
        let auto_open = {
            let mut inner = self.inner.write().await;
            inner.active_transfer = None;
            inner.history.insert(
                0,
                HistoryItem {
                    id: transfer_id.to_string(),
                    direction: "in",
                    peer_name: peer_name.clone(),
                    kind: if is_img {
                        TransferKind::Image
                    } else {
                        TransferKind::File
                    },
                    filename: filename.to_string(),
                    size_bytes,
                    via,
                    saved_path: Some(saved_path.to_string()),
                    text_preview: None,
                    ok: true,
                    error: None,
                },
            );
            inner.history.truncate(25);
            inner.config.stored.auto_open_received
        };

        if is_img {
            if let Ok(bytes) = tokio::fs::read(saved_path).await {
                if bytes.len() <= 12 * 1024 * 1024 {
                    let hash = hex::encode(Sha256::digest(&bytes));
                    self.record_image_hash(&hash).await;
                    let _ = self.ui_tx.send(UiEvent::SetClipboardImagePng(bytes)).await;
                }
            }
        } else {
            let _ = self
                .ui_tx
                .send(UiEvent::SetClipboardFiles(vec![saved_path.to_string()]))
                .await;
        }

        if auto_open {
            sender::reveal_in_folder(
                &PathBuf::from(saved_path),
                &self.inner.read().await.config.stored.drop_dir,
            );
        }

        self.send_desktop_notification(&format!("Received from {peer_name}"), filename);
        self.flash_notice(&format!("Received {filename}")).await;
        self.emit_snapshot().await;
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn on_incoming_clipboard(
        &self,
        transfer_id: String,
        from_id: String,
        from_name: String,
        text: String,
        passive: bool,
        hash_opt: Option<String>,
        via: TransferVia,
    ) {
        let hash = hash_opt.unwrap_or_else(|| hex::encode(Sha256::digest(text.as_bytes())));
        {
            let mut inner = self.inner.write().await;
            if passive && !inner.config.stored.auto_clipboard_sync {
                return;
            }
            if !inner.seen_clip_ids.insert(transfer_id.clone()) {
                return;
            }
            if passive && hash == inner.last_observed_clip_hash {
                return;
            }
            inner.last_incoming_clip_hash = hash.clone();
            inner.last_observed_clip_hash = hash;
            inner.last_incoming_clip_at = Some(Instant::now());

            if !passive {
                let preview: String = text.chars().take(100).collect();
                let peer_name = if from_name.is_empty() {
                    from_id.clone()
                } else {
                    from_name.clone()
                };
                inner.history.insert(
                    0,
                    HistoryItem {
                        id: transfer_id,
                        direction: "in",
                        peer_name,
                        kind: TransferKind::Clipboard,
                        filename: preview.clone(),
                        size_bytes: text.len() as u64,
                        via,
                        saved_path: None,
                        text_preview: Some(text.clone()),
                        ok: true,
                        error: None,
                    },
                );
                inner.history.truncate(25);
            }
        }

        let _ = self.ui_tx.send(UiEvent::SetClipboardText(text)).await;
        let peer = if from_name.is_empty() {
            self.peer_name(&from_id).await
        } else {
            from_name
        };
        self.flash_notice(&format!("Clipboard synced from {peer}")).await;
        self.emit_snapshot().await;
    }

    pub async fn on_incoming_clipboard_image(
        &self,
        _transfer_id: String,
        from_id: String,
        hash: String,
        bytes: Vec<u8>,
        _via: TransferVia,
    ) {
        {
            let inner = self.inner.read().await;
            if !inner.config.stored.auto_clipboard_sync {
                return;
            }
            if inner.recent_image_hashes.contains_key(&hash) {
                return;
            }
        }
        self.record_image_hash(&hash).await;
        let _ = self.ui_tx.send(UiEvent::SetClipboardImagePng(bytes)).await;
        let peer = self.peer_name(&from_id).await;
        self.flash_notice(&format!("Image copied from {peer}")).await;
    }

    pub async fn should_broadcast_clipboard_text(&self, text: &str) -> Option<String> {
        let mut inner = self.inner.write().await;
        if !inner.config.stored.auto_clipboard_sync {
            return None;
        }
        if text.trim().is_empty() || text.len() > 512 * 1024 {
            return None;
        }
        let hash = hex::encode(Sha256::digest(text.as_bytes()));
        if hash == inner.last_observed_clip_hash {
            return None;
        }
        if hash == inner.last_incoming_clip_hash
            && inner
                .last_incoming_clip_at
                .map(|t| t.elapsed() < Duration::from_millis(1800))
                .unwrap_or(false)
        {
            inner.last_observed_clip_hash = hash;
            return None;
        }
        inner.last_observed_clip_hash = hash.clone();
        Some(hash)
    }

    pub async fn should_broadcast_clipboard_image(&self, png_bytes: &[u8]) -> Option<String> {
        let mut inner = self.inner.write().await;
        if !inner.config.stored.auto_clipboard_sync {
            return None;
        }
        if png_bytes.is_empty() || png_bytes.len() > 12 * 1024 * 1024 {
            return None;
        }
        let hash = hex::encode(Sha256::digest(png_bytes));
        inner
            .recent_image_hashes
            .retain(|_, t| t.elapsed() < Duration::from_secs(15));
        if inner.recent_image_hashes.contains_key(&hash) {
            return None;
        }
        inner.recent_image_hashes.insert(hash.clone(), Instant::now());
        Some(hash)
    }

    async fn record_image_hash(&self, hash: &str) {
        let mut inner = self.inner.write().await;
        inner
            .recent_image_hashes
            .retain(|_, t| t.elapsed() < Duration::from_secs(15));
        inner
            .recent_image_hashes
            .insert(hash.to_string(), Instant::now());
    }

    pub async fn register_outgoing_cancel(&self, tx: watch::Sender<bool>) {
        self.inner.write().await.active_cancel = Some(tx);
    }

    pub async fn cancel_active_outgoing(&self) {
        if let Some(tx) = self.inner.write().await.active_cancel.take() {
            let _ = tx.send(true);
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn set_outgoing_progress(
        &self,
        transfer_key: &str,
        peer_name: &str,
        filename: &str,
        sent: u64,
        total: u64,
        batch_index: Option<usize>,
        batch_total: Option<usize>,
        is_image: bool,
    ) {
        let pct = if total > 0 {
            ((sent as f64 / total as f64) * 100.0).min(99.0) as u8
        } else {
            10
        };
        self.inner.write().await.active_transfer = Some(ActiveTransferView {
            transfer_key: transfer_key.to_string(),
            direction: "Sending",
            peer_name: peer_name.to_string(),
            filename: filename.to_string(),
            pct,
            total_bytes: total,
            batch_index,
            batch_total,
            is_image,
        });
        self.emit_snapshot().await;
    }

    pub async fn clear_outgoing_transfer(&self, ok: bool, err: Option<String>) {
        {
            let mut inner = self.inner.write().await;
            inner.active_transfer = None;
            inner.active_cancel = None;
        }
        if ok {
            self.flash_notice("Transfer complete").await;
        } else if let Some(msg) = err {
            self.flash_notice(&format!("Transfer failed: {msg}")).await;
        }
        self.emit_snapshot().await;
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn record_outgoing_history(
        &self,
        id: String,
        peer: &DeviceRecord,
        kind: TransferKind,
        filename: String,
        size_bytes: u64,
        via: TransferVia,
        saved_path: Option<String>,
        text_preview: Option<String>,
        ok: bool,
        error: Option<String>,
    ) {
        let mut inner = self.inner.write().await;
        inner.history.insert(
            0,
            HistoryItem {
                id,
                direction: "out",
                peer_name: peer.name.clone(),
                kind,
                filename,
                size_bytes,
                via,
                saved_path,
                text_preview,
                ok,
                error,
            },
        );
        inner.history.truncate(25);
        drop(inner);
        self.emit_snapshot().await;
    }

    pub async fn flash_notice(&self, msg: &str) {
        self.inner.write().await.notice = Some((msg.to_string(), Instant::now()));
        self.emit_snapshot().await;
    }

    async fn peer_name(&self, device_id: &str) -> String {
        let inner = self.inner.read().await;
        if let Some(d) = inner.discovered.get(device_id) {
            return d.name.clone();
        }
        if let Some(p) = inner.paired.get(device_id) {
            return p.name.clone();
        }
        device_id.to_string()
    }

    fn send_desktop_notification(&self, title: &str, body: &str) {
        let t = title.to_string();
        let b = body.to_string();
        std::thread::spawn(move || {
            let _ = Notification::new()
                .summary(&t)
                .body(&b)
                .appname("Vela")
                .timeout(4000)
                .show();
        });
    }

    pub async fn build_snapshot(&self) -> UiSnapshot {
        let (live_lan, live_ts) = detect_local_ips();
        let mut inner = self.inner.write().await;
        if !live_lan.is_empty() {
            inner.config.lan_ip = live_lan;
        }
        if !live_ts.is_empty() {
            inner.config.tailscale_ip = live_ts;
        }

        let mut map: HashMap<String, EnrichedDevice> = HashMap::new();
        for p in inner.paired.values() {
            map.insert(
                p.device_id.clone(),
                EnrichedDevice {
                    record: DeviceRecord {
                        device_id: p.device_id.clone(),
                        name: p.name.clone(),
                        kind: p.kind,
                        online: false,
                        paired: true,
                        always_on: false,
                        lan_ip: p.lan_ip.clone(),
                        tailscale_ip: p.tailscale_ip.clone(),
                        http_port: p.http_port,
                        rtt_ms: None,
                        last_seen: p.paired_at,
                        accent_color: p.accent_color.clone(),
                    },
                    route: PeerRoute::Offline,
                },
            );
        }

        for d in inner.discovered.values() {
            let is_paired = inner.paired.contains_key(&d.device_id);
            let mut rec = d.clone();
            rec.paired = is_paired;
            rec.online = true;
            map.insert(
                d.device_id.clone(),
                EnrichedDevice {
                    record: rec,
                    route: PeerRoute::Lan,
                },
            );
        }

        for (id, reach) in &inner.reachability {
            if reach.last_checked.elapsed() > Duration::from_secs(30) {
                continue;
            }
            if let Some(entry) = map.get_mut(id) {
                if !entry.record.online {
                    entry.record.online = true;
                    entry.record.rtt_ms = Some(reach.rtt_ms);
                    if !reach.name.is_empty() {
                        entry.record.name = reach.name.clone();
                    }
                    if !reach.ts_ip.is_empty() {
                        entry.record.tailscale_ip = reach.ts_ip.clone();
                    }
                    entry.route = reach.route;
                }
            }
        }

        let mut devices: Vec<EnrichedDevice> = map.into_values().collect();
        devices.sort_by(|a, b| {
            (
                !a.record.paired,
                !a.record.online,
                a.record.name.to_ascii_lowercase(),
            )
                .cmp(&(
                    !b.record.paired,
                    !b.record.online,
                    b.record.name.to_ascii_lowercase(),
                ))
        });

        let paired_online_count = devices
            .iter()
            .filter(|d| d.record.paired && d.record.online)
            .count();

        let active_target_id = inner.config.stored.active_target_id.clone().or_else(|| {
            devices
                .iter()
                .find(|d| d.record.paired && d.record.online)
                .or_else(|| devices.iter().find(|d| d.record.paired))
                .map(|d| d.record.device_id.clone())
        });

        let notice = inner
            .notice
            .as_ref()
            .filter(|(_, ts)| ts.elapsed() < Duration::from_secs(3))
            .map(|(s, _)| s.clone());

        let (guest_active, _) = guest_status_from(inner.guest_mode_expires_at);
        if !guest_active && inner.guest_mode_expires_at.is_some() {
            inner.guest_mode_expires_at = None;
        }

        UiSnapshot {
            self_name: inner.config.stored.name.clone(),
            lan_ip: inner.config.lan_ip.clone(),
            tailscale_ip: inner.config.tailscale_ip.clone(),
            http_port: inner.config.stored.http_port,
            drop_dir: inner.config.stored.drop_dir.clone(),
            devices,
            active_target_id,
            pending_pair: inner.pending_pair.clone(),
            active_transfer: inner.active_transfer.clone(),
            history: inner.history.clone(),
            auto_clipboard_sync: inner.config.stored.auto_clipboard_sync,
            auto_open_received: inner.config.stored.auto_open_received,
            sort_by_category: inner.config.stored.sort_by_category,
            start_on_login: inner.config.stored.start_on_login,
            dark_theme: inner.config.stored.dark_theme,
            notice,
            paired_online_count,
            guest_mode_expires_at: inner.guest_mode_expires_at,
            pending_guest: inner.pending_guest.clone(),
        }
    }

    pub async fn emit_snapshot(&self) {
        let snap = self.build_snapshot().await;
        let _ = self.ui_tx.send(UiEvent::StateUpdated(snap)).await;
    }
}

fn guest_status_from(expires_at: Option<u64>) -> (bool, Option<u64>) {
    let Some(exp) = expires_at else {
        return (false, None);
    };
    let now = now_ms();
    if exp > now {
        (true, Some((exp - now).div_ceil(1000)))
    } else {
        (false, None)
    }
}
