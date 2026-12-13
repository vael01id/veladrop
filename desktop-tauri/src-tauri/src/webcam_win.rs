//! Windows Live Virtual Webcam backend (Phase 3A - 10.2b):
//! - GPU H.264 decode via Windows Media Foundation (`CLSID_CMSH264DecoderMFT`) + D3D11/DXVA2
//!   (automatic software MF fallback if D3D11 video device is unavailable).
//! - User-mode Virtual Camera output via Windows 11 `MFCreateVirtualCamera` (dynamic `mfsensorgroup.dll`,
//!   session-lifetime, zero kernel driver) with Windows 10 DirectShow filter fallback.
//! - Zero idle overhead: COM/MF/D3D11/SHM/VirtualCamera allocate only while streaming and tear down
//!   completely on stop.

#![cfg(target_os = "windows")]

use crate::webcam::{letterbox_nv12, mirror_nv12_horizontal, rotate_nv12, DecoderFallbackTracker};
use std::ffi::OsStr;
use std::fs;
use std::os::windows::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::ptr;
use std::sync::atomic::{fence, Ordering};
use windows::core::{Interface, GUID, HRESULT, PCWSTR};
use windows::Win32::Foundation::{
    CloseHandle, FreeLibrary, HANDLE, HMODULE, INVALID_HANDLE_VALUE, MAX_PATH,
};
use windows::Win32::Graphics::Direct3D::{D3D_DRIVER_TYPE_HARDWARE, D3D_FEATURE_LEVEL_11_0};
use windows::Win32::Graphics::Direct3D11::{
    D3D11CreateDevice, ID3D11Device, ID3D11DeviceContext, ID3D11Multithread, ID3D11Texture2D,
    D3D11_CPU_ACCESS_READ, D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_CREATE_DEVICE_VIDEO_SUPPORT,
    D3D11_MAPPED_SUBRESOURCE, D3D11_MAP_READ, D3D11_SDK_VERSION, D3D11_TEXTURE2D_DESC,
    D3D11_USAGE_STAGING,
};
use windows::Win32::Media::MediaFoundation::{
    IMF2DBuffer, IMFDXGIBuffer, IMFDXGIDeviceManager, IMFMediaBuffer, IMFMediaType, IMFSample,
    IMFTransform, IMFVirtualCamera, MFCreateDXGIDeviceManager, MFCreateMediaType,
    MFCreateMemoryBuffer, MFCreateSample, MFMediaType_Video, MFShutdown, MFStartup,
    MFVideoFormat_H264, MFVideoFormat_NV12, MFVirtualCameraAccess, MFVirtualCameraAccess_CurrentUser,
    MFVirtualCameraLifetime, MFVirtualCameraLifetime_Session, MFVirtualCameraType,
    MFVirtualCameraType_SoftwareCameraSource, MFSTARTUP_LITE, MFT_MESSAGE_COMMAND_FLUSH,
    MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, MFT_MESSAGE_NOTIFY_END_OF_STREAM,
    MFT_MESSAGE_NOTIFY_START_OF_STREAM, MFT_MESSAGE_SET_D3D_MANAGER, MFT_OUTPUT_DATA_BUFFER,
    MFT_OUTPUT_STREAM_INFO, MF_LOW_LATENCY,
    MF_MT_DEFAULT_STRIDE, MF_MT_FRAME_RATE, MF_MT_FRAME_SIZE, MF_MT_MAJOR_TYPE,
    MF_MT_MINIMUM_DISPLAY_APERTURE, MF_MT_SUBTYPE, MF_VERSION, MFVideoArea,
};
use windows::Win32::Storage::FileSystem::{
    CreateFileW, SetEndOfFile, SetFilePointerEx, FILE_ATTRIBUTE_NORMAL, FILE_GENERIC_READ,
    FILE_GENERIC_WRITE, FILE_SHARE_DELETE, FILE_SHARE_READ, FILE_SHARE_WRITE, OPEN_ALWAYS,
    FILE_BEGIN,
};
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER,
    COINIT_MULTITHREADED,
};
use windows::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryW};
use windows::Win32::System::Memory::{
    CreateFileMappingW, MapViewOfFile, UnmapViewOfFile, FILE_MAP_WRITE, MEMORY_MAPPED_VIEW_ADDRESS,
    PAGE_READWRITE,
};
use windows::Win32::System::Registry::{
    RegCloseKey, RegOpenKeyExW, RegQueryValueExW, HKEY, HKEY_LOCAL_MACHINE, KEY_READ, REG_SZ,
};
use windows::Win32::System::Threading::{WaitForSingleObject, INFINITE};
use windows::Win32::UI::Shell::{ShellExecuteExW, SEE_MASK_NOCLOSEPROCESS, SHELLEXECUTEINFOW};
use windows::Win32::UI::WindowsAndMessaging::SW_HIDE;

const EMBEDDED_VCAM_DLL: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/vela-vcam.dll"));

const CLSID_VCAM_MF_STR: &str = "{8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E301}";
const CLSID_VCAM_DS_STR: &str = "{8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E302}";
const VCAM_FRIENDLY_NAME: &str = "Vela Camera";

const CLSID_CMSH264_DECODER_MFT: GUID = GUID::from_u128(0x62ce7e72_4c71_4d20_b15d_452831a87d9d);
const MF_E_TRANSFORM_STREAM_CHANGE: i32 = 0xC00D6D61u32 as i32;
const MF_E_TRANSFORM_NEED_MORE_INPUT: i32 = 0xC00D6D72u32 as i32;
const MF_E_NOTACCEPTING: i32 = 0xC00D36B5u32 as i32;
const MFT_OUTPUT_STREAM_PROVIDES_SAMPLES: u32 = 0x00000100;
const MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES: u32 = 0x00000200;

const SHM_MAGIC: u32 = 0x5643414D; // "VCAM"
const SHM_VERSION: u32 = 1;
const SHM_HEADER_OFFSET: usize = 4096;
const SHM_SLOT_BYTES: usize = 3_112_960; // align_up(1920*1080*3/2, 4096)
const SHM_TOTAL_BYTES: usize = SHM_HEADER_OFFSET + 2 * SHM_SLOT_BYTES;
const MAX_FRAME_W: usize = 1920;
const MAX_FRAME_H: usize = 1080;
const MAX_FRAME_DIM: usize = 1920;

#[repr(C)]
struct ShmHeader {
    magic: u32,
    version: u32,
    active: i32,
    write_idx: u32,
    frame_seq: u64,
    width: u32,
    height: u32,
    fps_num: u32,
    fps_den: u32,
    timestamp_us: u64,
    format: u32,
    reserved: [u32; 5],
}

fn to_wide(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

fn program_data_vela_dir() -> PathBuf {
    let base = std::env::var("ProgramData").unwrap_or_else(|_| "C:\\ProgramData".to_string());
    PathBuf::from(base).join("Vela")
}

pub fn installed_vcam_dll_path() -> PathBuf {
    program_data_vela_dir().join("vela-vcam.dll")
}

pub fn shm_frame_path() -> PathBuf {
    program_data_vela_dir().join("vcam_frame.shm")
}

pub fn supports_mf_virtual_camera() -> bool {
    unsafe {
        let lib_w = to_wide("mfsensorgroup.dll");
        let Ok(hmod) = LoadLibraryW(PCWSTR(lib_w.as_ptr())) else {
            return false;
        };
        let proc = GetProcAddress(hmod, windows::core::s!("MFCreateVirtualCamera"));
        let _ = FreeLibrary(hmod);
        proc.is_some()
    }
}

fn read_hklm_clsid_dll(clsid: &str) -> Option<String> {
    unsafe {
        let subkey = format!("SOFTWARE\\Classes\\CLSID\\{clsid}\\InprocServer32");
        let subkey_w = to_wide(&subkey);
        let mut hkey = HKEY::default();
        if RegOpenKeyExW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(subkey_w.as_ptr()),
            0,
            KEY_READ,
            &mut hkey,
        )
        .is_err()
        {
            return None;
        }
        let mut buf = [0u16; MAX_PATH as usize];
        let mut cb = (buf.len() * 2) as u32;
        let mut ty = REG_SZ;
        let ok = RegQueryValueExW(
            hkey,
            PCWSTR::null(),
            None,
            Some(&mut ty),
            Some(buf.as_mut_ptr() as *mut u8),
            Some(&mut cb),
        )
        .is_ok();
        let _ = RegCloseKey(hkey);
        if !ok || cb < 2 {
            return None;
        }
        let len = (cb as usize / 2).saturating_sub(1);
        Some(String::from_utf16_lossy(&buf[..len]))
    }
}

fn embedded_dll_matches_installed(installed_path: &Path) -> bool {
    let Ok(existing) = fs::read(installed_path) else {
        return false;
    };
    existing.len() == EMBEDDED_VCAM_DLL.len()
        && crate::tls::sha256_hex(&existing) == crate::tls::sha256_hex(EMBEDDED_VCAM_DLL)
}

pub fn driver_status() -> (String, bool, Option<String>) {
    let win11 = supports_mf_virtual_camera();
    let backend = if win11 {
        "mf_virtual_camera".to_string()
    } else {
        "directshow".to_string()
    };
    let target_clsid = if win11 {
        CLSID_VCAM_MF_STR
    } else {
        CLSID_VCAM_DS_STR
    };
    let expected_dll = installed_vcam_dll_path();
    let reg_dll = read_hklm_clsid_dll(target_clsid);
    let is_registered = reg_dll
        .as_deref()
        .map(|p| Path::new(p).exists())
        .unwrap_or(false)
        && expected_dll.exists();

    let hint = if is_registered {
        if !embedded_dll_matches_installed(&expected_dll) {
            Some("Virtual camera DLL update available (click Re-register)".to_string())
        } else if win11 {
            Some("Windows 11 Virtual Camera ready (0 MB idle)".to_string())
        } else {
            Some("Windows 10 DirectShow Virtual Camera ready".to_string())
        }
    } else if win11 {
        Some("One-time Admin registration required for Windows 11 Virtual Camera".to_string())
    } else {
        Some("One-time Admin registration required for Windows 10 DirectShow Camera".to_string())
    };
    (backend, is_registered, hint)
}

fn run_elevated_cmd_script(script_body: &str) -> Result<(), String> {
    let tmp_dir = std::env::temp_dir();
    let script_path = tmp_dir.join(format!("vela-vcam-{}.cmd", std::process::id()));
    fs::write(&script_path, script_body)
        .map_err(|e| format!("Failed to write registration script: {e}"))?;

    let verb = to_wide("runas");
    let file = to_wide("cmd.exe");
    let params = to_wide(&format!("/c \"{}\"", script_path.display()));

    let mut sei = SHELLEXECUTEINFOW {
        cbSize: std::mem::size_of::<SHELLEXECUTEINFOW>() as u32,
        fMask: SEE_MASK_NOCLOSEPROCESS,
        lpVerb: PCWSTR(verb.as_ptr()),
        lpFile: PCWSTR(file.as_ptr()),
        lpParameters: PCWSTR(params.as_ptr()),
        nShow: SW_HIDE.0,
        ..Default::default()
    };

    let exec_res = unsafe { ShellExecuteExW(&mut sei) };
    if let Err(e) = exec_res {
        let _ = fs::remove_file(&script_path);
        return Err(format!("Admin elevation cancelled or failed: {e}"));
    }

    if !sei.hProcess.is_invalid() && !sei.hProcess.0.is_null() {
        unsafe {
            let _ = WaitForSingleObject(sei.hProcess, INFINITE);
            let _ = CloseHandle(sei.hProcess);
        }
    }
    let _ = fs::remove_file(&script_path);
    Ok(())
}

pub fn register_virtual_camera() -> Result<String, String> {
    let stage_dll = std::env::temp_dir().join(format!("vela-vcam-stage-{}.dll", std::process::id()));
    fs::write(&stage_dll, EMBEDDED_VCAM_DLL)
        .map_err(|e| format!("Failed to stage vela-vcam.dll: {e}"))?;

    let target_dir = program_data_vela_dir();
    let target_dll = installed_vcam_dll_path();
    let old_dll = target_dir.join(format!("vela-vcam.old.{}.dll", std::process::id()));

    // Use well-known SIDs so ACLs work across every Windows display language:
    //   *S-1-5-32-545 = BUILTIN\Users (Modify on ProgramData\Vela for SHM)
    //   *S-1-5-19     = NT AUTHORITY\LOCAL SERVICE (FrameServer read/execute)
    //   *S-1-15-2-1   = ALL APPLICATION PACKAGES (UWP Camera / Edge / Store apps)
    // Stop FrameServer and rename any in-use DLL aside first (NTFS allows rename of mapped DLLs)
    // so copy never fails with sharing violation when updating an active virtual camera DLL.
    let script = format!(
        "@echo off\r\n\
         if not exist \"{dir}\" mkdir \"{dir}\"\r\n\
         net stop FrameServer /y >nul 2>&1\r\n\
         del /f /q \"{dir}\\vela-vcam.old.*.dll\" >nul 2>&1\r\n\
         if exist \"{dst}\" move /y \"{dst}\" \"{old}\" >nul 2>&1\r\n\
         copy /y \"{src}\" \"{dst}\" >nul\r\n\
         icacls \"{dir}\" /grant \"*S-1-5-32-545:(OI)(CI)M\" /grant \"*S-1-5-19:(OI)(CI)RX\" /grant \"*S-1-15-2-1:(OI)(CI)RX\" /Q >nul\r\n\
         icacls \"{dst}\" /grant \"*S-1-5-19:RX\" /grant \"*S-1-15-2-1:RX\" /Q >nul\r\n\
         regsvr32 /s \"{dst}\"\r\n\
         del /f /q \"{old}\" >nul 2>&1\r\n",
        dir = target_dir.display(),
        src = stage_dll.display(),
        dst = target_dll.display(),
        old = old_dll.display(),
    );

    let res = run_elevated_cmd_script(&script);
    let _ = fs::remove_file(&stage_dll);
    res?;

    if !embedded_dll_matches_installed(&target_dll) {
        return Err(
            "Virtual camera DLL could not be replaced (file locked). Close Discord/Camera apps and click Re-register again."
                .to_string(),
        );
    }

    let (backend, registered, _) = driver_status();
    if registered {
        Ok(if backend == "mf_virtual_camera" {
            "Windows 11 Virtual Camera registered".to_string()
        } else {
            "Windows 10 DirectShow Virtual Camera registered".to_string()
        })
    } else {
        Err("Virtual camera DLL registration did not complete (UAC declined or regsvr32 failed)".to_string())
    }
}

pub fn unregister_virtual_camera() -> Result<String, String> {
    let target_dll = installed_vcam_dll_path();
    let shm = shm_frame_path();
    let script = format!(
        "@echo off\r\n\
         if exist \"{dst}\" regsvr32 /u /s \"{dst}\"\r\n\
         if exist \"{shm}\" del /f /q \"{shm}\" >nul 2>&1\r\n",
        dst = target_dll.display(),
        shm = shm.display(),
    );
    run_elevated_cmd_script(&script)?;
    Ok("Virtual camera unregistered".to_string())
}

// ============================================================================
// Shared Memory Writer (File-backed RAM mapping in %ProgramData%\Vela\vcam_frame.shm)
// ============================================================================

struct ShmWriter {
    file: HANDLE,
    mapping: HANDLE,
    view: MEMORY_MAPPED_VIEW_ADDRESS,
    seq: u64,
    write_idx: u32,
}

impl ShmWriter {
    fn open(width: u16, height: u16, fps: u16) -> Result<Self, String> {
        let dir = program_data_vela_dir();
        let _ = fs::create_dir_all(&dir);
        let path = shm_frame_path();
        let path_w = to_wide(&path.to_string_lossy());

        unsafe {
            let file = CreateFileW(
                PCWSTR(path_w.as_ptr()),
                (FILE_GENERIC_READ | FILE_GENERIC_WRITE).0,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                None,
                OPEN_ALWAYS,
                FILE_ATTRIBUTE_NORMAL,
                HANDLE::default(),
            )
            .map_err(|e| {
                format!(
                    "Cannot open virtual camera shared buffer ({}): {e}. Click Register Virtual Camera first.",
                    path.display()
                )
            })?;

            if file == INVALID_HANDLE_VALUE {
                return Err("Invalid shared buffer file handle".to_string());
            }

            if SetFilePointerEx(file, SHM_TOTAL_BYTES as i64, None, FILE_BEGIN).is_err()
                || SetEndOfFile(file).is_err()
            {
                let _ = CloseHandle(file);
                return Err("Failed to size virtual camera shared buffer".to_string());
            }

            let mapping = CreateFileMappingW(
                file,
                None,
                PAGE_READWRITE,
                0,
                SHM_TOTAL_BYTES as u32,
                PCWSTR::null(),
            )
            .map_err(|e| {
                let _ = CloseHandle(file);
                format!("CreateFileMappingW failed: {e}")
            })?;

            let view = MapViewOfFile(mapping, FILE_MAP_WRITE, 0, 0, SHM_TOTAL_BYTES);
            if view.Value.is_null() {
                let _ = CloseHandle(mapping);
                let _ = CloseHandle(file);
                return Err("MapViewOfFile failed for virtual camera".to_string());
            }

            let hdr = &mut *(view.Value as *mut ShmHeader);
            *hdr = ShmHeader {
                magic: SHM_MAGIC,
                version: SHM_VERSION,
                active: 1,
                write_idx: 0,
                frame_seq: 0,
                width: width as u32,
                height: height as u32,
                fps_num: fps as u32,
                fps_den: 1,
                timestamp_us: 0,
                format: 1,
                reserved: [0; 5],
            };
            fence(Ordering::Release);

            Ok(Self {
                file,
                mapping,
                view,
                seq: 0,
                write_idx: 0,
            })
        }
    }

    fn write_nv12(&mut self, nv12: &[u8], width: usize, height: usize, fps: u16, pts_us: u64) {
        if width < 16
            || height < 16
            || width > MAX_FRAME_DIM
            || height > MAX_FRAME_DIM
            || (width & 1) != 0
            || (height & 1) != 0
        {
            return;
        }
        let need = width * height * 3 / 2;
        if nv12.len() < need || need > SHM_SLOT_BYTES {
            return;
        }
        let next_idx = self.write_idx ^ 1;
        unsafe {
            let base = self.view.Value as *mut u8;
            let slot_ptr = base.add(SHM_HEADER_OFFSET + (next_idx as usize) * SHM_SLOT_BYTES);
            ptr::copy_nonoverlapping(nv12.as_ptr(), slot_ptr, need);
            fence(Ordering::Release);

            let hdr = &mut *(base as *mut ShmHeader);
            hdr.width = width as u32;
            hdr.height = height as u32;
            hdr.fps_num = fps as u32;
            hdr.fps_den = 1;
            hdr.timestamp_us = pts_us;
            hdr.write_idx = next_idx;
            self.write_idx = next_idx;
            self.seq = self.seq.wrapping_add(1);
            fence(Ordering::Release);
            ptr::write_volatile(&mut hdr.frame_seq, self.seq);
            ptr::write_volatile(&mut hdr.active, 1);
        }
    }
}

impl Drop for ShmWriter {
    fn drop(&mut self) {
        unsafe {
            if !self.view.Value.is_null() {
                let hdr = &mut *(self.view.Value as *mut ShmHeader);
                ptr::write_volatile(&mut hdr.active, 0);
                fence(Ordering::Release);
                let _ = UnmapViewOfFile(self.view);
            }
            if !self.mapping.is_invalid() && !self.mapping.0.is_null() {
                let _ = CloseHandle(self.mapping);
            }
            if !self.file.is_invalid() && !self.file.0.is_null() {
                let _ = CloseHandle(self.file);
            }
        }
        // Best-effort cleanup of temp SHM file so 0 MB stays allocated when idle
        let _ = fs::remove_file(shm_frame_path());
    }
}

// ============================================================================
// Dynamic Windows 11 MFCreateVirtualCamera Holder
// ============================================================================

type FnMFCreateVirtualCamera = unsafe extern "system" fn(
    r#type: MFVirtualCameraType,
    lifetime: MFVirtualCameraLifetime,
    access: MFVirtualCameraAccess,
    friendly_name: PCWSTR,
    source_id: PCWSTR,
    categories: *const GUID,
    category_count: u32,
    virtual_camera: *mut *mut std::ffi::c_void,
) -> HRESULT;

struct Win11VirtualCamGuard {
    hmod: HMODULE,
    vcam: Option<IMFVirtualCamera>,
}

impl Win11VirtualCamGuard {
    fn start() -> Result<Option<Self>, String> {
        unsafe {
            let lib_w = to_wide("mfsensorgroup.dll");
            let Ok(hmod) = LoadLibraryW(PCWSTR(lib_w.as_ptr())) else {
                // Windows 10: DirectShow filter reads the same SHM directly
                return Ok(None);
            };
            let Some(proc_addr) = GetProcAddress(hmod, windows::core::s!("MFCreateVirtualCamera"))
            else {
                let _ = FreeLibrary(hmod);
                return Ok(None);
            };
            let create_fn: FnMFCreateVirtualCamera = std::mem::transmute(proc_addr);

            let friendly_w = to_wide(VCAM_FRIENDLY_NAME);
            let clsid_w = to_wide(CLSID_VCAM_MF_STR);
            let mut raw_vcam: *mut std::ffi::c_void = ptr::null_mut();
            let hr = create_fn(
                MFVirtualCameraType_SoftwareCameraSource,
                MFVirtualCameraLifetime_Session,
                MFVirtualCameraAccess_CurrentUser,
                PCWSTR(friendly_w.as_ptr()),
                PCWSTR(clsid_w.as_ptr()),
                ptr::null(),
                0,
                &mut raw_vcam,
            );
            if hr.is_err() || raw_vcam.is_null() {
                let _ = FreeLibrary(hmod);
                return Err(format!(
                    "MFCreateVirtualCamera failed (0x{:08X}). Re-register Virtual Camera with Admin.",
                    hr.0 as u32
                ));
            }
            let vcam = IMFVirtualCamera::from_raw(raw_vcam);
            if let Err(e) = vcam.Start(None) {
                let _ = vcam.Remove();
                drop(vcam);
                let _ = FreeLibrary(hmod);
                return Err(format!(
                    "Virtual camera Start failed ({e}). Ensure Vela Virtual Camera is registered."
                ));
            }
            Ok(Some(Self {
                hmod,
                vcam: Some(vcam),
            }))
        }
    }
}

impl Drop for Win11VirtualCamGuard {
    fn drop(&mut self) {
        unsafe {
            if let Some(vcam) = self.vcam.take() {
                let _ = vcam.Stop();
                let _ = vcam.Remove();
                drop(vcam);
            }
            if !self.hmod.is_invalid() && !self.hmod.0.is_null() {
                let _ = FreeLibrary(self.hmod);
            }
        }
    }
}

// ============================================================================
// Media Foundation GPU (D3D11/DXVA2) H.264 Decoder -> NV12 -> SHM
// ============================================================================

fn pack_u64(hi: u32, lo: u32) -> u64 {
    ((hi as u64) << 32) | (lo as u64)
}

fn unpack_u64(v: u64) -> (u32, u32) {
    ((v >> 32) as u32, (v & 0xFFFF_FFFF) as u32)
}

pub struct WinWebcamSink {
    shm: ShmWriter,
    _vcam: Option<Win11VirtualCamGuard>,
    mft: IMFTransform,
    d3d_device: Option<ID3D11Device>,
    d3d_ctx: Option<ID3D11DeviceContext>,
    _dxgi_mgr: Option<IMFDXGIDeviceManager>,
    staging_tex: Option<(u32, u32, ID3D11Texture2D)>,
    fallback_tracker: DecoderFallbackTracker,
    cached_config_nal: Option<Vec<u8>>,
    out_w: usize,
    out_h: usize,
    crop_w: usize,
    crop_h: usize,
    out_stride: usize,
    fps: u16,
    mft_provides_samples: bool,
    scratch_nv12: Vec<u8>,
    rotated_nv12: Vec<u8>,
    mirrored_nv12: Vec<u8>,
    letterboxed_nv12: Vec<u8>,
    vcam_dll_supports_portrait: bool,
    com_inited: bool,
    mf_started: bool,
}

impl WinWebcamSink {
    fn create_configured_mft(
        width: u16,
        height: u16,
        fps: u16,
        allow_hw: bool,
    ) -> Result<
        (
            IMFTransform,
            Option<ID3D11Device>,
            Option<ID3D11DeviceContext>,
            Option<IMFDXGIDeviceManager>,
            bool,
        ),
        String,
    > {
        let mft: IMFTransform = unsafe {
            CoCreateInstance(&CLSID_CMSH264_DECODER_MFT, None, CLSCTX_INPROC_SERVER)
                .map_err(|e| format!("Failed to create H.264 decoder MFT: {e}"))?
        };
        unsafe {
            if let Ok(attrs) = mft.GetAttributes() {
                let _ = attrs.SetUINT32(&MF_LOW_LATENCY, 1);
            }
        }
        let (d3d_device, d3d_ctx, dxgi_mgr, hw_decode) = if allow_hw {
            try_attach_d3d11_dxva(&mft)
        } else {
            (None, None, None, false)
        };
        Self::set_h264_input_type(&mft, width, height, fps)?;
        Ok((mft, d3d_device, d3d_ctx, dxgi_mgr, hw_decode))
    }

    fn set_h264_input_type(mft: &IMFTransform, width: u16, height: u16, fps: u16) -> Result<(), String> {
        unsafe {
            let in_mt: IMFMediaType =
                MFCreateMediaType().map_err(|e| format!("MFCreateMediaType input failed: {e}"))?;
            in_mt
                .SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)
                .map_err(|e| format!("SetGUID major failed: {e}"))?;
            in_mt
                .SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_H264)
                .map_err(|e| format!("SetGUID H264 failed: {e}"))?;
            let _ = in_mt.SetUINT64(&MF_MT_FRAME_SIZE, pack_u64(width as u32, height as u32));
            let _ = in_mt.SetUINT64(&MF_MT_FRAME_RATE, pack_u64(fps as u32, 1));
            mft.SetInputType(0, &in_mt, 0)
                .map_err(|e| format!("MFT SetInputType H.264 failed: {e}"))?;
        }
        Ok(())
    }

    pub fn open(width: u16, height: u16, fps: u16) -> Result<Self, String> {
        let shm = ShmWriter::open(width, height, fps)?;

        let com_inited = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).is_ok() };
        unsafe {
            MFStartup(MF_VERSION, MFSTARTUP_LITE)
                .map_err(|e| format!("MFStartup failed: {e}"))?;
        }

        let vcam = match Win11VirtualCamGuard::start() {
            Ok(v) => v,
            Err(e) => {
                unsafe {
                    let _ = MFShutdown();
                    if com_inited {
                        CoUninitialize();
                    }
                }
                return Err(e);
            }
        };

        let (mft, d3d_device, d3d_ctx, dxgi_mgr, hw_decode) =
            match Self::create_configured_mft(width, height, fps, true) {
                Ok(v) => v,
                Err(e) => {
                    drop(vcam);
                    unsafe {
                        let _ = MFShutdown();
                        if com_inited {
                            CoUninitialize();
                        }
                    }
                    return Err(e);
                }
            };

        let mut sink = Self {
            shm,
            _vcam: vcam,
            mft,
            d3d_device,
            d3d_ctx,
            _dxgi_mgr: dxgi_mgr,
            staging_tex: None,
            fallback_tracker: DecoderFallbackTracker::new(hw_decode),
            cached_config_nal: None,
            out_w: width as usize,
            out_h: height as usize,
            crop_w: width as usize,
            crop_h: height as usize,
            out_stride: width as usize,
            fps,
            mft_provides_samples: false,
            scratch_nv12: Vec::with_capacity(MAX_FRAME_W * MAX_FRAME_H * 3 / 2),
            rotated_nv12: Vec::with_capacity(MAX_FRAME_W * MAX_FRAME_H * 3 / 2),
            mirrored_nv12: Vec::with_capacity(MAX_FRAME_W * MAX_FRAME_H * 3 / 2),
            letterboxed_nv12: Vec::with_capacity(MAX_FRAME_W * MAX_FRAME_H * 3 / 2),
            vcam_dll_supports_portrait: embedded_dll_matches_installed(&installed_vcam_dll_path()),
            com_inited,
            mf_started: true,
        };

        sink.configure_nv12_output()?;

        unsafe {
            let _ = sink
                .mft
                .ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
            let _ = sink
                .mft
                .ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
        }

        Ok(sink)
    }

    pub fn is_hw_decode(&self) -> bool {
        self.fallback_tracker.is_hw_decode()
    }

    pub fn reconfigure(&mut self, width: u16, height: u16, fps: u16) -> Result<(), String> {
        let w = width.clamp(320, 1920) & !1;
        let h = height.clamp(240, 1080) & !1;
        let f = fps.clamp(15, 60);
        self.fps = f;
        self.staging_tex = None;
        self.fallback_tracker.reset_counters();

        let in_place_ok = unsafe {
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
            Self::set_h264_input_type(&self.mft, w, h, f).is_ok()
                && self.configure_nv12_output().is_ok()
        };
        if in_place_ok {
            unsafe {
                let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
                let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
            }
            return Ok(());
        }

        self.rebuild_mft(w, h, f, self.fallback_tracker.is_hw_decode())
    }

    fn rebuild_mft(&mut self, width: u16, height: u16, fps: u16, allow_hw: bool) -> Result<(), String> {
        unsafe {
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
        }
        self.staging_tex = None;
        self._dxgi_mgr = None;
        self.d3d_ctx = None;
        self.d3d_device = None;

        let (mft, d3d_device, d3d_ctx, dxgi_mgr, hw_decode) =
            Self::create_configured_mft(width, height, fps, allow_hw)?;
        self.mft = mft;
        self.d3d_device = d3d_device;
        self.d3d_ctx = d3d_ctx;
        self._dxgi_mgr = dxgi_mgr;
        self.out_w = width as usize;
        self.out_h = height as usize;
        self.crop_w = width as usize;
        self.crop_h = height as usize;
        self.out_stride = width as usize;
        self.fps = fps;
        if hw_decode {
            self.fallback_tracker.reset_counters();
        } else {
            self.fallback_tracker.mark_software_fallback();
        }

        self.configure_nv12_output()?;
        unsafe {
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
        }
        Ok(())
    }

    fn switch_to_software_mft(&mut self) -> Result<(), String> {
        let w = (self.crop_w.clamp(320, 1920) & !1) as u16;
        let h = (self.crop_h.clamp(240, 1080) & !1) as u16;
        let f = self.fps.clamp(15, 60);
        self.rebuild_mft(w, h, f, false)?;
        if let Some(cfg_nal) = self.cached_config_nal.clone() {
            if let Ok(sample) = create_input_sample(&cfg_nal, 0) {
                unsafe {
                    let _ = self.mft.ProcessInput(0, &sample, 0);
                }
            }
        }
        Ok(())
    }

    fn configure_nv12_output(&mut self) -> Result<(), String> {
        unsafe {
            for idx in 0..32u32 {
                let Ok(mt) = self.mft.GetOutputAvailableType(0, idx) else {
                    break;
                };
                if let Ok(sub) = mt.GetGUID(&MF_MT_SUBTYPE) {
                    if sub == MFVideoFormat_NV12 {
                        self.mft
                            .SetOutputType(0, &mt, 0)
                            .map_err(|e| format!("MFT SetOutputType NV12 failed: {e}"))?;
                        self.inspect_output_type(&mt);
                        let info: MFT_OUTPUT_STREAM_INFO =
                            self.mft.GetOutputStreamInfo(0).unwrap_or_default();
                        self.mft_provides_samples = (info.dwFlags
                            & (MFT_OUTPUT_STREAM_PROVIDES_SAMPLES
                                | MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES))
                            != 0;
                        return Ok(());
                    }
                }
            }
        }
        Err("H.264 decoder MFT does not expose NV12 output".to_string())
    }

    fn inspect_output_type(&mut self, mt: &IMFMediaType) {
        unsafe {
            if let Ok(sz) = mt.GetUINT64(&MF_MT_FRAME_SIZE) {
                let (w, h) = unpack_u64(sz);
                if w >= 16 && h >= 16 {
                    self.out_w = w as usize;
                    self.out_h = h as usize;
                    self.crop_w = w as usize;
                    self.crop_h = h as usize;
                }
            }
            if let Ok(stride_u32) = mt.GetUINT32(&MF_MT_DEFAULT_STRIDE) {
                let s = (stride_u32 as i32).unsigned_abs() as usize;
                if s >= self.out_w {
                    self.out_stride = s;
                } else {
                    self.out_stride = self.out_w;
                }
            } else {
                self.out_stride = self.out_w;
            }
            // Respect display aperture (e.g. 1920x1088 macroblock -> 1920x1080 visible frame)
            let mut blob = [0u8; std::mem::size_of::<MFVideoArea>()];
            let mut blob_size = 0u32;
            if mt
                .GetBlob(&MF_MT_MINIMUM_DISPLAY_APERTURE, &mut blob, Some(&mut blob_size))
                .is_ok()
                && blob_size as usize == std::mem::size_of::<MFVideoArea>()
            {
                let area: MFVideoArea = ptr::read_unaligned(blob.as_ptr() as *const MFVideoArea);
                let aw = area.Area.cx.max(0) as usize;
                let ah = area.Area.cy.max(0) as usize;
                if aw >= 16 && ah >= 16 && aw <= self.out_w && ah <= self.out_h {
                    self.crop_w = aw & !1;
                    self.crop_h = ah & !1;
                }
            } else if self.out_h == 1088 {
                self.crop_h = 1080;
            }
        }
    }

    pub fn push_h264(
        &mut self,
        annex_b: &[u8],
        pts_us: u64,
        rotation: u16,
        mirror_h: bool,
        is_config: bool,
    ) -> Result<u32, String> {
        if annex_b.is_empty() {
            return Ok(0);
        }

        if is_config {
            let changed = self
                .cached_config_nal
                .as_deref()
                .map(|prev| prev != annex_b)
                .unwrap_or(false);
            self.cached_config_nal = Some(annex_b.to_vec());
            if changed {
                unsafe {
                    let _ = self.mft.ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
                }
                self.fallback_tracker.reset_counters();
            }
        } else {
            self.fallback_tracker.record_input();
        }

        let mut produced = self.feed_and_drain(annex_b, pts_us, rotation, mirror_h)?;
        if produced > 0 {
            self.fallback_tracker.record_output_success();
            return Ok(produced);
        }

        if self.fallback_tracker.should_fallback_to_software() {
            if self.switch_to_software_mft().is_ok() && !is_config {
                produced += self.feed_and_drain(annex_b, pts_us, rotation, mirror_h)?;
                if produced > 0 {
                    self.fallback_tracker.record_output_success();
                }
            }
        }
        Ok(produced)
    }

    fn feed_and_drain(
        &mut self,
        annex_b: &[u8],
        pts_us: u64,
        rotation: u16,
        mirror_h: bool,
    ) -> Result<u32, String> {
        let sample = create_input_sample(annex_b, pts_us)?;
        let mut produced = 0u32;

        unsafe {
            let mut hr = self.mft.ProcessInput(0, &sample, 0);
            if let Err(ref e) = hr {
                if e.code().0 == MF_E_NOTACCEPTING {
                    produced += self.drain_outputs(pts_us, rotation, mirror_h)?;
                    hr = self.mft.ProcessInput(0, &sample, 0);
                }
            }
            if hr.is_ok() {
                produced += self.drain_outputs(pts_us, rotation, mirror_h)?;
            }
        }
        Ok(produced)
    }

    fn drain_outputs(&mut self, pts_us: u64, rotation: u16, mirror_h: bool) -> Result<u32, String> {
        let mut count = 0u32;
        for _ in 0..8 {
            unsafe {
                let sample_opt = if self.mft_provides_samples {
                    None
                } else {
                    let info = self.mft.GetOutputStreamInfo(0).unwrap_or_default();
                    let bytes = (info.cbSize as usize).max(self.out_w * self.out_h * 3 / 2);
                    let s = MFCreateSample().map_err(|e| format!("MFCreateSample out failed: {e}"))?;
                    let b = MFCreateMemoryBuffer(bytes as u32)
                        .map_err(|e| format!("MFCreateMemoryBuffer out failed: {e}"))?;
                    let _ = s.AddBuffer(&b);
                    Some(s)
                };

                let mut out_buf = MFT_OUTPUT_DATA_BUFFER {
                    dwStreamID: 0,
                    pSample: std::mem::ManuallyDrop::new(sample_opt),
                    dwStatus: 0,
                    pEvents: std::mem::ManuallyDrop::new(None),
                };
                let mut status = 0u32;
                let res = self.mft.ProcessOutput(0, std::slice::from_mut(&mut out_buf), &mut status);

                let out_sample = std::mem::ManuallyDrop::into_inner(out_buf.pSample);
                let _out_events = std::mem::ManuallyDrop::into_inner(out_buf.pEvents);

                match res {
                    Ok(()) => {
                        if let Some(sample) = out_sample {
                            if self.extract_and_publish(&sample, pts_us, rotation, mirror_h) {
                                count += 1;
                            } else {
                                self.fallback_tracker.record_extract_failure();
                            }
                        }
                    }
                    Err(e) if e.code().0 == MF_E_TRANSFORM_STREAM_CHANGE => {
                        self.configure_nv12_output()?;
                    }
                    Err(e) if e.code().0 == MF_E_TRANSFORM_NEED_MORE_INPUT => {
                        break;
                    }
                    Err(_) => {
                        break;
                    }
                }
            }
        }
        Ok(count)
    }

    fn extract_and_publish(
        &mut self,
        sample: &IMFSample,
        pts_us: u64,
        rotation: u16,
        mirror_h: bool,
    ) -> bool {
        let Ok(buf) = (unsafe { sample.ConvertToContiguousBuffer() }) else {
            return false;
        };
        let w = self.crop_w.min(self.out_w).min(MAX_FRAME_W) & !1;
        let h = self.crop_h.min(self.out_h).min(MAX_FRAME_H) & !1;
        if w < 16 || h < 16 {
            return false;
        }
        let need = w * h * 3 / 2;
        self.scratch_nv12.resize(need, 0);

        let extracted = self.copy_from_dxgi_buffer(&buf, w, h)
            || self.copy_from_2d_buffer(&buf, w, h)
            || self.copy_from_linear_buffer(&buf, w, h);

        if !extracted {
            return false;
        }

        let (oriented_w, oriented_h, use_rotated) = if rotation % 360 == 0 {
            (w, h, false)
        } else {
            let (rw, rh) = rotate_nv12(&self.scratch_nv12, w, h, rotation, &mut self.rotated_nv12);
            if rw < 16 || rh < 16 {
                return false;
            }
            (rw, rh, true)
        };

        let (final_w, final_h, use_mirrored) = if mirror_h {
            let src_slice = if use_rotated {
                self.rotated_nv12.as_slice()
            } else {
                self.scratch_nv12.as_slice()
            };
            if !mirror_nv12_horizontal(src_slice, oriented_w, oriented_h, &mut self.mirrored_nv12) {
                return false;
            }
            (oriented_w, oriented_h, true)
        } else {
            (oriented_w, oriented_h, false)
        };

        let publish_slice = if use_mirrored {
            self.mirrored_nv12.as_slice()
        } else if use_rotated {
            self.rotated_nv12.as_slice()
        } else {
            self.scratch_nv12.as_slice()
        };

        // Guard: if an older vela-vcam.dll (kMaxHeight = 1080) is still installed before Re-register,
        // pillarbox portrait frames into 1280x720 here so Discord still gets live video instead of black.
        if !self.vcam_dll_supports_portrait && final_h > MAX_FRAME_H {
            if letterbox_nv12(
                publish_slice,
                final_w,
                final_h,
                1280,
                720,
                &mut self.letterboxed_nv12,
            ) {
                self.shm
                    .write_nv12(&self.letterboxed_nv12, 1280, 720, self.fps, pts_us);
            }
        } else {
            self.shm
                .write_nv12(publish_slice, final_w, final_h, self.fps, pts_us);
        }
        true
    }

    fn copy_from_dxgi_buffer(&mut self, buf: &IMFMediaBuffer, w: usize, h: usize) -> bool {
        let (Some(dev), Some(ctx)) = (self.d3d_device.as_ref(), self.d3d_ctx.as_ref()) else {
            return false;
        };
        let Ok(dxgi_buf) = buf.cast::<IMFDXGIBuffer>() else {
            return false;
        };
        unsafe {
            let mut raw_tex: *mut std::ffi::c_void = ptr::null_mut();
            if dxgi_buf.GetResource(&ID3D11Texture2D::IID, &mut raw_tex).is_err() || raw_tex.is_null() {
                return false;
            }
            let src_tex = ID3D11Texture2D::from_raw(raw_tex);
            let subresource = dxgi_buf.GetSubresourceIndex().unwrap_or(0);
            let mut desc = D3D11_TEXTURE2D_DESC::default();
            src_tex.GetDesc(&mut desc);
            let tex_w = desc.Width;
            let tex_h = desc.Height;
            if (tex_w as usize) < w || (tex_h as usize) < h {
                return false;
            }

            let need_new_staging = match self.staging_tex {
                Some((sw, sh, _)) => sw != tex_w || sh != tex_h,
                None => true,
            };
            if need_new_staging {
                let mut st_desc = desc;
                st_desc.MipLevels = 1;
                st_desc.ArraySize = 1;
                st_desc.BindFlags = 0;
                st_desc.MiscFlags = 0;
                st_desc.Usage = D3D11_USAGE_STAGING;
                st_desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ.0 as u32;
                let mut st: Option<ID3D11Texture2D> = None;
                if dev.CreateTexture2D(&st_desc, None, Some(&mut st)).is_err() {
                    return false;
                }
                self.staging_tex = st.map(|t| (tex_w, tex_h, t));
            }
            let Some((_, _, ref staging)) = self.staging_tex else {
                return false;
            };
            ctx.CopySubresourceRegion(staging, 0, 0, 0, 0, &src_tex, subresource, None);

            let mut mapped = D3D11_MAPPED_SUBRESOURCE::default();
            if ctx.Map(staging, 0, D3D11_MAP_READ, 0, Some(&mut mapped)).is_err() {
                return false;
            }
            let pitch = mapped.RowPitch as usize;
            let src_base = mapped.pData as *const u8;
            let dst = self.scratch_nv12.as_mut_ptr();
            if pitch >= w && !src_base.is_null() {
                for y in 0..h {
                    ptr::copy_nonoverlapping(src_base.add(y * pitch), dst.add(y * w), w);
                }
                let src_uv = src_base.add((tex_h as usize) * pitch);
                let dst_uv = dst.add(w * h);
                for y in 0..(h / 2) {
                    ptr::copy_nonoverlapping(src_uv.add(y * pitch), dst_uv.add(y * w), w);
                }
            }
            ctx.Unmap(staging, 0);
            pitch >= w && !src_base.is_null()
        }
    }

    fn copy_from_2d_buffer(&mut self, buf: &IMFMediaBuffer, w: usize, h: usize) -> bool {
        let Ok(buf2d) = buf.cast::<IMF2DBuffer>() else {
            return false;
        };
        unsafe {
            let mut scan0: *mut u8 = ptr::null_mut();
            let mut pitch: i32 = 0;
            if buf2d.Lock2D(&mut scan0, &mut pitch).is_err() || scan0.is_null() || pitch <= 0 {
                return false;
            }
            let p = pitch as usize;
            let ok = p >= w;
            if ok {
                let dst = self.scratch_nv12.as_mut_ptr();
                for y in 0..h {
                    ptr::copy_nonoverlapping(scan0.add(y * p), dst.add(y * w), w);
                }
                let src_uv = scan0.add(self.out_h * p);
                let dst_uv = dst.add(w * h);
                for y in 0..(h / 2) {
                    ptr::copy_nonoverlapping(src_uv.add(y * p), dst_uv.add(y * w), w);
                }
            }
            let _ = buf2d.Unlock2D();
            ok
        }
    }

    fn copy_from_linear_buffer(&mut self, buf: &IMFMediaBuffer, w: usize, h: usize) -> bool {
        unsafe {
            let mut ptr_data: *mut u8 = ptr::null_mut();
            let mut cur_len = 0u32;
            if buf.Lock(&mut ptr_data, None, Some(&mut cur_len)).is_err() || ptr_data.is_null() {
                return false;
            }
            let stride = self.out_stride.max(w);
            let min_bytes = stride * self.out_h + stride * (h / 2);
            let ok = (cur_len as usize) >= min_bytes;
            if ok {
                let dst = self.scratch_nv12.as_mut_ptr();
                for y in 0..h {
                    ptr::copy_nonoverlapping(ptr_data.add(y * stride), dst.add(y * w), w);
                }
                let src_uv = ptr_data.add(stride * self.out_h);
                let dst_uv = dst.add(w * h);
                for y in 0..(h / 2) {
                    ptr::copy_nonoverlapping(src_uv.add(y * stride), dst_uv.add(y * w), w);
                }
            }
            let _ = buf.Unlock();
            ok
        }
    }
}

impl Drop for WinWebcamSink {
    fn drop(&mut self) {
        unsafe {
            let _ = self
                .mft
                .ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
        }
        self.staging_tex = None;
        self._vcam = None;
        if self.mf_started {
            unsafe {
                let _ = MFShutdown();
            }
        }
        if self.com_inited {
            unsafe {
                CoUninitialize();
            }
        }
    }
}

fn try_attach_d3d11_dxva(
    mft: &IMFTransform,
) -> (
    Option<ID3D11Device>,
    Option<ID3D11DeviceContext>,
    Option<IMFDXGIDeviceManager>,
    bool,
) {
    unsafe {
        let levels = [D3D_FEATURE_LEVEL_11_0];
        let mut dev: Option<ID3D11Device> = None;
        let mut ctx: Option<ID3D11DeviceContext> = None;
        let flags = D3D11_CREATE_DEVICE_VIDEO_SUPPORT | D3D11_CREATE_DEVICE_BGRA_SUPPORT;
        if D3D11CreateDevice(
            None,
            D3D_DRIVER_TYPE_HARDWARE,
            HMODULE::default(),
            flags,
            Some(&levels),
            D3D11_SDK_VERSION,
            Some(&mut dev),
            None,
            Some(&mut ctx),
        )
        .is_err()
        {
            return (None, None, None, false);
        }
        let (Some(device), Some(context)) = (dev, ctx) else {
            return (None, None, None, false);
        };
        if let Ok(mt) = device.cast::<ID3D11Multithread>() {
            let _ = mt.SetMultithreadProtected(true);
        }

        let mut token = 0u32;
        let mut mgr: Option<IMFDXGIDeviceManager> = None;
        if MFCreateDXGIDeviceManager(&mut token, &mut mgr).is_err() {
            return (None, None, None, false);
        }
        let Some(manager) = mgr else {
            return (None, None, None, false);
        };
        if manager.ResetDevice(&device, token).is_err() {
            return (None, None, None, false);
        }
        let raw_ptr = manager.as_raw() as usize;
        if mft
            .ProcessMessage(MFT_MESSAGE_SET_D3D_MANAGER, raw_ptr)
            .is_err()
        {
            return (None, None, None, false);
        }
        (Some(device), Some(context), Some(manager), true)
    }
}

fn create_input_sample(data: &[u8], pts_us: u64) -> Result<IMFSample, String> {
    unsafe {
        let sample = MFCreateSample().map_err(|e| format!("MFCreateSample failed: {e}"))?;
        let buf = MFCreateMemoryBuffer(data.len() as u32)
            .map_err(|e| format!("MFCreateMemoryBuffer failed: {e}"))?;
        let mut dst: *mut u8 = ptr::null_mut();
        buf.Lock(&mut dst, None, None)
            .map_err(|e| format!("Buffer Lock failed: {e}"))?;
        ptr::copy_nonoverlapping(data.as_ptr(), dst, data.len());
        let _ = buf.Unlock();
        let _ = buf.SetCurrentLength(data.len() as u32);
        let _ = sample.AddBuffer(&buf);
        let _ = sample.SetSampleTime((pts_us as i64).saturating_mul(10));
        Ok(sample)
    }
}
