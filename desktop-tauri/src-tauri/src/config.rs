use crate::protocol::{ports, DeviceKind, PairedDeviceRecord};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::net::Ipv4Addr;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct DesktopConfig {
    pub token: String,
    pub device_id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub lan_ip: String,
    pub tailscale_ip: String,
    pub http_port: u16,
    pub https_port: u16,
    pub accent_color: String,
    pub signaling_urls: Vec<String>,
    pub vault_urls: Vec<String>,
    pub drop_dir: PathBuf,
    pub default_drop_dir: PathBuf,
    pub auto_clipboard_sync: bool,
    pub auto_open_received: bool,
    pub sort_by_category: bool,
    pub ble_proximity_enabled: bool,
    pub start_on_login: bool,
    pub start_on_login_configured: bool,
    pub auto_check_updates: bool,
    pub sound_enabled: bool,
    pub sound_volume: u8,
    pub clipboard_sound_enabled: bool,
    pub tab_handoff_enabled: bool,
    pub tab_handoff_token: String,
    pub wireless_adb_enabled: bool,
    pub wireless_adb_auto_connect: bool,
    pub universal_control_enabled: bool,
    pub universal_control_edge: String,
    pub universal_control_sensitivity: f32,
    pub last_update_check_at: Option<u64>,
    pub dismissed_update_version: Option<String>,
    pub active_target_id: Option<String>,
    pub config_path: PathBuf,
    pub paired_path: PathBuf,
    pub tls_cert_path: PathBuf,
    pub tls_key_path: PathBuf,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredConfig {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub token: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub device_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub lan_ip: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tailscale_ip: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub http_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub accent_color: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub signaling_urls: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub vault_urls: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub drop_dir: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auto_clipboard_sync: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auto_open_received: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sort_by_category: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ble_proximity_enabled: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub start_on_login: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub auto_check_updates: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sound_enabled: Option<bool>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "deserialize_opt_sound_volume"
    )]
    pub sound_volume: Option<u8>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub clipboard_sound_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tab_handoff_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tab_handoff_token: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wireless_adb_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wireless_adb_auto_connect: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub universal_control_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub universal_control_edge: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub universal_control_sensitivity: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_update_check_at: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dismissed_update_version: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub active_target_id: Option<String>,
}

pub const DEFAULT_SOUND_VOLUME: u8 = 40;

pub fn clamp_sound_volume(volume: u8) -> u8 {
    volume.min(100)
}

pub fn resolve_sound_volume(stored_volume: Option<u8>) -> u8 {
    clamp_sound_volume(stored_volume.unwrap_or(DEFAULT_SOUND_VOLUME))
}

fn deserialize_opt_sound_volume<'de, D>(deserializer: D) -> Result<Option<u8>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let raw = Option::<i64>::deserialize(deserializer)?;
    Ok(raw.map(|v| clamp_sound_volume(v.clamp(0, 100) as u8)))
}

pub fn resolve_start_on_login_default(stored_pref: Option<bool>) -> bool {
    #[cfg(windows)]
    {
        stored_pref.unwrap_or(true)
    }
    #[cfg(not(windows))]
    {
        stored_pref.unwrap_or(false)
    }
}

pub fn is_dev_build_exe_path(path: &Path) -> bool {
    let norm = path.to_string_lossy().replace('\\', "/").to_ascii_lowercase();
    norm.contains("/target/debug/") || norm.contains("/target/release/")
}

pub fn is_tailscale_ip(ip: &str) -> bool {
    let Ok(addr) = ip.trim().parse::<Ipv4Addr>() else {
        return false;
    };
    let [a, b, _, _] = addr.octets();
    a == 100 && (64..=127).contains(&b)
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
    const PATTERNS: &[&str] = &[
        "vethernet",
        "wsl",
        "docker",
        "hyper-v",
        "vmware",
        "virtualbox",
        "utun",
        "vgate",
        "tailscale",
        "loopback",
        "nordlynx",
        "zerotier",
        "wireguard",
        "wintun",
        "openvpn",
        "hamachi",
        "radmin",
        "bluetooth",
        "tap-windows",
    ];
    if PATTERNS.iter().any(|p| lower.contains(p)) {
        return true;
    }
    // Check standalone wg0/wg1 etc.
    lower.split(|c: char| !c.is_alphanumeric()).any(|tok| {
        tok == "wg"
            || (tok.starts_with("wg")
                && tok.len() > 2
                && tok[2..].bytes().all(|b| b.is_ascii_digit()))
    })
}

pub fn detect_local_ips() -> (String, String) {
    let mut preferred_lan = String::new();
    let mut fallback_lan = String::new();
    let mut tailscale_ip = String::new();

    if let Ok(ifaces) = if_addrs::get_if_addrs() {
        for iface in ifaces {
            if iface.is_loopback() {
                continue;
            }
            let std::net::IpAddr::V4(v4) = iface.ip() else {
                continue;
            };
            let ip = v4.to_string();
            if is_tailscale_ip(&ip) {
                if tailscale_ip.is_empty() || iface.name.to_ascii_lowercase().contains("tailscale") {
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

    let lan = if !preferred_lan.is_empty() {
        preferred_lan
    } else {
        fallback_lan
    };
    (lan, tailscale_ip)
}

pub fn load_config() -> DesktopConfig {
    let app_data = std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .or_else(dirs::config_dir)
        .unwrap_or_else(|| {
            dirs::home_dir()
                .unwrap_or_else(|| PathBuf::from("."))
                .join("AppData")
                .join("Roaming")
        });
    let legacy_dir = app_data.join("FluxBeam");
    let config_dir = app_data.join("Vela");
    let config_path = config_dir.join("config.json");
    let paired_path = config_dir.join("paired.json");
    let default_drop_dir = default_drop_dir();

    // One-time auto-migration from legacy %APPDATA%\FluxBeam -> %APPDATA%\Vela
    if !config_dir.exists() && legacy_dir.exists() {
        if fs::create_dir_all(&config_dir).is_ok() {
            let legacy_paired = legacy_dir.join("paired.json");
            if legacy_paired.exists() {
                let _ = fs::copy(&legacy_paired, &paired_path);
            }
            let legacy_cfg = legacy_dir.join("config.json");
            if legacy_cfg.exists() {
                if let Ok(raw) = fs::read_to_string(&legacy_cfg) {
                    if let Ok(mut parsed) = serde_json::from_str::<StoredConfig>(&raw) {
                        if let Some(ref dd) = parsed.drop_dir {
                            let norm = dd.trim().replace('\\', "/").to_ascii_lowercase();
                            if norm.ends_with("/downloads/fluxbeam")
                                || norm.ends_with("/downloads/fluxbeam/")
                            {
                                parsed.drop_dir = Some(default_drop_dir.to_string_lossy().into_owned());
                            }
                        }
                        if let Ok(json) = serde_json::to_string_pretty(&parsed) {
                            let _ = fs::write(&config_path, json);
                        }
                    } else {
                        let _ = fs::copy(&legacy_cfg, &config_path);
                    }
                }
            }
        }
    }

    // One-time auto-migration from legacy ~/.config/veladrop -> ~/.config/Vela on Linux
    #[cfg(target_os = "linux")]
    {
        let linux_legacy_dir = app_data.join("veladrop");
        if !config_dir.exists() && linux_legacy_dir.exists() {
            if fs::create_dir_all(&config_dir).is_ok() {
                let lp = linux_legacy_dir.join("paired.json");
                if lp.exists() {
                    let _ = fs::copy(&lp, &paired_path);
                }
                let lc = linux_legacy_dir.join("config.json");
                if lc.exists() {
                    let _ = fs::copy(&lc, &config_path);
                }
            }
        }
    }

    let mut stored: StoredConfig = fs::read_to_string(&config_path)
        .ok()
        .and_then(|raw| serde_json::from_str(&raw).ok())
        .unwrap_or_default();

    let mut dirty = false;
    let device_id = stored
        .device_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| {
            dirty = true;
            let mut b = [0u8; 4];
            rand::thread_rng().fill_bytes(&mut b);
            format!("pc-{}", hex::encode(b))
        });

    let name = stored
        .name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| {
            dirty = true;
            hostname::get()
                .ok()
                .and_then(|h| h.into_string().ok())
                .filter(|s| !s.trim().is_empty())
                .unwrap_or_else(|| "Windows PC".to_string())
        });

    let tab_handoff_token = stored
        .tab_handoff_token
        .as_deref()
        .map(str::trim)
        .filter(|s| crate::tab_handoff::is_valid_tab_handoff_token(s))
        .map(str::to_string)
        .unwrap_or_else(|| {
            dirty = true;
            crate::tab_handoff::generate_tab_handoff_token()
        });

    if dirty {
        stored.device_id = Some(device_id.clone());
        stored.name = Some(name.clone());
        stored.tab_handoff_token = Some(tab_handoff_token.clone());
        save_user_preference(
            &config_path,
            StoredConfig {
                device_id: Some(device_id.clone()),
                name: Some(name.clone()),
                tab_handoff_token: Some(tab_handoff_token.clone()),
                ..Default::default()
            },
        );
    }

    let (det_lan, det_ts) = detect_local_ips();
    let token = stored
        .token
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| {
            std::env::var("VELA_TOKEN")
                .ok()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_default();

    let drop_dir = stored
        .drop_dir
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .filter(|p| validate_writable_dir(p).is_ok())
        .unwrap_or_else(|| {
            let _ = fs::create_dir_all(&default_drop_dir);
            default_drop_dir.clone()
        });

    let http_port = stored.http_port.unwrap_or(ports::DESKTOP);
    let https_port = http_port.saturating_add(ports::HTTPS_PORT_OFFSET);
    let tls_cert_path = config_dir.join("tls-cert.pem");
    let tls_key_path = config_dir.join("tls-key.pem");

    DesktopConfig {
        token,
        device_id,
        name,
        kind: DeviceKind::Pc,
        lan_ip: stored
            .lan_ip
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or(det_lan),
        tailscale_ip: stored
            .tailscale_ip
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or(det_ts),
        http_port,
        https_port,
        accent_color: stored
            .accent_color
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "#0A59F7".to_string()),
        signaling_urls: stored
            .signaling_urls
            .unwrap_or_default()
            .into_iter()
            .filter(|s| !s.trim().is_empty())
            .collect(),
        vault_urls: stored
            .vault_urls
            .unwrap_or_default()
            .into_iter()
            .filter(|s| !s.trim().is_empty())
            .collect(),
        drop_dir,
        default_drop_dir,
        auto_clipboard_sync: stored.auto_clipboard_sync.unwrap_or(true),
        auto_open_received: stored.auto_open_received.unwrap_or(true),
        sort_by_category: stored.sort_by_category.unwrap_or(true),
        ble_proximity_enabled: stored.ble_proximity_enabled.unwrap_or(true),
        start_on_login: resolve_start_on_login_default(stored.start_on_login),
        start_on_login_configured: stored.start_on_login.is_some(),
        auto_check_updates: stored.auto_check_updates.unwrap_or(true),
        sound_enabled: stored.sound_enabled.unwrap_or(true),
        sound_volume: resolve_sound_volume(stored.sound_volume),
        clipboard_sound_enabled: stored.clipboard_sound_enabled.unwrap_or(false),
        tab_handoff_enabled: stored.tab_handoff_enabled.unwrap_or(true),
        tab_handoff_token,
        wireless_adb_enabled: stored.wireless_adb_enabled.unwrap_or(false),
        wireless_adb_auto_connect: stored.wireless_adb_auto_connect.unwrap_or(true),
        universal_control_enabled: stored.universal_control_enabled.unwrap_or(false),
        universal_control_edge: crate::universal_control::UniversalControlEdge::parse(
            stored
                .universal_control_edge
                .as_deref()
                .unwrap_or(crate::universal_control::DEFAULT_UC_EDGE),
        )
        .as_str()
        .to_string(),
        universal_control_sensitivity: crate::universal_control::clamp_uc_sensitivity(
            stored
                .universal_control_sensitivity
                .unwrap_or(crate::universal_control::DEFAULT_UC_SENSITIVITY),
        ),
        last_update_check_at: stored.last_update_check_at,
        dismissed_update_version: stored
            .dismissed_update_version
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string),
        active_target_id: stored.active_target_id,
        config_path,
        paired_path,
        tls_cert_path,
        tls_key_path,
    }
}

pub fn load_paired_devices(paired_path: &Path) -> Vec<PairedDeviceRecord> {
    let Ok(raw) = fs::read_to_string(paired_path) else {
        return Vec::new();
    };
    let Ok(list) = serde_json::from_str::<Vec<PairedDeviceRecord>>(&raw) else {
        return Vec::new();
    };
    // Deduplicate ghosts by device_id (keep latest paired_at)
    let mut by_id: HashMap<String, PairedDeviceRecord> = HashMap::new();
    for rec in list {
        if rec.device_id.is_empty() || rec.shared_secret.is_empty() {
            continue;
        }
        match by_id.get(&rec.device_id) {
            Some(prev) if prev.paired_at > rec.paired_at => {}
            _ => {
                by_id.insert(rec.device_id.clone(), rec);
            }
        }
    }
    let mut out: Vec<PairedDeviceRecord> = by_id.into_values().collect();
    out.sort_by(|a, b| b.paired_at.cmp(&a.paired_at));
    out
}

pub fn save_paired_devices(paired_path: &Path, list: &[PairedDeviceRecord]) {
    if let Some(parent) = paired_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(json) = serde_json::to_string_pretty(list) {
        let _ = fs::write(paired_path, json);
    }
}

pub fn save_user_preference(config_path: &Path, patch: StoredConfig) {
    if let Some(parent) = config_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let mut current: serde_json::Map<String, serde_json::Value> = fs::read_to_string(config_path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default();
    if let Ok(serde_json::Value::Object(patch_map)) = serde_json::to_value(patch) {
        for (k, v) in patch_map {
            current.insert(k, v);
        }
    }
    if let Ok(json) = serde_json::to_string_pretty(&serde_json::Value::Object(current)) {
        let _ = fs::write(config_path, json);
    }
}

pub fn default_drop_dir() -> PathBuf {
    dirs::download_dir()
        .unwrap_or_else(|| {
            dirs::home_dir()
                .unwrap_or_else(|| PathBuf::from("."))
                .join("Downloads")
        })
        .join("Vela")
}

pub fn validate_writable_dir(dir: &Path) -> Result<PathBuf, String> {
    if dir.as_os_str().is_empty() {
        return Err("Save folder path is empty".to_string());
    }
    fs::create_dir_all(dir).map_err(|e| format!("Cannot access folder: {e}"))?;
    let meta = fs::metadata(dir).map_err(|e| format!("Cannot inspect folder: {e}"))?;
    if !meta.is_dir() {
        return Err("Selected path is not a folder".to_string());
    }
    let probe = dir.join(format!(".vela-write-probe-{}.tmp", uuid::Uuid::new_v4()));
    fs::write(&probe, b"1").map_err(|e| format!("Selected folder is not writable: {e}"))?;
    let _ = fs::remove_file(&probe);
    Ok(dir.to_path_buf())
}

pub fn remove_user_preference_key(config_path: &Path, key: &str) {
    let Ok(raw) = fs::read_to_string(config_path) else {
        return;
    };
    let Ok(mut current) = serde_json::from_str::<serde_json::Map<String, serde_json::Value>>(&raw)
    else {
        return;
    };
    if current.remove(key).is_some() {
        if let Ok(json) = serde_json::to_string_pretty(&serde_json::Value::Object(current)) {
            let _ = fs::write(config_path, json);
        }
    }
}

pub fn ensure_unique_path(dir: &Path, raw_name: &str) -> PathBuf {
    let _ = fs::create_dir_all(dir);
    let safe = crate::protocol::sanitize_filename(raw_name);
    let candidate = dir.join(&safe);
    if !candidate.exists() {
        return candidate;
    }
    let p = Path::new(&safe);
    let stem = p
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("beam-file");
    let ext = p
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| format!(".{}", e))
        .unwrap_or_default();
    for i in 1..10_000 {
        let next = dir.join(format!("{} ({}){}", stem, i, ext));
        if !next.exists() {
            return next;
        }
    }
    dir.join(format!("{}-{}{}", stem, crate::protocol::now_ms(), ext))
}
