use std::path::Path;
use std::sync::Arc;

use gtk4::gdk;
use gtk4::gio;
use gtk4::glib;
use gtk4::prelude::*;
use percent_encoding::{utf8_percent_encode, AsciiSet, CONTROLS};

use crate::sender;
use crate::state::AppEngine;

const URI_ENCODE_SET: &AsciiSet = &CONTROLS.add(b' ').add(b'#').add(b'?').add(b'%');

pub fn setup_clipboard_watcher(engine: Arc<AppEngine>, rt: tokio::runtime::Handle) {
    let Some(display) = gdk::Display::default() else {
        return;
    };
    let clipboard = display.clipboard();

    let eng = engine.clone();
    let rt_handle = rt.clone();
    clipboard.connect_changed(move |cb| {
        let formats = cb.formats();
        if formats.contain_mime_type("text/plain;charset=utf-8")
            || formats.contain_mime_type("text/plain")
            || formats.contains_type(glib::Type::STRING)
        {
            let eng2 = eng.clone();
            let rt2 = rt_handle.clone();
            cb.read_text_async(gio::Cancellable::NONE, move |res| {
                if let Ok(Some(gstr)) = res {
                    let text = gstr.to_string();
                    rt2.spawn(async move {
                        if let Some(_hash) = eng2.should_broadcast_clipboard_text(&text).await {
                            let peers = eng2.online_paired_devices().await;
                            for peer in peers {
                                let _ = sender::send_clipboard_text(&eng2, &peer, &text, true).await;
                            }
                        }
                    });
                }
            });
        } else if formats.contain_mime_type("image/png")
            || formats.contain_mime_type("image/jpeg")
        {
            let eng2 = eng.clone();
            let rt2 = rt_handle.clone();
            cb.read_texture_async(gio::Cancellable::NONE, move |res| {
                if let Ok(Some(tex)) = res {
                    let png_bytes = tex.save_to_png_bytes();
                    let raw = png_bytes.as_ref().to_vec();
                    rt2.spawn(async move {
                        if let Some(hash) = eng2.should_broadcast_clipboard_image(&raw).await {
                            let peers = eng2.online_paired_devices().await;
                            for peer in peers {
                                let _ = sender::send_clipboard_image(
                                    &eng2,
                                    &peer,
                                    raw.clone(),
                                    &hash,
                                )
                                .await;
                            }
                        }
                    });
                }
            });
        }
    });
}

pub fn set_clipboard_text(text: &str) {
    if let Some(display) = gdk::Display::default() {
        display.clipboard().set_text(text);
    }
}

pub fn set_clipboard_image_png(bytes: &[u8]) {
    let Some(display) = gdk::Display::default() else {
        return;
    };
    let gbytes = glib::Bytes::from(bytes);
    let provider = gdk::ContentProvider::for_bytes("image/png", &gbytes);
    let _ = display.clipboard().set_content(Some(&provider));
}

pub fn set_clipboard_files(paths: &[String]) {
    let Some(display) = gdk::Display::default() else {
        return;
    };
    let mut uris = Vec::new();
    for p in paths {
        let abs = std::fs::canonicalize(Path::new(p)).unwrap_or_else(|_| Path::new(p).to_path_buf());
        let encoded = utf8_percent_encode(&abs.to_string_lossy(), URI_ENCODE_SET).to_string();
        uris.push(format!("file://{encoded}"));
    }
    if uris.is_empty() {
        return;
    }
    let uri_list = format!("{}\r\n", uris.join("\r\n"));
    let gnome_list = format!("copy\n{}", uris.join("\n"));
    let p1 = gdk::ContentProvider::for_bytes(
        "text/uri-list",
        &glib::Bytes::from(uri_list.as_bytes()),
    );
    let p2 = gdk::ContentProvider::for_bytes(
        "x-special/gnome-copied-files",
        &glib::Bytes::from(gnome_list.as_bytes()),
    );
    let union = gdk::ContentProvider::new_union(&[p1, p2]);
    let _ = display.clipboard().set_content(Some(&union));
}
