use crate::ble::{compute_device_id_hash_hex, BleEvent, BleService, EncodeBleBeaconOptions};
use crate::config::{
    clamp_sound_volume, detect_local_ips, is_tailscale_ip, load_config, load_paired_devices,
    remove_user_preference_key, save_paired_devices, save_user_preference, validate_writable_dir,
    DesktopConfig, StoredConfig,
};
use crate::discovery::{start_lan_discovery, LanDiscoveryHandle};
#[cfg(feature = "tauri-ui")]
use crate::mime::render_tray_rgba;
use crate::mime::is_image_mime;
use crate::prober::{fetch_auth_cert, fetch_health, PeerProber};
use crate::protocol::*;
use crate::receiver::{start_dual_servers, ReceiverEvent, ReceiverShared};
use crate::sender::{BeamSender, PeerTlsInfo};
use crate::state::{AppRuntimeState, PendingGuestEntry, PendingPairEntry, SharedState};
use crate::tls::{ensure_tls_identity, send_http_request, sha256_hex, TlsIdentity};
use crate::updater;
use crate::webdrop::WebDropManager;
use crate::win32_native::{
    self, ClipboardWatcherHandle, DragEdgeEvent, DragWatcherHandle, NativeDragProbeHandle,
    NativeProbeEvent,
};
use bytes::Bytes;
use hyper::Method;
use rand::{Rng, RngCore};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;
#[cfg(feature = "tauri-ui")]
use tauri::image::Image as TauriImage;
#[cfg(feature = "tauri-ui")]
use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem};
#[cfg(feature = "tauri-ui")]
use tauri::tray::{MouseButton, MouseButtonState, TrayIcon, TrayIconBuilder, TrayIconEvent};
#[cfg(feature = "tauri-ui")]
use tauri::{Emitter, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder};
#[cfg(feature = "tauri-ui")]
use tauri_plugin_global_shortcut::GlobalShortcutExt;
use tokio::sync::{mpsc, Notify};

#[cfg(feature = "tauri-ui")]
type AppSlot = Arc<RwLock<Option<tauri::AppHandle>>>;
#[cfg(all(target_os = "linux", feature = "linux-daemon"))]
type AppSlot = Arc<crate::linux_daemon::LinuxUiBridge>;

#[cfg(all(target_os = "linux", feature = "linux-daemon"))]
static DAEMON_RT: std::sync::OnceLock<tokio::runtime::Handle> = std::sync::OnceLock::new();

pub(crate) fn spawn_bg<F>(fut: F)
where
    F: std::future::Future<Output = ()> + Send + 'static,
{
    #[cfg(feature = "tauri-ui")]
    {
        if let Ok(h) = tokio::runtime::Handle::try_current() {
            h.spawn(fut);
        } else {
            tauri::async_runtime::spawn(fut);
        }
    }
    #[cfg(not(feature = "tauri-ui"))]
    {
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        if let Some(h) = DAEMON_RT.get() {
            h.spawn(fut);
            return;
        }
        tokio::spawn(fut);
    }
}

fn emit_state_slot(slot: &AppSlot, snap: &DesktopStateSnapshot) {
    #[cfg(feature = "tauri-ui")]
    {
        if let Some(app) = slot.read().unwrap().as_ref() {
            let _ = app.emit("vela:state", snap);
        }
    }
    #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
    {
        slot.broadcast_state(snap);
    }
}

fn hide_overlay_slot(slot: &AppSlot) {
    #[cfg(feature = "tauri-ui")]
    {
        if let Some(app) = slot.read().unwrap().as_ref() {
            if let Some(ov) = app.get_webview_window("overlay") {
                if let Some(hwnd) = window_hwnd(&ov) {
                    win32_native::hide_overlay_click_through(hwnd);
                }
                let _ = ov.hide();
            }
        }
    }
    #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
    {
        slot.request_sync_overlay(false, false, false, Vec::new());
    }
}

pub const OVERLAY_HEIGHT: i32 = 520;
pub const PROBE_HEIGHT: i32 = 280;
pub const PORTAL_PROBE_WIDTH: i32 = 720;
pub const PORTAL_PROBE_HEIGHT: i32 = 350;
pub const NATIVE_DROP_COMMIT_MAX_Y: f64 = 320.0;
pub const DRAG_END_GRACE_MS: u64 = 220;

fn primary_cursor_css_pos() -> (f64, f64) {
    let mon = win32_native::primary_monitor_bounds();
    let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
    if let Some(pt) = win32_native::get_cursor_pos() {
        let cx = ((pt.x - mon.x) as f64 / scale).round();
        let cy = ((pt.y - mon.y) as f64 / scale).round();
        (cx, cy)
    } else {
        (((mon.width as f64) / scale) * 0.5, 160.0)
    }
}

fn build_native_drag_preview(paths: &[String], id: u64, x: f64, y: f64) -> NativeDragPreview {
    let first = paths.first().map(|s| s.as_str()).unwrap_or("");
    let p = Path::new(first);
    let label = p
        .file_name()
        .and_then(|s| s.to_str())
        .filter(|s| !s.is_empty())
        .unwrap_or("File")
        .chars()
        .take(48)
        .collect::<String>();
    let is_dir = !first.is_empty() && p.is_dir();
    let ext = if is_dir {
        "DIR".to_string()
    } else {
        p.extension()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            .map(|s| s.chars().take(5).collect::<String>().to_ascii_uppercase())
            .unwrap_or_else(|| "FILE".to_string())
    };
    let is_image = !is_dir
        && matches!(
            ext.as_str(),
            "PNG" | "JPG" | "JPEG" | "WEBP" | "BMP" | "GIF" | "HEIC" | "HEIF" | "AVIF"
        );
    NativeDragPreview {
        id,
        label,
        ext,
        count: paths.len().max(1),
        is_image,
        preview_data_url: None,
        x,
        y,
    }
}

#[cfg(feature = "tauri-ui")]
fn supports_shell_drag_thumb(ext: &str) -> bool {
    matches!(
        ext,
        "PNG"
            | "JPG"
            | "JPEG"
            | "WEBP"
            | "BMP"
            | "GIF"
            | "HEIC"
            | "HEIF"
            | "AVIF"
            | "MP4"
            | "MOV"
            | "MKV"
            | "WEBM"
            | "AVI"
            | "M4V"
            | "WMV"
            | "PDF"
    )
}

#[cfg(feature = "tauri-ui")]
fn generate_drag_thumb_data_url(path: &str) -> Option<String> {
    use base64::Engine;
    let meta = std::fs::metadata(path).ok()?;
    if !meta.is_file() || meta.len() == 0 || meta.len() > 25 * 1024 * 1024 {
        return None;
    }
    let img = image::open(path).ok()?;
    let thumb = img.thumbnail(160, 160).to_rgb8();
    let mut out = Vec::with_capacity(8192);
    let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 78);
    enc.encode_image(&thumb).ok()?;
    Some(format!(
        "data:image/jpeg;base64,{}",
        base64::engine::general_purpose::STANDARD.encode(&out)
    ))
}
pub const POPOVER_WIDTH: f64 = 396.0;
pub const POPOVER_HEIGHT: f64 = 560.0;

pub struct VelaCore {
    pub config: DesktopConfig,
    pub drop_dir: Arc<RwLock<PathBuf>>,
    pub tls_identity: TlsIdentity,
    pub state: SharedState,
    pub web_drop: Arc<WebDropManager>,
    pub prober: Arc<PeerProber>,
    pub receiver: Arc<ReceiverShared>,
    pub sender: Arc<BeamSender>,
    pub wireless_adb: Arc<crate::wireless_adb::WirelessAdbManager>,
    pub webcam: Arc<crate::webcam::WebcamManager>,
    pub phone_mirror: Arc<crate::phone_mirror::PhoneMirrorManager>,
    pub universal_control: Arc<crate::universal_control::UniversalControlManager>,
    pub remote_desktop: Arc<crate::remote_desktop::RemoteDesktopManager>,
    discovery: RwLock<Option<LanDiscoveryHandle>>,
    ble_service: RwLock<Option<BleService>>,
    drag_watcher: RwLock<Option<DragWatcherHandle>>,
    native_probe: RwLock<Option<NativeDragProbeHandle>>,
    clip_watcher: RwLock<Option<ClipboardWatcherHandle>>,
    ble_probe_times: RwLock<HashMap<String, u64>>,
    #[cfg(feature = "tauri-ui")]
    app_handle: AppSlot,
    #[cfg(feature = "tauri-ui")]
    tray_icon: RwLock<Option<TrayIcon>>,
    #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
    pub ui_bridge: AppSlot,
    hit_test_wake: Arc<Notify>,
    overlay_sync_wake: Arc<Notify>,
    escape_registered: AtomicBool,
    arm_gen: Arc<AtomicU64>,
    drop_gen: Arc<AtomicU64>,
    dismiss_gen: Arc<AtomicU64>,
    incoming_watchdog_gen: Arc<AtomicU64>,
    incoming_last_activity_ms: Arc<AtomicU64>,
    idle_trim_gen: Arc<AtomicU64>,
    idle_teardown_armed: Arc<AtomicBool>,
    guest_gen: AtomicU64,
    update_op_in_flight: AtomicBool,
}

impl VelaCore {
    pub fn initialize() -> (Arc<Self>, mpsc::UnboundedReceiver<ReceiverEvent>) {
        Self::initialize_from_config(load_config())
    }

    pub(crate) fn initialize_from_config(
        config: DesktopConfig,
    ) -> (Arc<Self>, mpsc::UnboundedReceiver<ReceiverEvent>) {
        let tls_identity = ensure_tls_identity(
            &config.tls_cert_path,
            &config.tls_key_path,
            &config.device_id,
        );
        let paired_list = load_paired_devices(&config.paired_path);
        let mut paired_map = HashMap::new();
        for p in paired_list {
            paired_map.insert(p.device_id.clone(), p);
        }
        let active_target = config
            .active_target_id
            .clone()
            .filter(|id| paired_map.contains_key(id))
            .or_else(|| paired_map.keys().next().cloned());

        let self_device = DeviceRecord {
            device_id: config.device_id.clone(),
            name: config.name.clone(),
            kind: DeviceKind::Pc,
            online: true,
            paired: Some(false),
            always_on: Some(false),
            lan_ip: config.lan_ip.clone(),
            tailscale_ip: config.tailscale_ip.clone(),
            http_port: config.http_port,
            https_port: Some(config.https_port),
            cert_fingerprint: Some(tls_identity.cert_fingerprint.clone()),
            guest_mode: Some(false),
            guest_expires_in_sec: None,
            rtt_ms: Some(0),
            last_seen: now_ms(),
            accent_color: config.accent_color.clone(),
        };

        let dark = win32_native::is_system_dark_mode();
        let state: SharedState = Arc::new(RwLock::new(AppRuntimeState {
            discovery_active: false,
            self_device,
            discovered_peers: HashMap::new(),
            paired_map,
            enriched_devices: Vec::new(),
            active_target_id: active_target,
            pending_pair: None,
            pending_guest: None,
            web_drop_snapshot: WebDropSessionSnapshot::default(),
            guest_mode_expires_at: None,
            active_incoming: None,
            active_incoming_batch: None,
            active_outgoing: None,
            active_outgoing_batch: None,
            passive_notice: None,
            history: Vec::new(),
            drop_dir: config.drop_dir.to_string_lossy().into_owned(),
            default_drop_dir: config.default_drop_dir.to_string_lossy().into_owned(),
            auto_clipboard_sync: config.auto_clipboard_sync,
            auto_open_received: config.auto_open_received,
            sort_by_category: config.sort_by_category,
            ble_proximity_enabled: config.ble_proximity_enabled,
            start_on_login: config.start_on_login,
            auto_check_updates: config.auto_check_updates,
            sound_enabled: config.sound_enabled,
            sound_volume: clamp_sound_volume(config.sound_volume),
            clipboard_sound_enabled: config.clipboard_sound_enabled,
            update_state: UpdateStateSnapshot::initial(
                env!("CARGO_PKG_VERSION").to_string(),
                config.last_update_check_at,
                config.dismissed_update_version.clone(),
            ),
            update_checksums_url: None,
            ble_status: if config.ble_proximity_enabled {
                BleProximityStatus::Unavailable
            } else {
                BleProximityStatus::Disabled
            },
            ble_status_detail: None,
            proximity_locked_device_id: None,
            overlay_mode: OverlayMode::Idle,
            is_dark_theme: dark,
            cursor_over_card: false,
            incoming_closing: false,
            incoming_auto_dismiss_ms: 4000,
            interactive_rects: Vec::new(),
            drag_armed: false,
            portal_opened_by_drag: false,
            dialog_open: false,
            last_overlay_clickable: false,
            last_incoming_clip_hash: String::new(),
            last_observed_clip_hash: String::new(),
            last_incoming_clip_at: 0,
            last_observed_clip_img_hash: String::new(),
            last_incoming_clip_img_hash: String::new(),
            last_incoming_clip_img_at: 0,
            cached_drag_paths: Vec::new(),
            native_drag_preview: None,
            last_drop_dedupe: None,
            mirrored_notifications: Vec::new(),
            tab_handoff: crate::tab_handoff::TabHandoffSnapshot {
                enabled: config.tab_handoff_enabled,
                token: config.tab_handoff_token.clone(),
                local_endpoint: format!("http://127.0.0.1:{}/local/tab-handoff", config.http_port),
                local_tab: None,
                remote_tab: None,
            },
            wireless_adb: crate::wireless_adb::WirelessAdbSnapshot::disabled(
                config.wireless_adb_auto_connect,
            ),
            webcam: crate::webcam::WebcamSnapshot::default(),
            phone_mirror: crate::phone_mirror::PhoneMirrorSnapshot::default(),
            universal_control: crate::universal_control::UniversalControlSnapshot::disabled(
                &config.universal_control_edge,
                config.universal_control_sensitivity,
            ),
            remote_desktop: crate::remote_desktop::RemoteDesktopSnapshot::default(),
        }));

        #[cfg(feature = "tauri-ui")]
        let app_handle: AppSlot = Arc::new(RwLock::new(None));
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_handle: AppSlot = crate::linux_daemon::LinuxUiBridge::new();
        let (event_tx, event_rx) = mpsc::unbounded_channel::<ReceiverEvent>();
        let prober = Arc::new(PeerProber::new());
        let hit_wake = Arc::new(Notify::new());
        let overlay_sync_wake = Arc::new(Notify::new());

        let state_for_wd = state.clone();
        let cfg_for_wd = config.clone();
        let app_for_wd = app_handle.clone();
        let web_drop_holder: Arc<RwLock<Option<Arc<WebDropManager>>>> = Arc::new(RwLock::new(None));
        let wd_holder_cb = web_drop_holder.clone();

        let web_drop = Arc::new(WebDropManager::new(move || {
            let Some(wd) = wd_holder_cb.read().unwrap().clone() else {
                return;
            };
            let (live_lan, live_ts) = detect_local_ips();
            let host = if !live_lan.is_empty() {
                live_lan
            } else if !cfg_for_wd.lan_ip.is_empty() {
                cfg_for_wd.lan_ip.clone()
            } else {
                "127.0.0.1".to_string()
            };
            let state_ts = state_for_wd
                .read()
                .unwrap()
                .self_device
                .tailscale_ip
                .clone();
            let ts_ip = if !live_ts.is_empty() {
                Some(live_ts)
            } else if !state_ts.trim().is_empty() {
                Some(state_ts)
            } else if !cfg_for_wd.tailscale_ip.trim().is_empty() {
                Some(cfg_for_wd.tailscale_ip.clone())
            } else {
                None
            };
            let snap_wd =
                wd.get_snapshot_with_tailscale(&host, ts_ip.as_deref(), cfg_for_wd.http_port);
            let full_snap = {
                let mut g = state_for_wd.write().unwrap();
                g.web_drop_snapshot = snap_wd;
                g.build_snapshot()
            };
            emit_state_slot(&app_for_wd, &full_snap);
        }));
        *web_drop_holder.write().unwrap() = Some(web_drop.clone());

        let drop_dir = Arc::new(RwLock::new(config.drop_dir.clone()));

        let st_by_id = state.clone();
        let st_by_tok = state.clone();
        let st_sort = state.clone();
        let st_guest = state.clone();
        let receiver = ReceiverShared::new(
            config.clone(),
            drop_dir.clone(),
            tls_identity.clone(),
            web_drop.clone(),
            event_tx,
            move |id| st_by_id.read().unwrap().paired_map.get(id).cloned(),
            move |tok| {
                st_by_tok
                    .read()
                    .unwrap()
                    .paired_map
                    .values()
                    .find(|p| crate::tls::safe_compare_str(&p.shared_secret, tok))
                    .cloned()
            },
            move || st_sort.read().unwrap().sort_by_category,
            move || st_guest.read().unwrap().guest_status(),
        );

        let st_sec = state.clone();
        let st_tls = state.clone();
        let st_tls_upd = state.clone();
        let paired_path_upd = config.paired_path.clone();
        let st_out = state.clone();
        let st_out_b = state.clone();
        let st_hist = state.clone();
        let app_out = app_handle.clone();
        let app_out_b = app_handle.clone();
        let hit_out = hit_wake.clone();
        let hit_out_b = hit_wake.clone();
        let sync_out = overlay_sync_wake.clone();
        let sync_out_b = overlay_sync_wake.clone();

        let sender = BeamSender::new(
            config.clone(),
            move |id| {
                st_sec
                    .read()
                    .unwrap()
                    .paired_map
                    .get(id)
                    .map(|p| p.shared_secret.clone())
            },
            move |id| {
                st_tls.read().unwrap().paired_map.get(id).and_then(|p| {
                    let fp = normalize_cert_fingerprint(p.cert_fingerprint.as_deref());
                    if fp.is_empty() {
                        None
                    } else {
                        Some(PeerTlsInfo {
                            https_port: p
                                .https_port
                                .filter(|&hp| hp > 0)
                                .unwrap_or_else(|| p.http_port.saturating_add(ports::HTTPS_PORT_OFFSET)),
                            cert_fingerprint: fp,
                        })
                    }
                })
            },
            move |id, https_port, fp| {
                let mut g = st_tls_upd.write().unwrap();
                if let Some(p) = g.paired_map.get_mut(id) {
                    p.https_port = Some(https_port);
                    p.cert_fingerprint = Some(fp.to_string());
                    let list: Vec<_> = g.paired_map.values().cloned().collect();
                    save_paired_devices(&paired_path_upd, &list);
                }
            },
            move |out_state| {
                let snap = {
                    let mut g = st_out.write().unwrap();
                    g.active_outgoing = out_state;
                    g.build_snapshot()
                };
                hit_out.notify_one();
                sync_out.notify_one();
                emit_state_slot(&app_out, &snap);
            },
            move |out_batch| {
                let snap = {
                    let mut g = st_out_b.write().unwrap();
                    g.active_outgoing_batch = out_batch;
                    g.build_snapshot()
                };
                hit_out_b.notify_one();
                sync_out_b.notify_one();
                emit_state_slot(&app_out_b, &snap);
            },
            move |hist_item| {
                let mut g = st_hist.write().unwrap();
                g.push_history(hist_item);
            },
        );

        let st_pm = state.clone();
        let app_pm = app_handle.clone();
        let phone_mirror = crate::phone_mirror::PhoneMirrorManager::new(move |pm_snap| {
            let full_snap = {
                let mut g = st_pm.write().unwrap();
                g.phone_mirror = pm_snap;
                g.build_snapshot()
            };
            emit_state_slot(&app_pm, &full_snap);
        });

        let st_uc = state.clone();
        let app_uc = app_handle.clone();
        let universal_control = crate::universal_control::UniversalControlManager::new(
            config.universal_control_enabled,
            config.universal_control_edge.clone(),
            config.universal_control_sensitivity,
            move |uc_snap| {
                let full_snap = {
                    let mut g = st_uc.write().unwrap();
                    g.universal_control = uc_snap;
                    g.build_snapshot()
                };
                emit_state_slot(&app_uc, &full_snap);
            },
        );
        {
            state.write().unwrap().universal_control = universal_control.snapshot();
        }

        let st_adb = state.clone();
        let app_adb = app_handle.clone();
        let uc_for_adb = universal_control.clone();
        let wireless_adb = crate::wireless_adb::WirelessAdbManager::new(
            config.wireless_adb_enabled,
            config.wireless_adb_auto_connect,
            move |adb_snap| {
                let first_serial = adb_snap.connected_devices.first().cloned();
                let (full_snap, phone_name) = {
                    let mut g = st_adb.write().unwrap();
                    g.wireless_adb = adb_snap;
                    let name = g
                        .enriched_devices
                        .iter()
                        .find(|d| d.device.kind == DeviceKind::Phone && d.device.online)
                        .map(|d| d.device.name.clone());
                    (g.build_snapshot(), name)
                };
                emit_state_slot(&app_adb, &full_snap);
                if uc_for_adb.snapshot().enabled {
                    let uc = uc_for_adb.clone();
                    spawn_bg(async move {
                        let _ = uc.sync_adb_target(first_serial, phone_name).await;
                    });
                }
            },
        );

        let webcam = receiver.webcam.clone();
        let remote_desktop = receiver.remote_desktop.clone();
        let core = Arc::new(Self {
            config,
            drop_dir,
            tls_identity,
            state,
            web_drop,
            prober,
            receiver,
            sender,
            wireless_adb,
            webcam,
            phone_mirror,
            universal_control,
            remote_desktop,
            discovery: RwLock::new(None),
            ble_service: RwLock::new(None),
            drag_watcher: RwLock::new(None),
            native_probe: RwLock::new(None),
            clip_watcher: RwLock::new(None),
            ble_probe_times: RwLock::new(HashMap::new()),
            #[cfg(feature = "tauri-ui")]
            app_handle,
            #[cfg(feature = "tauri-ui")]
            tray_icon: RwLock::new(None),
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            ui_bridge: app_handle,
            hit_test_wake: hit_wake,
            overlay_sync_wake,
            escape_registered: AtomicBool::new(false),
            arm_gen: Arc::new(AtomicU64::new(0)),
            drop_gen: Arc::new(AtomicU64::new(0)),
            dismiss_gen: Arc::new(AtomicU64::new(0)),
            incoming_watchdog_gen: Arc::new(AtomicU64::new(0)),
            incoming_last_activity_ms: Arc::new(AtomicU64::new(0)),
            idle_trim_gen: Arc::new(AtomicU64::new(0)),
            idle_teardown_armed: Arc::new(AtomicBool::new(false)),
            guest_gen: AtomicU64::new(0),
            update_op_in_flight: AtomicBool::new(false),
        });

        (core, event_rx)
    }

    #[cfg(feature = "tauri-ui")]
    pub fn start(
        self: &Arc<Self>,
        app: tauri::AppHandle,
        event_rx: mpsc::UnboundedReceiver<ReceiverEvent>,
    ) {
        *self.app_handle.write().unwrap() = Some(app.clone());
        self.recompute_devices();

        // Install WM_MOUSEACTIVATE subclass + hide overlay click-through on startup
        if let Some(ov) = app.get_webview_window("overlay") {
            if let Some(hwnd) = window_hwnd(&ov) {
                win32_native::install_overlay_noactivate_subclass(hwnd);
                win32_native::hide_overlay_click_through(hwnd);
            }
            let _ = ov.hide();
        }

        // Build system tray icon + menu
        self.setup_tray(&app);

        // Register Ctrl+Shift+B global shortcut
        let _ = app.global_shortcut().register("CommandOrControl+Shift+B");

        // Ensure Windows Run key stays synced whenever Start on Login is enabled
        // (skip dev target/debug or target/release paths and never override explicit manual OFF).
        #[cfg(all(windows, not(test)))]
        if self.config.start_on_login {
            if let Ok(exe) = std::env::current_exe() {
                if !crate::config::is_dev_build_exe_path(&exe) {
                    let _ = win32_native::set_start_on_login(true, &exe.to_string_lossy());
                    if !self.config.start_on_login_configured {
                        save_user_preference(
                            &self.config.config_path,
                            StoredConfig {
                                start_on_login: Some(true),
                                ..Default::default()
                            },
                        );
                    }
                }
            }
        }

        self.start_common_services(event_rx);

        #[cfg(target_os = "linux")]
        if !std::env::args().any(|a| a == "--background") {
            let c_show = self.clone();
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_millis(120)).await;
                c_show.show_popover();
            });
        }
    }

    #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
    pub fn start_daemon(
        self: &Arc<Self>,
        event_rx: mpsc::UnboundedReceiver<ReceiverEvent>,
        start_background: bool,
    ) {
        let rt = tokio::runtime::Handle::current();
        let _ = DAEMON_RT.set(rt.clone());
        self.ui_bridge.set_runtime(rt);
        self.recompute_devices();
        self.ui_bridge.spawn_tray(self.clone());
        self.ui_bridge.start_ipc_server(self.clone());
        self.start_common_services(event_rx);

        if !start_background {
            let c_show = self.clone();
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_millis(80)).await;
                c_show.show_popover();
            });
        }
    }

    fn start_common_services(
        self: &Arc<Self>,
        mut event_rx: mpsc::UnboundedReceiver<ReceiverEvent>,
    ) {
        // Start dual HTTP (:3102) + HTTPS (:3112) servers
        let recv_clone = self.receiver.clone();
        spawn_bg(async move {
            if let Err(e) = start_dual_servers(recv_clone).await {
                eprintln!("[Vela] Dual server startup warning: {e}");
            }
        });

        // Start UDP :3105 discovery
        let st_guest = self.state.clone();
        let core_disc = self.clone();
        self.wireless_adb.start_if_enabled();
        spawn_bg(async move {
            let core_disc_cb = core_disc.clone();
            let handle = start_lan_discovery(
                core_disc.config.clone(),
                core_disc.tls_identity.cert_fingerprint.clone(),
                move || st_guest.read().unwrap().guest_status(),
                move |peers, active| {
                    let discovered_names: Vec<(String, String)> = peers
                        .iter()
                        .map(|p| (p.device_id.clone(), p.name.clone()))
                        .collect();
                    {
                        let mut g = core_disc_cb.state.write().unwrap();
                        g.discovery_active = active;
                        g.discovered_peers.clear();
                        for p in peers {
                            g.discovered_peers.insert(p.device_id.clone(), p);
                        }
                    }
                    for (id, name) in discovered_names {
                        core_disc_cb.sync_paired_peer_name(&id, &name);
                    }
                    core_disc_cb.recompute_devices();
                    let c = core_disc_cb.clone();
                    spawn_bg(async move {
                        c.refresh_probes().await;
                    });
                },
            );
            *core_disc.discovery.write().unwrap() = Some(handle);
        });

        // Receiver event pump
        let core_ev = self.clone();
        spawn_bg(async move {
            while let Some(ev) = event_rx.recv().await {
                core_ev.handle_receiver_event(ev).await;
            }
        });

        // Periodic prober + theme refresh every 6s (very low idle CPU)
        let core_probe = self.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(600)).await;
            core_probe.refresh_probes().await;
            let mut iv = tokio::time::interval(Duration::from_secs(6));
            loop {
                iv.tick().await;
                let dark = win32_native::is_system_dark_mode();
                let theme_changed = {
                    let mut g = core_probe.state.write().unwrap();
                    if g.is_dark_theme != dark {
                        g.is_dark_theme = dark;
                        true
                    } else {
                        false
                    }
                };
                if theme_changed {
                    core_probe.update_tray();
                    core_probe.broadcast_state();
                }
                core_probe.refresh_probes().await;
            }
        });

        // Demand-driven overlay sync wake (ensures lazy overlay spawns on outgoing transfers & tears down when cleared)
        let core_ov_sync = self.clone();
        spawn_bg(async move {
            loop {
                core_ov_sync.overlay_sync_wake.notified().await;
                core_ov_sync.sync_overlay_window();
                let is_idle = !core_ov_sync
                    .state
                    .read()
                    .unwrap()
                    .has_visible_overlay_content();
                if is_idle {
                    core_ov_sync.schedule_idle_trim();
                }
            }
        });

        // Demand-driven 10ms overlay hit-tester (sleeps with 0% CPU when idle!)
        let core_hit = self.clone();
        spawn_bg(async move {
            loop {
                let needs = core_hit.state.read().unwrap().needs_interactive_hit_test();
                if !needs {
                    core_hit.hit_test_wake.notified().await;
                    continue;
                }
                core_hit.poll_cursor_hit_test();
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        });

        // Native 0ms Win32 IDropTarget / Wayland drag probe (zero UI process spawned on non-file drags!)
        let core_probe = self.clone();
        let probe_handle = win32_native::start_native_drag_probe(move |ev| match ev {
            NativeProbeEvent::FileEnter(paths) => {
                let my_arm_gen = core_probe.arm_gen.fetch_add(1, Ordering::SeqCst) + 1;
                core_probe.bump_drop_gen();
                let (cx, cy) = primary_cursor_css_pos();
                let drag_id = now_ms().wrapping_shl(12) ^ my_arm_gen;
                let preview = build_native_drag_preview(&paths, drag_id, cx, cy);
                #[cfg(feature = "tauri-ui")]
                let first_thumb_target = if preview.ext != "DIR" {
                    paths.first().cloned().map(|p| (p, preview.ext.clone(), preview.is_image))
                } else {
                    None
                };
                if !paths.is_empty() {
                    core_probe.set_cached_drag_paths(paths);
                }
                {
                    let mut g = core_probe.state.write().unwrap();
                    g.native_drag_preview = Some(preview.clone());
                }
                #[cfg(windows)]
                {
                    // Expand probe and open portal immediately on FileEnter before thumbnail work
                    // so WebView2 starts rendering on millisecond 0 while cursor is still rising.
                    core_probe.expand_and_raise_portal_probe();
                    let core_open = core_probe.clone();
                    spawn_bg(async move {
                        if core_open.arm_gen.load(Ordering::SeqCst) == my_arm_gen {
                            core_open.open_portal(true);
                        }
                    });
                }
                #[cfg(feature = "tauri-ui")]
                if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                    let _ = app.emit_to("overlay", "vela:native-drag-preview", &preview);
                }
                #[cfg(feature = "tauri-ui")]
                if let Some((thumb_path, thumb_ext, is_img)) = first_thumb_target {
                    if supports_shell_drag_thumb(&thumb_ext) {
                        let core_thumb = core_probe.clone();
                        spawn_bg(async move {
                            let thumb_url = tokio::task::spawn_blocking(move || {
                                win32_native::extract_shell_thumbnail_jpeg(&thumb_path, 256)
                                    .or_else(|| {
                                        if is_img {
                                            generate_drag_thumb_data_url(&thumb_path)
                                        } else {
                                            None
                                        }
                                    })
                            })
                            .await
                            .ok()
                            .flatten();
                            if let Some(url) = thumb_url {
                                let updated = {
                                    let mut g = core_thumb.state.write().unwrap();
                                    if let Some(ref mut cur) = g.native_drag_preview {
                                        if cur.id == drag_id {
                                            cur.preview_data_url = Some(url);
                                            Some(cur.clone())
                                        } else {
                                            None
                                        }
                                    } else {
                                        None
                                    }
                                };
                                if let Some(up) = updated {
                                    if let Some(app) = core_thumb.app_handle.read().unwrap().as_ref() {
                                        let _ = app.emit_to("overlay", "vela:native-drag-preview", &up);
                                    }
                                }
                            }
                        });
                    }
                }
                #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
                {
                    let _ = my_arm_gen;
                    core_probe.open_portal(true);
                    let handoff = core_probe.clone();
                    spawn_bg(async move {
                        for _ in 0..48 {
                            if handoff.ui_bridge.is_ui_connected() {
                                break;
                            }
                            tokio::time::sleep(Duration::from_millis(25)).await;
                        }
                        tokio::time::sleep(Duration::from_millis(120)).await;
                        let still_portal =
                            handoff.state.read().unwrap().overlay_mode == OverlayMode::Portal;
                        if still_portal {
                            handoff.hide_native_probe();
                        }
                    });
                }
                #[cfg(not(any(windows, all(target_os = "linux", feature = "linux-daemon"))))]
                {
                    let _ = my_arm_gen;
                    core_probe.open_portal(true);
                    let handoff = core_probe.clone();
                    spawn_bg(async move {
                        tokio::time::sleep(Duration::from_millis(140)).await;
                        handoff.hide_native_probe();
                    });
                }
            }
            NativeProbeEvent::DragOver(screen_x, screen_y) => {
                let mon = win32_native::primary_monitor_bounds();
                let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
                let client_x = ((screen_x - mon.x) as f64 / scale).round();
                let client_y = ((screen_y - mon.y) as f64 / scale).round();
                {
                    let mut g = core_probe.state.write().unwrap();
                    if let Some(ref mut prev) = g.native_drag_preview {
                        prev.x = client_x;
                        prev.y = client_y;
                    }
                }
                #[cfg(feature = "tauri-ui")]
                if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                    let _ = app.emit_to(
                        "overlay",
                        "vela:native-drag-move",
                        serde_json::json!({ "x": client_x, "y": client_y }),
                    );
                    let _ = app.emit_to(
                        "overlay",
                        "vela:portal-drag-over",
                        serde_json::json!({ "clientX": client_x, "clientY": client_y }),
                    );
                }
                #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
                let _ = (client_x, client_y, &core_probe);
            }
            NativeProbeEvent::FileDrop(paths) => {
                let my_drop_gen = core_probe.bump_drop_gen();
                core_probe.arm_gen.fetch_add(1, Ordering::SeqCst);
                let resolved = if paths.is_empty() {
                    core_probe.get_cached_drag_paths()
                } else {
                    paths
                };
                core_probe.hide_native_probe();
                core_probe.set_cached_drag_paths(Vec::new());
                let (drop_x, drop_y) = primary_cursor_css_pos();
                let (last_preview, has_target) = {
                    let mut g = core_probe.state.write().unwrap();
                    (g.native_drag_preview.take(), !g.paired_map.is_empty())
                };
                let inside_commit = drop_y <= NATIVE_DROP_COMMIT_MAX_Y;
                if inside_commit && !resolved.is_empty() && has_target {
                    let mut drop_preview = last_preview
                        .unwrap_or_else(|| build_native_drag_preview(&resolved, now_ms(), drop_x, drop_y));
                    drop_preview.x = drop_x;
                    drop_preview.y = drop_y;
                    #[cfg(feature = "tauri-ui")]
                    if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                        let _ = app.emit_to("overlay", "vela:native-drag-drop", &drop_preview);
                    }
                    core_probe.send_dropped_files_direct(resolved);
                    // Let WebGL2 Genie ingestion play smoothly (hoverP -> 1.0 + exhale); safety fallback closes portal
                    let core_close = core_probe.clone();
                    spawn_bg(async move {
                        tokio::time::sleep(Duration::from_millis(1650)).await;
                        if core_close.drop_gen.load(Ordering::SeqCst) == my_drop_gen {
                            let still_portal =
                                core_close.state.read().unwrap().overlay_mode == OverlayMode::Portal;
                            if still_portal {
                                core_close.close_portal();
                            }
                        }
                    });
                } else {
                    #[cfg(feature = "tauri-ui")]
                    if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                        let _ = app.emit_to("overlay", "vela:native-drag-leave", serde_json::json!({}));
                    }
                    core_probe.close_portal();
                }
            }
            NativeProbeEvent::NotFiles => {
                core_probe.bump_drop_gen();
                core_probe.arm_gen.fetch_add(1, Ordering::SeqCst);
                #[cfg(not(target_os = "linux"))]
                core_probe.hide_native_probe();
                {
                    let mut g = core_probe.state.write().unwrap();
                    g.drag_armed = false;
                    g.last_overlay_clickable = false;
                    g.native_drag_preview = None;
                }
                #[cfg(feature = "tauri-ui")]
                if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                    let _ = app.emit_to("overlay", "vela:native-drag-leave", serde_json::json!({}));
                }
            }
            NativeProbeEvent::Leave => {
                let leave_gen = core_probe.bump_drop_gen();
                core_probe.arm_gen.fetch_add(1, Ordering::SeqCst);
                #[cfg(not(target_os = "linux"))]
                core_probe.hide_native_probe();
                let portal_by_drag = {
                    let mut g = core_probe.state.write().unwrap();
                    g.drag_armed = false;
                    g.native_drag_preview = None;
                    if g.overlay_mode != OverlayMode::Portal {
                        g.last_overlay_clickable = false;
                    }
                    g.overlay_mode == OverlayMode::Portal && g.portal_opened_by_drag
                };
                #[cfg(feature = "tauri-ui")]
                if let Some(app) = core_probe.app_handle.read().unwrap().as_ref() {
                    let _ = app.emit_to("overlay", "vela:native-drag-leave", serde_json::json!({}));
                }
                if portal_by_drag {
                    let core_leave = core_probe.clone();
                    spawn_bg(async move {
                        run_drag_end_grace_after(core_leave, leave_gen, 220).await;
                    });
                }
            }
        });
        *self.native_probe.write().unwrap() = Some(probe_handle);

        // Drag-edge background watcher
        let core_drag = self.clone();
        let drag_handle = win32_native::start_drag_edge_watcher(move |ev| match ev {
            DragEdgeEvent::Arm => {
                core_drag.bump_drop_gen();
                core_drag.arm_drag_probe();
            }
            DragEdgeEvent::Leave => {
                core_drag.bump_drop_gen();
                core_drag.disarm_drag_probe();
                let should_close = {
                    let g = core_drag.state.read().unwrap();
                    g.overlay_mode == OverlayMode::Portal && g.portal_opened_by_drag
                };
                if should_close {
                    core_drag.close_portal();
                }
            }
            DragEdgeEvent::End => {
                // 220ms grace window so Windows OLE IDropTarget::Drop / WebView2 DragDrop(Drop)
                // can deliver file paths cleanly after VK_LBUTTON release.
                let end_gen = core_drag.bump_drop_gen();
                let core_end = core_drag.clone();
                spawn_bg(async move {
                    run_drag_end_grace_after(core_end, end_gen, DRAG_END_GRACE_MS).await;
                });
            }
        });
        *self.drag_watcher.write().unwrap() = Some(drag_handle);

        // Clipboard watcher (passive sync)
        if let Some(txt) = win32_native::read_clipboard_text() {
            if !txt.is_empty() {
                self.state.write().unwrap().last_observed_clip_hash = sha256_hex(txt.as_bytes());
            }
        }
        let core_clip = self.clone();
        let clip_handle = win32_native::start_clipboard_watcher(move |_seq| {
            let c = core_clip.clone();
            spawn_bg(async move {
                c.handle_local_clipboard_change().await;
            });
        });
        *self.clip_watcher.write().unwrap() = Some(clip_handle);

        // BLE proximity service
        self.start_ble_if_enabled();

        // Schedule initial idle working-set trim 3s after boot
        self.schedule_idle_trim();

        // Passive background update check (12s after startup, then 6h passive wake checking 24h elapsed)
        let core_upd = self.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_secs(12)).await;
            let _ = core_upd.check_for_updates(false).await;
            let mut iv = tokio::time::interval(Duration::from_secs(6 * 3600));
            iv.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            iv.tick().await;
            loop {
                iv.tick().await;
                let _ = core_upd.check_for_updates(false).await;
            }
        });
    }

    pub fn shutdown(&self) {
        if let Some(h) = self.drag_watcher.write().unwrap().take() {
            h.stop();
        }
        if let Some(p) = self.native_probe.write().unwrap().take() {
            p.stop();
        }
        if let Some(h) = self.clip_watcher.write().unwrap().take() {
            h.stop();
        }
        if let Some(b) = self.ble_service.write().unwrap().take() {
            b.stop();
        }
        let _ = self.phone_mirror.stop_session();
        self.universal_control.teardown_runtime();
        let _ = self.remote_desktop.stop_session(None, None);
        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(ov) = app.get_webview_window("overlay") {
                if let Some(hwnd) = window_hwnd(&ov) {
                    win32_native::remove_overlay_noactivate_subclass(hwnd);
                }
            }
            let _ = app.global_shortcut().unregister_all();
        }
    }

    pub fn shutdown_and_exit(&self) {
        self.shutdown();
        #[cfg(feature = "tauri-ui")]
        {
            let maybe_app = self.app_handle.read().unwrap().as_ref().cloned();
            if let Some(app) = maybe_app {
                std::thread::spawn(|| {
                    std::thread::sleep(Duration::from_millis(200));
                    std::process::exit(0);
                });
                app.exit(0);
                return;
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            self.ui_bridge.quit_notify.notify_waiters();
            return;
        }
        #[cfg(not(all(target_os = "linux", feature = "linux-daemon")))]
        std::process::exit(0);
    }

    #[cfg(feature = "tauri-ui")]
    fn setup_tray(self: &Arc<Self>, app: &tauri::AppHandle) {
        let dark = self.state.read().unwrap().is_dark_theme;
        let rgba = render_tray_rgba(32, true, dark);
        let icon = TauriImage::new_owned(rgba, 32, 32);
        let menu = self.build_tray_menu(app);

        let core_click = self.clone();
        let core_menu = self.clone();
        let mut builder = TrayIconBuilder::with_id("vela-tray")
            .icon(icon)
            .tooltip("Vela")
            .show_menu_on_left_click(false)
            .on_tray_icon_event(move |_tray, ev| {
                if let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                } = ev
                {
                    core_click.toggle_popover();
                }
            })
            .on_menu_event(move |app, ev| {
                match ev.id().as_ref() {
                    "open_portal" => core_menu.open_portal(false),
                    "open_popover" => core_menu.show_popover(),
                    "scan_nearby" => core_menu.refresh_discovery(),
                    "auto_clip" => {
                        let cur = core_menu.state.read().unwrap().auto_clipboard_sync;
                        core_menu.set_auto_clipboard_sync(!cur);
                    }
                    "auto_open" => {
                        let cur = core_menu.state.read().unwrap().auto_open_received;
                        core_menu.set_auto_open_received(!cur);
                    }
                    "sort_cat" => {
                        let cur = core_menu.state.read().unwrap().sort_by_category;
                        core_menu.set_sort_by_category(!cur);
                    }
                    "ble_prox" => {
                        let cur = core_menu.state.read().unwrap().ble_proximity_enabled;
                        core_menu.set_ble_proximity_enabled(!cur);
                    }
                    "start_login" => {
                        let cur = core_menu.state.read().unwrap().start_on_login;
                        core_menu.set_start_on_login(!cur);
                    }
                    "open_drop" => {
                        let dir = core_menu.current_drop_dir();
                        let _ = std::fs::create_dir_all(&dir);
                        let _ = win32_native::open_path(&dir.to_string_lossy());
                    }
                    "quit" => {
                        core_menu.shutdown();
                        app.exit(0);
                    }
                    _ => {}
                }
            });

        if let Ok(m) = menu {
            builder = builder.menu(&m);
        }
        if let Ok(tray) = builder.build(app) {
            *self.tray_icon.write().unwrap() = Some(tray);
        }
    }

    #[cfg(feature = "tauri-ui")]
    fn build_tray_menu(&self, app: &tauri::AppHandle) -> tauri::Result<Menu<tauri::Wry>> {
        let (status_label, auto_clip, auto_open, sort_cat, ble_en, start_login) = {
            let g = self.state.read().unwrap();
            let paired_online = g
                .enriched_devices
                .iter()
                .filter(|d| {
                    d.device.paired.unwrap_or(false)
                        && d.device.online
                        && d.device.device_id != self.config.device_id
                })
                .count();
            let nearby_unpaired = g
                .enriched_devices
                .iter()
                .filter(|d| {
                    !d.device.paired.unwrap_or(false)
                        && d.device.online
                        && d.device.device_id != self.config.device_id
                })
                .count();
            let lbl = if paired_online > 0 {
                format!("LAN Ready · {paired_online} paired online")
            } else if nearby_unpaired > 0 {
                format!("LAN Discovery · {nearby_unpaired} nearby (unpaired)")
            } else {
                "LAN Discovery Active · Waiting for devices".to_string()
            };
            (
                lbl,
                g.auto_clipboard_sync,
                g.auto_open_received,
                g.sort_by_category,
                g.ble_proximity_enabled,
                g.start_on_login,
            )
        };

        let status = MenuItem::with_id(app, "status", status_label, false, None::<&str>)?;
        let sep1 = PredefinedMenuItem::separator(app)?;
        let open_portal = MenuItem::with_id(app, "open_portal", "Open Top Portal (Ctrl+Shift+B)", true, None::<&str>)?;
        let open_popover = MenuItem::with_id(app, "open_popover", "Vela Panel & Pairing", true, None::<&str>)?;
        let scan = MenuItem::with_id(app, "scan_nearby", "Scan Nearby Devices", true, None::<&str>)?;
        let sep2 = PredefinedMenuItem::separator(app)?;
        let c_clip = CheckMenuItem::with_id(app, "auto_clip", "Auto Clipboard Sync", true, auto_clip, None::<&str>)?;
        let c_open = CheckMenuItem::with_id(app, "auto_open", "Auto-Open Saved Folder", true, auto_open, None::<&str>)?;
        let c_sort = CheckMenuItem::with_id(app, "sort_cat", "Auto-Sort by File Category", true, sort_cat, None::<&str>)?;
        let c_ble = CheckMenuItem::with_id(app, "ble_prox", "BLE Proximity", true, ble_en, None::<&str>)?;
        let c_login = CheckMenuItem::with_id(app, "start_login", "Start on Windows Login", true, start_login, None::<&str>)?;
        let open_drop = MenuItem::with_id(app, "open_drop", "Open Downloads Folder", true, None::<&str>)?;
        let sep3 = PredefinedMenuItem::separator(app)?;
        let quit = MenuItem::with_id(app, "quit", "Quit Vela", true, None::<&str>)?;

        Menu::with_items(
            app,
            &[
                &status,
                &sep1,
                &open_portal,
                &open_popover,
                &scan,
                &sep2,
                &c_clip,
                &c_open,
                &c_sort,
                &c_ble,
                &c_login,
                &open_drop,
                &sep3,
                &quit,
            ],
        )
    }

    pub fn update_tray(&self) {
        #[cfg(feature = "tauri-ui")]
        {
            let Some(app) = self.app_handle.read().unwrap().clone() else {
                return;
            };
            let Some(tray) = self.tray_icon.read().unwrap().clone() else {
                return;
            };
            if let Ok(menu) = self.build_tray_menu(&app) {
                let _ = tray.set_menu(Some(menu));
            }
            let (connected, dark) = {
                let g = self.state.read().unwrap();
                let paired_online = g.enriched_devices.iter().any(|d| {
                    d.device.paired.unwrap_or(false)
                        && d.device.online
                        && d.device.device_id != self.config.device_id
                });
                (paired_online || g.discovery_active, g.is_dark_theme)
            };
            let rgba = render_tray_rgba(32, connected, dark);
            let _ = tray.set_icon(Some(TauriImage::new_owned(rgba, 32, 32)));
        }
    }

    pub fn get_snapshot(&self) -> DesktopStateSnapshot {
        self.state.read().unwrap().build_snapshot()
    }

    pub fn broadcast_state(&self) {
        let (snap, is_idle) = {
            let g = self.state.read().unwrap();
            (g.build_snapshot(), !g.has_visible_overlay_content())
        };
        if !is_idle {
            self.cancel_idle_teardown();
        }
        #[cfg(feature = "tauri-ui")]
        emit_state_slot(&self.app_handle, &snap);
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        emit_state_slot(&self.ui_bridge, &snap);
        if is_idle {
            self.schedule_idle_trim();
        }
    }

    fn cancel_idle_teardown(&self) {
        self.idle_teardown_armed.store(false, Ordering::SeqCst);
        self.idle_trim_gen.fetch_add(1, Ordering::SeqCst);
    }

    pub fn schedule_idle_trim(&self) {
        #[cfg(feature = "tauri-ui")]
        let slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let slot = self.ui_bridge.clone();
        schedule_idle_teardown(
            self.idle_trim_gen.clone(),
            self.idle_teardown_armed.clone(),
            self.state.clone(),
            slot,
        );
    }

    pub fn set_dialog_open(&self, open: bool) {
        self.state.write().unwrap().dialog_open = open;
    }

    pub fn is_dialog_open(&self) -> bool {
        self.state.read().unwrap().dialog_open
    }

    pub fn find_device(&self, device_id: &str) -> Option<DeviceRecord> {
        let g = self.state.read().unwrap();
        g.enriched_devices
            .iter()
            .find(|d| d.device.device_id == device_id)
            .map(|d| d.device.clone())
    }

    fn merge_raw_devices(&self) -> Vec<DeviceRecord> {
        let g = self.state.read().unwrap();
        let mut by_id: HashMap<String, DeviceRecord> = HashMap::new();

        for p in g.paired_map.values() {
            by_id.insert(
                p.device_id.clone(),
                DeviceRecord {
                    device_id: p.device_id.clone(),
                    name: p.name.clone(),
                    kind: p.kind,
                    online: false,
                    paired: Some(true),
                    always_on: Some(false),
                    lan_ip: p.lan_ip.clone(),
                    tailscale_ip: p.tailscale_ip.clone(),
                    http_port: p.http_port,
                    https_port: p.https_port,
                    cert_fingerprint: p.cert_fingerprint.clone(),
                    guest_mode: Some(false),
                    guest_expires_in_sec: None,
                    rtt_ms: None,
                    last_seen: p.paired_at,
                    accent_color: p.accent_color.clone(),
                },
            );
        }

        for disc in g.discovered_peers.values() {
            if disc.device_id == self.config.device_id {
                continue;
            }
            if let Some(existing) = by_id.get_mut(&disc.device_id) {
                existing.online = true;
                existing.name = disc.name.clone();
                if !disc.lan_ip.is_empty() {
                    existing.lan_ip = disc.lan_ip.clone();
                }
                if !disc.tailscale_ip.is_empty() {
                    existing.tailscale_ip = disc.tailscale_ip.clone();
                }
                existing.http_port = disc.http_port;
                if disc.https_port.is_some() {
                    existing.https_port = disc.https_port;
                }
                if disc.cert_fingerprint.is_some() && existing.cert_fingerprint.is_none() {
                    existing.cert_fingerprint = disc.cert_fingerprint.clone();
                }
                existing.guest_mode = disc.guest_mode;
                existing.guest_expires_in_sec = disc.guest_expires_in_sec;
                existing.last_seen = disc.last_seen;
            } else {
                let mut d = disc.clone();
                d.paired = Some(false);
                by_id.insert(d.device_id.clone(), d);
            }
        }

        let mut list: Vec<DeviceRecord> = by_id.into_values().collect();
        list.sort_by(|a, b| {
            let ap = a.paired.unwrap_or(false);
            let bp = b.paired.unwrap_or(false);
            bp.cmp(&ap)
                .then_with(|| b.online.cmp(&a.online))
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        });
        list
    }

    pub(crate) fn sync_paired_peer_name(&self, device_id: &str, live_name: &str) -> bool {
        let trimmed = live_name.trim();
        if device_id.is_empty() || trimmed.is_empty() || trimmed == device_id {
            return false;
        }
        let clean: String = trimmed.chars().take(48).collect();
        let list_to_save: Option<Vec<PairedDeviceRecord>> = {
            let mut g = self.state.write().unwrap();
            if let Some(p) = g.paired_map.get_mut(device_id) {
                if p.name != clean {
                    p.name = clean;
                    Some(g.paired_map.values().cloned().collect())
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some(list) = list_to_save {
            save_paired_devices(&self.config.paired_path, &list);
            return true;
        }
        false
    }

    pub fn recompute_devices(&self) {
        let raw = self.merge_raw_devices();
        let enriched = self.prober.enrich_cached(raw, &self.config.device_id);
        {
            let mut g = self.state.write().unwrap();
            let (live_lan, live_ts) = detect_local_ips();
            if !live_lan.is_empty() {
                g.self_device.lan_ip = live_lan;
            }
            if !live_ts.is_empty() {
                g.self_device.tailscale_ip = live_ts;
            }
            g.enriched_devices = enriched;
            let active_valid = g
                .active_target_id
                .as_ref()
                .map(|id| g.paired_map.contains_key(id))
                .unwrap_or(false);
            if !active_valid {
                g.active_target_id = g
                    .enriched_devices
                    .iter()
                    .find(|d| d.device.paired.unwrap_or(false) && d.device.online)
                    .or_else(|| {
                        g.enriched_devices
                            .iter()
                            .find(|d| d.device.paired.unwrap_or(false))
                    })
                    .map(|d| d.device.device_id.clone());
            }
        }
        self.sync_wireless_adb_phone_ips();
        self.update_tray();
        self.broadcast_state();
    }

    fn sync_wireless_adb_phone_ips(&self) {
        let (phone_ips, any_online_phone) = {
            let g = self.state.read().unwrap();
            let mut ips = Vec::new();
            let mut online_phone = false;
            for d in &g.enriched_devices {
                if d.device.paired.unwrap_or(false) && d.device.kind == DeviceKind::Phone {
                    if d.device.online {
                        online_phone = true;
                    }
                    if !d.device.lan_ip.trim().is_empty() {
                        ips.push(d.device.lan_ip.trim().to_string());
                    }
                    if !d.device.tailscale_ip.trim().is_empty() {
                        ips.push(d.device.tailscale_ip.trim().to_string());
                    }
                }
            }
            (ips, online_phone)
        };
        self.wireless_adb.set_known_phone_ips(phone_ips);
        if any_online_phone && self.wireless_adb.is_enabled() {
            let adb_snap = self.wireless_adb.snapshot();
            if adb_snap.auto_connect && adb_snap.connected_devices.is_empty() {
                static LAST_ANDROID_ADB_NUDGE_MS: AtomicU64 = AtomicU64::new(0);
                let now = now_ms();
                let prev = LAST_ANDROID_ADB_NUDGE_MS.load(Ordering::Relaxed);
                if now.saturating_sub(prev) >= 25_000
                    && LAST_ANDROID_ADB_NUDGE_MS
                        .compare_exchange(prev, now, Ordering::SeqCst, Ordering::Relaxed)
                        .is_ok()
                {
                    self.request_android_wireless_adb_discovery("connect", 8_000);
                }
            }
        }
    }

    pub async fn refresh_probes(&self) {
        let raw = self.merge_raw_devices();
        let enriched = self
            .prober
            .probe_devices(raw, &self.config.device_id)
            .await;

        // Smooth TLS cert upgrade for any online paired peer missing cert_fingerprint
        let need_upgrade: Vec<(String, String, u16, String)> = {
            let g = self.state.read().unwrap();
            enriched
                .iter()
                .filter(|d| d.device.paired.unwrap_or(false) && d.device.online)
                .filter_map(|d| {
                    let p = g.paired_map.get(&d.device.device_id)?;
                    if p.cert_fingerprint
                        .as_deref()
                        .map(|s| !s.is_empty())
                        .unwrap_or(false)
                    {
                        return None;
                    }
                    let host = if d.route == PeerRoute::Lan && !d.device.lan_ip.is_empty() {
                        d.device.lan_ip.clone()
                    } else {
                        d.device.tailscale_ip.clone()
                    };
                    if host.is_empty() {
                        return None;
                    }
                    Some((
                        p.device_id.clone(),
                        host,
                        d.device.http_port,
                        p.shared_secret.clone(),
                    ))
                })
                .collect()
        };

        for (id, host, port, secret) in need_upgrade {
            if let Some(cert) =
                fetch_auth_cert(&host, port, &self.config.device_id, &secret, 1800).await
            {
                let fp = normalize_cert_fingerprint(Some(&cert.cert_fingerprint));
                if !fp.is_empty() && cert.https_port > 0 {
                    let mut g = self.state.write().unwrap();
                    if let Some(p) = g.paired_map.get_mut(&id) {
                        p.https_port = Some(cert.https_port);
                        p.cert_fingerprint = Some(fp);
                        let list: Vec<_> = g.paired_map.values().cloned().collect();
                        save_paired_devices(&self.config.paired_path, &list);
                    }
                }
            }
        }

        {
            let mut g = self.state.write().unwrap();
            g.enriched_devices = enriched;
        }
        self.update_tray();
        self.broadcast_state();
    }

    pub fn refresh_discovery(self: &Arc<Self>) {
        self.prober.clear_cache();
        if let Some(ref disc) = *self.discovery.read().unwrap() {
            disc.scan_now();
        }
        let c = self.clone();
        spawn_bg(async move {
            c.refresh_probes().await;
        });
    }

    // ==================== OVERLAY & POPOVER WINDOW LIFECYCLE ====================

    pub fn get_cached_drag_paths(&self) -> Vec<String> {
        self.state.read().unwrap().cached_drag_paths.clone()
    }

    pub fn set_cached_drag_paths(&self, paths: Vec<String>) {
        self.state.write().unwrap().cached_drag_paths = paths;
    }

    pub fn hide_native_probe(&self) {
        if let Some(ref p) = *self.native_probe.read().unwrap() {
            p.hide();
        }
    }

    pub(crate) fn bump_drop_gen(&self) -> u64 {
        self.drop_gen.fetch_add(1, Ordering::SeqCst) + 1
    }

    fn native_probe_hwnd(&self) -> isize {
        self.native_probe
            .read()
            .unwrap()
            .as_ref()
            .map(|p| p.hwnd_raw())
            .unwrap_or(0)
    }

    pub(crate) fn portal_probe_rect(mon: win32_native::ScreenBounds) -> (i32, i32, i32, i32) {
        let min_w = scaled_px(PORTAL_PROBE_WIDTH, mon);
        let band_w = (mon.width as f64 * 0.70).round() as i32;
        let probe_w = min_w.max(band_w).min(mon.width.max(1));
        let probe_x = mon.x + ((mon.width - probe_w) / 2).max(0);
        let probe_h = scaled_px(PORTAL_PROBE_HEIGHT, mon).min(mon.height.max(1));
        (probe_x, mon.y, probe_w, probe_h)
    }

    pub fn expand_and_raise_portal_probe(&self) {
        let mon = win32_native::primary_monitor_bounds();
        let (probe_x, probe_y, probe_w, probe_h) = Self::portal_probe_rect(mon);
        if let Some(ref probe) = *self.native_probe.read().unwrap() {
            probe.show(probe_x, probe_y, probe_w, probe_h);
        }
    }

    /// Completes drag cleanup ONLY if no drop or new drag bumped `drop_gen` during the grace window.
    pub(crate) fn finish_drag_end_if_unclaimed(&self, expected_gen: u64) -> bool {
        if self.drop_gen.load(Ordering::SeqCst) != expected_gen {
            return false;
        }
        self.hide_native_probe();
        self.disarm_drag_probe();
        let should_close = {
            let mut g = self.state.write().unwrap();
            g.cached_drag_paths.clear();
            g.overlay_mode == OverlayMode::Portal && g.portal_opened_by_drag
        };
        if should_close {
            self.close_portal();
        }
        #[cfg(target_os = "linux")]
        if !self.state.read().unwrap().has_visible_overlay_content() {
            if let Some(ref probe) = *self.native_probe.read().unwrap() {
                probe.show(0, 0, 0, 0);
            }
        }
        true
    }

    /// 800ms dedupe guard preventing double-sends across native probe Drop, WebView2 Drop, and JS `vela_send_files`.
    pub fn claim_drop_send(&self, paths: &[String]) -> bool {
        let now = now_ms();
        let mut g = self.state.write().unwrap();
        if let Some((ts, ref prev)) = g.last_drop_dedupe {
            if now.saturating_sub(ts) < 800 && prev.as_slice() == paths {
                return false;
            }
        }
        g.last_drop_dedupe = Some((now, paths.to_vec()));
        true
    }

    fn is_drop_unclaimed(&self, paths: &[String]) -> bool {
        let now = now_ms();
        let g = self.state.read().unwrap();
        if let Some((ts, ref prev)) = g.last_drop_dedupe {
            if now.saturating_sub(ts) < 800 && prev.as_slice() == paths {
                return false;
            }
        }
        true
    }

    pub(crate) fn send_dropped_files_direct(self: &Arc<Self>, paths: Vec<String>) {
        let valid: Vec<String> = paths
            .into_iter()
            .filter(|p| !p.is_empty() && Path::new(p).exists())
            .collect();
        if valid.is_empty() || !self.claim_drop_send(&valid) {
            return;
        }
        let target = {
            let g = self.state.read().unwrap();
            let active_id = g.active_target_id.clone();
            active_id
                .and_then(|id| {
                    g.enriched_devices
                        .iter()
                        .find(|d| d.device.device_id == id && d.device.paired.unwrap_or(false))
                        .map(|d| d.device.clone())
                })
                .or_else(|| {
                    g.enriched_devices
                        .iter()
                        .find(|d| d.device.paired.unwrap_or(false) && d.device.online)
                        .or_else(|| {
                            g.enriched_devices
                                .iter()
                                .find(|d| d.device.paired.unwrap_or(false))
                        })
                        .map(|d| d.device.clone())
                })
        };
        if let Some(t) = target {
            let sender = self.sender.clone();
            spawn_bg(async move {
                let _ = sender.send_batch(&t, &valid).await;
            });
        }
    }

    #[cfg(feature = "tauri-ui")]
    /// Lazily spawns the Overlay WebView2 window ONLY when needed (0 WebView2 processes at idle!).
    /// Returns `(window, was_cold_created)`.
    fn ensure_overlay_window(&self) -> Option<(WebviewWindow, bool)> {
        self.cancel_idle_teardown();
        let app = self.app_handle.read().unwrap().clone()?;
        if let Some(existing) = app.get_webview_window("overlay") {
            return Some((existing, false));
        }

        let mon = win32_native::primary_monitor_bounds();
        let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
        let logical_x = mon.x as f64 / scale;
        let logical_y = mon.y as f64 / scale;
        let logical_w = (mon.width as f64 / scale).max(320.0);

        let win = WebviewWindowBuilder::new(
            &app,
            "overlay",
            WebviewUrl::App("index.html#overlay".into()),
        )
        .title("Vela Overlay")
        .inner_size(logical_w, OVERLAY_HEIGHT as f64)
        .position(logical_x, logical_y)
        .transparent(true)
        .decorations(false)
        .always_on_top(true)
        .skip_taskbar(true)
        .shadow(false)
        .resizable(false)
        .visible(false)
        .focused(false)
        .build()
        .ok()?;

        if let Some(hwnd) = window_hwnd(&win) {
            win32_native::install_overlay_noactivate_subclass(hwnd);
        }
        #[cfg(target_os = "linux")]
        crate::linux_native::setup_linux_overlay_window(&win);

        // Authoritative Rust-side WindowEvent::DragDrop handler (zero JS listener race!)
        if let Some(core_arc) = app.try_state::<Arc<VelaCore>>().map(|s| s.inner().clone()) {
            win.on_window_event(move |ev| {
                if let tauri::WindowEvent::DragDrop(dde) = ev {
                    match dde {
                        tauri::DragDropEvent::Enter { paths, .. } => {
                            let str_paths: Vec<String> = paths
                                .iter()
                                .map(|p| p.to_string_lossy().into_owned())
                                .filter(|s| !s.is_empty())
                                .collect();
                            if !str_paths.is_empty() {
                                core_arc.bump_drop_gen();
                                core_arc.set_cached_drag_paths(str_paths);
                                let (already_portal, by_drag) = {
                                    let g = core_arc.state.read().unwrap();
                                    (g.overlay_mode == OverlayMode::Portal, g.portal_opened_by_drag)
                                };
                                if !by_drag {
                                    core_arc.hide_native_probe();
                                }
                                if !already_portal {
                                    core_arc.open_portal(true);
                                }
                            }
                        }
                        tauri::DragDropEvent::Drop { paths, .. } => {
                            core_arc.bump_drop_gen();
                            core_arc.hide_native_probe();
                            let mut str_paths: Vec<String> = paths
                                .iter()
                                .map(|p| p.to_string_lossy().into_owned())
                                .filter(|s| !s.is_empty())
                                .collect();
                            if str_paths.is_empty() {
                                str_paths = core_arc.get_cached_drag_paths();
                            }
                            if !str_paths.is_empty() {
                                core_arc.set_cached_drag_paths(str_paths.clone());
                                let c_fb = core_arc.clone();
                                tauri::async_runtime::spawn(async move {
                                    tokio::time::sleep(Duration::from_millis(450)).await;
                                    if c_fb.is_drop_unclaimed(&str_paths) {
                                        c_fb.send_dropped_files_direct(str_paths);
                                        c_fb.close_portal();
                                    }
                                });
                            }
                        }
                        tauri::DragDropEvent::Leave => {
                            let is_portal = core_arc.state.read().unwrap().overlay_mode
                                == OverlayMode::Portal;
                            if !is_portal {
                                core_arc.set_cached_drag_paths(Vec::new());
                            }
                        }
                        _ => {}
                    }
                }
            });
        }

        // Emit catch-up state pulses after cold spawn so React never misses initial transition
        let st_pulse = self.state.clone();
        let app_pulse = self.app_handle.clone();
        tauri::async_runtime::spawn(async move {
            for delay_ms in [35u64, 110u64, 260u64] {
                tokio::time::sleep(Duration::from_millis(delay_ms)).await;
                if let Some(a) = app_pulse.read().unwrap().as_ref() {
                    if a.get_webview_window("overlay").is_some() {
                        let snap = st_pulse.read().unwrap().build_snapshot();
                        let _ = a.emit("vela:state", &snap);
                    }
                }
            }
        });

        Some((win, true))
    }

    pub fn open_portal(&self, from_drag: bool) {
        let my_arm_gen = self.arm_gen.fetch_add(1, Ordering::SeqCst) + 1;
        self.bump_drop_gen();
        self.cancel_idle_teardown();
        {
            let mut g = self.state.write().unwrap();
            g.drag_armed = false;
            g.portal_opened_by_drag = from_drag;
            g.overlay_mode = OverlayMode::Portal;
            g.last_overlay_clickable = true;
        }
        #[cfg(feature = "tauri-ui")]
        {
            if from_drag {
                self.expand_and_raise_portal_probe();
            } else {
                self.hide_native_probe();
            }
            if let Some((ov, was_cold)) = self.ensure_overlay_window() {
                let mon = win32_native::primary_monitor_bounds();
                let scaled_h = scaled_px(OVERLAY_HEIGHT, mon);
                let _ = ov.set_ignore_cursor_events(false);
                if let Some(hwnd) = window_hwnd(&ov) {
                    if from_drag {
                        win32_native::show_overlay_noactivate_below(
                            hwnd,
                            self.native_probe_hwnd(),
                            mon.x,
                            mon.y,
                            mon.width,
                            scaled_h,
                            true,
                            false,
                        );
                        self.expand_and_raise_portal_probe();
                    } else {
                        win32_native::show_overlay_noactivate(
                            hwnd,
                            mon.x,
                            mon.y,
                            mon.width,
                            scaled_h,
                            true,
                            false,
                        );
                    }
                }
                #[cfg(target_os = "linux")]
                crate::linux_native::show_linux_overlay(&ov, &[], true);
                if from_drag && was_cold {
                    // Re-assert probe HWND_TOPMOST once WebView2 child surface finishes cold attach
                    let app_slot = self.app_handle.clone();
                    let arm_gen = self.arm_gen.clone();
                    let state = self.state.clone();
                    spawn_bg(async move {
                        tokio::time::sleep(Duration::from_millis(80)).await;
                        if arm_gen.load(Ordering::SeqCst) != my_arm_gen {
                            return;
                        }
                        let still_drag_portal = {
                            let g = state.read().unwrap();
                            g.overlay_mode == OverlayMode::Portal && g.portal_opened_by_drag
                        };
                        if still_drag_portal {
                            if let Some(app) = app_slot.read().unwrap().as_ref() {
                                if let Some(core_arc) = app.try_state::<Arc<VelaCore>>() {
                                    core_arc.expand_and_raise_portal_probe();
                                }
                            }
                        }
                    });
                }
            }
            if let Some(app) = self.app_handle.read().unwrap().as_ref() {
                if !self.escape_registered.swap(true, Ordering::SeqCst) {
                    let _ = app.global_shortcut().register("Escape");
                }
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            let _ = my_arm_gen;
            if !from_drag {
                self.hide_native_probe();
            }
            self.ui_bridge.request_sync_overlay(true, true, true, Vec::new());
        }
        self.broadcast_state();
    }

    pub fn close_portal(&self) {
        self.arm_gen.fetch_add(1, Ordering::SeqCst);
        self.bump_drop_gen();
        self.hide_native_probe();
        #[cfg(feature = "tauri-ui")]
        if self.escape_registered.swap(false, Ordering::SeqCst) {
            if let Some(app) = self.app_handle.read().unwrap().as_ref() {
                let _ = app.global_shortcut().unregister("Escape");
            }
        }
        {
            let mut g = self.state.write().unwrap();
            g.drag_armed = false;
            g.portal_opened_by_drag = false;
            g.cached_drag_paths.clear();
            g.native_drag_preview = None;
            if g.overlay_mode == OverlayMode::Portal {
                g.overlay_mode =
                    if g.active_incoming.is_some() || g.active_incoming_batch.is_some() {
                        OverlayMode::Capsule
                    } else {
                        OverlayMode::Idle
                    };
            }
            g.last_overlay_clickable = false;
        }
        self.sync_overlay_window();
        #[cfg(target_os = "linux")]
        if let Some(ref probe) = *self.native_probe.read().unwrap() {
            probe.show(0, 0, 0, 0);
        }
        self.broadcast_state();
    }

    pub fn arm_drag_probe(self: &Arc<Self>) {
        let already_portal = self.state.read().unwrap().overlay_mode == OverlayMode::Portal;
        if already_portal {
            return;
        }
        let my_gen = self.arm_gen.fetch_add(1, Ordering::SeqCst) + 1;
        {
            let mut g = self.state.write().unwrap();
            g.drag_armed = true;
            g.last_overlay_clickable = true;
        }

        // Show native 0ms Win32 IDropTarget probe HWND ONLY (0 WebView2 spawned on non-file drags!)
        let mon = win32_native::primary_monitor_bounds();
        let probe_w = (mon.width as f64 * 0.80).round() as i32;
        let probe_x = mon.x + (mon.width as f64 * 0.10).round() as i32;
        let probe_h = scaled_px(PROBE_HEIGHT, mon);
        if let Some(ref probe) = *self.native_probe.read().unwrap() {
            probe.show(probe_x, mon.y, probe_w, probe_h);
        }

        // Safety auto-disarm after 1500ms if no FileEnter arrives
        let core_arm = self.clone();
        let arm_gen = self.arm_gen.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(1500)).await;
            if arm_gen.load(Ordering::SeqCst) != my_gen {
                return;
            }
            let should_disarm = {
                let g = core_arm.state.read().unwrap();
                g.drag_armed && g.overlay_mode != OverlayMode::Portal
            };
            if should_disarm {
                {
                    let mut g = core_arm.state.write().unwrap();
                    g.drag_armed = false;
                    g.last_overlay_clickable = false;
                }
                core_arm.hide_native_probe();
            }
        });
    }

    pub fn disarm_drag_probe(&self) {
        self.arm_gen.fetch_add(1, Ordering::SeqCst);
        self.hide_native_probe();
        let was_armed = {
            let mut g = self.state.write().unwrap();
            let w = g.drag_armed;
            g.drag_armed = false;
            g.last_overlay_clickable = false;
            w
        };
        if was_armed {
            self.sync_overlay_window();
        }
    }

    pub fn confirm_file_drag(&self) {
        self.open_portal(true);
    }

    pub fn notify_portal_drop(&self) {
        self.state.write().unwrap().portal_opened_by_drag = false;
    }

    pub fn set_overlay_ignore_mouse(&self, ignore: bool) {
        let (override_click, needs_hit) = {
            let g = self.state.read().unwrap();
            (
                g.overlay_mode == OverlayMode::Portal || g.drag_armed,
                g.needs_interactive_hit_test(),
            )
        };
        if override_click {
            #[cfg(feature = "tauri-ui")]
            #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
                if let Some(ov) = app.get_webview_window("overlay") {
                    if let Some(hwnd) = window_hwnd(&ov) {
                        win32_native::configure_overlay_window_styles(hwnd, false, true);
                    }
                    #[cfg(target_os = "linux")]
                    crate::linux_native::apply_linux_overlay_input_rects(&ov, &[], true);
                }
            }
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            self.ui_bridge.request_sync_overlay(true, self.state.read().unwrap().overlay_mode == OverlayMode::Portal, true, Vec::new());
            return;
        }
        if needs_hit {
            self.poll_cursor_hit_test();
            return;
        }
        self.state.write().unwrap().last_overlay_clickable = !ignore;
        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(ov) = app.get_webview_window("overlay") {
                if let Some(hwnd) = window_hwnd(&ov) {
                    win32_native::configure_overlay_window_styles(hwnd, ignore, true);
                }
                #[cfg(target_os = "linux")]
                crate::linux_native::apply_linux_overlay_input_rects(&ov, &[], !ignore);
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            let visible = self.state.read().unwrap().has_visible_overlay_content();
            if visible {
                self.ui_bridge.request_sync_overlay(true, false, !ignore, Vec::new());
            }
        }
    }

    pub fn set_interactive_rects(&self, rects: Vec<InteractiveRect>) {
        let (needs_hit, full_interactive) = {
            let mut g = self.state.write().unwrap();
            g.interactive_rects = rects.clone();
            (
                g.needs_interactive_hit_test(),
                g.overlay_mode == OverlayMode::Portal || g.drag_armed,
            )
        };
        #[cfg(all(target_os = "linux", feature = "tauri-ui"))]
        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(ov) = app.get_webview_window("overlay") {
                crate::linux_native::apply_linux_overlay_input_rects(&ov, &rects, full_interactive);
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            let visible = self.state.read().unwrap().has_visible_overlay_content();
            if visible {
                self.ui_bridge.request_sync_overlay(
                    true,
                    self.state.read().unwrap().overlay_mode == OverlayMode::Portal,
                    full_interactive,
                    rects,
                );
            }
        }
        let _ = full_interactive;
        if needs_hit {
            self.poll_cursor_hit_test();
        }
        self.hit_test_wake.notify_one();
    }

    pub fn sync_overlay_window(&self) {
        let (mode, drag_armed, portal_by_drag, has_content, needs_hit, last_clickable) = {
            let g = self.state.read().unwrap();
            (
                g.overlay_mode,
                g.drag_armed,
                g.portal_opened_by_drag,
                g.has_visible_overlay_content(),
                g.needs_interactive_hit_test(),
                g.last_overlay_clickable,
            )
        };

        if mode == OverlayMode::Portal {
            #[cfg(feature = "tauri-ui")]
            if let Some((ov, _)) = self.ensure_overlay_window() {
                let mon = win32_native::primary_monitor_bounds();
                let scaled_h = scaled_px(OVERLAY_HEIGHT, mon);
                if let Some(hwnd) = window_hwnd(&ov) {
                    if portal_by_drag {
                        win32_native::show_overlay_noactivate_below(
                            hwnd,
                            self.native_probe_hwnd(),
                            mon.x,
                            mon.y,
                            mon.width,
                            scaled_h,
                            true,
                            false,
                        );
                        self.expand_and_raise_portal_probe();
                    } else {
                        win32_native::show_overlay_noactivate(
                            hwnd,
                            mon.x,
                            mon.y,
                            mon.width,
                            scaled_h,
                            true,
                            false,
                        );
                    }
                }
                #[cfg(target_os = "linux")]
                crate::linux_native::show_linux_overlay(&ov, &[], true);
            }
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            self.ui_bridge.request_sync_overlay(true, true, true, Vec::new());
            return;
        }

        if drag_armed {
            // Native 0ms IDropTarget probe handles armed edge without spawning WebView2
            return;
        }

        if has_content {
            let keep_clickable = last_clickable && mode != OverlayMode::Portal;
            #[cfg(feature = "tauri-ui")]
            if let Some((ov, _)) = self.ensure_overlay_window() {
                let mon = win32_native::primary_monitor_bounds();
                let scaled_h = scaled_px(OVERLAY_HEIGHT, mon);
                if let Some(hwnd) = window_hwnd(&ov) {
                    win32_native::show_overlay_noactivate(
                        hwnd,
                        mon.x,
                        mon.y,
                        mon.width,
                        scaled_h,
                        false,
                        !keep_clickable,
                    );
                }
                #[cfg(target_os = "linux")]
                {
                    let rects = self.state.read().unwrap().interactive_rects.clone();
                    crate::linux_native::show_linux_overlay(&ov, &rects, keep_clickable);
                }
            }
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            {
                let rects = self.state.read().unwrap().interactive_rects.clone();
                self.ui_bridge.request_sync_overlay(true, false, keep_clickable, rects);
            }
            if needs_hit {
                self.poll_cursor_hit_test();
                self.hit_test_wake.notify_one();
            }
        } else {
            self.state.write().unwrap().interactive_rects.clear();
            self.state.write().unwrap().last_overlay_clickable = false;
            #[cfg(feature = "tauri-ui")]
            #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
                if let Some(ov) = app.get_webview_window("overlay") {
                    if let Some(hwnd) = window_hwnd(&ov) {
                        win32_native::hide_overlay_click_through(hwnd);
                    }
                    #[cfg(target_os = "linux")]
                    crate::linux_native::hide_linux_overlay(&ov);
                    let _ = ov.hide();
                }
            }
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            self.ui_bridge.request_sync_overlay(false, false, false, Vec::new());
            #[cfg(target_os = "linux")]
            if let Some(ref probe) = *self.native_probe.read().unwrap() {
                probe.show(0, 0, 0, 0);
            }
            self.schedule_idle_trim();
        }
    }

    fn poll_cursor_hit_test(&self) {
        let Some(cursor) = win32_native::get_cursor_pos() else {
            return;
        };
        let mon = win32_native::primary_monitor_bounds();
        let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
        let cx = (cursor.x - mon.x) as f64 / scale;
        let cy = (cursor.y - mon.y) as f64 / scale;
        let logical_w = mon.width as f64 / scale;

        let (inside, prev_click, prev_over, has_incoming_card, closing) = {
            let g = self.state.read().unwrap();
            if g.overlay_mode == OverlayMode::Portal || g.drag_armed {
                return;
            }
            let mut rects: Vec<InteractiveRect> = g
                .interactive_rects
                .iter()
                .copied()
                .filter(|r| r.width >= 20.0 && r.height >= 16.0)
                .collect();
            if rects.is_empty() {
                if !g.mirrored_notifications.is_empty() {
                    rects.push(InteractiveRect {
                        x: (logical_w - 340.0).max(0.0).round(),
                        y: 14.0,
                        width: 324.0,
                        height: 180.0,
                    });
                } else {
                    rects.push(InteractiveRect {
                        x: (logical_w / 2.0 - 210.0).round(),
                        y: 68.0,
                        width: 420.0,
                        height: 180.0,
                    });
                }
            }
            if g.pending_pair
                .as_ref()
                .map(|p| p.request.direction == "incoming")
                .unwrap_or(false)
                || g.pending_guest.is_some()
            {
                rects.push(InteractiveRect {
                    x: (logical_w / 2.0 - 176.0).round(),
                    y: 74.0,
                    width: 352.0,
                    height: 156.0,
                });
            }
            if !g.incoming_closing
                && (g
                    .active_incoming
                    .as_ref()
                    .map(|i| i.status != "receiving")
                    .unwrap_or(false)
                    || g.active_incoming_batch
                        .as_ref()
                        .map(|b| b.status != "receiving")
                        .unwrap_or(false))
            {
                rects.push(InteractiveRect {
                    x: (logical_w / 2.0 - 180.0).round(),
                    y: 78.0,
                    width: 360.0,
                    height: 84.0,
                });
            }

            let pad = 14.0;
            let hit = rects.iter().any(|r| {
                cx >= r.x - pad
                    && cx <= r.x + r.width + pad
                    && cy >= r.y - pad
                    && cy <= r.y + r.height + pad
            });
            (
                hit,
                g.last_overlay_clickable,
                g.cursor_over_card,
                g.active_incoming.is_some()
                    || g.active_incoming_batch.is_some()
                    || !g.mirrored_notifications.is_empty(),
                g.incoming_closing,
            )
        };

        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(ov) = app.get_webview_window("overlay") {
                if let Some(hwnd) = window_hwnd(&ov) {
                    let live_ct = win32_native::is_overlay_click_through(hwnd);
                    if inside != prev_click || live_ct != !inside {
                        self.state.write().unwrap().last_overlay_clickable = inside;
                        // Note: Do NOT call ov.set_ignore_cursor_events() on Windows!
                        // Overlay is shown via Win32 SW_SHOWNOACTIVATE while tao's cached
                        // WindowFlags::VISIBLE stays false, so tao's apply_diff strips
                        // WS_VISIBLE and hides the entire overlay window on first hover.
                        win32_native::set_overlay_interactive_hover(hwnd, inside);
                    }
                }
            }
        } else if inside != prev_click {
            self.state.write().unwrap().last_overlay_clickable = inside;
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        if inside != prev_click {
            self.state.write().unwrap().last_overlay_clickable = inside;
        }

        let over_card = has_incoming_card && !closing && inside;
        if over_card != prev_over {
            self.state.write().unwrap().cursor_over_card = over_card;
            if over_card {
                // Pause auto-dismiss while hovering
                self.dismiss_gen.fetch_add(1, Ordering::SeqCst);
            } else {
                self.schedule_incoming_auto_dismiss();
            }
            self.broadcast_state();
        }
    }

    pub fn toggle_popover(self: &Arc<Self>) {
        #[cfg(feature = "tauri-ui")]
        {
            let Some(app) = self.app_handle.read().unwrap().clone() else {
                return;
            };
            if app.get_webview_window("popover").is_some() {
                self.destroy_popover();
            } else {
                self.show_popover();
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            if self.ui_bridge.is_popover_open() {
                self.destroy_popover();
            } else {
                self.show_popover();
            }
        }
    }

    /// Lazily creates the Popover WebView2 window on tray click (ZERO idle RAM at startup!).
    pub fn show_popover(self: &Arc<Self>) {
        #[cfg(feature = "tauri-ui")]
        {
            let Some(app) = self.app_handle.read().unwrap().clone() else {
                return;
            };
            self.cancel_idle_teardown();
            if let Some(existing) = app.get_webview_window("popover") {
                let _ = existing.show();
                let _ = existing.set_focus();
                self.broadcast_state();
                return;
            }

            let wa = win32_native::primary_work_area();
            let scale = (wa.scale_factor_x100.max(100) as f64) / 100.0;
            let x = ((wa.x + wa.width) as f64 / scale - POPOVER_WIDTH - 14.0).max(8.0);
            let y = ((wa.y + wa.height) as f64 / scale - POPOVER_HEIGHT - 12.0).max(8.0);

            let builder = WebviewWindowBuilder::new(
                &app,
                "popover",
                WebviewUrl::App("index.html#popover".into()),
            )
            .title("Vela")
            .inner_size(POPOVER_WIDTH, POPOVER_HEIGHT)
            .position(x, y)
            .transparent(true)
            .decorations(false)
            .always_on_top(true)
            .skip_taskbar(true)
            .shadow(false)
            .resizable(false)
            .visible(true)
            .focused(true);

            if let Ok(win) = builder.build() {
                let core_blur = self.clone();
                let opened_at = std::time::Instant::now();
                win.on_window_event(move |ev| {
                    if let tauri::WindowEvent::Focused(false) = ev {
                        #[cfg(target_os = "linux")]
                        if opened_at.elapsed() < Duration::from_millis(280) {
                            return;
                        }
                        let _ = &opened_at;
                        if !core_blur.is_dialog_open() {
                            core_blur.destroy_popover();
                        }
                    }
                });
                self.broadcast_state();
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            self.cancel_idle_teardown();
            self.ui_bridge.request_show_popover();
        }
    }

    /// Destroys the Popover WebView2 window completely so idle RAM stays <= 55 MB!
    pub fn destroy_popover(&self) {
        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(win) = app.get_webview_window("popover") {
                let _ = win.destroy();
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        self.ui_bridge.request_hide_popover();
        self.schedule_idle_trim();
    }

    // ==================== INCOMING DISMISS / CANCEL ====================

    fn touch_incoming_activity(&self) {
        self.incoming_last_activity_ms
            .store(now_ms(), Ordering::Relaxed);
    }

    fn disarm_incoming_stall_watchdog(&self) {
        self.incoming_watchdog_gen.fetch_add(1, Ordering::SeqCst);
    }

    fn arm_incoming_stall_watchdog(&self, timeout_ms: u64) {
        self.touch_incoming_activity();
        let my_gen = self.incoming_watchdog_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let state = self.state.clone();
        #[cfg(feature = "tauri-ui")]
        let app_slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_slot = self.ui_bridge.clone();
        let watchdog_gen = self.incoming_watchdog_gen.clone();
        let last_activity = self.incoming_last_activity_ms.clone();
        let dismiss_gen = self.dismiss_gen.clone();
        let idle_gen = self.idle_trim_gen.clone();
        let idle_armed = self.idle_teardown_armed.clone();
        spawn_bg(async move {
            loop {
                let elapsed = now_ms().saturating_sub(last_activity.load(Ordering::Relaxed));
                if elapsed < timeout_ms {
                    let wait = (timeout_ms - elapsed).max(500);
                    tokio::time::sleep(Duration::from_millis(wait)).await;
                    if watchdog_gen.load(Ordering::SeqCst) != my_gen {
                        return;
                    }
                    continue;
                }
                break;
            }
            if watchdog_gen.load(Ordering::SeqCst) != my_gen {
                return;
            }
            let stalled_id: Option<String> = {
                let mut g = state.write().unwrap();
                if let Some(ref mut b) = g.active_incoming_batch {
                    if b.status == "receiving" {
                        for it in b.items.iter_mut() {
                            if matches!(
                                it.status,
                                BatchItemStatus::Queued | BatchItemStatus::Receiving
                            ) {
                                it.status = BatchItemStatus::Error;
                                it.error = Some("Transfer stalled".to_string());
                                b.failed_count += 1;
                            }
                        }
                        b.status = if b.completed_count > 0 {
                            "complete"
                        } else {
                            "error"
                        }
                        .to_string();
                        b.completed_at = Some(now_ms());
                        Some(b.batch_id.clone())
                    } else {
                        None
                    }
                } else if let Some(ref mut inc) = g.active_incoming {
                    if inc.status == "receiving" {
                        inc.status = "error".to_string();
                        inc.error = Some("Transfer stalled".to_string());
                        inc.completed_at = Some(now_ms());
                        Some(inc.transfer_id.clone())
                    } else {
                        None
                    }
                } else {
                    None
                }
            };
            let Some(tid) = stalled_id else {
                return;
            };
            let d_gen = dismiss_gen.fetch_add(1, Ordering::SeqCst) + 1;
            {
                let mut g = state.write().unwrap();
                g.incoming_auto_dismiss_ms = 4500;
                g.incoming_closing = false;
            }
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);

            tokio::time::sleep(Duration::from_millis(4500)).await;
            if dismiss_gen.load(Ordering::SeqCst) != d_gen {
                return;
            }
            let should_close = {
                let mut g = state.write().unwrap();
                let active_id = g
                    .active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id.clone())
                    .or_else(|| g.active_incoming.as_ref().map(|i| i.transfer_id.clone()));
                if active_id.as_deref() == Some(tid.as_str())
                    && !g.cursor_over_card
                    && !g.incoming_closing
                {
                    g.incoming_closing = true;
                    true
                } else {
                    false
                }
            };
            if !should_close {
                return;
            }
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);
            tokio::time::sleep(Duration::from_millis(560)).await;
            if dismiss_gen.load(Ordering::SeqCst) != d_gen {
                return;
            }
            let hide = {
                let mut g = state.write().unwrap();
                if dismiss_gen.load(Ordering::SeqCst) != d_gen {
                    return;
                }
                if g.active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming_batch = None;
                }
                if g.active_incoming
                    .as_ref()
                    .map(|i| i.transfer_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming = None;
                }
                g.incoming_closing = false;
                g.cursor_over_card = false;
                if g.overlay_mode == OverlayMode::Capsule
                    && g.active_incoming.is_none()
                    && g.active_incoming_batch.is_none()
                {
                    g.overlay_mode = OverlayMode::Idle;
                }
                !g.has_visible_overlay_content()
            };
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);
            if hide {
                hide_overlay_slot(&app_slot);
                schedule_idle_teardown(idle_gen, idle_armed, state, app_slot);
            }
        });
    }

    fn schedule_incoming_auto_dismiss(&self) {
        let target: Option<(String, u64)> = {
            let g = self.state.read().unwrap();
            if let Some(ref b) = g.active_incoming_batch {
                if b.status == "complete" || b.status == "cancelled" || b.status == "error" {
                    let dur = if b.status == "cancelled" { 2000 } else { 4500 };
                    Some((b.batch_id.clone(), dur))
                } else {
                    None
                }
            } else if let Some(ref inc) = g.active_incoming {
                if inc.status == "complete" || inc.status == "error" {
                    let dur = if inc.status == "error" {
                        5000
                    } else if g.auto_open_received {
                        2400
                    } else {
                        4000
                    };
                    Some((inc.transfer_id.clone(), dur))
                } else {
                    None
                }
            } else {
                None
            }
        };
        let Some((tid, dur)) = target else {
            return;
        };
        let my_gen = self.dismiss_gen.fetch_add(1, Ordering::SeqCst) + 1;
        {
            let mut g = self.state.write().unwrap();
            g.incoming_auto_dismiss_ms = dur;
            g.incoming_closing = false;
            if g.cursor_over_card {
                return;
            }
        }
        let state = self.state.clone();
        #[cfg(feature = "tauri-ui")]
        let app_slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_slot = self.ui_bridge.clone();
        let dismiss_gen = self.dismiss_gen.clone();
        let idle_gen = self.idle_trim_gen.clone();
        let idle_armed = self.idle_teardown_armed.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(dur)).await;
            if dismiss_gen.load(Ordering::SeqCst) != my_gen {
                return;
            }
            let should_close = {
                let mut g = state.write().unwrap();
                let active_id = g
                    .active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id.clone())
                    .or_else(|| g.active_incoming.as_ref().map(|i| i.transfer_id.clone()));
                if active_id.as_deref() == Some(tid.as_str())
                    && !g.cursor_over_card
                    && !g.incoming_closing
                {
                    g.incoming_closing = true;
                    true
                } else {
                    false
                }
            };
            if !should_close {
                return;
            }
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);
            tokio::time::sleep(Duration::from_millis(560)).await;
            if dismiss_gen.load(Ordering::SeqCst) != my_gen {
                return;
            }
            let hide = {
                let mut g = state.write().unwrap();
                if dismiss_gen.load(Ordering::SeqCst) != my_gen {
                    return;
                }
                if g.active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming_batch = None;
                }
                if g.active_incoming
                    .as_ref()
                    .map(|i| i.transfer_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming = None;
                }
                g.incoming_closing = false;
                g.cursor_over_card = false;
                if g.overlay_mode == OverlayMode::Capsule
                    && g.active_incoming.is_none()
                    && g.active_incoming_batch.is_none()
                {
                    g.overlay_mode = OverlayMode::Idle;
                }
                !g.has_visible_overlay_content()
            };
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);
            if hide {
                hide_overlay_slot(&app_slot);
                schedule_idle_teardown(idle_gen, idle_armed, state, app_slot);
            }
        });
    }

    #[cfg(test)]
    pub(crate) fn dismiss_gen_value(&self) -> u64 {
        self.dismiss_gen.load(Ordering::SeqCst)
    }

    fn start_incoming_swallow_close(&self, target_id: Option<&str>) {
        let Some((aid, my_gen)) = ({
            let mut g = self.state.write().unwrap();
            let id = g
                .active_incoming_batch
                .as_ref()
                .map(|b| b.batch_id.clone())
                .or_else(|| g.active_incoming.as_ref().map(|i| i.transfer_id.clone()));
            match id {
                Some(aid) => {
                    if target_id.map(|t| t != aid).unwrap_or(false) || g.incoming_closing {
                        None
                    } else {
                        let gen = self.dismiss_gen.fetch_add(1, Ordering::SeqCst) + 1;
                        g.incoming_closing = true;
                        g.cursor_over_card = false;
                        Some((aid, gen))
                    }
                }
                None => None,
            }
        }) else {
            return;
        };

        self.broadcast_state();
        let state = self.state.clone();
        #[cfg(feature = "tauri-ui")]
        let app_slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_slot = self.ui_bridge.clone();
        let dismiss_gen = self.dismiss_gen.clone();
        let idle_gen = self.idle_trim_gen.clone();
        let idle_armed = self.idle_teardown_armed.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(560)).await;
            if dismiss_gen.load(Ordering::SeqCst) != my_gen {
                return;
            }
            let hide = {
                let mut g = state.write().unwrap();
                if dismiss_gen.load(Ordering::SeqCst) != my_gen {
                    return;
                }
                if g.active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id == aid)
                    .unwrap_or(false)
                {
                    g.active_incoming_batch = None;
                }
                if g.active_incoming
                    .as_ref()
                    .map(|i| i.transfer_id == aid)
                    .unwrap_or(false)
                {
                    g.active_incoming = None;
                }
                g.incoming_closing = false;
                g.cursor_over_card = false;
                if g.overlay_mode == OverlayMode::Capsule
                    && g.active_incoming.is_none()
                    && g.active_incoming_batch.is_none()
                {
                    g.overlay_mode = OverlayMode::Idle;
                }
                !g.has_visible_overlay_content()
            };
            let snap = state.read().unwrap().build_snapshot();
            emit_state_slot(&app_slot, &snap);
            if hide {
                hide_overlay_slot(&app_slot);
                schedule_idle_teardown(idle_gen, idle_armed, state, app_slot);
            }
        });
    }

    pub fn begin_incoming_close(&self, target_id: Option<&str>) {
        let receiving_target = {
            let g = self.state.read().unwrap();
            if let Some(ref b) = g.active_incoming_batch {
                if b.status == "receiving"
                    && target_id.map(|t| t == b.batch_id).unwrap_or(true)
                {
                    Some((true, b.batch_id.clone()))
                } else {
                    None
                }
            } else if let Some(ref inc) = g.active_incoming {
                if inc.status == "receiving"
                    && target_id.map(|t| t == inc.transfer_id).unwrap_or(true)
                {
                    Some((false, inc.transfer_id.clone()))
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some((is_batch, id)) = receiving_target {
            if is_batch {
                let _ = self.cancel_incoming_batch(&id, true);
            } else {
                let _ = self.cancel_incoming_single(&id, true);
            }
            return;
        }
        self.start_incoming_swallow_close(target_id);
    }

    pub fn dismiss_capsule(&self, target_id: Option<&str>) {
        self.dismiss_gen.fetch_add(1, Ordering::SeqCst);
        {
            let mut g = self.state.write().unwrap();
            if let Some(tid) = target_id {
                if g.active_incoming
                    .as_ref()
                    .map(|i| i.transfer_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming = None;
                }
                if g.active_incoming_batch
                    .as_ref()
                    .map(|b| b.batch_id == tid)
                    .unwrap_or(false)
                {
                    g.active_incoming_batch = None;
                }
            } else {
                g.active_incoming = None;
                g.active_incoming_batch = None;
            }
            g.incoming_closing = false;
            g.cursor_over_card = false;
            if g.overlay_mode == OverlayMode::Capsule
                && g.active_incoming.is_none()
                && g.active_incoming_batch.is_none()
            {
                g.overlay_mode = OverlayMode::Idle;
            }
        }
        self.sync_overlay_window();
        #[cfg(target_os = "linux")]
        if let Some(ref probe) = *self.native_probe.read().unwrap() {
            probe.show(0, 0, 0, 0);
        }
        self.broadcast_state();
    }

    pub fn skip_incoming_batch_item(
        &self,
        batch_id: &str,
        transfer_id: &str,
        notify_peer: bool,
    ) -> OkResult {
        self.receiver.mark_transfer_skipped(transfer_id);
        let (peer_id, terminal_done) = {
            let mut g = self.state.write().unwrap();
            if let Some(ref mut b) = g.active_incoming_batch {
                if b.batch_id == batch_id {
                    for it in &mut b.items {
                        if it.transfer_id == transfer_id {
                            it.status = BatchItemStatus::Skipped;
                        }
                    }
                    b.skipped_count = Some(
                        b.items
                            .iter()
                            .filter(|i| i.status == BatchItemStatus::Skipped)
                            .count(),
                    );
                    let terminal = b
                        .items
                        .iter()
                        .filter(|i| {
                            matches!(
                                i.status,
                                BatchItemStatus::Complete
                                    | BatchItemStatus::Skipped
                                    | BatchItemStatus::Error
                                    | BatchItemStatus::Cancelled
                            )
                        })
                        .count();
                    let mut done = false;
                    if terminal >= b.total_files && b.status == "receiving" {
                        b.status = if b.completed_count > 0 {
                            "complete"
                        } else {
                            "cancelled"
                        }
                        .to_string();
                        b.completed_at = Some(now_ms());
                        done = true;
                    }
                    (Some(b.from_id.clone()), done)
                } else {
                    (None, false)
                }
            } else {
                (None, false)
            }
        };
        if terminal_done {
            self.disarm_incoming_stall_watchdog();
            self.schedule_incoming_auto_dismiss();
        } else {
            self.touch_incoming_activity();
        }
        if notify_peer {
            if let Some(pid) = peer_id {
                if let Some(target) = self.find_device(&pid) {
                    let sender = self.sender.clone();
                    let payload = BatchCancelPayload {
                        batch_id: Some(batch_id.to_string()),
                        from_id: self.config.device_id.clone(),
                        scope: Some("item".to_string()),
                        transfer_id: Some(transfer_id.to_string()),
                        reason: Some("receiver_skipped".to_string()),
                    };
                    spawn_bg(async move {
                        let _ = sender.send_batch_cancel_to_peer(&target, &payload).await;
                    });
                }
            }
        }
        self.broadcast_state();
        OkResult { ok: true, error: None }
    }

    pub fn cancel_incoming_batch(&self, batch_id: &str, notify_peer: bool) -> OkResult {
        self.disarm_incoming_stall_watchdog();
        self.receiver.mark_batch_cancelled(batch_id);
        let peer_id = {
            let mut g = self.state.write().unwrap();
            if let Some(ref mut b) = g.active_incoming_batch {
                if b.batch_id == batch_id {
                    let already_cancelled = b.status == "cancelled";
                    b.status = "cancelled".to_string();
                    b.completed_at.get_or_insert_with(now_ms);
                    for it in &mut b.items {
                        if matches!(it.status, BatchItemStatus::Queued | BatchItemStatus::Receiving) {
                            it.status = BatchItemStatus::Cancelled;
                        }
                    }
                    if already_cancelled {
                        None
                    } else {
                        Some(b.from_id.clone())
                    }
                } else {
                    None
                }
            } else {
                None
            }
        };
        if notify_peer {
            if let Some(pid) = peer_id {
                if let Some(target) = self.find_device(&pid) {
                    let sender = self.sender.clone();
                    let payload = BatchCancelPayload {
                        batch_id: Some(batch_id.to_string()),
                        from_id: self.config.device_id.clone(),
                        scope: Some("all".to_string()),
                        transfer_id: None,
                        reason: Some("receiver_cancelled".to_string()),
                    };
                    spawn_bg(async move {
                        let _ = sender.send_batch_cancel_to_peer(&target, &payload).await;
                    });
                }
            }
        }
        self.start_incoming_swallow_close(Some(batch_id));
        OkResult { ok: true, error: None }
    }

    pub fn cancel_incoming_single(&self, transfer_id: &str, notify_peer: bool) -> OkResult {
        self.receiver.mark_transfer_aborted(transfer_id);
        let peer_id = {
            let mut g = self.state.write().unwrap();
            if let Some(ref mut inc) = g.active_incoming {
                if inc.transfer_id == transfer_id {
                    let already_cancelled = inc.error.as_deref() == Some("Cancelled");
                    let pid = inc.from_id.clone();
                    inc.status = "error".to_string();
                    inc.error = Some("Cancelled".to_string());
                    inc.completed_at.get_or_insert_with(now_ms);
                    if already_cancelled {
                        None
                    } else {
                        Some(pid)
                    }
                } else {
                    None
                }
            } else {
                None
            }
        };
        if notify_peer {
            if let Some(pid) = peer_id {
                if let Some(target) = self.find_device(&pid) {
                    let sender = self.sender.clone();
                    let payload = BatchCancelPayload {
                        batch_id: None,
                        from_id: self.config.device_id.clone(),
                        scope: Some("all".to_string()),
                        transfer_id: Some(transfer_id.to_string()),
                        reason: Some("receiver_cancelled".to_string()),
                    };
                    spawn_bg(async move {
                        let _ = sender.send_batch_cancel_to_peer(&target, &payload).await;
                    });
                }
            }
        }
        self.start_incoming_swallow_close(Some(transfer_id));
        OkResult { ok: true, error: None }
    }

    // ==================== PAIRING & GUEST & WEB DROP ====================

    pub async fn request_pair(&self, device_id: &str) -> RequestPairResult {
        let Some(target) = self.find_device(device_id) else {
            return RequestPairResult {
                ok: false,
                code: None,
                error: Some("Device not found".to_string()),
            };
        };
        let code = format!("{:06}", rand::thread_rng().gen_range(100_000..1_000_000));
        let mut sec_bytes = [0u8; 32];
        rand::thread_rng().fill_bytes(&mut sec_bytes);
        let secret = hex::encode(sec_bytes);
        let request_id = uuid::Uuid::new_v4().to_string();
        let (live_lan, live_ts) = detect_local_ips();
        let lan_ip = if !live_lan.is_empty() {
            live_lan
        } else {
            self.config.lan_ip.clone()
        };
        let ts_ip = if !live_ts.is_empty() {
            live_ts
        } else {
            self.config.tailscale_ip.clone()
        };

        let payload = PairRequestPayload {
            request_id: request_id.clone(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            from_kind: DeviceKind::Pc,
            from_lan_ip: lan_ip,
            from_tailscale_ip: ts_ip,
            from_http_port: self.config.http_port,
            from_https_port: Some(self.config.https_port),
            https_port: Some(self.config.https_port),
            cert_fingerprint: Some(self.tls_identity.cert_fingerprint.clone()),
            accent_color: self.config.accent_color.clone(),
            code: code.clone(),
            secret: secret.clone(),
        };

        match self
            .sender
            .post_json_to_peer(&target, paths::PAIR_REQUEST, &payload, 5000, false)
            .await
        {
            Ok((200..=299, resp_text)) => {
                let mut peer_https = target.https_port;
                let mut peer_fp = target.cert_fingerprint.clone();
                if let Ok(v) = serde_json::from_str::<serde_json::Value>(&resp_text) {
                    if let Some(hp) = v.get("httpsPort").and_then(|x| x.as_u64()) {
                        if hp > 0 {
                            peer_https = Some(hp as u16);
                        }
                    }
                    if let Some(fp) = v.get("certFingerprint").and_then(|x| x.as_str()) {
                        let norm = normalize_cert_fingerprint(Some(fp));
                        if !norm.is_empty() {
                            peer_fp = Some(norm);
                        }
                    }
                }
                self.state.write().unwrap().pending_pair = Some(PendingPairEntry {
                    request: PendingPairRequest {
                        request_id,
                        direction: "outgoing".to_string(),
                        peer_id: target.device_id.clone(),
                        peer_name: target.name.clone(),
                        peer_kind: target.kind,
                        peer_lan_ip: target.lan_ip.clone(),
                        peer_tailscale_ip: target.tailscale_ip.clone(),
                        peer_http_port: target.http_port,
                        peer_https_port: peer_https,
                        peer_cert_fingerprint: peer_fp,
                        accent_color: target.accent_color.clone(),
                        code: code.clone(),
                        created_at: now_ms(),
                    },
                    secret,
                    remote_ip: if !target.lan_ip.is_empty() {
                        target.lan_ip
                    } else {
                        target.tailscale_ip
                    },
                    remote_is_ts: false,
                });
                self.broadcast_state();
                RequestPairResult {
                    ok: true,
                    code: Some(code),
                    error: None,
                }
            }
            Ok((st, _)) => RequestPairResult {
                ok: false,
                code: None,
                error: Some(format!("Peer rejected pairing (HTTP {st})")),
            },
            Err(e) => RequestPairResult {
                ok: false,
                code: None,
                error: Some(e),
            },
        }
    }

    pub async fn pair_by_ip(&self, raw_address: &str) -> PairByIpResult {
        let clean = raw_address
            .trim()
            .trim_start_matches("http://")
            .trim_start_matches("https://")
            .split('/')
            .next()
            .unwrap_or("")
            .trim();
        if clean.is_empty() {
            return PairByIpResult {
                ok: false,
                code: None,
                peer_name: None,
                already_paired: None,
                message: None,
                error: Some("Enter an IP address (e.g. 192.168.0.100 or 100.x.x.x)".to_string()),
            };
        }
        let (host, explicit_port): (String, Option<u16>) = if let Some((h, p)) = clean.rsplit_once(':') {
            (h.to_string(), p.parse::<u16>().ok())
        } else {
            (clean.to_string(), None)
        };
        let ports_to_try: Vec<u16> = match explicit_port {
            Some(p) => vec![p],
            None => vec![ports::ANDROID, ports::DESKTOP],
        };

        let mut probed: Option<(u16, crate::prober::HealthResponse)> = None;
        for port in ports_to_try {
            if let Some(h) = fetch_health(&host, port, 3000).await {
                if h.ok == Some(true) && h.device_id.is_some() {
                    probed = Some((port, h));
                    break;
                }
            }
        }
        let Some((http_port, health)) = probed else {
            return PairByIpResult {
                ok: false,
                code: None,
                peer_name: None,
                already_paired: None,
                message: None,
                error: Some(format!("Could not reach Vela at {host}")),
            };
        };

        let dev_id = health.device_id.unwrap_or_default();
        if dev_id == self.config.device_id {
            return PairByIpResult {
                ok: false,
                code: None,
                peer_name: None,
                already_paired: None,
                message: None,
                error: Some("That address belongs to this PC".to_string()),
            };
        }
        let dev_name = health.name.unwrap_or_else(|| dev_id.clone());
        let is_ts = is_tailscale_ip(&host);
        let lan_ip = health
            .lan_ip
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| if is_ts { String::new() } else { host.clone() });
        let ts_ip = health
            .tailscale_ip
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| if is_ts { host.clone() } else { String::new() });
        let fp = normalize_cert_fingerprint(health.cert_fingerprint.as_deref());

        let already = {
            let mut g = self.state.write().unwrap();
            if let Some(existing) = g.paired_map.get_mut(&dev_id) {
                let live_name = dev_name.trim();
                if !live_name.is_empty() && live_name != dev_id {
                    existing.name = live_name.chars().take(48).collect();
                }
                if !lan_ip.is_empty() {
                    existing.lan_ip = lan_ip.clone();
                }
                if !ts_ip.is_empty() {
                    existing.tailscale_ip = ts_ip.clone();
                }
                existing.http_port = http_port;
                if health.https_port.is_some() {
                    existing.https_port = health.https_port;
                }
                if !fp.is_empty() {
                    existing.cert_fingerprint = Some(fp.clone());
                }
                let list: Vec<_> = g.paired_map.values().cloned().collect();
                save_paired_devices(&self.config.paired_path, &list);
                true
            } else {
                g.discovered_peers.insert(
                    dev_id.clone(),
                    DeviceRecord {
                        device_id: dev_id.clone(),
                        name: dev_name.clone(),
                        kind: if http_port == ports::ANDROID {
                            DeviceKind::Phone
                        } else {
                            DeviceKind::Pc
                        },
                        online: true,
                        paired: Some(false),
                        always_on: Some(false),
                        lan_ip,
                        tailscale_ip: ts_ip,
                        http_port,
                        https_port: health.https_port,
                        cert_fingerprint: if fp.is_empty() { None } else { Some(fp) },
                        guest_mode: health.guest_mode,
                        guest_expires_in_sec: health.guest_expires_in_sec,
                        rtt_ms: None,
                        last_seen: now_ms(),
                        accent_color: "#0A59F7".to_string(),
                    },
                );
                false
            }
        };

        self.recompute_devices();
        if already {
            return PairByIpResult {
                ok: true,
                code: None,
                peer_name: Some(dev_name.clone()),
                already_paired: Some(true),
                message: Some(format!("Updated route to {dev_name}")),
                error: None,
            };
        }

        let req_res = self.request_pair(&dev_id).await;
        PairByIpResult {
            ok: req_res.ok,
            code: req_res.code,
            peer_name: Some(dev_name),
            already_paired: Some(false),
            message: None,
            error: req_res.error,
        }
    }

    pub async fn respond_pair(&self, request_id: &str, accepted: bool) -> OkResult {
        let entry = {
            let mut g = self.state.write().unwrap();
            let matches = g
                .pending_pair
                .as_ref()
                .map(|p| p.request.request_id == request_id)
                .unwrap_or(false);
            if matches {
                g.pending_pair.take()
            } else {
                None
            }
        };
        let Some(entry) = entry else {
            return OkResult {
                ok: false,
                error: Some("No matching pairing request".to_string()),
            };
        };

        let (live_lan, live_ts) = detect_local_ips();
        let payload = PairRespondPayload {
            request_id: request_id.to_string(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            from_kind: DeviceKind::Pc,
            from_lan_ip: if !live_lan.is_empty() {
                live_lan
            } else {
                self.config.lan_ip.clone()
            },
            from_tailscale_ip: if !live_ts.is_empty() {
                live_ts
            } else {
                self.config.tailscale_ip.clone()
            },
            from_http_port: self.config.http_port,
            from_https_port: Some(self.config.https_port),
            https_port: Some(self.config.https_port),
            cert_fingerprint: Some(self.tls_identity.cert_fingerprint.clone()),
            accent_color: self.config.accent_color.clone(),
            accepted,
        };

        let body = Bytes::from(serde_json::to_vec(&payload).unwrap_or_default());
        let headers = vec![("content-type".to_string(), "application/json".to_string())];
        let hosts = [
            entry.request.peer_lan_ip.clone(),
            entry.request.peer_tailscale_ip.clone(),
            entry.remote_ip.clone(),
        ];
        for h in hosts {
            if h.is_empty() {
                continue;
            }
            if send_http_request(
                &h,
                entry.request.peer_http_port,
                Method::POST,
                paths::PAIR_RESPOND,
                &headers,
                body.clone(),
                None,
                4000,
            )
            .await
            .is_ok()
            {
                break;
            }
        }

        if accepted {
            let rec = PairedDeviceRecord {
                device_id: entry.request.peer_id.clone(),
                name: entry.request.peer_name.clone(),
                kind: entry.request.peer_kind,
                shared_secret: entry.secret,
                lan_ip: entry.request.peer_lan_ip,
                tailscale_ip: entry.request.peer_tailscale_ip,
                http_port: entry.request.peer_http_port,
                https_port: entry.request.peer_https_port,
                cert_fingerprint: entry.request.peer_cert_fingerprint,
                accent_color: entry.request.accent_color,
                paired_at: now_ms(),
            };
            {
                let mut g = self.state.write().unwrap();
                g.paired_map.insert(rec.device_id.clone(), rec.clone());
                g.active_target_id = Some(rec.device_id.clone());
                let list: Vec<_> = g.paired_map.values().cloned().collect();
                save_paired_devices(&self.config.paired_path, &list);
                save_user_preference(
                    &self.config.config_path,
                    StoredConfig {
                        active_target_id: Some(rec.device_id),
                        ..Default::default()
                    },
                );
            }
            self.recompute_devices();
        } else {
            self.sync_overlay_window();
            self.broadcast_state();
        }
        OkResult { ok: true, error: None }
    }

    pub async fn unpair_device(&self, device_id: &str) -> OkResult {
        if let Some(target) = self.find_device(device_id) {
            let _ = self
                .sender
                .post_json_to_peer(
                    &target,
                    paths::PAIR_UNPAIR,
                    &serde_json::json!({ "fromId": self.config.device_id }),
                    2000,
                    false,
                )
                .await;
        }
        {
            let mut g = self.state.write().unwrap();
            g.paired_map.remove(device_id);
            if g.active_target_id.as_deref() == Some(device_id) {
                g.active_target_id = g.paired_map.keys().next().cloned();
            }
            let list: Vec<_> = g.paired_map.values().cloned().collect();
            save_paired_devices(&self.config.paired_path, &list);
        }
        self.recompute_devices();
        OkResult { ok: true, error: None }
    }

    pub fn set_active_target(&self, device_id: &str) {
        let updated = {
            let mut g = self.state.write().unwrap();
            if g.paired_map.contains_key(device_id) {
                g.active_target_id = Some(device_id.to_string());
                true
            } else {
                false
            }
        };
        if updated {
            save_user_preference(
                &self.config.config_path,
                StoredConfig {
                    active_target_id: Some(device_id.to_string()),
                    ..Default::default()
                },
            );
            self.broadcast_state();
        }
    }

    pub fn set_auto_clipboard_sync(&self, enabled: bool) -> bool {
        {
            let mut g = self.state.write().unwrap();
            g.auto_clipboard_sync = enabled;
            if enabled {
                if let Some(txt) = win32_native::read_clipboard_text() {
                    if !txt.is_empty() {
                        g.last_observed_clip_hash = sha256_hex(txt.as_bytes());
                    }
                }
            }
        }
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                auto_clipboard_sync: Some(enabled),
                ..Default::default()
            },
        );
        self.update_tray();
        self.broadcast_state();
        enabled
    }

    pub fn set_auto_open_received(&self, enabled: bool) -> bool {
        self.state.write().unwrap().auto_open_received = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                auto_open_received: Some(enabled),
                ..Default::default()
            },
        );
        self.update_tray();
        self.broadcast_state();
        enabled
    }

    pub fn set_sort_by_category(&self, enabled: bool) -> bool {
        self.state.write().unwrap().sort_by_category = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                sort_by_category: Some(enabled),
                ..Default::default()
            },
        );
        self.update_tray();
        self.broadcast_state();
        enabled
    }

    pub fn set_ble_proximity_enabled(self: &Arc<Self>, enabled: bool) -> bool {
        {
            let mut g = self.state.write().unwrap();
            g.ble_proximity_enabled = enabled;
            if !enabled {
                g.ble_status = BleProximityStatus::Disabled;
                g.ble_status_detail = Some("disabled_by_user".to_string());
                g.proximity_locked_device_id = None;
            }
        }
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                ble_proximity_enabled: Some(enabled),
                ..Default::default()
            },
        );
        if enabled {
            self.start_ble_if_enabled();
        } else if let Some(b) = self.ble_service.write().unwrap().take() {
            b.stop();
        }
        self.update_tray();
        self.broadcast_state();
        enabled
    }

    pub fn set_start_on_login(&self, enabled: bool) -> bool {
        self.state.write().unwrap().start_on_login = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                start_on_login: Some(enabled),
                ..Default::default()
            },
        );
        if let Ok(exe) = std::env::current_exe() {
            let _ = win32_native::set_start_on_login(enabled, &exe.to_string_lossy());
        }
        self.update_tray();
        self.broadcast_state();
        enabled
    }

    pub fn set_auto_check_updates(&self, enabled: bool) -> bool {
        self.state.write().unwrap().auto_check_updates = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                auto_check_updates: Some(enabled),
                ..Default::default()
            },
        );
        self.broadcast_state();
        enabled
    }

    pub fn set_sound_enabled(&self, enabled: bool) -> bool {
        self.state.write().unwrap().sound_enabled = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                sound_enabled: Some(enabled),
                ..Default::default()
            },
        );
        self.broadcast_state();
        enabled
    }

    pub fn set_sound_volume(&self, volume: u8) -> u8 {
        let clamped = clamp_sound_volume(volume);
        self.state.write().unwrap().sound_volume = clamped;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                sound_volume: Some(clamped),
                ..Default::default()
            },
        );
        self.broadcast_state();
        clamped
    }

    pub fn set_clipboard_sound_enabled(&self, enabled: bool) -> bool {
        self.state.write().unwrap().clipboard_sound_enabled = enabled;
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                clipboard_sound_enabled: Some(enabled),
                ..Default::default()
            },
        );
        self.broadcast_state();
        enabled
    }

    pub fn dismiss_update(&self, version: String) -> OkResult {
        let clean = updater::normalize_version_tag(&version);
        if clean.is_empty() {
            return OkResult {
                ok: false,
                error: Some("Invalid version".to_string()),
            };
        }
        self.state.write().unwrap().update_state.dismissed_version = Some(clean.clone());
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                dismissed_update_version: Some(clean),
                ..Default::default()
            },
        );
        self.broadcast_state();
        OkResult {
            ok: true,
            error: None,
        }
    }

    pub async fn check_for_updates(&self, force: bool) -> UpdateStateSnapshot {
        struct InFlightGuard<'a>(&'a AtomicBool);
        impl Drop for InFlightGuard<'_> {
            fn drop(&mut self) {
                self.0.store(false, Ordering::SeqCst);
            }
        }

        let (auto_enabled, prev_snap) = {
            let g = self.state.read().unwrap();
            (g.auto_check_updates, g.update_state.clone())
        };
        if matches!(
            prev_snap.status.as_str(),
            "downloading" | "verifying" | "ready_to_install"
        ) {
            return prev_snap;
        }
        if !force && !updater::should_auto_check(auto_enabled, prev_snap.last_checked_at, now_ms())
        {
            return prev_snap;
        }
        if self
            .update_op_in_flight
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return self.state.read().unwrap().update_state.clone();
        }
        let _guard = InFlightGuard(&self.update_op_in_flight);

        {
            let mut g = self.state.write().unwrap();
            g.update_state.status = "checking".to_string();
            g.update_state.error = None;
        }
        self.broadcast_state();

        match updater::fetch_latest_release().await {
            Ok(release) => {
                let checked_at = now_ms();
                save_user_preference(
                    &self.config.config_path,
                    StoredConfig {
                        last_update_check_at: Some(checked_at),
                        ..Default::default()
                    },
                );

                let current_version = env!("CARGO_PKG_VERSION").to_string();
                let latest_clean = updater::normalize_version_tag(&release.tag_name);
                let is_newer = updater::is_newer_version(&current_version, &release.tag_name);
                let platform_asset = updater::select_platform_asset(&release.assets);
                let checksums_asset = updater::find_checksums_asset(&release.assets);

                let next = {
                    let mut g = self.state.write().unwrap();
                    g.update_checksums_url =
                        checksums_asset.map(|a| a.browser_download_url);
                    let dismissed = g.update_state.dismissed_version.clone();
                    let snap = UpdateStateSnapshot {
                        status: if is_newer {
                            "available".to_string()
                        } else {
                            "up_to_date".to_string()
                        },
                        current_version,
                        latest_version: (!latest_clean.is_empty()).then_some(latest_clean),
                        release_name: release
                            .name
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty()),
                        release_url: release
                            .html_url
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty()),
                        published_at: release
                            .published_at
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty()),
                        asset_name: platform_asset.as_ref().map(|a| a.name.clone()),
                        asset_url: platform_asset
                            .as_ref()
                            .map(|a| a.browser_download_url.clone()),
                        asset_size_bytes: platform_asset
                            .as_ref()
                            .and_then(|a| (a.size > 0).then_some(a.size)),
                        sha256_expected: None,
                        downloaded_bytes: None,
                        download_pct: None,
                        last_checked_at: Some(checked_at),
                        dismissed_version: dismissed,
                        error: None,
                    };
                    g.update_state = snap.clone();
                    snap
                };
                self.broadcast_state();
                next
            }
            Err(err) => {
                let next = {
                    let mut g = self.state.write().unwrap();
                    if force {
                        g.update_state.status = "error".to_string();
                        g.update_state.error = Some(err);
                    } else {
                        g.update_state.status = if prev_snap.status == "checking" {
                            "idle".to_string()
                        } else {
                            prev_snap.status
                        };
                        g.update_state.error = None;
                    }
                    g.update_state.clone()
                };
                self.broadcast_state();
                next
            }
        }
    }

    pub async fn install_update(self: &Arc<Self>) -> OkResult {
        #[cfg(not(windows))]
        {
            let (status, asset_url, release_url) = {
                let g = self.state.read().unwrap();
                (
                    g.update_state.status.clone(),
                    g.update_state.asset_url.clone(),
                    g.update_state.release_url.clone(),
                )
            };
            if matches!(
                status.as_str(),
                "downloading" | "verifying" | "ready_to_install"
            ) {
                return OkResult {
                    ok: false,
                    error: Some("Update already in progress".to_string()),
                };
            }
            let Some(url) = asset_url.or(release_url) else {
                return OkResult {
                    ok: false,
                    error: Some("No download URL available".to_string()),
                };
            };
            let Some(safe_url) = extract_single_handoff_url(&url) else {
                return OkResult {
                    ok: false,
                    error: Some("Invalid release URL".to_string()),
                };
            };
            match win32_native::open_external_url(&safe_url) {
                Ok(()) => OkResult {
                    ok: true,
                    error: None,
                },
                Err(e) => OkResult {
                    ok: false,
                    error: Some(e),
                },
            }
        }

        #[cfg(windows)]
        {
            struct InFlightGuard<'a>(&'a AtomicBool);
            impl Drop for InFlightGuard<'_> {
                fn drop(&mut self) {
                    self.0.store(false, Ordering::SeqCst);
                }
            }

            if self
                .update_op_in_flight
                .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
                .is_err()
            {
                return OkResult {
                    ok: false,
                    error: Some("Update already in progress".to_string()),
                };
            }
            let _guard = InFlightGuard(&self.update_op_in_flight);

            let (asset_url, asset_name, asset_size, checksums_url, release_url) = {
                let g = self.state.read().unwrap();
                (
                    g.update_state.asset_url.clone(),
                    g.update_state.asset_name.clone(),
                    g.update_state.asset_size_bytes,
                    g.update_checksums_url.clone(),
                    g.update_state.release_url.clone(),
                )
            };

            let fallback_open_release = |rurl: Option<String>| -> OkResult {
                if let Some(url) = rurl.and_then(|u| extract_single_handoff_url(&u)) {
                    match win32_native::open_external_url(&url) {
                        Ok(()) => OkResult {
                            ok: true,
                            error: None,
                        },
                        Err(e) => OkResult {
                            ok: false,
                            error: Some(e),
                        },
                    }
                } else {
                    OkResult {
                        ok: false,
                        error: Some("No installer or release URL available".to_string()),
                    }
                }
            };

            let (Some(asset_url), Some(asset_name), Some(checksums_url)) =
                (asset_url, asset_name, checksums_url)
            else {
                return fallback_open_release(release_url);
            };

            let expected_sha256 = match updater::fetch_checksums_text(&checksums_url).await {
                Ok(sums_text) => match updater::parse_sha256sums(&sums_text, &asset_name) {
                    Some(hash) => hash,
                    None => return fallback_open_release(release_url),
                },
                Err(_) => return fallback_open_release(release_url),
            };

            let safe_name = sanitize_filename(&asset_name);
            if !safe_name.to_ascii_lowercase().ends_with(".exe") {
                return fallback_open_release(release_url);
            }

            {
                let mut g = self.state.write().unwrap();
                g.update_state.status = "downloading".to_string();
                g.update_state.sha256_expected = Some(expected_sha256.clone());
                g.update_state.downloaded_bytes = Some(0);
                g.update_state.download_pct = Some(0);
                g.update_state.error = None;
            }
            self.broadcast_state();

            let update_dir = std::env::temp_dir().join("vela-update");
            if let Ok(entries) = std::fs::read_dir(&update_dir) {
                for entry in entries.flatten() {
                    let _ = std::fs::remove_file(entry.path());
                }
            }
            let dest_path = update_dir.join(&safe_name);

            let dl_res = updater::download_file_with_sha256(
                &asset_url,
                &dest_path,
                asset_size,
                |downloaded, total, pct| {
                    {
                        let mut g = self.state.write().unwrap();
                        g.update_state.downloaded_bytes = Some(downloaded);
                        if total > 0 {
                            g.update_state.asset_size_bytes = Some(total);
                        }
                        g.update_state.download_pct = Some(pct);
                    }
                    self.broadcast_state();
                },
            )
            .await;

            let (downloaded, computed_sha256) = match dl_res {
                Ok(pair) => pair,
                Err(err) => {
                    let _ = std::fs::remove_file(&dest_path);
                    {
                        let mut g = self.state.write().unwrap();
                        g.update_state.status = "error".to_string();
                        g.update_state.error = Some(err.clone());
                        g.update_state.downloaded_bytes = None;
                        g.update_state.download_pct = None;
                    }
                    self.broadcast_state();
                    return OkResult {
                        ok: false,
                        error: Some(err),
                    };
                }
            };

            {
                let mut g = self.state.write().unwrap();
                g.update_state.status = "verifying".to_string();
                g.update_state.downloaded_bytes = Some(downloaded);
                g.update_state.download_pct = Some(100);
                g.update_state.error = None;
            }
            self.broadcast_state();

            if !crate::tls::safe_compare_str(&computed_sha256, &expected_sha256) {
                let _ = std::fs::remove_file(&dest_path);
                let msg = "SHA-256 verification failed".to_string();
                {
                    let mut g = self.state.write().unwrap();
                    g.update_state.status = "error".to_string();
                    g.update_state.error = Some(msg.clone());
                    g.update_state.downloaded_bytes = None;
                    g.update_state.download_pct = None;
                }
                self.broadcast_state();
                return OkResult {
                    ok: false,
                    error: Some(msg),
                };
            }

            {
                let mut g = self.state.write().unwrap();
                g.update_state.status = "ready_to_install".to_string();
                g.update_state.error = None;
            }
            self.broadcast_state();

            let dest_str = dest_path.to_string_lossy().into_owned();
            if let Err(err) = win32_native::launch_installer_exe(&dest_str) {
                {
                    let mut g = self.state.write().unwrap();
                    g.update_state.status = "error".to_string();
                    g.update_state.error = Some(err.clone());
                }
                self.broadcast_state();
                return OkResult {
                    ok: false,
                    error: Some(err),
                };
            }

            let core_exit = self.clone();
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_millis(300)).await;
                core_exit.shutdown_and_exit();
            });

            OkResult {
                ok: true,
                error: None,
            }
        }
    }

    pub fn current_drop_dir(&self) -> PathBuf {
        self.drop_dir.read().unwrap().clone()
    }

    pub fn set_drop_dir(&self, new_dir: PathBuf) -> Result<String, String> {
        let validated = validate_writable_dir(&new_dir)?;
        let display = validated.to_string_lossy().into_owned();
        *self.drop_dir.write().unwrap() = validated;
        self.state.write().unwrap().drop_dir = display.clone();
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                drop_dir: Some(display.clone()),
                ..Default::default()
            },
        );
        self.broadcast_state();
        Ok(display)
    }

    pub fn reset_drop_dir(&self) -> Result<String, String> {
        let validated = validate_writable_dir(&self.config.default_drop_dir)?;
        let display = validated.to_string_lossy().into_owned();
        *self.drop_dir.write().unwrap() = validated;
        self.state.write().unwrap().drop_dir = display.clone();
        remove_user_preference_key(&self.config.config_path, "dropDir");
        self.broadcast_state();
        Ok(display)
    }

    pub fn web_drop_snapshot(&self) -> WebDropSessionSnapshot {
        let (live_lan, live_ts) = detect_local_ips();
        let host = if !live_lan.is_empty() {
            live_lan
        } else if !self.config.lan_ip.is_empty() {
            self.config.lan_ip.clone()
        } else {
            "127.0.0.1".to_string()
        };
        let state_ts = self.state.read().unwrap().self_device.tailscale_ip.clone();
        let ts_ip = if !live_ts.is_empty() {
            Some(live_ts)
        } else if !state_ts.trim().is_empty() {
            Some(state_ts)
        } else if !self.config.tailscale_ip.trim().is_empty() {
            Some(self.config.tailscale_ip.clone())
        } else {
            None
        };
        self.web_drop
            .get_snapshot_with_tailscale(&host, ts_ip.as_deref(), self.config.http_port)
    }

    pub fn start_web_drop(&self) -> WebDropSessionSnapshot {
        self.web_drop.start(WEB_DROP_DURATION_MS);
        self.web_drop_snapshot()
    }

    pub fn stop_web_drop(&self) -> WebDropSessionSnapshot {
        self.web_drop.stop();
        self.web_drop_snapshot()
    }

    pub fn set_guest_mode(&self, enabled: bool) -> GuestModeResult {
        let gen = self.guest_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let expires_at = if enabled {
            Some(now_ms() + GUEST_MODE_DURATION_MS)
        } else {
            None
        };
        {
            let mut g = self.state.write().unwrap();
            g.guest_mode_expires_at = expires_at;
            g.self_device.guest_mode = Some(enabled);
            g.self_device.guest_expires_in_sec = if enabled {
                Some(GUEST_MODE_DURATION_MS / 1000)
            } else {
                None
            };
        }
        if enabled {
            let st = self.state.clone();
            #[cfg(feature = "tauri-ui")]
            let app_slot = self.app_handle.clone();
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            let app_slot = self.ui_bridge.clone();
            let _ = gen;
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_millis(GUEST_MODE_DURATION_MS)).await;
                let changed = {
                    let mut g = st.write().unwrap();
                    if g.guest_mode_expires_at.map(|e| now_ms() >= e).unwrap_or(false) {
                        g.guest_mode_expires_at = None;
                        g.self_device.guest_mode = Some(false);
                        g.self_device.guest_expires_in_sec = None;
                        true
                    } else {
                        false
                    }
                };
                if changed {
                    let snap = st.read().unwrap().build_snapshot();
                    emit_state_slot(&app_slot, &snap);
                }
            });
        }
        self.broadcast_state();
        GuestModeResult {
            active: enabled,
            expires_at,
        }
    }

    pub fn resolve_pending_guest(&self, accepted: bool, request_id: Option<&str>) -> bool {
        let entry = {
            let mut g = self.state.write().unwrap();
            let matches = g
                .pending_guest
                .as_ref()
                .map(|p| request_id.map(|r| p.request.request_id == r).unwrap_or(true))
                .unwrap_or(false);
            if matches {
                g.pending_guest.take()
            } else {
                None
            }
        };
        let Some(mut entry) = entry else {
            return false;
        };
        if let Some(tx) = entry.responder.take() {
            let _ = tx.send(accepted);
        }
        self.sync_overlay_window();
        #[cfg(target_os = "linux")]
        if let Some(ref probe) = *self.native_probe.read().unwrap() {
            probe.show(0, 0, 0, 0);
        }
        self.broadcast_state();
        true
    }

    fn probe_ble_beacon_peer(
        self: &Arc<Self>,
        device_id_hash: String,
        lan_ip: String,
        http_port: u16,
        open_popover_if_unpaired: bool,
    ) {
        if lan_ip.is_empty() || lan_ip == "0.0.0.0" || http_port == 0 {
            return;
        }
        let now = now_ms();
        if !open_popover_if_unpaired {
            let mut times = self.ble_probe_times.write().unwrap();
            if let Some(&last) = times.get(&device_id_hash) {
                if now.saturating_sub(last) < 8_000 {
                    return;
                }
            }
            times.insert(device_id_hash.clone(), now);
        }

        let core = self.clone();
        spawn_bg(async move {
            let Some(health) = fetch_health(&lan_ip, http_port, 2500).await else {
                return;
            };
            if health.ok != Some(true) {
                return;
            }
            let Some(dev_id) = health.device_id.filter(|s| !s.is_empty()) else {
                return;
            };
            if dev_id == core.config.device_id {
                return;
            }
            let dev_name = health
                .name
                .filter(|s| !s.trim().is_empty())
                .unwrap_or_else(|| dev_id.clone());
            let clean_lan = health
                .lan_ip
                .filter(|s| !s.is_empty() && s != "0.0.0.0")
                .unwrap_or_else(|| lan_ip.clone());
            let clean_ts = health.tailscale_ip.unwrap_or_default();
            let fp = normalize_cert_fingerprint(health.cert_fingerprint.as_deref());
            let kind = if http_port == ports::ANDROID {
                DeviceKind::Phone
            } else {
                DeviceKind::Pc
            };

            let (is_paired, should_open_popover) = {
                let mut g = core.state.write().unwrap();
                let is_paired = g.paired_map.contains_key(&dev_id);
                g.discovered_peers.insert(
                    dev_id.clone(),
                    DeviceRecord {
                        device_id: dev_id.clone(),
                        name: dev_name.chars().take(48).collect(),
                        kind,
                        online: true,
                        paired: Some(is_paired),
                        always_on: Some(false),
                        lan_ip: clean_lan,
                        tailscale_ip: clean_ts,
                        http_port,
                        https_port: health.https_port,
                        cert_fingerprint: if fp.is_empty() { None } else { Some(fp) },
                        guest_mode: health.guest_mode,
                        guest_expires_in_sec: health.guest_expires_in_sec,
                        rtt_ms: None,
                        last_seen: now_ms(),
                        accent_color: "#0A59F7".to_string(),
                    },
                );
                let open = if open_popover_if_unpaired && !is_paired {
                    g.proximity_locked_device_id = Some(dev_id.clone());
                    g.pending_pair.is_none()
                } else {
                    false
                };
                (is_paired, open)
            };
            if is_paired {
                core.sync_paired_peer_name(&dev_id, &dev_name);
            }

            core.recompute_devices();
            if should_open_popover {
                core.show_popover();
            }
        });
    }

    fn start_ble_if_enabled(self: &Arc<Self>) {
        if !self.state.read().unwrap().ble_proximity_enabled {
            return;
        }
        let st = self.state.clone();
        #[cfg(feature = "tauri-ui")]
        let app_slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_slot = self.ui_bridge.clone();
        let core_ble = self.clone();
        let svc = BleService::new(self.config.device_id.clone(), move |ev| match ev {
            BleEvent::Status { status, detail } => {
                {
                    let mut g = st.write().unwrap();
                    g.ble_status = status;
                    g.ble_status_detail = Some(detail);
                }
                let snap = st.read().unwrap().build_snapshot();
                emit_state_slot(&app_slot, &snap);
            }
            BleEvent::ProximityLocked {
                device_id_hash,
                beacon,
                ..
            } => {
                let matched_id = {
                    let mut g = st.write().unwrap();
                    let id = g
                        .paired_map
                        .keys()
                        .find(|id| compute_device_id_hash_hex(id) == device_id_hash)
                        .cloned();
                    if let Some(ref mid) = id {
                        g.proximity_locked_device_id = Some(mid.clone());
                        g.active_target_id = Some(mid.clone());
                    }
                    id
                };
                if matched_id.is_some() {
                    let snap = st.read().unwrap().build_snapshot();
                    emit_state_slot(&app_slot, &snap);
                } else if beacon.has_valid_lan_ipv4
                    && !beacon.lan_ip.is_empty()
                    && beacon.lan_ip != "0.0.0.0"
                    && beacon.http_port > 0
                {
                    core_ble.probe_ble_beacon_peer(
                        device_id_hash,
                        beacon.lan_ip,
                        beacon.http_port,
                        true,
                    );
                }
            }
            BleEvent::Seen { beacon, .. } => {
                if beacon.has_valid_lan_ipv4
                    && !beacon.lan_ip.is_empty()
                    && beacon.lan_ip != "0.0.0.0"
                    && beacon.http_port > 0
                {
                    core_ble.probe_ble_beacon_peer(
                        beacon.device_id_hash,
                        beacon.lan_ip,
                        beacon.http_port,
                        false,
                    );
                }
            }
        });

        let (lan_ip, has_paired) = {
            let g = self.state.read().unwrap();
            (
                if g.self_device.lan_ip.is_empty() {
                    None
                } else {
                    Some(g.self_device.lan_ip.clone())
                },
                !g.paired_map.is_empty(),
            )
        };
        svc.start(EncodeBleBeaconOptions {
            device_id: self.config.device_id.clone(),
            is_pc: true,
            has_paired_peers: has_paired,
            lan_ip,
            http_port: self.config.http_port,
            tx_power: None,
            nonce: None,
        });
        *self.ble_service.write().unwrap() = Some(svc);
    }

    pub(crate) fn apply_copy_text_sync_policy(&self, text: &str, suppress_sync: bool) {
        let hash = sha256_hex(text.as_bytes());
        let mut g = self.state.write().unwrap();
        if suppress_sync {
            g.last_incoming_clip_hash = hash.clone();
            g.last_observed_clip_hash = hash;
            g.last_incoming_clip_at = now_ms();
        } else {
            if g.last_observed_clip_hash == hash {
                g.last_observed_clip_hash.clear();
            }
            if g.last_incoming_clip_hash == hash {
                g.last_incoming_clip_hash.clear();
                g.last_incoming_clip_at = 0;
            }
        }
    }

    pub fn copy_item(self: &Arc<Self>, payload: &CopyItemPayload) -> bool {
        if payload.kind == TransferKind::Clipboard {
            if let Some(ref text) = payload.text {
                if payload.suppress_sync {
                    self.apply_copy_text_sync_policy(text, true);
                    return win32_native::write_clipboard_text(text);
                }
                let ok = win32_native::write_clipboard_text(text);
                if ok {
                    self.apply_copy_text_sync_policy(text, false);
                    let c = self.clone();
                    spawn_bg(async move {
                        c.handle_local_clipboard_change().await;
                    });
                }
                return ok;
            }
        }
        if let Some(ref sp) = payload.saved_path {
            if !sp.is_empty() && Path::new(sp).exists() {
                if (payload.kind == TransferKind::Image || is_image_mime("", sp))
                    && win32_native::write_clipboard_image_file(sp)
                {
                    return true;
                }
                if win32_native::write_clipboard_files(&[sp.clone()]) {
                    return true;
                }
                return win32_native::write_clipboard_text(sp);
            }
        }
        if let Some(ref text) = payload.text {
            let ok = win32_native::write_clipboard_text(text);
            if ok && !payload.suppress_sync {
                self.apply_copy_text_sync_policy(text, false);
                let c = self.clone();
                spawn_bg(async move {
                    c.handle_local_clipboard_change().await;
                });
            }
            return ok;
        }
        false
    }

    async fn handle_local_clipboard_change(&self) {
        let enabled = self.state.read().unwrap().auto_clipboard_sync;
        if !enabled {
            return;
        }
        let targets: Vec<DeviceRecord> = {
            let g = self.state.read().unwrap();
            g.enriched_devices
                .iter()
                .filter(|d| d.device.paired.unwrap_or(false) && d.device.online)
                .map(|d| d.device.clone())
                .collect()
        };
        if targets.is_empty() {
            return;
        }

        // Check text first
        if let Some(text) = win32_native::read_clipboard_text() {
            if !text.trim().is_empty() && text.len() <= 512 * 1024 {
                let hash = sha256_hex(text.as_bytes());
                let should_send = {
                    let mut g = self.state.write().unwrap();
                    let recently_received = g.last_incoming_clip_hash == hash
                        && now_ms().saturating_sub(g.last_incoming_clip_at) < 4000;
                    if g.last_observed_clip_hash == hash || recently_received {
                        false
                    } else {
                        g.last_observed_clip_hash = hash;
                        true
                    }
                };
                if should_send {
                    for t in &targets {
                        let _ = self.sender.send_clipboard(t, &text, true).await;
                    }
                    return;
                }
            }
        }

        // Check image PNG
        if let Some(png) = win32_native::read_clipboard_image_png() {
            if !png.is_empty() && png.len() <= MAX_CLIPBOARD_IMAGE_BYTES {
                let hash = sha256_hex(&png);
                let should_send = {
                    let mut g = self.state.write().unwrap();
                    let recently_received = g.last_incoming_clip_img_hash == hash
                        && now_ms().saturating_sub(g.last_incoming_clip_img_at) < 4000;
                    if g.last_observed_clip_img_hash == hash || recently_received {
                        false
                    } else {
                        g.last_observed_clip_img_hash = hash.clone();
                        true
                    }
                };
                if should_send {
                    for t in &targets {
                        let _ = self
                            .sender
                            .send_passive_clipboard_image(t, &png, &hash)
                            .await;
                    }
                }
            }
        }
    }

    // ==================== RECEIVER EVENT HANDLER ====================

    pub(crate) async fn handle_receiver_event(&self, ev: ReceiverEvent) {
        match ev {
            ReceiverEvent::UploadStart {
                transfer_id,
                from_id,
                from_name,
                filename,
                mime,
                kind,
                size_bytes,
                via,
                batch,
            } => {
                if self.receiver.is_transfer_aborted(&transfer_id)
                    || self
                        .receiver
                        .is_batch_cancelled(batch.as_ref().map(|bm| bm.batch_id.as_str()))
                {
                    return;
                }
                let sender_name = from_name.unwrap_or_else(|| {
                    self.state
                        .read()
                        .unwrap()
                        .paired_map
                        .get(&from_id)
                        .map(|p| p.name.clone())
                        .unwrap_or_else(|| from_id.clone())
                });
                {
                    let mut g = self.state.write().unwrap();
                    self.dismiss_gen.fetch_add(1, Ordering::SeqCst);
                    g.incoming_closing = false;
                    g.overlay_mode = OverlayMode::Capsule;
                    if let Some(ref bm) = batch {
                        if let Some(ref mut b) = g.active_incoming_batch {
                            if b.batch_id == bm.batch_id {
                                b.current_index = bm.index;
                                if let Some(it) = b.items.iter_mut().find(|i| i.transfer_id == transfer_id) {
                                    if it.status == BatchItemStatus::Error {
                                        b.failed_count = b.failed_count.saturating_sub(1);
                                        it.error = None;
                                    }
                                    it.received_bytes = 0;
                                    it.pct = 0;
                                    it.status = BatchItemStatus::Receiving;
                                }
                            }
                        }
                    } else {
                        g.active_incoming_batch = None;
                        g.active_incoming = Some(IncomingCapsuleState {
                            transfer_id,
                            from_id,
                            from_name: sender_name,
                            kind,
                            filename,
                            mime,
                            size_bytes,
                            received_bytes: 0,
                            pct: 0,
                            via,
                            thumb_base64: None,
                            saved_path: None,
                            saved_folder: None,
                            text_preview: None,
                            full_text: None,
                            status: "receiving".to_string(),
                            error: None,
                            started_at: now_ms(),
                            completed_at: None,
                        });
                    }
                }
                self.arm_incoming_stall_watchdog(30_000);
                self.sync_overlay_window();
                self.broadcast_state();
            }
            ReceiverEvent::UploadProgress {
                transfer_id,
                received_bytes,
                size_bytes,
                pct,
                batch_id,
            } => {
                if self.receiver.is_transfer_aborted(&transfer_id)
                    || self.receiver.is_batch_cancelled(batch_id.as_deref())
                {
                    return;
                }
                let updated = {
                    let mut g = self.state.write().unwrap();
                    if g.incoming_closing {
                        false
                    } else if let Some(ref bid) = batch_id {
                        if let Some(ref mut b) = g.active_incoming_batch {
                            if &b.batch_id == bid && b.status != "cancelled" {
                                if let Some(it) = b.items.iter_mut().find(|i| i.transfer_id == transfer_id) {
                                    if !matches!(it.status, BatchItemStatus::Cancelled | BatchItemStatus::Skipped) {
                                        it.received_bytes = received_bytes;
                                        it.pct = pct;
                                        it.status = BatchItemStatus::Receiving;
                                    }
                                }
                                let sum: u64 = b.items.iter().map(|i| i.received_bytes).sum();
                                b.received_bytes = sum;
                                if b.total_bytes > 0 {
                                    b.pct = ((sum as f64 / b.total_bytes as f64) * 100.0).min(99.0) as u8;
                                }
                                let elapsed_s = (now_ms().saturating_sub(b.started_at) as f64 / 1000.0).max(0.05);
                                b.speed_mbps = (((sum as f64 / (1024.0 * 1024.0)) / elapsed_s) * 10.0).round() / 10.0;
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    } else if let Some(ref mut inc) = g.active_incoming {
                        if inc.transfer_id == transfer_id && inc.error.as_deref() != Some("Cancelled") {
                            inc.received_bytes = received_bytes;
                            inc.size_bytes = size_bytes;
                            inc.pct = pct;
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                };
                if updated {
                    self.touch_incoming_activity();
                    self.broadcast_state();
                }
            }
            ReceiverEvent::UploadComplete {
                transfer_id,
                from_id,
                from_name,
                filename,
                mime,
                kind,
                size_bytes,
                saved_path,
                saved_folder,
                thumb_base64,
                via,
                batch,
            } => {
                let sender_name = from_name.unwrap_or_else(|| {
                    self.state
                        .read()
                        .unwrap()
                        .paired_map
                        .get(&from_id)
                        .map(|p| p.name.clone())
                        .unwrap_or_else(|| from_id.clone())
                });

                // Refresh Explorer parent dir
                if let Some(parent) = Path::new(&saved_path).parent() {
                    win32_native::refresh_explorer(&parent.to_string_lossy());
                }
                // Auto-copy received image to clipboard if single image
                if batch.is_none() && (kind == TransferKind::Image || is_image_mime(&mime, &filename)) {
                    let _ = win32_native::write_clipboard_image_file(&saved_path);
                }

                let (batch_finished, should_auto_open) = {
                    let mut g = self.state.write().unwrap();
                    let auto_open = g.auto_open_received;
                    g.push_history(TransferHistoryItem {
                        id: transfer_id.clone(),
                        direction: "in".to_string(),
                        peer_id: from_id.clone(),
                        peer_name: sender_name.clone(),
                        kind,
                        filename: filename.clone(),
                        size_bytes,
                        via,
                        saved_path: Some(saved_path.clone()),
                        saved_folder: Some(saved_folder.clone()),
                        text_preview: None,
                        thumb_base64: thumb_base64.clone(),
                        ok: true,
                        error: None,
                        timestamp: now_ms(),
                    });

                    if let Some(ref bm) = batch {
                        let mut done = false;
                        if let Some(ref mut b) = g.active_incoming_batch {
                            if b.batch_id == bm.batch_id {
                                if let Some(it) = b.items.iter_mut().find(|i| i.transfer_id == transfer_id) {
                                    it.received_bytes = size_bytes;
                                    it.pct = 100;
                                    it.saved_path = Some(saved_path.clone());
                                    it.saved_folder = Some(saved_folder.clone());
                                    if thumb_base64.is_some() {
                                        it.thumb_base64 = thumb_base64;
                                    }
                                    it.status = BatchItemStatus::Complete;
                                }
                                b.completed_count = b
                                    .items
                                    .iter()
                                    .filter(|i| i.status == BatchItemStatus::Complete)
                                    .count();
                                let terminal = b
                                    .items
                                    .iter()
                                    .filter(|i| {
                                        matches!(
                                            i.status,
                                            BatchItemStatus::Complete
                                                | BatchItemStatus::Skipped
                                                | BatchItemStatus::Error
                                                | BatchItemStatus::Cancelled
                                        )
                                    })
                                    .count();
                                let sum: u64 = b.items.iter().map(|i| i.received_bytes).sum();
                                b.received_bytes = sum;
                                if terminal >= b.total_files {
                                    b.pct = 100;
                                    b.status = "complete".to_string();
                                    b.completed_at = Some(now_ms());
                                    done = true;
                                }
                            }
                        }
                        (done, auto_open && done)
                    } else {
                        g.overlay_mode = OverlayMode::Capsule;
                        g.active_incoming = Some(IncomingCapsuleState {
                            transfer_id,
                            from_id,
                            from_name: sender_name,
                            kind,
                            filename,
                            mime,
                            size_bytes,
                            received_bytes: size_bytes,
                            pct: 100,
                            via,
                            thumb_base64,
                            saved_path: Some(saved_path.clone()),
                            saved_folder: Some(saved_folder),
                            text_preview: None,
                            full_text: None,
                            status: "complete".to_string(),
                            error: None,
                            started_at: now_ms(),
                            completed_at: Some(now_ms()),
                        });
                        (true, auto_open)
                    }
                };

                if should_auto_open {
                    if let Some(parent) = Path::new(&saved_path).parent() {
                        let _ = win32_native::open_path(&parent.to_string_lossy());
                    }
                }
                self.sync_overlay_window();
                if batch_finished {
                    self.disarm_incoming_stall_watchdog();
                    self.schedule_incoming_auto_dismiss();
                } else {
                    self.touch_incoming_activity();
                }
                self.broadcast_state();
            }
            ReceiverEvent::UploadError {
                transfer_id,
                error,
                batch_id,
            } => {
                if self.receiver.is_transfer_aborted(&transfer_id)
                    || self.receiver.is_batch_cancelled(batch_id.as_deref())
                {
                    return;
                }
                let (updated, terminal_done) = {
                    let mut g = self.state.write().unwrap();
                    if g.incoming_closing {
                        (false, false)
                    } else if let Some(ref bid) = batch_id {
                        if let Some(ref mut b) = g.active_incoming_batch {
                            if &b.batch_id == bid && b.status != "cancelled" {
                                if let Some(it) = b.items.iter_mut().find(|i| i.transfer_id == transfer_id) {
                                    if !matches!(it.status, BatchItemStatus::Cancelled | BatchItemStatus::Skipped) {
                                        if it.status != BatchItemStatus::Error {
                                            b.failed_count += 1;
                                        }
                                        it.status = BatchItemStatus::Error;
                                        it.error = Some(error);
                                        let terminal = b
                                            .items
                                            .iter()
                                            .filter(|i| {
                                                matches!(
                                                    i.status,
                                                    BatchItemStatus::Complete
                                                        | BatchItemStatus::Skipped
                                                        | BatchItemStatus::Error
                                                        | BatchItemStatus::Cancelled
                                                )
                                            })
                                            .count();
                                        let mut done = false;
                                        if terminal >= b.total_files {
                                            b.status = if b.completed_count > 0 {
                                                "complete"
                                            } else {
                                                "error"
                                            }
                                            .to_string();
                                            b.completed_at = Some(now_ms());
                                            done = true;
                                        }
                                        (true, done)
                                    } else {
                                        (false, false)
                                    }
                                } else {
                                    (false, false)
                                }
                            } else {
                                (false, false)
                            }
                        } else {
                            (false, false)
                        }
                    } else if let Some(ref mut inc) = g.active_incoming {
                        if inc.transfer_id == transfer_id && inc.error.as_deref() != Some("Cancelled") {
                            inc.status = "error".to_string();
                            inc.error = Some(error);
                            inc.completed_at = Some(now_ms());
                            (true, true)
                        } else {
                            (false, false)
                        }
                    } else {
                        (false, false)
                    }
                };
                if updated {
                    if terminal_done {
                        self.disarm_incoming_stall_watchdog();
                        self.schedule_incoming_auto_dismiss();
                    } else {
                        self.touch_incoming_activity();
                    }
                    self.broadcast_state();
                }
            }
            ReceiverEvent::BatchAnnounce { payload, via } => {
                let items: Vec<IncomingBatchItemState> = payload
                    .items
                    .into_iter()
                    .map(|it| IncomingBatchItemState {
                        index: it.index,
                        transfer_id: it.transfer_id,
                        filename: it.filename,
                        mime: it.mime,
                        kind: it.kind,
                        size_bytes: it.size_bytes,
                        received_bytes: 0,
                        pct: 0,
                        thumb_base64: it.thumb_base64,
                        saved_path: None,
                        saved_folder: None,
                        status: BatchItemStatus::Queued,
                        error: None,
                    })
                    .collect();
                {
                    let mut g = self.state.write().unwrap();
                    self.dismiss_gen.fetch_add(1, Ordering::SeqCst);
                    g.overlay_mode = OverlayMode::Capsule;
                    g.incoming_closing = false;
                    g.active_incoming = None;
                    g.active_incoming_batch = Some(IncomingBatchState {
                        batch_id: payload.batch_id,
                        from_id: payload.from_id,
                        from_name: payload.from_name,
                        via,
                        total_files: payload.total_files,
                        total_bytes: payload.total_bytes,
                        received_bytes: 0,
                        pct: 0,
                        speed_mbps: 0.0,
                        current_index: 0,
                        completed_count: 0,
                        skipped_count: Some(0),
                        failed_count: 0,
                        save_dir: self.current_drop_dir().to_string_lossy().into_owned(),
                        status: "receiving".to_string(),
                        items,
                        started_at: now_ms(),
                        completed_at: None,
                    });
                }
                self.arm_incoming_stall_watchdog(30_000);
                self.sync_overlay_window();
                self.broadcast_state();
            }
            ReceiverEvent::BatchCancel(payload) => {
                let handled_out = self.sender.handle_remote_batch_cancel(&payload);
                if !handled_out {
                    let bid = payload
                        .batch_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty());
                    let tid = payload
                        .transfer_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty());
                    if payload.scope.as_deref() == Some("item") && bid.is_some() && tid.is_some() {
                        let _ = self.skip_incoming_batch_item(bid.unwrap(), tid.unwrap(), false);
                    } else if let Some(b) = bid {
                        let matches_single_not_batch = {
                            let g = self.state.read().unwrap();
                            let batch_matches = g
                                .active_incoming_batch
                                .as_ref()
                                .map(|batch| batch.batch_id == b)
                                .unwrap_or(false);
                            let single_matches = g
                                .active_incoming
                                .as_ref()
                                .map(|inc| inc.transfer_id == b)
                                .unwrap_or(false);
                            single_matches && !batch_matches
                        };
                        if matches_single_not_batch {
                            let _ = self.cancel_incoming_single(b, false);
                        } else {
                            let _ = self.cancel_incoming_batch(b, false);
                        }
                    } else if let Some(t) = tid {
                        let _ = self.cancel_incoming_single(t, false);
                    }
                }
            }
            ReceiverEvent::PairRequest {
                payload,
                remote_ip,
                remote_is_ts,
            } => {
                self.state.write().unwrap().pending_pair = Some(PendingPairEntry {
                    request: PendingPairRequest {
                        request_id: payload.request_id,
                        direction: "incoming".to_string(),
                        peer_id: payload.from_id,
                        peer_name: payload.from_name,
                        peer_kind: payload.from_kind,
                        peer_lan_ip: payload.from_lan_ip,
                        peer_tailscale_ip: payload.from_tailscale_ip,
                        peer_http_port: payload.from_http_port,
                        peer_https_port: payload.https_port,
                        peer_cert_fingerprint: payload.cert_fingerprint,
                        accent_color: payload.accent_color,
                        code: payload.code,
                        created_at: now_ms(),
                    },
                    secret: payload.secret,
                    remote_ip,
                    remote_is_ts,
                });
                self.sync_overlay_window();
                self.broadcast_state();
            }
            ReceiverEvent::PairRespond { payload, .. } => {
                let pending = {
                    let mut g = self.state.write().unwrap();
                    if g.pending_pair
                        .as_ref()
                        .map(|p| p.request.request_id == payload.request_id)
                        .unwrap_or(false)
                    {
                        g.pending_pair.take()
                    } else {
                        None
                    }
                };
                if let Some(entry) = pending {
                    if payload.accepted {
                        let rec = PairedDeviceRecord {
                            device_id: payload.from_id.clone(),
                            name: payload.from_name.clone(),
                            kind: payload.from_kind,
                            shared_secret: entry.secret,
                            lan_ip: if !payload.from_lan_ip.is_empty() {
                                payload.from_lan_ip
                            } else {
                                entry.request.peer_lan_ip
                            },
                            tailscale_ip: if !payload.from_tailscale_ip.is_empty() {
                                payload.from_tailscale_ip
                            } else {
                                entry.request.peer_tailscale_ip
                            },
                            http_port: payload.from_http_port,
                            https_port: payload.https_port.or(entry.request.peer_https_port),
                            cert_fingerprint: payload
                                .cert_fingerprint
                                .or(entry.request.peer_cert_fingerprint),
                            accent_color: payload.accent_color,
                            paired_at: now_ms(),
                        };
                        {
                            let mut g = self.state.write().unwrap();
                            g.paired_map.insert(rec.device_id.clone(), rec.clone());
                            g.active_target_id = Some(rec.device_id.clone());
                            let list: Vec<_> = g.paired_map.values().cloned().collect();
                            save_paired_devices(&self.config.paired_path, &list);
                            save_user_preference(
                                &self.config.config_path,
                                StoredConfig {
                                    active_target_id: Some(rec.device_id),
                                    ..Default::default()
                                },
                            );
                        }
                        self.recompute_devices();
                        return;
                    }
                }
                self.broadcast_state();
            }
            ReceiverEvent::PairUnpair(sender_id) => {
                {
                    let mut g = self.state.write().unwrap();
                    g.paired_map.remove(&sender_id);
                    if g.active_target_id.as_deref() == Some(sender_id.as_str()) {
                        g.active_target_id = g.paired_map.keys().next().cloned();
                    }
                    let list: Vec<_> = g.paired_map.values().cloned().collect();
                    save_paired_devices(&self.config.paired_path, &list);
                }
                self.recompute_devices();
            }
            ReceiverEvent::Clipboard {
                transfer_id,
                from_id,
                from_name,
                text,
                passive,
                hash,
                via,
            } => {
                self.handle_incoming_clipboard(
                    transfer_id,
                    from_id,
                    from_name,
                    text,
                    passive,
                    hash,
                    via,
                );
            }
            ReceiverEvent::WebDropClipboard {
                transfer_id,
                text,
                via,
            } => {
                self.handle_incoming_clipboard(
                    transfer_id,
                    "web-drop".to_string(),
                    "Web Drop".to_string(),
                    text,
                    false,
                    None,
                    via,
                );
            }
            ReceiverEvent::ClipboardImage {
                hash,
                computed_hash,
                bytes,
                ..
            } => {
                {
                    let mut g = self.state.write().unwrap();
                    g.last_incoming_clip_img_hash = hash;
                    g.last_observed_clip_img_hash = computed_hash;
                    g.last_incoming_clip_img_at = now_ms();
                }
                let _ = win32_native::write_clipboard_image_png(&bytes);
            }
            ReceiverEvent::GuestPrompt { request, responder } => {
                self.state.write().unwrap().pending_guest = Some(PendingGuestEntry {
                    request,
                    responder: Some(responder),
                });
                self.sync_overlay_window();
                self.broadcast_state();
            }
            ReceiverEvent::MirroredNotification {
                from_id,
                from_name,
                payload,
            } => {
                self.handle_mirrored_notification(from_id, from_name, payload);
            }
            ReceiverEvent::ContinuityCaptureUpload {
                transfer_id,
                from_id,
                from_name,
                mode,
                filename,
                mime,
                size_bytes,
                saved_path,
                saved_folder,
                thumb_base64,
                clipboard_bytes,
                via,
            } => {
                self.handle_continuity_capture_upload(
                    transfer_id,
                    from_id,
                    from_name,
                    mode,
                    filename,
                    mime,
                    size_bytes,
                    saved_path,
                    saved_folder,
                    thumb_base64,
                    clipboard_bytes,
                    via,
                );
            }
            ReceiverEvent::LocalTabHandoff {
                record,
                should_forward,
            } => {
                self.handle_local_tab_handoff(record, should_forward);
            }
            ReceiverEvent::RemoteTabHandoff {
                from_id,
                from_name,
                payload,
            } => {
                self.handle_remote_tab_handoff(from_id, from_name, payload);
            }
            ReceiverEvent::WirelessAdbHint { payload } => {
                self.wireless_adb.handle_android_hint(payload);
            }
            ReceiverEvent::WebcamUpdated { snapshot } => {
                self.state.write().unwrap().webcam = snapshot;
                self.broadcast_state();
            }
            ReceiverEvent::RemoteDesktopUpdated { snapshot } => {
                self.state.write().unwrap().remote_desktop = snapshot;
                self.broadcast_state();
                self.overlay_sync_wake.notify_one();
                self.hit_test_wake.notify_one();
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn handle_continuity_capture_upload(
        &self,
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
    ) {
        let img_hash = sha256_hex(&clipboard_bytes);
        {
            let mut g = self.state.write().unwrap();
            g.last_incoming_clip_img_hash = img_hash.clone();
            g.last_observed_clip_img_hash = img_hash;
            g.last_incoming_clip_img_at = now_ms();
        }
        if mode == "sketch" && mime.contains("png") {
            let _ = win32_native::write_clipboard_image_png(&clipboard_bytes);
        } else {
            let _ = win32_native::write_clipboard_image_file(&saved_path);
        }
        if let Some(parent) = Path::new(&saved_path).parent() {
            win32_native::refresh_explorer(&parent.to_string_lossy());
        }

        let sender_name = self
            .state
            .read()
            .unwrap()
            .paired_map
            .get(&from_id)
            .map(|p| p.name.clone())
            .unwrap_or(from_name);
        {
            let mut g = self.state.write().unwrap();
            g.overlay_mode = OverlayMode::Capsule;
            g.incoming_closing = false;
            g.cursor_over_card = false;
            g.active_incoming = Some(IncomingCapsuleState {
                transfer_id: transfer_id.clone(),
                from_id: from_id.clone(),
                from_name: sender_name.clone(),
                kind: TransferKind::Image,
                filename: filename.clone(),
                mime,
                size_bytes,
                received_bytes: size_bytes,
                pct: 100,
                via,
                thumb_base64: thumb_base64.clone(),
                saved_path: Some(saved_path.clone()),
                saved_folder: (!saved_folder.is_empty()).then_some(saved_folder.clone()),
                text_preview: Some(match mode.as_str() {
                    "document" => "Document scan copied to clipboard".to_string(),
                    "sketch" => "Transparent sketch PNG copied to clipboard".to_string(),
                    _ => "Photo copied to clipboard".to_string(),
                }),
                full_text: None,
                status: "complete".to_string(),
                error: None,
                started_at: now_ms(),
                completed_at: Some(now_ms()),
            });
            g.push_history(TransferHistoryItem {
                id: transfer_id,
                direction: "in".to_string(),
                peer_id: from_id,
                peer_name: sender_name,
                kind: TransferKind::Image,
                filename,
                size_bytes,
                via,
                saved_path: Some(saved_path),
                saved_folder: (!saved_folder.is_empty()).then_some(saved_folder),
                text_preview: None,
                thumb_base64,
                ok: true,
                error: None,
                timestamp: now_ms(),
            });
        }
        self.sync_overlay_window();
        self.schedule_incoming_auto_dismiss();
        self.broadcast_state();
    }

    pub async fn request_continuity_capture(&self, target_id: &str, mode: &str) -> OkResult {
        let Some(clean_mode) = crate::continuity::sanitize_capture_mode(mode) else {
            return OkResult {
                ok: false,
                error: Some("Unsupported capture mode".to_string()),
            };
        };
        let Some(target) = self.find_device(target_id) else {
            return OkResult {
                ok: false,
                error: Some("Pair with a nearby phone first".to_string()),
            };
        };
        if !target.paired.unwrap_or(false) {
            return OkResult {
                ok: false,
                error: Some("Target device is not paired".to_string()),
            };
        }
        let payload = crate::continuity::ContinuityCaptureRequestPayload {
            request_id: uuid::Uuid::new_v4().to_string(),
            mode: clean_mode.to_string(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
        };
        match self
            .sender
            .post_json_to_peer(
                &target,
                paths::CONTINUITY_CAPTURE_REQUEST,
                &payload,
                4000,
                true,
            )
            .await
        {
            Ok((status, _)) if (200..300).contains(&status) => OkResult {
                ok: true,
                error: None,
            },
            Ok((status, body)) => OkResult {
                ok: false,
                error: Some(format!("HTTP {status}: {body}")),
            },
            Err(err) => OkResult {
                ok: false,
                error: Some(err),
            },
        }
    }

    fn handle_mirrored_notification(
        &self,
        from_id: String,
        from_name: String,
        payload: crate::continuity::MirroredNotificationPayload,
    ) {
        if payload.dismissed {
            self.remove_local_mirrored_notification(&from_id, &payload.key);
            return;
        }
        let sender_name = self
            .state
            .read()
            .unwrap()
            .paired_map
            .get(&from_id)
            .map(|p| p.name.clone())
            .unwrap_or(from_name);
        let id = if payload.id.trim().is_empty() {
            uuid::Uuid::new_v4().to_string()
        } else {
            payload.id.clone()
        };
        let otp_code = payload
            .otp_code
            .filter(|s| !s.trim().is_empty())
            .or_else(|| crate::continuity::extract_otp_code(&payload.title, &payload.text));
        let ttl_ms = crate::continuity::mirrored_notification_ttl_ms(otp_code.is_some());
        let item = crate::continuity::MirroredNotification {
            id: id.clone(),
            key: payload.key.clone(),
            from_id: from_id.clone(),
            from_name: sender_name,
            package_name: payload.package_name,
            app_name: if payload.app_name.trim().is_empty() {
                "Notification".to_string()
            } else {
                payload.app_name
            },
            title: payload.title.chars().take(120).collect(),
            text: payload.text.chars().take(360).collect(),
            timestamp: if payload.timestamp > 0 {
                payload.timestamp
            } else {
                now_ms()
            },
            otp_code,
            can_reply: payload.can_reply,
            reply_hint: payload.reply_hint,
            received_at: now_ms(),
            ttl_ms,
        };
        {
            let mut g = self.state.write().unwrap();
            g.cursor_over_card = false;
            crate::continuity::upsert_mirrored_notification(&mut g.mirrored_notifications, item);
        }
        self.sync_overlay_window();
        self.broadcast_state();

        let st = self.state.clone();
        #[cfg(feature = "tauri-ui")]
        let app_slot = self.app_handle.clone();
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        let app_slot = self.ui_bridge.clone();
        let idle_gen = self.idle_trim_gen.clone();
        let idle_armed = self.idle_teardown_armed.clone();
        spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(ttl_ms)).await;
            // Pause auto-dismiss while user hovers card or types an inline reply (capped at 60s)
            let mut waited_hover_ms = 0u64;
            while waited_hover_ms < 60_000 {
                let (still_present, hovering) = {
                    let g = st.read().unwrap();
                    (
                        g.mirrored_notifications.iter().any(|n| n.id == id),
                        g.cursor_over_card,
                    )
                };
                if !still_present {
                    return;
                }
                if !hovering {
                    if waited_hover_ms > 0 {
                        tokio::time::sleep(Duration::from_millis(1200)).await;
                        if st.read().unwrap().cursor_over_card {
                            waited_hover_ms += 1200;
                            continue;
                        }
                    }
                    break;
                }
                tokio::time::sleep(Duration::from_millis(400)).await;
                waited_hover_ms += 400;
            }
            let (changed, hide) = {
                let mut g = st.write().unwrap();
                let before = g.mirrored_notifications.len();
                g.mirrored_notifications.retain(|n| n.id != id);
                let should_hide = !g.has_visible_overlay_content();
                if should_hide {
                    g.interactive_rects.clear();
                    g.last_overlay_clickable = false;
                    g.cursor_over_card = false;
                }
                (g.mirrored_notifications.len() != before, should_hide)
            };
            if changed {
                let snap = st.read().unwrap().build_snapshot();
                emit_state_slot(&app_slot, &snap);
                if hide {
                    hide_overlay_slot(&app_slot);
                    schedule_idle_teardown(idle_gen, idle_armed, st, app_slot);
                }
            }
        });
    }

    fn remove_local_mirrored_notification(&self, from_id: &str, key: &str) {
        let hide = {
            let mut g = self.state.write().unwrap();
            g.mirrored_notifications
                .retain(|n| !(n.from_id == from_id && n.key == key));
            !g.has_visible_overlay_content()
        };
        self.broadcast_state();
        self.sync_overlay_window();
        if hide {
            #[cfg(feature = "tauri-ui")]
            let app_slot = self.app_handle.clone();
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            let app_slot = self.ui_bridge.clone();
            schedule_idle_teardown(
                self.idle_trim_gen.clone(),
                self.idle_teardown_armed.clone(),
                self.state.clone(),
                app_slot,
            );
        }
    }

    pub fn dismiss_mirrored_notification(&self, from_id: &str, key: &str) -> OkResult {
        self.remove_local_mirrored_notification(from_id, key);
        if let Some(target) = self.find_device(from_id) {
            let sender = self.sender.clone();
            let payload = crate::continuity::NotificationActionPayload {
                key: key.to_string(),
                action: "dismiss".to_string(),
                reply_text: None,
            };
            spawn_bg(async move {
                let _ = sender
                    .post_json_to_peer(
                        &target,
                        paths::CONTINUITY_NOTIFICATION_ACTION,
                        &payload,
                        2500,
                        true,
                    )
                    .await;
            });
        }
        OkResult {
            ok: true,
            error: None,
        }
    }

    pub async fn reply_mirrored_notification(
        &self,
        from_id: &str,
        key: &str,
        reply_text: &str,
    ) -> OkResult {
        let cleaned = reply_text.trim();
        if cleaned.is_empty() {
            return OkResult {
                ok: false,
                error: Some("Reply text is empty".to_string()),
            };
        }
        let Some(target) = self.find_device(from_id) else {
            return OkResult {
                ok: false,
                error: Some("Device offline".to_string()),
            };
        };
        let payload = crate::continuity::NotificationActionPayload {
            key: key.to_string(),
            action: "reply".to_string(),
            reply_text: Some(cleaned.chars().take(512).collect()),
        };
        match self
            .sender
            .post_json_to_peer(
                &target,
                paths::CONTINUITY_NOTIFICATION_ACTION,
                &payload,
                4000,
                true,
            )
            .await
        {
            Ok((status, _)) if (200..300).contains(&status) => {
                self.remove_local_mirrored_notification(from_id, key);
                OkResult {
                    ok: true,
                    error: None,
                }
            }
            Ok((status, body)) => OkResult {
                ok: false,
                error: Some(format!("HTTP {status}: {body}")),
            },
            Err(err) => OkResult {
                ok: false,
                error: Some(err),
            },
        }
    }

    pub fn copy_mirrored_otp(&self, from_id: &str, key: &str, otp: &str) -> OkResult {
        let cleaned = otp.trim();
        if cleaned.is_empty() {
            return OkResult {
                ok: false,
                error: Some("Empty OTP".to_string()),
            };
        }
        let h = sha256_hex(cleaned.as_bytes());
        {
            let mut g = self.state.write().unwrap();
            g.last_incoming_clip_hash = h.clone();
            g.last_observed_clip_hash = h;
            g.last_incoming_clip_at = now_ms();
        }
        let ok = win32_native::write_clipboard_text(cleaned);
        self.remove_local_mirrored_notification(from_id, key);
        OkResult {
            ok,
            error: if ok {
                None
            } else {
                Some("Failed to copy OTP".to_string())
            },
        }
    }

    fn sync_tab_handoff_snapshot(&self) {
        let snap = self.receiver.tab_handoff.snapshot(self.config.http_port);
        {
            let mut g = self.state.write().unwrap();
            g.tab_handoff = snap;
        }
        self.broadcast_state();
    }

    fn handle_local_tab_handoff(
        &self,
        record: Option<crate::tab_handoff::TabHandoffRecord>,
        should_forward: bool,
    ) {
        self.sync_tab_handoff_snapshot();
        if !should_forward {
            return;
        }
        let payload = match record {
            Some(rec) => crate::tab_handoff::TabHandoffPayload {
                url: rec.url,
                title: rec.title,
                browser: rec.browser,
                timestamp: rec.updated_at,
                cleared: false,
            },
            None => crate::tab_handoff::TabHandoffPayload {
                url: String::new(),
                title: String::new(),
                browser: String::new(),
                timestamp: now_ms(),
                cleared: true,
            },
        };
        let targets: Vec<DeviceRecord> = {
            let g = self.state.read().unwrap();
            let mut list: Vec<DeviceRecord> = g
                .enriched_devices
                .iter()
                .filter(|d| {
                    g.paired_map.contains_key(&d.device.device_id)
                        && (d.device.online
                            || !d.device.lan_ip.trim().is_empty()
                            || !d.device.tailscale_ip.trim().is_empty())
                })
                .map(|d| d.device.clone())
                .collect();
            list.sort_by_key(|d| !d.online);
            list.truncate(4);
            list
        };
        if targets.is_empty() {
            return;
        }
        let sender = self.sender.clone();
        spawn_bg(async move {
            for target in targets {
                let _ = sender
                    .post_json_to_peer(&target, paths::CONTINUITY_TAB, &payload, 3000, true)
                    .await;
            }
        });
    }

    fn handle_remote_tab_handoff(
        &self,
        from_id: String,
        from_name: String,
        payload: crate::tab_handoff::TabHandoffPayload,
    ) {
        if let Ok(changed) =
            self.receiver
                .tab_handoff
                .update_remote_tab(&from_id, &from_name, payload)
        {
            if changed {
                self.sync_tab_handoff_snapshot();
            }
        }
    }

    pub fn set_tab_handoff_enabled(&self, enabled: bool) -> bool {
        self.receiver.tab_handoff.set_enabled(enabled);
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                tab_handoff_enabled: Some(enabled),
                ..Default::default()
            },
        );
        self.sync_tab_handoff_snapshot();
        enabled
    }

    pub fn regenerate_tab_handoff_token(&self) -> String {
        let next = self.receiver.tab_handoff.regenerate_token();
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                tab_handoff_token: Some(next.clone()),
                ..Default::default()
            },
        );
        self.sync_tab_handoff_snapshot();
        next
    }

    pub fn open_remote_tab_handoff(&self) -> OkResult {
        let Some(rec) = self.receiver.tab_handoff.active_remote_tab() else {
            return OkResult {
                ok: false,
                error: Some("No active tab handoff available".to_string()),
            };
        };
        let Some((clean_url, _)) = crate::tab_handoff::sanitize_tab_url(&rec.url) else {
            return OkResult {
                ok: false,
                error: Some("Invalid handoff URL".to_string()),
            };
        };
        match win32_native::open_external_url(&clean_url) {
            Ok(()) => OkResult {
                ok: true,
                error: None,
            },
            Err(err) => OkResult {
                ok: false,
                error: Some(err),
            },
        }
    }

    pub fn dismiss_remote_tab_handoff(&self) -> OkResult {
        self.receiver.tab_handoff.dismiss_remote_tab();
        self.sync_tab_handoff_snapshot();
        OkResult {
            ok: true,
            error: None,
        }
    }

    pub fn set_wireless_adb_enabled(&self, enabled: bool) -> crate::wireless_adb::WirelessAdbSnapshot {
        self.wireless_adb.set_enabled(enabled);
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                wireless_adb_enabled: Some(enabled),
                ..Default::default()
            },
        );
        self.wireless_adb.snapshot()
    }

    pub fn set_wireless_adb_auto_connect(&self, enabled: bool) -> crate::wireless_adb::WirelessAdbSnapshot {
        self.wireless_adb.set_auto_connect(enabled);
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                wireless_adb_auto_connect: Some(enabled),
                ..Default::default()
            },
        );
        self.wireless_adb.snapshot()
    }

    /// Asks paired Android phone(s) over authenticated Vela TLS to run a bounded on-device
    /// `NsdManager` discovery for `_adb-tls-pairing._tcp.` / `_adb-tls-connect._tcp.` and push
    /// discovered endpoints back via `/continuity/adb-hint`. Makes QR pairing and auto-connect
    /// work reliably even on routers or Public Wi-Fi profiles that drop LAN multicast mDNS.
    fn request_android_wireless_adb_discovery(&self, mode: &str, duration_ms: u64) {
        let targets: Vec<DeviceRecord> = {
            let g = self.state.read().unwrap();
            let online: Vec<DeviceRecord> = g
                .enriched_devices
                .iter()
                .filter(|d| {
                    d.device.paired.unwrap_or(false)
                        && d.device.kind == DeviceKind::Phone
                        && d.device.online
                })
                .map(|d| d.device.clone())
                .collect();
            if !online.is_empty() {
                online
            } else {
                g.enriched_devices
                    .iter()
                    .filter(|d| {
                        d.device.paired.unwrap_or(false) && d.device.kind == DeviceKind::Phone
                    })
                    .map(|d| d.device.clone())
                    .collect()
            }
        };
        if targets.is_empty() {
            return;
        }
        let sender = self.sender.clone();
        let from_id = self.config.device_id.clone();
        let mode_str = mode.to_string();
        spawn_bg(async move {
            let payload = serde_json::json!({
                "fromId": from_id,
                "mode": mode_str,
                "durationMs": duration_ms,
            });
            for target in targets {
                let _ = sender
                    .post_json_to_peer(
                        &target,
                        paths::CONTINUITY_ADB_DISCOVER,
                        &payload,
                        4_000,
                        true,
                    )
                    .await;
            }
        });
    }

    pub fn wireless_adb_start_qr(&self) -> Result<crate::wireless_adb::WirelessAdbQrSession, String> {
        let session = self.wireless_adb.start_qr_pairing()?;
        self.request_android_wireless_adb_discovery("pairing", 75_000);
        Ok(session)
    }

    pub fn wireless_adb_cancel_qr(&self) -> crate::wireless_adb::WirelessAdbSnapshot {
        self.wireless_adb.cancel_qr_pairing();
        self.request_android_wireless_adb_discovery("stop", 0);
        self.wireless_adb.snapshot()
    }

    pub async fn wireless_adb_pair_code(&self, address: &str, code: &str) -> OkResult {
        let res = self.wireless_adb.pair_with_code(address, code).await;
        if res.ok {
            self.request_android_wireless_adb_discovery("connect", 12_000);
        }
        res
    }

    pub async fn wireless_adb_connect(&self, address: Option<&str>) -> OkResult {
        let explicit_empty = address.map(|a| a.trim().is_empty()).unwrap_or(true);
        if explicit_empty && self.wireless_adb.snapshot().discovered_connect.is_empty() {
            self.request_android_wireless_adb_discovery("connect", 8_000);
            for _ in 0..12 {
                tokio::time::sleep(Duration::from_millis(150)).await;
                let snap = self.wireless_adb.snapshot();
                if !snap.connected_devices.is_empty() || !snap.discovered_connect.is_empty() {
                    break;
                }
            }
        }
        self.wireless_adb.connect_now(address).await
    }

    pub async fn wireless_adb_disconnect(&self) -> OkResult {
        self.wireless_adb.disconnect_all().await
    }

    pub fn wireless_adb_scan(&self) -> crate::wireless_adb::WirelessAdbSnapshot {
        self.wireless_adb.trigger_scan_now();
        self.request_android_wireless_adb_discovery("connect", 8_000);
        self.wireless_adb.snapshot()
    }

    pub async fn wireless_adb_grant_secure_settings(&self, serial: Option<&str>) -> OkResult {
        self.wireless_adb.grant_write_secure_settings(serial).await
    }

    pub async fn webcam_start(
        &self,
        target_id: &str,
        facing: &str,
        width: u16,
        height: u16,
        fps: u16,
    ) -> OkResult {
        let Some(target) = self.find_device(target_id) else {
            return OkResult {
                ok: false,
                error: Some("Pair with an online phone first".to_string()),
            };
        };
        if !target.paired.unwrap_or(false) {
            return OkResult {
                ok: false,
                error: Some("Target device is not paired".to_string()),
            };
        }

        let tls_cfg = match crate::tls::build_server_tls_config(&self.tls_identity) {
            Ok(c) => c,
            Err(e) => {
                return OkResult {
                    ok: false,
                    error: Some(e),
                };
            }
        };

        let tx = self.receiver.event_tx.clone();
        let on_update: Arc<dyn Fn(crate::webcam::WebcamSnapshot) + Send + Sync> =
            Arc::new(move |snapshot| {
                let _ = tx.send(ReceiverEvent::WebcamUpdated { snapshot });
            });

        let info = match self
            .webcam
            .start_session(
                tls_cfg,
                target.device_id.clone(),
                target.name.clone(),
                width,
                height,
                fps,
                facing.to_string(),
                on_update,
            )
            .await
        {
            Ok(i) => i,
            Err(err) => {
                let snap = self.webcam.refresh_driver_status();
                self.state.write().unwrap().webcam = snap;
                self.broadcast_state();
                return OkResult {
                    ok: false,
                    error: Some(err),
                };
            }
        };

        let payload = crate::webcam::WebcamRequestPayload {
            session_id: info.session_id.clone(),
            action: "start".to_string(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            stream_port: info.stream_port,
            session_token: info.session_token,
            width: info.width,
            height: info.height,
            fps: info.fps,
            bitrate_kbps: info.bitrate_kbps,
            facing: info.facing,
            rotation: 0,
        };

        match self
            .sender
            .post_json_to_peer(
                &target,
                paths::CONTINUITY_WEBCAM_REQUEST,
                &payload,
                4500,
                true,
            )
            .await
        {
            Ok((status, _)) if (200..300).contains(&status) => OkResult {
                ok: true,
                error: None,
            },
            Ok((status, body)) => {
                let snap = self.webcam.stop_session(None);
                self.state.write().unwrap().webcam = snap;
                self.broadcast_state();
                OkResult {
                    ok: false,
                    error: Some(format!("Phone rejected webcam request (HTTP {status}: {body})")),
                }
            }
            Err(err) => {
                let snap = self.webcam.stop_session(None);
                self.state.write().unwrap().webcam = snap;
                self.broadcast_state();
                OkResult {
                    ok: false,
                    error: Some(err),
                }
            }
        }
    }

    pub async fn webcam_stop(&self) -> OkResult {
        let active_peer = self.webcam.active_peer_and_session();
        let snap = self.webcam.stop_session(None);
        self.state.write().unwrap().webcam = snap;
        self.broadcast_state();

        if let Some((peer_id, session_id)) = active_peer {
            if let Some(target) = self.find_device(&peer_id) {
                let payload = crate::webcam::WebcamRequestPayload {
                    session_id,
                    action: "stop".to_string(),
                    from_id: self.config.device_id.clone(),
                    from_name: self.config.name.clone(),
                    stream_port: 0,
                    session_token: String::new(),
                    width: 0,
                    height: 0,
                    fps: 0,
                    bitrate_kbps: 0,
                    facing: String::new(),
                    rotation: 0,
                };
                let _ = self
                    .sender
                    .post_json_to_peer(
                        &target,
                        paths::CONTINUITY_WEBCAM_REQUEST,
                        &payload,
                        2000,
                        true,
                    )
                    .await;
            }
        }

        OkResult {
            ok: true,
            error: None,
        }
    }

    pub fn webcam_switch_camera(&self) -> crate::webcam::WebcamSnapshot {
        let _ = self.webcam.toggle_facing_local();
        let snap = self.webcam.snapshot();
        self.state.write().unwrap().webcam = snap.clone();
        self.broadcast_state();
        snap
    }

    pub fn webcam_rotate(&self) -> crate::webcam::WebcamSnapshot {
        let _ = self.webcam.rotate_local();
        let snap = self.webcam.snapshot();
        self.state.write().unwrap().webcam = snap.clone();
        self.broadcast_state();
        snap
    }

    pub fn webcam_toggle_mirror(&self) -> crate::webcam::WebcamSnapshot {
        let _ = self.webcam.toggle_mirror_local();
        let snap = self.webcam.snapshot();
        self.state.write().unwrap().webcam = snap.clone();
        self.broadcast_state();
        snap
    }

    pub async fn webcam_register_driver(&self) -> OkResult {
        let _ = self.webcam_stop().await;
        let res = tokio::task::spawn_blocking(crate::webcam::register_platform_virtual_camera)
            .await
            .unwrap_or_else(|e| Err(format!("Registration task failed: {e}")));
        let snap = self.webcam.refresh_driver_status();
        self.state.write().unwrap().webcam = snap;
        self.broadcast_state();
        match res {
            Ok(_) => OkResult {
                ok: true,
                error: None,
            },
            Err(e) => OkResult {
                ok: false,
                error: Some(e),
            },
        }
    }

    pub async fn webcam_unregister_driver(&self) -> OkResult {
        let _ = self.webcam_stop().await;
        let res = tokio::task::spawn_blocking(crate::webcam::unregister_platform_virtual_camera)
            .await
            .unwrap_or_else(|e| Err(format!("Unregistration task failed: {e}")));
        let snap = self.webcam.refresh_driver_status();
        self.state.write().unwrap().webcam = snap;
        self.broadcast_state();
        match res {
            Ok(_) => OkResult {
                ok: true,
                error: None,
            },
            Err(e) => OkResult {
                ok: false,
                error: Some(e),
            },
        }
    }

    // ==================== 10.4 PHONE MIRRORING ====================

    pub fn show_mirror_window(self: &Arc<Self>, title: &str) {
        #[cfg(feature = "tauri-ui")]
        {
            let Some(app) = self.app_handle.read().unwrap().clone() else {
                return;
            };
            self.cancel_idle_teardown();
            if let Some(existing) = app.get_webview_window("mirror") {
                let _ = existing.show();
                let _ = existing.set_focus();
                self.broadcast_state();
                return;
            }
            let builder = WebviewWindowBuilder::new(
                &app,
                "mirror",
                WebviewUrl::App("index.html#mirror".into()),
            )
            .title(title)
            .inner_size(400.0, 820.0)
            .min_inner_size(320.0, 560.0)
            .resizable(true)
            .decorations(true)
            .visible(true);

            if let Ok(win) = builder.build() {
                let core_close = self.clone();
                win.on_window_event(move |ev| {
                    if matches!(
                        ev,
                        tauri::WindowEvent::CloseRequested { .. }
                            | tauri::WindowEvent::Destroyed
                    ) {
                        let _ = core_close.phone_mirror.stop_session();
                        core_close.schedule_idle_trim();
                    }
                });
                let _ = win.set_focus();
                self.broadcast_state();
            }
        }
        #[cfg(not(feature = "tauri-ui"))]
        let _ = title;
    }

    pub fn close_mirror_window(&self) {
        #[cfg(feature = "tauri-ui")]
        if let Some(app) = self.app_handle.read().unwrap().as_ref() {
            if let Some(win) = app.get_webview_window("mirror") {
                let _ = win.destroy();
            }
        }
        self.schedule_idle_trim();
    }

    pub async fn mirror_start(
        self: &Arc<Self>,
        opts: crate::phone_mirror::PhoneMirrorStartOptions,
    ) -> Result<crate::phone_mirror::PhoneMirrorSnapshot, String> {
        let mut connected = self.wireless_adb.snapshot().connected_devices;
        if connected.is_empty() && opts.serial.is_none() {
            // Ask paired phone via TLS for its local Wireless ADB port (works on multicast-blocked Wi-Fi)
            let _ = self.wireless_adb_connect(None).await;
            connected = self.wireless_adb.snapshot().connected_devices;
        }
        let mut resolved_opts = opts;
        if resolved_opts.device_name.is_none() {
            resolved_opts.device_name = self
                .state
                .read()
                .unwrap()
                .enriched_devices
                .iter()
                .find(|d| d.device.kind == DeviceKind::Phone && d.device.online)
                .map(|d| d.device.name.clone());
        }
        let title = resolved_opts
            .device_name
            .as_deref()
            .map(|n| format!("Vela Mirror - {n}"))
            .unwrap_or_else(|| "Vela Mirror".to_string());
        let snap = self
            .phone_mirror
            .start_session(resolved_opts, connected)
            .await?;
        self.show_mirror_window(&title);
        Ok(snap)
    }

    pub fn mirror_stop(&self) -> crate::phone_mirror::PhoneMirrorSnapshot {
        let snap = self.phone_mirror.stop_session();
        self.close_mirror_window();
        snap
    }

    pub fn mirror_set_screen_off(
        &self,
        off: bool,
    ) -> Result<crate::phone_mirror::PhoneMirrorSnapshot, String> {
        self.phone_mirror.set_screen_off(off)
    }

    pub fn mirror_input(&self, event: crate::phone_mirror::MirrorInputEvent) -> bool {
        self.phone_mirror.handle_input(event)
    }

    // ==================== 11. PC -> HP REMOTE DESKTOP ====================

    pub fn remote_desktop_stop(&self) -> crate::remote_desktop::RemoteDesktopSnapshot {
        let snap = self.remote_desktop.stop_session(None, None);
        self.state.write().unwrap().remote_desktop = snap.clone();
        self.broadcast_state();
        self.overlay_sync_wake.notify_one();
        self.hit_test_wake.notify_one();
        snap
    }

    pub fn remote_desktop_set_privacy(
        &self,
        enable: bool,
    ) -> crate::remote_desktop::RemoteDesktopSnapshot {
        let snap = self.remote_desktop.set_privacy(enable, None);
        self.state.write().unwrap().remote_desktop = snap.clone();
        self.broadcast_state();
        snap
    }

    // ==================== 10.6a PC -> HP UNIVERSAL CONTROL ====================

    pub async fn set_universal_control_enabled(
        &self,
        enabled: bool,
    ) -> crate::universal_control::UniversalControlSnapshot {
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                universal_control_enabled: Some(enabled),
                ..Default::default()
            },
        );
        let serial = self
            .wireless_adb
            .snapshot()
            .connected_devices
            .into_iter()
            .next();
        let phone_name = self
            .state
            .read()
            .unwrap()
            .enriched_devices
            .iter()
            .find(|d| d.device.kind == DeviceKind::Phone && d.device.online)
            .map(|d| d.device.name.clone());
        self.universal_control
            .set_enabled(enabled, serial, phone_name)
            .await
    }

    pub fn set_universal_control_edge(
        &self,
        edge: &str,
    ) -> crate::universal_control::UniversalControlSnapshot {
        let snap = self.universal_control.set_edge(edge);
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                universal_control_edge: Some(snap.edge.clone()),
                ..Default::default()
            },
        );
        snap
    }

    pub fn set_universal_control_sensitivity(
        &self,
        sensitivity: f32,
    ) -> crate::universal_control::UniversalControlSnapshot {
        let snap = self.universal_control.set_sensitivity(sensitivity);
        save_user_preference(
            &self.config.config_path,
            StoredConfig {
                universal_control_sensitivity: Some(snap.sensitivity),
                ..Default::default()
            },
        );
        snap
    }

    pub fn universal_control_engage(
        &self,
    ) -> Result<crate::universal_control::UniversalControlSnapshot, String> {
        self.universal_control.engage_manual()
    }

    pub fn universal_control_release(
        &self,
    ) -> crate::universal_control::UniversalControlSnapshot {
        self.universal_control.release_control()
    }

    #[allow(clippy::too_many_arguments)]
    fn handle_incoming_clipboard(
        &self,
        transfer_id: String,
        from_id: String,
        from_name: String,
        text: String,
        passive: bool,
        hash: Option<String>,
        via: TransferVia,
    ) {
        let h = hash.unwrap_or_else(|| sha256_hex(text.as_bytes()));
        let is_link = extract_single_handoff_url(&text).is_some();
        {
            let mut g = self.state.write().unwrap();
            g.last_incoming_clip_hash = h.clone();
            g.last_observed_clip_hash = h;
            g.last_incoming_clip_at = now_ms();
        }
        let _ = win32_native::write_clipboard_text(&text);

        let sender_name = self
            .state
            .read()
            .unwrap()
            .paired_map
            .get(&from_id)
            .map(|p| p.name.clone())
            .unwrap_or(from_name);
        let preview: String = text.trim().chars().take(120).collect();

        if passive && !is_link {
            let nid = uuid::Uuid::new_v4().to_string();
            self.state.write().unwrap().passive_notice = Some(PassiveNotice {
                id: nid.clone(),
                text: format!("Clipboard synced from {sender_name}"),
            });
            self.sync_overlay_window();
            self.broadcast_state();
            let st = self.state.clone();
            #[cfg(feature = "tauri-ui")]
            let app_slot = self.app_handle.clone();
            #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
            let app_slot = self.ui_bridge.clone();
            let idle_gen = self.idle_trim_gen.clone();
            let idle_armed = self.idle_teardown_armed.clone();
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_millis(2200)).await;
                let hide = {
                    let mut g = st.write().unwrap();
                    if g.passive_notice.as_ref().map(|n| n.id == nid).unwrap_or(false) {
                        g.passive_notice = None;
                    }
                    !g.has_visible_overlay_content()
                };
                let snap = st.read().unwrap().build_snapshot();
                emit_state_slot(&app_slot, &snap);
                if hide {
                    hide_overlay_slot(&app_slot);
                    schedule_idle_teardown(idle_gen, idle_armed, st, app_slot);
                }
            });
        } else {
            {
                let mut g = self.state.write().unwrap();
                g.overlay_mode = OverlayMode::Capsule;
                g.incoming_closing = false;
                g.active_incoming = Some(IncomingCapsuleState {
                    transfer_id: transfer_id.clone(),
                    from_id: from_id.clone(),
                    from_name: sender_name.clone(),
                    kind: TransferKind::Clipboard,
                    filename: if is_link {
                        "Link".to_string()
                    } else {
                        "Clipboard".to_string()
                    },
                    mime: "text/plain".to_string(),
                    size_bytes: text.len() as u64,
                    received_bytes: text.len() as u64,
                    pct: 100,
                    via,
                    thumb_base64: None,
                    saved_path: None,
                    saved_folder: None,
                    text_preview: Some(preview.clone()),
                    full_text: Some(text.clone()),
                    status: "complete".to_string(),
                    error: None,
                    started_at: now_ms(),
                    completed_at: Some(now_ms()),
                });
                g.push_history(TransferHistoryItem {
                    id: transfer_id,
                    direction: "in".to_string(),
                    peer_id: from_id,
                    peer_name: sender_name,
                    kind: TransferKind::Clipboard,
                    filename: if is_link {
                        "Link".to_string()
                    } else {
                        "Clipboard".to_string()
                    },
                    size_bytes: text.len() as u64,
                    via,
                    saved_path: None,
                    saved_folder: None,
                    text_preview: Some(preview),
                    thumb_base64: None,
                    ok: true,
                    error: None,
                    timestamp: now_ms(),
                });
            }
            self.sync_overlay_window();
            self.schedule_incoming_auto_dismiss();
            self.broadcast_state();
        }
    }
}

fn scaled_px(logical: i32, mon: win32_native::ScreenBounds) -> i32 {
    let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
    (logical as f64 * scale).round() as i32
}

#[cfg(all(feature = "tauri-ui", windows))]
fn window_hwnd(win: &WebviewWindow) -> Option<isize> {
    win.hwnd().ok().map(|h| h.0 as isize)
}

#[cfg(all(feature = "tauri-ui", not(windows)))]
fn window_hwnd(_win: &WebviewWindow) -> Option<isize> {
    None
}

/// Cancellable 6-second idle teardown: destroys `overlay` WebView2 (or exits `veladrop-ui` on Linux)
/// once idle so ALL WebKit/WebView child processes terminate and total RAM drops straight back to ~12-20 MB!
fn schedule_idle_teardown(
    idle_gen: Arc<AtomicU64>,
    idle_armed: Arc<AtomicBool>,
    state: SharedState,
    app_slot: AppSlot,
) {
    #[cfg(feature = "tauri-ui")]
    let has_ui = {
        let has_overlay = app_slot
            .read()
            .unwrap()
            .as_ref()
            .map(|a| a.get_webview_window("overlay").is_some())
            .unwrap_or(false);
        if !has_overlay {
            let popover_gone = app_slot
                .read()
                .unwrap()
                .as_ref()
                .map(|a| a.get_webview_window("popover").is_none())
                .unwrap_or(true);
            if popover_gone {
                spawn_bg(async move {
                    tokio::time::sleep(Duration::from_secs(1)).await;
                    win32_native::trim_process_working_set();
                });
            }
        }
        has_overlay
    };

    #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
    let has_ui = {
        let has_proc = app_slot.has_ui_process();
        if !has_proc {
            spawn_bg(async move {
                tokio::time::sleep(Duration::from_secs(1)).await;
                win32_native::trim_process_working_set();
            });
        }
        has_proc
    };

    if !has_ui {
        return;
    }

    // Do NOT reset an already-running 6s countdown on periodic probe broadcasts!
    if idle_armed
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return;
    }

    let my_gen = idle_gen.fetch_add(1, Ordering::SeqCst) + 1;
    spawn_bg(async move {
        tokio::time::sleep(Duration::from_secs(30)).await;
        if idle_gen.load(Ordering::SeqCst) != my_gen {
            return;
        }
        #[cfg(feature = "tauri-ui")]
        {
            let still_idle = !state.read().unwrap().has_visible_overlay_content();
            if !still_idle {
                idle_armed.store(false, Ordering::SeqCst);
                return;
            }
            if let Some(app) = app_slot.read().unwrap().as_ref() {
                if let Some(ov) = app.get_webview_window("overlay") {
                    if let Some(hwnd) = window_hwnd(&ov) {
                        win32_native::hide_overlay_click_through(hwnd);
                        win32_native::remove_overlay_noactivate_subclass(hwnd);
                    }
                    let _ = ov.destroy();
                }
            }
            idle_armed.store(false, Ordering::SeqCst);

            // Trim host working set 1s after WebView2 teardown settles
            tokio::time::sleep(Duration::from_secs(1)).await;
            if idle_gen.load(Ordering::SeqCst) == my_gen {
                win32_native::trim_process_working_set();
            }
        }
        #[cfg(all(target_os = "linux", feature = "linux-daemon"))]
        {
            let still_idle = !state.read().unwrap().has_visible_overlay_content()
                && !app_slot.is_popover_open()
                && !app_slot.is_overlay_visible()
                && !app_slot.is_dialog_open();
            if !still_idle {
                idle_armed.store(false, Ordering::SeqCst);
                return;
            }
            app_slot.shutdown_ui_now().await;
            idle_armed.store(false, Ordering::SeqCst);
        }
    });
}

pub(crate) async fn run_drag_end_grace_after(
    core: Arc<VelaCore>,
    expected_gen: u64,
    grace_ms: u64,
) -> bool {
    tokio::time::sleep(Duration::from_millis(grace_ms)).await;
    core.finish_drag_end_if_unclaimed(expected_gen)
}
