use crate::mime::guess_mime;
use crate::protocol::{now_ms, WebDropSessionSnapshot, WebDropSharedFile, WEB_DROP_DURATION_MS};
use crate::tls::safe_compare_str;
use qrcode::{Color, QrCode};
use rand::{Rng, RngCore};
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, RwLock};

#[derive(Debug, Clone)]
pub struct InternalSharedFile {
    pub id: String,
    pub name: String,
    pub file_path: PathBuf,
    pub size_bytes: u64,
    pub mime: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PinVerifyError {
    Inactive,
    RateLimited,
    InvalidPin,
}

struct WebDropInner {
    active: bool,
    pin: String,
    session_token: String,
    expires_at: Option<u64>,
    shared_files: HashMap<String, InternalSharedFile>,
    failed_attempts: HashMap<String, Vec<u64>>,
}

pub struct WebDropManager {
    inner: RwLock<WebDropInner>,
    on_changed: Arc<dyn Fn() + Send + Sync>,
}

impl WebDropManager {
    pub fn new(on_changed: impl Fn() + Send + Sync + 'static) -> Self {
        Self {
            inner: RwLock::new(WebDropInner {
                active: false,
                pin: String::new(),
                session_token: String::new(),
                expires_at: None,
                shared_files: HashMap::new(),
                failed_attempts: HashMap::new(),
            }),
            on_changed: Arc::new(on_changed),
        }
    }

    pub fn is_active(&self) -> bool {
        let expired = {
            let g = self.inner.read().unwrap();
            if !g.active {
                return false;
            }
            g.expires_at.map(|exp| now_ms() >= exp).unwrap_or(false)
        };
        if expired {
            self.stop();
            return false;
        }
        true
    }

    pub fn start(&self, duration_ms: u64) {
        let dur = if duration_ms == 0 {
            WEB_DROP_DURATION_MS
        } else {
            duration_ms
        };
        let pin = format!("{:06}", rand::thread_rng().gen_range(100_000..1_000_000));
        let mut tok_bytes = [0u8; 32];
        rand::thread_rng().fill_bytes(&mut tok_bytes);
        let session_token = hex::encode(tok_bytes);
        let expires_at = now_ms().saturating_add(dur);

        {
            let mut g = self.inner.write().unwrap();
            g.active = true;
            g.pin = pin;
            g.session_token = session_token;
            g.expires_at = Some(expires_at);
            g.failed_attempts.clear();
        }
        (self.on_changed)();
    }

    pub fn stop(&self) {
        let was_active = {
            let mut g = self.inner.write().unwrap();
            let was = g.active;
            g.active = false;
            g.pin.clear();
            g.session_token.clear();
            g.expires_at = None;
            g.shared_files.clear();
            g.failed_attempts.clear();
            was
        };
        if was_active {
            (self.on_changed)();
        }
    }

    pub fn verify_pin(&self, provided_pin: &str, remote_ip: &str) -> Result<String, PinVerifyError> {
        if !self.is_active() {
            return Err(PinVerifyError::Inactive);
        }
        let now = now_ms();
        let key = if remote_ip.is_empty() {
            "unknown".to_string()
        } else {
            remote_ip.to_string()
        };

        let mut g = self.inner.write().unwrap();
        let recent = g.failed_attempts.entry(key.clone()).or_default();
        recent.retain(|&ts| now.saturating_sub(ts) < 60_000);
        if recent.len() >= 10 {
            return Err(PinVerifyError::RateLimited);
        }

        let clean_pin: String = provided_pin.chars().filter(|c| c.is_ascii_digit()).collect();
        if safe_compare_str(&clean_pin, &g.pin) {
            g.failed_attempts.remove(&key);
            return Ok(g.session_token.clone());
        }
        g.failed_attempts.entry(key).or_default().push(now);
        Err(PinVerifyError::InvalidPin)
    }

    pub fn verify_token(&self, token: &str) -> bool {
        if !self.is_active() {
            return false;
        }
        let g = self.inner.read().unwrap();
        !g.session_token.is_empty() && safe_compare_str(token.trim(), &g.session_token)
    }

    pub fn add_shared_files(&self, file_paths: &[String]) -> Vec<WebDropSharedFile> {
        if !self.is_active() {
            self.start(WEB_DROP_DURATION_MS);
        }
        let mut added = Vec::new();
        {
            let mut g = self.inner.write().unwrap();
            for fp in file_paths {
                let path = PathBuf::from(fp);
                let Ok(meta) = fs::metadata(&path) else {
                    continue;
                };
                if !meta.is_file() {
                    continue;
                }
                let name = path
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("file")
                    .to_string();
                let mut id_bytes = [0u8; 8];
                rand::thread_rng().fill_bytes(&mut id_bytes);
                let id = hex::encode(id_bytes);
                let mime = guess_mime(&name).to_string();
                let rec = InternalSharedFile {
                    id: id.clone(),
                    name: name.clone(),
                    file_path: path,
                    size_bytes: meta.len(),
                    mime: mime.clone(),
                };
                g.shared_files.insert(id.clone(), rec);
                added.push(WebDropSharedFile {
                    id,
                    name,
                    size_bytes: meta.len(),
                    mime,
                });
            }
        }
        if !added.is_empty() {
            (self.on_changed)();
        }
        added
    }

    pub fn remove_shared_file(&self, id: &str) -> bool {
        let removed = {
            let mut g = self.inner.write().unwrap();
            g.shared_files.remove(id).is_some()
        };
        if removed {
            (self.on_changed)();
        }
        removed
    }

    pub fn list_shared_files(&self) -> Vec<WebDropSharedFile> {
        if !self.is_active() {
            return Vec::new();
        }
        let mut g = self.inner.write().unwrap();
        g.shared_files.retain(|_, rec| rec.file_path.exists());
        g.shared_files
            .values()
            .map(|r| WebDropSharedFile {
                id: r.id.clone(),
                name: r.name.clone(),
                size_bytes: r.size_bytes,
                mime: r.mime.clone(),
            })
            .collect()
    }

    pub fn get_shared_file(&self, id: &str) -> Option<InternalSharedFile> {
        if !self.is_active() {
            return None;
        }
        let g = self.inner.read().unwrap();
        let rec = g.shared_files.get(id)?;
        if !rec.file_path.exists() {
            return None;
        }
        Some(rec.clone())
    }

    pub fn get_snapshot(&self, host_ip: &str, http_port: u16) -> WebDropSessionSnapshot {
        if !self.is_active() {
            return WebDropSessionSnapshot::default();
        }
        let (pin, expires_at) = {
            let g = self.inner.read().unwrap();
            (g.pin.clone(), g.expires_at)
        };
        let clean_host = if host_ip.trim().is_empty() {
            "127.0.0.1"
        } else {
            host_ip.trim()
        };
        let url = format!("http://{clean_host}:{http_port}/drop?pin={pin}");
        let qr_svg = generate_qr_svg(&url).unwrap_or_default();
        let shared_files = self.list_shared_files();
        WebDropSessionSnapshot {
            active: true,
            url,
            pin,
            qr_svg,
            expires_at,
            shared_files,
        }
    }
}

pub fn generate_qr_svg(text: &str) -> Result<String, String> {
    let code = QrCode::new(text.as_bytes()).map_err(|e| format!("QR encode failed: {e}"))?;
    let n = code.width();
    let quiet = 3usize;
    let total = n + quiet * 2;
    let colors = code.to_colors();
    let mut path = String::with_capacity(n * n * 4);
    for r in 0..n {
        for c in 0..n {
            if colors[r * n + c] == Color::Dark {
                use std::fmt::Write;
                let _ = write!(path, "M{},{}h1v1h-1z", c + quiet, r + quiet);
            }
        }
    }
    Ok(format!(
        r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {total} {total}" shape-rendering="crispEdges" role="img" aria-label="Vela Web Drop QR"><rect width="{total}" height="{total}" rx="2" fill="#F4FAFF"/><path fill="#090D16" d="{path}"/></svg>"##
    ))
}

fn escape_html(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

/// 100% offline, self-contained Celestial Smoked Obsidian & Pearl Web Drop HTML.
/// ZERO external CDNs, fonts, or URLs.
pub fn render_web_drop_html(device_name: &str, active: bool) -> String {
    let safe_name = escape_html(if device_name.is_empty() {
        "Vela PC"
    } else {
        device_name
    });
    let active_flag = if active { "true" } else { "false" };
    let dot_off = if active { "" } else { "off" };
    let inactive_cls = if active { "hidden" } else { "" };
    let auth_cls = if active { "" } else { "hidden" };

    format!(
        r##"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"/>
<title>Vela Web Drop · {safe_name}</title>
<style>
  :root {{
    --bg-0: #05070d;
    --bg-1: #090d16;
    --card: rgba(16, 23, 38, 0.84);
    --inset: rgba(7, 11, 19, 0.62);
    --border: rgba(226, 240, 255, 0.12);
    --border-hi: rgba(226, 240, 255, 0.24);
    --text: #f4faff;
    --muted: #8fa5c2;
    --dim: #667b96;
    --accent: #93c5fd;
    --accent-soft: rgba(147, 197, 253, 0.12);
    --pearl: #f4faff;
    --pearl-ink: #090d16;
    --ok: #6ee7b7;
    --err: #fca5a5;
  }}
  * {{ box-sizing: border-box; margin: 0; padding: 0; -webkit-font-smoothing: antialiased; }}
  html, body {{
    min-height: 100%;
    background: radial-gradient(85% 55% at 50% 0%, #15223c 0%, #090d16 48%, #05070d 100%);
    color: var(--text);
    font-family: system-ui, -apple-system, 'Segoe UI Variable Display', 'Segoe UI', sans-serif;
    font-variant-numeric: tabular-nums;
  }}
  .wrap {{
    max-width: 460px;
    margin: 0 auto;
    padding: 28px 18px 40px;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }}
  .glass {{
    position: relative;
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 22px;
    box-shadow: 0 22px 54px rgba(0,0,0,0.52), inset 0 1px 0 rgba(226,240,255,0.18);
    backdrop-filter: blur(24px);
    -webkit-backdrop-filter: blur(24px);
    overflow: hidden;
  }}
  .glass::after {{
    content: '';
    position: absolute;
    inset: 0;
    background: radial-gradient(72% 30% at 50% 0%, rgba(215,236,255,0.12), transparent 72%);
    pointer-events: none;
  }}
  .inner {{ position: relative; z-index: 1; padding: 20px; display: flex; flex-direction: column; gap: 16px; }}
  .brand {{ display: flex; align-items: center; gap: 12px; }}
  .mark {{
    width: 38px; height: 38px; border-radius: 12px; overflow: hidden;
    box-shadow: 0 4px 14px rgba(0,0,0,0.4), 0 0 0 1px rgba(226,240,255,0.18);
    flex-shrink: 0;
  }}
  .title {{ font-size: 17px; font-weight: 660; letter-spacing: -0.02em; }}
  .sub {{ font-size: 12.5px; color: var(--muted); margin-top: 2px; display: flex; align-items: center; gap: 6px; }}
  .dot {{ width: 7px; height: 7px; border-radius: 50%; background: var(--accent); box-shadow: 0 0 8px rgba(147,197,253,0.55); }}
  .dot.off {{ background: var(--dim); box-shadow: none; }}
  .section-label {{ font-size: 10.5px; font-weight: 640; letter-spacing: 0.07em; text-transform: uppercase; color: var(--dim); }}
  .pin-form {{ display: flex; gap: 8px; }}
  .input {{
    flex: 1; min-width: 0; height: 42px; padding: 0 14px; border-radius: 13px;
    border: 1px solid var(--border); background: var(--inset); color: var(--text);
    font-size: 16px; font-weight: 600; letter-spacing: 0.22em; text-align: center;
    font-family: ui-monospace, Consolas, monospace; outline: none;
  }}
  .input:focus {{ border-color: rgba(147,197,253,0.48); box-shadow: 0 0 0 3px var(--accent-soft); }}
  .btn-pearl {{
    height: 42px; padding: 0 18px; border-radius: 999px; border: none;
    background: var(--pearl); color: var(--pearl-ink); font-size: 13.5px; font-weight: 640;
    cursor: pointer; display: inline-flex; align-items: center; justify-content: center; gap: 6px;
    text-decoration: none; white-space: nowrap;
    box-shadow: 0 4px 14px rgba(0,0,0,0.34), inset 0 1px 0 #fff;
  }}
  .btn-pearl:hover {{ background: #fff; }}
  .btn-pearl:disabled {{ opacity: 0.45; cursor: not-allowed; }}
  .btn-pearl.sm {{ height: 30px; padding: 0 12px; font-size: 12px; }}
  .btn-quiet {{
    height: 32px; padding: 0 12px; border-radius: 999px;
    border: 1px solid var(--border); background: rgba(255,255,255,0.06);
    color: var(--text); font-size: 12px; font-weight: 560; cursor: pointer;
    display: inline-flex; align-items: center; justify-content: center; gap: 5px;
  }}
  .btn-quiet:hover {{ background: rgba(255,255,255,0.12); border-color: var(--border-hi); }}
  .dropzone {{
    padding: 26px 16px; border-radius: 16px; background: var(--inset);
    border: 1.5px dashed var(--border-hi); text-align: center; cursor: pointer;
    display: flex; flex-direction: column; align-items: center; gap: 8px;
    transition: border-color 140ms ease, background 140ms ease;
  }}
  .dropzone.over {{ border-color: var(--accent); background: var(--accent-soft); }}
  .dz-title {{ font-size: 14px; font-weight: 600; }}
  .dz-sub {{ font-size: 12px; color: var(--muted); }}
  .progress-wrap {{ height: 4px; width: 100%; border-radius: 999px; background: rgba(226,240,255,0.10); overflow: hidden; display: none; }}
  .progress-bar {{ height: 100%; width: 0%; background: linear-gradient(90deg, #93c5fd, #f4faff); transition: width 100ms linear; }}
  .status {{ font-size: 12.5px; color: var(--muted); min-height: 18px; }}
  .status.ok {{ color: var(--ok); }}
  .status.err {{ color: var(--err); }}
  .files-head {{ display: flex; align-items: center; justify-content: space-between; }}
  .file-list {{ display: flex; flex-direction: column; gap: 8px; }}
  .file-row {{
    display: flex; align-items: center; justify-content: space-between; gap: 10px;
    padding: 10px 12px; border-radius: 14px; background: var(--inset); border: 1px solid var(--border);
  }}
  .file-meta {{ min-width: 0; flex: 1; }}
  .file-name {{ font-size: 13px; font-weight: 590; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }}
  .file-size {{ font-size: 11px; color: var(--muted); margin-top: 2px; }}
  .empty {{ font-size: 12.5px; color: var(--dim); padding: 12px; text-align: center; border-radius: 14px; background: var(--inset); border: 1px solid var(--border); }}
  .hidden {{ display: none !important; }}
</style>
</head>
<body>
<main class="wrap">
  <section class="glass"><div class="inner">
    <div class="brand">
      <div class="mark" aria-hidden="true">
        <svg viewBox="0 0 100 100" width="38" height="38" fill="none">
          <defs>
            <linearGradient id="bg" x1="18%" y1="6%" x2="82%" y2="96%"><stop offset="0%" stop-color="#171B24"/><stop offset="48%" stop-color="#0F121A"/><stop offset="100%" stop-color="#0B0E14"/></linearGradient>
            <linearGradient id="rim" x1="50%" y1="2%" x2="50%" y2="98%"><stop offset="0%" stop-color="#AEA79C" stop-opacity="0.88"/><stop offset="60%" stop-color="#343842" stop-opacity="0.52"/><stop offset="100%" stop-color="#222630" stop-opacity="0.58"/></linearGradient>
          </defs>
          <rect x="2.6" y="2.6" width="94.8" height="94.8" rx="22.5" fill="url(#bg)" stroke="url(#rim)" stroke-width="1.35"/>
          <path fill="#B8B2A8" d="M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z"/>
          <path fill="#FAFBFD" d="M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z"/>
        </svg>
      </div>
      <div>
        <div class="title">Vela Web Drop</div>
        <div class="sub"><span class="dot {dot_off}"></span><span>{safe_name} · Local Wi-Fi</span></div>
      </div>
    </div>

    <div id="inactiveView" class="{inactive_cls}">
      <div class="empty">Web Drop is currently inactive.<br/>Enable <strong>Web Drop / QR</strong> in Vela on {safe_name} to exchange files locally.</div>
    </div>

    <div id="authView" class="{auth_cls}">
      <div class="section-label" style="margin-bottom:8px;">Enter 6-Digit Session PIN</div>
      <form id="pinForm" class="pin-form">
        <input id="pinInput" class="input" type="text" inputmode="numeric" maxlength="6" placeholder="000000" autocomplete="one-time-code"/>
        <button class="btn-pearl" type="submit">Unlock</button>
      </form>
      <div id="authStatus" class="status" style="margin-top:8px;"></div>
    </div>

    <div id="dropView" class="hidden" style="display:flex;flex-direction:column;gap:16px;">
      <div>
        <div class="section-label" style="margin-bottom:8px;">Send to {safe_name}</div>
        <div id="dz" class="dropzone">
          <div class="dz-title">Tap or drop files to beam</div>
          <div class="dz-sub">100% local LAN · zero cloud</div>
          <button id="pickBtn" type="button" class="btn-pearl sm" style="margin-top:4px;">Choose Files</button>
          <input id="fileInput" type="file" multiple class="hidden"/>
        </div>
        <div id="progWrap" class="progress-wrap" style="margin-top:10px;"><div id="progBar" class="progress-bar"></div></div>
        <div id="upStatus" class="status" style="margin-top:8px;"></div>
      </div>

      <div>
        <div class="files-head" style="margin-bottom:8px;">
          <span class="section-label">Shared from {safe_name}</span>
          <button id="refreshBtn" type="button" class="btn-quiet">Refresh</button>
        </div>
        <div id="fileList" class="file-list"></div>
      </div>
    </div>
  </div></section>
</main>
<script>
(() => {{
  const isActive = {active_flag};
  if (!isActive) return;
  let token = '';
  const authView = document.getElementById('authView');
  const dropView = document.getElementById('dropView');
  const pinForm = document.getElementById('pinForm');
  const pinInput = document.getElementById('pinInput');
  const authStatus = document.getElementById('authStatus');
  const dz = document.getElementById('dz');
  const pickBtn = document.getElementById('pickBtn');
  const fileInput = document.getElementById('fileInput');
  const progWrap = document.getElementById('progWrap');
  const progBar = document.getElementById('progBar');
  const upStatus = document.getElementById('upStatus');
  const fileList = document.getElementById('fileList');
  const refreshBtn = document.getElementById('refreshBtn');

  function fmtBytes(n) {{
    if (!n || n <= 0) return '0 B';
    const u = ['B','KB','MB','GB'];
    const i = Math.min(u.length - 1, Math.floor(Math.log(n) / Math.log(1024)));
    const v = n / Math.pow(1024, i);
    return (v >= 10 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + ' ' + u[i];
  }}

  function renderFiles(files) {{
    fileList.innerHTML = '';
    if (!files || !files.length) {{
      fileList.innerHTML = '<div class="empty">No files shared from PC yet.</div>';
      return;
    }}
    for (const f of files) {{
      const row = document.createElement('div');
      row.className = 'file-row';
      const meta = document.createElement('div');
      meta.className = 'file-meta';
      const name = document.createElement('div');
      name.className = 'file-name';
      name.textContent = f.name;
      const sz = document.createElement('div');
      sz.className = 'file-size';
      sz.textContent = fmtBytes(f.sizeBytes);
      meta.appendChild(name);
      meta.appendChild(sz);
      const a = document.createElement('a');
      a.className = 'btn-pearl sm';
      a.textContent = 'Download';
      a.href = '/drop/download/' + encodeURIComponent(f.id) + '?token=' + encodeURIComponent(token);
      a.download = f.name;
      row.appendChild(meta);
      row.appendChild(a);
      fileList.appendChild(row);
    }}
  }}

  async function refreshFiles() {{
    if (!token) return;
    try {{
      const r = await fetch('/drop/files', {{ headers: {{ 'X-Vela-Drop-Token': token }} }});
      if (!r.ok) return;
      const j = await r.json();
      renderFiles(j.files || []);
    }} catch {{}}
  }}

  async function doAuth(pin) {{
    authStatus.className = 'status';
    authStatus.textContent = 'Verifying PIN…';
    try {{
      const r = await fetch('/drop/auth', {{
        method: 'POST',
        headers: {{ 'Content-Type': 'application/json' }},
        body: JSON.stringify({{ pin }})
      }});
      const j = await r.json();
      if (!r.ok || !j.ok) {{
        authStatus.className = 'status err';
        authStatus.textContent = j.error === 'too_many_attempts' ? 'Too many attempts. Wait a minute.' : 'Invalid PIN. Check Vela on PC.';
        return;
      }}
      token = j.sessionToken;
      authView.classList.add('hidden');
      dropView.classList.remove('hidden');
      renderFiles(j.sharedFiles || []);
      try {{ history.replaceState(null, '', '/drop'); }} catch {{}}
    }} catch {{
      authStatus.className = 'status err';
      authStatus.textContent = 'Connection error.';
    }}
  }}

  pinForm.addEventListener('submit', (e) => {{
    e.preventDefault();
    doAuth(pinInput.value.trim());
  }});

  function uploadOne(file) {{
    return new Promise((resolve, reject) => {{
      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/drop/upload');
      xhr.setRequestHeader('X-Vela-Drop-Token', token);
      xhr.setRequestHeader('X-Vela-File-Name', encodeURIComponent(file.name));
      xhr.setRequestHeader('X-Vela-Mime-Type', file.type || 'application/octet-stream');
      xhr.upload.onprogress = (ev) => {{
        if (ev.lengthComputable && ev.total > 0) {{
          progBar.style.width = Math.min(99, Math.round((ev.loaded / ev.total) * 100)) + '%';
        }}
      }};
      xhr.onload = () => {{
        if (xhr.status >= 200 && xhr.status < 300) resolve();
        else reject(new Error('HTTP ' + xhr.status));
      }};
      xhr.onerror = () => reject(new Error('Network error'));
      xhr.send(file);
    }});
  }}

  async function uploadFiles(files) {{
    if (!files || !files.length || !token) return;
    progWrap.style.display = 'block';
    upStatus.className = 'status';
    let sent = 0;
    for (const f of Array.from(files)) {{
      progBar.style.width = '4%';
      upStatus.textContent = 'Sending ' + f.name + '…';
      try {{
        await uploadOne(f);
        sent += 1;
        progBar.style.width = '100%';
      }} catch (err) {{
        upStatus.className = 'status err';
        upStatus.textContent = 'Failed: ' + f.name + ' (' + err.message + ')';
        return;
      }}
    }}
    upStatus.className = 'status ok';
    upStatus.textContent = 'Sent ' + sent + (sent === 1 ? ' file' : ' files') + ' to {safe_name}';
    setTimeout(() => {{ progWrap.style.display = 'none'; progBar.style.width = '0%'; }}, 1400);
  }}

  pickBtn.addEventListener('click', (e) => {{ e.stopPropagation(); fileInput.click(); }});
  dz.addEventListener('click', () => fileInput.click());
  fileInput.addEventListener('change', () => {{ uploadFiles(fileInput.files); fileInput.value = ''; }});
  dz.addEventListener('dragover', (e) => {{ e.preventDefault(); dz.classList.add('over'); }});
  dz.addEventListener('dragleave', () => dz.classList.remove('over'));
  dz.addEventListener('drop', (e) => {{ e.preventDefault(); dz.classList.remove('over'); uploadFiles(e.dataTransfer.files); }});
  refreshBtn.addEventListener('click', refreshFiles);

  const qp = new URLSearchParams(window.location.search).get('pin');
  if (qp && /^\d{{6}}$/.test(qp)) {{
    pinInput.value = qp;
    doAuth(qp);
  }}
}})();
</script>
</body>
</html>"##
    )
}
