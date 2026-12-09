use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use bytes::Bytes;
use futures_util::StreamExt;
use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};
use reqwest::Client;
use sha2::{Digest, Sha256};
use tokio::sync::watch;
use tokio_util::io::ReaderStream;
use uuid::Uuid;

use crate::config::{is_genuine_lan_ip, is_image_mime, is_tailscale_ip};
use crate::protocol::{
    headers, paths, BatchAnnounceItem, BatchAnnouncePayload, BatchCancelPayload, DeviceKind,
    DeviceRecord, HealthResponse, PairDirection, PairRequestPayload, PairRespondPayload,
    PairedDeviceRecord, PeerClipboardRequest, PeerRoute, PendingPairRequest, TransferKind,
    TransferVia, UploadResponse, PORT_ANDROID, PORT_DESKTOP,
};
use crate::state::{now_ms, AppEngine};

#[derive(Debug, Clone)]
pub struct EndpointCandidate {
    pub host: String,
    pub port: u16,
    pub via: TransferVia,
    pub connect_timeout: Duration,
}

fn build_client(connect_timeout: Duration, total_timeout: Duration) -> Client {
    Client::builder()
        .connect_timeout(connect_timeout)
        .timeout(total_timeout)
        .build()
        .unwrap_or_else(|_| Client::new())
}

pub fn build_endpoints(peer: &DeviceRecord) -> Vec<EndpointCandidate> {
    let mut list = Vec::new();
    let port = if peer.http_port == 0 {
        PORT_ANDROID
    } else {
        peer.http_port
    };
    if is_genuine_lan_ip(&peer.lan_ip) {
        list.push(EndpointCandidate {
            host: peer.lan_ip.clone(),
            port,
            via: TransferVia::DirectLan,
            connect_timeout: Duration::from_millis(850),
        });
    }
    if is_tailscale_ip(&peer.tailscale_ip) {
        list.push(EndpointCandidate {
            host: peer.tailscale_ip.clone(),
            port,
            via: TransferVia::DirectTailscale,
            connect_timeout: Duration::from_millis(5000),
        });
    }
    if list.is_empty() && !peer.lan_ip.is_empty() {
        list.push(EndpointCandidate {
            host: peer.lan_ip.clone(),
            port,
            via: TransferVia::DirectLan,
            connect_timeout: Duration::from_millis(2500),
        });
    }
    list
}

pub async fn probe_health(
    host: &str,
    port: u16,
    timeout: Duration,
) -> Option<(HealthResponse, u64)> {
    if host.is_empty() || port == 0 {
        return None;
    }
    let url = format!("http://{}:{}{}", host, port, paths::HEALTH);
    let start = Instant::now();
    let client = build_client(timeout, timeout);
    let resp = client.get(url).send().await.ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let parsed = resp.json::<HealthResponse>().await.ok()?;
    if !parsed.ok || parsed.device_id.is_empty() {
        return None;
    }
    let rtt = start.elapsed().as_millis().max(1) as u64;
    Some((parsed, rtt))
}

pub async fn probe_host_ports_parallel(
    host: &str,
    ports: &[u16],
    timeout: Duration,
) -> Option<(HealthResponse, u16, u64)> {
    let mut handles = Vec::new();
    for &port in ports {
        let h = host.to_string();
        handles.push(tokio::spawn(async move {
            probe_health(&h, port, timeout)
                .await
                .map(|(res, rtt)| (res, port, rtt))
        }));
    }
    for handle in handles {
        if let Ok(Some(hit)) = handle.await {
            return Some(hit);
        }
    }
    None
}

pub async fn pair_by_ip(engine: &Arc<AppEngine>, raw_address: &str) -> Result<String, String> {
    let trimmed = raw_address.trim();
    if trimmed.is_empty() {
        return Err("Enter an IP address (e.g. 100.x.y.z or 192.168.1.x)".into());
    }
    let (host, explicit_port) = if let Some((h, p)) = trimmed.rsplit_once(':') {
        let port = p.parse::<u16>().map_err(|_| "Invalid port number")?;
        (h.trim().to_string(), Some(port))
    } else {
        (trimmed.to_string(), None)
    };

    let ports: Vec<u16> = match explicit_port {
        Some(p) => vec![p],
        None => vec![PORT_ANDROID, PORT_DESKTOP],
    };

    let (health, port, rtt) =
        probe_host_ports_parallel(&host, &ports, Duration::from_millis(3500))
            .await
            .ok_or_else(|| format!("No Vela device reachable at {trimmed}"))?;

    if health.device_id == engine.self_device_id().await {
        return Err("Cannot pair with this device itself".into());
    }

    let is_ts = is_tailscale_ip(&host);
    let kind = if health.service.contains("android") || port == PORT_ANDROID {
        DeviceKind::Phone
    } else {
        DeviceKind::Pc
    };

    let dev = DeviceRecord {
        device_id: health.device_id.clone(),
        name: if health.name.is_empty() {
            health.device_id.clone()
        } else {
            health.name.clone()
        },
        kind,
        online: true,
        paired: engine.is_paired(&health.device_id).await,
        always_on: false,
        lan_ip: if is_genuine_lan_ip(&health.lan_ip) {
            health.lan_ip
        } else if !is_ts {
            host.clone()
        } else {
            String::new()
        },
        tailscale_ip: if is_tailscale_ip(&health.tailscale_ip) {
            health.tailscale_ip
        } else if is_ts {
            host
        } else {
            String::new()
        },
        http_port: port,
        rtt_ms: Some(rtt),
        last_seen: now_ms(),
        accent_color: "#0A59F7".to_string(),
    };

    if dev.paired {
        engine.update_paired_endpoint(&dev).await;
        return Ok(format!("Updated connection to {}", dev.name));
    }

    request_pair(engine, &dev).await
}

pub async fn request_pair(engine: &Arc<AppEngine>, peer: &DeviceRecord) -> Result<String, String> {
    let request_id = Uuid::new_v4().to_string();
    let code = {
        use rand::Rng;
        let n: u32 = rand::thread_rng().gen_range(100_000..1_000_000);
        let s = n.to_string();
        format!("{}-{}", &s[..3], &s[3..])
    };
    let secret = {
        use rand::RngCore;
        let mut buf = [0u8; 24];
        rand::thread_rng().fill_bytes(&mut buf);
        hex::encode(buf)
    };

    let self_info = engine.health_info().await;
    let payload = PairRequestPayload {
        request_id: request_id.clone(),
        from_id: self_info.device_id,
        from_name: self_info.name,
        from_kind: DeviceKind::Pc,
        from_lan_ip: self_info.lan_ip,
        from_tailscale_ip: self_info.tailscale_ip,
        from_http_port: self_info.http_port,
        accent_color: self_info.accent_color,
        code: code.clone(),
        secret: secret.clone(),
    };

    let endpoints = build_endpoints(peer);
    if endpoints.is_empty() {
        return Err("Device has no reachable IP".into());
    }

    let mut sent = false;
    for ep in endpoints {
        let url = format!("http://{}:{}{}", ep.host, ep.port, paths::PAIR_REQUEST);
        let client = build_client(ep.connect_timeout, Duration::from_secs(5));
        if let Ok(resp) = client.post(url).json(&payload).send().await {
            if resp.status().is_success() {
                sent = true;
                break;
            }
        }
    }

    if !sent {
        return Err(format!("Could not reach {}", peer.name));
    }

    engine
        .set_pending_pair(Some(PendingPairRequest {
            request_id,
            direction: PairDirection::Outgoing,
            peer_id: peer.device_id.clone(),
            peer_name: peer.name.clone(),
            peer_kind: peer.kind,
            peer_lan_ip: peer.lan_ip.clone(),
            peer_tailscale_ip: peer.tailscale_ip.clone(),
            peer_http_port: peer.http_port,
            accent_color: peer.accent_color.clone(),
            code: code.clone(),
            secret,
        }))
        .await;

    Ok(format!("Pair code {code} sent to {}", peer.name))
}

pub async fn respond_pair(
    engine: &Arc<AppEngine>,
    request_id: &str,
    accepted: bool,
) -> Result<(), String> {
    let pending = engine
        .pending_pair()
        .await
        .ok_or_else(|| "No pending pair request".to_string())?;
    if pending.request_id != request_id {
        return Err("Pair request expired".into());
    }

    let self_info = engine.health_info().await;
    let payload = PairRespondPayload {
        request_id: pending.request_id.clone(),
        from_id: self_info.device_id,
        from_name: self_info.name,
        from_kind: DeviceKind::Pc,
        from_lan_ip: self_info.lan_ip,
        from_tailscale_ip: self_info.tailscale_ip,
        from_http_port: self_info.http_port,
        accent_color: self_info.accent_color,
        accepted,
    };

    let peer_dev = DeviceRecord {
        device_id: pending.peer_id.clone(),
        name: pending.peer_name.clone(),
        kind: pending.peer_kind,
        online: true,
        paired: false,
        always_on: false,
        lan_ip: pending.peer_lan_ip.clone(),
        tailscale_ip: pending.peer_tailscale_ip.clone(),
        http_port: pending.peer_http_port,
        rtt_ms: None,
        last_seen: now_ms(),
        accent_color: pending.accent_color.clone(),
    };

    for ep in build_endpoints(&peer_dev) {
        let url = format!("http://{}:{}{}", ep.host, ep.port, paths::PAIR_RESPOND);
        let client = build_client(ep.connect_timeout, Duration::from_secs(5));
        if let Ok(resp) = client.post(url).json(&payload).send().await {
            if resp.status().is_success() {
                break;
            }
        }
    }

    if accepted {
        let rec = PairedDeviceRecord {
            device_id: pending.peer_id,
            name: pending.peer_name,
            kind: pending.peer_kind,
            shared_secret: pending.secret,
            lan_ip: pending.peer_lan_ip,
            tailscale_ip: pending.peer_tailscale_ip,
            http_port: pending.peer_http_port,
            accent_color: pending.accent_color,
            paired_at: now_ms(),
        };
        engine.save_new_paired(rec).await;
    }
    engine.set_pending_pair(None).await;
    Ok(())
}

pub async fn send_unpair(engine: &Arc<AppEngine>, device_id: &str) {
    let Some(peer) = engine.find_device(device_id).await else {
        return;
    };
    let Some(secret) = engine.resolve_peer_secret(device_id).await else {
        return;
    };
    let self_id = engine.self_device_id().await;
    let body = serde_json::json!({ "fromId": self_id });
    for ep in build_endpoints(&peer) {
        let url = format!("http://{}:{}{}", ep.host, ep.port, paths::PAIR_UNPAIR);
        let client = build_client(ep.connect_timeout, Duration::from_secs(3));
        if client
            .post(url)
            .header(headers::SENDER_ID, &self_id)
            .header(headers::TOKEN, &secret)
            .json(&body)
            .send()
            .await
            .is_ok()
        {
            break;
        }
    }
}

async fn collect_files_recursive(paths: Vec<PathBuf>) -> Vec<(PathBuf, String, Option<String>)> {
    let mut out = Vec::new();
    let mut stack: Vec<(PathBuf, Option<String>)> = Vec::new();

    for p in paths {
        let Ok(meta) = tokio::fs::symlink_metadata(&p).await else {
            continue;
        };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_file() {
            let name = p
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("file.bin")
                .to_string();
            out.push((p, name, None));
        } else if meta.is_dir() {
            let root_name = p
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("Folder")
                .to_string();
            stack.push((p, Some(root_name)));
        }
    }

    while let Some((dir, prefix)) = stack.pop() {
        let Ok(mut rd) = tokio::fs::read_dir(&dir).await else {
            continue;
        };
        let mut children = Vec::new();
        while let Ok(Some(ent)) = rd.next_entry().await {
            children.push(ent.path());
        }
        children.sort();
        for child in children {
            let Ok(meta) = tokio::fs::symlink_metadata(&child).await else {
                continue;
            };
            if meta.file_type().is_symlink() {
                continue;
            }
            let Some(name) = child.file_name().and_then(|s| s.to_str()).map(str::to_string) else {
                continue;
            };
            let rel = match prefix {
                Some(ref pre) => format!("{pre}/{name}"),
                None => name.clone(),
            };
            if meta.is_file() {
                out.push((child, name, Some(rel)));
            } else if meta.is_dir() {
                stack.push((child, Some(rel)));
            }
        }
    }
    out
}

pub async fn send_files(
    engine: Arc<AppEngine>,
    target: DeviceRecord,
    file_paths: Vec<PathBuf>,
    cancel_rx: watch::Receiver<bool>,
) -> Result<(), String> {
    let expanded = collect_files_recursive(file_paths).await;
    let mut valid_files: Vec<(PathBuf, String, String, u64, String, Option<String>)> = Vec::new();
    for (path, filename, rel_path) in expanded {
        let Ok(meta) = tokio::fs::metadata(&path).await else {
            continue;
        };
        if !meta.is_file() {
            continue;
        }
        let mime = mime_guess::from_path(&path)
            .first_or_octet_stream()
            .to_string();
        valid_files.push((
            path,
            filename,
            mime,
            meta.len(),
            Uuid::new_v4().to_string(),
            rel_path,
        ));
    }

    if valid_files.is_empty() {
        return Err("No valid files selected".into());
    }

    let secret = engine
        .resolve_peer_secret(&target.device_id)
        .await
        .ok_or_else(|| "Device is not paired".to_string())?;
    let self_info = engine.health_info().await;
    let endpoints = build_endpoints(&target);
    if endpoints.is_empty() {
        return Err(format!("{} has no reachable IP", target.name));
    }

    let total_files = valid_files.len();
    let total_bytes: u64 = valid_files.iter().map(|f| f.3).sum();
    let batch_id = if total_files > 1 {
        Some(Uuid::new_v4().to_string())
    } else {
        None
    };

    if let Some(ref bid) = batch_id {
        let items: Vec<BatchAnnounceItem> = valid_files
            .iter()
            .enumerate()
            .map(|(idx, (_, name, mime, size, tid, _))| BatchAnnounceItem {
                index: idx,
                transfer_id: tid.clone(),
                filename: name.clone(),
                mime: mime.clone(),
                kind: Some(if is_image_mime(mime, name) {
                    TransferKind::Image
                } else {
                    TransferKind::File
                }),
                size_bytes: *size,
            })
            .collect();
        let announce = BatchAnnouncePayload {
            batch_id: bid.clone(),
            from_id: self_info.device_id.clone(),
            from_name: self_info.name.clone(),
            total_files,
            total_bytes,
            items,
        };
        for ep in &endpoints {
            let url = format!("http://{}:{}{}", ep.host, ep.port, paths::BATCH_ANNOUNCE);
            let client = build_client(ep.connect_timeout, Duration::from_millis(1800));
            if client
                .post(url)
                .header(headers::SENDER_ID, &self_info.device_id)
                .header(headers::TOKEN, &secret)
                .json(&announce)
                .send()
                .await
                .is_ok()
            {
                break;
            }
        }
    }

    let mut sent_cumulative: u64 = 0;

    for (idx, (path, filename, mime, size_bytes, transfer_id, rel_path)) in
        valid_files.into_iter().enumerate()
    {
        if *cancel_rx.borrow() {
            if let Some(ref bid) = batch_id {
                send_batch_cancel(&endpoints, &self_info.device_id, &secret, bid).await;
            }
            engine.clear_outgoing_transfer(false, None).await;
            return Err("Transfer cancelled".into());
        }

        let label = if total_files > 1 {
            format!("{} ({}/{})", filename, idx + 1, total_files)
        } else {
            filename.clone()
        };
        let t_key = batch_id.as_deref().unwrap_or(&transfer_id).to_string();
        let b_idx = if total_files > 1 { Some(idx + 1) } else { None };
        let b_tot = if total_files > 1 { Some(total_files) } else { None };
        let is_img = is_image_mime(&mime, &filename);
        engine
            .set_outgoing_progress(
                &t_key,
                &target.name,
                &label,
                0,
                total_bytes,
                b_idx,
                b_tot,
                is_img,
            )
            .await;

        let mut uploaded_ok = false;
        let mut last_err = String::from("Target unreachable");
        let mut used_via = TransferVia::DirectLan;

        for ep in &endpoints {
            if *cancel_rx.borrow() {
                break;
            }
            let Ok(file) = tokio::fs::File::open(&path).await else {
                last_err = "Failed to open file".into();
                break;
            };

            let engine_ref = engine.clone();
            let tid_clone = t_key.clone();
            let target_name = target.name.clone();
            let label_clone = label.clone();
            let cancel_clone = cancel_rx.clone();
            let mut file_sent: u64 = 0;
            let mut last_emit = Instant::now();

            let reader_stream = ReaderStream::with_capacity(file, 64 * 1024);
            let tracked_stream = reader_stream.map(move |chunk_res| match chunk_res {
                Ok(bytes) => {
                    if *cancel_clone.borrow() {
                        return Err(std::io::Error::new(
                            std::io::ErrorKind::Interrupted,
                            "Cancelled",
                        ));
                    }
                    file_sent += bytes.len() as u64;
                    if last_emit.elapsed().as_millis() >= 60 {
                        last_emit = Instant::now();
                        let cur_total = sent_cumulative + file_sent;
                        let eng = engine_ref.clone();
                        let tid = tid_clone.clone();
                        let tn = target_name.clone();
                        let lbl = label_clone.clone();
                        tokio::spawn(async move {
                            eng.set_outgoing_progress(
                                &tid,
                                &tn,
                                &lbl,
                                cur_total,
                                total_bytes,
                                b_idx,
                                b_tot,
                                is_img,
                            )
                            .await;
                        });
                    }
                    Ok::<Bytes, std::io::Error>(bytes)
                }
                Err(e) => Err(e),
            });

            let encoded_name = utf8_percent_encode(&filename, NON_ALPHANUMERIC).to_string();
            let url = format!("http://{}:{}{}", ep.host, ep.port, paths::PEER_UPLOAD);
            let client = build_client(ep.connect_timeout, Duration::from_secs(3600));
            let mut req = client
                .post(url)
                .header(headers::TOKEN, &secret)
                .header(headers::TRANSFER_ID, &transfer_id)
                .header(headers::FILENAME, &encoded_name)
                .header(headers::SENDER_ID, &self_info.device_id)
                .header(headers::TARGET_ID, &target.device_id)
                .header(headers::MIME, &mime)
                .header(reqwest::header::CONTENT_LENGTH, size_bytes)
                .body(reqwest::Body::wrap_stream(tracked_stream));

            if let Some(ref rel) = rel_path {
                let encoded_rel = utf8_percent_encode(rel, NON_ALPHANUMERIC).to_string();
                req = req.header(headers::REL_PATH, encoded_rel);
            }

            if let Some(ref bid) = batch_id {
                req = req
                    .header(headers::BATCH_ID, bid)
                    .header(headers::BATCH_INDEX, idx.to_string())
                    .header(headers::BATCH_TOTAL, total_files.to_string())
                    .header(headers::BATCH_TOTAL_BYTES, total_bytes.to_string());
            }

            match req.send().await {
                Ok(resp) => {
                    if resp.status().is_success() {
                        let _ = resp.json::<UploadResponse>().await;
                        uploaded_ok = true;
                        used_via = ep.via;
                        break;
                    } else {
                        last_err = format!("HTTP {}", resp.status().as_u16());
                    }
                }
                Err(e) => {
                    last_err = e.to_string();
                }
            }
        }

        if *cancel_rx.borrow() {
            if let Some(ref bid) = batch_id {
                send_batch_cancel(&endpoints, &self_info.device_id, &secret, bid).await;
            }
            engine.clear_outgoing_transfer(false, None).await;
            return Err("Transfer cancelled".into());
        }

        if !uploaded_ok {
            engine
                .record_outgoing_history(
                    transfer_id,
                    &target,
                    if is_image_mime(&mime, &filename) {
                        TransferKind::Image
                    } else {
                        TransferKind::File
                    },
                    filename,
                    size_bytes,
                    used_via,
                    Some(path.to_string_lossy().to_string()),
                    None,
                    false,
                    Some(last_err.clone()),
                )
                .await;
            engine
                .clear_outgoing_transfer(false, Some(last_err.clone()))
                .await;
            return Err(last_err);
        }

        sent_cumulative += size_bytes;
        engine
            .record_outgoing_history(
                transfer_id,
                &target,
                if is_image_mime(&mime, &filename) {
                    TransferKind::Image
                } else {
                    TransferKind::File
                },
                filename,
                size_bytes,
                used_via,
                Some(path.to_string_lossy().to_string()),
                None,
                true,
                None,
            )
            .await;
    }

    engine.clear_outgoing_transfer(true, None).await;
    Ok(())
}

async fn send_batch_cancel(
    endpoints: &[EndpointCandidate],
    self_id: &str,
    secret: &str,
    batch_id: &str,
) {
    let payload = BatchCancelPayload {
        batch_id: Some(batch_id.to_string()),
        from_id: self_id.to_string(),
        scope: Some("all".to_string()),
        transfer_id: None,
        reason: Some("user_cancelled".to_string()),
    };
    for ep in endpoints {
        let url = format!("http://{}:{}{}", ep.host, ep.port, paths::BATCH_CANCEL);
        let client = build_client(ep.connect_timeout, Duration::from_millis(1200));
        if client
            .post(url)
            .header(headers::SENDER_ID, self_id)
            .header(headers::TOKEN, secret)
            .json(&payload)
            .send()
            .await
            .is_ok()
        {
            break;
        }
    }
}

pub async fn send_clipboard_text(
    engine: &Arc<AppEngine>,
    target: &DeviceRecord,
    text: &str,
    passive: bool,
) -> Result<(), String> {
    let clean = if passive { text } else { text.trim() };
    if clean.is_empty() {
        return Err("Clipboard is empty".into());
    }
    let secret = engine
        .resolve_peer_secret(&target.device_id)
        .await
        .ok_or_else(|| "Device is not paired".to_string())?;
    let self_info = engine.health_info().await;
    let hash = hex::encode(Sha256::digest(clean.as_bytes()));
    let transfer_id = Uuid::new_v4().to_string();

    let payload = PeerClipboardRequest {
        transfer_id: transfer_id.clone(),
        from_id: self_info.device_id.clone(),
        from_name: self_info.name,
        text: clean.to_string(),
        passive: Some(passive),
        hash: Some(hash),
    };

    let mut delivered = false;
    let mut used_via = TransferVia::DirectLan;
    for ep in build_endpoints(target) {
        let url = format!("http://{}:{}{}", ep.host, ep.port, paths::PEER_CLIPBOARD);
        let client = build_client(ep.connect_timeout, Duration::from_secs(4));
        if let Ok(resp) = client
            .post(url)
            .header(headers::SENDER_ID, &self_info.device_id)
            .header(headers::TOKEN, &secret)
            .json(&payload)
            .send()
            .await
        {
            if resp.status().is_success() {
                delivered = true;
                used_via = ep.via;
                break;
            }
        }
    }

    if !passive {
        let preview: String = clean.chars().take(90).collect();
        engine
            .record_outgoing_history(
                transfer_id,
                target,
                TransferKind::Clipboard,
                preview.clone(),
                clean.len() as u64,
                used_via,
                None,
                Some(preview),
                delivered,
                if delivered {
                    None
                } else {
                    Some("Target unreachable".into())
                },
            )
            .await;
    }

    if delivered {
        Ok(())
    } else {
        Err("Target unreachable".into())
    }
}

pub async fn send_clipboard_image(
    engine: &Arc<AppEngine>,
    target: &DeviceRecord,
    png_bytes: Vec<u8>,
    hash: &str,
) -> bool {
    let Some(secret) = engine.resolve_peer_secret(&target.device_id).await else {
        return false;
    };
    let self_id = engine.self_device_id().await;
    let transfer_id = Uuid::new_v4().to_string();

    for ep in build_endpoints(target) {
        let url = format!(
            "http://{}:{}{}",
            ep.host,
            ep.port,
            paths::PEER_CLIPBOARD_IMAGE
        );
        let client = build_client(ep.connect_timeout, Duration::from_secs(12));
        if let Ok(resp) = client
            .post(url)
            .header(headers::SENDER_ID, &self_id)
            .header(headers::TOKEN, &secret)
            .header(headers::TRANSFER_ID, &transfer_id)
            .header(headers::MIME, "image/png")
            .header(headers::CLIP_HASH, hash)
            .header(reqwest::header::CONTENT_TYPE, "image/png")
            .body(png_bytes.clone())
            .send()
            .await
        {
            if resp.status().is_success() {
                return true;
            }
        }
    }
    false
}

pub async fn poll_paired_reachability(engine: &Arc<AppEngine>) {
    let candidates = engine.tailscale_poll_candidates().await;
    for paired in candidates {
        let port = if paired.http_port == 0 {
            PORT_ANDROID
        } else {
            paired.http_port
        };
        let mut hit = None;
        if is_genuine_lan_ip(&paired.lan_ip) {
            if let Some((h, rtt)) =
                probe_health(&paired.lan_ip, port, Duration::from_millis(850)).await
            {
                hit = Some((PeerRoute::Lan, rtt, h));
            }
        }
        if hit.is_none() && is_tailscale_ip(&paired.tailscale_ip) {
            if let Some((h, rtt)) =
                probe_health(&paired.tailscale_ip, port, Duration::from_millis(3500)).await
            {
                hit = Some((PeerRoute::Tailscale, rtt, h));
            }
        }
        if let Some((route, rtt, h)) = hit {
            engine
                .set_http_reachability(&paired.device_id, true, route, rtt, h)
                .await;
        } else {
            engine
                .clear_http_reachability(&paired.device_id)
                .await;
        }
    }
}

pub fn open_path_detached(path: &Path) {
    let _ = std::process::Command::new("xdg-open").arg(path).spawn();
}

pub fn reveal_in_folder(path: &Path, fallback_dir: &str) {
    let target = if path.is_dir() {
        path.to_path_buf()
    } else {
        path.parent()
            .map(|p| p.to_path_buf())
            .unwrap_or_else(|| PathBuf::from(fallback_dir))
    };
    let _ = std::process::Command::new("xdg-open").arg(target).spawn();
}
