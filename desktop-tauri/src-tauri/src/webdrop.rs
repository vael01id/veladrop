use crate::mime::guess_mime;
use crate::protocol::{now_ms, WebDropSessionSnapshot, WebDropSharedFile, WEB_DROP_DURATION_MS};
use crate::tls::safe_compare_str;
use bytes::Bytes;
use futures_util::Stream;
use qrcode::{Color, EcLevel, QrCode};
use rand::{Rng, RngCore};
use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::fs;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::{Arc, RwLock};
use std::task::{Context, Poll};
use tokio::io::AsyncReadExt;
use tokio::sync::mpsc;

pub const WEB_DROP_CLIPBOARD_RATE_LIMIT_PER_MIN: usize = 20;
const ZIP_STREAM_CHUNK_BYTES: usize = 64 * 1024;

#[derive(Debug, Clone)]
pub struct InternalSharedFile {
    pub id: String,
    pub name: String,
    pub file_path: PathBuf,
    pub size_bytes: u64,
    pub mime: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PinVerifyError {
    Inactive,
    RateLimited,
    InvalidPin,
}

struct WebDropInner {
    active: bool,
    pin: String,
    session_token: String,
    expires_at: Option<u64>,
    shared_files: HashMap<String, InternalSharedFile>,
    failed_attempts: HashMap<String, Vec<u64>>,
    clipboard_attempts: HashMap<String, Vec<u64>>,
}

pub struct WebDropManager {
    inner: RwLock<WebDropInner>,
    on_changed: Arc<dyn Fn() + Send + Sync>,
}

impl WebDropManager {
    pub fn new(on_changed: impl Fn() + Send + Sync + 'static) -> Self {
        Self {
            inner: RwLock::new(WebDropInner {
                active: false,
                pin: String::new(),
                session_token: String::new(),
                expires_at: None,
                shared_files: HashMap::new(),
                failed_attempts: HashMap::new(),
                clipboard_attempts: HashMap::new(),
            }),
            on_changed: Arc::new(on_changed),
        }
    }

    pub fn is_active(&self) -> bool {
        let expired = {
            let g = self.inner.read().unwrap();
            if !g.active {
                return false;
            }
            g.expires_at.map(|exp| now_ms() >= exp).unwrap_or(false)
        };
        if expired {
            self.stop();
            return false;
        }
        true
    }

    pub fn start(&self, duration_ms: u64) {
        let dur = if duration_ms == 0 {
            WEB_DROP_DURATION_MS
        } else {
            duration_ms
        };
        let pin = format!("{:06}", rand::thread_rng().gen_range(100_000..1_000_000));
        let mut tok_bytes = [0u8; 32];
        rand::thread_rng().fill_bytes(&mut tok_bytes);
        let session_token = hex::encode(tok_bytes);
        let expires_at = now_ms().saturating_add(dur);

        {
            let mut g = self.inner.write().unwrap();
            g.active = true;
            g.pin = pin;
            g.session_token = session_token;
            g.expires_at = Some(expires_at);
            g.failed_attempts.clear();
            g.clipboard_attempts.clear();
        }
        (self.on_changed)();
    }

    pub fn stop(&self) {
        let was_active = {
            let mut g = self.inner.write().unwrap();
            let was = g.active;
            g.active = false;
            g.pin.clear();
            g.session_token.clear();
            g.expires_at = None;
            g.shared_files.clear();
            g.failed_attempts.clear();
            g.clipboard_attempts.clear();
            was
        };
        if was_active {
            (self.on_changed)();
        }
    }

    pub fn verify_pin(&self, provided_pin: &str, remote_ip: &str) -> Result<String, PinVerifyError> {
        if !self.is_active() {
            return Err(PinVerifyError::Inactive);
        }
        let now = now_ms();
        let key = if remote_ip.is_empty() {
            "unknown".to_string()
        } else {
            remote_ip.to_string()
        };

        let mut g = self.inner.write().unwrap();
        let recent = g.failed_attempts.entry(key.clone()).or_default();
        recent.retain(|&ts| now.saturating_sub(ts) < 60_000);
        if recent.len() >= 10 {
            return Err(PinVerifyError::RateLimited);
        }

        let clean_pin: String = provided_pin.chars().filter(|c| c.is_ascii_digit()).collect();
        if safe_compare_str(&clean_pin, &g.pin) {
            g.failed_attempts.remove(&key);
            return Ok(g.session_token.clone());
        }
        g.failed_attempts.entry(key).or_default().push(now);
        Err(PinVerifyError::InvalidPin)
    }

    pub fn verify_token(&self, token: &str) -> bool {
        if !self.is_active() {
            return false;
        }
        let g = self.inner.read().unwrap();
        !g.session_token.is_empty() && safe_compare_str(token.trim(), &g.session_token)
    }

    pub fn check_clipboard_rate_limit(&self, remote_ip: &str) -> bool {
        let now = now_ms();
        let key = if remote_ip.trim().is_empty() {
            "unknown".to_string()
        } else {
            remote_ip.trim().to_string()
        };
        let mut g = self.inner.write().unwrap();
        let recent = g.clipboard_attempts.entry(key).or_default();
        recent.retain(|&ts| now.saturating_sub(ts) < 60_000);
        if recent.len() >= WEB_DROP_CLIPBOARD_RATE_LIMIT_PER_MIN {
            return false;
        }
        recent.push(now);
        true
    }

    pub fn add_shared_files(&self, file_paths: &[String]) -> Vec<WebDropSharedFile> {
        if !self.is_active() {
            self.start(WEB_DROP_DURATION_MS);
        }
        let mut added = Vec::new();
        {
            let mut g = self.inner.write().unwrap();
            for fp in file_paths {
                let path = PathBuf::from(fp);
                let Ok(meta) = fs::metadata(&path) else {
                    continue;
                };
                if !meta.is_file() {
                    continue;
                }
                let name = path
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("file")
                    .to_string();
                let mut id_bytes = [0u8; 8];
                rand::thread_rng().fill_bytes(&mut id_bytes);
                let id = hex::encode(id_bytes);
                let mime = guess_mime(&name).to_string();
                let rec = InternalSharedFile {
                    id: id.clone(),
                    name: name.clone(),
                    file_path: path,
                    size_bytes: meta.len(),
                    mime: mime.clone(),
                };
                g.shared_files.insert(id.clone(), rec);
                added.push(WebDropSharedFile {
                    id,
                    name,
                    size_bytes: meta.len(),
                    mime,
                });
            }
        }
        if !added.is_empty() {
            (self.on_changed)();
        }
        added
    }

    pub fn remove_shared_file(&self, id: &str) -> bool {
        let removed = {
            let mut g = self.inner.write().unwrap();
            g.shared_files.remove(id).is_some()
        };
        if removed {
            (self.on_changed)();
        }
        removed
    }

    pub fn list_shared_files(&self) -> Vec<WebDropSharedFile> {
        if !self.is_active() {
            return Vec::new();
        }
        let mut g = self.inner.write().unwrap();
        g.shared_files.retain(|_, rec| rec.file_path.exists());
        g.shared_files
            .values()
            .map(|r| WebDropSharedFile {
                id: r.id.clone(),
                name: r.name.clone(),
                size_bytes: r.size_bytes,
                mime: r.mime.clone(),
            })
            .collect()
    }

    pub fn get_shared_file(&self, id: &str) -> Option<InternalSharedFile> {
        if !self.is_active() {
            return None;
        }
        let g = self.inner.read().unwrap();
        let rec = g.shared_files.get(id)?;
        if !rec.file_path.exists() {
            return None;
        }
        Some(rec.clone())
    }

    pub fn list_shared_files_internal(&self) -> Vec<InternalSharedFile> {
        if !self.is_active() {
            return Vec::new();
        }
        let mut g = self.inner.write().unwrap();
        g.shared_files.retain(|_, rec| rec.file_path.exists());
        let mut files: Vec<InternalSharedFile> = g.shared_files.values().cloned().collect();
        files.sort_by(|a, b| {
            a.name
                .to_ascii_lowercase()
                .cmp(&b.name.to_ascii_lowercase())
                .then_with(|| a.id.cmp(&b.id))
        });
        files
    }

    pub fn get_snapshot(&self, host_ip: &str, http_port: u16) -> WebDropSessionSnapshot {
        self.get_snapshot_with_tailscale(host_ip, None, http_port)
    }

    pub fn get_snapshot_with_tailscale(
        &self,
        host_ip: &str,
        tailscale_ip: Option<&str>,
        http_port: u16,
    ) -> WebDropSessionSnapshot {
        if !self.is_active() {
            return WebDropSessionSnapshot::default();
        }
        let (pin, expires_at) = {
            let g = self.inner.read().unwrap();
            (g.pin.clone(), g.expires_at)
        };
        let clean_host = if host_ip.trim().is_empty() {
            "127.0.0.1"
        } else {
            host_ip.trim()
        };
        let url = format!("http://{clean_host}:{http_port}/drop?pin={pin}");
        let qr_svg = generate_qr_svg(&url).unwrap_or_default();
        let (tailscale_url, tailscale_qr_svg) = match tailscale_ip.map(str::trim).filter(|s| !s.is_empty()) {
            Some(ts_ip) => {
                let ts_url = format!("http://{ts_ip}:{http_port}/drop?pin={pin}");
                let ts_qr = generate_qr_svg(&ts_url).ok();
                (Some(ts_url), ts_qr)
            }
            None => (None, None),
        };
        let shared_files = self.list_shared_files();
        WebDropSessionSnapshot {
            active: true,
            url,
            pin,
            qr_svg,
            tailscale_url,
            tailscale_qr_svg,
            expires_at,
            shared_files,
        }
    }
}

const fn make_crc32_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut i = 0usize;
    while i < 256 {
        let mut crc = i as u32;
        let mut bit = 0usize;
        while bit < 8 {
            if (crc & 1) != 0 {
                crc = (crc >> 1) ^ 0xEDB8_8320;
            } else {
                crc >>= 1;
            }
            bit += 1;
        }
        table[i] = crc;
        i += 1;
    }
    table
}

const CRC32_TABLE: [u32; 256] = make_crc32_table();

#[derive(Debug, Clone, Copy)]
pub struct Crc32 {
    state: u32,
}

impl Default for Crc32 {
    fn default() -> Self {
        Self::new()
    }
}

impl Crc32 {
    pub fn new() -> Self {
        Self { state: 0xFFFF_FFFF }
    }

    pub fn update(&mut self, data: &[u8]) {
        let mut crc = self.state;
        for &b in data {
            let idx = ((crc ^ (b as u32)) & 0xFF) as usize;
            crc = (crc >> 8) ^ CRC32_TABLE[idx];
        }
        self.state = crc;
    }

    pub fn finalize(self) -> u32 {
        self.state ^ 0xFFFF_FFFF
    }
}

pub fn crc32_bytes(data: &[u8]) -> u32 {
    let mut c = Crc32::new();
    c.update(data);
    c.finalize()
}

#[derive(Debug, Clone)]
pub struct ZipSourceFile {
    pub name: String,
    pub file_path: PathBuf,
}

/// Sanitizes a filename for a flat ZIP archive and deduplicates collisions (`name (2).ext`).
pub fn sanitize_zip_entry_name(raw: &str, used_lower: &mut HashSet<String>) -> String {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or("file");
    let cleaned: String = leaf
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*')
                || (c as u32) < 0x20
            {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_end_matches(['.', ' ']);
    let base = if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        "file".to_string()
    } else {
        trimmed.chars().take(180).collect()
    };

    if used_lower.insert(base.to_ascii_lowercase()) {
        return base;
    }

    let p = Path::new(&base);
    let stem = p
        .file_stem()
        .and_then(|s| s.to_str())
        .filter(|s| !s.is_empty())
        .unwrap_or("file");
    let ext = p
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| format!(".{e}"))
        .unwrap_or_default();

    for idx in 2..100_000usize {
        let candidate = format!("{stem} ({idx}){ext}");
        if used_lower.insert(candidate.to_ascii_lowercase()) {
            return candidate;
        }
    }
    let fallback = format!("{stem}-{}{ext}", now_ms());
    used_lower.insert(fallback.to_ascii_lowercase());
    fallback
}

/// Estimates the exact STORE ZIP byte length for progress display without creating any temp file.
pub fn estimate_zip_total_bytes(entries: &[ZipSourceFile]) -> u64 {
    let mut used = HashSet::new();
    let mut total: u64 = 22; // EOCD
    for entry in entries {
        let Ok(meta) = fs::metadata(&entry.file_path) else {
            continue;
        };
        if !meta.is_file() {
            continue;
        }
        let name = sanitize_zip_entry_name(&entry.name, &mut used);
        let name_len = name.len() as u64;
        // Local header (30 + name) + data + data descriptor (16) + central dir header (46 + name)
        total = total
            .saturating_add(30 + name_len)
            .saturating_add(meta.len())
            .saturating_add(16)
            .saturating_add(46 + name_len);
    }
    total
}

pub struct MpscByteStream {
    rx: mpsc::Receiver<Result<Bytes, std::io::Error>>,
}

impl Stream for MpscByteStream {
    type Item = Result<Bytes, std::io::Error>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        self.rx.poll_recv(cx)
    }
}

struct ZipCdEntry {
    name_bytes: Vec<u8>,
    crc32: u32,
    size: u32,
    local_header_offset: u32,
}

/// Streams a valid STORE (method 0, flags `0x0808` UTF-8 + Data Descriptor) ZIP archive
/// in 64 KB chunks with zero temp disk files and ~64 KB active buffer RAM.
pub fn stream_zip_entries(entries: Vec<ZipSourceFile>) -> MpscByteStream {
    let (tx, rx) = mpsc::channel::<Result<Bytes, std::io::Error>>(4);

    tokio::spawn(async move {
        let mut used_names = HashSet::new();
        let mut cd_entries: Vec<ZipCdEntry> = Vec::with_capacity(entries.len());
        let mut offset: u64 = 0;
        let mut chunk_buf = vec![0u8; ZIP_STREAM_CHUNK_BYTES];

        for entry in entries {
            let Ok(mut file) = tokio::fs::File::open(&entry.file_path).await else {
                continue;
            };
            let entry_name = sanitize_zip_entry_name(&entry.name, &mut used_names);
            let name_bytes = entry_name.into_bytes();
            let Ok(name_len_u16) = u16::try_from(name_bytes.len()) else {
                continue;
            };
            let Ok(local_header_offset) = u32::try_from(offset) else {
                break;
            };

            // Local File Header (30 bytes + filename)
            let mut lfh = Vec::with_capacity(30 + name_bytes.len());
            lfh.extend_from_slice(&0x0403_4b50u32.to_le_bytes()); // signature
            lfh.extend_from_slice(&20u16.to_le_bytes()); // version needed 2.0
            lfh.extend_from_slice(&0x0808u16.to_le_bytes()); // flags: bit 3 (data descriptor) + bit 11 (UTF-8)
            lfh.extend_from_slice(&0u16.to_le_bytes()); // method: STORE (0)
            lfh.extend_from_slice(&0u16.to_le_bytes()); // DOS mod time
            lfh.extend_from_slice(&0x0021u16.to_le_bytes()); // DOS mod date (1980-01-01)
            lfh.extend_from_slice(&0u32.to_le_bytes()); // CRC-32 (deferred to data descriptor)
            lfh.extend_from_slice(&0u32.to_le_bytes()); // compressed size (deferred)
            lfh.extend_from_slice(&0u32.to_le_bytes()); // uncompressed size (deferred)
            lfh.extend_from_slice(&name_len_u16.to_le_bytes());
            lfh.extend_from_slice(&0u16.to_le_bytes()); // extra field length
            lfh.extend_from_slice(&name_bytes);

            offset = offset.saturating_add(lfh.len() as u64);
            if tx.send(Ok(Bytes::from(lfh))).await.is_err() {
                return;
            }

            let mut crc = Crc32::new();
            let mut entry_size: u64 = 0;
            loop {
                match file.read(&mut chunk_buf).await {
                    Ok(0) => break,
                    Ok(n) => {
                        let slice = &chunk_buf[..n];
                        crc.update(slice);
                        entry_size = entry_size.saturating_add(n as u64);
                        offset = offset.saturating_add(n as u64);
                        if tx.send(Ok(Bytes::copy_from_slice(slice))).await.is_err() {
                            return;
                        }
                    }
                    Err(e) => {
                        let _ = tx.send(Err(e)).await;
                        return;
                    }
                }
            }

            let final_crc = crc.finalize();
            let size_u32 = u32::try_from(entry_size).unwrap_or(u32::MAX);

            // Data Descriptor (16 bytes)
            let mut dd = Vec::with_capacity(16);
            dd.extend_from_slice(&0x0807_4b50u32.to_le_bytes()); // signature
            dd.extend_from_slice(&final_crc.to_le_bytes());
            dd.extend_from_slice(&size_u32.to_le_bytes());
            dd.extend_from_slice(&size_u32.to_le_bytes());

            offset = offset.saturating_add(dd.len() as u64);
            if tx.send(Ok(Bytes::from(dd))).await.is_err() {
                return;
            }

            cd_entries.push(ZipCdEntry {
                name_bytes,
                crc32: final_crc,
                size: size_u32,
                local_header_offset,
            });
        }

        // Central Directory Headers + EOCD
        let cd_offset = u32::try_from(offset).unwrap_or(u32::MAX);
        let mut trailer = Vec::with_capacity(cd_entries.len() * 64 + 22);
        for item in &cd_entries {
            let name_len = item.name_bytes.len() as u16;
            trailer.extend_from_slice(&0x0201_4b50u32.to_le_bytes()); // central dir signature
            trailer.extend_from_slice(&20u16.to_le_bytes()); // version made by
            trailer.extend_from_slice(&20u16.to_le_bytes()); // version needed
            trailer.extend_from_slice(&0x0808u16.to_le_bytes()); // flags: UTF-8 + Data Descriptor
            trailer.extend_from_slice(&0u16.to_le_bytes()); // method: STORE
            trailer.extend_from_slice(&0u16.to_le_bytes()); // DOS time
            trailer.extend_from_slice(&0x0021u16.to_le_bytes()); // DOS date
            trailer.extend_from_slice(&item.crc32.to_le_bytes());
            trailer.extend_from_slice(&item.size.to_le_bytes());
            trailer.extend_from_slice(&item.size.to_le_bytes());
            trailer.extend_from_slice(&name_len.to_le_bytes());
            trailer.extend_from_slice(&0u16.to_le_bytes()); // extra len
            trailer.extend_from_slice(&0u16.to_le_bytes()); // comment len
            trailer.extend_from_slice(&0u16.to_le_bytes()); // disk number start
            trailer.extend_from_slice(&0u16.to_le_bytes()); // internal attrs
            trailer.extend_from_slice(&0u32.to_le_bytes()); // external attrs
            trailer.extend_from_slice(&item.local_header_offset.to_le_bytes());
            trailer.extend_from_slice(&item.name_bytes);
        }
        let cd_size = u32::try_from(trailer.len()).unwrap_or(u32::MAX);
        let entry_count = u16::try_from(cd_entries.len()).unwrap_or(u16::MAX);

        // End of Central Directory Record (22 bytes)
        trailer.extend_from_slice(&0x0605_4b50u32.to_le_bytes()); // EOCD signature
        trailer.extend_from_slice(&0u16.to_le_bytes()); // disk number
        trailer.extend_from_slice(&0u16.to_le_bytes()); // cd start disk
        trailer.extend_from_slice(&entry_count.to_le_bytes());
        trailer.extend_from_slice(&entry_count.to_le_bytes());
        trailer.extend_from_slice(&cd_size.to_le_bytes());
        trailer.extend_from_slice(&cd_offset.to_le_bytes());
        trailer.extend_from_slice(&0u16.to_le_bytes()); // comment len

        let _ = tx.send(Ok(Bytes::from(trailer))).await;
    });

    MpscByteStream { rx }
}

fn escape_wifi_field(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        if matches!(ch, '\\' | ';' | ',' | ':' | '"') {
            out.push('\\');
        }
        out.push(ch);
    }
    out
}

/// Formats a standard Wi-Fi QR payload (`WIFI:T:WPA;S:...;P:...;;`) with proper
/// backslash escaping for `\`, `;`, `,`, `:`, and `"`.
pub fn format_wifi_qr_payload(
    ssid: &str,
    password: Option<&str>,
    security: &str,
    hidden: bool,
) -> String {
    let sec_clean = security.trim().to_ascii_uppercase();
    let pass = password.unwrap_or("");
    let effective_sec = if sec_clean == "NOPASS"
        || sec_clean == "NONE"
        || sec_clean == "OPEN"
        || (pass.is_empty() && sec_clean.is_empty())
    {
        "nopass"
    } else if sec_clean == "WEP" {
        "WEP"
    } else {
        "WPA"
    };

    let esc_ssid = escape_wifi_field(ssid);
    let mut out = format!("WIFI:T:{effective_sec};S:{esc_ssid};");
    if effective_sec != "nopass" && !pass.is_empty() {
        out.push_str("P:");
        out.push_str(&escape_wifi_field(pass));
        out.push(';');
    }
    if hidden {
        out.push_str("H:true;");
    }
    out.push(';');
    out
}

fn is_in_finder_pattern(r: usize, c: usize, n: usize) -> bool {
    (r < 7 && c < 7) || (r < 7 && c + 7 >= n) || (r + 7 >= n && c < 7)
}

/// Renders a Branded Rounded QR SVG using Error Correction Level Q, rounded data modules,
/// rounded finder patterns, and a centered Obsidian Pearl V-Wing badge (<= 18% QR width).
pub fn generate_qr_svg(text: &str) -> Result<String, String> {
    let code = QrCode::with_error_correction_level(text.as_bytes(), EcLevel::Q)
        .map_err(|e| format!("QR encode failed: {e}"))?;
    let n = code.width();
    let quiet = 3usize;
    let total = n + quiet * 2;
    let colors = code.to_colors();

    let center = (total as f64) / 2.0;
    let badge_size = (n as f64) * 0.175;
    let cutout_size = badge_size + 1.0;
    let cutout_half = cutout_size / 2.0;

    let mut body = String::with_capacity(n * n * 32);

    // Rounded finder patterns in the three 7x7 corners
    let finder_origins = [(quiet, quiet), (n - 7 + quiet, quiet), (quiet, n - 7 + quiet)];
    for (fx, fy) in finder_origins {
        let _ = write!(
            body,
            r##"<rect x="{fx}" y="{fy}" width="7" height="7" rx="1.75" fill="#0B0D12"/><rect x="{}" y="{}" width="5" height="5" rx="1.15" fill="#F5F7FA"/><rect x="{}" y="{}" width="3" height="3" rx="0.85" fill="#0B0D12"/>"##,
            fx + 1,
            fy + 1,
            fx + 2,
            fy + 2
        );
    }

    // Rounded data modules (excluding 7x7 finder regions and centered emblem cutout)
    for r in 0..n {
        for c in 0..n {
            if is_in_finder_pattern(r, c, n) {
                continue;
            }
            if colors[r * n + c] != Color::Dark {
                continue;
            }
            let mx = (c + quiet) as f64 + 0.5;
            let my = (r + quiet) as f64 + 0.5;
            if (mx - center).abs() < cutout_half && (my - center).abs() < cutout_half {
                continue;
            }
            let x = (c + quiet) as f64 + 0.07;
            let y = (r + quiet) as f64 + 0.07;
            let _ = write!(
                body,
                r##"<rect x="{x:.2}" y="{y:.2}" width="0.86" height="0.86" rx="0.28" fill="#0B0D12"/>"##
            );
        }
    }

    // Centered Obsidian Pearl V-Wing badge (strictly <= 18% of QR module width)
    let cut_x = center - cutout_half;
    let cut_y = center - cutout_half;
    let cut_rx = (cutout_size * 0.28).max(0.9);
    let bx = center - badge_size / 2.0;
    let by = center - badge_size / 2.0;
    let badge_rx = (badge_size * 0.26).max(0.75);
    let emblem_scale = badge_size / 100.0;

    let _ = write!(
        body,
        r##"<rect x="{cut_x:.2}" y="{cut_y:.2}" width="{cutout_size:.2}" height="{cutout_size:.2}" rx="{cut_rx:.2}" fill="#F5F7FA"/><rect x="{bx:.2}" y="{by:.2}" width="{badge_size:.2}" height="{badge_size:.2}" rx="{badge_rx:.2}" fill="#0B0D12" stroke="#232836" stroke-width="0.2"/><g transform="translate({bx:.2} {by:.2}) scale({emblem_scale:.5})"><path fill="#B8B2A8" d="M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z"/><path fill="#F5F7FA" d="M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z"/></g>"##
    );

    Ok(format!(
        r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {total} {total}" shape-rendering="geometricPrecision" role="img" aria-label="Vela Web Drop QR"><rect width="{total}" height="{total}" rx="2.5" fill="#F5F7FA"/>{body}</svg>"##
    ))
}

pub fn render_qr_svg(text: &str) -> Result<String, String> {
    generate_qr_svg(text)
}

fn escape_html(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

/// 100% offline, self-contained Cool Slate-Obsidian monochrome Web Drop HTML.
/// ZERO external CDNs, fonts, or URLs.
pub fn render_web_drop_html(device_name: &str, active: bool) -> String {
    let safe_name = escape_html(if device_name.is_empty() {
        "Vela PC"
    } else {
        device_name
    });
    let active_flag = if active { "true" } else { "false" };
    let dot_off = if active { "" } else { "off" };
    let inactive_cls = if active { "hidden" } else { "" };
    let auth_cls = if active { "" } else { "hidden" };

    format!(
        r##"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"/>
<title>Vela Web Drop · {safe_name}</title>
<style>
  :root {{
    --bg-0: #0B0D12;
    --bg-1: #11141C;
    --card: #14171E;
    --surface: #1A1E28;
    --inset: #0E1118;
    --border: rgba(245, 247, 250, 0.11);
    --border-hi: rgba(245, 247, 250, 0.24);
    --text: #F5F7FA;
    --muted: #8B95A5;
    --dim: #667084;
    --pearl: #F5F7FA;
    --pearl-ink: #0B0D12;
    --ok: #D8E0EB;
    --err: #E6A4A4;
  }}
  * {{ box-sizing: border-box; margin: 0; padding: 0; -webkit-font-smoothing: antialiased; }}
  html, body {{
    min-height: 100%;
    background: radial-gradient(85% 55% at 50% 0%, #1A1E28 0%, #11141C 46%, #0B0D12 100%);
    color: var(--text);
    font-family: system-ui, -apple-system, 'Segoe UI Variable Display', 'Segoe UI', sans-serif;
    font-variant-numeric: tabular-nums;
  }}
  .wrap {{
    max-width: 472px;
    margin: 0 auto;
    padding: 26px 16px 40px;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }}
  .glass {{
    position: relative;
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 22px;
    box-shadow: 0 22px 54px rgba(0, 0, 0, 0.56), inset 0 1px 0 rgba(245, 247, 250, 0.12);
    overflow: hidden;
  }}
  .inner {{ position: relative; z-index: 1; padding: 20px; display: flex; flex-direction: column; gap: 18px; }}
  .brand {{ display: flex; align-items: center; gap: 12px; }}
  .mark {{
    width: 38px; height: 38px; border-radius: 12px; overflow: hidden;
    box-shadow: 0 4px 14px rgba(0, 0, 0, 0.44), 0 0 0 1px rgba(245, 247, 250, 0.14);
    flex-shrink: 0;
  }}
  .title {{ font-size: 17px; font-weight: 660; letter-spacing: -0.02em; }}
  .sub {{ font-size: 12.5px; color: var(--muted); margin-top: 2px; display: flex; align-items: center; gap: 6px; }}
  .dot {{ width: 7px; height: 7px; border-radius: 50%; background: var(--pearl); box-shadow: 0 0 8px rgba(245, 247, 250, 0.42); }}
  .dot.off {{ background: var(--dim); box-shadow: none; }}
  .section-label {{ font-size: 10.5px; font-weight: 640; letter-spacing: 0.08em; text-transform: uppercase; color: var(--muted); }}
  .pin-form {{ display: flex; gap: 8px; }}
  .input {{
    flex: 1; min-width: 0; height: 42px; padding: 0 14px; border-radius: 13px;
    border: 1px solid var(--border); background: var(--inset); color: var(--text);
    font-size: 16px; font-weight: 600; letter-spacing: 0.22em; text-align: center;
    font-family: ui-monospace, Consolas, monospace; outline: none;
  }}
  .input:focus, .clip-input:focus {{ border-color: var(--border-hi); box-shadow: 0 0 0 3px rgba(245, 247, 250, 0.08); }}
  .clip-box {{
    display: flex; flex-direction: column; gap: 8px; padding: 12px;
    border-radius: 16px; background: var(--inset); border: 1px solid var(--border);
  }}
  .clip-input {{
    width: 100%; min-height: 72px; max-height: 180px; resize: vertical;
    padding: 10px 12px; border-radius: 12px; border: 1px solid var(--border);
    background: var(--surface); color: var(--text); font-family: inherit;
    font-size: 13px; line-height: 1.45; outline: none;
  }}
  .clip-input::placeholder {{ color: var(--dim); }}
  .clip-foot {{ display: flex; align-items: center; justify-content: space-between; gap: 10px; }}
  .clip-count {{ font-size: 11px; color: var(--dim); }}
  .btn-pearl {{
    height: 42px; padding: 0 18px; border-radius: 999px; border: none;
    background: var(--pearl); color: var(--pearl-ink); font-size: 13.5px; font-weight: 640;
    cursor: pointer; display: inline-flex; align-items: center; justify-content: center; gap: 6px;
    text-decoration: none; white-space: nowrap;
    box-shadow: 0 4px 14px rgba(0, 0, 0, 0.34), inset 0 1px 0 #FFFFFF;
  }}
  .btn-pearl:hover {{ background: #FFFFFF; }}
  .btn-pearl:disabled {{ opacity: 0.45; cursor: not-allowed; }}
  .btn-pearl.sm {{ height: 30px; padding: 0 12px; font-size: 12px; }}
  .btn-quiet {{
    height: 30px; padding: 0 12px; border-radius: 999px;
    border: 1px solid var(--border); background: var(--surface);
    color: var(--text); font-size: 12px; font-weight: 560; cursor: pointer;
    display: inline-flex; align-items: center; justify-content: center; gap: 5px;
    white-space: nowrap;
  }}
  .btn-quiet:hover {{ background: #232836; border-color: var(--border-hi); }}
  .btn-quiet:disabled {{ opacity: 0.45; cursor: not-allowed; }}
  .dropzone {{
    padding: 24px 16px; border-radius: 16px; background: var(--inset);
    border: 1.5px dashed var(--border-hi); text-align: center; cursor: pointer;
    display: flex; flex-direction: column; align-items: center; gap: 8px;
    transition: border-color 140ms ease, background 140ms ease;
  }}
  .dropzone.over {{ border-color: var(--pearl); background: var(--surface); }}
  .dz-title {{ font-size: 14px; font-weight: 600; }}
  .dz-sub {{ font-size: 12px; color: var(--muted); }}
  .prog-box {{
    margin-top: 10px; padding: 10px 12px; border-radius: 13px;
    background: var(--inset); border: 1px solid var(--border);
    display: flex; flex-direction: column; gap: 8px;
  }}
  .prog-top {{ display: flex; align-items: center; justify-content: space-between; gap: 8px; }}
  .prog-meta {{ font-size: 12px; color: var(--text); min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }}
  .prog-pct {{ font-size: 11.5px; color: var(--muted); flex-shrink: 0; }}
  .progress-wrap {{ height: 4px; width: 100%; border-radius: 999px; background: rgba(245, 247, 250, 0.10); overflow: hidden; }}
  .progress-bar {{ height: 100%; width: 0%; background: var(--pearl); transition: width 100ms linear; }}
  .status {{ font-size: 12.5px; color: var(--muted); min-height: 18px; }}
  .status.ok {{ color: var(--ok); }}
  .status.err {{ color: var(--err); }}
  .files-head {{ display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }}
  .files-actions {{ display: flex; align-items: center; gap: 6px; }}
  .file-list {{ display: flex; flex-direction: column; gap: 8px; }}
  .file-row {{
    display: flex; align-items: center; justify-content: space-between; gap: 10px;
    padding: 10px 12px; border-radius: 14px; background: var(--inset); border: 1px solid var(--border);
  }}
  .file-meta {{ min-width: 0; flex: 1; }}
  .file-name {{ font-size: 13px; font-weight: 590; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }}
  .file-size {{ font-size: 11px; color: var(--muted); margin-top: 2px; }}
  .empty {{ font-size: 12.5px; color: var(--dim); padding: 12px; text-align: center; border-radius: 14px; background: var(--inset); border: 1px solid var(--border); }}
  .hidden {{ display: none !important; }}
</style>
</head>
<body>
<main class="wrap">
  <section class="glass"><div class="inner">
    <div class="brand">
      <div class="mark" aria-hidden="true">
        <svg viewBox="0 0 100 100" width="38" height="38" fill="none">
          <defs>
            <linearGradient id="bg" x1="18%" y1="6%" x2="82%" y2="96%"><stop offset="0%" stop-color="#171B24"/><stop offset="48%" stop-color="#0F121A"/><stop offset="100%" stop-color="#0B0E14"/></linearGradient>
            <linearGradient id="rim" x1="50%" y1="2%" x2="50%" y2="98%"><stop offset="0%" stop-color="#AEA79C" stop-opacity="0.88"/><stop offset="60%" stop-color="#343842" stop-opacity="0.52"/><stop offset="100%" stop-color="#222630" stop-opacity="0.58"/></linearGradient>
          </defs>
          <rect x="2.6" y="2.6" width="94.8" height="94.8" rx="22.5" fill="url(#bg)" stroke="url(#rim)" stroke-width="1.35"/>
          <path fill="#B8B2A8" d="M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z"/>
          <path fill="#FAFBFD" d="M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z"/>
        </svg>
      </div>
      <div>
        <div class="title">Vela Web Drop</div>
        <div class="sub"><span class="dot {dot_off}"></span><span>{safe_name} · Local Wi-Fi</span></div>
      </div>
    </div>

    <div id="inactiveView" class="{inactive_cls}">
      <div class="empty">Web Drop is currently inactive.<br/>Enable <strong>Web Drop / QR</strong> in Vela on {safe_name} to exchange files locally.</div>
    </div>

    <div id="authView" class="{auth_cls}">
      <div class="section-label" style="margin-bottom:8px;">Enter 6-Digit Session PIN</div>
      <form id="pinForm" class="pin-form">
        <input id="pinInput" class="input" type="text" inputmode="numeric" maxlength="6" placeholder="000000" autocomplete="one-time-code"/>
        <button class="btn-pearl" type="submit">Unlock</button>
      </form>
      <div id="authStatus" class="status" style="margin-top:8px;"></div>
    </div>

    <div id="dropView" class="hidden" style="display:flex;flex-direction:column;gap:18px;">
      <div>
        <div class="section-label" style="margin-bottom:8px;">Send to {safe_name}</div>
        <div id="dz" class="dropzone">
          <div class="dz-title">Tap or drop files to beam</div>
          <div class="dz-sub">100% local LAN · zero cloud</div>
          <button id="pickBtn" type="button" class="btn-pearl sm" style="margin-top:4px;">Choose Files</button>
          <input id="fileInput" type="file" multiple class="hidden"/>
        </div>
        <div id="upProgBox" class="prog-box hidden">
          <div class="prog-top">
            <span id="upProgLabel" class="prog-meta">Uploading...</span>
            <span id="upPct" class="prog-pct">0%</span>
            <button id="upCancelBtn" type="button" class="btn-quiet">Cancel</button>
          </div>
          <div class="progress-wrap"><div id="progBar" class="progress-bar"></div></div>
        </div>
        <div id="upStatus" class="status" style="margin-top:8px;"></div>
      </div>

      <div>
        <div class="section-label" style="margin-bottom:8px;">Clipboard &amp; Link Beam</div>
        <div class="clip-box">
          <textarea id="clipInput" class="clip-input" rows="3" maxlength="65536" placeholder="Paste text or a link to beam..."></textarea>
          <div class="clip-foot">
            <span id="clipCount" class="clip-count">0 / 64 KB</span>
            <button id="clipSendBtn" type="button" class="btn-pearl sm">Send to Clipboard</button>
          </div>
        </div>
        <div id="clipStatus" class="status" style="margin-top:8px;"></div>
      </div>

      <div>
        <div class="files-head" style="margin-bottom:8px;">
          <span class="section-label">Shared from {safe_name}</span>
          <div class="files-actions">
            <button id="dlAllBtn" type="button" class="btn-pearl sm hidden">Download All (.zip)</button>
            <button id="refreshBtn" type="button" class="btn-quiet">Refresh</button>
          </div>
        </div>
        <div id="dlProgBox" class="prog-box hidden" style="margin-top:0;margin-bottom:10px;">
          <div class="prog-top">
            <span id="dlProgLabel" class="prog-meta">Downloading...</span>
            <span id="dlPct" class="prog-pct">0%</span>
            <button id="dlCancelBtn" type="button" class="btn-quiet">Cancel</button>
          </div>
          <div class="progress-wrap"><div id="dlProgBar" class="progress-bar"></div></div>
        </div>
        <div id="dlStatus" class="status" style="margin-bottom:8px;"></div>
        <div id="fileList" class="file-list"></div>
      </div>
    </div>
  </div></section>
</main>
<script>
(() => {{
  const isActive = {active_flag};
  if (!isActive) return;
  let token = '';
  let activeUploadXhr = null;
  let uploadCancelled = false;
  let activeDownloadCtrl = null;
  let currentFiles = [];
  let lastFilesSig = null;
  let syncTimer = null;
  let syncInFlight = false;

  const authView = document.getElementById('authView');
  const dropView = document.getElementById('dropView');
  const pinForm = document.getElementById('pinForm');
  const pinInput = document.getElementById('pinInput');
  const authStatus = document.getElementById('authStatus');
  const dz = document.getElementById('dz');
  const pickBtn = document.getElementById('pickBtn');
  const fileInput = document.getElementById('fileInput');
  const upProgBox = document.getElementById('upProgBox');
  const upProgLabel = document.getElementById('upProgLabel');
  const upPct = document.getElementById('upPct');
  const progBar = document.getElementById('progBar');
  const upCancelBtn = document.getElementById('upCancelBtn');
  const upStatus = document.getElementById('upStatus');
  const clipInput = document.getElementById('clipInput');
  const clipCount = document.getElementById('clipCount');
  const clipSendBtn = document.getElementById('clipSendBtn');
  const clipStatus = document.getElementById('clipStatus');
  const fileList = document.getElementById('fileList');
  const refreshBtn = document.getElementById('refreshBtn');
  const dlAllBtn = document.getElementById('dlAllBtn');
  const dlProgBox = document.getElementById('dlProgBox');
  const dlProgLabel = document.getElementById('dlProgLabel');
  const dlPct = document.getElementById('dlPct');
  const dlProgBar = document.getElementById('dlProgBar');
  const dlCancelBtn = document.getElementById('dlCancelBtn');
  const dlStatus = document.getElementById('dlStatus');

  function fmtBytes(n) {{
    if (!n || n <= 0) return '0 B';
    const u = ['B','KB','MB','GB'];
    const i = Math.min(u.length - 1, Math.floor(Math.log(n) / Math.log(1024)));
    const v = n / Math.pow(1024, i);
    return (v >= 10 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + ' ' + u[i];
  }}

  function utf8Len(s) {{
    try {{ return new TextEncoder().encode(s).length; }} catch {{ return s.length; }}
  }}

  function updateClipCounter() {{
    const bytes = utf8Len(clipInput.value);
    clipCount.textContent = fmtBytes(bytes) + ' / 64 KB';
  }}

  function filesSig(list) {{
    return (Array.isArray(list) ? list : []).map((f) => f.id + ':' + (f.sizeBytes || 0)).join('|');
  }}

  function renderFiles(files) {{
    currentFiles = Array.isArray(files) ? files : [];
    lastFilesSig = filesSig(currentFiles);
    fileList.textContent = '';
    if (currentFiles.length > 0) {{
      dlAllBtn.classList.remove('hidden');
    }} else {{
      dlAllBtn.classList.add('hidden');
    }}
    if (!currentFiles.length) {{
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = 'No files shared from PC yet.';
      fileList.appendChild(empty);
      return;
    }}
    for (const f of currentFiles) {{
      const row = document.createElement('div');
      row.className = 'file-row';
      const meta = document.createElement('div');
      meta.className = 'file-meta';
      const name = document.createElement('div');
      name.className = 'file-name';
      name.textContent = f.name;
      const sz = document.createElement('div');
      sz.className = 'file-size';
      sz.textContent = fmtBytes(f.sizeBytes);
      meta.appendChild(name);
      meta.appendChild(sz);
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'btn-pearl sm';
      btn.textContent = 'Download';
      btn.addEventListener('click', () => {{
        const url = '/drop/download/' + encodeURIComponent(f.id) + '?token=' + encodeURIComponent(token);
        void startDownload(url, f.name, f.sizeBytes || 0);
      }});
      row.appendChild(meta);
      row.appendChild(btn);
      fileList.appendChild(row);
    }}
  }}

  function stopAutoSync() {{
    if (syncTimer) {{
      clearInterval(syncTimer);
      syncTimer = null;
    }}
  }}

  function startAutoSync() {{
    stopAutoSync();
    syncTimer = setInterval(() => {{
      void refreshFiles(true);
    }}, 2000);
  }}

  async function refreshFiles(silent) {{
    if (!token || syncInFlight) return;
    if (silent && (document.visibilityState !== 'visible' || activeDownloadCtrl)) return;
    syncInFlight = true;
    try {{
      const r = await fetch('/drop/files', {{
        headers: {{ 'X-Vela-Drop-Token': token, 'X-Vela-Drop-Session': token }}
      }});
      if (r.status === 401 || r.status === 403) {{
        stopAutoSync();
        return;
      }}
      if (!r.ok) return;
      const j = await r.json();
      const next = j.files || [];
      if (!silent || filesSig(next) !== lastFilesSig) {{
        renderFiles(next);
      }}
    }} catch {{}} finally {{
      syncInFlight = false;
    }}
  }}

  async function doAuth(pin) {{
    authStatus.className = 'status';
    authStatus.textContent = 'Verifying PIN...';
    try {{
      const r = await fetch('/drop/auth', {{
        method: 'POST',
        headers: {{ 'Content-Type': 'application/json' }},
        body: JSON.stringify({{ pin }})
      }});
      const j = await r.json();
      if (!r.ok || !j.ok) {{
        authStatus.className = 'status err';
        authStatus.textContent = j.error === 'too_many_attempts' ? 'Too many attempts. Wait a minute.' : 'Invalid PIN. Check Vela on PC.';
        return;
      }}
      token = j.sessionToken;
      authView.classList.add('hidden');
      dropView.classList.remove('hidden');
      renderFiles(j.sharedFiles || []);
      startAutoSync();
      try {{ history.replaceState(null, '', '/drop'); }} catch {{}}
    }} catch {{
      authStatus.className = 'status err';
      authStatus.textContent = 'Connection error.';
    }}
  }}

  pinForm.addEventListener('submit', (e) => {{
    e.preventDefault();
    doAuth(pinInput.value.trim());
  }});

  function uploadOne(file) {{
    return new Promise((resolve, reject) => {{
      const xhr = new XMLHttpRequest();
      activeUploadXhr = xhr;
      xhr.open('POST', '/drop/upload');
      xhr.setRequestHeader('X-Vela-Drop-Token', token);
      xhr.setRequestHeader('X-Vela-Drop-Session', token);
      xhr.setRequestHeader('X-Vela-File-Name', encodeURIComponent(file.name));
      xhr.setRequestHeader('X-Vela-Mime-Type', file.type || 'application/octet-stream');
      xhr.upload.onprogress = (ev) => {{
        if (ev.lengthComputable && ev.total > 0) {{
          const pct = Math.min(99, Math.round((ev.loaded / ev.total) * 100));
          progBar.style.width = pct + '%';
          upPct.textContent = pct + '%';
        }}
      }};
      xhr.onload = () => {{
        activeUploadXhr = null;
        if (xhr.status >= 200 && xhr.status < 300) resolve();
        else reject(new Error('HTTP ' + xhr.status));
      }};
      xhr.onerror = () => {{
        activeUploadXhr = null;
        reject(new Error('Network error'));
      }};
      xhr.onabort = () => {{
        activeUploadXhr = null;
        reject(new Error('Cancelled'));
      }};
      xhr.send(file);
    }});
  }}

  async function uploadFiles(files) {{
    if (!files || !files.length || !token) return;
    uploadCancelled = false;
    upProgBox.classList.remove('hidden');
    upStatus.className = 'status';
    upStatus.textContent = '';
    let sent = 0;
    const list = Array.from(files);
    for (let i = 0; i < list.length; i++) {{
      if (uploadCancelled) break;
      const f = list[i];
      progBar.style.width = '2%';
      upPct.textContent = '0%';
      upProgLabel.textContent = 'Sending ' + f.name + ' (' + (i + 1) + '/' + list.length + ')';
      try {{
        await uploadOne(f);
        sent += 1;
        progBar.style.width = '100%';
        upPct.textContent = '100%';
      }} catch (err) {{
        upProgBox.classList.add('hidden');
        progBar.style.width = '0%';
        if (uploadCancelled || err.message === 'Cancelled') {{
          upStatus.className = 'status';
          upStatus.textContent = 'Upload cancelled.';
        }} else {{
          upStatus.className = 'status err';
          upStatus.textContent = 'Failed: ' + f.name + ' (' + err.message + ')';
        }}
        return;
      }}
    }}
    upProgBox.classList.add('hidden');
    progBar.style.width = '0%';
    if (uploadCancelled) {{
      upStatus.className = 'status';
      upStatus.textContent = 'Upload cancelled.';
      return;
    }}
    upStatus.className = 'status ok';
    upStatus.textContent = 'Sent ' + sent + (sent === 1 ? ' file' : ' files') + ' to {safe_name}.';
  }}

  upCancelBtn.addEventListener('click', () => {{
    uploadCancelled = true;
    if (activeUploadXhr) {{
      activeUploadXhr.abort();
    }}
  }});

  async function sendClipboardText() {{
    if (!token) return;
    const text = clipInput.value;
    if (!text.trim()) {{
      clipStatus.className = 'status err';
      clipStatus.textContent = 'Enter text or a link first.';
      return;
    }}
    if (utf8Len(text) > 65536) {{
      clipStatus.className = 'status err';
      clipStatus.textContent = 'Text exceeds 64 KB limit.';
      return;
    }}
    clipSendBtn.disabled = true;
    clipStatus.className = 'status';
    clipStatus.textContent = 'Beaming to clipboard...';
    try {{
      const r = await fetch('/drop/clipboard', {{
        method: 'POST',
        headers: {{
          'Content-Type': 'application/json',
          'X-Vela-Drop-Session': token,
          'X-Vela-Drop-Token': token
        }},
        body: JSON.stringify({{ text }})
      }});
      const j = await r.json().catch(() => ({{ ok: false }}));
      if (!r.ok || !j.ok) {{
        clipStatus.className = 'status err';
        if (r.status === 429) clipStatus.textContent = 'Rate limit reached. Wait a moment.';
        else if (r.status === 413) clipStatus.textContent = 'Text exceeds 64 KB limit.';
        else if (r.status === 401) clipStatus.textContent = 'Session expired. Reload to re-enter PIN.';
        else clipStatus.textContent = 'Could not send clipboard text.';
        return;
      }}
      clipInput.value = '';
      updateClipCounter();
      clipStatus.className = 'status ok';
      clipStatus.textContent = 'Beamed to {safe_name} clipboard (' + fmtBytes(j.length || utf8Len(text)) + ').';
    }} catch {{
      clipStatus.className = 'status err';
      clipStatus.textContent = 'Connection error.';
    }} finally {{
      clipSendBtn.disabled = false;
    }}
  }}

  async function startDownload(url, filename, fallbackTotalBytes) {{
    if (!token) return;
    if (activeDownloadCtrl) {{
      activeDownloadCtrl.abort();
      activeDownloadCtrl = null;
    }}
    const ctrl = new AbortController();
    activeDownloadCtrl = ctrl;
    dlProgBox.classList.remove('hidden');
    dlProgLabel.textContent = 'Downloading ' + filename;
    dlProgBar.style.width = '2%';
    dlPct.textContent = '0%';
    dlStatus.className = 'status';
    dlStatus.textContent = '';

    try {{
      const resp = await fetch(url, {{
        headers: {{ 'X-Vela-Drop-Session': token, 'X-Vela-Drop-Token': token }},
        signal: ctrl.signal
      }});
      if (!resp.ok) {{
        throw new Error('HTTP ' + resp.status);
      }}
      const cl = Number(resp.headers.get('Content-Length') || resp.headers.get('X-Vela-Total-Bytes') || fallbackTotalBytes || 0);
      const chunks = [];
      let received = 0;

      if (resp.body && resp.body.getReader) {{
        const reader = resp.body.getReader();
        while (true) {{
          const step = await reader.read();
          if (step.done) break;
          if (step.value) {{
            chunks.push(step.value);
            received += step.value.byteLength;
            if (cl > 0) {{
              const pct = Math.min(99, Math.round((received / cl) * 100));
              dlProgBar.style.width = pct + '%';
              dlPct.textContent = pct + '%';
            }} else {{
              dlPct.textContent = fmtBytes(received);
            }}
          }}
        }}
      }} else {{
        const buf = await resp.arrayBuffer();
        chunks.push(buf);
        received = buf.byteLength;
      }}

      if (ctrl.signal.aborted) {{
        throw new DOMException('Aborted', 'AbortError');
      }}
      dlProgBar.style.width = '100%';
      dlPct.textContent = '100%';
      const blob = new Blob(chunks, {{ type: resp.headers.get('Content-Type') || 'application/octet-stream' }});
      const objUrl = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = objUrl;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(objUrl), 2000);
      dlProgBox.classList.add('hidden');
      dlStatus.className = 'status ok';
      dlStatus.textContent = 'Downloaded ' + filename + ' (' + fmtBytes(received) + ').';
    }} catch (err) {{
      dlProgBox.classList.add('hidden');
      dlProgBar.style.width = '0%';
      if (err && err.name === 'AbortError') {{
        dlStatus.className = 'status';
        dlStatus.textContent = 'Download cancelled.';
      }} else {{
        dlStatus.className = 'status err';
        dlStatus.textContent = 'Download failed (' + (err && err.message ? err.message : 'error') + ').';
      }}
    }} finally {{
      if (activeDownloadCtrl === ctrl) {{
        activeDownloadCtrl = null;
      }}
    }}
  }}

  dlCancelBtn.addEventListener('click', () => {{
    if (activeDownloadCtrl) {{
      activeDownloadCtrl.abort();
      activeDownloadCtrl = null;
    }}
  }});

  dlAllBtn.addEventListener('click', () => {{
    const url = '/drop/download-all?token=' + encodeURIComponent(token);
    void startDownload(url, 'vela-drop.zip', 0);
  }});

  clipInput.addEventListener('input', updateClipCounter);
  clipInput.addEventListener('keydown', (e) => {{
    if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {{
      e.preventDefault();
      void sendClipboardText();
    }}
  }});
  clipSendBtn.addEventListener('click', () => {{ void sendClipboardText(); }});

  pickBtn.addEventListener('click', (e) => {{ e.stopPropagation(); fileInput.click(); }});
  dz.addEventListener('click', () => fileInput.click());
  fileInput.addEventListener('change', () => {{ uploadFiles(fileInput.files); fileInput.value = ''; }});
  dz.addEventListener('dragover', (e) => {{ e.preventDefault(); dz.classList.add('over'); }});
  dz.addEventListener('dragleave', () => dz.classList.remove('over'));
  dz.addEventListener('drop', (e) => {{ e.preventDefault(); dz.classList.remove('over'); uploadFiles(e.dataTransfer.files); }});
  refreshBtn.addEventListener('click', () => {{ void refreshFiles(false); }});
  document.addEventListener('visibilitychange', () => {{
    if (document.visibilityState === 'visible') {{
      void refreshFiles(true);
    }}
  }});

  const qp = new URLSearchParams(window.location.search).get('pin');
  if (qp && /^\d{{6}}$/.test(qp)) {{
    pinInput.value = qp;
    doAuth(qp);
  }}
}})();
</script>
</body>
</html>"##
    )
}
