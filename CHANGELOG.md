# Changelog

All notable changes to Vela are documented in this file.

## [3.0.0] - 2026-12-13

Vela v3.0.0 turns Vela from a local P2P file and clipboard bridge into a complete, zero-cloud cross-device Continuity Suite and Remote Desktop workspace for Windows, Android, and Linux, while keeping idle memory minimal (`~5-8 MB` on Windows, `~4.3 MB` PSS on Linux, `0 MB` idle WebView/media pipelines).

### Added

#### Vela Remote Desktop (PC -> Phone)
- Hardware-accelerated H.264 screen streaming from Windows PC to Android over encrypted TLS (`VLR1` binary protocol) using DXGI Desktop Duplication + Media Foundation async MFT with automatic software fallback.
- Real-time live PC cursor overlay, instant first-frame warmup, multi-monitor enumeration, and optional PC monitor privacy blackout.
- Android full-screen viewer with **Direct Touch** default mode, **Trackpad** mode, up to **8x smooth free-pan zoom**, Fit / Full / Fill viewport scaling, live IME keyboard dock with function/modifier keys, and biometric unlock protection.
- Persistent PC disconnect banner so the desktop user always sees and can end active remote sessions in one click.

#### Vela Continuity Suite (0 MB Idle, 100% Local)
- **Live Virtual Webcam HD**: Stream your Android rear or front camera to PC as a native system webcam (`MFCreateVirtualCamera` on Windows 11 with COM `IMFActivate` support, DirectShow on Windows 10, `v4l2loopback` + VAAPI on Linux). Includes 720p30/1080p60 profiles, synced horizontal mirror toggle (ON for rear, OFF for front to avoid Discord double-mirror), orientation tracking, camera flip, and torch toggle.
- **On-Demand Phone Mirroring**: scrcpy-style Android screen mirroring to PC via an on-demand `VelaAdbAgent` (hardware `MediaCodec` H.264/H.265 -> PC WebCodecs GPU decode, zero bundled FFmpeg). Supports full mouse/keyboard/scroll/navigation input, Android 16 display-ID touch injection, physical screen-off mode, and a frameless cinema window on Desktop.
- **2-Way Universal Control**: Slide your PC cursor across the left or right screen edge to control and type on your paired Android phone natively over `/dev/uhid` (opt-in via Wireless ADB, with edge dwell timer, spike filter, and instant `Ctrl+Esc` / `Win` return).
- **Wireless Trackpad, Keyboard & Media Remote**: Use your Android phone as a precision touchpad, keyboard, and media controller for your PC.
- **Notification & OTP Mirroring + Quick Reply**: Mirror Android notifications to floating PC cards with 1-click **Copy OTP** extraction and inline message replies via `NotificationListenerService` and `RemoteInput`.
- **Continuity Camera (Snap Photo & Document Scan)**: Request an instant photo or document scan from your PC and receive it straight into your clipboard or save folder.
- **Continuity Sketch & Signature-to-PC**: Lightweight Jetpack Compose drawing canvas on Android that beams transparent PNGs directly to your PC clipboard.
- **Real-Time Browser Tab Handoff**: Optional lightweight MV3 browser extension (`browser-extension/`) and Android companion showing a single-line *"Continue on..."* handoff strip.
- **Permanent Wireless ADB Auto-Connect (Opt-In)**: One-time Android 11+ Wireless Debugging QR / 6-digit pairing with pure-Rust mDNS + Android `NsdManager` local port discovery bridge and automatic reconnect.

#### Full Desktop & Android UI/UX Overhaul
- **Desktop**: Redesigned Cool Slate-Obsidian tray popover with cleaner device switcher, 3x2 Continuity Hub, categorized Settings, unified monochrome overlay cards, and frameless cinema Phone Mirror window.
- **Android**: Redesigned Home hub, categorized Settings, calmer dialogs, and unified monochrome minimal floating docks across all 5 full-screen Continuity views (Remote Desktop, Trackpad, Sketch, Webcam, Camera Snap).

### Fixed
- Fixed multi-file Share Sheet `.zip`/`.jar` transfer stalls by pre-retaining zero-copy `ParcelFileDescriptor`s before `ShareBeamActivity` closes, adding per-chunk idle timeouts, automatic retry, and PC incoming stall watchdog.
- Fixed Windows 11 `FrameServer` virtual camera startup (`0x80004002 E_NOINTERFACE`) by implementing `IMFActivate` in `vela-vcam.dll` and safe DLL swap handling.
- Fixed Wireless ADB false-connected status reporting, ProGuard/R8 keep rules for continuity payloads, and Android webcam crash/freeze edge cases during camera switches.
- Fixed DXGI DPI reinitialization loops and AMD async MFT credit exhaustion in Remote Desktop capture.
- Reduced top-edge drag portal open latency on Desktop and added clear fallback messaging when third-party Android apps block direct overlay drag permissions.

---

## [2.2.0] - 2026-12-10

### Added
- Lightweight in-app update checker and 1-click SHA-256 verified updater across Windows, Linux, and Android.
- Web Drop v2.2 with browser clipboard beam, LAN/Tailscale QR toggle, streaming ZIP **Download All**, 2-second live auto-sync, and branded rounded QR code.
- Ear-verified stereo bowed-glass Celestial tactile SFX with volume slider and DND respect.
- PC tray popover close button and guaranteed outgoing cancel swallow animations.

### Fixed
- Restored full scrolling in PC tray popover and Android `CelestialDialog`.
- Polished Android 8-12 Celestial Portal Canvas fallback and removed Android 12 blur artifacts.
- Fixed Android `FileProvider` APK opening and Linux `tokio::test` unit test parity.

---

## [2.1.8] - 2026-12-10

- Windows Celestial Portal drag-and-drop overhaul with live WebGL2 magnetic liquid-warp obsidian cards and native Explorer media thumbnails.
- Effortless upward-intent portal trigger band and **Start on Login** enabled by default on fresh Windows installs.

---

## [2.1.5] - 2026-12-09

- Ultra-low Linux idle memory (`~4.3 MB` PSS / `~5.2 MB` RSS) via single-thread Tokio, ring-only TLS, HTTP/1.1-only hyper, `M_ARENA_MAX=1`, and `MADV_DONTNEED`.
- Introduced the Obsidian Pearl V-Wing icon across Windows, Android, and Linux.

---

## [2.1.0] - 2026-12-09

- Cool Slate-Obsidian Monochrome tray UI, native Wayland EGL/GLES 3.0 Celestial Portal shaders, and recursive folder drag transfer.
