// Vela User-Mode Virtual Camera COM DLL
// Supports:
//   1. Windows 11 MFCreateVirtualCamera (IMFMediaSourceEx + IMFMediaStream2 + IKsControl)
//   2. Windows 10 DirectShow User-Mode Source Filter (IBaseFilter + IPin + IAMStreamConfig + IKsPropertySet)
// Reads live NV12 video frames from %ProgramData%\Vela\vcam_frame.shm (0 MB when idle).

#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif

#include <windows.h>
#include <initguid.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <ks.h>
#include <ksmedia.h>
#include <ksproxy.h>
#include <dshow.h>
#include <dvdmedia.h>
#include <cstdint>
#include <cstring>
#include <atomic>

// {8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E301}
DEFINE_GUID(CLSID_VelaVirtualCameraMF,
    0x8f6b2c1a, 0x4e3d, 0x4a91, 0xb5, 0xe2, 0x7c, 0x1d, 0x9a, 0x04, 0xe3, 0x01);

// {8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E302}
DEFINE_GUID(CLSID_VelaVirtualCameraDS,
    0x8f6b2c1a, 0x4e3d, 0x4a91, 0xb5, 0xe2, 0x7c, 0x1d, 0x9a, 0x04, 0xe3, 0x02);

static constexpr wchar_t kClsidMfStr[] = L"{8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E301}";
static constexpr wchar_t kClsidDsStr[] = L"{8F6B2C1A-4E3D-4A91-B5E2-7C1D9A04E302}";
static constexpr wchar_t kCameraFriendlyName[] = L"Vela Camera";

static constexpr uint32_t kShmMagic = 0x5643414Du; // "VCAM"
static constexpr uint32_t kShmVersion = 1u;
static constexpr uint32_t kMaxWidth = 1920u;
static constexpr uint32_t kMaxHeight = 1080u;
static constexpr uint32_t kMaxDim = 1920u;
static constexpr size_t kShmHeaderOffset = 4096u;
static constexpr size_t kShmSlotBytes = 3112960u; // align_up(1920*1080*3/2, 4096)
static constexpr size_t kShmTotalBytes = kShmHeaderOffset + 2u * kShmSlotBytes;

#pragma pack(push, 8)
struct VelaVcamShmHeader {
    uint32_t magic;
    uint32_t version;
    volatile LONG active;
    volatile uint32_t write_idx;
    volatile uint64_t frame_seq;
    uint32_t width;
    uint32_t height;
    uint32_t fps_num;
    uint32_t fps_den;
    uint64_t timestamp_us;
    uint32_t format; // 1 = NV12
    uint32_t reserved[5];
};
#pragma pack(pop)

static HMODULE g_module = nullptr;
static std::atomic<long> g_dllRefCount{0};

static inline void DllAddRef() { g_dllRefCount.fetch_add(1, std::memory_order_relaxed); }
static inline void DllRelease() { g_dllRefCount.fetch_sub(1, std::memory_order_acq_rel); }

struct VideoModeDesc {
    uint32_t width;
    uint32_t height;
    uint32_t fps;
};

static constexpr VideoModeDesc kVideoModes[] = {
    {1280, 720, 30},
    {1920, 1080, 30},
    {1280, 720, 60},
    {1920, 1080, 60},
};
static constexpr uint32_t kVideoModeCount = sizeof(kVideoModes) / sizeof(kVideoModes[0]);

// ============================================================================
// Shared Memory Frame Reader + Fast NV12 Scaler / Standby Renderer
// ============================================================================

class ShmFrameReader {
public:
    ShmFrameReader() = default;
    ~ShmFrameReader() { Close(); }

    void Close() {
        if (m_view) {
            UnmapViewOfFile(m_view);
            m_view = nullptr;
        }
        if (m_map) {
            CloseHandle(m_map);
            m_map = nullptr;
        }
        if (m_file != INVALID_HANDLE_VALUE) {
            CloseHandle(m_file);
            m_file = INVALID_HANDLE_VALUE;
        }
    }

    bool EnsureOpen() {
        if (m_view) {
            const auto* hdr = reinterpret_cast<const VelaVcamShmHeader*>(m_view);
            MemoryBarrier();
            if (hdr->magic == kShmMagic && hdr->version == kShmVersion && hdr->active != 0) {
                return true;
            }
            // Previous session ended and deleted/deactivated the old SHM mapping; reopen fresh file.
            Close();
        }
        wchar_t path[MAX_PATH] = {};
        DWORD n = ExpandEnvironmentStringsW(L"%ProgramData%\\Vela\\vcam_frame.shm", path, MAX_PATH);
        if (n == 0 || n >= MAX_PATH) {
            lstrcpynW(path, L"C:\\ProgramData\\Vela\\vcam_frame.shm", MAX_PATH);
        }
        m_file = CreateFileW(
            path,
            GENERIC_READ,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            nullptr,
            OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL,
            nullptr);
        if (m_file == INVALID_HANDLE_VALUE) {
            return false;
        }
        LARGE_INTEGER fileSize{};
        if (!GetFileSizeEx(m_file, &fileSize) || static_cast<uint64_t>(fileSize.QuadPart) < kShmTotalBytes) {
            Close();
            return false;
        }
        m_map = CreateFileMappingW(m_file, nullptr, PAGE_READONLY, 0, static_cast<DWORD>(kShmTotalBytes), nullptr);
        if (!m_map) {
            Close();
            return false;
        }
        m_view = static_cast<const uint8_t*>(MapViewOfFile(m_map, FILE_MAP_READ, 0, 0, kShmTotalBytes));
        if (!m_view) {
            Close();
            return false;
        }
        return true;
    }

    uint64_t PeekSeq() {
        if (!EnsureOpen()) return 0;
        const auto* hdr = reinterpret_cast<const VelaVcamShmHeader*>(m_view);
        if (hdr->magic != kShmMagic || hdr->version != kShmVersion || hdr->active == 0) {
            return 0;
        }
        MemoryBarrier();
        return hdr->frame_seq;
    }

    // Fill NV12 output buffer (tightly packed: stride = dstW)
    bool ReadNv12(uint8_t* dst, uint32_t dstW, uint32_t dstH, uint64_t* outSeq) {
        if (outSeq) *outSeq = 0;
        if (!dst || dstW == 0 || dstH == 0) return false;
        if (!EnsureOpen()) {
            FillStandbyNv12(dst, dstW, dstH);
            return false;
        }
        const auto* hdr = reinterpret_cast<const VelaVcamShmHeader*>(m_view);
        MemoryBarrier();
        if (hdr->magic != kShmMagic || hdr->version != kShmVersion || hdr->active == 0 || hdr->frame_seq == 0) {
            FillStandbyNv12(dst, dstW, dstH);
            return false;
        }
        uint64_t seq = hdr->frame_seq;
        uint32_t slotIdx = hdr->write_idx & 1u;
        uint32_t srcW = hdr->width;
        uint32_t srcH = hdr->height;
        MemoryBarrier();

        size_t srcBytes = static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 3u / 2u;
        if (srcW < 16 || srcH < 16 || srcW > kMaxDim || srcH > kMaxDim ||
            (srcW & 1u) != 0 || (srcH & 1u) != 0 || srcBytes > kShmSlotBytes) {
            FillStandbyNv12(dst, dstW, dstH);
            return false;
        }

        const uint8_t* src = m_view + kShmHeaderOffset + static_cast<size_t>(slotIdx) * kShmSlotBytes;
        const uint8_t* srcY = src;
        const uint8_t* srcUV = src + static_cast<size_t>(srcW) * srcH;

        uint8_t* dstY = dst;
        uint8_t* dstUV = dst + static_cast<size_t>(dstW) * dstH;

        if (srcW == dstW && srcH == dstH) {
            std::memcpy(dst, src, static_cast<size_t>(dstW) * dstH * 3u / 2u);
        } else {
            // Aspect-ratio preserving letterbox/pillarbox on black (Y=16, UV=128) with even-aligned offsets
            FillStandbyNv12(dst, dstW, dstH);
            uint32_t fitW = dstW;
            uint32_t fitH = dstH;
            if (static_cast<uint64_t>(srcW) * dstH > static_cast<uint64_t>(dstW) * srcH) {
                fitW = dstW;
                fitH = static_cast<uint32_t>((static_cast<uint64_t>(dstW) * srcH) / srcW);
            } else {
                fitH = dstH;
                fitW = static_cast<uint32_t>((static_cast<uint64_t>(dstH) * srcW) / srcH);
            }
            fitW &= ~1u;
            fitH &= ~1u;
            if (fitW < 2u) fitW = 2u;
            if (fitH < 2u) fitH = 2u;
            if (fitW > dstW) fitW = dstW & ~1u;
            if (fitH > dstH) fitH = dstH & ~1u;
            uint32_t offX = ((dstW - fitW) / 2u) & ~1u;
            uint32_t offY = ((dstH - fitH) / 2u) & ~1u;

            // Fixed-point 8-bit bilinear Y scaling for crisp portrait/landscape aspect fit
            const uint32_t stepX = (fitW > 1u)
                ? static_cast<uint32_t>((static_cast<uint64_t>(srcW - 1u) << 8) / (fitW - 1u))
                : 0u;
            const uint32_t stepY = (fitH > 1u)
                ? static_cast<uint32_t>((static_cast<uint64_t>(srcH - 1u) << 8) / (fitH - 1u))
                : 0u;
            const uint32_t maxSrcX = srcW - 1u;
            const uint32_t maxSrcY = srcH - 1u;

            for (uint32_t y = 0; y < fitH; ++y) {
                uint32_t fy = y * stepY;
                uint32_t sy0 = fy >> 8;
                if (sy0 > maxSrcY) sy0 = maxSrcY;
                uint32_t sy1 = (sy0 < maxSrcY) ? (sy0 + 1u) : maxSrcY;
                uint32_t wy = fy & 0xFFu;
                uint32_t invWy = 256u - wy;

                const uint8_t* row0 = srcY + static_cast<size_t>(sy0) * srcW;
                const uint8_t* row1 = srcY + static_cast<size_t>(sy1) * srcW;
                uint8_t* dRow = dstY + static_cast<size_t>(offY + y) * dstW + offX;

                for (uint32_t x = 0; x < fitW; ++x) {
                    uint32_t fx = x * stepX;
                    uint32_t sx0 = fx >> 8;
                    if (sx0 > maxSrcX) sx0 = maxSrcX;
                    uint32_t sx1 = (sx0 < maxSrcX) ? (sx0 + 1u) : maxSrcX;
                    uint32_t wx = fx & 0xFFu;
                    uint32_t invWx = 256u - wx;

                    uint32_t top = row0[sx0] * invWx + row0[sx1] * wx;
                    uint32_t bot = row1[sx0] * invWx + row1[sx1] * wx;
                    dRow[x] = static_cast<uint8_t>((top * invWy + bot * wy + 32768u) >> 16);
                }
            }

            uint32_t fitHalfH = fitH / 2u;
            uint32_t fitHalfW = fitW / 2u;
            uint32_t srcHalfW = srcW / 2u;
            uint32_t srcHalfH = srcH / 2u;
            for (uint32_t y = 0; y < fitHalfH; ++y) {
                uint32_t sy = static_cast<uint32_t>((static_cast<uint64_t>(y) * srcHalfH) / fitHalfH);
                if (sy >= srcHalfH) sy = srcHalfH - 1u;
                const uint8_t* sRow = srcUV + static_cast<size_t>(sy) * srcW;
                uint8_t* dRow = dstUV + static_cast<size_t>(offY / 2u + y) * dstW + offX;
                for (uint32_t x = 0; x < fitHalfW; ++x) {
                    uint32_t sxIdx = static_cast<uint32_t>((static_cast<uint64_t>(x) * srcHalfW) / fitHalfW);
                    if (sxIdx >= srcHalfW) sxIdx = srcHalfW - 1u;
                    uint32_t sx = sxIdx * 2u;
                    dRow[x * 2u] = sRow[sx];
                    dRow[x * 2u + 1u] = sRow[sx + 1u];
                }
            }
        }
        if (outSeq) *outSeq = seq;
        return true;
    }

    static void FillStandbyNv12(uint8_t* dst, uint32_t w, uint32_t h) {
        // Standard video black: Y=16, U=128, V=128
        size_t yBytes = static_cast<size_t>(w) * h;
        std::memset(dst, 16, yBytes);
        std::memset(dst + yBytes, 128, yBytes / 2u);
    }

    static inline uint8_t ClampByte(int v) {
        return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
    }

    // Convert tightly packed NV12 to bottom-up BGRA32 (DirectShow RGB32)
    static void Nv12ToRgb32BottomUp(const uint8_t* nv12, uint8_t* rgb32, uint32_t w, uint32_t h) {
        const uint8_t* yPlane = nv12;
        const uint8_t* uvPlane = nv12 + static_cast<size_t>(w) * h;
        for (uint32_t y = 0; y < h; ++y) {
            const uint8_t* yRow = yPlane + static_cast<size_t>(y) * w;
            const uint8_t* uvRow = uvPlane + static_cast<size_t>(y / 2u) * w;
            uint8_t* dstRow = rgb32 + static_cast<size_t>(h - 1u - y) * w * 4u;
            for (uint32_t x = 0; x < w; ++x) {
                int c = static_cast<int>(yRow[x]) - 16;
                int d = static_cast<int>(uvRow[(x & ~1u)]) - 128;
                int e = static_cast<int>(uvRow[(x & ~1u) + 1u]) - 128;
                int r = (298 * c + 409 * e + 128) >> 8;
                int g = (298 * c - 100 * d - 208 * e + 128) >> 8;
                int b = (298 * c + 516 * d + 128) >> 8;
                dstRow[x * 4u + 0u] = ClampByte(b);
                dstRow[x * 4u + 1u] = ClampByte(g);
                dstRow[x * 4u + 2u] = ClampByte(r);
                dstRow[x * 4u + 3u] = 255;
            }
        }
    }

private:
    HANDLE m_file = INVALID_HANDLE_VALUE;
    HANDLE m_map = nullptr;
    const uint8_t* m_view = nullptr;
};

// ============================================================================
// PART 1: Windows 11 Media Foundation Virtual Camera (MFCreateVirtualCamera)
// ============================================================================

class VelaMediaSource;

static HRESULT CreateNv12MediaType(uint32_t width, uint32_t height, uint32_t fps, IMFMediaType** ppType) {
    if (!ppType) return E_POINTER;
    *ppType = nullptr;
    IMFMediaType* mt = nullptr;
    HRESULT hr = MFCreateMediaType(&mt);
    if (FAILED(hr)) return hr;
    uint32_t sampleSize = width * height * 3u / 2u;
    mt->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    mt->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
    MFSetAttributeSize(mt, MF_MT_FRAME_SIZE, width, height);
    MFSetAttributeRatio(mt, MF_MT_FRAME_RATE, fps, 1);
    MFSetAttributeRatio(mt, MF_MT_FRAME_RATE_RANGE_MIN, 15, 1);
    MFSetAttributeRatio(mt, MF_MT_FRAME_RATE_RANGE_MAX, fps, 1);
    MFSetAttributeRatio(mt, MF_MT_PIXEL_ASPECT_RATIO, 1, 1);
    mt->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
    mt->SetUINT32(MF_MT_ALL_SAMPLES_INDEPENDENT, TRUE);
    mt->SetUINT32(MF_MT_FIXED_SIZE_SAMPLES, TRUE);
    mt->SetUINT32(MF_MT_DEFAULT_STRIDE, width);
    mt->SetUINT32(MF_MT_SAMPLE_SIZE, sampleSize);
    mt->SetUINT32(MF_MT_AVG_BITRATE, sampleSize * fps * 8u);
    *ppType = mt;
    return S_OK;
}

class VelaMediaStream final : public IMFMediaStream2, public IKsControl {
public:
    VelaMediaStream(VelaMediaSource* parent, IMFStreamDescriptor* sd)
        : m_parent(parent), m_sd(sd) {
        DllAddRef();
        InitializeCriticalSection(&m_cs);
        if (m_sd) m_sd->AddRef();
        MFCreateEventQueue(&m_eventQueue);
        MFCreateAttributes(&m_attributes, 6);
        if (m_attributes) {
            m_attributes->SetGUID(MF_DEVICESTREAM_STREAM_CATEGORY, PINNAME_VIDEO_CAPTURE);
            m_attributes->SetUINT32(MF_DEVICESTREAM_STREAM_ID, 0);
            m_attributes->SetUINT32(MF_DEVICESTREAM_FRAMESERVER_SHARED, 1);
            m_attributes->SetUINT32(MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, 1);
        }
        QueryPerformanceFrequency(&m_qpcFreq);
    }

    ~VelaMediaStream() {
        m_reader.Close();
        if (m_eventQueue) m_eventQueue->Release();
        if (m_sd) m_sd->Release();
        if (m_attributes) m_attributes->Release();
        DeleteCriticalSection(&m_cs);
        DllRelease();
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IMFMediaEventGenerator ||
            riid == IID_IMFMediaStream || riid == IID_IMFMediaStream2) {
            *ppv = static_cast<IMFMediaStream2*>(this);
        } else if (riid == __uuidof(IKsControl)) {
            *ppv = static_cast<IKsControl*>(this);
        } else {
            return E_NOINTERFACE;
        }
        AddRef();
        return S_OK;
    }

    STDMETHODIMP_(ULONG) AddRef() override {
        return static_cast<ULONG>(m_ref.fetch_add(1, std::memory_order_relaxed) + 1);
    }

    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1, std::memory_order_acq_rel) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    // IMFMediaEventGenerator
    STDMETHODIMP GetEvent(DWORD dwFlags, IMFMediaEvent** ppEvent) override {
        IMFMediaEventQueue* q = nullptr;
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        q = m_eventQueue;
        q->AddRef();
        LeaveCriticalSection(&m_cs);
        HRESULT hr = q->GetEvent(dwFlags, ppEvent);
        q->Release();
        return hr;
    }

    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* pCallback, IUnknown* punkState) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->BeginGetEvent(pCallback, punkState);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP EndGetEvent(IMFAsyncResult* pResult, IMFMediaEvent** ppEvent) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->EndGetEvent(pResult, ppEvent);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP QueueEvent(MediaEventType met, REFGUID guidExtendedType, HRESULT hrStatus, const PROPVARIANT* pvValue) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->QueueEventParamVar(met, guidExtendedType, hrStatus, pvValue);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    // IMFMediaStream
    STDMETHODIMP GetMediaSource(IMFMediaSource** ppMediaSource) override;

    STDMETHODIMP GetStreamDescriptor(IMFStreamDescriptor** ppStreamDescriptor) override {
        if (!ppStreamDescriptor) return E_POINTER;
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_sd) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        *ppStreamDescriptor = m_sd;
        m_sd->AddRef();
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP RequestSample(IUnknown* pToken) override {
        uint32_t w = 1280;
        uint32_t h = 720;
        uint32_t fps = 30;
        LARGE_INTEGER lastQpc{};
        uint64_t prevSeq = 0;

        EnterCriticalSection(&m_cs);
        if (m_shutdown) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        if (m_state == MF_STREAM_STATE_STOPPED) {
            LeaveCriticalSection(&m_cs);
            return MF_E_INVALIDREQUEST;
        }
        w = m_width;
        h = m_height;
        fps = m_fps > 0 ? m_fps : 30;
        lastQpc = m_lastSampleQpc;
        prevSeq = m_lastSentSeq;
        LeaveCriticalSection(&m_cs);

        // Deliver immediately when a fresh frame_seq arrives; otherwise pace cleanly without blocking shutdown
        double frameMs = 1000.0 / static_cast<double>(fps);
        if (frameMs > 50.0) frameMs = 50.0;
        if (lastQpc.QuadPart > 0 && m_qpcFreq.QuadPart > 0) {
            for (;;) {
                if (m_shutdown.load(std::memory_order_acquire) ||
                    m_state.load(std::memory_order_acquire) != MF_STREAM_STATE_RUNNING) {
                    return MF_E_INVALIDREQUEST;
                }
                uint64_t curSeq = m_reader.PeekSeq();
                if (curSeq != 0 && curSeq != prevSeq) break;
                LARGE_INTEGER now{};
                QueryPerformanceCounter(&now);
                double elapsedMs = static_cast<double>(now.QuadPart - lastQpc.QuadPart) * 1000.0 /
                                   static_cast<double>(m_qpcFreq.QuadPart);
                if (elapsedMs >= frameMs - 1.0) break;
                Sleep(1);
            }
        }

        if (m_shutdown.load(std::memory_order_acquire)) return MF_E_SHUTDOWN;

        uint32_t sampleBytes = w * h * 3u / 2u;
        IMFMediaBuffer* buf = nullptr;
        HRESULT hr = MFCreateMemoryBuffer(sampleBytes, &buf);
        if (FAILED(hr)) return hr;

        BYTE* dst = nullptr;
        DWORD maxLen = 0;
        hr = buf->Lock(&dst, &maxLen, nullptr);
        if (FAILED(hr) || maxLen < sampleBytes) {
            buf->Release();
            return FAILED(hr) ? hr : E_OUTOFMEMORY;
        }

        uint64_t deliveredSeq = 0;
        m_reader.ReadNv12(dst, w, h, &deliveredSeq);
        buf->Unlock();
        buf->SetCurrentLength(sampleBytes);

        IMFSample* sample = nullptr;
        hr = MFCreateSample(&sample);
        if (FAILED(hr)) {
            buf->Release();
            return hr;
        }
        sample->AddBuffer(buf);
        buf->Release();

        LONGLONG durHns = 10000000LL / static_cast<LONGLONG>(fps);
        if (pToken) {
            sample->SetUnknown(MFSampleExtension_Token, pToken);
        }

        LARGE_INTEGER qpcNow{};
        QueryPerformanceCounter(&qpcNow);

        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            sample->Release();
            return MF_E_SHUTDOWN;
        }
        LONGLONG nowHns = MFGetSystemTime();
        if (m_lastSampleTimeHns > 0 && nowHns <= m_lastSampleTimeHns) {
            nowHns = m_lastSampleTimeHns + 10000LL; // +1ms strictly monotonic
        }
        m_lastSampleTimeHns = nowHns;
        sample->SetSampleTime(nowHns);
        sample->SetSampleDuration(durHns);
        m_lastSampleQpc = qpcNow;
        if (deliveredSeq != 0) m_lastSentSeq = deliveredSeq;
        hr = m_eventQueue->QueueEventParamUnk(MEMediaSample, GUID_NULL, S_OK, sample);
        LeaveCriticalSection(&m_cs);

        sample->Release();
        return hr;
    }

    // IMFMediaStream2
    STDMETHODIMP SetStreamState(MF_STREAM_STATE value) override {
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        MF_STREAM_STATE prev = m_state.load(std::memory_order_acquire);
        m_state.store(value, std::memory_order_release);
        if (value == MF_STREAM_STATE_RUNNING && prev != MF_STREAM_STATE_RUNNING) {
            PROPVARIANT var{};
            PropVariantInit(&var);
            m_eventQueue->QueueEventParamVar(MEStreamStarted, GUID_NULL, S_OK, &var);
        } else if (value == MF_STREAM_STATE_PAUSED && prev != MF_STREAM_STATE_PAUSED) {
            m_eventQueue->QueueEventParamVar(MEStreamPaused, GUID_NULL, S_OK, nullptr);
        } else if (value == MF_STREAM_STATE_STOPPED && prev != MF_STREAM_STATE_STOPPED) {
            m_eventQueue->QueueEventParamVar(MEStreamStopped, GUID_NULL, S_OK, nullptr);
        }
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP GetStreamState(MF_STREAM_STATE* value) override {
        if (!value) return E_POINTER;
        *value = m_state.load(std::memory_order_acquire);
        return S_OK;
    }

    // IKsControl
    STDMETHODIMP KsProperty(PKSPROPERTY, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }
    STDMETHODIMP KsMethod(PKSMETHOD, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }
    STDMETHODIMP KsEvent(PKSEVENT, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }

    // Internal control called by VelaMediaSource
    HRESULT GetAttributes(IMFAttributes** ppAttributes) {
        if (!ppAttributes) return E_POINTER;
        if (!m_attributes) return E_UNEXPECTED;
        *ppAttributes = m_attributes;
        m_attributes->AddRef();
        return S_OK;
    }

    void ApplyMediaType(IMFMediaType* mt) {
        if (!mt) return;
        UINT32 w = 0, h = 0, fpsNum = 60, fpsDen = 1;
        EnterCriticalSection(&m_cs);
        if (SUCCEEDED(MFGetAttributeSize(mt, MF_MT_FRAME_SIZE, &w, &h)) && w >= 160 && h >= 120) {
            m_width = w;
            m_height = h;
        }
        if (SUCCEEDED(MFGetAttributeRatio(mt, MF_MT_FRAME_RATE, &fpsNum, &fpsDen)) && fpsNum > 0 && fpsDen > 0) {
            m_fps = fpsNum / fpsDen;
            if (m_fps < 15) m_fps = 15;
            if (m_fps > 60) m_fps = 60;
        }
        LeaveCriticalSection(&m_cs);
    }

    HRESULT StartStream(const PROPVARIANT* pvarStart) {
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        m_state.store(MF_STREAM_STATE_RUNNING, std::memory_order_release);
        m_lastSampleQpc.QuadPart = 0;
        m_lastSampleTimeHns = 0;
        HRESULT hr = m_eventQueue->QueueEventParamVar(MEStreamStarted, GUID_NULL, S_OK, pvarStart);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    HRESULT StopStream() {
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        m_state.store(MF_STREAM_STATE_STOPPED, std::memory_order_release);
        HRESULT hr = m_eventQueue->QueueEventParamVar(MEStreamStopped, GUID_NULL, S_OK, nullptr);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    void ShutdownStream() {
        EnterCriticalSection(&m_cs);
        m_shutdown.store(true, std::memory_order_release);
        m_state.store(MF_STREAM_STATE_STOPPED, std::memory_order_release);
        if (m_eventQueue) {
            m_eventQueue->Shutdown();
        }
        m_parent = nullptr;
        LeaveCriticalSection(&m_cs);
    }

private:
    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs{};
    VelaMediaSource* m_parent = nullptr; // non-owning; cleared on ShutdownStream
    IMFStreamDescriptor* m_sd = nullptr;
    IMFMediaEventQueue* m_eventQueue = nullptr;
    IMFAttributes* m_attributes = nullptr;
    std::atomic<bool> m_shutdown{false};
    std::atomic<MF_STREAM_STATE> m_state{MF_STREAM_STATE_STOPPED};
    uint32_t m_width = 1280;
    uint32_t m_height = 720;
    uint32_t m_fps = 30;
    LARGE_INTEGER m_qpcFreq{};
    LARGE_INTEGER m_lastSampleQpc{};
    LONGLONG m_lastSampleTimeHns = 0;
    uint64_t m_lastSentSeq = 0;
    ShmFrameReader m_reader;
};

class VelaMediaSource final : public IMFMediaSourceEx, public IMFGetService, public IKsControl {
public:
    VelaMediaSource() {
        DllAddRef();
        InitializeCriticalSection(&m_cs);
    }

    ~VelaMediaSource() {
        Shutdown();
        if (m_stream) m_stream->Release();
        if (m_pd) m_pd->Release();
        if (m_eventQueue) m_eventQueue->Release();
        if (m_sourceAttributes) m_sourceAttributes->Release();
        if (m_d3dManager) m_d3dManager->Release();
        DeleteCriticalSection(&m_cs);
        DllRelease();
    }

    HRESULT Initialize(IMFAttributes* activateAttrs = nullptr) {
        HRESULT hr = MFCreateEventQueue(&m_eventQueue);
        if (FAILED(hr)) return hr;

        hr = MFCreateAttributes(&m_sourceAttributes, 8);
        if (FAILED(hr)) return hr;
        if (activateAttrs) {
            activateAttrs->CopyAllItems(m_sourceAttributes);
        }
        m_sourceAttributes->SetGUID(
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE,
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
        m_sourceAttributes->SetGUID(
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_CATEGORY,
            KSCATEGORY_VIDEO_CAMERA);
        m_sourceAttributes->SetString(
            MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME,
            kCameraFriendlyName);

        IMFMediaType* types[kVideoModeCount] = {};
        for (uint32_t i = 0; i < kVideoModeCount; ++i) {
            hr = CreateNv12MediaType(kVideoModes[i].width, kVideoModes[i].height, kVideoModes[i].fps, &types[i]);
            if (FAILED(hr)) {
                for (uint32_t j = 0; j < i; ++j) types[j]->Release();
                return hr;
            }
        }

        IMFStreamDescriptor* sd = nullptr;
        hr = MFCreateStreamDescriptor(0, kVideoModeCount, types, &sd);
        if (SUCCEEDED(hr)) {
            IMFMediaTypeHandler* handler = nullptr;
            if (SUCCEEDED(sd->GetMediaTypeHandler(&handler))) {
                handler->SetCurrentMediaType(types[0]);
                handler->Release();
            }
            sd->SetGUID(MF_DEVICESTREAM_STREAM_CATEGORY, PINNAME_VIDEO_CAPTURE);
            sd->SetUINT32(MF_DEVICESTREAM_STREAM_ID, 0);
            sd->SetUINT32(MF_DEVICESTREAM_FRAMESERVER_SHARED, 1);
            sd->SetUINT32(MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, 1);
        }
        for (uint32_t i = 0; i < kVideoModeCount; ++i) types[i]->Release();
        if (FAILED(hr)) return hr;

        hr = MFCreatePresentationDescriptor(1, &sd, &m_pd);
        if (SUCCEEDED(hr)) {
            m_pd->SelectStream(0);
            m_stream = new VelaMediaStream(this, sd);
        }
        sd->Release();
        return hr;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IMFMediaEventGenerator ||
            riid == IID_IMFMediaSource || riid == IID_IMFMediaSourceEx) {
            *ppv = static_cast<IMFMediaSourceEx*>(this);
        } else if (riid == IID_IMFGetService) {
            *ppv = static_cast<IMFGetService*>(this);
        } else if (riid == __uuidof(IKsControl)) {
            *ppv = static_cast<IKsControl*>(this);
        } else {
            return E_NOINTERFACE;
        }
        AddRef();
        return S_OK;
    }

    STDMETHODIMP_(ULONG) AddRef() override {
        return static_cast<ULONG>(m_ref.fetch_add(1, std::memory_order_relaxed) + 1);
    }

    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1, std::memory_order_acq_rel) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    // IMFMediaEventGenerator
    STDMETHODIMP GetEvent(DWORD dwFlags, IMFMediaEvent** ppEvent) override {
        IMFMediaEventQueue* q = nullptr;
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        q = m_eventQueue;
        q->AddRef();
        LeaveCriticalSection(&m_cs);
        HRESULT hr = q->GetEvent(dwFlags, ppEvent);
        q->Release();
        return hr;
    }

    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* pCallback, IUnknown* punkState) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->BeginGetEvent(pCallback, punkState);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP EndGetEvent(IMFAsyncResult* pResult, IMFMediaEvent** ppEvent) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->EndGetEvent(pResult, ppEvent);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP QueueEvent(MediaEventType met, REFGUID guidExtendedType, HRESULT hrStatus, const PROPVARIANT* pvValue) override {
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_eventQueue) ? MF_E_SHUTDOWN : m_eventQueue->QueueEventParamVar(met, guidExtendedType, hrStatus, pvValue);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    // IMFMediaSource
    STDMETHODIMP GetCharacteristics(DWORD* pdwCharacteristics) override {
        if (!pdwCharacteristics) return E_POINTER;
        EnterCriticalSection(&m_cs);
        if (m_shutdown) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        *pdwCharacteristics = MFMEDIASOURCE_IS_LIVE;
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP CreatePresentationDescriptor(IMFPresentationDescriptor** ppPD) override {
        if (!ppPD) return E_POINTER;
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_pd) ? MF_E_SHUTDOWN : m_pd->Clone(ppPD);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP Start(
        IMFPresentationDescriptor* pPD,
        const GUID* pguidTimeFormat,
        const PROPVARIANT* pvarStartPosition) override {
        if (!pPD || !pvarStartPosition) return E_INVALIDARG;
        if (pguidTimeFormat && *pguidTimeFormat != GUID_NULL) return MF_E_UNSUPPORTED_TIME_FORMAT;

        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_stream || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }

        // Read selected media type from presentation descriptor
        DWORD streamCount = 0;
        pPD->GetStreamDescriptorCount(&streamCount);
        for (DWORD i = 0; i < streamCount; ++i) {
            BOOL selected = FALSE;
            IMFStreamDescriptor* sd = nullptr;
            if (SUCCEEDED(pPD->GetStreamDescriptorByIndex(i, &selected, &sd)) && sd) {
                if (selected) {
                    IMFMediaTypeHandler* handler = nullptr;
                    if (SUCCEEDED(sd->GetMediaTypeHandler(&handler)) && handler) {
                        IMFMediaType* curType = nullptr;
                        if (SUCCEEDED(handler->GetCurrentMediaType(&curType)) && curType) {
                            m_stream->ApplyMediaType(curType);
                            curType->Release();
                        }
                        handler->Release();
                    }
                }
                sd->Release();
            }
        }

        MediaEventType streamEvent = m_startedOnce ? MEUpdatedStream : MENewStream;
        m_startedOnce = true;
        HRESULT hr = m_eventQueue->QueueEventParamUnk(
            streamEvent, GUID_NULL, S_OK, static_cast<IMFMediaStream*>(m_stream));
        if (SUCCEEDED(hr)) {
            hr = m_eventQueue->QueueEventParamVar(MESourceStarted, GUID_NULL, S_OK, pvarStartPosition);
        }
        if (SUCCEEDED(hr)) {
            hr = m_stream->StartStream(pvarStartPosition);
        }
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP Stop() override {
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_eventQueue) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        if (m_stream) m_stream->StopStream();
        HRESULT hr = m_eventQueue->QueueEventParamVar(MESourceStopped, GUID_NULL, S_OK, nullptr);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP Pause() override {
        return MF_E_INVALID_STATE_TRANSITION;
    }

    STDMETHODIMP Shutdown() override {
        EnterCriticalSection(&m_cs);
        if (!m_shutdown) {
            m_shutdown = true;
            if (m_stream) m_stream->ShutdownStream();
            if (m_eventQueue) m_eventQueue->Shutdown();
        }
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    // IMFMediaSourceEx
    STDMETHODIMP GetSourceAttributes(IMFAttributes** ppAttributes) override {
        if (!ppAttributes) return E_POINTER;
        EnterCriticalSection(&m_cs);
        if (m_shutdown || !m_sourceAttributes) {
            LeaveCriticalSection(&m_cs);
            return MF_E_SHUTDOWN;
        }
        *ppAttributes = m_sourceAttributes;
        m_sourceAttributes->AddRef();
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP GetStreamAttributes(DWORD dwStreamIdentifier, IMFAttributes** ppAttributes) override {
        if (dwStreamIdentifier != 0) return MF_E_INVALIDSTREAMNUMBER;
        EnterCriticalSection(&m_cs);
        HRESULT hr = (m_shutdown || !m_stream) ? MF_E_SHUTDOWN : m_stream->GetAttributes(ppAttributes);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP SetD3DManager(IUnknown* pManager) override {
        EnterCriticalSection(&m_cs);
        if (m_d3dManager) {
            m_d3dManager->Release();
            m_d3dManager = nullptr;
        }
        if (pManager) {
            m_d3dManager = pManager;
            m_d3dManager->AddRef();
        }
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    // IMFGetService
    STDMETHODIMP GetService(REFGUID, REFIID riid, LPVOID* ppvObject) override {
        return QueryInterface(riid, ppvObject);
    }

    // IKsControl
    STDMETHODIMP KsProperty(PKSPROPERTY, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }
    STDMETHODIMP KsMethod(PKSMETHOD, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }
    STDMETHODIMP KsEvent(PKSEVENT, ULONG, LPVOID, ULONG, ULONG* BytesReturned) override {
        if (BytesReturned) *BytesReturned = 0;
        return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND);
    }

private:
    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs{};
    bool m_shutdown = false;
    bool m_startedOnce = false;
    IMFMediaEventQueue* m_eventQueue = nullptr;
    IMFPresentationDescriptor* m_pd = nullptr;
    IMFAttributes* m_sourceAttributes = nullptr;
    IUnknown* m_d3dManager = nullptr;
    VelaMediaStream* m_stream = nullptr;
};

STDMETHODIMP VelaMediaStream::GetMediaSource(IMFMediaSource** ppMediaSource) {
    if (!ppMediaSource) return E_POINTER;
    EnterCriticalSection(&m_cs);
    if (m_shutdown || !m_parent) {
        LeaveCriticalSection(&m_cs);
        return MF_E_SHUTDOWN;
    }
    *ppMediaSource = static_cast<IMFMediaSource*>(m_parent);
    m_parent->AddRef();
    LeaveCriticalSection(&m_cs);
    return S_OK;
}

class VelaVirtualCameraActivate final : public IMFActivate {
public:
    VelaVirtualCameraActivate() {
        DllAddRef();
        InitializeCriticalSection(&m_cs);
    }

    ~VelaVirtualCameraActivate() {
        if (m_source) m_source->Release();
        if (m_attrs) m_attrs->Release();
        DeleteCriticalSection(&m_cs);
        DllRelease();
    }

    HRESULT Initialize() {
        HRESULT hr = MFCreateAttributes(&m_attrs, 8);
        if (FAILED(hr)) return hr;
        m_attrs->SetGUID(
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE,
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
        m_attrs->SetGUID(
            MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_CATEGORY,
            KSCATEGORY_VIDEO_CAMERA);
        m_attrs->SetString(
            MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME,
            kCameraFriendlyName);
        return S_OK;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IMFAttributes || riid == IID_IMFActivate) {
            *ppv = static_cast<IMFActivate*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }

    STDMETHODIMP_(ULONG) AddRef() override {
        return static_cast<ULONG>(m_ref.fetch_add(1, std::memory_order_relaxed) + 1);
    }

    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1, std::memory_order_acq_rel) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    // IMFActivate
    STDMETHODIMP ActivateObject(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;

        EnterCriticalSection(&m_cs);
        if (!m_source) {
            auto* src = new VelaMediaSource();
            HRESULT hr = src->Initialize(m_attrs);
            if (FAILED(hr)) {
                src->Release();
                LeaveCriticalSection(&m_cs);
                return hr;
            }
            m_source = src;
        }
        VelaMediaSource* src = m_source;
        src->AddRef();
        LeaveCriticalSection(&m_cs);

        HRESULT hr = src->QueryInterface(riid, ppv);
        src->Release();
        return hr;
    }

    STDMETHODIMP ShutdownObject() override {
        EnterCriticalSection(&m_cs);
        VelaMediaSource* src = m_source;
        m_source = nullptr;
        LeaveCriticalSection(&m_cs);
        if (src) {
            src->Shutdown();
            src->Release();
        }
        return S_OK;
    }

    STDMETHODIMP DetachObject() override {
        EnterCriticalSection(&m_cs);
        VelaMediaSource* src = m_source;
        m_source = nullptr;
        LeaveCriticalSection(&m_cs);
        if (src) src->Release();
        return S_OK;
    }

    // IMFAttributes delegation
    STDMETHODIMP GetItem(REFGUID k, PROPVARIANT* v) override { return m_attrs ? m_attrs->GetItem(k, v) : E_UNEXPECTED; }
    STDMETHODIMP GetItemType(REFGUID k, MF_ATTRIBUTE_TYPE* t) override { return m_attrs ? m_attrs->GetItemType(k, t) : E_UNEXPECTED; }
    STDMETHODIMP CompareItem(REFGUID k, REFPROPVARIANT v, BOOL* r) override { return m_attrs ? m_attrs->CompareItem(k, v, r) : E_UNEXPECTED; }
    STDMETHODIMP Compare(IMFAttributes* o, MF_ATTRIBUTES_MATCH_TYPE t, BOOL* r) override { return m_attrs ? m_attrs->Compare(o, t, r) : E_UNEXPECTED; }
    STDMETHODIMP GetUINT32(REFGUID k, UINT32* v) override { return m_attrs ? m_attrs->GetUINT32(k, v) : E_UNEXPECTED; }
    STDMETHODIMP GetUINT64(REFGUID k, UINT64* v) override { return m_attrs ? m_attrs->GetUINT64(k, v) : E_UNEXPECTED; }
    STDMETHODIMP GetDouble(REFGUID k, double* v) override { return m_attrs ? m_attrs->GetDouble(k, v) : E_UNEXPECTED; }
    STDMETHODIMP GetGUID(REFGUID k, GUID* v) override { return m_attrs ? m_attrs->GetGUID(k, v) : E_UNEXPECTED; }
    STDMETHODIMP GetStringLength(REFGUID k, UINT32* l) override { return m_attrs ? m_attrs->GetStringLength(k, l) : E_UNEXPECTED; }
    STDMETHODIMP GetString(REFGUID k, LPWSTR s, UINT32 c, UINT32* l) override { return m_attrs ? m_attrs->GetString(k, s, c, l) : E_UNEXPECTED; }
    STDMETHODIMP GetAllocatedString(REFGUID k, LPWSTR* s, UINT32* l) override { return m_attrs ? m_attrs->GetAllocatedString(k, s, l) : E_UNEXPECTED; }
    STDMETHODIMP GetBlobSize(REFGUID k, UINT32* s) override { return m_attrs ? m_attrs->GetBlobSize(k, s) : E_UNEXPECTED; }
    STDMETHODIMP GetBlob(REFGUID k, UINT8* b, UINT32 s, UINT32* r) override { return m_attrs ? m_attrs->GetBlob(k, b, s, r) : E_UNEXPECTED; }
    STDMETHODIMP GetAllocatedBlob(REFGUID k, UINT8** b, UINT32* s) override { return m_attrs ? m_attrs->GetAllocatedBlob(k, b, s) : E_UNEXPECTED; }
    STDMETHODIMP GetUnknown(REFGUID k, REFIID r, LPVOID* p) override { return m_attrs ? m_attrs->GetUnknown(k, r, p) : E_UNEXPECTED; }
    STDMETHODIMP SetItem(REFGUID k, REFPROPVARIANT v) override { return m_attrs ? m_attrs->SetItem(k, v) : E_UNEXPECTED; }
    STDMETHODIMP DeleteItem(REFGUID k) override { return m_attrs ? m_attrs->DeleteItem(k) : E_UNEXPECTED; }
    STDMETHODIMP DeleteAllItems() override { return m_attrs ? m_attrs->DeleteAllItems() : E_UNEXPECTED; }
    STDMETHODIMP SetUINT32(REFGUID k, UINT32 v) override { return m_attrs ? m_attrs->SetUINT32(k, v) : E_UNEXPECTED; }
    STDMETHODIMP SetUINT64(REFGUID k, UINT64 v) override { return m_attrs ? m_attrs->SetUINT64(k, v) : E_UNEXPECTED; }
    STDMETHODIMP SetDouble(REFGUID k, double v) override { return m_attrs ? m_attrs->SetDouble(k, v) : E_UNEXPECTED; }
    STDMETHODIMP SetGUID(REFGUID k, REFGUID v) override { return m_attrs ? m_attrs->SetGUID(k, v) : E_UNEXPECTED; }
    STDMETHODIMP SetString(REFGUID k, LPCWSTR s) override { return m_attrs ? m_attrs->SetString(k, s) : E_UNEXPECTED; }
    STDMETHODIMP SetBlob(REFGUID k, const UINT8* b, UINT32 s) override { return m_attrs ? m_attrs->SetBlob(k, b, s) : E_UNEXPECTED; }
    STDMETHODIMP SetUnknown(REFGUID k, IUnknown* u) override { return m_attrs ? m_attrs->SetUnknown(k, u) : E_UNEXPECTED; }
    STDMETHODIMP LockStore() override { return m_attrs ? m_attrs->LockStore() : E_UNEXPECTED; }
    STDMETHODIMP UnlockStore() override { return m_attrs ? m_attrs->UnlockStore() : E_UNEXPECTED; }
    STDMETHODIMP GetCount(UINT32* c) override { return m_attrs ? m_attrs->GetCount(c) : E_UNEXPECTED; }
    STDMETHODIMP GetItemByIndex(UINT32 i, GUID* k, PROPVARIANT* v) override { return m_attrs ? m_attrs->GetItemByIndex(i, k, v) : E_UNEXPECTED; }
    STDMETHODIMP CopyAllItems(IMFAttributes* d) override { return m_attrs ? m_attrs->CopyAllItems(d) : E_UNEXPECTED; }

private:
    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs{};
    IMFAttributes* m_attrs = nullptr;
    VelaMediaSource* m_source = nullptr;
};

// ============================================================================
// PART 2: Windows 10 DirectShow User-Mode Virtual Camera Source Filter
// ============================================================================

static void FreeMediaTypeFields(AM_MEDIA_TYPE& mt) {
    if (mt.cbFormat != 0 && mt.pbFormat != nullptr) {
        CoTaskMemFree(mt.pbFormat);
        mt.pbFormat = nullptr;
        mt.cbFormat = 0;
    }
    if (mt.pUnk != nullptr) {
        mt.pUnk->Release();
        mt.pUnk = nullptr;
    }
}

static void DeleteMediaTypePtr(AM_MEDIA_TYPE* pmt) {
    if (!pmt) return;
    FreeMediaTypeFields(*pmt);
    CoTaskMemFree(pmt);
}

static HRESULT CopyMediaTypeFields(AM_MEDIA_TYPE* dst, const AM_MEDIA_TYPE* src) {
    if (!dst || !src) return E_POINTER;
    *dst = *src;
    dst->pbFormat = nullptr;
    dst->pUnk = nullptr;
    if (src->cbFormat > 0 && src->pbFormat) {
        dst->pbFormat = static_cast<BYTE*>(CoTaskMemAlloc(src->cbFormat));
        if (!dst->pbFormat) return E_OUTOFMEMORY;
        std::memcpy(dst->pbFormat, src->pbFormat, src->cbFormat);
    }
    if (src->pUnk) {
        dst->pUnk = src->pUnk;
        dst->pUnk->AddRef();
    }
    return S_OK;
}

struct DsFormatSpec {
    uint32_t width;
    uint32_t height;
    uint32_t fps;
    bool isRgb32;
};

static constexpr DsFormatSpec kDsFormats[] = {
    {1920, 1080, 60, false},
    {1920, 1080, 30, false},
    {1280, 720, 60, false},
    {1280, 720, 30, false},
    {1920, 1080, 30, true},
    {1280, 720, 30, true},
};
static constexpr uint32_t kDsFormatCount = sizeof(kDsFormats) / sizeof(kDsFormats[0]);

static HRESULT BuildDsMediaType(const DsFormatSpec& spec, AM_MEDIA_TYPE* mt) {
    if (!mt) return E_POINTER;
    std::memset(mt, 0, sizeof(*mt));
    auto* vih = static_cast<VIDEOINFOHEADER*>(CoTaskMemAlloc(sizeof(VIDEOINFOHEADER)));
    if (!vih) return E_OUTOFMEMORY;
    std::memset(vih, 0, sizeof(VIDEOINFOHEADER));

    uint32_t imgSize = spec.isRgb32 ? (spec.width * spec.height * 4u) : (spec.width * spec.height * 3u / 2u);
    vih->rcSource = {0, 0, static_cast<LONG>(spec.width), static_cast<LONG>(spec.height)};
    vih->rcTarget = vih->rcSource;
    vih->dwBitRate = imgSize * spec.fps * 8u;
    vih->AvgTimePerFrame = 10000000LL / static_cast<LONGLONG>(spec.fps);
    vih->bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    vih->bmiHeader.biWidth = static_cast<LONG>(spec.width);
    vih->bmiHeader.biHeight = static_cast<LONG>(spec.height);
    vih->bmiHeader.biPlanes = 1;
    vih->bmiHeader.biBitCount = spec.isRgb32 ? 32 : 12;
    vih->bmiHeader.biCompression = spec.isRgb32 ? BI_RGB : MAKEFOURCC('N', 'V', '1', '2');
    vih->bmiHeader.biSizeImage = imgSize;

    mt->majortype = MEDIATYPE_Video;
    mt->subtype = spec.isRgb32 ? MEDIASUBTYPE_RGB32 : MEDIASUBTYPE_NV12;
    mt->bFixedSizeSamples = TRUE;
    mt->bTemporalCompression = FALSE;
    mt->lSampleSize = imgSize;
    mt->formattype = FORMAT_VideoInfo;
    mt->cbFormat = sizeof(VIDEOINFOHEADER);
    mt->pbFormat = reinterpret_cast<BYTE*>(vih);
    return S_OK;
}

class VelaDsEnumMediaTypes final : public IEnumMediaTypes {
public:
    explicit VelaDsEnumMediaTypes(uint32_t pos = 0) : m_pos(pos) { DllAddRef(); }
    ~VelaDsEnumMediaTypes() { DllRelease(); }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IEnumMediaTypes) {
            *ppv = static_cast<IEnumMediaTypes*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(m_ref.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    STDMETHODIMP Next(ULONG cMediaTypes, AM_MEDIA_TYPE** ppMediaTypes, ULONG* pcFetched) override {
        if (!ppMediaTypes) return E_POINTER;
        ULONG fetched = 0;
        while (fetched < cMediaTypes && m_pos < kDsFormatCount) {
            auto* mt = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
            if (!mt) return E_OUTOFMEMORY;
            if (FAILED(BuildDsMediaType(kDsFormats[m_pos], mt))) {
                CoTaskMemFree(mt);
                return E_OUTOFMEMORY;
            }
            ppMediaTypes[fetched++] = mt;
            m_pos++;
        }
        if (pcFetched) *pcFetched = fetched;
        return (fetched == cMediaTypes) ? S_OK : S_FALSE;
    }
    STDMETHODIMP Skip(ULONG cMediaTypes) override {
        m_pos += cMediaTypes;
        return (m_pos <= kDsFormatCount) ? S_OK : S_FALSE;
    }
    STDMETHODIMP Reset() override {
        m_pos = 0;
        return S_OK;
    }
    STDMETHODIMP Clone(IEnumMediaTypes** ppEnum) override {
        if (!ppEnum) return E_POINTER;
        *ppEnum = new VelaDsEnumMediaTypes(m_pos);
        return S_OK;
    }

private:
    std::atomic<long> m_ref{1};
    uint32_t m_pos = 0;
};

class VelaDsFilter;

class VelaDsPin final : public IPin, public IAMStreamConfig, public IKsPropertySet, public IQualityControl {
public:
    explicit VelaDsPin(VelaDsFilter* filter) : m_filter(filter) {
        DllAddRef();
        InitializeCriticalSection(&m_cs);
        BuildDsMediaType(kDsFormats[0], &m_mt);
    }

    ~VelaDsPin() {
        StopWorker();
        if (m_connected) m_connected->Release();
        if (m_inputPin) m_inputPin->Release();
        if (m_allocator) m_allocator->Release();
        FreeMediaTypeFields(m_mt);
        DeleteCriticalSection(&m_cs);
        DllRelease();
    }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IPin) {
            *ppv = static_cast<IPin*>(this);
        } else if (riid == IID_IAMStreamConfig) {
            *ppv = static_cast<IAMStreamConfig*>(this);
        } else if (riid == __uuidof(IKsPropertySet)) {
            *ppv = static_cast<IKsPropertySet*>(this);
        } else if (riid == IID_IQualityControl) {
            *ppv = static_cast<IQualityControl*>(this);
        } else {
            return E_NOINTERFACE;
        }
        AddRef();
        return S_OK;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(m_ref.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    // IPin
    STDMETHODIMP Connect(IPin* pReceivePin, const AM_MEDIA_TYPE* pmt) override {
        if (!pReceivePin) return E_POINTER;
        EnterCriticalSection(&m_cs);
        if (m_connected) {
            LeaveCriticalSection(&m_cs);
            return VFW_E_ALREADY_CONNECTED;
        }
        AM_MEDIA_TYPE candidate{};
        HRESULT hr = S_OK;
        if (pmt) {
            hr = QueryAccept(pmt);
            if (hr != S_OK) {
                LeaveCriticalSection(&m_cs);
                return VFW_E_TYPE_NOT_ACCEPTED;
            }
            CopyMediaTypeFields(&candidate, pmt);
            hr = pReceivePin->ReceiveConnection(this, &candidate);
        } else {
            // Try current preferred format first, then fallbacks
            hr = VFW_E_NO_ACCEPTABLE_TYPES;
            for (uint32_t i = 0; i < kDsFormatCount; ++i) {
                uint32_t idx = (m_formatIdx + i) % kDsFormatCount;
                FreeMediaTypeFields(candidate);
                BuildDsMediaType(kDsFormats[idx], &candidate);
                if (SUCCEEDED(pReceivePin->ReceiveConnection(this, &candidate))) {
                    m_formatIdx = idx;
                    hr = S_OK;
                    break;
                }
            }
        }
        if (FAILED(hr)) {
            FreeMediaTypeFields(candidate);
            LeaveCriticalSection(&m_cs);
            return hr;
        }

        IMemInputPin* memIn = nullptr;
        hr = pReceivePin->QueryInterface(IID_IMemInputPin, reinterpret_cast<void**>(&memIn));
        if (FAILED(hr) || !memIn) {
            pReceivePin->Disconnect();
            FreeMediaTypeFields(candidate);
            LeaveCriticalSection(&m_cs);
            return E_NOINTERFACE;
        }

        IMemAllocator* alloc = nullptr;
        if (FAILED(memIn->GetAllocator(&alloc)) || !alloc) {
            CoCreateInstance(CLSID_MemoryAllocator, nullptr, CLSCTX_INPROC_SERVER, IID_IMemAllocator, reinterpret_cast<void**>(&alloc));
        }
        if (!alloc) {
            memIn->Release();
            pReceivePin->Disconnect();
            FreeMediaTypeFields(candidate);
            LeaveCriticalSection(&m_cs);
            return E_OUTOFMEMORY;
        }

        ALLOCATOR_PROPERTIES req{}, actual{};
        req.cBuffers = 2;
        req.cbBuffer = static_cast<LONG>(candidate.lSampleSize > 0 ? candidate.lSampleSize : (kMaxWidth * kMaxHeight * 4));
        req.cbAlign = 16;
        req.cbPrefix = 0;
        hr = alloc->SetProperties(&req, &actual);
        if (SUCCEEDED(hr)) {
            hr = memIn->NotifyAllocator(alloc, FALSE);
        }
        if (FAILED(hr)) {
            alloc->Release();
            memIn->Release();
            pReceivePin->Disconnect();
            FreeMediaTypeFields(candidate);
            LeaveCriticalSection(&m_cs);
            return hr;
        }

        FreeMediaTypeFields(m_mt);
        m_mt = candidate;
        m_connected = pReceivePin;
        m_connected->AddRef();
        m_inputPin = memIn;
        m_allocator = alloc;
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP ReceiveConnection(IPin*, const AM_MEDIA_TYPE*) override { return E_UNEXPECTED; }

    STDMETHODIMP Disconnect() override {
        EnterCriticalSection(&m_cs);
        if (m_connected) {
            m_connected->Release();
            m_connected = nullptr;
        }
        if (m_inputPin) {
            m_inputPin->Release();
            m_inputPin = nullptr;
        }
        if (m_allocator) {
            m_allocator->Decommit();
            m_allocator->Release();
            m_allocator = nullptr;
        }
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP ConnectedTo(IPin** pPin) override {
        if (!pPin) return E_POINTER;
        EnterCriticalSection(&m_cs);
        *pPin = m_connected;
        if (m_connected) m_connected->AddRef();
        LeaveCriticalSection(&m_cs);
        return *pPin ? S_OK : VFW_E_NOT_CONNECTED;
    }

    STDMETHODIMP ConnectionMediaType(AM_MEDIA_TYPE* pmt) override {
        if (!pmt) return E_POINTER;
        EnterCriticalSection(&m_cs);
        if (!m_connected) {
            LeaveCriticalSection(&m_cs);
            return VFW_E_NOT_CONNECTED;
        }
        HRESULT hr = CopyMediaTypeFields(pmt, &m_mt);
        LeaveCriticalSection(&m_cs);
        return hr;
    }

    STDMETHODIMP QueryPinInfo(PIN_INFO* pInfo) override;
    STDMETHODIMP QueryDirection(PIN_DIRECTION* pPinDir) override {
        if (!pPinDir) return E_POINTER;
        *pPinDir = PINDIR_OUTPUT;
        return S_OK;
    }
    STDMETHODIMP QueryId(LPWSTR* Id) override {
        if (!Id) return E_POINTER;
        *Id = static_cast<LPWSTR>(CoTaskMemAlloc(sizeof(L"Capture")));
        if (!*Id) return E_OUTOFMEMORY;
        std::memcpy(*Id, L"Capture", sizeof(L"Capture"));
        return S_OK;
    }
    STDMETHODIMP QueryAccept(const AM_MEDIA_TYPE* pmt) override {
        if (!pmt) return E_POINTER;
        if (pmt->majortype != MEDIATYPE_Video) return S_FALSE;
        if (pmt->subtype != MEDIASUBTYPE_NV12 && pmt->subtype != MEDIASUBTYPE_RGB32) return S_FALSE;
        if (pmt->formattype != FORMAT_VideoInfo || pmt->cbFormat < sizeof(VIDEOINFOHEADER) || !pmt->pbFormat) return S_FALSE;
        const auto* vih = reinterpret_cast<const VIDEOINFOHEADER*>(pmt->pbFormat);
        LONG w = vih->bmiHeader.biWidth;
        LONG h = vih->bmiHeader.biHeight < 0 ? -vih->bmiHeader.biHeight : vih->bmiHeader.biHeight;
        if (w < 160 || h < 120 || w > static_cast<LONG>(kMaxWidth) || h > static_cast<LONG>(kMaxHeight)) return S_FALSE;
        return S_OK;
    }
    STDMETHODIMP EnumMediaTypes(IEnumMediaTypes** ppEnum) override {
        if (!ppEnum) return E_POINTER;
        *ppEnum = new VelaDsEnumMediaTypes(0);
        return S_OK;
    }
    STDMETHODIMP QueryInternalConnections(IPin**, ULONG*) override { return E_NOTIMPL; }
    STDMETHODIMP EndOfStream() override { return E_UNEXPECTED; }
    STDMETHODIMP BeginFlush() override { return E_UNEXPECTED; }
    STDMETHODIMP EndFlush() override { return E_UNEXPECTED; }
    STDMETHODIMP NewSegment(REFERENCE_TIME, REFERENCE_TIME, double) override { return S_OK; }

    // IAMStreamConfig
    STDMETHODIMP SetFormat(AM_MEDIA_TYPE* pmt) override {
        if (!pmt) return E_POINTER;
        if (QueryAccept(pmt) != S_OK) return VFW_E_INVALIDMEDIATYPE;
        EnterCriticalSection(&m_cs);
        FreeMediaTypeFields(m_mt);
        HRESULT hr = CopyMediaTypeFields(&m_mt, pmt);
        LeaveCriticalSection(&m_cs);
        return hr;
    }
    STDMETHODIMP GetFormat(AM_MEDIA_TYPE** ppmt) override {
        if (!ppmt) return E_POINTER;
        auto* mt = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
        if (!mt) return E_OUTOFMEMORY;
        EnterCriticalSection(&m_cs);
        HRESULT hr = CopyMediaTypeFields(mt, &m_mt);
        LeaveCriticalSection(&m_cs);
        if (FAILED(hr)) {
            CoTaskMemFree(mt);
            return hr;
        }
        *ppmt = mt;
        return S_OK;
    }
    STDMETHODIMP GetNumberOfCapabilities(int* piCount, int* piSize) override {
        if (!piCount || !piSize) return E_POINTER;
        *piCount = static_cast<int>(kDsFormatCount);
        *piSize = sizeof(VIDEO_STREAM_CONFIG_CAPS);
        return S_OK;
    }
    STDMETHODIMP GetStreamCaps(int iIndex, AM_MEDIA_TYPE** ppmt, BYTE* pSCC) override {
        if (!ppmt || !pSCC) return E_POINTER;
        if (iIndex < 0 || iIndex >= static_cast<int>(kDsFormatCount)) return S_FALSE;
        auto* mt = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
        if (!mt) return E_OUTOFMEMORY;
        const auto& spec = kDsFormats[iIndex];
        HRESULT hr = BuildDsMediaType(spec, mt);
        if (FAILED(hr)) {
            CoTaskMemFree(mt);
            return hr;
        }
        *ppmt = mt;
        auto* caps = reinterpret_cast<VIDEO_STREAM_CONFIG_CAPS*>(pSCC);
        std::memset(caps, 0, sizeof(*caps));
        caps->guid = FORMAT_VideoInfo;
        caps->VideoStandard = AnalogVideo_None;
        caps->InputSize = {static_cast<LONG>(spec.width), static_cast<LONG>(spec.height)};
        caps->MinCroppingSize = caps->InputSize;
        caps->MaxCroppingSize = caps->InputSize;
        caps->CropGranularityX = 1;
        caps->CropGranularityY = 1;
        caps->MinOutputSize = caps->InputSize;
        caps->MaxOutputSize = caps->InputSize;
        caps->OutputGranularityX = 1;
        caps->OutputGranularityY = 1;
        caps->MinFrameInterval = 10000000LL / static_cast<LONGLONG>(spec.fps);
        caps->MaxFrameInterval = 10000000LL / 15LL;
        caps->MinBitsPerSecond = spec.width * spec.height * 12 * 15;
        caps->MaxBitsPerSecond = spec.width * spec.height * 32 * spec.fps;
        return S_OK;
    }

    // IKsPropertySet (PIN_CATEGORY_CAPTURE)
    STDMETHODIMP Set(REFGUID, DWORD, LPVOID, DWORD, LPVOID, DWORD) override { return E_NOTIMPL; }
    STDMETHODIMP Get(REFGUID guidPropSet, DWORD dwPropID, LPVOID, DWORD, LPVOID pPropData, DWORD cbPropData, DWORD* pcbReturned) override {
        if (guidPropSet != AMPROPSETID_Pin) return E_PROP_SET_UNSUPPORTED;
        if (dwPropID != AMPROPERTY_PIN_CATEGORY) return E_PROP_ID_UNSUPPORTED;
        if (pPropData == nullptr && pcbReturned == nullptr) return E_POINTER;
        if (pcbReturned) *pcbReturned = sizeof(GUID);
        if (pPropData == nullptr) return S_OK;
        if (cbPropData < sizeof(GUID)) return E_UNEXPECTED;
        *reinterpret_cast<GUID*>(pPropData) = PIN_CATEGORY_CAPTURE;
        return S_OK;
    }
    STDMETHODIMP QuerySupported(REFGUID guidPropSet, DWORD dwPropID, DWORD* pTypeSupport) override {
        if (guidPropSet != AMPROPSETID_Pin) return E_PROP_SET_UNSUPPORTED;
        if (dwPropID != AMPROPERTY_PIN_CATEGORY) return E_PROP_ID_UNSUPPORTED;
        if (pTypeSupport) *pTypeSupport = KSPROPERTY_SUPPORT_GET;
        return S_OK;
    }

    // IQualityControl
    STDMETHODIMP Notify(IBaseFilter*, Quality) override { return S_OK; }
    STDMETHODIMP SetSink(IQualityControl*) override { return S_OK; }

    void StartWorker() {
        EnterCriticalSection(&m_cs);
        if (m_running || !m_connected || !m_allocator || !m_inputPin) {
            LeaveCriticalSection(&m_cs);
            return;
        }
        m_allocator->Commit();
        m_stopFlag.store(false, std::memory_order_release);
        m_running = true;
        m_thread = CreateThread(nullptr, 0, WorkerProc, this, 0, nullptr);
        LeaveCriticalSection(&m_cs);
    }

    void StopWorker() {
        HANDLE th = nullptr;
        EnterCriticalSection(&m_cs);
        m_stopFlag.store(true, std::memory_order_release);
        th = m_thread;
        m_thread = nullptr;
        m_running = false;
        if (m_allocator) m_allocator->Decommit();
        LeaveCriticalSection(&m_cs);
        if (th) {
            WaitForSingleObject(th, 2000);
            CloseHandle(th);
        }
    }

private:
    static DWORD WINAPI WorkerProc(LPVOID param) {
        auto* self = static_cast<VelaDsPin*>(param);
        self->RunLoop();
        return 0;
    }

    void RunLoop() {
        ShmFrameReader reader;
        uint32_t w = 1920, h = 1080, fps = 30;
        bool isRgb32 = false;
        EnterCriticalSection(&m_cs);
        if (m_mt.formattype == FORMAT_VideoInfo && m_mt.pbFormat) {
            const auto* vih = reinterpret_cast<const VIDEOINFOHEADER*>(m_mt.pbFormat);
            w = static_cast<uint32_t>(vih->bmiHeader.biWidth);
            h = static_cast<uint32_t>(vih->bmiHeader.biHeight < 0 ? -vih->bmiHeader.biHeight : vih->bmiHeader.biHeight);
            if (vih->AvgTimePerFrame > 0) {
                fps = static_cast<uint32_t>(10000000LL / vih->AvgTimePerFrame);
            }
            isRgb32 = (m_mt.subtype == MEDIASUBTYPE_RGB32);
        }
        LeaveCriticalSection(&m_cs);
        if (fps < 15) fps = 15;
        if (fps > 60) fps = 60;

        uint8_t* scratchNv12 = isRgb32 ? new uint8_t[static_cast<size_t>(w) * h * 3u / 2u] : nullptr;
        REFERENCE_TIME frameDur = 10000000LL / static_cast<LONGLONG>(fps);
        REFERENCE_TIME sampleTime = 0;
        DWORD sleepMs = 1000u / fps;

        while (!m_stopFlag.load(std::memory_order_acquire)) {
            IMemAllocator* alloc = nullptr;
            IMemInputPin* inPin = nullptr;
            EnterCriticalSection(&m_cs);
            if (m_allocator && m_inputPin) {
                alloc = m_allocator;
                alloc->AddRef();
                inPin = m_inputPin;
                inPin->AddRef();
            }
            LeaveCriticalSection(&m_cs);
            if (!alloc || !inPin) break;

            IMediaSample* sample = nullptr;
            HRESULT hr = alloc->GetBuffer(&sample, nullptr, nullptr, 0);
            if (SUCCEEDED(hr) && sample) {
                BYTE* dst = nullptr;
                if (SUCCEEDED(sample->GetPointer(&dst)) && dst) {
                    long cap = sample->GetSize();
                    if (isRgb32) {
                        uint32_t need = w * h * 4u;
                        if (cap >= static_cast<long>(need)) {
                            reader.ReadNv12(scratchNv12, w, h, nullptr);
                            ShmFrameReader::Nv12ToRgb32BottomUp(scratchNv12, dst, w, h);
                            sample->SetActualDataLength(static_cast<long>(need));
                        }
                    } else {
                        uint32_t need = w * h * 3u / 2u;
                        if (cap >= static_cast<long>(need)) {
                            reader.ReadNv12(dst, w, h, nullptr);
                            sample->SetActualDataLength(static_cast<long>(need));
                        }
                    }
                    REFERENCE_TIME start = sampleTime;
                    REFERENCE_TIME end = sampleTime + frameDur;
                    sampleTime = end;
                    sample->SetTime(&start, &end);
                    sample->SetSyncPoint(TRUE);
                    inPin->Receive(sample);
                }
                sample->Release();
            }
            inPin->Release();
            alloc->Release();
            Sleep(sleepMs);
        }
        delete[] scratchNv12;
        reader.Close();
    }

    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs{};
    VelaDsFilter* m_filter = nullptr;
    IPin* m_connected = nullptr;
    IMemInputPin* m_inputPin = nullptr;
    IMemAllocator* m_allocator = nullptr;
    AM_MEDIA_TYPE m_mt{};
    uint32_t m_formatIdx = 0;
    bool m_running = false;
    std::atomic<bool> m_stopFlag{false};
    HANDLE m_thread = nullptr;
};

class VelaDsEnumPins final : public IEnumPins {
public:
    explicit VelaDsEnumPins(IPin* pin, uint32_t pos = 0) : m_pin(pin), m_pos(pos) {
        DllAddRef();
        if (m_pin) m_pin->AddRef();
    }
    ~VelaDsEnumPins() {
        if (m_pin) m_pin->Release();
        DllRelease();
    }
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IEnumPins) {
            *ppv = static_cast<IEnumPins*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(m_ref.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }
    STDMETHODIMP Next(ULONG cPins, IPin** ppPins, ULONG* pcFetched) override {
        if (!ppPins) return E_POINTER;
        ULONG fetched = 0;
        if (cPins > 0 && m_pos == 0 && m_pin) {
            ppPins[0] = m_pin;
            m_pin->AddRef();
            m_pos = 1;
            fetched = 1;
        }
        if (pcFetched) *pcFetched = fetched;
        return (fetched == cPins) ? S_OK : S_FALSE;
    }
    STDMETHODIMP Skip(ULONG cPins) override {
        m_pos += cPins;
        return (m_pos <= 1) ? S_OK : S_FALSE;
    }
    STDMETHODIMP Reset() override {
        m_pos = 0;
        return S_OK;
    }
    STDMETHODIMP Clone(IEnumPins** ppEnum) override {
        if (!ppEnum) return E_POINTER;
        *ppEnum = new VelaDsEnumPins(m_pin, m_pos);
        return S_OK;
    }

private:
    std::atomic<long> m_ref{1};
    IPin* m_pin = nullptr;
    uint32_t m_pos = 0;
};

class VelaDsFilter final : public IBaseFilter, public IAMFilterMiscFlags {
public:
    VelaDsFilter() {
        DllAddRef();
        InitializeCriticalSection(&m_cs);
        m_pin = new VelaDsPin(this);
    }
    ~VelaDsFilter() {
        Stop();
        if (m_pin) m_pin->Release();
        if (m_clock) m_clock->Release();
        DeleteCriticalSection(&m_cs);
        DllRelease();
    }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IPersist || riid == IID_IMediaFilter || riid == IID_IBaseFilter) {
            *ppv = static_cast<IBaseFilter*>(this);
        } else if (riid == IID_IAMFilterMiscFlags) {
            *ppv = static_cast<IAMFilterMiscFlags*>(this);
        } else {
            return E_NOINTERFACE;
        }
        AddRef();
        return S_OK;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(m_ref.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    STDMETHODIMP GetClassID(CLSID* pClsID) override {
        if (!pClsID) return E_POINTER;
        *pClsID = CLSID_VelaVirtualCameraDS;
        return S_OK;
    }

    STDMETHODIMP Stop() override {
        EnterCriticalSection(&m_cs);
        m_state = State_Stopped;
        LeaveCriticalSection(&m_cs);
        if (m_pin) m_pin->StopWorker();
        return S_OK;
    }
    STDMETHODIMP Pause() override {
        EnterCriticalSection(&m_cs);
        m_state = State_Paused;
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }
    STDMETHODIMP Run(REFERENCE_TIME) override {
        EnterCriticalSection(&m_cs);
        m_state = State_Running;
        LeaveCriticalSection(&m_cs);
        if (m_pin) m_pin->StartWorker();
        return S_OK;
    }
    STDMETHODIMP GetState(DWORD, FILTER_STATE* State) override {
        if (!State) return E_POINTER;
        EnterCriticalSection(&m_cs);
        *State = m_state;
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }
    STDMETHODIMP SetSyncSource(IReferenceClock* pClock) override {
        EnterCriticalSection(&m_cs);
        if (m_clock) m_clock->Release();
        m_clock = pClock;
        if (m_clock) m_clock->AddRef();
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }
    STDMETHODIMP GetSyncSource(IReferenceClock** pClock) override {
        if (!pClock) return E_POINTER;
        EnterCriticalSection(&m_cs);
        *pClock = m_clock;
        if (m_clock) m_clock->AddRef();
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }

    STDMETHODIMP EnumPins(IEnumPins** ppEnum) override {
        if (!ppEnum) return E_POINTER;
        *ppEnum = new VelaDsEnumPins(m_pin);
        return S_OK;
    }
    STDMETHODIMP FindPin(LPCWSTR Id, IPin** ppPin) override {
        if (!ppPin) return E_POINTER;
        *ppPin = nullptr;
        if (Id && lstrcmpW(Id, L"Capture") == 0 && m_pin) {
            *ppPin = m_pin;
            m_pin->AddRef();
            return S_OK;
        }
        return VFW_E_NOT_FOUND;
    }
    STDMETHODIMP QueryFilterInfo(FILTER_INFO* pInfo) override {
        if (!pInfo) return E_POINTER;
        EnterCriticalSection(&m_cs);
        lstrcpynW(pInfo->achName, m_name, MAX_FILTER_NAME);
        pInfo->pGraph = m_graph;
        if (m_graph) m_graph->AddRef();
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }
    STDMETHODIMP JoinFilterGraph(IFilterGraph* pGraph, LPCWSTR pName) override {
        EnterCriticalSection(&m_cs);
        m_graph = pGraph; // non-owning per DirectShow contract
        if (pName) {
            lstrcpynW(m_name, pName, MAX_FILTER_NAME);
        } else {
            lstrcpynW(m_name, kCameraFriendlyName, MAX_FILTER_NAME);
        }
        LeaveCriticalSection(&m_cs);
        return S_OK;
    }
    STDMETHODIMP QueryVendorInfo(LPWSTR* pVendorInfo) override {
        if (!pVendorInfo) return E_POINTER;
        *pVendorInfo = static_cast<LPWSTR>(CoTaskMemAlloc(sizeof(L"Vela")));
        if (!*pVendorInfo) return E_OUTOFMEMORY;
        std::memcpy(*pVendorInfo, L"Vela", sizeof(L"Vela"));
        return S_OK;
    }

    STDMETHODIMP_(ULONG) GetMiscFlags() override {
        return AM_FILTER_MISC_FLAGS_IS_SOURCE;
    }

private:
    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs{};
    FILTER_STATE m_state = State_Stopped;
    IReferenceClock* m_clock = nullptr;
    IFilterGraph* m_graph = nullptr;
    VelaDsPin* m_pin = nullptr;
    wchar_t m_name[MAX_FILTER_NAME] = L"Vela Camera";
};

STDMETHODIMP VelaDsPin::QueryPinInfo(PIN_INFO* pInfo) {
    if (!pInfo) return E_POINTER;
    pInfo->pFilter = m_filter;
    if (m_filter) m_filter->AddRef();
    pInfo->dir = PINDIR_OUTPUT;
    lstrcpynW(pInfo->achName, L"Capture", MAX_PIN_NAME);
    return S_OK;
}

// ============================================================================
// COM Class Factory + Registration (Win11 MF + Win10 DirectShow fallback)
// ============================================================================

class VelaClassFactory final : public IClassFactory {
public:
    explicit VelaClassFactory(bool isDirectShow) : m_isDs(isDirectShow) { DllAddRef(); }
    ~VelaClassFactory() { DllRelease(); }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == IID_IUnknown || riid == IID_IClassFactory) {
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(m_ref.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override {
        long r = m_ref.fetch_sub(1) - 1;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }

    STDMETHODIMP CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (pUnkOuter) return CLASS_E_NOAGGREGATION;

        if (m_isDs) {
            auto* filter = new VelaDsFilter();
            HRESULT hr = filter->QueryInterface(riid, ppv);
            filter->Release();
            return hr;
        }
        if (riid == IID_IMFMediaSource || riid == IID_IMFMediaSourceEx) {
            auto* source = new VelaMediaSource();
            HRESULT hr = source->Initialize();
            if (SUCCEEDED(hr)) {
                hr = source->QueryInterface(riid, ppv);
            }
            source->Release();
            return hr;
        }
        auto* activate = new VelaVirtualCameraActivate();
        HRESULT hr = activate->Initialize();
        if (SUCCEEDED(hr)) {
            hr = activate->QueryInterface(riid, ppv);
        }
        activate->Release();
        return hr;
    }

    STDMETHODIMP LockServer(BOOL fLock) override {
        if (fLock) DllAddRef();
        else DllRelease();
        return S_OK;
    }

private:
    std::atomic<long> m_ref{1};
    bool m_isDs = false;
};

static bool IsWindows11OrNewer() {
    HMODULE mfs = LoadLibraryW(L"mfsensorgroup.dll");
    if (!mfs) return false;
    FARPROC fn = GetProcAddress(mfs, "MFCreateVirtualCamera");
    FreeLibrary(mfs);
    return fn != nullptr;
}

static HRESULT SetRegString(HKEY root, const wchar_t* subKey, const wchar_t* valueName, const wchar_t* value) {
    HKEY hKey = nullptr;
    LONG rc = RegCreateKeyExW(root, subKey, 0, nullptr, 0, KEY_WRITE, nullptr, &hKey, nullptr);
    if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);
    DWORD cb = static_cast<DWORD>((lstrlenW(value) + 1) * sizeof(wchar_t));
    rc = RegSetValueExW(hKey, valueName, 0, REG_SZ, reinterpret_cast<const BYTE*>(value), cb);
    RegCloseKey(hKey);
    return HRESULT_FROM_WIN32(rc);
}

static HRESULT RegisterClsidInproc(const wchar_t* clsidStr, const wchar_t* label, const wchar_t* dllPath) {
    wchar_t key[256] = {};
    wsprintfW(key, L"SOFTWARE\\Classes\\CLSID\\%s", clsidStr);
    HRESULT hr = SetRegString(HKEY_LOCAL_MACHINE, key, nullptr, label);
    if (FAILED(hr)) return hr;

    wchar_t inproc[280] = {};
    wsprintfW(inproc, L"SOFTWARE\\Classes\\CLSID\\%s\\InprocServer32", clsidStr);
    hr = SetRegString(HKEY_LOCAL_MACHINE, inproc, nullptr, dllPath);
    if (FAILED(hr)) return hr;
    return SetRegString(HKEY_LOCAL_MACHINE, inproc, L"ThreadingModel", L"Both");
}

static void UnregisterClsidInproc(const wchar_t* clsidStr) {
    wchar_t key[256] = {};
    wsprintfW(key, L"SOFTWARE\\Classes\\CLSID\\%s", clsidStr);
    RegDeleteTreeW(HKEY_LOCAL_MACHINE, key);
}

static HRESULT RegisterDirectShowCategory(bool registerFilter) {
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    IFilterMapper2* fm2 = nullptr;
    HRESULT hr = CoCreateInstance(
        CLSID_FilterMapper2, nullptr, CLSCTX_INPROC_SERVER, IID_IFilterMapper2, reinterpret_cast<void**>(&fm2));
    if (FAILED(hr) || !fm2) return hr;

    if (registerFilter) {
        REGPINTYPES pinTypes[2] = {
            {&MEDIATYPE_Video, &MEDIASUBTYPE_NV12},
            {&MEDIATYPE_Video, &MEDIASUBTYPE_RGB32},
        };
        REGFILTERPINS2 pin{};
        pin.dwFlags = REG_PINFLAG_B_OUTPUT;
        pin.cInstances = 1;
        pin.nMediaTypes = 2;
        pin.lpMediaType = pinTypes;
        pin.nMediums = 0;
        pin.lpMedium = nullptr;
        pin.clsPinCategory = &PIN_CATEGORY_CAPTURE;

        REGFILTER2 rf2{};
        rf2.dwVersion = 2;
        rf2.dwMerit = MERIT_DO_NOT_USE;
        rf2.cPins2 = 1;
        rf2.rgPins2 = &pin;

        IMoniker* moniker = nullptr;
        hr = fm2->RegisterFilter(
            CLSID_VelaVirtualCameraDS,
            kCameraFriendlyName,
            &moniker,
            &CLSID_VideoInputDeviceCategory,
            kCameraFriendlyName,
            &rf2);
        if (moniker) moniker->Release();
    } else {
        hr = fm2->UnregisterFilter(&CLSID_VideoInputDeviceCategory, kCameraFriendlyName, CLSID_VelaVirtualCameraDS);
    }
    fm2->Release();
    return hr;
}

extern "C" {

BOOL WINAPI DllMain(HINSTANCE hinstDLL, DWORD fdwReason, LPVOID) {
    if (fdwReason == DLL_PROCESS_ATTACH) {
        g_module = hinstDLL;
        DisableThreadLibraryCalls(hinstDLL);
    }
    return TRUE;
}

STDAPI DllCanUnloadNow() {
    return (g_dllRefCount.load(std::memory_order_acquire) == 0) ? S_OK : S_FALSE;
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv) {
    if (!ppv) return E_POINTER;
    *ppv = nullptr;
    bool isMf = (rclsid == CLSID_VelaVirtualCameraMF);
    bool isDs = (rclsid == CLSID_VelaVirtualCameraDS);
    if (!isMf && !isDs) return CLASS_E_CLASSNOTAVAILABLE;

    auto* factory = new VelaClassFactory(isDs);
    HRESULT hr = factory->QueryInterface(riid, ppv);
    factory->Release();
    return hr;
}

STDAPI DllRegisterServer() {
    wchar_t dllPath[MAX_PATH] = {};
    if (GetModuleFileNameW(g_module, dllPath, MAX_PATH) == 0) {
        return HRESULT_FROM_WIN32(GetLastError());
    }
    HRESULT hr = RegisterClsidInproc(kClsidMfStr, L"Vela Virtual Camera MF Source", dllPath);
    if (FAILED(hr)) return hr;

    // On Windows 10 (no MFCreateVirtualCamera), also register DirectShow Video Capture filter
    if (!IsWindows11OrNewer()) {
        hr = RegisterClsidInproc(kClsidDsStr, kCameraFriendlyName, dllPath);
        if (FAILED(hr)) return hr;
        hr = RegisterDirectShowCategory(true);
    } else {
        // Ensure stale DirectShow entry is not duplicated alongside Win11 MF Virtual Camera
        RegisterDirectShowCategory(false);
        UnregisterClsidInproc(kClsidDsStr);
    }
    return hr;
}

STDAPI DllUnregisterServer() {
    RegisterDirectShowCategory(false);
    UnregisterClsidInproc(kClsidMfStr);
    UnregisterClsidInproc(kClsidDsStr);
    return S_OK;
}

STDAPI DllInstall(BOOL bInstall, PCWSTR pszCmdLine) {
    if (pszCmdLine && lstrcmpiW(pszCmdLine, L"dshow") == 0) {
        if (bInstall) {
            wchar_t dllPath[MAX_PATH] = {};
            if (GetModuleFileNameW(g_module, dllPath, MAX_PATH) == 0) {
                return HRESULT_FROM_WIN32(GetLastError());
            }
            HRESULT hr = RegisterClsidInproc(kClsidDsStr, kCameraFriendlyName, dllPath);
            if (FAILED(hr)) return hr;
            return RegisterDirectShowCategory(true);
        } else {
            RegisterDirectShowCategory(false);
            UnregisterClsidInproc(kClsidDsStr);
            return S_OK;
        }
    }
    return bInstall ? DllRegisterServer() : DllUnregisterServer();
}

} // extern "C"
