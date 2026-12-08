use std::collections::{HashMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::Arc;
use std::time::{Duration, Instant};

use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::UdpSocket;
use tokio::sync::{mpsc, RwLock};

use crate::config::{detect_local_ips, is_virtual_adapter};
use crate::protocol::{
    DeviceKind, DeviceRecord, DiscoveryBeacon, DISCOVERY_MULTICAST_ADDR, PORT_DISCOVERY_UDP,
};
use crate::state::{now_ms, AppEngine};

fn compute_broadcast_addresses() -> Vec<Ipv4Addr> {
    let mut set = HashSet::new();
    set.insert(Ipv4Addr::BROADCAST);
    if let Ok(mc) = DISCOVERY_MULTICAST_ADDR.parse::<Ipv4Addr>() {
        set.insert(mc);
    }
    if let Ok(addrs) = if_addrs::get_if_addrs() {
        for iface in addrs {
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
                    ip[0] | !mask[0],
                    ip[1] | !mask[1],
                    ip[2] | !mask[2],
                    ip[3] | !mask[3],
                );
                set.insert(bcast);
            }
        }
    }
    set.into_iter().collect()
}

pub async fn run_discovery(engine: Arc<AppEngine>, mut scan_rx: mpsc::Receiver<()>) {
    let sock_raw = match Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP)) {
        Ok(s) => s,
        Err(e) => {
            eprintln!("[Vela] UDP discovery socket creation failed: {e}");
            return;
        }
    };
    let _ = sock_raw.set_reuse_address(true);
    let _ = sock_raw.set_broadcast(true);
    let _ = sock_raw.set_nonblocking(true);

    let bind_addr = SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, PORT_DISCOVERY_UDP);
    if let Err(e) = sock_raw.bind(&bind_addr.into()) {
        eprintln!("[Vela] UDP discovery bind :{PORT_DISCOVERY_UDP} failed: {e}");
        return;
    }

    let std_sock: std::net::UdpSocket = sock_raw.into();
    let socket = match UdpSocket::from_std(std_sock) {
        Ok(s) => Arc::new(s),
        Err(e) => {
            eprintln!("[Vela] Tokio UdpSocket conversion failed: {e}");
            return;
        }
    };

    let (lan_ip, _) = detect_local_ips();
    if let Ok(mc) = DISCOVERY_MULTICAST_ADDR.parse::<Ipv4Addr>() {
        let iface_ip = lan_ip
            .parse::<Ipv4Addr>()
            .unwrap_or(Ipv4Addr::UNSPECIFIED);
        let _ = socket.set_multicast_ttl_v4(2);
        let _ = socket.join_multicast_v4(mc, iface_ip);
    }

    let last_unicast_reply: Arc<RwLock<HashMap<String, Instant>>> =
        Arc::new(RwLock::new(HashMap::new()));
    let sweep_running = Arc::new(std::sync::atomic::AtomicBool::new(false));

    // Initial scan
    send_packet(&socket, &engine, "vela_probe", None).await;
    send_packet(&socket, &engine, "vela_beacon", None).await;
    spawn_subnet_sweep(socket.clone(), engine.clone(), sweep_running.clone());

    let mut beacon_tick = tokio::time::interval(Duration::from_millis(2200));
    let mut prune_tick = tokio::time::interval(Duration::from_secs(3));
    let mut sweep_tick = tokio::time::interval(Duration::from_secs(12));
    let mut buf = vec![0u8; 8192];

    loop {
        tokio::select! {
            res = socket.recv_from(&mut buf) => {
                if let Ok((len, SocketAddr::V4(remote_v4))) = res {
                    let remote_ip = remote_v4.ip().to_string();
                    handle_packet(
                        &buf[..len],
                        &remote_ip,
                        &socket,
                        &engine,
                        &last_unicast_reply,
                    ).await;
                }
            }
            Some(_) = scan_rx.recv() => {
                send_packet(&socket, &engine, "vela_probe", None).await;
                send_packet(&socket, &engine, "vela_beacon", None).await;
                spawn_subnet_sweep(socket.clone(), engine.clone(), sweep_running.clone());
            }
            _ = beacon_tick.tick() => {
                send_packet(&socket, &engine, "vela_beacon", None).await;
                let known_ips = engine.known_discovered_ips().await;
                for ip in known_ips {
                    if let Ok(addr) = ip.parse::<Ipv4Addr>() {
                        send_packet(&socket, &engine, "vela_beacon", Some(addr)).await;
                    }
                }
            }
            _ = prune_tick.tick() => {
                engine.prune_stale_discovered(12_000).await;
            }
            _ = sweep_tick.tick() => {
                if engine.discovered_count().await == 0 {
                    spawn_subnet_sweep(socket.clone(), engine.clone(), sweep_running.clone());
                }
            }
        }
    }
}

async fn build_beacon(engine: &AppEngine, msg_type: &str) -> Vec<u8> {
    let beacon = engine.build_beacon(msg_type).await;
    serde_json::to_vec(&beacon).unwrap_or_default()
}

async fn send_packet(
    socket: &UdpSocket,
    engine: &AppEngine,
    msg_type: &str,
    unicast: Option<Ipv4Addr>,
) {
    let payload = build_beacon(engine, msg_type).await;
    if payload.is_empty() {
        return;
    }
    let targets = match unicast {
        Some(ip) => vec![ip],
        None => compute_broadcast_addresses(),
    };
    for ip in targets {
        let addr = SocketAddr::V4(SocketAddrV4::new(ip, PORT_DISCOVERY_UDP));
        let _ = socket.send_to(&payload, addr).await;
    }
}

fn spawn_subnet_sweep(
    socket: Arc<UdpSocket>,
    engine: Arc<AppEngine>,
    running: Arc<std::sync::atomic::AtomicBool>,
) {
    use std::sync::atomic::Ordering;
    if running.swap(true, Ordering::SeqCst) {
        return;
    }
    tokio::spawn(async move {
        let (lan_ip, _) = detect_local_ips();
        let parts: Vec<u8> = lan_ip.split('.').filter_map(|p| p.parse().ok()).collect();
        if parts.len() == 4 {
            let payload = build_beacon(&engine, "vela_probe").await;
            if !payload.is_empty() {
                for i in 1u8..=254 {
                    if i == parts[3] {
                        continue;
                    }
                    let ip = Ipv4Addr::new(parts[0], parts[1], parts[2], i);
                    let addr = SocketAddr::V4(SocketAddrV4::new(ip, PORT_DISCOVERY_UDP));
                    let _ = socket.send_to(&payload, addr).await;
                    if i % 32 == 0 {
                        tokio::time::sleep(Duration::from_millis(12)).await;
                    }
                }
            }
        }
        running.store(false, Ordering::SeqCst);
    });
}

async fn handle_packet(
    data: &[u8],
    remote_ip: &str,
    socket: &UdpSocket,
    engine: &AppEngine,
    last_reply: &RwLock<HashMap<String, Instant>>,
) {
    let Ok(msg) = serde_json::from_slice::<DiscoveryBeacon>(data) else {
        return;
    };
    if msg.msg_type != "vela_beacon" && msg.msg_type != "vela_probe" {
        return;
    }
    let self_id = engine.self_device_id().await;
    if msg.device_id.is_empty() || msg.device_id == self_id || msg.http_port == 0 {
        return;
    }

    let clean_lan = if !msg.lan_ip.is_empty() && msg.lan_ip != "0.0.0.0" {
        msg.lan_ip.clone()
    } else {
        remote_ip.to_string()
    };

    let record = DeviceRecord {
        device_id: msg.device_id.clone(),
        name: msg.name.chars().take(48).collect(),
        kind: match msg.kind {
            DeviceKind::Phone => DeviceKind::Phone,
            DeviceKind::Server => DeviceKind::Server,
            DeviceKind::Pc => DeviceKind::Pc,
        },
        online: true,
        paired: false,
        always_on: false,
        lan_ip: clean_lan,
        tailscale_ip: msg.tailscale_ip.clone(),
        http_port: msg.http_port,
        rtt_ms: None,
        last_seen: now_ms(),
        accent_color: if msg.accent_color.is_empty() {
            "#0A59F7".to_string()
        } else {
            msg.accent_color.clone()
        },
    };

    let was_new = engine.upsert_discovered_peer(record).await;

    let should_reply = if msg.msg_type == "vela_probe" || was_new {
        true
    } else {
        let guard = last_reply.read().await;
        guard
            .get(&msg.device_id)
            .map(|t| t.elapsed() > Duration::from_secs(3))
            .unwrap_or(true)
    };

    if should_reply {
        if let Ok(ip) = remote_ip.parse::<Ipv4Addr>() {
            last_reply
                .write()
                .await
                .insert(msg.device_id, Instant::now());
            send_packet(socket, engine, "vela_beacon", Some(ip)).await;
        }
    }
}
