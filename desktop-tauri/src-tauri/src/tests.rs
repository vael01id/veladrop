use crate::config::{load_paired_devices, DesktopConfig};
use crate::protocol::*;
use crate::receiver::{start_dual_servers, ReceiverEvent, ReceiverShared};
use crate::tls::{ensure_tls_identity, is_tls_pin_mismatch_err, send_http_request, sha256_hex};
use crate::webdrop::{generate_qr_svg, render_web_drop_html, PinVerifyError, WebDropManager};
use bytes::Bytes;
use hyper::Method;
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use tokio::sync::mpsc;

fn temp_test_dir(tag: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("vela-rust-test-{tag}-{}", uuid::Uuid::new_v4()));
    fs::create_dir_all(&dir).unwrap();
    dir
}

fn make_test_config(dir: &PathBuf) -> DesktopConfig {
    let drop_dir = dir.join("drop");
    fs::create_dir_all(&drop_dir).unwrap();
    DesktopConfig {
        token: "test-global-token".to_string(),
        device_id: "pc-test0001".to_string(),
        name: "TestPC".to_string(),
        kind: DeviceKind::Pc,
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 0,
        https_port: 0,
        accent_color: "#0A59F7".to_string(),
        signaling_urls: Vec::new(),
        vault_urls: Vec::new(),
        drop_dir,
        auto_clipboard_sync: true,
        auto_open_received: false,
        sort_by_category: false,
        ble_proximity_enabled: false,
        start_on_login: false,
        active_target_id: None,
        config_path: dir.join("config.json"),
        paired_path: dir.join("paired.json"),
        tls_cert_path: dir.join("tls-cert.pem"),
        tls_key_path: dir.join("tls-key.pem"),
    }
}

#[test]
fn sanitize_rel_path_blocks_traversal_and_ads() {
    assert_eq!(sanitize_rel_path("Project/Sub/file.txt"), "Project/Sub/file.txt");
    assert_eq!(sanitize_rel_path("Project\\Sub\\doc.pdf"), "Project/Sub/doc.pdf");
    assert_eq!(sanitize_rel_path("../evil.txt"), "");
    assert_eq!(sanitize_rel_path("a/b/../../etc/passwd"), "");
    assert_eq!(sanitize_rel_path("C:\\Windows\\system.ini"), "");
    assert_eq!(sanitize_rel_path("folder/file.txt:stream"), "");
    assert_eq!(sanitize_rel_path("folder/bad\0name.txt"), "");
    assert_eq!(sanitize_rel_path("%2e%2e/escape.txt"), "");
}

#[test]
fn extract_single_handoff_url_guards_schemes() {
    assert_eq!(
        extract_single_handoff_url("https://github.com/vael01id/veladrop"),
        Some("https://github.com/vael01id/veladrop".to_string())
    );
    assert_eq!(
        extract_single_handoff_url("  http://localhost:3102/health  "),
        Some("http://localhost:3102/health".to_string())
    );
    assert_eq!(extract_single_handoff_url("javascript:alert(1)"), None);
    assert_eq!(extract_single_handoff_url("file:///C:/Windows/win.ini"), None);
    assert_eq!(extract_single_handoff_url("data:text/html,hi"), None);
    assert_eq!(extract_single_handoff_url("https://a.com\nhttps://b.com"), None);
    assert_eq!(extract_single_handoff_url("check out https://a.com"), None);
}

#[test]
fn web_drop_offline_html_zero_external_urls_qr_and_pin_auth() {
    let html_on = render_web_drop_html("TestPC", true);
    let html_off = render_web_drop_html("TestPC", false);
    assert!(!html_on.contains("http://"), "Web Drop HTML must have 0 external http:// URLs");
    assert!(!html_on.contains("https://"), "Web Drop HTML must have 0 external https:// URLs");
    assert!(html_on.contains("Vela Web Drop"));
    assert!(html_off.contains("Web Drop is currently inactive"));

    let mgr = WebDropManager::new(|| {});
    assert_eq!(mgr.verify_pin("123456", "127.0.0.1"), Err(PinVerifyError::Inactive));

    mgr.start(WEB_DROP_DURATION_MS);
    let snap = mgr.get_snapshot("192.168.0.50", 3102);
    assert!(snap.active);
    assert_eq!(snap.pin.len(), 6);
    assert!(snap.qr_svg.contains("<svg"));
    assert!(
        !snap
            .qr_svg
            .replace("http://www.w3.org/2000/svg", "")
            .contains("http://")
            && !snap.qr_svg.contains("https://")
    );

    let svg = generate_qr_svg(&snap.url).unwrap();
    assert!(svg.contains("<svg"));

    // Wrong PIN fails and triggers rate-limit after 10 attempts
    let bad_pin = if snap.pin == "000000" { "111111" } else { "000000" };
    for _ in 0..10 {
        assert_eq!(mgr.verify_pin(bad_pin, "10.0.0.9"), Err(PinVerifyError::InvalidPin));
    }
    assert_eq!(mgr.verify_pin(&snap.pin, "10.0.0.9"), Err(PinVerifyError::RateLimited));

    // Valid PIN from fresh IP succeeds
    let token = mgr.verify_pin(&snap.pin, "10.0.0.10").unwrap();
    assert!(mgr.verify_token(&token));
    assert!(!mgr.verify_token("wrong-token"));
}

#[tokio::test]
async fn tls_cert_reload_pin_reject_chunked_resume_and_guest_isolation() {
    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("e2e");
    let cfg = make_test_config(&dir);

    // 1. Cert generation & disk reload preserves identical SHA-256 fingerprint
    let id1 = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let id2 = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    assert_eq!(id1.cert_fingerprint, id2.cert_fingerprint);
    assert!(is_valid_cert_fingerprint(&id1.cert_fingerprint));

    // 2. Boot dual HTTP + HTTPS receiver on ephemeral ports
    let peer_secret = "shared-secret-0123456789abcdef".to_string();
    let paired_peer = PairedDeviceRecord {
        device_id: "phone-test".to_string(),
        name: "Garnet".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: peer_secret.clone(),
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 3103,
        https_port: Some(3113),
        cert_fingerprint: Some("a".repeat(64)),
        accent_color: "#0A59F7".to_string(),
        paired_at: now_ms(),
    };

    let guest_enabled = Arc::new(AtomicBool::new(false));
    let guest_flag = guest_enabled.clone();
    let web_drop = Arc::new(WebDropManager::new(|| {}));
    let (tx, mut rx) = mpsc::unbounded_channel::<ReceiverEvent>();

    let p1 = paired_peer.clone();
    let p2 = paired_peer.clone();
    let recv = ReceiverShared::new(
        cfg.clone(),
        id1.clone(),
        web_drop,
        tx,
        move |id| if id == p1.device_id { Some(p1.clone()) } else { None },
        move |tok| if tok == p2.shared_secret { Some(p2.clone()) } else { None },
        || false,
        move || {
            if guest_flag.load(Ordering::SeqCst) {
                (true, 600)
            } else {
                (false, 0)
            }
        },
    );

    // Auto-accept guest prompt in background task
    tokio::spawn(async move {
        while let Some(ev) = rx.recv().await {
            if let ReceiverEvent::GuestPrompt { responder, .. } = ev {
                let _ = responder.send(true);
            }
        }
    });

    let (http_port, https_port) = start_dual_servers(recv).await.unwrap();

    // 3. Matching TLS pin succeeds; wrong TLS pin hard-fails BEFORE HTTP headers
    let ok_res = send_http_request(
        "127.0.0.1",
        https_port,
        Method::GET,
        paths::HEALTH,
        &[],
        Bytes::new(),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(ok_res.status, 200);

    let wrong_fp = "f".repeat(64);
    let mismatch_err = send_http_request(
        "127.0.0.1",
        https_port,
        Method::GET,
        paths::HEALTH,
        &[],
        Bytes::new(),
        Some(&wrong_fp),
        3000,
    )
    .await
    .unwrap_err();
    assert!(
        is_tls_pin_mismatch_err(&mismatch_err),
        "Expected TLS_PIN_MISMATCH, got: {mismatch_err}"
    );

    // 4. Chunked upload: 422 rollback on bad SHA-256, 409 on bad offset, resume via upload-status, finalize!
    let chunk0 = vec![0x41u8; 4096];
    let chunk1 = vec![0x42u8; 2048];
    let total_size = (chunk0.len() + chunk1.len()) as u64;
    let tid = "chunk-test-1";
    let base_headers = |off: u64, len: usize, sha: &str| -> Vec<(String, String)> {
        vec![
            ("authorization".to_string(), format!("Bearer {peer_secret}")),
            (headers::SENDER_ID.to_string(), "phone-test".to_string()),
            (headers::TRANSFER_ID.to_string(), tid.to_string()),
            (headers::FILE_NAME.to_string(), "big.bin".to_string()),
            (headers::TOTAL_SIZE.to_string(), total_size.to_string()),
            (headers::CHUNK_OFFSET.to_string(), off.to_string()),
            (headers::CHUNK_LENGTH.to_string(), len.to_string()),
            (headers::CHUNK_SHA256.to_string(), sha.to_string()),
        ]
    };

    // Corrupted SHA-256 -> 422 + rollback to 0
    let r_422 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD_CHUNK,
        &base_headers(0, chunk0.len(), &"0".repeat(64)),
        Bytes::from(chunk0.clone()),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_422.status, 422);

    // Out-of-order offset -> 409 with receivedBytes = 0
    let r_409 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD_CHUNK,
        &base_headers(4096, chunk1.len(), &sha256_hex(&chunk1)),
        Bytes::from(chunk1.clone()),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_409.status, 409);
    assert_eq!(r_409.header(headers::RECEIVED_BYTES), Some("0"));

    // Valid chunk 0 -> 200
    let r_c0 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD_CHUNK,
        &base_headers(0, chunk0.len(), &sha256_hex(&chunk0)),
        Bytes::from(chunk0.clone()),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_c0.status, 200);

    // Query upload-status -> receivedBytes == 4096
    let r_st = send_http_request(
        "127.0.0.1",
        https_port,
        Method::GET,
        &format!("{}?transferId={tid}", paths::PEER_UPLOAD_STATUS),
        &[
            ("authorization".to_string(), format!("Bearer {peer_secret}")),
            (headers::SENDER_ID.to_string(), "phone-test".to_string()),
        ],
        Bytes::new(),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_st.status, 200);
    let st_json: UploadStatusResponse = r_st.json().unwrap();
    assert_eq!(st_json.received_bytes, 4096);
    assert!(!st_json.completed);

    // Valid chunk 1 -> 200 completed=true + exact file on disk
    let r_c1 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD_CHUNK,
        &base_headers(4096, chunk1.len(), &sha256_hex(&chunk1)),
        Bytes::from(chunk1.clone()),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_c1.status, 200);
    let c1_json: UploadChunkResponse = r_c1.json().unwrap();
    assert_eq!(c1_json.completed, Some(true));
    let saved_bytes = fs::read(c1_json.saved_path.unwrap()).unwrap();
    assert_eq!(saved_bytes.len(), chunk0.len() + chunk1.len());
    assert_eq!(&saved_bytes[..chunk0.len()], &chunk0[..]);
    assert_eq!(&saved_bytes[chunk0.len()..], &chunk1[..]);

    // 5. Guest Mode: 403 when off; when on -> single-use TLS token, never written to paired.json
    let guest_body = Bytes::from(
        serde_json::to_vec(&GuestRequestPayload {
            transfer_id: "guest-tx-1".to_string(),
            from_device_id: "guest-phone-99".to_string(),
            from_name: "Stranger".to_string(),
            from_platform: Some("phone".to_string()),
            file_name: "note.txt".to_string(),
            file_size: 5,
            mime_type: Some("text/plain".to_string()),
        })
        .unwrap(),
    );
    let r_goff = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::GUEST_REQUEST,
        &[("content-type".to_string(), "application/json".to_string())],
        guest_body.clone(),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_goff.status, 403);

    guest_enabled.store(true, Ordering::SeqCst);
    let r_gon = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::GUEST_REQUEST,
        &[("content-type".to_string(), "application/json".to_string())],
        guest_body,
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_gon.status, 200);
    let g_resp: GuestRequestResponse = r_gon.json().unwrap();
    assert_eq!(g_resp.accepted, Some(true));
    let g_tok = g_resp.guest_token.unwrap();

    // Plaintext HTTP guest upload must fail with 426 tls_required
    let g_hdrs = vec![
        ("authorization".to_string(), format!("Bearer {g_tok}")),
        (headers::TRANSFER_ID.to_string(), "guest-tx-1".to_string()),
        (headers::FILE_NAME.to_string(), "note.txt".to_string()),
    ];
    let r_g_http = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::PEER_UPLOAD,
        &g_hdrs,
        Bytes::from_static(b"hello"),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_g_http.status, 426);

    // Pinned HTTPS guest upload succeeds once
    let r_g_tls = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD,
        &g_hdrs,
        Bytes::from_static(b"hello"),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_g_tls.status, 200);

    // Replay of same single-use guest token MUST fail with 401
    let r_g_replay = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD,
        &g_hdrs,
        Bytes::from_static(b"again"),
        Some(&id1.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r_g_replay.status, 401);

    // Guest device was NEVER persisted to paired.json
    assert!(load_paired_devices(&cfg.paired_path).is_empty());

    let _ = fs::remove_dir_all(&dir);
}
