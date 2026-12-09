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

use crate::portal_render::{
    build_file_card_surface, render_to_argb_buffer, GenieCardSpec, PortalAnim, PortalVisualState,
};
use crate::sender;
use crate::state::{AppEngine, UiEvent, UiSnapshot};

const SENSOR_W: i32 = 1200;
const SENSOR_H: i32 = 8;
const PORTAL_W: i32 = 1200;
const PORTAL_H: i32 = 300;

pub enum PortalCommand {
    UpdateSnapshot(UiSnapshot),
    ToggleManualPortal,
    StartGenieBeam {
        label: String,
        ext: String,
        count: usize,
        path: Option<PathBuf>,
        start_x: f64,
        start_y: f64,
    },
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

    anim_epoch: Instant,
    last_tick: Instant,
    last_draw: Instant,
    anim_open: f64,
    anim_opening: bool,
    anim_pull: f64,
    anim_ingest: f64,
    anim_genie_in: f64,
    anim_genie_out: f64,
    anim_pointer_x: f64,
    target_pointer_x: f64,
    target_pointer_y: f64,
    display_pct: f64,
    capsule_hidden: bool,
    last_visible_visual: Option<PortalVisualState>,
    genie_card: Option<GenieCardSpec>,
    genie_impact_fired: bool,
    outgoing_toast: Option<(String, String, Option<Instant>)>,
    incoming_phase_started: Option<Instant>,
    incoming_birth_pulsed: bool,
    swallowing_capsule: Option<PortalVisualState>,
    drop_grace_until: Option<Instant>,
    dome_exhaling_only: bool,
    seen_initial_snapshot: bool,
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

        // Flying Genie file card keeps portal open and never gets overwritten mid-flight
        if self.genie_card.is_some()
            || self
                .drop_grace_until
                .map(|d| Instant::now() < d)
                .unwrap_or(false)
        {
            return (
                PortalVisualState::DragPortal {
                    target_name: self.target_name(),
                    armed: true,
                    dark,
                },
                PORTAL_W,
                PORTAL_H,
                KeyboardInteractivity::None,
            );
        }

        if let Some(ref sw) = self.swallowing_capsule {
            return (sw.clone(), PORTAL_W, PORTAL_H, KeyboardInteractivity::None);
        }

        if let Some((ref filename, ref peer_name, _)) = self.outgoing_toast {
            return (
                PortalVisualState::OutgoingComplete {
                    filename: filename.clone(),
                    peer_name: peer_name.clone(),
                    dark,
                },
                PORTAL_W,
                PORTAL_H,
                KeyboardInteractivity::None,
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
                        pct: self.display_pct.round().clamp(0.0, 100.0) as u8,
                        dark,
                    },
                    PORTAL_W,
                    PORTAL_H,
                    KeyboardInteractivity::None,
                );
            }
        }

        if let Some((ref filename, ref peer_name, _, _)) = self.incoming_toast {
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

        if self.anim_open > 0.005
            || self.anim_ingest > 0.005
            || self.anim_genie_out > 0.001
        {
            if self.dome_exhaling_only {
                return (
                    PortalVisualState::DragPortal {
                        target_name: String::new(),
                        armed: false,
                        dark,
                    },
                    PORTAL_W,
                    PORTAL_H,
                    KeyboardInteractivity::None,
                );
            }
            let fallback = self.last_visible_visual.clone().unwrap_or_else(|| {
                PortalVisualState::DragPortal {
                    target_name: self.target_name(),
                    armed: false,
                    dark,
                }
            });
            return (fallback, PORTAL_W, PORTAL_H, KeyboardInteractivity::None);
        }

        (
            PortalVisualState::IdleSensor,
            SENSOR_W,
            SENSOR_H,
            KeyboardInteractivity::None,
        )
    }

    fn current_anim(&self) -> PortalAnim {
        PortalAnim {
            time: self.anim_epoch.elapsed().as_secs_f64(),
            open: self.anim_open,
            opening: self.anim_opening,
            pull: self.anim_pull,
            ingest: self.anim_ingest,
            pointer_x: self.anim_pointer_x,
            genie_in: self.anim_genie_in,
            genie_out: self.anim_genie_out,
            capsule_hidden: self.capsule_hidden,
        }
    }

    fn tick_animations(&mut self) -> bool {
        let dt = self.last_tick.elapsed().as_secs_f64().clamp(0.001, 0.05);
        self.last_tick = Instant::now();

        if let Some(d) = self.drop_grace_until {
            if Instant::now() >= d {
                self.drop_grace_until = None;
                if self.genie_card.is_none() {
                    self.dome_exhaling_only = true;
                }
            }
        }

        // Advance flying Genie file card (560ms); trigger delayed impact at 46% (~260ms)
        if let Some(ref mut card) = self.genie_card {
            card.progress += dt / 0.56;
            if card.progress >= 0.46 && !self.genie_impact_fired {
                self.genie_impact_fired = true;
                self.anim_ingest = 1.0;
            }
            if card.progress >= 1.0 {
                self.genie_card = None;
                self.genie_impact_fired = false;
                self.dome_exhaling_only = true;
            }
        }

        // Advance Outgoing Sent Hold (0.26s unfurl + 1.1s hold) -> 440ms S-curve Genie swallow
        let mut outgoing_genie_in = 0.0;
        if let Some((filename, peer_name, shown_at)) = self.outgoing_toast.clone() {
            if self.genie_card.is_none() {
                let start = shown_at.unwrap_or_else(|| {
                    let now = Instant::now();
                    self.outgoing_toast = Some((filename.clone(), peer_name.clone(), Some(now)));
                    now
                });
                let el = start.elapsed().as_secs_f64();
                if el < 0.26 {
                    outgoing_genie_in = (el / 0.26).clamp(0.001, 1.0);
                } else if el >= 1.36 {
                    self.outgoing_toast = None;
                    self.swallowing_capsule = Some(PortalVisualState::OutgoingComplete {
                        filename,
                        peer_name,
                        dark: self.dark_mode(),
                    });
                    self.anim_genie_out = 0.001;
                    self.anim_ingest = 0.70;
                }
            }
        }

        // Advance 4-Beat Incoming emergence (240ms portal-open -> 480ms genie-in -> 4s hold -> 440ms swallow)
        let mut incoming_beat1_hidden = false;
        self.anim_genie_in = outgoing_genie_in;
        if let Some((filename, peer_name, _, _)) = self.incoming_toast.clone() {
            let started = *self.incoming_phase_started.get_or_insert_with(Instant::now);
            let el = started.elapsed().as_secs_f64();
            if el < 0.24 {
                incoming_beat1_hidden = true;
                if el >= 0.11 && !self.incoming_birth_pulsed {
                    self.incoming_birth_pulsed = true;
                    self.anim_ingest = 0.65;
                }
            } else if el < 0.72 {
                self.anim_genie_in = ((el - 0.24) / 0.48).clamp(0.0, 1.0);
            } else if el >= 4.72 {
                self.incoming_toast = None;
                self.incoming_phase_started = None;
                self.incoming_birth_pulsed = false;
                self.swallowing_capsule = Some(PortalVisualState::IncomingComplete {
                    filename,
                    peer_name,
                    dark: self.dark_mode(),
                });
                self.anim_genie_out = 0.001;
                self.anim_ingest = 0.65;
            }
        }

        // Advance S-curve swallow UP into arch lip (440ms)
        if self.anim_genie_out > 0.0 {
            self.anim_genie_out += dt / 0.44;
            if self.anim_genie_out >= 1.0 {
                self.anim_genie_out = 0.0;
                self.swallowing_capsule = None;
                self.last_visible_visual = None;
                self.dome_exhaling_only = true;
            }
        }

        let has_pair = self
            .last_snap
            .as_ref()
            .and_then(|s| s.pending_pair.as_ref())
            .is_some();
        let transfer_pct = self
            .last_snap
            .as_ref()
            .and_then(|s| s.active_transfer.as_ref())
            .map(|t| t.pct as f64);

        let has_active_state = self.drag_active
            || self.manual_open
            || self.genie_card.is_some()
            || self.swallowing_capsule.is_some()
            || self.outgoing_toast.is_some()
            || self.incoming_toast.is_some()
            || has_pair
            || transfer_pct.is_some();
        if has_active_state || (self.anim_open <= 0.005 && self.anim_ingest <= 0.005) {
            self.dome_exhaling_only = false;
        }

        self.capsule_hidden = self.genie_card.is_some()
            || self.drop_grace_until.is_some()
            || self.dome_exhaling_only
            || incoming_beat1_hidden;

        let wants_open = has_active_state || self.drop_grace_until.is_some();

        if wants_open || self.anim_genie_out > 0.001 {
            self.anim_opening = true;
            self.anim_open = (self.anim_open + dt / 0.24).min(1.0);
        } else if self.anim_ingest > 0.18 {
            self.anim_opening = false;
            self.anim_open = (self.anim_open - dt * 0.55).max(0.55);
        } else {
            self.anim_opening = false;
            self.anim_open = (self.anim_open - dt / 0.24).max(0.0);
        }

        let target_pull = if self.genie_impact_fired && self.genie_card.is_some() {
            0.98
        } else if self.drag_active || self.genie_card.is_some() {
            0.70
        } else if self.anim_genie_in > 0.001 || self.anim_genie_out > 0.001 {
            0.85
        } else if self.incoming_toast.is_some() && self.capsule_hidden {
            0.35
        } else {
            0.0
        };
        let pull_rate = if target_pull > self.anim_pull {
            dt / 0.18
        } else {
            dt / 0.24
        };
        self.anim_pull += (target_pull - self.anim_pull) * pull_rate.min(1.0);

        if self.anim_ingest > 0.0 {
            self.anim_ingest = (self.anim_ingest - dt / 0.74).max(0.0);
        }

        let ptr_lerp = (dt * 12.0).min(1.0);
        self.anim_pointer_x += (self.target_pointer_x - self.anim_pointer_x) * ptr_lerp;

        if let Some(target_pct) = transfer_pct {
            let pct_lerp = (dt * 14.0).min(1.0);
            self.display_pct += (target_pct - self.display_pct) * pct_lerp;
        } else {
            self.display_pct = 0.0;
        }

        wants_open
            || self.anim_open > 0.005
            || self.anim_ingest > 0.005
            || self.anim_genie_out > 0.001
    }

    fn sync_state_and_draw(
        &mut self,
        qh: &QueueHandle<Self>,
        cached_card: Option<&cairo::ImageSurface>,
    ) {

        let (next_visual, next_w, next_h, kb_mode) = self.desired_state();
        if !matches!(next_visual, PortalVisualState::IdleSensor)
            && self.swallowing_capsule.is_none()
            && !self.dome_exhaling_only
        {
            self.last_visible_visual = Some(next_visual.clone());
        } else if matches!(next_visual, PortalVisualState::IdleSensor) {
            self.last_visible_visual = None;
        }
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
            self.draw_and_commit(qh, cached_card);
            self.needs_redraw = false;
        }
    }

    fn update_input_region(&self, qh: &QueueHandle<Self>, w: i32, h: i32) {
        let region = self.compositor.create_region(qh, ());
        if matches!(self.visual, PortalVisualState::IdleSensor) {
            region.add(0, 0, w, h);
        } else if matches!(self.visual, PortalVisualState::DragPortal { .. }) && self.drag_active {
            region.add(0, 0, w, h.min(220));
        } else if self.genie_card.is_none() && self.swallowing_capsule.is_none() {
            let box_w = 420.min(w);
            let box_x = (w - box_w) / 2;
            region.add(box_x, 0, box_w, h.min(164));
        }
        self.surface.set_input_region(Some(&region));
        region.destroy();
    }

    fn draw_and_commit(
        &mut self,
        qh: &QueueHandle<Self>,
        cached_card: Option<&cairo::ImageSurface>,
    ) {
        let w = self.current_w.max(1);
        let h = self.current_h.max(1);
        let anim = self.current_anim();
        let pixels = render_to_argb_buffer(
            w,
            h,
            &self.visual,
            &anim,
            self.genie_card.as_ref(),
            cached_card,
        );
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
        self.last_draw = Instant::now();
    }

    fn handle_snapshot(&mut self, snap: UiSnapshot) {
        if !self.seen_initial_snapshot {
            self.seen_initial_snapshot = true;
            self.last_history_id = snap.history.first().map(|f| f.id.clone());
            self.last_snap = Some(snap);
            return;
        }
        if let Some(first) = snap.history.first() {
            if self.last_history_id.as_deref() != Some(&first.id) {
                self.last_history_id = Some(first.id.clone());
                if first.direction == "in" && first.ok {
                    self.dome_exhaling_only = false;
                    self.incoming_toast = Some((
                        first.filename.clone(),
                        first.peer_name.clone(),
                        first.saved_path.clone(),
                        Instant::now(),
                    ));
                    self.incoming_phase_started = Some(Instant::now());
                    self.incoming_birth_pulsed = false;
                } else if first.direction == "out" && first.ok {
                    self.dome_exhaling_only = false;
                    self.outgoing_toast = Some((
                        first.filename.clone(),
                        first.peer_name.clone(),
                        None,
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
        anim_epoch: Instant::now(),
        last_tick: Instant::now(),
        last_draw: Instant::now(),
        anim_open: 0.0,
        anim_opening: true,
        anim_pull: 0.0,
        anim_ingest: 0.0,
        anim_genie_in: 0.0,
        anim_genie_out: 0.0,
        anim_pointer_x: 0.5,
        target_pointer_x: 0.5,
        target_pointer_y: 148.0,
        display_pct: 0.0,
        capsule_hidden: false,
        last_visible_visual: None,
        genie_card: None,
        genie_impact_fired: false,
        outgoing_toast: None,
        incoming_phase_started: None,
        incoming_birth_pulsed: false,
        swallowing_capsule: None,
        drop_grace_until: None,
        dome_exhaling_only: false,
        seen_initial_snapshot: false,
    };

    std::thread::Builder::new()
        .name("vela-wayland-portal".into())
        .spawn(move || {
            if let Err(e) = event_queue.roundtrip(&mut app) {
                eprintln!("[Vela] Wayland portal initial roundtrip error: {e}");
                return;
            }
            let wl_fd = conn.as_fd().as_raw_fd();
            let mut cached_card_surface: Option<cairo::ImageSurface> = None;

            loop {
                while let Ok(cmd) = cmd_rx.try_recv() {
                    match cmd {
                        PortalCommand::UpdateSnapshot(snap) => app.handle_snapshot(snap),
                        PortalCommand::ToggleManualPortal => {
                            app.dome_exhaling_only = false;
                            app.manual_open = !app.manual_open;
                            app.needs_redraw = true;
                        }
                        PortalCommand::StartGenieBeam {
                            label,
                            ext,
                            count,
                            path,
                            start_x,
                            start_y,
                        } => {
                            app.drop_grace_until = None;
                            app.dome_exhaling_only = false;
                            app.swallowing_capsule = None;
                            app.anim_genie_out = 0.0;
                            app.target_pointer_x = 0.5;
                            app.genie_impact_fired = false;
                            let spec = GenieCardSpec {
                                label,
                                ext,
                                count,
                                thumb_path: path,
                                start_x: start_x.clamp(0.20, 0.80),
                                start_y: start_y.clamp(115.0, 178.0),
                                progress: 0.0,
                                dark: app.dark_mode(),
                            };
                            cached_card_surface = Some(build_file_card_surface(&spec));
                            app.genie_card = Some(spec);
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

                let animating = app.tick_animations();
                if app.genie_card.is_none() && cached_card_surface.is_some() {
                    cached_card_surface = None;
                }
                if animating && app.last_draw.elapsed() >= Duration::from_millis(14) {
                    app.needs_redraw = true;
                }

                app.sync_state_and_draw(&qh, cached_card_surface.as_ref());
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
                    let poll_ms = if animating { 12 } else { 100 };
                    let ready = unsafe { libc::poll(&mut pfd, 1, poll_ms) };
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
                state.draw_and_commit(qh, None);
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
                if state.manual_open && state.current_w > 0 {
                    state.target_pointer_x =
                        (surface_x / state.current_w as f64).clamp(0.15, 0.85);
                }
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
                x,
                y,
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
                state.dome_exhaling_only = false;
                state.anim_genie_out = 0.0;
                state.target_pointer_x =
                    (x / state.current_w.max(1) as f64).clamp(0.15, 0.85);
                state.target_pointer_y = y.clamp(115.0, 178.0);
                state.drag_active = true;
                state.needs_redraw = true;
            }
            wl_data_device::Event::Motion { x, y, .. } => {
                state.leave_deadline = None;
                state.target_pointer_x =
                    (x / state.current_w.max(1) as f64).clamp(0.15, 0.85);
                state.target_pointer_y = y.clamp(115.0, 178.0);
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
                let drop_x = state.target_pointer_x;
                let drop_y = state.target_pointer_y;
                state.drop_grace_until = Some(Instant::now() + Duration::from_millis(150));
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
                                let _ = cmd_tx.send(PortalCommand::StartGenieBeam {
                                    label,
                                    ext: ext.chars().take(5).collect(),
                                    count: paths.len(),
                                    path: Some(first.clone()),
                                    start_x: drop_x,
                                    start_y: drop_y,
                                });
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
