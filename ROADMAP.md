# Vela — Public Release Roadmap

> Catatan rencana jangka menengah-panjang menuju rilis publik GitHub (100% universal non-root, P2P Windows + Android, lisensi GPL-3.0).

## Branding & Arsitektur
- **Nama app**: **Vela** (`veladrop`, `com.veladrop.desktop`, `com.veladrop.android`)
- Arsitektur bersih: monorepo P2P murni (`shared/`, `desktop-tauri/` Pure Rust Tauri v2 + native Win32/WinRT BLE + split Linux daemon/UI, `android/`, `packaging/`).

---

## Milestone 1 — Core UX, Visual Polish & Tailscale (Completed)
- [x] **Fix Auto-Dismiss Kartu PC**: hover authoritative dari main-process `pollCursorHitTest()` + progress bar auto-hide tipis + auto-dismiss setelah klik `Open`/`Show in Folder` + Celestial Perimeter Pill (`26px` centered di PC / `26dp` left-aligned di Android, swipe-up & 3.5s auto-minimize).
- [x] **Pair via IP / Tailscale & Seamless Auto-Reconnect**: input IP opsional (`100.x.y.z`), parallel port probe `GET /health` (`:3103` / `:3102`), simpan `tailscaleIp`, 1-tap AirDrop/HarmonyOS pair card, instant wake/network-change auto-reconnect, `/health` IP self-healing, fast-fail LAN (`850ms`) -> Tailscale (`5000ms`) fallback, reinstall ghost deduplication & strict `deviceId` check.
- [x] **Posisi Celestial Portal & Kartu**: lengkungan Celestial Dome menyatu ke tepi atas layar / bawah kamera; kartu incoming & pair duduk rapi di `top: 86px` tanpa menutupi kubah cahaya; calm 3-Beat Outgoing Completion Portal Swallow (`1100/320/460/420ms`) + seamless single-open small-file (`<= 8 MB`) portal polish.
- [x] **Volumetric Portal & Genie Funnel**: WebGL2 (PC) & AGSL (Android) *Volumetric Dome Bloom* (`u_ingest`), *Razor-Thin Silk Rim Sweep*, *Crisp Micro-Stardust Vortex* (`gl.POINTS` 26 motes), dan kartu thumbnail fisik S-curve Genie masuk/keluar portal.
- [x] **Auto-Sort Subfolder per Kategori**: pisah otomatis ke `Images` (termasuk Camera RAW), `Videos` (termasuk `.mts`/`.m2ts`/`.mxf`), `Audio`, `Documents`, `Archives`, `Apps`, `Others` (toggle `sortByCategory`, default ON; di PC ke `Downloads/Vela`; di Android media ke `Pictures/Vela` & `Movies/Vela`).
- [x] **Celestial Smoked Obsidian & Pearl Overhaul (PC & Android)**: overhaul penuh PC Control Panel (Dark Smoked Obsidian + Refined Moonstone Light) dan Android Main App, Share Sheet, Quick Beam Sheet, custom `CelestialSwitch`, dan `CelestialDialog`.

---

## Milestone 2 — Proximity Magic & Ecosystem Features (Completed)
- [x] **BLE Proximity Auto-Pair & Auto-Target (Universal PC + Android)**:
  - Paket BLE Legacy Manufacturer Data **18 byte** (`Company ID 0xFB01`, `Magic "VL"`, `Flags`, `6B SHA256(deviceId)`, `TxPower`, `4B Raw LAN IPv4`, `2B HttpPort`, `2B Nonce`) via WinRT `vela-win32.exe` (PC) + `BluetoothLeAdvertiser/Scanner` (Android).
  - State machine anti-false-trigger: EMA smoothing -> `APPROACHING` -> `PROXIMITY_LOCKED` (`>= -46 dBm` stabil `450ms` + ada gerakan mendekat) -> `COOLDOWN 60s` jika di-decline.
- [x] **NFC Touch-to-Share (< 4 cm)**:
  - **Android ↔ Android**: `HostApduService` (HCE, AID `F056454C4144524F50`) + `enableReaderMode()` -> tempel top-to-top -> 0-tap instant pair + transfer langsung.
  - **Android ↔ PC**: *Write NFC Tag for This PC* (`vela://pair?...`) untuk stiker NFC di sudut laptop/monitor.
- [x] **2-Way Text & Image Passive Clipboard Sync**: event-driven Win32 clipboard listener (PC) + focus/QS-tile/notification trampoline (Android) via `POST /beam/clipboard` & `POST /beam/clipboard-image` (`12 MB` cap, dual-hash echo guard).
- [x] **Wi-Fi Direct (`WifiP2pManager`)**: modul opsional crash-safe di Android untuk transfer HP ↔ HP tanpa router dengan fallback mulus ke LAN/Tailscale.
- [x] **Everyone for 10 Minutes (Guest Share)** ala AirDrop: toggle 10 menit dengan countdown, prompt Accept/Decline eksplisit, token ephemeral single-use terikat `transferId` (tidak pernah disimpan ke `paired.json`), transfer terenkripsi HTTPS cert pinning.
- [x] **Zero-Install Web Drop (`http://<ip>:3102/drop` + QR offline)**: QR Code offline pure-TS/Kotlin (zero CDN/API), UI Celestial Obsidian & Pearl inline, PIN 6-digit sesi sementara (15 menit), upload browser -> Celestial Portal + download file dari PC/HP.
- [x] **Instant Link Handoff, Whole Folder Drag, & Resumable Chunked Transfer**:
  - Deteksi URL `https://`/`http://` tunggal dengan tombol Pearl-Glass `Open Link` langsung di Celestial Liquid Island.
  - Drag folder utuh & struktur nested (`X-Vela-Rel-Path` + sanitasi path-traversal ketat + Scoped Storage `MediaStore.Downloads` di Android).
  - Transfer chunk resumable `4 MB` untuk file `> 25 MB` (`/beam/upload-status`, `/beam/upload-chunk`, verifikasi SHA-256 per chunk, auto-resume lintas disconnect & failover LAN ↔ Tailscale).

---

## Milestone 3 — Public GitHub v1.0 Hardening (Completed)
- [x] Rename resmi seluruh codebase, package ID (`com.veladrop.*`), wire headers (`X-Vela-*`), ikon, & tray ke **Vela** (`veladrop`).
- [x] Upgrade transport LAN/Tailscale ke **ECDSA P-256 self-signed TLS + strict certificate pinning** (`httpsPort = httpPort + 10`, SHA-256 leaf fingerprint, `/auth/cert` smooth upgrade, `426 Upgrade Required` guard, zero plaintext downgrade).
- [x] Packaging & GitHub Releases: GitHub Actions workflow (`release.yml`), installer Windows (`Vela-Setup-*.exe` NSIS + Portable) + signed Android APK + `SHA256SUMS.txt`.

---

## Milestone 3.5 — v2.0.0-rc1 Ultra-Slim Native Architecture (Completed)
- [x] **Pure Rust Tauri v2 Desktop (`desktop-tauri/`)**: Migrasi penuh runtime Windows dari Electron ke Rust + Tauri v2 (`axum`, `tokio-rustls`, `rcgen`, native Win32/WinRT BLE tanpa `vela-win32.exe` terpisah), 100% kompatibel `%APPDATA%\Vela\` & TLS cert pinning tanpa re-pairing, 100% visual/shader parity, lazy-destroy popover, idle WebGL2 context release, ukuran installer NSIS turun dari `84.45 MB` ke `~2.57 MB` (`-97%`).
- [x] **Android Ultra-Slim R8 & Zero-Compose Idle Catcher**: Aktivasi `isMinifyEnabled` + `isShrinkResources` dengan proguard keep rules lengkap (`app-release.apk` turun dari `41.32 MB` ke `3.18 MB`, `-92%`), Zero-Compose 18dp native idle drag catcher, LRU thumbnail cache terukur, dan unified OkHttp connection pool.
- [x] **CI/CD v2.0.0-rc1 Cutover**: GitHub Actions `release.yml` diperbarui ke Tauri v2 Rust + Android R8, resilient keystore fallback, auto-`--prerelease` untuk tag pre-release, dan `SHA256SUMS.txt`.

---

## Milestone 4 — Launch Video & Visual README (Next)
- [ ] **Motion Graphics Launch Trailer via AI Agent + Remotion** (React + WebGL/Canvas):
  - Gabungkan **screen recording asli** PC Windows & Android (60 FPS) ke dalam mockup device + kinetic typography + efek Celestial Portal supaya terlihat nyata dan flagship.
- [ ] **Visual README di GitHub (Anti-Polosan & Ringan)**:
  - Render klip **Animated WebP** (24-bit full color, auto-play loop tanpa banding warna GIF) + **60 FPS MP4** via `ffmpeg`.
  - Host via GitHub `user-attachments` agar repo git tetap ringan.
  - Hero demo *side-by-side* (HP drag masuk Celestial Portal -> detik itu juga kartu meluncur keluar di PC) + grid 3 mini-demo (BLE/Tailscale Pair, Drag-Out Card, Smart Category Folders).

---

## Milestone 5 — v2.1 Zero-Router Public Offline Guest Auto-Connect (Planned)
- [ ] **Zero-Router Public Offline Guest Auto-Connect**: Instant peer-to-peer Wi-Fi Direct / local hotspot handoff tanpa router publik menggunakan Android `WifiManager.startLocalOnlyHotspot()` dan Windows Rust `WiFiDirectAdvertisementPublisher` SoftAP dengan pertukaran SSID & password otomatis melalui NFC HCE dan Wi-Fi QR offline.

---

## Milestone 6: Optional Permanent Wireless ADB Auto-Connect (Completed)
- [x] **One-Time Wireless Debugging Pairing + Persistent Auto-Reconnect (Optional Power-User Add-on, Non-Root)**:
  - Pairing sekali via Android 11+ Wireless Debugging (`_adb-tls-pairing._tcp` / 6-digit pairing code atau QR) menggunakan RSA keypair persisten di PC sehingga HP menyimpan trust PC secara permanen di *Paired devices*.
  - Auto-discovery port acak `_adb-tls-connect._tcp.local` lewat mDNS daemon Rust di PC Vela (plus fallback endpoint Android NsdManager untuk Wi-Fi publik/router yang memblokir multicast) untuk otomatis `adb connect <ip>:<port>` begitu HP online di LAN, tanpa pernah ketik IP/port manual lagi.
  - Opsional auto-grant `WRITE_SECURE_SETTINGS` (non-root, sekali saat pair awal) agar Vela Android dapat menyalakan ulang `adb_wifi_enabled` otomatis pasca-reboot/reconnect Wi-Fi (dengan fallback 1-tap Quick Settings tile jika ROM membatasi).
  - Terintegrasi rapi di menu `Actions [Ctrl K]` PC Tray (`Connect Wireless ADB`, status indicator) dan disembunyikan default (opt-in di Settings) agar UX end-user tetap bersih.

---

## Milestone 7: Lightweight In-App Update Checker & 1-Click Updater (Completed)
- [x] **Zero-Telemetry Update Checker (Windows, Linux, Android)**:
  - Cek versi terbaru secara ringan ke `https://usevela.pages.dev/api/latest-release` (otomatis 1x/24 jam + tombol manual *Check for Updates* di Settings, dilengkapi toggle OFF untuk mode 100% offline).
  - Banner monochrome tipis di atas PC Tray Popover dan Android Home jika versi lebih baru tersedia (tidak mengganggu saat idle).
- [x] **1-Click Install Flow per Platform**:
  - **Windows**: dukung *Update & Restart* 1 klik (download `Vela-Setup-*.exe` dengan verifikasi `SHA256SUMS.txt` lalu jalankan installer dan keluar bersih).
  - **Android**: download signed APK terbaru langsung di app dengan verifikasi SHA-256 lalu buka installer sistem Android (`REQUEST_INSTALL_PACKAGES` opsional / JIT).
  - **Linux**: arahkan ke package manager (`apt`/`dnf`/AUR) atau download `.AppImage` terbaru.

---

## Milestone 8: Codebase Modularization Stage 2b & Rust Core Split (Planned)
- [ ] **Rust Core Split (`desktop-tauri/src-tauri/src/`)**: pecah `core.rs` dan `receiver.rs` menjadi sub-modul (`core/overlay.rs`, `core/transfer.rs`, `core/pairing.rs`, `core/clipboard.rs`) setelah koordinasi dengan maintainer Linux (`Rasyid2567`).
- [ ] **Android Stage 2b**: pecah `TopEdgeOverlayController.kt` dan `VelaApp.kt` menjadi helper fokus tanpa perubahan perilaku.
- [ ] **Distribusi Android Terpercaya**: publikasi ke **IzzyOnDroid / F-Droid** (gratis, GPL-3.0) dan/atau **Google Play Console** untuk menghilangkan peringatan Play Protect secara permanen.

---

## Milestone 9: Web Drop & QR v2.2 Upgrades (Completed)
- [x] **Browser Clipboard & Text Beam di `/drop`**: kotak kirim teks dan tautan langsung dari browser iPhone/Mac ke clipboard PC dan Android tanpa perlu menginstal aplikasi (`POST /drop/clipboard`, PIN-session auth, rate limit, batas 64 KB).
- [x] **Toggle QR `LAN | Tailscale`**: pilih cepat alamat QR lokal atau Tailscale langsung di bawah QR untuk perangkat tamu beda Wi-Fi.
- [x] **Download All (`.zip`) & Cancel Progress**: unduh banyak file sekaligus secara streaming zero-temp-file (`GET /drop/download-all`) dalam satu klik di halaman `/drop` beserta tombol batalkan real-time (`AbortController` & `XMLHttpRequest.abort()`).
- [x] **Branded Rounded QR**: render QR offline dengan modul membulat (Error Correction `Q`/`H`) dan ikon Obsidian Pearl V-Wing mini di tengah.
- [x] **Zero-Router Wi-Fi Auto-Join QR**: helper payload QR offline `WIFI:T:WPA;...` (escaping karakter khusus, `WPA`/`WEP`/`nopass`, hidden) siap pakai lintas Rust, TypeScript, dan Android untuk integrasi hotspot lokal Milestone 5.

---

## Milestone 9.5: Celestial Tactile SFX & Audio Polish (Completed)
- [x] **Procedural Organic/Glass SFX Pack (100% Original GPL-3.0, `~55 KB` total 5 cue)**:
  - Dibangkitkan secara deterministik via `scripts/generate_celestial_sfx.py` (pure Python 3 stdlib, bebas resiko lisensi/DMCA sample pack komersial, zero clipping, format 32 kHz mono 16-bit PCM WAV byte-identik di PC & Android): `portal_open` (`180 ms`, airy glass shimmer), `portal_swallow` (`260 ms`, soft magnetic whoosh + resonansi), `incoming_arrive` (`220 ms`, 2-note pearl chime halus), `cancel_dismiss` (`150 ms`, soft muted tap), dan `clipboard_tick` (`68 ms`, opt-in micro-tick).
  - Clipboard sync secara default senyap (`clipboardSoundEnabled = false`, dengan opsi toggle terpisah agar tidak berisik saat copy cepat berulang).
- [x] **Kontrol Volume, Toggle OFF & Zero-Idle Hygiene (PC & Android)**:
  - Toggle **`Portal Sounds` (ON/OFF)** + **Volume Slider (`0-100%`, default halus `40%`, kurva gain perseptual `p^1.6`)** + bunyi preview langsung saat slider digeser di Settings PC & Android.
  - Otomatis patuh mode **Silent / Vibrate / DND** Android (`RINGER_MODE_NORMAL`, `zen_mode == 0`) dan mixer audio OS di PC; tetap **`0 MB` RAM saat idle** (lazy Web Audio API dengan idle auto-close `12s` hanya saat Overlay/Settings aktif di PC, dan lazy `SoundPool` dengan auto-release `15s` di Android).

---

## Milestone 10: Vela v3.0 Continuity Suite (Completed, Target Major Release v3.0.0)
> Seluruh 6 fitur Continuity lintas Windows, Linux, dan Android di bawah ini dirancang tetap memegang DNA inti Vela: **0 MB overhead saat idle**, **100% lokal (zero cloud)**, dan **aman dari peringatan Play Protect**.

- [x] **1. Notification & OTP Mirroring + Quick Reply** (`0 MB` idle, `< 15 KB` overhead): mirror notifikasi HP (WA, Telegram, SMS/OTP) lewat `NotificationListenerService` + `RemoteInput` via socket TLS Vela -> tampil di kartu floating PC dengan 1-klik **Copy OTP** atau balas pesan langsung dari PC.
- [x] **2. Continuity Camera: Snap/Scan & Live Virtual Webcam HD** (`0 MB` idle, zero kernel driver EV/WHQL):
  - **Snap Photo & Document Scan-to-PC** (`< 30 KB`, zero driver/admin): trigger kamera bawaan HP (`ACTION_IMAGE_CAPTURE`, tanpa bloat library berat) dari PC Tray -> hasil foto/scan langsung masuk clipboard & `Save Folder` PC.
  - **Live Virtual Webcam 1080p60 (Video-Only)** (`~30-50 ms` via LAN TLS Vela): stream `Camera2` + hardware `MediaCodec` H.264 -> GPU decode PC (`DXVA2` / `VAAPI`) -> tampil sebagai webcam sistem (Zoom, Meet, Discord, OBS, Browser) lewat **`MFCreateVirtualCamera`** user-mode COM DLL (Windows 11, opsional 1x UAC register), fallback **DirectShow User-Mode Filter** (Windows 10), dan **`v4l2loopback`** (Linux), lengkap dengan toggle switch kamera, rotasi, torch, dan horizontal mirror tersinkronisasi.
- [x] **3. Continuity Sketch & Signature-to-PC** (`0 MB` idle, `< 10 KB`): kanvas tanda tangan / sketsa ringan di Android (`Compose Canvas`) -> export PNG transparan langsung ke clipboard PC.
- [x] **4. On-Demand Phone Mirroring & Full Control** (`0 MB` idle, 60fps `~25-45 ms`, tanpa bundle FFmpeg): stream layar Android hardware `MediaCodec` (H.264/H.265 via `VelaAdbAgent` dengan fallback otomatis `screenrecord`) -> decode GPU PC (WebCodecs `VideoDecoder`) pada window `#mirror` on-demand + kontrol penuh mouse/keyboard/scroll/nav + opsi matikan layar HP, berjalan bersih & bebas flag Play Protect lewat **Milestone 6 (Permanent Wireless ADB opt-in)**.
- [x] **5. Real-Time Browser Tab Handoff** (`0 MB` idle, `< 20 KB`): ekstensi browser opsional ringan MV3 (`browser-extension/`, Chrome/Edge/Firefox) + Android companion untuk menampilkan tab aktif sebagai 1 baris *"Continue on..."* di tray PC & Android Home tanpa perlu klik Share manual.
- [x] **6. Universal Control & Wireless Trackpad Remote (2-Way PC <-> HP/Tablet)** (`0 MB` idle):
  - **PC -> HP/Tablet**: geser kursor melewati tepi layar PC (kiri/kanan, opt-in) untuk langsung mengontrol & mengetik di HP/tablet di sebelahnya via Wireless ADB (`VelaAdbAgent` `InputManager` + proteksi sudut + emergency release `Ctrl+Esc`/`Win`).
  - **HP -> PC Wireless Trackpad, Keyboard & Media Remote** (`< 15 KB`, zero video stream): jadikan layar HP sebagai touchpad presisi (1-jari gerak, tap klik kiri, 2-jari scroll/klik kanan), keyboard nirkabel, dan kontrol media/volume/lock PC via Win32 `SendInput` / Linux input backend.
- *(Sidecar Extend Display di Windows sengaja dikecualikan dari target v3.0 karena membutuhkan Windows Virtual Display Driver bertanda tangan EV/WHQL.)*

---

## Milestone 11: Vela Remote Desktop (Completed, Merged into Major Release v3.0.0)
> Pengganti **Chrome Remote Desktop** yang 100% privat, tanpa akun Google, zero cloud relay wajib, dan tetap **`0 MB` idle** (pipeline GPU hanya menyala saat sesi remote aktif).

- [x] **GPU Capture & Hardware Stream (`0 MB` idle, zero FFmpeg)**:
  - **Windows**: capture GPU `DXGI Desktop Duplication` (multi-monitor + auto-recovery `DXGI_ERROR_ACCESS_LOST` / UAC) + konversi D3D11 Video Processor BGRA->NV12 + hardware encode **Windows Media Foundation H.264 MFT** (NVENC / AMF / QuickSync otomatis dengan fallback software `CLSID_CMSH264EncoderMFT`, low-latency, SPS/PPS selalu disisipkan di setiap IDR keyframe).
  - **Linux**: parity stub (`remote_desktop_linux.rs`) compile-clean untuk CI & daemon Linux.
  - **Android Viewer**: hardware **`MediaCodec`** decode langsung ke `SurfaceView` via stream full-duplex TLS 1.3 pinned `VLR1` (`1080p @ 60fps` di LAN, adaptive `720p @ 30fps` `2-3.5 Mbps` di Tailscale + pemilih kualitas `Auto / High / Saver` + auto `KFRM`).
- [x] **Kontrol PC Penuh dari Layar HP**: mode **Trackpad** (default: gerak relatif, tap klik kiri, 2-jari klik kanan/scroll, double-tap-hold drag) & **Direct Touch** (koordinat piksel langsung + long-press klik kanan), pinch-to-zoom & pan, floating monochrome dock collapsible, keyboard penuh + bar pintas (`Ctrl`, `Alt`, `Win`, `Esc`, `Tab`, `Del`, `Alt+Tab`, `Ctrl+C/V/Z`, `Win+D`), switcher multi-monitor, serta toggle privasi monitor best-effort yang otomatis menyala kembali saat disconnect.
- [x] **Akses Jarak Jauh Privat via LAN & Tailscale + Kunci Biometrik**:
  - Otomatis coba LAN dulu lalu fallback ke **Tailscale WireGuard** (`100.x.y.z`) saat HP memakai 4G/5G di luar rumah.
  - Wajib autentikasi biometrik / PIN perangkat (`BiometricPrompt` `BIOMETRIC_WEAK | DEVICE_CREDENTIAL` + fallback aman) di HP sebelum membuka sesi kontrol penuh ke PC, disertai banner indikator & tombol darurat **Disconnect 1-klik** di PC Overlay + Tray Popover.
