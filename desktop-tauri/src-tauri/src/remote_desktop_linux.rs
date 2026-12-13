//! Linux Remote Desktop backend parity stub (Milestone 11).
//! Keeps Linux CI and daemon builds 100% compile-clean with zero idle overhead.

#![cfg(target_os = "linux")]

use crate::remote_desktop::{
    CaptureControl, OutboundVideoFrame, RemoteInputCommand, RemoteMonitorInfo, StreamProfile,
};
use std::sync::Arc;
use tokio::sync::mpsc;

pub fn backend_info() -> (String, bool) {
    ("linux_pipewire_stub".to_string(), false)
}

pub fn enumerate_monitors() -> Vec<RemoteMonitorInfo> {
    let b = crate::linux_native::primary_monitor_bounds();
    vec![RemoteMonitorInfo {
        index: 0,
        name: "Display 1".to_string(),
        left: b.x,
        top: b.y,
        width: b.width.clamp(320, 7680) as u16,
        height: b.height.clamp(240, 4320) as u16,
        primary: true,
    }]
}

pub fn set_monitor_privacy(_enable: bool) {}

pub fn inject_remote_input(_cmd: &RemoteInputCommand, _monitor: &RemoteMonitorInfo) {}

pub fn run_capture_loop(
    _route: String,
    _monitors: Vec<RemoteMonitorInfo>,
    _initial_profile: StreamProfile,
    _control: Arc<CaptureControl>,
    _frame_tx: mpsc::Sender<OutboundVideoFrame>,
) -> Option<String> {
    Some("Linux PipeWire/X11 Remote Desktop capture is not enabled in this build yet".to_string())
}
