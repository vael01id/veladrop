# Vela — Public Release Roadmap

> Catatan rencana jangka menengah-panjang menuju rilis publik GitHub (100% universal non-root, P2P Windows + Android, lisensi GPL-3.0).

## Branding & Arsitektur
- **Nama app**: **Vela** (`veladrop`, `com.veladrop.desktop`, `com.veladrop.android`)
- Arsitektur bersih: monorepo P2P murni (`shared/`, `desktop/` + `native/VelaWin32.cs`, `android/`, `server/` opsional).

---

## Milestone 1 — Core UX, Visual Polish & Tailscale (Completed)
- [x] **Fix Auto-Dismiss Kartu PC**: hover authoritative dari main-process `pollCursorHitTest()` + progress bar auto-hide tipis + auto-dismiss setelah klik `Open`/`Show in Folder` + Celestial Perimeter Pill (`26px`/`26dp` left-aligned, swipe-up & 3.5s auto-minimize).
- [x] **Pair via IP / Tailscale & Seamless Auto-Reconnect**: input IP opsional (`100.x.y.z`), parallel port probe `GET /health` (`:3103` / `:3102`), simpan `tailscaleIp`, 1-tap AirDrop/HarmonyOS pair card, instant wake/network-change auto-reconnect, `/health` IP self-healing, fast-fail LAN (`850ms`) -> Tailscale (`5000ms`) fallback.
- [x] **Posisi Celestial Portal & Kartu**: lengkungan Celestial Dome menyatu ke tepi atas layar / bawah kamera; kartu incoming & pair duduk rapi di `top: 86px` tanpa menutupi kubah cahaya; calm 3-Beat Outgoing Completion Portal Swallow (`1100/320/460/420ms`).
- [x] **Volumetric Portal & Genie Funnel**: WebGL2 (PC) & AGSL (Android) *Volumetric Dome Bloom* (`u_ingest`), *Razor-Thin Silk Rim Sweep*, *Crisp Micro-Stardust Vortex* (`gl.POINTS` 26 motes), dan kartu thumbnail fisik S-curve Genie masuk/keluar portal.
- [x] **Auto-Sort Subfolder per Kategori**: pisah otomatis ke `Images` (termasuk Camera RAW), `Videos` (termasuk `.mts`/`.m2ts`/`.mxf`), `Audio`, `Documents`, `Archives`, `Apps`, `Others` (toggle `sortByCategory`, default ON; di PC ke `Downloads/Vela`; di Android media ke `Pictures/Vela` & `Movies/Vela`).

---

## Milestone 2 — Proximity Magic & Ecosystem Features (In Progress)
- [x] **BLE Proximity Auto-Pair & Auto-Target (Universal PC + Android)**:
  - Paket BLE Legacy Manufacturer Data **18 byte** (`Company ID 0xFB01`, `Magic "VL"`, `Flags`, `6B SHA256(deviceId)`, `TxPower`, `4B Raw LAN IPv4`, `2B HttpPort`, `2B Nonce`) via WinRT `vela-win32.exe` (PC) + `BluetoothLeAdvertiser/Scanner` (Android).
  - State machine anti-false-trigger: EMA smoothing -> `APPROACHING` -> `PROXIMITY_LOCKED` (`>= -46 dBm` stabil `450ms` + ada gerakan mendekat) -> `COOLDOWN 60s` jika di-decline.
- [x] **NFC Touch-to-Share (< 4 cm)**:
  - **Android ↔ Android**: `HostApduService` (HCE, AID `F056454C4144524F50`) + `enableReaderMode()` -> tempel top-to-top -> 0-tap instant pair + transfer langsung.
  - **Android ↔ PC**: *Write NFC Tag for This PC* (`vela://pair?...`) untuk stiker NFC di sudut laptop/monitor.
- [x] **2-Way Text & Image Passive Clipboard Sync**: event-driven Win32 clipboard listener (PC) + focus/QS-tile/notification trampoline (Android) via `POST /beam/clipboard` & `POST /beam/clipboard-image` (`12 MB` cap, dual-hash echo guard).
- [ ] **Wi-Fi Direct (`WifiP2pManager`)**: transfer HP ↔ HP kencang (40–100 MB/s) tanpa router/Wi-Fi.
- [ ] **Everyone for 10 Minutes (Guest Share)** ala AirDrop (kirim ke teman tanpa pair permanen).
- [ ] **Zero-Install Web Drop (`http://<ip>:3102/drop` + QR)**: kirim/terima ke iPhone, Mac, atau Linux lewat browser tanpa install app.
- [ ] **Bonus QoL**: Instant Link Handoff (auto-open URL), Drag Folder utuh, Resumable Chunked Transfer (video GB-an), NameDrop-style Contact/Social Card.

---

## Milestone 3 — Public GitHub v1.0 Hardening
- [x] Rename resmi seluruh codebase, package ID (`com.veladrop.*`), wire headers (`X-Vela-*`), ikon, & tray ke **Vela** (`veladrop`).
- [ ] Upgrade transport LAN ke **TLS self-signed + certificate pinning** saat pairing (enkripsi penuh di Wi-Fi publik).
- [ ] Packaging & GitHub Releases: installer Windows (`.exe` / NSIS) + signed Android APK + checksums.

---

## Milestone 4 — Launch Video & Visual README (Setelah Produk Sempurna)
- [ ] **Motion Graphics Launch Trailer via AI Agent + Remotion** (React + WebGL/Canvas):
  - Gabungkan **screen recording asli** PC Windows & Android (60 FPS) ke dalam mockup device + kinetic typography + efek Celestial Portal supaya terlihat nyata dan flagship.
- [ ] **Visual README di GitHub (Anti-Polosan & Ringan)**:
  - Render klip **Animated WebP** (24-bit full color, auto-play loop tanpa banding warna GIF) + **60 FPS MP4** via `ffmpeg`.
  - Host via GitHub `user-attachments` agar repo git tetap ringan.
  - Hero demo *side-by-side* (HP drag masuk Celestial Portal -> detik itu juga kartu meluncur keluar di PC) + grid 3 mini-demo (BLE/Tailscale Pair, Drag-Out Card, Smart Category Folders).
