//! Vela Continuity 10.5: Real-Time Browser Tab Handoff.
//! Zero idle overhead: pure event-driven state with loopback + token authentication
//! for the local MV3 browser extension and pinned TLS peer sync.

use crate::protocol::now_ms;
use crate::tls::safe_compare_str;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::sync::RwLock;
use url::Url;

pub const TAB_HANDOFF_TTL_MS: u64 = 10 * 60 * 1000;
pub const MAX_TAB_URL_LEN: usize = 2048;
pub const MAX_TAB_TITLE_LEN: usize = 160;
pub const MAX_BROWSER_NAME_LEN: usize = 32;
pub const LOCAL_TAB_DEDUPE_WINDOW_MS: u64 = 1_500;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TabHandoffPayload {
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub browser: String,
    #[serde(default)]
    pub timestamp: u64,
    #[serde(default)]
    pub cleared: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TabHandoffRecord {
    pub from_id: String,
    pub from_name: String,
    pub url: String,
    pub title: String,
    pub host: String,
    pub browser: String,
    pub updated_at: u64,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TabHandoffSnapshot {
    pub enabled: bool,
    pub token: String,
    pub local_endpoint: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub local_tab: Option<TabHandoffRecord>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub remote_tab: Option<TabHandoffRecord>,
}

pub fn generate_tab_handoff_token() -> String {
    let mut bytes = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut bytes);
    hex::encode(bytes)
}

pub fn is_valid_tab_handoff_token(token: &str) -> bool {
    let t = token.trim();
    t.len() >= 16 && t.len() <= 128 && t.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

pub fn is_allowed_extension_origin(origin: &str) -> bool {
    let trimmed = origin.trim();
    if trimmed.is_empty() || trimmed.len() > 256 || trimmed.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    lower.starts_with("chrome-extension://")
        || lower.starts_with("moz-extension://")
        || lower.starts_with("edge-extension://")
        || lower.starts_with("extension://")
}

/// Validates that a tab URL is a clean http(s) URL without embedded credentials or control chars.
/// Returns `(canonical_url, host)` on success.
pub fn sanitize_tab_url(raw: &str) -> Option<(String, String)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > MAX_TAB_URL_LEN {
        return None;
    }
    if trimmed.chars().any(|c| (c as u32) < 0x20 || c == '\x7f') {
        return None;
    }
    let mut parsed = Url::parse(trimmed).ok()?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return None;
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        let _ = parsed.set_username("");
        let _ = parsed.set_password(None);
    }
    let host = parsed.host_str()?.trim().to_ascii_lowercase();
    if host.is_empty() {
        return None;
    }
    let canonical = parsed.to_string();
    if canonical.len() > MAX_TAB_URL_LEN {
        return None;
    }
    Some((canonical, host))
}

pub fn sanitize_tab_title(raw: &str, fallback_host: &str) -> String {
    let mut out = String::new();
    let mut prev_space = true;
    for ch in raw.chars() {
        if ch.is_control() {
            continue;
        }
        if ch.is_whitespace() {
            if !prev_space {
                out.push(' ');
                prev_space = true;
            }
        } else {
            out.push(ch);
            prev_space = false;
        }
        if out.chars().count() >= MAX_TAB_TITLE_LEN {
            break;
        }
    }
    let clean = out.trim().to_string();
    if clean.is_empty() {
        fallback_host.chars().take(MAX_TAB_TITLE_LEN).collect()
    } else {
        clean
    }
}

pub fn sanitize_browser_name(raw: &str) -> String {
    let clean: String = raw
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '-' | '_' | '.'))
        .take(MAX_BROWSER_NAME_LEN)
        .collect();
    let trimmed = clean.trim();
    if trimmed.is_empty() {
        "Browser".to_string()
    } else {
        trimmed.to_string()
    }
}

struct TabHandoffInner {
    enabled: bool,
    token: String,
    local_tab: Option<TabHandoffRecord>,
    remote_tab: Option<TabHandoffRecord>,
    last_forwarded: Option<(String, u64)>,
}

pub struct TabHandoffManager {
    inner: RwLock<TabHandoffInner>,
}

impl TabHandoffManager {
    pub fn new(enabled: bool, token: String) -> Self {
        let safe_tok = if is_valid_tab_handoff_token(&token) {
            token.trim().to_string()
        } else {
            generate_tab_handoff_token()
        };
        Self {
            inner: RwLock::new(TabHandoffInner {
                enabled,
                token: safe_tok,
                local_tab: None,
                remote_tab: None,
                last_forwarded: None,
            }),
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.inner.read().unwrap().enabled
    }

    pub fn token(&self) -> String {
        self.inner.read().unwrap().token.clone()
    }

    pub fn verify_token(&self, candidate: &str) -> bool {
        let guard = self.inner.read().unwrap();
        let trimmed = candidate.trim();
        !trimmed.is_empty() && safe_compare_str(trimmed, &guard.token)
    }

    pub fn set_enabled(&self, enabled: bool) {
        let mut guard = self.inner.write().unwrap();
        guard.enabled = enabled;
        if !enabled {
            guard.local_tab = None;
            guard.remote_tab = None;
            guard.last_forwarded = None;
        }
    }

    pub fn regenerate_token(&self) -> String {
        let next = generate_tab_handoff_token();
        let mut guard = self.inner.write().unwrap();
        guard.token = next.clone();
        next
    }

    /// Updates the local browser active tab reported by the PC MV3 extension.
    /// Returns `Some((record_opt, should_forward))` when accepted.
    pub fn update_local_tab(
        &self,
        self_id: &str,
        self_name: &str,
        payload: TabHandoffPayload,
    ) -> Result<(Option<TabHandoffRecord>, bool), &'static str> {
        let mut guard = self.inner.write().unwrap();
        if !guard.enabled {
            return Err("Browser Tab Handoff is disabled in Vela Settings");
        }
        let now = now_ms();
        if payload.cleared {
            let had_tab = guard.local_tab.take().is_some();
            guard.last_forwarded = None;
            return Ok((None, had_tab));
        }
        let Some((url, host)) = sanitize_tab_url(&payload.url) else {
            return Err("Only http:// and https:// URLs are supported");
        };
        let title = sanitize_tab_title(&payload.title, &host);
        let browser = sanitize_browser_name(&payload.browser);
        let sig = format!("{url}|{title}");
        let should_forward = match &guard.last_forwarded {
            Some((prev_sig, ts)) if prev_sig == &sig && now.saturating_sub(*ts) < LOCAL_TAB_DEDUPE_WINDOW_MS => {
                false
            }
            _ => true,
        };
        let record = TabHandoffRecord {
            from_id: self_id.to_string(),
            from_name: self_name.to_string(),
            url,
            title,
            host,
            browser,
            updated_at: now,
            expires_at: now.saturating_add(TAB_HANDOFF_TTL_MS),
        };
        guard.local_tab = Some(record.clone());
        if should_forward {
            guard.last_forwarded = Some((sig, now));
        }
        Ok((Some(record), should_forward))
    }

    /// Updates the remote peer active tab received over TLS `/continuity/tab`.
    /// Returns `Ok(changed)` where `changed` indicates whether UI state changed.
    pub fn update_remote_tab(
        &self,
        from_id: &str,
        from_name: &str,
        payload: TabHandoffPayload,
    ) -> Result<bool, &'static str> {
        let mut guard = self.inner.write().unwrap();
        if !guard.enabled {
            return Ok(false);
        }
        let now = now_ms();
        if payload.cleared {
            let removed = guard
                .remote_tab
                .as_ref()
                .map(|r| r.from_id == from_id)
                .unwrap_or(false);
            if removed {
                guard.remote_tab = None;
            }
            return Ok(removed);
        }
        let Some((url, host)) = sanitize_tab_url(&payload.url) else {
            return Err("Only http:// and https:// URLs are supported");
        };
        let title = sanitize_tab_title(&payload.title, &host);
        let browser = sanitize_browser_name(&payload.browser);
        let record = TabHandoffRecord {
            from_id: from_id.to_string(),
            from_name: from_name.to_string(),
            url,
            title,
            host,
            browser,
            updated_at: now,
            expires_at: now.saturating_add(TAB_HANDOFF_TTL_MS),
        };
        let unchanged = guard.remote_tab.as_ref().map(|r| {
            r.from_id == record.from_id
                && r.url == record.url
                && r.title == record.title
                && now < r.expires_at
        }).unwrap_or(false);
        guard.remote_tab = Some(record);
        Ok(!unchanged)
    }

    pub fn dismiss_remote_tab(&self) -> bool {
        let mut guard = self.inner.write().unwrap();
        guard.remote_tab.take().is_some()
    }

    pub fn active_remote_tab(&self) -> Option<TabHandoffRecord> {
        let guard = self.inner.read().unwrap();
        if !guard.enabled {
            return None;
        }
        let now = now_ms();
        guard
            .remote_tab
            .as_ref()
            .filter(|r| now < r.expires_at)
            .cloned()
    }

    pub fn active_local_tab(&self) -> Option<TabHandoffRecord> {
        let guard = self.inner.read().unwrap();
        if !guard.enabled {
            return None;
        }
        let now = now_ms();
        guard
            .local_tab
            .as_ref()
            .filter(|r| now < r.expires_at)
            .cloned()
    }

    pub fn snapshot(&self, http_port: u16) -> TabHandoffSnapshot {
        let guard = self.inner.read().unwrap();
        let now = now_ms();
        TabHandoffSnapshot {
            enabled: guard.enabled,
            token: guard.token.clone(),
            local_endpoint: format!("http://127.0.0.1:{http_port}/local/tab-handoff"),
            local_tab: if guard.enabled {
                guard.local_tab.as_ref().filter(|r| now < r.expires_at).cloned()
            } else {
                None
            },
            remote_tab: if guard.enabled {
                guard.remote_tab.as_ref().filter(|r| now < r.expires_at).cloned()
            } else {
                None
            },
        }
    }
}
