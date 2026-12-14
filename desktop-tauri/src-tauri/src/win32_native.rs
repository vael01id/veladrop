//! Windows Native Win32 integration (owned by @rust-win32-worker).
//! 100% native Rust Win32 APIs — zero external helper executables.

use std::sync::atomic::{AtomicBool, AtomicIsize, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

#[derive(Debug, Clone)]
pub enum NativeProbeEvent {
    FileEnter(Vec<String>),
    DragOver(i32, i32),
    FileDrop(Vec<String>),
    NotFiles,
    Leave,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DragEdgeEvent {
    Arm,
    Leave,
    End,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ScreenBounds {
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
    pub scale_factor_x100: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CursorPoint {
    pub x: i32,
    pub y: i32,
}

pub struct DragWatcherHandle {
    pub(crate) stop_flag: Arc<AtomicBool>,
}

impl DragWatcherHandle {
    pub fn stop(&self) {
        self.stop_flag.store(true, Ordering::SeqCst);
    }
}

impl Drop for DragWatcherHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UniversalControlNativeEvent {
    CursorSample {
        x: i32,
        y: i32,
        lbutton_down: bool,
    },
    MoveDelta {
        dx: i32,
        dy: i32,
    },
    MouseButton {
        button: u8,
        down: bool,
    },
    MouseWheel {
        horizontal: bool,
        delta: i16,
    },
    Key {
        vk: u32,
        down: bool,
        ctrl: bool,
        alt: bool,
        shift: bool,
    },
    EmergencyRelease,
}

pub struct UniversalControlHookHandle {
    pub(crate) stop_flag: Arc<AtomicBool>,
    pub(crate) capturing: Arc<AtomicBool>,
    pub(crate) anchor_x: Arc<std::sync::atomic::AtomicI32>,
    pub(crate) anchor_y: Arc<std::sync::atomic::AtomicI32>,
    pub(crate) thread_id: Arc<std::sync::atomic::AtomicU32>,
}

impl UniversalControlHookHandle {
    pub fn set_capturing(&self, active: bool, anchor_x: i32, anchor_y: i32) {
        self.anchor_x.store(anchor_x, Ordering::SeqCst);
        self.anchor_y.store(anchor_y, Ordering::SeqCst);
        self.capturing.store(active, Ordering::SeqCst);
        #[cfg(windows)]
        imp::notify_uc_shield(active, anchor_x, anchor_y);
    }

    pub fn is_capturing(&self) -> bool {
        self.capturing.load(Ordering::SeqCst)
    }

    pub fn stop(&self) {
        self.capturing.store(false, Ordering::SeqCst);
        self.stop_flag.store(true, Ordering::SeqCst);
        #[cfg(windows)]
        {
            let tid = self.thread_id.load(Ordering::SeqCst);
            if tid != 0 {
                imp::post_quit_to_thread(tid);
            }
        }
    }
}

impl Drop for UniversalControlHookHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

pub struct ClipboardWatcherHandle {
    pub(crate) stop_flag: Arc<AtomicBool>,
}

impl ClipboardWatcherHandle {
    pub fn stop(&self) {
        self.stop_flag.store(true, Ordering::SeqCst);
    }
}

impl Drop for ClipboardWatcherHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

#[cfg(windows)]
mod imp {
    use super::*;
    use std::collections::{HashMap, HashSet};
    use std::ffi::OsStr;
    use std::io::Cursor;
    use std::mem::{size_of, zeroed};
    use std::os::windows::ffi::OsStrExt;
    use std::path::Path;
    use std::ptr::{copy_nonoverlapping, null_mut};
    use std::sync::mpsc;
    use std::thread;
    use std::time::{Duration, Instant};

    use image::ImageFormat;
    use windows::core::{implement, w, Error, HRESULT, PCWSTR};
    use windows::Win32::Foundation::{
        CloseHandle, BOOL, COLORREF, DRAGDROP_S_CANCEL, DRAGDROP_S_DROP,
        DRAGDROP_S_USEDEFAULTCURSORS, E_INVALIDARG, ERROR_FILE_NOT_FOUND, ERROR_SUCCESS,
        GlobalFree, HANDLE, HGLOBAL, HINSTANCE, HWND, LPARAM, LRESULT, POINT, POINTL,
        RPC_E_CHANGED_MODE, SIZE, S_FALSE, S_OK, WPARAM,
    };
    use windows::Win32::Graphics::Gdi::{
        CreateCompatibleDC, DeleteDC, DeleteObject, GetDIBits, GetMonitorInfoW, GetObjectW,
        MonitorFromPoint, BITMAP, BITMAPINFO, BITMAPINFOHEADER, BI_BITFIELDS, BI_RGB, COLOR_WINDOW,
        DIB_RGB_COLORS, HBITMAP, HBRUSH, MONITORINFO, MONITOR_DEFAULTTOPRIMARY,
    };
    use windows::Win32::System::Com::{
        CoInitializeEx, CoUninitialize, IDataObject, COINIT_APARTMENTTHREADED, DVASPECT_CONTENT,
        FORMATETC, TYMED_HGLOBAL,
    };
    use windows::Win32::System::DataExchange::{
        CloseClipboard, EmptyClipboard, GetClipboardData, GetClipboardSequenceNumber,
        IsClipboardFormatAvailable, OpenClipboard, RegisterClipboardFormatW, SetClipboardData,
    };
    use windows::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W,
        TH32CS_SNAPPROCESS,
    };
    use windows::Win32::System::Memory::{
        GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock, SetProcessWorkingSetSizeEx,
        GMEM_MOVEABLE, GMEM_ZEROINIT, SETPROCESSWORKINGSETSIZEEX_FLAGS,
    };
    use windows::Win32::System::Ole::{
        DoDragDrop, IDropSource, IDropSource_Impl, IDropTarget, IDropTarget_Impl, OleInitialize,
        OleUninitialize, RegisterDragDrop, ReleaseStgMedium, RevokeDragDrop, CF_DIB, CF_DIBV5,
        CF_HDROP, CF_UNICODETEXT, DROPEFFECT, DROPEFFECT_COPY, DROPEFFECT_LINK, DROPEFFECT_NONE,
    };
    use windows::Win32::System::ProcessStatus::EmptyWorkingSet;
    use windows::Win32::System::Shutdown::LockWorkStation;
    use windows::Win32::System::Registry::{
        RegCloseKey, RegDeleteValueW, RegGetValueW, RegOpenKeyExW, RegSetValueExW, HKEY,
        HKEY_CURRENT_USER, KEY_SET_VALUE, REG_SZ, RRF_RT_REG_DWORD, RRF_RT_REG_SZ,
    };
    use windows::Win32::System::SystemServices::{MK_LBUTTON, MODIFIERKEYS_FLAGS};
    use windows::Win32::System::Threading::{
        GetCurrentProcess, GetCurrentProcessId, GetCurrentThreadId, OpenProcess,
        PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SET_QUOTA,
    };
    use windows::Win32::UI::HiDpi::{GetDpiForMonitor, GetDpiForSystem, MDT_EFFECTIVE_DPI};
    use windows::Win32::UI::Input::{
        GetRawInputData, RegisterRawInputDevices, HRAWINPUT, RAWINPUT, RAWINPUTDEVICE,
        RAWINPUTHEADER, RIDEV_INPUTSINK, RID_INPUT, RIM_TYPEMOUSE,
    };
    use windows::Win32::UI::Input::KeyboardAndMouse::{
        GetAsyncKeyState, SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT,
        KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, MOUSEEVENTF_HWHEEL,
        MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP,
        MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_WHEEL,
        MOUSEINPUT, VIRTUAL_KEY, VK_BACK, VK_CONTROL, VK_DELETE, VK_DOWN, VK_END, VK_ESCAPE,
        VK_F1, VK_F10, VK_F11, VK_F12, VK_F2, VK_F3, VK_F4, VK_F5, VK_F6, VK_F7, VK_F8, VK_F9,
        VK_HOME, VK_LBUTTON, VK_LEFT, VK_LWIN, VK_MEDIA_NEXT_TRACK, VK_MEDIA_PLAY_PAUSE,
        VK_MEDIA_PREV_TRACK, VK_MENU, VK_NEXT, VK_PRIOR, VK_RETURN, VK_RIGHT, VK_RWIN, VK_SHIFT,
        VK_SPACE, VK_TAB, VK_UP, VK_VOLUME_DOWN, VK_VOLUME_MUTE, VK_VOLUME_UP,
    };
    use windows::Win32::UI::Shell::Common::ITEMIDLIST;
    use windows::Win32::UI::Shell::{
        DefSubclassProc, DragQueryFileW, ILClone, ILCreateFromPathW, ILFindLastID, ILFree,
        ILRemoveLastID, IShellItemImageFactory, RemoveWindowSubclass, SHChangeNotify,
        SHCreateDataObject, SHCreateItemFromParsingName, SHOpenFolderAndSelectItems,
        SetWindowSubclass, ShellExecuteW, DROPFILES, HDROP, SHCNE_UPDATEDIR, SHCNF_FLUSHNOWAIT,
        SHCNF_PATHW, SIIGBF_BIGGERSIZEOK, SIIGBF_RESIZETOFIT, SIIGBF_THUMBNAILONLY,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        CallNextHookEx, CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW,
        EnumChildWindows, GetCursorPos, GetGUIThreadInfo, GetMessageW, GetSystemMetrics,
        GetWindowLongPtrW, GetWindowThreadProcessId, IsWindow, IsWindowVisible, PostMessageW,
        PostQuitMessage, PostThreadMessageW, RegisterClassExW, SetCursor, SetCursorPos,
        SetLayeredWindowAttributes, SetTimer, SetWindowLongPtrW, SetWindowPos, SetWindowsHookExW,
        ShowWindow, SystemParametersInfoW, TranslateMessage, UnhookWindowsHookEx, KillTimer,
        GUITHREADINFO, GUI_INMOVESIZE, GWLP_USERDATA, GWL_EXSTYLE, HCURSOR, HHOOK, HTCLIENT,
        HWND_NOTOPMOST, HWND_TOPMOST, KBDLLHOOKSTRUCT, LWA_ALPHA, MA_NOACTIVATE, MSG,
        MSLLHOOKSTRUCT, SM_CXSCREEN, SM_CYSCREEN, SPI_GETWORKAREA,
        SWP_FRAMECHANGED, SWP_HIDEWINDOW, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOOWNERZORDER,
        SWP_NOSIZE, SWP_SHOWWINDOW, SW_HIDE, SW_SHOWNORMAL, SW_SHOWNOACTIVATE,
        SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS, WH_KEYBOARD_LL, WH_MOUSE_LL, WM_APP, WM_INPUT,
        WM_KEYDOWN, WM_KEYUP, WM_LBUTTONDOWN, WM_LBUTTONUP, WM_MBUTTONDOWN, WM_MBUTTONUP,
        WM_MOUSEACTIVATE, WM_MOUSEHWHEEL, WM_MOUSEMOVE, WM_MOUSEWHEEL, WM_NCDESTROY, WM_NCHITTEST,
        WM_QUIT, WM_RBUTTONDOWN, WM_RBUTTONUP, WM_SETCURSOR, WM_SYSKEYDOWN, WM_SYSKEYUP, WM_TIMER,
        WNDCLASSEXW, WS_EX_APPWINDOW, WS_EX_LAYERED,
        WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_EX_TOPMOST, WS_EX_TRANSPARENT, WS_POPUP,
    };

    const OVERLAY_SUBCLASS_UID: usize = 0x5645_4C41; // "VELA"
    const MAX_CLIPBOARD_DIB_BYTES: usize = 64 * 1024 * 1024;
    const WM_PROBE_SHOW: u32 = WM_APP + 1;
    const WM_PROBE_HIDE: u32 = WM_APP + 2;
    const WM_PROBE_STOP: u32 = WM_APP + 3;
    const WM_UC_SHIELD_SHOW: u32 = WM_APP + 10;
    const WM_UC_SHIELD_HIDE: u32 = WM_APP + 11;

    fn to_wide_null(s: &str) -> Vec<u16> {
        OsStr::new(s).encode_wide().chain(Some(0)).collect()
    }

    fn clean_abs_path(raw: &str) -> String {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return String::new();
        }
        let resolved = match std::fs::canonicalize(trimmed) {
            Ok(p) => p.to_string_lossy().into_owned(),
            Err(_) => trimmed.to_string(),
        };
        if let Some(unc) = resolved.strip_prefix(r"\\?\UNC\") {
            format!(r"\\{}", unc)
        } else if let Some(local) = resolved.strip_prefix(r"\\?\") {
            local.to_string()
        } else {
            resolved
        }
    }

    fn is_image_ext(path: &str) -> bool {
        let ext = Path::new(path)
            .extension()
            .and_then(|e| e.to_str())
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        matches!(
            ext.as_str(),
            "png" | "jpg" | "jpeg" | "bmp" | "gif" | "webp"
        )
    }

    fn primary_dpi_scale_x100() -> u32 {
        unsafe {
            let hmon = MonitorFromPoint(POINT { x: 0, y: 0 }, MONITOR_DEFAULTTOPRIMARY);
            if !hmon.is_invalid() {
                let mut dpi_x: u32 = 0;
                let mut dpi_y: u32 = 0;
                if GetDpiForMonitor(hmon, MDT_EFFECTIVE_DPI, &mut dpi_x, &mut dpi_y).is_ok()
                    && (96..=480).contains(&dpi_x)
                {
                    return ((dpi_x as f64 / 96.0) * 100.0).round() as u32;
                }
            }
            let sys_dpi = GetDpiForSystem();
            if (96..=480).contains(&sys_dpi) {
                return ((sys_dpi as f64 / 96.0) * 100.0).round() as u32;
            }
        }
        100
    }

    pub fn primary_monitor_bounds() -> ScreenBounds {
        let scale_factor_x100 = primary_dpi_scale_x100();
        unsafe {
            let hmon = MonitorFromPoint(POINT { x: 0, y: 0 }, MONITOR_DEFAULTTOPRIMARY);
            if !hmon.is_invalid() {
                let mut info = MONITORINFO {
                    cbSize: size_of::<MONITORINFO>() as u32,
                    ..Default::default()
                };
                if GetMonitorInfoW(hmon, &mut info).as_bool() {
                    let rc = info.rcMonitor;
                    return ScreenBounds {
                        x: rc.left,
                        y: rc.top,
                        width: (rc.right - rc.left).max(1),
                        height: (rc.bottom - rc.top).max(1),
                        scale_factor_x100,
                    };
                }
            }
            let w = GetSystemMetrics(SM_CXSCREEN).max(1);
            let h = GetSystemMetrics(SM_CYSCREEN).max(1);
            ScreenBounds {
                x: 0,
                y: 0,
                width: w,
                height: h,
                scale_factor_x100,
            }
        }
    }

    pub fn primary_work_area() -> ScreenBounds {
        let scale_factor_x100 = primary_dpi_scale_x100();
        unsafe {
            let hmon = MonitorFromPoint(POINT { x: 0, y: 0 }, MONITOR_DEFAULTTOPRIMARY);
            if !hmon.is_invalid() {
                let mut info = MONITORINFO {
                    cbSize: size_of::<MONITORINFO>() as u32,
                    ..Default::default()
                };
                if GetMonitorInfoW(hmon, &mut info).as_bool() {
                    let rc = info.rcWork;
                    return ScreenBounds {
                        x: rc.left,
                        y: rc.top,
                        width: (rc.right - rc.left).max(1),
                        height: (rc.bottom - rc.top).max(1),
                        scale_factor_x100,
                    };
                }
            }
            let mut rc = windows::Win32::Foundation::RECT::default();
            if SystemParametersInfoW(
                SPI_GETWORKAREA,
                0,
                Some(&mut rc as *mut _ as *mut _),
                SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
            )
            .is_ok()
            {
                return ScreenBounds {
                    x: rc.left,
                    y: rc.top,
                    width: (rc.right - rc.left).max(1),
                    height: (rc.bottom - rc.top).max(1),
                    scale_factor_x100,
                };
            }
        }
        primary_monitor_bounds()
    }

    pub fn get_cursor_pos() -> Option<CursorPoint> {
        unsafe {
            let mut pt = POINT::default();
            if GetCursorPos(&mut pt).is_ok() {
                Some(CursorPoint { x: pt.x, y: pt.y })
            } else {
                None
            }
        }
    }

    pub fn is_system_dark_mode() -> bool {
        unsafe {
            let mut value: u32 = 0;
            let mut size: u32 = size_of::<u32>() as u32;
            let status = RegGetValueW(
                HKEY_CURRENT_USER,
                w!(r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"),
                w!("AppsUseLightTheme"),
                RRF_RT_REG_DWORD,
                None,
                Some(&mut value as *mut u32 as *mut _),
                Some(&mut size),
            );
            if status == ERROR_SUCCESS {
                value == 0
            } else {
                true
            }
        }
    }

    fn is_window_move_or_size() -> bool {
        unsafe {
            let mut gti = GUITHREADINFO {
                cbSize: size_of::<GUITHREADINFO>() as u32,
                ..Default::default()
            };
            if GetGUIThreadInfo(0, &mut gti).is_ok() {
                if (gti.flags.0 & GUI_INMOVESIZE.0) != 0 || !gti.hwndMoveSize.0.is_null() {
                    return true;
                }
            }
        }
        false
    }

    /// Calibrated drag-edge geometry derived from monitor width and DPI scale:
    /// `(top_y, min_upward_px, leave_y, center_min_x, center_max_x)`.
    pub(crate) fn compute_drag_edge_metrics(primary_w: i32, scale: f64) -> (i32, i32, i32, i32, i32) {
        let s = if scale.is_finite() && scale > 0.0 {
            scale
        } else {
            1.0
        };
        let top_y = (280.0 * s).round().max(280.0) as i32;
        let min_upward_px = (16.0 * s).round().max(16.0) as i32;
        let leave_y = (420.0 * s).round().max(420.0) as i32;
        let center_min_x = (primary_w as f64 * 0.10).round() as i32;
        let center_max_x = (primary_w as f64 * 0.90).round() as i32;
        (top_y, min_upward_px, leave_y, center_min_x, center_max_x)
    }

    /// Upward-intent portal arm guard: allows grabbing a file from any Explorer row
    /// (even inside the top 180dp) and nudging it upward >= 24dp while blocking
    /// horizontal tab drags, downward drags, and window moves.
    pub(crate) fn should_arm_upward_drag(
        pt_x: i32,
        pt_y: i32,
        drag_start_y: Option<i32>,
        top_y: i32,
        min_upward_px: i32,
        center_min_x: i32,
        center_max_x: i32,
        move_size: bool,
    ) -> bool {
        if move_size {
            return false;
        }
        let Some(start_y) = drag_start_y else {
            return false;
        };
        let in_center = pt_x >= center_min_x && pt_x <= center_max_x;
        let in_top_band = pt_y >= -4 && pt_y <= top_y;
        in_center && in_top_band && (start_y - pt_y) >= min_upward_px
    }

    pub fn start_drag_edge_watcher<F>(on_event: F) -> DragWatcherHandle
    where
        F: Fn(DragEdgeEvent) + Send + Sync + 'static,
    {
        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_bg = Arc::clone(&stop_flag);

        let _ = thread::Builder::new()
            .name("vela-drag-edge".to_string())
            .spawn(move || {
                let mut in_top_arm = false;
                let mut was_lbutton_down = false;
                let mut drag_start_y: Option<i32> = None;
                let mut scale = (primary_dpi_scale_x100() as f64 / 100.0).max(1.0);
                let mut dpi_refresh_ticks: u32 = 0;

                while !stop_bg.load(Ordering::Relaxed) {
                    dpi_refresh_ticks = dpi_refresh_ticks.wrapping_add(1);
                    if dpi_refresh_ticks % 120 == 0 {
                        scale = (primary_dpi_scale_x100() as f64 / 100.0).max(1.0);
                    }

                    let mut lbutton_down = false;
                    unsafe {
                        let mut pt = POINT::default();
                        if GetCursorPos(&mut pt).is_ok() {
                            let primary_w = GetSystemMetrics(SM_CXSCREEN).max(1);
                            let (top_y, min_upward_px, leave_y, center_min_x, center_max_x) =
                                compute_drag_edge_metrics(primary_w, scale);

                            lbutton_down = (GetAsyncKeyState(VK_LBUTTON.0 as i32) as u16 & 0x8000) != 0;

                            if !in_top_arm {
                                if lbutton_down {
                                    let move_size = is_window_move_or_size();
                                    if !was_lbutton_down {
                                        drag_start_y = if move_size { None } else { Some(pt.y) };
                                    } else if move_size {
                                        drag_start_y = None;
                                    } else if should_arm_upward_drag(
                                        pt.x,
                                        pt.y,
                                        drag_start_y,
                                        top_y,
                                        min_upward_px,
                                        center_min_x,
                                        center_max_x,
                                        move_size,
                                    ) {
                                        in_top_arm = true;
                                        on_event(DragEdgeEvent::Arm);
                                    }
                                } else {
                                    drag_start_y = None;
                                }
                            } else if !lbutton_down {
                                in_top_arm = false;
                                drag_start_y = None;
                                on_event(DragEdgeEvent::End);
                            } else if pt.y > leave_y {
                                in_top_arm = false;
                                drag_start_y = None;
                                on_event(DragEdgeEvent::Leave);
                            }
                        }
                    }
                    was_lbutton_down = lbutton_down;

                    // 8ms during active drag for instant response; 24ms idle (~0% CPU)
                    let sleep_ms = if lbutton_down || in_top_arm { 8 } else { 24 };
                    thread::sleep(Duration::from_millis(sleep_ms));
                }
            });

        DragWatcherHandle { stop_flag }
    }

    unsafe extern "system" fn overlay_subclass_proc(
        hwnd: HWND,
        umsg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
        uidsubclass: usize,
        _dwrefdata: usize,
    ) -> LRESULT {
        if umsg == WM_MOUSEACTIVATE {
            // MA_NOACTIVATE (3) — NEVER MA_NOACTIVATEANDEAT (4)!
            // Delivers clicks immediately on the VERY FIRST CLICK without stealing focus.
            return LRESULT(MA_NOACTIVATE as isize);
        }
        if umsg == WM_NCDESTROY {
            let _ = RemoveWindowSubclass(hwnd, Some(overlay_subclass_proc), uidsubclass);
        }
        DefSubclassProc(hwnd, umsg, wparam, lparam)
    }

    unsafe extern "system" fn enum_install_child_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
        let cur_pid = lparam.0 as u32;
        let mut child_pid: u32 = 0;
        GetWindowThreadProcessId(hwnd, Some(&mut child_pid));
        if child_pid == cur_pid {
            let _ = SetWindowSubclass(hwnd, Some(overlay_subclass_proc), OVERLAY_SUBCLASS_UID, 0);
        }
        BOOL(1)
    }

    unsafe extern "system" fn enum_remove_child_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
        let cur_pid = lparam.0 as u32;
        let mut child_pid: u32 = 0;
        GetWindowThreadProcessId(hwnd, Some(&mut child_pid));
        if child_pid == cur_pid {
            let _ = RemoveWindowSubclass(hwnd, Some(overlay_subclass_proc), OVERLAY_SUBCLASS_UID);
        }
        BOOL(1)
    }

    pub fn install_overlay_noactivate_subclass(hwnd: isize) -> bool {
        if hwnd == 0 {
            return false;
        }
        unsafe {
            let h = HWND(hwnd as *mut _);
            if !IsWindow(h).as_bool() {
                return false;
            }
            let ok = SetWindowSubclass(h, Some(overlay_subclass_proc), OVERLAY_SUBCLASS_UID, 0)
                .as_bool();
            let cur_pid = GetCurrentProcessId();
            let _ = EnumChildWindows(h, Some(enum_install_child_proc), LPARAM(cur_pid as isize));
            ok
        }
    }

    pub fn remove_overlay_noactivate_subclass(hwnd: isize) {
        if hwnd == 0 {
            return;
        }
        unsafe {
            let h = HWND(hwnd as *mut _);
            if !IsWindow(h).as_bool() {
                return;
            }
            let cur_pid = GetCurrentProcessId();
            let _ = EnumChildWindows(h, Some(enum_remove_child_proc), LPARAM(cur_pid as isize));
            let _ = RemoveWindowSubclass(h, Some(overlay_subclass_proc), OVERLAY_SUBCLASS_UID);
        }
    }

    unsafe fn apply_overlay_ex_style(h: HWND, click_through: bool, preserve_noactivate: bool) {
        let cur = GetWindowLongPtrW(h, GWL_EXSTYLE);
        let mut next = cur | (WS_EX_LAYERED.0 as isize) | (WS_EX_TOOLWINDOW.0 as isize);
        next &= !(WS_EX_APPWINDOW.0 as isize);
        if click_through {
            next |= (WS_EX_TRANSPARENT.0 as isize) | (WS_EX_NOACTIVATE.0 as isize);
        } else {
            next &= !(WS_EX_TRANSPARENT.0 as isize);
            if !preserve_noactivate {
                next |= WS_EX_NOACTIVATE.0 as isize;
            }
        }
        if next != cur {
            SetWindowLongPtrW(h, GWL_EXSTYLE, next);
        }
    }

    pub fn is_overlay_click_through(hwnd_raw: isize) -> bool {
        if hwnd_raw == 0 {
            return true;
        }
        unsafe {
            let h = HWND(hwnd_raw as *mut _);
            if !IsWindow(h).as_bool() {
                return true;
            }
            (GetWindowLongPtrW(h, GWL_EXSTYLE) & (WS_EX_TRANSPARENT.0 as isize)) != 0
        }
    }

    pub fn set_overlay_interactive_hover(hwnd_raw: isize, interactive_hover: bool) {
        if hwnd_raw == 0 {
            return;
        }
        unsafe {
            let h = HWND(hwnd_raw as *mut _);
            if !IsWindow(h).as_bool() {
                return;
            }
            let cur = GetWindowLongPtrW(h, GWL_EXSTYLE);
            let mut next = cur | (WS_EX_LAYERED.0 as isize) | (WS_EX_TOOLWINDOW.0 as isize);
            next &= !(WS_EX_APPWINDOW.0 as isize);
            if interactive_hover {
                next &= !(WS_EX_TRANSPARENT.0 as isize);
                next &= !(WS_EX_NOACTIVATE.0 as isize);
            } else {
                next |= (WS_EX_TRANSPARENT.0 as isize) | (WS_EX_NOACTIVATE.0 as isize);
            }
            if next != cur {
                SetWindowLongPtrW(h, GWL_EXSTYLE, next);
            }
            let _ = SetWindowPos(
                h,
                HWND_TOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE
                    | SWP_NOSIZE
                    | SWP_NOACTIVATE
                    | SWP_NOOWNERZORDER
                    | SWP_FRAMECHANGED,
            );
        }
    }

    pub fn configure_overlay_window_styles(hwnd: isize, click_through: bool, topmost: bool) {
        if hwnd == 0 {
            return;
        }
        unsafe {
            let h = HWND(hwnd as *mut _);
            if !IsWindow(h).as_bool() {
                return;
            }
            apply_overlay_ex_style(h, click_through, false);
            let insert_after = if topmost { HWND_TOPMOST } else { HWND_NOTOPMOST };
            let _ = SetWindowPos(
                h,
                insert_after,
                0,
                0,
                0,
                0,
                SWP_NOMOVE
                    | SWP_NOSIZE
                    | SWP_NOACTIVATE
                    | SWP_NOOWNERZORDER
                    | SWP_FRAMECHANGED,
            );
        }
    }

    pub fn show_overlay_noactivate(
        hwnd: isize,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
        screen_saver_top: bool,
        click_through: bool,
    ) {
        show_overlay_noactivate_below(hwnd, 0, x, y, width, height, screen_saver_top, click_through);
    }

    /// Shows/positions `overlay` without stealing focus. When `above_hwnd` is a valid visible
    /// topmost window (e.g. the active native Win32 `IDropTarget` probe HWND), places `overlay`
    /// directly beneath it so OLE drag hit-testing never experiences a Z-order inversion.
    pub fn show_overlay_noactivate_below(
        hwnd: isize,
        above_hwnd: isize,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
        screen_saver_top: bool,
        click_through: bool,
    ) {
        if hwnd == 0 {
            return;
        }
        unsafe {
            let h = HWND(hwnd as *mut _);
            if !IsWindow(h).as_bool() {
                return;
            }
            // When click_through == true or screen_saver_top == true (initial arrival / Portal drag),
            // ALWAYS enforce WS_EX_NOACTIVATE. When click_through == false && !screen_saver_top
            // (preserving an already-hovered non-Portal card across sync updates), preserve the
            // current WS_EX_NOACTIVATE bit while keeping WS_EX_TRANSPARENT OFF.
            apply_overlay_ex_style(h, click_through, !click_through && !screen_saver_top);
            let w = width.max(1);
            let ht = height.max(1);
            let insert_after = if above_hwnd != 0 {
                let ah = HWND(above_hwnd as *mut _);
                if IsWindow(ah).as_bool() && IsWindowVisible(ah).as_bool() {
                    ah
                } else {
                    HWND_TOPMOST
                }
            } else {
                HWND_TOPMOST
            };
            let _ = SetWindowPos(
                h,
                insert_after,
                x,
                y,
                w,
                ht,
                SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_FRAMECHANGED,
            );
            let _ = ShowWindow(h, SW_SHOWNOACTIVATE);
            if screen_saver_top {
                let _ = SetWindowPos(
                    h,
                    insert_after,
                    x,
                    y,
                    w,
                    ht,
                    SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_NOOWNERZORDER,
                );
            }
        }
    }

    pub fn hide_overlay_click_through(hwnd: isize) {
        if hwnd == 0 {
            return;
        }
        unsafe {
            let h = HWND(hwnd as *mut _);
            if !IsWindow(h).as_bool() {
                return;
            }
            apply_overlay_ex_style(h, true, false);
            let _ = SetWindowPos(
                h,
                HWND_NOTOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE
                    | SWP_NOSIZE
                    | SWP_NOACTIVATE
                    | SWP_HIDEWINDOW
                    | SWP_NOOWNERZORDER
                    | SWP_FRAMECHANGED,
            );
            let _ = ShowWindow(h, SW_HIDE);
        }
    }

    pub fn trim_process_working_set() {
        unsafe {
            let self_handle = GetCurrentProcess();
            let _ = SetProcessWorkingSetSizeEx(
                self_handle,
                usize::MAX,
                usize::MAX,
                SETPROCESSWORKINGSETSIZEEX_FLAGS(0),
            );
            let _ = EmptyWorkingSet(self_handle);

            // Also trim direct & nested WebView2 child processes spawned by our own PID.
            let root_pid = GetCurrentProcessId();
            let Ok(snap) = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) else {
                return;
            };
            let mut children_by_parent: HashMap<u32, Vec<u32>> = HashMap::new();
            let mut entry = PROCESSENTRY32W {
                dwSize: size_of::<PROCESSENTRY32W>() as u32,
                ..Default::default()
            };
            if Process32FirstW(snap, &mut entry).is_ok() {
                loop {
                    children_by_parent
                        .entry(entry.th32ParentProcessID)
                        .or_default()
                        .push(entry.th32ProcessID);
                    if Process32NextW(snap, &mut entry).is_err() {
                        break;
                    }
                }
            }
            let _ = CloseHandle(snap);

            let mut stack = vec![root_pid];
            let mut visited = HashSet::new();
            visited.insert(root_pid);

            while let Some(pid) = stack.pop() {
                if let Some(kids) = children_by_parent.get(&pid) {
                    for &kid in kids {
                        if visited.insert(kid) {
                            stack.push(kid);
                            if let Ok(proc_h) = OpenProcess(
                                PROCESS_SET_QUOTA | PROCESS_QUERY_LIMITED_INFORMATION,
                                false,
                                kid,
                            ) {
                                let _ = SetProcessWorkingSetSizeEx(
                                    proc_h,
                                    usize::MAX,
                                    usize::MAX,
                                    SETPROCESSWORKINGSETSIZEEX_FLAGS(0),
                                );
                                let _ = EmptyWorkingSet(proc_h);
                                let _ = CloseHandle(proc_h);
                            }
                        }
                    }
                }
            }
        }
    }

    #[implement(IDropSource)]
    struct VelaDropSource;

    impl IDropSource_Impl for VelaDropSource_Impl {
        fn QueryContinueDrag(
            &self,
            fescapepressed: BOOL,
            grfkeystate: MODIFIERKEYS_FLAGS,
        ) -> HRESULT {
            if fescapepressed.as_bool() {
                return DRAGDROP_S_CANCEL;
            }
            if (grfkeystate.0 & MK_LBUTTON.0) == 0 {
                return DRAGDROP_S_DROP;
            }
            S_OK
        }

        fn GiveFeedback(&self, _dweffect: DROPEFFECT) -> HRESULT {
            DRAGDROP_S_USEDEFAULTCURSORS
        }
    }

    pub struct NativeDragProbeHandle {
        hwnd: Arc<AtomicIsize>,
        pending_rect: Arc<Mutex<(i32, i32, i32, i32)>>,
        stopped: Arc<AtomicBool>,
    }

    impl NativeDragProbeHandle {
        pub fn hwnd_raw(&self) -> isize {
            self.hwnd.load(Ordering::Acquire)
        }

        pub fn show(&self, x: i32, y: i32, width: i32, height: i32) {
            if self.stopped.load(Ordering::Acquire) {
                return;
            }
            if let Ok(mut rect) = self.pending_rect.lock() {
                *rect = (x, y, width.max(1), height.max(1));
            }
            let raw = self.hwnd.load(Ordering::Acquire);
            if raw != 0 {
                unsafe {
                    let _ = PostMessageW(HWND(raw as *mut _), WM_PROBE_SHOW, WPARAM(0), LPARAM(0));
                }
            }
        }

        pub fn hide(&self) {
            let raw = self.hwnd.load(Ordering::Acquire);
            if raw != 0 {
                unsafe {
                    let _ = PostMessageW(HWND(raw as *mut _), WM_PROBE_HIDE, WPARAM(0), LPARAM(0));
                }
            }
        }

        pub fn stop(&self) {
            if !self.stopped.swap(true, Ordering::SeqCst) {
                let raw = self.hwnd.swap(0, Ordering::SeqCst);
                if raw != 0 {
                    unsafe {
                        let _ =
                            PostMessageW(HWND(raw as *mut _), WM_PROBE_STOP, WPARAM(0), LPARAM(0));
                    }
                }
            }
        }
    }

    impl Drop for NativeDragProbeHandle {
        fn drop(&mut self) {
            self.stop();
        }
    }

    struct ProbeWndState {
        pending_rect: Arc<Mutex<(i32, i32, i32, i32)>>,
    }

    fn hdrop_formatetc() -> FORMATETC {
        FORMATETC {
            cfFormat: CF_HDROP.0,
            ptd: null_mut(),
            dwAspect: DVASPECT_CONTENT.0,
            lindex: -1,
            tymed: TYMED_HGLOBAL.0 as u32,
        }
    }

    fn data_object_has_hdrop(data_obj: &IDataObject) -> bool {
        let fmt = hdrop_formatetc();
        unsafe { data_obj.QueryGetData(&fmt) == S_OK }
    }

    fn extract_hdrop_paths(data_obj: &IDataObject) -> Vec<String> {
        let fmt = hdrop_formatetc();
        unsafe {
            let Ok(mut medium) = data_obj.GetData(&fmt) else {
                return Vec::new();
            };
            let mut paths = Vec::new();
            if (medium.tymed & (TYMED_HGLOBAL.0 as u32)) != 0 {
                let hglobal = medium.u.hGlobal;
                if !hglobal.is_invalid() {
                    let hdrop = HDROP(hglobal.0);
                    let count = DragQueryFileW(hdrop, 0xFFFF_FFFF, None);
                    for i in 0..count {
                        let len = DragQueryFileW(hdrop, i, None);
                        if len == 0 {
                            continue;
                        }
                        let mut buf = vec![0u16; (len as usize) + 1];
                        let copied = DragQueryFileW(hdrop, i, Some(&mut buf));
                        if copied > 0 {
                            let s = String::from_utf16_lossy(&buf[..copied as usize]);
                            if !s.is_empty() {
                                paths.push(s);
                            }
                        }
                    }
                }
            }
            ReleaseStgMedium(&mut medium);
            paths
        }
    }

    #[implement(IDropTarget)]
    struct NativeProbeDropTarget {
        hwnd_raw: isize,
        on_event: Arc<dyn Fn(NativeProbeEvent) + Send + Sync + 'static>,
        current_is_files: AtomicBool,
        created_at: Instant,
        last_over_ms: AtomicU64,
    }

    impl IDropTarget_Impl for NativeProbeDropTarget_Impl {
        fn DragEnter(
            &self,
            pdataobj: Option<&IDataObject>,
            _grfkeystate: MODIFIERKEYS_FLAGS,
            pt: &POINTL,
            pdweffect: *mut DROPEFFECT,
        ) -> windows::core::Result<()> {
            let is_files = pdataobj.is_some_and(data_object_has_hdrop);
            if !is_files {
                self.current_is_files.store(false, Ordering::SeqCst);
                unsafe {
                    if !pdweffect.is_null() {
                        *pdweffect = DROPEFFECT_NONE;
                    }
                    let _ = ShowWindow(HWND(self.hwnd_raw as *mut _), SW_HIDE);
                }
                (self.on_event)(NativeProbeEvent::NotFiles);
                return Ok(());
            }

            self.current_is_files.store(true, Ordering::SeqCst);
            let now_ms = (self.created_at.elapsed().as_millis() as u64).max(1);
            self.last_over_ms.store(now_ms, Ordering::Relaxed);
            let paths = pdataobj.map(extract_hdrop_paths).unwrap_or_default();
            unsafe {
                if !pdweffect.is_null() {
                    *pdweffect = DROPEFFECT_COPY;
                }
            }
            (self.on_event)(NativeProbeEvent::FileEnter(paths));
            (self.on_event)(NativeProbeEvent::DragOver(pt.x, pt.y));
            Ok(())
        }

        fn DragOver(
            &self,
            _grfkeystate: MODIFIERKEYS_FLAGS,
            pt: &POINTL,
            pdweffect: *mut DROPEFFECT,
        ) -> windows::core::Result<()> {
            let is_files = self.current_is_files.load(Ordering::SeqCst);
            let effect = if is_files {
                DROPEFFECT_COPY
            } else {
                DROPEFFECT_NONE
            };
            unsafe {
                if !pdweffect.is_null() {
                    *pdweffect = effect;
                }
            }
            if is_files {
                let now_ms = (self.created_at.elapsed().as_millis() as u64).max(1);
                let prev = self.last_over_ms.load(Ordering::Relaxed);
                if prev == 0 || now_ms.saturating_sub(prev) >= 16 {
                    self.last_over_ms.store(now_ms, Ordering::Relaxed);
                    (self.on_event)(NativeProbeEvent::DragOver(pt.x, pt.y));
                }
            }
            Ok(())
        }

        fn DragLeave(&self) -> windows::core::Result<()> {
            self.current_is_files.store(false, Ordering::SeqCst);
            unsafe {
                let _ = ShowWindow(HWND(self.hwnd_raw as *mut _), SW_HIDE);
            }
            (self.on_event)(NativeProbeEvent::Leave);
            Ok(())
        }

        fn Drop(
            &self,
            pdataobj: Option<&IDataObject>,
            _grfkeystate: MODIFIERKEYS_FLAGS,
            _pt: &POINTL,
            pdweffect: *mut DROPEFFECT,
        ) -> windows::core::Result<()> {
            self.current_is_files.store(false, Ordering::SeqCst);
            let is_files = pdataobj.is_some_and(data_object_has_hdrop);
            let paths = pdataobj.map(extract_hdrop_paths).unwrap_or_default();
            let effect = if is_files || !paths.is_empty() {
                DROPEFFECT_COPY
            } else {
                DROPEFFECT_NONE
            };
            unsafe {
                let _ = ShowWindow(HWND(self.hwnd_raw as *mut _), SW_HIDE);
                if !pdweffect.is_null() {
                    *pdweffect = effect;
                }
            }
            if is_files || !paths.is_empty() {
                (self.on_event)(NativeProbeEvent::FileDrop(paths));
            } else {
                (self.on_event)(NativeProbeEvent::NotFiles);
            }
            Ok(())
        }
    }

    unsafe extern "system" fn probe_wnd_proc(
        hwnd: HWND,
        umsg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        match umsg {
            WM_MOUSEACTIVATE => LRESULT(MA_NOACTIVATE as isize),
            WM_PROBE_SHOW => {
                let ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const ProbeWndState;
                if !ptr.is_null() {
                    let state = &*ptr;
                    if let Ok(rect) = state.pending_rect.lock() {
                        let (x, y, w, h) = *rect;
                        let _ = SetWindowPos(
                            hwnd,
                            HWND_TOPMOST,
                            x,
                            y,
                            w.max(1),
                            h.max(1),
                            SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_NOOWNERZORDER,
                        );
                        let _ = ShowWindow(hwnd, SW_SHOWNOACTIVATE);
                    }
                }
                LRESULT(0)
            }
            WM_PROBE_HIDE => {
                let _ = ShowWindow(hwnd, SW_HIDE);
                LRESULT(0)
            }
            WM_PROBE_STOP => {
                let _ = RevokeDragDrop(hwnd);
                let _ = DestroyWindow(hwnd);
                PostQuitMessage(0);
                LRESULT(0)
            }
            _ => DefWindowProcW(hwnd, umsg, wparam, lparam),
        }
    }

    pub fn start_native_drag_probe<F>(on_event: F) -> NativeDragProbeHandle
    where
        F: Fn(NativeProbeEvent) + Send + Sync + 'static,
    {
        let hwnd_slot = Arc::new(AtomicIsize::new(0));
        let pending_rect = Arc::new(Mutex::new((0, 0, 1, 1)));
        let stopped = Arc::new(AtomicBool::new(false));

        let hwnd_bg = Arc::clone(&hwnd_slot);
        let rect_bg = Arc::clone(&pending_rect);
        let on_event: Arc<dyn Fn(NativeProbeEvent) + Send + Sync + 'static> = Arc::new(on_event);
        let (ready_tx, ready_rx) = mpsc::sync_channel::<isize>(1);

        let _ = thread::Builder::new()
            .name("vela-native-probe".to_string())
            .spawn(move || unsafe {
                let ole_ok = match OleInitialize(None) {
                    Ok(()) => true,
                    Err(ref e) if e.code() == S_FALSE => true,
                    Err(_) => false,
                };
                if !ole_ok {
                    let _ = ready_tx.send(0);
                    return;
                }

                let class_name = w!("VelaNativeDragProbeClass");
                let wc = WNDCLASSEXW {
                    cbSize: size_of::<WNDCLASSEXW>() as u32,
                    lpfnWndProc: Some(probe_wnd_proc),
                    hInstance: HINSTANCE::default(),
                    hbrBackground: HBRUSH((COLOR_WINDOW.0 + 1) as *mut _),
                    lpszClassName: class_name,
                    ..Default::default()
                };
                let _ = RegisterClassExW(&wc);

                let Ok(hwnd) = CreateWindowExW(
                    WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
                    class_name,
                    w!("VelaProbe"),
                    WS_POPUP,
                    0,
                    0,
                    1,
                    1,
                    HWND::default(),
                    None,
                    HINSTANCE::default(),
                    None,
                ) else {
                    let _ = ready_tx.send(0);
                    OleUninitialize();
                    return;
                };

                // Alpha = 1/255: visually invisible while Win32 still hit-tests OLE DragEnter.
                let _ = SetLayeredWindowAttributes(hwnd, COLORREF(0), 1, LWA_ALPHA);
                let _ = ShowWindow(hwnd, SW_HIDE);

                let state_ptr = Box::into_raw(Box::new(ProbeWndState {
                    pending_rect: rect_bg,
                }));
                SetWindowLongPtrW(hwnd, GWLP_USERDATA, state_ptr as isize);

                let drop_target: IDropTarget = NativeProbeDropTarget {
                    hwnd_raw: hwnd.0 as isize,
                    on_event,
                    current_is_files: AtomicBool::new(false),
                    created_at: Instant::now(),
                    last_over_ms: AtomicU64::new(0),
                }
                .into();

                if RegisterDragDrop(hwnd, &drop_target).is_err() {
                    SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                    let _ = DestroyWindow(hwnd);
                    drop(Box::from_raw(state_ptr));
                    let _ = ready_tx.send(0);
                    OleUninitialize();
                    return;
                }

                let raw = hwnd.0 as isize;
                hwnd_bg.store(raw, Ordering::Release);
                let _ = ready_tx.send(raw);

                let mut msg = MSG::default();
                while GetMessageW(&mut msg, HWND::default(), 0, 0).as_bool() {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }

                hwnd_bg.store(0, Ordering::Release);
                if IsWindow(hwnd).as_bool() {
                    let _ = RevokeDragDrop(hwnd);
                    SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                    let _ = DestroyWindow(hwnd);
                }
                drop(Box::from_raw(state_ptr));
                OleUninitialize();
            });

        let _ = ready_rx.recv_timeout(Duration::from_millis(800));

        NativeDragProbeHandle {
            hwnd: hwnd_slot,
            pending_rect,
            stopped,
        }
    }

    pub(crate) fn create_file_data_object(abs_path: &str) -> Result<IDataObject, String> {
        unsafe {
            let wide = to_wide_null(abs_path);
            let full_pidl = ILCreateFromPathW(PCWSTR(wide.as_ptr()));
            if full_pidl.is_null() {
                return Err("ILCreateFromPathW returned null".to_string());
            }

            let parent_pidl = ILClone(full_pidl);
            if parent_pidl.is_null() {
                ILFree(Some(full_pidl));
                return Err("ILClone returned null".to_string());
            }
            let _ = ILRemoveLastID(Some(parent_pidl));
            let child_pidl = ILFindLastID(full_pidl);
            let children: [*const ITEMIDLIST; 1] = [child_pidl as *const ITEMIDLIST];

            let data_obj: Result<IDataObject, Error> =
                SHCreateDataObject(Some(parent_pidl), Some(&children), None);

            ILFree(Some(parent_pidl));
            ILFree(Some(full_pidl));

            data_obj.map_err(|e| format!("SHCreateDataObject failed: {e}"))
        }
    }

    fn run_ole_file_drag(abs_path: &str) -> Result<(), String> {
        unsafe {
            let ole_hr = OleInitialize(None);
            let need_uninit = match ole_hr {
                Ok(()) => true,
                Err(ref e) if e.code() == S_FALSE => true,
                Err(ref e) if e.code() == RPC_E_CHANGED_MODE => {
                    return Err("RPC_E_CHANGED_MODE".to_string());
                }
                Err(e) => return Err(format!("OleInitialize failed: {e}")),
            };

            let result = (|| -> Result<(), String> {
                let data_obj = create_file_data_object(abs_path)?;
                let drop_source: IDropSource = VelaDropSource.into();
                let mut effect = DROPEFFECT_NONE;

                let hr = DoDragDrop(
                    &data_obj,
                    &drop_source,
                    DROPEFFECT_COPY | DROPEFFECT_LINK,
                    &mut effect,
                );
                if hr == DRAGDROP_S_DROP || hr == DRAGDROP_S_CANCEL || hr == S_OK {
                    Ok(())
                } else {
                    Err(format!("DoDragDrop returned 0x{:08X}", hr.0 as u32))
                }
            })();

            if need_uninit {
                OleUninitialize();
            }
            result
        }
    }

    pub fn start_file_drag(file_path: &str) -> Result<(), String> {
        let abs = clean_abs_path(file_path);
        if abs.is_empty() || !Path::new(&abs).exists() {
            return Err("File does not exist".to_string());
        }
        match run_ole_file_drag(&abs) {
            Ok(()) => Ok(()),
            Err(e) if e == "RPC_E_CHANGED_MODE" => {
                // Caller is on an MTA worker thread; execute DoDragDrop on a clean STA thread.
                let abs_owned = abs;
                let handle = thread::Builder::new()
                    .name("vela-ole-drag".to_string())
                    .spawn(move || run_ole_file_drag(&abs_owned))
                    .map_err(|err| format!("spawn STA drag thread failed: {err}"))?;
                handle
                    .join()
                    .map_err(|_| "OLE drag thread panicked".to_string())?
            }
            Err(e) => Err(e),
        }
    }

    pub fn start_clipboard_watcher<F>(on_change: F) -> ClipboardWatcherHandle
    where
        F: Fn(u32) + Send + Sync + 'static,
    {
        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_bg = Arc::clone(&stop_flag);

        let _ = thread::Builder::new()
            .name("vela-clip-watch".to_string())
            .spawn(move || {
                let mut last_seq = unsafe { GetClipboardSequenceNumber() };
                while !stop_bg.load(Ordering::Relaxed) {
                    thread::sleep(Duration::from_millis(220));
                    if stop_bg.load(Ordering::Relaxed) {
                        break;
                    }
                    let seq = unsafe { GetClipboardSequenceNumber() };
                    if seq != 0 && seq != last_seq {
                        last_seq = seq;
                        on_change(seq);
                    }
                }
            });

        ClipboardWatcherHandle { stop_flag }
    }

    struct ClipboardGuard;

    impl ClipboardGuard {
        fn open() -> Option<Self> {
            for _ in 0..8 {
                if unsafe { OpenClipboard(HWND::default()).is_ok() } {
                    return Some(Self);
                }
                thread::sleep(Duration::from_millis(15));
            }
            None
        }
    }

    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            unsafe {
                let _ = CloseClipboard();
            }
        }
    }

    unsafe fn alloc_hglobal_bytes(data: &[u8]) -> Option<HGLOBAL> {
        let hmem = GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, data.len()).ok()?;
        let ptr = GlobalLock(hmem);
        if ptr.is_null() {
            let _ = GlobalFree(hmem);
            return None;
        }
        copy_nonoverlapping(data.as_ptr(), ptr as *mut u8, data.len());
        let _ = GlobalUnlock(hmem);
        Some(hmem)
    }

    unsafe fn set_clipboard_bytes(format: u32, data: &[u8]) -> bool {
        let Some(hmem) = alloc_hglobal_bytes(data) else {
            return false;
        };
        if SetClipboardData(format, HANDLE(hmem.0)).is_ok() {
            true
        } else {
            let _ = GlobalFree(hmem);
            false
        }
    }

    fn build_hdrop_bytes(paths: &[String]) -> Vec<u8> {
        let header_len = size_of::<DROPFILES>();
        let mut wide_chars: Vec<u16> = Vec::new();
        for p in paths {
            wide_chars.extend(OsStr::new(p).encode_wide());
            wide_chars.push(0);
        }
        wide_chars.push(0); // double-NUL terminator

        let mut buf = vec![0u8; header_len + wide_chars.len() * 2];
        let drop_files = DROPFILES {
            pFiles: header_len as u32,
            pt: POINT { x: 0, y: 0 },
            fNC: BOOL(0),
            fWide: BOOL(1),
        };
        unsafe {
            copy_nonoverlapping(
                &drop_files as *const DROPFILES as *const u8,
                buf.as_mut_ptr(),
                header_len,
            );
            copy_nonoverlapping(
                wide_chars.as_ptr() as *const u8,
                buf.as_mut_ptr().add(header_len),
                wide_chars.len() * 2,
            );
        }
        buf
    }

    fn encode_rgba_to_dib_bytes(img: &image::DynamicImage) -> Vec<u8> {
        let rgba = img.to_rgba8();
        let (w, h) = rgba.dimensions();
        let stride = (w as usize) * 4;
        let pixel_bytes = stride * (h as usize);
        let header_len = size_of::<BITMAPINFOHEADER>();
        let mut out = vec![0u8; header_len + pixel_bytes];

        let mut bmi: BITMAPINFOHEADER = unsafe { zeroed() };
        bmi.biSize = header_len as u32;
        bmi.biWidth = w as i32;
        bmi.biHeight = h as i32; // positive => standard bottom-up DIB
        bmi.biPlanes = 1;
        bmi.biBitCount = 32;
        bmi.biCompression = BI_RGB.0;
        bmi.biSizeImage = pixel_bytes as u32;

        unsafe {
            copy_nonoverlapping(
                &bmi as *const BITMAPINFOHEADER as *const u8,
                out.as_mut_ptr(),
                header_len,
            );
        }

        let src = rgba.as_raw();
        for y in 0..(h as usize) {
            let src_row = (h as usize - 1 - y) * stride;
            let dst_row = header_len + y * stride;
            for x in 0..(w as usize) {
                let s = src_row + x * 4;
                let d = dst_row + x * 4;
                // BGRA layout
                out[d] = src[s + 2];
                out[d + 1] = src[s + 1];
                out[d + 2] = src[s];
                out[d + 3] = src[s + 3];
            }
        }
        out
    }

    pub(crate) fn dib_bytes_to_png(dib: &[u8]) -> Option<Vec<u8>> {
        if dib.len() < size_of::<BITMAPINFOHEADER>() || dib.len() > MAX_CLIPBOARD_DIB_BYTES {
            return None;
        }
        let header_size = u32::from_le_bytes(dib[0..4].try_into().ok()?);
        if header_size < 40 || (header_size as usize) > dib.len() {
            return None;
        }
        let bit_count = u16::from_le_bytes(dib[14..16].try_into().ok()?);
        let compression = u32::from_le_bytes(dib[16..20].try_into().ok()?);
        let clr_used = u32::from_le_bytes(dib[32..36].try_into().ok()?);

        let palette_bytes: usize = if compression == BI_BITFIELDS.0 && header_size == 40 {
            12
        } else if clr_used > 0 {
            (clr_used as usize).saturating_mul(4)
        } else if bit_count <= 8 && bit_count > 0 {
            (1usize << bit_count).saturating_mul(4)
        } else {
            0
        };

        let bf_off_bits = 14u32
            .checked_add(header_size)?
            .checked_add(palette_bytes as u32)?;
        let bf_size = 14u32.checked_add(dib.len() as u32)?;

        let mut bmp = Vec::with_capacity(14 + dib.len());
        bmp.extend_from_slice(b"BM");
        bmp.extend_from_slice(&bf_size.to_le_bytes());
        bmp.extend_from_slice(&0u16.to_le_bytes());
        bmp.extend_from_slice(&0u16.to_le_bytes());
        bmp.extend_from_slice(&bf_off_bits.to_le_bytes());
        bmp.extend_from_slice(dib);

        let img = image::load_from_memory_with_format(&bmp, ImageFormat::Bmp).ok()?;
        let mut png = Vec::new();
        img.write_to(&mut Cursor::new(&mut png), ImageFormat::Png)
            .ok()?;
        Some(png)
    }

    pub fn read_clipboard_text() -> Option<String> {
        let _guard = ClipboardGuard::open()?;
        unsafe {
            if IsClipboardFormatAvailable(CF_UNICODETEXT.0 as u32).is_err() {
                return None;
            }
            let handle = GetClipboardData(CF_UNICODETEXT.0 as u32).ok()?;
            let hmem = HGLOBAL(handle.0);
            let byte_len = GlobalSize(hmem);
            if byte_len < 2 {
                return None;
            }
            let ptr = GlobalLock(hmem) as *const u16;
            if ptr.is_null() {
                return None;
            }
            let max_u16 = byte_len / 2;
            let slice = std::slice::from_raw_parts(ptr, max_u16);
            let nul_pos = slice.iter().position(|&c| c == 0).unwrap_or(max_u16);
            let text = String::from_utf16_lossy(&slice[..nul_pos]);
            let _ = GlobalUnlock(hmem);
            if text.is_empty() {
                None
            } else {
                Some(text)
            }
        }
    }

    pub fn read_clipboard_image_png() -> Option<Vec<u8>> {
        let _guard = ClipboardGuard::open()?;
        unsafe {
            // 1. Prefer registered "PNG" clipboard format (preserves exact alpha & compression)
            let png_fmt = RegisterClipboardFormatW(w!("PNG"));
            if png_fmt != 0 && IsClipboardFormatAvailable(png_fmt).is_ok() {
                if let Ok(handle) = GetClipboardData(png_fmt) {
                    let hmem = HGLOBAL(handle.0);
                    let len = GlobalSize(hmem);
                    if len >= 8 && len <= MAX_CLIPBOARD_DIB_BYTES {
                        let ptr = GlobalLock(hmem) as *const u8;
                        if !ptr.is_null() {
                            let bytes = std::slice::from_raw_parts(ptr, len).to_vec();
                            let _ = GlobalUnlock(hmem);
                            if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
                                return Some(bytes);
                            }
                        }
                    }
                }
            }

            // 2. Fallback to CF_DIB / CF_DIBV5 (Snipping Tool, Paint, PrintScreen, Win32 apps)
            for fmt in [CF_DIB.0 as u32, CF_DIBV5.0 as u32] {
                if IsClipboardFormatAvailable(fmt).is_err() {
                    continue;
                }
                if let Ok(handle) = GetClipboardData(fmt) {
                    let hmem = HGLOBAL(handle.0);
                    let len = GlobalSize(hmem);
                    if len >= size_of::<BITMAPINFOHEADER>() && len <= MAX_CLIPBOARD_DIB_BYTES {
                        let ptr = GlobalLock(hmem) as *const u8;
                        if !ptr.is_null() {
                            let dib = std::slice::from_raw_parts(ptr, len).to_vec();
                            let _ = GlobalUnlock(hmem);
                            if let Some(png) = dib_bytes_to_png(&dib) {
                                return Some(png);
                            }
                        }
                    }
                }
            }
            None
        }
    }

    pub fn write_clipboard_text(text: &str) -> bool {
        let wide = to_wide_null(text);
        let bytes = unsafe {
            std::slice::from_raw_parts(wide.as_ptr() as *const u8, wide.len() * 2)
        };
        let Some(_guard) = ClipboardGuard::open() else {
            return false;
        };
        unsafe {
            if EmptyClipboard().is_err() {
                return false;
            }
            set_clipboard_bytes(CF_UNICODETEXT.0 as u32, bytes)
        }
    }

    pub fn write_clipboard_files(paths: &[String]) -> bool {
        let mut valid: Vec<String> = Vec::new();
        let mut first_image: Option<String> = None;

        for p in paths {
            let abs = clean_abs_path(p);
            let path_ref = Path::new(&abs);
            if !abs.is_empty() && path_ref.exists() {
                if first_image.is_none() && path_ref.is_file() && is_image_ext(&abs) {
                    first_image = Some(abs.clone());
                }
                valid.push(abs);
            }
        }
        if valid.is_empty() {
            return false;
        }
        if valid.len() == 1 {
            if let Some(img_path) = first_image {
                return write_clipboard_image_file(&img_path);
            }
        }

        let hdrop = build_hdrop_bytes(&valid);
        let Some(_guard) = ClipboardGuard::open() else {
            return false;
        };
        unsafe {
            if EmptyClipboard().is_err() {
                return false;
            }
            set_clipboard_bytes(CF_HDROP.0 as u32, &hdrop)
        }
    }

    pub fn write_clipboard_image_png(png_bytes: &[u8]) -> bool {
        if png_bytes.is_empty() {
            return false;
        }
        let dib_bytes = image::load_from_memory(png_bytes)
            .ok()
            .map(|img| encode_rgba_to_dib_bytes(&img));

        let Some(_guard) = ClipboardGuard::open() else {
            return false;
        };
        unsafe {
            if EmptyClipboard().is_err() {
                return false;
            }
            let mut any_ok = false;
            let png_fmt = RegisterClipboardFormatW(w!("PNG"));
            if png_fmt != 0 && set_clipboard_bytes(png_fmt, png_bytes) {
                any_ok = true;
            }
            if let Some(ref dib) = dib_bytes {
                if set_clipboard_bytes(CF_DIB.0 as u32, dib) {
                    any_ok = true;
                }
            }
            any_ok
        }
    }

    pub fn write_clipboard_image_file(file_path: &str) -> bool {
        let abs = clean_abs_path(file_path);
        if abs.is_empty() || !Path::new(&abs).is_file() {
            return false;
        }
        let hdrop = build_hdrop_bytes(std::slice::from_ref(&abs));

        let img_payload = image::open(&abs).ok().map(|img| {
            let dib = encode_rgba_to_dib_bytes(&img);
            let mut png = Vec::new();
            let png_ok = img
                .write_to(&mut Cursor::new(&mut png), ImageFormat::Png)
                .is_ok();
            (dib, if png_ok { Some(png) } else { None })
        });

        let Some(_guard) = ClipboardGuard::open() else {
            return false;
        };
        unsafe {
            if EmptyClipboard().is_err() {
                return false;
            }
            let hdrop_ok = set_clipboard_bytes(CF_HDROP.0 as u32, &hdrop);
            let mut img_ok = false;
            if let Some((dib, maybe_png)) = img_payload {
                if let Some(png) = maybe_png {
                    let png_fmt = RegisterClipboardFormatW(w!("PNG"));
                    if png_fmt != 0 && set_clipboard_bytes(png_fmt, &png) {
                        img_ok = true;
                    }
                }
                if set_clipboard_bytes(CF_DIB.0 as u32, &dib) {
                    img_ok = true;
                }
            }
            hdrop_ok || img_ok
        }
    }

    pub fn open_path(path: &str) -> Result<(), String> {
        let clean = clean_abs_path(path);
        if clean.is_empty() {
            return Err("Empty path".to_string());
        }
        let wide = to_wide_null(&clean);
        unsafe {
            let ret = ShellExecuteW(
                HWND::default(),
                w!("open"),
                PCWSTR(wide.as_ptr()),
                PCWSTR::null(),
                PCWSTR::null(),
                SW_SHOWNORMAL,
            );
            if (ret.0 as isize) > 32 {
                Ok(())
            } else {
                Err(format!("ShellExecuteW failed with code {}", ret.0 as isize))
            }
        }
    }

    pub fn open_external_url(url: &str) -> Result<(), String> {
        let trimmed = url.trim();
        let lower = trimmed.to_ascii_lowercase();
        if !(lower.starts_with("http://") || lower.starts_with("https://")) {
            return Err("Only http:// and https:// URLs are permitted".to_string());
        }
        let wide = to_wide_null(trimmed);
        unsafe {
            let ret = ShellExecuteW(
                HWND::default(),
                w!("open"),
                PCWSTR(wide.as_ptr()),
                PCWSTR::null(),
                PCWSTR::null(),
                SW_SHOWNORMAL,
            );
            if (ret.0 as isize) > 32 {
                Ok(())
            } else {
                Err(format!("ShellExecuteW failed with code {}", ret.0 as isize))
            }
        }
    }

    pub fn launch_installer_exe(path: &str) -> Result<(), String> {
        let clean = clean_abs_path(path);
        if clean.is_empty() {
            return Err("Empty installer path".to_string());
        }
        if !clean.to_ascii_lowercase().ends_with(".exe") {
            return Err("Installer must be an .exe file".to_string());
        }
        let p = std::path::Path::new(&clean);
        if !p.is_file() {
            return Err("Installer file not found".to_string());
        }
        let parent_dir = p
            .parent()
            .map(|dir| dir.to_string_lossy().into_owned())
            .unwrap_or_default();
        let wide_path = to_wide_null(&clean);
        let wide_dir = if parent_dir.is_empty() {
            None
        } else {
            Some(to_wide_null(&parent_dir))
        };
        unsafe {
            let ret = ShellExecuteW(
                HWND::default(),
                w!("open"),
                PCWSTR(wide_path.as_ptr()),
                PCWSTR::null(),
                wide_dir
                    .as_ref()
                    .map(|w| PCWSTR(w.as_ptr()))
                    .unwrap_or(PCWSTR::null()),
                SW_SHOWNORMAL,
            );
            if (ret.0 as isize) > 32 {
                Ok(())
            } else {
                Err(format!(
                    "Failed to launch installer (ShellExecuteW code {})",
                    ret.0 as isize
                ))
            }
        }
    }

    pub fn reveal_in_folder(path: &str) -> Result<(), String> {
        let clean = clean_abs_path(path);
        if clean.is_empty() {
            return Err("Empty path".to_string());
        }
        unsafe {
            let com_hr = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
            let need_uninit = com_hr == S_OK || com_hr == S_FALSE;
            let wide = to_wide_null(&clean);
            let pidl = ILCreateFromPathW(PCWSTR(wide.as_ptr()));
            let shell_res = if !pidl.is_null() {
                let res = SHOpenFolderAndSelectItems(pidl, None, 0);
                ILFree(Some(pidl));
                res
            } else {
                Err(Error::from_hresult(E_INVALIDARG))
            };
            if need_uninit {
                CoUninitialize();
            }

            if shell_res.is_ok() {
                return Ok(());
            }

            // Fallback via explorer.exe /select,"<path>"
            let params = to_wide_null(&format!("/select,\"{}\"", clean));
            let ret = ShellExecuteW(
                HWND::default(),
                w!("open"),
                w!("explorer.exe"),
                PCWSTR(params.as_ptr()),
                PCWSTR::null(),
                SW_SHOWNORMAL,
            );
            if (ret.0 as isize) > 32 {
                Ok(())
            } else {
                Err(format!(
                    "reveal_in_folder failed (SHOpenFolderAndSelectItems + fallback {})",
                    ret.0 as isize
                ))
            }
        }
    }

    pub fn refresh_explorer(folder_path: &str) {
        let clean = clean_abs_path(folder_path);
        if clean.is_empty() || !Path::new(&clean).exists() {
            return;
        }
        let wide = to_wide_null(&clean);
        unsafe {
            SHChangeNotify(
                SHCNE_UPDATEDIR,
                SHCNF_PATHW | SHCNF_FLUSHNOWAIT,
                Some(wide.as_ptr() as *const _),
                None,
            );
        }
    }

    pub fn set_start_on_login(enabled: bool, exe_path: &str) -> Result<(), String> {
        unsafe {
            let mut hkey = HKEY::default();
            let open_status = RegOpenKeyExW(
                HKEY_CURRENT_USER,
                w!(r"Software\Microsoft\Windows\CurrentVersion\Run"),
                0,
                KEY_SET_VALUE,
                &mut hkey,
            );
            if open_status != ERROR_SUCCESS {
                return Err(format!("RegOpenKeyExW failed: {:?}", open_status));
            }

            let res = if enabled {
                let cleaned = exe_path.trim().trim_matches('"');
                if cleaned.is_empty() {
                    Err("Empty executable path".to_string())
                } else {
                    let quoted = format!("\"{}\"", cleaned);
                    let wide = to_wide_null(&quoted);
                    let bytes = std::slice::from_raw_parts(
                        wide.as_ptr() as *const u8,
                        wide.len() * 2,
                    );
                    let status = RegSetValueExW(hkey, w!("Vela"), 0, REG_SZ, Some(bytes));
                    if status == ERROR_SUCCESS {
                        Ok(())
                    } else {
                        Err(format!("RegSetValueExW failed: {:?}", status))
                    }
                }
            } else {
                let status = RegDeleteValueW(hkey, w!("Vela"));
                if status == ERROR_SUCCESS || status == ERROR_FILE_NOT_FOUND {
                    Ok(())
                } else {
                    Err(format!("RegDeleteValueW failed: {:?}", status))
                }
            };

            let _ = RegCloseKey(hkey);
            res
        }
    }

    /// Extracts a real Windows Explorer thumbnail (video frame, photo, HEIC, PDF) via
    /// `IShellItemImageFactory::GetImage` in `<5ms` from Shell's thumbnail cache.
    /// Uses `SIIGBF_THUMBNAILONLY` so generic files cleanly fall back to Vela's obsidian vector card.
    pub fn extract_shell_thumbnail_jpeg(abs_path: &str, max_px: i32) -> Option<String> {
        use base64::Engine;
        let p = Path::new(abs_path);
        if abs_path.is_empty() || !p.is_file() {
            return None;
        }
        let dim = max_px.clamp(64, 512);
        let wide = to_wide_null(abs_path);

        unsafe {
            let hr = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
            let should_uninit = hr.is_ok();
            struct ComGuard(bool);
            impl Drop for ComGuard {
                fn drop(&mut self) {
                    if self.0 {
                        unsafe { CoUninitialize() };
                    }
                }
            }
            let _com_guard = ComGuard(should_uninit);

            let factory: IShellItemImageFactory =
                SHCreateItemFromParsingName(PCWSTR(wide.as_ptr()), None).ok()?;
            let hbmp: HBITMAP = factory
                .GetImage(
                    SIZE { cx: dim, cy: dim },
                    SIIGBF_THUMBNAILONLY | SIIGBF_BIGGERSIZEOK | SIIGBF_RESIZETOFIT,
                )
                .ok()?;
            if hbmp.0.is_null() {
                return None;
            }
            struct BmpGuard(HBITMAP);
            impl Drop for BmpGuard {
                fn drop(&mut self) {
                    unsafe {
                        let _ = DeleteObject(self.0);
                    }
                }
            }
            let _bmp_guard = BmpGuard(hbmp);

            let mut bm: BITMAP = zeroed();
            if GetObjectW(
                hbmp,
                size_of::<BITMAP>() as i32,
                Some(&mut bm as *mut BITMAP as *mut _),
            ) == 0
            {
                return None;
            }
            let w = bm.bmWidth;
            let h = bm.bmHeight.abs();
            if w <= 0 || h <= 0 || w > 2048 || h > 2048 {
                return None;
            }

            let hdc = CreateCompatibleDC(None);
            if hdc.0.is_null() {
                return None;
            }
            struct DcGuard(windows::Win32::Graphics::Gdi::HDC);
            impl Drop for DcGuard {
                fn drop(&mut self) {
                    unsafe {
                        let _ = DeleteDC(self.0);
                    }
                }
            }
            let _dc_guard = DcGuard(hdc);

            let mut bmi: BITMAPINFO = zeroed();
            bmi.bmiHeader.biSize = size_of::<BITMAPINFOHEADER>() as u32;
            bmi.bmiHeader.biWidth = w;
            bmi.bmiHeader.biHeight = -h; // top-down DIB
            bmi.bmiHeader.biPlanes = 1;
            bmi.bmiHeader.biBitCount = 32;
            bmi.bmiHeader.biCompression = BI_RGB.0;

            let mut bgra = vec![0u8; (w as usize) * (h as usize) * 4];
            let scanlines = GetDIBits(
                hdc,
                hbmp,
                0,
                h as u32,
                Some(bgra.as_mut_ptr() as *mut _),
                &mut bmi,
                DIB_RGB_COLORS,
            );
            if scanlines == 0 {
                return None;
            }

            let mut rgb = Vec::with_capacity((w as usize) * (h as usize) * 3);
            for px in bgra.chunks_exact(4) {
                rgb.push(px[2]);
                rgb.push(px[1]);
                rgb.push(px[0]);
            }
            let img = image::RgbImage::from_raw(w as u32, h as u32, rgb)?;
            let mut jpeg = Vec::with_capacity(12 * 1024);
            let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 82);
            enc.encode_image(&img).ok()?;
            Some(format!(
                "data:image/jpeg;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(&jpeg)
            ))
        }
    }

    pub fn is_start_on_login_enabled() -> bool {
        unsafe {
            let mut size: u32 = 0;
            let status = RegGetValueW(
                HKEY_CURRENT_USER,
                w!(r"Software\Microsoft\Windows\CurrentVersion\Run"),
                w!("Vela"),
                RRF_RT_REG_SZ,
                None,
                None,
                Some(&mut size),
            );
            status == ERROR_SUCCESS && size > 2
        }
    }

    fn make_mouse_input(dx: i32, dy: i32, mouse_data: u32, flags: windows::Win32::UI::Input::KeyboardAndMouse::MOUSE_EVENT_FLAGS) -> INPUT {
        INPUT {
            r#type: INPUT_MOUSE,
            Anonymous: INPUT_0 {
                mi: MOUSEINPUT {
                    dx,
                    dy,
                    mouseData: mouse_data,
                    dwFlags: flags,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        }
    }

    fn make_vk_input(vk: VIRTUAL_KEY, key_up: bool, extended: bool) -> INPUT {
        let mut flags = windows::Win32::UI::Input::KeyboardAndMouse::KEYBD_EVENT_FLAGS(0);
        if key_up {
            flags |= KEYEVENTF_KEYUP;
        }
        if extended {
            flags |= KEYEVENTF_EXTENDEDKEY;
        }
        INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: vk,
                    wScan: 0,
                    dwFlags: flags,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        }
    }

    fn map_named_vk(name: &str) -> Option<(VIRTUAL_KEY, bool)> {
        match name {
            "enter" | "return" => Some((VK_RETURN, false)),
            "backspace" | "bksp" => Some((VK_BACK, false)),
            "tab" => Some((VK_TAB, false)),
            "escape" | "esc" => Some((VK_ESCAPE, false)),
            "space" => Some((VK_SPACE, false)),
            "delete" | "del" => Some((VK_DELETE, true)),
            "home" => Some((VK_HOME, true)),
            "end" => Some((VK_END, true)),
            "pageup" | "pgup" => Some((VK_PRIOR, true)),
            "pagedown" | "pgdn" => Some((VK_NEXT, true)),
            "up" => Some((VK_UP, true)),
            "down" => Some((VK_DOWN, true)),
            "left" => Some((VK_LEFT, true)),
            "right" => Some((VK_RIGHT, true)),
            "f1" => Some((VK_F1, false)),
            "f2" => Some((VK_F2, false)),
            "f3" => Some((VK_F3, false)),
            "f4" => Some((VK_F4, false)),
            "f5" => Some((VK_F5, false)),
            "f6" => Some((VK_F6, false)),
            "f7" => Some((VK_F7, false)),
            "f8" => Some((VK_F8, false)),
            "f9" => Some((VK_F9, false)),
            "f10" => Some((VK_F10, false)),
            "f11" => Some((VK_F11, false)),
            "f12" => Some((VK_F12, false)),
            other if other.len() == 1 => {
                let b = other.as_bytes()[0];
                if b.is_ascii_lowercase() {
                    Some((VIRTUAL_KEY((b - b'a' + 0x41) as u16), false))
                } else if b.is_ascii_digit() {
                    Some((VIRTUAL_KEY(b as u16), false))
                } else {
                    None
                }
            }
            _ => None,
        }
    }

    pub fn inject_continuity_input(events: &[crate::continuity::ContinuityInputEvent]) -> bool {
        let mut batch: Vec<INPUT> = Vec::with_capacity(events.len() * 4);
        let mut want_lock = false;

        for ev in events {
            match ev.kind.as_str() {
                "move" => {
                    if ev.dx != 0 || ev.dy != 0 {
                        batch.push(make_mouse_input(ev.dx, ev.dy, 0, MOUSEEVENTF_MOVE));
                    }
                }
                "click" => {
                    let (down_flag, up_flag) = match ev.button.as_deref().unwrap_or("left") {
                        "right" => (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
                        "middle" => (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
                        _ => (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
                    };
                    match ev.action.as_deref().unwrap_or("tap") {
                        "down" => batch.push(make_mouse_input(0, 0, 0, down_flag)),
                        "up" => batch.push(make_mouse_input(0, 0, 0, up_flag)),
                        "double" => {
                            batch.push(make_mouse_input(0, 0, 0, down_flag));
                            batch.push(make_mouse_input(0, 0, 0, up_flag));
                            batch.push(make_mouse_input(0, 0, 0, down_flag));
                            batch.push(make_mouse_input(0, 0, 0, up_flag));
                        }
                        _ => {
                            batch.push(make_mouse_input(0, 0, 0, down_flag));
                            batch.push(make_mouse_input(0, 0, 0, up_flag));
                        }
                    }
                }
                "scroll" => {
                    if ev.dy != 0 {
                        batch.push(make_mouse_input(0, 0, ev.dy as u32, MOUSEEVENTF_WHEEL));
                    }
                    if ev.dx != 0 {
                        batch.push(make_mouse_input(0, 0, ev.dx as u32, MOUSEEVENTF_HWHEEL));
                    }
                }
                "text" => {
                    if let Some(ref txt) = ev.text {
                        for ch in txt.encode_utf16() {
                            if ch == '\n' as u16 || ch == '\r' as u16 {
                                batch.push(make_vk_input(VK_RETURN, false, false));
                                batch.push(make_vk_input(VK_RETURN, true, false));
                            } else {
                                batch.push(INPUT {
                                    r#type: INPUT_KEYBOARD,
                                    Anonymous: INPUT_0 {
                                        ki: KEYBDINPUT {
                                            wVk: VIRTUAL_KEY(0),
                                            wScan: ch,
                                            dwFlags: KEYEVENTF_UNICODE,
                                            time: 0,
                                            dwExtraInfo: 0,
                                        },
                                    },
                                });
                                batch.push(INPUT {
                                    r#type: INPUT_KEYBOARD,
                                    Anonymous: INPUT_0 {
                                        ki: KEYBDINPUT {
                                            wVk: VIRTUAL_KEY(0),
                                            wScan: ch,
                                            dwFlags: KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
                                            time: 0,
                                            dwExtraInfo: 0,
                                        },
                                    },
                                });
                            }
                        }
                    }
                }
                "key" => {
                    if let Some((vk, ext)) = ev.key.as_deref().and_then(map_named_vk) {
                        let mod_vks: Vec<VIRTUAL_KEY> = ev
                            .mods
                            .iter()
                            .filter_map(|m| match m.as_str() {
                                "ctrl" => Some(VK_CONTROL),
                                "alt" => Some(VK_MENU),
                                "shift" => Some(VK_SHIFT),
                                "meta" => Some(VK_LWIN),
                                _ => None,
                            })
                            .collect();
                        for &mvk in &mod_vks {
                            batch.push(make_vk_input(mvk, false, mvk == VK_LWIN));
                        }
                        batch.push(make_vk_input(vk, false, ext));
                        batch.push(make_vk_input(vk, true, ext));
                        for &mvk in mod_vks.iter().rev() {
                            batch.push(make_vk_input(mvk, true, mvk == VK_LWIN));
                        }
                    }
                }
                "media" => {
                    let vk = match ev.media.as_deref().unwrap_or("") {
                        "play_pause" => Some(VK_MEDIA_PLAY_PAUSE),
                        "next" => Some(VK_MEDIA_NEXT_TRACK),
                        "prev" => Some(VK_MEDIA_PREV_TRACK),
                        "vol_up" => Some(VK_VOLUME_UP),
                        "vol_down" => Some(VK_VOLUME_DOWN),
                        "mute" => Some(VK_VOLUME_MUTE),
                        _ => None,
                    };
                    if let Some(vk) = vk {
                        batch.push(make_vk_input(vk, false, true));
                        batch.push(make_vk_input(vk, true, true));
                    }
                }
                "lock" => {
                    want_lock = true;
                }
                _ => {}
            }
        }

        let mut ok = true;
        if !batch.is_empty() {
            let sent = unsafe { SendInput(&batch, size_of::<INPUT>() as i32) };
            ok = sent > 0;
        }
        if want_lock {
            let _ = unsafe { LockWorkStation() };
        }
        ok
    }

    pub fn set_cursor_pos(x: i32, y: i32) {
        unsafe {
            let _ = SetCursorPos(x, y);
        }
    }

    pub(super) fn post_quit_to_thread(tid: u32) {
        unsafe {
            let _ = PostThreadMessageW(tid, WM_QUIT, WPARAM(0), LPARAM(0));
        }
    }

    struct UcHookContext {
        capturing: Arc<AtomicBool>,
        anchor_x: Arc<std::sync::atomic::AtomicI32>,
        anchor_y: Arc<std::sync::atomic::AtomicI32>,
        raw_input_active: Arc<AtomicBool>,
        shield_hwnd: Arc<std::sync::atomic::AtomicIsize>,
        tx: mpsc::Sender<UniversalControlNativeEvent>,
    }

    static UC_HOOK_CTX: Mutex<Option<Arc<UcHookContext>>> = Mutex::new(None);

    pub(super) fn notify_uc_shield(active: bool, x: i32, y: i32) {
        if let Ok(guard) = UC_HOOK_CTX.lock() {
            if let Some(ctx) = guard.as_ref() {
                let raw = ctx.shield_hwnd.load(Ordering::Acquire);
                if raw != 0 {
                    let hwnd = HWND(raw as *mut _);
                    let msg = if active {
                        WM_UC_SHIELD_SHOW
                    } else {
                        WM_UC_SHIELD_HIDE
                    };
                    unsafe {
                        let _ = PostMessageW(hwnd, msg, WPARAM(x as isize as usize), LPARAM(y as isize));
                    }
                }
            }
        }
    }

    fn is_point_near_primary_edge(pt: POINT) -> bool {
        unsafe {
            let hmon = MonitorFromPoint(POINT { x: 0, y: 0 }, MONITOR_DEFAULTTOPRIMARY);
            let (left, top, right, bottom) = if !hmon.is_invalid() {
                let mut info = MONITORINFO {
                    cbSize: size_of::<MONITORINFO>() as u32,
                    ..Default::default()
                };
                if GetMonitorInfoW(hmon, &mut info).as_bool() {
                    let rc = info.rcMonitor;
                    (rc.left, rc.top, rc.right, rc.bottom)
                } else {
                    (0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN))
                }
            } else {
                (0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN))
            };
            pt.x <= left + 4 || pt.x >= right - 5 || pt.y <= top + 4 || pt.y >= bottom - 5
        }
    }

    unsafe extern "system" fn uc_raw_input_wnd_proc(
        hwnd: HWND,
        msg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        match msg {
            WM_SETCURSOR => {
                let _ = SetCursor(HCURSOR::default());
                return LRESULT(1);
            }
            WM_MOUSEACTIVATE => {
                return LRESULT(MA_NOACTIVATE as isize);
            }
            WM_NCHITTEST => {
                return LRESULT(HTCLIENT as isize);
            }
            WM_UC_SHIELD_SHOW => {
                let ax = wparam.0 as isize as i32;
                let ay = lparam.0 as i32;
                let _ = SetWindowPos(
                    hwnd,
                    HWND_TOPMOST,
                    ax - 32,
                    ay - 32,
                    64,
                    64,
                    SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_NOOWNERZORDER,
                );
                // 1px hop forces win32k to re-hit-test VelaUcCursorShield and fire WM_SETCURSOR(NULL)
                let _ = SetCursorPos(ax - 1, ay);
                let _ = SetCursorPos(ax, ay);
                let _ = SetCursor(HCURSOR::default());
                return LRESULT(0);
            }
            WM_UC_SHIELD_HIDE => {
                let px = wparam.0 as isize as i32;
                let py = lparam.0 as i32;
                let _ = ShowWindow(hwnd, SW_HIDE);
                if px != 0 || py != 0 {
                    let _ = SetCursorPos(px, py);
                } else {
                    let mut cur = POINT::default();
                    if GetCursorPos(&mut cur).is_ok() {
                        let _ = SetCursorPos(cur.x, cur.y);
                    }
                }
                return LRESULT(0);
            }
            WM_INPUT => {
                if let Ok(guard) = UC_HOOK_CTX.try_lock() {
                    if let Some(ctx) = guard.as_ref() {
                        if ctx.capturing.load(Ordering::Acquire) {
                            let mut cur = POINT::default();
                            let pinned_at_edge =
                                GetCursorPos(&mut cur).is_ok() && is_point_near_primary_edge(cur);
                            if pinned_at_edge {
                                let mut raw = RAWINPUT::default();
                                let mut size = size_of::<RAWINPUT>() as u32;
                                let res = GetRawInputData(
                                    HRAWINPUT(lparam.0 as *mut _),
                                    RID_INPUT,
                                    Some(&mut raw as *mut _ as *mut _),
                                    &mut size,
                                    size_of::<RAWINPUTHEADER>() as u32,
                                );
                                if res != u32::MAX && raw.header.dwType == RIM_TYPEMOUSE.0 {
                                    let mouse = raw.data.mouse;
                                    // MOUSE_MOVE_ABSOLUTE == 0x01
                                    let is_abs = (mouse.usFlags.0 & 0x01) != 0;
                                    if !is_abs && (mouse.lLastX != 0 || mouse.lLastY != 0) {
                                        ctx.raw_input_active.store(true, Ordering::Relaxed);
                                        let _ = ctx.tx.send(
                                            UniversalControlNativeEvent::MoveDelta {
                                                dx: mouse.lLastX,
                                                dy: mouse.lLastY,
                                            },
                                        );
                                    }
                                }
                            } else {
                                ctx.raw_input_active.store(false, Ordering::Relaxed);
                            }
                        } else {
                            ctx.raw_input_active.store(false, Ordering::Relaxed);
                        }
                    }
                }
            }
            _ => {}
        }
        DefWindowProcW(hwnd, msg, wparam, lparam)
    }

    unsafe extern "system" fn uc_mouse_hook_proc(
        code: i32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        if code >= 0 {
            if let Ok(guard) = UC_HOOK_CTX.try_lock() {
                if let Some(ctx) = guard.as_ref() {
                    let info = &*(lparam.0 as *const MSLLHOOKSTRUCT);
                    let msg = wparam.0 as u32;
                    let is_capturing = ctx.capturing.load(Ordering::Acquire);
                    if !is_capturing {
                        if msg == WM_MOUSEMOVE {
                            let ldown =
                                (GetAsyncKeyState(VK_LBUTTON.0 as i32) as u16 & 0x8000) != 0;
                            let _ = ctx.tx.send(UniversalControlNativeEvent::CursorSample {
                                x: info.pt.x,
                                y: info.pt.y,
                                lbutton_down: ldown,
                            });
                        }
                    } else {
                        match msg {
                            WM_MOUSEMOVE => {
                                // Use live GetCursorPos as reference so anchor races or UIPI
                                // failures never produce stale huge jumps (>350px) that drop motion.
                                let mut cur = POINT::default();
                                let has_cur = GetCursorPos(&mut cur).is_ok();
                                let (ax, ay) = if has_cur {
                                    (cur.x, cur.y)
                                } else {
                                    (
                                        ctx.anchor_x.load(Ordering::Relaxed),
                                        ctx.anchor_y.load(Ordering::Relaxed),
                                    )
                                };
                                let pinned = has_cur && is_point_near_primary_edge(cur);
                                if pinned {
                                    let target_x = ctx.anchor_x.load(Ordering::Relaxed);
                                    let target_y = ctx.anchor_y.load(Ordering::Relaxed);
                                    let _ = SetCursorPos(target_x, target_y);
                                }
                                // When pinned at a screen edge (e.g. elevated window blocked SetCursorPos),
                                // Raw Input WM_INPUT takes over unclamped deltas for physical mice.
                                if !(pinned && ctx.raw_input_active.load(Ordering::Relaxed)) {
                                    let dx = info.pt.x - ax;
                                    let dy = info.pt.y - ay;
                                    if dx != 0 || dy != 0 {
                                        let _ = ctx
                                            .tx
                                            .send(UniversalControlNativeEvent::MoveDelta { dx, dy });
                                    }
                                }
                                return LRESULT(1);
                            }
                            WM_LBUTTONDOWN => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 1,
                                    down: true,
                                });
                                return LRESULT(1);
                            }
                            WM_LBUTTONUP => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 1,
                                    down: false,
                                });
                                return LRESULT(1);
                            }
                            WM_RBUTTONDOWN => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 2,
                                    down: true,
                                });
                                return LRESULT(1);
                            }
                            WM_RBUTTONUP => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 2,
                                    down: false,
                                });
                                return LRESULT(1);
                            }
                            WM_MBUTTONDOWN => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 4,
                                    down: true,
                                });
                                return LRESULT(1);
                            }
                            WM_MBUTTONUP => {
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseButton {
                                    button: 4,
                                    down: false,
                                });
                                return LRESULT(1);
                            }
                            WM_MOUSEWHEEL => {
                                let delta = ((info.mouseData >> 16) & 0xFFFF) as i16;
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseWheel {
                                    horizontal: false,
                                    delta,
                                });
                                return LRESULT(1);
                            }
                            WM_MOUSEHWHEEL => {
                                let delta = ((info.mouseData >> 16) & 0xFFFF) as i16;
                                let _ = ctx.tx.send(UniversalControlNativeEvent::MouseWheel {
                                    horizontal: true,
                                    delta,
                                });
                                return LRESULT(1);
                            }
                            _ => {}
                        }
                    }
                }
            }
        }
        CallNextHookEx(HHOOK::default(), code, wparam, lparam)
    }

    unsafe extern "system" fn uc_keyboard_hook_proc(
        code: i32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        if code >= 0 {
            if let Ok(guard) = UC_HOOK_CTX.try_lock() {
                if let Some(ctx) = guard.as_ref() {
                    if ctx.capturing.load(Ordering::Relaxed) {
                        let info = &*(lparam.0 as *const KBDLLHOOKSTRUCT);
                        let msg = wparam.0 as u32;
                        let down = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
                        let up = msg == WM_KEYUP || msg == WM_SYSKEYUP;
                        if down || up {
                            let vk = info.vkCode;
                            let ctrl =
                                (GetAsyncKeyState(VK_CONTROL.0 as i32) as u16 & 0x8000) != 0;
                            let alt = (GetAsyncKeyState(VK_MENU.0 as i32) as u16 & 0x8000) != 0;
                            let shift =
                                (GetAsyncKeyState(VK_SHIFT.0 as i32) as u16 & 0x8000) != 0;

                            // Emergency release: Win key, Alt+Tab, or Ctrl+Alt+Escape / Ctrl+Escape
                            let is_emergency = vk == VK_LWIN.0 as u32
                                || vk == VK_RWIN.0 as u32
                                || (vk == VK_TAB.0 as u32 && alt)
                                || (vk == VK_ESCAPE.0 as u32 && ctrl);
                            if is_emergency {
                                ctx.capturing.store(false, Ordering::SeqCst);
                                let sh = ctx.shield_hwnd.load(Ordering::Acquire);
                                if sh != 0 {
                                    let _ = PostMessageW(
                                        HWND(sh as *mut _),
                                        WM_UC_SHIELD_HIDE,
                                        WPARAM(0),
                                        LPARAM(0),
                                    );
                                }
                                let _ = ctx.tx.send(UniversalControlNativeEvent::EmergencyRelease);
                                return CallNextHookEx(HHOOK::default(), code, wparam, lparam);
                            }

                            let _ = ctx.tx.send(UniversalControlNativeEvent::Key {
                                vk,
                                down,
                                ctrl,
                                alt,
                                shift,
                            });
                            return LRESULT(1);
                        }
                    }
                }
            }
        }
        CallNextHookEx(HHOOK::default(), code, wparam, lparam)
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

        let (tx, rx) = mpsc::channel::<UniversalControlNativeEvent>();
        let stop_dispatch = stop_flag.clone();
        let _ = thread::Builder::new()
            .name("vela-uc-dispatch".to_string())
            .spawn(move || {
                const MOVE_PACING: Duration = Duration::from_millis(8);
                let mut acc_dx: i32 = 0;
                let mut acc_dy: i32 = 0;
                let mut last_flush = std::time::Instant::now() - MOVE_PACING;
                while !stop_dispatch.load(Ordering::Relaxed) {
                    let wait = if acc_dx != 0 || acc_dy != 0 {
                        MOVE_PACING.saturating_sub(last_flush.elapsed())
                    } else {
                        Duration::from_millis(80)
                    };
                    match rx.recv_timeout(wait) {
                        Ok(UniversalControlNativeEvent::MoveDelta { dx, dy }) => {
                            acc_dx = acc_dx.saturating_add(dx);
                            acc_dy = acc_dy.saturating_add(dy);
                            if last_flush.elapsed() >= MOVE_PACING {
                                let (fx, fy) = (acc_dx, acc_dy);
                                acc_dx = 0;
                                acc_dy = 0;
                                last_flush = std::time::Instant::now();
                                on_event(UniversalControlNativeEvent::MoveDelta { dx: fx, dy: fy });
                            }
                        }
                        Ok(ev) => {
                            // Flush accumulated motion immediately before clicks/scrolls/keys (0ms click lag)
                            if acc_dx != 0 || acc_dy != 0 {
                                let (fx, fy) = (acc_dx, acc_dy);
                                acc_dx = 0;
                                acc_dy = 0;
                                last_flush = std::time::Instant::now();
                                on_event(UniversalControlNativeEvent::MoveDelta { dx: fx, dy: fy });
                            }
                            on_event(ev);
                        }
                        Err(mpsc::RecvTimeoutError::Timeout) => {
                            if acc_dx != 0 || acc_dy != 0 {
                                let (fx, fy) = (acc_dx, acc_dy);
                                acc_dx = 0;
                                acc_dy = 0;
                                last_flush = std::time::Instant::now();
                                on_event(UniversalControlNativeEvent::MoveDelta { dx: fx, dy: fy });
                            }
                        }
                        Err(mpsc::RecvTimeoutError::Disconnected) => break,
                    }
                }
            });

        let shield_hwnd_slot = Arc::new(std::sync::atomic::AtomicIsize::new(0));
        let ctx = Arc::new(UcHookContext {
            capturing: capturing.clone(),
            anchor_x: anchor_x.clone(),
            anchor_y: anchor_y.clone(),
            raw_input_active: Arc::new(AtomicBool::new(false)),
            shield_hwnd: shield_hwnd_slot.clone(),
            tx,
        });
        let stop_hook = stop_flag.clone();
        let tid_slot = thread_id.clone();
        let ctx_timer = ctx.clone();
        let ctx_cleanup = ctx.clone();
        let _ = thread::Builder::new()
            .name("vela-uc-hook".to_string())
            .spawn(move || {
                unsafe {
                    tid_slot.store(GetCurrentThreadId(), Ordering::SeqCst);
                    *UC_HOOK_CTX.lock().unwrap() = Some(ctx);

                    let raw_cls = to_wide_null("VelaUcCursorShield");
                    let wc = WNDCLASSEXW {
                        cbSize: size_of::<WNDCLASSEXW>() as u32,
                        lpfnWndProc: Some(uc_raw_input_wnd_proc),
                        lpszClassName: PCWSTR(raw_cls.as_ptr()),
                        hbrBackground: HBRUSH(COLOR_WINDOW.0 as isize as *mut _),
                        ..Default::default()
                    };
                    let _ = RegisterClassExW(&wc);
                    let raw_hwnd = CreateWindowExW(
                        WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
                        PCWSTR(raw_cls.as_ptr()),
                        PCWSTR::null(),
                        WS_POPUP,
                        0,
                        0,
                        64,
                        64,
                        None,
                        None,
                        None,
                        None,
                    )
                    .ok();
                    if let Some(hwnd) = raw_hwnd {
                        // Alpha=1 is visually invisible while still receiving WM_SETCURSOR (hiding PC arrow)
                        let _ = SetLayeredWindowAttributes(hwnd, COLORREF(0), 1, LWA_ALPHA);
                        let _ = ShowWindow(hwnd, SW_HIDE);
                        shield_hwnd_slot.store(hwnd.0 as isize, Ordering::Release);
                        let rid = [RAWINPUTDEVICE {
                            usUsagePage: 0x01,
                            usUsage: 0x02,
                            dwFlags: RIDEV_INPUTSINK,
                            hwndTarget: hwnd,
                        }];
                        let _ = RegisterRawInputDevices(
                            &rid,
                            size_of::<RAWINPUTDEVICE>() as u32,
                        );
                    }

                    let mh = SetWindowsHookExW(
                        WH_MOUSE_LL,
                        Some(uc_mouse_hook_proc),
                        HINSTANCE::default(),
                        0,
                    )
                    .ok();
                    let kh = SetWindowsHookExW(
                        WH_KEYBOARD_LL,
                        Some(uc_keyboard_hook_proc),
                        HINSTANCE::default(),
                        0,
                    )
                    .ok();
                    let timer_id = SetTimer(HWND::default(), 0, 40, None);

                    let mut msg = MSG::default();
                    while !stop_hook.load(Ordering::Relaxed)
                        && GetMessageW(&mut msg, HWND::default(), 0, 0).as_bool()
                    {
                        if msg.message == WM_TIMER && !ctx_timer.capturing.load(Ordering::Acquire) {
                            let mut pt = POINT::default();
                            if GetCursorPos(&mut pt).is_ok() {
                                let ldown =
                                    (GetAsyncKeyState(VK_LBUTTON.0 as i32) as u16 & 0x8000) != 0;
                                let _ = ctx_timer.tx.send(
                                    UniversalControlNativeEvent::CursorSample {
                                        x: pt.x,
                                        y: pt.y,
                                        lbutton_down: ldown,
                                    },
                                );
                            }
                            continue;
                        }
                        let _ = TranslateMessage(&msg);
                        DispatchMessageW(&msg);
                    }

                    if timer_id != 0 {
                        let _ = KillTimer(HWND::default(), timer_id);
                    }
                    if let Some(h) = mh {
                        let _ = UnhookWindowsHookEx(h);
                    }
                    if let Some(h) = kh {
                        let _ = UnhookWindowsHookEx(h);
                    }
                    shield_hwnd_slot.store(0, Ordering::Release);
                    if let Some(hwnd) = raw_hwnd {
                        let _ = DestroyWindow(hwnd);
                    }
                    {
                        let mut guard = UC_HOOK_CTX.lock().unwrap();
                        if guard
                            .as_ref()
                            .map(|cur| Arc::ptr_eq(cur, &ctx_cleanup))
                            .unwrap_or(false)
                        {
                            *guard = None;
                        }
                    }
                    tid_slot.store(0, Ordering::SeqCst);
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
}

#[cfg(target_os = "linux")]
use crate::linux_native as imp;

#[cfg(all(not(windows), not(target_os = "linux")))]
mod imp {
    use super::*;

    pub fn primary_monitor_bounds() -> ScreenBounds {
        ScreenBounds {
            x: 0,
            y: 0,
            width: 1920,
            height: 1080,
            scale_factor_x100: 100,
        }
    }

    pub fn primary_work_area() -> ScreenBounds {
        ScreenBounds {
            x: 0,
            y: 0,
            width: 1920,
            height: 1040,
            scale_factor_x100: 100,
        }
    }

    pub fn get_cursor_pos() -> Option<CursorPoint> {
        None
    }

    pub fn is_system_dark_mode() -> bool {
        true
    }

    pub fn start_drag_edge_watcher<F>(_on_event: F) -> DragWatcherHandle
    where
        F: Fn(DragEdgeEvent) + Send + Sync + 'static,
    {
        DragWatcherHandle {
            stop_flag: Arc::new(AtomicBool::new(false)),
        }
    }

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
        _above_hwnd: isize,
        _x: i32,
        _y: i32,
        _width: i32,
        _height: i32,
        _screen_saver_top: bool,
        _click_through: bool,
    ) {
    }

    pub fn hide_overlay_click_through(_hwnd: isize) {}

    pub fn trim_process_working_set() {}

    pub struct NativeDragProbeHandle;

    impl NativeDragProbeHandle {
        pub fn hwnd_raw(&self) -> isize {
            0
        }
        pub fn show(&self, _x: i32, _y: i32, _width: i32, _height: i32) {}
        pub fn hide(&self) {}
        pub fn stop(&self) {}
    }

    pub fn start_native_drag_probe<F>(_on_event: F) -> NativeDragProbeHandle
    where
        F: Fn(NativeProbeEvent) + Send + Sync + 'static,
    {
        NativeDragProbeHandle
    }

    pub fn start_file_drag(_file_path: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn start_clipboard_watcher<F>(_on_change: F) -> ClipboardWatcherHandle
    where
        F: Fn(u32) + Send + Sync + 'static,
    {
        ClipboardWatcherHandle {
            stop_flag: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn read_clipboard_text() -> Option<String> {
        None
    }

    pub fn read_clipboard_image_png() -> Option<Vec<u8>> {
        None
    }

    pub fn write_clipboard_text(_text: &str) -> bool {
        false
    }

    pub fn write_clipboard_files(_paths: &[String]) -> bool {
        false
    }

    pub fn write_clipboard_image_png(_png_bytes: &[u8]) -> bool {
        false
    }

    pub fn write_clipboard_image_file(_file_path: &str) -> bool {
        false
    }

    pub fn open_path(_path: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn open_external_url(_url: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn launch_installer_exe(_path: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn reveal_in_folder(_path: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn refresh_explorer(_folder_path: &str) {}

    pub fn set_start_on_login(_enabled: bool, _exe_path: &str) -> Result<(), String> {
        Err("Windows only".to_string())
    }

    pub fn extract_shell_thumbnail_jpeg(_abs_path: &str, _max_px: i32) -> Option<String> {
        None
    }

    pub fn is_start_on_login_enabled() -> bool {
        false
    }

    pub fn inject_continuity_input(_events: &[crate::continuity::ContinuityInputEvent]) -> bool {
        false
    }

    pub fn set_cursor_pos(_x: i32, _y: i32) {}

    pub fn start_universal_control_hook<F>(_on_event: F) -> UniversalControlHookHandle
    where
        F: Fn(UniversalControlNativeEvent) + Send + Sync + 'static,
    {
        UniversalControlHookHandle {
            stop_flag: Arc::new(AtomicBool::new(false)),
            capturing: Arc::new(AtomicBool::new(false)),
            anchor_x: Arc::new(std::sync::atomic::AtomicI32::new(0)),
            anchor_y: Arc::new(std::sync::atomic::AtomicI32::new(0)),
            thread_id: Arc::new(std::sync::atomic::AtomicU32::new(0)),
        }
    }
}

pub use imp::{
    configure_overlay_window_styles, extract_shell_thumbnail_jpeg, get_cursor_pos,
    hide_overlay_click_through, inject_continuity_input,
    install_overlay_noactivate_subclass, is_overlay_click_through, is_start_on_login_enabled,
    is_system_dark_mode, launch_installer_exe, open_external_url, open_path, primary_monitor_bounds, primary_work_area,
    read_clipboard_image_png, read_clipboard_text, refresh_explorer,
    remove_overlay_noactivate_subclass, reveal_in_folder, set_cursor_pos,
    set_overlay_interactive_hover, set_start_on_login, show_overlay_noactivate,
    show_overlay_noactivate_below, start_clipboard_watcher, start_drag_edge_watcher,
    start_file_drag, start_native_drag_probe, start_universal_control_hook,
    trim_process_working_set, write_clipboard_files, write_clipboard_image_file,
    write_clipboard_image_png, write_clipboard_text, NativeDragProbeHandle,
};

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn drag_edge_geometry_calibration_scales_with_dpi() {
        let (top_100, up_100, leave_100, min_x, max_x) =
            imp::compute_drag_edge_metrics(1920, 1.0);
        assert_eq!(top_100, 280);
        assert_eq!(up_100, 16);
        assert_eq!(leave_100, 420);
        assert_eq!(min_x, 192);
        assert_eq!(max_x, 1728);

        let (top_150, up_150, leave_150, _, _) = imp::compute_drag_edge_metrics(2560, 1.5);
        assert_eq!(top_150, 420);
        assert_eq!(up_150, 24);
        assert_eq!(leave_150, 630);
    }

    #[test]
    fn upward_intent_drag_trigger_arms_and_rejects_horizontal_or_downward() {
        let (top, min_up, _leave, min_x, max_x) = imp::compute_drag_edge_metrics(1920, 1.0);
        // Grabbing from top Explorer row (y=140) and nudging up >=16dp -> arms inside 280dp band
        assert!(imp::should_arm_upward_drag(960, 120, Some(140), top, min_up, min_x, max_x, false));
        // Grabbing from middle of screen (y=520) and entering y=275 early -> arms before hitting top edge
        assert!(imp::should_arm_upward_drag(960, 275, Some(520), top, min_up, min_x, max_x, false));
        // Horizontal drag inside top band (browser tab drag at y=20) -> MUST NOT arm
        assert!(!imp::should_arm_upward_drag(800, 20, Some(20), top, min_up, min_x, max_x, false));
        // Tiny upward jitter (< 16dp) -> MUST NOT arm
        assert!(!imp::should_arm_upward_drag(960, 125, Some(135), top, min_up, min_x, max_x, false));
        // Downward drag inside top band -> MUST NOT arm
        assert!(!imp::should_arm_upward_drag(960, 140, Some(80), top, min_up, min_x, max_x, false));
        // Active window move/resize -> MUST NOT arm
        assert!(!imp::should_arm_upward_drag(960, 100, Some(300), top, min_up, min_x, max_x, true));
        // Outside horizontal center 10%..90% -> MUST NOT arm
        assert!(!imp::should_arm_upward_drag(100, 100, Some(300), top, min_up, min_x, max_x, false));
    }

    #[test]
    fn open_external_url_rejects_non_http_schemes() {
        assert!(open_external_url("file:///C:/Windows/win.ini").is_err());
        assert!(open_external_url("javascript:alert(1)").is_err());
        assert!(open_external_url("cmd.exe").is_err());
    }

    #[test]
    fn dib_to_png_roundtrip_decodes_valid_image() {
        let img = image::DynamicImage::new_rgba8(4, 4);
        let mut png_in = Vec::new();
        img.write_to(&mut std::io::Cursor::new(&mut png_in), image::ImageFormat::Png)
            .unwrap();
        let loaded = image::load_from_memory(&png_in).unwrap();
        let rgba = loaded.to_rgba8();
        let header_len = std::mem::size_of::<windows::Win32::Graphics::Gdi::BITMAPINFOHEADER>();
        let mut dib = vec![0u8; header_len + 4 * 4 * 4];
        dib[0..4].copy_from_slice(&(header_len as u32).to_le_bytes());
        dib[4..8].copy_from_slice(&4i32.to_le_bytes());
        dib[8..12].copy_from_slice(&4i32.to_le_bytes());
        dib[12..14].copy_from_slice(&1u16.to_le_bytes());
        dib[14..16].copy_from_slice(&32u16.to_le_bytes());
        assert_eq!(rgba.width(), 4);
        let png_out = imp::dib_bytes_to_png(&dib).expect("DIB should convert to PNG");
        assert!(png_out.starts_with(b"\x89PNG\r\n\x1a\n"));
    }

    #[test]
    fn primary_monitor_bounds_returns_positive_dimensions() {
        let b = primary_monitor_bounds();
        assert!(b.width > 0);
        assert!(b.height > 0);
        assert!(b.scale_factor_x100 >= 100);
    }

    #[test]
    fn shell_data_object_creates_for_real_file() {
        let tmp = std::env::temp_dir().join("vela_win32_drag_test.txt");
        std::fs::write(&tmp, b"vela drag test").unwrap();
        let path_str = tmp.to_string_lossy().into_owned();
        let res = std::thread::spawn(move || unsafe {
            let _ = windows::Win32::System::Ole::OleInitialize(None);
            let r = imp::create_file_data_object(&path_str).map(|_| ());
            windows::Win32::System::Ole::OleUninitialize();
            r
        })
        .join()
        .unwrap();
        let _ = std::fs::remove_file(&tmp);
        assert!(res.is_ok(), "SHCreateDataObject failed: {:?}", res);
    }

    #[test]
    fn native_drag_probe_starts_shows_hides_and_stops_cleanly() {
        fn assert_send_sync<T: Send + Sync>() {}
        assert_send_sync::<NativeDragProbeHandle>();

        let probe = start_native_drag_probe(|_ev| {});
        probe.show(300, 0, 800, 72);
        std::thread::sleep(std::time::Duration::from_millis(30));
        probe.hide();
        std::thread::sleep(std::time::Duration::from_millis(20));
        probe.stop();
        // Second stop must be idempotent.
        probe.stop();
    }

    #[test]
    fn overlay_interactive_hover_and_click_through_styles_toggle_cleanly() {
        use windows::core::w;
        use windows::Win32::Foundation::{HINSTANCE, HWND};
        use windows::Win32::UI::WindowsAndMessaging::{
            CreateWindowExW, DestroyWindow, GetWindowLongPtrW, IsWindowVisible, GWL_EXSTYLE,
            WS_EX_LAYERED, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_EX_TRANSPARENT, WS_POPUP,
        };

        assert!(is_overlay_click_through(0));

        unsafe {
            let hwnd = CreateWindowExW(
                WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TRANSPARENT,
                w!("STATIC"),
                w!("VelaOverlayStyleTest"),
                WS_POPUP,
                0,
                0,
                10,
                10,
                HWND::default(),
                None,
                HINSTANCE::default(),
                None,
            )
            .expect("create test HWND");
            let raw = hwnd.0 as isize;

            assert!(is_overlay_click_through(raw));

            // Show overlay without activation -> WS_VISIBLE must be ON and survive hover transitions
            show_overlay_noactivate(raw, 0, 0, 10, 10, false, true);
            assert!(IsWindowVisible(hwnd).as_bool());

            // Enter interactive hover -> strips BOTH WS_EX_TRANSPARENT and WS_EX_NOACTIVATE, keeps WS_VISIBLE
            set_overlay_interactive_hover(raw, true);
            assert!(IsWindowVisible(hwnd).as_bool());
            assert!(!is_overlay_click_through(raw));
            let ex_hover = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            assert_eq!(ex_hover & (WS_EX_TRANSPARENT.0 as isize), 0);
            assert_eq!(ex_hover & (WS_EX_NOACTIVATE.0 as isize), 0);
            assert_ne!(ex_hover & (WS_EX_LAYERED.0 as isize), 0);
            assert_ne!(ex_hover & (WS_EX_TOOLWINDOW.0 as isize), 0);

            // Non-portal sync update while already hovered must preserve interactive hover + WS_VISIBLE
            show_overlay_noactivate(raw, 0, 0, 10, 10, false, false);
            assert!(IsWindowVisible(hwnd).as_bool());
            assert!(!is_overlay_click_through(raw));
            let ex_after_sync = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            assert_eq!(ex_after_sync & (WS_EX_TRANSPARENT.0 as isize), 0);
            assert_eq!(ex_after_sync & (WS_EX_NOACTIVATE.0 as isize), 0);

            // Portal drag mode (screen_saver_top = true) must always enforce WS_EX_NOACTIVATE + WS_VISIBLE
            show_overlay_noactivate(raw, 0, 0, 10, 10, true, false);
            assert!(IsWindowVisible(hwnd).as_bool());
            assert!(!is_overlay_click_through(raw));
            let ex_portal = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            assert_ne!(ex_portal & (WS_EX_NOACTIVATE.0 as isize), 0);

            // Leave interactive hover -> restores BOTH WS_EX_TRANSPARENT and WS_EX_NOACTIVATE, keeps WS_VISIBLE
            set_overlay_interactive_hover(raw, false);
            assert!(IsWindowVisible(hwnd).as_bool());
            assert!(is_overlay_click_through(raw));
            let ex_leave = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            assert_ne!(ex_leave & (WS_EX_TRANSPARENT.0 as isize), 0);
            assert_ne!(ex_leave & (WS_EX_NOACTIVATE.0 as isize), 0);

            // Hide restores click-through + NOACTIVATE and hides window unconditionally
            set_overlay_interactive_hover(raw, true);
            hide_overlay_click_through(raw);
            assert!(!IsWindowVisible(hwnd).as_bool());
            assert!(is_overlay_click_through(raw));
            let ex_hidden = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            assert_ne!(ex_hidden & (WS_EX_TRANSPARENT.0 as isize), 0);
            assert_ne!(ex_hidden & (WS_EX_NOACTIVATE.0 as isize), 0);

            let _ = DestroyWindow(hwnd);
        }
    }

    #[test]
    fn portal_show_restores_noactivate_even_after_prior_interactive_hover() {
        use windows::core::w;
        use windows::Win32::Foundation::{HINSTANCE, HWND};
        use windows::Win32::UI::WindowsAndMessaging::{
            CreateWindowExW, DestroyWindow, GetWindowLongPtrW, GWL_EXSTYLE, WS_EX_LAYERED,
            WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_EX_TOPMOST, WS_EX_TRANSPARENT, WS_POPUP,
        };

        unsafe {
            let overlay = CreateWindowExW(
                WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TRANSPARENT,
                w!("STATIC"),
                w!("VelaPortalNoActivateTest"),
                WS_POPUP,
                0,
                0,
                10,
                10,
                HWND::default(),
                None,
                HINSTANCE::default(),
                None,
            )
            .expect("create overlay test HWND");
            let probe = CreateWindowExW(
                WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
                w!("STATIC"),
                w!("VelaProbeZOrderTest"),
                WS_POPUP,
                0,
                0,
                10,
                10,
                HWND::default(),
                None,
                HINSTANCE::default(),
                None,
            )
            .expect("create probe test HWND");

            let ov_raw = overlay.0 as isize;
            let probe_raw = probe.0 as isize;

            // Simulate prior interactive card hover stripping WS_EX_NOACTIVATE
            set_overlay_interactive_hover(ov_raw, true);
            assert_eq!(
                GetWindowLongPtrW(overlay, GWL_EXSTYLE) & (WS_EX_NOACTIVATE.0 as isize),
                0
            );

            // Opening Portal (screen_saver_top = true, click_through = false) MUST restore WS_EX_NOACTIVATE
            show_overlay_noactivate(ov_raw, 0, 0, 200, 120, true, false);
            let ex_manual = GetWindowLongPtrW(overlay, GWL_EXSTYLE);
            assert_ne!(ex_manual & (WS_EX_NOACTIVATE.0 as isize), 0);
            assert_eq!(ex_manual & (WS_EX_TRANSPARENT.0 as isize), 0);

            // Repeat via show_overlay_noactivate_below (drag-opened Portal beneath probe HWND)
            set_overlay_interactive_hover(ov_raw, true);
            show_overlay_noactivate_below(ov_raw, probe_raw, 0, 0, 200, 120, true, false);
            let ex_drag = GetWindowLongPtrW(overlay, GWL_EXSTYLE);
            assert_ne!(ex_drag & (WS_EX_NOACTIVATE.0 as isize), 0);
            assert_eq!(ex_drag & (WS_EX_TRANSPARENT.0 as isize), 0);

            let _ = DestroyWindow(probe);
            let _ = DestroyWindow(overlay);
        }
    }
}
