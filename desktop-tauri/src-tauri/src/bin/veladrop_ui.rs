//! On-demand Tauri + WebKitGTK UI helper (`/usr/lib/veladrop/veladrop-ui`).
//! Spawned by the headless `veladrop` daemon only when Popover or Overlay is needed,
//! and exits automatically after 6s of idle so WebKitGTK/Mesa RAM drops to 0 MB.

#[cfg(all(not(debug_assertions), not(feature = "custom-protocol")))]
compile_error!(
    "Release builds of veladrop-ui must enable --features custom-protocol so desktop-tauri/dist assets are embedded"
);

#[cfg(not(target_os = "linux"))]
fn main() {}

#[cfg(target_os = "linux")]
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Write};
use std::os::unix::net::UnixStream;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;
use tauri::{Emitter, Manager, State, WebviewUrl, WebviewWindow, WebviewWindowBuilder};
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, ShortcutState};
use tokio::sync::oneshot;
use vela_desktop_lib::core::{OVERLAY_HEIGHT, POPOVER_HEIGHT, POPOVER_WIDTH};
use vela_desktop_lib::linux_ipc::{ipc_socket_path, ClientHello, DaemonToUi, UiToDaemon};
use vela_desktop_lib::linux_native;
use vela_desktop_lib::protocol::{CopyItemPayload, DesktopStateSnapshot, InteractiveRect};

struct UiBridgeClient {
    writer: Mutex<Option<UnixStream>>,
    next_id: AtomicU64,
    pending: Mutex<HashMap<u64, oneshot::Sender<Result<serde_json::Value, String>>>>,
    latest_snapshot: RwLock<Option<DesktopStateSnapshot>>,
    popover_open: AtomicBool,
    overlay_visible: AtomicBool,
    overlay_portal: AtomicBool,
    overlay_full_interactive: AtomicBool,
    dialog_open: AtomicBool,
    escape_registered: AtomicBool,
}

impl UiBridgeClient {
    fn connect() -> Result<(Arc<Self>, UnixStream), String> {
        let sock = ipc_socket_path();
        let mut stream = UnixStream::connect(&sock)
            .map_err(|e| format!("Failed to connect to Vela daemon at {}: {e}", sock.display()))?;
        let hello = serde_json::to_string(&ClientHello::Ui).unwrap() + "\n";
        stream
            .write_all(hello.as_bytes())
            .and_then(|_| stream.flush())
            .map_err(|e| format!("Failed to send UI handshake: {e}"))?;

        let read_stream = stream
            .try_clone()
            .map_err(|e| format!("Failed to clone IPC stream: {e}"))?;

        let client = Arc::new(Self {
            writer: Mutex::new(Some(stream)),
            next_id: AtomicU64::new(1),
            pending: Mutex::new(HashMap::new()),
            latest_snapshot: RwLock::new(None),
            popover_open: AtomicBool::new(false),
            overlay_visible: AtomicBool::new(false),
            overlay_portal: AtomicBool::new(false),
            overlay_full_interactive: AtomicBool::new(false),
            dialog_open: AtomicBool::new(false),
            escape_registered: AtomicBool::new(false),
        });
        Ok((client, read_stream))
    }

    fn send_msg(&self, msg: &UiToDaemon) {
        let Ok(json) = serde_json::to_string(msg) else {
            return;
        };
        if let Some(w) = self.writer.lock().unwrap().as_mut() {
            let _ = w.write_all(json.as_bytes());
            let _ = w.write_all(b"\n");
            let _ = w.flush();
        }
    }

    async fn rpc_raw(
        &self,
        cmd: &str,
        args: serde_json::Value,
    ) -> Result<serde_json::Value, String> {
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = oneshot::channel();
        self.pending.lock().unwrap().insert(id, tx);
        self.send_msg(&UiToDaemon::Rpc {
            id,
            cmd: cmd.to_string(),
            args,
        });
        match tokio::time::timeout(Duration::from_secs(30), rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err("Daemon IPC channel closed".to_string()),
            Err(_) => {
                self.pending.lock().unwrap().remove(&id);
                Err(format!("RPC timed out: {cmd}"))
            }
        }
    }

    fn fire_and_forget(&self, cmd: &str, args: serde_json::Value) {
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        self.send_msg(&UiToDaemon::Rpc {
            id,
            cmd: cmd.to_string(),
            args,
        });
    }

    fn set_dialog_open(&self, open: bool) {
        self.dialog_open.store(open, Ordering::SeqCst);
        self.send_msg(&UiToDaemon::SetDialogOpen { open });
    }
}

fn exit_clean(app: &tauri::AppHandle) {
    std::thread::spawn(|| {
        std::thread::sleep(Duration::from_millis(150));
        std::process::exit(0);
    });
    let app_m = app.clone();
    let _ = app.run_on_main_thread(move || {
        app_m.exit(0);
    });
}

fn notify_popover_closed(client: &Arc<UiBridgeClient>) {
    if client.popover_open.swap(false, Ordering::SeqCst) {
        client.send_msg(&UiToDaemon::PopoverClosed);
    }
}

fn show_popover_window(app: &tauri::AppHandle, client: &Arc<UiBridgeClient>) {
    client.popover_open.store(true, Ordering::SeqCst);
    if let Some(existing) = app.get_webview_window("popover") {
        let _ = existing.show();
        let _ = existing.set_focus();
        if let Some(ref snap) = *client.latest_snapshot.read().unwrap() {
            let _ = app.emit("vela:state", snap);
        }
        return;
    }

    let wa = linux_native::primary_work_area();
    let scale = (wa.scale_factor_x100.max(100) as f64) / 100.0;
    let x = ((wa.x + wa.width) as f64 / scale - POPOVER_WIDTH - 14.0).max(8.0);
    let y = ((wa.y + wa.height) as f64 / scale - POPOVER_HEIGHT - 12.0).max(8.0);

    let builder = WebviewWindowBuilder::new(app, "popover", WebviewUrl::App("index.html#popover".into()))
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
        let app_c = app.clone();
        let client_c = client.clone();
        let opened_at = std::time::Instant::now();
        win.on_window_event(move |ev| match ev {
            tauri::WindowEvent::Focused(false) => {
                if opened_at.elapsed() < Duration::from_millis(280) {
                    return;
                }
                if !client_c.dialog_open.load(Ordering::SeqCst) {
                    hide_popover_window(&app_c, &client_c);
                }
            }
            tauri::WindowEvent::CloseRequested { .. } | tauri::WindowEvent::Destroyed => {
                notify_popover_closed(&client_c);
            }
            _ => {}
        });
        if let Some(ref snap) = *client.latest_snapshot.read().unwrap() {
            let _ = app.emit("vela:state", snap);
        }
    }
}

fn hide_popover_window(app: &tauri::AppHandle, client: &Arc<UiBridgeClient>) {
    if let Some(win) = app.get_webview_window("popover") {
        let _ = win.destroy();
    }
    notify_popover_closed(client);
}

fn ensure_overlay_window(app: &tauri::AppHandle, client: &Arc<UiBridgeClient>) -> Option<WebviewWindow> {
    if let Some(existing) = app.get_webview_window("overlay") {
        return Some(existing);
    }

    let mon = linux_native::primary_monitor_bounds();
    let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
    let logical_x = mon.x as f64 / scale;
    let logical_y = mon.y as f64 / scale;
    let logical_w = (mon.width as f64 / scale).max(320.0);

    let win = WebviewWindowBuilder::new(app, "overlay", WebviewUrl::App("index.html#overlay".into()))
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

    linux_native::setup_linux_overlay_window(&win);

    let client_c = client.clone();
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
                        client_c.send_msg(&UiToDaemon::OverlayDragEnter { paths: str_paths });
                    }
                }
                tauri::DragDropEvent::Drop { paths, .. } => {
                    let str_paths: Vec<String> = paths
                        .iter()
                        .map(|p| p.to_string_lossy().into_owned())
                        .filter(|s| !s.is_empty())
                        .collect();
                    client_c.send_msg(&UiToDaemon::OverlayDragDrop { paths: str_paths });
                }
                tauri::DragDropEvent::Leave => {
                    client_c.send_msg(&UiToDaemon::OverlayDragLeave);
                }
                _ => {}
            }
        }
    });

    if let Some(ref snap) = *client.latest_snapshot.read().unwrap() {
        let _ = app.emit("vela:state", snap);
    }
    let app_pulse = app.clone();
    let client_pulse = client.clone();
    std::thread::spawn(move || {
        for delay_ms in [80u64, 240u64] {
            std::thread::sleep(Duration::from_millis(delay_ms));
            if let Some(ref snap) = *client_pulse.latest_snapshot.read().unwrap() {
                let _ = app_pulse.emit("vela:state", snap);
            }
        }
    });
    Some(win)
}

fn sync_overlay_from_daemon(
    app: &tauri::AppHandle,
    client: &Arc<UiBridgeClient>,
    visible: bool,
    portal: bool,
    full_interactive: bool,
    rects: Vec<InteractiveRect>,
) {
    client.overlay_visible.store(visible, Ordering::SeqCst);
    client.overlay_portal.store(portal, Ordering::SeqCst);
    client
        .overlay_full_interactive
        .store(full_interactive, Ordering::SeqCst);
    if visible {
        if let Some(ov) = ensure_overlay_window(app, client) {
            let _ = ov.set_ignore_cursor_events(!full_interactive && !portal);
            linux_native::show_linux_overlay(&ov, &rects, full_interactive || portal);
        }
        if portal {
            if !client.escape_registered.swap(true, Ordering::SeqCst) {
                let _ = app.global_shortcut().register("Escape");
            }
        } else if client.escape_registered.swap(false, Ordering::SeqCst) {
            let _ = app.global_shortcut().unregister("Escape");
        }
    } else {
        if client.escape_registered.swap(false, Ordering::SeqCst) {
            let _ = app.global_shortcut().unregister("Escape");
        }
        if let Some(ov) = app.get_webview_window("overlay") {
            let _ = ov.set_ignore_cursor_events(true);
            linux_native::hide_linux_overlay(&ov);
            let _ = ov.hide();
        }
    }
}

#[tauri::command]
async fn vela_get_state(client: State<'_, Arc<UiBridgeClient>>) -> Result<serde_json::Value, String> {
    if let Some(ref snap) = *client.latest_snapshot.read().unwrap() {
        return Ok(serde_json::to_value(snap).unwrap());
    }
    client.rpc_raw("vela_get_state", serde_json::json!({})).await
}

#[tauri::command]
fn vela_overlay_ignore_mouse(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
    ignore: bool,
) {
    if !(ignore && client.overlay_portal.load(Ordering::SeqCst)) {
        if let Some(ov) = app.get_webview_window("overlay") {
            linux_native::apply_linux_overlay_input_rects(&ov, &[], !ignore);
        }
    }
    client.fire_and_forget("vela_overlay_ignore_mouse", serde_json::json!({ "ignore": ignore }));
}

#[tauri::command]
fn vela_set_interactive_rects(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
    rects: Vec<InteractiveRect>,
) {
    if !client.overlay_portal.load(Ordering::SeqCst)
        && !client.overlay_full_interactive.load(Ordering::SeqCst)
    {
        if let Some(ov) = app.get_webview_window("overlay") {
            linux_native::apply_linux_overlay_input_rects(&ov, &rects, false);
        }
    }
    client.fire_and_forget("vela_set_interactive_rects", serde_json::json!({ "rects": rects }));
}

#[tauri::command]
fn vela_confirm_file_drag(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_confirm_file_drag", serde_json::json!({}));
}

#[tauri::command]
fn vela_close_portal(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_close_portal", serde_json::json!({}));
}

#[tauri::command]
fn vela_open_portal(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_open_portal", serde_json::json!({}));
}

#[tauri::command]
fn vela_begin_incoming_close(
    client: State<'_, Arc<UiBridgeClient>>,
    transfer_id: Option<String>,
) {
    client.fire_and_forget(
        "vela_begin_incoming_close",
        serde_json::json!({ "transferId": transfer_id }),
    );
}

#[tauri::command]
fn vela_dismiss_capsule(client: State<'_, Arc<UiBridgeClient>>, transfer_id: Option<String>) {
    client.fire_and_forget(
        "vela_dismiss_capsule",
        serde_json::json!({ "transferId": transfer_id }),
    );
}

#[tauri::command]
async fn vela_get_cached_drag_paths(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_get_cached_drag_paths", serde_json::json!({}))
        .await
}

#[tauri::command]
fn vela_portal_drop(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_portal_drop", serde_json::json!({}));
}

#[tauri::command]
async fn vela_send_files(
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
    file_paths: Vec<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_send_files",
            serde_json::json!({ "targetId": target_id, "filePaths": file_paths }),
        )
        .await
}

#[tauri::command]
async fn vela_pick_and_send_files(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
) -> Result<serde_json::Value, String> {
    client.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog().file().set_title("Send Files").blocking_pick_files()
    })
    .await
    .ok()
    .flatten();
    client.set_dialog_open(false);

    let Some(paths) = picked else {
        return Ok(serde_json::json!({ "ok": false, "error": "Cancelled" }));
    };
    let strings: Vec<String> = paths
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    if strings.is_empty() {
        return Ok(serde_json::json!({ "ok": false, "error": "Cancelled" }));
    }
    client
        .rpc_raw(
            "vela_send_files",
            serde_json::json!({ "targetId": target_id, "filePaths": strings }),
        )
        .await
}

#[tauri::command]
async fn vela_pick_and_send_folder(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
) -> Result<serde_json::Value, String> {
    client.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog().file().set_title("Send Folder").blocking_pick_folders()
    })
    .await
    .ok()
    .flatten();
    client.set_dialog_open(false);

    let Some(paths) = picked else {
        return Ok(serde_json::json!({ "ok": false, "error": "Cancelled" }));
    };
    let strings: Vec<String> = paths
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    if strings.is_empty() {
        return Ok(serde_json::json!({ "ok": false, "error": "Cancelled" }));
    }
    client
        .rpc_raw(
            "vela_send_files",
            serde_json::json!({ "targetId": target_id, "filePaths": strings }),
        )
        .await
}

#[tauri::command]
async fn vela_skip_incoming_batch_item(
    client: State<'_, Arc<UiBridgeClient>>,
    batch_id: String,
    transfer_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_skip_incoming_batch_item",
            serde_json::json!({ "batchId": batch_id, "transferId": transfer_id }),
        )
        .await
}

#[tauri::command]
async fn vela_cancel_incoming_batch(
    client: State<'_, Arc<UiBridgeClient>>,
    batch_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_cancel_incoming_batch",
            serde_json::json!({ "batchId": batch_id }),
        )
        .await
}

#[tauri::command]
async fn vela_cancel_incoming_single(
    client: State<'_, Arc<UiBridgeClient>>,
    transfer_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_cancel_incoming_single",
            serde_json::json!({ "transferId": transfer_id }),
        )
        .await
}

#[tauri::command]
async fn vela_skip_outgoing_batch_item(
    client: State<'_, Arc<UiBridgeClient>>,
    batch_id: Option<String>,
    transfer_id: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_skip_outgoing_batch_item",
            serde_json::json!({ "batchId": batch_id, "transferId": transfer_id }),
        )
        .await
}

#[tauri::command]
async fn vela_cancel_outgoing_batch(
    client: State<'_, Arc<UiBridgeClient>>,
    batch_id: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_cancel_outgoing_batch",
            serde_json::json!({ "batchId": batch_id }),
        )
        .await
}

#[tauri::command]
async fn vela_cancel_outgoing_single(
    client: State<'_, Arc<UiBridgeClient>>,
    transfer_id: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_cancel_outgoing_single",
            serde_json::json!({ "transferId": transfer_id }),
        )
        .await
}

#[tauri::command]
async fn vela_send_clipboard(
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
    custom_text: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_send_clipboard",
            serde_json::json!({ "targetId": target_id, "customText": custom_text }),
        )
        .await
}

#[tauri::command]
async fn vela_request_pair(
    client: State<'_, Arc<UiBridgeClient>>,
    device_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_request_pair", serde_json::json!({ "deviceId": device_id }))
        .await
}

#[tauri::command]
async fn vela_pair_by_ip(
    client: State<'_, Arc<UiBridgeClient>>,
    raw_address: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_pair_by_ip", serde_json::json!({ "rawAddress": raw_address }))
        .await
}

#[tauri::command]
async fn vela_respond_pair(
    client: State<'_, Arc<UiBridgeClient>>,
    request_id: String,
    accepted: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_respond_pair",
            serde_json::json!({ "requestId": request_id, "accepted": accepted }),
        )
        .await
}

#[tauri::command]
async fn vela_unpair_device(
    client: State<'_, Arc<UiBridgeClient>>,
    device_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_unpair_device", serde_json::json!({ "deviceId": device_id }))
        .await
}

#[tauri::command]
fn vela_set_active_target(client: State<'_, Arc<UiBridgeClient>>, device_id: String) {
    client.fire_and_forget(
        "vela_set_active_target",
        serde_json::json!({ "deviceId": device_id }),
    );
}

#[tauri::command]
fn vela_refresh_discovery(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_refresh_discovery", serde_json::json!({}));
}

#[tauri::command]
async fn vela_set_auto_clipboard_sync(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_auto_clipboard_sync",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_auto_open_received(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_auto_open_received",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_sort_by_category(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_sort_by_category",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_ble_proximity_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_ble_proximity_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_start_on_login(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_set_start_on_login", serde_json::json!({ "enabled": enabled }))
        .await
}

#[tauri::command]
async fn vela_set_auto_check_updates(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_auto_check_updates",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_sound_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_sound_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_sound_volume(
    client: State<'_, Arc<UiBridgeClient>>,
    volume: u8,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_sound_volume",
            serde_json::json!({ "volume": volume }),
        )
        .await
}

#[tauri::command]
async fn vela_set_clipboard_sound_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_clipboard_sound_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_check_for_updates(
    client: State<'_, Arc<UiBridgeClient>>,
    force: Option<bool>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_check_for_updates",
            serde_json::json!({ "force": force.unwrap_or(false) }),
        )
        .await
}

#[tauri::command]
async fn vela_install_update(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_install_update", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_dismiss_update(
    client: State<'_, Arc<UiBridgeClient>>,
    version: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_dismiss_update",
            serde_json::json!({ "version": version }),
        )
        .await
}

#[tauri::command]
async fn vela_get_clipboard_preview(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_get_clipboard_preview", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_copy_file(
    client: State<'_, Arc<UiBridgeClient>>,
    saved_path: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_copy_file", serde_json::json!({ "savedPath": saved_path }))
        .await
}

#[tauri::command]
async fn vela_copy_item(
    client: State<'_, Arc<UiBridgeClient>>,
    payload: CopyItemPayload,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_copy_item", serde_json::json!({ "payload": payload }))
        .await
}

#[tauri::command]
fn vela_open_path(client: State<'_, Arc<UiBridgeClient>>, saved_path: String) {
    client.fire_and_forget("vela_open_path", serde_json::json!({ "savedPath": saved_path }));
}

#[tauri::command]
async fn vela_open_external_url(
    client: State<'_, Arc<UiBridgeClient>>,
    url: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_open_external_url", serde_json::json!({ "url": url }))
        .await
}

#[tauri::command]
fn vela_reveal_in_folder(client: State<'_, Arc<UiBridgeClient>>, saved_path: String) {
    client.fire_and_forget(
        "vela_reveal_in_folder",
        serde_json::json!({ "savedPath": saved_path }),
    );
}

#[cfg(target_os = "linux")]
#[tauri::command]
fn vela_open_drop_folder(client: State<'_, Arc<UiBridgeClient>>) {
    client.fire_and_forget("vela_open_drop_folder", serde_json::json!({}));
}

#[cfg(target_os = "linux")]
#[tauri::command]
async fn vela_pick_drop_dir(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    let current_dir = client
        .latest_snapshot
        .read()
        .unwrap()
        .as_ref()
        .map(|s| s.drop_dir.clone())
        .unwrap_or_default();
    client.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        let mut builder = app.dialog().file().set_title("Choose Vela Save Folder");
        let p = std::path::PathBuf::from(&current_dir);
        if p.is_dir() {
            builder = builder.set_directory(p);
        }
        builder.blocking_pick_folder()
    })
    .await
    .ok()
    .flatten();
    client.set_dialog_open(false);

    let Some(fp) = picked else {
        return Ok(serde_json::json!({
            "ok": false,
            "dropDir": null,
            "cancelled": true,
            "error": null
        }));
    };
    let Ok(path) = fp.into_path() else {
        return Ok(serde_json::json!({
            "ok": false,
            "dropDir": null,
            "cancelled": null,
            "error": "Selected folder path is not supported"
        }));
    };
    client
        .rpc_raw(
            "vela_set_drop_dir",
            serde_json::json!({ "path": path.to_string_lossy().into_owned() }),
        )
        .await
}

#[cfg(target_os = "linux")]
#[tauri::command]
async fn vela_reset_drop_dir(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_reset_drop_dir", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_start_web_drop(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_start_web_drop", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_stop_web_drop(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_stop_web_drop", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_pick_web_drop_files(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Share files to Web Drop browser")
            .blocking_pick_files()
    })
    .await
    .ok()
    .flatten();
    client.set_dialog_open(false);

    let strings: Vec<String> = picked
        .unwrap_or_default()
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect();

    client
        .rpc_raw(
            "vela_add_web_drop_files",
            serde_json::json!({ "filePaths": strings }),
        )
        .await
}

#[tauri::command]
async fn vela_remove_web_drop_file(
    client: State<'_, Arc<UiBridgeClient>>,
    file_id: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_remove_web_drop_file",
            serde_json::json!({ "fileId": file_id }),
        )
        .await
}

#[tauri::command]
async fn vela_set_guest_mode(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_set_guest_mode", serde_json::json!({ "enabled": enabled }))
        .await
}

#[tauri::command]
async fn vela_respond_guest_request(
    client: State<'_, Arc<UiBridgeClient>>,
    request_id: String,
    accepted: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_respond_guest_request",
            serde_json::json!({ "requestId": request_id, "accepted": accepted }),
        )
        .await
}

#[tauri::command]
async fn vela_pick_and_send_guest_file(
    app: tauri::AppHandle,
    client: State<'_, Arc<UiBridgeClient>>,
    device_id: String,
) -> Result<serde_json::Value, String> {
    client.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Send Guest file")
            .blocking_pick_file()
    })
    .await
    .ok()
    .flatten();
    client.set_dialog_open(false);

    let Some(file_path) = picked.and_then(|p| p.into_path().ok()) else {
        return Ok(serde_json::json!({ "ok": false, "error": "Cancelled" }));
    };
    client
        .rpc_raw(
            "vela_send_guest_file",
            serde_json::json!({
                "deviceId": device_id,
                "filePath": file_path.to_string_lossy().into_owned(),
            }),
        )
        .await
}

#[tauri::command]
fn vela_start_drag(client: State<'_, Arc<UiBridgeClient>>, saved_path: String) {
    client.fire_and_forget("vela_start_drag", serde_json::json!({ "savedPath": saved_path }));
}

#[tauri::command]
fn vela_hide_popover(app: tauri::AppHandle, client: State<'_, Arc<UiBridgeClient>>) {
    hide_popover_window(&app, &client);
}

#[tauri::command]
async fn vela_dismiss_notification(
    client: State<'_, Arc<UiBridgeClient>>,
    from_id: String,
    key: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_dismiss_notification",
            serde_json::json!({ "fromId": from_id, "key": key }),
        )
        .await
}

#[tauri::command]
async fn vela_reply_notification(
    client: State<'_, Arc<UiBridgeClient>>,
    from_id: String,
    key: String,
    reply_text: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_reply_notification",
            serde_json::json!({ "fromId": from_id, "key": key, "replyText": reply_text }),
        )
        .await
}

#[tauri::command]
async fn vela_copy_notification_otp(
    client: State<'_, Arc<UiBridgeClient>>,
    from_id: String,
    key: String,
    otp: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_copy_notification_otp",
            serde_json::json!({ "fromId": from_id, "key": key, "otp": otp }),
        )
        .await
}

#[tauri::command]
async fn vela_request_continuity_capture(
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
    mode: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_request_continuity_capture",
            serde_json::json!({ "targetId": target_id, "mode": mode }),
        )
        .await
}

#[tauri::command]
async fn vela_set_tab_handoff_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_tab_handoff_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_regenerate_tab_handoff_token(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_regenerate_tab_handoff_token", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_open_tab_handoff(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_open_tab_handoff", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_dismiss_tab_handoff(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_dismiss_tab_handoff", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_set_wireless_adb_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_wireless_adb_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_wireless_adb_auto_connect(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_wireless_adb_auto_connect",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_wireless_adb_start_qr(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_wireless_adb_start_qr", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_wireless_adb_cancel_qr(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_wireless_adb_cancel_qr", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_wireless_adb_pair_code(
    client: State<'_, Arc<UiBridgeClient>>,
    address: String,
    code: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_wireless_adb_pair_code",
            serde_json::json!({ "address": address, "code": code }),
        )
        .await
}

#[tauri::command]
async fn vela_wireless_adb_connect(
    client: State<'_, Arc<UiBridgeClient>>,
    address: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_wireless_adb_connect",
            serde_json::json!({ "address": address }),
        )
        .await
}

#[tauri::command]
async fn vela_wireless_adb_disconnect(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_wireless_adb_disconnect", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_wireless_adb_scan(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_wireless_adb_scan", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_wireless_adb_grant_secure_settings(
    client: State<'_, Arc<UiBridgeClient>>,
    serial: Option<String>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_wireless_adb_grant_secure_settings",
            serde_json::json!({ "serial": serial }),
        )
        .await
}

#[tauri::command]
async fn vela_webcam_start(
    client: State<'_, Arc<UiBridgeClient>>,
    target_id: String,
    facing: Option<String>,
    width: Option<u16>,
    height: Option<u16>,
    fps: Option<u16>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_webcam_start",
            serde_json::json!({
                "targetId": target_id,
                "facing": facing,
                "width": width,
                "height": height,
                "fps": fps,
            }),
        )
        .await
}

#[tauri::command]
async fn vela_webcam_stop(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client.rpc_raw("vela_webcam_stop", serde_json::json!({})).await
}

#[tauri::command]
async fn vela_webcam_switch_camera(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_webcam_switch_camera", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_webcam_rotate(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client.rpc_raw("vela_webcam_rotate", serde_json::json!({})).await
}

#[tauri::command]
async fn vela_webcam_register_driver(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_webcam_register_driver", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_webcam_unregister_driver(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_webcam_unregister_driver", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_webcam_toggle_mirror(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_webcam_toggle_mirror", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_mirror_start(
    client: State<'_, Arc<UiBridgeClient>>,
    opts: Option<serde_json::Value>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_mirror_start", serde_json::json!({ "opts": opts }))
        .await
}

#[tauri::command]
async fn vela_mirror_stop(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client.rpc_raw("vela_mirror_stop", serde_json::json!({})).await
}

#[tauri::command]
async fn vela_mirror_set_screen_off(
    client: State<'_, Arc<UiBridgeClient>>,
    off: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_mirror_set_screen_off", serde_json::json!({ "off": off }))
        .await
}

#[tauri::command]
async fn vela_mirror_input(
    client: State<'_, Arc<UiBridgeClient>>,
    event: serde_json::Value,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_mirror_input", serde_json::json!({ "event": event }))
        .await
}

#[tauri::command]
async fn vela_set_universal_control_enabled(
    client: State<'_, Arc<UiBridgeClient>>,
    enabled: bool,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_universal_control_enabled",
            serde_json::json!({ "enabled": enabled }),
        )
        .await
}

#[tauri::command]
async fn vela_set_universal_control_edge(
    client: State<'_, Arc<UiBridgeClient>>,
    edge: String,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_set_universal_control_edge", serde_json::json!({ "edge": edge }))
        .await
}

#[tauri::command]
async fn vela_set_universal_control_sensitivity(
    client: State<'_, Arc<UiBridgeClient>>,
    sensitivity: f32,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw(
            "vela_set_universal_control_sensitivity",
            serde_json::json!({ "sensitivity": sensitivity }),
        )
        .await
}

#[tauri::command]
async fn vela_universal_control_engage(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_universal_control_engage", serde_json::json!({}))
        .await
}

#[tauri::command]
async fn vela_universal_control_release(
    client: State<'_, Arc<UiBridgeClient>>,
) -> Result<serde_json::Value, String> {
    client
        .rpc_raw("vela_universal_control_release", serde_json::json!({}))
        .await
}

#[cfg(target_os = "linux")]
fn main() {
    let (client, read_stream) = match UiBridgeClient::connect() {
        Ok(v) => v,
        Err(e) => {
            eprintln!("[Vela UI] {e}");
            std::process::exit(1);
        }
    };

    let client_for_setup = client.clone();
    let read_slot = Mutex::new(Some(read_stream));

    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(|app, shortcut, event| {
                    if event.state() != ShortcutState::Pressed {
                        return;
                    }
                    let Some(client) = app.try_state::<Arc<UiBridgeClient>>() else {
                        return;
                    };
                    if shortcut.key == Code::Escape {
                        client.fire_and_forget("vela_close_portal", serde_json::json!({}));
                    } else if shortcut.key == Code::KeyB
                        && shortcut.mods.contains(Modifiers::SHIFT)
                        && (shortcut.mods.contains(Modifiers::CONTROL)
                            || shortcut.mods.contains(Modifiers::SUPER))
                    {
                        client.fire_and_forget("vela_open_portal", serde_json::json!({}));
                    }
                })
                .build(),
        )
        .manage(client)
        .invoke_handler(tauri::generate_handler![
            vela_get_state,
            vela_overlay_ignore_mouse,
            vela_set_interactive_rects,
            vela_confirm_file_drag,
            vela_close_portal,
            vela_open_portal,
            vela_begin_incoming_close,
            vela_dismiss_capsule,
            vela_get_cached_drag_paths,
            vela_portal_drop,
            vela_send_files,
            vela_pick_and_send_files,
            vela_pick_and_send_folder,
            vela_skip_incoming_batch_item,
            vela_cancel_incoming_batch,
            vela_cancel_incoming_single,
            vela_skip_outgoing_batch_item,
            vela_cancel_outgoing_batch,
            vela_cancel_outgoing_single,
            vela_send_clipboard,
            vela_request_pair,
            vela_pair_by_ip,
            vela_respond_pair,
            vela_unpair_device,
            vela_set_active_target,
            vela_refresh_discovery,
            vela_set_auto_clipboard_sync,
            vela_set_auto_open_received,
            vela_set_sort_by_category,
            vela_set_ble_proximity_enabled,
            vela_set_start_on_login,
            vela_set_auto_check_updates,
            vela_set_sound_enabled,
            vela_set_sound_volume,
            vela_set_clipboard_sound_enabled,
            vela_check_for_updates,
            vela_install_update,
            vela_dismiss_update,
            vela_get_clipboard_preview,
            vela_copy_file,
            vela_copy_item,
            vela_open_path,
            vela_open_external_url,
            vela_reveal_in_folder,
            vela_open_drop_folder,
            vela_pick_drop_dir,
            vela_reset_drop_dir,
            vela_start_web_drop,
            vela_stop_web_drop,
            vela_pick_web_drop_files,
            vela_remove_web_drop_file,
            vela_set_guest_mode,
            vela_respond_guest_request,
            vela_pick_and_send_guest_file,
            vela_start_drag,
            vela_hide_popover,
            vela_dismiss_notification,
            vela_reply_notification,
            vela_copy_notification_otp,
            vela_request_continuity_capture,
            vela_set_tab_handoff_enabled,
            vela_regenerate_tab_handoff_token,
            vela_open_tab_handoff,
            vela_dismiss_tab_handoff,
            vela_set_wireless_adb_enabled,
            vela_set_wireless_adb_auto_connect,
            vela_wireless_adb_start_qr,
            vela_wireless_adb_cancel_qr,
            vela_wireless_adb_pair_code,
            vela_wireless_adb_connect,
            vela_wireless_adb_disconnect,
            vela_wireless_adb_scan,
            vela_wireless_adb_grant_secure_settings,
            vela_webcam_start,
            vela_webcam_stop,
            vela_webcam_switch_camera,
            vela_webcam_rotate,
            vela_webcam_toggle_mirror,
            vela_webcam_register_driver,
            vela_webcam_unregister_driver,
            vela_mirror_start,
            vela_mirror_stop,
            vela_mirror_set_screen_off,
            vela_mirror_input,
            vela_set_universal_control_enabled,
            vela_set_universal_control_edge,
            vela_set_universal_control_sensitivity,
            vela_universal_control_engage,
            vela_universal_control_release,
        ])
        .setup(move |app| {
            let app_handle = app.handle().clone();
            let _ = app_handle
                .global_shortcut()
                .register("CommandOrControl+Shift+B");

            // Self-watchdog: if zero windows remain open for 6s, tell daemon & exit cleanly
            // even if a WM close (e.g. Super+Q on Hyprland) bypassed focus-out.
            {
                let app_wd = app_handle.clone();
                let client_wd = client_for_setup.clone();
                std::thread::spawn(move || {
                    let mut idle_secs = 0u32;
                    loop {
                        std::thread::sleep(Duration::from_secs(1));
                        let has_popover = app_wd.get_webview_window("popover").is_some();
                        if !has_popover && client_wd.popover_open.load(Ordering::SeqCst) {
                            notify_popover_closed(&client_wd);
                        }
                        let is_idle = !has_popover
                            && !client_wd.overlay_visible.load(Ordering::SeqCst)
                            && !client_wd.dialog_open.load(Ordering::SeqCst);
                        if is_idle {
                            idle_secs += 1;
                            if idle_secs >= 6 {
                                notify_popover_closed(&client_wd);
                                exit_clean(&app_wd);
                                break;
                            }
                        } else {
                            idle_secs = 0;
                        }
                    }
                });
            }

            if let Some(stream) = read_slot.lock().unwrap().take() {
                let client_bg = client_for_setup.clone();
                std::thread::spawn(move || {
                    let mut reader = BufReader::new(stream);
                    let mut line = String::new();
                    loop {
                        line.clear();
                        match reader.read_line(&mut line) {
                            Ok(0) | Err(_) => {
                                exit_clean(&app_handle);
                                break;
                            }
                            Ok(_) => {
                                let trimmed = line.trim();
                                if trimmed.is_empty() {
                                    continue;
                                }
                                let Ok(msg) = serde_json::from_str::<DaemonToUi>(trimmed) else {
                                    continue;
                                };
                                match msg {
                                    DaemonToUi::State { snapshot } => {
                                        *client_bg.latest_snapshot.write().unwrap() =
                                            Some(snapshot.clone());
                                        let _ = app_handle.emit("vela:state", &snapshot);
                                    }
                                    DaemonToUi::ShowPopover => {
                                        let app_m = app_handle.clone();
                                        let cl_m = client_bg.clone();
                                        let _ = app_handle.run_on_main_thread(move || {
                                            show_popover_window(&app_m, &cl_m);
                                        });
                                    }
                                    DaemonToUi::HidePopover => {
                                        let app_m = app_handle.clone();
                                        let cl_m = client_bg.clone();
                                        let _ = app_handle.run_on_main_thread(move || {
                                            hide_popover_window(&app_m, &cl_m);
                                        });
                                    }
                                    DaemonToUi::SyncOverlay {
                                        visible,
                                        portal,
                                        full_interactive,
                                        rects,
                                    } => {
                                        let app_m = app_handle.clone();
                                        let cl_m = client_bg.clone();
                                        let _ = app_handle.run_on_main_thread(move || {
                                            sync_overlay_from_daemon(
                                                &app_m,
                                                &cl_m,
                                                visible,
                                                portal,
                                                full_interactive,
                                                rects,
                                            );
                                        });
                                    }
                                    DaemonToUi::RpcReply {
                                        id,
                                        ok,
                                        result,
                                        error,
                                    } => {
                                        if let Some(tx) = client_bg.pending.lock().unwrap().remove(&id)
                                        {
                                            let res = if ok {
                                                Ok(result)
                                            } else {
                                                Err(error.unwrap_or_else(|| "RPC error".to_string()))
                                            };
                                            let _ = tx.send(res);
                                        }
                                    }
                                    DaemonToUi::Shutdown => {
                                        exit_clean(&app_handle);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                });
            }
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Vela UI helper")
        .run(|_app_handle, event| {
            if let tauri::RunEvent::ExitRequested { api, code, .. } = event {
                if code.is_none() {
                    api.prevent_exit();
                }
            }
        });
}
