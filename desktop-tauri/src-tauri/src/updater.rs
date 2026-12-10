use bytes::Bytes;
use http_body_util::{BodyExt, Empty};
use hyper::{Method, Request, Response};
use hyper_util::rt::TokioIo;
use rustls::pki_types::ServerName;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::AsyncWriteExt;
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;
use url::Url;

pub const LATEST_RELEASE_URL: &str = "https://usevela.pages.dev/api/latest-release";
pub const AUTO_CHECK_INTERVAL_MS: u64 = 86_400_000;
pub const CHECK_TIMEOUT_SECS: u64 = 10;
pub const DOWNLOAD_TIMEOUT_SECS: u64 = 300;

const MAX_REDIRECTS: usize = 8;
const MAX_JSON_BYTES: usize = 1024 * 1024;
const MAX_CHECKSUMS_BYTES: usize = 256 * 1024;
const PROGRESS_EMIT_INTERVAL_MS: u64 = 150;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ReleaseAsset {
    pub name: String,
    #[serde(default)]
    pub size: u64,
    pub browser_download_url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LatestReleaseResponse {
    pub tag_name: String,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub html_url: Option<String>,
    #[serde(default)]
    pub published_at: Option<String>,
    #[serde(default)]
    pub assets: Vec<ReleaseAsset>,
}

/// Strips whitespace and an optional leading `v`/`V` prefix from a version tag.
pub fn normalize_version_tag(raw: &str) -> String {
    let trimmed = raw.trim();
    trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed)
        .trim()
        .to_string()
}

/// Parses a `major.minor.patch` semantic version string.
/// Accepts an optional leading `v`/`V` and cleanly ignores pre-release (`-...`) or build (`+...`) suffixes.
pub fn parse_semver(raw: &str) -> Option<(u64, u64, u64)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let stripped = trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed);
    if stripped.is_empty() || stripped.chars().any(char::is_whitespace) {
        return None;
    }
    let without_build = stripped.split('+').next()?;
    let core = without_build.split('-').next()?;
    let mut parts = core.split('.');
    let major_s = parts.next()?;
    let minor_s = parts.next()?;
    let patch_s = parts.next()?;
    if parts.next().is_some() {
        return None;
    }
    if [major_s, minor_s, patch_s]
        .iter()
        .any(|p| p.is_empty() || !p.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    let major = major_s.parse::<u64>().ok()?;
    let minor = minor_s.parse::<u64>().ok()?;
    let patch = patch_s.parse::<u64>().ok()?;
    Some((major, minor, patch))
}

/// Returns true strictly when `latest` parses as a higher semver than `current`.
pub fn is_newer_version(current: &str, latest: &str) -> bool {
    let (Some(cur), Some(lat)) = (parse_semver(current), parse_semver(latest)) else {
        return false;
    };
    lat > cur
}

/// Parses a standard `SHA256SUMS.txt` file and returns the normalized lowercase
/// 64-hex SHA-256 digest for `target_filename`, if present and valid.
/// Handles `<64-hex>  <name>`, `<64-hex> *<name>`, case-insensitive hex, and optional `./` prefixes.
pub fn parse_sha256sums(content: &str, target_filename: &str) -> Option<String> {
    let target_clean = target_filename
        .trim()
        .trim_start_matches("./")
        .trim_start_matches(".\\");
    if target_clean.is_empty() {
        return None;
    }
    let cleaned_content = content.strip_prefix('\u{feff}').unwrap_or(content);
    for raw_line in cleaned_content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some(ws_idx) = line.find(|c: char| c.is_ascii_whitespace()) else {
            continue;
        };
        let hash_part = &line[..ws_idx];
        if hash_part.len() != 64 || !hash_part.bytes().all(|b| b.is_ascii_hexdigit()) {
            continue;
        }
        let rest = line[ws_idx..].trim_start();
        let file_part = rest
            .strip_prefix('*')
            .unwrap_or(rest)
            .trim()
            .trim_start_matches("./")
            .trim_start_matches(".\\");
        if file_part.eq_ignore_ascii_case(target_clean) {
            return Some(hash_part.to_ascii_lowercase());
        }
    }
    None
}

/// Selects the matching release installer/package asset for an explicit `(os, arch)` pair.
pub fn select_asset_for_target(
    assets: &[ReleaseAsset],
    os: &str,
    arch: &str,
) -> Option<ReleaseAsset> {
    assets
        .iter()
        .find(|asset| {
            let lower = asset.name.trim().to_ascii_lowercase();
            match (os, arch) {
                ("windows", _) => lower.starts_with("vela-setup-") && lower.ends_with(".exe"),
                ("linux", "x86_64") => {
                    lower.starts_with("vela-") && lower.ends_with("-linux-x86_64.appimage")
                }
                ("linux", "aarch64") => {
                    lower.starts_with("vela-") && lower.ends_with("-linux-aarch64.appimage")
                }
                _ => false,
            }
        })
        .cloned()
}

/// Selects the release asset matching the current build OS and CPU architecture.
pub fn select_platform_asset(assets: &[ReleaseAsset]) -> Option<ReleaseAsset> {
    select_asset_for_target(assets, std::env::consts::OS, std::env::consts::ARCH)
}

/// Finds `SHA256SUMS.txt` in a release asset list.
pub fn find_checksums_asset(assets: &[ReleaseAsset]) -> Option<ReleaseAsset> {
    assets
        .iter()
        .find(|a| a.name.trim().eq_ignore_ascii_case("SHA256SUMS.txt"))
        .cloned()
}

/// Returns true only when automatic checks are enabled and at least 24 hours (`86_400_000` ms)
/// have elapsed since `last_checked_at_ms` (or no previous check has ever been recorded).
pub fn should_auto_check(auto_enabled: bool, last_checked_at_ms: Option<u64>, now_ms: u64) -> bool {
    if !auto_enabled {
        return false;
    }
    let Some(last) = last_checked_at_ms else {
        return true;
    };
    now_ms.saturating_sub(last) >= AUTO_CHECK_INTERVAL_MS
}

fn build_public_tls_config() -> Arc<rustls::ClientConfig> {
    crate::tls::init_crypto_provider();
    let mut root_store = rustls::RootCertStore::empty();
    root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let mut cfg = rustls::ClientConfig::builder()
        .with_root_certificates(root_store)
        .with_no_client_auth();
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Arc::new(cfg)
}

fn user_agent() -> String {
    format!("Vela/{}", env!("CARGO_PKG_VERSION"))
}

async fn send_https_get_with_redirects(
    initial_url: &str,
    accept: &str,
) -> Result<Response<hyper::body::Incoming>, String> {
    let mut current_url =
        Url::parse(initial_url.trim()).map_err(|e| format!("Invalid URL: {e}"))?;
    let tls_cfg = build_public_tls_config();
    let ua = user_agent();

    for _hop in 0..=MAX_REDIRECTS {
        if current_url.scheme() != "https" {
            return Err("Only HTTPS URLs are permitted for updates".to_string());
        }
        let host = current_url
            .host_str()
            .ok_or_else(|| "URL missing host".to_string())?
            .to_string();
        let port = current_url.port_or_known_default().unwrap_or(443);
        let host_header = if port == 443 {
            host.clone()
        } else {
            format!("{host}:{port}")
        };
        let path_and_query = match current_url.query() {
            Some(q) => format!("{}?{}", current_url.path(), q),
            None => current_url.path().to_string(),
        };

        let tcp = TcpStream::connect((host.as_str(), port))
            .await
            .map_err(|e| format!("Connection to {host}:{port} failed: {e}"))?;
        let _ = tcp.set_nodelay(true);

        let connector = TlsConnector::from(tls_cfg.clone());
        let server_name = ServerName::try_from(host.clone())
            .map_err(|e| format!("Invalid TLS server name {host}: {e}"))?;
        let tls_stream = connector
            .connect(server_name, tcp)
            .await
            .map_err(|e| format!("TLS handshake with {host} failed: {e}"))?;

        let io = TokioIo::new(tls_stream);
        let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
            .await
            .map_err(|e| format!("HTTPS handshake failed: {e}"))?;
        tokio::spawn(async move {
            let _ = conn.await;
        });

        let req = Request::builder()
            .method(Method::GET)
            .uri(path_and_query)
            .header("host", host_header)
            .header("user-agent", ua.as_str())
            .header("accept", accept)
            .header("accept-encoding", "identity")
            .header("connection", "close")
            .body(Empty::<Bytes>::new())
            .map_err(|e| format!("Failed to build request: {e}"))?;

        let res = sender
            .send_request(req)
            .await
            .map_err(|e| format!("HTTPS request failed: {e}"))?;
        let status = res.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let location = res
                .headers()
                .get(hyper::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| format!("HTTP {status} redirect missing Location header"))?;
            current_url = current_url
                .join(location)
                .map_err(|e| format!("Invalid redirect URL: {e}"))?;
            continue;
        }
        if status != 200 {
            return Err(format!("Update server returned HTTP {status}"));
        }
        return Ok(res);
    }

    Err("Too many HTTP redirects".to_string())
}

async fn fetch_https_bytes(
    url: &str,
    accept: &str,
    timeout_secs: u64,
    max_bytes: usize,
) -> Result<Vec<u8>, String> {
    let fut = async {
        let mut res = send_https_get_with_redirects(url, accept).await?;
        let mut out = Vec::new();
        while let Some(frame_res) = res.body_mut().frame().await {
            let frame = frame_res.map_err(|e| format!("Response read failed: {e}"))?;
            if let Some(chunk) = frame.data_ref() {
                if out.len().saturating_add(chunk.len()) > max_bytes {
                    return Err("Response exceeded maximum allowed size".to_string());
                }
                out.extend_from_slice(chunk);
            }
        }
        Ok::<Vec<u8>, String>(out)
    };
    tokio::time::timeout(Duration::from_secs(timeout_secs), fut)
        .await
        .map_err(|_| format!("Request timed out after {timeout_secs}s"))?
}

/// Zero-telemetry GET to the Vela latest-release endpoint with a 10s timeout.
pub async fn fetch_latest_release() -> Result<LatestReleaseResponse, String> {
    let body = fetch_https_bytes(
        LATEST_RELEASE_URL,
        "application/json",
        CHECK_TIMEOUT_SECS,
        MAX_JSON_BYTES,
    )
    .await?;
    serde_json::from_slice::<LatestReleaseResponse>(&body)
        .map_err(|e| format!("Invalid release metadata JSON: {e}"))
}

/// Fetches `SHA256SUMS.txt` over HTTPS (following redirects) with a 10s timeout.
pub async fn fetch_checksums_text(url: &str) -> Result<String, String> {
    let body = fetch_https_bytes(
        url,
        "text/plain, */*",
        CHECK_TIMEOUT_SECS,
        MAX_CHECKSUMS_BYTES,
    )
    .await?;
    String::from_utf8(body).map_err(|e| format!("Invalid UTF-8 in SHA256SUMS.txt: {e}"))
}

/// Streams an HTTPS release asset to `dest_path` while computing its SHA-256 incrementally.
/// Emits throttled progress callbacks `(downloaded_bytes, total_bytes, pct)`.
/// On any failure, deletes `dest_path` before returning `Err`.
pub async fn download_file_with_sha256<F>(
    url: &str,
    dest_path: &Path,
    expected_size: Option<u64>,
    mut on_progress: F,
) -> Result<(u64, String), String>
where
    F: FnMut(u64, u64, u8),
{
    if let Some(parent) = dest_path.parent() {
        tokio::fs::create_dir_all(parent)
            .await
            .map_err(|e| format!("Failed to create temp update directory: {e}"))?;
    }
    let _ = tokio::fs::remove_file(dest_path).await;

    let download_res = tokio::time::timeout(Duration::from_secs(DOWNLOAD_TIMEOUT_SECS), async {
        let mut res = send_https_get_with_redirects(url, "application/octet-stream, */*").await?;
        let header_len = res
            .headers()
            .get(hyper::header::CONTENT_LENGTH)
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.trim().parse::<u64>().ok())
            .filter(|&n| n > 0);
        let total = header_len.or(expected_size).unwrap_or(0);

        let mut file = tokio::fs::File::create(dest_path)
            .await
            .map_err(|e| format!("Failed to create installer file: {e}"))?;
        let mut hasher = Sha256::new();
        let mut downloaded: u64 = 0;
        let mut last_emit = Instant::now();
        let mut last_pct: u8 = 0;

        while let Some(frame_res) = res.body_mut().frame().await {
            let frame = frame_res.map_err(|e| format!("Download stream error: {e}"))?;
            if let Some(chunk) = frame.data_ref() {
                if chunk.is_empty() {
                    continue;
                }
                file.write_all(chunk)
                    .await
                    .map_err(|e| format!("Failed writing installer file: {e}"))?;
                hasher.update(chunk);
                downloaded = downloaded.saturating_add(chunk.len() as u64);

                let pct = if total > 0 {
                    ((downloaded.saturating_mul(100)) / total).min(100) as u8
                } else {
                    0
                };
                if last_emit.elapsed() >= Duration::from_millis(PROGRESS_EMIT_INTERVAL_MS)
                    || pct >= last_pct.saturating_add(2)
                {
                    on_progress(downloaded, total, pct);
                    last_emit = Instant::now();
                    last_pct = pct;
                }
            }
        }

        file.flush()
            .await
            .map_err(|e| format!("Failed flushing installer file: {e}"))?;
        file.sync_all()
            .await
            .map_err(|e| format!("Failed syncing installer file: {e}"))?;
        drop(file);

        let final_total = if total > 0 { total } else { downloaded };
        on_progress(downloaded, final_total, 100);
        let digest = hex::encode(hasher.finalize());
        Ok::<(u64, String), String>((downloaded, digest))
    })
    .await
    .map_err(|_| format!("Installer download timed out after {DOWNLOAD_TIMEOUT_SECS}s"))?;

    match download_res {
        Ok(ok) => Ok(ok),
        Err(err) => {
            let _ = tokio::fs::remove_file(dest_path).await;
            Err(err)
        }
    }
}
