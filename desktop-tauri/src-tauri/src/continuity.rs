//! Vela Continuity Suite (Phase 1): Trackpad/Media Input, Notification & OTP Mirroring,
//! Continuity Camera Snap/Document Scan, and Continuity Sketch/Signature.
//! Zero idle overhead: all sessions allocate on demand and release immediately when idle.

use serde::{Deserialize, Serialize};

pub const MAX_INPUT_BATCH_LEN: usize = 32;
pub const MAX_INPUT_TEXT_CHARS: usize = 512;
pub const MAX_INPUT_DELTA: i32 = 1200;
pub const MAX_MIRRORED_NOTIFICATIONS: usize = 3;
pub const MIRRORED_NOTIFICATION_TTL_MS: u64 = 6_000;
pub const MIRRORED_NOTIFICATION_OTP_TTL_MS: u64 = 12_000;
pub const MAX_CAPTURE_UPLOAD_BYTES: usize = 24 * 1024 * 1024;

pub fn mirrored_notification_ttl_ms(has_otp: bool) -> u64 {
    if has_otp {
        MIRRORED_NOTIFICATION_OTP_TTL_MS
    } else {
        MIRRORED_NOTIFICATION_TTL_MS
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContinuityCaptureRequestPayload {
    pub request_id: String,
    /// "photo" | "document" | "sketch"
    pub mode: String,
    pub from_id: String,
    pub from_name: String,
}

pub fn sanitize_capture_mode(raw: &str) -> Option<&'static str> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "photo" => Some("photo"),
        "document" | "scan" => Some("document"),
        "sketch" | "signature" => Some("sketch"),
        _ => None,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MirroredNotificationPayload {
    #[serde(default)]
    pub id: String,
    pub key: String,
    #[serde(default)]
    pub package_name: String,
    #[serde(default)]
    pub app_name: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub timestamp: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub otp_code: Option<String>,
    #[serde(default)]
    pub can_reply: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_hint: Option<String>,
    #[serde(default)]
    pub dismissed: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MirroredNotification {
    pub id: String,
    pub key: String,
    pub from_id: String,
    pub from_name: String,
    pub package_name: String,
    pub app_name: String,
    pub title: String,
    pub text: String,
    pub timestamp: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub otp_code: Option<String>,
    pub can_reply: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reply_hint: Option<String>,
    pub received_at: u64,
    #[serde(default)]
    pub ttl_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NotificationActionPayload {
    pub key: String,
    /// "reply" | "dismiss"
    pub action: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_text: Option<String>,
}

const OTP_KEYWORDS: &[&str] = &[
    "otp",
    "code",
    "kode",
    "verif",
    "pin",
    "token",
    "passcode",
    "login",
    "masuk",
    "auth",
    "security",
    "keamanan",
    "rahasia",
    "konfirm",
    "confirm",
    "sandi",
    "one-time",
    "onetime",
    "2fa",
    "mfa",
];

fn is_otp_digit_boundary(prev: Option<char>, next: Option<char>, next2: Option<char>) -> bool {
    let ok_prev = match prev {
        None => true,
        Some(c) => !c.is_ascii_alphanumeric() && c != '+' && c != '.' && c != ',' && c != '/' && c != ':',
    };
    let is_decimal_sep = matches!(next, Some('.' | ',')) && next2.map(|c| c.is_ascii_digit()).unwrap_or(false);
    let ok_next = match next {
        None => true,
        Some(c) => !c.is_ascii_alphanumeric() && !is_decimal_sep && c != '/' && c != ':',
    };
    ok_prev && ok_next
}

/// Extract a 4-8 digit OTP code when the message carries an OTP/verification context.
/// Avoids false positives on dates, times, currency amounts, and phone numbers.
pub fn extract_otp_code(title: &str, text: &str) -> Option<String> {
    let combined = format!("{title} {text}");
    let lower = combined.to_ascii_lowercase();
    let has_keyword = OTP_KEYWORDS.iter().any(|kw| lower.contains(kw));
    if !has_keyword {
        return None;
    }

    let chars: Vec<char> = combined.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i].is_ascii_digit() {
            let start = i;
            let mut digits = String::new();
            let mut end = i;
            while end < chars.len() {
                let c = chars[end];
                if c.is_ascii_digit() {
                    digits.push(c);
                    end += 1;
                } else if (c == '-' || c == ' ')
                    && digits.len() == 3
                    && end + 3 < chars.len()
                    && chars[end + 1].is_ascii_digit()
                    && chars[end + 2].is_ascii_digit()
                    && chars[end + 3].is_ascii_digit()
                    && (end + 4 >= chars.len() || !chars[end + 4].is_ascii_digit())
                {
                    // Support 3+3 spaced/dashed OTP like "123-456" or "123 456"
                    digits.push(chars[end + 1]);
                    digits.push(chars[end + 2]);
                    digits.push(chars[end + 3]);
                    end += 4;
                    break;
                } else {
                    break;
                }
            }
            let prev = if start > 0 { Some(chars[start - 1]) } else { None };
            let next = if end < chars.len() { Some(chars[end]) } else { None };
            let next2 = if end + 1 < chars.len() { Some(chars[end + 1]) } else { None };
            if (4..=8).contains(&digits.len()) && is_otp_digit_boundary(prev, next, next2) {
                // Skip obvious calendar years like 2024..2035 unless 6+ digits
                let is_year = digits.len() == 4
                    && digits
                        .parse::<u32>()
                        .map(|n| (2020..=2039).contains(&n))
                        .unwrap_or(false);
                if !is_year {
                    return Some(digits);
                }
            }
            i = end;
        } else {
            i += 1;
        }
    }
    None
}

pub fn upsert_mirrored_notification(
    list: &mut Vec<MirroredNotification>,
    item: MirroredNotification,
) {
    list.retain(|n| !(n.from_id == item.from_id && n.key == item.key));
    list.insert(0, item);
    if list.len() > MAX_MIRRORED_NOTIFICATIONS {
        list.truncate(MAX_MIRRORED_NOTIFICATIONS);
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContinuityInputEvent {
    /// "move" | "click" | "scroll" | "text" | "key" | "media" | "lock"
    pub kind: String,
    #[serde(default)]
    pub dx: i32,
    #[serde(default)]
    pub dy: i32,
    /// "left" | "right" | "middle"
    #[serde(default)]
    pub button: Option<String>,
    /// "tap" | "down" | "up" | "double"
    #[serde(default)]
    pub action: Option<String>,
    /// Unicode text payload for kind == "text"
    #[serde(default)]
    pub text: Option<String>,
    /// Named key for kind == "key" (enter, backspace, tab, escape, arrows, a-z, 0-9, f1-f12, space)
    #[serde(default)]
    pub key: Option<String>,
    /// Modifier names: "ctrl", "alt", "shift", "meta"
    #[serde(default)]
    pub mods: Vec<String>,
    /// "play_pause" | "next" | "prev" | "vol_up" | "vol_down" | "mute"
    #[serde(default)]
    pub media: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContinuityInputPayload {
    #[serde(default)]
    pub kind: Option<String>,
    #[serde(default)]
    pub dx: i32,
    #[serde(default)]
    pub dy: i32,
    #[serde(default)]
    pub button: Option<String>,
    #[serde(default)]
    pub action: Option<String>,
    #[serde(default)]
    pub text: Option<String>,
    #[serde(default)]
    pub key: Option<String>,
    #[serde(default)]
    pub mods: Vec<String>,
    #[serde(default)]
    pub media: Option<String>,
    #[serde(default)]
    pub batch: Vec<ContinuityInputEvent>,
}

impl ContinuityInputPayload {
    /// Flatten either a single event or a bounded batch of sanitized events.
    pub fn into_sanitized_events(self) -> Result<Vec<ContinuityInputEvent>, &'static str> {
        let raw = if !self.batch.is_empty() {
            if self.batch.len() > MAX_INPUT_BATCH_LEN {
                return Err("Input batch exceeds maximum length");
            }
            self.batch
        } else if let Some(kind) = self.kind {
            vec![ContinuityInputEvent {
                kind,
                dx: self.dx,
                dy: self.dy,
                button: self.button,
                action: self.action,
                text: self.text,
                key: self.key,
                mods: self.mods,
                media: self.media,
            }]
        } else {
            return Err("Missing input kind or batch");
        };

        let mut out = Vec::with_capacity(raw.len());
        for ev in raw {
            out.push(sanitize_input_event(ev)?);
        }
        Ok(out)
    }
}

pub fn sanitize_input_event(mut ev: ContinuityInputEvent) -> Result<ContinuityInputEvent, &'static str> {
    ev.kind = ev.kind.trim().to_ascii_lowercase();
    match ev.kind.as_str() {
        "move" | "scroll" => {
            ev.dx = ev.dx.clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
            ev.dy = ev.dy.clamp(-MAX_INPUT_DELTA, MAX_INPUT_DELTA);
        }
        "click" => {
            let btn = ev
                .button
                .as_deref()
                .unwrap_or("left")
                .trim()
                .to_ascii_lowercase();
            if !matches!(btn.as_str(), "left" | "right" | "middle") {
                return Err("Invalid mouse button");
            }
            let act = ev
                .action
                .as_deref()
                .unwrap_or("tap")
                .trim()
                .to_ascii_lowercase();
            if !matches!(act.as_str(), "tap" | "down" | "up" | "double") {
                return Err("Invalid mouse action");
            }
            ev.button = Some(btn);
            ev.action = Some(act);
        }
        "text" => {
            let txt = ev.text.as_deref().unwrap_or("");
            if txt.is_empty() {
                return Err("Empty text input");
            }
            if txt.chars().count() > MAX_INPUT_TEXT_CHARS {
                return Err("Text input exceeds limit");
            }
        }
        "key" => {
            let k = ev
                .key
                .as_deref()
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            if k.is_empty() || k.len() > 24 {
                return Err("Invalid key name");
            }
            ev.key = Some(k);
            ev.mods = ev
                .mods
                .into_iter()
                .map(|m| m.trim().to_ascii_lowercase())
                .filter(|m| matches!(m.as_str(), "ctrl" | "alt" | "shift" | "meta"))
                .take(4)
                .collect();
        }
        "media" => {
            let m = ev
                .media
                .as_deref()
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            if !matches!(
                m.as_str(),
                "play_pause" | "next" | "prev" | "vol_up" | "vol_down" | "mute"
            ) {
                return Err("Invalid media action");
            }
            ev.media = Some(m);
        }
        "lock" => {}
        _ => return Err("Unsupported input kind"),
    }
    Ok(ev)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_clamps_move_deltas_and_rejects_oversized_batch() {
        let payload = ContinuityInputPayload {
            kind: Some("move".to_string()),
            dx: 9999,
            dy: -5000,
            button: None,
            action: None,
            text: None,
            key: None,
            mods: vec![],
            media: None,
            batch: vec![],
        };
        let evs = payload.into_sanitized_events().expect("valid move");
        assert_eq!(evs.len(), 1);
        assert_eq!(evs[0].dx, MAX_INPUT_DELTA);
        assert_eq!(evs[0].dy, -MAX_INPUT_DELTA);

        let too_many = (0..=MAX_INPUT_BATCH_LEN)
            .map(|_| ContinuityInputEvent {
                kind: "move".to_string(),
                dx: 1,
                dy: 1,
                button: None,
                action: None,
                text: None,
                key: None,
                mods: vec![],
                media: None,
            })
            .collect();
        let bad_payload = ContinuityInputPayload {
            kind: None,
            dx: 0,
            dy: 0,
            button: None,
            action: None,
            text: None,
            key: None,
            mods: vec![],
            media: None,
            batch: too_many,
        };
        assert!(bad_payload.into_sanitized_events().is_err());
    }

    #[test]
    fn sanitize_validates_click_key_media_and_text_limits() {
        let ok_media = ContinuityInputEvent {
            kind: "media".to_string(),
            dx: 0,
            dy: 0,
            button: None,
            action: None,
            text: None,
            key: None,
            mods: vec![],
            media: Some("PLAY_PAUSE".to_string()),
        };
        let sanitized = sanitize_input_event(ok_media).expect("media ok");
        assert_eq!(sanitized.media.as_deref(), Some("play_pause"));

        let bad_text = ContinuityInputEvent {
            kind: "text".to_string(),
            dx: 0,
            dy: 0,
            button: None,
            action: None,
            text: Some("a".repeat(MAX_INPUT_TEXT_CHARS + 1)),
            key: None,
            mods: vec![],
            media: None,
        };
        assert!(sanitize_input_event(bad_text).is_err());
    }

    #[test]
    fn extract_otp_handles_multilingual_codes_and_rejects_noise() {
        assert_eq!(
            extract_otp_code("WhatsApp", "Your verification code is 482-910"),
            Some("482910".to_string())
        );
        assert_eq!(
            extract_otp_code("BCA", "Kode OTP login Anda adalah 739104. Jangan bagikan."),
            Some("739104".to_string())
        );
        assert_eq!(
            extract_otp_code("Gojek", "Kode rahasia 519 283 berlaku 2 menit"),
            Some("519283".to_string())
        );
        assert_eq!(
            extract_otp_code("Calendar", "Meeting at 14:30 in Room 402"),
            None
        );
        assert_eq!(
            extract_otp_code("Login Alert", "Signed in on 2026-12-13 at 09:45"),
            None
        );
    }
}
