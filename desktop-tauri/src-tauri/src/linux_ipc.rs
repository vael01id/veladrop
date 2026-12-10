//! Pure-Rust newline-delimited JSON IPC protocol between headless `veladrop` daemon
//! and on-demand `veladrop-ui` Tauri/WebKitGTK helper.

use crate::protocol::{DesktopStateSnapshot, InteractiveRect};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

pub fn ipc_socket_path() -> PathBuf {
    if let Ok(custom) = std::env::var("VELADROP_IPC_SOCK") {
        let trimmed = custom.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed);
        }
    }
    if let Ok(dir) = std::env::var("XDG_RUNTIME_DIR") {
        let trimmed = dir.trim();
        if !trimmed.is_empty() {
            if let Ok(flatpak_id) = std::env::var("FLATPAK_ID") {
                let app_id = flatpak_id.trim();
                if !app_id.is_empty() {
                    return PathBuf::from(trimmed)
                        .join("app")
                        .join(app_id)
                        .join("veladrop-ipc.sock");
                }
            }
            return PathBuf::from(trimmed).join("veladrop-ipc.sock");
        }
    }
    let uid = unsafe { libc::geteuid() };
    PathBuf::from(format!("/tmp/veladrop-ipc-{uid}.sock"))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "role", rename_all = "snake_case")]
pub enum ClientHello {
    Cli { action: String },
    Ui,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CliReply {
    pub ok: bool,
    #[serde(default)]
    pub message: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum DaemonToUi {
    State {
        snapshot: DesktopStateSnapshot,
    },
    ShowPopover,
    HidePopover,
    SyncOverlay {
        visible: bool,
        portal: bool,
        full_interactive: bool,
        rects: Vec<InteractiveRect>,
    },
    RpcReply {
        id: u64,
        ok: bool,
        result: serde_json::Value,
        #[serde(default)]
        error: Option<String>,
    },
    Shutdown,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum UiToDaemon {
    Rpc {
        id: u64,
        cmd: String,
        #[serde(default)]
        args: serde_json::Value,
    },
    PopoverClosed,
    OverlayDragEnter {
        paths: Vec<String>,
    },
    OverlayDragDrop {
        paths: Vec<String>,
    },
    OverlayDragLeave,
    SetDialogOpen {
        open: bool,
    },
}
