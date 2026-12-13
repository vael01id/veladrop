# Vela

**Local-first, zero-cloud P2P file and clipboard bridge for Windows, Android, and Linux.**

[![Release](https://img.shields.io/github/v/release/vael01id/veladrop?style=flat-square&color=1e2330&labelColor=14171e)](https://github.com/vael01id/veladrop/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-1e2330?style=flat-square&labelColor=14171e)](LICENSE)
[![Platforms](https://img.shields.io/badge/platforms-Windows%20%7C%20Android%208.0%2B%20%7C%20Linux-1e2330?style=flat-square&labelColor=14171e)](#download--install)

<!-- Milestone 4: Visual Demo Media (Hero side-by-side Animated WebP / 60 FPS MP4 via GitHub user-attachments) -->

---

## Overview

Vela moves files, folders, and clipboard content directly between your devices over LAN or Tailscale, without accounts, cloud relays, root access, or bloated background processes.

### Core Capabilities

- **Celestial Drag-to-Portal**: Drag files or folders to the top edge of your screen on Windows, Android, or Linux (Wayland/Hyprland) to drop them straight onto your target device.
- **Quick Beam Mini-Gallery & Direct Share (Android)**: Pull from the edge pill in any app to browse albums (`All`, `Photos`, `Videos`, `Camera`, `Screenshots`, etc.), scroll older media with pagination, multi-select into a single drag stack, or open the `Files` / `Folder` picker, plus native Android Direct Share targets for 1-tap sending straight to paired devices.
- **Two-Way Clipboard Sync & Text Selection Beam**: Sync copied text and images automatically across paired devices, push manually with a shortcut, or select any text on Android and tap **Vela** in the text-selection menu (`PROCESS_TEXT`) for 1-tap clipboard beaming.
- **Flexible Pairing & Guest Sharing**: Automatic LAN discovery, BLE proximity detection, Android NFC HCE tap-to-pair, manual IP/Tailscale pairing, `Everyone (10m)` guest mode, and **Web Drop QR** so any device with a browser can send or receive without installing the app.
- **Smart Incoming Organization & Custom Save Folder**: Optional auto-sorting into `Images`, `Videos`, `Documents`, and `Archives`, live custom **Save Folder** selection on Windows (across drives without restart), and drag-out support directly from incoming cards.
- **Keyboard-First Desktop Tray & Continuity Hub**: Compact Cool Slate-Obsidian tray launcher with live device filtering, quick actions, 3x2 Continuity Hub, and full keyboard navigation.

### Vela v3.0 Continuity Suite (`0 MB` Idle, 100% Local)

- **Notification & OTP Mirroring + Quick Reply**: Mirror Android notifications to floating PC cards with 1-click **Copy OTP** and inline message reply via `NotificationListenerService` + `RemoteInput`.
- **Continuity Camera (Snap/Scan + Live Virtual Webcam HD)**: Trigger phone camera for instant Snap Photo, Document Scan, or live hardware-accelerated H.264 virtual webcam (`MFCreateVirtualCamera` on Windows 11, DirectShow on Windows 10, `v4l2loopback` on Linux) with synced horizontal mirror, rotation, camera switch, and torch controls.
- **Continuity Sketch & Signature-to-PC**: Lightweight Jetpack Compose drawing/signature canvas on Android that beams transparent PNGs straight into your PC clipboard.
- **On-Demand Phone Mirroring & Full Control**: Opt-in scrcpy-style phone mirroring over Milestone 6 Permanent Wireless ADB (hardware `MediaCodec` H.264/H.265 -> PC WebCodecs GPU decode, zero FFmpeg bundle) with full mouse/keyboard/scroll/nav control and physical phone screen-off toggle.
- **Real-Time Browser Tab Handoff**: Optional lightweight MV3 browser extension (`browser-extension/`) + Android companion displaying a 1-line *"Continue on..."* handoff strip.
- **2-Way Universal Control & Wireless Trackpad**: Slide your PC cursor past the left/right screen edge to control and type on your paired phone over Wireless ADB (opt-in, `Ctrl+Esc` / `Win` instant return), or use your Android screen as a precision touchpad, keyboard, and media remote for your PC.
- **Permanent Wireless ADB Auto-Connect (Opt-In)**: One-time Android 11+ Wireless Debugging QR/6-digit pairing with pure-Rust mDNS + Android NsdManager auto-discovery and automatic reconnect.

---

## Footprint

Built natively per platform to stay silent in the background:

| Platform | Stack | Package Size | Idle Memory |
| --- | --- | --- | --- |
| **Windows** | Rust + Tauri v2 + native Win32 | `~2.6 MB` installer / `~7.4 MB` portable | `~5–8 MB` (`0` idle WebView2) |
| **Android** | Kotlin + Jetpack Compose + R8 | `~3.2 MB` signed APK | `~29 MB` PSS |
| **Linux** | Rust daemon + Tauri v2 (on-demand WebKitGTK) | `~3.2–4.8 MB` (`.AppImage`, `.deb`, `.rpm`, `.pkg.tar.zst`) | `~4.3 MB` PSS / `~5.2 MB` RSS (`0` idle WebKitGTK) |

---

## Download & Install

Grab the latest signed binaries and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/vael01id/veladrop/releases/latest).

### Windows (10 / 11 x64)
- **Installer:** `Vela-Setup-<version>.exe`
- **Portable:** `Vela-Portable-<version>.exe`

### Android (Android 8.0+ / API 26+)
- Install `Vela-<version>-android.apk` (signed with APK Signature Scheme v2). Full AGSL portal shaders run on Android 13+, with a smooth 60 FPS fallback on Android 8.0–12.
- Permissions are requested just-in-time only when you enable optional features (Quick Beam media gallery, BLE proximity, or top-edge portal overlay).

### Linux (`x86_64` & `arm64`, Wayland + X11)
Prebuilt `.AppImage`, `.deb`, `.rpm`, and `.pkg.tar.zst` artifacts are published on every release.

```bash
# AppImage
chmod +x Vela-<version>-linux-x86_64.AppImage
./Vela-<version>-linux-x86_64.AppImage

# Debian / Ubuntu (one-line GPG-verified APT repo setup & install — auto-updates via apt upgrade)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/apt.sh | bash

# Fedora / RHEL (one-line GPG-verified DNF repo setup & install — auto-updates via dnf upgrade)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/rpm.sh | bash

# Arch Linux (one-line GPG-verified repo setup & install — auto-updates via pacman -Syu)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/arch.sh | bash

# Arch Linux (manual GPG key + /etc/pacman.conf setup)
#   curl -fsSL https://usevela.pages.dev/linux/veladrop.asc -o veladrop.asc
#   gpg --with-colons --import-options show-only --import veladrop.asc \
#     | awk -F: '$1=="fpr" && $10=="10135DB148B06CB7379941480D86D8BDD53DF8B4" {found=1} END{exit !found}' \
#     && sudo pacman-key --add veladrop.asc \
#     && sudo pacman-key --lsign-key 10135DB148B06CB7379941480D86D8BDD53DF8B4
#   rm -f veladrop.asc
#   # Add to /etc/pacman.conf:
#   #   [veladrop]
#   #   SigLevel = Required
#   #   Server = https://usevela.pages.dev/linux/$arch
sudo pacman -Syu veladrop-bin

# Arch Linux (manual package install)
sudo pacman -U veladrop-bin-<version>-1-x86_64.pkg.tar.zst
```

For APT, DNF, AUR, Flatpak, and Linux CLI flags (`--background`, `--toggle-popover`, `--toggle-portal`, `--quit`), see [packaging/linux/PUBLISHING.md](packaging/linux/PUBLISHING.md).

---

## Desktop Keyboard Shortcuts

| Shortcut | Action |
| --- | --- |
| `↑` / `↓` | Move selection across devices and quick actions |
| `Enter` | Send files to selected device / pair nearby device / run action |
| `Ctrl + Shift + V` | Send current clipboard to selected device |
| `Ctrl + D` | Open Downloads folder |
| `Ctrl + K` | Open contextual Actions menu (Portal target, Send Folder, Unpair, QR/IP) |
| `Ctrl + ,` | Open Settings |
| `Esc` | Close sub-view or hide tray |

---

## Security & Privacy

- **Zero Cloud, Zero Telemetry**: All discovery, pairing, file transfers, and clipboard sync occur directly between your devices over LAN or your private Tailscale network.
- **Encrypted Transport**: Paired transfers run over HTTPS (TLS) with per-device self-signed certificate fingerprint pinning and exchanged shared secrets.
- **Explicit Guest Boundaries**: Unpaired access is disabled by default; `Everyone (10m)` automatically expires after 10 minutes and requires manual confirmation.

---

## Repository Structure

| Path | Description |
| --- | --- |
| `desktop-tauri/` | Active Windows & Linux desktop app (Pure Rust backend + headless Linux daemon, on-demand Tauri v2 React + TypeScript UI) |
| `android/` | Android app (Kotlin, Jetpack Compose, Foreground Service, NFC HCE, BLE proximity, Quick Beam overlay, Continuity & ADB Agent) |
| `browser-extension/` | Optional lightweight MV3 browser extension (Chrome/Edge/Firefox) for real-time tab handoff |
| `linux/` | Legacy standalone GTK4 / libadwaita Linux client |
| `packaging/` | Linux `.deb`, `.rpm`, Arch `PKGBUILD`, Flatpak manifests, and publishing docs |
| `shared/` | Shared protocol types and specs |

---

## Build from Source

### Windows (`desktop-tauri/`)
Requires Rust (`stable`), Node.js `20+`, and Windows WebView2 Runtime.

```bash
cd desktop-tauri
npm install
npm run tauri:build
```

### Android (`android/`)
Requires JDK `17+` and Android SDK (`compileSdk 35`, `minSdk 26`).

```bash
cd android
./gradlew assembleRelease
```

### Linux (`desktop-tauri/`)
Requires Rust (`stable`), Node.js `20+`, and GTK3 / WebKitGTK 4.1 / gtk-layer-shell / D-Bus development headers.

```bash
cd desktop-tauri
npm ci
npm run build
cd src-tauri
cargo build --release --no-default-features --features linux-daemon --bin veladrop
cargo build --release --features linux-ui,custom-protocol --bin veladrop-ui
```

---

## License

Licensed under the [GNU General Public License v3.0](LICENSE).
