use crate::config::DesktopConfig;
use crate::mime::{create_micro_thumbnail_base64, guess_mime, is_image_mime};
use crate::prober::fetch_auth_cert;
use crate::protocol::*;
use crate::tls::{
    build_pinned_tls_client_config, is_tls_pin_mismatch_err, send_http_request, sha256_hex,
};
use bytes::Bytes;
use http_body_util::BodyExt;
use hyper::{Method, Request};
use hyper_util::rt::TokioIo;
use rustls::pki_types::ServerName;
use std::collections::HashSet;
use std::fs;
use std::io::SeekFrom;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;

const SKIPPED_ENTRIES: &[&str] = &[".ds_store", "thumbs.db", "desktop.ini"];

async fn wait_for_cancel(batch_cancel: &AtomicBool, item_cancel: &AtomicBool) -> &'static str {
    loop {
        if batch_cancel.load(Ordering::SeqCst) {
            return "CANCELLED";
        }
        if item_cancel.load(Ordering::SeqCst) {
            return "SKIPPED";
        }
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
}

#[derive(Debug, Clone)]
pub struct PeerTlsInfo {
    pub https_port: u16,
    pub cert_fingerprint: String,
}

#[derive(Debug, Clone)]
pub struct ExpandedUploadEntry {
    pub file_path: PathBuf,
    pub filename: String,
    pub rel_path: Option<String>,
    pub size_bytes: u64,
}

pub fn expand_paths_for_transfer(input_paths: &[String]) -> Vec<ExpandedUploadEntry> {
    let mut out = Vec::new();

    fn walk_dir(
        root_dir: &Path,
        root_name: &str,
        cur_dir: &Path,
        depth: usize,
        out: &mut Vec<ExpandedUploadEntry>,
    ) {
        if depth > 14 {
            return;
        }
        let Ok(read_dir) = fs::read_dir(cur_dir) else {
            return;
        };
        let mut entries: Vec<_> = read_dir.flatten().collect();
        entries.sort_by_key(|e| e.file_name());

        for entry in entries {
            let fname = entry.file_name().to_string_lossy().into_owned();
            if SKIPPED_ENTRIES
                .iter()
                .any(|s| s.eq_ignore_ascii_case(&fname))
            {
                continue;
            }
            let full = entry.path();
            let Ok(meta) = fs::symlink_metadata(&full) else {
                continue;
            };
            if meta.file_type().is_symlink() {
                continue;
            }
            if meta.is_dir() {
                walk_dir(root_dir, root_name, &full, depth + 1, out);
            } else if meta.is_file() {
                if let Ok(rel) = full.strip_prefix(root_dir) {
                    let rel_str = rel.to_string_lossy().replace('\\', "/");
                    let clean = sanitize_rel_path(&format!("{root_name}/{rel_str}"));
                    if clean.is_empty() {
                        continue;
                    }
                    out.push(ExpandedUploadEntry {
                        file_path: full,
                        filename: fname,
                        rel_path: Some(clean),
                        size_bytes: meta.len(),
                    });
                }
            }
        }
    }

    for raw in input_paths {
        let p = PathBuf::from(raw);
        let Ok(meta) = fs::symlink_metadata(&p) else {
            continue;
        };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_file() {
            let filename = p
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("file")
                .to_string();
            out.push(ExpandedUploadEntry {
                file_path: p,
                filename,
                rel_path: None,
                size_bytes: meta.len(),
            });
        } else if meta.is_dir() {
            let root_name = sanitize_filename(
                p.file_name()
                    .and_then(|s| s.to_str())
                    .unwrap_or("folder"),
            );
            walk_dir(&p, &root_name, &p, 0, &mut out);
        }
    }
    out
}

#[derive(Debug, Clone)]
pub struct DirectEndpoint {
    pub host: String,
    pub port: u16,
    pub via: TransferVia,
    pub pinned_fp: Option<String>,
}

pub struct BeamSender {
    config: DesktopConfig,
    resolve_secret: Arc<dyn Fn(&str) -> Option<String> + Send + Sync>,
    resolve_tls: Arc<dyn Fn(&str) -> Option<PeerTlsInfo> + Send + Sync>,
    on_tls_discovered: Arc<dyn Fn(&str, u16, &str) + Send + Sync>,
    on_outgoing: Arc<dyn Fn(Option<OutgoingTransferState>) + Send + Sync>,
    on_outgoing_batch: Arc<dyn Fn(Option<OutgoingBatchState>) + Send + Sync>,
    on_history: Arc<dyn Fn(TransferHistoryItem) + Send + Sync>,

    active_single_id: RwLock<Option<String>>,
    active_single_cancel: RwLock<Option<Arc<AtomicBool>>>,
    active_single_target: RwLock<Option<DeviceRecord>>,

    active_batch_id: RwLock<Option<String>>,
    active_batch_cancel: RwLock<Option<Arc<AtomicBool>>>,
    active_item_id: RwLock<Option<String>>,
    active_item_cancel: RwLock<Option<Arc<AtomicBool>>>,
    active_batch_target: RwLock<Option<DeviceRecord>>,
    skipped_items: RwLock<HashSet<String>>,

    outgoing_gen: Arc<AtomicU64>,
    outgoing_batch_gen: Arc<AtomicU64>,
}

impl BeamSender {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        config: DesktopConfig,
        resolve_secret: impl Fn(&str) -> Option<String> + Send + Sync + 'static,
        resolve_tls: impl Fn(&str) -> Option<PeerTlsInfo> + Send + Sync + 'static,
        on_tls_discovered: impl Fn(&str, u16, &str) + Send + Sync + 'static,
        on_outgoing: impl Fn(Option<OutgoingTransferState>) + Send + Sync + 'static,
        on_outgoing_batch: impl Fn(Option<OutgoingBatchState>) + Send + Sync + 'static,
        on_history: impl Fn(TransferHistoryItem) + Send + Sync + 'static,
    ) -> Arc<Self> {
        Arc::new(Self {
            config,
            resolve_secret: Arc::new(resolve_secret),
            resolve_tls: Arc::new(resolve_tls),
            on_tls_discovered: Arc::new(on_tls_discovered),
            on_outgoing: Arc::new(on_outgoing),
            on_outgoing_batch: Arc::new(on_outgoing_batch),
            on_history: Arc::new(on_history),
            active_single_id: RwLock::new(None),
            active_single_cancel: RwLock::new(None),
            active_single_target: RwLock::new(None),
            active_batch_id: RwLock::new(None),
            active_batch_cancel: RwLock::new(None),
            active_item_id: RwLock::new(None),
            active_item_cancel: RwLock::new(None),
            active_batch_target: RwLock::new(None),
            skipped_items: RwLock::new(HashSet::new()),
            outgoing_gen: Arc::new(AtomicU64::new(0)),
            outgoing_batch_gen: Arc::new(AtomicU64::new(0)),
        })
    }

    fn schedule_outgoing_clear(&self, expected_gen: u64, delay_ms: u64) {
        let cb = self.on_outgoing.clone();
        let gen_counter = self.outgoing_gen.clone();
        crate::core::spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(delay_ms)).await;
            if gen_counter.load(Ordering::SeqCst) == expected_gen {
                cb(None);
            }
        });
    }

    fn schedule_outgoing_batch_clear(&self, expected_gen: u64, delay_ms: u64) {
        let cb = self.on_outgoing_batch.clone();
        let gen_counter = self.outgoing_batch_gen.clone();
        crate::core::spawn_bg(async move {
            tokio::time::sleep(Duration::from_millis(delay_ms)).await;
            if gen_counter.load(Ordering::SeqCst) == expected_gen {
                cb(None);
            }
        });
    }

    #[cfg(test)]
    pub(crate) fn outgoing_gen_value(&self) -> u64 {
        self.outgoing_gen.load(Ordering::SeqCst)
    }

    #[cfg(test)]
    pub(crate) fn outgoing_batch_gen_value(&self) -> u64 {
        self.outgoing_batch_gen.load(Ordering::SeqCst)
    }

    #[cfg(test)]
    pub(crate) fn bump_outgoing_gen_for_test(&self) -> u64 {
        self.outgoing_gen.fetch_add(1, Ordering::SeqCst) + 1
    }

    #[cfg(test)]
    pub(crate) fn bump_outgoing_batch_gen_for_test(&self) -> u64 {
        self.outgoing_batch_gen.fetch_add(1, Ordering::SeqCst) + 1
    }

    #[cfg(test)]
    pub(crate) fn schedule_outgoing_clear_for_test(&self, expected_gen: u64, delay_ms: u64) {
        self.schedule_outgoing_clear(expected_gen, delay_ms);
    }

    #[cfg(test)]
    pub(crate) fn schedule_outgoing_batch_clear_for_test(&self, expected_gen: u64, delay_ms: u64) {
        self.schedule_outgoing_batch_clear(expected_gen, delay_ms);
    }

    fn auth_token_for(&self, target_id: &str) -> String {
        (self.resolve_secret)(target_id).unwrap_or_else(|| self.config.token.clone())
    }

    fn tls_for(&self, target: &DeviceRecord) -> Option<PeerTlsInfo> {
        if let Some(info) = (self.resolve_tls)(&target.device_id) {
            if !normalize_cert_fingerprint(Some(&info.cert_fingerprint)).is_empty()
                && info.https_port > 0
            {
                return Some(info);
            }
        }
        let fp = normalize_cert_fingerprint(target.cert_fingerprint.as_deref());
        if !fp.is_empty() {
            let hp = target
                .https_port
                .filter(|&p| p > 0)
                .unwrap_or_else(|| target.http_port.saturating_add(ports::HTTPS_PORT_OFFSET));
            return Some(PeerTlsInfo {
                https_port: hp,
                cert_fingerprint: fp,
            });
        }
        None
    }

    pub fn build_endpoints(&self, target: &DeviceRecord, tls: Option<&PeerTlsInfo>) -> Vec<DirectEndpoint> {
        let mut out = Vec::new();
        let hosts: Vec<(String, TransferVia)> = [
            (!target.lan_ip.is_empty()).then(|| (target.lan_ip.clone(), TransferVia::DirectLan)),
            (!target.tailscale_ip.is_empty())
                .then(|| (target.tailscale_ip.clone(), TransferVia::DirectTailscale)),
        ]
        .into_iter()
        .flatten()
        .collect();

        if let Some(t) = tls {
            for (h, via) in &hosts {
                out.push(DirectEndpoint {
                    host: h.clone(),
                    port: t.https_port,
                    via: *via,
                    pinned_fp: Some(t.cert_fingerprint.clone()),
                });
            }
        } else {
            for (h, via) in &hosts {
                out.push(DirectEndpoint {
                    host: h.clone(),
                    port: target.http_port,
                    via: *via,
                    pinned_fp: None,
                });
            }
        }
        out
    }

    async fn upgrade_peer_tls(&self, target: &DeviceRecord) -> Option<PeerTlsInfo> {
        let secret = self.auth_token_for(&target.device_id);
        for host in [&target.lan_ip, &target.tailscale_ip] {
            if host.is_empty() {
                continue;
            }
            if let Some(cert) =
                fetch_auth_cert(host, target.http_port, &self.config.device_id, &secret, 2000).await
            {
                let fp = normalize_cert_fingerprint(Some(&cert.cert_fingerprint));
                if !fp.is_empty() && cert.https_port > 0 {
                    (self.on_tls_discovered)(&target.device_id, cert.https_port, &fp);
                    return Some(PeerTlsInfo {
                        https_port: cert.https_port,
                        cert_fingerprint: fp,
                    });
                }
            }
        }
        None
    }

    pub async fn post_json_to_peer<T: serde::Serialize>(
        &self,
        target: &DeviceRecord,
        path: &str,
        payload: &T,
        timeout_ms: u64,
        prefer_tls: bool,
    ) -> Result<(u16, String), String> {
        let body = Bytes::from(
            serde_json::to_vec(payload).map_err(|e| format!("JSON serialize failed: {e}"))?,
        );
        let token = self.auth_token_for(&target.device_id);
        let mut headers = vec![
            ("content-type".to_string(), "application/json".to_string()),
            (headers::SENDER_ID.to_string(), self.config.device_id.clone()),
        ];
        if !token.is_empty() {
            headers.push(("authorization".to_string(), format!("Bearer {token}")));
            headers.push((headers::TOKEN.to_string(), token));
        }

        let tls = if prefer_tls { self.tls_for(target) } else { None };
        let endpoints = self.build_endpoints(target, tls.as_ref());
        let mut last_err = "No reachable peer address".to_string();

        for ep in endpoints {
            match send_http_request(
                &ep.host,
                ep.port,
                Method::POST,
                path,
                &headers,
                body.clone(),
                ep.pinned_fp.as_deref(),
                timeout_ms,
            )
            .await
            {
                Ok(resp) if resp.status == 426 && ep.pinned_fp.is_none() => {
                    if let Some(upgraded) = self.upgrade_peer_tls(target).await {
                        if let Ok(r2) = send_http_request(
                            &ep.host,
                            upgraded.https_port,
                            Method::POST,
                            path,
                            &headers,
                            body.clone(),
                            Some(&upgraded.cert_fingerprint),
                            timeout_ms,
                        )
                        .await
                        {
                            return Ok((r2.status, r2.text()));
                        }
                    }
                    last_err = "TLS required by peer".to_string();
                }
                Ok(resp) => return Ok((resp.status, resp.text())),
                Err(e) => {
                    if is_tls_pin_mismatch_err(&e) {
                        return Err(e);
                    }
                    last_err = e;
                }
            }
        }
        Err(last_err)
    }

    pub async fn send_batch_cancel_to_peer(
        &self,
        target: &DeviceRecord,
        payload: &BatchCancelPayload,
    ) -> bool {
        self.post_json_to_peer(target, paths::BATCH_CANCEL, payload, 1200, true)
            .await
            .map(|(st, _)| st < 400)
            .unwrap_or(false)
    }

    pub fn handle_remote_batch_cancel(&self, payload: &BatchCancelPayload) -> bool {
        let scope = payload.scope.as_deref().unwrap_or("all");
        if scope == "item" {
            if let Some(ref tid) = payload.transfer_id {
                self.skipped_items.write().unwrap().insert(tid.clone());
                if self.active_item_id.read().unwrap().as_deref() == Some(tid.as_str()) {
                    if let Some(flag) = self.active_item_cancel.read().unwrap().as_ref() {
                        flag.store(true, Ordering::SeqCst);
                    }
                    return true;
                }
                if self.active_single_id.read().unwrap().as_deref() == Some(tid.as_str()) {
                    if let Some(flag) = self.active_single_cancel.read().unwrap().as_ref() {
                        flag.store(true, Ordering::SeqCst);
                    }
                    return true;
                }
            }
            return false;
        }
        if let Some(ref bid) = payload.batch_id {
            if self.active_batch_id.read().unwrap().as_deref() == Some(bid.as_str()) {
                if let Some(flag) = self.active_batch_cancel.read().unwrap().as_ref() {
                    flag.store(true, Ordering::SeqCst);
                }
                if let Some(flag) = self.active_item_cancel.read().unwrap().as_ref() {
                    flag.store(true, Ordering::SeqCst);
                }
                return true;
            }
        }
        if let Some(ref tid) = payload.transfer_id {
            if self.active_single_id.read().unwrap().as_deref() == Some(tid.as_str()) {
                if let Some(flag) = self.active_single_cancel.read().unwrap().as_ref() {
                    flag.store(true, Ordering::SeqCst);
                }
                return true;
            }
        }
        false
    }

    pub async fn cancel_active_outgoing_single(&self, transfer_id: Option<&str>) -> OkResult {
        let cur_id = self.active_single_id.read().unwrap().clone();
        let Some(id) = cur_id else {
            return OkResult { ok: false, error: None };
        };
        if let Some(req_id) = transfer_id {
            if !req_id.is_empty() && req_id != id {
                return OkResult { ok: false, error: None };
            }
        }
        if let Some(flag) = self.active_single_cancel.read().unwrap().as_ref() {
            flag.store(true, Ordering::SeqCst);
        }
        let target = self.active_single_target.read().unwrap().clone();
        if let Some(t) = target {
            let payload = BatchCancelPayload {
                batch_id: None,
                from_id: self.config.device_id.clone(),
                scope: Some("all".to_string()),
                transfer_id: Some(id),
                reason: Some("sender_cancelled".to_string()),
            };
            let _ = self.send_batch_cancel_to_peer(&t, &payload).await;
        }
        OkResult { ok: true, error: None }
    }

    pub async fn cancel_active_batch_item(
        &self,
        batch_id: Option<&str>,
        transfer_id: Option<&str>,
    ) -> OkResult {
        let cur_bid = self.active_batch_id.read().unwrap().clone();
        let Some(bid) = cur_bid else {
            return OkResult { ok: false, error: None };
        };
        if let Some(req_bid) = batch_id {
            if !req_bid.is_empty() && req_bid != bid {
                return OkResult { ok: false, error: None };
            }
        }
        let tid = transfer_id
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .or_else(|| self.active_item_id.read().unwrap().clone());
        let Some(tid) = tid else {
            return OkResult { ok: false, error: None };
        };
        self.skipped_items.write().unwrap().insert(tid.clone());
        if self.active_item_id.read().unwrap().as_deref() == Some(tid.as_str()) {
            if let Some(flag) = self.active_item_cancel.read().unwrap().as_ref() {
                flag.store(true, Ordering::SeqCst);
            }
        }
        let target = self.active_batch_target.read().unwrap().clone();
        if let Some(t) = target {
            let payload = BatchCancelPayload {
                batch_id: Some(bid),
                from_id: self.config.device_id.clone(),
                scope: Some("item".to_string()),
                transfer_id: Some(tid),
                reason: Some("sender_skipped".to_string()),
            };
            let _ = self.send_batch_cancel_to_peer(&t, &payload).await;
        }
        OkResult { ok: true, error: None }
    }

    pub async fn cancel_active_outgoing_batch(&self, batch_id: Option<&str>) -> OkResult {
        let cur_bid = self.active_batch_id.read().unwrap().clone();
        let Some(bid) = cur_bid else {
            return OkResult { ok: false, error: None };
        };
        if let Some(req_bid) = batch_id {
            if !req_bid.is_empty() && req_bid != bid {
                return OkResult { ok: false, error: None };
            }
        }
        if let Some(flag) = self.active_batch_cancel.read().unwrap().as_ref() {
            flag.store(true, Ordering::SeqCst);
        }
        if let Some(flag) = self.active_item_cancel.read().unwrap().as_ref() {
            flag.store(true, Ordering::SeqCst);
        }
        let target = self.active_batch_target.read().unwrap().clone();
        if let Some(t) = target {
            let payload = BatchCancelPayload {
                batch_id: Some(bid),
                from_id: self.config.device_id.clone(),
                scope: Some("all".to_string()),
                transfer_id: None,
                reason: Some("sender_cancelled".to_string()),
            };
            let _ = self.send_batch_cancel_to_peer(&t, &payload).await;
        }
        OkResult { ok: true, error: None }
    }

    pub async fn send_batch(&self, target: &DeviceRecord, input_paths: &[String]) -> OkResult {
        let entries = expand_paths_for_transfer(input_paths);
        if entries.is_empty() {
            return OkResult {
                ok: false,
                error: Some("No valid files found".to_string()),
            };
        }

        // Single standalone file -> single-file path
        if entries.len() == 1 && entries[0].rel_path.is_none() {
            return self.send_single_file(target, &entries[0]).await;
        }

        let my_batch_gen = self.outgoing_batch_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let batch_id = uuid::Uuid::new_v4().to_string();
        let total_files = entries.len();
        let total_bytes: u64 = entries.iter().map(|e| e.size_bytes).sum();
        let started_at = now_ms();
        let batch_cancel = Arc::new(AtomicBool::new(false));

        *self.active_batch_id.write().unwrap() = Some(batch_id.clone());
        *self.active_batch_cancel.write().unwrap() = Some(batch_cancel.clone());
        *self.active_batch_target.write().unwrap() = Some(target.clone());
        self.skipped_items.write().unwrap().clear();

        let item_ids: Vec<String> = (0..total_files)
            .map(|_| uuid::Uuid::new_v4().to_string())
            .collect();

        let announce_items: Vec<BatchAnnounceItem> = entries
            .iter()
            .enumerate()
            .map(|(i, e)| {
                let mime = guess_mime(&e.filename).to_string();
                let kind = if is_image_mime(&mime, &e.filename) {
                    TransferKind::Image
                } else {
                    TransferKind::File
                };
                let thumb = if kind == TransferKind::Image && i < 12 {
                    create_micro_thumbnail_base64(&e.file_path)
                } else {
                    None
                };
                BatchAnnounceItem {
                    index: i,
                    transfer_id: item_ids[i].clone(),
                    filename: e.filename.clone(),
                    rel_path: e.rel_path.clone(),
                    mime,
                    kind,
                    size_bytes: e.size_bytes,
                    thumb_base64: thumb,
                }
            })
            .collect();

        let announce = BatchAnnouncePayload {
            batch_id: batch_id.clone(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            total_files,
            total_bytes,
            items: announce_items,
        };
        let _ = self
            .post_json_to_peer(target, paths::BATCH_ANNOUNCE, &announce, 2500, true)
            .await;

        let mut sent_before: u64 = 0;
        let mut completed_count = 0usize;
        let mut skipped_count = 0usize;
        let mut last_via: Option<TransferVia> = None;
        let mut last_err: Option<String> = None;
        let start_inst = Instant::now();

        for (i, entry) in entries.iter().enumerate() {
            if batch_cancel.load(Ordering::SeqCst) {
                break;
            }
            let tid = item_ids[i].clone();
            if self.skipped_items.read().unwrap().contains(&tid) {
                skipped_count += 1;
                sent_before += entry.size_bytes;
                continue;
            }
            let item_cancel = Arc::new(AtomicBool::new(false));
            *self.active_item_id.write().unwrap() = Some(tid.clone());
            *self.active_item_cancel.write().unwrap() = Some(item_cancel.clone());

            let emit_batch_progress = |cur_item_sent: u64, via_opt: Option<TransferVia>| {
                let total_sent = sent_before + cur_item_sent;
                let elapsed_s = start_inst.elapsed().as_secs_f64().max(0.05);
                let mbps = (total_sent as f64 / (1024.0 * 1024.0)) / elapsed_s;
                let pct = if total_bytes > 0 {
                    ((total_sent as f64 / total_bytes as f64) * 100.0).min(99.0) as u8
                } else {
                    0
                };
                (self.on_outgoing_batch)(Some(OutgoingBatchState {
                    batch_id: batch_id.clone(),
                    to_id: target.device_id.clone(),
                    to_name: target.name.clone(),
                    via: via_opt.or(last_via),
                    total_files,
                    total_bytes,
                    sent_bytes: total_sent,
                    pct,
                    speed_mbps: (mbps * 10.0).round() / 10.0,
                    current_index: i,
                    current_filename: entry.filename.clone(),
                    active_item_transfer_id: Some(tid.clone()),
                    completed_count,
                    skipped_count: Some(skipped_count),
                    status: "sending".to_string(),
                    error: None,
                    started_at,
                    completed_at: None,
                }));
            };
            emit_batch_progress(0, last_via);

            let batch_headers = Some((batch_id.clone(), i, total_files, total_bytes));
            match self
                .upload_file_core(
                    target,
                    entry,
                    &tid,
                    None,
                    None,
                    batch_headers,
                    &batch_cancel,
                    &item_cancel,
                    &emit_batch_progress,
                )
                .await
            {
                Ok(via) => {
                    last_via = Some(via);
                    completed_count += 1;
                    sent_before += entry.size_bytes;
                }
                Err(e) if e == "SKIPPED" => {
                    skipped_count += 1;
                    sent_before += entry.size_bytes;
                }
                Err(e) if e == "CANCELLED" => {
                    break;
                }
                Err(e) => {
                    last_err = Some(e);
                    if is_tls_pin_mismatch_err(last_err.as_deref().unwrap_or("")) {
                        break;
                    }
                    sent_before += entry.size_bytes;
                }
            }
        }

        let cancelled = batch_cancel.load(Ordering::SeqCst);
        let final_status = if cancelled {
            "cancelled"
        } else if completed_count > 0 {
            "complete"
        } else {
            "error"
        };
        let elapsed_s = start_inst.elapsed().as_secs_f64().max(0.05);
        let mbps = (sent_before as f64 / (1024.0 * 1024.0)) / elapsed_s;
        (self.on_outgoing_batch)(Some(OutgoingBatchState {
            batch_id: batch_id.clone(),
            to_id: target.device_id.clone(),
            to_name: target.name.clone(),
            via: last_via,
            total_files,
            total_bytes,
            sent_bytes: sent_before,
            pct: if final_status == "complete" { 100 } else { 0 },
            speed_mbps: (mbps * 10.0).round() / 10.0,
            current_index: total_files.saturating_sub(1),
            current_filename: entries
                .last()
                .map(|e| e.filename.clone())
                .unwrap_or_default(),
            active_item_transfer_id: None,
            completed_count,
            skipped_count: Some(skipped_count),
            status: final_status.to_string(),
            error: last_err.clone(),
            started_at,
            completed_at: Some(now_ms()),
        }));

        *self.active_batch_id.write().unwrap() = None;
        *self.active_batch_cancel.write().unwrap() = None;
        *self.active_item_id.write().unwrap() = None;
        *self.active_item_cancel.write().unwrap() = None;
        *self.active_batch_target.write().unwrap() = None;

        if completed_count > 0 {
            (self.on_history)(TransferHistoryItem {
                id: batch_id,
                direction: "out".to_string(),
                peer_id: target.device_id.clone(),
                peer_name: target.name.clone(),
                kind: TransferKind::File,
                filename: format!("{completed_count} files"),
                size_bytes: sent_before,
                via: last_via.unwrap_or(TransferVia::DirectLan),
                saved_path: None,
                saved_folder: None,
                text_preview: None,
                thumb_base64: None,
                ok: true,
                error: None,
                timestamp: now_ms(),
            });
        }

        // Generation-guarded auto-clear after outgoing 3-beat swallow finishes
        let clear_delay_ms = if final_status == "error" { 2800 } else { 2600 };
        self.schedule_outgoing_batch_clear(my_batch_gen, clear_delay_ms);

        OkResult {
            ok: !cancelled && completed_count > 0,
            error: if cancelled {
                Some("Cancelled".to_string())
            } else {
                last_err
            },
        }
    }

    async fn send_single_file(
        &self,
        target: &DeviceRecord,
        entry: &ExpandedUploadEntry,
    ) -> OkResult {
        let my_gen = self.outgoing_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let tid = uuid::Uuid::new_v4().to_string();
        let started_at = now_ms();
        let cancel = Arc::new(AtomicBool::new(false));
        let dummy_item_cancel = Arc::new(AtomicBool::new(false));

        *self.active_single_id.write().unwrap() = Some(tid.clone());
        *self.active_single_cancel.write().unwrap() = Some(cancel.clone());
        *self.active_single_target.write().unwrap() = Some(target.clone());

        let mime = guess_mime(&entry.filename).to_string();
        let kind = if is_image_mime(&mime, &entry.filename) {
            TransferKind::Image
        } else {
            TransferKind::File
        };

        let emit_progress = |sent: u64, via_opt: Option<TransferVia>| {
            let pct = if entry.size_bytes > 0 {
                ((sent as f64 / entry.size_bytes as f64) * 100.0).min(99.0) as u8
            } else {
                50
            };
            (self.on_outgoing)(Some(OutgoingTransferState {
                transfer_id: tid.clone(),
                to_id: target.device_id.clone(),
                to_name: target.name.clone(),
                kind,
                filename: entry.filename.clone(),
                size_bytes: entry.size_bytes,
                sent_bytes: sent,
                pct,
                via: via_opt,
                status: "sending".to_string(),
                error: None,
                started_at,
            }));
        };
        emit_progress(0, None);

        let res = self
            .upload_file_core(
                target,
                entry,
                &tid,
                None,
                None,
                None,
                &cancel,
                &dummy_item_cancel,
                &emit_progress,
            )
            .await;

        *self.active_single_id.write().unwrap() = None;
        *self.active_single_cancel.write().unwrap() = None;
        *self.active_single_target.write().unwrap() = None;

        match res {
            Ok(via) => {
                (self.on_outgoing)(Some(OutgoingTransferState {
                    transfer_id: tid.clone(),
                    to_id: target.device_id.clone(),
                    to_name: target.name.clone(),
                    kind,
                    filename: entry.filename.clone(),
                    size_bytes: entry.size_bytes,
                    sent_bytes: entry.size_bytes,
                    pct: 100,
                    via: Some(via),
                    status: "complete".to_string(),
                    error: None,
                    started_at,
                }));
                (self.on_history)(TransferHistoryItem {
                    id: tid,
                    direction: "out".to_string(),
                    peer_id: target.device_id.clone(),
                    peer_name: target.name.clone(),
                    kind,
                    filename: entry.filename.clone(),
                    size_bytes: entry.size_bytes,
                    via,
                    saved_path: Some(entry.file_path.to_string_lossy().into_owned()),
                    saved_folder: None,
                    text_preview: None,
                    thumb_base64: create_micro_thumbnail_base64(&entry.file_path),
                    ok: true,
                    error: None,
                    timestamp: now_ms(),
                });
                self.schedule_outgoing_clear(my_gen, 2600);
                OkResult { ok: true, error: None }
            }
            Err(e) => {
                let cancelled = cancel.load(Ordering::SeqCst) || e == "CANCELLED";
                let status = if cancelled { "cancelled" } else { "error" };
                let err_msg = if cancelled {
                    "Cancelled".to_string()
                } else {
                    e
                };
                (self.on_outgoing)(Some(OutgoingTransferState {
                    transfer_id: tid,
                    to_id: target.device_id.clone(),
                    to_name: target.name.clone(),
                    kind,
                    filename: entry.filename.clone(),
                    size_bytes: entry.size_bytes,
                    sent_bytes: 0,
                    pct: 0,
                    via: None,
                    status: status.to_string(),
                    error: Some(err_msg.clone()),
                    started_at,
                }));
                let clear_delay_ms = if status == "error" { 2800 } else { 2600 };
                self.schedule_outgoing_clear(my_gen, clear_delay_ms);
                OkResult {
                    ok: false,
                    error: Some(err_msg),
                }
            }
        }
    }

    pub async fn send_guest_file(&self, target: &DeviceRecord, file_path: &str) -> OkResult {
        let p = PathBuf::from(file_path);
        let Ok(meta) = fs::metadata(&p) else {
            return OkResult {
                ok: false,
                error: Some("File not found".to_string()),
            };
        };
        if !meta.is_file() {
            return OkResult {
                ok: false,
                error: Some("Only single files supported for Guest Share".to_string()),
            };
        }
        self.outgoing_gen.fetch_add(1, Ordering::SeqCst);
        let filename = p
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("file")
            .to_string();
        let mime = guess_mime(&filename).to_string();
        let transfer_id = uuid::Uuid::new_v4().to_string();
        let payload = GuestRequestPayload {
            transfer_id: transfer_id.clone(),
            from_device_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            from_platform: Some("pc".to_string()),
            file_name: filename.clone(),
            file_size: meta.len(),
            mime_type: Some(mime),
        };

        let host = if !target.lan_ip.is_empty() {
            target.lan_ip.clone()
        } else {
            target.tailscale_ip.clone()
        };
        if host.is_empty() {
            return OkResult {
                ok: false,
                error: Some("Guest device unreachable".to_string()),
            };
        }

        let body = Bytes::from(serde_json::to_vec(&payload).unwrap_or_default());
        let headers = vec![("content-type".to_string(), "application/json".to_string())];
        let resp = match send_http_request(
            &host,
            target.http_port,
            Method::POST,
            paths::GUEST_REQUEST,
            &headers,
            body,
            None,
            65_000,
        )
        .await
        {
            Ok(r) => r,
            Err(e) => return OkResult { ok: false, error: Some(e) },
        };

        let Some(parsed) = resp.json::<GuestRequestResponse>() else {
            return OkResult {
                ok: false,
                error: Some(format!("Invalid guest response (HTTP {})", resp.status)),
            };
        };
        if !parsed.ok || parsed.accepted != Some(true) {
            return OkResult {
                ok: false,
                error: Some(parsed.error.unwrap_or_else(|| "Guest declined".to_string())),
            };
        }
        let (Some(guest_token), Some(https_port), Some(cert_fp)) = (
            parsed.guest_token,
            parsed.https_port,
            parsed.cert_fingerprint,
        ) else {
            return OkResult {
                ok: false,
                error: Some("Guest response missing TLS credentials".to_string()),
            };
        };

        let entry = ExpandedUploadEntry {
            file_path: p,
            filename,
            rel_path: None,
            size_bytes: meta.len(),
        };
        let tls_override = PeerTlsInfo {
            https_port,
            cert_fingerprint: normalize_cert_fingerprint(Some(&cert_fp)),
        };
        let cancel = Arc::new(AtomicBool::new(false));
        let dummy = Arc::new(AtomicBool::new(false));
        let noop = |_s: u64, _v: Option<TransferVia>| {};
        match self
            .upload_file_core(
                target,
                &entry,
                &transfer_id,
                Some(&guest_token),
                Some(&tls_override),
                None,
                &cancel,
                &dummy,
                &noop,
            )
            .await
        {
            Ok(_) => OkResult { ok: true, error: None },
            Err(e) => OkResult {
                ok: false,
                error: Some(e),
            },
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn upload_file_core<F>(
        &self,
        target: &DeviceRecord,
        entry: &ExpandedUploadEntry,
        transfer_id: &str,
        token_override: Option<&str>,
        tls_override: Option<&PeerTlsInfo>,
        batch_meta: Option<(String, usize, usize, u64)>,
        batch_cancel: &Arc<AtomicBool>,
        item_cancel: &Arc<AtomicBool>,
        on_progress: &F,
    ) -> Result<TransferVia, String>
    where
        F: Fn(u64, Option<TransferVia>),
    {
        let tls_info = tls_override
            .cloned()
            .or_else(|| self.tls_for(target));

        if entry.size_bytes >= CHUNK_THRESHOLD_BYTES {
            let Some(tls) = tls_info else {
                // Attempt smooth TLS upgrade before chunked upload (which requires TLS)
                if let Some(upgraded) = self.upgrade_peer_tls(target).await {
                    return self
                        .send_file_chunked(
                            target,
                            entry,
                            transfer_id,
                            token_override,
                            &upgraded,
                            batch_meta,
                            batch_cancel,
                            item_cancel,
                            on_progress,
                        )
                        .await;
                }
                return Err("Peer does not support TLS for chunked upload".to_string());
            };
            return self
                .send_file_chunked(
                    target,
                    entry,
                    transfer_id,
                    token_override,
                    &tls,
                    batch_meta,
                    batch_cancel,
                    item_cancel,
                    on_progress,
                )
                .await;
        }

        let token = token_override
            .map(str::to_string)
            .unwrap_or_else(|| self.auth_token_for(&target.device_id));
        let mut endpoints = self.build_endpoints(target, tls_info.as_ref());
        let mut last_err = "No reachable peer endpoint".to_string();

        for attempt_pass in 0..2 {
            for ep in &endpoints {
                if batch_cancel.load(Ordering::SeqCst) {
                    return Err("CANCELLED".to_string());
                }
                if item_cancel.load(Ordering::SeqCst) {
                    return Err("SKIPPED".to_string());
                }
                match self
                    .stream_single_upload(
                        ep,
                        entry,
                        transfer_id,
                        &token,
                        batch_meta.as_ref(),
                        batch_cancel,
                        item_cancel,
                        on_progress,
                    )
                    .await
                {
                    Ok(200..=299) => return Ok(ep.via),
                    Ok(426) if attempt_pass == 0 && ep.pinned_fp.is_none() => {
                        if let Some(upgraded) = self.upgrade_peer_tls(target).await {
                            endpoints = self.build_endpoints(target, Some(&upgraded));
                            break;
                        }
                        last_err = "Peer requires TLS".to_string();
                    }
                    Ok(409) => return Err("SKIPPED".to_string()),
                    Ok(status) => last_err = format!("HTTP {status}"),
                    Err(e) => {
                        if e == "CANCELLED" || e == "SKIPPED" || is_tls_pin_mismatch_err(&e) {
                            return Err(e);
                        }
                        last_err = e;
                    }
                }
            }
            if attempt_pass == 0 && endpoints.iter().all(|e| e.pinned_fp.is_some()) {
                break;
            }
        }
        Err(last_err)
    }

    #[allow(clippy::too_many_arguments)]
    async fn stream_single_upload<F>(
        &self,
        ep: &DirectEndpoint,
        entry: &ExpandedUploadEntry,
        transfer_id: &str,
        token: &str,
        batch_meta: Option<&(String, usize, usize, u64)>,
        batch_cancel: &Arc<AtomicBool>,
        item_cancel: &Arc<AtomicBool>,
        on_progress: &F,
    ) -> Result<u16, String>
    where
        F: Fn(u64, Option<TransferVia>),
    {
        let mime = guess_mime(&entry.filename);
        let enc_name = percent_encoding::utf8_percent_encode(
            &entry.filename,
            percent_encoding::NON_ALPHANUMERIC,
        )
        .to_string();

        let file = tokio::fs::File::open(&entry.file_path)
            .await
            .map_err(|e| format!("Open file failed: {e}"))?;
        let mut reader = file;
        let (tx, mut rx) = tokio::sync::mpsc::channel::<Result<hyper::body::Frame<Bytes>, std::io::Error>>(4);

        let b_cancel = batch_cancel.clone();
        let i_cancel = item_cancel.clone();
        let total = entry.size_bytes;
        let via = ep.via;

        // Read file in 64KB chunks in a spawned task so RAM usage stays ~256KB max
        let reader_handle = tokio::spawn(async move {
            let mut buf = vec![0u8; 64 * 1024];
            let mut sent: u64 = 0;
            loop {
                if b_cancel.load(Ordering::SeqCst) || i_cancel.load(Ordering::SeqCst) {
                    return Err::<u64, String>("ABORTED".to_string());
                }
                let n = reader
                    .read(&mut buf)
                    .await
                    .map_err(|e| format!("Read failed: {e}"))?;
                if n == 0 {
                    break;
                }
                let chunk = Bytes::copy_from_slice(&buf[..n]);
                if tx.send(Ok(hyper::body::Frame::data(chunk))).await.is_err() {
                    break;
                }
                sent += n as u64;
            }
            Ok(sent)
        });

        let stream_body = http_body_util::StreamBody::new(futures_util::stream::poll_fn(move |cx| {
            rx.poll_recv(cx)
        }));

        let mut req_builder = Request::builder()
            .method(Method::POST)
            .uri(paths::PEER_UPLOAD)
            .header("host", format!("{}:{}", ep.host, ep.port))
            .header("connection", "close")
            .header("content-type", "application/octet-stream")
            .header("content-length", total.to_string())
            .header(headers::TRANSFER_ID, transfer_id)
            .header(headers::FILE_NAME, &enc_name)
            .header(headers::FILENAME, &enc_name)
            .header(headers::MIME_TYPE, mime)
            .header(headers::MIME, mime)
            .header(headers::TOTAL_SIZE, total.to_string())
            .header(headers::SENDER_ID, &self.config.device_id);
        if !token.is_empty() {
            req_builder = req_builder
                .header("authorization", format!("Bearer {token}"))
                .header(headers::TOKEN, token);
        }
        if let Some(ref rel) = entry.rel_path {
            let enc_rel = percent_encoding::utf8_percent_encode(
                rel,
                percent_encoding::NON_ALPHANUMERIC,
            )
            .to_string();
            req_builder = req_builder.header(headers::REL_PATH, enc_rel);
        }
        if let Some((bid, idx, btot, bbytes)) = batch_meta {
            req_builder = req_builder
                .header(headers::BATCH_ID, bid)
                .header(headers::BATCH_INDEX, idx.to_string())
                .header(headers::BATCH_TOTAL, btot.to_string())
                .header(headers::BATCH_TOTAL_BYTES, bbytes.to_string());
        }

        let req = req_builder
            .body(stream_body)
            .map_err(|e| format!("Build upload request failed: {e}"))?;

        let tcp = tokio::time::timeout(
            Duration::from_secs(5),
            TcpStream::connect(format!("{}:{}", ep.host, ep.port)),
        )
        .await
        .map_err(|_| "Connect timed out".to_string())?
        .map_err(|e| format!("Connect failed: {e}"))?;
        let _ = tcp.set_nodelay(true);

        on_progress(total / 2, Some(via));

        let resp = if let Some(ref fp) = ep.pinned_fp {
            let tls_cfg = build_pinned_tls_client_config(fp)?;
            let connector = TlsConnector::from(tls_cfg);
            let sni = ServerName::try_from("vela.local".to_string())
                .map_err(|e| format!("SNI invalid: {e}"))?;
            let tls_stream = connector
                .connect(sni, tcp)
                .await
                .map_err(|e| format!("TLS handshake failed: {e}"))?;
            let (mut sender, conn) = hyper::client::conn::http1::handshake(TokioIo::new(tls_stream))
                .await
                .map_err(|e| format!("HTTPS handshake failed: {e}"))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            tokio::select! {
                res = sender.send_request(req) => match res {
                    Ok(r) => r,
                    Err(e) => {
                        if batch_cancel.load(Ordering::SeqCst) {
                            return Err("CANCELLED".to_string());
                        }
                        if item_cancel.load(Ordering::SeqCst) {
                            return Err("SKIPPED".to_string());
                        }
                        return Err(format!("Upload failed: {e}"));
                    }
                },
                reason = wait_for_cancel(batch_cancel, item_cancel) => {
                    reader_handle.abort();
                    return Err(reason.to_string());
                }
            }
        } else {
            let (mut sender, conn) = hyper::client::conn::http1::handshake(TokioIo::new(tcp))
                .await
                .map_err(|e| format!("HTTP handshake failed: {e}"))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            tokio::select! {
                res = sender.send_request(req) => match res {
                    Ok(r) => r,
                    Err(e) => {
                        if batch_cancel.load(Ordering::SeqCst) {
                            return Err("CANCELLED".to_string());
                        }
                        if item_cancel.load(Ordering::SeqCst) {
                            return Err("SKIPPED".to_string());
                        }
                        return Err(format!("Upload failed: {e}"));
                    }
                },
                reason = wait_for_cancel(batch_cancel, item_cancel) => {
                    reader_handle.abort();
                    return Err(reason.to_string());
                }
            }
        };

        let _ = reader_handle.await;
        if batch_cancel.load(Ordering::SeqCst) {
            return Err("CANCELLED".to_string());
        }
        if item_cancel.load(Ordering::SeqCst) {
            return Err("SKIPPED".to_string());
        }
        let status = resp.status().as_u16();
        let _ = resp.into_body().collect().await;
        on_progress(total, Some(via));
        Ok(status)
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn send_file_chunked<F>(
        &self,
        target: &DeviceRecord,
        entry: &ExpandedUploadEntry,
        transfer_id: &str,
        token_override: Option<&str>,
        tls: &PeerTlsInfo,
        batch_meta: Option<(String, usize, usize, u64)>,
        batch_cancel: &Arc<AtomicBool>,
        item_cancel: &Arc<AtomicBool>,
        on_progress: &F,
    ) -> Result<TransferVia, String>
    where
        F: Fn(u64, Option<TransferVia>),
    {
        let token = token_override
            .map(str::to_string)
            .unwrap_or_else(|| self.auth_token_for(&target.device_id));
        let endpoints = self.build_endpoints(target, Some(tls));
        if endpoints.is_empty() {
            return Err("No TLS endpoints for chunked upload".to_string());
        }

        let mime = guess_mime(&entry.filename);
        let enc_name = percent_encoding::utf8_percent_encode(
            &entry.filename,
            percent_encoding::NON_ALPHANUMERIC,
        )
        .to_string();
        let enc_rel = entry.rel_path.as_ref().map(|rel| {
            percent_encoding::utf8_percent_encode(rel, percent_encoding::NON_ALPHANUMERIC)
                .to_string()
        });

        let mut file = tokio::fs::File::open(&entry.file_path)
            .await
            .map_err(|e| format!("Open file failed: {e}"))?;
        // Single reusable 4 MB chunk buffer -> bounded RAM even for 10 GB transfers
        let mut buf = vec![0u8; CHUNK_SIZE_BYTES];
        let mut offset: u64 = 0;
        let mut ep_idx = 0usize;
        let mut retries = 0usize;

        // Query resume offset first
        let status_path = format!(
            "{}?transferId={}",
            paths::PEER_UPLOAD_STATUS,
            percent_encoding::utf8_percent_encode(transfer_id, percent_encoding::NON_ALPHANUMERIC)
        );
        let status_headers = vec![
            ("authorization".to_string(), format!("Bearer {token}")),
            (headers::TOKEN.to_string(), token.clone()),
            (headers::SENDER_ID.to_string(), self.config.device_id.clone()),
            (headers::TRANSFER_ID.to_string(), transfer_id.to_string()),
        ];
        for (idx, ep) in endpoints.iter().enumerate() {
            if let Ok(resp) = send_http_request(
                &ep.host,
                ep.port,
                Method::GET,
                &status_path,
                &status_headers,
                Bytes::new(),
                ep.pinned_fp.as_deref(),
                5000,
            )
            .await
            {
                if resp.status == 200 {
                    if let Some(st) = resp.json::<UploadStatusResponse>() {
                        if st.completed {
                            on_progress(entry.size_bytes, Some(ep.via));
                            return Ok(ep.via);
                        }
                        offset = st.received_bytes.min(entry.size_bytes);
                        ep_idx = idx;
                        break;
                    }
                }
            }
        }

        while offset < entry.size_bytes {
            if batch_cancel.load(Ordering::SeqCst) {
                return Err("CANCELLED".to_string());
            }
            if item_cancel.load(Ordering::SeqCst) {
                return Err("SKIPPED".to_string());
            }

            let remaining = (entry.size_bytes - offset) as usize;
            let to_read = remaining.min(CHUNK_SIZE_BYTES);
            file.seek(SeekFrom::Start(offset))
                .await
                .map_err(|e| format!("Seek failed: {e}"))?;
            let slice = &mut buf[..to_read];
            file.read_exact(slice)
                .await
                .map_err(|e| format!("Read chunk failed: {e}"))?;
            let chunk_sha = sha256_hex(slice);
            let chunk_bytes = Bytes::copy_from_slice(slice);

            let ep = &endpoints[ep_idx % endpoints.len()];
            let mut hdrs = vec![
                ("content-type".to_string(), "application/octet-stream".to_string()),
                ("authorization".to_string(), format!("Bearer {token}")),
                (headers::TOKEN.to_string(), token.clone()),
                (headers::SENDER_ID.to_string(), self.config.device_id.clone()),
                (headers::TRANSFER_ID.to_string(), transfer_id.to_string()),
                (headers::FILE_NAME.to_string(), enc_name.clone()),
                (headers::FILENAME.to_string(), enc_name.clone()),
                (headers::MIME_TYPE.to_string(), mime.to_string()),
                (headers::MIME.to_string(), mime.to_string()),
                (headers::TOTAL_SIZE.to_string(), entry.size_bytes.to_string()),
                (headers::CHUNK_OFFSET.to_string(), offset.to_string()),
                (headers::CHUNK_LENGTH.to_string(), to_read.to_string()),
                (headers::CHUNK_SHA256.to_string(), chunk_sha),
            ];
            if let Some(ref rel) = enc_rel {
                hdrs.push((headers::REL_PATH.to_string(), rel.clone()));
            }
            if let Some((ref bid, idx, btot, bbytes)) = batch_meta {
                hdrs.push((headers::BATCH_ID.to_string(), bid.clone()));
                hdrs.push((headers::BATCH_INDEX.to_string(), idx.to_string()));
                hdrs.push((headers::BATCH_TOTAL.to_string(), btot.to_string()));
                hdrs.push((headers::BATCH_TOTAL_BYTES.to_string(), bbytes.to_string()));
            }

            let chunk_res = tokio::select! {
                res = send_http_request(
                    &ep.host,
                    ep.port,
                    Method::POST,
                    paths::PEER_UPLOAD_CHUNK,
                    &hdrs,
                    chunk_bytes,
                    ep.pinned_fp.as_deref(),
                    30_000,
                ) => res,
                reason = wait_for_cancel(batch_cancel, item_cancel) => {
                    return Err(reason.to_string());
                }
            };
            match chunk_res {
                Ok(resp) if resp.status == 200 => {
                    retries = 0;
                    if let Some(parsed) = resp.json::<UploadChunkResponse>() {
                        offset = parsed.received_bytes.max(offset + to_read as u64);
                        on_progress(offset, Some(ep.via));
                        if parsed.completed == Some(true) || offset >= entry.size_bytes {
                            return Ok(ep.via);
                        }
                    } else {
                        offset += to_read as u64;
                        on_progress(offset, Some(ep.via));
                    }
                }
                Ok(resp) if resp.status == 409 => {
                    if batch_cancel.load(Ordering::SeqCst) {
                        return Err("CANCELLED".to_string());
                    }
                    if item_cancel.load(Ordering::SeqCst) {
                        return Err("SKIPPED".to_string());
                    }
                    if let Some(parsed) = resp.json::<UploadChunkResponse>() {
                        if parsed.error.as_deref() == Some("offset_mismatch") {
                            offset = parsed.received_bytes.min(entry.size_bytes);
                            continue;
                        }
                        if parsed.error.as_deref() == Some("concurrent_chunk_in_flight") {
                            tokio::time::sleep(Duration::from_millis(200)).await;
                            continue;
                        }
                    }
                    return Err("SKIPPED".to_string());
                }
                Ok(resp) if resp.status == 422 => {
                    retries += 1;
                    if retries > 4 {
                        return Err("Repeated chunk SHA-256 verification failures".to_string());
                    }
                    if let Some(parsed) = resp.json::<UploadChunkResponse>() {
                        offset = parsed.received_bytes.min(entry.size_bytes);
                    }
                }
                Ok(resp) => {
                    return Err(format!("Chunk upload HTTP {}", resp.status));
                }
                Err(e) => {
                    if batch_cancel.load(Ordering::SeqCst) {
                        return Err("CANCELLED".to_string());
                    }
                    if item_cancel.load(Ordering::SeqCst) {
                        return Err("SKIPPED".to_string());
                    }
                    if is_tls_pin_mismatch_err(&e) {
                        return Err(e);
                    }
                    retries += 1;
                    if retries > 6 {
                        return Err(e);
                    }
                    // Failover to next endpoint (LAN <-> Tailscale) and re-query upload-status
                    ep_idx = (ep_idx + 1) % endpoints.len();
                    tokio::time::sleep(Duration::from_millis(350)).await;
                    let next_ep = &endpoints[ep_idx];
                    if let Ok(sr) = send_http_request(
                        &next_ep.host,
                        next_ep.port,
                        Method::GET,
                        &status_path,
                        &status_headers,
                        Bytes::new(),
                        next_ep.pinned_fp.as_deref(),
                        4000,
                    )
                    .await
                    {
                        if sr.status == 200 {
                            if let Some(st) = sr.json::<UploadStatusResponse>() {
                                if st.completed {
                                    return Ok(next_ep.via);
                                }
                                offset = st.received_bytes.min(entry.size_bytes);
                            }
                        }
                    }
                }
            }
        }

        Ok(endpoints[ep_idx % endpoints.len()].via)
    }

    pub async fn send_clipboard(
        &self,
        target: &DeviceRecord,
        text: &str,
        passive: bool,
    ) -> OkResult {
        if text.is_empty() {
            return OkResult {
                ok: false,
                error: Some("Clipboard is empty".to_string()),
            };
        }
        let tid = uuid::Uuid::new_v4().to_string();
        let hash = sha256_hex(text.as_bytes());
        let payload = PeerClipboardRequest {
            transfer_id: tid.clone(),
            from_id: self.config.device_id.clone(),
            from_name: self.config.name.clone(),
            text: text.to_string(),
            passive: Some(passive),
            hash: Some(hash),
        };
        match self
            .post_json_to_peer(target, paths::PEER_CLIPBOARD, &payload, 5000, true)
            .await
        {
            Ok((200..=299, _)) => {
                if !passive {
                    let preview: String = text.trim().chars().take(72).collect();
                    (self.on_history)(TransferHistoryItem {
                        id: tid,
                        direction: "out".to_string(),
                        peer_id: target.device_id.clone(),
                        peer_name: target.name.clone(),
                        kind: TransferKind::Clipboard,
                        filename: "Clipboard".to_string(),
                        size_bytes: text.len() as u64,
                        via: TransferVia::DirectLan,
                        saved_path: None,
                        saved_folder: None,
                        text_preview: Some(preview),
                        thumb_base64: None,
                        ok: true,
                        error: None,
                        timestamp: now_ms(),
                    });
                }
                OkResult { ok: true, error: None }
            }
            Ok((status, _)) => OkResult {
                ok: false,
                error: Some(format!("HTTP {status}")),
            },
            Err(e) => OkResult {
                ok: false,
                error: Some(e),
            },
        }
    }

    pub async fn send_passive_clipboard_image(
        &self,
        target: &DeviceRecord,
        png_bytes: &[u8],
        hash: &str,
    ) -> bool {
        if png_bytes.is_empty() || png_bytes.len() > MAX_CLIPBOARD_IMAGE_BYTES {
            return false;
        }
        let token = self.auth_token_for(&target.device_id);
        let tls = self.tls_for(target);
        let endpoints = self.build_endpoints(target, tls.as_ref());
        let headers = vec![
            ("content-type".to_string(), "image/png".to_string()),
            ("authorization".to_string(), format!("Bearer {token}")),
            (headers::TOKEN.to_string(), token),
            (headers::SENDER_ID.to_string(), self.config.device_id.clone()),
            (headers::MIME_TYPE.to_string(), "image/png".to_string()),
            (headers::CLIP_HASH.to_string(), hash.to_string()),
            (headers::TRANSFER_ID.to_string(), uuid::Uuid::new_v4().to_string()),
        ];
        let body = Bytes::copy_from_slice(png_bytes);
        for ep in endpoints {
            if let Ok(resp) = send_http_request(
                &ep.host,
                ep.port,
                Method::POST,
                paths::PEER_CLIPBOARD_IMAGE,
                &headers,
                body.clone(),
                ep.pinned_fp.as_deref(),
                6000,
            )
            .await
            {
                if resp.status < 300 {
                    return true;
                }
            }
        }
        false
    }
}
