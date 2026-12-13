<div align="center">
  <img src="assets/png/vela-icon-128.png" alt="Vela Icon" width="84" height="84" />
  <h1>Vela</h1>
  <p><strong>Local-first, zero-cloud P2P file bridge, Continuity Suite, and Remote Desktop for Windows, Android, and Linux.</strong></p>

  <p>
    <a href="https://github.com/vael01id/veladrop/releases/latest">
      <img src="https://img.shields.io/github/v/release/vael01id/veladrop?style=flat-square&color=1e2330&labelColor=14171e" alt="Latest Release" />
    </a>
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/license-GPL--3.0-1e2330?style=flat-square&labelColor=14171e" alt="License: GPL-3.0" />
    </a>
    <a href="#download--install">
      <img src="https://img.shields.io/badge/platforms-Windows%20%7C%20Android%208.0%2B%20%7C%20Linux-1e2330?style=flat-square&labelColor=14171e" alt="Platforms" />
    </a>
    <a href="CHANGELOG.md">
      <img src="https://img.shields.io/badge/changelog-v3.0.0-1e2330?style=flat-square&labelColor=14171e" alt="Changelog" />
    </a>
  </p>

  <p>
    <a href="#features">Features</a> &middot;
    <a href="#footprint">Footprint</a> &middot;
    <a href="#download--install">Download</a> &middot;
    <a href="#desktop-shortcuts">Shortcuts</a> &middot;
    <a href="#security--privacy">Security</a> &middot;
    <a href="#build-from-source">Build</a> &middot;
    <a href="CHANGELOG.md">Changelog</a>
  </p>
</div>

---

Vela connects your PC and Android phone directly over local Wi-Fi or Tailscale. No accounts, no cloud relays, no root access, and no heavy background runtime.

## Features

### File, Folder & Clipboard Bridge

| Capability | Details |
| --- | --- |
| **Celestial Drag-to-Portal** | Drag files or folders to the top edge of your screen on Windows, Android, or Linux (Wayland/Hyprland) to drop straight onto a paired device. |
| **Quick Beam & Direct Share** | Pull the Android edge pill in any app to browse albums, multi-select media into a drag stack, pick files/folders, or send in 1 tap from Android Direct Share. |
| **Two-Way Clipboard & Text Beam** | Sync copied text and images automatically across devices, push manually with a hotkey, or highlight text on Android and tap **Vela** (`PROCESS_TEXT`). |
| **Flexible Pairing & Web Drop** | Automatic LAN discovery, BLE proximity, Android NFC HCE tap-to-pair, manual IP/Tailscale pairing, `Everyone (10m)` guest mode, and **Web Drop QR** for browser-only transfers with live sync and ZIP download. |
| **Smart Incoming Organization** | Optional auto-sorting into `Images`, `Videos`, `Documents`, and `Archives`, live custom **Save Folder** selection, and drag-out support directly from incoming cards. |

### Vela v3.0 Continuity Suite (`0 MB` Idle, 100% Local)

| Feature | What It Does |
| --- | --- |
| **Remote Desktop (PC -> Phone)** | Stream your PC screen to Android over encrypted TLS with hardware H.264 (DXGI + Media Foundation), live PC cursor, Direct Touch & Trackpad modes, 8x free-pan zoom, live IME keyboard dock, and biometric lock. |
| **Live Virtual Webcam HD** | Use your phone's rear or front camera as a native system webcam (`MFCreateVirtualCamera` on Windows 11, DirectShow on Windows 10, `v4l2loopback` + VAAPI on Linux) with synced mirror, rotation, camera flip, and torch controls. |
| **On-Demand Phone Mirroring** | Mirror and control your Android screen inside a frameless cinema window on PC over Wireless ADB (`MediaCodec` H.264/H.265 -> WebCodecs GPU decode, zero FFmpeg bundle) with physical screen-off support. |
| **2-Way Universal Control** | Glide your PC cursor past the left or right monitor edge to control and type on your paired phone via native `/dev/uhid` (opt-in, `Ctrl+Esc` / `Win` instant return). |
| **Trackpad, Keyboard & Media Remote** | Turn your Android phone into a low-latency wireless touchpad, keyboard, and media controller for your PC. |
| **Notifications, OTP & Quick Reply** | Mirror Android notifications to floating PC cards with 1-click **Copy OTP** and inline replies via `NotificationListenerService` + `RemoteInput`. |
| **Continuity Camera & Sketch** | Trigger phone Snap Photo, Document Scan, or a transparent-PNG Sketch/Signature canvas straight into your PC clipboard. |
| **Browser Tab Handoff** | Optional MV3 extension (`browser-extension/`) + Android strip for 1-tap *"Continue on..."* tab handoff. |
| **Permanent Wireless ADB (Opt-In)** | One-time Android 11+ Wireless Debugging QR/6-digit pairing with pure-Rust mDNS + Android `NsdManager` auto-discovery and auto-reconnect. |

---

## Footprint

Built natively per platform so idle pipelines stay unloaded until you trigger them:

| Platform | Stack | Package Size | Idle Memory |
| --- | --- | --- | --- |
| **Windows** | Rust + Tauri v2 + native Win32 | `~2.6 MB` installer / `~7.4 MB` portable | `~5-8 MB` (`0` idle WebView2) |
| **Android** | Kotlin + Jetpack Compose + R8 | `~3.5 MB` signed APK | `~29 MB` PSS |
| **Linux** | Rust daemon + Tauri v2 (on-demand WebKitGTK) | `~3.2-4.8 MB` (`.AppImage`, `.deb`, `.rpm`, `.pkg.tar.zst`) | `~4.3 MB` PSS / `~5.2 MB` RSS (`0` idle WebKitGTK) |

---

## Download & Install

Grab the latest signed binaries and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/vael01id/veladrop/releases/latest).

### Windows (`10 / 11 x64`)
- **Installer:** `Vela-Setup-<version>.exe`
- **Portable:** `Vela-Portable-<version>.exe`

### Android (`Android 8.0+ / API 26+`)
- Install `Vela-<version>-android.apk` (signed with APK Signature Scheme v2).
- Full AGSL portal shaders run on Android 13+, with a smooth 60 FPS Canvas fallback on Android 8.0-12.
- Optional permissions (Quick Beam media gallery, BLE proximity, notifications, Wireless Debugging, overlay) are requested only when you enable those features.

### Linux (`x86_64` & `arm64`, Wayland + X11)

One-line GPG-verified repository installers (auto-updates via your distro package manager):

```bash
# Debian / Ubuntu (APT)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/apt.sh | bash

# Fedora / RHEL (DNF)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/rpm.sh | bash

# Arch Linux (Pacman)
curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/arch.sh | bash
```

<details>
<summary>AppImage, Manual Arch Package &amp; Manual GPG Setup</summary>

```bash
# AppImage
chmod +x Vela-<version>-linux-x86_64.AppImage
./Vela-<version>-linux-x86_64.AppImage

# Arch Linux (manual GPG key + /etc/pacman.conf)
curl -fsSL https://usevela.pages.dev/linux/veladrop.asc -o veladrop.asc
gpg --with-colons --import-options show-only --import veladrop.asc \
  | awk -F: '$1=="fpr" && $10=="10135DB148B06CB7379941480D86D8BDD53DF8B4" {found=1} END{exit !found}' \
  && sudo pacman-key --add veladrop.asc \
  && sudo pacman-key --lsign-key 10135DB148B06CB7379941480D86D8BDD53DF8B4
rm -f veladrop.asc
# Add to /etc/pacman.conf:
#   [veladrop]
#   SigLevel = Required
#   Server = https://usevela.pages.dev/linux/$arch
sudo pacman -Syu veladrop-bin

# Arch Linux (manual local package install)
sudo pacman -U veladrop-bin-<version>-1-x86_64.pkg.tar.zst
```

For APT, DNF, AUR, Flatpak, and Linux CLI flags (`--background`, `--toggle-popover`, `--toggle-portal`, `--quit`), see [packaging/linux/PUBLISHING.md](packaging/linux/PUBLISHING.md).

</details>

---

## Desktop Shortcuts

| Shortcut | Action |
| --- | --- |
| `Up` / `Down` | Move selection across devices and quick actions |
| `Enter` | Send files to selected device, pair nearby device, or run action |
| `Ctrl + Shift + B` | Toggle Celestial Portal overlay |
| `Ctrl + Shift + V` | Send current clipboard to selected device |
| `Ctrl + D` | Open Downloads folder |
| `Ctrl + K` | Open contextual Actions menu |
| `Ctrl + ,` | Open Settings |
| `Esc` | Close sub-view or hide tray |

---

## Security & Privacy

- **Zero Cloud, Zero Telemetry**: Discovery, pairing, file transfers, clipboard sync, webcam streaming, phone mirroring, and remote desktop run strictly over your LAN or private Tailscale network.
- **Pinned TLS Transport**: Paired sessions use HTTPS/TLS with per-device self-signed certificate fingerprint pinning and exchanged shared secrets.
- **Explicit Guest & Session Boundaries**: Unpaired access is off by default; `Everyone (10m)` auto-expires after 10 minutes; Remote Desktop supports Android biometric lock and displays a persistent PC disconnect banner while active.
- **SHA-256 Verified Updates**: Optional in-app update checks verify release binary hashes against `SHA256SUMS.txt` and can be turned off for 100% offline use.

---

## Repository Structure

| Path | Description |
| --- | --- |
| [`desktop-tauri/`](desktop-tauri/) | Active Windows & Linux desktop app (Rust backend + headless Linux daemon + on-demand Tauri v2 React/TS UI) |
| [`android/`](android/) | Android app (Kotlin, Jetpack Compose, Foreground Service, NFC HCE, BLE, Quick Beam, Continuity Suite, Remote Desktop & ADB Agent) |
| [`browser-extension/`](browser-extension/) | Optional lightweight MV3 browser extension (Chrome/Edge/Firefox) for real-time tab handoff |
| [`packaging/`](packaging/) | Linux `.deb`, `.rpm`, Arch `PKGBUILD`, Flatpak manifests, and repo publishing scripts |
| [`shared/`](shared/) | Shared protocol types and specs |
| [`linux/`](linux/) | Legacy standalone GTK4 / libadwaita Linux client |

---

## Build from Source

<details>
<summary>Windows (desktop-tauri/)</summary>

Requires Rust (`stable`), Node.js `20+`, and Windows WebView2 Runtime.

```bash
cd desktop-tauri
npm install
npm run tauri:build
```

</details>

<details>
<summary>Android (android/)</summary>

Requires JDK `17+` and Android SDK (`compileSdk 35`, `minSdk 26`).

```bash
cd android
./gradlew assembleRelease
```

</details>

<details>
<summary>Linux (desktop-tauri/)</summary>

Requires Rust (`stable`), Node.js `20+`, and GTK3 / WebKitGTK 4.1 / gtk-layer-shell / D-Bus development headers.

```bash
cd desktop-tauri
npm ci
npm run build
cd src-tauri
cargo build --release --no-default-features --features linux-daemon --bin veladrop
cargo build --release --features linux-ui,custom-protocol --bin veladrop-ui
```

</details>

---

## License

Licensed under the [GNU General Public License v3.0](LICENSE). See [CHANGELOG.md](CHANGELOG.md) for full release history and [SECURITY.md](SECURITY.md) for vulnerability reporting.
