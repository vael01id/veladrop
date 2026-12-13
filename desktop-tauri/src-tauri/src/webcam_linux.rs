//! Linux Live Virtual Webcam backend (Phase 3A - 10.2b):
//! - Detects `v4l2loopback` virtual camera device under `/sys/class/video4linux/video*/name`.
//! - Decodes incoming H.264 stream with VAAPI GPU acceleration (automatic CPU fallback) via on-demand
//!   `ffmpeg` process piped into `/dev/videoN` (0 MB when idle, killed cleanly on stop).

#![cfg(target_os = "linux")]

use std::fs;
use std::io::Write;
use std::path::Path;
use std::process::{Child, ChildStdin, Command, Stdio};

pub fn find_v4l2loopback_device() -> Option<String> {
    let entries = fs::read_dir("/sys/class/video4linux").ok()?;
    let mut fallback: Option<String> = None;
    for entry in entries.flatten() {
        let name_str = entry.file_name().to_string_lossy().to_string();
        if !name_str.starts_with("video") {
            continue;
        }
        let label = fs::read_to_string(entry.path().join("name"))
            .unwrap_or_default()
            .trim()
            .to_ascii_lowercase();
        let dev_path = format!("/dev/{name_str}");
        if !Path::new(&dev_path).exists() {
            continue;
        }
        if label.contains("vela") {
            return Some(dev_path);
        }
        if label.contains("v4l2loopback") || label.contains("dummy") || label.contains("virtual") {
            if fallback.is_none() {
                fallback = Some(dev_path);
            }
        }
    }
    fallback
}

fn has_ffmpeg() -> bool {
    Command::new("ffmpeg")
        .arg("-version")
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

pub fn driver_status() -> (String, bool, Option<String>) {
    let dev = find_v4l2loopback_device();
    let ffmpeg_ok = has_ffmpeg();
    match (dev, ffmpeg_ok) {
        (Some(path), true) => (
            "v4l2loopback".to_string(),
            true,
            Some(format!("v4l2loopback ready at {path}")),
        ),
        (Some(path), false) => (
            "v4l2loopback".to_string(),
            false,
            Some(format!(
                "v4l2loopback found at {path}, install ffmpeg for VAAPI decode"
            )),
        ),
        (None, _) => (
            "v4l2loopback".to_string(),
            false,
            Some(
                "Load v4l2loopback: sudo modprobe v4l2loopback video_nr=10 card_label=\"Vela Camera\" exclusive_caps=1"
                    .to_string(),
            ),
        ),
    }
}

pub fn register_virtual_camera() -> Result<String, String> {
    if let Some(dev) = find_v4l2loopback_device() {
        return Ok(format!("v4l2loopback active at {dev}"));
    }
    let status = Command::new("pkexec")
        .args([
            "modprobe",
            "v4l2loopback",
            "video_nr=10",
            "card_label=Vela Camera",
            "exclusive_caps=1",
        ])
        .status()
        .map_err(|e| format!("Failed to invoke pkexec modprobe: {e}"))?;
    if status.success() {
        if let Some(dev) = find_v4l2loopback_device() {
            return Ok(format!("v4l2loopback loaded at {dev}"));
        }
    }
    Err("Run: sudo modprobe v4l2loopback video_nr=10 card_label=\"Vela Camera\" exclusive_caps=1".to_string())
}

pub fn unregister_virtual_camera() -> Result<String, String> {
    let _ = Command::new("pkexec")
        .args(["modprobe", "-r", "v4l2loopback"])
        .status();
    Ok("v4l2loopback unload requested".to_string())
}

pub struct LinuxWebcamSink {
    child: Child,
    stdin: Option<ChildStdin>,
    hw_decode: bool,
    device: String,
    width: u16,
    height: u16,
    fps: u16,
    active_rotation: u16,
    active_mirror: bool,
}

impl LinuxWebcamSink {
    pub fn open(width: u16, height: u16, fps: u16) -> Result<Self, String> {
        let device = find_v4l2loopback_device().ok_or_else(|| {
            "No v4l2loopback device found. Run: sudo modprobe v4l2loopback video_nr=10 card_label=\"Vela Camera\" exclusive_caps=1"
                .to_string()
        })?;
        let use_vaapi = Path::new("/dev/dri/renderD128").exists();
        Self::spawn_pipeline(device, width, height, fps, 0, false, use_vaapi)
    }

    fn spawn_pipeline(
        device: String,
        width: u16,
        height: u16,
        fps: u16,
        rotation: u16,
        mirror_h: bool,
        use_vaapi: bool,
    ) -> Result<Self, String> {
        let mut cmd = Command::new("ffmpeg");
        cmd.args(["-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay"]);
        if use_vaapi {
            cmd.args(["-hwaccel", "vaapi", "-vaapi_device", "/dev/dri/renderD128"]);
        }
        cmd.args(["-f", "h264", "-i", "pipe:0"]);

        let mut vf_parts: Vec<String> = Vec::new();
        match rotation % 360 {
            90 => vf_parts.push("transpose=1".to_string()),
            180 => vf_parts.push("transpose=1,transpose=1".to_string()),
            270 => vf_parts.push("transpose=2".to_string()),
            _ => {}
        }
        if mirror_h {
            vf_parts.push("hflip".to_string());
        }
        vf_parts.push(format!(
            "scale={w}:{h}:force_original_aspect_ratio=decrease,pad={w}:{h}:(ow-iw)/2:(oh-ih)/2:color=#101010,format=yuv420p",
            w = width,
            h = height
        ));
        cmd.args(["-vf", &vf_parts.join(",")]);
        cmd.args([
            "-r",
            &fps.to_string(),
            "-f",
            "v4l2",
            "-pix_fmt",
            "yuv420p",
            &device,
        ]);
        cmd.stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null());

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Failed to spawn ffmpeg v4l2loopback pipeline: {e}"))?;
        let stdin = child.stdin.take();
        Ok(Self {
            child,
            stdin,
            hw_decode: use_vaapi,
            device,
            width,
            height,
            fps,
            active_rotation: rotation % 360,
            active_mirror: mirror_h,
        })
    }

    pub fn is_hw_decode(&self) -> bool {
        self.hw_decode
    }

    pub fn reconfigure(&mut self, width: u16, height: u16, fps: u16) -> Result<(), String> {
        let w = width.clamp(320, 1920) & !1;
        let h = height.clamp(240, 1080) & !1;
        let f = fps.clamp(15, 60);
        self.kill_child();
        let restarted = Self::spawn_pipeline(
            self.device.clone(),
            w,
            h,
            f,
            self.active_rotation,
            self.active_mirror,
            self.hw_decode,
        )?;
        *self = restarted;
        Ok(())
    }

    pub fn push_h264(
        &mut self,
        annex_b: &[u8],
        _pts_us: u64,
        rotation: u16,
        is_front: bool,
        _is_config: bool,
    ) -> Result<u32, String> {
        let norm_rot = rotation % 360;
        if norm_rot != self.active_rotation || is_front != self.active_mirror {
            self.kill_child();
            if let Ok(restarted) = Self::spawn_pipeline(
                self.device.clone(),
                self.width,
                self.height,
                self.fps,
                norm_rot,
                is_front,
                self.hw_decode,
            ) {
                *self = restarted;
            }
        }
        if let Some(ref mut stdin) = self.stdin {
            if stdin.write_all(annex_b).is_err() {
                if self.hw_decode {
                    // Fallback to software decode if VAAPI driver rejects stream
                    self.kill_child();
                    if let Ok(sw) = Self::spawn_pipeline(
                        self.device.clone(),
                        self.width,
                        self.height,
                        self.fps,
                        self.active_rotation,
                        self.active_mirror,
                        false,
                    ) {
                        *self = sw;
                        if let Some(ref mut s) = self.stdin {
                            let _ = s.write_all(annex_b);
                        }
                    }
                }
                return Ok(0);
            }
            let _ = stdin.flush();
            return Ok(1);
        }
        Ok(0)
    }

    fn kill_child(&mut self) {
        self.stdin.take();
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

impl Drop for LinuxWebcamSink {
    fn drop(&mut self) {
        self.kill_child();
    }
}
