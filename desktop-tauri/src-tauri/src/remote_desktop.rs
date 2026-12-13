//! Vela Remote Desktop (Milestone 11: PC -> HP Screen Mirroring & Full Remote Control).
//! Zero FFmpeg, 0 MB idle overhead: DXGI capture, Media Foundation H.264 encoder, and the
//! ephemeral pinned TLS 1.3 full-duplex stream socket are allocated strictly during an active
//! session and torn down completely on stop or disconnect.

use crate::tls::safe_compare_str;
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::{mpsc, watch};
use tokio_rustls::TlsAcceptor;

pub const REMOTE_WIRE_MAGIC: &[u8; 4] = b"VLR1";
pub const REMOTE_REPLY_OK: &[u8; 4] = b"OK\0\0";
pub const REMOTE_REPLY_NO: &[u8; 4] = b"NO\0\0";

// Server (PC) -> Client (HP) packet kinds
pub const PKT_H264: u8 = 1;
pub const PKT_META: u8 = 2;
pub const PKT_PING: u8 = 3;
pub const PKT_EOS: u8 = 4;
pub const PKT_CURSOR: u8 = 5;

pub const FLAG_KEYFRAME: u8 = 0x01;
pub const FLAG_CONFIG: u8 = 0x02;

pub const META_FLAG_HW_ENCODE: u16 = 0x0001;
pub const META_FLAG_PRIVACY_ON: u16 = 0x0002;

// Client (HP) -> Server (PC) input/control packet kinds
pub const INP_MOVE_ABS: u8 = 1;
pub const INP_MOVE_REL: u8 = 2;
pub const INP_BTN: u8 = 3;
pub const INP_SCROLL: u8 = 4;
pub const INP_KEY: u8 = 5;
pub const INP_TEXT: u8 = 6;
pub const INP_CTRL: u8 = 7;

// INP_BTN button IDs
pub const BTN_LEFT: u8 = 0;
pub const BTN_RIGHT: u8 = 1;
pub const BTN_MIDDLE: u8 = 2;

// INP_BTN actions
pub const BTN_ACT_UP: u8 = 0;
pub const BTN_ACT_DOWN: u8 = 1;
pub const BTN_ACT_TAP: u8 = 2;
pub const BTN_ACT_DOUBLE: u8 = 3;

// INP_KEY actions
pub const KEY_ACT_TAP: u8 = 0;
pub const KEY_ACT_DOWN: u8 = 1;
pub const KEY_ACT_UP: u8 = 2;

// INP_KEY modifier bitmask
pub const MOD_CTRL: u8 = 0x01;
pub const MOD_ALT: u8 = 0x02;
pub const MOD_SHIFT: u8 = 0x04;
pub const MOD_WIN: u8 = 0x08;

// INP_CTRL commands
pub const CTRL_KEYFRAME: u8 = 1;
pub const CTRL_SWITCH_MONITOR: u8 = 2;
pub const CTRL_SET_QUALITY: u8 = 3;
pub const CTRL_SET_PRIVACY: u8 = 4;
pub const CTRL_STOP: u8 = 5;

pub const QUALITY_AUTO: u8 = 0;
pub const QUALITY_HIGH: u8 = 1;
pub const QUALITY_SAVER: u8 = 2;

pub const MAX_VIDEO_PACKET_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_INPUT_PACKET_BYTES: usize = 1024;
pub const MAX_INPUT_DELTA: i32 = 1200;
pub const MAX_INPUT_TEXT_CHARS: usize = 512;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RemoteMonitorInfo {
    pub index: u8,
    pub name: String,
    pub left: i32,
    pub top: i32,
    pub width: u16,
    pub height: u16,
    pub primary: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopSnapshot {
    pub active: bool,
    /// "idle" | "starting" | "streaming" | "error"
    pub status: String,
    /// "dxgi_mf" | "linux_stub" | "unsupported"
    pub backend: String,
    pub supported: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    /// "lan" | "tailscale"
    pub route: String,
    /// "auto" | "high" | "saver"
    pub quality: String,
    pub monitor_index: u8,
    pub monitor_count: u8,
    pub width: u16,
    pub height: u16,
    pub fps: u16,
    pub encoded_fps: u16,
    pub bitrate_kbps: u32,
    pub hw_encode: bool,
    pub privacy_on: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl Default for RemoteDesktopSnapshot {
    fn default() -> Self {
        let (backend, supported) = platform_backend_info();
        Self {
            active: false,
            status: "idle".to_string(),
            backend,
            supported,
            peer_id: None,
            peer_name: None,
            session_id: None,
            route: "lan".to_string(),
            quality: "auto".to_string(),
            monitor_index: 0,
            monitor_count: 0,
            width: 0,
            height: 0,
            fps: 0,
            encoded_fps: 0,
            bitrate_kbps: 0,
            hw_encode: false,
            privacy_on: false,
            error: None,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopStartRequest {
    #[serde(default)]
    pub monitor_index: Option<u8>,
    #[serde(default)]
    pub quality: Option<String>,
    #[serde(default)]
    pub max_width: Option<u16>,
    #[serde(default)]
    pub max_height: Option<u16>,
    #[serde(default)]
    pub fps: Option<u16>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopStopRequest {
    #[serde(default)]
    pub session_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDesktopStartInfo {
    pub session_id: String,
    pub stream_port: u16,
    pub session_token: String,
    pub route: String,
    pub quality: String,
    pub monitor_index: u8,
    pub monitors: Vec<RemoteMonitorInfo>,
    pub width: u16,
    pub height: u16,
    pub fps: u16,
    pub bitrate_kbps: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StreamProfile {
    pub width: u16,
    pub height: u16,
    pub fps: u16,
    pub bitrate_kbps: u32,
}

pub fn normalize_quality(raw: Option<&str>) -> &'static str {
    match raw.unwrap_or("auto").trim().to_ascii_lowercase().as_str() {
        "high" => "high",
        "saver" | "low" => "saver",
        _ => "auto",
    }
}

pub fn quality_from_code(code: u8) -> &'static str {
    match code {
        QUALITY_HIGH => "high",
        QUALITY_SAVER => "saver",
        _ => "auto",
    }
}

pub fn quality_to_code(name: &str) -> u8 {
    match name {
        "high" => QUALITY_HIGH,
        "saver" => QUALITY_SAVER,
        _ => QUALITY_AUTO,
    }
}

/// Compute aspect-ratio-preserving, even-aligned encoding profile for LAN vs Tailscale.
pub fn resolve_stream_profile(
    route: &str,
    quality: &str,
    native_w: u16,
    native_h: u16,
    req_max_w: Option<u16>,
    req_max_h: Option<u16>,
    req_fps: Option<u16>,
) -> StreamProfile {
    let is_ts = route == "tailscale";
    let (def_max_w, def_max_h, def_fps, bitrate_kbps) = match (is_ts, normalize_quality(Some(quality))) {
        (false, "high") => (1920u16, 1080u16, 60u16, 8000u32),
        (false, "saver") => (1280u16, 720u16, 30u16, 2500u32),
        (false, _) => (1920u16, 1080u16, 60u16, 7000u32),
        (true, "high") => (1920u16, 1080u16, 30u16, 4500u32),
        (true, "saver") => (960u16, 540u16, 24u16, 1500u32),
        (true, _) => (1280u16, 720u16, 30u16, 3000u32),
    };

    let src_w = native_w.max(320) as f64;
    let src_h = native_h.max(240) as f64;
    let max_w = req_max_w.map(|v| v.clamp(640, 1920)).unwrap_or(def_max_w) as f64;
    let max_h = req_max_h.map(|v| v.clamp(360, 1080)).unwrap_or(def_max_h) as f64;

    let scale = (max_w / src_w).min(max_h / src_h).min(1.0);
    let mut w = ((src_w * scale).round() as u16).clamp(320, 1920);
    let mut h = ((src_h * scale).round() as u16).clamp(240, 1080);
    // Align to even dimensions for NV12 + H.264 encoders.
    w &= !1u16;
    h &= !1u16;
    if w < 320 {
        w = 320;
    }
    if h < 240 {
        h = 240;
    }
    let fps = req_fps.map(|f| f.clamp(15, 60)).unwrap_or(def_fps);
    StreamProfile {
        width: w,
        height: h,
        fps,
        bitrate_kbps,
    }
}

/// Server -> Client packet header (16 bytes big-endian).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VideoPacketHeader {
    pub kind: u8,
    pub flags: u8,
    pub monitor_idx: u16,
    pub payload_len: u32,
    pub pts_us: u64,
}

impl VideoPacketHeader {
    pub const WIRE_SIZE: usize = 16;

    pub fn encode(&self) -> [u8; Self::WIRE_SIZE] {
        let mut out = [0u8; Self::WIRE_SIZE];
        out[0] = self.kind;
        out[1] = self.flags;
        out[2..4].copy_from_slice(&self.monitor_idx.to_be_bytes());
        out[4..8].copy_from_slice(&self.payload_len.to_be_bytes());
        out[8..16].copy_from_slice(&self.pts_us.to_be_bytes());
        out
    }

    pub fn decode(raw: &[u8; Self::WIRE_SIZE]) -> Result<Self, String> {
        let kind = raw[0];
        if !(PKT_H264..=PKT_CURSOR).contains(&kind) {
            return Err(format!("Unknown VLR1 video packet kind: {kind}"));
        }
        let flags = raw[1];
        let monitor_idx = u16::from_be_bytes([raw[2], raw[3]]);
        let payload_len = u32::from_be_bytes([raw[4], raw[5], raw[6], raw[7]]);
        if payload_len as usize > MAX_VIDEO_PACKET_BYTES {
            return Err(format!("VLR1 video packet too large: {payload_len}"));
        }
        let pts_us = u64::from_be_bytes([
            raw[8], raw[9], raw[10], raw[11], raw[12], raw[13], raw[14], raw[15],
        ]);
        Ok(Self {
            kind,
            flags,
            monitor_idx,
            payload_len,
            pts_us,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MetaPayload {
    pub width: u16,
    pub height: u16,
    pub monitor_idx: u8,
    pub monitor_count: u8,
    pub fps: u16,
    pub flags: u16,
    pub bitrate_kbps: u16,
}

impl MetaPayload {
    pub const WIRE_SIZE: usize = 12;

    pub fn encode(&self) -> [u8; Self::WIRE_SIZE] {
        let mut out = [0u8; Self::WIRE_SIZE];
        out[0..2].copy_from_slice(&self.width.to_be_bytes());
        out[2..4].copy_from_slice(&self.height.to_be_bytes());
        out[4] = self.monitor_idx;
        out[5] = self.monitor_count;
        out[6..8].copy_from_slice(&self.fps.to_be_bytes());
        out[8..10].copy_from_slice(&self.flags.to_be_bytes());
        out[10..12].copy_from_slice(&self.bitrate_kbps.to_be_bytes());
        out
    }

    pub fn decode(raw: &[u8; Self::WIRE_SIZE]) -> Self {
        Self {
            width: u16::from_be_bytes([raw[0], raw[1]]),
            height: u16::from_be_bytes([raw[2], raw[3]]),
            monitor_idx: raw[4],
            monitor_count: raw[5],
            fps: u16::from_be_bytes([raw[6], raw[7]]),
            flags: u16::from_be_bytes([raw[8], raw[9]]),
            bitrate_kbps: u16::from_be_bytes([raw[10], raw[11]]),
        }
    }
}

/// Client -> Server input/control packet header (4 bytes big-endian).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InputPacketHeader {
    pub kind: u8,
    pub flags: u8,
    pub payload_len: u16,
}

impl InputPacketHeader {
    pub const WIRE_SIZE: usize = 4;

    pub fn encode(&self) -> [u8; Self::WIRE_SIZE] {
        let mut out = [0u8; Self::WIRE_SIZE];
        out[0] = self.kind;
        out[1] = self.flags;
        out[2..4].copy_from_slice(&self.payload_len.to_be_bytes());
        out
    }

    pub fn decode(raw: &[u8; Self::WIRE_SIZE]) -> Result<Self, String> {
        let kind = raw[0];
        if !(INP_MOVE_ABS..=INP_CTRL).contains(&kind) {
            return Err(format!("Unknown VLR1 input packet kind: {kind}"));
        }
        let flags = raw[1];
        let payload_len = u16::from_be_bytes([raw[2], raw[3]]);
        if payload_len as usize > MAX_INPUT_PACKET_BYTES {
            return Err(format!("VLR1 input packet too large: {payload_len}"));
        }
        Ok(Self {
            kind,
            flags,
            payload_len,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RemoteInputCommand {
    MoveAbs { norm_x: u16, norm_y: u16 },
    MoveRel { dx: i32, dy: i32 },
    Button { button: u8, action: u8 },
    Scroll { dx: i32, dy: i32 },
    Key { action: u8, mods: u8, key: String },
    Text { text: String },
    CtrlKeyframe,
    CtrlSwitchMonitor { monitor_index: u8 },
    CtrlSetQuality { quality_code: u8 },
    CtrlSetPrivacy { enable: bool },
    CtrlStop,
}

/// Sanitize and parse a Client -> Server input packet payload.
pub fn parse_input_packet(kind: u8, payload: &[u8]) -> Result<RemoteInputCommand, String> {
    match kind {
        INP_MOVE_ABS => {
            if payload.len() < 4 {
                return Err("INP_MOVE_ABS payload too short".to_string());
            }
            let norm_x = u16::from_be_bytes([payload[0], payload[1]]);
            let norm_y = u16::from_be_bytes([payload[2], payload[3]]);
            Ok(RemoteInputCommand::MoveAbs { norm_x, norm_y })
        }
        INP_MOVE_REL => {
            if payload.len() < 4 {
                return Err("INP_MOVE_REL payload too short".to_string());
            }
            let dx = (i16::from_be_bytes([payload[0], payload[1]]) as i32)
                .clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
            let dy = (i16::from_be_bytes([payload[2], payload[3]]) as i32)
                .clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
            Ok(RemoteInputCommand::MoveRel { dx, dy })
        }
        INP_BTN => {
            if payload.len() < 2 {
                return Err("INP_BTN payload too short".to_string());
            }
            let button = payload[0];
            let action = payload[1];
            if button > BTN_MIDDLE || action > BTN_ACT_DOUBLE {
                return Err("Invalid INP_BTN button or action".to_string());
            }
            Ok(RemoteInputCommand::Button { button, action })
        }
        INP_SCROLL => {
            if payload.len() < 4 {
                return Err("INP_SCROLL payload too short".to_string());
            }
            let dx = (i16::from_be_bytes([payload[0], payload[1]]) as i32)
                .clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
            let dy = (i16::from_be_bytes([payload[2], payload[3]]) as i32)
                .clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
            Ok(RemoteInputCommand::Scroll { dx, dy })
        }
        INP_KEY => {
            if payload.len() < 3 {
                return Err("INP_KEY payload too short".to_string());
            }
            let action = payload[0];
            if action > KEY_ACT_UP {
                return Err("Invalid INP_KEY action".to_string());
            }
            let mods = payload[1] & 0x0F;
            let raw_key = std::str::from_utf8(&payload[2..])
                .map_err(|_| "Invalid UTF-8 in INP_KEY".to_string())?;
            let key = sanitize_key_name(raw_key)
                .ok_or_else(|| format!("Unsupported key name: {raw_key}"))?;
            Ok(RemoteInputCommand::Key { action, mods, key })
        }
        INP_TEXT => {
            let raw = std::str::from_utf8(payload)
                .map_err(|_| "Invalid UTF-8 in INP_TEXT".to_string())?;
            let cleaned: String = raw
                .chars()
                .filter(|c| !c.is_control() || *c == '\n' || *c == '\t')
                .take(MAX_INPUT_TEXT_CHARS)
                .collect();
            Ok(RemoteInputCommand::Text { text: cleaned })
        }
        INP_CTRL => {
            if payload.is_empty() {
                return Err("INP_CTRL payload empty".to_string());
            }
            match payload[0] {
                CTRL_KEYFRAME => Ok(RemoteInputCommand::CtrlKeyframe),
                CTRL_SWITCH_MONITOR => {
                    let monitor_index = payload.get(1).copied().unwrap_or(0);
                    Ok(RemoteInputCommand::CtrlSwitchMonitor { monitor_index })
                }
                CTRL_SET_QUALITY => {
                    let quality_code = payload.get(1).copied().unwrap_or(QUALITY_AUTO).min(QUALITY_SAVER);
                    Ok(RemoteInputCommand::CtrlSetQuality { quality_code })
                }
                CTRL_SET_PRIVACY => {
                    let enable = payload.get(1).copied().unwrap_or(0) != 0;
                    Ok(RemoteInputCommand::CtrlSetPrivacy { enable })
                }
                CTRL_STOP => Ok(RemoteInputCommand::CtrlStop),
                other => Err(format!("Unknown INP_CTRL command: {other}")),
            }
        }
        other => Err(format!("Unsupported VLR1 input packet kind: {other}")),
    }
}

pub fn encode_input_packet(cmd: &RemoteInputCommand) -> Vec<u8> {
    let mut payload = Vec::new();
    let kind = match cmd {
        RemoteInputCommand::MoveAbs { norm_x, norm_y } => {
            payload.extend_from_slice(&norm_x.to_be_bytes());
            payload.extend_from_slice(&norm_y.to_be_bytes());
            INP_MOVE_ABS
        }
        RemoteInputCommand::MoveRel { dx, dy } => {
            let cx = (*dx).clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA) as i16;
            let cy = (*dy).clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA) as i16;
            payload.extend_from_slice(&cx.to_be_bytes());
            payload.extend_from_slice(&cy.to_be_bytes());
            INP_MOVE_REL
        }
        RemoteInputCommand::Button { button, action } => {
            payload.push(*button);
            payload.push(*action);
            INP_BTN
        }
        RemoteInputCommand::Scroll { dx, dy } => {
            let cx = (*dx).clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA) as i16;
            let cy = (*dy).clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA) as i16;
            payload.extend_from_slice(&cx.to_be_bytes());
            payload.extend_from_slice(&cy.to_be_bytes());
            INP_SCROLL
        }
        RemoteInputCommand::Key { action, mods, key } => {
            payload.push(*action);
            payload.push(*mods & 0x0F);
            payload.extend_from_slice(key.as_bytes());
            INP_KEY
        }
        RemoteInputCommand::Text { text } => {
            payload.extend_from_slice(text.as_bytes());
            INP_TEXT
        }
        RemoteInputCommand::CtrlKeyframe => {
            payload.push(CTRL_KEYFRAME);
            INP_CTRL
        }
        RemoteInputCommand::CtrlSwitchMonitor { monitor_index } => {
            payload.push(CTRL_SWITCH_MONITOR);
            payload.push(*monitor_index);
            INP_CTRL
        }
        RemoteInputCommand::CtrlSetQuality { quality_code } => {
            payload.push(CTRL_SET_QUALITY);
            payload.push(*quality_code);
            INP_CTRL
        }
        RemoteInputCommand::CtrlSetPrivacy { enable } => {
            payload.push(CTRL_SET_PRIVACY);
            payload.push(if *enable { 1 } else { 0 });
            INP_CTRL
        }
        RemoteInputCommand::CtrlStop => {
            payload.push(CTRL_STOP);
            INP_CTRL
        }
    };
    let hdr = InputPacketHeader {
        kind,
        flags: 0,
        payload_len: payload.len().min(MAX_INPUT_PACKET_BYTES) as u16,
    };
    let mut out = Vec::with_capacity(InputPacketHeader::WIRE_SIZE + hdr.payload_len as usize);
    out.extend_from_slice(&hdr.encode());
    out.extend_from_slice(&payload[..hdr.payload_len as usize]);
    out
}

pub fn sanitize_key_name(raw: &str) -> Option<String> {
    let key = raw.trim().to_ascii_lowercase();
    if key.is_empty() || key.len() > 20 {
        return None;
    }
    if key.len() == 1 {
        let b = key.as_bytes()[0];
        if b.is_ascii_alphanumeric() {
            return Some(key);
        }
    }
    let valid = matches!(
        key.as_str(),
        "enter"
            | "return"
            | "backspace"
            | "tab"
            | "esc"
            | "escape"
            | "space"
            | "del"
            | "delete"
            | "insert"
            | "home"
            | "end"
            | "pgup"
            | "pageup"
            | "pgdn"
            | "pagedown"
            | "up"
            | "down"
            | "left"
            | "right"
            | "ctrl"
            | "alt"
            | "shift"
            | "win"
            | "meta"
            | "capslock"
            | "printscreen"
            | "f1"
            | "f2"
            | "f3"
            | "f4"
            | "f5"
            | "f6"
            | "f7"
            | "f8"
            | "f9"
            | "f10"
            | "f11"
            | "f12"
            | "vol_up"
            | "vol_down"
            | "mute"
            | "play_pause"
    );
    if valid {
        Some(key)
    } else {
        None
    }
}

/// Extract Annex-B NAL units, update cached SPS/PPS, and guarantee SPS+PPS are prepended to
/// every IDR keyframe so hardware decoders recover cleanly after packet loss or surface reset.
pub struct H264ParameterCache {
    pub sps: Option<Vec<u8>>,
    pub pps: Option<Vec<u8>>,
}

impl Default for H264ParameterCache {
    fn default() -> Self {
        Self::new()
    }
}

impl H264ParameterCache {
    pub fn new() -> Self {
        Self {
            sps: None,
            pps: None,
        }
    }

    pub fn process_annexb(&mut self, data: &[u8]) -> (Vec<u8>, bool, bool) {
        let nals = split_annexb_nals(data);
        let mut has_sps = false;
        let mut has_pps = false;
        let mut has_idr = false;

        for nal in &nals {
            if nal.is_empty() {
                continue;
            }
            let nal_type = nal[0] & 0x1F;
            match nal_type {
                7 => {
                    has_sps = true;
                    let mut framed = Vec::with_capacity(4 + nal.len());
                    framed.extend_from_slice(&[0, 0, 0, 1]);
                    framed.extend_from_slice(nal);
                    self.sps = Some(framed);
                }
                8 => {
                    has_pps = true;
                    let mut framed = Vec::with_capacity(4 + nal.len());
                    framed.extend_from_slice(&[0, 0, 0, 1]);
                    framed.extend_from_slice(nal);
                    self.pps = Some(framed);
                }
                5 => {
                    has_idr = true;
                }
                _ => {}
            }
        }

        let is_config_only = (has_sps || has_pps) && !has_idr && nals.iter().all(|n| {
            let t = n.first().copied().unwrap_or(0) & 0x1F;
            t == 7 || t == 8 || t == 6 || t == 9
        });

        if has_idr && (!has_sps || !has_pps) {
            let mut out = Vec::with_capacity(
                data.len()
                    + self.sps.as_ref().map(|v| v.len()).unwrap_or(0)
                    + self.pps.as_ref().map(|v| v.len()).unwrap_or(0),
            );
            if !has_sps {
                if let Some(ref sps) = self.sps {
                    out.extend_from_slice(sps);
                }
            }
            if !has_pps {
                if let Some(ref pps) = self.pps {
                    out.extend_from_slice(pps);
                }
            }
            out.extend_from_slice(data);
            return (out, true, false);
        }

        (data.to_vec(), has_idr, is_config_only)
    }
}

pub fn split_annexb_nals(data: &[u8]) -> Vec<&[u8]> {
    let mut starts: Vec<(usize, usize)> = Vec::new();
    let mut i = 0;
    while i + 3 <= data.len() {
        if data[i] == 0 && data[i + 1] == 0 {
            if i + 4 <= data.len() && data[i + 2] == 0 && data[i + 3] == 1 {
                starts.push((i, i + 4));
                i += 4;
                continue;
            } else if data[i + 2] == 1 {
                starts.push((i, i + 3));
                i += 3;
                continue;
            }
        }
        i += 1;
    }
    let mut out = Vec::with_capacity(starts.len());
    for idx in 0..starts.len() {
        let body_start = starts[idx].1;
        let body_end = if idx + 1 < starts.len() {
            starts[idx + 1].0
        } else {
            data.len()
        };
        if body_start < body_end {
            out.push(&data[body_start..body_end]);
        }
    }
    out
}

pub fn platform_backend_info() -> (String, bool) {
    #[cfg(target_os = "windows")]
    {
        ("dxgi_mf".to_string(), true)
    }
    #[cfg(target_os = "linux")]
    {
        crate::remote_desktop_linux::backend_info()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        ("unsupported".to_string(), false)
    }
}

pub fn list_monitors() -> Vec<RemoteMonitorInfo> {
    #[cfg(target_os = "windows")]
    {
        crate::remote_desktop_win::enumerate_monitors()
    }
    #[cfg(target_os = "linux")]
    {
        crate::remote_desktop_linux::enumerate_monitors()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        Vec::new()
    }
}

/// Outbound packet produced by the dedicated capture/encode worker thread.
pub enum OutboundVideoFrame {
    H264 {
        data: Vec<u8>,
        flags: u8,
        monitor_idx: u8,
        pts_us: u64,
    },
    Meta(MetaPayload),
    Cursor {
        norm_x: u16,
        norm_y: u16,
        visible: bool,
    },
    Ping,
}

/// Live control flags shared between the TLS input loop and the capture worker thread.
pub struct CaptureControl {
    pub stop: AtomicBool,
    pub force_keyframe: AtomicBool,
    pub target_monitor: AtomicU8,
    pub target_quality: AtomicU8,
    pub privacy_enabled: AtomicBool,
    pub encoded_fps_x10: AtomicU32,
}

impl CaptureControl {
    pub fn new(monitor_idx: u8, quality_code: u8) -> Self {
        Self {
            stop: AtomicBool::new(false),
            force_keyframe: AtomicBool::new(true),
            target_monitor: AtomicU8::new(monitor_idx),
            target_quality: AtomicU8::new(quality_code),
            privacy_enabled: AtomicBool::new(false),
            encoded_fps_x10: AtomicU32::new(0),
        }
    }
}

struct ActiveRemoteSession {
    session_id: String,
    cancel_tx: watch::Sender<bool>,
    control: Arc<CaptureControl>,
    task: tokio::task::JoinHandle<()>,
}

struct ManagerInner {
    snapshot: RemoteDesktopSnapshot,
    active: Option<ActiveRemoteSession>,
}

/// On-demand Vela Remote Desktop session manager.
/// Allocates zero GPU/capture/TLS resources when idle.
pub struct RemoteDesktopManager {
    inner: Mutex<ManagerInner>,
}

impl Default for RemoteDesktopManager {
    fn default() -> Self {
        Self::new()
    }
}

impl RemoteDesktopManager {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(ManagerInner {
                snapshot: RemoteDesktopSnapshot::default(),
                active: None,
            }),
        }
    }

    pub fn snapshot(&self) -> RemoteDesktopSnapshot {
        self.inner.lock().unwrap().snapshot.clone()
    }

    pub fn is_active(&self) -> bool {
        self.inner.lock().unwrap().snapshot.active
    }

    pub fn set_privacy(
        &self,
        enable: bool,
        on_update: Option<&dyn Fn(RemoteDesktopSnapshot)>,
    ) -> RemoteDesktopSnapshot {
        let (control, snap) = {
            let mut guard = self.inner.lock().unwrap();
            let ctrl = guard.active.as_ref().map(|a| Arc::clone(&a.control));
            if let Some(ref c) = ctrl {
                c.privacy_enabled.store(enable, Ordering::SeqCst);
                guard.snapshot.privacy_on = enable;
            } else {
                guard.snapshot.privacy_on = false;
            }
            (ctrl, guard.snapshot.clone())
        };
        if control.is_some() {
            apply_platform_privacy(enable);
        }
        if let Some(cb) = on_update {
            cb(snap.clone());
        }
        snap
    }

    pub fn stop_session(
        &self,
        session_id_filter: Option<&str>,
        on_update: Option<&dyn Fn(RemoteDesktopSnapshot)>,
    ) -> RemoteDesktopSnapshot {
        let prev = {
            let mut guard = self.inner.lock().unwrap();
            if let Some(filter) = session_id_filter {
                if !filter.is_empty()
                    && guard
                        .active
                        .as_ref()
                        .map(|a| a.session_id.as_str() != filter)
                        .unwrap_or(false)
                {
                    return guard.snapshot.clone();
                }
            }
            let prev = guard.active.take();
            guard.snapshot = RemoteDesktopSnapshot::default();
            prev
        };

        if let Some(handle) = prev {
            handle.control.stop.store(true, Ordering::SeqCst);
            if handle.control.privacy_enabled.swap(false, Ordering::SeqCst) {
                apply_platform_privacy(false);
            }
            let _ = handle.cancel_tx.send(true);
            handle.task.abort();
        } else {
            // Ensure monitor privacy is never stuck on.
            apply_platform_privacy(false);
        }

        let snap = self.snapshot();
        if let Some(cb) = on_update {
            cb(snap.clone());
        }
        snap
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn start_session(
        self: &Arc<Self>,
        tls_config: Arc<rustls::ServerConfig>,
        peer_id: String,
        peer_name: String,
        route: String,
        req: RemoteDesktopStartRequest,
        on_update: Arc<dyn Fn(RemoteDesktopSnapshot) + Send + Sync>,
    ) -> Result<RemoteDesktopStartInfo, String> {
        let (backend, supported) = platform_backend_info();
        if !supported {
            return Err(format!("Remote Desktop is not supported on backend '{backend}'"));
        }

        let monitors = list_monitors();
        if monitors.is_empty() {
            return Err("No active display monitors detected on this PC".to_string());
        }

        // Tear down any previous session first so 0 stale handles remain.
        self.stop_session(None, None);

        let monitor_index = req
            .monitor_index
            .unwrap_or_else(|| {
                monitors
                    .iter()
                    .find(|m| m.primary)
                    .map(|m| m.index)
                    .unwrap_or(0)
            })
            .min((monitors.len() - 1) as u8);
        let mon = &monitors[monitor_index as usize];
        let quality = normalize_quality(req.quality.as_deref()).to_string();
        let profile = resolve_stream_profile(
            &route,
            &quality,
            mon.width,
            mon.height,
            req.max_width,
            req.max_height,
            req.fps,
        );

        let listener = TcpListener::bind("0.0.0.0:0")
            .await
            .map_err(|e| format!("Failed to bind Remote Desktop TLS listener: {e}"))?;
        let stream_port = listener
            .local_addr()
            .map_err(|e| format!("Failed to read Remote Desktop listener port: {e}"))?
            .port();

        let session_id = uuid::Uuid::new_v4().to_string();
        let mut token_bytes = [0u8; 16];
        rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut token_bytes);
        let session_token = hex::encode(token_bytes);

        let (cancel_tx, cancel_rx) = watch::channel(false);
        let control = Arc::new(CaptureControl::new(monitor_index, quality_to_code(&quality)));

        let snap = {
            let mut guard = self.inner.lock().unwrap();
            guard.snapshot = RemoteDesktopSnapshot {
                active: true,
                status: "starting".to_string(),
                backend,
                supported: true,
                peer_id: Some(peer_id.clone()),
                peer_name: Some(peer_name.clone()),
                session_id: Some(session_id.clone()),
                route: route.clone(),
                quality: quality.clone(),
                monitor_index,
                monitor_count: monitors.len() as u8,
                width: profile.width,
                height: profile.height,
                fps: profile.fps,
                encoded_fps: 0,
                bitrate_kbps: profile.bitrate_kbps,
                hw_encode: false,
                privacy_on: false,
                error: None,
            };
            guard.snapshot.clone()
        };
        on_update(snap);

        let mgr = Arc::clone(self);
        let task_session_id = session_id.clone();
        let task_token = session_token.clone();
        let task_route = route.clone();
        let task_control = Arc::clone(&control);
        let task_monitors = monitors.clone();
        let task_cb = Arc::clone(&on_update);

        let task = tokio::spawn(async move {
            run_remote_desktop_session(
                mgr,
                listener,
                tls_config,
                task_session_id,
                task_token,
                task_route,
                task_monitors,
                profile,
                task_control,
                cancel_rx,
                task_cb,
            )
            .await;
        });

        {
            let mut guard = self.inner.lock().unwrap();
            guard.active = Some(ActiveRemoteSession {
                session_id: session_id.clone(),
                cancel_tx,
                control,
                task,
            });
        }

        Ok(RemoteDesktopStartInfo {
            session_id,
            stream_port,
            session_token,
            route,
            quality,
            monitor_index,
            monitors,
            width: profile.width,
            height: profile.height,
            fps: profile.fps,
            bitrate_kbps: profile.bitrate_kbps,
        })
    }
}

fn apply_platform_privacy(enable: bool) {
    #[cfg(target_os = "windows")]
    {
        crate::remote_desktop_win::set_monitor_privacy(enable);
    }
    #[cfg(target_os = "linux")]
    {
        crate::remote_desktop_linux::set_monitor_privacy(enable);
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        let _ = enable;
    }
}

fn inject_platform_input(cmd: &RemoteInputCommand, monitor: &RemoteMonitorInfo) {
    #[cfg(target_os = "windows")]
    {
        crate::remote_desktop_win::inject_remote_input(cmd, monitor);
    }
    #[cfg(target_os = "linux")]
    {
        crate::remote_desktop_linux::inject_remote_input(cmd, monitor);
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        let _ = (cmd, monitor);
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_remote_desktop_session(
    mgr: Arc<RemoteDesktopManager>,
    listener: TcpListener,
    tls_config: Arc<rustls::ServerConfig>,
    session_id: String,
    expected_token: String,
    route: String,
    monitors: Vec<RemoteMonitorInfo>,
    initial_profile: StreamProfile,
    control: Arc<CaptureControl>,
    mut cancel_rx: watch::Receiver<bool>,
    on_update: Arc<dyn Fn(RemoteDesktopSnapshot) + Send + Sync>,
) {
    let acceptor = TlsAcceptor::from(tls_config);

    // Wait up to 20s for Android client to connect on the ephemeral TLS stream port.
    let accepted = tokio::select! {
        res = tokio::time::timeout(Duration::from_secs(20), listener.accept()) => {
            match res {
                Ok(Ok((tcp, _addr))) => Ok(tcp),
                Ok(Err(e)) => Err(format!("Remote Desktop accept failed: {e}")),
                Err(_) => Err("Timed out waiting for phone viewer to connect".to_string()),
            }
        }
        _ = cancel_rx.changed() => Err(String::new()),
    };

    drop(listener); // Close ephemeral listener immediately after peer connects.

    let tcp = match accepted {
        Ok(s) => s,
        Err(err) => {
            finish_session(
                &mgr,
                &session_id,
                &control,
                if err.is_empty() { None } else { Some(err) },
                &on_update,
            );
            return;
        }
    };
    let _ = tcp.set_nodelay(true);

    let tls_stream = match tokio::time::timeout(Duration::from_secs(8), acceptor.accept(tcp)).await {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => {
            finish_session(
                &mgr,
                &session_id,
                &control,
                Some(format!("Remote Desktop TLS handshake failed: {e}")),
                &on_update,
            );
            return;
        }
        Err(_) => {
            finish_session(
                &mgr,
                &session_id,
                &control,
                Some("Remote Desktop TLS handshake timed out".to_string()),
                &on_update,
            );
            return;
        }
    };

    let (mut reader, mut writer) = tokio::io::split(tls_stream);

    // Validate VLR1 handshake: [4B "VLR1"][2B BE token_len][token_bytes]
    let mut magic = [0u8; 4];
    if reader.read_exact(&mut magic).await.is_err() || &magic != REMOTE_WIRE_MAGIC {
        let _ = writer.write_all(REMOTE_REPLY_NO).await;
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Invalid VLR1 stream header".to_string()),
            &on_update,
        );
        return;
    }

    let mut len_buf = [0u8; 2];
    if reader.read_exact(&mut len_buf).await.is_err() {
        let _ = writer.write_all(REMOTE_REPLY_NO).await;
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Truncated VLR1 token length".to_string()),
            &on_update,
        );
        return;
    }
    let tok_len = u16::from_be_bytes(len_buf) as usize;
    if tok_len == 0 || tok_len > 128 {
        let _ = writer.write_all(REMOTE_REPLY_NO).await;
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Invalid VLR1 session token length".to_string()),
            &on_update,
        );
        return;
    }
    let mut tok_buf = vec![0u8; tok_len];
    if reader.read_exact(&mut tok_buf).await.is_err() {
        let _ = writer.write_all(REMOTE_REPLY_NO).await;
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Truncated VLR1 session token".to_string()),
            &on_update,
        );
        return;
    }
    let tok_str = String::from_utf8_lossy(&tok_buf);
    if !safe_compare_str(&tok_str, &expected_token) {
        let _ = writer.write_all(REMOTE_REPLY_NO).await;
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Remote Desktop session token mismatch".to_string()),
            &on_update,
        );
        return;
    }

    if writer.write_all(REMOTE_REPLY_OK).await.is_err() || writer.flush().await.is_err() {
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some("Failed to write VLR1 OK reply".to_string()),
            &on_update,
        );
        return;
    }

    // Bounded frame channel (small depth = ultra low latency; stale frames dropped before queueing).
    let (frame_tx, mut frame_rx) = mpsc::channel::<OutboundVideoFrame>(6);
    let (worker_err_tx, mut worker_err_rx) = tokio::sync::oneshot::channel::<Option<String>>();

    // Spawn dedicated OS thread for COM/DXGI/Media Foundation capture + H.264 encode.
    let cap_control = Arc::clone(&control);
    let cap_route = route.clone();
    let cap_monitors = monitors.clone();
    let capture_thread = std::thread::Builder::new()
        .name("vela-remote-cap".to_string())
        .spawn(move || {
            let err = run_platform_capture_loop(
                cap_route,
                cap_monitors,
                initial_profile,
                cap_control,
                frame_tx,
            );
            let _ = worker_err_tx.send(err);
        });

    if let Err(e) = capture_thread {
        finish_session(
            &mgr,
            &session_id,
            &control,
            Some(format!("Failed to spawn capture thread: {e}")),
            &on_update,
        );
        return;
    }

    // Mark session live.
    {
        let snap = {
            let mut guard = mgr.inner.lock().unwrap();
            if guard.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
                guard.snapshot.status = "streaming".to_string();
                guard.snapshot.error = None;
            }
            guard.snapshot.clone()
        };
        on_update(snap);
    }

    // Spawn low-latency input reader task on the SAME full-duplex TLS socket.
    let inp_control = Arc::clone(&control);
    let inp_mgr = Arc::clone(&mgr);
    let inp_sid = session_id.clone();
    let inp_cb = Arc::clone(&on_update);
    let inp_monitors = monitors.clone();
    let input_task = tokio::spawn(async move {
        let mut hdr_buf = [0u8; InputPacketHeader::WIRE_SIZE];
        loop {
            if inp_control.stop.load(Ordering::Relaxed) {
                break;
            }
            match reader.read_exact(&mut hdr_buf).await {
                Ok(_) => {}
                Err(_) => {
                    inp_control.stop.store(true, Ordering::SeqCst);
                    break;
                }
            }
            let hdr = match InputPacketHeader::decode(&hdr_buf) {
                Ok(h) => h,
                Err(_) => {
                    inp_control.stop.store(true, Ordering::SeqCst);
                    break;
                }
            };
            let mut payload = vec![0u8; hdr.payload_len as usize];
            if !payload.is_empty() && reader.read_exact(&mut payload).await.is_err() {
                inp_control.stop.store(true, Ordering::SeqCst);
                break;
            }
            let Ok(cmd) = parse_input_packet(hdr.kind, &payload) else {
                continue;
            };
            match cmd {
                RemoteInputCommand::CtrlKeyframe => {
                    inp_control.force_keyframe.store(true, Ordering::SeqCst);
                }
                RemoteInputCommand::CtrlSwitchMonitor { monitor_index } => {
                    if !inp_monitors.is_empty() {
                        let clamped = monitor_index.min((inp_monitors.len() - 1) as u8);
                        inp_control.target_monitor.store(clamped, Ordering::SeqCst);
                        inp_control.force_keyframe.store(true, Ordering::SeqCst);
                        let snap = {
                            let mut g = inp_mgr.inner.lock().unwrap();
                            if g.snapshot.session_id.as_deref() == Some(inp_sid.as_str()) {
                                g.snapshot.monitor_index = clamped;
                            }
                            g.snapshot.clone()
                        };
                        inp_cb(snap);
                    }
                }
                RemoteInputCommand::CtrlSetQuality { quality_code } => {
                    let qcode = quality_code.min(QUALITY_SAVER);
                    inp_control.target_quality.store(qcode, Ordering::SeqCst);
                    inp_control.force_keyframe.store(true, Ordering::SeqCst);
                    let snap = {
                        let mut g = inp_mgr.inner.lock().unwrap();
                        if g.snapshot.session_id.as_deref() == Some(inp_sid.as_str()) {
                            g.snapshot.quality = quality_from_code(qcode).to_string();
                        }
                        g.snapshot.clone()
                    };
                    inp_cb(snap);
                }
                RemoteInputCommand::CtrlSetPrivacy { enable } => {
                    inp_control.privacy_enabled.store(enable, Ordering::SeqCst);
                    apply_platform_privacy(enable);
                    let snap = {
                        let mut g = inp_mgr.inner.lock().unwrap();
                        if g.snapshot.session_id.as_deref() == Some(inp_sid.as_str()) {
                            g.snapshot.privacy_on = enable;
                        }
                        g.snapshot.clone()
                    };
                    inp_cb(snap);
                }
                RemoteInputCommand::CtrlStop => {
                    inp_control.stop.store(true, Ordering::SeqCst);
                    break;
                }
                other => {
                    let mon_idx = inp_control.target_monitor.load(Ordering::Relaxed) as usize;
                    if let Some(mon) = inp_monitors.get(mon_idx).or_else(|| inp_monitors.first()) {
                        inject_platform_input(&other, mon);
                    }
                }
            }
        }
    });

    // Writer loop: streams encoded H.264 / META / PING packets to Android viewer.
    let mut session_err: Option<String> = None;
    let mut last_stats_emit = Instant::now();
    let mut ping_interval = tokio::time::interval(Duration::from_secs(2));
    ping_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        if control.stop.load(Ordering::Relaxed) {
            break;
        }
        tokio::select! {
            _ = cancel_rx.changed() => {
                control.stop.store(true, Ordering::SeqCst);
                break;
            }
            res = &mut worker_err_rx => {
                if let Ok(err) = res {
                    session_err = err;
                }
                break;
            }
            _ = ping_interval.tick() => {
                let hdr = VideoPacketHeader {
                    kind: PKT_PING,
                    flags: 0,
                    monitor_idx: control.target_monitor.load(Ordering::Relaxed) as u16,
                    payload_len: 0,
                    pts_us: 0,
                };
                if writer.write_all(&hdr.encode()).await.is_err() || writer.flush().await.is_err() {
                    break;
                }
                if last_stats_emit.elapsed() >= Duration::from_secs(2) {
                    last_stats_emit = Instant::now();
                    let fps_val = (control.encoded_fps_x10.load(Ordering::Relaxed) / 10) as u16;
                    let snap = {
                        let mut g = mgr.inner.lock().unwrap();
                        if g.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
                            g.snapshot.encoded_fps = fps_val;
                        }
                        g.snapshot.clone()
                    };
                    on_update(snap);
                }
            }
            maybe_frame = frame_rx.recv() => {
                let Some(frame) = maybe_frame else {
                    break;
                };
                match frame {
                    OutboundVideoFrame::H264 { data, flags, monitor_idx, pts_us } => {
                        if data.len() > MAX_VIDEO_PACKET_BYTES {
                            continue;
                        }
                        let hdr = VideoPacketHeader {
                            kind: PKT_H264,
                            flags,
                            monitor_idx: monitor_idx as u16,
                            payload_len: data.len() as u32,
                            pts_us,
                        };
                        if writer.write_all(&hdr.encode()).await.is_err()
                            || writer.write_all(&data).await.is_err()
                            || writer.flush().await.is_err()
                        {
                            break;
                        }
                    }
                    OutboundVideoFrame::Meta(meta) => {
                        let body = meta.encode();
                        let hdr = VideoPacketHeader {
                            kind: PKT_META,
                            flags: 0,
                            monitor_idx: meta.monitor_idx as u16,
                            payload_len: body.len() as u32,
                            pts_us: 0,
                        };
                        if writer.write_all(&hdr.encode()).await.is_err()
                            || writer.write_all(&body).await.is_err()
                            || writer.flush().await.is_err()
                        {
                            break;
                        }
                        let snap = {
                            let mut g = mgr.inner.lock().unwrap();
                            if g.snapshot.session_id.as_deref() == Some(session_id.as_str()) {
                                g.snapshot.width = meta.width;
                                g.snapshot.height = meta.height;
                                g.snapshot.fps = meta.fps;
                                g.snapshot.monitor_index = meta.monitor_idx;
                                g.snapshot.monitor_count = meta.monitor_count;
                                g.snapshot.bitrate_kbps = meta.bitrate_kbps as u32;
                                g.snapshot.hw_encode = (meta.flags & META_FLAG_HW_ENCODE) != 0;
                                g.snapshot.privacy_on = (meta.flags & META_FLAG_PRIVACY_ON) != 0;
                            }
                            g.snapshot.clone()
                        };
                        on_update(snap);
                    }
                    OutboundVideoFrame::Cursor { norm_x, norm_y, visible } => {
                        let mut body = [0u8; 5];
                        body[0..2].copy_from_slice(&norm_x.to_be_bytes());
                        body[2..4].copy_from_slice(&norm_y.to_be_bytes());
                        body[4] = if visible { 1 } else { 0 };
                        let hdr = VideoPacketHeader {
                            kind: PKT_CURSOR,
                            flags: 0,
                            monitor_idx: control.target_monitor.load(Ordering::Relaxed) as u16,
                            payload_len: body.len() as u32,
                            pts_us: 0,
                        };
                        if writer.write_all(&hdr.encode()).await.is_err()
                            || writer.write_all(&body).await.is_err()
                            || writer.flush().await.is_err()
                        {
                            break;
                        }
                    }
                    OutboundVideoFrame::Ping => {
                        let hdr = VideoPacketHeader {
                            kind: PKT_PING,
                            flags: 0,
                            monitor_idx: control.target_monitor.load(Ordering::Relaxed) as u16,
                            payload_len: 0,
                            pts_us: 0,
                        };
                        if writer.write_all(&hdr.encode()).await.is_err() || writer.flush().await.is_err() {
                            break;
                        }
                    }
                }
            }
        }
    }

    // Send EOS best-effort and clean up everything.
    control.stop.store(true, Ordering::SeqCst);
    let eos = VideoPacketHeader {
        kind: PKT_EOS,
        flags: 0,
        monitor_idx: 0,
        payload_len: 0,
        pts_us: 0,
    };
    let _ = writer.write_all(&eos.encode()).await;
    let _ = writer.flush().await;
    let _ = writer.shutdown().await;
    input_task.abort();

    finish_session(&mgr, &session_id, &control, session_err, &on_update);
}

fn finish_session(
    mgr: &Arc<RemoteDesktopManager>,
    session_id: &str,
    control: &Arc<CaptureControl>,
    error: Option<String>,
    on_update: &Arc<dyn Fn(RemoteDesktopSnapshot) + Send + Sync>,
) {
    control.stop.store(true, Ordering::SeqCst);
    if control.privacy_enabled.swap(false, Ordering::SeqCst) {
        apply_platform_privacy(false);
    }

    let snap = {
        let mut guard = mgr.inner.lock().unwrap();
        if guard.snapshot.session_id.as_deref() == Some(session_id) {
            guard.active = None;
            let mut idle = RemoteDesktopSnapshot::default();
            if let Some(err) = error {
                idle.status = "error".to_string();
                idle.error = Some(err);
            }
            guard.snapshot = idle;
        }
        guard.snapshot.clone()
    };
    on_update(snap);
}

fn run_platform_capture_loop(
    route: String,
    monitors: Vec<RemoteMonitorInfo>,
    initial_profile: StreamProfile,
    control: Arc<CaptureControl>,
    frame_tx: mpsc::Sender<OutboundVideoFrame>,
) -> Option<String> {
    #[cfg(target_os = "windows")]
    {
        crate::remote_desktop_win::run_capture_loop(route, monitors, initial_profile, control, frame_tx)
    }
    #[cfg(target_os = "linux")]
    {
        crate::remote_desktop_linux::run_capture_loop(route, monitors, initial_profile, control, frame_tx)
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        let _ = (route, monitors, initial_profile, control, frame_tx);
        Some("Remote Desktop capture is not supported on this platform".to_string())
    }
}
