use crate::config::{
    load_paired_devices, remove_user_preference_key, save_user_preference, validate_writable_dir,
    DesktopConfig, StoredConfig,
};
use crate::protocol::*;
use crate::receiver::{start_dual_servers, ReceiverEvent, ReceiverShared};
use crate::tls::{ensure_tls_identity, is_tls_pin_mismatch_err, send_http_request, sha256_hex};
use crate::webdrop::{generate_qr_svg, render_web_drop_html, PinVerifyError, WebDropManager};
use bytes::Bytes;
use hyper::Method;
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, RwLock};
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
        drop_dir: drop_dir.clone(),
        default_drop_dir: drop_dir,
        auto_clipboard_sync: true,
        auto_open_received: false,
        sort_by_category: false,
        ble_proximity_enabled: false,
        start_on_login: false,
        start_on_login_configured: true,
        auto_check_updates: true,
        sound_enabled: true,
        sound_volume: 40,
        clipboard_sound_enabled: false,
        tab_handoff_enabled: true,
        tab_handoff_token: "test-tab-handoff-token-1234567890".to_string(),
        wireless_adb_enabled: false,
        wireless_adb_auto_connect: true,
        universal_control_enabled: false,
        universal_control_edge: "right".to_string(),
        universal_control_sensitivity: 1.0,
        last_update_check_at: None,
        dismissed_update_version: None,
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
    assert!(html_on.contains("M 86.4 31.0") && html_on.contains("M 13.6 31.0"));
    assert!(html_off.contains("Web Drop is currently inactive"));

    // Tray glyph renders non-empty V-Wing pixels with transparent corners
    let tray = crate::mime::render_tray_rgba(32, true, true);
    assert_eq!(tray.len(), 32 * 32 * 4);
    assert_eq!(tray[3], 0, "top-left corner must stay transparent");
    let lit = tray.chunks_exact(4).filter(|px| px[3] > 200).count();
    assert!(lit > 100 && lit < 700, "unexpected tray V-wing fill count: {lit}");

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
        Arc::new(RwLock::new(cfg.drop_dir.clone())),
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

#[tokio::test]
async fn live_drop_dir_mutation_persistence_and_validation() {
    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("dropdir");
    let cfg = make_test_config(&dir);
    let dir_a = cfg.drop_dir.clone();
    let dir_b = dir.join("custom-drive-drop");

    // 1. validate_writable_dir: empty & non-directory fail, valid folder succeeds and leaves no probe file
    assert!(validate_writable_dir(std::path::Path::new("")).is_err());
    let blocking_file = dir.join("not-a-dir.txt");
    fs::write(&blocking_file, b"x").unwrap();
    assert!(validate_writable_dir(&blocking_file).is_err());

    let validated_b = validate_writable_dir(&dir_b).unwrap();
    assert_eq!(validated_b, dir_b);
    assert!(dir_b.is_dir());
    assert_eq!(fs::read_dir(&dir_b).unwrap().count(), 0);

    // 2. config.json persistence round-trip + clean key removal on reset
    save_user_preference(
        &cfg.config_path,
        StoredConfig {
            name: Some("KeepName".to_string()),
            drop_dir: Some(dir_b.to_string_lossy().into_owned()),
            ..Default::default()
        },
    );
    let loaded: StoredConfig =
        serde_json::from_str(&fs::read_to_string(&cfg.config_path).unwrap()).unwrap();
    assert_eq!(loaded.drop_dir.as_deref(), Some(dir_b.to_string_lossy().as_ref()));
    assert_eq!(loaded.name.as_deref(), Some("KeepName"));

    remove_user_preference_key(&cfg.config_path, "dropDir");
    let after_reset: StoredConfig =
        serde_json::from_str(&fs::read_to_string(&cfg.config_path).unwrap()).unwrap();
    assert_eq!(after_reset.drop_dir, None);
    assert_eq!(after_reset.name.as_deref(), Some("KeepName"));

    // 3. Live ReceiverShared drop_dir mutation takes effect immediately without restart
    let id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let peer_secret = "dropdir-secret-0123456789abcdef".to_string();
    let paired_peer = PairedDeviceRecord {
        device_id: "phone-dropdir".to_string(),
        name: "Garnet".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: peer_secret.clone(),
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 3103,
        https_port: Some(3113),
        cert_fingerprint: Some("b".repeat(64)),
        accent_color: "#0A59F7".to_string(),
        paired_at: now_ms(),
    };
    let shared_drop_dir = Arc::new(RwLock::new(dir_a.clone()));
    let web_drop = Arc::new(WebDropManager::new(|| {}));
    let (tx, _rx) = mpsc::unbounded_channel::<ReceiverEvent>();
    let p1 = paired_peer.clone();
    let p2 = paired_peer.clone();
    let recv = ReceiverShared::new(
        cfg.clone(),
        shared_drop_dir.clone(),
        id.clone(),
        web_drop,
        tx,
        move |pid| if pid == p1.device_id { Some(p1.clone()) } else { None },
        move |tok| if tok == p2.shared_secret { Some(p2.clone()) } else { None },
        || false,
        || (false, 0),
    );
    assert_eq!(recv.partial_dir(), dir_a.join(".vela-partial"));

    let (_http_port, https_port) = start_dual_servers(recv.clone()).await.unwrap();

    // Upload 1 lands in dir_a
    let r1 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD,
        &[
            ("authorization".to_string(), format!("Bearer {peer_secret}")),
            (headers::SENDER_ID.to_string(), paired_peer.device_id.clone()),
            (headers::TRANSFER_ID.to_string(), "dropdir-tx-1".to_string()),
            (headers::FILE_NAME.to_string(), "first.txt".to_string()),
        ],
        Bytes::from_static(b"alpha"),
        Some(&id.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r1.status, 200);
    assert_eq!(fs::read(dir_a.join("first.txt")).unwrap(), b"alpha");

    // Mutate active drop_dir at runtime -> dir_b (NO restart)
    *shared_drop_dir.write().unwrap() = dir_b.clone();
    assert_eq!(recv.current_drop_dir(), dir_b);
    assert_eq!(recv.partial_dir(), dir_b.join(".vela-partial"));

    // Chunked upload 2 stages under dir_b/.vela-partial and lands directly in dir_b
    let payload = b"bravo-chunk-data";
    let r2 = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::PEER_UPLOAD_CHUNK,
        &[
            ("authorization".to_string(), format!("Bearer {peer_secret}")),
            (headers::SENDER_ID.to_string(), paired_peer.device_id.clone()),
            (headers::TRANSFER_ID.to_string(), "dropdir-tx-2".to_string()),
            (headers::FILE_NAME.to_string(), "second.txt".to_string()),
            (headers::TOTAL_SIZE.to_string(), payload.len().to_string()),
            (headers::CHUNK_OFFSET.to_string(), "0".to_string()),
            (headers::CHUNK_LENGTH.to_string(), payload.len().to_string()),
            (headers::CHUNK_SHA256.to_string(), sha256_hex(payload)),
        ],
        Bytes::from_static(payload),
        Some(&id.cert_fingerprint),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(r2.status, 200);
    let r2_json: UploadChunkResponse = r2.json().unwrap();
    assert_eq!(r2_json.completed, Some(true));
    assert_eq!(fs::read(dir_b.join("second.txt")).unwrap(), payload);
    assert!(!dir_a.join("second.txt").exists());
    assert!(dir_b.join(".vela-partial").is_dir());

    // Reset back to dir_a -> immediate
    *shared_drop_dir.write().unwrap() = dir_a.clone();
    assert_eq!(recv.current_drop_dir(), dir_a);
    assert_eq!(recv.partial_dir(), dir_a.join(".vela-partial"));

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn drag_end_220ms_grace_preserves_delayed_drop_and_closes_when_unclaimed() {
    use crate::core::{run_drag_end_grace_after, VelaCore, DRAG_END_GRACE_MS};

    let (core, _rx) = VelaCore::initialize();
    assert_eq!(DRAG_END_GRACE_MS, 220);

    // 1. Simulate active file drag over Portal -> mouse-up fires DragEdgeEvent::End
    {
        let mut g = core.state.write().unwrap();
        g.drag_armed = true;
        g.overlay_mode = OverlayMode::Portal;
        g.portal_opened_by_drag = true;
        g.cached_drag_paths = vec![r"C:\Temp\sample.pdf".to_string()];
    }

    let end_gen = core.bump_drop_gen();
    let grace_task = tokio::spawn(run_drag_end_grace_after(
        core.clone(),
        end_gen,
        DRAG_END_GRACE_MS,
    ));

    // 60ms after VK_LBUTTON release: probe/portal & cached paths MUST still be intact!
    tokio::time::sleep(std::time::Duration::from_millis(60)).await;
    {
        let g = core.state.read().unwrap();
        assert_eq!(g.overlay_mode, OverlayMode::Portal);
        assert!(g.portal_opened_by_drag);
        assert_eq!(g.cached_drag_paths, vec![r"C:\Temp\sample.pdf".to_string()]);
    }

    // Delayed FileDrop arrives at 60ms and bumps drop_gen -> cancels the 220ms premature close
    core.bump_drop_gen();
    let prematurely_closed = grace_task.await.unwrap();
    assert!(
        !prematurely_closed,
        "220ms grace window must NOT close portal when FileDrop claims drop within 60ms"
    );
    assert_eq!(core.get_cached_drag_paths(), vec![r"C:\Temp\sample.pdf".to_string()]);

    // 2. Now simulate an aborted drag where NO drop arrives within 220ms -> MUST clean up & close!
    let abort_gen = core.bump_drop_gen();
    let closed_after_grace =
        run_drag_end_grace_after(core.clone(), abort_gen, DRAG_END_GRACE_MS).await;
    assert!(
        closed_after_grace,
        "Unclaimed drag must clean up and close after 220ms grace window"
    );
    {
        let g = core.state.read().unwrap();
        assert_eq!(g.overlay_mode, OverlayMode::Idle);
        assert!(!g.drag_armed);
        assert!(!g.portal_opened_by_drag);
        assert!(g.cached_drag_paths.is_empty());
    }
}

#[test]
fn portal_probe_rect_scales_and_never_shrinks_below_arm_band() {
    use crate::core::VelaCore;
    use crate::win32_native::ScreenBounds;

    let mon_1080 = ScreenBounds {
        x: 0,
        y: 0,
        width: 1920,
        height: 1080,
        scale_factor_x100: 100,
    };
    let (x, y, w, h) = VelaCore::portal_probe_rect(mon_1080);
    assert_eq!(y, 0);
    assert_eq!(h, 350);
    assert!(w >= 720 && w <= 1920);
    assert_eq!(x, (1920 - w) / 2);

    let mon_150 = ScreenBounds {
        x: 0,
        y: 0,
        width: 2560,
        height: 1440,
        scale_factor_x100: 150,
    };
    let (_x2, y2, w2, h2) = VelaCore::portal_probe_rect(mon_150);
    assert_eq!(y2, 0);
    assert_eq!(h2, 525);
    assert!(w2 >= 1080);
}

fn sample_upload_start(transfer_id: &str, filename: &str) -> ReceiverEvent {
    ReceiverEvent::UploadStart {
        transfer_id: transfer_id.to_string(),
        from_id: "phone-test".to_string(),
        from_name: Some("Garnet".to_string()),
        filename: filename.to_string(),
        mime: "application/octet-stream".to_string(),
        kind: TransferKind::File,
        size_bytes: 1024 * 1024,
        via: TransferVia::DirectLan,
        batch: None,
    }
}

fn sample_batch_announce(batch_id: &str, item_ids: &[&str]) -> ReceiverEvent {
    ReceiverEvent::BatchAnnounce {
        payload: BatchAnnouncePayload {
            batch_id: batch_id.to_string(),
            from_id: "phone-test".to_string(),
            from_name: "Garnet".to_string(),
            total_files: item_ids.len(),
            total_bytes: (item_ids.len() as u64) * 1024 * 1024,
            items: item_ids
                .iter()
                .enumerate()
                .map(|(idx, tid)| BatchAnnounceItem {
                    index: idx,
                    transfer_id: (*tid).to_string(),
                    filename: format!("file-{idx}.bin"),
                    rel_path: None,
                    mime: "application/octet-stream".to_string(),
                    kind: TransferKind::File,
                    size_bytes: 1024 * 1024,
                    thumb_base64: None,
                })
                .collect(),
        },
        via: TransferVia::DirectLan,
    }
}

async fn wait_for_incoming_cleared(core: &crate::core::VelaCore) {
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_millis(1200);
    loop {
        {
            let g = core.state.read().unwrap();
            if g.active_incoming.is_none()
                && g.active_incoming_batch.is_none()
                && !g.incoming_closing
            {
                return;
            }
        }
        if tokio::time::Instant::now() >= deadline {
            return;
        }
        tokio::time::sleep(std::time::Duration::from_millis(20)).await;
    }
}

#[tokio::test]
async fn remote_single_cancel_legacy_and_new_payloads_trigger_swallow_and_clear() {
    use crate::core::VelaCore;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("cancel-routing");
    let (core, _rx) = VelaCore::initialize_from_config(make_test_config(&dir));

    // 1. Legacy Android single cancel: scope="item", batchId="", transferId=tid
    core.handle_receiver_event(sample_upload_start("tx-legacy", "a.bin")).await;
    core.handle_receiver_event(ReceiverEvent::BatchCancel(BatchCancelPayload {
        batch_id: Some(String::new()),
        from_id: "phone-test".to_string(),
        scope: Some("item".to_string()),
        transfer_id: Some("tx-legacy".to_string()),
        reason: Some("user_cancelled".to_string()),
    }))
    .await;
    assert!(core.receiver.is_transfer_aborted("tx-legacy"));
    {
        let g = core.state.read().unwrap();
        assert!(g.incoming_closing, "legacy single cancel must trigger swallow close");
        let inc = g.active_incoming.as_ref().expect("capsule must remain during 560ms swallow");
        assert_eq!(inc.status, "error");
        assert_eq!(inc.error.as_deref(), Some("Cancelled"));
    }
    wait_for_incoming_cleared(&core).await;
    {
        let g = core.state.read().unwrap();
        assert!(g.active_incoming.is_none());
        assert!(!g.incoming_closing);
        assert_eq!(g.overlay_mode, OverlayMode::Idle);
    }

    // 2. New Android single cancel: scope="all", batchId=None, transferId=tid
    core.handle_receiver_event(sample_upload_start("tx-new", "b.bin")).await;
    core.handle_receiver_event(ReceiverEvent::BatchCancel(BatchCancelPayload {
        batch_id: None,
        from_id: "phone-test".to_string(),
        scope: Some("all".to_string()),
        transfer_id: Some("tx-new".to_string()),
        reason: Some("user_cancelled".to_string()),
    }))
    .await;
    assert!(core.receiver.is_transfer_aborted("tx-new"));
    {
        let g = core.state.read().unwrap();
        assert!(g.incoming_closing);
        assert!(g.active_incoming.is_some());
    }
    wait_for_incoming_cleared(&core).await;
    {
        let g = core.state.read().unwrap();
        assert!(g.active_incoming.is_none());
        assert!(!g.incoming_closing);
    }

    // 3. Backward-compat old APK race: single tid placed in batchId, transferId=None
    core.handle_receiver_event(sample_upload_start("tx-in-bid", "c.bin")).await;
    core.handle_receiver_event(ReceiverEvent::BatchCancel(BatchCancelPayload {
        batch_id: Some("tx-in-bid".to_string()),
        from_id: "phone-test".to_string(),
        scope: Some("all".to_string()),
        transfer_id: None,
        reason: Some("user_cancelled".to_string()),
    }))
    .await;
    assert!(core.receiver.is_transfer_aborted("tx-in-bid"));
    assert!(core.state.read().unwrap().incoming_closing);
    wait_for_incoming_cleared(&core).await;
    assert!(core.state.read().unwrap().active_incoming.is_none());

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn cancel_single_and_batch_are_idempotent_with_swallow() {
    use crate::core::VelaCore;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("cancel-idem");
    let (core, _rx) = VelaCore::initialize_from_config(make_test_config(&dir));

    // Single cancel idempotency
    core.handle_receiver_event(sample_upload_start("tx-idem", "one.bin")).await;
    core.cancel_incoming_single("tx-idem", false);
    let gen_single = core.dismiss_gen_value();
    assert!(core.state.read().unwrap().incoming_closing);
    core.cancel_incoming_single("tx-idem", false);
    core.begin_incoming_close(Some("tx-idem"));
    assert_eq!(
        core.dismiss_gen_value(),
        gen_single,
        "repeated single cancel must NOT double-bump dismiss_gen"
    );
    wait_for_incoming_cleared(&core).await;
    assert!(core.state.read().unwrap().active_incoming.is_none());

    // Batch cancel via begin_incoming_close + idempotency
    core.handle_receiver_event(sample_batch_announce("batch-idem", &["bi-1", "bi-2"])).await;
    core.begin_incoming_close(Some("batch-idem"));
    let gen_batch = core.dismiss_gen_value();
    assert!(core.receiver.is_batch_cancelled(Some("batch-idem")));
    {
        let g = core.state.read().unwrap();
        assert!(g.incoming_closing);
        let b = g.active_incoming_batch.as_ref().expect("batch must remain during 560ms swallow");
        assert_eq!(b.status, "cancelled");
        assert!(b.items.iter().all(|it| it.status == BatchItemStatus::Cancelled));
    }
    core.cancel_incoming_batch("batch-idem", false);
    assert_eq!(
        core.dismiss_gen_value(),
        gen_batch,
        "repeated batch cancel must NOT double-bump dismiss_gen"
    );
    wait_for_incoming_cleared(&core).await;
    {
        let g = core.state.read().unwrap();
        assert!(g.active_incoming_batch.is_none());
        assert!(!g.incoming_closing);
        assert_eq!(g.overlay_mode, OverlayMode::Idle);
    }

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn late_upload_error_and_progress_after_cancel_do_not_stall_swallow() {
    use crate::core::VelaCore;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("cancel-late-err");
    let (core, _rx) = VelaCore::initialize_from_config(make_test_config(&dir));

    // Single transfer cancel followed by stale UploadProgress + UploadError
    core.handle_receiver_event(sample_upload_start("tx-race", "big.bin")).await;
    core.cancel_incoming_single("tx-race", false);
    let gen_single = core.dismiss_gen_value();

    core.handle_receiver_event(ReceiverEvent::UploadProgress {
        transfer_id: "tx-race".to_string(),
        received_bytes: 512_000,
        size_bytes: 1_048_576,
        pct: 49,
        batch_id: None,
    })
    .await;
    core.handle_receiver_event(ReceiverEvent::UploadError {
        transfer_id: "tx-race".to_string(),
        error: "connection reset by peer".to_string(),
        batch_id: None,
    })
    .await;

    assert_eq!(
        core.dismiss_gen_value(),
        gen_single,
        "late UploadError after single cancel must NOT bump dismiss_gen"
    );
    {
        let g = core.state.read().unwrap();
        assert!(g.incoming_closing);
        let inc = g.active_incoming.as_ref().unwrap();
        assert_eq!(inc.error.as_deref(), Some("Cancelled"));
        assert_eq!(inc.pct, 0);
    }
    wait_for_incoming_cleared(&core).await;
    assert!(core.state.read().unwrap().active_incoming.is_none());

    // Batch cancel followed by stale UploadProgress + UploadError
    core.handle_receiver_event(sample_batch_announce("batch-race", &["br-1", "br-2"])).await;
    core.cancel_incoming_batch("batch-race", false);
    let gen_batch = core.dismiss_gen_value();

    core.handle_receiver_event(ReceiverEvent::UploadProgress {
        transfer_id: "br-1".to_string(),
        received_bytes: 200_000,
        size_bytes: 1_048_576,
        pct: 19,
        batch_id: Some("batch-race".to_string()),
    })
    .await;
    core.handle_receiver_event(ReceiverEvent::UploadError {
        transfer_id: "br-1".to_string(),
        error: "broken pipe".to_string(),
        batch_id: Some("batch-race".to_string()),
    })
    .await;

    assert_eq!(
        core.dismiss_gen_value(),
        gen_batch,
        "late UploadError after batch cancel must NOT bump dismiss_gen"
    );
    {
        let g = core.state.read().unwrap();
        assert!(g.incoming_closing);
        let b = g.active_incoming_batch.as_ref().unwrap();
        assert_eq!(b.status, "cancelled");
        assert_eq!(b.failed_count, 0);
        assert_eq!(b.items[0].status, BatchItemStatus::Cancelled);
    }
    wait_for_incoming_cleared(&core).await;
    assert!(core.state.read().unwrap().active_incoming_batch.is_none());

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn new_upload_or_batch_during_swallow_cancels_stale_560ms_timer() {
    use crate::core::VelaCore;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("cancel-new-arrives");
    let (core, _rx) = VelaCore::initialize_from_config(make_test_config(&dir));

    // Cancel tx-old -> 150ms later tx-fresh arrives -> wait past old 560ms deadline
    core.handle_receiver_event(sample_upload_start("tx-old", "old.bin")).await;
    core.cancel_incoming_single("tx-old", false);
    let gen_old = core.dismiss_gen_value();
    assert!(core.state.read().unwrap().incoming_closing);

    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
    core.handle_receiver_event(sample_upload_start("tx-fresh", "fresh.bin")).await;
    assert!(core.dismiss_gen_value() > gen_old);
    assert!(!core.state.read().unwrap().incoming_closing);

    tokio::time::sleep(std::time::Duration::from_millis(600)).await;
    {
        let g = core.state.read().unwrap();
        assert!(!g.incoming_closing);
        assert_eq!(g.overlay_mode, OverlayMode::Capsule);
        let inc = g.active_incoming.as_ref().expect("stale 560ms timer must NOT wipe tx-fresh");
        assert_eq!(inc.transfer_id, "tx-fresh");
        assert_eq!(inc.status, "receiving");
    }

    // Cancel tx-fresh -> 150ms later batch-fresh arrives -> wait past old 560ms deadline
    core.cancel_incoming_single("tx-fresh", false);
    let gen_fresh = core.dismiss_gen_value();
    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
    core.handle_receiver_event(sample_batch_announce("batch-fresh", &["bf-1"])).await;
    assert!(core.dismiss_gen_value() > gen_fresh);

    tokio::time::sleep(std::time::Duration::from_millis(600)).await;
    {
        let g = core.state.read().unwrap();
        assert!(!g.incoming_closing);
        assert!(g.active_incoming.is_none());
        let b = g
            .active_incoming_batch
            .as_ref()
            .expect("stale 560ms timer must NOT wipe batch-fresh");
        assert_eq!(b.batch_id, "batch-fresh");
        assert_eq!(b.status, "receiving");
    }

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn paired_peer_live_name_sync_persists_to_paired_json() {
    use crate::config::{load_paired_devices, save_paired_devices};
    use crate::core::VelaCore;
    use crate::protocol::{DeviceKind, PairedDeviceRecord};

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("paired-name-sync");
    let cfg = make_test_config(&dir);
    let initial = PairedDeviceRecord {
        device_id: "android-garnet-1".to_string(),
        name: "Xiaomi CPH2585".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: "secret-123".to_string(),
        lan_ip: "192.168.1.24".to_string(),
        tailscale_ip: "100.64.0.12".to_string(),
        http_port: 3102,
        https_port: Some(3112),
        cert_fingerprint: None,
        accent_color: "#0A59F7".to_string(),
        paired_at: 1_700_000_000_000,
    };
    save_paired_devices(&cfg.paired_path, &[initial]);

    let (core, _rx) = VelaCore::initialize_from_config(cfg.clone());
    assert_eq!(
        core.state.read().unwrap().paired_map["android-garnet-1"].name,
        "Xiaomi CPH2585"
    );

    // Live discovered friendly name updates in-memory paired_map and persists to paired.json
    assert!(core.sync_paired_peer_name("android-garnet-1", "  Redmi Note 13 Pro 5G  "));
    assert_eq!(
        core.state.read().unwrap().paired_map["android-garnet-1"].name,
        "Redmi Note 13 Pro 5G"
    );
    let persisted = load_paired_devices(&cfg.paired_path);
    assert_eq!(persisted.len(), 1);
    assert_eq!(persisted[0].name, "Redmi Note 13 Pro 5G");

    // Idempotent when unchanged; ignores blank, device_id fallback, and unknown peers
    assert!(!core.sync_paired_peer_name("android-garnet-1", "Redmi Note 13 Pro 5G"));
    assert!(!core.sync_paired_peer_name("android-garnet-1", "   "));
    assert!(!core.sync_paired_peer_name("android-garnet-1", "android-garnet-1"));
    assert!(!core.sync_paired_peer_name("unknown-peer", "Pixel 9 Pro"));

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn start_on_login_defaults_on_fresh_windows_and_respects_manual_off() {
    use crate::config::{is_dev_build_exe_path, resolve_start_on_login_default};
    use std::path::Path;

    #[cfg(windows)]
    assert!(resolve_start_on_login_default(None));
    #[cfg(not(windows))]
    assert!(!resolve_start_on_login_default(None));

    assert!(!resolve_start_on_login_default(Some(false)));
    assert!(resolve_start_on_login_default(Some(true)));

    assert!(is_dev_build_exe_path(Path::new(
        r"D:\Documents\My Project\Vela\desktop-tauri\src-tauri\target\release\vela-desktop.exe"
    )));
    assert!(is_dev_build_exe_path(Path::new(
        r"D:\Documents\My Project\Vela\desktop-tauri\src-tauri\target\debug\vela-desktop.exe"
    )));
    assert!(!is_dev_build_exe_path(Path::new(
        r"D:\Users\HYPE AMD\AppData\Local\Vela\vela-desktop.exe"
    )));
    assert!(!is_dev_build_exe_path(Path::new(
        r"C:\Program Files\Vela\vela-desktop.exe"
    )));
}

#[tokio::test]
async fn remote_cancel_aborts_outgoing_single_and_batch_and_stale_gen_never_clobbers() {
    use crate::protocol::{
        BatchCancelPayload, DeviceKind, DeviceRecord, OutgoingBatchState, OutgoingTransferState,
    };
    use crate::sender::BeamSender;
    use std::sync::{Arc, RwLock};
    use tokio::net::TcpListener;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("outgoing-cancel-gen");
    let f1 = dir.join("alpha.bin");
    let f2 = dir.join("beta.bin");
    fs::write(&f1, vec![0x41u8; 64 * 1024]).unwrap();
    fs::write(&f2, vec![0x42u8; 64 * 1024]).unwrap();

    // Mock peer that accepts TCP connections and intentionally stalls (holds socket open)
    // so the upload stays in-flight until handle_remote_batch_cancel aborts it.
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let server_task = tokio::spawn(async move {
        let mut held = Vec::new();
        while let Ok((sock, _)) = listener.accept().await {
            held.push(sock);
        }
    });

    let last_single: Arc<RwLock<Option<OutgoingTransferState>>> = Arc::new(RwLock::new(None));
    let last_batch: Arc<RwLock<Option<OutgoingBatchState>>> = Arc::new(RwLock::new(None));
    let single_slot = last_single.clone();
    let batch_slot = last_batch.clone();

    let cfg = make_test_config(&dir);
    let sender = BeamSender::new(
        cfg,
        |_| Some("test-secret".to_string()),
        |_| None,
        |_, _, _| {},
        move |st| {
            *single_slot.write().unwrap() = st;
        },
        move |b| {
            *batch_slot.write().unwrap() = b;
        },
        |_| {},
    );

    let target = DeviceRecord {
        device_id: "peer-phone".to_string(),
        name: "Pixel 9 Pro".to_string(),
        kind: DeviceKind::Phone,
        online: true,
        paired: Some(true),
        always_on: None,
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: port,
        https_port: None,
        cert_fingerprint: None,
        guest_mode: None,
        guest_expires_in_sec: None,
        rtt_ms: None,
        last_seen: 0,
        accent_color: "#0A59F7".to_string(),
    };

    // 1. Single outgoing transfer aborted by remote receiver /batch-cancel -> status == "cancelled"
    let s1 = sender.clone();
    let t1 = target.clone();
    let p1 = vec![f1.to_string_lossy().into_owned()];
    let send_single_task = tokio::spawn(async move { s1.send_batch(&t1, &p1).await });

    let single_tid = {
        let mut found = None;
        for _ in 0..80 {
            if let Some(st) = last_single.read().unwrap().as_ref() {
                if st.status == "sending" {
                    found = Some(st.transfer_id.clone());
                    break;
                }
            }
            tokio::time::sleep(std::time::Duration::from_millis(15)).await;
        }
        found.expect("single outgoing transfer should emit sending state")
    };
    let gen_after_single = sender.outgoing_gen_value();
    assert!(gen_after_single >= 1);

    let handled_single = sender.handle_remote_batch_cancel(&BatchCancelPayload {
        batch_id: None,
        from_id: "peer-phone".to_string(),
        scope: Some("all".to_string()),
        transfer_id: Some(single_tid.clone()),
        reason: Some("receiver_cancelled".to_string()),
    });
    assert!(handled_single, "remote cancel must match active single outgoing transfer");

    let single_res = tokio::time::timeout(std::time::Duration::from_secs(2), send_single_task)
        .await
        .expect("cancelled single upload must unwind promptly")
        .unwrap();
    assert!(!single_res.ok);
    assert_eq!(single_res.error.as_deref(), Some("Cancelled"));
    {
        let st = last_single.read().unwrap();
        let st = st.as_ref().expect("cancelled single state must remain visible for 3-beat swallow");
        assert_eq!(st.transfer_id, single_tid);
        assert_eq!(st.status, "cancelled");
    }

    // 2. Stale outgoing_gen clear timer must NOT wipe a newer outgoing transfer
    let stale_single_gen = sender.outgoing_gen_value();
    sender.schedule_outgoing_clear_for_test(stale_single_gen, 60);
    let newer_single_gen = sender.bump_outgoing_gen_for_test();
    assert!(newer_single_gen > stale_single_gen);
    tokio::time::sleep(std::time::Duration::from_millis(110)).await;
    assert!(
        last_single.read().unwrap().is_some(),
        "stale outgoing_gen timer must NOT clobber newer transfer"
    );
    // Matching current gen clears cleanly
    sender.schedule_outgoing_clear_for_test(newer_single_gen, 40);
    tokio::time::sleep(std::time::Duration::from_millis(90)).await;
    assert!(
        last_single.read().unwrap().is_none(),
        "matching outgoing_gen timer must clear state"
    );

    // 3. Batch outgoing transfer aborted by remote receiver /batch-cancel -> status == "cancelled"
    let s2 = sender.clone();
    let t2 = target.clone();
    let p2 = vec![
        f1.to_string_lossy().into_owned(),
        f2.to_string_lossy().into_owned(),
    ];
    let send_batch_task = tokio::spawn(async move { s2.send_batch(&t2, &p2).await });

    let batch_id = {
        let mut found = None;
        for _ in 0..250 {
            if let Some(b) = last_batch.read().unwrap().as_ref() {
                if b.status == "sending" {
                    found = Some(b.batch_id.clone());
                    break;
                }
            }
            tokio::time::sleep(std::time::Duration::from_millis(20)).await;
        }
        found.expect("batch outgoing transfer should emit sending state")
    };
    let gen_after_batch = sender.outgoing_batch_gen_value();
    assert!(gen_after_batch >= 1);

    let handled_batch = sender.handle_remote_batch_cancel(&BatchCancelPayload {
        batch_id: Some(batch_id.clone()),
        from_id: "peer-phone".to_string(),
        scope: Some("all".to_string()),
        transfer_id: None,
        reason: Some("receiver_cancelled".to_string()),
    });
    assert!(handled_batch, "remote cancel must match active batch outgoing transfer");

    let batch_res = tokio::time::timeout(std::time::Duration::from_secs(2), send_batch_task)
        .await
        .expect("cancelled batch upload must unwind promptly")
        .unwrap();
    assert!(!batch_res.ok);
    assert_eq!(batch_res.error.as_deref(), Some("Cancelled"));
    {
        let b = last_batch.read().unwrap();
        let b = b.as_ref().expect("cancelled batch state must remain visible for 3-beat swallow");
        assert_eq!(b.batch_id, batch_id);
        assert_eq!(b.status, "cancelled");
    }

    // 4. Stale outgoing_batch_gen clear timer must NOT wipe a newer batch transfer
    let stale_batch_gen = sender.outgoing_batch_gen_value();
    sender.schedule_outgoing_batch_clear_for_test(stale_batch_gen, 60);
    let newer_batch_gen = sender.bump_outgoing_batch_gen_for_test();
    assert!(newer_batch_gen > stale_batch_gen);
    tokio::time::sleep(std::time::Duration::from_millis(110)).await;
    assert!(
        last_batch.read().unwrap().is_some(),
        "stale outgoing_batch_gen timer must NOT clobber newer batch transfer"
    );
    sender.schedule_outgoing_batch_clear_for_test(newer_batch_gen, 40);
    tokio::time::sleep(std::time::Duration::from_millis(90)).await;
    assert!(
        last_batch.read().unwrap().is_none(),
        "matching outgoing_batch_gen timer must clear batch state"
    );

    server_task.abort();
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn updater_semver_parse_and_compare() {
    use crate::updater::{is_newer_version, parse_semver};

    assert_eq!(parse_semver("2.1.8"), Some((2, 1, 8)));
    assert_eq!(parse_semver("v2.1.8"), Some((2, 1, 8)));
    assert_eq!(parse_semver("V3.0.0"), Some((3, 0, 0)));
    assert_eq!(parse_semver("2.1.9-rc.1"), Some((2, 1, 9)));
    assert_eq!(parse_semver("v2.2.0+build42"), Some((2, 2, 0)));

    assert_eq!(parse_semver(""), None);
    assert_eq!(parse_semver("v"), None);
    assert_eq!(parse_semver("2.1"), None);
    assert_eq!(parse_semver("2.1.8.0"), None);
    assert_eq!(parse_semver("abc"), None);
    assert_eq!(parse_semver("2.1.-1"), None);
    assert_eq!(parse_semver("2. 1.8"), None);

    assert!(is_newer_version("2.1.8", "2.1.9"));
    assert!(is_newer_version("2.1.8", "2.2.0"));
    assert!(is_newer_version("2.9.9", "v3.0.0"));
    assert!(!is_newer_version("2.1.8", "2.1.8"));
    assert!(!is_newer_version("2.1.8", "v2.1.8"));
    assert!(!is_newer_version("2.1.8", "2.1.7"));
    assert!(!is_newer_version("2.1.8", "1.9.9"));
    assert!(!is_newer_version("2.1.8", "invalid"));
    assert!(!is_newer_version("invalid", "2.1.9"));
}

#[test]
fn updater_parse_sha256sums_handles_standard_and_edge_formats() {
    use crate::updater::parse_sha256sums;

    let hash_a = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    let hash_b_upper = "FEDCBA9876543210FEDCBA9876543210FEDCBA9876543210FEDCBA9876543210";
    let hash_b_lower = hash_b_upper.to_ascii_lowercase();
    let hash_c = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    let content = format!(
        "\u{feff}# Vela checksums\r\n\
         {hash_a}  Vela-Setup-2.1.9.exe\r\n\
         {hash_b_upper} *./Vela-2.1.9-linux-x86_64.AppImage\n\
         {hash_c}  ./Vela-2.1.9-linux-aarch64.AppImage\n\
         12345678  Short-Hash.exe\n\
         zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz  Non-Hex.exe\n"
    );

    assert_eq!(
        parse_sha256sums(&content, "Vela-Setup-2.1.9.exe").as_deref(),
        Some(hash_a)
    );
    assert_eq!(
        parse_sha256sums(&content, "./Vela-Setup-2.1.9.exe").as_deref(),
        Some(hash_a)
    );
    assert_eq!(
        parse_sha256sums(&content, "Vela-2.1.9-linux-x86_64.AppImage").as_deref(),
        Some(hash_b_lower.as_str())
    );
    assert_eq!(
        parse_sha256sums(&content, "Vela-2.1.9-linux-aarch64.AppImage").as_deref(),
        Some(hash_c)
    );
    assert_eq!(parse_sha256sums(&content, "Missing-File.exe"), None);
    assert_eq!(parse_sha256sums(&content, "Short-Hash.exe"), None);
    assert_eq!(parse_sha256sums(&content, "Non-Hex.exe"), None);
    assert_eq!(parse_sha256sums(&content, ""), None);
}

#[test]
fn updater_select_platform_asset_and_checksums() {
    use crate::updater::{
        find_checksums_asset, select_asset_for_target, select_platform_asset, ReleaseAsset,
    };

    let assets = vec![
        ReleaseAsset {
            name: "Vela-2.1.9-android.apk".to_string(),
            size: 2_000_000,
            browser_download_url: "https://example.com/android.apk".to_string(),
        },
        ReleaseAsset {
            name: "Vela-Setup-2.1.9.exe".to_string(),
            size: 8_000_000,
            browser_download_url: "https://example.com/setup.exe".to_string(),
        },
        ReleaseAsset {
            name: "Vela-2.1.9-linux-x86_64.AppImage".to_string(),
            size: 9_000_000,
            browser_download_url: "https://example.com/x86_64.AppImage".to_string(),
        },
        ReleaseAsset {
            name: "Vela-2.1.9-linux-aarch64.AppImage".to_string(),
            size: 9_100_000,
            browser_download_url: "https://example.com/aarch64.AppImage".to_string(),
        },
        ReleaseAsset {
            name: "SHA256SUMS.txt".to_string(),
            size: 512,
            browser_download_url: "https://example.com/SHA256SUMS.txt".to_string(),
        },
    ];

    assert_eq!(
        select_asset_for_target(&assets, "windows", "x86_64")
            .map(|a| a.name)
            .as_deref(),
        Some("Vela-Setup-2.1.9.exe")
    );
    assert_eq!(
        select_asset_for_target(&assets, "linux", "x86_64")
            .map(|a| a.name)
            .as_deref(),
        Some("Vela-2.1.9-linux-x86_64.AppImage")
    );
    assert_eq!(
        select_asset_for_target(&assets, "linux", "aarch64")
            .map(|a| a.name)
            .as_deref(),
        Some("Vela-2.1.9-linux-aarch64.AppImage")
    );
    assert_eq!(select_asset_for_target(&assets, "macos", "aarch64"), None);
    assert!(select_platform_asset(&assets).is_some());
    assert_eq!(
        find_checksums_asset(&assets).map(|a| a.name).as_deref(),
        Some("SHA256SUMS.txt")
    );
    assert_eq!(find_checksums_asset(&assets[..4]), None);
}

#[test]
fn updater_should_auto_check_respects_toggle_and_24h_throttle() {
    use crate::updater::{should_auto_check, AUTO_CHECK_INTERVAL_MS};

    let now = 2_000_000_000_000u64;
    assert!(!should_auto_check(false, None, now));
    assert!(!should_auto_check(false, Some(0), now));
    assert!(should_auto_check(true, None, now));
    assert!(!should_auto_check(true, Some(now - (AUTO_CHECK_INTERVAL_MS - 1)), now));
    assert!(should_auto_check(true, Some(now - AUTO_CHECK_INTERVAL_MS), now));
    assert!(should_auto_check(true, Some(now - AUTO_CHECK_INTERVAL_MS - 5_000), now));
    assert!(!should_auto_check(true, Some(now + 10_000), now));
}

#[tokio::test]
async fn updater_core_preferences_and_offline_throttle() {
    let dir = temp_test_dir("updater-prefs");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg.clone());

    let snap0 = core.get_snapshot();
    assert_eq!(snap0.app_version, env!("CARGO_PKG_VERSION"));
    assert_eq!(snap0.platform, current_platform());
    assert!(snap0.auto_check_updates);
    assert_eq!(snap0.update_state.status, "idle");
    assert_eq!(snap0.update_state.current_version, env!("CARGO_PKG_VERSION"));

    assert!(!core.set_auto_check_updates(false));
    assert!(!core.get_snapshot().auto_check_updates);

    // Passive check when auto_check_updates is OFF must return immediately with zero network call.
    let res_off = core.check_for_updates(false).await;
    assert_eq!(res_off.status, "idle");

    // Dismissing a version normalizes leading `v` and persists cleanly.
    let dis = core.dismiss_update("v2.9.9".to_string());
    assert!(dis.ok);
    assert_eq!(
        core.get_snapshot().update_state.dismissed_version.as_deref(),
        Some("2.9.9")
    );

    let saved_raw = fs::read_to_string(&cfg.config_path).unwrap();
    let parsed: StoredConfig = serde_json::from_str(&saved_raw).unwrap();
    assert_eq!(parsed.auto_check_updates, Some(false));
    assert_eq!(parsed.dismissed_update_version.as_deref(), Some("2.9.9"));

    // Passive check within 24h window must also skip network.
    core.set_auto_check_updates(true);
    core.state.write().unwrap().update_state.last_checked_at = Some(now_ms());
    let res_recent = core.check_for_updates(false).await;
    assert_eq!(res_recent.status, "idle");

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn web_drop_branded_rounded_qr_tailscale_snapshot_and_wifi_payload() {
    use crate::webdrop::{format_wifi_qr_payload, render_qr_svg};

    let svg = render_qr_svg("http://192.168.1.20:3102/drop?pin=123456").unwrap();
    assert!(svg.starts_with("<svg "));
    assert!(svg.contains("rx=\"0.28\""), "QR modules must be rounded");
    assert!(svg.contains("rx=\"1.75\""), "QR finder patterns must be rounded");
    assert!(
        svg.contains("M 86.4 31.0") && svg.contains("M 13.6 31.0"),
        "QR must include centered V-Wing emblem"
    );
    assert!(
        !svg.replace("http://www.w3.org/2000/svg", "")
            .contains("http://")
            && !svg.contains("https://")
    );

    let mgr = WebDropManager::new(|| {});
    mgr.start(WEB_DROP_DURATION_MS);
    let snap_lan_only = mgr.get_snapshot_with_tailscale("192.168.1.20", None, 3102);
    assert!(snap_lan_only.tailscale_url.is_none());
    assert!(snap_lan_only.tailscale_qr_svg.is_none());

    let snap_ts = mgr.get_snapshot_with_tailscale("192.168.1.20", Some("100.64.0.12"), 3102);
    let ts_url = snap_ts.tailscale_url.as_deref().unwrap();
    assert!(ts_url.starts_with("http://100.64.0.12:3102/drop?pin="));
    let ts_qr = snap_ts.tailscale_qr_svg.as_deref().unwrap();
    assert!(ts_qr.contains("rx=\"0.28\"") && ts_qr.contains("M 86.4 31.0"));

    // Wi-Fi QR escaping edge cases
    assert_eq!(
        format_wifi_qr_payload("HomeNet", Some("pass123"), "WPA", false),
        "WIFI:T:WPA;S:HomeNet;P:pass123;;"
    );
    assert_eq!(
        format_wifi_qr_payload("Cafe:Free", None, "nopass", false),
        "WIFI:T:nopass;S:Cafe\\:Free;;"
    );
    assert_eq!(
        format_wifi_qr_payload("A\\B;C,D:E\"F", Some("p\\;,: \"q"), "WPA", true),
        "WIFI:T:WPA;S:A\\\\B\\;C\\,D\\:E\\\"F;P:p\\\\\\;\\,\\: \\\"q;H:true;;"
    );
    assert_eq!(
        format_wifi_qr_payload("Legacy", Some("abcde"), "WEP", true),
        "WIFI:T:WEP;S:Legacy;P:abcde;H:true;;"
    );

    // Upgraded offline HTML includes clipboard beam, zip download, cancel controls, and zero external URLs
    let html = render_web_drop_html("StudioPC", true);
    assert!(!html.contains("http://") && !html.contains("https://"));
    assert!(!html.contains('\u{2014}'));
    assert!(html.contains("/drop/clipboard") && html.contains("clipInput"));
    assert!(html.contains("/drop/download-all") && html.contains("dlAllBtn"));
    assert!(html.contains("AbortController") && html.contains("upCancelBtn") && html.contains("dlCancelBtn"));
}

#[tokio::test]
async fn web_drop_clipboard_endpoint_auth_validation_and_rate_limit() {
    use crate::webdrop::WEB_DROP_CLIPBOARD_RATE_LIMIT_PER_MIN;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("webdrop-clip");
    let cfg = make_test_config(&dir);
    let id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let web_drop = Arc::new(WebDropManager::new(|| {}));
    web_drop.start(WEB_DROP_DURATION_MS);
    let snap = web_drop.get_snapshot("127.0.0.1", 3102);
    let session = web_drop.verify_pin(&snap.pin, "127.0.0.1").unwrap();

    let (tx, mut rx) = mpsc::unbounded_channel::<ReceiverEvent>();
    let recv = ReceiverShared::new(
        cfg.clone(),
        Arc::new(RwLock::new(cfg.drop_dir.clone())),
        id,
        web_drop.clone(),
        tx,
        |_| None,
        |_| None,
        || false,
        || (false, 0),
    );
    let (http_port, _https_port) = start_dual_servers(recv).await.unwrap();

    // 1. Missing/invalid session -> 401
    let r_unauth = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::WEB_DROP_CLIPBOARD,
        &[("content-type".to_string(), "application/json".to_string())],
        Bytes::from_static(br#"{"text":"hi"}"#),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_unauth.status, 401);

    // 2. Valid session via X-Vela-Drop-Session -> 200 + event
    let r_ok = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::WEB_DROP_CLIPBOARD,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            (headers::DROP_SESSION.to_string(), session.clone()),
        ],
        Bytes::from_static(br#"{"text":"hello from browser"}"#),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_ok.status, 200);
    let body_json: serde_json::Value = r_ok.json().unwrap();
    assert_eq!(body_json["ok"], serde_json::Value::Bool(true));
    assert_eq!(body_json["length"], serde_json::json!(18));

    let ev = tokio::time::timeout(std::time::Duration::from_secs(1), rx.recv())
        .await
        .unwrap()
        .unwrap();
    match ev {
        ReceiverEvent::WebDropClipboard { text, .. } => assert_eq!(text, "hello from browser"),
        other => panic!("expected WebDropClipboard event, got {other:?}"),
    }

    // 3. Empty/whitespace text -> 400
    let r_empty = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        &format!("{}?token={session}", paths::WEB_DROP_CLIPBOARD),
        &[("content-type".to_string(), "application/json".to_string())],
        Bytes::from_static(br#"{"text":"   "}"#),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_empty.status, 400);

    // 4. Oversized (> 64 KB) -> 413
    let huge = serde_json::json!({ "text": "x".repeat(MAX_WEB_DROP_CLIPBOARD_BYTES + 1) }).to_string();
    let r_big = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::WEB_DROP_CLIPBOARD,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            (headers::DROP_SESSION.to_string(), session.clone()),
        ],
        Bytes::from(huge),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_big.status, 413);

    // 5. Rate-limit exceeded -> 429 (3 requests already consumed above on 127.0.0.1)
    let remaining = WEB_DROP_CLIPBOARD_RATE_LIMIT_PER_MIN.saturating_sub(3);
    for i in 0..remaining {
        let payload = format!(r#"{{"text":"msg-{i}"}}"#);
        let r = send_http_request(
            "127.0.0.1",
            http_port,
            Method::POST,
            paths::WEB_DROP_CLIPBOARD,
            &[
                ("content-type".to_string(), "application/json".to_string()),
                (headers::DROP_SESSION.to_string(), session.clone()),
            ],
            Bytes::from(payload),
            None,
            5000,
        )
        .await
        .unwrap();
        assert_eq!(r.status, 200);
    }
    let r_429 = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::WEB_DROP_CLIPBOARD,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            (headers::DROP_SESSION.to_string(), session),
        ],
        Bytes::from_static(br#"{"text":"rate-limited"}"#),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_429.status, 429);

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn web_drop_streaming_zip_download_all_and_dedupe_structure() {
    use crate::webdrop::crc32_bytes;

    // Standard IEEE 802.3 CRC-32 check vector
    assert_eq!(crc32_bytes(b"123456789"), 0xCBF4_3926);

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("webdrop-zip");
    let cfg = make_test_config(&dir);
    let id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let web_drop = Arc::new(WebDropManager::new(|| {}));
    web_drop.start(WEB_DROP_DURATION_MS);
    let snap = web_drop.get_snapshot("127.0.0.1", 3102);
    let session = web_drop.verify_pin(&snap.pin, "127.0.0.1").unwrap();

    let (tx, _rx) = mpsc::unbounded_channel::<ReceiverEvent>();
    let recv = ReceiverShared::new(
        cfg.clone(),
        Arc::new(RwLock::new(cfg.drop_dir.clone())),
        id,
        web_drop.clone(),
        tx,
        |_| None,
        |_| None,
        || false,
        || (false, 0),
    );
    let (http_port, _https_port) = start_dual_servers(recv).await.unwrap();

    // No shared files -> 404
    let r_404 = send_http_request(
        "127.0.0.1",
        http_port,
        Method::GET,
        &format!("{}?token={session}", paths::WEB_DROP_DOWNLOAD_ALL),
        &[],
        Bytes::new(),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_404.status, 404);

    // Prepare 3 shared files including two colliding `notes.txt` names in separate subdirs
    // plus a >70 KB binary file spanning multiple 64 KB stream chunks
    let sub_a = dir.join("a");
    let sub_b = dir.join("b");
    fs::create_dir_all(&sub_a).unwrap();
    fs::create_dir_all(&sub_b).unwrap();
    let f1 = sub_a.join("notes.txt");
    let f2 = sub_b.join("notes.txt");
    let f3 = dir.join("blob.bin");
    let data1 = b"first notes payload".to_vec();
    let data2 = b"second colliding notes payload".to_vec();
    let data3: Vec<u8> = (0..75_000usize).map(|i| ((i * 31 + 7) & 0xFF) as u8).collect();
    fs::write(&f1, &data1).unwrap();
    fs::write(&f2, &data2).unwrap();
    fs::write(&f3, &data3).unwrap();

    web_drop.add_shared_files(&[
        f1.to_string_lossy().into_owned(),
        f2.to_string_lossy().into_owned(),
        f3.to_string_lossy().into_owned(),
    ]);

    // Unauthenticated -> 401
    let r_401 = send_http_request(
        "127.0.0.1",
        http_port,
        Method::GET,
        paths::WEB_DROP_DOWNLOAD_ALL,
        &[],
        Bytes::new(),
        None,
        5000,
    )
    .await
    .unwrap();
    assert_eq!(r_401.status, 401);

    // Authenticated via X-Vela-Drop-Session -> 200 streaming ZIP
    let r_zip = send_http_request(
        "127.0.0.1",
        http_port,
        Method::GET,
        paths::WEB_DROP_DOWNLOAD_ALL,
        &[(headers::DROP_SESSION.to_string(), session)],
        Bytes::new(),
        None,
        10_000,
    )
    .await
    .unwrap();
    assert_eq!(r_zip.status, 200);
    assert_eq!(r_zip.header("content-type"), Some("application/zip"));
    assert!(r_zip
        .header("content-disposition")
        .unwrap_or("")
        .contains("vela-drop.zip"));

    // Parse & verify every ZIP structure: EOCD, Central Directory, Local Headers, Data Descriptors, CRC-32, exact bytes
    let buf = &r_zip.body;
    assert!(buf.len() >= 22);
    let u16_le = |off: usize| u16::from_le_bytes([buf[off], buf[off + 1]]);
    let u32_le = |off: usize| u32::from_le_bytes([buf[off], buf[off + 1], buf[off + 2], buf[off + 3]]);

    let eocd_off = buf.len() - 22;
    assert_eq!(u32_le(eocd_off), 0x0605_4b50, "EOCD signature must match");
    let total_entries = u16_le(eocd_off + 10) as usize;
    assert_eq!(total_entries, 3);
    let cd_size = u32_le(eocd_off + 12) as usize;
    let cd_offset = u32_le(eocd_off + 16) as usize;
    assert_eq!(cd_offset + cd_size, eocd_off);

    let mut extracted: std::collections::HashMap<String, Vec<u8>> = std::collections::HashMap::new();
    let mut cd_pos = cd_offset;
    for _ in 0..total_entries {
        assert_eq!(u32_le(cd_pos), 0x0201_4b50, "CD header signature must match");
        assert_eq!(u16_le(cd_pos + 8), 0x0808, "UTF-8 + Data Descriptor flags must match");
        assert_eq!(u16_le(cd_pos + 10), 0, "STORE method 0 must match");
        let cd_crc = u32_le(cd_pos + 16);
        let cd_comp = u32_le(cd_pos + 20) as usize;
        let cd_uncomp = u32_le(cd_pos + 24) as usize;
        assert_eq!(cd_comp, cd_uncomp);
        let name_len = u16_le(cd_pos + 28) as usize;
        let extra_len = u16_le(cd_pos + 30) as usize;
        let comment_len = u16_le(cd_pos + 32) as usize;
        let lfh_off = u32_le(cd_pos + 42) as usize;
        let name = String::from_utf8(buf[cd_pos + 46..cd_pos + 46 + name_len].to_vec()).unwrap();
        cd_pos += 46 + name_len + extra_len + comment_len;

        // Verify matching Local File Header + payload + Data Descriptor
        assert_eq!(u32_le(lfh_off), 0x0403_4b50, "LFH signature must match");
        assert_eq!(u16_le(lfh_off + 6), 0x0808);
        assert_eq!(u16_le(lfh_off + 8), 0);
        let lfh_name_len = u16_le(lfh_off + 26) as usize;
        let lfh_extra_len = u16_le(lfh_off + 28) as usize;
        let lfh_name =
            String::from_utf8(buf[lfh_off + 30..lfh_off + 30 + lfh_name_len].to_vec()).unwrap();
        assert_eq!(lfh_name, name);

        let data_start = lfh_off + 30 + lfh_name_len + lfh_extra_len;
        let data_end = data_start + cd_uncomp;
        let payload = buf[data_start..data_end].to_vec();
        assert_eq!(crc32_bytes(&payload), cd_crc, "CRC-32 mismatch for {name}");

        assert_eq!(u32_le(data_end), 0x0807_4b50, "Data descriptor signature must match");
        assert_eq!(u32_le(data_end + 4), cd_crc);
        assert_eq!(u32_le(data_end + 8) as usize, cd_comp);
        assert_eq!(u32_le(data_end + 12) as usize, cd_uncomp);

        extracted.insert(name, payload);
    }
    assert_eq!(cd_pos, eocd_off);

    assert_eq!(extracted.len(), 3);
    assert!(extracted.contains_key("blob.bin"));
    assert_eq!(extracted["blob.bin"], data3);
    assert!(extracted.contains_key("notes.txt"));
    assert!(extracted.contains_key("notes (2).txt"));
    let notes_payloads: std::collections::HashSet<Vec<u8>> =
        [extracted["notes.txt"].clone(), extracted["notes (2).txt"].clone()]
            .into_iter()
            .collect();
    assert!(notes_payloads.contains(&data1));
    assert!(notes_payloads.contains(&data2));

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn copy_item_suppress_sync_only_blocks_echo_not_local_copy() {
    use crate::core::VelaCore;
    use crate::tls::sha256_hex;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("copy-item-sync-policy");
    let (core, _rx) = VelaCore::initialize_from_config(make_test_config(&dir));
    let sample_ip = "100.64.0.12";
    let expected_hash = sha256_hex(sample_ip.as_bytes());

    // Copying an incoming capsule sets suppress_sync=true -> stamps echo guard hashes
    core.apply_copy_text_sync_policy(sample_ip, true);
    {
        let g = core.state.read().unwrap();
        assert_eq!(g.last_observed_clip_hash, expected_hash);
        assert_eq!(g.last_incoming_clip_hash, expected_hash);
        assert!(g.last_incoming_clip_at > 0);
    }

    // Copying a local value inside Vela (e.g. Tailscale IP / Web Drop URL) uses suppress_sync=false
    // -> clears matching suppression hashes so passive clipboard sync broadcasts immediately.
    core.apply_copy_text_sync_policy(sample_ip, false);
    {
        let g = core.state.read().unwrap();
        assert!(g.last_observed_clip_hash.is_empty());
        assert!(g.last_incoming_clip_hash.is_empty());
        assert_eq!(g.last_incoming_clip_at, 0);
    }

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn sound_config_backward_compat_defaults_and_clamping() {
    use crate::config::{clamp_sound_volume, resolve_sound_volume, DEFAULT_SOUND_VOLUME};

    assert_eq!(DEFAULT_SOUND_VOLUME, 40);
    assert_eq!(clamp_sound_volume(0), 0);
    assert_eq!(clamp_sound_volume(40), 40);
    assert_eq!(clamp_sound_volume(100), 100);
    assert_eq!(clamp_sound_volume(180), 100);
    assert_eq!(clamp_sound_volume(250), 100);
    assert_eq!(clamp_sound_volume(255), 100);

    // Old config.json missing all 3 sound fields must deserialize cleanly and resolve defaults.
    let legacy_json = r#"{
        "deviceId": "pc-legacy01",
        "name": "LegacyPC",
        "autoClipboardSync": true
    }"#;
    let legacy: StoredConfig = serde_json::from_str(legacy_json).unwrap();
    assert_eq!(legacy.sound_enabled, None);
    assert_eq!(legacy.sound_volume, None);
    assert_eq!(legacy.clipboard_sound_enabled, None);
    assert!(legacy.sound_enabled.unwrap_or(true));
    assert_eq!(resolve_sound_volume(legacy.sound_volume), 40);
    assert!(!legacy.clipboard_sound_enabled.unwrap_or(false));

    // Out-of-range stored soundVolume (e.g. 250) must clamp to 100 without failing parse.
    let high_vol: StoredConfig =
        serde_json::from_str(r#"{"soundVolume": 250, "soundEnabled": false}"#).unwrap();
    assert_eq!(high_vol.sound_enabled, Some(false));
    assert_eq!(high_vol.sound_volume, Some(100));
    assert_eq!(resolve_sound_volume(high_vol.sound_volume), 100);

    let overflow_vol: StoredConfig = serde_json::from_str(r#"{"soundVolume": 999}"#).unwrap();
    assert_eq!(resolve_sound_volume(overflow_vol.sound_volume), 100);

    let neg_vol: StoredConfig = serde_json::from_str(r#"{"soundVolume": -12}"#).unwrap();
    assert_eq!(resolve_sound_volume(neg_vol.sound_volume), 0);

    let zero_vol: StoredConfig = serde_json::from_str(r#"{"soundVolume": 0}"#).unwrap();
    assert_eq!(resolve_sound_volume(zero_vol.sound_volume), 0);
}

#[tokio::test]
async fn sound_core_setters_clamp_persist_and_reflect_in_snapshot() {
    use crate::core::VelaCore;

    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("sound-prefs");
    let cfg = make_test_config(&dir);
    let (core, _rx) = VelaCore::initialize_from_config(cfg.clone());

    let snap0 = core.get_snapshot();
    assert!(snap0.sound_enabled);
    assert_eq!(snap0.sound_volume, 40);
    assert!(!snap0.clipboard_sound_enabled);

    let snap0_json = serde_json::to_value(&snap0).unwrap();
    assert_eq!(snap0_json["soundEnabled"], serde_json::json!(true));
    assert_eq!(snap0_json["soundVolume"], serde_json::json!(40));
    assert_eq!(snap0_json["clipboardSoundEnabled"], serde_json::json!(false));

    assert!(!core.set_sound_enabled(false));
    assert_eq!(core.set_sound_volume(180), 100);
    assert!(core.set_clipboard_sound_enabled(true));

    let snap1 = core.get_snapshot();
    assert!(!snap1.sound_enabled);
    assert_eq!(snap1.sound_volume, 100);
    assert!(snap1.clipboard_sound_enabled);

    let saved_raw = fs::read_to_string(&cfg.config_path).unwrap();
    let saved_val: serde_json::Value = serde_json::from_str(&saved_raw).unwrap();
    assert_eq!(saved_val["soundEnabled"], serde_json::json!(false));
    assert_eq!(saved_val["soundVolume"], serde_json::json!(100));
    assert_eq!(saved_val["clipboardSoundEnabled"], serde_json::json!(true));

    let parsed: StoredConfig = serde_json::from_str(&saved_raw).unwrap();
    assert_eq!(parsed.sound_enabled, Some(false));
    assert_eq!(parsed.sound_volume, Some(100));
    assert_eq!(parsed.clipboard_sound_enabled, Some(true));

    // Normal in-range updates persist cleanly without clobbering sibling keys.
    assert!(core.set_sound_enabled(true));
    assert_eq!(core.set_sound_volume(65), 65);
    let snap2 = core.get_snapshot();
    assert!(snap2.sound_enabled);
    assert_eq!(snap2.sound_volume, 65);
    assert!(snap2.clipboard_sound_enabled);

    let parsed2: StoredConfig =
        serde_json::from_str(&fs::read_to_string(&cfg.config_path).unwrap()).unwrap();
    assert_eq!(parsed2.sound_enabled, Some(true));
    assert_eq!(parsed2.sound_volume, Some(65));
    assert_eq!(parsed2.clipboard_sound_enabled, Some(true));

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn incoming_batch_retry_clears_error_and_final_error_completes_batch() {
    use crate::core::VelaCore;
    use crate::receiver::{IncomingUploadBatchMeta, ReceiverEvent};
    let dir = temp_test_dir("batch-retry-terminal");
    let cfg = make_test_config(&dir);
    let (core, _rx) = VelaCore::initialize_from_config(cfg);

    let batch_id = "batch-test-retry".to_string();
    core.handle_receiver_event(ReceiverEvent::BatchAnnounce {
        payload: BatchAnnouncePayload {
            batch_id: batch_id.clone(),
            from_id: "phone-1".to_string(),
            from_name: "Phone".to_string(),
            total_files: 2,
            total_bytes: 2048,
            items: vec![
                BatchAnnounceItem {
                    index: 0,
                    transfer_id: "t-1".to_string(),
                    filename: "a.jar".to_string(),
                    mime: "application/java-archive".to_string(),
                    kind: TransferKind::File,
                    size_bytes: 1024,
                    rel_path: None,
                    thumb_base64: None,
                },
                BatchAnnounceItem {
                    index: 1,
                    transfer_id: "t-2".to_string(),
                    filename: "b.jar".to_string(),
                    mime: "application/java-archive".to_string(),
                    kind: TransferKind::File,
                    size_bytes: 1024,
                    rel_path: None,
                    thumb_base64: None,
                },
            ],
        },
        via: TransferVia::DirectLan,
    })
    .await;

    // Item 0 fails first attempt, then retries and succeeds.
    core.handle_receiver_event(ReceiverEvent::UploadError {
        transfer_id: "t-1".to_string(),
        error: "Upload timed out".to_string(),
        batch_id: Some(batch_id.clone()),
    })
    .await;
    let s1 = core.get_snapshot().active_incoming_batch.unwrap();
    assert_eq!(s1.failed_count, 1);
    assert_eq!(s1.status, "receiving");

    let bm0 = IncomingUploadBatchMeta {
        batch_id: batch_id.clone(),
        index: 0,
        total: 2,
        total_bytes: 2048,
    };
    core.handle_receiver_event(ReceiverEvent::UploadStart {
        transfer_id: "t-1".to_string(),
        from_id: "phone-1".to_string(),
        from_name: Some("Phone".to_string()),
        filename: "a.jar".to_string(),
        mime: "application/java-archive".to_string(),
        kind: TransferKind::File,
        size_bytes: 1024,
        via: TransferVia::DirectLan,
        batch: Some(bm0.clone()),
    })
    .await;
    let s2 = core.get_snapshot().active_incoming_batch.unwrap();
    assert_eq!(s2.failed_count, 0);
    assert_eq!(s2.items[0].status, BatchItemStatus::Receiving);

    core.handle_receiver_event(ReceiverEvent::UploadComplete {
        transfer_id: "t-1".to_string(),
        from_id: "phone-1".to_string(),
        from_name: Some("Phone".to_string()),
        filename: "a.jar".to_string(),
        mime: "application/java-archive".to_string(),
        kind: TransferKind::File,
        size_bytes: 1024,
        saved_path: dir.join("a.jar").to_string_lossy().into_owned(),
        saved_folder: "Others".to_string(),
        thumb_base64: None,
        via: TransferVia::DirectLan,
        batch: Some(bm0),
    })
    .await;

    // Item 1 fails permanently -> batch reaches terminal "complete" (partial ok) instead of hanging.
    core.handle_receiver_event(ReceiverEvent::UploadError {
        transfer_id: "t-2".to_string(),
        error: "Upload timed out".to_string(),
        batch_id: Some(batch_id),
    })
    .await;
    let s3 = core.get_snapshot().active_incoming_batch.unwrap();
    assert_eq!(s3.completed_count, 1);
    assert_eq!(s3.failed_count, 1);
    assert_eq!(s3.status, "complete");
    assert!(s3.completed_at.is_some());

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn continuity_input_endpoint_enforces_auth_tls_and_validation() {
    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("continuity-input");
    let cfg = make_test_config(&dir);
    let tls_id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let fp = tls_id.cert_fingerprint.clone();
    let secret = "paired-secret-106b".to_string();
    let peer_rec = PairedDeviceRecord {
        device_id: "phone-106b".to_string(),
        name: "Pixel".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: secret.clone(),
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 3103,
        https_port: Some(3113),
        cert_fingerprint: Some(fp.clone()),
        accent_color: "#0A59F7".to_string(),
        paired_at: now_ms(),
    };
    let peer_for_id = peer_rec.clone();
    let peer_for_tok = peer_rec.clone();
    let (ev_tx, _ev_rx) = mpsc::unbounded_channel();
    let shared = ReceiverShared::new(
        cfg.clone(),
        Arc::new(RwLock::new(cfg.drop_dir.clone())),
        tls_id,
        Arc::new(WebDropManager::new(|| {})),
        ev_tx,
        move |id| (id == peer_for_id.device_id).then(|| peer_for_id.clone()),
        move |tok| (tok == peer_for_tok.shared_secret).then(|| peer_for_tok.clone()),
        || false,
        || (false, 0),
    );
    let (http_port, https_port) = start_dual_servers(shared).await.unwrap();

    let json_hdrs = vec![("content-type".to_string(), "application/json".to_string())];
    let auth_hdrs = vec![
        ("content-type".to_string(), "application/json".to_string()),
        (headers::TOKEN.to_string(), secret.clone()),
        (headers::SENDER_ID.to_string(), "phone-106b".to_string()),
    ];

    // 1. Unauthenticated request rejected (401)
    let unauth = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::CONTINUITY_INPUT,
        &json_hdrs,
        Bytes::from_static(br#"{"kind":"move","dx":0,"dy":0}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(unauth.status, 401);

    // 2. Plain HTTP rejected for TLS-pinned peer (426)
    let plain = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::CONTINUITY_INPUT,
        &auth_hdrs,
        Bytes::from_static(br#"{"kind":"move","dx":0,"dy":0}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(plain.status, 426);

    // 3. Authenticated pinned TLS request with zero-delta move succeeds cleanly
    let ok = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::CONTINUITY_INPUT,
        &auth_hdrs,
        Bytes::from_static(br#"{"batch":[{"kind":"move","dx":0,"dy":0}]}"#),
        Some(fp.as_str()),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(ok.status, 200);
    let parsed: serde_json::Value = serde_json::from_slice(&ok.body).unwrap();
    assert_eq!(parsed["ok"], true);
    assert_eq!(parsed["applied"], 1);

    // 4. Invalid kind rejected (400)
    let bad = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::CONTINUITY_INPUT,
        &auth_hdrs,
        Bytes::from_static(br#"{"kind":"shell_exec"}"#),
        Some(fp.as_str()),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(bad.status, 400);

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn continuity_notification_mirror_otp_and_dismiss_sync() {
    let dir = temp_test_dir("continuity-notif");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);

    core.handle_receiver_event(ReceiverEvent::MirroredNotification {
        from_id: "phone-1".to_string(),
        from_name: "Pixel".to_string(),
        payload: crate::continuity::MirroredNotificationPayload {
            id: "n-1".to_string(),
            key: "0|com.whatsapp|1|null|1000".to_string(),
            package_name: "com.whatsapp".to_string(),
            app_name: "WhatsApp".to_string(),
            title: "Bank Alert".to_string(),
            text: "Kode OTP verifikasi Anda adalah 619-402".to_string(),
            timestamp: now_ms(),
            otp_code: None,
            can_reply: true,
            reply_hint: Some("Reply".to_string()),
            dismissed: false,
        },
    })
    .await;

    let snap = core.get_snapshot();
    assert_eq!(snap.mirrored_notifications.len(), 1);
    assert_eq!(
        snap.mirrored_notifications[0].otp_code.as_deref(),
        Some("619402")
    );
    assert_eq!(
        snap.mirrored_notifications[0].ttl_ms,
        crate::continuity::MIRRORED_NOTIFICATION_OTP_TTL_MS
    );
    assert!(snap.mirrored_notifications[0].can_reply);

    // Remote dismissal clears local state synchronously
    core.handle_receiver_event(ReceiverEvent::MirroredNotification {
        from_id: "phone-1".to_string(),
        from_name: "Pixel".to_string(),
        payload: crate::continuity::MirroredNotificationPayload {
            id: "n-2".to_string(),
            key: "0|com.whatsapp|1|null|1000".to_string(),
            package_name: "com.whatsapp".to_string(),
            app_name: String::new(),
            title: String::new(),
            text: String::new(),
            timestamp: now_ms(),
            otp_code: None,
            can_reply: false,
            reply_hint: None,
            dismissed: true,
        },
    })
    .await;

    let snap2 = core.get_snapshot();
    assert!(snap2.mirrored_notifications.is_empty());

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn continuity_capture_upload_saves_file_and_updates_core_history() {
    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("continuity-capture");
    let cfg = make_test_config(&dir);
    let tls_id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let fp = tls_id.cert_fingerprint.clone();
    let secret = "paired-secret-102a".to_string();
    let peer_rec = PairedDeviceRecord {
        device_id: "phone-102a".to_string(),
        name: "Pixel".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: secret.clone(),
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 3103,
        https_port: Some(3113),
        cert_fingerprint: Some(fp.clone()),
        accent_color: "#0A59F7".to_string(),
        paired_at: now_ms(),
    };
    let peer_for_id = peer_rec.clone();
    let peer_for_tok = peer_rec.clone();
    let (ev_tx, mut ev_rx) = mpsc::unbounded_channel();
    let shared = ReceiverShared::new(
        cfg.clone(),
        Arc::new(RwLock::new(cfg.drop_dir.clone())),
        tls_id,
        Arc::new(WebDropManager::new(|| {})),
        ev_tx,
        move |id| (id == peer_for_id.device_id).then(|| peer_for_id.clone()),
        move |tok| (tok == peer_for_tok.shared_secret).then(|| peer_for_tok.clone()),
        || false,
        || (false, 0),
    );
    let (_http_port, https_port) = start_dual_servers(shared).await.unwrap();

    // Generate valid 4x4 PNG bytes
    let img = image::DynamicImage::new_rgba8(4, 4);
    let mut png_bytes = Vec::new();
    img.write_to(&mut std::io::Cursor::new(&mut png_bytes), image::ImageFormat::Png)
        .unwrap();

    let hdrs = vec![
        ("content-type".to_string(), "image/png".to_string()),
        (headers::TOKEN.to_string(), secret),
        (headers::SENDER_ID.to_string(), "phone-102a".to_string()),
        (headers::CAPTURE_MODE.to_string(), "document".to_string()),
        (headers::FILENAME.to_string(), "scan-test.png".to_string()),
    ];
    let resp = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::CONTINUITY_CAPTURE_UPLOAD,
        &hdrs,
        Bytes::from(png_bytes),
        Some(fp.as_str()),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(resp.status, 200);
    let parsed: serde_json::Value = serde_json::from_slice(&resp.body).unwrap();
    assert_eq!(parsed["ok"], true);
    let saved_path = parsed["savedPath"].as_str().unwrap().to_string();
    assert!(std::path::Path::new(&saved_path).is_file());

    let ev = ev_rx.recv().await.expect("capture event emitted");
    let (core, _rx2) = crate::core::VelaCore::initialize_from_config(cfg);
    core.handle_receiver_event(ev).await;
    let snap = core.get_snapshot();
    assert_eq!(snap.history.len(), 1);
    assert_eq!(snap.history[0].kind, TransferKind::Image);
    assert_eq!(snap.history[0].filename, "scan-test.png");

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn tab_handoff_local_endpoint_enforces_token_cors_and_peer_sync() {
    crate::tls::init_crypto_provider();
    let dir = temp_test_dir("tab-handoff");
    let mut cfg = make_test_config(&dir);
    let tls_id = ensure_tls_identity(&cfg.tls_cert_path, &cfg.tls_key_path, &cfg.device_id);
    let fp = tls_id.cert_fingerprint.clone();
    let secret = "tab-secret-peer-01".to_string();
    let peer = PairedDeviceRecord {
        device_id: "phone-tab1".to_string(),
        name: "Pixel Tab".to_string(),
        kind: DeviceKind::Phone,
        shared_secret: secret.clone(),
        lan_ip: "127.0.0.1".to_string(),
        tailscale_ip: String::new(),
        http_port: 3103,
        https_port: Some(3113),
        cert_fingerprint: Some(fp.clone()),
        accent_color: "#0A59F7".to_string(),
        paired_at: now_ms(),
    };
    let peer_by_id = peer.clone();
    let peer_by_tok = peer.clone();
    let (ev_tx, mut ev_rx) = tokio::sync::mpsc::unbounded_channel();
    let wd = Arc::new(WebDropManager::new(|| {}));
    let shared = ReceiverShared::new(
        cfg.clone(),
        Arc::new(std::sync::RwLock::new(cfg.drop_dir.clone())),
        tls_id,
        wd,
        ev_tx,
        move |id| (id == peer_by_id.device_id).then(|| peer_by_id.clone()),
        move |tok| (tok == peer_by_tok.shared_secret).then(|| peer_by_tok.clone()),
        || false,
        || (false, 0),
    );
    let (http_port, https_port) = start_dual_servers(shared.clone()).await.unwrap();
    cfg.http_port = http_port;
    cfg.https_port = https_port;

    // 1. Reject missing/wrong extension token
    let bad_resp = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::LOCAL_TAB_HANDOFF,
        &[("content-type".to_string(), "application/json".to_string())],
        Bytes::from_static(br#"{"url":"https://example.com","title":"Ex","browser":"Chrome"}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(bad_resp.status, 401);

    // 2. Reject web page origin even with valid token
    let web_origin_resp = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::LOCAL_TAB_HANDOFF,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            ("origin".to_string(), "https://evil.example".to_string()),
            (headers::EXT_TOKEN.to_string(), cfg.tab_handoff_token.clone()),
        ],
        Bytes::from_static(br#"{"url":"https://example.com","title":"Ex","browser":"Chrome"}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(web_origin_resp.status, 403);

    // 3. Reject non-http(s) URL like chrome://settings
    let bad_url_resp = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::LOCAL_TAB_HANDOFF,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            ("origin".to_string(), "chrome-extension://abcdefghijklmnop".to_string()),
            (headers::EXT_TOKEN.to_string(), cfg.tab_handoff_token.clone()),
        ],
        Bytes::from_static(br#"{"url":"chrome://settings","title":"Settings","browser":"Chrome"}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(bad_url_resp.status, 400);

    // 4. Accept valid extension POST on loopback
    let ok_resp = send_http_request(
        "127.0.0.1",
        http_port,
        Method::POST,
        paths::LOCAL_TAB_HANDOFF,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            ("origin".to_string(), "chrome-extension://abcdefghijklmnop".to_string()),
            (headers::EXT_TOKEN.to_string(), cfg.tab_handoff_token.clone()),
        ],
        Bytes::from_static(br#"{"url":"https://rust-lang.org/learn","title":"Learn Rust","browser":"Chrome"}"#),
        None,
        3000,
    )
    .await
    .unwrap();
    assert_eq!(ok_resp.status, 200);
    let _local_ev = ev_rx.recv().await.expect("local tab event emitted");

    // 5. Accept remote peer tab over pinned TLS /continuity/tab and reflect in VelaCore snapshot
    let peer_resp = send_http_request(
        "127.0.0.1",
        https_port,
        Method::POST,
        paths::CONTINUITY_TAB,
        &[
            ("content-type".to_string(), "application/json".to_string()),
            (headers::TOKEN.to_string(), secret),
            (headers::SENDER_ID.to_string(), "phone-tab1".to_string()),
        ],
        Bytes::from_static(br#"{"url":"https://docs.rs/tokio","title":"Tokio Docs","browser":"Firefox"}"#),
        Some(fp.as_str()),
        3000,
    )
    .await
    .unwrap();
    assert_eq!(peer_resp.status, 200);
    let remote_ev = ev_rx.recv().await.expect("remote tab event emitted");

    let (core, _rx2) = crate::core::VelaCore::initialize_from_config(cfg);
    core.handle_receiver_event(remote_ev).await;
    let snap = core.get_snapshot();
    let rt = snap.tab_handoff.remote_tab.expect("remote tab present");
    assert_eq!(rt.from_name, "Pixel Tab");
    assert_eq!(rt.host, "docs.rs");
    assert_eq!(rt.title, "Tokio Docs");

    core.dismiss_remote_tab_handoff();
    assert!(core.get_snapshot().tab_handoff.remote_tab.is_none());

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn wireless_adb_mdns_query_parser_and_validation() {
    use crate::wireless_adb::*;
    use std::net::Ipv4Addr;

    // 1. Validate PTR query encoding
    let q = build_mdns_ptr_query(ADB_CONNECT_SERVICE);
    assert!(q.len() > 20);
    assert_eq!(q[5], 1); // QDCOUNT = 1
    assert_eq!(&q[q.len() - 4..], &[0x00, 0x0C, 0x00, 0x01]); // PTR IN

    // 2. Construct synthetic mDNS response with SRV + A record for _adb-tls-connect._tcp.local
    let mut pkt: Vec<u8> = Vec::new();
    // Header: QR=1 (0x8400), QD=0, AN=2, NS=0, AR=0
    pkt.extend_from_slice(&[0x00, 0x00, 0x84, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00]);
    // RR1: SRV adb-12345._adb-tls-connect._tcp.local -> port 41923 target phone.local
    for lbl in ["adb-12345", "_adb-tls-connect", "_tcp", "local"] {
        pkt.push(lbl.len() as u8);
        pkt.extend_from_slice(lbl.as_bytes());
    }
    pkt.push(0);
    pkt.extend_from_slice(&33u16.to_be_bytes()); // SRV
    pkt.extend_from_slice(&1u16.to_be_bytes());  // IN
    pkt.extend_from_slice(&120u32.to_be_bytes()); // TTL
    let mut rdata = Vec::new();
    rdata.extend_from_slice(&0u16.to_be_bytes()); // priority
    rdata.extend_from_slice(&0u16.to_be_bytes()); // weight
    rdata.extend_from_slice(&41923u16.to_be_bytes()); // port
    for lbl in ["phone", "local"] {
        rdata.push(lbl.len() as u8);
        rdata.extend_from_slice(lbl.as_bytes());
    }
    rdata.push(0);
    pkt.extend_from_slice(&(rdata.len() as u16).to_be_bytes());
    pkt.extend_from_slice(&rdata);

    // RR2: A phone.local -> 192.168.1.77
    for lbl in ["phone", "local"] {
        pkt.push(lbl.len() as u8);
        pkt.extend_from_slice(lbl.as_bytes());
    }
    pkt.push(0);
    pkt.extend_from_slice(&1u16.to_be_bytes()); // A
    pkt.extend_from_slice(&1u16.to_be_bytes()); // IN
    pkt.extend_from_slice(&120u32.to_be_bytes()); // TTL
    pkt.extend_from_slice(&4u16.to_be_bytes());
    pkt.extend_from_slice(&[192, 168, 1, 77]);

    let parsed = parse_mdns_response(&pkt, Ipv4Addr::new(192, 168, 1, 99));
    assert_eq!(parsed.len(), 1);
    assert_eq!(parsed[0].instance_name, "adb-12345");
    assert_eq!(parsed[0].service_kind, "connect");
    assert_eq!(parsed[0].ip, Ipv4Addr::new(192, 168, 1, 77));
    assert_eq!(parsed[0].port, 41923);

    // 3. Cyclic compression pointer guard must never loop or panic
    let cyclic = [0x00, 0x00, 0x84, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0xC0, 0x0C];
    assert!(parse_mdns_response(&cyclic, Ipv4Addr::new(192, 168, 1, 2)).is_empty());

    // 4. QR payload & input validators
    let qr = generate_qr_session();
    assert!(qr.payload.starts_with("WIFI:T:ADB;S:studio-"));
    assert!(qr.payload.ends_with(";;"));
    assert!(qr.qr_svg.contains("<svg"));
    assert_eq!(validate_pairing_code("123 456"), Some("123456".to_string()));
    assert_eq!(validate_pairing_code("12345"), None);
    assert_eq!(
        validate_adb_address("192.168.1.50:37891"),
        Some((Ipv4Addr::new(192, 168, 1, 50), 37891))
    );
    assert_eq!(validate_adb_address("192.168.1.50:0"), None);
    assert_eq!(
        parse_connected_wireless_devices("List of devices attached\n192.168.1.50:41235\tdevice\nABCD1234\tdevice\n"),
        vec!["192.168.1.50:41235".to_string()]
    );

    let qu = build_mdns_query(ADB_PAIRING_SERVICE, 12, true);
    assert_eq!(&qu[qu.len() - 4..], &[0x00, 0x0C, 0x80, 0x01]);
    let mdns_out = "List of discovered mdns services\nstudio-a1b2c3d4\t_adb-tls-pairing._tcp\t192.168.1.50:37891\nadb-12345\t_adb-tls-connect._tcp\t192.168.1.50:41923\n";
    let svcs = parse_adb_mdns_services(mdns_out);
    assert_eq!(svcs.len(), 2);
    assert_eq!(svcs[0].service_kind, "pairing");
    assert_eq!(svcs[0].instance_name, "studio-a1b2c3d4");
    assert_eq!(svcs[0].port, 37891);
    assert_eq!(svcs[1].service_kind, "connect");
    assert_eq!(svcs[1].port, 41923);
}

#[tokio::test]
async fn wireless_adb_is_hidden_disabled_by_default_and_accepts_tls_hint() {
    let dir = temp_test_dir("wireless-adb");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);
    let snap = core.get_snapshot();
    assert!(!snap.wireless_adb.enabled);
    assert_eq!(snap.wireless_adb.status, "disabled");

    // Disabled manager ignores hints (0 MB idle)
    core.handle_receiver_event(ReceiverEvent::WirelessAdbHint {
        payload: crate::wireless_adb::WirelessAdbHintPayload {
            ip: "192.168.1.88".to_string(),
            port: 43210,
            from_id: "phone-1".to_string(),
            service_kind: "connect".to_string(),
            instance_name: "adb-test".to_string(),
        },
    })
    .await;
    assert!(core.get_snapshot().wireless_adb.discovered_connect.is_empty());

    // Cleanly toggle on/off without panicking even outside explicit tokio::spawn callers
    let enabled_snap = core.set_wireless_adb_enabled(true);
    assert!(enabled_snap.enabled);
    let disabled_snap = core.set_wireless_adb_enabled(false);
    assert!(!disabled_snap.enabled);
    assert_eq!(disabled_snap.status, "disabled");

    core.set_wireless_adb_auto_connect(false);
    assert!(!core.get_snapshot().wireless_adb.auto_connect);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn webcam_wire_header_profile_and_nv12_rotation() {
    use crate::webcam::{
        clamp_video_profile, rotate_nv12, WebcamPacketHeader, MAX_WEBCAM_PACKET_BYTES,
        WEBCAM_FLAG_FRONT, WEBCAM_FLAG_KEYFRAME, WEBCAM_FLAG_MIRROR_H, WEBCAM_FLAG_ROT_SHIFT,
        WEBCAM_PKT_H264,
    };

    // 1. Wire header roundtrip + rotation/facing/mirror flags
    let flags = WEBCAM_FLAG_KEYFRAME
        | WEBCAM_FLAG_FRONT
        | WEBCAM_FLAG_MIRROR_H
        | (3u8 << WEBCAM_FLAG_ROT_SHIFT);
    let hdr = WebcamPacketHeader {
        packet_type: WEBCAM_PKT_H264,
        flags,
        pts_us: 123_456_789,
        payload_len: 4096,
    };
    let encoded = hdr.encode();
    let decoded = WebcamPacketHeader::decode(&encoded).expect("header decode");
    assert_eq!(decoded, hdr);
    assert_eq!(decoded.rotation_degrees(), 270);
    assert!(decoded.is_front());
    assert!(decoded.is_mirrored_h());

    // 2. Oversized packet guard
    let mut bad = encoded;
    let huge = (MAX_WEBCAM_PACKET_BYTES as u32) + 1;
    bad[12..16].copy_from_slice(&huge.to_be_bytes());
    assert!(WebcamPacketHeader::decode(&bad).is_err());

    // 3. Profile clamping + bitrate selection
    assert_eq!(clamp_video_profile(1920, 1080, 60), (1920, 1080, 60, 8000));
    assert_eq!(clamp_video_profile(4096, 2160, 120), (1920, 1080, 60, 8000));
    assert_eq!(clamp_video_profile(1281, 721, 30), (1280, 720, 30, 3500));

    // 4. NV12 rotation (4x2 -> 2x4 at 90/270, 4x2 at 0/180)
    // Y plane (4x2):
    //   [ 1,  2,  3,  4 ]
    //   [ 5,  6,  7,  8 ]
    // UV plane (2x1 pairs = 4 bytes): [10, 20, 30, 40]
    let src: Vec<u8> = vec![1, 2, 3, 4, 5, 6, 7, 8, 10, 20, 30, 40];
    let mut dst = Vec::new();

    assert_eq!(rotate_nv12(&src, 4, 2, 0, &mut dst), (4, 2));
    assert_eq!(dst, src);

    assert_eq!(rotate_nv12(&src, 4, 2, 90, &mut dst), (2, 4));
    assert_eq!(&dst[..8], &[5, 1, 6, 2, 7, 3, 8, 4]);
    assert_eq!(&dst[8..12], &[10, 20, 30, 40]);

    assert_eq!(rotate_nv12(&src, 4, 2, 180, &mut dst), (4, 2));
    assert_eq!(&dst[..8], &[8, 7, 6, 5, 4, 3, 2, 1]);
    assert_eq!(&dst[8..12], &[30, 40, 10, 20]);

    assert_eq!(rotate_nv12(&src, 4, 2, 270, &mut dst), (2, 4));
    assert_eq!(&dst[..8], &[4, 8, 3, 7, 2, 6, 1, 5]);
    assert_eq!(&dst[8..12], &[30, 40, 10, 20]);
}

#[test]
fn webcam_nv12_mirror_letterbox_and_decoder_fallback() {
    use crate::webcam::{letterbox_nv12, mirror_nv12_horizontal, DecoderFallbackTracker};

    // 1. Horizontal NV12 mirror preserves UV pairs while flipping X
    let src: Vec<u8> = vec![
        1, 2, 3, 4,
        5, 6, 7, 8,
        10, 20, 30, 40,
    ];
    let mut mirrored = Vec::new();
    assert!(mirror_nv12_horizontal(&src, 4, 2, &mut mirrored));
    assert_eq!(&mirrored[..8], &[4, 3, 2, 1, 8, 7, 6, 5]);
    assert_eq!(&mirrored[8..12], &[30, 40, 10, 20]);

    // 2. Portrait 4x8 -> Landscape 8x4 pillarbox preserves aspect ratio on Y=16, UV=128 black bars
    let mut portrait = vec![200u8; 4 * 8];
    portrait.extend(std::iter::repeat_n(90u8, 4 * 4));
    let mut out = Vec::new();
    assert!(letterbox_nv12(&portrait, 4, 8, 8, 4, &mut out));
    assert_eq!(out.len(), 8 * 4 * 3 / 2);
    // Fit is 2x4 centered at off_x = 2 (even!) -> columns 0..2 and 4..8 are black Y=16, columns 2..4 are Y=200
    for row in 0..4 {
        let r = &out[row * 8..(row + 1) * 8];
        assert_eq!(r[0], 16);
        assert_eq!(r[1], 16);
        assert_eq!(r[2], 200);
        assert_eq!(r[3], 200);
        assert_eq!(r[4], 16);
        assert_eq!(r[7], 16);
    }
    let uv = &out[8 * 4..];
    for row in 0..2 {
        let r = &uv[row * 8..(row + 1) * 8];
        assert_eq!(&r[0..2], &[128, 128]);
        assert_eq!(&r[2..4], &[90, 90]);
        assert_eq!(&r[4..6], &[128, 128]);
    }

    // 3. Odd dimensions rejected cleanly
    assert!(!letterbox_nv12(&portrait, 4, 8, 9, 4, &mut out));

    // 4. GPU -> Software decoder fallback state machine
    let mut tracker = DecoderFallbackTracker::new(true);
    for _ in 0..DecoderFallbackTracker::PACKETS_WITHOUT_OUTPUT_LIMIT {
        tracker.record_input();
        assert!(!tracker.should_fallback_to_software());
    }
    tracker.record_input();
    assert!(tracker.should_fallback_to_software());
    tracker.mark_software_fallback();
    assert!(!tracker.is_hw_decode());
    assert!(!tracker.should_fallback_to_software());

    // 5. Extract failures trigger fallback cleanly on GPU mode
    let mut tracker2 = DecoderFallbackTracker::new(true);
    tracker2.record_extract_failure();
    tracker2.record_extract_failure();
    assert!(!tracker2.should_fallback_to_software());
    tracker2.record_extract_failure();
    assert!(tracker2.should_fallback_to_software());
    tracker2.record_output_success();
    assert!(!tracker2.should_fallback_to_software());
}

#[tokio::test]
async fn webcam_core_starts_idle_and_rejects_unpaired_target() {
    let dir = temp_test_dir("webcam-core");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);

    let snap = core.get_snapshot();
    assert!(!snap.webcam.active);
    assert_eq!(snap.webcam.status, "idle");

    // Unpaired or unknown target must fail cleanly and leave webcam idle (0 MB)
    let res = core.webcam_start("missing-phone", "back", 1920, 1080, 60).await;
    assert!(!res.ok);
    assert!(!core.get_snapshot().webcam.active);

    // Stop when idle is idempotent and succeeds
    let stop_res = core.webcam_stop().await;
    assert!(stop_res.ok);
    assert_eq!(core.get_snapshot().webcam.status, "idle");

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn phone_mirror_vlm1_framing_annexb_parser_and_keymap() {
    use crate::phone_mirror::*;

    // 1. VLM1 header roundtrip & guards
    let hdr = Vlm1Header {
        codec: CODEC_H265,
        flags: FLAG_CONFIG | FLAG_KEYFRAME,
        width: 720,
        height: 1600,
        pts_us: 9_876_543,
        payload_len: 128,
    };
    let raw = encode_vlm1_header(&hdr);
    assert_eq!(decode_vlm1_header(&raw).unwrap(), hdr);

    let mut bad_magic = raw;
    bad_magic[0] = b'X';
    assert!(decode_vlm1_header(&bad_magic).is_err());

    // 2. Annex-B H.264 NAL parser emits SPS+PPS config, IDR keyframe, and delta slices
    let mut parser = AnnexBStreamParser::new();
    let mut stream = Vec::new();
    stream.extend_from_slice(&[0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28]); // SPS (nal_type 7)
    stream.extend_from_slice(&[0, 0, 0, 1, 0x68, 0xEE, 0x3C, 0x80]); // PPS (nal_type 8)
    stream.extend_from_slice(&[0, 0, 0, 1, 0x65, 0x88, 0x84, 0x21]); // IDR (nal_type 5)
    stream.extend_from_slice(&[0, 0, 1, 0x41, 0x9A, 0x01, 0x02]);    // Non-IDR (nal_type 1)
    let mut units = parser.push(&stream);
    units.extend(parser.flush());
    assert_eq!(units.len(), 3);
    assert_eq!(units[0].flags, FLAG_CONFIG);
    assert!(units[0].data.len() == 16);
    assert_eq!(units[1].flags, FLAG_KEYFRAME);
    assert_eq!(units[2].flags, 0);

    // 3. wm size parser prefers Override size over Physical size, aligns video size to 16px
    assert_eq!(
        parse_wm_size("Physical size: 1080x2400\nOverride size: 720x1600"),
        Some((720, 1600))
    );
    assert_eq!(parse_wm_size("Physical size: 1080x2400"), Some((1080, 2400)));
    let (vw, vh) = compute_mirror_video_size(1080, 2400, 1280);
    assert_eq!(vw % 16, 0);
    assert_eq!(vh % 16, 0);
    assert_eq!(vh, 1280);

    // 4. DOM, Win32 VK, nav, meta, and shell-safe text escaping
    assert_eq!(dom_key_to_android_keycode(Some("Enter"), None), Some(66));
    assert_eq!(dom_key_to_android_keycode(Some("KeyA"), None), Some(29));
    assert_eq!(dom_key_to_android_keycode(Some("Digit5"), None), Some(12));
    assert_eq!(win_vk_to_android_keycode(0x0D), Some(66));
    assert_eq!(win_vk_to_android_keycode(0x41), Some(29));
    assert_eq!(nav_action_to_android_keycode("back"), Some(4));
    assert_eq!(nav_action_to_android_keycode("home"), Some(3));
    assert_eq!(nav_action_to_android_keycode("recents"), Some(187));
    assert_ne!(build_android_meta_state(true, false, true), 0);
    assert_eq!(escape_adb_input_text("hi vela;rm -rf"), "hi%svelarm%s-rf");
}

#[tokio::test]
async fn phone_mirror_core_starts_idle_and_rejects_without_adb() {
    let dir = temp_test_dir("mirror-core");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);

    let snap = core.get_snapshot();
    assert!(!snap.phone_mirror.active);
    assert_eq!(snap.phone_mirror.status, "idle");
    assert!(snap.phone_mirror.stream_url.is_none());

    // Stopping while idle is idempotent and leaves zero resources active
    let stopped = core.mirror_stop();
    assert!(!stopped.active);
    assert_eq!(stopped.status, "idle");

    // Screen-off toggle while idle fails cleanly
    assert!(core.mirror_set_screen_off(true).is_err());

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn universal_control_engine_edge_dwell_hysteresis_and_zero_idle() {
    use crate::universal_control::*;
    use crate::win32_native::ScreenBounds;
    use std::time::{Duration, Instant};

    let mon = ScreenBounds {
        x: 0,
        y: 0,
        width: 1920,
        height: 1080,
        scale_factor_x100: 100,
    };

    // 1. Corner deadzone protects window close [X] and taskbar corners
    assert!(!UniversalControlEngine::is_at_trigger_edge(1919, 10, mon, UniversalControlEdge::Right));
    assert!(!UniversalControlEngine::is_at_trigger_edge(1919, 1070, mon, UniversalControlEdge::Right));
    assert!(UniversalControlEngine::is_at_trigger_edge(1919, 540, mon, UniversalControlEdge::Right));
    assert!(UniversalControlEngine::is_at_trigger_edge(0, 540, mon, UniversalControlEdge::Left));

    // 2. Right-edge dwell enters phone, suppresses drag, returns on hysteresis push
    let mut eng = UniversalControlEngine::new(UniversalControlEdge::Right, 1.0, 1080, 2400);
    let t0 = Instant::now();
    // Holding left mouse button (dragging window/file) must never trigger Universal Control
    assert_eq!(
        eng.on_cursor_sample(1919, 540, true, mon, t0),
        EdgeTransition::None
    );
    assert_eq!(
        eng.on_cursor_sample(1919, 540, false, mon, t0),
        EdgeTransition::None
    );
    // Still below dwell threshold
    assert_eq!(
        eng.on_cursor_sample(1919, 540, false, mon, t0 + Duration::from_millis(80)),
        EdgeTransition::None
    );
    // Past dwell threshold -> enters phone near left edge at matched vertical ratio
    let enter = eng.on_cursor_sample(
        1919,
        540,
        false,
        mon,
        t0 + Duration::from_millis(EDGE_DWELL_MS + 20),
    );
    match enter {
        EdgeTransition::EnterPhone { phone_x, phone_y, .. } => {
            assert!(phone_x >= 80.0 && phone_x <= 320.0);
            assert!((phone_y - 1200.0).abs() < 5.0);
        }
        other => panic!("expected EnterPhone, got {other:?}"),
    }
    assert!(eng.active);

    // Move right onto phone screen
    let entered_x = eng.phone_x;
    assert_eq!(
        eng.on_move_delta(120, 40, mon, t0 + Duration::from_millis(300)),
        EdgeTransition::None
    );
    assert!((eng.phone_x - (entered_x + 120.0)).abs() < 0.5);

    // Sub-pixel UHID scaling preserves slow 1px moves via fractional accumulator
    let mut sub_sum = 0;
    for _ in 0..10 {
        let (ux, _) = eng.scale_uhid_delta(1, 0);
        sub_sum += ux;
    }
    assert!(sub_sum >= 4 && sub_sum <= 5, "expected ~4.5 UHID units for 10px at 1.0x, got {sub_sum}");

    // Push left past 0.0 AFTER enter grace period, interspersed with vertical-only jitter (dx=0, dy=3)
    // Vertical jitter at edge must NOT wipe return hysteresis!
    let t_after_grace = t0 + Duration::from_millis(EDGE_DWELL_MS + ENTER_GRACE_MS + 100);
    assert_eq!(eng.on_move_delta(-200, 0, mon, t_after_grace), EdgeTransition::None);
    assert_eq!(
        eng.on_move_delta(-90, 2, mon, t_after_grace + Duration::from_millis(20)),
        EdgeTransition::None
    );
    // Vertical-only sample while pinned at edge
    assert_eq!(
        eng.on_move_delta(0, 4, mon, t_after_grace + Duration::from_millis(30)),
        EdgeTransition::None
    );
    let ret = eng.on_move_delta(-30, -2, mon, t_after_grace + Duration::from_millis(40));
    match ret {
        EdgeTransition::ReturnToPc { pc_x, .. } => {
            assert!(pc_x <= 1920 - 40, "cursor must be nudged cleanly inward from edge, got {pc_x}");
        }
        other => panic!("expected ReturnToPc, got {other:?}"),
    }
    assert!(!eng.active);

    // 3. Cooldown prevents immediate bounce back to phone
    assert_eq!(
        eng.on_cursor_sample(
            1919,
            540,
            false,
            mon,
            t_after_grace + Duration::from_millis(120),
        ),
        EdgeTransition::None
    );

    // 4. Core initializes Universal Control disabled (0 MB idle, zero hooks)
    let dir = temp_test_dir("uc-core");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);
    let snap = core.get_snapshot();
    assert!(!snap.universal_control.enabled);
    assert!(!snap.universal_control.active);
    assert_eq!(snap.universal_control.status, "disabled");
    assert_eq!(snap.universal_control.edge, "right");

    let left_snap = core.set_universal_control_edge("left");
    assert_eq!(left_snap.edge, "left");
    let sens_snap = core.set_universal_control_sensitivity(9.0);
    assert_eq!(sens_snap.sensitivity, 2.5);

    let _ = fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn remote_desktop_vlr1_framing_profile_and_h264_cache() {
    use crate::remote_desktop::*;

    // 1. Video packet header round-trip & bounds validation
    let hdr = VideoPacketHeader {
        kind: PKT_H264,
        flags: FLAG_KEYFRAME,
        monitor_idx: 1,
        payload_len: 12_345,
        pts_us: 987_654_321,
    };
    let encoded = hdr.encode();
    let decoded = VideoPacketHeader::decode(&encoded).expect("valid video header");
    assert_eq!(decoded, hdr);

    let mut bad_kind = encoded;
    bad_kind[0] = 99;
    assert!(VideoPacketHeader::decode(&bad_kind).is_err());

    let mut oversized = encoded;
    oversized[4..8].copy_from_slice(&((MAX_VIDEO_PACKET_BYTES as u32) + 1).to_be_bytes());
    assert!(VideoPacketHeader::decode(&oversized).is_err());

    // 2. MetaPayload round-trip
    let meta = MetaPayload {
        width: 1920,
        height: 1080,
        monitor_idx: 0,
        monitor_count: 2,
        fps: 60,
        flags: META_FLAG_HW_ENCODE | META_FLAG_PRIVACY_ON,
        bitrate_kbps: 7000,
    };
    assert_eq!(MetaPayload::decode(&meta.encode()), meta);

    // 3. Adaptive LAN vs Tailscale profiles preserve aspect ratio & even dims
    let lan_auto = resolve_stream_profile("lan", "auto", 2560, 1440, None, None, None);
    assert_eq!((lan_auto.width, lan_auto.height, lan_auto.fps), (1920, 1080, 60));
    assert!(lan_auto.bitrate_kbps >= 6000 && lan_auto.bitrate_kbps <= 8000);

    let ts_auto = resolve_stream_profile("tailscale", "auto", 1920, 1080, None, None, None);
    assert_eq!((ts_auto.width, ts_auto.height, ts_auto.fps), (1280, 720, 30));
    assert!(ts_auto.bitrate_kbps >= 2000 && ts_auto.bitrate_kbps <= 3500);

    let ts_saver = resolve_stream_profile("tailscale", "saver", 1920, 1080, None, None, None);
    assert_eq!(ts_saver.width % 2, 0);
    assert_eq!(ts_saver.height % 2, 0);
    assert!(ts_saver.bitrate_kbps <= 2000);

    // 4. H264ParameterCache prepends cached SPS+PPS onto bare IDR keyframes
    let mut cache = H264ParameterCache::new();
    let cfg_sample = [
        0u8, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E, // SPS (type 7)
        0, 0, 0, 1, 0x68, 0xCE, 0x3C, 0x80, // PPS (type 8)
    ];
    let (_out_cfg, is_idr_cfg, is_cfg_only) = cache.process_annexb(&cfg_sample);
    assert!(!is_idr_cfg);
    assert!(is_cfg_only);
    assert!(cache.sps.is_some());
    assert!(cache.pps.is_some());

    let bare_idr = [0u8, 0, 0, 1, 0x65, 0x88, 0x84, 0x21]; // IDR (type 5)
    let (out_idr, is_idr, is_cfg) = cache.process_annexb(&bare_idr);
    assert!(is_idr);
    assert!(!is_cfg);
    let nals = split_annexb_nals(&out_idr);
    assert_eq!(nals.len(), 3);
    assert_eq!(nals[0][0] & 0x1F, 7);
    assert_eq!(nals[1][0] & 0x1F, 8);
    assert_eq!(nals[2][0] & 0x1F, 5);
}

#[tokio::test]
async fn remote_desktop_input_sanitizer_and_session_lifecycle() {
    use crate::remote_desktop::*;

    // 1. Input packet encode/decode + clamping + key sanitization
    let rel_bytes = encode_input_packet(&RemoteInputCommand::MoveRel {
        dx: 9999,
        dy: -9999,
    });
    let rel_hdr = InputPacketHeader::decode(&rel_bytes[..4].try_into().unwrap()).unwrap();
    let rel_cmd = parse_input_packet(rel_hdr.kind, &rel_bytes[4..]).unwrap();
    assert_eq!(
        rel_cmd,
        RemoteInputCommand::MoveRel {
            dx: MAX_INPUT_DELTA,
            dy: -MAX_INPUT_DELTA,
        }
    );

    let key_bytes = encode_input_packet(&RemoteInputCommand::Key {
        action: KEY_ACT_TAP,
        mods: MOD_ALT,
        key: "tab".to_string(),
    });
    let key_hdr = InputPacketHeader::decode(&key_bytes[..4].try_into().unwrap()).unwrap();
    assert_eq!(
        parse_input_packet(key_hdr.kind, &key_bytes[4..]).unwrap(),
        RemoteInputCommand::Key {
            action: KEY_ACT_TAP,
            mods: MOD_ALT,
            key: "tab".to_string(),
        }
    );

    // Unsupported key rejected
    assert!(parse_input_packet(INP_KEY, &[KEY_ACT_TAP, 0, b'!', b'?']).is_err());

    // Control characters stripped from INP_TEXT while preserving newline/tab
    let txt_cmd = parse_input_packet(INP_TEXT, b"hello\x00\x07\nworld\t!").unwrap();
    assert_eq!(
        txt_cmd,
        RemoteInputCommand::Text {
            text: "hello\nworld\t!".to_string()
        }
    );

    // Control packets round-trip
    let kf_bytes = encode_input_packet(&RemoteInputCommand::CtrlKeyframe);
    let kf_hdr = InputPacketHeader::decode(&kf_bytes[..4].try_into().unwrap()).unwrap();
    assert_eq!(
        parse_input_packet(kf_hdr.kind, &kf_bytes[4..]).unwrap(),
        RemoteInputCommand::CtrlKeyframe
    );

    // 2. VelaCore starts Remote Desktop completely idle (0 MB idle, no overlay)
    let dir = temp_test_dir("rd-core");
    let cfg = make_test_config(&dir);
    let (core, _rx) = crate::core::VelaCore::initialize_from_config(cfg);
    let snap = core.get_snapshot();
    assert!(!snap.remote_desktop.active);
    assert_eq!(snap.remote_desktop.status, "idle");
    assert!(!snap.remote_desktop.privacy_on);
    assert!(!core.state.read().unwrap().has_visible_overlay_content());

    // Stopping while idle is safe and idempotent
    let stopped = core.remote_desktop_stop();
    assert!(!stopped.active);
    assert_eq!(stopped.status, "idle");

    let _ = fs::remove_dir_all(&dir);
}
