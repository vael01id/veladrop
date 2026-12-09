# Vela

**Local-first, zero-cloud P2P file and clipboard bridge for Windows, Android, and Linux.**

[![Release](https://img.shields.io/github/v/release/vael01id/veladrop?style=flat-square&color=1e2330&labelColor=14171e)](https://github.com/vael01id/veladrop/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-1e2330?style=flat-square&labelColor=14171e)](LICENSE)
[![Platforms](https://img.shields.io/badge/platforms-Windows%20%7C%20Android%2013%2B%20%7C%20Linux-1e2330?style=flat-square&labelColor=14171e)](#download--install)

<!-- Milestone 4: Visual Demo Media (Hero side-by-side Animated WebP / 60 FPS MP4 via GitHub user-attachments) -->

---

## Overview

Vela moves files, folders, and clipboard content directly between your devices over LAN or Tailscale — without accounts, cloud relays, root access, or bloated background processes.

### Core Capabilities

- **Celestial Drag-to-Portal** — Drag files or folders to the top edge of your screen on Windows or Android to drop them straight onto your target device.
- **Quick Beam Mini-Gallery Overlay (Android)** — Pull from the edge pill in any app to browse albums (`All`, `Photos`, `Videos`, `Camera`, `Screenshots`, etc.), scroll older media with pagination, multi-select into a single drag stack, or open the `Files` picker — even on devices whose stock gallery lacks global drag-and-drop.
- **Two-Way Clipboard Sync** — Sync copied text and images automatically across paired devices, or push manually with a single shortcut.
- **Flexible Pairing & Guest Sharing** — Automatic LAN discovery, BLE proximity detection, Android NFC HCE tap-to-pair, manual IP/Tailscale pairing, `Everyone (10m)` guest mode, and **Web Drop QR** so any device with a browser can send or receive without installing the app.
- **Smart Incoming Organization** — Optional auto-sorting into `Images`, `Videos`, `Documents`, and `Archives`, plus drag-out support directly from incoming cards.
- **Keyboard-First Desktop Tray** — Compact slate-obsidian tray launcher with live device filtering, quick actions, and full keyboard navigation.

---

## Footprint

Built natively per platform to stay silent in the background:

| Platform | Stack | Package Size | Idle Memory |
| --- | --- | --- | --- |
| **Windows** | Rust + Tauri v2 + native Win32 | `~2.6 MB` installer / `~7.4 MB` portable | `~5–8 MB` (`0` idle WebView2) |
| **Android** | Kotlin + Jetpack Compose + R8 | `~3.2 MB` signed APK | `~29 MB` PSS |
| **Linux** | Rust + GTK4 / libadwaita | `.AppImage`, `.deb`, `.rpm`, `.pkg.tar.zst` | Native GTK4 tray |

---

## Download & Install

Grab the latest signed binaries and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/vael01id/veladrop/releases/latest).

### Windows (10 / 11 x64)
- **Installer:** `Vela-Setup-<version>.exe`
- **Portable:** `Vela-Portable-<version>.exe`

### Android (Android 13+ / API 33+)
- Install `Vela-<version>-android.apk` (signed with APK Signature Scheme v2).
- Grant nearby devices / notification / overlay permissions when prompted to enable Drag-to-Portal and the Quick Beam edge handle.

### Linux (`x86_64` & `arm64`, Wayland + X11)
Prebuilt `.AppImage`, `.deb`, `.rpm`, and `.pkg.tar.zst` artifacts are published on every release.

```bash
# AppImage
chmod +x Vela-<version>-linux-x86_64.AppImage
./Vela-<version>-linux-x86_64.AppImage

# Arch Linux (manual package install)
sudo pacman -U veladrop-bin-<version>-1-x86_64.pkg.tar.zst
```

For APT, DNF, AUR, Flatpak, and Wayland/X11 flags (`--x11`, `--wayland`, `--background`), see [packaging/linux/PUBLISHING.md](packaging/linux/PUBLISHING.md).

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

- **Zero Cloud, Zero Telemetry** — All discovery, pairing, file transfers, and clipboard sync occur directly between your devices over LAN or your private Tailscale network.
- **Encrypted Transport** — Paired transfers run over HTTPS (TLS) with per-device self-signed certificate fingerprint pinning and exchanged shared secrets.
- **Explicit Guest Boundaries** — Unpaired access is disabled by default; `Everyone (10m)` automatically expires after 10 minutes and requires manual confirmation.

---

## Repository Structure

| Path | Description |
| --- | --- |
| `desktop-tauri/` | Active Windows desktop app (Pure Rust backend, Win32 native drag probe/BLE, React + TypeScript UI) |
| `android/` | Android app (Kotlin, Jetpack Compose, Foreground Service, NFC HCE, BLE proximity, Quick Beam overlay) |
| `linux/` | Native Linux app (Rust, GTK4 / libadwaita, Wayland + X11) |
| `packaging/` | Linux `.deb`, `.rpm`, Arch `PKGBUILD`, Flatpak manifests, and publishing docs |
| `shared/` | Shared protocol types and specs |
| `ROADMAP.md` | Completed milestones and planned features |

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
Requires JDK `17+` and Android SDK (`compileSdk 35`, `minSdk 33`).

```bash
cd android
./gradlew assembleRelease
```

### Linux (`linux/`)
Requires Rust (`stable`), GTK4 (`>= 4.12`), and libadwaita (`>= 1.5`) development headers.

```bash
cd linux
cargo build --release
```

---

## Roadmap

See [ROADMAP.md](ROADMAP.md) for upcoming milestones, including:
- **Milestone 4** — Motion graphics launch trailer (Remotion) and visual WebP/MP4 demos for this README.
- **Milestone 5** — Zero-router public offline guest auto-connect (`LocalOnlyHotspot` / `WiFiDirectAdvertisementPublisher` via NFC HCE & Wi-Fi QR).

---

## License

Licensed under the [GNU General Public License v3.0](LICENSE).
