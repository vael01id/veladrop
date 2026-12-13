use crate::protocol::*;
use std::collections::HashMap;
use std::sync::{Arc, RwLock};
use tokio::sync::oneshot;

#[derive(Debug, Clone)]
pub struct PendingPairEntry {
    pub request: PendingPairRequest,
    pub secret: String,
    pub remote_ip: String,
    pub remote_is_ts: bool,
}

pub struct PendingGuestEntry {
    pub request: PendingGuestRequest,
    pub responder: Option<oneshot::Sender<bool>>,
}

pub struct AppRuntimeState {
    pub discovery_active: bool,
    pub self_device: DeviceRecord,
    pub discovered_peers: HashMap<String, DeviceRecord>,
    pub paired_map: HashMap<String, PairedDeviceRecord>,
    pub enriched_devices: Vec<EnrichedDevice>,
    pub active_target_id: Option<String>,
    pub pending_pair: Option<PendingPairEntry>,
    pub pending_guest: Option<PendingGuestEntry>,
    pub web_drop_snapshot: WebDropSessionSnapshot,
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
    pub auto_check_updates: bool,
    pub sound_enabled: bool,
    pub sound_volume: u8,
    pub clipboard_sound_enabled: bool,
    pub update_state: UpdateStateSnapshot,
    pub update_checksums_url: Option<String>,
    pub ble_status: BleProximityStatus,
    pub ble_status_detail: Option<String>,
    pub proximity_locked_device_id: Option<String>,
    pub overlay_mode: OverlayMode,
    pub is_dark_theme: bool,
    pub cursor_over_card: bool,
    pub incoming_closing: bool,
    pub incoming_auto_dismiss_ms: u64,
    pub interactive_rects: Vec<InteractiveRect>,
    pub drag_armed: bool,
    pub portal_opened_by_drag: bool,
    pub dialog_open: bool,
    pub last_overlay_clickable: bool,
    pub last_incoming_clip_hash: String,
    pub last_observed_clip_hash: String,
    pub last_incoming_clip_at: u64,
    pub last_observed_clip_img_hash: String,
    pub last_incoming_clip_img_hash: String,
    pub last_incoming_clip_img_at: u64,
    pub cached_drag_paths: Vec<String>,
    pub native_drag_preview: Option<NativeDragPreview>,
    pub last_drop_dedupe: Option<(u64, Vec<String>)>,
    pub mirrored_notifications: Vec<crate::continuity::MirroredNotification>,
    pub tab_handoff: crate::tab_handoff::TabHandoffSnapshot,
    pub wireless_adb: crate::wireless_adb::WirelessAdbSnapshot,
    pub webcam: crate::webcam::WebcamSnapshot,
    pub phone_mirror: crate::phone_mirror::PhoneMirrorSnapshot,
    pub universal_control: crate::universal_control::UniversalControlSnapshot,
    pub remote_desktop: crate::remote_desktop::RemoteDesktopSnapshot,
}

impl AppRuntimeState {
    pub fn build_snapshot(&self) -> DesktopStateSnapshot {
        let mut paired_ids: Vec<String> = self.paired_map.keys().cloned().collect();
        paired_ids.sort();
        DesktopStateSnapshot {
            connection_state: ConnectionState::Offline,
            signaling_route: None,
            server_rtt_ms: None,
            discovery_active: self.discovery_active,
            self_device: self.self_device.clone(),
            devices: self.enriched_devices.clone(),
            paired_device_ids: paired_ids,
            active_target_id: self.active_target_id.clone(),
            pending_pair_request: self.pending_pair.as_ref().map(|p| p.request.clone()),
            pending_guest_request: self.pending_guest.as_ref().map(|g| g.request.clone()),
            web_drop: self.web_drop_snapshot.clone(),
            guest_mode_expires_at: self.guest_mode_expires_at,
            active_incoming: self.active_incoming.clone(),
            active_incoming_batch: self.active_incoming_batch.clone(),
            active_outgoing: self.active_outgoing.clone(),
            active_outgoing_batch: self.active_outgoing_batch.clone(),
            passive_notice: self.passive_notice.clone(),
            history: self.history.clone(),
            drop_dir: self.drop_dir.clone(),
            default_drop_dir: self.default_drop_dir.clone(),
            auto_clipboard_sync: self.auto_clipboard_sync,
            auto_open_received: self.auto_open_received,
            sort_by_category: self.sort_by_category,
            ble_proximity_enabled: self.ble_proximity_enabled,
            start_on_login: self.start_on_login,
            ble_status: self.ble_status,
            ble_status_detail: self.ble_status_detail.clone(),
            proximity_locked_device_id: self.proximity_locked_device_id.clone(),
            overlay_mode: self.overlay_mode,
            is_dark_theme: self.is_dark_theme,
            capture_backdrop: None,
            cursor_over_card: self.cursor_over_card,
            incoming_closing: self.incoming_closing,
            incoming_auto_dismiss_ms: self.incoming_auto_dismiss_ms,
            demo_ingest: None,
            demo_swipe_x: None,
            demo_minimized: None,
            native_drag_preview: self.native_drag_preview.clone(),
            app_version: env!("CARGO_PKG_VERSION").to_string(),
            platform: current_platform().to_string(),
            auto_check_updates: self.auto_check_updates,
            sound_enabled: self.sound_enabled,
            sound_volume: self.sound_volume,
            clipboard_sound_enabled: self.clipboard_sound_enabled,
            update_state: self.update_state.clone(),
            mirrored_notifications: self.mirrored_notifications.clone(),
            tab_handoff: {
                let now = now_ms();
                let mut th = self.tab_handoff.clone();
                if th.local_tab.as_ref().map(|t| now >= t.expires_at).unwrap_or(false) {
                    th.local_tab = None;
                }
                if th.remote_tab.as_ref().map(|t| now >= t.expires_at).unwrap_or(false) {
                    th.remote_tab = None;
                }
                th
            },
            wireless_adb: self.wireless_adb.clone(),
            webcam: self.webcam.clone(),
            phone_mirror: self.phone_mirror.clone(),
            universal_control: self.universal_control.clone(),
            remote_desktop: self.remote_desktop.clone(),
        }
    }

    pub fn has_visible_overlay_content(&self) -> bool {
        self.overlay_mode != OverlayMode::Idle
            || self.drag_armed
            || self.active_incoming.is_some()
            || self.active_incoming_batch.is_some()
            || self.active_outgoing.is_some()
            || self.active_outgoing_batch.is_some()
            || self.passive_notice.is_some()
            || self
                .pending_pair
                .as_ref()
                .map(|p| p.request.direction == "incoming")
                .unwrap_or(false)
            || self.pending_guest.is_some()
            || !self.mirrored_notifications.is_empty()
            || self.remote_desktop.active
    }

    pub fn needs_interactive_hit_test(&self) -> bool {
        if self.overlay_mode == OverlayMode::Portal || self.drag_armed {
            return false;
        }
        self.active_incoming.is_some()
            || self.active_incoming_batch.is_some()
            || self.active_outgoing.is_some()
            || self.active_outgoing_batch.is_some()
            || self
                .pending_pair
                .as_ref()
                .map(|p| p.request.direction == "incoming")
                .unwrap_or(false)
            || self.pending_guest.is_some()
            || !self.mirrored_notifications.is_empty()
            || self.remote_desktop.active
    }

    pub fn guest_status(&self) -> (bool, u64) {
        let Some(exp) = self.guest_mode_expires_at else {
            return (false, 0);
        };
        let now = now_ms();
        if now >= exp {
            (false, 0)
        } else {
            (true, (exp - now) / 1000)
        }
    }

    pub fn push_history(&mut self, item: TransferHistoryItem) {
        self.history.insert(0, item);
        if self.history.len() > 60 {
            self.history.truncate(60);
        }
    }
}

pub type SharedState = Arc<RwLock<AppRuntimeState>>;
