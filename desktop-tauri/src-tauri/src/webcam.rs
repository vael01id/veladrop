//! Vela Continuity Live Virtual Webcam (Phase 3A - 10.2b, 1080p60 Video-Only).
//! Zero idle overhead: allocates TLS stream listener, GPU H.264 decoder, and virtual camera
//! session strictly on demand and tears everything down cleanly on stop.

use crate::tls::safe_compare_str;
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::{mpsc, watch};
use tokio_rustls::TlsAcceptor;

pub const WEBCAM_WIRE_MAGIC: &[u8; 4] = b"VLC1";
pub const WEBCAM_REPLY_OK: &[u8; 4] = b"OK\0\0";
pub const WEBCAM_REPLY_NO: &[u8; 4] = b"NO\0\0";

pub const WEBCAM_PKT_H264: u8 = 1;
pub const WEBCAM_PKT_META: u8 = 2;
pub const WEBCAM_PKT_PING: u8 = 3;
pub const WEBCAM_PKT_EOS: u8 = 4;

pub const WEBCAM_FLAG_KEYFRAME: u8 = 0x01;
pub const WEBCAM_FLAG_CONFIG: u8 = 0x02;
pub const WEBCAM_FLAG_ROT_SHIFT: u8 = 2;
pub const WEBCAM_FLAG_ROT_MASK: u8 = 0x0C;
pub const WEBCAM_FLAG_FRONT: u8 = 0x10;
pub const WEBCAM_FLAG_MIRROR_H: u8 = 0x20;

pub const WEBCAM_CMD_STOP: [u8; 4] = *b"STOP";
pub const WEBCAM_CMD_SWITCH: [u8; 4] = *b"SWTC";
pub const WEBCAM_CMD_ROTATE: [u8; 4] = *b"ROTA";
pub const WEBCAM_CMD_MIRROR: [u8; 4] = *b"MIRR";
pub const WEBCAM_CMD_KEYFRAME: [u8; 4] = *b"KFRM";

pub const MAX_WEBCAM_PACKET_BYTES: usize = 4 * 1024 * 1024;
pub const DEFAULT_WEBCAM_WIDTH: u16 = 1280;
pub const DEFAULT_WEBCAM_HEIGHT: u16 = 720;
pub const DEFAULT_WEBCAM_FPS: u16 = 30;
pub const DEFAULT_WEBCAM_BITRATE_KBPS: u32 = 4000;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebcamSnapshot {
    pub active: bool,
    /// "idle" | "starting" | "streaming" | "stopping" | "error"
    pub status: String,
    /// "mf_virtual_camera" | "directshow" | "v4l2loopback" | "unsupported"
    pub backend: String,
    pub driver_registered: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub driver_hint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    pub facing: String,
    pub rotation: u16,
    #[serde(default)]
    pub mirror_h: bool,
    pub width: u16,
    pub height: u16,
    pub fps: u16,
    pub decoded_fps: u16,
    pub hw_decode: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl Default for WebcamSnapshot {
    fn default() -> Self {
        let (backend, registered, hint) = platform_driver_status();
        Self {
            active: false,
            status: "idle".to_string(),
            backend,
            driver_registered: registered,
            driver_hint: hint,
            peer_id: None,
            peer_name: None,
            session_id: None,
            facing: "back".to_string(),
            rotation: 0,
            mirror_h: true,
            width: DEFAULT_WEBCAM_WIDTH,
            height: DEFAULT_WEBCAM_HEIGHT,
            fps: DEFAULT_WEBCAM_FPS,
            decoded_fps: 0,
            hw_decode: false,
            error: None,
        }
    }
}

/// Sent from PC -> Android over `POST /continuity/webcam/request`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebcamRequestPayload {
    pub session_id: String,
    /// "start" | "stop" | "switch" | "rotate"
    pub action: String,
    pub from_id: String,
    pub from_name: String,
    #[serde(default)]
    pub stream_port: u16,
    #[serde(default)]
    pub session_token: String,
    #[serde(default)]
    pub width: u16,
    #[serde(default)]
    pub height: u16,
    #[serde(default)]
    pub fps: u16,
    #[serde(default)]
    pub bitrate_kbps: u32,
    #[serde(default)]
    pub facing: String,
    #[serde(default)]
    pub rotation: u16,
}

/// Sent from Android -> PC over `POST /continuity/webcam/control`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebcamControlPayload {
    /// "start" | "stop" | "status"
    pub action: String,
    #[serde(default)]
    pub session_id: Option<String>,
    #[serde(default)]
    pub facing: Option<String>,
    #[serde(default)]
    pub width: Option<u16>,
    #[serde(default)]
    pub height: Option<u16>,
    #[serde(default)]
    pub fps: Option<u16>,
    #[serde(default)]
    pub rotation: Option<u16>,
    #[serde(default)]
    pub error: Option<String>,
}

#[derive(Debug, Clone)]
pub struct WebcamStartInfo {
    pub session_id: String,
    pub session_token: String,
    pub stream_port: u16,
    pub width: u16,
    pub height: u16,
    pub fps: u16,
    pub bitrate_kbps: u32,
    pub facing: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WebcamPacketHeader {
    pub packet_type: u8,
    pub flags: u8,
    pub pts_us: u64,
    pub payload_len: u32,
}

impl WebcamPacketHeader {
    pub const WIRE_SIZE: usize = 16;

    pub fn encode(&self) -> [u8; Self::WIRE_SIZE] {
        let mut buf = [0u8; Self::WIRE_SIZE];
        buf[0] = self.packet_type;
        buf[1] = self.flags;
        buf[2] = 0;
        buf[3] = 0;
        buf[4..12].copy_from_slice(&self.pts_us.to_be_bytes());
        buf[12..16].copy_from_slice(&self.payload_len.to_be_bytes());
        buf
    }

    pub fn decode(raw: &[u8; Self::WIRE_SIZE]) -> Result<Self, String> {
        let payload_len = u32::from_be_bytes([raw[12], raw[13], raw[14], raw[15]]);
        if (payload_len as usize) > MAX_WEBCAM_PACKET_BYTES {
            return Err(format!("Webcam packet too large: {payload_len} bytes"));
        }
        Ok(Self {
            packet_type: raw[0],
            flags: raw[1],
            pts_us: u64::from_be_bytes([
                raw[4], raw[5], raw[6], raw[7], raw[8], raw[9], raw[10], raw[11],
            ]),
            payload_len,
        })
    }

    pub fn rotation_degrees(&self) -> u16 {
        (((self.flags & WEBCAM_FLAG_ROT_MASK) >> WEBCAM_FLAG_ROT_SHIFT) as u16) * 90
    }

    pub fn is_front(&self) -> bool {
        (self.flags & WEBCAM_FLAG_FRONT) != 0
    }

    pub fn is_mirrored_h(&self) -> bool {
        (self.flags & WEBCAM_FLAG_MIRROR_H) != 0
    }
}

pub fn normalize_facing(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "front" | "selfie" => "front".to_string(),
        _ => "back".to_string(),
    }
}

pub fn normalize_rotation(deg: u16) -> u16 {
    match (deg % 360) / 90 {
        1 => 90,
        2 => 180,
        3 => 270,
        _ => 0,
    }
}

pub fn clamp_video_profile(width: u16, height: u16, fps: u16) -> (u16, u16, u16, u32) {
    let w = if width == 0 {
        DEFAULT_WEBCAM_WIDTH
    } else {
        (width.clamp(320, 1920)) & !1
    };
    let h = if height == 0 {
        DEFAULT_WEBCAM_HEIGHT
    } else {
        (height.clamp(240, 1080)) & !1
    };
    let f = if fps == 0 {
        DEFAULT_WEBCAM_FPS
    } else {
        fps.clamp(15, 60)
    };
    let bitrate_kbps = if w >= 1920 && f >= 50 {
        8000
    } else if w >= 1920 {
        5500
    } else if f >= 50 {
        5000
    } else {
        3500
    };
    (w, h, f, bitrate_kbps)
}

/// Rotate tightly packed NV12 (`w * h * 3 / 2` bytes) clockwise by 0, 90, 180, or 270 degrees.
/// Returns `(out_width, out_height)`.
pub fn rotate_nv12(
    src: &[u8],
    w: usize,
    h: usize,
    rotation_deg: u16,
    dst: &mut Vec<u8>,
) -> (usize, usize) {
    let needed = w * h * 3 / 2;
    if src.len() < needed || w < 2 || h < 2 || (w & 1) != 0 || (h & 1) != 0 {
        dst.clear();
        return (0, 0);
    }
    let rot = normalize_rotation(rotation_deg);
    if rot == 0 {
        dst.clear();
        dst.extend_from_slice(&src[..needed]);
        return (w, h);
    }

    let (out_w, out_h) = match rot {
        90 | 270 => (h, w),
        _ => (w, h),
    };
    dst.resize(out_w * out_h * 3 / 2, 0);
    let src_y = &src[..w * h];
    let src_uv = &src[w * h..needed];
    let (dst_y, dst_uv) = dst.split_at_mut(out_w * out_h);

    match rot {
        90 => {
            for y in 0..h {
                let dx = h - 1 - y;
                let srow = &src_y[y * w..(y + 1) * w];
                for x in 0..w {
                    dst_y[x * out_w + dx] = srow[x];
                }
            }
            let hw = w / 2;
            let hh = h / 2;
            let out_hw = out_w / 2;
            for y in 0..hh {
                let dx = hh - 1 - y;
                let srow = &src_uv[y * w..(y + 1) * w];
                for x in 0..hw {
                    let di = (x * out_hw + dx) * 2;
                    dst_uv[di] = srow[x * 2];
                    dst_uv[di + 1] = srow[x * 2 + 1];
                }
            }
        }
        180 => {
            for y in 0..h {
                let dy = h - 1 - y;
                let srow = &src_y[y * w..(y + 1) * w];
                let drow = &mut dst_y[dy * out_w..(dy + 1) * out_w];
                for x in 0..w {
                    drow[w - 1 - x] = srow[x];
                }
            }
            let hw = w / 2;
            let hh = h / 2;
            for y in 0..hh {
                let dy = hh - 1 - y;
                let srow = &src_uv[y * w..(y + 1) * w];
                let drow = &mut dst_uv[dy * out_w..(dy + 1) * out_w];
                for x in 0..hw {
                    let dx = (hw - 1 - x) * 2;
                    drow[dx] = srow[x * 2];
                    drow[dx + 1] = srow[x * 2 + 1];
                }
            }
        }
        270 => {
            for y in 0..h {
                let srow = &src_y[y * w..(y + 1) * w];
                for x in 0..w {
                    let dy = w - 1 - x;
                    dst_y[dy * out_w + y] = srow[x];
                }
            }
            let hw = w / 2;
            let hh = h / 2;
            let out_hw = out_w / 2;
            for y in 0..hh {
                let srow = &src_uv[y * w..(y + 1) * w];
                for x in 0..hw {
                    let dy = hw - 1 - x;
                    let di = (dy * out_hw + y) * 2;
                    dst_uv[di] = srow[x * 2];
                    dst_uv[di + 1] = srow[x * 2 + 1];
                }
            }
        }
        _ => {}
    }

    (out_w, out_h)
}

/// Mirror tightly packed NV12 (`w * h * 3 / 2` bytes) horizontally while preserving UV pair order.
pub fn mirror_nv12_horizontal(src: &[u8], w: usize, h: usize, dst: &mut Vec<u8>) -> bool {
    let needed = w * h * 3 / 2;
    if src.len() < needed || w < 2 || h < 2 || (w & 1) != 0 || (h & 1) != 0 {
        dst.clear();
        return false;
    }
    dst.resize(needed, 0);
    let src_y = &src[..w * h];
    let src_uv = &src[w * h..needed];
    let (dst_y, dst_uv) = dst.split_at_mut(w * h);

    for y in 0..h {
        let srow = &src_y[y * w..(y + 1) * w];
        let drow = &mut dst_y[y * w..(y + 1) * w];
        for x in 0..w {
            drow[w - 1 - x] = srow[x];
        }
    }

    let hw = w / 2;
    let hh = h / 2;
    for y in 0..hh {
        let srow = &src_uv[y * w..(y + 1) * w];
        let drow = &mut dst_uv[y * w..(y + 1) * w];
        for x in 0..hw {
            let di = (hw - 1 - x) * 2;
            drow[di] = srow[x * 2];
            drow[di + 1] = srow[x * 2 + 1];
        }
    }
    true
}

/// Aspect-ratio preserving NV12 letterbox/pillarbox fit into `dst_w x dst_h`
/// on standard video black background (Y=16, UV=128) with even-aligned offsets.
pub fn letterbox_nv12(
    src: &[u8],
    src_w: usize,
    src_h: usize,
    dst_w: usize,
    dst_h: usize,
    dst: &mut Vec<u8>,
) -> bool {
    if src_w < 2
        || src_h < 2
        || dst_w < 2
        || dst_h < 2
        || (src_w & 1) != 0
        || (src_h & 1) != 0
        || (dst_w & 1) != 0
        || (dst_h & 1) != 0
    {
        dst.clear();
        return false;
    }
    let src_need = src_w * src_h * 3 / 2;
    if src.len() < src_need {
        dst.clear();
        return false;
    }
    let dst_need = dst_w * dst_h * 3 / 2;
    dst.resize(dst_need, 0);

    if src_w == dst_w && src_h == dst_h {
        dst.copy_from_slice(&src[..src_need]);
        return true;
    }

    let dst_y_len = dst_w * dst_h;
    dst[..dst_y_len].fill(16);
    dst[dst_y_len..].fill(128);

    let (mut fit_w, mut fit_h) = if (src_w as u64) * (dst_h as u64) > (dst_w as u64) * (src_h as u64) {
        (dst_w, ((dst_w as u64 * src_h as u64) / src_w as u64) as usize)
    } else {
        (((dst_h as u64 * src_w as u64) / src_h as u64) as usize, dst_h)
    };
    fit_w = (fit_w & !1).clamp(2, dst_w);
    fit_h = (fit_h & !1).clamp(2, dst_h);
    let off_x = ((dst_w - fit_w) / 2) & !1;
    let off_y = ((dst_h - fit_h) / 2) & !1;

    let src_y = &src[..src_w * src_h];
    let src_uv = &src[src_w * src_h..src_need];
    let (dst_y, dst_uv) = dst.split_at_mut(dst_y_len);

    for y in 0..fit_h {
        let sy = ((y as u64 * src_h as u64) / fit_h as u64).min((src_h - 1) as u64) as usize;
        let srow = &src_y[sy * src_w..(sy + 1) * src_w];
        let drow = &mut dst_y[(off_y + y) * dst_w + off_x..(off_y + y) * dst_w + off_x + fit_w];
        for x in 0..fit_w {
            let sx = ((x as u64 * src_w as u64) / fit_w as u64).min((src_w - 1) as u64) as usize;
            drow[x] = srow[sx];
        }
    }

    let fit_hw = fit_w / 2;
    let fit_hh = fit_h / 2;
    let src_hw = src_w / 2;
    let src_hh = src_h / 2;
    for y in 0..fit_hh {
        let sy = ((y as u64 * src_hh as u64) / fit_hh as u64).min((src_hh - 1) as u64) as usize;
        let srow = &src_uv[sy * src_w..(sy + 1) * src_w];
        let drow_off = (off_y / 2 + y) * dst_w + off_x;
        for x in 0..fit_hw {
            let sx = (((x as u64 * src_hw as u64) / fit_hw as u64).min((src_hw - 1) as u64) as usize) * 2;
            dst_uv[drow_off + x * 2] = srow[sx];
            dst_uv[drow_off + x * 2 + 1] = srow[sx + 1];
        }
    }
    true
}

/// Tracks GPU/DXVA2 decoder health and decides when to auto-fallback to software MFT decode.
#[derive(Debug, Clone)]
pub struct DecoderFallbackTracker {
    hw_decode: bool,
    packets_since_output: u32,
    consecutive_extract_failures: u32,
}

impl DecoderFallbackTracker {
    pub const PACKETS_WITHOUT_OUTPUT_LIMIT: u32 = 15;
    pub const CONSECUTIVE_EXTRACT_FAIL_LIMIT: u32 = 3;

    pub fn new(hw_decode: bool) -> Self {
        Self {
            hw_decode,
            packets_since_output: 0,
            consecutive_extract_failures: 0,
        }
    }

    pub fn is_hw_decode(&self) -> bool {
        self.hw_decode
    }

    pub fn record_input(&mut self) {
        self.packets_since_output = self.packets_since_output.saturating_add(1);
    }

    pub fn record_output_success(&mut self) {
        self.packets_since_output = 0;
        self.consecutive_extract_failures = 0;
    }

    pub fn record_extract_failure(&mut self) {
        self.consecutive_extract_failures = self.consecutive_extract_failures.saturating_add(1);
    }

    pub fn reset_counters(&mut self) {
        self.packets_since_output = 0;
        self.consecutive_extract_failures = 0;
    }

    pub fn should_fallback_to_software(&self) -> bool {
        self.hw_decode
            && (self.packets_since_output > Self::PACKETS_WITHOUT_OUTPUT_LIMIT
                || self.consecutive_extract_failures >= Self::CONSECUTIVE_EXTRACT_FAIL_LIMIT)
    }

    pub fn mark_software_fallback(&mut self) {
        self.hw_decode = false;
        self.reset_counters();
    }
}

pub fn platform_driver_status() -> (String, bool, Option<String>) {
    #[cfg(target_os = "windows")]
    {
        crate::webcam_win::driver_status()
    }
    #[cfg(target_os = "linux")]
    {
        crate::webcam_linux::driver_status()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        (
            "unsupported".to_string(),
            false,
            Some("Virtual webcam is not supported on this platform".to_string()),
        )
    }
}

pub fn register_platform_virtual_camera() -> Result<String, String> {
    #[cfg(target_os = "windows")]
    {
        crate::webcam_win::register_virtual_camera()
    }
    #[cfg(target_os = "linux")]
    {
        crate::webcam_linux::register_virtual_camera()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        Err("Virtual webcam registration is not supported on this platform".to_string())
    }
}

pub fn unregister_platform_virtual_camera() -> Result<String, String> {
    #[cfg(target_os = "windows")]
    {
        crate::webcam_win::unregister_virtual_camera()
    }
    #[cfg(target_os = "linux")]
    {
        crate::webcam_linux::unregister_virtual_camera()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        Err("Virtual webcam unregistration is not supported on this platform".to_string())
    }
}

pub struct EncodedVideoPacket {
    pub data: Vec<u8>,
    pub pts_us: u64,
    pub flags: u8,
    pub rotation: u16,
    pub is_front: bool,
    pub mirror_h: bool,
    pub is_config: bool,
}

pub enum DecoderCommand {
    Packet(EncodedVideoPacket),
    Reconfigure { width: u16, height: u16, fps: u16 },
}

#[cfg(target_os = "windows")]
type PlatformSink = crate::webcam_win::WinWebcamSink;
#[cfg(target_os = "linux")]
type PlatformSink = crate::webcam_linux::LinuxWebcamSink;

struct ActiveSessionHandle {
    session_id: String,
    peer_id: String,
    cmd_tx: mpsc::UnboundedSender<[u8; 4]>,
    cancel_tx: watch::Sender<bool>,
    task: tokio::task::JoinHandle<()>,
}

struct WebcamInner {
    snapshot: WebcamSnapshot,
    active: Option<ActiveSessionHandle>,
}

pub struct WebcamManager {
    inner: Mutex<WebcamInner>,
}

impl Default for WebcamManager {
    fn default() -> Self {
        Self::new()
    }
}

impl WebcamManager {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(WebcamInner {
                snapshot: WebcamSnapshot::default(),
                active: None,
            }),
        }
    }

    pub fn snapshot(&self) -> WebcamSnapshot {
        let mut guard = self.inner.lock().unwrap();
        let (backend, registered, hint) = platform_driver_status();
        guard.snapshot.backend = backend;
        guard.snapshot.driver_registered = registered;
        guard.snapshot.driver_hint = hint;
        guard.snapshot.clone()
    }

    pub fn refresh_driver_status(&self) -> WebcamSnapshot {
        self.snapshot()
    }

    pub fn active_peer_and_session(&self) -> Option<(String, String)> {
        let guard = self.inner.lock().unwrap();
        guard
            .active
            .as_ref()
            .map(|s| (s.peer_id.clone(), s.session_id.clone()))
    }

    pub fn send_command(&self, cmd: [u8; 4]) -> bool {
        let guard = self.inner.lock().unwrap();
        if let Some(active) = guard.active.as_ref() {
            return active.cmd_tx.send(cmd).is_ok();
        }
        false
    }

    pub fn toggle_facing_local(&self) -> Option<String> {
        let mut guard = self.inner.lock().unwrap();
        let active = guard.active.as_ref()?;
        let _ = active.cmd_tx.send(WEBCAM_CMD_SWITCH);
        let next = if guard.snapshot.facing == "front" {
            "back"
        } else {
            "front"
        };
        guard.snapshot.facing = next.to_string();
        Some(next.to_string())
    }

    pub fn rotate_local(&self) -> Option<u16> {
        let mut guard = self.inner.lock().unwrap();
        let active = guard.active.as_ref()?;
        let next = (guard.snapshot.rotation + 90) % 360;
        // Android owns the effective rotation (sensor + display + manual) and stamps it per packet.
        let _ = active.cmd_tx.send(WEBCAM_CMD_ROTATE);
        guard.snapshot.rotation = next;
        Some(next)
    }

    pub fn toggle_mirror_local(&self) -> Option<bool> {
        let mut guard = self.inner.lock().unwrap();
        let active = guard.active.as_ref()?;
        let next = !guard.snapshot.mirror_h;
        let _ = active.cmd_tx.send(WEBCAM_CMD_MIRROR);
        guard.snapshot.mirror_h = next;
        Some(next)
    }

    pub fn stop_session(&self, on_change: Option<&dyn Fn(WebcamSnapshot)>) -> WebcamSnapshot {
        let prev = {
            let mut guard = self.inner.lock().unwrap();
            let handle = guard.active.take();
            let (backend, registered, hint) = platform_driver_status();
            guard.snapshot = WebcamSnapshot {
                active: false,
                status: "idle".to_string(),
                backend,
                driver_registered: registered,
                driver_hint: hint,
                ..WebcamSnapshot::default()
            };
            (handle, guard.snapshot.clone())
        };
        if let Some(handle) = prev.0 {
            let _ = handle.cmd_tx.send(WEBCAM_CMD_STOP);
            let _ = handle.cancel_tx.send(true);
            handle.task.abort();
        }
        if let Some(cb) = on_change {
            cb(prev.1.clone());
        }
        prev.1
    }

    pub fn update_status_from_peer(&self, payload: &WebcamControlPayload) -> WebcamSnapshot {
        let mut guard = self.inner.lock().unwrap();
        if let Some(ref f) = payload.facing {
            guard.snapshot.facing = normalize_facing(f);
        }
        if let Some(w) = payload.width.filter(|&v| v >= 320 && v <= 1920) {
            guard.snapshot.width = w;
        }
        if let Some(h) = payload.height.filter(|&v| v >= 240 && v <= 1080) {
            guard.snapshot.height = h;
        }
        if let Some(f) = payload.fps.filter(|&v| v >= 15 && v <= 60) {
            guard.snapshot.fps = f;
        }
        if let Some(r) = payload.rotation {
            guard.snapshot.rotation = normalize_rotation(r);
        }
        if let Some(ref e) = payload.error {
            if !e.trim().is_empty() {
                guard.snapshot.error = Some(e.trim().to_string());
                guard.snapshot.status = "error".to_string();
            }
        }
        guard.snapshot.clone()
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn start_session(
        self: &Arc<Self>,
        tls_config: Arc<rustls::ServerConfig>,
        peer_id: String,
        peer_name: String,
        req_width: u16,
        req_height: u16,
        req_fps: u16,
        req_facing: String,
        on_update: Arc<dyn Fn(WebcamSnapshot) + Send + Sync>,
    ) -> Result<WebcamStartInfo, String> {
        let (backend, registered, hint) = platform_driver_status();
        if !registered {
            return Err(hint.unwrap_or_else(|| {
                "Virtual webcam driver is not registered yet".to_string()
            }));
        }

        // Stop any existing session first so 0 stale handles remain.
        self.stop_session(None);

        let (width, height, fps, bitrate_kbps) = clamp_video_profile(req_width, req_height, req_fps);
        let facing = normalize_facing(&req_facing);

        let listener = TcpListener::bind("0.0.0.0:0")
            .await
            .map_err(|e| format!("Failed to bind webcam TLS stream listener: {e}"))?;
        let stream_port = listener
            .local_addr()
            .map_err(|e| format!("Failed to read webcam listener port: {e}"))?
            .port();

        let session_id = uuid::Uuid::new_v4().to_string();
        let mut token_bytes = [0u8; 16];
        rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut token_bytes);
        let session_token = hex::encode(token_bytes);

        let (cmd_tx, cmd_rx) = mpsc::unbounded_channel::<[u8; 4]>();
        let (cancel_tx, cancel_rx) = watch::channel(false);

        let mgr = Arc::clone(self);
        let task_session_id = session_id.clone();
        let task_token = session_token.clone();
        let task_cmd_tx = cmd_tx.clone();
        let task_cb = Arc::clone(&on_update);

        let snap = {
            let mut guard = self.inner.lock().unwrap();
            guard.snapshot = WebcamSnapshot {
                active: true,
                status: "starting".to_string(),
                backend,
                driver_registered: registered,
                driver_hint: hint,
                peer_id: Some(peer_id.clone()),
                peer_name: Some(peer_name.clone()),
                session_id: Some(session_id.clone()),
                facing: facing.clone(),
                rotation: 0,
                mirror_h: facing != "front",
                width,
                height,
                fps,
                decoded_fps: 0,
                hw_decode: false,
                error: None,
            };
            guard.snapshot.clone()
        };
        on_update(snap);

        let task = tokio::spawn(async move {
            run_webcam_stream_session(
                mgr,
                listener,
                tls_config,
                task_session_id,
                task_token,
                width,
                height,
                fps,
                task_cmd_tx,
                cmd_rx,
                cancel_rx,
                task_cb,
            )
            .await;
        });

        {
            let mut guard = self.inner.lock().unwrap();
            guard.active = Some(ActiveSessionHandle {
                session_id: session_id.clone(),
                peer_id,
                cmd_tx,
                cancel_tx,
                task,
            });
        }

        Ok(WebcamStartInfo {
            session_id,
            session_token,
            stream_port,
            width,
            height,
            fps,
            bitrate_kbps,
            facing,
        })
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_webcam_stream_session(
    mgr: Arc<WebcamManager>,
    listener: TcpListener,
    tls_config: Arc<rustls::ServerConfig>,
    session_id: String,
    expected_token: String,
    width: u16,
    height: u16,
    fps: u16,
    cmd_tx: mpsc::UnboundedSender<[u8; 4]>,
    mut cmd_rx: mpsc::UnboundedReceiver<[u8; 4]>,
    mut cancel_rx: watch::Receiver<bool>,
    on_update: Arc<dyn Fn(WebcamSnapshot) + Send + Sync>,
) {
    let acceptor = TlsAcceptor::from(tls_config);

    // Wait up to 20s for Android to connect over TLS LAN
    let accepted = tokio::select! {
        res = tokio::time::timeout(Duration::from_secs(20), listener.accept()) => {
            match res {
                Ok(Ok((tcp, _addr))) => Ok(tcp),
                Ok(Err(e)) => Err(format!("Webcam stream accept failed: {e}")),
                Err(_) => Err("Timed out waiting for phone camera stream".to_string()),
            }
        }
        _ = cancel_rx.changed() => {
            Err(String::new())
        }
    };

    drop(listener); // Close listening socket immediately after single peer connects

    let tcp = match accepted {
        Ok(s) => s,
        Err(err) => {
            finish_session(&mgr, &session_id, if err.is_empty() { None } else { Some(err) }, &on_update);
            return;
        }
    };
    let _ = tcp.set_nodelay(true);

    let tls_stream = match tokio::time::timeout(Duration::from_secs(6), acceptor.accept(tcp)).await {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => {
            finish_session(&mgr, &session_id, Some(format!("Webcam TLS handshake failed: {e}")), &on_update);
            return;
        }
        Err(_) => {
            finish_session(&mgr, &session_id, Some("Webcam TLS handshake timed out".to_string()), &on_update);
            return;
        }
    };

    let (mut reader, mut writer) = tokio::io::split(tls_stream);

    // Read VLC1 handshake
    let mut magic = [0u8; 4];
    if reader.read_exact(&mut magic).await.is_err() || &magic != WEBCAM_WIRE_MAGIC {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Invalid webcam stream header".to_string()), &on_update);
        return;
    }

    let mut tok_len_buf = [0u8; 2];
    if reader.read_exact(&mut tok_len_buf).await.is_err() {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Truncated webcam handshake".to_string()), &on_update);
        return;
    }
    let tok_len = u16::from_be_bytes(tok_len_buf) as usize;
    if tok_len == 0 || tok_len > 128 {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Invalid webcam session token length".to_string()), &on_update);
        return;
    }
    let mut tok_buf = vec![0u8; tok_len];
    if reader.read_exact(&mut tok_buf).await.is_err() {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Truncated webcam session token".to_string()), &on_update);
        return;
    }
    let token_str = String::from_utf8_lossy(&tok_buf);
    if !safe_compare_str(&token_str, &expected_token) {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Webcam session authentication failed".to_string()), &on_update);
        return;
    }

    let mut init_meta = [0u8; 8];
    if reader.read_exact(&mut init_meta).await.is_err() {
        let _ = writer.write_all(WEBCAM_REPLY_NO).await;
        finish_session(&mgr, &session_id, Some("Truncated webcam format header".to_string()), &on_update);
        return;
    }
    let init_w = u16::from_be_bytes([init_meta[0], init_meta[1]]).clamp(320, 1920);
    let init_h = u16::from_be_bytes([init_meta[2], init_meta[3]]).clamp(240, 1080);
    let init_fps = u16::from_be_bytes([init_meta[4], init_meta[5]]).clamp(15, 60);
    let init_flags = u16::from_be_bytes([init_meta[6], init_meta[7]]);
    let init_front = (init_flags & 1) != 0;

    if writer.write_all(WEBCAM_REPLY_OK).await.is_err() || writer.flush().await.is_err() {
        finish_session(&mgr, &session_id, Some("Failed to acknowledge webcam stream".to_string()), &on_update);
        return;
    }

    // Start dedicated blocking GPU decoder + virtual camera sink thread
    let (pkt_tx, pkt_rx) = std::sync::mpsc::sync_channel::<DecoderCommand>(12);
    let decoded_frames = Arc::new(AtomicU32::new(0));
    let hw_decode_flag = Arc::new(AtomicBool::new(false));
    let sink_err_slot: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));

    let dec_frames_ref = Arc::clone(&decoded_frames);
    let dec_hw_ref = Arc::clone(&hw_decode_flag);
    let dec_err_ref = Arc::clone(&sink_err_slot);
    let sink_w = if init_w > 0 { init_w } else { width };
    let sink_h = if init_h > 0 { init_h } else { height };
    let sink_fps = if init_fps > 0 { init_fps } else { fps };

    let decoder_thread = std::thread::Builder::new()
        .name("vela-webcam-decode".to_string())
        .spawn(move || {
            #[cfg(any(target_os = "windows", target_os = "linux"))]
            {
                match PlatformSink::open(sink_w, sink_h, sink_fps) {
                    Ok(mut sink) => {
                        dec_hw_ref.store(sink.is_hw_decode(), Ordering::Relaxed);
                        while let Ok(cmd) = pkt_rx.recv() {
                            match cmd {
                                DecoderCommand::Packet(pkt) => {
                                    if let Ok(n) = sink.push_h264(
                                        &pkt.data,
                                        pkt.pts_us,
                                        pkt.rotation,
                                        pkt.mirror_h,
                                        pkt.is_config,
                                    ) {
                                        if n > 0 {
                                            dec_frames_ref.fetch_add(n, Ordering::Relaxed);
                                        }
                                    }
                                    dec_hw_ref.store(sink.is_hw_decode(), Ordering::Relaxed);
                                }
                                DecoderCommand::Reconfigure { width, height, fps } => {
                                    let _ = sink.reconfigure(width, height, fps);
                                    dec_hw_ref.store(sink.is_hw_decode(), Ordering::Relaxed);
                                }
                            }
                        }
                        // `sink` drops here -> releases MFVirtualCamera, D3D11/MFT, SHM / ffmpeg -> 0 MB idle
                    }
                    Err(e) => {
                        *dec_err_ref.lock().unwrap() = Some(e);
                    }
                }
            }
            #[cfg(not(any(target_os = "windows", target_os = "linux")))]
            {
                let _ = (pkt_rx, dec_frames_ref, dec_hw_ref, sink_w, sink_h, sink_fps);
                *dec_err_ref.lock().unwrap() =
                    Some("Virtual webcam is unsupported on this OS".to_string());
            }
        })
        .ok();

    // Update snapshot to streaming
    {
        let mut guard = mgr.inner.lock().unwrap();
        if guard.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
            guard.snapshot.status = "streaming".to_string();
            guard.snapshot.width = sink_w;
            guard.snapshot.height = sink_h;
            guard.snapshot.fps = sink_fps;
            guard.snapshot.facing = if init_front { "front" } else { "back" }.to_string();
            guard.snapshot.mirror_h = !init_front;
            guard.snapshot.error = None;
            on_update(guard.snapshot.clone());
        }
    }

    // Spawn reverse control writer task
    let mut writer_cancel = cancel_rx.clone();
    let writer_task = tokio::spawn(async move {
        loop {
            tokio::select! {
                cmd = cmd_rx.recv() => {
                    let Some(bytes) = cmd else { break; };
                    if writer.write_all(&bytes).await.is_err() {
                        break;
                    }
                    let _ = writer.flush().await;
                    if bytes == WEBCAM_CMD_STOP {
                        break;
                    }
                }
                _ = writer_cancel.changed() => {
                    let _ = writer.write_all(&WEBCAM_CMD_STOP).await;
                    let _ = writer.flush().await;
                    break;
                }
            }
        }
    });

    // Main H.264 packet receive loop
    let mut hdr_buf = [0u8; WebcamPacketHeader::WIRE_SIZE];
    let mut payload_buf: Vec<u8> = Vec::with_capacity(64 * 1024);
    let mut last_fps_tick = Instant::now();
    let mut zero_decode_since: Option<Instant> = None;
    let mut last_kfrm_sent: Option<Instant> = None;
    let mut pkts_in_window: u32 = 0;
    let mut session_err: Option<String> = None;

    loop {
        if let Some(err) = sink_err_slot.lock().unwrap().take() {
            session_err = Some(err);
            break;
        }
        if *cancel_rx.borrow() {
            break;
        }

        let read_res = tokio::select! {
            r = tokio::time::timeout(Duration::from_secs(8), reader.read_exact(&mut hdr_buf)) => r,
            _ = cancel_rx.changed() => break,
        };

        let hdr = match read_res {
            Ok(Ok(_)) => match WebcamPacketHeader::decode(&hdr_buf) {
                Ok(h) => h,
                Err(e) => {
                    session_err = Some(e);
                    break;
                }
            },
            Ok(Err(_)) => break, // Clean peer disconnect
            Err(_) => {
                // Idle timeout check: allow up to 8s silence only if stream stopped
                session_err = Some("Camera stream timed out".to_string());
                break;
            }
        };

        let len = hdr.payload_len as usize;
        if len > 0 {
            payload_buf.resize(len, 0);
            let body_res = tokio::select! {
                r = tokio::time::timeout(Duration::from_secs(5), reader.read_exact(&mut payload_buf)) => r,
                _ = cancel_rx.changed() => break,
            };
            match body_res {
                Ok(Ok(_)) => {}
                _ => break,
            }
        } else {
            payload_buf.clear();
        }

        match hdr.packet_type {
            WEBCAM_PKT_H264 => {
                if !payload_buf.is_empty() {
                    pkts_in_window = pkts_in_window.saturating_add(1);
                    let is_config = (hdr.flags & WEBCAM_FLAG_CONFIG) != 0;
                    let is_essential = (hdr.flags & (WEBCAM_FLAG_KEYFRAME | WEBCAM_FLAG_CONFIG)) != 0;
                    let pkt = EncodedVideoPacket {
                        data: payload_buf.clone(),
                        pts_us: hdr.pts_us,
                        flags: hdr.flags,
                        rotation: hdr.rotation_degrees(),
                        is_front: hdr.is_front(),
                        mirror_h: hdr.is_mirrored_h(),
                        is_config,
                    };
                    if is_essential {
                        if pkt_tx.send(DecoderCommand::Packet(pkt)).is_err() {
                            break;
                        }
                    } else {
                        match pkt_tx.try_send(DecoderCommand::Packet(pkt)) {
                            Ok(()) => {}
                            Err(std::sync::mpsc::TrySendError::Full(_)) => {
                                // Dropped P-frame breaks decoder reference chain; request fresh IDR + SPS/PPS.
                                let should_req = last_kfrm_sent
                                    .map(|t| t.elapsed() >= Duration::from_millis(800))
                                    .unwrap_or(true);
                                if should_req {
                                    let _ = cmd_tx.send(WEBCAM_CMD_KEYFRAME);
                                    last_kfrm_sent = Some(Instant::now());
                                }
                            }
                            Err(std::sync::mpsc::TrySendError::Disconnected(_)) => break,
                        }
                    }
                }
            }
            WEBCAM_PKT_META => {
                if payload_buf.len() >= 8 {
                    let mw = u16::from_be_bytes([payload_buf[0], payload_buf[1]]);
                    let mh = u16::from_be_bytes([payload_buf[2], payload_buf[3]]);
                    let mrot = u16::from_be_bytes([payload_buf[4], payload_buf[5]]);
                    let mfront = payload_buf[6] != 0;
                    let mut reinit_dims: Option<(u16, u16, u16)> = None;
                    {
                        let mut guard = mgr.inner.lock().unwrap();
                        if guard.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
                            let prev_w = guard.snapshot.width;
                            let prev_h = guard.snapshot.height;
                            let prev_facing = guard.snapshot.facing.clone();
                            if (320..=1920).contains(&mw) {
                                guard.snapshot.width = mw;
                            }
                            if (240..=1080).contains(&mh) {
                                guard.snapshot.height = mh;
                            }
                            guard.snapshot.rotation = normalize_rotation(mrot);
                            guard.snapshot.mirror_h = hdr.is_mirrored_h();
                            let next_facing = if mfront { "front" } else { "back" };
                            guard.snapshot.facing = next_facing.to_string();
                            let reinit_fps = guard.snapshot.fps.clamp(15, 60);
                            if guard.snapshot.width != prev_w
                                || guard.snapshot.height != prev_h
                                || prev_facing != next_facing
                            {
                                reinit_dims = Some((
                                    guard.snapshot.width,
                                    guard.snapshot.height,
                                    reinit_fps,
                                ));
                            }
                            on_update(guard.snapshot.clone());
                        }
                    }
                    if let Some((rw, rh, rfps)) = reinit_dims {
                        zero_decode_since = None;
                        if pkt_tx
                            .send(DecoderCommand::Reconfigure {
                                width: rw,
                                height: rh,
                                fps: rfps,
                            })
                            .is_err()
                        {
                            break;
                        }
                    }
                }
            }
            WEBCAM_PKT_PING => {}
            WEBCAM_PKT_EOS => break,
            _ => {}
        }

        if last_fps_tick.elapsed() >= Duration::from_secs(1) {
            let count = decoded_frames.swap(0, Ordering::Relaxed);
            let hw = hw_decode_flag.load(Ordering::Relaxed);
            last_fps_tick = Instant::now();

            if count > 0 {
                zero_decode_since = None;
            } else if pkts_in_window > 0 {
                let stalled_since = *zero_decode_since.get_or_insert_with(Instant::now);
                if stalled_since.elapsed() >= Duration::from_millis(1500) {
                    let should_req = last_kfrm_sent
                        .map(|t| t.elapsed() >= Duration::from_millis(1500))
                        .unwrap_or(true);
                    if should_req {
                        let _ = cmd_tx.send(WEBCAM_CMD_KEYFRAME);
                        last_kfrm_sent = Some(Instant::now());
                    }
                }
            }
            pkts_in_window = 0;

            let mut guard = mgr.inner.lock().unwrap();
            if guard.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
                guard.snapshot.decoded_fps = count.min(240) as u16;
                guard.snapshot.hw_decode = hw;
                on_update(guard.snapshot.clone());
            }
        }
    }

    // Tear down cleanly: drop pkt_tx so decoder thread exits & releases virtual camera + SHM -> 0 MB idle
    drop(pkt_tx);
    writer_task.abort();
    if let Some(handle) = decoder_thread {
        let _ = tokio::task::spawn_blocking(move || {
            let _ = handle.join();
        })
        .await;
    }

    if session_err.is_none() {
        session_err = sink_err_slot.lock().unwrap().take();
    }
    finish_session(&mgr, &session_id, session_err, &on_update);
}

fn finish_session(
    mgr: &Arc<WebcamManager>,
    session_id: &str,
    error: Option<String>,
    on_update: &Arc<dyn Fn(WebcamSnapshot) + Send + Sync>,
) {
    let snap = {
        let mut guard = mgr.inner.lock().unwrap();
        if guard.snapshot.session_id.as_deref() != Some(session_id) {
            return;
        }
        guard.active = None;
        let (backend, registered, hint) = platform_driver_status();
        guard.snapshot = WebcamSnapshot {
            active: false,
            status: if error.is_some() {
                "error".to_string()
            } else {
                "idle".to_string()
            },
            backend,
            driver_registered: registered,
            driver_hint: hint,
            error,
            ..WebcamSnapshot::default()
        };
        guard.snapshot.clone()
    };
    on_update(snap);
}
