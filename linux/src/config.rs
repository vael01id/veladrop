use std::fs;
use std::net::Ipv4Addr;
use std::path::{Path, PathBuf};

use rand::RngCore;
use serde::{Deserialize, Serialize};

use crate::protocol::{PairedDeviceRecord, PORT_DESKTOP};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredConfig {
    pub device_id: String,
    pub name: String,
    #[serde(default)]
    pub token: String,
    #[serde(default = "default_port")]
    pub http_port: u16,
    #[serde(default = "default_accent")]
    pub accent_color: String,
    pub drop_dir: String,
    #[serde(default = "default_true")]
    pub auto_clipboard_sync: bool,
    #[serde(default = "default_true")]
    pub auto_open_received: bool,
    #[serde(default = "default_true")]
    pub sort_by_category: bool,
    #[serde(default)]
    pub start_on_login: bool,
    #[serde(default)]
    pub dark_theme: Option<bool>,
    #[serde(default)]
    pub active_target_id: Option<String>,
}

fn default_port() -> u16 {
    PORT_DESKTOP
}

fn default_accent() -> String {
    "#0A59F7".to_string()
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone)]
pub struct AppConfig {
    pub stored: StoredConfig,
    pub lan_ip: String,
    pub tailscale_ip: String,
    pub config_path: PathBuf,
    pub paired_path: PathBuf,
}

pub fn xdg_config_home() -> PathBuf {
    if let Ok(val) = std::env::var("XDG_CONFIG_HOME") {
        let trimmed = val.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed);
        }
    }
    home_dir().join(".config")
}

pub fn home_dir() -> PathBuf {
    std::env::var("HOME")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/tmp"))
}

pub fn linux_config_dir() -> PathBuf {
    xdg_config_home().join("veladrop")
}

pub fn parse_xdg_download_dir(user_dirs_content: &str, home: &Path) -> Option<PathBuf> {
    for raw in user_dirs_content.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some(rest) = line.strip_prefix("XDG_DOWNLOAD_DIR") {
            let rest = rest.trim_start();
            if let Some(val_part) = rest.strip_prefix('=') {
                let val = val_part.trim().trim_matches('"').trim_matches('\'');
                let home_str = home.to_string_lossy();
                let expanded = if val == "$HOME" || val == "${HOME}" {
                    home_str.to_string()
                } else if let Some(suffix) = val.strip_prefix("$HOME/") {
                    format!("{}/{}", home_str.trim_end_matches('/'), suffix)
                } else if let Some(suffix) = val.strip_prefix("${HOME}/") {
                    format!("{}/{}", home_str.trim_end_matches('/'), suffix)
                } else {
                    val.to_string()
                };
                let p = PathBuf::from(expanded);
                if p.is_absolute() {
                    return Some(p);
                }
            }
        }
    }
    None
}

pub fn linux_downloads_dir() -> PathBuf {
    let home = home_dir();
    let user_dirs = xdg_config_home().join("user-dirs.dirs");
    let base = fs::read_to_string(&user_dirs)
        .ok()
        .and_then(|c| parse_xdg_download_dir(&c, &home))
        .unwrap_or_else(|| home.join("Downloads"));
    base.join("Vela")
}

pub fn is_tailscale_ip(ip: &str) -> bool {
    let Ok(addr) = ip.trim().parse::<Ipv4Addr>() else {
        return false;
    };
    let o = addr.octets();
    o[0] == 100 && (64..=127).contains(&o[1])
}

pub fn is_genuine_lan_ip(ip: &str) -> bool {
    let clean = ip.trim();
    if clean.is_empty() || is_tailscale_ip(clean) {
        return false;
    }
    let Ok(addr) = clean.parse::<Ipv4Addr>() else {
        return false;
    };
    let [a, b, _, _] = addr.octets();
    if a == 127 || a == 0 || (a == 169 && b == 254) {
        return false;
    }
    (a == 192 && b == 168) || a == 10 || (a == 172 && (16..=31).contains(&b))
}

pub fn is_virtual_adapter(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    if lower == "lo" {
        return true;
    }
    const PREFIXES: &[&str] = &[
        "br-",
        "veth",
        "virbr",
        "podman",
        "cni",
        "flannel",
        "lxc",
        "waydroid",
        "docker",
        "tailscale",
        "tun",
        "tap",
        "wg",
        "utun",
        "nordlynx",
        "zerotier",
        "vmnet",
        "vboxnet",
    ];
    PREFIXES.iter().any(|p| lower.starts_with(p))
}

pub fn detect_local_ips() -> (String, String) {
    let mut preferred_lan = String::new();
    let mut fallback_lan = String::new();
    let mut tailscale_ip = String::new();

    if let Ok(addrs) = if_addrs::get_if_addrs() {
        for iface in addrs {
            if iface.is_loopback() {
                continue;
            }
            if let if_addrs::IfAddr::V4(v4) = iface.addr {
                let ip = v4.ip.to_string();
                if is_tailscale_ip(&ip) {
                    if tailscale_ip.is_empty() || iface.name.to_ascii_lowercase().contains("tailscale")
                    {
                        tailscale_ip = ip;
                    }
                    continue;
                }
                if ip.starts_with("169.254.") {
                    continue;
                }
                if !is_virtual_adapter(&iface.name) {
                    if ip.starts_with("192.168.") {
                        preferred_lan = ip;
                    } else if fallback_lan.is_empty()
                        && (ip.starts_with("10.") || ip.starts_with("172."))
                    {
                        fallback_lan = ip;
                    }
                }
            }
        }
    }

    let lan = if !preferred_lan.is_empty() {
        preferred_lan
    } else {
        fallback_lan
    };
    (lan, tailscale_ip)
}

pub fn load_config() -> AppConfig {
    let cfg_dir = linux_config_dir();
    let config_path = cfg_dir.join("config.json");
    let paired_path = cfg_dir.join("paired.json");
    let default_drop = linux_downloads_dir();

    let mut stored: Option<StoredConfig> = fs::read_to_string(&config_path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok());

    let mut dirty = false;
    let stored = match stored.take() {
        Some(mut s) => {
            if s.device_id.trim().is_empty() {
                s.device_id = generate_device_id();
                dirty = true;
            }
            if s.name.trim().is_empty() {
                s.name = default_hostname();
                dirty = true;
            }
            if s.drop_dir.trim().is_empty() {
                s.drop_dir = default_drop.to_string_lossy().to_string();
                dirty = true;
            }
            s
        }
        None => {
            dirty = true;
            StoredConfig {
                device_id: generate_device_id(),
                name: default_hostname(),
                token: std::env::var("VELA_TOKEN").unwrap_or_default().trim().to_string(),
                http_port: PORT_DESKTOP,
                accent_color: default_accent(),
                drop_dir: default_drop.to_string_lossy().to_string(),
                auto_clipboard_sync: true,
                auto_open_received: true,
                sort_by_category: true,
                start_on_login: false,
                dark_theme: None,
                active_target_id: None,
            }
        }
    };

    let _ = fs::create_dir_all(&stored.drop_dir);
    if dirty {
        save_stored_config(&config_path, &stored);
    }

    let (lan_ip, tailscale_ip) = detect_local_ips();
    AppConfig {
        stored,
        lan_ip,
        tailscale_ip,
        config_path,
        paired_path,
    }
}

pub fn save_stored_config(path: &Path, stored: &StoredConfig) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(json) = serde_json::to_string_pretty(stored) {
        let _ = fs::write(path, json);
    }
}

pub fn load_paired_devices(path: &Path) -> Vec<PairedDeviceRecord> {
    fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str::<Vec<PairedDeviceRecord>>(&s).ok())
        .map(|list| {
            list.into_iter()
                .filter(|d| !d.device_id.is_empty() && !d.shared_secret.is_empty())
                .collect()
        })
        .unwrap_or_default()
}

pub fn save_paired_devices(path: &Path, list: &[PairedDeviceRecord]) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(json) = serde_json::to_string_pretty(list) {
        let _ = fs::write(path, json);
    }
}

fn generate_device_id() -> String {
    let mut buf = [0u8; 4];
    rand::thread_rng().fill_bytes(&mut buf);
    format!("pc-{}", hex::encode(buf))
}

fn default_hostname() -> String {
    hostname::get()
        .ok()
        .and_then(|h| h.into_string().ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Linux PC".to_string())
}

pub fn classify_file_category(filename: &str, mime: &str) -> &'static str {
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| format!(".{}", e.to_ascii_lowercase()))
        .unwrap_or_default();
    let clean_mime = mime.split(';').next().unwrap_or("").trim().to_ascii_lowercase();

    const IMAGES: &[&str] = &[
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".svg", ".ico",
        ".avif", ".tiff", ".arw", ".dng", ".cr2", ".cr3", ".nef", ".raf", ".orf", ".rw2", ".pef",
        ".srw", ".raw",
    ];
    const VIDEOS: &[&str] = &[
        ".mp4", ".mov", ".mkv", ".webm", ".avi", ".m4v", ".3gp", ".flv", ".wmv", ".mts", ".m2ts",
        ".ts", ".mpg", ".mpeg", ".mxf",
    ];
    const AUDIO: &[&str] = &[".mp3", ".wav", ".flac", ".m4a", ".aac", ".ogg", ".opus", ".wma"];
    const DOCS: &[&str] = &[
        ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".md", ".csv", ".json",
        ".xml", ".rtf", ".odt", ".ods", ".odp", ".epub", ".log", ".yaml", ".yml",
    ];
    const ARCHIVES: &[&str] = &[
        ".zip", ".rar", ".7z", ".tar", ".gz", ".tgz", ".bz2", ".xz", ".zst", ".iso",
    ];
    const APPS: &[&str] = &[
        ".apk", ".apks", ".xapk", ".exe", ".msi", ".msix", ".dmg", ".deb", ".rpm", ".appimage",
        ".flatpak",
    ];

    if IMAGES.contains(&ext.as_str()) || clean_mime.starts_with("image/") {
        return "Images";
    }
    if VIDEOS.contains(&ext.as_str()) || clean_mime.starts_with("video/") {
        return "Videos";
    }
    if AUDIO.contains(&ext.as_str()) || clean_mime.starts_with("audio/") {
        return "Audio";
    }
    if ARCHIVES.contains(&ext.as_str()) {
        return "Archives";
    }
    if APPS.contains(&ext.as_str()) {
        return "Apps";
    }
    if DOCS.contains(&ext.as_str())
        || clean_mime.starts_with("text/")
        || clean_mime == "application/pdf"
        || clean_mime == "application/rtf"
        || clean_mime == "application/json"
        || clean_mime == "application/xml"
        || clean_mime.contains("officedocument")
        || clean_mime.contains("opendocument")
    {
        return "Documents";
    }
    "Others"
}

pub fn sanitize_filename(raw: &str) -> String {
    let raw_trimmed = raw.trim();
    if raw_trimmed.is_empty() || raw_trimmed == "." || raw_trimmed == ".." {
        return format!("beam-{}.bin", chrono::Utc::now().timestamp_millis());
    }
    let base = Path::new(raw_trimmed)
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("beam-file");
    let cleaned: String = base
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') || (c as u32) < 32
            {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        return format!("beam-{}.bin", chrono::Utc::now().timestamp_millis());
    }
    trimmed.chars().take(180).collect()
}

pub fn unique_file_path(dir: &Path, filename: &str) -> (String, PathBuf) {
    let _ = fs::create_dir_all(dir);
    let safe = sanitize_filename(filename);
    let path_obj = Path::new(&safe);
    let stem = path_obj
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("beam");
    let ext = path_obj
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| format!(".{}", e))
        .unwrap_or_default();

    let mut candidate = safe.clone();
    let mut full = dir.join(&candidate);
    let mut idx = 1usize;
    while full.exists() {
        candidate = format!("{} ({}){}", stem, idx, ext);
        full = dir.join(&candidate);
        idx += 1;
    }
    (candidate, full)
}

pub fn is_image_mime(mime: &str, filename: &str) -> bool {
    let clean = mime.split(';').next().unwrap_or("").trim().to_ascii_lowercase();
    if clean.starts_with("image/") {
        return true;
    }
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.to_ascii_lowercase())
        .unwrap_or_default();
    matches!(
        ext.as_str(),
        "jpg" | "jpeg" | "png" | "webp" | "gif" | "bmp" | "avif" | "heic" | "heif" | "ico"
    )
}

pub fn apply_autostart(enabled: bool) {
    let autostart_dir = xdg_config_home().join("autostart");
    let desktop_path = autostart_dir.join("veladrop.desktop");

    if !enabled {
        let _ = fs::remove_file(desktop_path);
        return;
    }

    let (exec, icon) = if std::env::var("FLATPAK_ID").is_ok() || Path::new("/.flatpak-info").exists()
    {
        (
            "flatpak run io.github.vael01id.veladrop --background".to_string(),
            "io.github.vael01id.veladrop".to_string(),
        )
    } else if let Ok(appimage) = std::env::var("APPIMAGE") {
        (
            format!("\"{}\" --background", appimage),
            "com.veladrop.desktop".to_string(),
        )
    } else if Path::new("/usr/bin/veladrop").exists() {
        (
            "/usr/bin/veladrop --background".to_string(),
            "com.veladrop.desktop".to_string(),
        )
    } else if let Ok(exe) = std::env::current_exe() {
        (
            format!("\"{}\" --background", exe.to_string_lossy()),
            "com.veladrop.desktop".to_string(),
        )
    } else {
        (
            "veladrop --background".to_string(),
            "com.veladrop.desktop".to_string(),
        )
    };

    let _ = fs::create_dir_all(&autostart_dir);
    let content = format!(
        "[Desktop Entry]\nType=Application\nName=Vela\nComment=Celestial P2P file & clipboard bridge\nExec={}\nIcon={}\nTerminal=false\nStartupNotify=false\nX-GNOME-Autostart-enabled=true\n",
        exec, icon
    );
    let _ = fs::write(desktop_path, content);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ip_classification() {
        assert!(is_tailscale_ip("100.64.0.1"));
        assert!(is_tailscale_ip("100.127.255.254"));
        assert!(!is_tailscale_ip("192.168.1.10"));
        assert!(is_genuine_lan_ip("192.168.1.42"));
        assert!(is_genuine_lan_ip("10.0.0.5"));
        assert!(is_genuine_lan_ip("172.16.0.1"));
        assert!(!is_genuine_lan_ip("100.64.0.1"));
        assert!(!is_genuine_lan_ip("127.0.0.1"));
        assert!(!is_genuine_lan_ip("169.254.1.2"));
    }

    #[test]
    fn test_category_classification() {
        assert_eq!(classify_file_category("photo.jpg", ""), "Images");
        assert_eq!(classify_file_category("clip.mkv", ""), "Videos");
        assert_eq!(classify_file_category("track.flac", ""), "Audio");
        assert_eq!(classify_file_category("notes.pdf", ""), "Documents");
        assert_eq!(classify_file_category("bundle.tar.zst", ""), "Archives");
        assert_eq!(classify_file_category("app.AppImage", ""), "Apps");
        assert_eq!(classify_file_category("data.bin", ""), "Others");
    }

    #[test]
    fn test_parse_user_dirs() {
        let home = PathBuf::from("/home/syid");
        let content = "# comment\nXDG_DOWNLOAD_DIR=\"$HOME/Unduhan\"\n";
        assert_eq!(
            parse_xdg_download_dir(content, &home),
            Some(PathBuf::from("/home/syid/Unduhan"))
        );
    }

    #[test]
    fn test_sanitize_filename() {
        assert_eq!(sanitize_filename("../evil:name?.png"), "evil_name_.png");
        assert!(sanitize_filename("..").ends_with(".bin"));
    }
}
