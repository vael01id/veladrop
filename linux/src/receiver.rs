use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::Arc;

use axum::body::Body;
use axum::extract::{ConnectInfo, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::IntoResponse;
use axum::routing::{get, post};
use axum::{Json, Router};
use bytes::Bytes;
use futures_util::StreamExt;
use percent_encoding::percent_decode_str;
use serde_json::json;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use tokio::io::AsyncWriteExt;
use uuid::Uuid;

use crate::config::{
    classify_file_category, detect_local_ips, is_genuine_lan_ip, is_image_mime, is_tailscale_ip,
    unique_file_path,
};
use crate::protocol::{
    headers, paths, BatchAnnouncePayload, BatchCancelPayload, GuestRequestPayload,
    GuestRequestResponse, HealthResponse, PairRequestPayload, PairRespondPayload,
    PeerClipboardRequest, PeerClipboardResponse, PendingGuestRequest, TransferVia, UploadResponse,
};
use crate::state::{now_ms, AppEngine};

const MAX_CLIPBOARD_IMAGE_BYTES: usize = 12 * 1024 * 1024;

pub async fn run_receiver(engine: Arc<AppEngine>, port: u16) {
    let app = Router::new()
        .route(paths::HEALTH, get(handle_health))
        .route(paths::PAIR_REQUEST, post(handle_pair_request))
        .route(paths::PAIR_RESPOND, post(handle_pair_respond))
        .route(paths::PAIR_UNPAIR, post(handle_pair_unpair))
        .route(paths::GUEST_REQUEST, post(handle_guest_request))
        .route(paths::BATCH_ANNOUNCE, post(handle_batch_announce))
        .route(paths::BATCH_CANCEL, post(handle_batch_cancel))
        .route(paths::PEER_UPLOAD, post(handle_upload))
        .route(paths::PEER_CLIPBOARD, post(handle_clipboard))
        .route(paths::PEER_CLIPBOARD_IMAGE, post(handle_clipboard_image))
        .with_state(engine);

    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    match tokio::net::TcpListener::bind(addr).await {
        Ok(listener) => {
            if let Err(e) = axum::serve(
                listener,
                app.into_make_service_with_connect_info::<SocketAddr>(),
            )
            .await
            {
                eprintln!("[Vela] HTTP receiver error: {e}");
            }
        }
        Err(e) => {
            eprintln!("[Vela] HTTP receiver failed to bind :{port}: {e}");
        }
    }
}

fn get_header(headers: &HeaderMap, name: &str) -> String {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

fn get_sender_id(headers: &HeaderMap) -> String {
    let s = get_header(headers, headers::SENDER_ID);
    if !s.is_empty() {
        return s;
    }
    get_header(headers, headers::SENDER_ID_ALT)
}

fn clean_remote_ip(addr: SocketAddr) -> String {
    match addr.ip() {
        IpAddr::V4(v4) => v4.to_string(),
        IpAddr::V6(v6) => v6
            .to_ipv4_mapped()
            .map(|v4| v4.to_string())
            .unwrap_or_else(|| v6.to_string()),
    }
}

fn detect_via(remote_ip: &str) -> TransferVia {
    if is_tailscale_ip(remote_ip) {
        TransferVia::DirectTailscale
    } else {
        TransferVia::DirectLan
    }
}

fn safe_compare(a: &str, b: &str) -> bool {
    if a.is_empty() || b.is_empty() {
        return false;
    }
    let ba = a.as_bytes();
    let bb = b.as_bytes();
    ba.len() == bb.len() && bool::from(ba.ct_eq(bb))
}

async fn check_peer_auth(engine: &AppEngine, sender_id: &str, token: &str) -> bool {
    if token.is_empty() {
        return false;
    }
    if !sender_id.is_empty() {
        if let Some(secret) = engine.resolve_peer_secret(sender_id).await {
            if safe_compare(token, &secret) {
                return true;
            }
        }
    }
    if engine.verify_guest_token(token).await {
        return true;
    }
    let cfg_token = engine.config_token().await;
    !cfg_token.is_empty() && safe_compare(token, &cfg_token)
}

async fn handle_health(State(engine): State<Arc<AppEngine>>) -> Json<HealthResponse> {
    let (live_lan, live_ts) = detect_local_ips();
    let info = engine.health_info().await;
    let lan_ip = if is_genuine_lan_ip(&live_lan) {
        live_lan
    } else if is_genuine_lan_ip(&info.lan_ip) {
        info.lan_ip
    } else {
        String::new()
    };
    let tailscale_ip = if is_tailscale_ip(&live_ts) {
        live_ts
    } else if is_tailscale_ip(&info.tailscale_ip) {
        info.tailscale_ip
    } else {
        String::new()
    };
    let (guest_active, guest_rem) = engine.guest_mode_status().await;
    Json(HealthResponse {
        ok: true,
        service: "vela-desktop".to_string(),
        device_id: info.device_id,
        name: info.name,
        lan_ip,
        tailscale_ip,
        guest_mode: if guest_active { Some(true) } else { None },
        guest_expires_in_sec: guest_rem,
    })
}

async fn handle_guest_request(
    State(engine): State<Arc<AppEngine>>,
    Json(payload): Json<GuestRequestPayload>,
) -> impl IntoResponse {
    let (guest_active, _) = engine.guest_mode_status().await;
    if !guest_active {
        return (
            StatusCode::FORBIDDEN,
            Json(GuestRequestResponse {
                ok: false,
                accepted: Some(false),
                guest_token: None,
                error: Some("guest_mode_off".to_string()),
            }),
        );
    }

    let transfer_id = payload.transfer_id.trim().to_string();
    let from_device_id = payload.from_device_id.trim().to_string();
    let from_name: String = if payload.from_name.trim().is_empty() {
        from_device_id.clone()
    } else {
        payload.from_name.trim().chars().take(48).collect()
    };
    let file_name: String = payload.file_name.trim().chars().take(180).collect();
    if transfer_id.is_empty() || from_device_id.is_empty() || file_name.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(GuestRequestResponse {
                ok: false,
                accepted: Some(false),
                guest_token: None,
                error: Some("Missing guest request fields".to_string()),
            }),
        );
    }

    let request_id = Uuid::new_v4().to_string();
    let req = PendingGuestRequest {
        request_id: request_id.clone(),
        transfer_id,
        from_device_id,
        from_name,
        file_name,
        file_size: payload.file_size,
        created_at: now_ms(),
    };
    let rx = engine.request_guest_approval(req).await;
    let accepted = tokio::time::timeout(std::time::Duration::from_secs(60), rx)
        .await
        .ok()
        .and_then(|r| r.ok())
        .unwrap_or(false);

    if !accepted {
        engine.resolve_guest_request(&request_id, false).await;
        return (
            StatusCode::OK,
            Json(GuestRequestResponse {
                ok: true,
                accepted: Some(false),
                guest_token: None,
                error: None,
            }),
        );
    }

    let token = engine.issue_guest_token().await;
    (
        StatusCode::OK,
        Json(GuestRequestResponse {
            ok: true,
            accepted: Some(true),
            guest_token: Some(token),
            error: None,
        }),
    )
}

async fn handle_pair_request(
    State(engine): State<Arc<AppEngine>>,
    ConnectInfo(remote): ConnectInfo<SocketAddr>,
    Json(mut payload): Json<PairRequestPayload>,
) -> impl IntoResponse {
    if payload.request_id.is_empty()
        || payload.from_id.is_empty()
        || payload.code.is_empty()
        || payload.secret.is_empty()
    {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "Missing pairing fields" })),
        );
    }

    let remote_ip = clean_remote_ip(remote);
    let remote_ts = is_tailscale_ip(&remote_ip);
    if payload.from_lan_ip.is_empty() || payload.from_lan_ip == "0.0.0.0" {
        payload.from_lan_ip = if remote_ts {
            String::new()
        } else {
            remote_ip.clone()
        };
    } else if is_tailscale_ip(&payload.from_lan_ip) {
        if payload.from_tailscale_ip.is_empty() {
            payload.from_tailscale_ip = payload.from_lan_ip.clone();
        }
        payload.from_lan_ip.clear();
    }
    if payload.from_tailscale_ip.is_empty() && remote_ts {
        payload.from_tailscale_ip = remote_ip;
    }
    if payload.from_name.is_empty() {
        payload.from_name = payload.from_id.clone();
    }
    if payload.from_http_port == 0 {
        payload.from_http_port = 3103;
    }

    engine.on_incoming_pair_request(payload).await;
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn handle_pair_respond(
    State(engine): State<Arc<AppEngine>>,
    ConnectInfo(remote): ConnectInfo<SocketAddr>,
    Json(mut payload): Json<PairRespondPayload>,
) -> impl IntoResponse {
    if payload.request_id.is_empty() || payload.from_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "Missing response fields" })),
        );
    }

    let remote_ip = clean_remote_ip(remote);
    let remote_ts = is_tailscale_ip(&remote_ip);
    if payload.from_lan_ip.is_empty() || payload.from_lan_ip == "0.0.0.0" {
        payload.from_lan_ip = if remote_ts {
            String::new()
        } else {
            remote_ip.clone()
        };
    } else if is_tailscale_ip(&payload.from_lan_ip) {
        if payload.from_tailscale_ip.is_empty() {
            payload.from_tailscale_ip = payload.from_lan_ip.clone();
        }
        payload.from_lan_ip.clear();
    }
    if payload.from_tailscale_ip.is_empty() && remote_ts {
        payload.from_tailscale_ip = remote_ip;
    }
    if payload.from_name.is_empty() {
        payload.from_name = payload.from_id.clone();
    }
    if payload.from_http_port == 0 {
        payload.from_http_port = 3103;
    }

    engine.on_incoming_pair_respond(payload).await;
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn handle_pair_unpair(
    State(engine): State<Arc<AppEngine>>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    let mut from_id = get_sender_id(&headers);
    if let Ok(v) = serde_json::from_slice::<serde_json::Value>(&body) {
        if let Some(id) = v.get("fromId").and_then(|s| s.as_str()) {
            if !id.is_empty() {
                from_id = id.to_string();
            }
        }
    }
    let token = get_header(&headers, headers::TOKEN);
    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "ok": false, "error": "Unauthorized" })),
        );
    }
    if !from_id.is_empty() {
        engine.on_incoming_unpair(&from_id).await;
    }
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn handle_batch_announce(
    State(engine): State<Arc<AppEngine>>,
    headers: HeaderMap,
    Json(mut payload): Json<BatchAnnouncePayload>,
) -> impl IntoResponse {
    let header_sender = get_sender_id(&headers);
    let token = get_header(&headers, headers::TOKEN);
    let from_id = if !header_sender.is_empty() {
        header_sender
    } else {
        payload.from_id.clone()
    };
    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "ok": false, "error": "Device not paired" })),
        );
    }
    if payload.batch_id.is_empty() {
        payload.batch_id = Uuid::new_v4().to_string();
    }
    payload.from_id = from_id;
    let batch_id = payload.batch_id.clone();
    engine.on_batch_announce(payload).await;
    (StatusCode::OK, Json(json!({ "ok": true, "batchId": batch_id })))
}

async fn handle_batch_cancel(
    State(engine): State<Arc<AppEngine>>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    let header_sender = get_sender_id(&headers);
    let token = get_header(&headers, headers::TOKEN);
    let parsed: BatchCancelPayload = if body.is_empty() {
        BatchCancelPayload {
            batch_id: None,
            from_id: String::new(),
            scope: None,
            transfer_id: None,
            reason: None,
        }
    } else {
        match serde_json::from_slice(&body) {
            Ok(p) => p,
            Err(_) => {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "ok": false, "error": "Invalid JSON" })),
                );
            }
        }
    };

    let from_id = if !header_sender.is_empty() {
        header_sender
    } else {
        parsed.from_id.clone()
    };
    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "ok": false, "error": "Device not paired" })),
        );
    }

    if let Some(ref tid) = parsed.transfer_id {
        if !tid.is_empty() {
            engine.mark_transfer_aborted(tid).await;
        }
    }
    if parsed.scope.as_deref() != Some("item") {
        if let Some(ref bid) = parsed.batch_id {
            if !bid.is_empty() {
                engine.mark_batch_cancelled(bid).await;
            }
        }
    }
    engine.on_batch_cancel(parsed.clone()).await;
    (
        StatusCode::OK,
        Json(json!({ "ok": true, "batchId": parsed.batch_id })),
    )
}

async fn handle_upload(
    State(engine): State<Arc<AppEngine>>,
    ConnectInfo(remote): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    body: Body,
) -> impl IntoResponse {
    let from_id = get_sender_id(&headers);
    let token = get_header(&headers, headers::TOKEN);
    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "ok": false, "error": "Device not paired" })),
        );
    }

    let transfer_id = {
        let h = get_header(&headers, headers::TRANSFER_ID);
        if h.is_empty() {
            Uuid::new_v4().to_string()
        } else {
            h
        }
    };
    let raw_filename = {
        let raw = get_header(&headers, headers::FILENAME);
        if raw.is_empty() {
            format!("beam-{}.bin", chrono::Utc::now().timestamp_millis())
        } else {
            percent_decode_str(&raw).decode_utf8_lossy().to_string()
        }
    };
    let mime = {
        let m = get_header(&headers, headers::MIME);
        if m.is_empty() {
            mime_guess::from_path(&raw_filename)
                .first_or_octet_stream()
                .to_string()
        } else {
            m
        }
    };
    let total_bytes: u64 = headers
        .get(axum::http::header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.parse().ok())
        .unwrap_or(0);

    let batch_id = {
        let b = get_header(&headers, headers::BATCH_ID);
        if b.is_empty() { None } else { Some(b) }
    };

    let remote_ip = clean_remote_ip(remote);
    let via = detect_via(&remote_ip);

    if engine
        .is_aborted_or_cancelled(&transfer_id, batch_id.as_deref())
        .await
    {
        return (
            StatusCode::CONFLICT,
            Json(json!(UploadResponse {
                ok: false,
                transfer_id,
                filename: raw_filename,
                saved_path: String::new(),
                saved_folder: None,
                size_bytes: 0,
                via,
                error: Some("Transfer skipped or batch cancelled".to_string()),
            })),
        );
    }

    let raw_rel_path = get_header(&headers, headers::REL_PATH);
    let (drop_dir, sort_by_cat) = engine.storage_prefs().await;
    let base_label = PathBuf::from(&drop_dir)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("Vela")
        .to_string();
    let (target_dir, saved_folder) = if let Some(sub) = sanitize_rel_subdir(&raw_rel_path) {
        let full = PathBuf::from(&drop_dir).join(&sub);
        let _ = tokio::fs::create_dir_all(&full).await;
        let label = format!("{}/{}", base_label, sub.to_string_lossy());
        (full, label)
    } else if sort_by_cat {
        let cat = classify_file_category(&raw_filename, &mime);
        (
            PathBuf::from(&drop_dir).join(cat),
            format!("{}/{}", base_label, cat),
        )
    } else {
        (PathBuf::from(&drop_dir), base_label)
    };

    let (final_name, final_path) = unique_file_path(&target_dir, &raw_filename);
    let mut file = match tokio::fs::File::create(&final_path).await {
        Ok(f) => f,
        Err(e) => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!(UploadResponse {
                    ok: false,
                    transfer_id,
                    filename: final_name,
                    saved_path: String::new(),
                    saved_folder: Some(saved_folder),
                    size_bytes: 0,
                    via,
                    error: Some(format!("Failed to create file: {e}")),
                })),
            );
        }
    };

    let batch_idx_1 = get_header(&headers, headers::BATCH_INDEX)
        .parse::<usize>()
        .ok()
        .map(|i| i + 1);
    let batch_total = get_header(&headers, headers::BATCH_TOTAL)
        .parse::<usize>()
        .ok()
        .filter(|&t| t > 1);
    let is_img = is_image_mime(&mime, &final_name);

    engine
        .on_upload_start(
            &transfer_id,
            &from_id,
            &final_name,
            total_bytes,
            via,
            batch_id.as_deref(),
            batch_idx_1,
            batch_total,
            is_img,
        )
        .await;

    let mut stream = body.into_data_stream();
    let mut received: u64 = 0;
    let mut last_emit = std::time::Instant::now();

    while let Some(chunk_res) = stream.next().await {
        if engine
            .is_aborted_or_cancelled(&transfer_id, batch_id.as_deref())
            .await
        {
            drop(file);
            let _ = tokio::fs::remove_file(&final_path).await;
            return (
                StatusCode::CONFLICT,
                Json(json!(UploadResponse {
                    ok: false,
                    transfer_id,
                    filename: final_name,
                    saved_path: String::new(),
                    saved_folder: Some(saved_folder),
                    size_bytes: received,
                    via,
                    error: Some("Transfer cancelled".to_string()),
                })),
            );
        }
        match chunk_res {
            Ok(chunk) => {
                if let Err(e) = file.write_all(&chunk).await {
                    drop(file);
                    let _ = tokio::fs::remove_file(&final_path).await;
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(json!(UploadResponse {
                            ok: false,
                            transfer_id,
                            filename: final_name,
                            saved_path: String::new(),
                            saved_folder: Some(saved_folder),
                            size_bytes: received,
                            via,
                            error: Some(format!("Write failed: {e}")),
                        })),
                    );
                }
                received += chunk.len() as u64;
                if last_emit.elapsed().as_millis() >= 60 {
                    last_emit = std::time::Instant::now();
                    let pct = if total_bytes > 0 {
                        ((received as f64 / total_bytes as f64) * 100.0).min(99.0) as u8
                    } else {
                        0
                    };
                    engine
                        .on_upload_progress(&transfer_id, received, total_bytes.max(received), pct)
                        .await;
                }
            }
            Err(e) => {
                drop(file);
                let _ = tokio::fs::remove_file(&final_path).await;
                engine.on_upload_error(&transfer_id).await;
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!(UploadResponse {
                        ok: false,
                        transfer_id,
                        filename: final_name,
                        saved_path: String::new(),
                        saved_folder: Some(saved_folder),
                        size_bytes: received,
                        via,
                        error: Some(format!("Stream error: {e}")),
                    })),
                );
            }
        }
    }

    let _ = file.flush().await;
    drop(file);

    if engine
        .is_aborted_or_cancelled(&transfer_id, batch_id.as_deref())
        .await
    {
        let _ = tokio::fs::remove_file(&final_path).await;
        return (
            StatusCode::CONFLICT,
            Json(json!(UploadResponse {
                ok: false,
                transfer_id,
                filename: final_name,
                saved_path: String::new(),
                saved_folder: Some(saved_folder),
                size_bytes: 0,
                via,
                error: Some("Transfer cancelled".to_string()),
            })),
        );
    }

    let saved_path_str = final_path.to_string_lossy().to_string();
    let is_img = is_image_mime(&mime, &final_name);

    engine
        .on_upload_complete(
            &transfer_id,
            &from_id,
            &final_name,
            &mime,
            &saved_path_str,
            &saved_folder,
            received,
            via,
            is_img,
            batch_id.as_deref(),
        )
        .await;

    (
        StatusCode::OK,
        Json(json!(UploadResponse {
            ok: true,
            transfer_id,
            filename: final_name,
            saved_path: saved_path_str,
            saved_folder: Some(saved_folder),
            size_bytes: received,
            via,
            error: None,
        })),
    )
}

async fn handle_clipboard(
    State(engine): State<Arc<AppEngine>>,
    ConnectInfo(remote): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    let via = detect_via(&clean_remote_ip(remote));
    let token = get_header(&headers, headers::TOKEN);
    let header_sender = get_sender_id(&headers);
    let content_type = get_header(&headers, "content-type").to_ascii_lowercase();
    let is_json = content_type.contains("application/json");

    let mut transfer_id = Uuid::new_v4().to_string();
    let mut from_id = header_sender;
    let mut from_name = "Peer".to_string();
    let mut text = if is_json {
        String::new()
    } else {
        String::from_utf8_lossy(&body).to_string()
    };
    let mut passive = false;
    let mut hash = None;

    if let Ok(parsed) = serde_json::from_slice::<PeerClipboardRequest>(&body) {
        if !parsed.transfer_id.is_empty() {
            transfer_id = parsed.transfer_id;
        }
        if !parsed.from_id.is_empty() {
            from_id = parsed.from_id;
        }
        if !parsed.from_name.is_empty() {
            from_name = parsed.from_name;
        }
        if let Some(p) = parsed.passive {
            passive = p;
        }
        if parsed.hash.is_some() {
            hash = parsed.hash;
        }
        text = parsed.text;
    }

    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(PeerClipboardResponse {
                ok: false,
                transfer_id,
                error: Some("Device not paired".to_string()),
            }),
        );
    }

    if text.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(PeerClipboardResponse {
                ok: false,
                transfer_id,
                error: Some("Empty clipboard payload".to_string()),
            }),
        );
    }

    engine
        .on_incoming_clipboard(transfer_id.clone(), from_id, from_name, text, passive, hash, via)
        .await;

    (
        StatusCode::OK,
        Json(PeerClipboardResponse {
            ok: true,
            transfer_id,
            error: None,
        }),
    )
}

async fn handle_clipboard_image(
    State(engine): State<Arc<AppEngine>>,
    ConnectInfo(remote): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    let via = detect_via(&clean_remote_ip(remote));
    let token = get_header(&headers, headers::TOKEN);
    let from_id = get_sender_id(&headers);

    if !check_peer_auth(&engine, &from_id, &token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "ok": false, "error": "Device not paired" })),
        );
    }

    if body.len() > MAX_CLIPBOARD_IMAGE_BYTES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({ "ok": false, "error": "Clipboard image exceeds 12 MB limit" })),
        );
    }
    if body.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "Empty image payload" })),
        );
    }

    let computed_hash = hex::encode(Sha256::digest(&body));
    let header_hash = get_header(&headers, headers::CLIP_HASH).to_ascii_lowercase();
    let hash = if header_hash.len() == 64 && header_hash.chars().all(|c| c.is_ascii_hexdigit()) {
        header_hash
    } else {
        computed_hash.clone()
    };

    let transfer_id = {
        let t = get_header(&headers, headers::TRANSFER_ID);
        if t.is_empty() {
            Uuid::new_v4().to_string()
        } else {
            t
        }
    };

    engine
        .on_incoming_clipboard_image(transfer_id, from_id, hash, body.to_vec(), via)
        .await;

    (StatusCode::OK, Json(json!({ "ok": true, "hash": computed_hash })))
}

fn sanitize_rel_subdir(raw: &str) -> Option<PathBuf> {
    if raw.trim().is_empty() {
        return None;
    }
    let decoded = percent_decode_str(raw).decode_utf8_lossy().to_string();
    let parts: Vec<&str> = decoded
        .split(['/', '\\'])
        .filter(|s| !s.is_empty())
        .collect();
    if parts.len() <= 1 {
        return None;
    }
    let mut sub = PathBuf::new();
    for seg in &parts[..parts.len() - 1] {
        let clean = seg.trim();
        if clean.is_empty() || clean == "." || clean == ".." || clean.contains(':') {
            return None;
        }
        sub.push(clean);
    }
    if sub.as_os_str().is_empty() {
        None
    } else {
        Some(sub)
    }
}

#[cfg(test)]
mod tests {
    use super::sanitize_rel_subdir;
    use std::path::PathBuf;

    #[test]
    fn sanitizes_valid_and_malicious_rel_paths() {
        assert_eq!(
            sanitize_rel_subdir("Photos%202026/Trip/img.png"),
            Some(PathBuf::from("Photos 2026").join("Trip"))
        );
        assert_eq!(
            sanitize_rel_subdir("Docs\\Work\\report.pdf"),
            Some(PathBuf::from("Docs").join("Work"))
        );
        assert_eq!(sanitize_rel_subdir("single.txt"), None);
        assert_eq!(sanitize_rel_subdir("../../etc/passwd"), None);
        assert_eq!(sanitize_rel_subdir("C:\\Windows\\system.ini"), None);
    }
}
