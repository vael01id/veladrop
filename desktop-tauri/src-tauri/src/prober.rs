use crate::protocol::{
    normalize_cert_fingerprint, now_ms, paths, ports, AuthCertResponse, DeviceRecord,
    EnrichedDevice, PeerRoute,
};
use crate::tls::send_http_request;
use bytes::Bytes;
use hyper::Method;
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::RwLock;
use std::time::{Duration, Instant};
use tokio::net::TcpStream;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HealthResponse {
    pub ok: Option<bool>,
    pub device_id: Option<String>,
    pub name: Option<String>,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub https_port: Option<u16>,
    pub cert_fingerprint: Option<String>,
    pub guest_mode: Option<bool>,
    pub guest_expires_in_sec: Option<u64>,
}

#[derive(Debug, Clone)]
struct CachedProbe {
    route: PeerRoute,
    rtt_ms: Option<u64>,
    probed_at: u64,
}

async fn tcp_probe(host: &str, port: u16, timeout_ms: u64) -> Option<u64> {
    if host.is_empty() || port == 0 {
        return None;
    }
    let start = Instant::now();
    let res = tokio::time::timeout(
        Duration::from_millis(timeout_ms),
        TcpStream::connect((host, port)),
    )
    .await;
    if res.ok()?.is_ok() {
        Some(start.elapsed().as_millis().max(1) as u64)
    } else {
        None
    }
}

async fn health_probe(
    host: &str,
    port: u16,
    expected_device_id: &str,
    pinned_fp: Option<&str>,
    timeout_ms: u64,
) -> Option<u64> {
    if host.is_empty() || port == 0 || expected_device_id.is_empty() {
        return None;
    }
    let start = Instant::now();
    let resp = send_http_request(
        host,
        port,
        Method::GET,
        paths::HEALTH,
        &[],
        Bytes::new(),
        pinned_fp,
        timeout_ms,
    )
    .await
    .ok()?;
    if resp.status != 200 {
        return None;
    }
    let parsed: HealthResponse = resp.json()?;
    if parsed.ok == Some(true) && parsed.device_id.as_deref() == Some(expected_device_id) {
        Some(start.elapsed().as_millis().max(1) as u64)
    } else {
        None
    }
}

pub async fn fetch_health(host: &str, port: u16, timeout_ms: u64) -> Option<HealthResponse> {
    if host.is_empty() || port == 0 {
        return None;
    }
    let resp = send_http_request(
        host,
        port,
        Method::GET,
        paths::HEALTH,
        &[],
        Bytes::new(),
        None,
        timeout_ms,
    )
    .await
    .ok()?;
    if resp.status != 200 {
        return None;
    }
    resp.json::<HealthResponse>()
}

pub async fn fetch_auth_cert(
    host: &str,
    http_port: u16,
    self_device_id: &str,
    shared_secret: &str,
    timeout_ms: u64,
) -> Option<AuthCertResponse> {
    if host.is_empty() || http_port == 0 || shared_secret.is_empty() {
        return None;
    }
    let headers = vec![
        ("authorization".to_string(), format!("Bearer {shared_secret}")),
        ("x-vela-sender".to_string(), self_device_id.to_string()),
    ];
    let resp = send_http_request(
        host,
        http_port,
        Method::GET,
        paths::AUTH_CERT,
        &headers,
        Bytes::new(),
        None,
        timeout_ms,
    )
    .await
    .ok()?;
    if resp.status != 200 {
        return None;
    }
    let parsed: AuthCertResponse = resp.json()?;
    if parsed.ok && !normalize_cert_fingerprint(Some(&parsed.cert_fingerprint)).is_empty() {
        Some(parsed)
    } else {
        None
    }
}

pub struct PeerProber {
    cache: RwLock<HashMap<String, CachedProbe>>,
}

impl Default for PeerProber {
    fn default() -> Self {
        Self::new()
    }
}

impl PeerProber {
    pub fn new() -> Self {
        Self {
            cache: RwLock::new(HashMap::new()),
        }
    }

    pub fn clear_cache(&self) {
        if let Ok(mut g) = self.cache.write() {
            g.clear();
        }
    }

    pub async fn probe_devices(
        &self,
        devices: Vec<DeviceRecord>,
        self_id: &str,
    ) -> Vec<EnrichedDevice> {
        let mut handles = Vec::with_capacity(devices.len());
        for dev in devices {
            let self_id = self_id.to_string();
            let cached = self
                .cache
                .read()
                .ok()
                .and_then(|g| g.get(&dev.device_id).cloned());
            handles.push(tokio::spawn(async move {
                if dev.device_id == self_id {
                    return (
                        dev.device_id.clone(),
                        None,
                        EnrichedDevice {
                            device: dev,
                            route: PeerRoute::Lan,
                            probe_rtt_ms: Some(0),
                        },
                    );
                }
                let paired = dev.paired.unwrap_or(false);
                let always_on = dev.always_on.unwrap_or(false);
                if !dev.online
                    && !always_on
                    && !(paired && (!dev.tailscale_ip.is_empty() || !dev.lan_ip.is_empty()) && dev.http_port > 0)
                {
                    return (
                        dev.device_id.clone(),
                        None,
                        EnrichedDevice {
                            device: dev,
                            route: PeerRoute::Offline,
                            probe_rtt_ms: None,
                        },
                    );
                }
                let now = now_ms();
                if let Some(c) = cached {
                    if now.saturating_sub(c.probed_at) < 8000 {
                        let mut d = dev;
                        if c.route == PeerRoute::Lan || c.route == PeerRoute::Tailscale {
                            d.online = true;
                        }
                        return (
                            d.device_id.clone(),
                            None,
                            EnrichedDevice {
                                device: d,
                                route: c.route,
                                probe_rtt_ms: c.rtt_ms,
                            },
                        );
                    }
                }

                let pinned_fp = if paired {
                    normalize_cert_fingerprint(dev.cert_fingerprint.as_deref())
                } else {
                    String::new()
                };
                let https_port = dev
                    .https_port
                    .filter(|&p| p > 0)
                    .unwrap_or_else(|| dev.http_port.saturating_add(ports::HTTPS_PORT_OFFSET));

                let probe_host = |host: String, timeout_ms: u64| {
                    let dev_id = dev.device_id.clone();
                    let fp = pinned_fp.clone();
                    let http_port = dev.http_port;
                    async move {
                        if always_on && !paired {
                            tcp_probe(&host, http_port, timeout_ms).await
                        } else if !fp.is_empty() {
                            health_probe(&host, https_port, &dev_id, Some(&fp), timeout_ms).await
                        } else {
                            health_probe(&host, http_port, &dev_id, None, timeout_ms).await
                        }
                    }
                };

                if let Some(rtt) = probe_host(dev.lan_ip.clone(), 850).await {
                    let mut d = dev;
                    d.online = true;
                    let entry = CachedProbe {
                        route: PeerRoute::Lan,
                        rtt_ms: Some(rtt),
                        probed_at: now_ms(),
                    };
                    return (
                        d.device_id.clone(),
                        Some(entry),
                        EnrichedDevice {
                            device: d,
                            route: PeerRoute::Lan,
                            probe_rtt_ms: Some(rtt),
                        },
                    );
                }

                if let Some(rtt) = probe_host(dev.tailscale_ip.clone(), 4000).await {
                    let mut d = dev;
                    d.online = true;
                    let entry = CachedProbe {
                        route: PeerRoute::Tailscale,
                        rtt_ms: Some(rtt),
                        probed_at: now_ms(),
                    };
                    return (
                        d.device_id.clone(),
                        Some(entry),
                        EnrichedDevice {
                            device: d,
                            route: PeerRoute::Tailscale,
                            probe_rtt_ms: Some(rtt),
                        },
                    );
                }

                let fallback = if always_on {
                    PeerRoute::Vault
                } else {
                    PeerRoute::Offline
                };
                let mut d = dev;
                if !always_on {
                    d.online = false;
                }
                let entry = CachedProbe {
                    route: fallback,
                    rtt_ms: None,
                    probed_at: now_ms(),
                };
                (
                    d.device_id.clone(),
                    Some(entry),
                    EnrichedDevice {
                        device: d,
                        route: fallback,
                        probe_rtt_ms: None,
                    },
                )
            }));
        }

        let mut results = Vec::with_capacity(handles.len());
        for h in handles {
            if let Ok((id, maybe_cache, enriched)) = h.await {
                if let Some(entry) = maybe_cache {
                    if let Ok(mut g) = self.cache.write() {
                        g.insert(id, entry);
                    }
                }
                results.push(enriched);
            }
        }
        results
    }

    pub fn enrich_cached(&self, devices: Vec<DeviceRecord>, self_id: &str) -> Vec<EnrichedDevice> {
        let now = now_ms();
        let cache = self.cache.read().ok();
        devices
            .into_iter()
            .map(|mut dev| {
                if dev.device_id == self_id {
                    return EnrichedDevice {
                        device: dev,
                        route: PeerRoute::Lan,
                        probe_rtt_ms: Some(0),
                    };
                }
                let cached = cache.as_ref().and_then(|g| g.get(&dev.device_id));
                if dev.always_on.unwrap_or(false) {
                    return EnrichedDevice {
                        route: cached.map(|c| c.route).unwrap_or(PeerRoute::Vault),
                        probe_rtt_ms: cached.and_then(|c| c.rtt_ms).or(dev.rtt_ms),
                        device: dev,
                    };
                }
                if !dev.online {
                    if dev.paired.unwrap_or(false) {
                        if let Some(c) = cached {
                            if (c.route == PeerRoute::Lan || c.route == PeerRoute::Tailscale)
                                && now.saturating_sub(c.probed_at) < 15_000
                            {
                                dev.online = true;
                                return EnrichedDevice {
                                    device: dev,
                                    route: c.route,
                                    probe_rtt_ms: c.rtt_ms,
                                };
                            }
                        }
                    }
                    return EnrichedDevice {
                        device: dev,
                        route: PeerRoute::Offline,
                        probe_rtt_ms: None,
                    };
                }
                EnrichedDevice {
                    route: cached.map(|c| c.route).unwrap_or(PeerRoute::Lan),
                    probe_rtt_ms: cached.and_then(|c| c.rtt_ms).or(dev.rtt_ms),
                    device: dev,
                }
            })
            .collect()
    }
}
