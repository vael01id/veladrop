//! Headless Linux daemon IPC bridge, on-demand `veladrop-ui` spawner/reaper,
//! JSON-RPC dispatcher, and `ksni` D-Bus system tray.

use crate::core::VelaCore;
use crate::linux_ipc::{ipc_socket_path, ClientHello, CliReply, DaemonToUi, UiToDaemon};
use crate::mime::{is_image_mime, render_tray_rgba};
use crate::protocol::*;
use crate::win32_native;
use ksni::menu::{CheckmarkItem, MenuItem, StandardItem};
use ksni::Tray;
use serde::Deserialize;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{UnixListener, UnixStream};
use tokio::sync::{mpsc, Notify};

pub struct LinuxUiBridge {
    popover_open: AtomicBool,
    overlay_visible: AtomicBool,
    overlay_portal: AtomicBool,
    overlay_full_interactive: AtomicBool,
    overlay_rects: RwLock<Vec<InteractiveRect>>,
    dialog_open: AtomicBool,
    ui_spawning: AtomicBool,
    ui_proc_gen: AtomicU64,
    ui_tx: Mutex<Option<mpsc::UnboundedSender<DaemonToUi>>>,
    child: Arc<tokio::sync::Mutex<Option<tokio::process::Child>>>,
    tray_handle: Mutex<Option<ksni::Handle<VelaDaemonTray>>>,
    tray_update_dirty: Arc<AtomicBool>,
    tray_update_running: Arc<AtomicBool>,
    rt: OnceLock<tokio::runtime::Handle>,
    pub quit_notify: Arc<Notify>,
}

impl LinuxUiBridge {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            popover_open: AtomicBool::new(false),
            overlay_visible: AtomicBool::new(false),
            overlay_portal: AtomicBool::new(false),
            overlay_full_interactive: AtomicBool::new(false),
            overlay_rects: RwLock::new(Vec::new()),
            dialog_open: AtomicBool::new(false),
            ui_spawning: AtomicBool::new(false),
            ui_proc_gen: AtomicU64::new(0),
            ui_tx: Mutex::new(None),
            child: Arc::new(tokio::sync::Mutex::new(None)),
            tray_handle: Mutex::new(None),
            tray_update_dirty: Arc::new(AtomicBool::new(false)),
            tray_update_running: Arc::new(AtomicBool::new(false)),
            rt: OnceLock::new(),
            quit_notify: Arc::new(Notify::new()),
        })
    }

    pub fn set_runtime(&self, handle: tokio::runtime::Handle) {
        let _ = self.rt.set(handle);
    }

    fn spawn_task<F>(&self, fut: F) -> bool
    where
        F: std::future::Future<Output = ()> + Send + 'static,
    {
        if let Some(h) = self.rt.get() {
            h.spawn(fut);
            true
        } else if let Ok(h) = tokio::runtime::Handle::try_current() {
            h.spawn(fut);
            true
        } else {
            eprintln!("[Vela] Dropping UI bridge task: no Tokio runtime handle registered");
            false
        }
    }

    pub fn is_popover_open(&self) -> bool {
        self.popover_open.load(Ordering::SeqCst)
    }

    pub fn is_overlay_visible(&self) -> bool {
        self.overlay_visible.load(Ordering::SeqCst)
    }

    pub fn is_dialog_open(&self) -> bool {
        self.dialog_open.load(Ordering::SeqCst)
    }

    pub fn is_ui_connected(&self) -> bool {
        self.ui_tx.lock().unwrap().is_some()
    }

    pub fn has_ui_process(&self) -> bool {
        if self.ui_tx.lock().unwrap().is_some() || self.ui_spawning.load(Ordering::SeqCst) {
            return true;
        }
        if let Ok(mut guard) = self.child.try_lock() {
            if let Some(ch) = guard.as_mut() {
                if let Ok(None) = ch.try_wait() {
                    return true;
                }
                *guard = None;
            }
        }
        false
    }

    pub fn resolve_ui_binary() -> PathBuf {
        if let Ok(custom) = std::env::var("VELADROP_UI_BIN") {
            let trimmed = custom.trim();
            if !trimmed.is_empty() {
                return PathBuf::from(trimmed);
            }
        }
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                let sibling = dir.join("veladrop-ui");
                if sibling.is_file() {
                    return sibling;
                }
            }
        }
        for candidate in [
            "/usr/lib/veladrop/veladrop-ui",
            "/usr/libexec/veladrop-ui",
            "/usr/local/lib/veladrop/veladrop-ui",
        ] {
            let p = PathBuf::from(candidate);
            if p.is_file() {
                return p;
            }
        }
        PathBuf::from("veladrop-ui")
    }

    pub fn ensure_ui_spawned(self: &Arc<Self>) {
        if self.ui_tx.lock().unwrap().is_some() {
            return;
        }
        if self
            .ui_spawning
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return;
        }

        let bridge = self.clone();
        if !self.spawn_task(async move {
            let mut guard = bridge.child.lock().await;
            if let Some(ch) = guard.as_mut() {
                if let Ok(None) = ch.try_wait() {
                    return;
                }
                *guard = None;
            }

            let bin = Self::resolve_ui_binary();
            let sock = ipc_socket_path();
            let mut cmd = tokio::process::Command::new(&bin);
            cmd.env("VELADROP_IPC_SOCK", &sock)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null());

            match cmd.spawn() {
                Ok(ch) => {
                    let my_gen = bridge.ui_proc_gen.fetch_add(1, Ordering::SeqCst) + 1;
                    *guard = Some(ch);
                    drop(guard);
                    // Reap child process when it exits so zero zombies or stale flags remain.
                    let bridge_reap = bridge.clone();
                    tokio::spawn(async move {
                        loop {
                            tokio::time::sleep(Duration::from_millis(120)).await;
                            if bridge_reap.ui_proc_gen.load(Ordering::SeqCst) != my_gen {
                                break;
                            }
                            let mut g = bridge_reap.child.lock().await;
                            let exited = match g.as_mut() {
                                Some(c) => match c.try_wait() {
                                    Ok(Some(_)) | Err(_) => true,
                                    Ok(None) => false,
                                },
                                None => true,
                            };
                            if exited {
                                *g = None;
                                if bridge_reap.ui_proc_gen.load(Ordering::SeqCst) == my_gen {
                                    bridge_reap.ui_spawning.store(false, Ordering::SeqCst);
                                    *bridge_reap.ui_tx.lock().unwrap() = None;
                                }
                                break;
                            }
                        }
                    });
                }
                Err(e) => {
                    eprintln!("[Vela] Failed to spawn veladrop-ui ({}): {e}", bin.display());
                    bridge.ui_spawning.store(false, Ordering::SeqCst);
                }
            }
        }) {
            self.ui_spawning.store(false, Ordering::SeqCst);
        }
    }

    fn send_if_connected(&self, msg: DaemonToUi) {
        let mut drop_tx = false;
        if let Some(tx) = self.ui_tx.lock().unwrap().as_ref() {
            if tx.send(msg).is_err() {
                drop_tx = true;
            }
        }
        if drop_tx {
            *self.ui_tx.lock().unwrap() = None;
        }
    }

    fn send_or_spawn(self: &Arc<Self>, msg: DaemonToUi) {
        let mut sent = false;
        let mut drop_tx = false;
        if let Some(tx) = self.ui_tx.lock().unwrap().as_ref() {
            if tx.send(msg).is_ok() {
                sent = true;
            } else {
                drop_tx = true;
            }
        }
        if drop_tx {
            *self.ui_tx.lock().unwrap() = None;
        }
        if !sent {
            self.ensure_ui_spawned();
        }
    }

    pub fn broadcast_state(&self, snap: &DesktopStateSnapshot) {
        // Never spawn veladrop-ui for background discovery/probe ticks.
        self.send_if_connected(DaemonToUi::State {
            snapshot: snap.clone(),
        });
        // Clone the ksni handle and drop tray_handle lock before updating so we never hold
        // tray_handle across ksni's non-reentrant model Mutex or block the Tokio reactor thread.
        let handle = self.tray_handle.lock().unwrap().clone();
        if let Some(handle) = handle {
            self.tray_update_dirty.store(true, Ordering::Release);
            if self
                .tray_update_running
                .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
                .is_ok()
            {
                let dirty = self.tray_update_dirty.clone();
                let running = self.tray_update_running.clone();
                let rt = self
                    .rt
                    .get()
                    .cloned()
                    .or_else(|| tokio::runtime::Handle::try_current().ok());
                if let Some(rt) = rt {
                    rt.spawn_blocking(move || loop {
                        dirty.store(false, Ordering::Release);
                        handle.update(|_| {});
                        if !dirty.load(Ordering::Acquire) {
                            running.store(false, Ordering::Release);
                            if !dirty.swap(false, Ordering::AcqRel)
                                || running
                                    .compare_exchange(
                                        false,
                                        true,
                                        Ordering::AcqRel,
                                        Ordering::Acquire,
                                    )
                                    .is_err()
                            {
                                break;
                            }
                        }
                    });
                } else {
                    running.store(false, Ordering::Release);
                }
            }
        }
    }

    pub fn request_show_popover(self: &Arc<Self>) {
        self.popover_open.store(true, Ordering::SeqCst);
        self.send_or_spawn(DaemonToUi::ShowPopover);
    }

    pub fn request_hide_popover(&self) {
        self.popover_open.store(false, Ordering::SeqCst);
        self.send_if_connected(DaemonToUi::HidePopover);
    }

    pub fn request_sync_overlay(
        self: &Arc<Self>,
        visible: bool,
        portal: bool,
        full_interactive: bool,
        rects: Vec<InteractiveRect>,
    ) {
        self.overlay_visible.store(visible, Ordering::SeqCst);
        self.overlay_portal.store(portal, Ordering::SeqCst);
        self.overlay_full_interactive
            .store(full_interactive, Ordering::SeqCst);
        *self.overlay_rects.write().unwrap() = rects.clone();

        let msg = DaemonToUi::SyncOverlay {
            visible,
            portal,
            full_interactive,
            rects,
        };
        if visible {
            self.send_or_spawn(msg);
        } else {
            self.send_if_connected(msg);
        }
    }

    pub async fn shutdown_ui_now(&self) {
        if self.popover_open.load(Ordering::SeqCst)
            || self.overlay_visible.load(Ordering::SeqCst)
            || self.dialog_open.load(Ordering::SeqCst)
        {
            return;
        }
        self.ui_proc_gen.fetch_add(1, Ordering::SeqCst);
        self.send_if_connected(DaemonToUi::Shutdown);
        *self.ui_tx.lock().unwrap() = None;

        let mut ch_opt = self.child.lock().await.take();
        if let Some(mut ch) = ch_opt.take() {
            let waited = tokio::time::timeout(Duration::from_millis(500), ch.wait()).await;
            if waited.is_err() {
                let _ = ch.kill().await;
                let _ = ch.wait().await;
            }
        }
        self.ui_spawning.store(false, Ordering::SeqCst);
        crate::linux_native::trim_process_working_set();
    }

    pub async fn force_shutdown_ui(&self) {
        self.ui_proc_gen.fetch_add(1, Ordering::SeqCst);
        self.popover_open.store(false, Ordering::SeqCst);
        self.overlay_visible.store(false, Ordering::SeqCst);
        self.send_if_connected(DaemonToUi::Shutdown);
        *self.ui_tx.lock().unwrap() = None;

        let mut ch_opt = self.child.lock().await.take();
        if let Some(mut ch) = ch_opt.take() {
            let waited = tokio::time::timeout(Duration::from_millis(1000), ch.wait()).await;
            if waited.is_err() {
                let _ = ch.kill().await;
                let _ = ch.wait().await;
            }
        }
        self.ui_spawning.store(false, Ordering::SeqCst);
    }

    pub fn spawn_tray(self: &Arc<Self>, core: Arc<VelaCore>) {
        let rt = tokio::runtime::Handle::current();
        let _ = self.rt.set(rt);
        let tray = VelaDaemonTray {
            core,
            bridge: self.clone(),
            icon_argb: load_embedded_tray_icon(),
        };
        let service = ksni::TrayService::new(tray);
        let handle = service.handle();
        if std::env::var_os("FLATPAK_ID").is_some() {
            service.spawn_without_dbus_name();
        } else {
            service.spawn();
        }
        *self.tray_handle.lock().unwrap() = Some(handle);
    }

    pub fn start_ipc_server(self: &Arc<Self>, core: Arc<VelaCore>) {
        if let Ok(h) = tokio::runtime::Handle::try_current() {
            let _ = self.rt.set(h);
        }
        let bridge = self.clone();
        let _ = self.spawn_task(async move {
            let sock = ipc_socket_path();
            if let Some(parent) = sock.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            let _ = std::fs::remove_file(&sock);
            let listener = match UnixListener::bind(&sock) {
                Ok(l) => l,
                Err(e) => {
                    eprintln!("[Vela] Failed to bind IPC socket {}: {e}", sock.display());
                    return;
                }
            };
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = std::fs::set_permissions(&sock, std::fs::Permissions::from_mode(0o600));
            }

            loop {
                match listener.accept().await {
                    Ok((stream, _)) => {
                        let b = bridge.clone();
                        let c = core.clone();
                        tokio::spawn(async move {
                            handle_ipc_client(stream, b, c).await;
                        });
                    }
                    Err(e) => {
                        eprintln!("[Vela] IPC accept error: {e}");
                        tokio::time::sleep(Duration::from_millis(50)).await;
                    }
                }
            }
        });
    }
}

async fn handle_ipc_client(
    stream: UnixStream,
    bridge: Arc<LinuxUiBridge>,
    core: Arc<VelaCore>,
) {
    let (read_half, mut write_half) = stream.into_split();
    let mut reader = BufReader::new(read_half);
    let mut line = String::new();
    if reader.read_line(&mut line).await.unwrap_or(0) == 0 {
        return;
    }
    let Ok(hello) = serde_json::from_str::<ClientHello>(line.trim()) else {
        return;
    };

    match hello {
        ClientHello::Cli { action } => {
            let reply = match action.as_str() {
                "show_popover" | "show" => {
                    core.show_popover();
                    CliReply {
                        ok: true,
                        message: None,
                    }
                }
                "toggle_popover" => {
                    core.toggle_popover();
                    CliReply {
                        ok: true,
                        message: None,
                    }
                }
                "open_portal" => {
                    core.open_portal(false);
                    CliReply {
                        ok: true,
                        message: None,
                    }
                }
                "toggle_portal" => {
                    let is_portal = core.state.read().unwrap().overlay_mode == OverlayMode::Portal;
                    if is_portal {
                        core.close_portal();
                    } else {
                        core.open_portal(false);
                    }
                    CliReply {
                        ok: true,
                        message: None,
                    }
                }
                "background" => CliReply {
                    ok: true,
                    message: None,
                },
                "quit" => {
                    bridge.quit_notify.notify_waiters();
                    CliReply {
                        ok: true,
                        message: Some("Quitting Vela".to_string()),
                    }
                }
                other => CliReply {
                    ok: false,
                    message: Some(format!("Unknown CLI action: {other}")),
                },
            };
            if let Ok(json) = serde_json::to_string(&reply) {
                let _ = write_half.write_all(json.as_bytes()).await;
                let _ = write_half.write_all(b"\n").await;
                let _ = write_half.flush().await;
            }
        }
        ClientHello::Ui => {
            let (tx, mut rx) = mpsc::unbounded_channel::<DaemonToUi>();
            {
                let mut slot = bridge.ui_tx.lock().unwrap();
                if let Some(old) = slot.take() {
                    let _ = old.send(DaemonToUi::Shutdown);
                }
                *slot = Some(tx.clone());
            }
            bridge.ui_spawning.store(false, Ordering::SeqCst);

            let writer_task = tokio::spawn(async move {
                while let Some(msg) = rx.recv().await {
                    let Ok(json) = serde_json::to_string(&msg) else {
                        continue;
                    };
                    if write_half.write_all(json.as_bytes()).await.is_err() {
                        break;
                    }
                    if write_half.write_all(b"\n").await.is_err() {
                        break;
                    }
                }
                let _ = write_half.flush().await;
            });

            // Immediately sync current state and desired windows to newly connected UI.
            let _ = tx.send(DaemonToUi::State {
                snapshot: core.get_snapshot(),
            });
            if bridge.popover_open.load(Ordering::SeqCst) {
                let _ = tx.send(DaemonToUi::ShowPopover);
            }
            if bridge.overlay_visible.load(Ordering::SeqCst) {
                let rects = bridge.overlay_rects.read().unwrap().clone();
                let _ = tx.send(DaemonToUi::SyncOverlay {
                    visible: true,
                    portal: bridge.overlay_portal.load(Ordering::SeqCst),
                    full_interactive: bridge.overlay_full_interactive.load(Ordering::SeqCst),
                    rects,
                });
            }

            loop {
                line.clear();
                match reader.read_line(&mut line).await {
                    Ok(0) | Err(_) => break,
                    Ok(_) => {
                        let trimmed = line.trim();
                        if trimmed.is_empty() {
                            continue;
                        }
                        let Ok(msg) = serde_json::from_str::<UiToDaemon>(trimmed) else {
                            continue;
                        };
                        match msg {
                            UiToDaemon::PopoverClosed => {
                                bridge.popover_open.store(false, Ordering::SeqCst);
                                core.schedule_idle_trim();
                            }
                            UiToDaemon::SetDialogOpen { open } => {
                                bridge.dialog_open.store(open, Ordering::SeqCst);
                                core.set_dialog_open(open);
                                if !open {
                                    core.schedule_idle_trim();
                                }
                            }
                            UiToDaemon::OverlayDragEnter { paths } => {
                                core.bump_drop_gen();
                                if !paths.is_empty() {
                                    core.set_cached_drag_paths(paths);
                                    core.hide_native_probe();
                                    let already_portal = core.state.read().unwrap().overlay_mode
                                        == OverlayMode::Portal;
                                    if !already_portal {
                                        core.open_portal(true);
                                    }
                                }
                            }
                            UiToDaemon::OverlayDragDrop { paths } => {
                                core.bump_drop_gen();
                                core.set_cached_drag_paths(Vec::new());
                                core.hide_native_probe();
                                core.close_portal();
                                if !paths.is_empty() {
                                    core.send_dropped_files_direct(paths);
                                }
                            }
                            UiToDaemon::OverlayDragLeave => {
                                let opened_by_drag = {
                                    let g = core.state.read().unwrap();
                                    g.overlay_mode == OverlayMode::Portal
                                        && g.portal_opened_by_drag
                                };
                                if opened_by_drag {
                                    let leave_gen = core.bump_drop_gen();
                                    let core_leave = core.clone();
                                    tokio::spawn(async move {
                                        crate::core::run_drag_end_grace_after(
                                            core_leave,
                                            leave_gen,
                                            240,
                                        )
                                        .await;
                                    });
                                }
                            }
                            UiToDaemon::Rpc { id, cmd, args } => {
                                let core_c = core.clone();
                                let tx_c = tx.clone();
                                tokio::spawn(async move {
                                    let reply = match dispatch_rpc(&core_c, &cmd, args).await {
                                        Ok(result) => DaemonToUi::RpcReply {
                                            id,
                                            ok: true,
                                            result,
                                            error: None,
                                        },
                                        Err(err) => DaemonToUi::RpcReply {
                                            id,
                                            ok: false,
                                            result: serde_json::Value::Null,
                                            error: Some(err),
                                        },
                                    };
                                    let _ = tx_c.send(reply);
                                });
                            }
                        }
                    }
                }
            }

            {
                let mut slot = bridge.ui_tx.lock().unwrap();
                if slot.as_ref().map(|s| s.same_channel(&tx)).unwrap_or(false) {
                    *slot = None;
                    bridge.popover_open.store(false, Ordering::SeqCst);
                    bridge.overlay_visible.store(false, Ordering::SeqCst);
                    bridge.dialog_open.store(false, Ordering::SeqCst);
                }
            }
            writer_task.abort();
        }
    }
}

fn parse_args<T: for<'de> Deserialize<'de>>(args: serde_json::Value) -> Result<T, String> {
    serde_json::from_value(args).map_err(|e| format!("Invalid RPC args: {e}"))
}

async fn dispatch_rpc(
    core: &Arc<VelaCore>,
    cmd: &str,
    args: serde_json::Value,
) -> Result<serde_json::Value, String> {
    match cmd {
        "vela_get_state" => Ok(serde_json::to_value(core.get_snapshot()).unwrap()),
        "vela_overlay_ignore_mouse" => {
            #[derive(Deserialize)]
            struct A {
                ignore: bool,
            }
            let a: A = parse_args(args)?;
            core.set_overlay_ignore_mouse(a.ignore);
            Ok(serde_json::Value::Null)
        }
        "vela_set_interactive_rects" => {
            #[derive(Deserialize)]
            struct A {
                rects: Vec<InteractiveRect>,
            }
            let a: A = parse_args(args)?;
            core.set_interactive_rects(a.rects);
            Ok(serde_json::Value::Null)
        }
        "vela_confirm_file_drag" => {
            core.confirm_file_drag();
            Ok(serde_json::Value::Null)
        }
        "vela_close_portal" => {
            core.close_portal();
            Ok(serde_json::Value::Null)
        }
        "vela_open_portal" => {
            core.open_portal(false);
            Ok(serde_json::Value::Null)
        }
        "vela_begin_incoming_close" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                #[serde(default)]
                transfer_id: Option<String>,
            }
            let a: A = parse_args(args)?;
            core.begin_incoming_close(a.transfer_id.as_deref());
            Ok(serde_json::Value::Null)
        }
        "vela_dismiss_capsule" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                #[serde(default)]
                transfer_id: Option<String>,
            }
            let a: A = parse_args(args)?;
            core.dismiss_capsule(a.transfer_id.as_deref());
            Ok(serde_json::Value::Null)
        }
        "vela_get_cached_drag_paths" => {
            Ok(serde_json::to_value(core.get_cached_drag_paths()).unwrap())
        }
        "vela_portal_drop" => {
            core.notify_portal_drop();
            Ok(serde_json::Value::Null)
        }
        "vela_send_files" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                target_id: String,
                file_paths: Vec<String>,
            }
            let a: A = parse_args(args)?;
            let Some(target) = core.find_device(&a.target_id) else {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Pair with a nearby device first".to_string()),
                })
                .unwrap());
            };
            if !target.paired.unwrap_or(false) {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Pair with a nearby device first".to_string()),
                })
                .unwrap());
            }
            let valid: Vec<String> = a
                .file_paths
                .into_iter()
                .filter(|p| !p.is_empty() && Path::new(p).exists())
                .collect();
            if valid.is_empty() {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("No valid files provided".to_string()),
                })
                .unwrap());
            }
            if !core.claim_drop_send(&valid) {
                return Ok(serde_json::to_value(OkResult {
                    ok: true,
                    error: None,
                })
                .unwrap());
            }
            Ok(serde_json::to_value(core.sender.send_batch(&target, &valid).await).unwrap())
        }
        "vela_skip_incoming_batch_item" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                batch_id: String,
                transfer_id: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.skip_incoming_batch_item(
                &a.batch_id,
                &a.transfer_id,
                true,
            ))
            .unwrap())
        }
        "vela_cancel_incoming_batch" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                batch_id: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.cancel_incoming_batch(&a.batch_id, true)).unwrap())
        }
        "vela_cancel_incoming_single" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                transfer_id: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.cancel_incoming_single(&a.transfer_id, true)).unwrap())
        }
        "vela_skip_outgoing_batch_item" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                #[serde(default)]
                batch_id: Option<String>,
                #[serde(default)]
                transfer_id: Option<String>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.sender
                    .cancel_active_batch_item(a.batch_id.as_deref(), a.transfer_id.as_deref())
                    .await,
            )
            .unwrap())
        }
        "vela_cancel_outgoing_batch" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                #[serde(default)]
                batch_id: Option<String>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.sender
                    .cancel_active_outgoing_batch(a.batch_id.as_deref())
                    .await,
            )
            .unwrap())
        }
        "vela_cancel_outgoing_single" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                #[serde(default)]
                transfer_id: Option<String>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.sender
                    .cancel_active_outgoing_single(a.transfer_id.as_deref())
                    .await,
            )
            .unwrap())
        }
        "vela_send_clipboard" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                target_id: String,
                #[serde(default)]
                custom_text: Option<String>,
            }
            let a: A = parse_args(args)?;
            let Some(target) = core.find_device(&a.target_id) else {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Pair with a nearby device first".to_string()),
                })
                .unwrap());
            };
            if !target.paired.unwrap_or(false) {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Pair with a nearby device first".to_string()),
                })
                .unwrap());
            }
            let text = a
                .custom_text
                .unwrap_or_else(|| win32_native::read_clipboard_text().unwrap_or_default());
            Ok(serde_json::to_value(core.sender.send_clipboard(&target, &text, false).await).unwrap())
        }
        "vela_request_pair" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                device_id: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.request_pair(&a.device_id).await).unwrap())
        }
        "vela_pair_by_ip" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                raw_address: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.pair_by_ip(&a.raw_address).await).unwrap())
        }
        "vela_respond_pair" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                request_id: String,
                accepted: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.respond_pair(&a.request_id, a.accepted).await).unwrap())
        }
        "vela_unpair_device" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                device_id: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.unpair_device(&a.device_id).await).unwrap())
        }
        "vela_set_active_target" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                device_id: String,
            }
            let a: A = parse_args(args)?;
            core.set_active_target(&a.device_id);
            Ok(serde_json::Value::Null)
        }
        "vela_refresh_discovery" => {
            core.refresh_discovery();
            Ok(serde_json::Value::Null)
        }
        "vela_set_auto_clipboard_sync" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_auto_clipboard_sync(a.enabled)).unwrap())
        }
        "vela_set_auto_open_received" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_auto_open_received(a.enabled)).unwrap())
        }
        "vela_set_sort_by_category" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_sort_by_category(a.enabled)).unwrap())
        }
        "vela_set_ble_proximity_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_ble_proximity_enabled(a.enabled)).unwrap())
        }
        "vela_set_start_on_login" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_start_on_login(a.enabled)).unwrap())
        }
        "vela_get_clipboard_preview" => {
            let raw = win32_native::read_clipboard_text().unwrap_or_default();
            let trimmed = raw.trim();
            let out = if trimmed.chars().count() > 72 {
                let prefix: String = trimmed.chars().take(72).collect();
                format!("{prefix}…")
            } else {
                trimmed.to_string()
            };
            Ok(serde_json::Value::String(out))
        }
        "vela_copy_file" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                saved_path: String,
            }
            let a: A = parse_args(args)?;
            if a.saved_path.is_empty() || !Path::new(&a.saved_path).exists() {
                return Ok(serde_json::Value::Bool(false));
            }
            if is_image_mime("", &a.saved_path) && win32_native::write_clipboard_image_file(&a.saved_path) {
                return Ok(serde_json::Value::Bool(true));
            }
            if win32_native::write_clipboard_files(&[a.saved_path.clone()]) {
                return Ok(serde_json::Value::Bool(true));
            }
            Ok(serde_json::Value::Bool(win32_native::write_clipboard_text(&a.saved_path)))
        }
        "vela_copy_item" => {
            #[derive(Deserialize)]
            struct A {
                payload: CopyItemPayload,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::Value::Bool(core.copy_item(&a.payload)))
        }
        "vela_open_path" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                saved_path: String,
            }
            let a: A = parse_args(args)?;
            if !a.saved_path.is_empty() && Path::new(&a.saved_path).exists() {
                let _ = win32_native::open_path(&a.saved_path);
            }
            Ok(serde_json::Value::Null)
        }
        "vela_open_external_url" => {
            #[derive(Deserialize)]
            struct A {
                url: String,
            }
            let a: A = parse_args(args)?;
            let Some(safe) = extract_single_handoff_url(&a.url) else {
                return Ok(serde_json::Value::Bool(false));
            };
            Ok(serde_json::Value::Bool(
                win32_native::open_external_url(&safe).is_ok(),
            ))
        }
        "vela_reveal_in_folder" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                saved_path: String,
            }
            let a: A = parse_args(args)?;
            if !a.saved_path.is_empty() && Path::new(&a.saved_path).exists() {
                let _ = win32_native::reveal_in_folder(&a.saved_path);
            } else {
                let dir = core.current_drop_dir();
                let _ = std::fs::create_dir_all(&dir);
                let _ = win32_native::open_path(&dir.to_string_lossy());
            }
            Ok(serde_json::Value::Null)
        }
        "vela_open_drop_folder" => {
            let dir = core.current_drop_dir();
            let _ = std::fs::create_dir_all(&dir);
            let _ = win32_native::open_path(&dir.to_string_lossy());
            Ok(serde_json::Value::Null)
        }
        "vela_set_drop_dir" => {
            #[derive(Deserialize)]
            struct A {
                path: String,
            }
            let a: A = parse_args(args)?;
            let res = match core.set_drop_dir(PathBuf::from(a.path)) {
                Ok(dir) => DropDirResult {
                    ok: true,
                    drop_dir: Some(dir),
                    cancelled: None,
                    error: None,
                },
                Err(err) => DropDirResult {
                    ok: false,
                    drop_dir: None,
                    cancelled: None,
                    error: Some(err),
                },
            };
            Ok(serde_json::to_value(res).unwrap())
        }
        "vela_reset_drop_dir" => {
            let res = match core.reset_drop_dir() {
                Ok(dir) => DropDirResult {
                    ok: true,
                    drop_dir: Some(dir),
                    cancelled: None,
                    error: None,
                },
                Err(err) => DropDirResult {
                    ok: false,
                    drop_dir: None,
                    cancelled: None,
                    error: Some(err),
                },
            };
            Ok(serde_json::to_value(res).unwrap())
        }
        "vela_start_web_drop" => {
            Ok(serde_json::to_value(core.start_web_drop()).unwrap())
        }
        "vela_stop_web_drop" => {
            Ok(serde_json::to_value(core.stop_web_drop()).unwrap())
        }
        "vela_add_web_drop_files" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                file_paths: Vec<String>,
            }
            let a: A = parse_args(args)?;
            if !a.file_paths.is_empty() {
                core.web_drop.add_shared_files(&a.file_paths);
            }
            Ok(serde_json::to_value(core.web_drop_snapshot()).unwrap())
        }
        "vela_remove_web_drop_file" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                file_id: String,
            }
            let a: A = parse_args(args)?;
            core.web_drop.remove_shared_file(&a.file_id);
            Ok(serde_json::to_value(core.web_drop_snapshot()).unwrap())
        }
        "vela_set_guest_mode" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_guest_mode(a.enabled)).unwrap())
        }
        "vela_respond_guest_request" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                request_id: String,
                accepted: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(OkResult {
                ok: core.resolve_pending_guest(a.accepted, Some(&a.request_id)),
                error: None,
            })
            .unwrap())
        }
        "vela_send_guest_file" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                device_id: String,
                file_path: String,
            }
            let a: A = parse_args(args)?;
            let Some(target) = core.find_device(&a.device_id) else {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Guest device unreachable".to_string()),
                })
                .unwrap());
            };
            if target.lan_ip.is_empty() && target.tailscale_ip.is_empty() {
                return Ok(serde_json::to_value(OkResult {
                    ok: false,
                    error: Some("Guest device unreachable".to_string()),
                })
                .unwrap());
            }
            Ok(serde_json::to_value(core.sender.send_guest_file(&target, &a.file_path).await).unwrap())
        }
        "vela_start_drag" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                saved_path: String,
            }
            let a: A = parse_args(args)?;
            if !a.saved_path.is_empty() && Path::new(&a.saved_path).exists() {
                std::thread::spawn(move || {
                    let _ = win32_native::start_file_drag(&a.saved_path);
                });
            }
            Ok(serde_json::Value::Null)
        }
        "vela_hide_popover" => {
            core.destroy_popover();
            Ok(serde_json::Value::Null)
        }
        "vela_dismiss_notification" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                from_id: String,
                key: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.dismiss_mirrored_notification(&a.from_id, &a.key)).unwrap())
        }
        "vela_reply_notification" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                from_id: String,
                key: String,
                reply_text: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.reply_mirrored_notification(&a.from_id, &a.key, &a.reply_text)
                    .await,
            )
            .unwrap())
        }
        "vela_copy_notification_otp" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                from_id: String,
                key: String,
                otp: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.copy_mirrored_otp(&a.from_id, &a.key, &a.otp)).unwrap())
        }
        "vela_request_continuity_capture" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                target_id: String,
                mode: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.request_continuity_capture(&a.target_id, &a.mode).await,
            )
            .unwrap())
        }
        "vela_set_tab_handoff_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_tab_handoff_enabled(a.enabled)).unwrap())
        }
        "vela_regenerate_tab_handoff_token" => {
            Ok(serde_json::to_value(core.regenerate_tab_handoff_token()).unwrap())
        }
        "vela_open_tab_handoff" => {
            Ok(serde_json::to_value(core.open_remote_tab_handoff()).unwrap())
        }
        "vela_dismiss_tab_handoff" => {
            Ok(serde_json::to_value(core.dismiss_remote_tab_handoff()).unwrap())
        }
        "vela_set_wireless_adb_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_wireless_adb_enabled(a.enabled)).unwrap())
        }
        "vela_set_wireless_adb_auto_connect" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_wireless_adb_auto_connect(a.enabled)).unwrap())
        }
        "vela_wireless_adb_start_qr" => match core.wireless_adb_start_qr() {
            Ok(session) => Ok(serde_json::to_value(session).unwrap()),
            Err(err) => Err(err),
        },
        "vela_wireless_adb_cancel_qr" => {
            Ok(serde_json::to_value(core.wireless_adb_cancel_qr()).unwrap())
        }
        "vela_wireless_adb_pair_code" => {
            #[derive(Deserialize)]
            struct A {
                address: String,
                code: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.wireless_adb_pair_code(&a.address, &a.code).await).unwrap())
        }
        "vela_wireless_adb_connect" => {
            #[derive(Deserialize)]
            struct A {
                address: Option<String>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.wireless_adb_connect(a.address.as_deref()).await).unwrap())
        }
        "vela_wireless_adb_disconnect" => {
            Ok(serde_json::to_value(core.wireless_adb_disconnect().await).unwrap())
        }
        "vela_wireless_adb_scan" => {
            Ok(serde_json::to_value(core.wireless_adb_scan()).unwrap())
        }
        "vela_wireless_adb_grant_secure_settings" => {
            #[derive(Deserialize)]
            struct A {
                serial: Option<String>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.wireless_adb_grant_secure_settings(a.serial.as_deref()).await,
            )
            .unwrap())
        }
        "vela_webcam_start" => {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct A {
                target_id: String,
                facing: Option<String>,
                width: Option<u16>,
                height: Option<u16>,
                fps: Option<u16>,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(
                core.webcam_start(
                    &a.target_id,
                    a.facing.as_deref().unwrap_or("back"),
                    a.width.unwrap_or(crate::webcam::DEFAULT_WEBCAM_WIDTH),
                    a.height.unwrap_or(crate::webcam::DEFAULT_WEBCAM_HEIGHT),
                    a.fps.unwrap_or(crate::webcam::DEFAULT_WEBCAM_FPS),
                )
                .await,
            )
            .unwrap())
        }
        "vela_webcam_stop" => Ok(serde_json::to_value(core.webcam_stop().await).unwrap()),
        "vela_webcam_switch_camera" => {
            Ok(serde_json::to_value(core.webcam_switch_camera()).unwrap())
        }
        "vela_webcam_rotate" => Ok(serde_json::to_value(core.webcam_rotate()).unwrap()),
        "vela_webcam_toggle_mirror" => {
            Ok(serde_json::to_value(core.webcam_toggle_mirror()).unwrap())
        }
        "vela_webcam_register_driver" => {
            Ok(serde_json::to_value(core.webcam_register_driver().await).unwrap())
        }
        "vela_webcam_unregister_driver" => {
            Ok(serde_json::to_value(core.webcam_unregister_driver().await).unwrap())
        }
        "vela_mirror_start" => {
            #[derive(Deserialize, Default)]
            struct A {
                #[serde(default)]
                opts: Option<crate::phone_mirror::PhoneMirrorStartOptions>,
            }
            let a: A = parse_args(args).unwrap_or_default();
            core.mirror_start(a.opts.unwrap_or(crate::phone_mirror::PhoneMirrorStartOptions {
                serial: None,
                device_name: None,
                max_size: None,
                bitrate_mbps: None,
                fps: None,
                codec: None,
                screen_off: None,
            }))
            .await
            .map(|snap| serde_json::to_value(snap).unwrap())
        }
        "vela_mirror_stop" => Ok(serde_json::to_value(core.mirror_stop()).unwrap()),
        "vela_mirror_set_screen_off" => {
            #[derive(Deserialize)]
            struct A {
                off: bool,
            }
            let a: A = parse_args(args)?;
            core.mirror_set_screen_off(a.off)
                .map(|snap| serde_json::to_value(snap).unwrap())
        }
        "vela_mirror_input" => {
            #[derive(Deserialize)]
            struct A {
                event: crate::phone_mirror::MirrorInputEvent,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.mirror_input(a.event)).unwrap())
        }
        "vela_set_universal_control_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_universal_control_enabled(a.enabled).await).unwrap())
        }
        "vela_set_universal_control_edge" => {
            #[derive(Deserialize)]
            struct A {
                edge: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_universal_control_edge(&a.edge)).unwrap())
        }
        "vela_set_universal_control_sensitivity" => {
            #[derive(Deserialize)]
            struct A {
                sensitivity: f32,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_universal_control_sensitivity(a.sensitivity)).unwrap())
        }
        "vela_universal_control_engage" => core
            .universal_control_engage()
            .map(|snap| serde_json::to_value(snap).unwrap()),
        "vela_universal_control_release" => {
            Ok(serde_json::to_value(core.universal_control_release()).unwrap())
        }
        "vela_remote_desktop_stop" => {
            Ok(serde_json::to_value(core.remote_desktop_stop()).unwrap())
        }
        "vela_remote_desktop_set_privacy" => {
            #[derive(Deserialize)]
            struct A {
                enable: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.remote_desktop_set_privacy(a.enable)).unwrap())
        }
        "vela_set_auto_check_updates" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_auto_check_updates(a.enabled)).unwrap())
        }
        "vela_set_sound_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_sound_enabled(a.enabled)).unwrap())
        }
        "vela_set_sound_volume" => {
            #[derive(Deserialize)]
            struct A {
                volume: u8,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_sound_volume(a.volume)).unwrap())
        }
        "vela_set_clipboard_sound_enabled" => {
            #[derive(Deserialize)]
            struct A {
                enabled: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.set_clipboard_sound_enabled(a.enabled)).unwrap())
        }
        "vela_check_for_updates" => {
            #[derive(Deserialize)]
            struct A {
                #[serde(default)]
                force: bool,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.check_for_updates(a.force).await).unwrap())
        }
        "vela_install_update" => {
            Ok(serde_json::to_value(core.install_update().await).unwrap())
        }
        "vela_dismiss_update" => {
            #[derive(Deserialize)]
            struct A {
                version: String,
            }
            let a: A = parse_args(args)?;
            Ok(serde_json::to_value(core.dismiss_update(a.version)).unwrap())
        }
        other => Err(format!("Unknown RPC command: {other}")),
    }
}

pub struct VelaDaemonTray {
    core: Arc<VelaCore>,
    bridge: Arc<LinuxUiBridge>,
    icon_argb: Vec<ksni::Icon>,
}

fn load_embedded_tray_icon() -> Vec<ksni::Icon> {
    let png_bytes = include_bytes!("../icons/32x32.png");
    let Ok(img) = image::load_from_memory(png_bytes) else {
        let dark = win32_native::is_system_dark_mode();
        let rgba = render_tray_rgba(32, true, dark);
        let mut argb = Vec::with_capacity(rgba.len());
        for px in rgba.chunks_exact(4) {
            argb.push(px[3]);
            argb.push(px[0]);
            argb.push(px[1]);
            argb.push(px[2]);
        }
        return vec![ksni::Icon {
            width: 32,
            height: 32,
            data: argb,
        }];
    };
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    let mut argb = Vec::with_capacity((w * h * 4) as usize);
    for px in rgba.pixels() {
        argb.push(px[3]);
        argb.push(px[0]);
        argb.push(px[1]);
        argb.push(px[2]);
    }
    vec![ksni::Icon {
        width: w as i32,
        height: h as i32,
        data: argb,
    }]
}

impl Tray for VelaDaemonTray {
    fn id(&self) -> String {
        "com.veladrop.desktop".to_string()
    }

    fn title(&self) -> String {
        "Vela".to_string()
    }

    fn icon_pixmap(&self) -> Vec<ksni::Icon> {
        self.icon_argb.clone()
    }

    fn tool_tip(&self) -> ksni::ToolTip {
        let g = self.core.state.read().unwrap();
        let online_count = g
            .enriched_devices
            .iter()
            .filter(|d| d.device.paired.unwrap_or(false) && d.device.online)
            .count();
        let desc = if online_count > 0 {
            format!("{online_count} paired online")
        } else {
            "LAN discovery active".to_string()
        };
        ksni::ToolTip {
            title: "Vela".to_string(),
            description: desc,
            icon_name: String::new(),
            icon_pixmap: Vec::new(),
        }
    }

    fn activate(&mut self, _x: i32, _y: i32) {
        let core = self.core.clone();
        let _ = self.bridge.spawn_task(async move {
            core.toggle_popover();
        });
    }

    fn menu(&self) -> Vec<MenuItem<Self>> {
        let (status_label, auto_clip, auto_open, sort_cat, ble_en, start_login) = {
            let g = self.core.state.read().unwrap();
            let online_count = g
                .enriched_devices
                .iter()
                .filter(|d| d.device.paired.unwrap_or(false) && d.device.online)
                .count();
            let status = if online_count > 0 {
                format!("LAN Ready ({online_count} paired online)")
            } else {
                "LAN Discovery Active".to_string()
            };
            (
                status,
                g.auto_clipboard_sync,
                g.auto_open_received,
                g.sort_by_category,
                g.ble_proximity_enabled,
                g.start_on_login,
            )
        };

        vec![
            StandardItem {
                label: status_label,
                enabled: false,
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            StandardItem {
                label: "Open Top Portal".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        core.open_portal(false);
                    });
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Open Vela Panel".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        core.show_popover();
                    });
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Scan Nearby Devices".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        core.refresh_discovery();
                    });
                }),
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            CheckmarkItem {
                label: "Auto Clipboard Sync".to_string(),
                checked: auto_clip,
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let cur = core.state.read().unwrap().auto_clipboard_sync;
                        core.set_auto_clipboard_sync(!cur);
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Auto-Open Saved Folder".to_string(),
                checked: auto_open,
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let cur = core.state.read().unwrap().auto_open_received;
                        core.set_auto_open_received(!cur);
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Auto-Sort by Category".to_string(),
                checked: sort_cat,
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let cur = core.state.read().unwrap().sort_by_category;
                        core.set_sort_by_category(!cur);
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "BLE Proximity".to_string(),
                checked: ble_en,
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let cur = core.state.read().unwrap().ble_proximity_enabled;
                        core.set_ble_proximity_enabled(!cur);
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Start on Login".to_string(),
                checked: start_login,
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let cur = core.state.read().unwrap().start_on_login;
                        core.set_start_on_login(!cur);
                    });
                }),
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            StandardItem {
                label: "Open Downloads Folder".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let core = this.core.clone();
                    let _ = this.bridge.spawn_task(async move {
                        let dir = core.current_drop_dir();
                        let _ = std::fs::create_dir_all(&dir);
                        let _ = win32_native::open_path(&dir.to_string_lossy());
                    });
                }),
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            StandardItem {
                label: "Quit Vela".to_string(),
                activate: Box::new(|this: &mut Self| {
                    this.bridge.quit_notify.notify_waiters();
                }),
                ..Default::default()
            }
            .into(),
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ensure_ui_spawned_safe_from_non_tokio_os_thread() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .expect("build current-thread runtime");
        let bridge = LinuxUiBridge::new();
        bridge.set_runtime(rt.handle().clone());

        std::env::set_var("VELADROP_UI_BIN", "/bin/true");
        let bridge_thread = bridge.clone();
        let handle = std::thread::spawn(move || {
            bridge_thread.request_show_popover();
        });
        handle
            .join()
            .expect("calling request_show_popover from plain OS thread must not panic");

        rt.block_on(async {
            tokio::time::sleep(Duration::from_millis(80)).await;
        });
        std::env::remove_var("VELADROP_UI_BIN");
    }

    #[test]
    fn broadcast_state_never_deadlocks_while_tray_model_locked() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .expect("build current-thread runtime");
        let bridge = LinuxUiBridge::new();
        bridge.set_runtime(rt.handle().clone());

        let (core, _rx) = VelaCore::initialize();
        let snap = core.state.read().unwrap().build_snapshot();

        let started = std::time::Instant::now();
        rt.block_on(async {
            bridge.broadcast_state(&snap);
            tokio::time::sleep(Duration::from_millis(10)).await;
        });
        assert!(
            started.elapsed() < Duration::from_millis(200),
            "broadcast_state must return immediately without blocking caller"
        );
    }
}
