use std::cell::RefCell;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::{Arc, Mutex};

use gtk4::gdk;
use gtk4::gio;
use gtk4::glib;
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;
use tokio::sync::watch;

use crate::clipboard;
use crate::portal_render::{render_portal_cairo, PortalAnim, PortalVisualState};
use crate::portal_wayland::{self, PortalCommand};
use crate::protocol::{DeviceKind, PairDirection, PeerRoute, TransferKind};
use crate::sender;
use crate::state::{AppEngine, UiEvent, UiSnapshot};
use crate::tray::TrayStatus;

#[derive(Clone)]
struct UiRefs {
    window: adw::ApplicationWindow,
    subtitle_label: gtk4::Label,
    status_dot: gtk4::Label,
    notice_box: gtk4::Box,
    notice_label: gtk4::Label,
    pair_box: gtk4::Box,
    transfer_box: gtk4::Box,
    devices_box: gtk4::Box,
    devices_count: gtk4::Label,
    drop_title: gtk4::Label,
    history_box: gtk4::Box,
    history_count: gtk4::Label,
    sw_clipboard: gtk4::Switch,
    sw_auto_open: gtk4::Switch,
    sw_sort_cat: gtk4::Switch,
    sw_autostart: gtk4::Switch,
    is_dark: Rc<RefCell<bool>>,
    syncing_switches: Rc<RefCell<bool>>,
}

fn load_brand_pixbuf() -> Option<gtk4::gdk_pixbuf::Pixbuf> {
    let bytes = include_bytes!("../../assets/png/vela-icon-64.png");
    let stream = gio::MemoryInputStream::from_bytes(&glib::Bytes::from_static(bytes));
    gtk4::gdk_pixbuf::Pixbuf::from_stream_at_scale(&stream, 32, 32, true, gio::Cancellable::NONE)
        .ok()
}

fn format_bytes(bytes: u64) -> String {
    if bytes < 1024 {
        format!("{bytes} B")
    } else if bytes < 1024 * 1024 {
        format!("{:.1} KB", bytes as f64 / 1024.0)
    } else if bytes < 1024 * 1024 * 1024 {
        format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0))
    } else {
        format!("{:.2} GB", bytes as f64 / (1024.0 * 1024.0 * 1024.0))
    }
}

pub fn build_ui(
    app: &adw::Application,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    ui_rx: async_channel::Receiver<UiEvent>,
    tray_status: Arc<Mutex<TrayStatus>>,
    tray_handle: Option<ksni::Handle<crate::tray::VelaTray>>,
    start_hidden: bool,
) {
    load_css();

    let wayland_portal_tx =
        portal_wayland::spawn_wayland_portal(engine.clone(), rt.clone(), engine.ui_sender());
    let has_layer_shell = wayland_portal_tx.is_some();

    let window = adw::ApplicationWindow::builder()
        .application(app)
        .title("Vela")
        .default_width(396)
        .default_height(640)
        .resizable(false)
        .build();
    window.set_size_request(396, 640);
    window.add_css_class("vela-window");

    let initial_dark = adw::StyleManager::default().is_dark();
    let is_dark = Rc::new(RefCell::new(initial_dark));
    apply_theme_class(&window, initial_dark);

    let root_box = gtk4::Box::new(gtk4::Orientation::Vertical, 0);

    let handle = gtk4::WindowHandle::new();
    let header_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    header_box.add_css_class("vela-header");

    let brand_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
    brand_box.set_hexpand(true);

    if let Some(pb) = load_brand_pixbuf() {
        let tex = gdk::Texture::for_pixbuf(&pb);
        let img = gtk4::Image::from_paintable(Some(&tex));
        img.set_pixel_size(32);
        img.add_css_class("vela-brand-mark");
        brand_box.append(&img);
    }

    let brand_copy = gtk4::Box::new(gtk4::Orientation::Vertical, 1);
    brand_copy.set_valign(gtk4::Align::Center);
    let title_lbl = gtk4::Label::new(Some("Vela"));
    title_lbl.set_halign(gtk4::Align::Start);
    title_lbl.add_css_class("vela-title");

    let sub_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 5);
    let status_dot = gtk4::Label::new(Some("●"));
    status_dot.add_css_class("pop-dot-live");
    let subtitle_label = gtk4::Label::new(Some("Starting…"));
    subtitle_label.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    subtitle_label.add_css_class("vela-subtitle");
    sub_row.append(&status_dot);
    sub_row.append(&subtitle_label);

    brand_copy.append(&title_lbl);
    brand_copy.append(&sub_row);
    brand_box.append(&brand_copy);
    header_box.append(&brand_box);

    let hdr_actions = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
    hdr_actions.set_valign(gtk4::Align::Center);

    let btn_scan = make_header_icon_btn("view-refresh-symbolic", "Scan local network");
    {
        let eng = engine.clone();
        let rt = rt.clone();
        btn_scan.connect_clicked(move |_| {
            let eng = eng.clone();
            rt.spawn(async move { eng.trigger_scan().await });
        });
    }

    let btn_folder = make_header_icon_btn("folder-open-symbolic", "Open Downloads folder");
    {
        let eng = engine.clone();
        let rt = rt.clone();
        btn_folder.connect_clicked(move |_| {
            let eng = eng.clone();
            rt.spawn(async move {
                let (dir, _) = eng.storage_prefs().await;
                sender::open_path_detached(std::path::Path::new(&dir));
            });
        });
    }

    let btn_portal = make_header_icon_btn("go-up-symbolic", "Open Celestial Portal (Ctrl+Shift+B)");

    let btn_theme = make_header_icon_btn("weather-clear-night-symbolic", "Switch Dark / Light");
    {
        let eng = engine.clone();
        let rt = rt.clone();
        let win = window.clone();
        let is_dark_c = is_dark.clone();
        btn_theme.connect_clicked(move |_| {
            let next_dark = !*is_dark_c.borrow();
            *is_dark_c.borrow_mut() = next_dark;
            apply_theme_class(&win, next_dark);
            let eng = eng.clone();
            rt.spawn(async move { eng.set_bool_setting("dark_theme", next_dark).await });
        });
    }

    let btn_hide = make_header_icon_btn("window-close-symbolic", "Hide to tray");
    {
        let win = window.clone();
        btn_hide.connect_clicked(move |_| win.set_visible(false));
    }

    let btn_quit = make_header_icon_btn("system-shutdown-symbolic", "Quit Vela");
    {
        let app_ref = app.clone();
        btn_quit.connect_clicked(move |_| app_ref.quit());
    }

    hdr_actions.append(&btn_scan);
    hdr_actions.append(&btn_folder);
    hdr_actions.append(&btn_portal);
    hdr_actions.append(&btn_theme);
    hdr_actions.append(&btn_hide);
    hdr_actions.append(&btn_quit);
    header_box.append(&hdr_actions);

    handle.set_child(Some(&header_box));
    root_box.append(&handle);

    let scrolled = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vexpand(true)
        .build();
    let content = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(10)
        .margin_top(10)
        .margin_bottom(14)
        .margin_start(12)
        .margin_end(12)
        .valign(gtk4::Align::Start)
        .build();
    let clamp = adw::Clamp::builder()
        .maximum_size(404)
        .tightening_threshold(396)
        .child(&content)
        .build();
    scrolled.set_child(Some(&clamp));
    root_box.append(&scrolled);

    let notice_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    notice_box.add_css_class("pop-notice");
    notice_box.set_visible(false);
    let notice_label = gtk4::Label::new(None);
    notice_label.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    notice_box.append(&notice_label);
    content.append(&notice_box);

    let pair_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    pair_box.add_css_class("pop-pair-banner");
    pair_box.set_visible(false);
    content.append(&pair_box);

    let transfer_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    transfer_box.add_css_class("pop-device-card");
    transfer_box.set_visible(false);
    content.append(&transfer_box);

    let dev_hdr_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let dev_hdr = gtk4::Label::new(Some("DEVICES"));
    dev_hdr.set_halign(gtk4::Align::Start);
    dev_hdr.set_hexpand(true);
    dev_hdr.add_css_class("pop-section-label");
    let devices_count = gtk4::Label::new(Some("0"));
    devices_count.add_css_class("pop-count");
    dev_hdr_row.append(&dev_hdr);
    dev_hdr_row.append(&devices_count);
    content.append(&dev_hdr_row);

    let devices_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    content.append(&devices_box);

    let drop_zone = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    drop_zone.add_css_class("pop-dropzone");
    let drop_copy = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    drop_copy.set_hexpand(true);
    let drop_title = gtk4::Label::new(Some("Drop files here"));
    drop_title.set_halign(gtk4::Align::Start);
    drop_title.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    drop_title.add_css_class("pop-device-name");
    let drop_sub = gtk4::Label::new(Some("Or drag to top edge of screen"));
    drop_sub.set_halign(gtk4::Align::Start);
    drop_sub.add_css_class("pop-setting-sub");
    drop_copy.append(&drop_title);
    drop_copy.append(&drop_sub);

    let btn_pick_files = gtk4::Button::with_label("Pick Files");
    btn_pick_files.set_valign(gtk4::Align::Center);
    btn_pick_files.add_css_class("pop-btn-pearl");
    let btn_send_clip = gtk4::Button::with_label("Clip");
    btn_send_clip.set_valign(gtk4::Align::Center);
    btn_send_clip.set_tooltip_text(Some("Send clipboard text to active target"));
    btn_send_clip.add_css_class("pop-btn-quiet");

    drop_zone.append(&drop_copy);
    drop_zone.append(&btn_send_clip);
    drop_zone.append(&btn_pick_files);
    content.append(&drop_zone);

    let ip_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let ip_entry = gtk4::Entry::builder()
        .placeholder_text("Pair via IP / Tailscale (100.x.y.z)")
        .hexpand(true)
        .build();
    ip_entry.add_css_class("pop-ip-entry");
    let btn_pair_ip = gtk4::Button::with_label("Pair");
    btn_pair_ip.set_valign(gtk4::Align::Center);
    btn_pair_ip.add_css_class("pop-btn-pearl");
    {
        let eng = engine.clone();
        let rt = rt.clone();
        let entry = ip_entry.clone();
        let trigger = move || {
            let text = entry.text().to_string();
            if text.trim().is_empty() {
                return;
            }
            let eng = eng.clone();
            let entry_c = entry.clone();
            rt.spawn(async move {
                match sender::pair_by_ip(&eng, &text).await {
                    Ok(msg) => eng.flash_notice(&msg).await,
                    Err(e) => eng.flash_notice(&e).await,
                }
            });
            entry_c.set_text("");
        };
        let t1 = trigger.clone();
        btn_pair_ip.connect_clicked(move |_| t1());
        ip_entry.connect_activate(move |_| trigger());
    }
    ip_row.append(&ip_entry);
    ip_row.append(&btn_pair_ip);
    content.append(&ip_row);

    let set_hdr = gtk4::Label::new(Some("PREFERENCES"));
    set_hdr.set_halign(gtk4::Align::Start);
    set_hdr.add_css_class("pop-section-label");
    content.append(&set_hdr);

    let settings_card = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
    settings_card.add_css_class("pop-settings-card");

    let (r1, sw_clipboard) = build_setting_row("Auto Clipboard Sync", "2-way text & image sync", false);
    let (r2, sw_auto_open) =
        build_setting_row("Auto-Open Saved Folder", "Reveal received files automatically", false);
    let (r3, sw_sort_cat) =
        build_setting_row("Auto-Sort by Category", "Images, Videos, Audio, Docs, Archives", false);
    let (r4, sw_autostart) = build_setting_row(
        "Start on Login",
        if has_layer_shell {
            "Top-edge Portal: Wayland Layer-Shell active"
        } else {
            "Launch quietly in system tray"
        },
        true,
    );

    settings_card.append(&r1);
    settings_card.append(&r2);
    settings_card.append(&r3);
    settings_card.append(&r4);
    content.append(&settings_card);

    let hist_hdr_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let hist_hdr = gtk4::Label::new(Some("ACTIVITY HISTORY"));
    hist_hdr.set_halign(gtk4::Align::Start);
    hist_hdr.set_hexpand(true);
    hist_hdr.add_css_class("pop-section-label");
    let history_count = gtk4::Label::new(Some("0"));
    history_count.add_css_class("pop-count");
    hist_hdr_row.append(&hist_hdr);
    hist_hdr_row.append(&history_count);
    content.append(&hist_hdr_row);

    let history_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    content.append(&history_box);

    window.set_content(Some(&root_box));

    let syncing_switches = Rc::new(RefCell::new(false));
    wire_switch(&sw_clipboard, "auto_clipboard_sync", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_auto_open, "auto_open_received", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_sort_cat, "sort_by_category", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_autostart, "start_on_login", engine.clone(), rt.clone(), syncing_switches.clone());

    let drop_target = gtk4::DropTarget::new(gdk::FileList::static_type(), gdk::DragAction::COPY);
    {
        let dz = drop_zone.clone();
        drop_target.connect_enter(move |_, _, _| {
            dz.add_css_class("is-drag-hover");
            gdk::DragAction::COPY
        });
    }
    {
        let dz = drop_zone.clone();
        drop_target.connect_leave(move |_| dz.remove_css_class("is-drag-hover"));
    }
    {
        let dz = drop_zone.clone();
        let eng = engine.clone();
        let rt = rt.clone();
        drop_target.connect_drop(move |_, val, _, _| {
            dz.remove_css_class("is-drag-hover");
            if let Ok(file_list) = val.get::<gdk::FileList>() {
                let paths: Vec<PathBuf> = file_list
                    .files()
                    .into_iter()
                    .filter_map(|f| f.path())
                    .collect();
                if !paths.is_empty() {
                    dispatch_send_files(eng.clone(), rt.clone(), None, paths);
                    return true;
                }
            }
            false
        });
    }
    drop_zone.add_controller(drop_target);

    {
        let win = window.clone();
        let eng = engine.clone();
        let rt = rt.clone();
        btn_pick_files.connect_clicked(move |_| {
            let dialog = gtk4::FileDialog::builder()
                .title("Send Files via Vela")
                .modal(true)
                .build();
            let eng2 = eng.clone();
            let rt2 = rt.clone();
            dialog.open_multiple(Some(&win), gio::Cancellable::NONE, move |res| {
                if let Ok(list) = res {
                    let mut paths = Vec::new();
                    for i in 0..list.n_items() {
                        if let Some(obj) = list.item(i) {
                            if let Ok(f) = obj.downcast::<gio::File>() {
                                if let Some(p) = f.path() {
                                    paths.push(p);
                                }
                            }
                        }
                    }
                    if !paths.is_empty() {
                        dispatch_send_files(eng2.clone(), rt2.clone(), None, paths);
                    }
                }
            });
        });
    }

    {
        let eng = engine.clone();
        let rt = rt.clone();
        btn_send_clip.connect_clicked(move |_| {
            if let Some(display) = gdk::Display::default() {
                let eng2 = eng.clone();
                let rt2 = rt.clone();
                display.clipboard().read_text_async(gio::Cancellable::NONE, move |res| {
                    if let Ok(Some(gstr)) = res {
                        let text = gstr.to_string();
                        rt2.spawn(async move {
                            match eng2.active_target_device().await {
                                Some(target) => {
                                    if let Err(e) =
                                        sender::send_clipboard_text(&eng2, &target, &text, false).await
                                    {
                                        eng2.flash_notice(&e).await;
                                    } else {
                                        eng2.flash_notice(&format!("Clipboard sent to {}", target.name))
                                            .await;
                                    }
                                }
                                None => eng2.flash_notice("Pair with a device first").await,
                            }
                        });
                    } else {
                        let eng3 = eng2.clone();
                        rt2.spawn(async move { eng3.flash_notice("Clipboard is empty").await });
                    }
                });
            }
        });
    }

    let fallback_portal =
        build_fallback_portal_window(app, engine.clone(), rt.clone(), is_dark.clone());

    let portal_tx_btn = wayland_portal_tx.clone();
    let fb_btn = fallback_portal.clone();
    btn_portal.connect_clicked(move |_| {
        if let Some(ref tx) = portal_tx_btn {
            let _ = tx.send(PortalCommand::ToggleManualPortal);
        } else if fb_btn.is_visible() {
            fb_btn.set_visible(false);
        } else {
            fb_btn.set_visible(true);
            fb_btn.present();
        }
    });

    window.connect_close_request(|win| {
        win.set_visible(false);
        glib::Propagation::Stop
    });

    clipboard::setup_clipboard_watcher(engine.clone(), rt.clone());

    let refs = UiRefs {
        window: window.clone(),
        subtitle_label,
        status_dot,
        notice_box,
        notice_label,
        pair_box,
        transfer_box,
        devices_box,
        devices_count,
        drop_title,
        history_box,
        history_count,
        sw_clipboard,
        sw_auto_open,
        sw_sort_cat,
        sw_autostart,
        is_dark,
        syncing_switches,
    };

    let app_ref = app.clone();
    let eng_pump = engine.clone();
    let rt_pump = rt.clone();
    let portal_tx_pump = wayland_portal_tx.clone();
    let fb_pump = fallback_portal.clone();
    glib::spawn_future_local(async move {
        while let Ok(ev) = ui_rx.recv().await {
            match ev {
                UiEvent::StateUpdated(snap) => {
                    if let Some(dark) = snap.dark_theme {
                        *refs.is_dark.borrow_mut() = dark;
                        apply_theme_class(&refs.window, dark);
                    }
                    {
                        let mut st = tray_status.lock().unwrap();
                        st.paired_online = snap.paired_online_count;
                        st.auto_clipboard_sync = snap.auto_clipboard_sync;
                        st.sort_by_category = snap.sort_by_category;
                        st.start_on_login = snap.start_on_login;
                        st.drop_dir = snap.drop_dir.clone();
                    }
                    if let Some(ref h) = tray_handle {
                        h.update(|_| {});
                    }
                    if let Some(ref tx) = portal_tx_pump {
                        let _ = tx.send(PortalCommand::UpdateSnapshot(snap.clone()));
                    }
                    render_snapshot(&refs, &snap, eng_pump.clone(), rt_pump.clone());
                }
                UiEvent::SetClipboardText(t) => clipboard::set_clipboard_text(&t),
                UiEvent::SetClipboardImagePng(b) => clipboard::set_clipboard_image_png(&b),
                UiEvent::SetClipboardFiles(p) => clipboard::set_clipboard_files(&p),
                UiEvent::TogglePortal => {
                    if let Some(ref tx) = portal_tx_pump {
                        let _ = tx.send(PortalCommand::ToggleManualPortal);
                    } else if fb_pump.is_visible() {
                        fb_pump.set_visible(false);
                    } else {
                        fb_pump.set_visible(true);
                        fb_pump.present();
                    }
                }
                UiEvent::BeamTriggered {
                    label,
                    ext,
                    count,
                    path,
                } => {
                    if let Some(ref tx) = portal_tx_pump {
                        let _ = tx.send(PortalCommand::StartGenieBeam {
                            label,
                            ext,
                            count,
                            path,
                            start_x: 0.5,
                            start_y: 152.0,
                        });
                    }
                }
                UiEvent::ShowWindow => {
                    refs.window.set_visible(true);
                    refs.window.present();
                }
                UiEvent::ToggleWindow => {
                    if refs.window.is_visible() {
                        refs.window.set_visible(false);
                    } else {
                        refs.window.set_visible(true);
                        refs.window.present();
                    }
                }
                UiEvent::QuitApp => {
                    if let Some(ref tx) = portal_tx_pump {
                        let _ = tx.send(PortalCommand::Shutdown);
                    }
                    app_ref.quit();
                }
            }
        }
    });

    {
        let eng = engine.clone();
        rt.spawn(async move { eng.emit_snapshot().await });
    }

    if !start_hidden {
        window.present();
    }
}

fn build_fallback_portal_window(
    app: &adw::Application,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    is_dark: Rc<RefCell<bool>>,
) -> gtk4::Window {
    let win = gtk4::Window::builder()
        .application(app)
        .title("Vela Portal")
        .default_width(580)
        .default_height(200)
        .decorated(false)
        .resizable(false)
        .build();
    win.add_css_class("vela-fallback-portal");

    let area = gtk4::DrawingArea::new();
    area.set_content_width(580);
    area.set_content_height(200);
    let armed = Rc::new(RefCell::new(false));
    let open_since = Rc::new(RefCell::new(std::time::Instant::now()));
    {
        let armed_c = armed.clone();
        let dark_c = is_dark.clone();
        let since_c = open_since.clone();
        area.set_draw_func(move |_, cr, w, h| {
            let elapsed = since_c.borrow().elapsed().as_secs_f64();
            let anim = PortalAnim {
                time: elapsed,
                open: (elapsed / 0.24).clamp(0.0, 1.0),
                opening: true,
                pull: if *armed_c.borrow() { 0.85 } else { 0.2 },
                ingest: 0.0,
                pointer_x: 0.5,
                genie_in: 0.0,
                genie_out: 0.0,
                capsule_hidden: false,
            };
            let st = PortalVisualState::DragPortal {
                target_name: String::new(),
                armed: *armed_c.borrow(),
                dark: *dark_c.borrow(),
            };
            render_portal_cairo(cr, w as f64, h as f64, &st, &anim, None, None);
        });
    }
    {
        let win_c = win.clone();
        let since_c = open_since.clone();
        win.connect_show(move |_| {
            *since_c.borrow_mut() = std::time::Instant::now();
        });
        area.add_tick_callback(move |a, _| {
            if win_c.is_visible() {
                a.queue_draw();
            }
            glib::ControlFlow::Continue
        });
    }

    let dt = gtk4::DropTarget::new(gdk::FileList::static_type(), gdk::DragAction::COPY);
    {
        let armed_c = armed.clone();
        let area_c = area.clone();
        dt.connect_enter(move |_, _, _| {
            *armed_c.borrow_mut() = true;
            area_c.queue_draw();
            gdk::DragAction::COPY
        });
    }
    {
        let armed_c = armed.clone();
        let area_c = area.clone();
        dt.connect_leave(move |_| {
            *armed_c.borrow_mut() = false;
            area_c.queue_draw();
        });
    }
    {
        let armed_c = armed.clone();
        let area_c = area.clone();
        let win_c = win.clone();
        dt.connect_drop(move |_, val, _, _| {
            *armed_c.borrow_mut() = false;
            area_c.queue_draw();
            win_c.set_visible(false);
            if let Ok(file_list) = val.get::<gdk::FileList>() {
                let paths: Vec<PathBuf> = file_list
                    .files()
                    .into_iter()
                    .filter_map(|f| f.path())
                    .collect();
                if !paths.is_empty() {
                    dispatch_send_files(engine.clone(), rt.clone(), None, paths);
                    return true;
                }
            }
            false
        });
    }
    area.add_controller(dt);

    let key_ctl = gtk4::EventControllerKey::new();
    {
        let win_c = win.clone();
        key_ctl.connect_key_pressed(move |_, key, _, _| {
            if key == gdk::Key::Escape {
                win_c.set_visible(false);
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
    }
    win.add_controller(key_ctl);
    win.set_child(Some(&area));
    win
}

fn apply_theme_class(window: &adw::ApplicationWindow, dark: bool) {
    if dark {
        window.remove_css_class("vela-light");
        window.add_css_class("vela-dark");
    } else {
        window.remove_css_class("vela-dark");
        window.add_css_class("vela-light");
    }
}

fn make_header_icon_btn(icon_name: &str, tooltip: &str) -> gtk4::Button {
    let btn = gtk4::Button::from_icon_name(icon_name);
    btn.set_tooltip_text(Some(tooltip));
    btn.set_valign(gtk4::Align::Center);
    btn.set_vexpand(false);
    btn.add_css_class("pop-icon-btn");
    btn
}

fn load_css() {
    let provider = gtk4::CssProvider::new();
    provider.load_from_string(include_str!("style.css"));
    if let Some(display) = gdk::Display::default() {
        gtk4::style_context_add_provider_for_display(
            &display,
            &provider,
            gtk4::STYLE_PROVIDER_PRIORITY_APPLICATION,
        );
    }
}

fn build_setting_row(title: &str, subtitle: &str, is_last: bool) -> (gtk4::Box, gtk4::Switch) {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    row.add_css_class("pop-setting-row");
    if is_last {
        row.add_css_class("is-last");
    }

    let copy = gtk4::Box::new(gtk4::Orientation::Vertical, 1);
    copy.set_hexpand(true);
    copy.set_valign(gtk4::Align::Center);
    let t = gtk4::Label::new(Some(title));
    t.set_halign(gtk4::Align::Start);
    t.add_css_class("pop-setting-title");
    let s = gtk4::Label::new(Some(subtitle));
    s.set_halign(gtk4::Align::Start);
    s.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    s.add_css_class("pop-setting-sub");
    copy.append(&t);
    copy.append(&s);

    let sw = gtk4::Switch::builder()
        .valign(gtk4::Align::Center)
        .build();
    row.append(&copy);
    row.append(&sw);
    (row, sw)
}

fn wire_switch(
    sw: &gtk4::Switch,
    key: &'static str,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    syncing: Rc<RefCell<bool>>,
) {
    sw.connect_state_set(move |_, active| {
        if *syncing.borrow() {
            return glib::Propagation::Proceed;
        }
        let eng = engine.clone();
        rt.spawn(async move { eng.set_bool_setting(key, active).await });
        glib::Propagation::Proceed
    });
}

fn dispatch_send_files(
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    explicit_target: Option<String>,
    paths: Vec<PathBuf>,
) {
    rt.spawn(async move {
        let target = match explicit_target {
            Some(id) => engine.find_device(&id).await,
            None => engine.active_target_device().await,
        };
        let Some(peer) = target else {
            engine.flash_notice("Pair with a device first").await;
            return;
        };
        if !peer.paired {
            engine.flash_notice("Pair with this device first").await;
            return;
        }
        engine.notify_beam(&paths);
        let (tx, rx) = watch::channel(false);
        engine.register_outgoing_cancel(tx).await;
        let _ = sender::send_files(engine, peer, paths, rx).await;
    });
}

fn clear_children(container: &gtk4::Box) {
    while let Some(child) = container.first_child() {
        container.remove(&child);
    }
}

fn render_snapshot(
    refs: &UiRefs,
    snap: &UiSnapshot,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) {
    let net_summary = match (snap.lan_ip.is_empty(), snap.tailscale_ip.is_empty()) {
        (false, false) => format!("{} · {} · TS {}", snap.self_name, snap.lan_ip, snap.tailscale_ip),
        (false, true) => format!("{} · {}", snap.self_name, snap.lan_ip),
        (true, false) => format!("{} · TS {}", snap.self_name, snap.tailscale_ip),
        (true, true) => format!("{} · :{}", snap.self_name, snap.http_port),
    };
    refs.subtitle_label.set_text(&net_summary);

    if snap.paired_online_count > 0 {
        refs.status_dot.remove_css_class("pop-dot-live");
        refs.status_dot.add_css_class("pop-dot-ready");
    } else {
        refs.status_dot.remove_css_class("pop-dot-ready");
        refs.status_dot.add_css_class("pop-dot-live");
    }

    if let Some(ref msg) = snap.notice {
        refs.notice_label.set_text(msg);
        refs.notice_box.set_visible(true);
    } else {
        refs.notice_box.set_visible(false);
    }

    let active_name = snap
        .active_target_id
        .as_ref()
        .and_then(|id| snap.devices.iter().find(|d| &d.record.device_id == id))
        .map(|d| d.record.name.clone());
    if let Some(name) = active_name {
        refs.drop_title.set_text(&format!("Drop files -> {name}"));
    } else {
        refs.drop_title.set_text("Drop files here");
    }

    *refs.syncing_switches.borrow_mut() = true;
    refs.sw_clipboard.set_active(snap.auto_clipboard_sync);
    refs.sw_auto_open.set_active(snap.auto_open_received);
    refs.sw_sort_cat.set_active(snap.sort_by_category);
    refs.sw_autostart.set_active(snap.start_on_login);
    *refs.syncing_switches.borrow_mut() = false;

    clear_children(&refs.pair_box);
    if let Some(ref pp) = snap.pending_pair {
        refs.pair_box.set_visible(true);
        let heading = gtk4::Label::new(Some(&match pp.direction {
            PairDirection::Incoming => format!("Pair request from {}", pp.peer_name),
            PairDirection::Outgoing => format!("Waiting for {} to confirm", pp.peer_name),
        }));
        heading.add_css_class("pop-device-name");
        let code_lbl = gtk4::Label::new(Some(&pp.code));
        code_lbl.add_css_class("pop-pair-code");
        refs.pair_box.append(&heading);
        refs.pair_box.append(&code_lbl);

        let btns = gtk4::Box::builder()
            .orientation(gtk4::Orientation::Horizontal)
            .spacing(8)
            .halign(gtk4::Align::Center)
            .build();
        if pp.direction == PairDirection::Incoming {
            let btn_acc = gtk4::Button::with_label("Accept");
            btn_acc.add_css_class("pop-btn-pearl");
            let btn_dec = gtk4::Button::with_label("Decline");
            btn_dec.add_css_class("pop-btn-quiet");
            let req_id1 = pp.request_id.clone();
            let req_id2 = pp.request_id.clone();
            let eng1 = engine.clone();
            let rt1 = rt.clone();
            btn_acc.connect_clicked(move |_| {
                let eng = eng1.clone();
                let rid = req_id1.clone();
                rt1.spawn(async move {
                    let _ = sender::respond_pair(&eng, &rid, true).await;
                });
            });
            let eng2 = engine.clone();
            let rt2 = rt.clone();
            btn_dec.connect_clicked(move |_| {
                let eng = eng2.clone();
                let rid = req_id2.clone();
                rt2.spawn(async move {
                    let _ = sender::respond_pair(&eng, &rid, false).await;
                });
            });
            btns.append(&btn_acc);
            btns.append(&btn_dec);
        } else {
            let btn_cancel = gtk4::Button::with_label("Cancel");
            btn_cancel.add_css_class("pop-btn-quiet");
            let eng1 = engine.clone();
            let rt1 = rt.clone();
            btn_cancel.connect_clicked(move |_| {
                let eng = eng1.clone();
                rt1.spawn(async move { eng.set_pending_pair(None).await });
            });
            btns.append(&btn_cancel);
        }
        refs.pair_box.append(&btns);
    } else {
        refs.pair_box.set_visible(false);
    }

    clear_children(&refs.transfer_box);
    if let Some(ref tr) = snap.active_transfer {
        refs.transfer_box.set_visible(true);
        let top = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        let lbl = gtk4::Label::new(Some(&format!(
            "{} {} -> {} ({}%)",
            tr.direction, tr.filename, tr.peer_name, tr.pct
        )));
        lbl.set_hexpand(true);
        lbl.set_halign(gtk4::Align::Start);
        lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        top.append(&lbl);
        if tr.direction == "Sending" {
            let btn_cancel = gtk4::Button::with_label("Cancel");
            btn_cancel.add_css_class("pop-btn-quiet");
            let eng = engine.clone();
            let rt = rt.clone();
            btn_cancel.connect_clicked(move |_| {
                let eng = eng.clone();
                rt.spawn(async move { eng.cancel_active_outgoing().await });
            });
            top.append(&btn_cancel);
        }
        let bar = gtk4::ProgressBar::new();
        bar.set_fraction((tr.pct as f64 / 100.0).clamp(0.0, 1.0));
        refs.transfer_box.append(&top);
        refs.transfer_box.append(&bar);
    } else {
        refs.transfer_box.set_visible(false);
    }

    refs.devices_count.set_text(&snap.devices.len().to_string());
    clear_children(&refs.devices_box);
    if snap.devices.is_empty() {
        let empty = gtk4::Label::new(Some(
            "No devices discovered yet. Keep Vela open on your phone or peer.",
        ));
        empty.add_css_class("pop-setting-sub");
        empty.set_wrap(true);
        refs.devices_box.append(&empty);
    } else {
        for dev in &snap.devices {
            let card = gtk4::Box::new(gtk4::Orientation::Horizontal, 9);
            card.set_valign(gtk4::Align::Start);
            card.set_vexpand(false);
            card.add_css_class("pop-device-card");
            let is_selected = snap.active_target_id.as_deref() == Some(&dev.record.device_id);
            if is_selected {
                card.add_css_class("is-selected");
            }

            let well = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
            well.set_size_request(34, 34);
            well.set_valign(gtk4::Align::Center);
            well.set_halign(gtk4::Align::Center);
            well.set_vexpand(false);
            well.add_css_class("pop-device-well");
            if is_selected {
                well.add_css_class("is-selected");
            }
            let icon_name = match dev.record.kind {
                DeviceKind::Phone => "phone-symbolic",
                DeviceKind::Server => "network-server-symbolic",
                DeviceKind::Pc => "computer-symbolic",
            };
            let icon = gtk4::Image::from_icon_name(icon_name);
            icon.set_pixel_size(18);
            icon.set_valign(gtk4::Align::Center);
            icon.set_halign(gtk4::Align::Center);
            well.append(&icon);
            card.append(&well);

            let info_col = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
            info_col.set_hexpand(true);
            info_col.set_valign(gtk4::Align::Center);
            let name_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
            let name_lbl = gtk4::Label::new(Some(&dev.record.name));
            name_lbl.set_halign(gtk4::Align::Start);
            name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            name_lbl.add_css_class("pop-device-name");
            name_row.append(&name_lbl);
            if is_selected && dev.record.paired {
                let tag = gtk4::Label::new(Some("TARGET"));
                tag.add_css_class("pop-target-tag");
                name_row.append(&tag);
            }

            let route_str = match dev.route {
                PeerRoute::Lan => format!(
                    "LAN · {}{}",
                    dev.record.lan_ip,
                    dev.record
                        .rtt_ms
                        .map(|r| format!(" ({r}ms)"))
                        .unwrap_or_default()
                ),
                PeerRoute::Tailscale => format!(
                    "Tailscale · {}{}",
                    dev.record.tailscale_ip,
                    dev.record
                        .rtt_ms
                        .map(|r| format!(" ({r}ms)"))
                        .unwrap_or_default()
                ),
                PeerRoute::Offline => "Offline".to_string(),
            };
            let status_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 5);
            let dot = gtk4::Label::new(Some("●"));
            dot.add_css_class(if dev.record.online {
                "pop-dot-ready"
            } else {
                "pop-dot-live"
            });
            let sub_lbl = gtk4::Label::new(Some(&route_str));
            sub_lbl.set_halign(gtk4::Align::Start);
            sub_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            sub_lbl.add_css_class("pop-device-status");
            status_row.append(&dot);
            status_row.append(&sub_lbl);

            info_col.append(&name_row);
            info_col.append(&status_row);
            card.append(&info_col);

            let btns = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
            btns.set_valign(gtk4::Align::Center);
            btns.set_vexpand(false);
            if dev.record.paired {
                if !is_selected {
                    let btn_sel = gtk4::Button::with_label("Use");
                    btn_sel.set_valign(gtk4::Align::Center);
                    btn_sel.add_css_class("pop-btn-quiet");
                    let id = dev.record.device_id.clone();
                    let eng = engine.clone();
                    let rt = rt.clone();
                    btn_sel.connect_clicked(move |_| {
                        let eng = eng.clone();
                        let id = id.clone();
                        rt.spawn(async move { eng.set_active_target(&id).await });
                    });
                    btns.append(&btn_sel);
                }

                let btn_send = make_header_icon_btn("document-send-symbolic", "Send files");
                {
                    let win = refs.window.clone();
                    let eng = engine.clone();
                    let rt = rt.clone();
                    let id = dev.record.device_id.clone();
                    btn_send.connect_clicked(move |_| {
                        let dialog = gtk4::FileDialog::builder()
                            .title("Send Files")
                            .modal(true)
                            .build();
                        let eng2 = eng.clone();
                        let rt2 = rt.clone();
                        let id2 = id.clone();
                        dialog.open_multiple(Some(&win), gio::Cancellable::NONE, move |res| {
                            if let Ok(list) = res {
                                let mut paths = Vec::new();
                                for i in 0..list.n_items() {
                                    if let Some(obj) = list.item(i) {
                                        if let Ok(f) = obj.downcast::<gio::File>() {
                                            if let Some(p) = f.path() {
                                                paths.push(p);
                                            }
                                        }
                                    }
                                }
                                if !paths.is_empty() {
                                    dispatch_send_files(eng2.clone(), rt2.clone(), Some(id2.clone()), paths);
                                }
                            }
                        });
                    });
                }
                btns.append(&btn_send);

                let btn_clip_dev =
                    make_header_icon_btn("edit-paste-symbolic", "Send clipboard to device");
                {
                    let eng = engine.clone();
                    let rt = rt.clone();
                    let peer_rec = dev.record.clone();
                    btn_clip_dev.connect_clicked(move |_| {
                        if let Some(display) = gdk::Display::default() {
                            let eng2 = eng.clone();
                            let rt2 = rt.clone();
                            let peer2 = peer_rec.clone();
                            display.clipboard().read_text_async(gio::Cancellable::NONE, move |res| {
                                if let Ok(Some(gstr)) = res {
                                    let text = gstr.to_string();
                                    rt2.spawn(async move {
                                        match sender::send_clipboard_text(&eng2, &peer2, &text, false).await {
                                            Ok(()) => eng2.flash_notice(&format!("Clipboard sent to {}", peer2.name)).await,
                                            Err(e) => eng2.flash_notice(&e).await,
                                        }
                                    });
                                }
                            });
                        }
                    });
                }
                btns.append(&btn_clip_dev);

                let btn_unpair = make_header_icon_btn("user-trash-symbolic", "Unpair device");
                {
                    let eng = engine.clone();
                    let rt = rt.clone();
                    let id = dev.record.device_id.clone();
                    btn_unpair.connect_clicked(move |_| {
                        let eng = eng.clone();
                        let id = id.clone();
                        rt.spawn(async move {
                            sender::send_unpair(&eng, &id).await;
                            eng.unpair_local(&id).await;
                        });
                    });
                }
                btns.append(&btn_unpair);
            } else {
                let btn_pair = gtk4::Button::with_label("Pair");
                btn_pair.set_valign(gtk4::Align::Center);
                btn_pair.add_css_class("pop-btn-pearl");
                let peer_rec = dev.record.clone();
                let eng = engine.clone();
                let rt = rt.clone();
                btn_pair.connect_clicked(move |_| {
                    let eng = eng.clone();
                    let rec = peer_rec.clone();
                    rt.spawn(async move {
                        match sender::request_pair(&eng, &rec).await {
                            Ok(m) => eng.flash_notice(&m).await,
                            Err(e) => eng.flash_notice(&e).await,
                        }
                    });
                });
                btns.append(&btn_pair);
            }
            card.append(&btns);
            refs.devices_box.append(&card);
        }
    }

    refs.history_count.set_text(&snap.history.len().to_string());
    clear_children(&refs.history_box);
    if snap.history.is_empty() {
        let empty = gtk4::Label::new(Some(
            "Drag any file to the top edge of your screen or click Pick Files.",
        ));
        empty.add_css_class("pop-setting-sub");
        empty.set_wrap(true);
        refs.history_box.append(&empty);
    } else {
        for item in snap.history.iter().take(12) {
            let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
            row.add_css_class("pop-device-card");

            let col = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
            col.set_hexpand(true);
            let title = gtk4::Label::new(Some(&item.filename));
            title.set_halign(gtk4::Align::Start);
            title.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
            title.add_css_class("pop-device-name");
            let dir_word = if item.direction == "in" { "From" } else { "To" };
            let status_word = if item.ok {
                format_bytes(item.size_bytes)
            } else {
                "Failed".to_string()
            };
            let sub = gtk4::Label::new(Some(&format!(
                "{} {} · {}",
                dir_word, item.peer_name, status_word
            )));
            sub.set_halign(gtk4::Align::Start);
            sub.add_css_class("pop-device-status");
            col.append(&title);
            col.append(&sub);
            row.append(&col);

            if let Some(ref sp) = item.saved_path {
                let btn_open = make_header_icon_btn("document-open-symbolic", "Open");
                let sp_c = sp.clone();
                btn_open.connect_clicked(move |_| {
                    sender::open_path_detached(std::path::Path::new(&sp_c));
                });
                row.append(&btn_open);

                let btn_dir = make_header_icon_btn("folder-symbolic", "Show in folder");
                let sp_c2 = sp.clone();
                let drop_c = snap.drop_dir.clone();
                btn_dir.connect_clicked(move |_| {
                    sender::reveal_in_folder(std::path::Path::new(&sp_c2), &drop_c);
                });
                row.append(&btn_dir);
            }
            if item.kind == TransferKind::Clipboard {
                if let Some(ref txt) = item.text_preview {
                    let btn_cp = make_header_icon_btn("edit-copy-symbolic", "Copy text");
                    let t = txt.clone();
                    btn_cp.connect_clicked(move |_| clipboard::set_clipboard_text(&t));
                    row.append(&btn_cp);
                }
            }
            refs.history_box.append(&row);
        }
    }
}
