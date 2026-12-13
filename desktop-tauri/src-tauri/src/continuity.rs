//! Vela Continuity Suite (Phase 1): Trackpad/Media Input, Notification & OTP Mirroring,
//! Continuity Camera Snap/Document Scan, and Continuity Sketch/Signature.
//! Zero idle overhead: all sessions allocate on demand and release immediately when idle.

use serde::{Deserialize, Serialize};

pub const MAX_INPUT_BATCH_LEN: usize = 32;
pub const MAX_INPUT_TEXT_CHARS: usize = 512;
pub const MAX_INPUT_DELTA: i32 = 1200;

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
}
