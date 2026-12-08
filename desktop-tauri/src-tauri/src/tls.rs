use crate::protocol::normalize_cert_fingerprint;
use bytes::Bytes;
use http_body_util::{BodyExt, Full};
use hyper::{Method, Request, StatusCode};
use hyper_util::rt::TokioIo;
use rcgen::{
    BasicConstraints, CertificateParams, DistinguishedName, DnType, ExtendedKeyUsagePurpose, IsCa,
    KeyPair, KeyUsagePurpose, SanType, PKCS_ECDSA_P256_SHA256,
};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, Error as TlsError, SignatureScheme};
use sha2::{Digest, Sha256};
use std::fs;
use std::io::BufReader;
use std::net::{IpAddr, Ipv4Addr};
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use subtle::ConstantTimeEq;
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;

#[derive(Debug, Clone)]
pub struct TlsIdentity {
    pub cert_pem: String,
    pub key_pem: String,
    pub cert_der: Vec<u8>,
    pub cert_fingerprint: String,
}

#[allow(deprecated)]
pub fn init_crypto_provider() {
    let _ = rustls::crypto::ring::default_provider().install_default();
}

pub fn sha256_hex(data: &[u8]) -> String {
    hex::encode(Sha256::digest(data))
}

pub fn safe_compare_str(a: &str, b: &str) -> bool {
    if a.is_empty() || a.len() != b.len() {
        return false;
    }
    bool::from(a.as_bytes().ct_eq(b.as_bytes()))
}

pub fn safe_compare_fingerprint(a: &str, b: &str) -> bool {
    let na = normalize_cert_fingerprint(Some(a));
    let nb = normalize_cert_fingerprint(Some(b));
    if na.is_empty() || na.len() != nb.len() {
        return false;
    }
    bool::from(na.as_bytes().ct_eq(nb.as_bytes()))
}

pub fn generate_self_signed_ecdsa_cert(common_name: &str) -> Result<TlsIdentity, String> {
    let key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
        .map_err(|e| format!("ECDSA P-256 keygen failed: {e}"))?;
    let clean_cn: String = if common_name.is_empty() {
        "vela-device".to_string()
    } else {
        common_name
            .chars()
            .map(|c| if c.is_ascii() && (c as u32) >= 0x20 && (c as u32) <= 0x7e { c } else { '_' })
            .take(64)
            .collect()
    };

    let mut params = CertificateParams::default();
    let mut dn = DistinguishedName::new();
    dn.push(DnType::CommonName, clean_cn);
    params.distinguished_name = dn;
    params.is_ca = IsCa::NoCa;
    params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
    params.extended_key_usages = vec![
        ExtendedKeyUsagePurpose::ServerAuth,
        ExtendedKeyUsagePurpose::ClientAuth,
    ];
    params.subject_alt_names = vec![
        SanType::DnsName("vela.local".try_into().map_err(|e| format!("{e}"))?),
        SanType::DnsName("localhost".try_into().map_err(|e| format!("{e}"))?),
        SanType::IpAddress(IpAddr::V4(Ipv4Addr::LOCALHOST)),
    ];
    let now = SystemTime::now();
    params.not_before = (now - Duration::from_secs(86400)).into();
    params.not_after = (now + Duration::from_secs(3650 * 86400)).into();

    let cert = params
        .self_signed(&key_pair)
        .map_err(|e| format!("self-signed cert generation failed: {e}"))?;
    let cert_der = cert.der().to_vec();
    let cert_pem = cert.pem();
    let key_pem = key_pair.serialize_pem();
    let cert_fingerprint = sha256_hex(&cert_der);

    let _ = BasicConstraints::Unconstrained; // keep import warning-free if needed
    Ok(TlsIdentity {
        cert_pem,
        key_pem,
        cert_der,
        cert_fingerprint,
    })
}

fn try_load_existing_tls_identity(cert_path: &Path, key_path: &Path) -> Option<TlsIdentity> {
    if !cert_path.exists() || !key_path.exists() {
        return None;
    }
    let cert_pem = fs::read_to_string(cert_path).ok()?;
    let key_pem = fs::read_to_string(key_path).ok()?;

    let mut cert_reader = BufReader::new(cert_pem.as_bytes());
    let certs: Vec<CertificateDer<'static>> = rustls_pemfile::certs(&mut cert_reader)
        .collect::<Result<Vec<_>, _>>()
        .ok()?;
    let leaf = certs.first()?;
    let cert_der = leaf.as_ref().to_vec();

    // Verify validity (>30 days remaining)
    let (_, x509) = x509_parser::parse_x509_certificate(&cert_der).ok()?;
    let now_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()?
        .as_secs() as i64;
    let not_after = x509.validity().not_after.timestamp();
    if not_after - now_secs <= 30 * 86400 {
        return None;
    }

    // Verify private key parses AND cryptographically matches leaf cert public key
    let mut key_reader = BufReader::new(key_pem.as_bytes());
    let key: PrivateKeyDer<'static> = rustls_pemfile::private_key(&mut key_reader).ok()??;
    init_crypto_provider();
    rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .ok()?;

    let cert_fingerprint = sha256_hex(&cert_der);
    Some(TlsIdentity {
        cert_pem,
        key_pem,
        cert_der,
        cert_fingerprint,
    })
}

pub fn ensure_tls_identity(cert_path: &Path, key_path: &Path, device_id: &str) -> TlsIdentity {
    if let Some(existing) = try_load_existing_tls_identity(cert_path, key_path) {
        return existing;
    }
    let generated = generate_self_signed_ecdsa_cert(&format!("vela-{device_id}"))
        .expect("Failed to generate self-signed ECDSA P-256 certificate");
    if let Some(parent) = cert_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let _ = fs::write(cert_path, &generated.cert_pem);
    let _ = fs::write(key_path, &generated.key_pem);
    generated
}

pub fn build_server_tls_config(identity: &TlsIdentity) -> Result<Arc<rustls::ServerConfig>, String> {
    init_crypto_provider();
    let mut cert_reader = BufReader::new(identity.cert_pem.as_bytes());
    let certs: Vec<CertificateDer<'static>> = rustls_pemfile::certs(&mut cert_reader)
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| format!("cert PEM parse failed: {e}"))?;
    let mut key_reader = BufReader::new(identity.key_pem.as_bytes());
    let key = rustls_pemfile::private_key(&mut key_reader)
        .map_err(|e| format!("key PEM parse failed: {e}"))?
        .ok_or_else(|| "missing private key in PEM".to_string())?;

    let mut cfg = rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map_err(|e| format!("rustls ServerConfig failed: {e}"))?;
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(Arc::new(cfg))
}

#[derive(Debug)]
pub struct PinnedCertVerifier {
    expected_fingerprint: String,
    algs: rustls::crypto::WebPkiSupportedAlgorithms,
}

impl PinnedCertVerifier {
    #[allow(deprecated)]
    pub fn new(expected_fingerprint: &str) -> Result<Self, String> {
        let norm = normalize_cert_fingerprint(Some(expected_fingerprint));
        if norm.is_empty() {
            return Err("Invalid pinned certificate fingerprint".to_string());
        }
        init_crypto_provider();
        Ok(Self {
            expected_fingerprint: norm,
            algs: rustls::crypto::ring::default_provider().signature_verification_algorithms,
        })
    }
}

impl ServerCertVerifier for PinnedCertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, TlsError> {
        let actual = sha256_hex(end_entity.as_ref());
        if !safe_compare_fingerprint(&actual, &self.expected_fingerprint) {
            return Err(TlsError::General(format!(
                "TLS_PIN_MISMATCH (expected {}, got {})",
                &self.expected_fingerprint[..12.min(self.expected_fingerprint.len())],
                &actual[..12.min(actual.len())]
            )));
        }
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        rustls::crypto::verify_tls12_signature(message, cert, dss, &self.algs)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        rustls::crypto::verify_tls13_signature(message, cert, dss, &self.algs)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algs.supported_schemes()
    }
}

pub fn build_pinned_tls_client_config(
    expected_fingerprint: &str,
) -> Result<Arc<rustls::ClientConfig>, String> {
    init_crypto_provider();
    let verifier = Arc::new(PinnedCertVerifier::new(expected_fingerprint)?);
    let mut cfg = rustls::ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(Arc::new(cfg))
}

#[derive(Debug, Clone)]
pub struct SimpleHttpResponse {
    pub status: u16,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl SimpleHttpResponse {
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(name))
            .map(|(_, v)| v.as_str())
    }

    pub fn text(&self) -> String {
        String::from_utf8_lossy(&self.body).into_owned()
    }

    pub fn json<T: serde::de::DeserializeOwned>(&self) -> Option<T> {
        serde_json::from_slice(&self.body).ok()
    }
}

pub fn is_tls_pin_mismatch_err(err: &str) -> bool {
    err.contains("TLS_PIN_MISMATCH")
}

/// Executes an HTTP/1.1 request over either plaintext TCP or strictly SHA-256-pinned TLS.
/// When `pinned_fingerprint` is `Some`, leaf certificate SHA-256 is verified during the TLS
/// handshake BEFORE any HTTP headers, Bearer tokens, or payload bytes are transmitted.
pub async fn send_http_request(
    host: &str,
    port: u16,
    method: Method,
    path_and_query: &str,
    headers: &[(String, String)],
    body: Bytes,
    pinned_fingerprint: Option<&str>,
    timeout_ms: u64,
) -> Result<SimpleHttpResponse, String> {
    let fut = async {
        let addr = format!("{host}:{port}");
        let tcp = TcpStream::connect(&addr)
            .await
            .map_err(|e| format!("TCP connect {addr} failed: {e}"))?;
        let _ = tcp.set_nodelay(true);

        let mut req_builder = Request::builder()
            .method(method)
            .uri(path_and_query)
            .header("host", format!("{host}:{port}"))
            .header("connection", "close");
        for (k, v) in headers {
            req_builder = req_builder.header(k.as_str(), v.as_str());
        }
        let req = req_builder
            .body(Full::new(body))
            .map_err(|e| format!("HTTP request build failed: {e}"))?;

        let res = if let Some(fp) = pinned_fingerprint {
            let tls_cfg = build_pinned_tls_client_config(fp)?;
            let connector = TlsConnector::from(tls_cfg);
            let server_name = ServerName::try_from("vela.local".to_string())
                .map_err(|e| format!("SNI invalid: {e}"))?;
            let tls_stream = connector
                .connect(server_name, tcp)
                .await
                .map_err(|e| format!("TLS handshake failed: {e}"))?;
            let io = TokioIo::new(tls_stream);
            let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
                .await
                .map_err(|e| format!("HTTPS HTTP/1.1 handshake failed: {e}"))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            sender
                .send_request(req)
                .await
                .map_err(|e| format!("HTTPS request failed: {e}"))?
        } else {
            let io = TokioIo::new(tcp);
            let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
                .await
                .map_err(|e| format!("HTTP/1.1 handshake failed: {e}"))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            sender
                .send_request(req)
                .await
                .map_err(|e| format!("HTTP request failed: {e}"))?
        };

        let status: StatusCode = res.status();
        let resp_headers: Vec<(String, String)> = res
            .headers()
            .iter()
            .map(|(k, v)| {
                (
                    k.as_str().to_string(),
                    v.to_str().unwrap_or("").to_string(),
                )
            })
            .collect();
        let collected = res
            .into_body()
            .collect()
            .await
            .map_err(|e| format!("HTTP body read failed: {e}"))?;
        Ok::<SimpleHttpResponse, String>(SimpleHttpResponse {
            status: status.as_u16(),
            headers: resp_headers,
            body: collected.to_bytes().to_vec(),
        })
    };

    tokio::time::timeout(Duration::from_millis(timeout_ms), fut)
        .await
        .map_err(|_| format!("Request timed out after {timeout_ms}ms"))?
}
