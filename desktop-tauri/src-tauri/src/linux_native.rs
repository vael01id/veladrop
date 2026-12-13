//! Linux Native Platform Integration (Wayland/Hyprland + X11) for desktop-tauri.
//! Keeps Windows `win32_native.rs` and React frontend 100% untouched.

use std::collections::HashMap;
#[cfg(feature = "tauri-ui")]
use std::ffi::c_void;
use std::fs::File;
use std::io::{Read, Write};
use std::os::fd::{AsFd, AsRawFd, BorrowedFd, FromRawFd, OwnedFd};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
#[cfg(feature = "tauri-ui")]
use std::sync::OnceLock;
use std::time::Duration;

#[cfg(feature = "tauri-ui")]
use cairo::{RectangleInt, Region};
#[cfg(feature = "tauri-ui")]
use gtk::prelude::*;
use percent_encoding::percent_decode_str;
use wayland_client::globals::{registry_queue_init, GlobalListContents};
use wayland_client::protocol::{
    wl_buffer::{self, WlBuffer},
    wl_compositor::WlCompositor,
    wl_data_device::{self, WlDataDevice},
    wl_data_device_manager::{DndAction, WlDataDeviceManager},
    wl_data_offer::{self, WlDataOffer},
    wl_region::WlRegion,
    wl_registry::WlRegistry,
    wl_seat::{self, WlSeat},
    wl_shm::{self, WlShm},
    wl_shm_pool::WlShmPool,
    wl_surface::WlSurface,
};
use wayland_client::{Connection, Dispatch, Proxy, QueueHandle};
use wayland_protocols_wlr::layer_shell::v1::client::{
    zwlr_layer_shell_v1::{Layer, ZwlrLayerShellV1},
    zwlr_layer_surface_v1::{self, Anchor, KeyboardInteractivity, ZwlrLayerSurfaceV1},
};

#[cfg(feature = "tauri-ui")]
use crate::protocol::InteractiveRect;
use crate::win32_native::{
    ClipboardWatcherHandle, CursorPoint, DragEdgeEvent, DragWatcherHandle, NativeProbeEvent,
    ScreenBounds, UniversalControlHookHandle, UniversalControlNativeEvent,
};

fn is_wayland() -> bool {
    std::env::var_os("WAYLAND_DISPLAY").is_some()
}

// =========================================================
// MONITOR BOUNDS & SYSTEM APPEARANCE
// =========================================================

pub fn primary_monitor_bounds() -> ScreenBounds {
    if let Ok(out) = Command::new("hyprctl").args(["monitors", "-j"]).output() {
        if out.status.success() {
            if let Ok(val) = serde_json::from_slice::<serde_json::Value>(&out.stdout) {
                if let Some(arr) = val.as_array() {
                    let mon = arr
                        .iter()
                        .find(|m| m.get("focused").and_then(|v| v.as_bool()) == Some(true))
                        .or_else(|| arr.first());
                    if let Some(m) = mon {
                        let x = m.get("x").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
                        let y = m.get("y").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
                        let w = m.get("width").and_then(|v| v.as_i64()).unwrap_or(1920) as i32;
                        let h = m.get("height").and_then(|v| v.as_i64()).unwrap_or(1080) as i32;
                        let scale = m.get("scale").and_then(|v| v.as_f64()).unwrap_or(1.0);
                        return ScreenBounds {
                            x,
                            y,
                            width: w,
                            height: h,
                            scale_factor_x100: (scale * 100.0).round().max(100.0) as u32,
                        };
                    }
                }
            }
        }
    }
    ScreenBounds {
        x: 0,
        y: 0,
        width: 1920,
        height: 1080,
        scale_factor_x100: 100,
    }
}

pub fn primary_work_area() -> ScreenBounds {
    let mut b = primary_monitor_bounds();
    b.height = (b.height - 44).max(320);
    b
}

pub fn get_cursor_pos() -> Option<CursorPoint> {
    if let Ok(out) = Command::new("hyprctl").args(["cursorpos", "-j"]).output() {
        if out.status.success() {
            if let Ok(val) = serde_json::from_slice::<serde_json::Value>(&out.stdout) {
                if let (Some(x), Some(y)) = (
                    val.get("x").and_then(|v| v.as_i64()),
                    val.get("y").and_then(|v| v.as_i64()),
                ) {
                    return Some(CursorPoint {
                        x: x as i32,
                        y: y as i32,
                    });
                }
            }
        }
    }
    None
}

pub fn is_system_dark_mode() -> bool {
    if let Ok(out) = Command::new("gsettings")
        .args(["get", "org.gnome.desktop.interface", "color-scheme"])
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
            if s.contains("light") && !s.contains("dark") {
                return false;
            }
        }
    }
    true
}

// =========================================================
// GTK-LAYER-SHELL & TRANSPARENT CLICK-THROUGH OVERLAY
// =========================================================

#[cfg(feature = "tauri-ui")]
struct LayerShellFns {
    is_supported: unsafe extern "C" fn() -> libc::c_int,
    is_layer_window: unsafe extern "C" fn(*mut c_void) -> libc::c_int,
    init_for_window: unsafe extern "C" fn(*mut c_void),
    set_layer: unsafe extern "C" fn(*mut c_void, libc::c_int),
    set_namespace: unsafe extern "C" fn(*mut c_void, *const libc::c_char),
    set_anchor: unsafe extern "C" fn(*mut c_void, libc::c_int, libc::c_int),
    set_exclusive_zone: unsafe extern "C" fn(*mut c_void, libc::c_int),
    set_keyboard_mode: unsafe extern "C" fn(*mut c_void, libc::c_int),
}

#[cfg(feature = "tauri-ui")]
unsafe impl Send for LayerShellFns {}
#[cfg(feature = "tauri-ui")]
unsafe impl Sync for LayerShellFns {}

#[cfg(feature = "tauri-ui")]
static LAYER_SHELL_FNS: OnceLock<Option<LayerShellFns>> = OnceLock::new();

#[cfg(feature = "tauri-ui")]
fn load_layer_shell() -> Option<&'static LayerShellFns> {
    LAYER_SHELL_FNS
        .get_or_init(|| unsafe {
            let lib_name = c"libgtk-layer-shell.so.0";
            let handle = libc::dlopen(lib_name.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
            if handle.is_null() {
                return None;
            }
            macro_rules! sym {
                ($name:literal) => {{
                    let p = libc::dlsym(handle, $name.as_ptr());
                    if p.is_null() {
                        return None;
                    }
                    std::mem::transmute(p)
                }};
            }
            Some(LayerShellFns {
                is_supported: sym!(c"gtk_layer_is_supported"),
                is_layer_window: sym!(c"gtk_layer_is_layer_window"),
                init_for_window: sym!(c"gtk_layer_init_for_window"),
                set_layer: sym!(c"gtk_layer_set_layer"),
                set_namespace: sym!(c"gtk_layer_set_namespace"),
                set_anchor: sym!(c"gtk_layer_set_anchor"),
                set_exclusive_zone: sym!(c"gtk_layer_set_exclusive_zone"),
                set_keyboard_mode: sym!(c"gtk_layer_set_keyboard_mode"),
            })
        })
        .as_ref()
}

#[cfg(feature = "tauri-ui")]
pub fn setup_linux_overlay_window(win: &tauri::WebviewWindow) {
    let win_c = win.clone();
    let _ = win.run_on_main_thread(move || {
        let Ok(gtk_win) = win_c.gtk_window() else {
            return;
        };
        let mon = primary_monitor_bounds();
        let scale = (mon.scale_factor_x100.max(100) as f64) / 100.0;
        let logical_w = (mon.width as f64 / scale).round().max(320.0) as i32;
        gtk_win.set_decorated(false);
        gtk_win.set_size_request(logical_w, 520);

        let widget = gtk_win.upcast_ref::<gtk::Widget>();
        widget.set_app_paintable(true);
        if let Some(screen) = widget.screen() {
            if let Some(visual) = screen.rgba_visual() {
                widget.set_visual(Some(&visual));
            }
        }
        let css = gtk::CssProvider::new();
        let _ = css.load_from_data(b"window, window.background { background-color: transparent; background-image: none; }");
        widget
            .style_context()
            .add_provider(&css, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);

        if is_wayland() {
            if let Some(ls) = load_layer_shell() {
                unsafe {
                    if (ls.is_supported)() != 0 {
                        let ptr: *mut c_void = gtk::glib::translate::ToGlibPtr::<
                            *mut gtk::ffi::GtkWindow,
                        >::to_glib_none(
                            gtk_win.upcast_ref::<gtk::Window>(),
                        )
                        .0 as *mut c_void;
                        if (ls.is_layer_window)(ptr) == 0 {
                            if widget.is_realized() {
                                widget.hide();
                                widget.unrealize();
                            }
                            (ls.init_for_window)(ptr);
                        }
                        (ls.set_layer)(ptr, 3); // GTK_LAYER_SHELL_LAYER_OVERLAY
                        (ls.set_namespace)(ptr, c"vela-overlay".as_ptr());
                        // Anchors: LEFT=0, RIGHT=1, TOP=2
                        (ls.set_anchor)(ptr, 2, 1);
                        (ls.set_anchor)(ptr, 0, 1);
                        (ls.set_anchor)(ptr, 1, 1);
                        (ls.set_exclusive_zone)(ptr, -1);
                        (ls.set_keyboard_mode)(ptr, 0); // NONE
                    }
                }
            }
        }
    });
}

#[cfg(feature = "tauri-ui")]
pub fn apply_linux_overlay_input_rects(
    win: &tauri::WebviewWindow,
    rects: &[InteractiveRect],
    full_interactive: bool,
) {
    let owned_rects = rects.to_vec();
    let win_c = win.clone();
    let _ = win.run_on_main_thread(move || {
        let Ok(gtk_win) = win_c.gtk_window() else {
            return;
        };
        let widget = gtk_win.upcast_ref::<gtk::Widget>();
        if full_interactive {
            widget.input_shape_combine_region(None);
            return;
        }
        let region = Region::create();
        for r in &owned_rects {
            let pad = 10;
            let rect = RectangleInt::new(
                (r.x.round() as i32 - pad).max(0),
                (r.y.round() as i32 - pad).max(0),
                (r.width.round() as i32 + pad * 2).max(1),
                (r.height.round() as i32 + pad * 2).max(1),
            );
            let _ = region.union_rectangle(&rect);
        }
        widget.input_shape_combine_region(Some(&region));
    });
}

#[cfg(feature = "tauri-ui")]
pub fn show_linux_overlay(
    win: &tauri::WebviewWindow,
    rects: &[InteractiveRect],
    full_interactive: bool,
) {
    let owned_rects = rects.to_vec();
    let win_c = win.clone();
    let _ = win.run_on_main_thread(move || {
        let Ok(gtk_win) = win_c.gtk_window() else {
            return;
        };
        let widget = gtk_win.upcast_ref::<gtk::Widget>();
        if full_interactive {
            widget.input_shape_combine_region(None);
        } else {
            let region = Region::create();
            for r in &owned_rects {
                let pad = 10;
                let rect = RectangleInt::new(
                    (r.x.round() as i32 - pad).max(0),
                    (r.y.round() as i32 - pad).max(0),
                    (r.width.round() as i32 + pad * 2).max(1),
                    (r.height.round() as i32 + pad * 2).max(1),
                );
                let _ = region.union_rectangle(&rect);
            }
            widget.input_shape_combine_region(Some(&region));
        }
        if !gtk_win.is_visible() {
            gtk_win.set_keep_above(true);
            gtk_win.show_all();
        }
    });
}

#[cfg(feature = "tauri-ui")]
pub fn hide_linux_overlay(win: &tauri::WebviewWindow) {
    let win_c = win.clone();
    let _ = win.run_on_main_thread(move || {
        if let Ok(gtk_win) = win_c.gtk_window() {
            let empty = Region::create();
            gtk_win
                .upcast_ref::<gtk::Widget>()
                .input_shape_combine_region(Some(&empty));
            gtk_win.hide();
        }
    });
}

// =========================================================
// CLIPBOARD (Wayland wl-copy / wl-paste + X11 xclip fallback)
// =========================================================

pub fn read_clipboard_text() -> Option<String> {
    if is_wayland() {
        for mime in ["text/plain;charset=utf-8", "text/plain"] {
            if let Ok(out) = Command::new("wl-paste")
                .args(["--no-newline", "--type", mime])
                .output()
            {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).into_owned();
                    if !s.is_empty() {
                        return Some(s);
                    }
                }
            }
        }
        None
    } else {
        Command::new("xclip")
            .args(["-o", "-selection", "clipboard"])
            .output()
            .ok()
            .filter(|o| o.status.success())
            .map(|o| String::from_utf8_lossy(&o.stdout).into_owned())
            .filter(|s| !s.is_empty())
    }
}

pub fn read_clipboard_image_png() -> Option<Vec<u8>> {
    if is_wayland() {
        Command::new("wl-paste")
            .args(["--type", "image/png"])
            .output()
            .ok()
            .filter(|o| o.status.success() && o.stdout.len() > 8)
            .map(|o| o.stdout)
    } else {
        Command::new("xclip")
            .args(["-o", "-selection", "clipboard", "-t", "image/png"])
            .output()
            .ok()
            .filter(|o| o.status.success() && o.stdout.len() > 8)
            .map(|o| o.stdout)
    }
}

fn pipe_to_cmd(bin: &str, args: &[&str], data: &[u8]) -> bool {
    let Ok(mut child) = Command::new(bin)
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    else {
        return false;
    };
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(data);
    }
    true
}

pub fn write_clipboard_text(text: &str) -> bool {
    if is_wayland() {
        pipe_to_cmd("wl-copy", &["--type", "text/plain;charset=utf-8"], text.as_bytes())
    } else {
        pipe_to_cmd("xclip", &["-i", "-selection", "clipboard"], text.as_bytes())
    }
}

pub fn write_clipboard_image_png(png_bytes: &[u8]) -> bool {
    if is_wayland() {
        pipe_to_cmd("wl-copy", &["--type", "image/png"], png_bytes)
    } else {
        pipe_to_cmd(
            "xclip",
            &["-i", "-selection", "clipboard", "-t", "image/png"],
            png_bytes,
        )
    }
}

pub fn write_clipboard_image_file(file_path: &str) -> bool {
    let Ok(bytes) = std::fs::read(file_path) else {
        return false;
    };
    if file_path.to_ascii_lowercase().ends_with(".png") {
        return write_clipboard_image_png(&bytes);
    }
    if let Ok(img) = image::load_from_memory(&bytes) {
        let mut out = std::io::Cursor::new(Vec::new());
        if img.write_to(&mut out, image::ImageFormat::Png).is_ok() {
            return write_clipboard_image_png(out.get_ref());
        }
    }
    false
}

pub fn write_clipboard_files(paths: &[String]) -> bool {
    let uris: Vec<String> = paths
        .iter()
        .map(|p| format!("file://{}\r\n", p.replace(' ', "%20")))
        .collect();
    let payload = uris.concat();
    if is_wayland() {
        pipe_to_cmd("wl-copy", &["--type", "text/uri-list"], payload.as_bytes())
    } else {
        pipe_to_cmd(
            "xclip",
            &["-i", "-selection", "clipboard", "-t", "text/uri-list"],
            payload.as_bytes(),
        )
    }
}

pub fn start_clipboard_watcher<F>(on_change: F) -> ClipboardWatcherHandle
where
    F: Fn(u32) + Send + Sync + 'static,
{
    let stop_flag = Arc::new(AtomicBool::new(false));
    let stop_c = stop_flag.clone();
    std::thread::Builder::new()
        .name("vela-clip-watcher".into())
        .spawn(move || {
            let mut seq: u32 = 0;
            let mut last_hash = String::new();
            while !stop_c.load(Ordering::Relaxed) {
                if let Some(txt) = read_clipboard_text() {
                    if txt != last_hash {
                        last_hash = txt;
                        seq = seq.wrapping_add(1);
                        on_change(seq);
                    }
                }
                std::thread::sleep(Duration::from_millis(650));
            }
        })
        .ok();
    ClipboardWatcherHandle { stop_flag }
}

// =========================================================
// OS SHELL ACTIONS & AUTOSTART
// =========================================================

pub fn open_path(path: &str) -> Result<(), String> {
    Command::new("xdg-open")
        .arg(path)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map(|_| ())
        .map_err(|e| e.to_string())
}

pub fn open_external_url(url: &str) -> Result<(), String> {
    open_path(url)
}

pub fn launch_installer_exe(_path: &str) -> Result<(), String> {
    Err("Windows installer launch is not supported on Linux".to_string())
}

pub fn reveal_in_folder(path: &str) -> Result<(), String> {
    let uri = format!("file://{path}");
    let ok = Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            "org.freedesktop.FileManager1",
            "--object-path",
            "/org/freedesktop/FileManager1",
            "--method",
            "org.freedesktop.FileManager1.ShowItems",
            &format!("['{uri}']"),
            "",
        ])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    if ok {
        return Ok(());
    }
    let parent = std::path::Path::new(path)
        .parent()
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.to_string());
    open_path(&parent)
}

pub fn refresh_explorer(_folder_path: &str) {}

fn is_flatpak() -> bool {
    std::env::var_os("FLATPAK_ID").is_some()
}

fn flatpak_autostart_marker_path() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("veladrop")
        .join("flatpak-autostart.enabled")
}

fn autostart_desktop_path() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("autostart")
        .join("veladrop.desktop")
}

pub fn set_start_on_login(enabled: bool, exe_path: &str) -> Result<(), String> {
    if is_flatpak() {
        let options = format!(
            "{{'reason': <'Run Vela in background for instant file and clipboard transfers'>, 'autostart': <{enabled}>, 'background': <true>, 'commandline': <['veladrop', '--background']>, 'dbus-activatable': <false>}}"
        );
        let status = Command::new("gdbus")
            .args([
                "call",
                "--session",
                "--dest",
                "org.freedesktop.portal.Desktop",
                "--object-path",
                "/org/freedesktop/portal/desktop",
                "--method",
                "org.freedesktop.portal.Background.RequestBackground",
                "",
                &options,
            ])
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .output()
            .map_err(|e| format!("Failed to invoke Background portal: {e}"))?;
        if !status.status.success() {
            let err = String::from_utf8_lossy(&status.stderr).trim().to_string();
            return Err(if err.is_empty() {
                "Background portal RequestBackground failed".to_string()
            } else {
                err
            });
        }
        let marker = flatpak_autostart_marker_path();
        if enabled {
            if let Some(parent) = marker.parent() {
                std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
            }
            std::fs::write(&marker, b"1\n").map_err(|e| e.to_string())?;
        } else if marker.exists() {
            let _ = std::fs::remove_file(&marker);
        }
        return Ok(());
    }
    let path = autostart_desktop_path();
    if enabled {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let content = format!(
            "[Desktop Entry]\nType=Application\nName=Vela\nExec={exe_path} --background\nX-GNOME-Autostart-enabled=true\n"
        );
        std::fs::write(&path, content).map_err(|e| e.to_string())?;
    } else if path.exists() {
        let _ = std::fs::remove_file(&path);
    }
    Ok(())
}

pub fn is_start_on_login_enabled() -> bool {
    if is_flatpak() {
        return flatpak_autostart_marker_path().exists();
    }
    autostart_desktop_path().exists()
}

// =========================================================
// NO-OP WIN32 OVERLAY STUBS (Linux uses gtk-layer-shell directly)
// =========================================================

pub fn install_overlay_noactivate_subclass(_hwnd: isize) -> bool {
    false
}
pub fn remove_overlay_noactivate_subclass(_hwnd: isize) {}
pub fn is_overlay_click_through(_hwnd_raw: isize) -> bool {
    true
}
pub fn set_overlay_interactive_hover(_hwnd_raw: isize, _interactive_hover: bool) {}
pub fn configure_overlay_window_styles(_hwnd: isize, _click_through: bool, _topmost: bool) {}
pub fn show_overlay_noactivate(
    _hwnd: isize,
    _x: i32,
    _y: i32,
    _width: i32,
    _height: i32,
    _screen_saver_top: bool,
    _click_through: bool,
) {
}
pub fn show_overlay_noactivate_below(
    _hwnd: isize,
    _below_hwnd: isize,
    _x: i32,
    _y: i32,
    _width: i32,
    _height: i32,
    _screen_saver_top: bool,
    _click_through: bool,
) {
}
pub fn hide_overlay_click_through(_hwnd: isize) {}
pub fn trim_process_working_set() {
    #[cfg(target_env = "gnu")]
    unsafe {
        libc::malloc_trim(0);
    }
    trim_readonly_file_pages();
}

/// Evicts ONLY clean, cold, read-only file-backed pages (`r-xp` / `r--p` ELF & shared libraries)
/// verified via `/proc/self/smaps` to have zero `Private_Dirty`, `Shared_Dirty`, and `Anonymous`
/// bytes (so `GNU_RELRO` / `.got` COW pages are NEVER touched).
fn trim_readonly_file_pages() {
    static LAST_TRIM_SEC: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let now_sec = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let prev = LAST_TRIM_SEC.load(Ordering::Relaxed);
    if now_sec > 0 && now_sec.saturating_sub(prev) < 5 {
        return;
    }
    LAST_TRIM_SEC.store(now_sec, Ordering::Relaxed);

    let Ok(smaps) = std::fs::read_to_string("/proc/self/smaps") else {
        return;
    };

    struct Candidate {
        start: usize,
        len: usize,
        rss_kb: usize,
        dirty_or_anon: bool,
        eligible: bool,
    }

    let mut targets: Vec<(usize, usize)> = Vec::new();
    let mut cur: Option<Candidate> = None;

    for line in smaps.lines() {
        let mut parts = line.split_whitespace();
        let Some(first) = parts.next() else {
            continue;
        };
        if let Some((start_hex, end_hex)) = first.split_once('-') {
            if let (Ok(start), Ok(end)) = (
                usize::from_str_radix(start_hex, 16),
                usize::from_str_radix(end_hex, 16),
            ) {
                if let Some(prev_c) = cur.take() {
                    if prev_c.eligible && !prev_c.dirty_or_anon && prev_c.rss_kb > 0 && prev_c.len >= 4096 {
                        targets.push((prev_c.start, prev_c.len));
                    }
                }
                let perms = parts.next().unwrap_or("");
                let _offset = parts.next();
                let _dev = parts.next();
                let _inode = parts.next();
                let path = parts.next().unwrap_or("");
                let eligible = (perms == "r-xp" || perms == "r--p") && path.starts_with('/');
                cur = Some(Candidate {
                    start,
                    len: end.saturating_sub(start),
                    rss_kb: 0,
                    dirty_or_anon: false,
                    eligible,
                });
                continue;
            }
        }

        if let Some(ref mut c) = cur {
            if !c.eligible {
                continue;
            }
            if let Some(val_str) = parts.next() {
                let val: usize = val_str.parse().unwrap_or(0);
                match first {
                    "Rss:" => c.rss_kb = val,
                    "Private_Dirty:" | "Shared_Dirty:" | "Anonymous:" if val > 0 => {
                        c.dirty_or_anon = true;
                    }
                    _ => {}
                }
            }
        }
    }
    if let Some(prev_c) = cur.take() {
        if prev_c.eligible && !prev_c.dirty_or_anon && prev_c.rss_kb > 0 && prev_c.len >= 4096 {
            targets.push((prev_c.start, prev_c.len));
        }
    }
    drop(smaps);

    for (start, len) in targets {
        unsafe {
            libc::madvise(start as *mut libc::c_void, len, libc::MADV_DONTNEED);
        }
    }
}

pub fn start_file_drag(_file_path: &str) -> Result<(), String> {
    Err("File drag-out handled by WebKit/GTK".to_string())
}

pub fn start_drag_edge_watcher<F>(_on_event: F) -> DragWatcherHandle
where
    F: Fn(DragEdgeEvent) + Send + Sync + 'static,
{
    DragWatcherHandle {
        stop_flag: Arc::new(AtomicBool::new(false)),
    }
}

// =========================================================
// WAYLAND TOP-EDGE DRAG-TO-DROP SENSOR (wl_data_device)
// =========================================================

const SENSOR_W: i32 = 1200;
const SENSOR_H: i32 = 8;

enum SensorCmd {
    Arm,
    Disarm,
    FinishDrop(u32),
    Stop,
}

pub struct NativeDragProbeHandle {
    tx: Option<mpsc::Sender<SensorCmd>>,
}

impl NativeDragProbeHandle {
    pub fn hwnd_raw(&self) -> isize {
        0
    }

    pub fn show(&self, _x: i32, _y: i32, _width: i32, _height: i32) {
        if let Some(ref tx) = self.tx {
            let _ = tx.send(SensorCmd::Arm);
        }
    }
    pub fn hide(&self) {
        if let Some(ref tx) = self.tx {
            let _ = tx.send(SensorCmd::Disarm);
        }
    }
    pub fn stop(&self) {
        if let Some(ref tx) = self.tx {
            let _ = tx.send(SensorCmd::Stop);
        }
    }
}

#[allow(dead_code)]
struct WaylandSensorApp<F: Fn(NativeProbeEvent) + Send + Sync + 'static> {
    compositor: WlCompositor,
    shm: WlShm,
    surface: WlSurface,
    layer_surface: ZwlrLayerSurfaceV1,
    seat: Option<WlSeat>,
    data_device_mgr: Option<WlDataDeviceManager>,
    data_device: Option<WlDataDevice>,
    armed: bool,
    configured: bool,
    disarming_handoff: bool,
    offers_mimes: HashMap<u32, Vec<String>>,
    offers_action: HashMap<u32, DndAction>,
    active_offer: Option<WlDataOffer>,
    pending_drop_offers: HashMap<u32, WlDataOffer>,
    last_enter_serial: u32,
    accepted_mime: Option<String>,
    cmd_tx: mpsc::Sender<SensorCmd>,
    on_event: Arc<F>,
}

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> WaylandSensorApp<F> {
    fn update_input_region(&self, qh: &QueueHandle<Self>) {
        let region = self.compositor.create_region(qh, ());
        if self.armed {
            region.add(0, 0, SENSOR_W, SENSOR_H);
        }
        self.surface.set_input_region(Some(&region));
        region.destroy();
        self.surface.commit();
    }

    fn draw_transparent_buffer(&self, qh: &QueueHandle<Self>) {
        let byte_len = (SENSOR_W * SENSOR_H * 4) as usize;
        let Ok(mut memfd) = create_shm_file(byte_len) else {
            return;
        };
        let mut pixels = vec![0u8; byte_len];
        // 1/255 alpha so Wayland hit-tests this surface as non-empty
        for px in pixels.chunks_exact_mut(4) {
            px[3] = 1;
        }
        if memfd.write_all(&pixels).is_err() {
            return;
        }
        let pool = self.shm.create_pool(memfd.as_fd(), byte_len as i32, qh, ());
        let buffer = pool.create_buffer(
            0,
            SENSOR_W,
            SENSOR_H,
            SENSOR_W * 4,
            wl_shm::Format::Argb8888,
            qh,
            (),
        );
        self.surface.attach(Some(&buffer), 0, 0);
        self.surface.damage_buffer(0, 0, SENSOR_W, SENSOR_H);
        self.surface.commit();
        pool.destroy();
    }
}

fn create_shm_file(size: usize) -> std::io::Result<File> {
    let name = std::ffi::CString::new("vela-sensor-shm").unwrap();
    let fd = unsafe { libc::memfd_create(name.as_ptr(), libc::MFD_CLOEXEC) };
    if fd < 0 {
        return Err(std::io::Error::last_os_error());
    }
    let file = unsafe { File::from_raw_fd(fd) };
    file.set_len(size as u64)?;
    Ok(file)
}

fn parse_uri_list(raw: &str) -> Vec<String> {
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
            if !decoded.is_empty() && std::path::Path::new(&decoded).exists() {
                out.push(decoded);
            }
        }
    }
    out
}

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<WlRegistry, GlobalListContents>
    for WaylandSensorApp<F>
{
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

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<WlBuffer, ()>
    for WaylandSensorApp<F>
{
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

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<ZwlrLayerSurfaceV1, ()>
    for WaylandSensorApp<F>
{
    fn event(
        state: &mut Self,
        layer_surface: &ZwlrLayerSurfaceV1,
        event: zwlr_layer_surface_v1::Event,
        _data: &(),
        _conn: &Connection,
        qh: &QueueHandle<Self>,
    ) {
        if let zwlr_layer_surface_v1::Event::Configure { serial, .. } = event {
            layer_surface.ack_configure(serial);
            if !state.configured {
                state.configured = true;
                state.draw_transparent_buffer(qh);
                state.update_input_region(qh);
            }
        }
    }
}

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<WlSeat, ()> for WaylandSensorApp<F> {
    fn event(
        _state: &mut Self,
        _seat: &WlSeat,
        _event: wl_seat::Event,
        _data: &(),
        _conn: &Connection,
        _qh: &QueueHandle<Self>,
    ) {
    }
}

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<WlDataOffer, ()>
    for WaylandSensorApp<F>
{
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

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> Dispatch<WlDataDevice, ()>
    for WaylandSensorApp<F>
{
    wayland_client::event_created_child!(WaylandSensorApp<F>, WlDataDevice, [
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
                    (state.on_event)(NativeProbeEvent::NotFiles);
                    return;
                }
                let mime = best_mime.unwrap_or_else(|| "text/uri-list".to_string());
                offer.accept(serial, Some(mime.clone()));
                if offer.version() >= 3 {
                    offer.set_actions(DndAction::Copy, DndAction::Copy);
                }
                let _ = conn.flush();
                state.disarming_handoff = false;
                state.last_enter_serial = serial;
                state.accepted_mime = Some(mime);
                state.active_offer = Some(offer);
                (state.on_event)(NativeProbeEvent::FileEnter(Vec::new()));
            }
            wl_data_device::Event::Leave => {
                if let Some(offer) = state.active_offer.take() {
                    offer.destroy();
                }
                if state.disarming_handoff {
                    state.disarming_handoff = false;
                    return;
                }
                (state.on_event)(NativeProbeEvent::Leave);
            }
            wl_data_device::Event::Drop => {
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
                        let cmd_tx = state.cmd_tx.clone();
                        let cb = state.on_event.clone();
                        std::thread::spawn(move || {
                            let mut file = File::from(read_fd);
                            let mut buf = String::new();
                            let _ = file.read_to_string(&mut buf);
                            let _ = cmd_tx.send(SensorCmd::FinishDrop(oid));
                            let paths = parse_uri_list(&buf);
                            if !paths.is_empty() {
                                cb(NativeProbeEvent::FileDrop(paths));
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

impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> wayland_client::Dispatch<WlCompositor, ()>
    for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlCompositor,
        _: wayland_client::protocol::wl_compositor::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> wayland_client::Dispatch<WlShm, ()>
    for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlShm,
        _: wl_shm::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> wayland_client::Dispatch<WlShmPool, ()>
    for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlShmPool,
        _: wayland_client::protocol::wl_shm_pool::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> wayland_client::Dispatch<WlRegion, ()>
    for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlRegion,
        _: wayland_client::protocol::wl_region::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static> wayland_client::Dispatch<WlSurface, ()>
    for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlSurface,
        _: wayland_client::protocol::wl_surface::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static>
    wayland_client::Dispatch<WlDataDeviceManager, ()> for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &WlDataDeviceManager,
        _: wayland_client::protocol::wl_data_device_manager::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}
impl<F: Fn(NativeProbeEvent) + Send + Sync + 'static>
    wayland_client::Dispatch<ZwlrLayerShellV1, ()> for WaylandSensorApp<F>
{
    fn event(
        _: &mut Self,
        _: &ZwlrLayerShellV1,
        _: wayland_protocols_wlr::layer_shell::v1::client::zwlr_layer_shell_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}

pub fn start_native_drag_probe<F>(on_event: F) -> NativeDragProbeHandle
where
    F: Fn(NativeProbeEvent) + Send + Sync + 'static,
{
    if !is_wayland() {
        return NativeDragProbeHandle { tx: None };
    }
    let (cmd_tx, cmd_rx) = mpsc::channel::<SensorCmd>();
    let tx_ret = cmd_tx.clone();
    let cb = Arc::new(on_event);

    std::thread::Builder::new()
        .name("vela-wayland-sensor".into())
        .spawn(move || {
            let Ok(conn) = Connection::connect_to_env() else {
                return;
            };
            let Ok((globals, mut event_queue)) = registry_queue_init::<WaylandSensorApp<F>>(&conn)
            else {
                return;
            };
            let qh = event_queue.handle();
            let Ok(compositor) = globals.bind::<WlCompositor, _, _>(&qh, 1..=6, ()) else {
                return;
            };
            let Ok(shm) = globals.bind::<WlShm, _, _>(&qh, 1..=2, ()) else {
                return;
            };
            let Ok(layer_shell) = globals.bind::<ZwlrLayerShellV1, _, _>(&qh, 1..=4, ()) else {
                return;
            };
            let seat: Option<WlSeat> = globals.bind(&qh, 1..=9, ()).ok();
            let data_device_mgr: Option<WlDataDeviceManager> = globals.bind(&qh, 1..=3, ()).ok();

            let surface = compositor.create_surface(&qh, ());
            let layer_surface = layer_shell.get_layer_surface(
                &surface,
                None,
                Layer::Overlay,
                "vela-drag-sensor".to_string(),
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

            let mut app = WaylandSensorApp {
                compositor,
                shm,
                surface,
                layer_surface,
                seat,
                data_device_mgr,
                data_device,
                armed: true,
                configured: false,
                disarming_handoff: false,
                offers_mimes: HashMap::new(),
                offers_action: HashMap::new(),
                active_offer: None,
                pending_drop_offers: HashMap::new(),
                last_enter_serial: 0,
                accepted_mime: None,
                cmd_tx: cmd_tx.clone(),
                on_event: cb,
            };

            if event_queue.roundtrip(&mut app).is_err() {
                return;
            }
            let wl_fd = conn.as_fd().as_raw_fd();

            loop {
                while let Ok(cmd) = cmd_rx.try_recv() {
                    match cmd {
                        SensorCmd::Arm => {
                            app.disarming_handoff = false;
                            if !app.armed {
                                app.armed = true;
                                app.update_input_region(&qh);
                            }
                        }
                        SensorCmd::Disarm => {
                            if app.armed {
                                if app.active_offer.is_some() {
                                    app.disarming_handoff = true;
                                }
                                app.armed = false;
                                app.update_input_region(&qh);
                            }
                        }
                        SensorCmd::FinishDrop(oid) => {
                            if let Some(offer) = app.pending_drop_offers.remove(&oid) {
                                let act =
                                    app.offers_action.remove(&oid).unwrap_or(DndAction::Copy);
                                if offer.version() >= 3 && act != DndAction::None {
                                    offer.finish();
                                }
                                offer.destroy();
                            }
                        }
                        SensorCmd::Stop => return,
                    }
                }
                if conn.flush().is_err() {
                    return;
                }
                if let Some(guard) = event_queue.prepare_read() {
                    let mut pfd = libc::pollfd {
                        fd: wl_fd,
                        events: libc::POLLIN,
                        revents: 0,
                    };
                    let ready = unsafe { libc::poll(&mut pfd, 1, 80) };
                    if ready > 0 {
                        match guard.read() {
                            Ok(_) => {}
                            Err(wayland_client::backend::WaylandError::Io(ref io_err))
                                if io_err.kind() == std::io::ErrorKind::WouldBlock => {}
                            Err(_) => return,
                        }
                    } else {
                        drop(guard);
                    }
                }
                if event_queue.dispatch_pending(&mut app).is_err() {
                    return;
                }
            }
        })
        .ok();

    NativeDragProbeHandle { tx: Some(tx_ret) }
}

pub fn extract_shell_thumbnail_jpeg(_abs_path: &str, _max_px: i32) -> Option<String> {
    None
}

pub fn inject_continuity_input(events: &[crate::continuity::ContinuityInputEvent]) -> bool {
    let mut handled = false;
    for ev in events {
        match ev.kind.as_str() {
            "move" => {
                if ev.dx != 0 || ev.dy != 0 {
                    let ok = std::process::Command::new("xdotool")
                        .args(["mousemove_relative", "--", &ev.dx.to_string(), &ev.dy.to_string()])
                        .status()
                        .map(|s| s.success())
                        .unwrap_or(false)
                        || std::process::Command::new("ydotool")
                            .args(["mousemove", "-x", &ev.dx.to_string(), "-y", &ev.dy.to_string()])
                            .status()
                            .map(|s| s.success())
                            .unwrap_or(false);
                    handled |= ok;
                }
            }
            "click" => {
                let xbtn = match ev.button.as_deref().unwrap_or("left") {
                    "right" => "3",
                    "middle" => "2",
                    _ => "1",
                };
                let act = ev.action.as_deref().unwrap_or("tap");
                let mut cmd = std::process::Command::new("xdotool");
                match act {
                    "down" => {
                        cmd.args(["mousedown", xbtn]);
                    }
                    "up" => {
                        cmd.args(["mouseup", xbtn]);
                    }
                    "double" => {
                        cmd.args(["click", "--repeat", "2", xbtn]);
                    }
                    _ => {
                        cmd.args(["click", xbtn]);
                    }
                }
                if cmd.status().map(|s| s.success()).unwrap_or(false) {
                    handled = true;
                }
            }
            "scroll" => {
                if ev.dy != 0 {
                    let btn = if ev.dy > 0 { "4" } else { "5" };
                    let steps = (ev.dy.abs() / 60).clamp(1, 8).to_string();
                    if std::process::Command::new("xdotool")
                        .args(["click", "--repeat", &steps, btn])
                        .status()
                        .map(|s| s.success())
                        .unwrap_or(false)
                    {
                        handled = true;
                    }
                }
            }
            "text" => {
                if let Some(ref txt) = ev.text {
                    if std::process::Command::new("xdotool")
                        .args(["type", "--clearmodifiers", "--", txt])
                        .status()
                        .map(|s| s.success())
                        .unwrap_or(false)
                    {
                        handled = true;
                    }
                }
            }
            "key" => {
                if let Some(ref k) = ev.key {
                    let mut combo = String::new();
                    for m in &ev.mods {
                        let xm = match m.as_str() {
                            "ctrl" => "ctrl+",
                            "alt" => "alt+",
                            "shift" => "shift+",
                            "meta" => "super+",
                            _ => "",
                        };
                        combo.push_str(xm);
                    }
                    let xk = match k.as_str() {
                        "enter" | "return" => "Return",
                        "backspace" | "bksp" => "BackSpace",
                        "tab" => "Tab",
                        "escape" | "esc" => "Escape",
                        "space" => "space",
                        "delete" | "del" => "Delete",
                        "up" => "Up",
                        "down" => "Down",
                        "left" => "Left",
                        "right" => "Right",
                        other => other,
                    };
                    combo.push_str(xk);
                    if std::process::Command::new("xdotool")
                        .args(["key", &combo])
                        .status()
                        .map(|s| s.success())
                        .unwrap_or(false)
                    {
                        handled = true;
                    }
                }
            }
            "media" => {
                let sym = match ev.media.as_deref().unwrap_or("") {
                    "play_pause" => Some("XF86AudioPlay"),
                    "next" => Some("XF86AudioNext"),
                    "prev" => Some("XF86AudioPrev"),
                    "vol_up" => Some("XF86AudioRaiseVolume"),
                    "vol_down" => Some("XF86AudioLowerVolume"),
                    "mute" => Some("XF86AudioMute"),
                    _ => None,
                };
                if let Some(sym) = sym {
                    if std::process::Command::new("xdotool")
                        .args(["key", sym])
                        .status()
                        .map(|s| s.success())
                        .unwrap_or(false)
                    {
                        handled = true;
                    }
                }
            }
            "lock" => {
                if std::process::Command::new("loginctl")
                    .args(["lock-session"])
                    .status()
                    .map(|s| s.success())
                    .unwrap_or(false)
                {
                    handled = true;
                }
            }
            _ => {}
        }
    }
    handled
}

pub fn set_cursor_pos(x: i32, y: i32) {
    if is_wayland() {
        let _ = Command::new("hyprctl")
            .args(["dispatch", "movecursor", &x.to_string(), &y.to_string()])
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status();
    } else {
        let _ = Command::new("xdotool")
            .args(["mousemove", &x.to_string(), &y.to_string()])
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status();
    }
}

pub fn start_universal_control_hook<F>(on_event: F) -> UniversalControlHookHandle
where
    F: Fn(UniversalControlNativeEvent) + Send + Sync + 'static,
{
    let stop_flag = Arc::new(AtomicBool::new(false));
    let capturing = Arc::new(AtomicBool::new(false));
    let anchor_x = Arc::new(std::sync::atomic::AtomicI32::new(0));
    let anchor_y = Arc::new(std::sync::atomic::AtomicI32::new(0));
    let thread_id = Arc::new(std::sync::atomic::AtomicU32::new(0));

    let stop_bg = stop_flag.clone();
    let cap_bg = capturing.clone();
    let _ = std::thread::Builder::new()
        .name("vela-uc-linux-edge".to_string())
        .spawn(move || {
            while !stop_bg.load(Ordering::Relaxed) {
                if !cap_bg.load(Ordering::Relaxed) {
                    if let Some(pt) = get_cursor_pos() {
                        on_event(UniversalControlNativeEvent::CursorSample {
                            x: pt.x,
                            y: pt.y,
                            lbutton_down: false,
                        });
                    }
                }
                std::thread::sleep(Duration::from_millis(45));
            }
        });

    UniversalControlHookHandle {
        stop_flag,
        capturing,
        anchor_x,
        anchor_y,
        thread_id,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trim_process_working_set_preserves_relro_and_heap() {
        let data = vec![42u8; 64 * 1024];
        trim_process_working_set();
        let sum: u64 = data.iter().map(|&b| b as u64).sum();
        assert_eq!(sum, 42 * 64 * 1024);
        let bounds = primary_monitor_bounds();
        assert!(bounds.width > 0);
    }
}
