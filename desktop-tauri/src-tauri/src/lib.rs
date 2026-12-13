pub mod ble;
#[cfg(feature = "tauri-ui")]
pub mod commands;
pub mod config;
pub mod continuity;
pub mod core;
pub mod discovery;
#[cfg(all(target_os = "linux", feature = "linux-daemon"))]
pub mod linux_daemon;
#[cfg(target_os = "linux")]
pub mod linux_ipc;
#[cfg(target_os = "linux")]
pub mod linux_native;
pub mod mime;
pub mod phone_mirror;
pub mod prober;
pub mod protocol;
pub mod receiver;
pub mod remote_desktop;
#[cfg(target_os = "linux")]
pub mod remote_desktop_linux;
#[cfg(target_os = "windows")]
pub mod remote_desktop_win;
pub mod sender;
pub mod state;
pub mod tab_handoff;
pub mod tls;
pub mod universal_control;
pub mod updater;
pub mod webcam;
#[cfg(target_os = "linux")]
pub mod webcam_linux;
#[cfg(target_os = "windows")]
pub mod webcam_win;
pub mod webdrop;
pub mod win32_native;
pub mod wireless_adb;

#[cfg(test)]
mod tests;

#[cfg(feature = "tauri-ui")]
use crate::commands::*;
#[cfg(feature = "tauri-ui")]
use crate::core::VelaCore;
#[cfg(feature = "tauri-ui")]
use crate::protocol::OverlayMode;
#[cfg(feature = "tauri-ui")]
use std::sync::Arc;
#[cfg(feature = "tauri-ui")]
use tauri::Manager;
#[cfg(feature = "tauri-ui")]
use tauri_plugin_global_shortcut::{Code, Modifiers, ShortcutState};

#[cfg(feature = "tauri-ui")]
pub fn run() {
    crate::tls::init_crypto_provider();
    let (core, event_rx) = VelaCore::initialize();
    let event_rx_slot = std::sync::Mutex::new(Some(event_rx));

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            if let Some(core) = app.try_state::<Arc<VelaCore>>() {
                core.show_popover();
            }
        }))
        .plugin(tauri_plugin_dialog::init())
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(|app, shortcut, event| {
                    if event.state() != ShortcutState::Pressed {
                        return;
                    }
                    let Some(core) = app.try_state::<Arc<VelaCore>>() else {
                        return;
                    };
                    if shortcut.key == Code::Escape {
                        core.close_portal();
                    } else if shortcut.key == Code::KeyB
                        && shortcut.mods.contains(Modifiers::SHIFT)
                        && (shortcut.mods.contains(Modifiers::CONTROL)
                            || shortcut.mods.contains(Modifiers::SUPER))
                    {
                        let is_portal =
                            core.state.read().unwrap().overlay_mode == OverlayMode::Portal;
                        if is_portal {
                            core.close_portal();
                        } else {
                            core.open_portal(false);
                        }
                    }
                })
                .build(),
        )
        .manage(core.clone())
        .invoke_handler(tauri::generate_handler![
            vela_get_state,
            vela_overlay_ignore_mouse,
            vela_set_interactive_rects,
            vela_confirm_file_drag,
            vela_close_portal,
            vela_open_portal,
            vela_begin_incoming_close,
            vela_dismiss_capsule,
            vela_get_cached_drag_paths,
            vela_portal_drop,
            vela_send_files,
            vela_pick_and_send_files,
            vela_pick_and_send_folder,
            vela_skip_incoming_batch_item,
            vela_cancel_incoming_batch,
            vela_cancel_incoming_single,
            vela_skip_outgoing_batch_item,
            vela_cancel_outgoing_batch,
            vela_cancel_outgoing_single,
            vela_send_clipboard,
            vela_request_pair,
            vela_pair_by_ip,
            vela_respond_pair,
            vela_unpair_device,
            vela_set_active_target,
            vela_refresh_discovery,
            vela_set_auto_clipboard_sync,
            vela_set_auto_open_received,
            vela_set_sort_by_category,
            vela_set_ble_proximity_enabled,
            vela_set_start_on_login,
            vela_set_auto_check_updates,
            vela_set_sound_enabled,
            vela_set_sound_volume,
            vela_set_clipboard_sound_enabled,
            vela_check_for_updates,
            vela_install_update,
            vela_dismiss_update,
            vela_get_clipboard_preview,
            vela_copy_file,
            vela_copy_item,
            vela_open_path,
            vela_open_external_url,
            vela_reveal_in_folder,
            vela_open_drop_folder,
            vela_pick_drop_dir,
            vela_reset_drop_dir,
            vela_start_web_drop,
            vela_stop_web_drop,
            vela_pick_web_drop_files,
            vela_remove_web_drop_file,
            vela_set_guest_mode,
            vela_respond_guest_request,
            vela_pick_and_send_guest_file,
            vela_start_drag,
            vela_hide_popover,
            vela_dismiss_notification,
            vela_reply_notification,
            vela_copy_notification_otp,
            vela_request_continuity_capture,
            vela_set_tab_handoff_enabled,
            vela_regenerate_tab_handoff_token,
            vela_open_tab_handoff,
            vela_dismiss_tab_handoff,
            vela_set_wireless_adb_enabled,
            vela_set_wireless_adb_auto_connect,
            vela_wireless_adb_start_qr,
            vela_wireless_adb_cancel_qr,
            vela_wireless_adb_pair_code,
            vela_wireless_adb_connect,
            vela_wireless_adb_disconnect,
            vela_wireless_adb_scan,
            vela_wireless_adb_grant_secure_settings,
            vela_webcam_start,
            vela_webcam_stop,
            vela_webcam_switch_camera,
            vela_webcam_rotate,
            vela_webcam_toggle_mirror,
            vela_webcam_register_driver,
            vela_webcam_unregister_driver,
            vela_mirror_start,
            vela_mirror_stop,
            vela_mirror_set_screen_off,
            vela_mirror_input,
            vela_set_universal_control_enabled,
            vela_set_universal_control_edge,
            vela_set_universal_control_sensitivity,
            vela_universal_control_engage,
            vela_universal_control_release,
            vela_remote_desktop_stop,
            vela_remote_desktop_set_privacy,
        ])
        .setup(move |app| {
            let core_state = app.state::<Arc<VelaCore>>();
            if let Some(rx) = event_rx_slot.lock().unwrap().take() {
                core_state.start(app.handle().clone(), rx);
            }
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Vela Tauri application")
        .run(|_app_handle, event| {
            if let tauri::RunEvent::ExitRequested { api, code, .. } = event {
                if code.is_none() {
                    api.prevent_exit();
                }
            }
        });
}
