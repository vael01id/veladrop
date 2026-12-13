//! Milestone 6: Optional Permanent Wireless ADB Auto-Connect (Non-Root, Opt-In).
//! Zero idle overhead: default OFF, binds zero sockets and spawns zero tasks until enabled.
//! Pure Rust RFC 6762/6763 mDNS browser for `_adb-tls-pairing._tcp.local` and
//! `_adb-tls-connect._tcp.local` with QR + 6-digit pairing and auto-reconnect.

use crate::config::detect_local_ips;
use crate::protocol::{now_ms, OkResult};
use qrcode::{render::svg, EcLevel, QrCode};
use rand::Rng;
use serde::{Deserialize, Serialize};
use socket2::{Domain, Protocol, Socket, Type};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;
use tokio::net::UdpSocket;
use tokio::sync::Notify;

pub const MDNS_MULTICAST_V4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 251);
pub const MDNS_PORT: u16 = 5353;
pub const ADB_PAIRING_SERVICE: &str = "_adb-tls-pairing._tcp.local";
pub const ADB_CONNECT_SERVICE: &str = "_adb-tls-connect._tcp.local";
pub const QR_PAIRING_TTL_MS: u64 = 120_000;
pub const ENDPOINT_STALE_MS: u64 = 90_000;
pub const AUTO_CONNECT_COOLDOWN_MS: u64 = 20_000;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WirelessAdbEndpoint {
    pub instance_name: String,
    /// "pairing" | "connect"
    pub service_kind: String,
    pub ip: String,
    pub port: u16,
    pub last_seen: u64,
}

impl WirelessAdbEndpoint {
    pub fn address(&self) -> String {
        format!("{}:{}", self.ip, self.port)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WirelessAdbQrSession {
    pub service_name: String,
    pub password: String,
    pub payload: String,
    pub qr_svg: String,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WirelessAdbSnapshot {
    pub enabled: bool,
    pub auto_connect: bool,
    pub adb_available: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub adb_path: Option<String>,
    /// "disabled" | "scanning" | "ready" | "pairing" | "connecting" | "connected" | "adb_missing" | "error"
    pub status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status_detail: Option<String>,
    #[serde(default)]
    pub connected_devices: Vec<String>,
    #[serde(default)]
    pub discovered_connect: Vec<WirelessAdbEndpoint>,
    #[serde(default)]
    pub discovered_pairing: Vec<WirelessAdbEndpoint>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub qr_session: Option<WirelessAdbQrSession>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_error: Option<String>,
}

impl WirelessAdbSnapshot {
    pub fn disabled(auto_connect: bool) -> Self {
        Self {
            enabled: false,
            auto_connect,
            adb_available: false,
            adb_path: None,
            status: "disabled".to_string(),
            status_detail: None,
            connected_devices: Vec::new(),
            discovered_connect: Vec::new(),
            discovered_pairing: Vec::new(),
            qr_session: None,
            last_error: None,
        }
    }
}

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WirelessAdbHintPayload {
    #[serde(default)]
    pub ip: String,
    #[serde(default)]
    pub port: u16,
    #[serde(default)]
    pub from_id: String,
    #[serde(default)]
    pub service_kind: String,
    #[serde(default)]
    pub instance_name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedAdbService {
    pub instance_name: String,
    pub service_kind: &'static str,
    pub ip: Ipv4Addr,
    pub port: u16,
}

pub fn build_qr_pairing_payload(service_name: &str, password: &str) -> String {
    format!("WIFI:T:ADB;S:{service_name};P:{password};;")
}

pub fn generate_qr_session() -> WirelessAdbQrSession {
    let mut rng = rand::thread_rng();
    let suffix: u32 = rng.gen();
    let service_name = format!("studio-{suffix:08x}");
    let code_num: u32 = rng.gen_range(0..1_000_000);
    let password = format!("{code_num:06}");
    let payload = build_qr_pairing_payload(&service_name, &password);
    let qr_svg = QrCode::with_error_correction_level(payload.as_bytes(), EcLevel::M)
        .map(|code| {
            code.render::<svg::Color>()
                .min_dimensions(180, 180)
                .quiet_zone(true)
                .dark_color(svg::Color("#0B0D11"))
                .light_color(svg::Color("#F3F6FA"))
                .build()
        })
        .unwrap_or_default();
    WirelessAdbQrSession {
        service_name,
        password,
        payload,
        qr_svg,
        expires_at: now_ms().saturating_add(QR_PAIRING_TTL_MS),
    }
}

pub fn validate_adb_address(raw: &str) -> Option<(Ipv4Addr, u16)> {
    let trimmed = raw.trim();
    let (host_str, port_str) = trimmed.rsplit_once(':')?;
    let ip: Ipv4Addr = host_str.trim().parse().ok()?;
    if ip.is_unspecified() || ip.is_multicast() || ip.is_broadcast() {
        return None;
    }
    let port: u16 = port_str.trim().parse().ok()?;
    if port == 0 {
        return None;
    }
    Some((ip, port))
}

pub fn validate_pairing_code(raw: &str) -> Option<String> {
    let digits: String = raw.chars().filter(|c| !c.is_whitespace() && *c != '-').collect();
    if digits.len() == 6 && digits.bytes().all(|b| b.is_ascii_digit()) {
        Some(digits)
    } else {
        None
    }
}

/// Builds a minimal RFC 6762 mDNS query packet (`qtype`: 12=PTR, 33=SRV; `unicast_response`: QU bit 0x8001).
pub fn build_mdns_query(fqdn: &str, qtype: u16, unicast_response: bool) -> Vec<u8> {
    let mut out = Vec::with_capacity(64);
    // Transaction ID = 0, Flags = 0 (standard query), QDCOUNT = 1, AN/NS/AR = 0
    out.extend_from_slice(&[0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);
    for label in fqdn.trim_end_matches('.').split('.') {
        let bytes = label.as_bytes();
        if bytes.is_empty() || bytes.len() > 63 {
            continue;
        }
        out.push(bytes.len() as u8);
        out.extend_from_slice(bytes);
    }
    out.push(0x00);
    let qclass: u16 = if unicast_response { 0x8001 } else { 0x0001 };
    out.extend_from_slice(&qtype.to_be_bytes());
    out.extend_from_slice(&qclass.to_be_bytes());
    out
}

/// Builds a minimal RFC 6762 mDNS PTR query packet for a service FQDN
/// (e.g. `_adb-tls-connect._tcp.local`).
pub fn build_mdns_ptr_query(service_fqdn: &str) -> Vec<u8> {
    build_mdns_query(service_fqdn, 12, false)
}

/// Parses `adb mdns services` output lines such as:
/// `studio-1234abcd\t_adb-tls-pairing._tcp\t192.168.1.42:37891`
/// `adb-XYZ\t_adb-tls-connect._tcp\t192.168.1.42:41235`
pub fn parse_adb_mdns_services(output: &str) -> Vec<ParsedAdbService> {
    let mut out = Vec::new();
    for line in output.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty()
            || trimmed.starts_with("List of discovered")
            || trimmed.starts_with('*')
        {
            continue;
        }
        let parts: Vec<&str> = trimmed.split_whitespace().collect();
        if parts.len() < 3 {
            continue;
        }
        let instance_name = parts[0].trim();
        let service_type = parts[1].trim().to_ascii_lowercase();
        let addr_raw = parts[2].trim();
        let service_kind = if service_type.contains("_adb-tls-pairing") {
            "pairing"
        } else if service_type.contains("_adb-tls-connect") {
            "connect"
        } else {
            continue;
        };
        let Some((ip, port)) = validate_adb_address(addr_raw) else {
            continue;
        };
        if !instance_name.is_empty() {
            out.push(ParsedAdbService {
                instance_name: instance_name.to_string(),
                service_kind,
                ip,
                port,
            });
        }
    }
    out
}

/// Extracts PTR instance FQDNs for `_adb-tls-connect._tcp.local` or `_adb-tls-pairing._tcp.local`
/// so the browser can send follow-up SRV queries if a responder omitted Additional records.
pub fn parse_mdns_ptr_targets(packet: &[u8]) -> Vec<String> {
    if packet.len() < 12 {
        return Vec::new();
    }
    let flags = u16::from_be_bytes([packet[2], packet[3]]);
    if (flags & 0x8000) == 0 {
        return Vec::new();
    }
    let qdcount = u16::from_be_bytes([packet[4], packet[5]]) as usize;
    let ancount = u16::from_be_bytes([packet[6], packet[7]]) as usize;
    let nscount = u16::from_be_bytes([packet[8], packet[9]]) as usize;
    let arcount = u16::from_be_bytes([packet[10], packet[11]]) as usize;

    let mut pos = 12usize;
    for _ in 0..qdcount {
        let Some((_, next)) = read_dns_name(packet, pos) else {
            return Vec::new();
        };
        if next + 4 > packet.len() {
            return Vec::new();
        }
        pos = next + 4;
    }

    let total_rr = ancount.saturating_add(nscount).saturating_add(arcount).min(128);
    let mut ptrs = Vec::new();
    for _ in 0..total_rr {
        let Some((_, after_name)) = read_dns_name(packet, pos) else {
            break;
        };
        if after_name + 10 > packet.len() {
            break;
        }
        let rtype = u16::from_be_bytes([packet[after_name], packet[after_name + 1]]);
        let ttl = u32::from_be_bytes([
            packet[after_name + 4],
            packet[after_name + 5],
            packet[after_name + 6],
            packet[after_name + 7],
        ]);
        let rdlen = u16::from_be_bytes([packet[after_name + 8], packet[after_name + 9]]) as usize;
        let rdata_start = after_name + 10;
        let rdata_end = rdata_start.saturating_add(rdlen);
        if rdata_end > packet.len() {
            break;
        }
        pos = rdata_end;
        if ttl == 0 || rtype != 12 {
            continue;
        }
        if let Some((target, _)) = read_dns_name(packet, rdata_start) {
            if classify_adb_instance(&target).is_some() {
                ptrs.push(target);
            }
        }
    }
    ptrs
}

fn read_dns_name(packet: &[u8], start_offset: usize) -> Option<(String, usize)> {
    let mut labels: Vec<String> = Vec::new();
    let mut pos = start_offset;
    let mut jumped = false;
    let mut end_pos = start_offset;
    let mut hops = 0usize;

    loop {
        if pos >= packet.len() || hops > 16 {
            return None;
        }
        let len = packet[pos];
        if len == 0 {
            if !jumped {
                end_pos = pos + 1;
            }
            break;
        }
        if (len & 0xC0) == 0xC0 {
            if pos + 1 >= packet.len() {
                return None;
            }
            let ptr = (((len & 0x3F) as usize) << 8) | (packet[pos + 1] as usize);
            if !jumped {
                end_pos = pos + 2;
                jumped = true;
            }
            pos = ptr;
            hops += 1;
            continue;
        }
        if (len & 0xC0) != 0 {
            return None;
        }
        let l = len as usize;
        let next = pos + 1 + l;
        if next > packet.len() {
            return None;
        }
        labels.push(String::from_utf8_lossy(&packet[pos + 1..next]).into_owned());
        pos = next;
        if !jumped {
            end_pos = pos;
        }
    }
    Some((labels.join("."), end_pos))
}

fn classify_adb_instance(fqdn: &str) -> Option<(String, &'static str)> {
    let trimmed = fqdn.trim_end_matches('.');
    let lower = trimmed.to_ascii_lowercase();
    let connect_suffix = format!(".{ADB_CONNECT_SERVICE}");
    if lower.ends_with(&connect_suffix) {
        let inst_len = trimmed.len().saturating_sub(connect_suffix.len());
        let inst = trimmed[..inst_len].trim().to_string();
        if !inst.is_empty() {
            return Some((inst, "connect"));
        }
    }
    let pairing_suffix = format!(".{ADB_PAIRING_SERVICE}");
    if lower.ends_with(&pairing_suffix) {
        let inst_len = trimmed.len().saturating_sub(pairing_suffix.len());
        let inst = trimmed[..inst_len].trim().to_string();
        if !inst.is_empty() {
            return Some((inst, "pairing"));
        }
    }
    None
}

/// Parses an RFC 6762 mDNS response packet and extracts any `_adb-tls-connect._tcp.local`
/// or `_adb-tls-pairing._tcp.local` SRV endpoints (with A record IP or `src_ip` fallback).
pub fn parse_mdns_response(packet: &[u8], src_ip: Ipv4Addr) -> Vec<ParsedAdbService> {
    if packet.len() < 12 {
        return Vec::new();
    }
    let flags = u16::from_be_bytes([packet[2], packet[3]]);
    // QR bit (0x8000) must be set for responses
    if (flags & 0x8000) == 0 {
        return Vec::new();
    }
    let qdcount = u16::from_be_bytes([packet[4], packet[5]]) as usize;
    let ancount = u16::from_be_bytes([packet[6], packet[7]]) as usize;
    let nscount = u16::from_be_bytes([packet[8], packet[9]]) as usize;
    let arcount = u16::from_be_bytes([packet[10], packet[11]]) as usize;

    let mut pos = 12usize;
    for _ in 0..qdcount {
        let Some((_, next)) = read_dns_name(packet, pos) else {
            return Vec::new();
        };
        if next + 4 > packet.len() {
            return Vec::new();
        }
        pos = next + 4;
    }

    let total_rr = ancount.saturating_add(nscount).saturating_add(arcount).min(128);
    let mut srv_entries: Vec<(String, &'static str, u16, String)> = Vec::new();
    let mut a_records: HashMap<String, Ipv4Addr> = HashMap::new();

    for _ in 0..total_rr {
        let Some((name, after_name)) = read_dns_name(packet, pos) else {
            break;
        };
        if after_name + 10 > packet.len() {
            break;
        }
        let rtype = u16::from_be_bytes([packet[after_name], packet[after_name + 1]]);
        let ttl = u32::from_be_bytes([
            packet[after_name + 4],
            packet[after_name + 5],
            packet[after_name + 6],
            packet[after_name + 7],
        ]);
        let rdlen = u16::from_be_bytes([packet[after_name + 8], packet[after_name + 9]]) as usize;
        let rdata_start = after_name + 10;
        let rdata_end = rdata_start.saturating_add(rdlen);
        if rdata_end > packet.len() {
            break;
        }
        pos = rdata_end;

        if ttl == 0 {
            continue;
        }

        match rtype {
            // A record
            1 if rdlen == 4 => {
                let ip = Ipv4Addr::new(
                    packet[rdata_start],
                    packet[rdata_start + 1],
                    packet[rdata_start + 2],
                    packet[rdata_start + 3],
                );
                if !ip.is_loopback() && !ip.is_unspecified() {
                    a_records.insert(name.trim_end_matches('.').to_ascii_lowercase(), ip);
                }
            }
            // SRV record: priority(2) weight(2) port(2) target(name)
            33 if rdlen >= 7 => {
                if let Some((inst, kind)) = classify_adb_instance(&name) {
                    let port = u16::from_be_bytes([packet[rdata_start + 4], packet[rdata_start + 5]]);
                    if port > 0 {
                        if let Some((target, _)) = read_dns_name(packet, rdata_start + 6) {
                            srv_entries.push((
                                inst,
                                kind,
                                port,
                                target.trim_end_matches('.').to_ascii_lowercase(),
                            ));
                        }
                    }
                }
            }
            _ => {}
        }
    }

    let mut out = Vec::new();
    for (instance_name, service_kind, port, target) in srv_entries {
        let ip = a_records.get(&target).copied().unwrap_or(src_ip);
        if ip.is_unspecified() || ip.is_multicast() {
            continue;
        }
        out.push(ParsedAdbService {
            instance_name,
            service_kind,
            ip,
            port,
        });
    }
    out
}

pub fn find_adb_binary() -> Option<String> {
    if let Ok(env_adb) = std::env::var("VELA_ADB_PATH") {
        let trimmed = env_adb.trim();
        if !trimmed.is_empty() && PathBuf::from(trimmed).is_file() {
            return Some(trimmed.to_string());
        }
    }

    #[cfg(windows)]
    let binary_name = "adb.exe";
    #[cfg(not(windows))]
    let binary_name = "adb";

    if let Some(paths) = std::env::var_os("PATH") {
        for dir in std::env::split_paths(&paths) {
            let candidate = dir.join(binary_name);
            if candidate.is_file() {
                return Some(candidate.to_string_lossy().into_owned());
            }
        }
    }

    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(sdk) = std::env::var("ANDROID_HOME").or_else(|_| std::env::var("ANDROID_SDK_ROOT")) {
        let p = PathBuf::from(sdk).join("platform-tools").join(binary_name);
        candidates.push(p);
    }
    #[cfg(windows)]
    {
        if let Some(local_app) = std::env::var_os("LOCALAPPDATA") {
            candidates.push(
                PathBuf::from(local_app)
                    .join("Android")
                    .join("Sdk")
                    .join("platform-tools")
                    .join("adb.exe"),
            );
        }
        if let Some(home) = dirs::home_dir() {
            candidates.push(
                home.join("Android")
                    .join("Sdk")
                    .join("platform-tools")
                    .join("adb.exe"),
            );
        }
        candidates.push(PathBuf::from(r"C:\platform-tools\adb.exe"));
    }
    #[cfg(not(windows))]
    {
        if let Some(home) = dirs::home_dir() {
            candidates.push(home.join("Android/Sdk/platform-tools/adb"));
        }
        candidates.push(PathBuf::from("/usr/bin/adb"));
        candidates.push(PathBuf::from("/usr/local/bin/adb"));
    }

    for p in candidates {
        if p.is_file() {
            return Some(p.to_string_lossy().into_owned());
        }
    }
    None
}

async fn run_adb_command(adb_path: &str, args: &[&str], timeout_ms: u64) -> Result<String, String> {
    let mut cmd = tokio::process::Command::new(adb_path);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let fut = cmd.output();
    let output = tokio::time::timeout(Duration::from_millis(timeout_ms), fut)
        .await
        .map_err(|_| "ADB command timed out".to_string())?
        .map_err(|e| format!("Failed to launch adb: {e}"))?;

    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    let combined = if stderr.is_empty() {
        stdout
    } else if stdout.is_empty() {
        stderr
    } else {
        format!("{stdout}\n{stderr}")
    };

    if output.status.success() {
        Ok(combined)
    } else {
        Err(if combined.is_empty() {
            format!("adb exited with {}", output.status)
        } else {
            combined
        })
    }
}

pub fn parse_connected_wireless_devices(adb_devices_output: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in adb_devices_output.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with("List of devices") || trimmed.starts_with('*') {
            continue;
        }
        let mut parts = trimmed.split_whitespace();
        let Some(serial) = parts.next() else {
            continue;
        };
        let Some(state) = parts.next() else {
            continue;
        };
        if state == "device" && (serial.contains(':') || serial.contains("_adb-tls-connect")) {
            out.push(serial.to_string());
        }
    }
    out
}

fn bind_mdns_socket() -> Result<UdpSocket, String> {
    let sock2 = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))
        .map_err(|e| format!("mDNS socket create failed: {e}"))?;
    let _ = sock2.set_reuse_address(true);
    #[cfg(all(unix, not(target_os = "solaris"), not(target_os = "illumos")))]
    {
        let _ = sock2.set_reuse_port(true);
    }
    let _ = sock2.set_nonblocking(true);

    let bind_addr = SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, MDNS_PORT);
    sock2
        .bind(&bind_addr.into())
        .map_err(|e| format!("mDNS bind 5353 failed: {e}"))?;

    let (lan_str, _) = detect_local_ips();
    let lan_v4 = lan_str.parse::<Ipv4Addr>().unwrap_or(Ipv4Addr::UNSPECIFIED);
    let _ = sock2.set_multicast_ttl_v4(255);
    let _ = sock2.set_multicast_if_v4(&lan_v4);
    let _ = sock2.join_multicast_v4(&MDNS_MULTICAST_V4, &lan_v4);
    if lan_v4 != Ipv4Addr::UNSPECIFIED {
        let _ = sock2.join_multicast_v4(&MDNS_MULTICAST_V4, &Ipv4Addr::UNSPECIFIED);
    }

    let std_sock: std::net::UdpSocket = sock2.into();
    UdpSocket::from_std(std_sock).map_err(|e| format!("mDNS tokio wrap failed: {e}"))
}

/// Binds an ephemeral UDP socket on the real LAN IPv4 adapter for RFC 6762 QU (Unicast-Response)
/// mDNS queries. Avoids port 5353 conflicts with Windows dnscache and passes stateful firewalls.
fn bind_mdns_unicast_querier() -> Option<UdpSocket> {
    let sock2 = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP)).ok()?;
    let _ = sock2.set_nonblocking(true);
    let (lan_str, _) = detect_local_ips();
    let lan_v4 = lan_str.parse::<Ipv4Addr>().unwrap_or(Ipv4Addr::UNSPECIFIED);
    let bind_addr = SocketAddrV4::new(lan_v4, 0);
    if sock2.bind(&bind_addr.into()).is_err() {
        let fallback = SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0);
        sock2.bind(&fallback.into()).ok()?;
    }
    let _ = sock2.set_multicast_ttl_v4(255);
    if lan_v4 != Ipv4Addr::UNSPECIFIED {
        let _ = sock2.set_multicast_if_v4(&lan_v4);
    }
    let std_sock: std::net::UdpSocket = sock2.into();
    UdpSocket::from_std(std_sock).ok()
}

struct WirelessAdbInner {
    enabled: bool,
    auto_connect: bool,
    adb_path: Option<String>,
    status: String,
    status_detail: Option<String>,
    connected_devices: Vec<String>,
    discovered_connect: HashMap<String, WirelessAdbEndpoint>,
    discovered_pairing: HashMap<String, WirelessAdbEndpoint>,
    qr_session: Option<WirelessAdbQrSession>,
    last_error: Option<String>,
    last_connect_attempt: HashMap<String, u64>,
    qr_pair_in_flight: bool,
    known_phone_ips: Vec<String>,
    hardened_serials: HashMap<String, u64>,
}

pub struct WirelessAdbManager {
    inner: RwLock<WirelessAdbInner>,
    running: AtomicBool,
    run_gen: AtomicU64,
    wake_notify: Arc<Notify>,
    on_change: Arc<dyn Fn(WirelessAdbSnapshot) + Send + Sync>,
}

impl WirelessAdbManager {
    pub fn new<F>(enabled: bool, auto_connect: bool, on_change: F) -> Arc<Self>
    where
        F: Fn(WirelessAdbSnapshot) + Send + Sync + 'static,
    {
        Arc::new(Self {
            inner: RwLock::new(WirelessAdbInner {
                enabled,
                auto_connect,
                adb_path: None,
                status: if enabled { "scanning" } else { "disabled" }.to_string(),
                status_detail: None,
                connected_devices: Vec::new(),
                discovered_connect: HashMap::new(),
                discovered_pairing: HashMap::new(),
                qr_session: None,
                last_error: None,
                last_connect_attempt: HashMap::new(),
                qr_pair_in_flight: false,
                known_phone_ips: Vec::new(),
                hardened_serials: HashMap::new(),
            }),
            running: AtomicBool::new(false),
            run_gen: AtomicU64::new(0),
            wake_notify: Arc::new(Notify::new()),
            on_change: Arc::new(on_change),
        })
    }

    pub fn snapshot(&self) -> WirelessAdbSnapshot {
        let g = self.inner.read().unwrap();
        let now = now_ms();
        let mut connect_list: Vec<WirelessAdbEndpoint> = g
            .discovered_connect
            .values()
            .filter(|e| now.saturating_sub(e.last_seen) < ENDPOINT_STALE_MS)
            .cloned()
            .collect();
        connect_list.sort_by(|a, b| b.last_seen.cmp(&a.last_seen));

        let mut pairing_list: Vec<WirelessAdbEndpoint> = g
            .discovered_pairing
            .values()
            .filter(|e| now.saturating_sub(e.last_seen) < ENDPOINT_STALE_MS)
            .cloned()
            .collect();
        pairing_list.sort_by(|a, b| b.last_seen.cmp(&a.last_seen));

        let qr_session = g
            .qr_session
            .as_ref()
            .filter(|q| now < q.expires_at)
            .cloned();

        WirelessAdbSnapshot {
            enabled: g.enabled,
            auto_connect: g.auto_connect,
            adb_available: g.adb_path.is_some(),
            adb_path: g.adb_path.clone(),
            status: g.status.clone(),
            status_detail: g.status_detail.clone(),
            connected_devices: g.connected_devices.clone(),
            discovered_connect: connect_list,
            discovered_pairing: pairing_list,
            qr_session,
            last_error: g.last_error.clone(),
        }
    }

    fn emit_change(&self) {
        let snap = self.snapshot();
        (self.on_change)(snap);
    }

    pub fn is_enabled(&self) -> bool {
        self.inner.read().unwrap().enabled
    }

    pub fn set_enabled(self: &Arc<Self>, enabled: bool) {
        {
            let mut g = self.inner.write().unwrap();
            g.enabled = enabled;
            if !enabled {
                g.status = "disabled".to_string();
                g.status_detail = None;
                g.qr_session = None;
                g.discovered_connect.clear();
                g.discovered_pairing.clear();
                g.connected_devices.clear();
                g.last_error = None;
                g.last_connect_attempt.clear();
                g.qr_pair_in_flight = false;
            } else {
                g.adb_path = find_adb_binary();
                if g.adb_path.is_some() {
                    g.status = "scanning".to_string();
                    g.status_detail = Some("Listening for _adb-tls-connect._tcp on LAN".to_string());
                    g.last_error = None;
                } else {
                    g.status = "adb_missing".to_string();
                    g.status_detail = Some("Install Android Platform-Tools (adb)".to_string());
                    g.last_error = Some("adb binary not found in PATH or Android SDK".to_string());
                }
            }
        }

        if enabled {
            self.start_daemon_loop();
        } else {
            self.run_gen.fetch_add(1, Ordering::SeqCst);
            self.running.store(false, Ordering::SeqCst);
            self.wake_notify.notify_waiters();
        }
        self.emit_change();
    }

    pub fn set_auto_connect(self: &Arc<Self>, auto_connect: bool) {
        {
            let mut g = self.inner.write().unwrap();
            g.auto_connect = auto_connect;
        }
        if auto_connect && self.is_enabled() {
            self.wake_notify.notify_one();
        }
        self.emit_change();
    }

    pub fn start_if_enabled(self: &Arc<Self>) {
        if self.is_enabled() {
            let adb = find_adb_binary();
            {
                let mut g = self.inner.write().unwrap();
                g.adb_path = adb.clone();
                if adb.is_none() {
                    g.status = "adb_missing".to_string();
                    g.status_detail = Some("Install Android Platform-Tools (adb)".to_string());
                } else {
                    g.status = "scanning".to_string();
                    g.status_detail = Some("Listening for _adb-tls-connect._tcp on LAN".to_string());
                }
            }
            self.start_daemon_loop();
            self.emit_change();
        }
    }

    pub fn trigger_scan_now(&self) {
        if !self.is_enabled() {
            return;
        }
        self.wake_notify.notify_one();
    }

    pub fn set_known_phone_ips(&self, ips: Vec<String>) {
        let mut clean = Vec::new();
        for raw in ips {
            let trimmed = raw.trim();
            if trimmed.parse::<Ipv4Addr>().is_ok() && !clean.iter().any(|x| x == trimmed) {
                clean.push(trimmed.to_string());
            }
        }
        let mut g = self.inner.write().unwrap();
        if g.known_phone_ips != clean {
            g.known_phone_ips = clean;
            drop(g);
            if self.is_enabled() {
                self.wake_notify.notify_one();
            }
        }
    }

    pub fn handle_android_hint(self: &Arc<Self>, hint: WirelessAdbHintPayload) {
        if !self.is_enabled() {
            return;
        }
        if let Ok(ip) = hint.ip.trim().parse::<Ipv4Addr>() {
            if !ip.is_unspecified() && !ip.is_multicast() && hint.port > 0 {
                let kind: &'static str = if hint.service_kind.eq_ignore_ascii_case("pairing") {
                    "pairing"
                } else {
                    "connect"
                };
                let inst = if !hint.instance_name.trim().is_empty() {
                    hint.instance_name.trim().to_string()
                } else if !hint.from_id.trim().is_empty() {
                    hint.from_id.trim().to_string()
                } else {
                    format!("vela-{ip}")
                };
                let mgr = self.clone();
                crate::core::spawn_bg(async move {
                    mgr.handle_discovered_services(vec![ParsedAdbService {
                        instance_name: inst,
                        service_kind: kind,
                        ip,
                        port: hint.port,
                    }])
                    .await;
                });
            }
        }
        self.wake_notify.notify_one();
    }

    pub fn start_qr_pairing(self: &Arc<Self>) -> Result<WirelessAdbQrSession, String> {
        if !self.is_enabled() {
            return Err("Enable Wireless ADB in Settings first".to_string());
        }
        let adb = {
            let mut g = self.inner.write().unwrap();
            if g.adb_path.is_none() {
                g.adb_path = find_adb_binary();
            }
            g.adb_path.clone()
        };
        if adb.is_none() {
            return Err("adb not found. Install Android Platform-Tools first.".to_string());
        }
        let session = generate_qr_session();
        {
            let mut g = self.inner.write().unwrap();
            g.qr_session = Some(session.clone());
            g.qr_pair_in_flight = false;
            g.status = "pairing".to_string();
            g.status_detail = Some("Scan QR in Wireless debugging -> Pair device with QR code".to_string());
            g.last_error = None;
        }
        self.start_daemon_loop();
        self.wake_notify.notify_one();
        self.emit_change();
        Ok(session)
    }

    pub fn cancel_qr_pairing(&self) {
        {
            let mut g = self.inner.write().unwrap();
            g.qr_session = None;
            g.qr_pair_in_flight = false;
            if g.enabled {
                g.status = if !g.connected_devices.is_empty() {
                    "connected".to_string()
                } else if g.adb_path.is_some() {
                    "ready".to_string()
                } else {
                    "adb_missing".to_string()
                };
                g.status_detail = None;
            }
        }
        self.emit_change();
    }

    pub async fn pair_with_code(self: &Arc<Self>, address: &str, code: &str) -> OkResult {
        if !self.is_enabled() {
            return OkResult {
                ok: false,
                error: Some("Enable Wireless ADB in Settings first".to_string()),
            };
        }
        let Some((ip, port)) = validate_adb_address(address) else {
            return OkResult {
                ok: false,
                error: Some("Enter a valid IP:Port (e.g. 192.168.1.25:37123)".to_string()),
            };
        };
        let Some(clean_code) = validate_pairing_code(code) else {
            return OkResult {
                ok: false,
                error: Some("Pairing code must be 6 digits".to_string()),
            };
        };
        let adb_path = {
            let mut g = self.inner.write().unwrap();
            if g.adb_path.is_none() {
                g.adb_path = find_adb_binary();
            }
            g.adb_path.clone()
        };
        let Some(adb) = adb_path else {
            return OkResult {
                ok: false,
                error: Some("adb binary not found. Install Android Platform-Tools.".to_string()),
            };
        };

        let target = format!("{ip}:{port}");
        {
            let mut g = self.inner.write().unwrap();
            g.status = "pairing".to_string();
            g.status_detail = Some(format!("Pairing with {target}..."));
            g.last_error = None;
        }
        self.emit_change();

        match run_adb_command(&adb, &["pair", &target, &clean_code], 12_000).await {
            Ok(out) if out.to_ascii_lowercase().contains("successfully paired") => {
                {
                    let mut g = self.inner.write().unwrap();
                    g.qr_session = None;
                    g.qr_pair_in_flight = false;
                    g.status = "scanning".to_string();
                    g.status_detail = Some(format!("Paired with {ip}. Discovering connect port..."));
                    g.last_error = None;
                }
                self.emit_change();
                self.wake_notify.notify_one();
                let wake_later = self.wake_notify.clone();
                crate::core::spawn_bg(async move {
                    tokio::time::sleep(Duration::from_millis(1500)).await;
                    wake_later.notify_one();
                });
                OkResult {
                    ok: true,
                    error: None,
                }
            }
            Ok(out) => {
                let err = if out.is_empty() {
                    "Pairing rejected by device".to_string()
                } else {
                    out
                };
                {
                    let mut g = self.inner.write().unwrap();
                    g.status = "error".to_string();
                    g.last_error = Some(err.clone());
                }
                self.emit_change();
                OkResult {
                    ok: false,
                    error: Some(err),
                }
            }
            Err(err) => {
                {
                    let mut g = self.inner.write().unwrap();
                    g.status = "error".to_string();
                    g.last_error = Some(err.clone());
                }
                self.emit_change();
                OkResult {
                    ok: false,
                    error: Some(err),
                }
            }
        }
    }

    pub async fn connect_now(self: &Arc<Self>, explicit_addr: Option<&str>) -> OkResult {
        if !self.is_enabled() {
            return OkResult {
                ok: false,
                error: Some("Enable Wireless ADB in Settings first".to_string()),
            };
        }
        let adb_path = {
            let mut g = self.inner.write().unwrap();
            if g.adb_path.is_none() {
                g.adb_path = find_adb_binary();
            }
            g.adb_path.clone()
        };
        let Some(adb) = adb_path else {
            return OkResult {
                ok: false,
                error: Some("adb binary not found. Install Android Platform-Tools.".to_string()),
            };
        };

        let target = if let Some(raw) = explicit_addr.map(str::trim).filter(|s| !s.is_empty()) {
            let Some((ip, port)) = validate_adb_address(raw) else {
                return OkResult {
                    ok: false,
                    error: Some("Invalid IP:Port".to_string()),
                };
            };
            format!("{ip}:{port}")
        } else {
            let snap = self.snapshot();
            if let Some(ep) = snap.discovered_connect.first() {
                ep.address()
            } else {
                let pinned_ips = self.inner.read().unwrap().known_phone_ips.clone();
                let mut found_pinned: Option<String> = None;
                for ip in pinned_ips {
                    let addr = format!("{ip}:5555");
                    if let Ok(out) = run_adb_command(&adb, &["connect", &addr], 2_500).await {
                        if out.to_ascii_lowercase().contains("connected to") {
                            tokio::time::sleep(Duration::from_millis(200)).await;
                            self.refresh_connected_devices(&adb).await;
                            if !self.inner.read().unwrap().connected_devices.is_empty() {
                                found_pinned = Some(addr);
                                break;
                            }
                        }
                    }
                }
                if let Some(connected_addr) = found_pinned {
                    self.emit_change();
                    let mgr = self.clone();
                    let adb_c = adb.clone();
                    crate::core::spawn_bg(async move {
                        mgr.post_connect_harden(&adb_c, &connected_addr).await;
                    });
                    return OkResult {
                        ok: true,
                        error: None,
                    };
                }
                self.wake_notify.notify_one();
                return OkResult {
                    ok: false,
                    error: Some("No _adb-tls-connect._tcp device discovered yet. Turn on Wireless debugging on phone.".to_string()),
                };
            }
        };

        {
            let mut g = self.inner.write().unwrap();
            g.status = "connecting".to_string();
            g.status_detail = Some(format!("Connecting to {target}..."));
            g.last_error = None;
        }
        self.emit_change();

        let res = run_adb_command(&adb, &["connect", &target], 8_000).await;
        tokio::time::sleep(Duration::from_millis(250)).await;
        self.refresh_connected_devices(&adb).await;
        match res {
            Ok(out) if out.to_ascii_lowercase().contains("connected to") => {
                let actually_online = {
                    let mut g = self.inner.write().unwrap();
                    if !g.connected_devices.is_empty() {
                        g.status = "connected".to_string();
                        g.status_detail = Some(format!("Connected: {}", g.connected_devices[0]));
                        g.last_error = None;
                        true
                    } else {
                        g.status = "error".to_string();
                        g.status_detail = Some(format!("Not authorized or offline: {target}"));
                        g.last_error = Some(
                            "ADB connected to port, but device is offline/unauthorized. Pair via QR or 6-digit code first."
                                .to_string(),
                        );
                        false
                    }
                };
                self.emit_change();
                if actually_online {
                    let connected_serial = self
                        .inner
                        .read()
                        .unwrap()
                        .connected_devices
                        .first()
                        .cloned()
                        .unwrap_or_else(|| target.clone());
                    let mgr = self.clone();
                    let adb_c = adb.clone();
                    crate::core::spawn_bg(async move {
                        mgr.post_connect_harden(&adb_c, &connected_serial).await;
                    });
                    OkResult {
                        ok: true,
                        error: None,
                    }
                } else {
                    OkResult {
                        ok: false,
                        error: Some(
                            "Device is offline or unauthorized in adb devices. Pair via QR or 6-digit code first."
                                .to_string(),
                        ),
                    }
                }
            }
            Ok(out) => {
                let err = if out.is_empty() {
                    format!("Could not connect to {target}")
                } else {
                    out
                };
                {
                    let mut g = self.inner.write().unwrap();
                    g.status = if g.connected_devices.is_empty() {
                        "ready".to_string()
                    } else {
                        "connected".to_string()
                    };
                    g.last_error = Some(err.clone());
                }
                self.emit_change();
                OkResult {
                    ok: false,
                    error: Some(err),
                }
            }
            Err(err) => {
                {
                    let mut g = self.inner.write().unwrap();
                    g.status = if g.connected_devices.is_empty() {
                        "error".to_string()
                    } else {
                        "connected".to_string()
                    };
                    g.last_error = Some(err.clone());
                }
                self.emit_change();
                OkResult {
                    ok: false,
                    error: Some(err),
                }
            }
        }
    }

    pub async fn disconnect_all(self: &Arc<Self>) -> OkResult {
        let adb_path = self.inner.read().unwrap().adb_path.clone();
        let Some(adb) = adb_path else {
            return OkResult {
                ok: false,
                error: Some("adb binary not found".to_string()),
            };
        };
        let _ = run_adb_command(&adb, &["disconnect"], 5_000).await;
        self.refresh_connected_devices(&adb).await;
        {
            let mut g = self.inner.write().unwrap();
            if g.enabled {
                g.status = "ready".to_string();
                g.status_detail = Some("Disconnected".to_string());
                g.last_error = None;
            }
        }
        self.emit_change();
        OkResult {
            ok: true,
            error: None,
        }
    }

    pub async fn grant_write_secure_settings(self: &Arc<Self>, serial: Option<&str>) -> OkResult {
        let (adb_path, fallback_serial) = {
            let g = self.inner.read().unwrap();
            (g.adb_path.clone(), g.connected_devices.first().cloned())
        };
        let Some(adb) = adb_path else {
            return OkResult {
                ok: false,
                error: Some("adb binary not found".to_string()),
            };
        };
        let target_serial = serial
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .or(fallback_serial);
        let Some(dev) = target_serial else {
            return OkResult {
                ok: false,
                error: Some("Connect a Wireless ADB device first".to_string()),
            };
        };
        match run_adb_command(
            &adb,
            &[
                "-s",
                &dev,
                "shell",
                "pm",
                "grant",
                "com.veladrop.app",
                "android.permission.WRITE_SECURE_SETTINGS",
            ],
            8_000,
        )
        .await
        {
            Ok(_) => {
                {
                    let mut g = self.inner.write().unwrap();
                    g.status_detail = Some("Granted WRITE_SECURE_SETTINGS to Vela Android".to_string());
                    g.last_error = None;
                }
                self.emit_change();
                OkResult {
                    ok: true,
                    error: None,
                }
            }
            Err(err) => OkResult {
                ok: false,
                error: Some(err),
            },
        }
    }

    async fn refresh_connected_devices(&self, adb: &str) {
        if let Ok(out) = run_adb_command(adb, &["devices"], 4_000).await {
            let connected = parse_connected_wireless_devices(&out);
            let mut g = self.inner.write().unwrap();
            g.connected_devices = connected;
            if g.enabled && g.qr_session.is_none() {
                if !g.connected_devices.is_empty() {
                    g.status = "connected".to_string();
                    g.status_detail = Some(format!("Connected: {}", g.connected_devices[0]));
                    g.last_error = None;
                } else if g.status == "connected" {
                    g.status = if g.discovered_connect.is_empty() {
                        "scanning".to_string()
                    } else {
                        "ready".to_string()
                    };
                    g.status_detail = Some("Waiting for phone Wireless ADB".to_string());
                }
            }
        }
    }

    fn start_daemon_loop(self: &Arc<Self>) {
        if self.running.swap(true, Ordering::SeqCst) {
            return;
        }
        let my_gen = self.run_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let mgr = self.clone();

        crate::core::spawn_bg(async move {
            // Ensure adb server (and its built-in Openscreen mDNS backend) is up once opted in
            let initial_adb = { mgr.inner.read().unwrap().adb_path.clone() };
            if let Some(ref adb) = initial_adb {
                let _ = run_adb_command(adb, &["start-server"], 6_000).await;
            }

            let multicast_sock = bind_mdns_socket().ok().map(Arc::new);
            let querier_sock = bind_mdns_unicast_querier().map(Arc::new);

            let dst = SocketAddr::new(IpAddr::V4(MDNS_MULTICAST_V4), MDNS_PORT);
            let connect_qm = build_mdns_query(ADB_CONNECT_SERVICE, 12, false);
            let pairing_qm = build_mdns_query(ADB_PAIRING_SERVICE, 12, false);
            let connect_qu = build_mdns_query(ADB_CONNECT_SERVICE, 12, true);
            let pairing_qu = build_mdns_query(ADB_PAIRING_SERVICE, 12, true);

            let send_queries = |include_pairing: bool, qr_svc: Option<String>| {
                let m = multicast_sock.clone();
                let q = querier_sock.clone();
                let c_qm = connect_qm.clone();
                let p_qm = pairing_qm.clone();
                let c_qu = connect_qu.clone();
                let p_qu = pairing_qu.clone();
                async move {
                    if let Some(ref s) = q {
                        let _ = s.send_to(&c_qu, dst).await;
                        if include_pairing {
                            let _ = s.send_to(&p_qu, dst).await;
                        }
                        if let Some(ref inst) = qr_svc {
                            let fqdn = format!("{inst}.{ADB_PAIRING_SERVICE}");
                            let srv_q = build_mdns_query(&fqdn, 33, true);
                            let _ = s.send_to(&srv_q, dst).await;
                        }
                    }
                    if let Some(ref s) = m {
                        let _ = s.send_to(&c_qm, dst).await;
                        if include_pairing {
                            let _ = s.send_to(&p_qm, dst).await;
                        }
                        if let Some(ref inst) = qr_svc {
                            let fqdn = format!("{inst}.{ADB_PAIRING_SERVICE}");
                            let srv_q = build_mdns_query(&fqdn, 33, false);
                            let _ = s.send_to(&srv_q, dst).await;
                        }
                    }
                }
            };

            send_queries(true, None).await;
            if let Some(adb) = initial_adb {
                mgr.poll_adb_mdns_services(&adb).await;
                mgr.refresh_connected_devices(&adb).await;
                mgr.emit_change();
            }

            let mut m_buf = [0u8; 4096];
            let mut q_buf = [0u8; 4096];
            let mut tick = tokio::time::interval(Duration::from_millis(1500));
            let mut tick_count: u64 = 0;

            loop {
                if !mgr.is_enabled() || mgr.run_gen.load(Ordering::SeqCst) != my_gen {
                    break;
                }

                let m_recv = async {
                    if let Some(ref s) = multicast_sock {
                        s.recv_from(&mut m_buf).await.ok()
                    } else {
                        std::future::pending::<Option<(usize, SocketAddr)>>().await
                    }
                };
                let q_recv = async {
                    if let Some(ref s) = querier_sock {
                        s.recv_from(&mut q_buf).await.ok()
                    } else {
                        std::future::pending::<Option<(usize, SocketAddr)>>().await
                    }
                };

                tokio::select! {
                    Some((n, SocketAddr::V4(src))) = m_recv => {
                        let pkt = &m_buf[..n];
                        let ptrs = parse_mdns_ptr_targets(pkt);
                        if !ptrs.is_empty() {
                            if let Some(ref qs) = querier_sock {
                                for target in ptrs {
                                    let srv_q = build_mdns_query(&target, 33, true);
                                    let _ = qs.send_to(&srv_q, dst).await;
                                }
                            }
                        }
                        let services = parse_mdns_response(pkt, *src.ip());
                        if !services.is_empty() {
                            mgr.handle_discovered_services(services).await;
                        }
                    }
                    Some((n, SocketAddr::V4(src))) = q_recv => {
                        let pkt = &q_buf[..n];
                        let ptrs = parse_mdns_ptr_targets(pkt);
                        if !ptrs.is_empty() {
                            if let Some(ref qs) = querier_sock {
                                for target in ptrs {
                                    let srv_q = build_mdns_query(&target, 33, true);
                                    let _ = qs.send_to(&srv_q, dst).await;
                                }
                            }
                        }
                        let services = parse_mdns_response(pkt, *src.ip());
                        if !services.is_empty() {
                            mgr.handle_discovered_services(services).await;
                        }
                    }
                    _ = mgr.wake_notify.notified() => {
                        if !mgr.is_enabled() || mgr.run_gen.load(Ordering::SeqCst) != my_gen {
                            break;
                        }
                        let (qr_svc, adb_opt) = {
                            let g = mgr.inner.read().unwrap();
                            (
                                g.qr_session.as_ref().map(|q| q.service_name.clone()),
                                g.adb_path.clone(),
                            )
                        };
                        send_queries(true, qr_svc).await;
                        if let Some(adb) = adb_opt {
                            mgr.poll_adb_mdns_services(&adb).await;
                            mgr.refresh_connected_devices(&adb).await;
                            mgr.emit_change();
                        }
                        mgr.attempt_auto_connect_if_needed().await;
                    }
                    _ = tick.tick() => {
                        tick_count += 1;
                        let (qr_svc, qr_expired, has_connected, adb_opt) = {
                            let mut g = mgr.inner.write().unwrap();
                            let now = now_ms();
                            let expired = g.qr_session.as_ref().map(|q| now >= q.expires_at).unwrap_or(false);
                            if expired {
                                g.qr_session = None;
                                g.qr_pair_in_flight = false;
                                if g.status == "pairing" {
                                    g.status = if g.connected_devices.is_empty() { "ready".to_string() } else { "connected".to_string() };
                                    g.status_detail = Some("QR pairing expired".to_string());
                                }
                            }
                            g.discovered_connect.retain(|_, v| now.saturating_sub(v.last_seen) < ENDPOINT_STALE_MS);
                            g.discovered_pairing.retain(|_, v| now.saturating_sub(v.last_seen) < ENDPOINT_STALE_MS);
                            (
                                g.qr_session.as_ref().map(|q| q.service_name.clone()),
                                expired,
                                !g.connected_devices.is_empty(),
                                g.adb_path.clone(),
                            )
                        };
                        if qr_expired {
                            mgr.emit_change();
                        }
                        if qr_svc.is_some() {
                            send_queries(true, qr_svc).await;
                            if let Some(ref adb) = adb_opt {
                                mgr.poll_adb_mdns_services(adb).await;
                            }
                        } else if (!has_connected && tick_count % 4 == 0) || (has_connected && tick_count % 14 == 0) {
                            send_queries(true, None).await;
                            if let Some(ref adb) = adb_opt {
                                mgr.poll_adb_mdns_services(adb).await;
                                mgr.refresh_connected_devices(adb).await;
                                mgr.emit_change();
                            }
                            mgr.attempt_auto_connect_if_needed().await;
                        }
                    }
                }
            }

            if mgr.run_gen.load(Ordering::SeqCst) == my_gen {
                mgr.running.store(false, Ordering::SeqCst);
            }
        });
    }

    async fn poll_adb_mdns_services(self: &Arc<Self>, adb: &str) {
        if let Ok(out) = run_adb_command(adb, &["mdns", "services"], 3_000).await {
            let services = parse_adb_mdns_services(&out);
            if !services.is_empty() {
                self.handle_discovered_services(services).await;
            }
        }
    }

    async fn handle_discovered_services(self: &Arc<Self>, services: Vec<ParsedAdbService>) {
        let now = now_ms();
        let mut qr_match: Option<(String, String)> = None;
        let mut connect_added = false;
        let mut has_disconnected_connect = false;
        let mut changed = false;

        {
            let mut g = self.inner.write().unwrap();
            for svc in services {
                let ep = WirelessAdbEndpoint {
                    instance_name: svc.instance_name.clone(),
                    service_kind: svc.service_kind.to_string(),
                    ip: svc.ip.to_string(),
                    port: svc.port,
                    last_seen: now,
                };
                let key = ep.address();
                if svc.service_kind == "connect" {
                    let prev = g.discovered_connect.insert(key, ep);
                    if prev.is_none() {
                        changed = true;
                        connect_added = true;
                    }
                    if g.connected_devices.is_empty() {
                        has_disconnected_connect = true;
                    }
                } else {
                    let prev = g.discovered_pairing.insert(key.clone(), ep);
                    if prev.is_none() {
                        changed = true;
                    }
                    if !g.qr_pair_in_flight {
                        let matched_pass = g.qr_session.as_ref().and_then(|qr| {
                            let inst_lc = svc.instance_name.to_ascii_lowercase();
                            let qr_lc = qr.service_name.to_ascii_lowercase();
                            (now < qr.expires_at
                                && (inst_lc == qr_lc || inst_lc.contains(&qr_lc)))
                            .then(|| qr.password.clone())
                        });
                        if let Some(pass) = matched_pass {
                            g.qr_pair_in_flight = true;
                            qr_match = Some((key, pass));
                        }
                    }
                }
            }
        }

        if changed {
            self.emit_change();
        }
        if let Some((addr, pass)) = qr_match {
            let mgr = self.clone();
            crate::core::spawn_bg(async move {
                let _ = mgr.pair_with_code(&addr, &pass).await;
            });
        } else if connect_added || has_disconnected_connect {
            self.attempt_auto_connect_if_needed().await;
        }
    }

    /// After any successful Wireless ADB connection:
    /// 1. Silently grants `WRITE_SECURE_SETTINGS` to Vela Android so it can auto-re-enable
    ///    Wireless Debugging automatically after a phone reboot (no root required).
    /// 2. Pins `adbd` to fixed port `5555` (`adb tcpip 5555`) so Wi-Fi drops, PC sleep, and
    ///    Vela restarts reconnect instantly without needing mDNS or re-typing random ports.
    async fn post_connect_harden(self: &Arc<Self>, adb: &str, serial: &str) {
        let now = now_ms();
        {
            let mut g = self.inner.write().unwrap();
            if let Some(prev_ts) = g.hardened_serials.get(serial).copied() {
                if now.saturating_sub(prev_ts) < 120_000 {
                    return;
                }
            }
            g.hardened_serials.insert(serial.to_string(), now);
        }

        // Best-effort grant WRITE_SECURE_SETTINGS (enables post-reboot Wireless Debugging recovery)
        let _ = run_adb_command(
            adb,
            &[
                "-s",
                serial,
                "shell",
                "pm",
                "grant",
                "com.veladrop.app",
                "android.permission.WRITE_SECURE_SETTINGS",
            ],
            5_000,
        )
        .await;

        // If connected on an ephemeral Wireless Debugging port, pin to fixed port 5555
        if let Some((ip, port)) = validate_adb_address(serial) {
            if port != 5555 {
                if let Ok(out) = run_adb_command(adb, &["-s", serial, "tcpip", "5555"], 5_000).await
                {
                    if out.to_ascii_lowercase().contains("5555") {
                        tokio::time::sleep(Duration::from_millis(650)).await;
                        let fixed = format!("{ip}:5555");
                        if let Ok(conn_out) =
                            run_adb_command(adb, &["connect", &fixed], 4_000).await
                        {
                            if conn_out.to_ascii_lowercase().contains("connected to") {
                                let _ = run_adb_command(adb, &["disconnect", serial], 2_000).await;
                                {
                                    let mut g = self.inner.write().unwrap();
                                    g.hardened_serials.insert(fixed.clone(), now_ms());
                                }
                                self.refresh_connected_devices(adb).await;
                                self.emit_change();
                            }
                        }
                    }
                }
            }
        }
    }

    async fn attempt_auto_connect_if_needed(self: &Arc<Self>) {
        let candidate: Option<(String, String, u64)> = {
            let mut g = self.inner.write().unwrap();
            if !g.enabled || !g.auto_connect {
                return;
            }
            let Some(adb) = g.adb_path.clone() else {
                return;
            };
            let now = now_ms();
            let mut chosen: Option<(String, u64)> = None;
            for (addr, ep) in &g.discovered_connect {
                if now.saturating_sub(ep.last_seen) >= ENDPOINT_STALE_MS {
                    continue;
                }
                if g.connected_devices.iter().any(|d| d == addr) {
                    continue;
                }
                let last_try = g.last_connect_attempt.get(addr).copied().unwrap_or(0);
                if now.saturating_sub(last_try) < AUTO_CONNECT_COOLDOWN_MS {
                    continue;
                }
                chosen = Some((addr.clone(), 6_000));
                break;
            }
            // Fallback: try pinned port 5555 on paired phone IPs (works with zero mDNS)
            if chosen.is_none() && g.connected_devices.is_empty() {
                for ip in &g.known_phone_ips {
                    let addr = format!("{ip}:5555");
                    let last_try = g.last_connect_attempt.get(&addr).copied().unwrap_or(0);
                    if now.saturating_sub(last_try) < AUTO_CONNECT_COOLDOWN_MS {
                        continue;
                    }
                    chosen = Some((addr, 2_500));
                    break;
                }
            }
            if let Some((ref addr, _)) = chosen {
                g.last_connect_attempt.insert(addr.clone(), now);
            }
            chosen.map(|(addr, timeout)| (adb, addr, timeout))
        };

        let Some((adb, addr, timeout_ms)) = candidate else {
            return;
        };

        if let Ok(out) = run_adb_command(&adb, &["connect", &addr], timeout_ms).await {
            if out.to_ascii_lowercase().contains("connected to") {
                self.refresh_connected_devices(&adb).await;
                self.emit_change();
                let connected_serial = self
                    .inner
                    .read()
                    .unwrap()
                    .connected_devices
                    .first()
                    .cloned();
                if let Some(ser) = connected_serial {
                    let mgr = self.clone();
                    crate::core::spawn_bg(async move {
                        mgr.post_connect_harden(&adb, &ser).await;
                    });
                }
            }
        }
    }
}
