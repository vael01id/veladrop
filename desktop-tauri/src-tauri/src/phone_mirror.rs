//! Milestone 10.4: On-Demand Phone Mirroring & Full Control (scrcpy pattern, zero FFmpeg, 0 MB idle).
//! Built on top of Milestone 6 Wireless ADB opt-in:
//! - Hardware MediaCodec H.264/H.265 stream via VelaAdbAgent (`app_process`) with automatic
//!   `screenrecord --output-format=h264` fallback.
//! - Ephemeral loopback binary stream (`127.0.0.1:0`) decoded directly on GPU by WebCodecs
//!   `VideoDecoder` in the on-demand `#mirror` window (zero idle sockets, zero idle WebView).
//! - Shared `AdbControlBridge` for < 2ms InputManager mouse/touch/scroll/keyboard injection
//!   and physical display power off/on (`SurfaceControl` / `DisplayControl`).

use crate::wireless_adb::find_adb_binary;
use base64::Engine;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, mpsc, Notify};

pub const VLM1_MAGIC: [u8; 4] = *b"VLM1";
pub const VLM1_HEADER_SIZE: usize = 22;
pub const CODEC_H264: u8 = 0;
pub const CODEC_H265: u8 = 1;
pub const FLAG_CONFIG: u8 = 1;
pub const FLAG_KEYFRAME: u8 = 2;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PhoneMirrorSnapshot {
    pub active: bool,
    /// "idle" | "starting" | "streaming" | "error"
    pub status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub serial: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub device_name: Option<String>,
    /// "h264" | "h265"
    pub codec: String,
    /// "none" | "mediacodec" | "screenrecord"
    pub engine: String,
    pub width: u32,
    pub height: u32,
    pub video_width: u32,
    pub video_height: u32,
    pub fps: u16,
    pub bitrate_mbps: u8,
    pub max_size: u16,
    pub screen_off: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub stream_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub frame_fallback_url: Option<String>,
    pub input_ready: bool,
    pub power_control_ready: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_error: Option<String>,
}

impl Default for PhoneMirrorSnapshot {
    fn default() -> Self {
        Self {
            active: false,
            status: "idle".to_string(),
            serial: None,
            device_name: None,
            codec: "h264".to_string(),
            engine: "none".to_string(),
            width: 1080,
            height: 2400,
            video_width: 0,
            video_height: 0,
            fps: 60,
            bitrate_mbps: 8,
            max_size: 1280,
            screen_off: false,
            stream_url: None,
            frame_fallback_url: None,
            input_ready: false,
            power_control_ready: false,
            last_error: None,
        }
    }
}

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PhoneMirrorStartOptions {
    #[serde(default)]
    pub serial: Option<String>,
    #[serde(default)]
    pub device_name: Option<String>,
    #[serde(default)]
    pub max_size: Option<u16>,
    #[serde(default)]
    pub bitrate_mbps: Option<u8>,
    #[serde(default)]
    pub fps: Option<u16>,
    #[serde(default)]
    pub codec: Option<String>,
    #[serde(default)]
    pub screen_off: Option<bool>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct MirrorInputEvent {
    /// "move" | "down" | "up" | "scroll" | "key" | "text" | "nav"
    pub kind: String,
    #[serde(default)]
    pub x: f32,
    #[serde(default)]
    pub y: f32,
    #[serde(default)]
    pub button: u8,
    #[serde(default)]
    pub buttons: u8,
    #[serde(default)]
    pub dx: f32,
    #[serde(default)]
    pub dy: f32,
    #[serde(default)]
    pub code: Option<String>,
    #[serde(default)]
    pub key: Option<String>,
    #[serde(default)]
    pub key_action: Option<String>,
    #[serde(default)]
    pub ctrl: bool,
    #[serde(default)]
    pub alt: bool,
    #[serde(default)]
    pub shift: bool,
    #[serde(default)]
    pub text: Option<String>,
    #[serde(default)]
    pub nav: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Vlm1Header {
    pub codec: u8,
    pub flags: u8,
    pub width: u16,
    pub height: u16,
    pub pts_us: u64,
    pub payload_len: u32,
}

pub fn encode_vlm1_header(h: &Vlm1Header) -> [u8; VLM1_HEADER_SIZE] {
    let mut buf = [0u8; VLM1_HEADER_SIZE];
    buf[0..4].copy_from_slice(&VLM1_MAGIC);
    buf[4] = h.codec;
    buf[5] = h.flags;
    buf[6..8].copy_from_slice(&h.width.to_be_bytes());
    buf[8..10].copy_from_slice(&h.height.to_be_bytes());
    buf[10..18].copy_from_slice(&h.pts_us.to_be_bytes());
    buf[18..22].copy_from_slice(&h.payload_len.to_be_bytes());
    buf
}

pub fn decode_vlm1_header(raw: &[u8; VLM1_HEADER_SIZE]) -> Result<Vlm1Header, String> {
    if raw[0..4] != VLM1_MAGIC {
        return Err("Invalid VLM1 magic header".to_string());
    }
    let payload_len = u32::from_be_bytes([raw[18], raw[19], raw[20], raw[21]]);
    if payload_len > 16 * 1024 * 1024 {
        return Err(format!("VLM1 payload too large: {payload_len}"));
    }
    Ok(Vlm1Header {
        codec: raw[4],
        flags: raw[5],
        width: u16::from_be_bytes([raw[6], raw[7]]),
        height: u16::from_be_bytes([raw[8], raw[9]]),
        pts_us: u64::from_be_bytes([
            raw[10], raw[11], raw[12], raw[13], raw[14], raw[15], raw[16], raw[17],
        ]),
        payload_len,
    })
}

pub fn encode_vlm1_packet(h: &Vlm1Header, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(VLM1_HEADER_SIZE + payload.len());
    out.extend_from_slice(&encode_vlm1_header(h));
    out.extend_from_slice(payload);
    out
}

pub fn parse_wm_size(output: &str) -> Option<(u32, u32)> {
    // Prefer "Override size: WxH" if present, else "Physical size: WxH"
    let mut physical: Option<(u32, u32)> = None;
    let mut override_sz: Option<(u32, u32)> = None;
    for line in output.lines() {
        let lower = line.to_ascii_lowercase();
        if let Some((_, rhs)) = line.rsplit_once(':') {
            let trimmed = rhs.trim();
            if let Some((w_s, h_s)) = trimmed.split_once('x') {
                if let (Ok(w), Ok(h)) = (w_s.trim().parse::<u32>(), h_s.trim().parse::<u32>()) {
                    if w >= 120 && h >= 120 && w <= 8192 && h <= 8192 {
                        if lower.contains("override") {
                            override_sz = Some((w, h));
                        } else if lower.contains("physical") {
                            physical = Some((w, h));
                        } else if physical.is_none() {
                            physical = Some((w, h));
                        }
                    }
                }
            }
        }
    }
    override_sz.or(physical)
}

pub fn compute_mirror_video_size(width: u32, height: u32, max_size: u16) -> (u16, u16) {
    let w = width.max(16) as f64;
    let h = height.max(16) as f64;
    let major = w.max(h);
    let max_f = (max_size.clamp(360, 2560)) as f64;
    let scale = if major > max_f { max_f / major } else { 1.0 };
    let align16 = |v: f64| -> u16 {
        let rounded = ((v.round() as u32 + 8) / 16) * 16;
        rounded.clamp(16, 4096) as u16
    };
    (align16(w * scale), align16(h * scale))
}

/// Pure-Rust Annex-B H.264 NAL framer used for `screenrecord --output-format=h264` fallback.
#[derive(Default)]
pub struct AnnexBStreamParser {
    buf: Vec<u8>,
    pending_sps: Option<Vec<u8>>,
    pending_pps: Option<Vec<u8>>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AnnexBParsedUnit {
    pub flags: u8,
    pub data: Vec<u8>,
}

impl AnnexBStreamParser {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn push(&mut self, chunk: &[u8]) -> Vec<AnnexBParsedUnit> {
        self.buf.extend_from_slice(chunk);
        let mut units = Vec::new();

        // Find all Annex-B start codes (00 00 01 or 00 00 00 01)
        let mut positions: Vec<usize> = Vec::new();
        let mut i = 0usize;
        while i + 3 < self.buf.len() {
            if self.buf[i] == 0 && self.buf[i + 1] == 0 {
                if self.buf[i + 2] == 1 {
                    positions.push(i);
                    i += 3;
                    continue;
                } else if i + 3 < self.buf.len()
                    && self.buf[i + 2] == 0
                    && self.buf[i + 3] == 1
                {
                    positions.push(i);
                    i += 4;
                    continue;
                }
            }
            i += 1;
        }

        if positions.len() < 2 {
            // Keep memory bounded if junk arrives without start codes
            if self.buf.len() > 2 * 1024 * 1024 {
                self.buf.clear();
            }
            return units;
        }

        for pair in positions.windows(2) {
            let start = pair[0];
            let end = pair[1];
            if end > start {
                let nalu = self.buf[start..end].to_vec();
                if let Some(u) = self.classify_nalu(&nalu) {
                    units.push(u);
                }
            }
        }

        let keep_from = *positions.last().unwrap_or(&0);
        if keep_from > 0 {
            self.buf.drain(0..keep_from);
        }
        units
    }

    pub fn flush(&mut self) -> Vec<AnnexBParsedUnit> {
        if self.buf.is_empty() {
            return Vec::new();
        }
        let tail = std::mem::take(&mut self.buf);
        self.classify_nalu(&tail).into_iter().collect()
    }

    fn classify_nalu(&mut self, nalu: &[u8]) -> Option<AnnexBParsedUnit> {
        let hdr_off = if nalu.len() >= 4 && nalu[0..4] == [0, 0, 0, 1] {
            4
        } else if nalu.len() >= 3 && nalu[0..3] == [0, 0, 1] {
            3
        } else {
            return None;
        };
        if hdr_off >= nalu.len() {
            return None;
        }
        let nal_type = nalu[hdr_off] & 0x1F;
        match nal_type {
            7 => {
                // SPS
                self.pending_sps = Some(nalu.to_vec());
                self.try_emit_config()
            }
            8 => {
                // PPS
                self.pending_pps = Some(nalu.to_vec());
                self.try_emit_config()
            }
            5 => {
                // IDR keyframe
                Some(AnnexBParsedUnit {
                    flags: FLAG_KEYFRAME,
                    data: nalu.to_vec(),
                })
            }
            1 => {
                // Non-IDR slice
                Some(AnnexBParsedUnit {
                    flags: 0,
                    data: nalu.to_vec(),
                })
            }
            _ => None,
        }
    }

    fn try_emit_config(&mut self) -> Option<AnnexBParsedUnit> {
        let (Some(sps), Some(pps)) = (&self.pending_sps, &self.pending_pps) else {
            return None;
        };
        let mut combined = Vec::with_capacity(sps.len() + pps.len());
        combined.extend_from_slice(sps);
        combined.extend_from_slice(pps);
        Some(AnnexBParsedUnit {
            flags: FLAG_CONFIG,
            data: combined,
        })
    }
}

pub fn dom_key_to_android_keycode(code: Option<&str>, key: Option<&str>) -> Option<i32> {
    if let Some(c) = code {
        match c {
            "Backspace" => return Some(67),
            "Tab" => return Some(61),
            "Enter" | "NumpadEnter" => return Some(66),
            "Escape" => return Some(111),
            "Space" => return Some(62),
            "Delete" => return Some(112),
            "ArrowUp" => return Some(19),
            "ArrowDown" => return Some(20),
            "ArrowLeft" => return Some(21),
            "ArrowRight" => return Some(22),
            "Home" => return Some(122),
            "End" => return Some(123),
            "PageUp" => return Some(92),
            "PageDown" => return Some(93),
            "Minus" => return Some(69),
            "Equal" => return Some(70),
            "BracketLeft" => return Some(71),
            "BracketRight" => return Some(72),
            "Backslash" => return Some(73),
            "Semicolon" => return Some(74),
            "Quote" => return Some(75),
            "Comma" => return Some(55),
            "Period" => return Some(56),
            "Slash" => return Some(76),
            "Backquote" => return Some(68),
            "AudioVolumeUp" => return Some(24),
            "AudioVolumeDown" => return Some(25),
            "AudioVolumeMute" => return Some(164),
            _ => {
                if let Some(rest) = c.strip_prefix("Key") {
                    if let Some(ch) = rest.chars().next() {
                        if ch.is_ascii_uppercase() {
                            return Some(29 + (ch as u8 - b'A') as i32);
                        }
                    }
                }
                if let Some(rest) = c.strip_prefix("Digit") {
                    if let Some(ch) = rest.chars().next() {
                        if ch.is_ascii_digit() {
                            return Some(7 + (ch as u8 - b'0') as i32);
                        }
                    }
                }
            }
        }
    }
    if let Some(k) = key {
        match k {
            "Backspace" => return Some(67),
            "Enter" => return Some(66),
            "Escape" => return Some(111),
            "Tab" => return Some(61),
            " " => return Some(62),
            "ArrowUp" => return Some(19),
            "ArrowDown" => return Some(20),
            "ArrowLeft" => return Some(21),
            "ArrowRight" => return Some(22),
            _ => {}
        }
    }
    None
}

/// Maps Windows Virtual-Key (VK_*) codes to Android `KeyEvent.KEYCODE_*` for 10.6a Universal Control.
pub fn win_vk_to_android_keycode(vk: u32) -> Option<i32> {
    match vk {
        0x08 => Some(67),  // VK_BACK -> KEYCODE_DEL
        0x09 => Some(61),  // VK_TAB
        0x0D => Some(66),  // VK_RETURN -> KEYCODE_ENTER
        0x1B => Some(111), // VK_ESCAPE -> KEYCODE_ESCAPE
        0x20 => Some(62),  // VK_SPACE
        0x21 => Some(92),  // VK_PRIOR -> PAGE_UP
        0x22 => Some(93),  // VK_NEXT -> PAGE_DOWN
        0x23 => Some(123), // VK_END -> MOVE_END
        0x24 => Some(122), // VK_HOME -> MOVE_HOME
        0x25 => Some(21),  // VK_LEFT -> DPAD_LEFT
        0x26 => Some(19),  // VK_UP -> DPAD_UP
        0x27 => Some(22),  // VK_RIGHT -> DPAD_RIGHT
        0x28 => Some(20),  // VK_DOWN -> DPAD_DOWN
        0x2E => Some(112), // VK_DELETE -> FORWARD_DEL
        0x30..=0x39 => Some(7 + (vk - 0x30) as i32), // 0-9
        0x41..=0x5A => Some(29 + (vk - 0x41) as i32), // A-Z
        0xBA => Some(74),  // OEM_1 ';'
        0xBB => Some(70),  // OEM_PLUS '='
        0xBC => Some(55),  // OEM_COMMA ','
        0xBD => Some(69),  // OEM_MINUS '-'
        0xBE => Some(56),  // OEM_PERIOD '.'
        0xBF => Some(76),  // OEM_2 '/'
        0xC0 => Some(68),  // OEM_3 '`'
        0xDB => Some(71),  // OEM_4 '['
        0xDC => Some(73),  // OEM_5 '\'
        0xDD => Some(72),  // OEM_6 ']'
        0xDE => Some(75),  // OEM_7 '\''
        0xAF => Some(24),  // VK_VOLUME_UP
        0xAE => Some(25),  // VK_VOLUME_DOWN
        0xAD => Some(164), // VK_VOLUME_MUTE
        0xB3 => Some(85),  // VK_MEDIA_PLAY_PAUSE
        0xB0 => Some(87),  // VK_MEDIA_NEXT_TRACK
        0xB1 => Some(88),  // VK_MEDIA_PREV_TRACK
        _ => None,
    }
}

pub fn nav_action_to_android_keycode(nav: &str) -> Option<i32> {
    match nav.trim().to_ascii_lowercase().as_str() {
        "back" => Some(4),
        "home" => Some(3),
        "recents" | "overview" | "app_switch" => Some(187),
        "power" => Some(26),
        "wake" => Some(224),
        "vol_up" | "volume_up" => Some(24),
        "vol_down" | "volume_down" => Some(25),
        "notifications" => Some(83),
        _ => None,
    }
}

pub fn build_android_meta_state(ctrl: bool, alt: bool, shift: bool) -> i32 {
    let mut meta = 0i32;
    if shift {
        meta |= 1 | 64; // META_SHIFT_ON | META_SHIFT_LEFT_ON
    }
    if alt {
        meta |= 2 | 16; // META_ALT_ON | META_ALT_LEFT_ON
    }
    if ctrl {
        meta |= 4096 | 8192; // META_CTRL_ON | META_CTRL_LEFT_ON
    }
    meta
}

fn spawn_adb_command(adb_path: &str) -> tokio::process::Command {
    let mut cmd = tokio::process::Command::new(adb_path);
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

pub async fn resolve_vela_apk_path(adb_path: &str, serial: &str) -> Option<String> {
    let out = tokio::time::timeout(
        Duration::from_millis(6000),
        spawn_adb_command(adb_path)
            .args(["-s", serial, "shell", "pm", "path", "com.veladrop.app"])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .output(),
    )
    .await
    .ok()?
    .ok()?;
    if !out.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&out.stdout);
    for line in text.lines() {
        if let Some(path) = line.trim().strip_prefix("package:") {
            let clean = path.trim();
            if !clean.is_empty() && clean.ends_with(".apk") {
                return Some(clean.to_string());
            }
        }
    }
    None
}

pub async fn query_device_display_size(adb_path: &str, serial: &str) -> (u32, u32) {
    let out = tokio::time::timeout(
        Duration::from_millis(2000),
        spawn_adb_command(adb_path)
            .args(["-s", serial, "shell", "wm", "size"])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .output(),
    )
    .await
    .ok()
    .and_then(|r| r.ok());
    if let Some(o) = out {
        if let Some(sz) = parse_wm_size(&String::from_utf8_lossy(&o.stdout)) {
            return sz;
        }
    }
    (1080, 2400)
}

// ---------------------------------------------------------
// Shared Low-Latency ADB Control Bridge (10.4 + 10.6a)
// ---------------------------------------------------------

pub struct AdbControlBridge {
    tx: mpsc::UnboundedSender<String>,
    use_agent: bool,
    pub width: u32,
    pub height: u32,
    pub input_ready: bool,
    pub power_ready: bool,
    pub uhid_available: bool,
    adb_path: String,
    serial: String,
    alive: Arc<AtomicBool>,
    last_down: Mutex<Option<(f32, f32)>>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AgentReadyLine {
    #[serde(default)]
    ready: bool,
    #[serde(default)]
    width: u32,
    #[serde(default)]
    height: u32,
    #[serde(default)]
    input_ready: bool,
    #[serde(default)]
    power_ready: bool,
    #[serde(default)]
    uhid_available: bool,
}

impl AdbControlBridge {
    pub async fn connect(adb_path: &str, serial: &str) -> Result<Arc<Self>, String> {
        // Try VelaAdbAgent (--control) first for <2ms native InputManager + display power control
        if let Some(apk_path) = resolve_vela_apk_path(adb_path, serial).await {
            if let Ok(bridge) = Self::connect_agent(adb_path, serial, &apk_path).await {
                return Ok(bridge);
            }
        }
        // Fallback: persistent `adb shell` input bridge
        Self::connect_shell_fallback(adb_path, serial).await
    }

    /// Connects strictly to VelaAdbAgent (--control) with retry; never falls back to bare
    /// `adb shell` where cursor/UHID movement is a no-op.
    pub async fn connect_agent_required(adb_path: &str, serial: &str) -> Result<Arc<Self>, String> {
        let mut last_err = String::new();
        for attempt in 0..2 {
            if attempt > 0 {
                tokio::time::sleep(Duration::from_millis(600)).await;
            }
            match resolve_vela_apk_path(adb_path, serial).await {
                Some(apk_path) => match Self::connect_agent(adb_path, serial, &apk_path).await {
                    Ok(bridge) => return Ok(bridge),
                    Err(e) => last_err = e,
                },
                None => {
                    last_err =
                        "Could not locate Vela APK on phone via ADB (install Vela on phone)".to_string();
                }
            }
        }
        Err(last_err)
    }

    pub fn has_agent(&self) -> bool {
        self.use_agent
    }

    async fn connect_agent(
        adb_path: &str,
        serial: &str,
        apk_path: &str,
    ) -> Result<Arc<Self>, String> {
        let shell_cmd = format!(
            "CLASSPATH={apk_path} app_process / com.veladrop.app.mirror.VelaAdbAgent --control"
        );
        let mut child = spawn_adb_command(adb_path)
            .args(["-s", serial, "shell", &shell_cmd])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("Failed to spawn VelaAdbAgent: {e}"))?;

        let stdin = child
            .stdin
            .take()
            .ok_or_else(|| "VelaAdbAgent missing stdin".to_string())?;
        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| "VelaAdbAgent missing stdout".to_string())?;

        let mut reader = BufReader::new(stdout);
        let mut first_line = String::new();
        let read_res = match tokio::time::timeout(
            Duration::from_millis(6000),
            reader.read_line(&mut first_line),
        )
        .await
        {
            Ok(Ok(n)) => n,
            Ok(Err(e)) => {
                let _ = child.kill().await;
                return Err(format!("VelaAdbAgent read failed: {e}"));
            }
            Err(_) => {
                let _ = child.kill().await;
                return Err("VelaAdbAgent startup timed out".to_string());
            }
        };

        if read_res == 0 {
            let _ = child.kill().await;
            return Err("VelaAdbAgent exited before ready".to_string());
        }

        let ready: AgentReadyLine = serde_json::from_str(first_line.trim()).map_err(|_| {
            format!(
                "Unexpected VelaAdbAgent handshake: {}",
                first_line.trim().chars().take(80).collect::<String>()
            )
        })?;
        if !ready.ready || !ready.input_ready {
            let _ = child.kill().await;
            return Err("VelaAdbAgent input injector unavailable".to_string());
        }

        let width = if ready.width >= 120 { ready.width } else { 1080 };
        let height = if ready.height >= 120 { ready.height } else { 2400 };
        let (tx, mut rx) = mpsc::unbounded_channel::<String>();
        let alive = Arc::new(AtomicBool::new(true));
        let alive_w = alive.clone();

        tokio::spawn(async move {
            let mut stdin = stdin;
            let mut batch = String::with_capacity(256);
            while let Some(line) = rx.recv().await {
                batch.clear();
                let mut quit = line == "QUIT";
                batch.push_str(&line);
                batch.push('\n');
                while !quit && batch.len() < 4096 {
                    match rx.try_recv() {
                        Ok(next_line) => {
                            if next_line == "QUIT" {
                                quit = true;
                            }
                            batch.push_str(&next_line);
                            batch.push('\n');
                        }
                        Err(_) => break,
                    }
                }
                if stdin.write_all(batch.as_bytes()).await.is_err()
                    || stdin.flush().await.is_err()
                {
                    break;
                }
                if quit {
                    break;
                }
            }
            alive_w.store(false, Ordering::SeqCst);
            let _ = child.kill().await;
        });

        // Drain stdout in background so pipe never blocks
        let alive_r = alive.clone();
        tokio::spawn(async move {
            let mut sink = String::new();
            while alive_r.load(Ordering::SeqCst) {
                sink.clear();
                match reader.read_line(&mut sink).await {
                    Ok(0) | Err(_) => break,
                    Ok(_) => {}
                }
            }
            alive_r.store(false, Ordering::SeqCst);
        });

        Ok(Arc::new(Self {
            tx,
            use_agent: true,
            width,
            height,
            input_ready: true,
            power_ready: ready.power_ready,
            uhid_available: ready.uhid_available,
            adb_path: adb_path.to_string(),
            serial: serial.to_string(),
            alive,
            last_down: Mutex::new(None),
        }))
    }

    async fn connect_shell_fallback(adb_path: &str, serial: &str) -> Result<Arc<Self>, String> {
        let (width, height) = query_device_display_size(adb_path, serial).await;
        let mut child = spawn_adb_command(adb_path)
            .args(["-s", serial, "shell"])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("Failed to spawn adb shell control fallback: {e}"))?;

        let stdin = child
            .stdin
            .take()
            .ok_or_else(|| "adb shell missing stdin".to_string())?;
        let (tx, mut rx) = mpsc::unbounded_channel::<String>();
        let alive = Arc::new(AtomicBool::new(true));
        let alive_w = alive.clone();

        tokio::spawn(async move {
            let mut stdin = stdin;
            while let Some(line) = rx.recv().await {
                if line == "QUIT" {
                    let _ = stdin.write_all(b"exit\n").await;
                    let _ = stdin.flush().await;
                    break;
                }
                if stdin.write_all(line.as_bytes()).await.is_err()
                    || stdin.write_all(b"\n").await.is_err()
                    || stdin.flush().await.is_err()
                {
                    break;
                }
            }
            alive_w.store(false, Ordering::SeqCst);
            let _ = child.kill().await;
        });

        Ok(Arc::new(Self {
            tx,
            use_agent: false,
            width,
            height,
            input_ready: true,
            power_ready: false,
            uhid_available: false,
            adb_path: adb_path.to_string(),
            serial: serial.to_string(),
            alive,
            last_down: Mutex::new(None),
        }))
    }

    pub fn is_alive(&self) -> bool {
        self.alive.load(Ordering::SeqCst)
    }

    pub fn move_cursor(&self, x: f32, y: f32, buttons: u8) {
        if !self.is_alive() {
            return;
        }
        let cx = x.clamp(0.0, self.width.saturating_sub(1) as f32);
        let cy = y.clamp(0.0, self.height.saturating_sub(1) as f32);
        if self.use_agent {
            let _ = self.tx.send(format!("MOVE {cx:.1} {cy:.1} {buttons}"));
        }
    }

    pub fn mouse_down(&self, x: f32, y: f32, button: u8) {
        if !self.is_alive() {
            return;
        }
        let cx = x.clamp(0.0, self.width.saturating_sub(1) as f32);
        let cy = y.clamp(0.0, self.height.saturating_sub(1) as f32);
        if self.use_agent {
            let _ = self.tx.send(format!("DOWN {cx:.1} {cy:.1} {button}"));
        } else if button == 2 {
            let _ = self.tx.send("input keyevent 4".to_string());
        } else if button == 4 {
            let _ = self.tx.send("input keyevent 3".to_string());
        } else if let Ok(mut g) = self.last_down.lock() {
            *g = Some((cx, cy));
        }
    }

    pub fn mouse_up(&self, x: f32, y: f32, button: u8) {
        if !self.is_alive() {
            return;
        }
        let cx = x.clamp(0.0, self.width.saturating_sub(1) as f32);
        let cy = y.clamp(0.0, self.height.saturating_sub(1) as f32);
        if self.use_agent {
            let _ = self.tx.send(format!("UP {cx:.1} {cy:.1} {button}"));
        } else if button == 1 {
            let down_pos = self.last_down.lock().ok().and_then(|mut g| g.take());
            if let Some((dx0, dy0)) = down_pos {
                let dist = ((cx - dx0).powi(2) + (cy - dy0).powi(2)).sqrt();
                if dist < 14.0 {
                    let _ = self
                        .tx
                        .send(format!("input tap {} {}", cx.round() as i32, cy.round() as i32));
                } else {
                    let _ = self.tx.send(format!(
                        "input swipe {} {} {} {} 120",
                        dx0.round() as i32,
                        dy0.round() as i32,
                        cx.round() as i32,
                        cy.round() as i32
                    ));
                }
            } else {
                let _ = self
                    .tx
                    .send(format!("input tap {} {}", cx.round() as i32, cy.round() as i32));
            }
        }
    }

    pub fn scroll(&self, x: f32, y: f32, h_scroll: f32, v_scroll: f32) {
        if !self.is_alive() {
            return;
        }
        let cx = x.clamp(0.0, self.width.saturating_sub(1) as f32);
        let cy = y.clamp(0.0, self.height.saturating_sub(1) as f32);
        if self.use_agent {
            let _ = self
                .tx
                .send(format!("SCROLL {cx:.1} {cy:.1} {h_scroll:.2} {v_scroll:.2}"));
        } else if v_scroll.abs() > 0.05 {
            let dy = (v_scroll * 160.0).clamp(-420.0, 420.0);
            let y2 = (cy + dy).clamp(20.0, (self.height.saturating_sub(20)) as f32);
            let _ = self.tx.send(format!(
                "input swipe {} {} {} {} 80",
                cx.round() as i32,
                cy.round() as i32,
                cx.round() as i32,
                y2.round() as i32
            ));
        }
    }

    pub fn key_event(&self, android_keycode: i32, meta_state: i32, action: u8) {
        if !self.is_alive() || android_keycode <= 0 {
            return;
        }
        if self.use_agent {
            let _ = self
                .tx
                .send(format!("KEY {android_keycode} {meta_state} {action}"));
        } else if action != 1 {
            let _ = self.tx.send(format!("input keyevent {android_keycode}"));
        }
    }

    pub fn send_text(&self, text: &str) {
        if !self.is_alive() || text.is_empty() {
            return;
        }
        if self.use_agent {
            let b64 = base64::engine::general_purpose::STANDARD.encode(text.as_bytes());
            let _ = self.tx.send(format!("TEXT {b64}"));
        } else {
            let escaped = escape_adb_input_text(text);
            if !escaped.is_empty() {
                let _ = self.tx.send(format!("input text '{escaped}'"));
            }
        }
    }

    pub fn set_screen_power(&self, on: bool) {
        if !self.is_alive() {
            return;
        }
        if self.use_agent && self.power_ready {
            let _ = self.tx.send(format!("SCREEN {}", if on { 1 } else { 0 }));
        } else {
            // Safe non-root fallback: dim backlight to minimum or restore mid-brightness.
            // Use spawn_bg because set_screen_power is invoked from sync Tauri commands and WindowEvent callbacks.
            let adb = self.adb_path.clone();
            let serial = self.serial.clone();
            crate::core::spawn_bg(async move {
                let brightness = if on { "128" } else { "0" };
                let _ = spawn_adb_command(&adb)
                    .args([
                        "-s",
                        &serial,
                        "shell",
                        "settings",
                        "put",
                        "system",
                        "screen_brightness",
                        brightness,
                    ])
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status()
                    .await;
            });
        }
    }

    pub fn wake(&self) {
        if !self.is_alive() {
            return;
        }
        if self.use_agent {
            let _ = self.tx.send("WAKE".to_string());
        } else {
            let _ = self.tx.send("input keyevent 224".to_string());
        }
    }

    pub fn uhid_open(&self) {
        if self.is_alive() && self.use_agent && self.uhid_available {
            let _ = self.tx.send("UHID_OPEN".to_string());
        }
    }

    pub fn uhid_move(&self, buttons: u8, dx: i32, dy: i32, wheel: i32) {
        if self.is_alive() && self.use_agent && self.uhid_available {
            let _ = self
                .tx
                .send(format!("UHID_MOVE {} {} {} {}", buttons & 0x07, dx, dy, wheel));
        }
    }

    pub fn uhid_close(&self) {
        if self.is_alive() && self.use_agent && self.uhid_available {
            let _ = self.tx.send("UHID_CLOSE".to_string());
        }
    }

    pub fn shutdown(&self) {
        self.alive.store(false, Ordering::SeqCst);
        let _ = self.tx.send("QUIT".to_string());
    }
}

pub fn escape_adb_input_text(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for ch in text.chars() {
        match ch {
            ' ' => out.push_str("%s"),
            '\'' | '"' | '\\' | '`' | '$' | ';' | '&' | '|' | '<' | '>' | '(' | ')' | '\n' | '\r' => {}
            c if c.is_ascii_graphic() => out.push(c),
            _ => {}
        }
    }
    out
}

// ---------------------------------------------------------
// Phone Mirror Manager (10.4, Zero Idle Overhead)
// ---------------------------------------------------------

struct ActiveMirrorSession {
    stop_notify: Arc<Notify>,
    control: Arc<AdbControlBridge>,
    screen_off: AtomicBool,
}

pub struct PhoneMirrorManager {
    snapshot: RwLock<PhoneMirrorSnapshot>,
    active: Mutex<Option<Arc<ActiveMirrorSession>>>,
    session_gen: AtomicU64,
    on_change: Arc<dyn Fn(PhoneMirrorSnapshot) + Send + Sync>,
}

impl PhoneMirrorManager {
    pub fn new<F>(on_change: F) -> Arc<Self>
    where
        F: Fn(PhoneMirrorSnapshot) + Send + Sync + 'static,
    {
        Arc::new(Self {
            snapshot: RwLock::new(PhoneMirrorSnapshot::default()),
            active: Mutex::new(None),
            session_gen: AtomicU64::new(0),
            on_change: Arc::new(on_change),
        })
    }

    pub fn snapshot(&self) -> PhoneMirrorSnapshot {
        self.snapshot.read().unwrap().clone()
    }

    fn publish(&self, snap: PhoneMirrorSnapshot) {
        *self.snapshot.write().unwrap() = snap.clone();
        (self.on_change)(snap);
    }

    pub async fn start_session(
        self: &Arc<Self>,
        opts: PhoneMirrorStartOptions,
        connected_adb_serials: Vec<String>,
    ) -> Result<PhoneMirrorSnapshot, String> {
        // Stop any previous session cleanly
        self.stop_session();

        let adb_path = find_adb_binary()
            .ok_or_else(|| "ADB binary not found. Enable Wireless ADB in Settings first.".to_string())?;

        let serial = opts
            .serial
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .or_else(|| connected_adb_serials.into_iter().next())
            .ok_or_else(|| {
                "No connected Wireless ADB phone. Connect Wireless ADB in Settings first."
                    .to_string()
            })?;

        let max_size = opts.max_size.unwrap_or(1280).clamp(360, 2160);
        let bitrate_mbps = opts.bitrate_mbps.unwrap_or(8).clamp(2, 20);
        let fps = opts.fps.unwrap_or(60).clamp(24, 90);
        let codec_str = match opts.codec.as_deref().map(|s| s.to_ascii_lowercase()).as_deref() {
            Some("h265") | Some("hevc") => "h265".to_string(),
            _ => "h264".to_string(),
        };
        let screen_off = opts.screen_off.unwrap_or(false);
        let gen = self.session_gen.fetch_add(1, Ordering::SeqCst) + 1;

        self.publish(PhoneMirrorSnapshot {
            active: true,
            status: "starting".to_string(),
            serial: Some(serial.clone()),
            device_name: opts.device_name.clone(),
            codec: codec_str.clone(),
            engine: "none".to_string(),
            width: 1080,
            height: 2400,
            video_width: 0,
            video_height: 0,
            fps,
            bitrate_mbps,
            max_size,
            screen_off,
            stream_url: None,
            frame_fallback_url: None,
            input_ready: false,
            power_control_ready: false,
            last_error: None,
        });

        let control = match AdbControlBridge::connect(&adb_path, &serial).await {
            Ok(c) => c,
            Err(e) => {
                let err_snap = PhoneMirrorSnapshot {
                    active: false,
                    status: "error".to_string(),
                    last_error: Some(e.clone()),
                    ..Default::default()
                };
                self.publish(err_snap);
                return Err(e);
            }
        };

        // Wake screen so SurfaceFlinger renders immediately
        control.wake();
        if screen_off {
            control.set_screen_power(false);
        }

        // Ephemeral loopback server (127.0.0.1:0) authenticated with random 128-bit token
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| format!("Failed to bind local mirror stream: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Failed to query mirror port: {e}"))?
            .port();
        let mut token_bytes = [0u8; 16];
        rand::thread_rng().fill_bytes(&mut token_bytes);
        let token = hex::encode(token_bytes);
        let stream_url = format!("http://127.0.0.1:{port}/stream?token={token}");
        let frame_fallback_url = format!("http://127.0.0.1:{port}/frame.png?token={token}");

        let (frame_tx, _) = broadcast::channel::<Arc<Vec<u8>>>(64);
        let latest_config = Arc::new(RwLock::new(None::<Arc<Vec<u8>>>));
        let stop_notify = Arc::new(Notify::new());

        let session = Arc::new(ActiveMirrorSession {
            stop_notify: stop_notify.clone(),
            control: control.clone(),
            screen_off: AtomicBool::new(screen_off),
        });
        *self.active.lock().unwrap() = Some(session.clone());

        let (vid_w, vid_h) = compute_mirror_video_size(control.width, control.height, max_size);
        let initial_snap = PhoneMirrorSnapshot {
            active: true,
            status: "streaming".to_string(),
            serial: Some(serial.clone()),
            device_name: opts.device_name,
            codec: codec_str.clone(),
            engine: "mediacodec".to_string(),
            width: control.width,
            height: control.height,
            video_width: vid_w as u32,
            video_height: vid_h as u32,
            fps,
            bitrate_mbps,
            max_size,
            screen_off,
            stream_url: Some(stream_url),
            frame_fallback_url: Some(frame_fallback_url),
            input_ready: control.input_ready,
            power_control_ready: control.power_ready,
            last_error: None,
        };
        self.publish(initial_snap.clone());

        // Spawn ephemeral loopback HTTP streamer
        let srv_stop = stop_notify.clone();
        let srv_tx = frame_tx.clone();
        let srv_cfg = latest_config.clone();
        let srv_token = token.clone();
        let srv_adb = adb_path.clone();
        let srv_serial = serial.clone();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = srv_stop.notified() => break,
                    accept_res = listener.accept() => {
                        let Ok((socket, _)) = accept_res else { break; };
                        let tok = srv_token.clone();
                        let tx = srv_tx.clone();
                        let cfg = srv_cfg.clone();
                        let stop = srv_stop.clone();
                        let adb = srv_adb.clone();
                        let ser = srv_serial.clone();
                        tokio::spawn(async move {
                            handle_loopback_mirror_client(socket, tok, tx, cfg, stop, adb, ser).await;
                        });
                    }
                }
            }
        });

        // Spawn hardware MediaCodec video pipeline (with automatic screenrecord fallback)
        let mgr = self.clone();
        tokio::spawn(async move {
            mgr.run_video_pipeline(
                gen,
                adb_path,
                serial,
                vid_w,
                vid_h,
                max_size,
                bitrate_mbps,
                fps,
                codec_str,
                frame_tx,
                latest_config,
                stop_notify,
            )
            .await;
        });

        Ok(initial_snap)
    }

    #[allow(clippy::too_many_arguments)]
    async fn run_video_pipeline(
        self: &Arc<Self>,
        gen: u64,
        adb_path: String,
        serial: String,
        vid_w: u16,
        vid_h: u16,
        max_size: u16,
        bitrate_mbps: u8,
        fps: u16,
        codec_str: String,
        frame_tx: broadcast::Sender<Arc<Vec<u8>>>,
        latest_config: Arc<RwLock<Option<Arc<Vec<u8>>>>>,
        stop_notify: Arc<Notify>,
    ) {
        let bitrate = (bitrate_mbps as u32) * 1_000_000;
        let mut mediacodec_worked = false;

        // Engine A: VelaAdbAgent --video (Hardware MediaCodec H.264/H.265)
        if let Some(apk_path) = resolve_vela_apk_path(&adb_path, &serial).await {
            let shell_cmd = format!(
                "CLASSPATH={apk_path} app_process / com.veladrop.app.mirror.VelaAdbAgent --video --max-size {max_size} --bitrate {bitrate} --fps {fps} --codec {codec_str}"
            );
            if let Ok(mut child) = spawn_adb_command(&adb_path)
                .args(["-s", &serial, "exec-out", &shell_cmd])
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .spawn()
            {
                if let Some(mut stdout) = child.stdout.take() {
                    let mut hdr_buf = [0u8; VLM1_HEADER_SIZE];
                    loop {
                        let read_hdr = tokio::select! {
                            _ = stop_notify.notified() => {
                                let _ = child.kill().await;
                                return;
                            }
                            r = stdout.read_exact(&mut hdr_buf) => r,
                        };
                        if read_hdr.is_err() {
                            break;
                        }
                        let Ok(hdr) = decode_vlm1_header(&hdr_buf) else {
                            break;
                        };
                        let mut payload = vec![0u8; hdr.payload_len as usize];
                        let read_body = tokio::select! {
                            _ = stop_notify.notified() => {
                                let _ = child.kill().await;
                                return;
                            }
                            r = stdout.read_exact(&mut payload) => r,
                        };
                        if read_body.is_err() {
                            break;
                        }
                        mediacodec_worked = true;
                        let packet = Arc::new(encode_vlm1_packet(&hdr, &payload));
                        if (hdr.flags & FLAG_CONFIG) != 0 {
                            *latest_config.write().unwrap() = Some(packet.clone());
                        }
                        let _ = frame_tx.send(packet);
                    }
                }
                let _ = child.kill().await;
            }
        }

        // If stopped intentionally, exit quietly
        if self.session_gen.load(Ordering::SeqCst) != gen {
            return;
        }

        // Engine B: Automatic fallback to Android system `screenrecord --output-format=h264`
        if !mediacodec_worked {
            {
                let mut snap = self.snapshot.read().unwrap().clone();
                if snap.active && self.session_gen.load(Ordering::SeqCst) == gen {
                    snap.engine = "screenrecord".to_string();
                    snap.codec = "h264".to_string();
                    self.publish(snap);
                }
            }
            let size_arg = format!("{vid_w}x{vid_h}");
            let br_arg = bitrate.to_string();
            let mut pts_us: u64 = 0;

            while self.session_gen.load(Ordering::SeqCst) == gen {
                let mut child = match spawn_adb_command(&adb_path)
                    .args([
                        "-s",
                        &serial,
                        "exec-out",
                        "screenrecord",
                        "--output-format=h264",
                        "--bit-rate",
                        &br_arg,
                        "--size",
                        &size_arg,
                        "-",
                    ])
                    .stdin(Stdio::null())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .spawn()
                {
                    Ok(c) => c,
                    Err(e) => {
                        let mut snap = self.snapshot.read().unwrap().clone();
                        snap.status = "error".to_string();
                        snap.last_error = Some(format!("Failed to launch screenrecord: {e}"));
                        self.publish(snap);
                        return;
                    }
                };

                let mut parser = AnnexBStreamParser::new();
                let mut chunk = [0u8; 32 * 1024];
                let mut emitted_any = false;
                if let Some(mut stdout) = child.stdout.take() {
                    loop {
                        let read_res = tokio::select! {
                            _ = stop_notify.notified() => {
                                let _ = child.kill().await;
                                return;
                            }
                            r = stdout.read(&mut chunk) => r,
                        };
                        match read_res {
                            Ok(0) | Err(_) => break,
                            Ok(n) => {
                                for unit in parser.push(&chunk[..n]) {
                                    emitted_any = true;
                                    let hdr = Vlm1Header {
                                        codec: CODEC_H264,
                                        flags: unit.flags,
                                        width: vid_w,
                                        height: vid_h,
                                        pts_us,
                                        payload_len: unit.data.len() as u32,
                                    };
                                    pts_us = pts_us.saturating_add(16_666);
                                    let pkt = Arc::new(encode_vlm1_packet(&hdr, &unit.data));
                                    if (hdr.flags & FLAG_CONFIG) != 0 {
                                        *latest_config.write().unwrap() = Some(pkt.clone());
                                    }
                                    let _ = frame_tx.send(pkt);
                                }
                            }
                        }
                    }
                }
                let _ = child.kill().await;
                if !emitted_any {
                    // Avoid tight restart loop if device refuses screenrecord
                    tokio::select! {
                        _ = stop_notify.notified() => return,
                        _ = tokio::time::sleep(Duration::from_millis(900)) => {}
                    }
                }
            }
        }
    }

    pub fn stop_session(&self) -> PhoneMirrorSnapshot {
        self.session_gen.fetch_add(1, Ordering::SeqCst);
        if let Some(sess) = self.active.lock().unwrap().take() {
            if sess.screen_off.swap(false, Ordering::SeqCst) {
                sess.control.set_screen_power(true);
            }
            sess.control.shutdown();
            sess.stop_notify.notify_waiters();
        }
        let idle = PhoneMirrorSnapshot::default();
        self.publish(idle.clone());
        idle
    }

    pub fn set_screen_off(&self, off: bool) -> Result<PhoneMirrorSnapshot, String> {
        let sess = self
            .active
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| "Phone Mirror session is not active".to_string())?;
        sess.screen_off.store(off, Ordering::SeqCst);
        sess.control.set_screen_power(!off);
        let mut snap = self.snapshot.read().unwrap().clone();
        snap.screen_off = off;
        self.publish(snap.clone());
        Ok(snap)
    }

    pub fn handle_input(&self, ev: MirrorInputEvent) -> bool {
        let Some(sess) = self.active.lock().unwrap().clone() else {
            return false;
        };
        let ctrl = &sess.control;
        match ev.kind.as_str() {
            "move" => {
                let x = ev.x * (ctrl.width as f32);
                let y = ev.y * (ctrl.height as f32);
                ctrl.move_cursor(x, y, ev.buttons);
                true
            }
            "down" => {
                let x = ev.x * (ctrl.width as f32);
                let y = ev.y * (ctrl.height as f32);
                ctrl.mouse_down(x, y, ev.button.max(1));
                true
            }
            "up" => {
                let x = ev.x * (ctrl.width as f32);
                let y = ev.y * (ctrl.height as f32);
                ctrl.mouse_up(x, y, ev.button.max(1));
                true
            }
            "scroll" => {
                let x = ev.x * (ctrl.width as f32);
                let y = ev.y * (ctrl.height as f32);
                ctrl.scroll(x, y, ev.dx, ev.dy);
                true
            }
            "key" => {
                if let Some(kc) = dom_key_to_android_keycode(ev.code.as_deref(), ev.key.as_deref()) {
                    let meta = build_android_meta_state(ev.ctrl, ev.alt, ev.shift);
                    let action = match ev.key_action.as_deref() {
                        Some("down") => 0,
                        Some("up") => 1,
                        _ => 2,
                    };
                    ctrl.key_event(kc, meta, action);
                    true
                } else {
                    false
                }
            }
            "text" => {
                if let Some(t) = ev.text.as_deref() {
                    ctrl.send_text(t);
                    true
                } else {
                    false
                }
            }
            "nav" => {
                if let Some(nav) = ev.nav.as_deref() {
                    if let Some(kc) = nav_action_to_android_keycode(nav) {
                        ctrl.key_event(kc, 0, 2);
                        return true;
                    }
                }
                false
            }
            _ => false,
        }
    }
}

async fn handle_loopback_mirror_client(
    mut socket: tokio::net::TcpStream,
    expected_token: String,
    frame_tx: broadcast::Sender<Arc<Vec<u8>>>,
    latest_config: Arc<RwLock<Option<Arc<Vec<u8>>>>>,
    stop_notify: Arc<Notify>,
    adb_path: String,
    serial: String,
) {
    let mut req_buf = [0u8; 2048];
    let Ok(Ok(n)) = tokio::time::timeout(Duration::from_millis(1500), socket.read(&mut req_buf)).await
    else {
        return;
    };
    if n == 0 {
        return;
    }
    let req_str = String::from_utf8_lossy(&req_buf[..n]);
    let first_line = req_str.lines().next().unwrap_or("");
    let path = first_line.split_whitespace().nth(1).unwrap_or("");

    let expected_q = format!("token={expected_token}");
    if !path.contains(&expected_q) {
        let _ = socket
            .write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    // PNG fallback for webviews without WebCodecs VideoDecoder (e.g. older Linux WebKitGTK)
    if path.starts_with("/frame.png") {
        let out = tokio::time::timeout(
            Duration::from_millis(2500),
            spawn_adb_command(&adb_path)
                .args(["-s", &serial, "exec-out", "screencap", "-p"])
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .output(),
        )
        .await;
        if let Ok(Ok(o)) = out {
            if o.status.success() && !o.stdout.is_empty() {
                let hdr = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
                    o.stdout.len()
                );
                let _ = socket.write_all(hdr.as_bytes()).await;
                let _ = socket.write_all(&o.stdout).await;
                return;
            }
        }
        let _ = socket
            .write_all(b"HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    if !path.starts_with("/stream") {
        let _ = socket
            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .await;
        return;
    }

    let resp_hdr = concat!(
        "HTTP/1.1 200 OK\r\n",
        "Content-Type: application/octet-stream\r\n",
        "Cache-Control: no-store\r\n",
        "Access-Control-Allow-Origin: *\r\n",
        "Connection: close\r\n\r\n"
    );
    if socket.write_all(resp_hdr.as_bytes()).await.is_err() {
        return;
    }

    let mut rx = frame_tx.subscribe();
    let initial_cfg = latest_config.read().unwrap().clone();
    if let Some(cfg) = initial_cfg {
        if socket.write_all(&cfg).await.is_err() {
            return;
        }
    }

    loop {
        tokio::select! {
            _ = stop_notify.notified() => break,
            recv = rx.recv() => {
                match recv {
                    Ok(pkt) => {
                        if socket.write_all(&pkt).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Lagged(_)) => continue,
                    Err(broadcast::error::RecvError::Closed) => break,
                }
            }
        }
    }
}
