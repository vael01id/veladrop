//! Windows Remote Desktop backend (Milestone 11):
//! - Capture: DXGI Desktop Duplication (`IDXGIOutputDuplication`) over `ID3D11Device`
//!   with multi-monitor support and automatic recovery from `DXGI_ERROR_ACCESS_LOST` / UAC /
//!   display mode changes.
//! - Color/Scale: D3D11 Video Processor BGRA -> NV12 on GPU (with automatic CPU staging fallback).
//! - Encode: Windows Media Foundation H.264 Encoder MFT (hardware NVENC/AMF/QSV via `MFTEnumEx`
//!   with automatic fallback to software `CLSID_CMSH264EncoderMFT`, low-latency, SPS/PPS guaranteed
//!   on every IDR keyframe).
//! - Control: Win32 `SendInput` (absolute virtual-desktop & relative mouse, buttons, scroll,
//!   modifiers/shortcuts, Unicode text) + best-effort monitor privacy toggle.
//! - 0 MB idle: all COM/DXGI/D3D11/MFT resources exist solely inside `run_capture_loop` and drop
//!   immediately on disconnect.

#![cfg(target_os = "windows")]

use crate::remote_desktop::{
    quality_from_code, resolve_stream_profile, CaptureControl, H264ParameterCache, MetaPayload,
    OutboundVideoFrame, RemoteInputCommand, RemoteMonitorInfo, StreamProfile, BTN_ACT_DOUBLE,
    BTN_ACT_DOWN, BTN_ACT_UP, BTN_MIDDLE, BTN_RIGHT, FLAG_CONFIG, FLAG_KEYFRAME, KEY_ACT_DOWN,
    KEY_ACT_UP, META_FLAG_HW_ENCODE, META_FLAG_PRIVACY_ON, MOD_ALT, MOD_CTRL, MOD_SHIFT, MOD_WIN,
};
use std::mem::size_of;
use std::ptr;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::mpsc;
use windows::core::{Interface, GUID, VARIANT};
use windows::Win32::Foundation::{BOOL, E_ACCESSDENIED, HMODULE, LPARAM, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Direct3D::{D3D_DRIVER_TYPE_UNKNOWN, D3D_FEATURE_LEVEL_11_0};
use windows::Win32::Graphics::Direct3D11::{
    D3D11CreateDevice, ID3D11Device, ID3D11DeviceContext, ID3D11Multithread, ID3D11Texture2D,
    ID3D11VideoContext, ID3D11VideoDevice, ID3D11VideoProcessor, ID3D11VideoProcessorEnumerator,
    ID3D11VideoProcessorInputView, ID3D11VideoProcessorOutputView, D3D11_BIND_RENDER_TARGET,
    D3D11_CPU_ACCESS_READ, D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_CREATE_DEVICE_VIDEO_SUPPORT,
    D3D11_MAPPED_SUBRESOURCE, D3D11_MAP_READ, D3D11_SDK_VERSION, D3D11_TEX2D_VPIV,
    D3D11_TEX2D_VPOV, D3D11_TEXTURE2D_DESC, D3D11_USAGE_DEFAULT, D3D11_USAGE_STAGING,
    D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE, D3D11_VIDEO_PROCESSOR_CONTENT_DESC,
    D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC, D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC_0,
    D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC, D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC_0,
    D3D11_VIDEO_PROCESSOR_STREAM, D3D11_VIDEO_USAGE_OPTIMAL_SPEED, D3D11_VPIV_DIMENSION_TEXTURE2D,
    D3D11_VPOV_DIMENSION_TEXTURE2D,
};
use windows::Win32::Graphics::Dxgi::Common::{
    DXGI_FORMAT_B8G8R8A8_UNORM, DXGI_FORMAT_NV12, DXGI_RATIONAL, DXGI_SAMPLE_DESC,
};
use windows::Win32::Graphics::Dxgi::{
    CreateDXGIFactory1, IDXGIAdapter, IDXGIAdapter1, IDXGIFactory1, IDXGIOutput1,
    IDXGIOutputDuplication, IDXGIResource, DXGI_ERROR_ACCESS_LOST, DXGI_ERROR_INVALID_CALL,
    DXGI_ERROR_WAIT_TIMEOUT, DXGI_OUTDUPL_FRAME_INFO,
};
use windows::Win32::Media::MediaFoundation::{
    ICodecAPI, IMFActivate, IMFMediaBuffer, IMFMediaEventGenerator, IMFMediaType, IMFSample,
    IMFTransform, IMFDXGIDeviceManager, MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS,
    MFCreateDXGIDeviceManager, MFCreateDXGISurfaceBuffer,
    MFCreateMediaType, MFCreateMemoryBuffer, MFCreateSample, MFMediaType_Video, MFShutdown,
    MFStartup, MFTEnumEx, MFVideoFormat_H264, MFVideoFormat_NV12, MFSTARTUP_LITE,
    MFT_CATEGORY_VIDEO_ENCODER, MFT_ENUM_FLAG_ASYNCMFT, MFT_ENUM_FLAG_HARDWARE,
    MFT_ENUM_FLAG_SORTANDFILTER, MFT_ENUM_FLAG_SYNCMFT, MFT_MESSAGE_COMMAND_FLUSH,
    MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, MFT_MESSAGE_NOTIFY_END_OF_STREAM,
    MFT_MESSAGE_NOTIFY_START_OF_STREAM, MFT_MESSAGE_SET_D3D_MANAGER, MFT_OUTPUT_DATA_BUFFER,
    MFT_OUTPUT_STREAM_INFO, MFT_REGISTER_TYPE_INFO, MF_LOW_LATENCY, MF_MT_AVG_BITRATE,
    MF_MT_FRAME_RATE, MF_MT_FRAME_SIZE, MF_MT_INTERLACE_MODE, MF_MT_MAJOR_TYPE,
    MF_MT_MPEG2_PROFILE, MF_MT_PIXEL_ASPECT_RATIO, MF_MT_SUBTYPE, MF_TRANSFORM_ASYNC,
    MF_TRANSFORM_ASYNC_UNLOCK, MF_VERSION, METransformHaveOutput, METransformNeedInput,
    MFSampleExtension_CleanPoint,
};
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CoTaskMemFree, CoUninitialize, CLSCTX_INPROC_SERVER,
    COINIT_MULTITHREADED,
};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT, KEYEVENTF_EXTENDEDKEY,
    KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, MOUSEEVENTF_ABSOLUTE, MOUSEEVENTF_HWHEEL,
    MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP,
    MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_VIRTUALDESK,
    MOUSEEVENTF_WHEEL, MOUSEINPUT, VIRTUAL_KEY, VK_BACK, VK_CAPITAL, VK_CONTROL, VK_DELETE,
    VK_DOWN, VK_END, VK_ESCAPE, VK_F1, VK_F10, VK_F11, VK_F12, VK_F2, VK_F3, VK_F4, VK_F5, VK_F6,
    VK_F7, VK_F8, VK_F9, VK_HOME, VK_INSERT, VK_LEFT, VK_LWIN, VK_MEDIA_PLAY_PAUSE, VK_MENU,
    VK_NEXT, VK_PRIOR, VK_RETURN, VK_RIGHT, VK_SHIFT, VK_SNAPSHOT, VK_SPACE, VK_TAB, VK_UP,
    VK_VOLUME_DOWN, VK_VOLUME_MUTE, VK_VOLUME_UP,
};
use windows::Win32::UI::WindowsAndMessaging::{
    GetCursorPos, GetSystemMetrics, SendMessageTimeoutW, HWND_BROADCAST, SC_MONITORPOWER,
    SMTO_ABORTIFHUNG, SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN, SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN,
    WM_SYSCOMMAND,
};

// Software Microsoft H.264 Video Encoder MFT
const CLSID_CMSH264_ENCODER_MFT: GUID = GUID::from_u128(0x6ca50344_051a_4ded_9779_a43305165e35);

// ICodecAPI property GUIDs (documented in codecapi.h)
const CODECAPI_AV_LOW_LATENCY_MODE: GUID = GUID::from_u128(0x9c27891a_ed7a_40e1_88e8_b22727a024ee);
const CODECAPI_AV_ENC_COMMON_RATE_CONTROL_MODE: GUID =
    GUID::from_u128(0x1c0608e9_370c_4710_8a58_cb6181c42423);
const CODECAPI_AV_ENC_COMMON_MEAN_BIT_RATE: GUID =
    GUID::from_u128(0xf7222374_2144_4815_b550_a37f8e12ee52);
const CODECAPI_AV_ENC_MPV_GOP_SIZE: GUID = GUID::from_u128(0x95f31b26_95a4_41aa_9303_246a7fc6eef1);
const CODECAPI_AV_ENC_VIDEO_FORCE_KEY_FRAME: GUID =
    GUID::from_u128(0x398c1b98_8353_475a_9ef2_8f265d260345);
const CODECAPI_AV_ENC_COMMON_QUALITY_VS_SPEED: GUID =
    GUID::from_u128(0x98332df8_03cd_476b_89fa_3f9e442d1a00);

const MF_E_TRANSFORM_NEED_MORE_INPUT: i32 = 0xC00D6D72u32 as i32;
const MF_E_TRANSFORM_STREAM_CHANGE: i32 = 0xC00D6D61u32 as i32;
const MF_E_NOTACCEPTING: i32 = 0xC00D36B5u32 as i32;
const MF_E_NO_EVENTS_AVAILABLE: i32 = 0xC00D3E80u32 as i32;
const MF_EVENT_FLAG_NO_WAIT: u32 = 0x00000001;
const MFT_OUTPUT_STREAM_PROVIDES_SAMPLES: u32 = 0x00000100;
const MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES: u32 = 0x00000200;
const MF_VIDEO_INTERLACE_PROGRESSIVE: u32 = 2;
const H264_PROFILE_MAIN: u32 = 77;
const H264_PROFILE_BASE: u32 = 66;

fn pack_u32_pair(hi: u32, lo: u32) -> u64 {
    ((hi as u64) << 32) | (lo as u64)
}

/// Enumerate attached desktop monitors via DXGI (with Win32 primary fallback).
pub fn enumerate_monitors() -> Vec<RemoteMonitorInfo> {
    let mut monitors = Vec::new();
    unsafe {
        if let Ok(factory) = CreateDXGIFactory1::<IDXGIFactory1>() {
            let mut adapter_idx = 0u32;
            while let Ok(adapter) = factory.EnumAdapters1(adapter_idx) {
                adapter_idx += 1;
                let mut out_idx = 0u32;
                while let Ok(output) = adapter.EnumOutputs(out_idx) {
                    out_idx += 1;
                    if let Ok(desc) = output.GetDesc() {
                        if !desc.AttachedToDesktop.as_bool() {
                            continue;
                        }
                        let r = desc.DesktopCoordinates;
                        let w = (r.right - r.left).max(0) as u16;
                        let h = (r.bottom - r.top).max(0) as u16;
                        if w == 0 || h == 0 {
                            continue;
                        }
                        let raw_name: String = desc
                            .DeviceName
                            .iter()
                            .take_while(|&&c| c != 0)
                            .map(|&c| char::from_u32(c as u32).unwrap_or('?'))
                            .collect();
                        let index = monitors.len() as u8;
                        let primary = r.left == 0 && r.top == 0;
                        let friendly = if raw_name.is_empty() {
                            format!("Display {}", index + 1)
                        } else {
                            format!("Display {} ({})", index + 1, raw_name.trim_start_matches("\\\\.\\"))
                        };
                        monitors.push(RemoteMonitorInfo {
                            index,
                            name: friendly,
                            left: r.left,
                            top: r.top,
                            width: w,
                            height: h,
                            primary,
                        });
                    }
                }
            }
        }
    }

    if monitors.is_empty() {
        let b = crate::win32_native::primary_monitor_bounds();
        monitors.push(RemoteMonitorInfo {
            index: 0,
            name: "Display 1".to_string(),
            left: b.x,
            top: b.y,
            width: b.width.clamp(320, 7680) as u16,
            height: b.height.clamp(240, 4320) as u16,
            primary: true,
        });
    }
    monitors
}

/// Best-effort monitor privacy toggle via SC_MONITORPOWER. Automatically restored on disconnect.
pub fn set_monitor_privacy(enable: bool) {
    unsafe {
        let power_param = if enable { LPARAM(2) } else { LPARAM(-1) };
        let _ = SendMessageTimeoutW(
            HWND_BROADCAST,
            WM_SYSCOMMAND,
            WPARAM(SC_MONITORPOWER as usize),
            power_param,
            SMTO_ABORTIFHUNG,
            400,
            None,
        );
        if !enable {
            // Wake display reliably when restoring (+1/-1 micro-nudge forces DWM frame publish).
            let wake = [
                make_mouse_input(1, 0, 0, MOUSEEVENTF_MOVE),
                make_mouse_input(-1, 0, 0, MOUSEEVENTF_MOVE),
            ];
            let _ = SendInput(&wake, size_of::<INPUT>() as i32);
        }
    }
}

struct ComMfGuard {
    mf_started: bool,
    com_inited: bool,
}

impl ComMfGuard {
    fn enter() -> Result<Self, String> {
        let com_inited = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).is_ok() };
        let mf_started = unsafe { MFStartup(MF_VERSION, MFSTARTUP_LITE).is_ok() };
        if !mf_started {
            if com_inited {
                unsafe { CoUninitialize() };
            }
            return Err("Media Foundation MFStartup failed".to_string());
        }
        Ok(Self {
            mf_started,
            com_inited,
        })
    }
}

impl Drop for ComMfGuard {
    fn drop(&mut self) {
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

struct GpuColorConverter {
    video_ctx: ID3D11VideoContext,
    processor: ID3D11VideoProcessor,
    _enumerator: ID3D11VideoProcessorEnumerator,
    nv12_tex: ID3D11Texture2D,
    nv12_out_view: ID3D11VideoProcessorOutputView,
    staging_nv12: ID3D11Texture2D,
    video_device: ID3D11VideoDevice,
    dst_w: u32,
    dst_h: u32,
}

impl GpuColorConverter {
    fn new(
        device: &ID3D11Device,
        ctx: &ID3D11DeviceContext,
        src_w: u32,
        src_h: u32,
        dst_w: u32,
        dst_h: u32,
    ) -> Result<Self, String> {
        unsafe {
            let video_device: ID3D11VideoDevice = device
                .cast()
                .map_err(|e| format!("ID3D11VideoDevice unavailable: {e}"))?;
            let video_ctx: ID3D11VideoContext = ctx
                .cast()
                .map_err(|e| format!("ID3D11VideoContext unavailable: {e}"))?;

            let content_desc = D3D11_VIDEO_PROCESSOR_CONTENT_DESC {
                InputFrameFormat: D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE,
                InputFrameRate: DXGI_RATIONAL {
                    Numerator: 60,
                    Denominator: 1,
                },
                InputWidth: src_w,
                InputHeight: src_h,
                OutputFrameRate: DXGI_RATIONAL {
                    Numerator: 60,
                    Denominator: 1,
                },
                OutputWidth: dst_w,
                OutputHeight: dst_h,
                Usage: D3D11_VIDEO_USAGE_OPTIMAL_SPEED,
            };

            let enumerator = video_device
                .CreateVideoProcessorEnumerator(&content_desc)
                .map_err(|e| format!("CreateVideoProcessorEnumerator failed: {e}"))?;
            let processor = video_device
                .CreateVideoProcessor(&enumerator, 0)
                .map_err(|e| format!("CreateVideoProcessor failed: {e}"))?;

            let nv12_desc = D3D11_TEXTURE2D_DESC {
                Width: dst_w,
                Height: dst_h,
                MipLevels: 1,
                ArraySize: 1,
                Format: DXGI_FORMAT_NV12,
                SampleDesc: DXGI_SAMPLE_DESC {
                    Count: 1,
                    Quality: 0,
                },
                Usage: D3D11_USAGE_DEFAULT,
                BindFlags: D3D11_BIND_RENDER_TARGET.0 as u32,
                CPUAccessFlags: 0,
                MiscFlags: 0,
            };
            let mut nv12_tex: Option<ID3D11Texture2D> = None;
            device
                .CreateTexture2D(&nv12_desc, None, Some(&mut nv12_tex))
                .map_err(|e| format!("CreateTexture2D NV12 failed: {e}"))?;
            let nv12_tex = nv12_tex.ok_or_else(|| "NV12 texture null".to_string())?;

            let out_view_desc = D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC {
                ViewDimension: D3D11_VPOV_DIMENSION_TEXTURE2D,
                Anonymous: D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC_0 {
                    Texture2D: D3D11_TEX2D_VPOV { MipSlice: 0 },
                },
            };
            let mut nv12_out_view: Option<ID3D11VideoProcessorOutputView> = None;
            video_device
                .CreateVideoProcessorOutputView(&nv12_tex, &enumerator, &out_view_desc, Some(&mut nv12_out_view))
                .map_err(|e| format!("CreateVideoProcessorOutputView failed: {e}"))?;
            let nv12_out_view = nv12_out_view.ok_or_else(|| "NV12 output view null".to_string())?;

            let staging_desc = D3D11_TEXTURE2D_DESC {
                Width: dst_w,
                Height: dst_h,
                MipLevels: 1,
                ArraySize: 1,
                Format: DXGI_FORMAT_NV12,
                SampleDesc: DXGI_SAMPLE_DESC {
                    Count: 1,
                    Quality: 0,
                },
                Usage: D3D11_USAGE_STAGING,
                BindFlags: 0,
                CPUAccessFlags: D3D11_CPU_ACCESS_READ.0 as u32,
                MiscFlags: 0,
            };
            let mut staging_nv12: Option<ID3D11Texture2D> = None;
            device
                .CreateTexture2D(&staging_desc, None, Some(&mut staging_nv12))
                .map_err(|e| format!("CreateTexture2D staging NV12 failed: {e}"))?;
            let staging_nv12 = staging_nv12.ok_or_else(|| "Staging NV12 texture null".to_string())?;

            let src_rect = RECT {
                left: 0,
                top: 0,
                right: src_w as i32,
                bottom: src_h as i32,
            };
            let dst_rect = RECT {
                left: 0,
                top: 0,
                right: dst_w as i32,
                bottom: dst_h as i32,
            };
            video_ctx.VideoProcessorSetStreamSourceRect(&processor, 0, true, Some(&src_rect));
            video_ctx.VideoProcessorSetStreamDestRect(&processor, 0, true, Some(&dst_rect));
            video_ctx.VideoProcessorSetOutputTargetRect(&processor, true, Some(&dst_rect));

            Ok(Self {
                video_ctx,
                processor,
                _enumerator: enumerator,
                nv12_tex,
                nv12_out_view,
                staging_nv12,
                video_device,
                dst_w,
                dst_h,
            })
        }
    }

    fn convert_to_nv12_gpu(&self, src_bgra: &ID3D11Texture2D) -> Result<&ID3D11Texture2D, String> {
        unsafe {
            let in_view_desc = D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC {
                FourCC: 0,
                ViewDimension: D3D11_VPIV_DIMENSION_TEXTURE2D,
                Anonymous: D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC_0 {
                    Texture2D: D3D11_TEX2D_VPIV {
                        MipSlice: 0,
                        ArraySlice: 0,
                    },
                },
            };
            let mut in_view: Option<ID3D11VideoProcessorInputView> = None;
            self.video_device
                .CreateVideoProcessorInputView(
                    src_bgra,
                    &self._enumerator,
                    &in_view_desc,
                    Some(&mut in_view),
                )
                .map_err(|e| format!("CreateVideoProcessorInputView failed: {e}"))?;
            let in_view = in_view.ok_or_else(|| "Input view null".to_string())?;

            let stream = D3D11_VIDEO_PROCESSOR_STREAM {
                Enable: BOOL(1),
                OutputIndex: 0,
                InputFrameOrField: 0,
                PastFrames: 0,
                FutureFrames: 0,
                ppPastSurfaces: ptr::null_mut(),
                pInputSurface: std::mem::ManuallyDrop::new(Some(in_view)),
                ppFutureSurfaces: ptr::null_mut(),
                ppPastSurfacesRight: ptr::null_mut(),
                pInputSurfaceRight: std::mem::ManuallyDrop::new(None),
                ppFutureSurfacesRight: ptr::null_mut(),
            };
            let res = self.video_ctx.VideoProcessorBlt(
                &self.processor,
                &self.nv12_out_view,
                0,
                std::slice::from_ref(&stream),
            );
            // ManuallyDrop field in local stream: drop view cleanly after Blt.
            drop(std::mem::ManuallyDrop::into_inner(stream.pInputSurface));
            res.map_err(|e| format!("VideoProcessorBlt failed: {e}"))?;
            Ok(&self.nv12_tex)
        }
    }

    fn readback_nv12(&self, ctx: &ID3D11DeviceContext, out: &mut Vec<u8>) -> Result<(), String> {
        unsafe {
            ctx.CopyResource(&self.staging_nv12, &self.nv12_tex);
            let mut mapped = D3D11_MAPPED_SUBRESOURCE::default();
            ctx.Map(&self.staging_nv12, 0, D3D11_MAP_READ, 0, Some(&mut mapped))
                .map_err(|e| format!("Map staging NV12 failed: {e}"))?;

            let w = self.dst_w as usize;
            let h = self.dst_h as usize;
            let pitch = mapped.RowPitch as usize;
            let needed = w * h * 3 / 2;
            out.resize(needed, 0);
            let src_ptr = mapped.pData as *const u8;

            // Copy Y plane
            for row in 0..h {
                ptr::copy_nonoverlapping(
                    src_ptr.add(row * pitch),
                    out.as_mut_ptr().add(row * w),
                    w,
                );
            }
            // Copy UV plane
            let uv_src = src_ptr.add(h * pitch);
            let uv_dst = out.as_mut_ptr().add(w * h);
            let uv_h = h / 2;
            for row in 0..uv_h {
                ptr::copy_nonoverlapping(
                    uv_src.add(row * pitch),
                    uv_dst.add(row * w),
                    w,
                );
            }

            ctx.Unmap(&self.staging_nv12, 0);
            Ok(())
        }
    }
}

enum CaptureOutcome {
    FrameReady,
    Timeout,
    ReinitNeeded,
}

struct DxgiCapture {
    device: ID3D11Device,
    ctx: ID3D11DeviceContext,
    dupl: IDXGIOutputDuplication,
    src_w: u32,
    src_h: u32,
    gpu_conv: Option<GpuColorConverter>,
    staging_bgra: Option<ID3D11Texture2D>,
    dst_w: u32,
    dst_h: u32,
}

impl DxgiCapture {
    fn open(monitor_index: u8, dst_w: u16, dst_h: u16) -> Result<Self, String> {
        unsafe {
            let factory = CreateDXGIFactory1::<IDXGIFactory1>()
                .map_err(|e| format!("CreateDXGIFactory1 failed: {e}"))?;

            let mut target: Option<(IDXGIAdapter1, IDXGIOutput1, u32, u32)> = None;
            let mut seen = 0u8;
            let mut adapter_idx = 0u32;
            'outer: while let Ok(adapter) = factory.EnumAdapters1(adapter_idx) {
                adapter_idx += 1;
                let mut out_idx = 0u32;
                while let Ok(output) = adapter.EnumOutputs(out_idx) {
                    out_idx += 1;
                    let Ok(desc) = output.GetDesc() else {
                        continue;
                    };
                    if !desc.AttachedToDesktop.as_bool() {
                        continue;
                    }
                    let r = desc.DesktopCoordinates;
                    let w = (r.right - r.left).max(0) as u32;
                    let h = (r.bottom - r.top).max(0) as u32;
                    if w == 0 || h == 0 {
                        continue;
                    }
                    if seen == monitor_index {
                        let output1: IDXGIOutput1 = output
                            .cast()
                            .map_err(|e| format!("IDXGIOutput1 cast failed: {e}"))?;
                        target = Some((adapter, output1, w, h));
                        break 'outer;
                    }
                    seen = seen.saturating_add(1);
                }
            }

            let (adapter, output1, src_w, src_h) = target
                .ok_or_else(|| format!("DXGI monitor index {monitor_index} not found"))?;

            let adapter_base: IDXGIAdapter = adapter.cast().map_err(|e| format!("{e}"))?;
            let feature_levels = [D3D_FEATURE_LEVEL_11_0];
            let mut device: Option<ID3D11Device> = None;
            let mut ctx: Option<ID3D11DeviceContext> = None;

            let flags_video = D3D11_CREATE_DEVICE_BGRA_SUPPORT | D3D11_CREATE_DEVICE_VIDEO_SUPPORT;
            let created = D3D11CreateDevice(
                &adapter_base,
                D3D_DRIVER_TYPE_UNKNOWN,
                HMODULE::default(),
                flags_video,
                Some(&feature_levels),
                D3D11_SDK_VERSION,
                Some(&mut device),
                None,
                Some(&mut ctx),
            );
            if created.is_err() {
                D3D11CreateDevice(
                    &adapter_base,
                    D3D_DRIVER_TYPE_UNKNOWN,
                    HMODULE::default(),
                    D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                    Some(&feature_levels),
                    D3D11_SDK_VERSION,
                    Some(&mut device),
                    None,
                    Some(&mut ctx),
                )
                .map_err(|e| format!("D3D11CreateDevice failed: {e}"))?;
            }

            let device = device.ok_or_else(|| "D3D11Device null".to_string())?;
            let ctx = ctx.ok_or_else(|| "D3D11DeviceContext null".to_string())?;

            if let Ok(mt) = device.cast::<ID3D11Multithread>() {
                let _ = mt.SetMultithreadProtected(true);
            }

            let dupl = output1
                .DuplicateOutput(&device)
                .map_err(|e| format!("DXGI DuplicateOutput failed: {e}"))?;

            // Use exact physical desktop texture size from DXGI_OUTDUPL_DESC (immune to DPI virtualization).
            let dupl_desc = dupl.GetDesc();
            let phys_w = if dupl_desc.ModeDesc.Width > 0 {
                dupl_desc.ModeDesc.Width
            } else {
                src_w
            };
            let phys_h = if dupl_desc.ModeDesc.Height > 0 {
                dupl_desc.ModeDesc.Height
            } else {
                src_h
            };

            let (gpu_conv, staging_bgra) =
                Self::build_converters(&device, &ctx, phys_w, phys_h, dst_w as u32, dst_h as u32)?;

            Ok(Self {
                device,
                ctx,
                dupl,
                src_w: phys_w,
                src_h: phys_h,
                gpu_conv,
                staging_bgra,
                dst_w: dst_w as u32,
                dst_h: dst_h as u32,
            })
        }
    }

    unsafe fn build_converters(
        device: &ID3D11Device,
        ctx: &ID3D11DeviceContext,
        src_w: u32,
        src_h: u32,
        dst_w: u32,
        dst_h: u32,
    ) -> Result<(Option<GpuColorConverter>, Option<ID3D11Texture2D>), String> {
        let gpu_conv = GpuColorConverter::new(device, ctx, src_w, src_h, dst_w, dst_h).ok();
        let staging_bgra = if gpu_conv.is_none() {
            let st_desc = D3D11_TEXTURE2D_DESC {
                Width: src_w,
                Height: src_h,
                MipLevels: 1,
                ArraySize: 1,
                Format: DXGI_FORMAT_B8G8R8A8_UNORM,
                SampleDesc: DXGI_SAMPLE_DESC {
                    Count: 1,
                    Quality: 0,
                },
                Usage: D3D11_USAGE_STAGING,
                BindFlags: 0,
                CPUAccessFlags: D3D11_CPU_ACCESS_READ.0 as u32,
                MiscFlags: 0,
            };
            let mut tex: Option<ID3D11Texture2D> = None;
            device
                .CreateTexture2D(&st_desc, None, Some(&mut tex))
                .map_err(|e| format!("CreateTexture2D staging BGRA failed: {e}"))?;
            tex
        } else {
            None
        };
        Ok((gpu_conv, staging_bgra))
    }

    fn acquire_nv12(
        &mut self,
        timeout_ms: u32,
        need_cpu_buf: bool,
        cpu_nv12: &mut Vec<u8>,
    ) -> Result<CaptureOutcome, String> {
        unsafe {
            let mut info = DXGI_OUTDUPL_FRAME_INFO::default();
            let mut res: Option<IDXGIResource> = None;
            let hr = self.dupl.AcquireNextFrame(timeout_ms, &mut info, &mut res);
            if let Err(e) = hr {
                let code = e.code();
                if code == DXGI_ERROR_WAIT_TIMEOUT {
                    return Ok(CaptureOutcome::Timeout);
                }
                if code == DXGI_ERROR_ACCESS_LOST
                    || code == DXGI_ERROR_INVALID_CALL
                    || code == E_ACCESSDENIED
                {
                    return Ok(CaptureOutcome::ReinitNeeded);
                }
                return Err(format!("DXGI AcquireNextFrame failed: {e}"));
            }

            let copy_res = (|| -> Result<(), String> {
                let resource = res.ok_or_else(|| "DXGI resource null".to_string())?;
                let tex: ID3D11Texture2D = resource
                    .cast()
                    .map_err(|e| format!("DXGI texture cast failed: {e}"))?;

                let mut desc = D3D11_TEXTURE2D_DESC::default();
                tex.GetDesc(&mut desc);
                if desc.Width != self.src_w || desc.Height != self.src_h {
                    let (gc, st) = Self::build_converters(
                        &self.device,
                        &self.ctx,
                        desc.Width,
                        desc.Height,
                        self.dst_w,
                        self.dst_h,
                    )?;
                    self.src_w = desc.Width;
                    self.src_h = desc.Height;
                    self.gpu_conv = gc;
                    self.staging_bgra = st;
                }

                if let Some(ref conv) = self.gpu_conv {
                    conv.convert_to_nv12_gpu(&tex)?;
                    if need_cpu_buf {
                        conv.readback_nv12(&self.ctx, cpu_nv12)?;
                    }
                } else if let Some(ref st) = self.staging_bgra {
                    self.ctx.CopyResource(st, &tex);
                    let mut mapped = D3D11_MAPPED_SUBRESOURCE::default();
                    self.ctx
                        .Map(st, 0, D3D11_MAP_READ, 0, Some(&mut mapped))
                        .map_err(|e| format!("Map staging BGRA failed: {e}"))?;
                    bgra_to_nv12_scaled(
                        mapped.pData as *const u8,
                        self.src_w as usize,
                        self.src_h as usize,
                        mapped.RowPitch as usize,
                        self.dst_w as usize,
                        self.dst_h as usize,
                        cpu_nv12,
                    );
                    self.ctx.Unmap(st, 0);
                }
                Ok(())
            })();

            let _ = self.dupl.ReleaseFrame();
            match copy_res {
                Ok(()) => Ok(CaptureOutcome::FrameReady),
                Err(ref e) if e == "reinit_res_changed" => Ok(CaptureOutcome::ReinitNeeded),
                Err(e) => Err(e),
            }
        }
    }

    fn nv12_gpu_texture(&self) -> Option<&ID3D11Texture2D> {
        self.gpu_conv.as_ref().map(|c| &c.nv12_tex)
    }
}

/// Fast BT.601 CPU BGRA -> NV12 converter with nearest-neighbor scaling fallback.
fn bgra_to_nv12_scaled(
    bgra: *const u8,
    src_w: usize,
    src_h: usize,
    src_pitch: usize,
    dst_w: usize,
    dst_h: usize,
    out: &mut Vec<u8>,
) {
    let y_len = dst_w * dst_h;
    let uv_len = y_len / 2;
    out.resize(y_len + uv_len, 128);
    let (y_plane, uv_plane) = out.split_at_mut(y_len);

    unsafe {
        for dy in 0..dst_h {
            let sy = (dy * src_h) / dst_h;
            let row_ptr = bgra.add(sy * src_pitch);
            let y_row = &mut y_plane[dy * dst_w..(dy + 1) * dst_w];
            let write_uv = (dy & 1) == 0;
            let mut uv_row = if write_uv {
                Some(&mut uv_plane[(dy / 2) * dst_w..(dy / 2 + 1) * dst_w])
            } else {
                None
            };

            for dx in 0..dst_w {
                let sx = (dx * src_w) / dst_w;
                let px = row_ptr.add(sx * 4);
                let b = *px as i32;
                let g = *px.add(1) as i32;
                let r = *px.add(2) as i32;
                let y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                y_row[dx] = y.clamp(0, 255) as u8;

                if let Some(ref mut uv) = uv_row {
                    if (dx & 1) == 0 {
                        let u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                        let v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                        uv[dx] = u.clamp(0, 255) as u8;
                        uv[dx + 1] = v.clamp(0, 255) as u8;
                    }
                }
            }
        }
    }
}

struct MfH264Encoder {
    mft: IMFTransform,
    event_gen: Option<IMFMediaEventGenerator>,
    codec_api: Option<ICodecAPI>,
    _dxgi_mgr: Option<IMFDXGIDeviceManager>,
    hw_encode: bool,
    uses_dxgi_surface: bool,
    is_async: bool,
    pending_inputs: u32,
    provides_samples: bool,
    out_buf_min_size: u32,
    width: u16,
    height: u16,
    fps: u16,
    frame_idx: u64,
    param_cache: H264ParameterCache,
}

impl MfH264Encoder {
    fn open(device: Option<&ID3D11Device>, profile: StreamProfile) -> Result<Self, String> {
        // 1) Try hardware H.264 encoder MFT (NVENC / AMF / QuickSync)
        if let Ok(hw) = Self::try_open_hardware(device, profile) {
            return Ok(hw);
        }
        // 2) Fallback to built-in software Microsoft H.264 Encoder MFT
        Self::open_software(profile)
    }

    fn try_open_hardware(
        device: Option<&ID3D11Device>,
        profile: StreamProfile,
    ) -> Result<Self, String> {
        unsafe {
            let in_info = MFT_REGISTER_TYPE_INFO {
                guidMajorType: MFMediaType_Video,
                guidSubtype: MFVideoFormat_NV12,
            };
            let out_info = MFT_REGISTER_TYPE_INFO {
                guidMajorType: MFMediaType_Video,
                guidSubtype: MFVideoFormat_H264,
            };

            let mut activates_ptr: *mut Option<IMFActivate> = ptr::null_mut();
            let mut count: u32 = 0;
            let flags = MFT_ENUM_FLAG_HARDWARE
                | MFT_ENUM_FLAG_ASYNCMFT
                | MFT_ENUM_FLAG_SYNCMFT
                | MFT_ENUM_FLAG_SORTANDFILTER;

            MFTEnumEx(
                MFT_CATEGORY_VIDEO_ENCODER,
                flags,
                Some(&in_info),
                Some(&out_info),
                &mut activates_ptr,
                &mut count,
            )
            .map_err(|e| format!("MFTEnumEx hardware encoder failed: {e}"))?;

            if count == 0 || activates_ptr.is_null() {
                if !activates_ptr.is_null() {
                    CoTaskMemFree(Some(activates_ptr as *const _));
                }
                return Err("No hardware H.264 MFT found".to_string());
            }

            let slice = std::slice::from_raw_parts_mut(activates_ptr, count as usize);
            let mut activates: Vec<IMFActivate> = Vec::with_capacity(count as usize);
            for slot in slice.iter_mut() {
                if let Some(act) = slot.take() {
                    activates.push(act);
                }
            }
            CoTaskMemFree(Some(activates_ptr as *const _));

            for act in activates {
                let Ok(mft) = act.ActivateObject::<IMFTransform>() else {
                    continue;
                };
                match Self::configure_mft(mft, device, profile, true) {
                    Ok(enc) => return Ok(enc),
                    Err(_) => {
                        let _ = act.ShutdownObject();
                    }
                }
            }
            Err("No hardware H.264 MFT initialized".to_string())
        }
    }

    fn open_software(profile: StreamProfile) -> Result<Self, String> {
        unsafe {
            let mft: IMFTransform = CoCreateInstance(
                &CLSID_CMSH264_ENCODER_MFT,
                None,
                CLSCTX_INPROC_SERVER,
            )
            .map_err(|e| format!("Software H.264 MFT create failed: {e}"))?;
            Self::configure_mft(mft, None, profile, false)
        }
    }

    fn configure_mft(
        mft: IMFTransform,
        device: Option<&ID3D11Device>,
        profile: StreamProfile,
        hw_encode: bool,
    ) -> Result<Self, String> {
        unsafe {
            let mut is_async = false;
            if let Ok(attrs) = mft.GetAttributes() {
                let _ = attrs.SetUINT32(&MF_LOW_LATENCY, 1);
                if attrs.GetUINT32(&MF_TRANSFORM_ASYNC).unwrap_or(0) != 0 {
                    is_async = true;
                    attrs
                        .SetUINT32(&MF_TRANSFORM_ASYNC_UNLOCK, 1)
                        .map_err(|e| format!("Async MFT unlock failed: {e}"))?;
                }
            }

            let event_gen = if is_async {
                Some(
                    mft.cast::<IMFMediaEventGenerator>()
                        .map_err(|e| format!("Async MFT missing IMFMediaEventGenerator: {e}"))?,
                )
            } else {
                None
            };

            let mut dxgi_mgr: Option<IMFDXGIDeviceManager> = None;
            let mut uses_dxgi_surface = false;
            if hw_encode {
                if let Some(dev) = device {
                    let mut token = 0u32;
                    let mut mgr: Option<IMFDXGIDeviceManager> = None;
                    if MFCreateDXGIDeviceManager(&mut token, &mut mgr).is_ok() {
                        if let Some(m) = mgr {
                            if m.ResetDevice(dev, token).is_ok() {
                                let raw_ptr = m.as_raw() as usize;
                                if mft
                                    .ProcessMessage(MFT_MESSAGE_SET_D3D_MANAGER, raw_ptr)
                                    .is_ok()
                                {
                                    dxgi_mgr = Some(m);
                                    uses_dxgi_surface = true;
                                }
                            }
                        }
                    }
                }
            }

            // Configure low-latency & bitrate on ICodecAPI (best-effort)
            let codec_api = mft.cast::<ICodecAPI>().ok();
            if let Some(ref api) = codec_api {
                let _ = api.SetValue(&CODECAPI_AV_LOW_LATENCY_MODE, &VARIANT::from(true));
                // 0 = CBR, 2 = Unconstrained VBR; CBR gives steadier remote latency
                let _ = api.SetValue(&CODECAPI_AV_ENC_COMMON_RATE_CONTROL_MODE, &VARIANT::from(0u32));
                let _ = api.SetValue(
                    &CODECAPI_AV_ENC_COMMON_MEAN_BIT_RATE,
                    &VARIANT::from(profile.bitrate_kbps.saturating_mul(1000)),
                );
                let gop = (profile.fps as u32).saturating_mul(2).max(30);
                let _ = api.SetValue(&CODECAPI_AV_ENC_MPV_GOP_SIZE, &VARIANT::from(gop));
                let _ = api.SetValue(&CODECAPI_AV_ENC_COMMON_QUALITY_VS_SPEED, &VARIANT::from(35u32));
            }

            // Output type MUST be set BEFORE input type on H.264 encoder MFTs.
            let out_mt: IMFMediaType =
                MFCreateMediaType().map_err(|e| format!("MFCreateMediaType output failed: {e}"))?;
            out_mt
                .SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_H264)
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetUINT32(&MF_MT_AVG_BITRATE, profile.bitrate_kbps.saturating_mul(1000))
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetUINT32(&MF_MT_INTERLACE_MODE, MF_VIDEO_INTERLACE_PROGRESSIVE)
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetUINT64(
                    &MF_MT_FRAME_SIZE,
                    pack_u32_pair(profile.width as u32, profile.height as u32),
                )
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetUINT64(&MF_MT_FRAME_RATE, pack_u32_pair(profile.fps as u32, 1))
                .map_err(|e| format!("{e}"))?;
            out_mt
                .SetUINT64(&MF_MT_PIXEL_ASPECT_RATIO, pack_u32_pair(1, 1))
                .map_err(|e| format!("{e}"))?;
            let _ = out_mt.SetUINT32(&MF_MT_MPEG2_PROFILE, H264_PROFILE_MAIN);

            if mft.SetOutputType(0, &out_mt, 0).is_err() {
                let _ = out_mt.SetUINT32(&MF_MT_MPEG2_PROFILE, H264_PROFILE_BASE);
                mft.SetOutputType(0, &out_mt, 0)
                    .map_err(|e| format!("SetOutputType H.264 failed: {e}"))?;
            }

            // Input type: NV12
            let in_mt: IMFMediaType =
                MFCreateMediaType().map_err(|e| format!("MFCreateMediaType input failed: {e}"))?;
            in_mt
                .SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)
                .map_err(|e| format!("{e}"))?;
            in_mt
                .SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_NV12)
                .map_err(|e| format!("{e}"))?;
            in_mt
                .SetUINT32(&MF_MT_INTERLACE_MODE, MF_VIDEO_INTERLACE_PROGRESSIVE)
                .map_err(|e| format!("{e}"))?;
            in_mt
                .SetUINT64(
                    &MF_MT_FRAME_SIZE,
                    pack_u32_pair(profile.width as u32, profile.height as u32),
                )
                .map_err(|e| format!("{e}"))?;
            in_mt
                .SetUINT64(&MF_MT_FRAME_RATE, pack_u32_pair(profile.fps as u32, 1))
                .map_err(|e| format!("{e}"))?;
            in_mt
                .SetUINT64(&MF_MT_PIXEL_ASPECT_RATIO, pack_u32_pair(1, 1))
                .map_err(|e| format!("{e}"))?;

            mft.SetInputType(0, &in_mt, 0)
                .map_err(|e| format!("SetInputType NV12 failed: {e}"))?;

            let out_info: MFT_OUTPUT_STREAM_INFO = mft
                .GetOutputStreamInfo(0)
                .unwrap_or_default();
            let provides_samples = (out_info.dwFlags
                & (MFT_OUTPUT_STREAM_PROVIDES_SAMPLES | MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES))
                != 0;
            let out_buf_min_size = out_info.cbSize.max(256 * 1024);

            mft.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0)
                .map_err(|e| format!("BEGIN_STREAMING failed: {e}"))?;
            let _ = mft.ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);

            Ok(Self {
                mft,
                event_gen,
                codec_api,
                _dxgi_mgr: dxgi_mgr,
                hw_encode,
                uses_dxgi_surface,
                is_async,
                pending_inputs: 0,
                provides_samples,
                out_buf_min_size,
                width: profile.width,
                height: profile.height,
                fps: profile.fps,
                frame_idx: 0,
                param_cache: H264ParameterCache::new(),
            })
        }
    }

    fn request_keyframe(&self) {
        if let Some(ref api) = self.codec_api {
            unsafe {
                let _ = api.SetValue(&CODECAPI_AV_ENC_VIDEO_FORCE_KEY_FRAME, &VARIANT::from(1u32));
            }
        }
    }

    fn encode_frame(
        &mut self,
        gpu_tex: Option<&ID3D11Texture2D>,
        cpu_nv12: Option<&[u8]>,
        force_keyframe: bool,
        pts_us: u64,
    ) -> Result<Vec<(Vec<u8>, u8)>, String> {
        if force_keyframe {
            self.request_keyframe();
        }
        unsafe {
            let sample: IMFSample =
                MFCreateSample().map_err(|e| format!("MFCreateSample failed: {e}"))?;

            let buffer: IMFMediaBuffer = if self.uses_dxgi_surface {
                if let Some(tex) = gpu_tex {
                    MFCreateDXGISurfaceBuffer(&ID3D11Texture2D::IID, tex, 0, false)
                        .map_err(|e| format!("MFCreateDXGISurfaceBuffer failed: {e}"))?
                } else {
                    return Err("GPU texture missing for DXGI encoder".to_string());
                }
            } else {
                let bytes = cpu_nv12.ok_or_else(|| "CPU NV12 buffer missing".to_string())?;
                let expected = (self.width as usize) * (self.height as usize) * 3 / 2;
                if bytes.len() < expected {
                    return Err("CPU NV12 buffer too small".to_string());
                }
                let mb = MFCreateMemoryBuffer(expected as u32)
                    .map_err(|e| format!("MFCreateMemoryBuffer failed: {e}"))?;
                let mut dst_ptr: *mut u8 = ptr::null_mut();
                mb.Lock(&mut dst_ptr, None, None)
                    .map_err(|e| format!("Buffer Lock failed: {e}"))?;
                ptr::copy_nonoverlapping(bytes.as_ptr(), dst_ptr, expected);
                let _ = mb.Unlock();
                let _ = mb.SetCurrentLength(expected as u32);
                mb
            };

            sample
                .AddBuffer(&buffer)
                .map_err(|e| format!("Sample AddBuffer failed: {e}"))?;
            let dur_100ns = (10_000_000i64 / (self.fps.max(1) as i64)).max(1);
            let pts_100ns = (pts_us as i64).saturating_mul(10);
            let _ = sample.SetSampleTime(pts_100ns);
            let _ = sample.SetSampleDuration(dur_100ns);
            self.frame_idx = self.frame_idx.wrapping_add(1);

            let mut outputs = Vec::new();
            if self.is_async {
                self.pump_async_input_and_output(&sample, &mut outputs)?;
            } else {
                self.pump_sync_input_and_output(&sample, &mut outputs)?;
            }
            Ok(outputs)
        }
    }

    unsafe fn pump_sync_input_and_output(
        &mut self,
        sample: &IMFSample,
        outputs: &mut Vec<(Vec<u8>, u8)>,
    ) -> Result<(), String> {
        let mut res = self.mft.ProcessInput(0, sample, 0);
        if let Err(ref e) = res {
            if e.code().0 == MF_E_NOTACCEPTING {
                self.drain_sync_outputs(outputs)?;
                res = self.mft.ProcessInput(0, sample, 0);
            }
        }
        res.map_err(|e| format!("Sync MFT ProcessInput failed: {e}"))?;
        self.drain_sync_outputs(outputs)
    }

    unsafe fn drain_sync_outputs(&mut self, outputs: &mut Vec<(Vec<u8>, u8)>) -> Result<(), String> {
        for _ in 0..8 {
            match self.pull_one_output()? {
                Some(item) => outputs.push(item),
                None => break,
            }
        }
        Ok(())
    }

    unsafe fn pump_async_input_and_output(
        &mut self,
        sample: &IMFSample,
        outputs: &mut Vec<(Vec<u8>, u8)>,
    ) -> Result<(), String> {
        let Some(ev_gen) = self.event_gen.clone() else {
            return Err("Missing async event generator".to_string());
        };
        let deadline = Instant::now() + Duration::from_millis(200);
        let mut fed = false;

        // If a previous call already received METransformNeedInput, use that credit immediately!
        if self.pending_inputs > 0 {
            self.pending_inputs -= 1;
            self.mft
                .ProcessInput(0, sample, 0)
                .map_err(|e| format!("Async MFT ProcessInput failed: {e}"))?;
            fed = true;
        }

        while Instant::now() < deadline {
            let ev_res = ev_gen.GetEvent(MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS(
                MF_EVENT_FLAG_NO_WAIT,
            ));
            match ev_res {
                Ok(ev) => {
                    let etype = ev.GetType().unwrap_or(0);
                    if etype == METransformNeedInput.0 as u32 {
                        if !fed {
                            self.mft
                                .ProcessInput(0, sample, 0)
                                .map_err(|e| format!("Async MFT ProcessInput failed: {e}"))?;
                            fed = true;
                        } else {
                            // Preserve extra NeedInput credit for the next frame instead of dropping it!
                            self.pending_inputs = self.pending_inputs.saturating_add(1);
                        }
                    } else if etype == METransformHaveOutput.0 as u32 {
                        if let Some(item) = self.pull_one_output()? {
                            outputs.push(item);
                        }
                        if fed {
                            // Drain any other queued events cleanly without losing NeedInput credits.
                            while let Ok(next_ev) = ev_gen.GetEvent(
                                MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS(MF_EVENT_FLAG_NO_WAIT),
                            ) {
                                let nt = next_ev.GetType().unwrap_or(0);
                                if nt == METransformHaveOutput.0 as u32 {
                                    if let Some(item) = self.pull_one_output()? {
                                        outputs.push(item);
                                    }
                                } else if nt == METransformNeedInput.0 as u32 {
                                    self.pending_inputs = self.pending_inputs.saturating_add(1);
                                }
                            }
                            return Ok(());
                        }
                    }
                }
                Err(e) if e.code().0 == MF_E_NO_EVENTS_AVAILABLE => {
                    if fed && !outputs.is_empty() {
                        return Ok(());
                    }
                    // On initial warmup frames where MFT buffers 1-2 inputs before first output,
                    // return immediately once fed AND we already have another NeedInput credit!
                    if fed && self.pending_inputs > 0 {
                        return Ok(());
                    }
                    std::thread::sleep(Duration::from_millis(1));
                }
                Err(e) => return Err(format!("Async MFT GetEvent failed: {e}")),
            }
        }
        if !fed {
            return Err("Async MFT timed out waiting for METransformNeedInput".to_string());
        }
        Ok(())
    }

    unsafe fn pull_one_output(&mut self) -> Result<Option<(Vec<u8>, u8)>, String> {
        let provided_sample = if self.provides_samples {
            None
        } else {
            let s = MFCreateSample().map_err(|e| format!("Out sample create failed: {e}"))?;
            let b = MFCreateMemoryBuffer(self.out_buf_min_size)
                .map_err(|e| format!("Out buffer create failed: {e}"))?;
            s.AddBuffer(&b).map_err(|e| format!("{e}"))?;
            Some(s)
        };

        let mut out_buf = MFT_OUTPUT_DATA_BUFFER {
            dwStreamID: 0,
            pSample: std::mem::ManuallyDrop::new(provided_sample),
            dwStatus: 0,
            pEvents: std::mem::ManuallyDrop::new(None),
        };
        let mut status = 0u32;
        let res = self
            .mft
            .ProcessOutput(0, std::slice::from_mut(&mut out_buf), &mut status);
        let out_sample = std::mem::ManuallyDrop::into_inner(out_buf.pSample);
        let _out_events = std::mem::ManuallyDrop::into_inner(out_buf.pEvents);

        match res {
            Ok(()) => {}
            Err(e) if e.code().0 == MF_E_TRANSFORM_NEED_MORE_INPUT => return Ok(None),
            Err(e) if e.code().0 == MF_E_TRANSFORM_STREAM_CHANGE => {
                // Re-query output stream info cleanly
                if let Ok(info) = self.mft.GetOutputStreamInfo(0) {
                    self.out_buf_min_size = info.cbSize.max(256 * 1024);
                }
                return Ok(None);
            }
            Err(e) => return Err(format!("ProcessOutput failed: {e}")),
        }

        let Some(sample) = out_sample else {
            return Ok(None);
        };
        let is_clean_point = sample
            .GetUINT32(&MFSampleExtension_CleanPoint)
            .unwrap_or(0)
            != 0;
        let buf = sample
            .ConvertToContiguousBuffer()
            .map_err(|e| format!("ConvertToContiguousBuffer failed: {e}"))?;

        let mut data_ptr: *mut u8 = ptr::null_mut();
        let mut cur_len = 0u32;
        buf.Lock(&mut data_ptr, None, Some(&mut cur_len))
            .map_err(|e| format!("Output buffer Lock failed: {e}"))?;
        let raw = if cur_len > 0 && !data_ptr.is_null() {
            std::slice::from_raw_parts(data_ptr, cur_len as usize).to_vec()
        } else {
            Vec::new()
        };
        let _ = buf.Unlock();

        if raw.is_empty() {
            return Ok(None);
        }

        let (processed, is_idr, is_cfg) = self.param_cache.process_annexb(&raw);
        let mut flags = 0u8;
        if is_idr || is_clean_point {
            flags |= FLAG_KEYFRAME;
        }
        if is_cfg {
            flags |= FLAG_CONFIG;
        }
        Ok(Some((processed, flags)))
    }
}

impl Drop for MfH264Encoder {
    fn drop(&mut self) {
        unsafe {
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
            let _ = self.mft.ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
        }
    }
}

pub fn run_capture_loop(
    route: String,
    mut monitors: Vec<RemoteMonitorInfo>,
    initial_profile: StreamProfile,
    control: Arc<CaptureControl>,
    frame_tx: mpsc::Sender<OutboundVideoFrame>,
) -> Option<String> {
    let _guard = match ComMfGuard::enter() {
        Ok(g) => g,
        Err(e) => return Some(e),
    };

    let mut active_monitor = control.target_monitor.load(Ordering::Relaxed);
    let mut active_quality = control.target_quality.load(Ordering::Relaxed);
    let mut active_profile = initial_profile;
    let mut capture: Option<DxgiCapture> = None;
    let mut encoder: Option<MfH264Encoder> = None;
    let mut cpu_nv12: Vec<u8> = Vec::new();
    let mut has_last_frame = false;
    let mut sent_first_keyframe = false;
    let mut warmup_frames_left: u8 = 4;
    let mut init_timeout_streak: u8 = 0;
    let mut hw_disabled = false;
    let mut hw_empty_streak = 0u32;

    let session_start = Instant::now();
    let mut fps_window_start = Instant::now();
    let mut fps_frames = 0u32;
    let mut last_send_at = Instant::now();
    let mut last_cursor_state: Option<(u16, u16, bool)> = None;

    while !control.stop.load(Ordering::Relaxed) {
        // Sample real Windows cursor position and push lightweight 5-byte PKT_CURSOR updates.
        if let Some(mon) = monitors
            .get(active_monitor as usize)
            .or_else(|| monitors.first())
        {
            let mut pt = POINT::default();
            if unsafe { GetCursorPos(&mut pt) }.is_ok() {
                let in_mon = pt.x >= mon.left
                    && pt.x < mon.left + mon.width as i32
                    && pt.y >= mon.top
                    && pt.y < mon.top + mon.height as i32;
                let nx = if mon.width > 1 {
                    (((pt.x - mon.left) as f64 / (mon.width as f64 - 1.0)).clamp(0.0, 1.0)
                        * 65535.0)
                        .round() as u16
                } else {
                    0
                };
                let ny = if mon.height > 1 {
                    (((pt.y - mon.top) as f64 / (mon.height as f64 - 1.0)).clamp(0.0, 1.0)
                        * 65535.0)
                        .round() as u16
                } else {
                    0
                };
                let cur_state = (nx, ny, in_mon);
                if last_cursor_state != Some(cur_state) {
                    last_cursor_state = Some(cur_state);
                    let _ = frame_tx.try_send(OutboundVideoFrame::Cursor {
                        norm_x: nx,
                        norm_y: ny,
                        visible: in_mon,
                    });
                }
            }
        }
        let want_monitor = control.target_monitor.load(Ordering::Relaxed);
        let want_quality = control.target_quality.load(Ordering::Relaxed);

        if want_monitor != active_monitor || want_quality != active_quality {
            active_monitor = want_monitor;
            active_quality = want_quality;
            monitors = enumerate_monitors();
            let mon = monitors
                .get(active_monitor as usize)
                .or_else(|| monitors.first());
            if let Some(m) = mon {
                active_profile = resolve_stream_profile(
                    &route,
                    quality_from_code(active_quality),
                    m.width,
                    m.height,
                    None,
                    None,
                    None,
                );
            }
            capture = None;
            encoder = None;
            has_last_frame = false;
            control.force_keyframe.store(true, Ordering::SeqCst);
        }

        // Lazy (re-)open DXGI capture + MF H.264 encoder
        if capture.is_none() || encoder.is_none() {
            match DxgiCapture::open(active_monitor, active_profile.width, active_profile.height) {
                Ok(cap) => {
                    let enc_res = if hw_disabled {
                        MfH264Encoder::open_software(active_profile)
                    } else {
                        MfH264Encoder::open(Some(&cap.device), active_profile)
                    };
                    match enc_res {
                        Ok(enc) => {
                            let mut meta_flags = 0u16;
                            if enc.hw_encode {
                                meta_flags |= META_FLAG_HW_ENCODE;
                            }
                            if control.privacy_enabled.load(Ordering::Relaxed) {
                                meta_flags |= META_FLAG_PRIVACY_ON;
                            }
                            let meta = MetaPayload {
                                width: active_profile.width,
                                height: active_profile.height,
                                monitor_idx: active_monitor,
                                monitor_count: monitors.len().max(1) as u8,
                                fps: active_profile.fps,
                                flags: meta_flags,
                                bitrate_kbps: active_profile.bitrate_kbps.min(u16::MAX as u32) as u16,
                            };
                            if frame_tx.blocking_send(OutboundVideoFrame::Meta(meta)).is_err() {
                                break;
                            }
                            capture = Some(cap);
                            encoder = Some(enc);
                            has_last_frame = false;
                            sent_first_keyframe = false;
                            warmup_frames_left = 4;
                            init_timeout_streak = 0;
                            hw_empty_streak = 0;
                            control.force_keyframe.store(true, Ordering::SeqCst);
                        }
                        Err(e) => {
                            return Some(format!("H.264 encoder init failed: {e}"));
                        }
                    }
                }
                Err(_) => {
                    // During UAC / secure desktop / lock screen transitions, DuplicateOutput can fail temporarily.
                    let _ = frame_tx.try_send(OutboundVideoFrame::Ping);
                    std::thread::sleep(Duration::from_millis(160));
                    continue;
                }
            }
        }

        let frame_interval = Duration::from_micros(1_000_000 / (active_profile.fps.max(15) as u64));
        let loop_start = Instant::now();

        let cap = capture.as_mut().unwrap();
        let enc = encoder.as_mut().unwrap();
        let need_cpu = !enc.uses_dxgi_surface;

        let timeout_ms = (frame_interval.as_millis() as u32).clamp(8, 33);
        let outcome = match cap.acquire_nv12(timeout_ms, need_cpu, &mut cpu_nv12) {
            Ok(o) => o,
            Err(_) => CaptureOutcome::ReinitNeeded,
        };

        match outcome {
            CaptureOutcome::ReinitNeeded => {
                capture = None;
                encoder = None;
                has_last_frame = false;
                let _ = frame_tx.try_send(OutboundVideoFrame::Ping);
                std::thread::sleep(Duration::from_millis(150));
                continue;
            }
            CaptureOutcome::Timeout => {
                if !has_last_frame {
                    init_timeout_streak = init_timeout_streak.saturating_add(1);
                    if init_timeout_streak == 1 || init_timeout_streak % 3 == 0 {
                        // +1/-1 pixel micro-nudge forces Windows 11 DWM to composite frame #1 immediately
                        // on static desktops while keeping the cursor on the exact same pixel.
                        let nudge = [
                            make_mouse_input(1, 0, 0, MOUSEEVENTF_MOVE),
                            make_mouse_input(-1, 0, 0, MOUSEEVENTF_MOVE),
                        ];
                        unsafe {
                            let _ = SendInput(&nudge, size_of::<INPUT>() as i32);
                        }
                    }
                    continue;
                }
                let want_kf = control.force_keyframe.load(Ordering::Relaxed);
                let need_warmup = !sent_first_keyframe || warmup_frames_left > 0;
                let repeat_due = last_send_at.elapsed() >= Duration::from_millis(500);
                if !(want_kf || need_warmup || repeat_due) {
                    continue;
                }
            }
            CaptureOutcome::FrameReady => {
                has_last_frame = true;
                init_timeout_streak = 0;
            }
        }

        let force_kf = control.force_keyframe.swap(false, Ordering::SeqCst) || !sent_first_keyframe;
        let pts_us = session_start.elapsed().as_micros() as u64;
        let gpu_tex = cap.nv12_gpu_texture();
        let cpu_slice = if need_cpu && !cpu_nv12.is_empty() {
            Some(cpu_nv12.as_slice())
        } else {
            None
        };

        match enc.encode_frame(gpu_tex, cpu_slice, force_kf, pts_us) {
            Ok(chunks) => {
                if chunks.is_empty() && enc.hw_encode {
                    hw_empty_streak += 1;
                    if hw_empty_streak >= 8 {
                        // Hardware MFT stalled; seamlessly fall back to software MFT quickly.
                        hw_disabled = true;
                        encoder = None;
                        control.force_keyframe.store(true, Ordering::SeqCst);
                        continue;
                    }
                } else if !chunks.is_empty() {
                    hw_empty_streak = 0;
                }

                for (data, flags) in chunks {
                    let msg = OutboundVideoFrame::H264 {
                        data,
                        flags,
                        monitor_idx: active_monitor,
                        pts_us,
                    };
                    let is_key = (flags & (FLAG_KEYFRAME | FLAG_CONFIG)) != 0;
                    if (flags & FLAG_KEYFRAME) != 0 {
                        sent_first_keyframe = true;
                    }
                    if sent_first_keyframe && warmup_frames_left > 0 {
                        warmup_frames_left -= 1;
                    }
                    if is_key {
                        if frame_tx.blocking_send(msg).is_err() {
                            return None;
                        }
                    } else {
                        match frame_tx.try_send(msg) {
                            Ok(()) => {}
                            Err(mpsc::error::TrySendError::Full(_)) => {
                                // Drop stale P-frame under congestion and request clean IDR soon.
                                control.force_keyframe.store(true, Ordering::SeqCst);
                            }
                            Err(mpsc::error::TrySendError::Closed(_)) => return None,
                        }
                    }
                    last_send_at = Instant::now();
                    fps_frames += 1;
                }
            }
            Err(_) => {
                if enc.hw_encode {
                    hw_disabled = true;
                    encoder = None;
                    control.force_keyframe.store(true, Ordering::SeqCst);
                    continue;
                } else {
                    capture = None;
                    encoder = None;
                    std::thread::sleep(Duration::from_millis(120));
                    continue;
                }
            }
        }

        let win_elapsed = fps_window_start.elapsed();
        if win_elapsed >= Duration::from_secs(1) {
            let fps_x10 = ((fps_frames as f64 / win_elapsed.as_secs_f64()) * 10.0).round() as u32;
            control.encoded_fps_x10.store(fps_x10, Ordering::Relaxed);
            fps_frames = 0;
            fps_window_start = Instant::now();
        }

        let spent = loop_start.elapsed();
        if spent < frame_interval {
            std::thread::sleep(frame_interval - spent);
        }
    }

    None
}

// ============================================================================
// Win32 SendInput Injection (Full Mouse, Scroll, Keyboard, Shortcuts, Unicode)
// ============================================================================

fn make_mouse_input(dx: i32, dy: i32, data: u32, flags: windows::Win32::UI::Input::KeyboardAndMouse::MOUSE_EVENT_FLAGS) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data,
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

fn map_remote_vk(name: &str) -> Option<(VIRTUAL_KEY, bool)> {
    let k = name.trim().to_ascii_lowercase();
    if k.len() == 1 {
        let b = k.as_bytes()[0];
        if b.is_ascii_lowercase() {
            return Some((VIRTUAL_KEY((b - b'a' + b'A') as u16), false));
        }
        if b.is_ascii_digit() {
            return Some((VIRTUAL_KEY(b as u16), false));
        }
    }
    match k.as_str() {
        "enter" | "return" => Some((VK_RETURN, false)),
        "backspace" => Some((VK_BACK, false)),
        "tab" => Some((VK_TAB, false)),
        "esc" | "escape" => Some((VK_ESCAPE, false)),
        "space" => Some((VK_SPACE, false)),
        "del" | "delete" => Some((VK_DELETE, true)),
        "insert" => Some((VK_INSERT, true)),
        "home" => Some((VK_HOME, true)),
        "end" => Some((VK_END, true)),
        "pgup" | "pageup" => Some((VK_PRIOR, true)),
        "pgdn" | "pagedown" => Some((VK_NEXT, true)),
        "up" => Some((VK_UP, true)),
        "down" => Some((VK_DOWN, true)),
        "left" => Some((VK_LEFT, true)),
        "right" => Some((VK_RIGHT, true)),
        "ctrl" => Some((VK_CONTROL, false)),
        "alt" => Some((VK_MENU, false)),
        "shift" => Some((VK_SHIFT, false)),
        "win" | "meta" => Some((VK_LWIN, true)),
        "capslock" => Some((VK_CAPITAL, false)),
        "printscreen" => Some((VK_SNAPSHOT, true)),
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
        "vol_up" => Some((VK_VOLUME_UP, true)),
        "vol_down" => Some((VK_VOLUME_DOWN, true)),
        "mute" => Some((VK_VOLUME_MUTE, true)),
        "play_pause" => Some((VK_MEDIA_PLAY_PAUSE, true)),
        _ => None,
    }
}

pub fn inject_remote_input(cmd: &RemoteInputCommand, monitor: &RemoteMonitorInfo) {
    let mut batch: Vec<INPUT> = Vec::with_capacity(16);

    match cmd {
        RemoteInputCommand::MoveAbs { norm_x, norm_y } => {
            unsafe {
                let vx = GetSystemMetrics(SM_XVIRTUALSCREEN);
                let vy = GetSystemMetrics(SM_YVIRTUALSCREEN);
                let vw = GetSystemMetrics(SM_CXVIRTUALSCREEN).max(1);
                let vh = GetSystemMetrics(SM_CYVIRTUALSCREEN).max(1);

                let px = monitor.left as f64 + (*norm_x as f64 / 65535.0) * (monitor.width.max(1) as f64 - 1.0);
                let py = monitor.top as f64 + (*norm_y as f64 / 65535.0) * (monitor.height.max(1) as f64 - 1.0);

                let abs_x = (((px - vx as f64) * 65535.0) / (vw as f64 - 1.0).max(1.0))
                    .round()
                    .clamp(0.0, 65535.0) as i32;
                let abs_y = (((py - vy as f64) * 65535.0) / (vh as f64 - 1.0).max(1.0))
                    .round()
                    .clamp(0.0, 65535.0) as i32;

                batch.push(make_mouse_input(
                    abs_x,
                    abs_y,
                    0,
                    MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
                ));
            }
        }
        RemoteInputCommand::MoveRel { dx, dy } => {
            if *dx != 0 || *dy != 0 {
                batch.push(make_mouse_input(*dx, *dy, 0, MOUSEEVENTF_MOVE));
            }
        }
        RemoteInputCommand::Button { button, action } => {
            let (down, up) = match *button {
                BTN_RIGHT => (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
                BTN_MIDDLE => (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
                _ => (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
            };
            match *action {
                BTN_ACT_DOWN => batch.push(make_mouse_input(0, 0, 0, down)),
                BTN_ACT_UP => batch.push(make_mouse_input(0, 0, 0, up)),
                BTN_ACT_DOUBLE => {
                    batch.push(make_mouse_input(0, 0, 0, down));
                    batch.push(make_mouse_input(0, 0, 0, up));
                    batch.push(make_mouse_input(0, 0, 0, down));
                    batch.push(make_mouse_input(0, 0, 0, up));
                }
                _ => {
                    batch.push(make_mouse_input(0, 0, 0, down));
                    batch.push(make_mouse_input(0, 0, 0, up));
                }
            }
        }
        RemoteInputCommand::Scroll { dx, dy } => {
            if *dy != 0 {
                batch.push(make_mouse_input(0, 0, *dy as u32, MOUSEEVENTF_WHEEL));
            }
            if *dx != 0 {
                batch.push(make_mouse_input(0, 0, *dx as u32, MOUSEEVENTF_HWHEEL));
            }
        }
        RemoteInputCommand::Key { action, mods, key } => {
            if let Some((vk, ext)) = map_remote_vk(key) {
                let mut mod_vks: Vec<(VIRTUAL_KEY, bool)> = Vec::new();
                if (mods & MOD_CTRL) != 0 {
                    mod_vks.push((VK_CONTROL, false));
                }
                if (mods & MOD_ALT) != 0 {
                    mod_vks.push((VK_MENU, false));
                }
                if (mods & MOD_SHIFT) != 0 {
                    mod_vks.push((VK_SHIFT, false));
                }
                if (mods & MOD_WIN) != 0 {
                    mod_vks.push((VK_LWIN, true));
                }

                match *action {
                    KEY_ACT_DOWN => {
                        for &(mvk, mext) in &mod_vks {
                            batch.push(make_vk_input(mvk, false, mext));
                        }
                        batch.push(make_vk_input(vk, false, ext));
                    }
                    KEY_ACT_UP => {
                        batch.push(make_vk_input(vk, true, ext));
                        for &(mvk, mext) in mod_vks.iter().rev() {
                            batch.push(make_vk_input(mvk, true, mext));
                        }
                    }
                    _ => {
                        for &(mvk, mext) in &mod_vks {
                            batch.push(make_vk_input(mvk, false, mext));
                        }
                        batch.push(make_vk_input(vk, false, ext));
                        batch.push(make_vk_input(vk, true, ext));
                        for &(mvk, mext) in mod_vks.iter().rev() {
                            batch.push(make_vk_input(mvk, true, mext));
                        }
                    }
                }
            }
        }
        RemoteInputCommand::Text { text } => {
            for ch in text.encode_utf16() {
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
        _ => {}
    }

    if !batch.is_empty() {
        unsafe {
            let _ = SendInput(&batch, size_of::<INPUT>() as i32);
        }
    }
}
