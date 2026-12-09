use std::collections::HashMap;
use std::fs::File;
use std::io::Read;
use std::os::fd::{AsFd, AsRawFd, BorrowedFd, FromRawFd, OwnedFd};
use std::path::PathBuf;
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

use percent_encoding::percent_decode_str;
use tokio::sync::watch;
use wayland_client::globals::{registry_queue_init, GlobalListContents};
use wayland_client::protocol::{
    wl_buffer::{self, WlBuffer},
    wl_compositor::WlCompositor,
    wl_data_device::{self, WlDataDevice},
    wl_data_device_manager::{DndAction, WlDataDeviceManager},
    wl_data_offer::{self, WlDataOffer},
    wl_keyboard::{self, KeyState, WlKeyboard},
    wl_pointer::{self, ButtonState, WlPointer},
    wl_region::WlRegion,
    wl_registry::WlRegistry,
    wl_seat::{self, Capability, WlSeat},
    wl_shm::{self, WlShm},
    wl_shm_pool::WlShmPool,
    wl_surface::WlSurface,
};
use wayland_client::{delegate_noop, Connection, Dispatch, Proxy, QueueHandle};
use wayland_protocols_wlr::layer_shell::v1::client::{
    zwlr_layer_shell_v1::{Layer, ZwlrLayerShellV1},
    zwlr_layer_surface_v1::{self, Anchor, KeyboardInteractivity, ZwlrLayerSurfaceV1},
};

use crate::portal_render::{render_to_argb_buffer, PortalVisualState};
use crate::sender;
use crate::state::{AppEngine, UiEvent, UiSnapshot};

const SENSOR_W: i32 = 1200;
const SENSOR_H: i32 = 8;
const PORTAL_W: i32 = 1200;
const PORTAL_H: i32 = 176;

pub enum PortalCommand {
    UpdateSnapshot(UiSnapshot),
    ToggleManualPortal,
    FinishDrop(u32),
    Shutdown,
}

#[allow(dead_code)]
struct WaylandPortalApp {
    compositor: WlCompositor,
    shm: WlShm,
    surface: WlSurface,
    layer_surface: ZwlrLayerSurfaceV1,
    seat: Option<WlSeat>,
    data_device_mgr: Option<WlDataDeviceManager>,
    data_device: Option<WlDataDevice>,
    pointer: Option<WlPointer>,
    keyboard: Option<WlKeyboard>,

    configured: bool,
    pending_resize: bool,
    target_w: i32,
    target_h: i32,
    current_w: i32,
    current_h: i32,
    visual: PortalVisualState,
    manual_open: bool,
    drag_active: bool,
    leave_deadline: Option<Instant>,
    incoming_toast: Option<(String, String, Option<String>, Instant)>,
    last_history_id: Option<String>,
    last_snap: Option<UiSnapshot>,

    offers_mimes: HashMap<u32, Vec<String>>,
    offers_action: HashMap<u32, DndAction>,
    active_offer: Option<WlDataOffer>,
    pending_drop_offers: HashMap<u32, WlDataOffer>,
    last_enter_serial: u32,
    accepted_mime: Option<String>,
    pointer_xy: (f64, f64),

    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    ui_tx: async_channel::Sender<UiEvent>,
    cmd_tx: mpsc::Sender<PortalCommand>,
    needs_redraw: bool,
}

impl WaylandPortalApp {
    fn dark_mode(&self) -> bool {
        self.last_snap
            .as_ref()
            .and_then(|s| s.dark_theme)
            .unwrap_or(true)
    }

    fn target_name(&self) -> String {
        let Some(ref snap) = self.last_snap else {
            return String::new();
        };
        if let Some(ref tid) = snap.active_target_id {
            if let Some(d) = snap.devices.iter().find(|d| &d.record.device_id == tid) {
                return d.record.name.clone();
            }
        }
        snap.devices
            .iter()
            .find(|d| d.record.paired && d.record.online)
            .map(|d| d.record.name.clone())
            .unwrap_or_default()
    }

    fn desired_state(&self) -> (PortalVisualState, i32, i32, KeyboardInteractivity) {
        let dark = self.dark_mode();
        if self.drag_active || self.manual_open {
            return (
                PortalVisualState::DragPortal {
                    target_name: self.target_name(),
                    armed: self.drag_active,
                    dark,
                },
                PORTAL_W,
                PORTAL_H,
                if self.manual_open {
                    KeyboardInteractivity::OnDemand
                } else {
                    KeyboardInteractivity::None
                },
            );
        }

        if let Some(ref snap) = self.last_snap {
            if let Some(ref pp) = snap.pending_pair {
                return (
                    PortalVisualState::PairCard {
                        peer_name: pp.peer_name.clone(),
                        code: pp.code.clone(),
                        dark,
                    },
                    PORTAL_W,
                    PORTAL_H,
                    KeyboardInteractivity::None,
                );
            }
            if let Some(ref tr) = snap.active_transfer {
                return (
                    PortalVisualState::TransferCapsule {
                        direction: tr.direction.to_string(),
                        filename: tr.filename.clone(),
                        peer_name: tr.peer_name.clone(),
                        pct: tr.pct,
                        dark,
                    },
                    PORTAL_W,
                    PORTAL_H,
                    KeyboardInteractivity::None,
                );
            }
        }

        if let Some((ref filename, ref peer_name, _, ts)) = self.incoming_toast {
            if ts.elapsed() < Duration::from_secs(4) {
                return (
                    PortalVisualState::IncomingComplete {
                        filename: filename.clone(),
                        peer_name: peer_name.clone(),
                        dark,
                    },
                    PORTAL_W,
                    PORTAL_H,
                    KeyboardInteractivity::None,
                );
            }
        }

        (
            PortalVisualState::IdleSensor,
            SENSOR_W,
            SENSOR_H,
            KeyboardInteractivity::None,
        )
    }

    fn sync_state_and_draw(&mut self, qh: &QueueHandle<Self>) {
        if let Some((_, _, _, ts)) = self.incoming_toast {
            if ts.elapsed() >= Duration::from_secs(4) {
                self.incoming_toast = None;
            }
        }

        let (next_visual, next_w, next_h, kb_mode) = self.desired_state();
        let size_changed = next_w != self.target_w || next_h != self.target_h;
        let visual_changed = next_visual != self.visual;

        if size_changed {
            self.target_w = next_w;
            self.target_h = next_h;
            self.visual = next_visual;
            self.pending_resize = true;
            self.needs_redraw = true;
            self.layer_surface.set_size(next_w as u32, next_h as u32);
            self.layer_surface.set_keyboard_interactivity(kb_mode);
            // Commit size change WITHOUT attaching a mismatched buffer; Configure will draw!
            self.surface.commit();
            return;
        }

        if visual_changed {
            self.visual = next_visual;
            self.needs_redraw = true;
        }

        if self.configured && !self.pending_resize && self.needs_redraw {
            self.draw_and_commit(qh);
            self.needs_redraw = false;
        }
    }

    fn update_input_region(&self, qh: &QueueHandle<Self>, w: i32, h: i32) {
        let region = self.compositor.create_region(qh, ());
        if matches!(self.visual, PortalVisualState::IdleSensor)
            || (matches!(self.visual, PortalVisualState::DragPortal { .. }) && self.drag_active)
        {
            region.add(0, 0, w, h);
        } else {
            let box_w = 420.min(w);
            let box_x = (w - box_w) / 2;
            region.add(box_x, 0, box_w, h.min(164));
        }
        self.surface.set_input_region(Some(&region));
        region.destroy();
    }

    fn draw_and_commit(&self, qh: &QueueHandle<Self>) {
        let w = self.current_w.max(1);
        let h = self.current_h.max(1);
        let pixels = render_to_argb_buffer(w, h, &self.visual);
        let byte_len = pixels.len();

        let Ok(mut memfd) = create_shm_file(byte_len) else {
            return;
        };
        use std::io::Write;
        if memfd.write_all(&pixels).is_err() {
            return;
        }
        let pool = self.shm.create_pool(memfd.as_fd(), byte_len as i32, qh, ());
        let buffer = pool.create_buffer(0, w, h, w * 4, wl_shm::Format::Argb8888, qh, ());
        self.update_input_region(qh, w, h);
        self.surface.attach(Some(&buffer), 0, 0);
        self.surface.damage_buffer(0, 0, w, h);
        self.surface.commit();
        pool.destroy();
    }

    fn handle_snapshot(&mut self, snap: UiSnapshot) {
        if let Some(first) = snap.history.first() {
            if self.last_history_id.as_deref() != Some(&first.id) {
                self.last_history_id = Some(first.id.clone());
                if first.direction == "in" && first.ok {
                    self.incoming_toast = Some((
                        first.filename.clone(),
                        first.peer_name.clone(),
                        first.saved_path.clone(),
                        Instant::now(),
                    ));
                }
            }
        }
        self.last_snap = Some(snap);
        if !matches!(self.visual, PortalVisualState::IdleSensor) {
            self.needs_redraw = true;
        }
    }
}

fn create_shm_file(size: usize) -> std::io::Result<File> {
    let name = std::ffi::CString::new("veladrop-portal-shm").unwrap();
    let fd = unsafe { libc::memfd_create(name.as_ptr(), libc::MFD_CLOEXEC) };
    if fd < 0 {
        return Err(std::io::Error::last_os_error());
    }
    let file = unsafe { File::from_raw_fd(fd) };
    file.set_len(size as u64)?;
    Ok(file)
}

fn parse_uri_list_raw(raw: &str) -> Vec<PathBuf> {
    let mut out = Vec::new();
    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("file://") {
            let path_part = if rest.starts_with('/') {
                rest
            } else {
                rest.find('/').map(|i| &rest[i..]).unwrap_or(rest)
            };
            let decoded = percent_decode_str(path_part).decode_utf8_lossy().to_string();
            if !decoded.is_empty() {
                out.push(PathBuf::from(decoded));
            }
        }
    }
    out
}

fn parse_uri_list(raw: &str) -> Vec<PathBuf> {
    parse_uri_list_raw(raw)
        .into_iter()
        .filter(|pb| pb.exists())
        .collect()
}

pub fn spawn_wayland_portal(
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    ui_tx: async_channel::Sender<UiEvent>,
) -> Option<mpsc::Sender<PortalCommand>> {
    let conn = Connection::connect_to_env().ok()?;
    let (globals, mut event_queue) = registry_queue_init::<WaylandPortalApp>(&conn).ok()?;
    let qh = event_queue.handle();

    let compositor: WlCompositor = globals.bind(&qh, 1..=6, ()).ok()?;
    let shm: WlShm = globals.bind(&qh, 1..=2, ()).ok()?;
    let layer_shell: ZwlrLayerShellV1 = globals.bind(&qh, 1..=4, ()).ok()?;
    let seat: Option<WlSeat> = globals.bind(&qh, 1..=9, ()).ok();
    let data_device_mgr: Option<WlDataDeviceManager> = globals.bind(&qh, 1..=3, ()).ok();

    let surface = compositor.create_surface(&qh, ());
    let layer_surface = layer_shell.get_layer_surface(
        &surface,
        None,
        Layer::Overlay,
        "vela-portal".to_string(),
        &qh,
        (),
    );
    layer_surface.set_anchor(Anchor::Top);
    layer_surface.set_size(SENSOR_W as u32, SENSOR_H as u32);
    layer_surface.set_exclusive_zone(-1);
    layer_surface.set_keyboard_interactivity(KeyboardInteractivity::None);
    surface.commit();

    let data_device = match (&data_device_mgr, &seat) {
        (Some(mgr), Some(s)) => Some(mgr.get_data_device(s, &qh, ())),
        _ => None,
    };

    let (cmd_tx, cmd_rx) = mpsc::channel::<PortalCommand>();

    let mut app = WaylandPortalApp {
        compositor,
        shm,
        surface,
        layer_surface,
        seat,
        data_device_mgr,
        data_device,
        pointer: None,
        keyboard: None,
        configured: false,
        pending_resize: false,
        target_w: SENSOR_W,
        target_h: SENSOR_H,
        current_w: SENSOR_W,
        current_h: SENSOR_H,
        visual: PortalVisualState::IdleSensor,
        manual_open: false,
        drag_active: false,
        leave_deadline: None,
        incoming_toast: None,
        last_history_id: None,
        last_snap: None,
        offers_mimes: HashMap::new(),
        offers_action: HashMap::new(),
        active_offer: None,
        pending_drop_offers: HashMap::new(),
        last_enter_serial: 0,
        accepted_mime: None,
        pointer_xy: (0.0, 0.0),
        engine,
        rt,
        ui_tx,
        cmd_tx: cmd_tx.clone(),
        needs_redraw: true,
    };

    std::thread::Builder::new()
        .name("vela-wayland-portal".into())
        .spawn(move || {
            if let Err(e) = event_queue.roundtrip(&mut app) {
                eprintln!("[Vela] Wayland portal initial roundtrip error: {e}");
                return;
            }
            let wl_fd = conn.as_fd().as_raw_fd();

            loop {
                while let Ok(cmd) = cmd_rx.try_recv() {
                    match cmd {
                        PortalCommand::UpdateSnapshot(snap) => app.handle_snapshot(snap),
                        PortalCommand::ToggleManualPortal => {
                            app.manual_open = !app.manual_open;
                            app.needs_redraw = true;
                        }
                        PortalCommand::FinishDrop(id) => {
                            if let Some(offer) = app.pending_drop_offers.remove(&id) {
                                let act = app
                                    .offers_action
                                    .remove(&id)
                                    .unwrap_or(DndAction::Copy);
                                if offer.version() >= 3 && act != DndAction::None {
                                    offer.finish();
                                }
                                offer.destroy();
                            }
                        }
                        PortalCommand::Shutdown => return,
                    }
                }

                if let Some(deadline) = app.leave_deadline {
                    if Instant::now() >= deadline {
                        app.leave_deadline = None;
                        if let Some(offer) = app.active_offer.take() {
                            offer.destroy();
                        }
                        app.accepted_mime = None;
                        app.offers_mimes.clear();
                        app.offers_action.clear();
                        app.drag_active = false;
                        app.needs_redraw = true;
                    }
                }

                app.sync_state_and_draw(&qh);
                if let Err(e) = conn.flush() {
                    eprintln!("[Vela] Wayland portal flush error: {e}");
                    return;
                }

                if let Some(guard) = event_queue.prepare_read() {
                    let mut pfd = libc::pollfd {
                        fd: wl_fd,
                        events: libc::POLLIN,
                        revents: 0,
                    };
                    let ready = unsafe { libc::poll(&mut pfd, 1, 40) };
                    if ready > 0 {
                        match guard.read() {
                            Ok(_) => {}
                            Err(wayland_client::backend::WaylandError::Io(ref io_err))
                                if io_err.kind() == std::io::ErrorKind::WouldBlock => {}
                            Err(e) => {
                                eprintln!("[Vela] Wayland portal read error: {e}");
                                return;
                            }
                        }
                    } else {
                        drop(guard);
                    }
                }
                if let Err(e) = event_queue.dispatch_pending(&mut app) {
                    eprintln!("[Vela] Wayland portal dispatch error: {e}");
                    return;
                }
            }
        })
        .ok()?;

    Some(cmd_tx)
}

impl Dispatch<WlRegistry, GlobalListContents> for WaylandPortalApp {
    fn event(
        _state: &mut Self,
        _proxy: &WlRegistry,
        _event: wayland_client::protocol::wl_registry::Event,
        _data: &GlobalListContents,
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
    }
}

delegate_noop!(WaylandPortalApp: ignore WlCompositor);
delegate_noop!(WaylandPortalApp: ignore WlShm);
delegate_noop!(WaylandPortalApp: ignore WlShmPool);
delegate_noop!(WaylandPortalApp: ignore WlRegion);
delegate_noop!(WaylandPortalApp: ignore WlSurface);
delegate_noop!(WaylandPortalApp: ignore WlDataDeviceManager);
delegate_noop!(WaylandPortalApp: ignore ZwlrLayerShellV1);

impl Dispatch<WlBuffer, ()> for WaylandPortalApp {
    fn event(
        _state: &mut Self,
        buffer: &WlBuffer,
        event: wl_buffer::Event,
        _data: &(),
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
        if let wl_buffer::Event::Release = event {
            buffer.destroy();
        }
    }
}

impl Dispatch<ZwlrLayerSurfaceV1, ()> for WaylandPortalApp {
    fn event(
        state: &mut Self,
        layer_surface: &ZwlrLayerSurfaceV1,
        event: zwlr_layer_surface_v1::Event,
        _data: &(),
        _conn: &Connection,
        qh: &QueueHandle<Self>,
    ) {
        match event {
            zwlr_layer_surface_v1::Event::Configure {
                serial,
                width,
                height,
            } => {
                layer_surface.ack_configure(serial);
                state.configured = true;
                state.pending_resize = false;
                if width > 0 {
                    state.current_w = width as i32;
                }
                if height > 0 {
                    state.current_h = height as i32;
                }
                state.draw_and_commit(qh);
                state.needs_redraw = false;
            }
            zwlr_layer_surface_v1::Event::Closed => {
                state.manual_open = false;
                state.drag_active = false;
            }
            _ => {}
        }
    }
}

impl Dispatch<WlSeat, ()> for WaylandPortalApp {
    fn event(
        state: &mut Self,
        seat: &WlSeat,
        event: wl_seat::Event,
        _data: &(),
        _conn: &Connection,
        qh: &QueueHandle<Self>,
    ) {
        if let wl_seat::Event::Capabilities {
            capabilities: wayland_client::WEnum::Value(caps),
        } = event
        {
            if caps.contains(Capability::Pointer) && state.pointer.is_none() {
                state.pointer = Some(seat.get_pointer(qh, ()));
            }
            if caps.contains(Capability::Keyboard) && state.keyboard.is_none() {
                state.keyboard = Some(seat.get_keyboard(qh, ()));
            }
        }
    }
}

impl Dispatch<WlPointer, ()> for WaylandPortalApp {
    fn event(
        state: &mut Self,
        _proxy: &WlPointer,
        event: wl_pointer::Event,
        _data: &(),
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
        match event {
            wl_pointer::Event::Enter {
                surface_x,
                surface_y,
                ..
            }
            | wl_pointer::Event::Motion {
                surface_x,
                surface_y,
                ..
            } => {
                state.pointer_xy = (surface_x, surface_y);
            }
            wl_pointer::Event::Button {
                state: wayland_client::WEnum::Value(ButtonState::Pressed),
                button,
                ..
            } => {
                if button == 273 {
                    state.manual_open = false;
                    state.needs_redraw = true;
                } else if button == 272 {
                    match &state.visual {
                        PortalVisualState::IncomingComplete { .. } => {
                            if let Some((_, _, Some(saved), _)) = state.incoming_toast.take() {
                                sender::open_path_detached(std::path::Path::new(&saved));
                            } else {
                                let _ = state.ui_tx.send_blocking(UiEvent::ShowWindow);
                            }
                            state.needs_redraw = true;
                        }
                        PortalVisualState::PairCard { .. } => {
                            let _ = state.ui_tx.send_blocking(UiEvent::ShowWindow);
                        }
                        PortalVisualState::DragPortal { .. } if state.manual_open => {
                            if state.pointer_xy.1 < 50.0 {
                                state.manual_open = false;
                            } else {
                                let _ = state.ui_tx.send_blocking(UiEvent::ShowWindow);
                                state.manual_open = false;
                            }
                            state.needs_redraw = true;
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
}

impl Dispatch<WlKeyboard, ()> for WaylandPortalApp {
    fn event(
        state: &mut Self,
        _proxy: &WlKeyboard,
        event: wl_keyboard::Event,
        _data: &(),
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
        if let wl_keyboard::Event::Key {
            key,
            state: wayland_client::WEnum::Value(KeyState::Pressed),
            ..
        } = event
        {
            if key == 1 && state.manual_open {
                state.manual_open = false;
                state.needs_redraw = true;
            }
        }
    }
}

impl Dispatch<WlDataOffer, ()> for WaylandPortalApp {
    fn event(
        state: &mut Self,
        offer: &WlDataOffer,
        event: wl_data_offer::Event,
        _data: &(),
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
        let id = offer.id().protocol_id();
        match event {
            wl_data_offer::Event::Offer { mime_type } => {
                state.offers_mimes.entry(id).or_default().push(mime_type);
            }
            wl_data_offer::Event::Action {
                dnd_action: wayland_client::WEnum::Value(act),
            } => {
                state.offers_action.insert(id, act);
            }
            _ => {}
        }
    }
}

impl Dispatch<WlDataDevice, ()> for WaylandPortalApp {
    wayland_client::event_created_child!(WaylandPortalApp, WlDataDevice, [
        wl_data_device::EVT_DATA_OFFER_OPCODE => (WlDataOffer, ()),
    ]);

    fn event(
        state: &mut Self,
        _proxy: &WlDataDevice,
        event: wl_data_device::Event,
        _data: &(),
        conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
        match event {
            wl_data_device::Event::DataOffer { id } => {
                state.offers_mimes.insert(id.id().protocol_id(), Vec::new());
            }
            wl_data_device::Event::Selection { id } => {
                if let Some(offer) = id {
                    let oid = offer.id().protocol_id();
                    state.offers_mimes.remove(&oid);
                    state.offers_action.remove(&oid);
                    offer.destroy();
                }
            }
            wl_data_device::Event::Enter {
                serial,
                id: Some(offer),
                ..
            } => {
                let oid = offer.id().protocol_id();
                if let Some(prev) = state.active_offer.take() {
                    if prev.id().protocol_id() != oid {
                        prev.destroy();
                    }
                }
                let mimes = state.offers_mimes.get(&oid);
                let best_mime = mimes.and_then(|list| {
                    list.iter()
                        .find(|m| m.as_str() == "text/uri-list")
                        .or_else(|| list.iter().find(|m| m.contains("uri-list")))
                        .or_else(|| list.iter().find(|m| m.contains("gnome-copied-files")))
                        .cloned()
                });
                let has_known_non_file =
                    best_mime.is_none() && mimes.map(|v| !v.is_empty()).unwrap_or(false);
                if has_known_non_file {
                    offer.accept(serial, None);
                    let _ = conn.flush();
                    offer.destroy();
                    state.offers_mimes.remove(&oid);
                    state.offers_action.remove(&oid);
                    return;
                }
                let mime = best_mime.unwrap_or_else(|| "text/uri-list".to_string());
                offer.accept(serial, Some(mime.clone()));
                if offer.version() >= 3 {
                    offer.set_actions(DndAction::Copy, DndAction::Copy);
                }
                let _ = conn.flush();
                state.last_enter_serial = serial;
                state.accepted_mime = Some(mime);
                state.active_offer = Some(offer);
                state.leave_deadline = None;
                state.drag_active = true;
                state.needs_redraw = true;
            }
            wl_data_device::Event::Motion { .. } => {
                state.leave_deadline = None;
                if let (Some(ref offer), Some(ref mime)) = (&state.active_offer, &state.accepted_mime)
                {
                    offer.accept(state.last_enter_serial, Some(mime.clone()));
                }
            }
            wl_data_device::Event::Leave => {
                state.leave_deadline = Some(Instant::now() + Duration::from_millis(240));
            }
            wl_data_device::Event::Drop => {
                state.leave_deadline = None;
                state.drag_active = false;
                state.manual_open = false;
                state.needs_redraw = true;

                if let Some(offer) = state.active_offer.take() {
                    let oid = offer.id().protocol_id();
                    let mime = state
                        .accepted_mime
                        .take()
                        .unwrap_or_else(|| "text/uri-list".to_string());
                    let mut fds = [0i32; 2];
                    if unsafe { libc::pipe(fds.as_mut_ptr()) } == 0 {
                        let read_fd = unsafe { OwnedFd::from_raw_fd(fds[0]) };
                        let write_fd = unsafe { OwnedFd::from_raw_fd(fds[1]) };
                        offer.receive(mime, unsafe {
                            BorrowedFd::borrow_raw(write_fd.as_raw_fd())
                        });
                        let _ = conn.flush();
                        drop(write_fd);

                        state.pending_drop_offers.insert(oid, offer);
                        let eng = state.engine.clone();
                        let rt = state.rt.clone();
                        let cmd_tx = state.cmd_tx.clone();
                        std::thread::spawn(move || {
                            let mut file = File::from(read_fd);
                            let mut buf = String::new();
                            let _ = file.read_to_string(&mut buf);
                            let _ = cmd_tx.send(PortalCommand::FinishDrop(oid));
                            let paths = parse_uri_list(&buf);
                            if !paths.is_empty() {
                                rt.spawn(async move {
                                    match eng.active_target_device().await {
                                        Some(peer) if peer.paired => {
                                            let (tx, rx) = watch::channel(false);
                                            eng.register_outgoing_cancel(tx).await;
                                            let _ = sender::send_files(eng, peer, paths, rx).await;
                                        }
                                        _ => {
                                            eng.flash_notice("Pair with a device first").await;
                                        }
                                    }
                                });
                            }
                        });
                    } else {
                        offer.destroy();
                    }
                }
                state.offers_mimes.clear();
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::parse_uri_list_raw;
    use std::path::PathBuf;

    #[test]
    fn parses_standard_and_host_file_uris() {
        let raw = "# comment\r\nfile:///tmp/a%20b.txt\r\nfile://localhost/tmp/c.txt\r\nfile://Arch-Syid/tmp/d.txt\r\n";
        let got = parse_uri_list_raw(raw);
        assert_eq!(
            got,
            vec![
                PathBuf::from("/tmp/a b.txt"),
                PathBuf::from("/tmp/c.txt"),
                PathBuf::from("/tmp/d.txt"),
            ]
        );
    }

    #[test]
    fn parses_gnome_copied_files_payload() {
        let raw = "copy\nfile:///tmp/e.txt\n";
        let got = parse_uri_list_raw(raw);
        assert_eq!(got, vec![PathBuf::from("/tmp/e.txt")]);
    }
}
