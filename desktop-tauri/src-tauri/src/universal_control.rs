//! Milestone 10.6a: PC -> Phone Universal Control (Opt-In, Zero Idle Overhead).
//! Slide the PC cursor past the configured screen edge (Left or Right) to control
//! and type directly on a paired Android phone via Wireless ADB (VelaAdbAgent InputManager).
//! Default OFF: installs zero OS hooks and spawns zero threads until explicitly enabled.

use crate::phone_mirror::{build_android_meta_state, win_vk_to_android_keycode, AdbControlBridge};
use crate::win32_native::{
    self, ScreenBounds, UniversalControlHookHandle, UniversalControlNativeEvent,
};
use crate::wireless_adb::find_adb_binary;
use serde::{Deserialize, Serialize};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

pub const DEFAULT_UC_EDGE: &str = "right";
pub const DEFAULT_UC_SENSITIVITY: f32 = 1.0;
/// Android InputFlinger/CursorInputMapper multiplies raw UHID mouse counts by ~2.0-2.5x
/// on high-DPI phones; scaling UHID deltas by 0.45x makes 1.0x sensitivity ~1:1 with PC.
pub const UHID_OUTPUT_SCALE: f32 = 0.45;
pub const EDGE_DWELL_MS: u64 = 150;
pub const ENTER_GRACE_MS: u64 = 220;
pub const RETURN_COOLDOWN_MS: u64 = 550;
pub const RETURN_HYSTERESIS_PX: f32 = 32.0;
pub const VERTICAL_DEADZONE_RATIO: f32 = 0.08;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UniversalControlEdge {
    Left,
    Right,
}

impl UniversalControlEdge {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "left" => Self::Left,
            _ => Self::Right,
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Left => "left",
            Self::Right => "right",
        }
    }
}

pub fn clamp_uc_sensitivity(raw: f32) -> f32 {
    if !raw.is_finite() {
        return DEFAULT_UC_SENSITIVITY;
    }
    raw.clamp(0.3, 2.5)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UniversalControlSnapshot {
    pub enabled: bool,
    pub active: bool,
    /// "right" | "left"
    pub edge: String,
    pub sensitivity: f32,
    /// "disabled" | "waiting_adb" | "armed" | "active" | "error"
    pub status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status_detail: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target_serial: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target_name: Option<String>,
    pub phone_width: u32,
    pub phone_height: u32,
    pub cursor_x: i32,
    pub cursor_y: i32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_error: Option<String>,
}

impl UniversalControlSnapshot {
    pub fn disabled(edge: &str, sensitivity: f32) -> Self {
        Self {
            enabled: false,
            active: false,
            edge: UniversalControlEdge::parse(edge).as_str().to_string(),
            sensitivity: clamp_uc_sensitivity(sensitivity),
            status: "disabled".to_string(),
            status_detail: None,
            target_serial: None,
            target_name: None,
            phone_width: 1080,
            phone_height: 2400,
            cursor_x: 0,
            cursor_y: 0,
            last_error: None,
        }
    }
}

impl Default for UniversalControlSnapshot {
    fn default() -> Self {
        Self::disabled(DEFAULT_UC_EDGE, DEFAULT_UC_SENSITIVITY)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum EdgeTransition {
    None,
    EnterPhone {
        anchor_x: i32,
        anchor_y: i32,
        phone_x: f32,
        phone_y: f32,
    },
    ReturnToPc {
        pc_x: i32,
        pc_y: i32,
    },
}

/// Pure, deterministic state machine for Universal Control edge crossing & return hysteresis.
pub struct UniversalControlEngine {
    pub edge: UniversalControlEdge,
    pub sensitivity: f32,
    pub phone_w: f32,
    pub phone_h: f32,
    pub active: bool,
    pub phone_x: f32,
    pub phone_y: f32,
    pub buttons: u8,
    dwell_started: Option<Instant>,
    entered_at: Option<Instant>,
    cooldown_until: Option<Instant>,
    return_accum: f32,
    uhid_rem_x: f32,
    uhid_rem_y: f32,
}

impl UniversalControlEngine {
    pub fn new(edge: UniversalControlEdge, sensitivity: f32, phone_w: u32, phone_h: u32) -> Self {
        Self {
            edge,
            sensitivity: clamp_uc_sensitivity(sensitivity),
            phone_w: phone_w.max(120) as f32,
            phone_h: phone_h.max(120) as f32,
            active: false,
            phone_x: (phone_w.max(120) as f32) * 0.5,
            phone_y: (phone_h.max(120) as f32) * 0.5,
            buttons: 0,
            dwell_started: None,
            entered_at: None,
            cooldown_until: None,
            return_accum: 0.0,
            uhid_rem_x: 0.0,
            uhid_rem_y: 0.0,
        }
    }

    pub fn scale_uhid_delta(&mut self, dx: i32, dy: i32) -> (i32, i32) {
        let factor = self.sensitivity * UHID_OUTPUT_SCALE;
        self.uhid_rem_x += (dx as f32) * factor;
        self.uhid_rem_y += (dy as f32) * factor;
        let out_x = self.uhid_rem_x.trunc() as i32;
        let out_y = self.uhid_rem_y.trunc() as i32;
        self.uhid_rem_x -= out_x as f32;
        self.uhid_rem_y -= out_y as f32;
        (out_x, out_y)
    }

    pub fn is_at_trigger_edge(
        pt_x: i32,
        pt_y: i32,
        monitor: ScreenBounds,
        edge: UniversalControlEdge,
    ) -> bool {
        if monitor.width <= 10 || monitor.height <= 10 {
            return false;
        }
        let min_y = monitor.y + ((monitor.height as f32) * VERTICAL_DEADZONE_RATIO) as i32;
        let max_y = monitor.y + ((monitor.height as f32) * (1.0 - VERTICAL_DEADZONE_RATIO)) as i32;
        if pt_y < min_y || pt_y > max_y {
            return false;
        }
        match edge {
            UniversalControlEdge::Right => pt_x >= monitor.x + monitor.width - 4,
            UniversalControlEdge::Left => pt_x <= monitor.x + 3,
        }
    }

    pub fn on_cursor_sample(
        &mut self,
        pt_x: i32,
        pt_y: i32,
        lbutton_down: bool,
        monitor: ScreenBounds,
        now: Instant,
    ) -> EdgeTransition {
        if self.active || lbutton_down {
            self.dwell_started = None;
            return EdgeTransition::None;
        }
        if let Some(until) = self.cooldown_until {
            if now < until {
                self.dwell_started = None;
                return EdgeTransition::None;
            }
        }

        if Self::is_at_trigger_edge(pt_x, pt_y, monitor, self.edge) {
            let started = *self.dwell_started.get_or_insert(now);
            if now.duration_since(started) >= Duration::from_millis(EDGE_DWELL_MS) {
                self.dwell_started = None;
                self.active = true;
                self.entered_at = Some(now);
                self.return_accum = 0.0;
                self.uhid_rem_x = 0.0;
                self.uhid_rem_y = 0.0;
                self.buttons = 0;

                let y_ratio =
                    ((pt_y - monitor.y) as f32 / (monitor.height.max(1) as f32)).clamp(0.02, 0.98);
                self.phone_y = y_ratio * self.phone_h;
                let entry_inset = (self.phone_w * 0.14).clamp(80.0, 220.0);
                self.phone_x = match self.edge {
                    UniversalControlEdge::Right => entry_inset,
                    UniversalControlEdge::Left => (self.phone_w - entry_inset).max(0.0),
                };
                return EdgeTransition::EnterPhone {
                    // Anchor at monitor center so WH_MOUSE_LL dx/dy is never clamped by screen edges
                    anchor_x: monitor.x + monitor.width / 2,
                    anchor_y: monitor.y + monitor.height / 2,
                    phone_x: self.phone_x,
                    phone_y: self.phone_y,
                };
            }
        } else {
            self.dwell_started = None;
        }
        EdgeTransition::None
    }

    pub fn on_move_delta(
        &mut self,
        dx: i32,
        dy: i32,
        monitor: ScreenBounds,
        now: Instant,
    ) -> EdgeTransition {
        if !self.active {
            return EdgeTransition::None;
        }
        // Ignore synthetic SetCursorPos jump spikes during anchor re-centering
        if dx.abs() > 350 || dy.abs() > 350 {
            return EdgeTransition::None;
        }
        let sdx = (dx as f32) * self.sensitivity;
        let sdy = (dy as f32) * self.sensitivity;

        let next_x = self.phone_x + sdx;
        let next_y = (self.phone_y + sdy).clamp(0.0, (self.phone_h - 1.0).max(0.0));
        self.phone_y = next_y;

        let in_grace = self
            .entered_at
            .map(|t| now.duration_since(t) < Duration::from_millis(ENTER_GRACE_MS))
            .unwrap_or(false);

        match self.edge {
            UniversalControlEdge::Right => {
                if next_x <= 0.0 && self.buttons == 0 {
                    self.phone_x = 0.0;
                    if !in_grace && sdx < 0.0 {
                        self.return_accum += -next_x;
                        if self.return_accum >= RETURN_HYSTERESIS_PX {
                            return self.disengage(monitor, now);
                        }
                    }
                } else {
                    if next_x > 4.0 {
                        self.return_accum = 0.0;
                    }
                    self.phone_x = next_x.clamp(0.0, (self.phone_w - 1.0).max(0.0));
                }
            }
            UniversalControlEdge::Left => {
                let max_x = (self.phone_w - 1.0).max(0.0);
                if next_x >= max_x && self.buttons == 0 {
                    self.phone_x = max_x;
                    if !in_grace && sdx > 0.0 {
                        self.return_accum += next_x - max_x;
                        if self.return_accum >= RETURN_HYSTERESIS_PX {
                            return self.disengage(monitor, now);
                        }
                    }
                } else {
                    if next_x < max_x - 4.0 {
                        self.return_accum = 0.0;
                    }
                    self.phone_x = next_x.clamp(0.0, max_x);
                }
            }
        }
        EdgeTransition::None
    }

    pub fn disengage(&mut self, monitor: ScreenBounds, now: Instant) -> EdgeTransition {
        self.active = false;
        self.entered_at = None;
        self.buttons = 0;
        self.return_accum = 0.0;
        self.uhid_rem_x = 0.0;
        self.uhid_rem_y = 0.0;
        self.dwell_started = None;
        self.cooldown_until = Some(now + Duration::from_millis(RETURN_COOLDOWN_MS));

        let y_ratio = (self.phone_y / self.phone_h.max(1.0)).clamp(0.05, 0.95);
        let pc_y = monitor.y + (y_ratio * (monitor.height as f32)).round() as i32;
        let inset = 48.min((monitor.width / 4).max(18));
        let pc_x = match self.edge {
            UniversalControlEdge::Right => monitor.x + monitor.width - inset,
            UniversalControlEdge::Left => monitor.x + inset,
        };
        EdgeTransition::ReturnToPc { pc_x, pc_y }
    }
}

struct RuntimeSlot {
    hook: Option<UniversalControlHookHandle>,
    control: Option<Arc<AdbControlBridge>>,
    target_serial: Option<String>,
    target_name: Option<String>,
}

pub struct UniversalControlManager {
    snapshot: RwLock<UniversalControlSnapshot>,
    engine: Arc<Mutex<UniversalControlEngine>>,
    runtime: Mutex<RuntimeSlot>,
    sync_lock: tokio::sync::Mutex<()>,
    on_change: Arc<dyn Fn(UniversalControlSnapshot) + Send + Sync>,
}

impl UniversalControlManager {
    pub fn new<F>(enabled: bool, edge: String, sensitivity: f32, on_change: F) -> Arc<Self>
    where
        F: Fn(UniversalControlSnapshot) + Send + Sync + 'static,
    {
        let parsed_edge = UniversalControlEdge::parse(&edge);
        let sens = clamp_uc_sensitivity(sensitivity);
        let mut snap = UniversalControlSnapshot::disabled(parsed_edge.as_str(), sens);
        if enabled {
            snap.enabled = true;
            snap.status = "waiting_adb".to_string();
            snap.status_detail = Some("Connect Wireless ADB to arm edge control".to_string());
        }
        Arc::new(Self {
            snapshot: RwLock::new(snap),
            engine: Arc::new(Mutex::new(UniversalControlEngine::new(
                parsed_edge,
                sens,
                1080,
                2400,
            ))),
            runtime: Mutex::new(RuntimeSlot {
                hook: None,
                control: None,
                target_serial: None,
                target_name: None,
            }),
            sync_lock: tokio::sync::Mutex::new(()),
            on_change: Arc::new(on_change),
        })
    }

    pub fn snapshot(&self) -> UniversalControlSnapshot {
        self.snapshot.read().unwrap().clone()
    }

    fn publish(&self, snap: UniversalControlSnapshot) {
        *self.snapshot.write().unwrap() = snap.clone();
        (self.on_change)(snap);
    }

    pub fn set_edge(&self, edge_raw: &str) -> UniversalControlSnapshot {
        let edge = UniversalControlEdge::parse(edge_raw);
        self.engine.lock().unwrap().edge = edge;
        let mut snap = self.snapshot();
        snap.edge = edge.as_str().to_string();
        self.publish(snap.clone());
        snap
    }

    pub fn set_sensitivity(&self, raw: f32) -> UniversalControlSnapshot {
        let sens = clamp_uc_sensitivity(raw);
        self.engine.lock().unwrap().sensitivity = sens;
        let mut snap = self.snapshot();
        snap.sensitivity = sens;
        self.publish(snap.clone());
        snap
    }

    pub fn teardown_runtime(&self) {
        let mut rt = self.runtime.lock().unwrap();
        if let Some(h) = rt.hook.take() {
            h.stop();
        }
        if let Some(ctrl) = rt.control.take() {
            ctrl.shutdown();
        }
        rt.target_serial = None;
        rt.target_name = None;
        let mut eng = self.engine.lock().unwrap();
        eng.active = false;
        eng.buttons = 0;
    }

    pub fn release_control(&self) -> UniversalControlSnapshot {
        let monitor = win32_native::primary_monitor_bounds();
        let ret = {
            let mut eng = self.engine.lock().unwrap();
            if !eng.active {
                None
            } else {
                Some(eng.disengage(monitor, Instant::now()))
            }
        };
        if let Some(EdgeTransition::ReturnToPc { pc_x, pc_y }) = ret {
            let rt = self.runtime.lock().unwrap();
            if let Some(h) = rt.hook.as_ref() {
                h.set_capturing(false, pc_x, pc_y);
            }
            if let Some(ctrl) = rt.control.as_ref() {
                ctrl.uhid_close();
            }
            drop(rt);
            win32_native::set_cursor_pos(pc_x, pc_y);
        } else {
            // Ensure no orphaned UHID pointer or shield remains if release is called idempotently
            let rt = self.runtime.lock().unwrap();
            if let Some(h) = rt.hook.as_ref() {
                h.set_capturing(false, 0, 0);
            }
            if let Some(ctrl) = rt.control.as_ref() {
                ctrl.uhid_close();
            }
        }
        let mut snap = self.snapshot();
        snap.active = false;
        if snap.enabled {
            snap.status = if self.runtime.lock().unwrap().control.is_some() {
                "armed".to_string()
            } else {
                "waiting_adb".to_string()
            };
        }
        self.publish(snap.clone());
        snap
    }

    pub fn engage_manual(&self) -> Result<UniversalControlSnapshot, String> {
        let snap = self.snapshot();
        if !snap.enabled {
            return Err("Enable Universal Control in Settings first.".to_string());
        }
        let rt = self.runtime.lock().unwrap();
        let Some(hook) = rt.hook.as_ref() else {
            return Err("Connect Wireless ADB first to arm Universal Control.".to_string());
        };
        let Some(ctrl) = rt.control.as_ref() else {
            return Err("ADB control bridge is not ready.".to_string());
        };
        if !ctrl.is_alive() {
            return Err("ADB control bridge disconnected. Reconnect Wireless ADB.".to_string());
        }
        let mon = win32_native::primary_monitor_bounds();
        let anchor_x = mon.x + mon.width / 2;
        let anchor_y = mon.y + mon.height / 2;
        let (px, py) = {
            let mut eng = self.engine.lock().unwrap();
            eng.active = true;
            eng.entered_at = Some(Instant::now());
            eng.buttons = 0;
            eng.return_accum = 0.0;
            eng.uhid_rem_x = 0.0;
            eng.uhid_rem_y = 0.0;
            eng.phone_x = eng.phone_w * 0.5;
            eng.phone_y = eng.phone_h * 0.5;
            (eng.phone_x, eng.phone_y)
        };
        // Hook shows invisible cursor shield at anchor before parking cursor there (zero center flash)
        hook.set_capturing(true, anchor_x, anchor_y);
        #[cfg(not(windows))]
        win32_native::set_cursor_pos(anchor_x, anchor_y);
        ctrl.wake();
        if ctrl.uhid_available {
            ctrl.uhid_open();
            ctrl.uhid_move(0, 1, 0, 0);
        } else {
            ctrl.move_cursor(px, py, 0);
        }
        drop(rt);

        let mut next = self.snapshot();
        next.active = true;
        next.status = "active".to_string();
        next.status_detail = Some("Controlling phone (Ctrl+Esc or Win to return)".to_string());
        next.cursor_x = px.round() as i32;
        next.cursor_y = py.round() as i32;
        self.publish(next.clone());
        Ok(next)
    }

    pub async fn set_enabled(
        self: &Arc<Self>,
        enabled: bool,
        connected_serial: Option<String>,
        target_name: Option<String>,
    ) -> UniversalControlSnapshot {
        if !enabled {
            self.teardown_runtime();
            let prev = self.snapshot();
            let disabled = UniversalControlSnapshot::disabled(&prev.edge, prev.sensitivity);
            self.publish(disabled.clone());
            return disabled;
        }

        {
            let mut snap = self.snapshot();
            snap.enabled = true;
            snap.last_error = None;
            if connected_serial.is_none() {
                snap.status = "waiting_adb".to_string();
                snap.status_detail = Some("Connect Wireless ADB to arm edge control".to_string());
            }
            self.publish(snap);
        }
        self.sync_adb_target(connected_serial, target_name).await
    }

    pub async fn sync_adb_target(
        self: &Arc<Self>,
        connected_serial: Option<String>,
        target_name: Option<String>,
    ) -> UniversalControlSnapshot {
        let _sync_guard = self.sync_lock.lock().await;
        let cur = self.snapshot();
        if !cur.enabled {
            return cur;
        }

        let Some(serial) = connected_serial.filter(|s| !s.trim().is_empty()) else {
            self.teardown_runtime();
            let mut snap = self.snapshot();
            snap.active = false;
            snap.status = "waiting_adb".to_string();
            snap.status_detail = Some("Waiting for Wireless ADB connection".to_string());
            snap.target_serial = None;
            snap.target_name = None;
            self.publish(snap.clone());
            return snap;
        };

        // Already armed on this serial and agent bridge is still alive?
        {
            let rt = self.runtime.lock().unwrap();
            if rt.target_serial.as_deref() == Some(serial.as_str())
                && rt
                    .control
                    .as_ref()
                    .map(|c| c.is_alive() && c.has_agent())
                    .unwrap_or(false)
                && rt.hook.is_some()
            {
                return self.snapshot();
            }
        }

        self.teardown_runtime();

        let Some(adb_path) = find_adb_binary() else {
            let mut snap = self.snapshot();
            snap.status = "error".to_string();
            snap.last_error = Some("ADB binary not found".to_string());
            self.publish(snap.clone());
            return snap;
        };

        let ctrl = match AdbControlBridge::connect_agent_required(&adb_path, &serial).await {
            Ok(c) => c,
            Err(e) => {
                let mut snap = self.snapshot();
                snap.status = "error".to_string();
                snap.last_error = Some(e);
                self.publish(snap.clone());
                return snap;
            }
        };

        {
            let mut eng = self.engine.lock().unwrap();
            eng.phone_w = ctrl.width.max(120) as f32;
            eng.phone_h = ctrl.height.max(120) as f32;
        }

        let mgr = self.clone();
        let ctrl_cb = ctrl.clone();
        let hook = win32_native::start_universal_control_hook(move |ev| {
            mgr.handle_native_event(ev, &ctrl_cb);
        });

        {
            let mut rt = self.runtime.lock().unwrap();
            rt.hook = Some(hook);
            rt.control = Some(ctrl.clone());
            rt.target_serial = Some(serial.clone());
            rt.target_name = target_name.clone();
        }

        let mut snap = self.snapshot();
        snap.active = false;
        snap.status = "armed".to_string();
        snap.status_detail = Some(format!(
            "Slide cursor to {} edge to control phone",
            snap.edge
        ));
        snap.target_serial = Some(serial);
        snap.target_name = target_name;
        snap.phone_width = ctrl.width;
        snap.phone_height = ctrl.height;
        snap.last_error = None;
        self.publish(snap.clone());
        snap
    }

    fn handle_native_event(
        &self,
        ev: UniversalControlNativeEvent,
        ctrl: &Arc<AdbControlBridge>,
    ) {
        let monitor = win32_native::primary_monitor_bounds();
        let now = Instant::now();

        match ev {
            UniversalControlNativeEvent::CursorSample {
                x,
                y,
                lbutton_down,
            } => {
                if !ctrl.is_alive() {
                    return;
                }
                let transition = self
                    .engine
                    .lock()
                    .unwrap()
                    .on_cursor_sample(x, y, lbutton_down, monitor, now);
                if let EdgeTransition::EnterPhone {
                    anchor_x,
                    anchor_y,
                    phone_x,
                    phone_y,
                } = transition
                {
                    // Hook shows invisible cursor shield at anchor before parking cursor there (zero center flash)
                    if let Some(h) = self.runtime.lock().unwrap().hook.as_ref() {
                        h.set_capturing(true, anchor_x, anchor_y);
                    }
                    #[cfg(not(windows))]
                    win32_native::set_cursor_pos(anchor_x, anchor_y);
                    ctrl.wake();
                    if ctrl.uhid_available {
                        ctrl.uhid_open();
                        // Align native Android UHID pointer with engine (phone_x, phone_y)
                        let (edge, pw, ph) = {
                            let eng = self.engine.lock().unwrap();
                            (eng.edge, eng.phone_w, eng.phone_h)
                        };
                        let slam_x = match edge {
                            UniversalControlEdge::Right => -900,
                            UniversalControlEdge::Left => 900,
                        };
                        let inset_px = match edge {
                            UniversalControlEdge::Right => phone_x,
                            UniversalControlEdge::Left => (pw - phone_x).max(0.0),
                        };
                        let step_in = ((inset_px * UHID_OUTPUT_SCALE).round() as i32).clamp(16, 120);
                        let step_y = (((phone_y - ph * 0.5) * UHID_OUTPUT_SCALE).round() as i32)
                            .clamp(-127, 127);
                        ctrl.uhid_move(0, slam_x, 0, 0);
                        ctrl.uhid_move(
                            0,
                            if edge == UniversalControlEdge::Right {
                                step_in
                            } else {
                                -step_in
                            },
                            step_y,
                            0,
                        );
                    } else {
                        ctrl.move_cursor(phone_x, phone_y, 0);
                    }
                    let mut snap = self.snapshot();
                    snap.active = true;
                    snap.status = "active".to_string();
                    snap.status_detail =
                        Some("Controlling phone (move back or press Ctrl+Esc)".to_string());
                    snap.cursor_x = phone_x.round() as i32;
                    snap.cursor_y = phone_y.round() as i32;
                    self.publish(snap);
                }
            }
            UniversalControlNativeEvent::MoveDelta { dx, dy } => {
                if !ctrl.is_alive() {
                    let _ = self.release_control();
                    return;
                }
                let (transition, px, py, btns, uhid_dx, uhid_dy) = {
                    let mut eng = self.engine.lock().unwrap();
                    let t = eng.on_move_delta(dx, dy, monitor, now);
                    let (ux, uy) = if dx.abs() <= 350 && dy.abs() <= 350 && eng.active {
                        eng.scale_uhid_delta(dx, dy)
                    } else {
                        (0, 0)
                    };
                    (t, eng.phone_x, eng.phone_y, eng.buttons, ux, uy)
                };
                match transition {
                    EdgeTransition::ReturnToPc { pc_x, pc_y } => {
                        ctrl.uhid_close();
                        if let Some(h) = self.runtime.lock().unwrap().hook.as_ref() {
                            h.set_capturing(false, pc_x, pc_y);
                        }
                        #[cfg(not(windows))]
                        win32_native::set_cursor_pos(pc_x, pc_y);
                        let mut snap = self.snapshot();
                        snap.active = false;
                        snap.status = "armed".to_string();
                        snap.status_detail = Some(format!(
                            "Slide cursor to {} edge to control phone",
                            snap.edge
                        ));
                        self.publish(snap);
                    }
                    _ => {
                        if dx.abs() <= 350 && dy.abs() <= 350 {
                            if ctrl.uhid_available {
                                if uhid_dx != 0 || uhid_dy != 0 {
                                    ctrl.uhid_move(btns, uhid_dx, uhid_dy, 0);
                                }
                            } else {
                                ctrl.move_cursor(px, py, btns);
                            }
                        }
                    }
                }
            }
            UniversalControlNativeEvent::MouseButton { button, down } => {
                let (active, px, py, btns) = {
                    let mut eng = self.engine.lock().unwrap();
                    if !eng.active {
                        return;
                    }
                    if down {
                        eng.buttons |= button;
                    } else {
                        eng.buttons &= !button;
                    }
                    (eng.active, eng.phone_x, eng.phone_y, eng.buttons)
                };
                if active {
                    if ctrl.uhid_available {
                        ctrl.uhid_move(btns, 0, 0, 0);
                    } else if down {
                        ctrl.mouse_down(px, py, button);
                    } else {
                        ctrl.mouse_up(px, py, button);
                    }
                }
            }
            UniversalControlNativeEvent::MouseWheel { horizontal, delta } => {
                let (active, px, py, btns) = {
                    let eng = self.engine.lock().unwrap();
                    (eng.active, eng.phone_x, eng.phone_y, eng.buttons)
                };
                if active {
                    if ctrl.uhid_available && !horizontal {
                        let w = (delta / 120).clamp(-10, 10) as i32;
                        if w != 0 {
                            ctrl.uhid_move(btns, 0, 0, w);
                        }
                    } else {
                        let step = (delta as f32) / 120.0;
                        if horizontal {
                            ctrl.scroll(px, py, step, 0.0);
                        } else {
                            ctrl.scroll(px, py, 0.0, step);
                        }
                    }
                }
            }
            UniversalControlNativeEvent::Key {
                vk,
                down,
                ctrl: is_ctrl,
                alt,
                shift,
            } => {
                if let Some(android_kc) = win_vk_to_android_keycode(vk) {
                    let meta = build_android_meta_state(is_ctrl, alt, shift);
                    ctrl.key_event(android_kc, meta, if down { 0 } else { 1 });
                }
            }
            UniversalControlNativeEvent::EmergencyRelease => {
                let _ = self.release_control();
            }
        }
    }
}
