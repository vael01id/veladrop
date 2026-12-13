use crate::config::{detect_local_ips, is_virtual_adapter, DesktopConfig};
use crate::protocol::{
    normalize_cert_fingerprint, now_ms, ports, DeviceKind, DeviceRecord, DiscoveryBeacon,
    DISCOVERY_MULTICAST_ADDR,
};
use socket2::{Domain, Protocol, Socket, Type};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::{Arc, RwLock};
use std::time::Duration;
use tokio::net::UdpSocket;
use tokio::sync::Notify;

fn compute_broadcast_addresses() -> Vec<Ipv4Addr> {
    let mut set = HashSet::new();
    set.insert(Ipv4Addr::BROADCAST);
    if let Ok(mc) = DISCOVERY_MULTICAST_ADDR.parse::<Ipv4Addr>() {
        set.insert(mc);
    }
    if let Ok(ifaces) = if_addrs::get_if_addrs() {
        for iface in ifaces {
            if iface.is_loopback() || is_virtual_adapter(&iface.name) {
                continue;
            }
            if let if_addrs::IfAddr::V4(v4) = iface.addr {
                let ip = v4.ip.octets();
                if ip[0] == 169 && ip[1] == 254 {
                    continue;
                }
                let mask = v4.netmask.octets();
                let bcast = Ipv4Addr::new(
                    ip[0] | (!mask[0]),
                    ip[1] | (!mask[1]),
                    ip[2] | (!mask[2]),
                    ip[3] | (!mask[3]),
                );
                set.insert(bcast);
            }
        }
    }
    set.into_iter().collect()
}

pub struct LanDiscoveryHandle {
    scan_notify: Arc<Notify>,
    peers: Arc<RwLock<HashMap<String, DeviceRecord>>>,
    active: Arc<std::sync::atomic::AtomicBool>,
}

impl LanDiscoveryHandle {
    pub fn scan_now(&self) {
        self.scan_notify.notify_one();
    }

    pub fn is_active(&self) -> bool {
        self.active.load(std::sync::atomic::Ordering::Relaxed)
    }

    pub fn get_discovered_peers(&self) -> Vec<DeviceRecord> {
        self.peers
            .read()
            .map(|g| g.values().cloned().collect())
            .unwrap_or_default()
    }
}

pub fn start_lan_discovery<G, C>(
    config: DesktopConfig,
    cert_fingerprint: String,
    get_guest_status: G,
    on_peers_changed: C,
) -> LanDiscoveryHandle
where
    G: Fn() -> (bool, u64) + Send + Sync + 'static,
    C: Fn(Vec<DeviceRecord>, bool) + Send + Sync + 'static,
{
    let scan_notify = Arc::new(Notify::new());
    let peers: Arc<RwLock<HashMap<String, DeviceRecord>>> = Arc::new(RwLock::new(HashMap::new()));
    let active = Arc::new(std::sync::atomic::AtomicBool::new(false));

    let handle = LanDiscoveryHandle {
        scan_notify: scan_notify.clone(),
        peers: peers.clone(),
        active: active.clone(),
    };

    let get_guest = Arc::new(get_guest_status);
    let on_change = Arc::new(on_peers_changed);

    crate::core::spawn_bg(async move {
        let sock2 = match Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP)) {
            Ok(s) => s,
            Err(_) => return,
        };
        let _ = sock2.set_reuse_address(true);
        let _ = sock2.set_nonblocking(true);
        let bind_addr = SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, ports::DISCOVERY_UDP);
        if sock2.bind(&bind_addr.into()).is_err() {
            return;
        }
        let _ = sock2.set_broadcast(true);
        let (lan_ip_str, _) = detect_local_ips();
        let lan_v4 = lan_ip_str
            .parse::<Ipv4Addr>()
            .ok()
            .or_else(|| config.lan_ip.parse::<Ipv4Addr>().ok())
            .unwrap_or(Ipv4Addr::UNSPECIFIED);
        let _ = sock2.set_multicast_ttl_v4(2);
        if let Ok(mc) = DISCOVERY_MULTICAST_ADDR.parse::<Ipv4Addr>() {
            let _ = sock2.set_multicast_if_v4(&lan_v4);
            let _ = sock2.join_multicast_v4(&mc, &lan_v4);
        }

        let std_sock: std::net::UdpSocket = sock2.into();
        let Ok(udp) = UdpSocket::from_std(std_sock) else {
            return;
        };
        let udp = Arc::new(udp);
        active.store(true, std::sync::atomic::Ordering::Relaxed);
        on_change(Vec::new(), true);

        let build_beacon = {
            let cfg = config.clone();
            let fp = cert_fingerprint.clone();
            let gg = get_guest.clone();
            move |msg_type: &str| -> Vec<u8> {
                let (live_lan, live_ts) = detect_local_ips();
                let lan_ip = if !live_lan.is_empty() {
                    live_lan
                } else {
                    cfg.lan_ip.clone()
                };
                let ts_ip = if !live_ts.is_empty() {
                    live_ts
                } else {
                    cfg.tailscale_ip.clone()
                };
                let (guest_active, guest_sec) = gg();
                let beacon = DiscoveryBeacon {
                    msg_type: msg_type.to_string(),
                    device_id: cfg.device_id.clone(),
                    name: cfg.name.clone(),
                    kind: cfg.kind,
                    lan_ip,
                    tailscale_ip: ts_ip,
                    http_port: cfg.http_port,
                    https_port: Some(cfg.https_port),
                    cert_fingerprint: if fp.is_empty() { None } else { Some(fp.clone()) },
                    guest_mode: Some(guest_active),
                    guest_expires_in_sec: if guest_active { Some(guest_sec) } else { None },
                    accent_color: cfg.accent_color.clone(),
                    ts: now_ms(),
                };
                serde_json::to_vec(&beacon).unwrap_or_default()
            }
        };

        // Initial scan
        let sweep_subnet = {
            let udp_s = udp.clone();
            let cfg = config.clone();
            let build = build_beacon.clone();
            move || {
                let udp_s = udp_s.clone();
                let cfg = cfg.clone();
                let payload = build("vela_probe");
                crate::core::spawn_bg(async move {
                    let (live_lan, _) = detect_local_ips();
                    let lan = if !live_lan.is_empty() {
                        live_lan
                    } else {
                        cfg.lan_ip.clone()
                    };
                    let Ok(v4) = lan.parse::<Ipv4Addr>() else {
                        return;
                    };
                    let [a, b, c, self_d] = v4.octets();
                    for d in 1u8..=254u8 {
                        if d == self_d {
                            continue;
                        }
                        let dst = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(a, b, c, d)), ports::DISCOVERY_UDP);
                        let _ = udp_s.send_to(&payload, dst).await;
                        if d % 32 == 0 {
                            tokio::time::sleep(Duration::from_millis(12)).await;
                        }
                    }
                });
            }
        };

        // Trigger initial probe + beacon + subnet sweep
        for addr in compute_broadcast_addresses() {
            let dst = SocketAddr::new(IpAddr::V4(addr), ports::DISCOVERY_UDP);
            let _ = udp.send_to(&build_beacon("vela_probe"), dst).await;
            let _ = udp.send_to(&build_beacon("vela_beacon"), dst).await;
        }
        sweep_subnet();

        let mut beacon_iv = tokio::time::interval(Duration::from_millis(2200));
        let mut prune_iv = tokio::time::interval(Duration::from_millis(3000));
        let mut sweep_iv = tokio::time::interval(Duration::from_millis(12_000));
        let mut recv_buf = vec![0u8; 4096];
        let mut last_unicast_reply: HashMap<String, u64> = HashMap::new();

        loop {
            tokio::select! {
                res = udp.recv_from(&mut recv_buf) => {
                    let Ok((len, src)) = res else { continue; };
                    let Ok(msg) = serde_json::from_slice::<DiscoveryBeacon>(&recv_buf[..len]) else {
                        continue;
                    };
                    if (msg.msg_type != "vela_beacon" && msg.msg_type != "vela_probe")
                        || msg.device_id.is_empty()
                        || msg.device_id == config.device_id
                        || msg.http_port == 0
                    {
                        continue;
                    }
                    let remote_ip = src.ip().to_string();
                    let clean_lan = if !msg.lan_ip.is_empty() && msg.lan_ip != "0.0.0.0" {
                        msg.lan_ip.clone()
                    } else {
                        remote_ip.clone()
                    };
                    let now = now_ms();
                    let msg_fp = normalize_cert_fingerprint(msg.cert_fingerprint.as_deref());

                    let (changed, was_new, all_peers) = {
                        let mut map = peers.write().unwrap();
                        let prev = map.get(&msg.device_id);
                        let was_new = prev.is_none();
                        let https_port = msg
                            .https_port
                            .filter(|&p| p > 0)
                            .or_else(|| prev.and_then(|p| p.https_port));
                        let fp = if !msg_fp.is_empty() {
                            Some(msg_fp)
                        } else {
                            prev.and_then(|p| p.cert_fingerprint.clone())
                        };
                        let updated = DeviceRecord {
                            device_id: msg.device_id.clone(),
                            name: msg.name.chars().take(48).collect(),
                            kind: match msg.kind {
                                DeviceKind::Phone => DeviceKind::Phone,
                                DeviceKind::Server => DeviceKind::Server,
                                DeviceKind::Pc => DeviceKind::Pc,
                            },
                            online: true,
                            paired: None,
                            always_on: None,
                            lan_ip: clean_lan,
                            tailscale_ip: if !msg.tailscale_ip.is_empty() {
                                msg.tailscale_ip.clone()
                            } else {
                                prev.map(|p| p.tailscale_ip.clone()).unwrap_or_default()
                            },
                            http_port: msg.http_port,
                            https_port,
                            cert_fingerprint: fp,
                            guest_mode: msg.guest_mode,
                            guest_expires_in_sec: if msg.guest_mode == Some(true) {
                                msg.guest_expires_in_sec
                            } else {
                                None
                            },
                            rtt_ms: prev.and_then(|p| p.rtt_ms),
                            last_seen: now,
                            accent_color: if msg.accent_color.is_empty() {
                                "#0A59F7".to_string()
                            } else {
                                msg.accent_color.clone()
                            },
                        };
                        let changed = match prev {
                            None => true,
                            Some(p) => {
                                p.name != updated.name
                                    || p.lan_ip != updated.lan_ip
                                    || p.http_port != updated.http_port
                                    || p.guest_mode.unwrap_or(false) != updated.guest_mode.unwrap_or(false)
                                    || !p.online
                            }
                        };
                        map.insert(msg.device_id.clone(), updated);
                        (changed, was_new, map.values().cloned().collect::<Vec<_>>())
                    };

                    let last_rep = last_unicast_reply.get(&msg.device_id).copied().unwrap_or(0);
                    if msg.msg_type == "vela_probe" || was_new || now.saturating_sub(last_rep) > 3000 {
                        last_unicast_reply.insert(msg.device_id.clone(), now);
                        if let Ok(ip) = remote_ip.parse::<Ipv4Addr>() {
                            let dst = SocketAddr::new(IpAddr::V4(ip), ports::DISCOVERY_UDP);
                            let _ = udp.send_to(&build_beacon("vela_beacon"), dst).await;
                        }
                    }

                    if changed {
                        on_change(all_peers, true);
                    }
                }
                _ = beacon_iv.tick() => {
                    let payload = build_beacon("vela_beacon");
                    for addr in compute_broadcast_addresses() {
                        let dst = SocketAddr::new(IpAddr::V4(addr), ports::DISCOVERY_UDP);
                        let _ = udp.send_to(&payload, dst).await;
                    }
                    let unicast_targets: Vec<Ipv4Addr> = peers
                        .read()
                        .map(|m| {
                            m.values()
                                .filter_map(|d| d.lan_ip.parse::<Ipv4Addr>().ok())
                                .collect()
                        })
                        .unwrap_or_default();
                    for ip in unicast_targets {
                        let dst = SocketAddr::new(IpAddr::V4(ip), ports::DISCOVERY_UDP);
                        let _ = udp.send_to(&payload, dst).await;
                    }
                }
                _ = prune_iv.tick() => {
                    let now = now_ms();
                    let (changed, all_peers) = {
                        let mut map = peers.write().unwrap();
                        let before = map.len();
                        map.retain(|_, d| now.saturating_sub(d.last_seen) <= 14_000);
                        (map.len() != before, map.values().cloned().collect::<Vec<_>>())
                    };
                    if changed {
                        on_change(all_peers, true);
                    }
                }
                _ = sweep_iv.tick() => {
                    let empty = peers.read().map(|m| m.is_empty()).unwrap_or(true);
                    if empty {
                        sweep_subnet();
                    }
                }
                _ = scan_notify.notified() => {
                    for addr in compute_broadcast_addresses() {
                        let dst = SocketAddr::new(IpAddr::V4(addr), ports::DISCOVERY_UDP);
                        let _ = udp.send_to(&build_beacon("vela_probe"), dst).await;
                        let _ = udp.send_to(&build_beacon("vela_beacon"), dst).await;
                    }
                    sweep_subnet();
                }
            }
        }
    });

    handle
}
