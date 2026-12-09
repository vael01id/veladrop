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

use crate::portal_gl::{cairo_surface_to_rgba, GlFrameParams, PortalGlRenderer};
use crate::portal_render::{
    build_file_card_surface, perimeter_pill_width, render_capsule_surface, render_to_argb_buffer,
    GenieCardSpec, PortalAnim, PortalVisualState,
};
use crate::sender;
use crate::state::{ActiveTransferView, AppEngine, UiEvent, UiSnapshot};

const SENSOR_W: i32 = 1200;
const SENSOR_H: i32 = 8;
const PORTAL_H: i32 = 520;
const AUTO_MINIMIZE_DELAY: Duration = Duration::from_millis(3500);
const SMALL_OUTGOING_BYTES: u64 = 8 * 1024 * 1024;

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

#[derive(Clone, Copy, PartialEq)]
enum GlCardKind {
    DropFile,
    IslandOut,
    IslandIn,
}

struct GlCardAnim {
    kind: GlCardKind,
    p: f64,
    duration_s: f64,
    origin_x: f64,
    origin_y: f64,
    width_px: f64,
    height_px: f64,
    radius_px: f64,
    impact_fired: bool,
    impact_at_p: f64,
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

    use_gl: bool,
    configured: bool,
    pending_resize: bool,
    target_is_open: bool,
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

    // Exact Windows PortalShaderCanvas.tsx smoothed uniform state
    anim_epoch: Instant,
    last_tick: Instant,
    last_draw: Instant,
    cur_intensity: f64,
    cur_mode: f64,
    cur_pointer_x: f64,
    cur_pull: f64,
    cur_ingest: f64,
    target_pointer_x: f64,
    target_pointer_y: f64,
    display_pct: f64,

    // Active GPU card animation + pending texture upload
    gl_card: Option<GlCardAnim>,
    pending_card_rgba: Option<(i32, i32, Vec<u8>)>,
    last_overlay_key: String,
    overlay_rect_px: (f64, f64, f64, f64),
    overlay_alpha: f64,

    // Fallback Cairo-SHM state (used only if EGL/GLES3 is unavailable)
    genie_card: Option<GenieCardSpec>,
    capsule_hidden: bool,
    last_visible_visual: Option<PortalVisualState>,
    outgoing_toast: Option<(String, String, Option<Instant>)>,
    incoming_phase_started: Option<Instant>,
    incoming_birth_pulsed: bool,
    swallowing_capsule: Option<PortalVisualState>,
    drop_grace_until: Option<Instant>,
    dome_exhaling_only: bool,
    seen_initial_snapshot: bool,

    // v12 Celestial Perimeter Pill state
    active_transfer_key: Option<String>,
    transfer_minimized: bool,
    transfer_auto_min_deadline: Option<Instant>,
    pointer_over_card: bool,
    pointer_over_pill: bool,
    card_drag_start_y: Option<f64>,
}

fn should_suppress_small_outgoing(tr: &ActiveTransferView) -> bool {
    tr.direction == "Sending"
        && tr.total_bytes > 0
        && tr.total_bytes <= SMALL_OUTGOING_BYTES
        && tr.batch_total.unwrap_or(1) <= 1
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

    fn desired_state(&self) -> (PortalVisualState, bool, KeyboardInteractivity) {
        let dark = self.dark_mode();
        if self.drag_active || self.manual_open {
            return (
                PortalVisualState::DragPortal {
                    target_name: self.target_name(),
                    armed: self.drag_active,
                    dark,
                },
                true,
                if self.manual_open {
                    KeyboardInteractivity::OnDemand
                } else {
                    KeyboardInteractivity::None
                },
            );
        }

        if self.gl_card.is_some()
            || self.genie_card.is_some()
            || self
                .drop_grace_until
                .map(|d| Instant::now() < d)
                .unwrap_or(false)
        {
            let st = self.swallowing_capsule.clone().unwrap_or_else(|| {
                PortalVisualState::DragPortal {
                    target_name: self.target_name(),
                    armed: true,
                    dark,
                }
            });
            return (st, true, KeyboardInteractivity::None);
        }

        if let Some(ref sw) = self.swallowing_capsule {
            return (sw.clone(), true, KeyboardInteractivity::None);
        }

        if let Some((ref filename, ref peer_name, _)) = self.outgoing_toast {
            return (
                PortalVisualState::OutgoingComplete {
                    filename: filename.clone(),
                    peer_name: peer_name.clone(),
                    dark,
                },
                true,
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
                    true,
                    KeyboardInteractivity::None,
                );
            }
            if let Some(ref tr) = snap.active_transfer {
                if !should_suppress_small_outgoing(tr) {
                    let pct = self.display_pct.round().clamp(0.0, 100.0) as u8;
                    let is_outgoing = tr.direction == "Sending";
                    if self.transfer_minimized {
                        let label = match (tr.batch_index, tr.batch_total) {
                            (Some(idx), Some(tot)) if tot > 1 => format!("{idx}/{tot} · {pct}%"),
                            _ => format!("{pct}%"),
                        };
                        return (
                            PortalVisualState::PerimeterPill {
                                is_outgoing,
                                is_image: tr.is_image,
                                label,
                                pct,
                                hovered: self.pointer_over_pill,
                                dark,
                            },
                            true,
                            KeyboardInteractivity::None,
                        );
                    }
                    let batch_label = match (tr.batch_index, tr.batch_total) {
                        (Some(idx), Some(tot)) if tot > 1 => Some(format!("{idx}/{tot}")),
                        _ => None,
                    };
                    return (
                        PortalVisualState::TransferCapsule {
                            direction: tr.direction.to_string(),
                            filename: tr.filename.clone(),
                            peer_name: tr.peer_name.clone(),
                            batch_label,
                            pct,
                            can_cancel: is_outgoing,
                            hovered: self.pointer_over_card,
                            dark,
                        },
                        true,
                        KeyboardInteractivity::None,
                    );
                }
            }
        }

        if let Some((ref filename, ref peer_name, _, _)) = self.incoming_toast {
            return (
                PortalVisualState::IncomingComplete {
                    filename: filename.clone(),
                    peer_name: peer_name.clone(),
                    dark,
                },
                true,
                KeyboardInteractivity::None,
            );
        }

        if self.cur_intensity > 0.004 || self.cur_ingest > 0.004 {
            return (
                PortalVisualState::DragPortal {
                    target_name: String::new(),
                    armed: false,
                    dark,
                },
                true,
                KeyboardInteractivity::None,
            );
        }

        (
            PortalVisualState::IdleSensor,
            false,
            KeyboardInteractivity::None,
        )
    }

    fn start_island_card_anim(&mut self, state: &PortalVisualState, kind: GlCardKind) {
        let anim = PortalAnim::default();
        if let Some((mut surf, w, h, top_y, rad)) = render_capsule_surface(state, &anim) {
            let duration_s = match kind {
                GlCardKind::IslandIn => 0.48,
                GlCardKind::IslandOut => 0.56,
                GlCardKind::DropFile => 0.52,
            };
            let (sw, sh, rgba) = cairo_surface_to_rgba(&mut surf, false);
            self.pending_card_rgba = Some((sw, sh, rgba));
            self.gl_card = Some(GlCardAnim {
                kind,
                p: 0.0,
                duration_s,
                origin_x: 0.5,
                origin_y: (top_y + h * 0.5) / PORTAL_H as f64,
                width_px: w,
                height_px: h,
                radius_px: rad,
                impact_fired: false,
                impact_at_p: if kind == GlCardKind::IslandOut { 0.19 } else { 2.0 },
            });
        }
    }

    fn tick_animations(&mut self) -> bool {
        let dt = self.last_tick.elapsed().as_secs_f64().clamp(0.001, 0.05);
        self.last_tick = Instant::now();

        if let Some(d) = self.drop_grace_until {
            if Instant::now() >= d {
                self.drop_grace_until = None;
                if self.gl_card.is_none() && self.genie_card.is_none() {
                    self.dome_exhaling_only = true;
                }
            }
        }

        // Advance GPU card pass (File drop 520ms, Island Out 560ms, Island In 480ms)
        let mut finished_kind = None;
        if let Some(ref mut c) = self.gl_card {
            c.p += dt / c.duration_s;
            if c.p >= c.impact_at_p && !c.impact_fired {
                c.impact_fired = true;
                self.cur_ingest = 1.0;
            }
            if c.p >= 1.0 {
                finished_kind = Some(c.kind);
            }
        }
        if let Some(kind) = finished_kind {
            self.gl_card = None;
            if kind == GlCardKind::DropFile {
                self.genie_card = None;
                if self.outgoing_toast.is_none() {
                    self.dome_exhaling_only = true;
                }
            } else if kind == GlCardKind::IslandOut {
                self.swallowing_capsule = None;
                self.last_visible_visual = None;
                self.dome_exhaling_only = true;
            }
        }

        if let Some(ref mut card) = self.genie_card {
            card.progress += dt / 0.52;
            if card.progress >= 1.0 {
                self.genie_card = None;
            }
        }

        // Outgoing Sent Hold (1.1s) -> 560ms coupled IslandOut swallow
        if let Some((filename, peer_name, shown_at)) = self.outgoing_toast.clone() {
            if self.gl_card.is_none() {
                let start = shown_at.unwrap_or_else(|| {
                    let now = Instant::now();
                    self.outgoing_toast = Some((filename.clone(), peer_name.clone(), Some(now)));
                    let st = PortalVisualState::OutgoingComplete {
                        filename: filename.clone(),
                        peer_name: peer_name.clone(),
                        dark: self.dark_mode(),
                    };
                    self.start_island_card_anim(&st, GlCardKind::IslandIn);
                    now
                });
                if start.elapsed() >= Duration::from_millis(1420) {
                    self.outgoing_toast = None;
                    let st = PortalVisualState::OutgoingComplete {
                        filename,
                        peer_name,
                        dark: self.dark_mode(),
                    };
                    self.swallowing_capsule = Some(st.clone());
                    self.start_island_card_anim(&st, GlCardKind::IslandOut);
                }
            }
        }

        // Incoming 4-Beat emergence (0-260ms Beat1 portal-open -> 260-740ms Beat2 genie-in -> 4s hold -> 560ms Beat4 swallow)
        let mut incoming_beat1_hidden = false;
        let mut is_recv_mode = false;
        if let Some((filename, peer_name, _, _)) = self.incoming_toast.clone() {
            is_recv_mode = true;
            let started = *self.incoming_phase_started.get_or_insert_with(Instant::now);
            let el = started.elapsed().as_secs_f64();
            if el < 0.26 {
                incoming_beat1_hidden = true;
                if el >= 0.18 && !self.incoming_birth_pulsed {
                    self.incoming_birth_pulsed = true;
                    self.cur_ingest = 1.0;
                }
            } else if el < 0.74 {
                if !self.incoming_birth_pulsed {
                    self.incoming_birth_pulsed = true;
                }
                if self.gl_card.is_none() && el < 0.35 {
                    let st = PortalVisualState::IncomingComplete {
                        filename,
                        peer_name,
                        dark: self.dark_mode(),
                    };
                    self.start_island_card_anim(&st, GlCardKind::IslandIn);
                }
            } else if el >= 4.74 {
                self.incoming_toast = None;
                self.incoming_phase_started = None;
                self.incoming_birth_pulsed = false;
                let st = PortalVisualState::IncomingComplete {
                    filename,
                    peer_name,
                    dark: self.dark_mode(),
                };
                self.swallowing_capsule = Some(st.clone());
                self.start_island_card_anim(&st, GlCardKind::IslandOut);
            }
        }

        let has_pair = self
            .last_snap
            .as_ref()
            .and_then(|s| s.pending_pair.as_ref())
            .is_some();
        let active_transfer_ref = self
            .last_snap
            .as_ref()
            .and_then(|s| s.active_transfer.as_ref())
            .filter(|tr| !should_suppress_small_outgoing(tr));
        let transfer_pct = active_transfer_ref.map(|t| t.pct as f64);

        // 3.5s Auto-Minimize during active long transfer (pauses while hovering or dragging)
        if active_transfer_ref.is_some()
            && !self.transfer_minimized
            && self.gl_card.is_none()
            && self.outgoing_toast.is_none()
            && !has_pair
        {
            if self.pointer_over_card || self.card_drag_start_y.is_some() {
                self.transfer_auto_min_deadline = Some(Instant::now() + AUTO_MINIMIZE_DELAY);
            } else if let Some(deadline) = self.transfer_auto_min_deadline {
                if Instant::now() >= deadline {
                    self.transfer_minimized = true;
                    self.transfer_auto_min_deadline = None;
                    self.pointer_over_card = false;
                    self.needs_redraw = true;
                }
            } else {
                self.transfer_auto_min_deadline = Some(Instant::now() + AUTO_MINIMIZE_DELAY);
            }
        }

        let is_minimized_pill = active_transfer_ref.is_some()
            && self.transfer_minimized
            && !has_pair
            && self.outgoing_toast.is_none()
            && self.gl_card.is_none();

        let has_active_state = self.drag_active
            || self.manual_open
            || self.gl_card.is_some()
            || self.swallowing_capsule.is_some()
            || self.outgoing_toast.is_some()
            || self.incoming_toast.is_some()
            || has_pair
            || transfer_pct.is_some();
        if has_active_state || (self.cur_intensity <= 0.004 && self.cur_ingest <= 0.004) {
            if has_active_state {
                self.dome_exhaling_only = false;
            } else {
                self.dome_exhaling_only = false;
            }
        }

        self.capsule_hidden = self.gl_card.is_some()
            || self.drop_grace_until.is_some()
            || self.dome_exhaling_only
            || incoming_beat1_hidden;

        // Coupled dome collapse during IslandOut (collapse at 50% for outgoing, 45% for incoming)
        let swallow_collapsing = self
            .gl_card
            .as_ref()
            .map(|c| c.kind == GlCardKind::IslandOut && c.p >= 0.48)
            .unwrap_or(false);

        let target_intensity = if (has_active_state || self.drop_grace_until.is_some())
            && !self.dome_exhaling_only
            && !swallow_collapsing
            && !is_minimized_pill
        {
            1.0
        } else {
            0.0
        };
        let int_rate = if target_intensity > self.cur_intensity {
            10.5
        } else {
            5.2
        };
        self.cur_intensity += (target_intensity - self.cur_intensity) * (dt * int_rate).min(1.0);

        let target_mode = if is_recv_mode
            || matches!(
                self.swallowing_capsule,
                Some(PortalVisualState::IncomingComplete { .. })
            ) {
            2.0
        } else {
            1.0
        };
        self.cur_mode += (target_mode - self.cur_mode) * (dt * 8.5).min(1.0);
        self.cur_pointer_x += (self.target_pointer_x - self.cur_pointer_x) * (dt * 9.0).min(1.0);

        let target_pull = match self.gl_card.as_ref().map(|c| (c.kind, c.impact_fired)) {
            Some((GlCardKind::DropFile, true)) => 0.98,
            Some((GlCardKind::DropFile, false)) => 0.56,
            Some((GlCardKind::IslandIn, _)) => 0.88,
            Some((GlCardKind::IslandOut, _)) => 0.36,
            None if self.drag_active => 0.56,
            None if incoming_beat1_hidden => 0.34,
            None if self.cur_ingest > 0.1 => 0.24,
            None => 0.0,
        };
        self.cur_pull += (target_pull - self.cur_pull) * (dt * 7.5).min(1.0);

        if self.cur_ingest > 0.0 {
            self.cur_ingest = (self.cur_ingest - dt / 0.76).max(0.0);
        }

        if let Some(target_pct) = transfer_pct {
            self.display_pct += (target_pct - self.display_pct) * (dt * 14.0).min(1.0);
        } else {
            self.display_pct = 0.0;
        }

        let target_ov_alpha = if !self.capsule_hidden && has_active_state {
            1.0
        } else {
            0.0
        };
        self.overlay_alpha += (target_ov_alpha - self.overlay_alpha) * (dt * 18.0).min(1.0);

        has_active_state
            || self.drop_grace_until.is_some()
            || self.cur_intensity > 0.004
            || self.cur_ingest > 0.004
    }

    fn sync_state_and_draw(
        &mut self,
        qh: &QueueHandle<Self>,
        gl: Option<&mut PortalGlRenderer>,
    ) {
        let (next_visual, next_open, kb_mode) = self.desired_state();
        if !matches!(next_visual, PortalVisualState::IdleSensor)
            && self.swallowing_capsule.is_none()
            && !self.dome_exhaling_only
        {
            self.last_visible_visual = Some(next_visual.clone());
        } else if matches!(next_visual, PortalVisualState::IdleSensor) {
            self.last_visible_visual = None;
        }

        if next_open != self.target_is_open {
            self.target_is_open = next_open;
            self.visual = next_visual;
            self.pending_resize = true;
            self.needs_redraw = true;
            if next_open {
                self.layer_surface
                    .set_anchor(Anchor::Top | Anchor::Left | Anchor::Right);
                self.layer_surface.set_size(0, PORTAL_H as u32);
            } else {
                self.layer_surface.set_anchor(Anchor::Top);
                self.layer_surface
                    .set_size(SENSOR_W as u32, SENSOR_H as u32);
            }
            self.layer_surface.set_keyboard_interactivity(kb_mode);
            self.surface.commit();
            return;
        }

        if next_visual != self.visual {
            self.visual = next_visual;
            self.needs_redraw = true;
        }

        if self.configured && !self.pending_resize && self.needs_redraw {
            self.draw_and_commit(qh, gl);
            self.needs_redraw = false;
        }
    }

    fn update_input_region(&self, qh: &QueueHandle<Self>, w: i32, h: i32) {
        let region = self.compositor.create_region(qh, ());
        if matches!(self.visual, PortalVisualState::IdleSensor) {
            region.add(0, 0, w, h);
        } else if self.drag_active {
            let box_w = 1200.min(w);
            let box_x = (w - box_w) / 2;
            region.add(box_x, 0, box_w, 220.min(h));
        } else if let PortalVisualState::PerimeterPill { ref label, .. } = self.visual {
            let pill_w = (perimeter_pill_width(label).ceil() as i32 + 12).min(w);
            let pill_x = (w - pill_w) / 2;
            region.add(pill_x, 4, pill_w, 38.min(h));
        } else if !self.capsule_hidden
            && self.gl_card.is_none()
            && self.swallowing_capsule.is_none()
            && !self.dome_exhaling_only
        {
            let box_w = 376.min(w);
            let box_x = (w - box_w) / 2;
            region.add(box_x, 76, box_w, 94.min(h));
        }
        self.surface.set_input_region(Some(&region));
        region.destroy();
    }

    fn draw_and_commit(
        &mut self,
        qh: &QueueHandle<Self>,
        gl_opt: Option<&mut PortalGlRenderer>,
    ) {
        let w = self.current_w.max(1);
        let h = self.current_h.max(1);
        self.update_input_region(qh, w, h);

        if let Some(gl) = gl_opt {
            if matches!(self.visual, PortalVisualState::IdleSensor) {
                gl.render_idle_sensor(w, h);
                self.last_draw = Instant::now();
                return;
            }

            if let Some((cw, ch, rgba)) = self.pending_card_rgba.take() {
                gl.upload_genie_card_rgba(cw, ch, &rgba);
            }

            // Upload settled capsule texture only when state/pct changes
            if !self.capsule_hidden && !matches!(self.visual, PortalVisualState::IdleSensor) {
                let key = format!("{:?}", self.visual);
                let is_animated_cap = matches!(
                    self.visual,
                    PortalVisualState::TransferCapsule { .. }
                        | PortalVisualState::PerimeterPill { .. }
                        | PortalVisualState::OutgoingComplete { .. }
                        | PortalVisualState::IncomingComplete { .. }
                        | PortalVisualState::DragPortal { .. }
                );
                if key != self.last_overlay_key || is_animated_cap {
                    self.last_overlay_key = key;
                    let anim = PortalAnim {
                        time: self.anim_epoch.elapsed().as_secs_f64(),
                        ..PortalAnim::default()
                    };
                    if let Some((mut cap_surf, cw, ch, top_y, _)) =
                        render_capsule_surface(&self.visual, &anim)
                    {
                        gl.upload_overlay_capsule(&mut cap_surf);
                        let x0 = ((w as f64 - cw) * 0.5) / w as f64;
                        let y0 = top_y / h as f64;
                        let x1 = x0 + cw / w as f64;
                        let y1 = y0 + ch / h as f64;
                        self.overlay_rect_px = (x0, y0, x1, y1);
                    }
                }
            }

            let (card_active, card_p, card_origin, card_size, card_dir, card_aspect, card_radius) =
                if let Some(ref c) = self.gl_card {
                    let dir = match c.kind {
                        GlCardKind::DropFile => 0.0,
                        GlCardKind::IslandOut => 1.0,
                        GlCardKind::IslandIn => 2.0,
                    };
                    (
                        true,
                        c.p as f32,
                        (c.origin_x as f32, c.origin_y as f32),
                        ((c.width_px / w as f64) as f32, (c.height_px / h as f64) as f32),
                        dir,
                        (c.width_px / c.height_px.max(1.0)) as f32,
                        (c.radius_px / c.height_px.max(1.0)) as f32,
                    )
                } else {
                    (false, 0.0, (0.5, 0.5), (0.08, 0.24), 0.0, 1.0, 0.14)
                };

            let params = GlFrameParams {
                width: w,
                height: h,
                time: self.anim_epoch.elapsed().as_secs_f32(),
                intensity: self.cur_intensity as f32,
                ingest: self.cur_ingest as f32,
                mode: self.cur_mode as f32,
                pointer_x: self.cur_pointer_x as f32,
                pull: self.cur_pull as f32,
                card_active,
                card_p,
                card_origin,
                card_size,
                card_dir,
                card_aspect,
                card_radius,
                overlay_rect: (
                    self.overlay_rect_px.0 as f32,
                    self.overlay_rect_px.1 as f32,
                    self.overlay_rect_px.2 as f32,
                    self.overlay_rect_px.3 as f32,
                ),
                overlay_alpha: if card_active || self.capsule_hidden {
                    0.0
                } else {
                    self.overlay_alpha as f32
                },
            };
            gl.render_frame(&params);
            self.last_draw = Instant::now();
            return;
        }

        // Software Cairo SHM fallback (if EGL/GLES3 unavailable)
        let anim = PortalAnim {
            time: self.anim_epoch.elapsed().as_secs_f64(),
            open: self.cur_intensity,
            opening: self.cur_intensity > 0.5,
            pull: self.cur_pull,
            ingest: self.cur_ingest,
            pointer_x: self.cur_pointer_x,
            genie_in: 0.0,
            genie_out: 0.0,
            capsule_hidden: self.capsule_hidden,
        };
        let pixels = render_to_argb_buffer(
            w,
            h,
            &self.visual,
            &anim,
            self.genie_card.as_ref(),
            None,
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
                    self.outgoing_toast =
                        Some((first.filename.clone(), first.peer_name.clone(), None));
                }
            }
        }
        if let Some(ref tr) = snap.active_transfer {
            if self.active_transfer_key.as_deref() != Some(&tr.transfer_key) {
                self.active_transfer_key = Some(tr.transfer_key.clone());
                self.transfer_minimized = false;
                self.pointer_over_card = false;
                self.pointer_over_pill = false;
                self.card_drag_start_y = None;
                self.transfer_auto_min_deadline = if should_suppress_small_outgoing(tr) {
                    None
                } else {
                    Some(Instant::now() + AUTO_MINIMIZE_DELAY)
                };
            }
            self.needs_redraw = true;
        } else if self.active_transfer_key.is_some() {
            self.active_transfer_key = None;
            self.transfer_minimized = false;
            self.transfer_auto_min_deadline = None;
            self.pointer_over_card = false;
            self.pointer_over_pill = false;
            self.card_drag_start_y = None;
            self.needs_redraw = true;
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
        use_gl: true,
        configured: false,
        pending_resize: false,
        target_is_open: false,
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
        cur_intensity: 0.0,
        cur_mode: 1.0,
        cur_pointer_x: 0.5,
        cur_pull: 0.0,
        cur_ingest: 0.0,
        target_pointer_x: 0.5,
        target_pointer_y: 160.0,
        display_pct: 0.0,
        gl_card: None,
        pending_card_rgba: None,
        last_overlay_key: String::new(),
        overlay_rect_px: (0.4, 0.15, 0.6, 0.30),
        overlay_alpha: 0.0,
        genie_card: None,
        capsule_hidden: false,
        last_visible_visual: None,
        outgoing_toast: None,
        incoming_phase_started: None,
        incoming_birth_pulsed: false,
        swallowing_capsule: None,
        drop_grace_until: None,
        dome_exhaling_only: false,
        seen_initial_snapshot: false,
        active_transfer_key: None,
        transfer_minimized: false,
        transfer_auto_min_deadline: None,
        pointer_over_card: false,
        pointer_over_pill: false,
        card_drag_start_y: None,
    };

    std::thread::Builder::new()
        .name("vela-wayland-portal".into())
        .spawn(move || {
            if let Err(e) = event_queue.roundtrip(&mut app) {
                eprintln!("[Vela] Wayland portal initial roundtrip error: {e}");
                return;
            }

            let wl_display_ptr = conn.backend().display_ptr() as *mut std::ffi::c_void;
            let wl_surface_ptr = app.surface.id().as_ptr() as *mut std::ffi::c_void;
            let mut gl_renderer =
                PortalGlRenderer::new(wl_display_ptr, wl_surface_ptr, SENSOR_W, SENSOR_H);
            app.use_gl = gl_renderer.is_some();
            if !app.use_gl {
                eprintln!("[Vela] Wayland EGL/GLES3 unavailable; using Cairo SHM fallback");
            }

            let wl_fd = conn.as_fd().as_raw_fd();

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
                            app.target_pointer_x = 0.5;
                            let is_img = path
                                .as_ref()
                                .and_then(|p| p.extension())
                                .and_then(|e| e.to_str())
                                .map(|e| {
                                    matches!(
                                        e.to_ascii_lowercase().as_str(),
                                        "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp"
                                    )
                                })
                                .unwrap_or(false);
                            let spec = GenieCardSpec {
                                label,
                                ext,
                                count,
                                thumb_path: path,
                                start_x: start_x.clamp(0.15, 0.85),
                                start_y: start_y.clamp(115.0, 240.0),
                                progress: 0.0,
                                dark: app.dark_mode(),
                            };
                            let mut surf = build_file_card_surface(&spec);
                            let (cw, ch, rgba) = cairo_surface_to_rgba(&mut surf, false);
                            app.pending_card_rgba = Some((cw, ch, rgba));
                            let w_px = if is_img { 136.0 } else { 154.0 };
                            let h_px = if is_img { 136.0 } else { 132.0 };
                            app.gl_card = Some(GlCardAnim {
                                kind: GlCardKind::DropFile,
                                p: 0.0,
                                duration_s: 0.52,
                                origin_x: start_x.clamp(0.12, 0.88),
                                origin_y: (start_y / PORTAL_H as f64).clamp(0.24, 0.52),
                                width_px: w_px,
                                height_px: h_px,
                                radius_px: h_px * 0.14,
                                impact_fired: false,
                                impact_at_p: 280.0 / 520.0,
                            });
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
                if animating && app.last_draw.elapsed() >= Duration::from_millis(14) {
                    app.needs_redraw = true;
                }

                app.sync_state_and_draw(&qh, gl_renderer.as_mut());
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
        _qh: &QueueHandle<Self>,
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
                state.needs_redraw = true;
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
                match state.visual {
                    PortalVisualState::PerimeterPill { .. } => {
                        if !state.pointer_over_pill {
                            state.pointer_over_pill = true;
                            state.needs_redraw = true;
                        }
                    }
                    PortalVisualState::TransferCapsule { .. } => {
                        if !state.pointer_over_card {
                            state.pointer_over_card = true;
                            state.needs_redraw = true;
                        }
                        if let Some(y0) = state.card_drag_start_y {
                            if y0 - surface_y >= 24.0 {
                                state.transfer_minimized = true;
                                state.transfer_auto_min_deadline = None;
                                state.card_drag_start_y = None;
                                state.pointer_over_card = false;
                                state.needs_redraw = true;
                            }
                        }
                    }
                    _ => {}
                }
            }
            wl_pointer::Event::Leave { .. } => {
                if state.pointer_over_card || state.pointer_over_pill {
                    state.pointer_over_card = false;
                    state.pointer_over_pill = false;
                    state.needs_redraw = true;
                }
                state.card_drag_start_y = None;
            }
            wl_pointer::Event::Button {
                state: wayland_client::WEnum::Value(ButtonState::Released),
                button: 272,
                ..
            } => {
                state.card_drag_start_y = None;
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
                        PortalVisualState::PerimeterPill { .. } => {
                            state.transfer_minimized = false;
                            state.pointer_over_pill = false;
                            state.transfer_auto_min_deadline =
                                Some(Instant::now() + AUTO_MINIMIZE_DELAY);
                            state.needs_redraw = true;
                        }
                        PortalVisualState::TransferCapsule { can_cancel, .. } => {
                            let can_cancel = *can_cancel;
                            let cap_x = (state.current_w as f64 - 356.0) * 0.5;
                            let cap_y = 86.0;
                            let (px, py) = state.pointer_xy;
                            let cancel_cx = cap_x + 356.0 - 22.0;
                            let min_cx =
                                cap_x + 356.0 - if can_cancel { 48.0 } else { 22.0 };
                            let btn_cy = cap_y + 22.0;
                            let dist_cancel =
                                ((px - cancel_cx).powi(2) + (py - btn_cy).powi(2)).sqrt();
                            let dist_min = ((px - min_cx).powi(2) + (py - btn_cy).powi(2)).sqrt();

                            if can_cancel && dist_cancel <= 15.0 {
                                let eng = state.engine.clone();
                                state.rt.spawn(async move {
                                    eng.cancel_active_outgoing().await;
                                });
                            } else if dist_min <= 15.0 {
                                state.transfer_minimized = true;
                                state.transfer_auto_min_deadline = None;
                                state.pointer_over_card = false;
                                state.needs_redraw = true;
                            } else {
                                state.card_drag_start_y = Some(py);
                            }
                        }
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
                state.target_pointer_x =
                    (x / state.current_w.max(1) as f64).clamp(0.15, 0.85);
                state.target_pointer_y = y.clamp(125.0, 220.0);
                state.drag_active = true;
                state.needs_redraw = true;
            }
            wl_data_device::Event::Motion { x, y, .. } => {
                state.leave_deadline = None;
                state.target_pointer_x =
                    (x / state.current_w.max(1) as f64).clamp(0.15, 0.85);
                state.target_pointer_y = y.clamp(125.0, 220.0);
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
