use crate::core::VelaCore;
use crate::mime::is_image_mime;
use crate::protocol::*;
use crate::win32_native;
use std::path::Path;
use std::sync::Arc;
use tauri::State;
use tauri_plugin_dialog::DialogExt;

#[tauri::command]
pub fn vela_get_state(core: State<'_, Arc<VelaCore>>) -> DesktopStateSnapshot {
    core.get_snapshot()
}

#[tauri::command]
pub fn vela_overlay_ignore_mouse(core: State<'_, Arc<VelaCore>>, ignore: bool) {
    core.set_overlay_ignore_mouse(ignore);
}

#[tauri::command]
pub fn vela_set_interactive_rects(core: State<'_, Arc<VelaCore>>, rects: Vec<InteractiveRect>) {
    core.set_interactive_rects(rects);
}

#[tauri::command]
pub fn vela_confirm_file_drag(core: State<'_, Arc<VelaCore>>) {
    core.confirm_file_drag();
}

#[tauri::command]
pub fn vela_close_portal(core: State<'_, Arc<VelaCore>>) {
    core.close_portal();
}

#[tauri::command]
pub fn vela_open_portal(core: State<'_, Arc<VelaCore>>) {
    core.open_portal(false);
}

#[tauri::command]
pub fn vela_begin_incoming_close(core: State<'_, Arc<VelaCore>>, transfer_id: Option<String>) {
    core.begin_incoming_close(transfer_id.as_deref());
}

#[tauri::command]
pub fn vela_dismiss_capsule(core: State<'_, Arc<VelaCore>>, transfer_id: Option<String>) {
    core.dismiss_capsule(transfer_id.as_deref());
}

#[tauri::command]
pub fn vela_get_cached_drag_paths(core: State<'_, Arc<VelaCore>>) -> Vec<String> {
    core.get_cached_drag_paths()
}

#[tauri::command]
pub fn vela_portal_drop(core: State<'_, Arc<VelaCore>>) {
    core.notify_portal_drop();
}

#[tauri::command]
pub async fn vela_send_files(
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
    file_paths: Vec<String>,
) -> Result<OkResult, String> {
    let Some(target) = core.find_device(&target_id) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    };
    if !target.paired.unwrap_or(false) {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    }
    let valid: Vec<String> = file_paths
        .into_iter()
        .filter(|p| !p.is_empty() && Path::new(p).exists())
        .collect();
    if valid.is_empty() {
        return Ok(OkResult {
            ok: false,
            error: Some("No valid files provided".to_string()),
        });
    }
    if !core.claim_drop_send(&valid) {
        return Ok(OkResult {
            ok: true,
            error: None,
        });
    }
    Ok(core.sender.send_batch(&target, &valid).await)
}

#[tauri::command]
pub async fn vela_pick_and_send_files(
    app: tauri::AppHandle,
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
) -> Result<OkResult, String> {
    let Some(target) = core.find_device(&target_id) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    };
    if !target.paired.unwrap_or(false) {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    }
    core.set_dialog_open(true);
    let title = format!("Send to {}", target.name);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog().file().set_title(title).blocking_pick_files()
    })
    .await
    .ok()
    .flatten();
    core.set_dialog_open(false);

    let Some(paths) = picked else {
        return Ok(OkResult {
            ok: false,
            error: Some("Cancelled".to_string()),
        });
    };
    let strings: Vec<String> = paths
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    if strings.is_empty() {
        return Ok(OkResult {
            ok: false,
            error: Some("Cancelled".to_string()),
        });
    }
    Ok(core.sender.send_batch(&target, &strings).await)
}

#[tauri::command]
pub async fn vela_pick_and_send_folder(
    app: tauri::AppHandle,
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
) -> Result<OkResult, String> {
    let Some(target) = core.find_device(&target_id) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    };
    if !target.paired.unwrap_or(false) {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    }
    core.set_dialog_open(true);
    let title = format!("Send folder to {}", target.name);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog().file().set_title(title).blocking_pick_folders()
    })
    .await
    .ok()
    .flatten();
    core.set_dialog_open(false);

    let Some(paths) = picked else {
        return Ok(OkResult {
            ok: false,
            error: Some("Cancelled".to_string()),
        });
    };
    let strings: Vec<String> = paths
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    if strings.is_empty() {
        return Ok(OkResult {
            ok: false,
            error: Some("Cancelled".to_string()),
        });
    }
    Ok(core.sender.send_batch(&target, &strings).await)
}

#[tauri::command]
pub fn vela_skip_incoming_batch_item(
    core: State<'_, Arc<VelaCore>>,
    batch_id: String,
    transfer_id: String,
) -> OkResult {
    core.skip_incoming_batch_item(&batch_id, &transfer_id, true)
}

#[tauri::command]
pub fn vela_cancel_incoming_batch(core: State<'_, Arc<VelaCore>>, batch_id: String) -> OkResult {
    core.cancel_incoming_batch(&batch_id, true)
}

#[tauri::command]
pub fn vela_cancel_incoming_single(
    core: State<'_, Arc<VelaCore>>,
    transfer_id: String,
) -> OkResult {
    core.cancel_incoming_single(&transfer_id, true)
}

#[tauri::command]
pub async fn vela_skip_outgoing_batch_item(
    core: State<'_, Arc<VelaCore>>,
    batch_id: Option<String>,
    transfer_id: Option<String>,
) -> Result<OkResult, String> {
    Ok(core
        .sender
        .cancel_active_batch_item(batch_id.as_deref(), transfer_id.as_deref())
        .await)
}

#[tauri::command]
pub async fn vela_cancel_outgoing_batch(
    core: State<'_, Arc<VelaCore>>,
    batch_id: Option<String>,
) -> Result<OkResult, String> {
    Ok(core
        .sender
        .cancel_active_outgoing_batch(batch_id.as_deref())
        .await)
}

#[tauri::command]
pub async fn vela_cancel_outgoing_single(
    core: State<'_, Arc<VelaCore>>,
    transfer_id: Option<String>,
) -> Result<OkResult, String> {
    Ok(core
        .sender
        .cancel_active_outgoing_single(transfer_id.as_deref())
        .await)
}

#[tauri::command]
pub async fn vela_send_clipboard(
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
    custom_text: Option<String>,
) -> Result<OkResult, String> {
    let Some(target) = core.find_device(&target_id) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    };
    if !target.paired.unwrap_or(false) {
        return Ok(OkResult {
            ok: false,
            error: Some("Pair with a nearby device first".to_string()),
        });
    }
    let text = custom_text.unwrap_or_else(|| win32_native::read_clipboard_text().unwrap_or_default());
    Ok(core.sender.send_clipboard(&target, &text, false).await)
}

#[tauri::command]
pub async fn vela_request_pair(
    core: State<'_, Arc<VelaCore>>,
    device_id: String,
) -> Result<RequestPairResult, String> {
    Ok(core.request_pair(&device_id).await)
}

#[tauri::command]
pub async fn vela_pair_by_ip(
    core: State<'_, Arc<VelaCore>>,
    raw_address: String,
) -> Result<PairByIpResult, String> {
    Ok(core.pair_by_ip(&raw_address).await)
}

#[tauri::command]
pub async fn vela_respond_pair(
    core: State<'_, Arc<VelaCore>>,
    request_id: String,
    accepted: bool,
) -> Result<OkResult, String> {
    Ok(core.respond_pair(&request_id, accepted).await)
}

#[tauri::command]
pub async fn vela_unpair_device(
    core: State<'_, Arc<VelaCore>>,
    device_id: String,
) -> Result<OkResult, String> {
    Ok(core.unpair_device(&device_id).await)
}

#[tauri::command]
pub fn vela_set_active_target(core: State<'_, Arc<VelaCore>>, device_id: String) {
    core.set_active_target(&device_id);
}

#[tauri::command]
pub fn vela_refresh_discovery(core: State<'_, Arc<VelaCore>>) {
    core.refresh_discovery();
}

#[tauri::command]
pub fn vela_set_auto_clipboard_sync(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_auto_clipboard_sync(enabled)
}

#[tauri::command]
pub fn vela_set_auto_open_received(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_auto_open_received(enabled)
}

#[tauri::command]
pub fn vela_set_sort_by_category(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_sort_by_category(enabled)
}

#[tauri::command]
pub fn vela_set_ble_proximity_enabled(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_ble_proximity_enabled(enabled)
}

#[tauri::command]
pub fn vela_set_start_on_login(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_start_on_login(enabled)
}

#[tauri::command]
pub fn vela_get_clipboard_preview() -> String {
    let raw = win32_native::read_clipboard_text().unwrap_or_default();
    let trimmed = raw.trim();
    if trimmed.chars().count() > 72 {
        let prefix: String = trimmed.chars().take(72).collect();
        format!("{prefix}…")
    } else {
        trimmed.to_string()
    }
}

#[tauri::command]
pub fn vela_copy_file(saved_path: String) -> bool {
    if saved_path.is_empty() || !Path::new(&saved_path).exists() {
        return false;
    }
    if is_image_mime("", &saved_path) {
        if win32_native::write_clipboard_image_file(&saved_path) {
            return true;
        }
    }
    if win32_native::write_clipboard_files(&[saved_path.clone()]) {
        return true;
    }
    win32_native::write_clipboard_text(&saved_path)
}

#[tauri::command]
pub fn vela_copy_item(core: State<'_, Arc<VelaCore>>, payload: CopyItemPayload) -> bool {
    core.copy_item(&payload)
}

#[tauri::command]
pub fn vela_open_path(saved_path: String) {
    if !saved_path.is_empty() && Path::new(&saved_path).exists() {
        let _ = win32_native::open_path(&saved_path);
    }
}

#[tauri::command]
pub fn vela_open_external_url(url: String) -> bool {
    let Some(safe) = extract_single_handoff_url(&url) else {
        return false;
    };
    win32_native::open_external_url(&safe).is_ok()
}

#[tauri::command]
pub fn vela_reveal_in_folder(core: State<'_, Arc<VelaCore>>, saved_path: String) {
    if !saved_path.is_empty() && Path::new(&saved_path).exists() {
        let _ = win32_native::reveal_in_folder(&saved_path);
    } else {
        let dir = core.current_drop_dir();
        let _ = std::fs::create_dir_all(&dir);
        let _ = win32_native::open_path(&dir.to_string_lossy());
    }
}

#[tauri::command]
pub fn vela_open_drop_folder(core: State<'_, Arc<VelaCore>>) {
    let dir = core.current_drop_dir();
    let _ = std::fs::create_dir_all(&dir);
    let _ = win32_native::open_path(&dir.to_string_lossy());
}

#[tauri::command]
pub async fn vela_pick_drop_dir(
    app: tauri::AppHandle,
    core: State<'_, Arc<VelaCore>>,
) -> Result<DropDirResult, String> {
    let current_dir = core.current_drop_dir();
    core.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        let mut builder = app.dialog().file().set_title("Choose Vela Save Folder");
        if current_dir.is_dir() {
            builder = builder.set_directory(current_dir);
        }
        builder.blocking_pick_folder()
    })
    .await
    .ok()
    .flatten();
    core.set_dialog_open(false);

    let Some(fp) = picked else {
        return Ok(DropDirResult {
            ok: false,
            drop_dir: None,
            cancelled: Some(true),
            error: None,
        });
    };
    let Ok(path) = fp.into_path() else {
        return Ok(DropDirResult {
            ok: false,
            drop_dir: None,
            cancelled: None,
            error: Some("Selected folder path is not supported".to_string()),
        });
    };
    match core.set_drop_dir(path) {
        Ok(dir) => Ok(DropDirResult {
            ok: true,
            drop_dir: Some(dir),
            cancelled: None,
            error: None,
        }),
        Err(err) => Ok(DropDirResult {
            ok: false,
            drop_dir: None,
            cancelled: None,
            error: Some(err),
        }),
    }
}

#[tauri::command]
pub fn vela_reset_drop_dir(core: State<'_, Arc<VelaCore>>) -> DropDirResult {
    match core.reset_drop_dir() {
        Ok(dir) => DropDirResult {
            ok: true,
            drop_dir: Some(dir),
            cancelled: None,
            error: None,
        },
        Err(err) => DropDirResult {
            ok: false,
            drop_dir: None,
            cancelled: None,
            error: Some(err),
        },
    }
}

#[tauri::command]
pub fn vela_start_web_drop(core: State<'_, Arc<VelaCore>>) -> WebDropSessionSnapshot {
    core.start_web_drop()
}

#[tauri::command]
pub fn vela_stop_web_drop(core: State<'_, Arc<VelaCore>>) -> WebDropSessionSnapshot {
    core.stop_web_drop()
}

#[tauri::command]
pub async fn vela_pick_web_drop_files(
    app: tauri::AppHandle,
    core: State<'_, Arc<VelaCore>>,
) -> Result<WebDropSessionSnapshot, String> {
    core.set_dialog_open(true);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Share files to Web Drop browser")
            .blocking_pick_files()
    })
    .await
    .ok()
    .flatten();
    core.set_dialog_open(false);

    if let Some(paths) = picked {
        let strings: Vec<String> = paths
            .into_iter()
            .filter_map(|p| p.into_path().ok())
            .map(|p| p.to_string_lossy().into_owned())
            .collect();
        if !strings.is_empty() {
            core.web_drop.add_shared_files(&strings);
        }
    }
    Ok(core.web_drop_snapshot())
}

#[tauri::command]
pub fn vela_remove_web_drop_file(
    core: State<'_, Arc<VelaCore>>,
    file_id: String,
) -> WebDropSessionSnapshot {
    core.web_drop.remove_shared_file(&file_id);
    core.web_drop_snapshot()
}

#[tauri::command]
pub fn vela_set_guest_mode(core: State<'_, Arc<VelaCore>>, enabled: bool) -> GuestModeResult {
    core.set_guest_mode(enabled)
}

#[tauri::command]
pub fn vela_respond_guest_request(
    core: State<'_, Arc<VelaCore>>,
    request_id: String,
    accepted: bool,
) -> OkResult {
    OkResult {
        ok: core.resolve_pending_guest(accepted, Some(&request_id)),
        error: None,
    }
}

#[tauri::command]
pub async fn vela_pick_and_send_guest_file(
    app: tauri::AppHandle,
    core: State<'_, Arc<VelaCore>>,
    device_id: String,
) -> Result<OkResult, String> {
    let Some(target) = core.find_device(&device_id) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Guest device unreachable".to_string()),
        });
    };
    if target.lan_ip.is_empty() && target.tailscale_ip.is_empty() {
        return Ok(OkResult {
            ok: false,
            error: Some("Guest device unreachable".to_string()),
        });
    }
    core.set_dialog_open(true);
    let title = format!("Send Guest file to {}", target.name);
    let picked = tokio::task::spawn_blocking(move || {
        app.dialog().file().set_title(title).blocking_pick_file()
    })
    .await
    .ok()
    .flatten();
    core.set_dialog_open(false);

    let Some(file_path) = picked.and_then(|p| p.into_path().ok()) else {
        return Ok(OkResult {
            ok: false,
            error: Some("Cancelled".to_string()),
        });
    };
    Ok(core
        .sender
        .send_guest_file(&target, &file_path.to_string_lossy())
        .await)
}

#[tauri::command]
pub fn vela_start_drag(saved_path: String) {
    if saved_path.is_empty() || !Path::new(&saved_path).exists() {
        return;
    }
    std::thread::spawn(move || {
        let _ = win32_native::start_file_drag(&saved_path);
    });
}

#[tauri::command]
pub fn vela_hide_popover(core: State<'_, Arc<VelaCore>>) {
    core.destroy_popover();
}

#[tauri::command]
pub fn vela_set_auto_check_updates(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_auto_check_updates(enabled)
}

#[tauri::command]
pub fn vela_set_sound_enabled(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_sound_enabled(enabled)
}

#[tauri::command]
pub fn vela_set_sound_volume(core: State<'_, Arc<VelaCore>>, volume: u8) -> u8 {
    core.set_sound_volume(volume)
}

#[tauri::command]
pub fn vela_set_clipboard_sound_enabled(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_clipboard_sound_enabled(enabled)
}

#[tauri::command]
pub async fn vela_check_for_updates(
    core: State<'_, Arc<VelaCore>>,
    force: Option<bool>,
) -> Result<UpdateStateSnapshot, String> {
    Ok(core.check_for_updates(force.unwrap_or(false)).await)
}

#[tauri::command]
pub async fn vela_install_update(core: State<'_, Arc<VelaCore>>) -> Result<OkResult, String> {
    Ok(core.install_update().await)
}

#[tauri::command]
pub fn vela_dismiss_update(core: State<'_, Arc<VelaCore>>, version: String) -> OkResult {
    core.dismiss_update(version)
}

#[tauri::command]
pub fn vela_dismiss_notification(
    core: State<'_, Arc<VelaCore>>,
    from_id: String,
    key: String,
) -> OkResult {
    core.dismiss_mirrored_notification(&from_id, &key)
}

#[tauri::command]
pub async fn vela_reply_notification(
    core: State<'_, Arc<VelaCore>>,
    from_id: String,
    key: String,
    reply_text: String,
) -> Result<OkResult, String> {
    Ok(core
        .reply_mirrored_notification(&from_id, &key, &reply_text)
        .await)
}

#[tauri::command]
pub fn vela_copy_notification_otp(
    core: State<'_, Arc<VelaCore>>,
    from_id: String,
    key: String,
    otp: String,
) -> OkResult {
    core.copy_mirrored_otp(&from_id, &key, &otp)
}

#[tauri::command]
pub async fn vela_request_continuity_capture(
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
    mode: String,
) -> Result<OkResult, String> {
    Ok(core.request_continuity_capture(&target_id, &mode).await)
}

#[tauri::command]
pub fn vela_set_tab_handoff_enabled(core: State<'_, Arc<VelaCore>>, enabled: bool) -> bool {
    core.set_tab_handoff_enabled(enabled)
}

#[tauri::command]
pub fn vela_regenerate_tab_handoff_token(core: State<'_, Arc<VelaCore>>) -> String {
    core.regenerate_tab_handoff_token()
}

#[tauri::command]
pub fn vela_open_tab_handoff(core: State<'_, Arc<VelaCore>>) -> OkResult {
    core.open_remote_tab_handoff()
}

#[tauri::command]
pub fn vela_dismiss_tab_handoff(core: State<'_, Arc<VelaCore>>) -> OkResult {
    core.dismiss_remote_tab_handoff()
}

#[tauri::command]
pub fn vela_set_wireless_adb_enabled(
    core: State<'_, Arc<VelaCore>>,
    enabled: bool,
) -> crate::wireless_adb::WirelessAdbSnapshot {
    core.set_wireless_adb_enabled(enabled)
}

#[tauri::command]
pub fn vela_set_wireless_adb_auto_connect(
    core: State<'_, Arc<VelaCore>>,
    enabled: bool,
) -> crate::wireless_adb::WirelessAdbSnapshot {
    core.set_wireless_adb_auto_connect(enabled)
}

#[tauri::command]
pub fn vela_wireless_adb_start_qr(
    core: State<'_, Arc<VelaCore>>,
) -> Result<crate::wireless_adb::WirelessAdbQrSession, String> {
    core.wireless_adb_start_qr()
}

#[tauri::command]
pub fn vela_wireless_adb_cancel_qr(
    core: State<'_, Arc<VelaCore>>,
) -> crate::wireless_adb::WirelessAdbSnapshot {
    core.wireless_adb_cancel_qr()
}

#[tauri::command]
pub async fn vela_wireless_adb_pair_code(
    core: State<'_, Arc<VelaCore>>,
    address: String,
    code: String,
) -> Result<OkResult, String> {
    Ok(core.wireless_adb_pair_code(&address, &code).await)
}

#[tauri::command]
pub async fn vela_wireless_adb_connect(
    core: State<'_, Arc<VelaCore>>,
    address: Option<String>,
) -> Result<OkResult, String> {
    Ok(core.wireless_adb_connect(address.as_deref()).await)
}

#[tauri::command]
pub async fn vela_wireless_adb_disconnect(
    core: State<'_, Arc<VelaCore>>,
) -> Result<OkResult, String> {
    Ok(core.wireless_adb_disconnect().await)
}

#[tauri::command]
pub fn vela_wireless_adb_scan(
    core: State<'_, Arc<VelaCore>>,
) -> crate::wireless_adb::WirelessAdbSnapshot {
    core.wireless_adb_scan()
}

#[tauri::command]
pub async fn vela_wireless_adb_grant_secure_settings(
    core: State<'_, Arc<VelaCore>>,
    serial: Option<String>,
) -> Result<OkResult, String> {
    Ok(core
        .wireless_adb_grant_secure_settings(serial.as_deref())
        .await)
}

#[tauri::command]
pub async fn vela_webcam_start(
    core: State<'_, Arc<VelaCore>>,
    target_id: String,
    facing: Option<String>,
    width: Option<u16>,
    height: Option<u16>,
    fps: Option<u16>,
) -> Result<OkResult, String> {
    Ok(core
        .webcam_start(
            &target_id,
            facing.as_deref().unwrap_or("back"),
            width.unwrap_or(crate::webcam::DEFAULT_WEBCAM_WIDTH),
            height.unwrap_or(crate::webcam::DEFAULT_WEBCAM_HEIGHT),
            fps.unwrap_or(crate::webcam::DEFAULT_WEBCAM_FPS),
        )
        .await)
}

#[tauri::command]
pub async fn vela_webcam_stop(core: State<'_, Arc<VelaCore>>) -> Result<OkResult, String> {
    Ok(core.webcam_stop().await)
}

#[tauri::command]
pub fn vela_webcam_switch_camera(
    core: State<'_, Arc<VelaCore>>,
) -> crate::webcam::WebcamSnapshot {
    core.webcam_switch_camera()
}

#[tauri::command]
pub fn vela_webcam_rotate(core: State<'_, Arc<VelaCore>>) -> crate::webcam::WebcamSnapshot {
    core.webcam_rotate()
}

#[tauri::command]
pub fn vela_webcam_toggle_mirror(
    core: State<'_, Arc<VelaCore>>,
) -> crate::webcam::WebcamSnapshot {
    core.webcam_toggle_mirror()
}

#[tauri::command]
pub async fn vela_webcam_register_driver(
    core: State<'_, Arc<VelaCore>>,
) -> Result<OkResult, String> {
    Ok(core.webcam_register_driver().await)
}

#[tauri::command]
pub async fn vela_webcam_unregister_driver(
    core: State<'_, Arc<VelaCore>>,
) -> Result<OkResult, String> {
    Ok(core.webcam_unregister_driver().await)
}

#[tauri::command]
pub async fn vela_mirror_start(
    core: State<'_, Arc<VelaCore>>,
    opts: Option<crate::phone_mirror::PhoneMirrorStartOptions>,
) -> Result<crate::phone_mirror::PhoneMirrorSnapshot, String> {
    core.mirror_start(opts.unwrap_or(crate::phone_mirror::PhoneMirrorStartOptions {
        serial: None,
        device_name: None,
        max_size: None,
        bitrate_mbps: None,
        fps: None,
        codec: None,
        screen_off: None,
    }))
    .await
}

#[tauri::command]
pub fn vela_mirror_stop(
    core: State<'_, Arc<VelaCore>>,
) -> crate::phone_mirror::PhoneMirrorSnapshot {
    core.mirror_stop()
}

#[tauri::command]
pub fn vela_mirror_set_screen_off(
    core: State<'_, Arc<VelaCore>>,
    off: bool,
) -> Result<crate::phone_mirror::PhoneMirrorSnapshot, String> {
    core.mirror_set_screen_off(off)
}

#[tauri::command]
pub fn vela_mirror_input(
    core: State<'_, Arc<VelaCore>>,
    event: crate::phone_mirror::MirrorInputEvent,
) -> bool {
    core.mirror_input(event)
}

#[tauri::command]
pub async fn vela_set_universal_control_enabled(
    core: State<'_, Arc<VelaCore>>,
    enabled: bool,
) -> Result<crate::universal_control::UniversalControlSnapshot, String> {
    Ok(core.set_universal_control_enabled(enabled).await)
}

#[tauri::command]
pub fn vela_set_universal_control_edge(
    core: State<'_, Arc<VelaCore>>,
    edge: String,
) -> crate::universal_control::UniversalControlSnapshot {
    core.set_universal_control_edge(&edge)
}

#[tauri::command]
pub fn vela_set_universal_control_sensitivity(
    core: State<'_, Arc<VelaCore>>,
    sensitivity: f32,
) -> crate::universal_control::UniversalControlSnapshot {
    core.set_universal_control_sensitivity(sensitivity)
}

#[tauri::command]
pub fn vela_universal_control_engage(
    core: State<'_, Arc<VelaCore>>,
) -> Result<crate::universal_control::UniversalControlSnapshot, String> {
    core.universal_control_engage()
}

#[tauri::command]
pub fn vela_universal_control_release(
    core: State<'_, Arc<VelaCore>>,
) -> crate::universal_control::UniversalControlSnapshot {
    core.universal_control_release()
}

#[tauri::command]
pub fn vela_remote_desktop_stop(
    core: State<'_, Arc<VelaCore>>,
) -> crate::remote_desktop::RemoteDesktopSnapshot {
    core.remote_desktop_stop()
}

#[tauri::command]
pub fn vela_remote_desktop_set_privacy(
    core: State<'_, Arc<VelaCore>>,
    enable: bool,
) -> crate::remote_desktop::RemoteDesktopSnapshot {
    core.remote_desktop_set_privacy(enable)
}
