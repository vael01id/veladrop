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
use crate::protocol::{DeviceKind, PairDirection, PeerRoute, TransferKind};
use crate::sender;
use crate::state::{AppEngine, UiEvent, UiSnapshot};
use crate::tray::TrayStatus;

#[derive(Clone)]
struct UiRefs {
    window: adw::ApplicationWindow,
    title_widget: adw::WindowTitle,
    notice_box: gtk4::Box,
    notice_label: gtk4::Label,
    pair_box: gtk4::Box,
    transfer_box: gtk4::Box,
    devices_box: gtk4::Box,
    history_box: gtk4::Box,
    sw_clipboard: gtk4::Switch,
    sw_auto_open: gtk4::Switch,
    sw_sort_cat: gtk4::Switch,
    sw_autostart: gtk4::Switch,
    last_snap: Rc<RefCell<Option<UiSnapshot>>>,
    syncing_switches: Rc<RefCell<bool>>,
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

    let window = adw::ApplicationWindow::builder()
        .application(app)
        .title("Vela")
        .default_width(430)
        .default_height(700)
        .build();
    window.add_css_class("vela-window");

    let header = adw::HeaderBar::new();
    let title_widget = adw::WindowTitle::new("Vela", "Starting…");
    header.set_title_widget(Some(&title_widget));

    let btn_scan = gtk4::Button::from_icon_name("view-refresh-symbolic");
    btn_scan.set_tooltip_text(Some("Scan local network"));
    {
        let eng = engine.clone();
        let rt = rt.clone();
        btn_scan.connect_clicked(move |_| {
            let eng = eng.clone();
            rt.spawn(async move { eng.trigger_scan().await });
        });
    }

    let btn_folder = gtk4::Button::from_icon_name("folder-open-symbolic");
    btn_folder.set_tooltip_text(Some("Open Downloads folder"));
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

    let btn_theme = gtk4::Button::from_icon_name("weather-clear-night-symbolic");
    btn_theme.set_tooltip_text(Some("Toggle Dark / Light theme"));
    {
        let eng = engine.clone();
        let rt = rt.clone();
        btn_theme.connect_clicked(move |_| {
            let style_mgr = adw::StyleManager::default();
            let next_dark = !style_mgr.is_dark();
            style_mgr.set_color_scheme(if next_dark {
                adw::ColorScheme::ForceDark
            } else {
                adw::ColorScheme::ForceLight
            });
            let eng = eng.clone();
            rt.spawn(async move { eng.set_bool_setting("dark_theme", next_dark).await });
        });
    }

    let btn_quit = gtk4::Button::from_icon_name("application-exit-symbolic");
    btn_quit.set_tooltip_text(Some("Quit Vela"));
    {
        let app_ref = app.clone();
        btn_quit.connect_clicked(move |_| {
            app_ref.quit();
        });
    }

    header.pack_start(&btn_scan);
    header.pack_start(&btn_folder);
    header.pack_end(&btn_quit);
    header.pack_end(&btn_theme);

    let root_box = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    root_box.append(&header);

    let scrolled = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vexpand(true)
        .build();
    let content = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(14)
        .margin_top(14)
        .margin_bottom(18)
        .margin_start(14)
        .margin_end(14)
        .build();
    scrolled.set_child(Some(&content));
    root_box.append(&scrolled);

    // Notice pill
    let notice_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    notice_box.set_halign(gtk4::Align::Center);
    notice_box.add_css_class("vela-notice-pill");
    notice_box.set_visible(false);
    let notice_label = gtk4::Label::new(None);
    notice_box.append(&notice_label);
    content.append(&notice_box);

    // Pending Pair banner
    let pair_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    pair_box.add_css_class("vela-pair-banner");
    pair_box.set_visible(false);
    content.append(&pair_box);

    // Celestial Drop Zone + Quick Actions
    let drop_zone = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(10)
        .halign(gtk4::Align::Fill)
        .build();
    drop_zone.add_css_class("vela-drop-zone");

    let drop_title = gtk4::Label::new(Some("Drop files here to send"));
    drop_title.add_css_class("title-4");
    let drop_sub = gtk4::Label::new(Some(
        "Drag from Files / Dolphin / Thunar, or pick files below",
    ));
    drop_sub.add_css_class("dim-label");
    drop_sub.set_wrap(true);
    drop_sub.set_justify(gtk4::Justification::Center);

    let action_row = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Horizontal)
        .spacing(8)
        .halign(gtk4::Align::Center)
        .build();
    let btn_pick_files = gtk4::Button::with_label("Send Files");
    btn_pick_files.add_css_class("suggested-action");
    btn_pick_files.add_css_class("pill");

    let btn_send_clip = gtk4::Button::with_label("Send Clipboard");
    btn_send_clip.add_css_class("pill");

    action_row.append(&btn_pick_files);
    action_row.append(&btn_send_clip);

    drop_zone.append(&drop_title);
    drop_zone.append(&drop_sub);
    drop_zone.append(&action_row);
    content.append(&drop_zone);

    // Active Transfer progress
    let transfer_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    transfer_box.add_css_class("vela-device-card");
    transfer_box.set_visible(false);
    content.append(&transfer_box);

    // Devices section
    let dev_hdr = gtk4::Label::new(Some("DEVICES"));
    dev_hdr.set_halign(gtk4::Align::Start);
    dev_hdr.add_css_class("vela-section-title");
    content.append(&dev_hdr);

    let devices_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    content.append(&devices_box);

    // Pair by IP / Tailscale
    let ip_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    let ip_entry = gtk4::Entry::builder()
        .placeholder_text("Pair via IP / Tailscale (e.g. 100.x.y.z)")
        .hexpand(true)
        .build();
    let btn_pair_ip = gtk4::Button::with_label("Pair");
    {
        let eng = engine.clone();
        let rt = rt.clone();
        let entry = ip_entry.clone();
        let trigger_pair_ip = move || {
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
        let t1 = trigger_pair_ip.clone();
        btn_pair_ip.connect_clicked(move |_| t1());
        ip_entry.connect_activate(move |_| trigger_pair_ip());
    }
    ip_row.append(&ip_entry);
    ip_row.append(&btn_pair_ip);
    content.append(&ip_row);

    // Settings section
    let set_hdr = gtk4::Label::new(Some("PREFERENCES"));
    set_hdr.set_halign(gtk4::Align::Start);
    set_hdr.add_css_class("vela-section-title");
    content.append(&set_hdr);

    let settings_group = gtk4::ListBox::new();
    settings_group.add_css_class("boxed-list");
    settings_group.set_selection_mode(gtk4::SelectionMode::None);

    let (row_clip, sw_clipboard) = build_switch_row(
        "Auto Clipboard Sync",
        "Sync copied text & images with paired devices",
    );
    let (row_open, sw_auto_open) = build_switch_row(
        "Auto-Open Saved Folder",
        "Reveal received files in your file manager",
    );
    let (row_cat, sw_sort_cat) = build_switch_row(
        "Auto-Sort by Category",
        "Images, Videos, Audio, Documents, Archives, Apps",
    );
    let (row_auto, sw_autostart) = build_switch_row(
        "Start on Login",
        "Launch quietly in system tray (--background)",
    );

    settings_group.append(&row_clip);
    settings_group.append(&row_open);
    settings_group.append(&row_cat);
    settings_group.append(&row_auto);
    content.append(&settings_group);

    // Activity History section
    let hist_hdr = gtk4::Label::new(Some("ACTIVITY HISTORY"));
    hist_hdr.set_halign(gtk4::Align::Start);
    hist_hdr.add_css_class("vela-section-title");
    content.append(&hist_hdr);

    let history_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    content.append(&history_box);

    window.set_content(Some(&root_box));

    let syncing_switches = Rc::new(RefCell::new(false));
    wire_switch(&sw_clipboard, "auto_clipboard_sync", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_auto_open, "auto_open_received", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_sort_cat, "sort_by_category", engine.clone(), rt.clone(), syncing_switches.clone());
    wire_switch(&sw_autostart, "start_on_login", engine.clone(), rt.clone(), syncing_switches.clone());

    // Drag & Drop onto Celestial Drop Zone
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
        drop_target.connect_leave(move |_| {
            dz.remove_css_class("is-drag-hover");
        });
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

    // Send Files button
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
                            if let Ok(file) = obj.downcast::<gio::File>() {
                                if let Some(p) = file.path() {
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

    // Send Clipboard button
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

    // Close button hides to tray/background instead of quitting
    window.connect_close_request(|win| {
        win.set_visible(false);
        glib::Propagation::Stop
    });

    // Setup GTK4 event-driven clipboard watcher
    clipboard::setup_clipboard_watcher(engine.clone(), rt.clone());

    let refs = UiRefs {
        window: window.clone(),
        title_widget,
        notice_box,
        notice_label,
        pair_box,
        transfer_box,
        devices_box,
        history_box,
        sw_clipboard,
        sw_auto_open,
        sw_sort_cat,
        sw_autostart,
        last_snap: Rc::new(RefCell::new(None)),
        syncing_switches,
    };

    // Main-thread event pump from AppEngine / Tray
    let app_ref = app.clone();
    let eng_pump = engine.clone();
    let rt_pump = rt.clone();
    glib::spawn_future_local(async move {
        while let Ok(ev) = ui_rx.recv().await {
            match ev {
                UiEvent::StateUpdated(snap) => {
                    if let Some(dark) = snap.dark_theme {
                        adw::StyleManager::default().set_color_scheme(if dark {
                            adw::ColorScheme::ForceDark
                        } else {
                            adw::ColorScheme::ForceLight
                        });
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
                    render_snapshot(&refs, &snap, eng_pump.clone(), rt_pump.clone());
                    *refs.last_snap.borrow_mut() = Some(snap);
                }
                UiEvent::SetClipboardText(t) => clipboard::set_clipboard_text(&t),
                UiEvent::SetClipboardImagePng(b) => clipboard::set_clipboard_image_png(&b),
                UiEvent::SetClipboardFiles(p) => clipboard::set_clipboard_files(&p),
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
                    app_ref.quit();
                }
            }
        }
    });

    // Request initial state render
    {
        let eng = engine.clone();
        rt.spawn(async move { eng.emit_snapshot().await });
    }

    if !start_hidden {
        window.present();
    }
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

fn build_switch_row(title: &str, subtitle: &str) -> (adw::ActionRow, gtk4::Switch) {
    let row = adw::ActionRow::builder()
        .title(title)
        .subtitle(subtitle)
        .build();
    let sw = gtk4::Switch::builder()
        .valign(gtk4::Align::Center)
        .build();
    row.add_suffix(&sw);
    row.set_activatable_widget(Some(&sw));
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
    refs.title_widget.set_subtitle(&net_summary);

    if let Some(ref msg) = snap.notice {
        refs.notice_label.set_text(msg);
        refs.notice_box.set_visible(true);
    } else {
        refs.notice_box.set_visible(false);
    }

    // Sync settings switches without re-triggering handlers
    *refs.syncing_switches.borrow_mut() = true;
    refs.sw_clipboard.set_active(snap.auto_clipboard_sync);
    refs.sw_auto_open.set_active(snap.auto_open_received);
    refs.sw_sort_cat.set_active(snap.sort_by_category);
    refs.sw_autostart.set_active(snap.start_on_login);
    *refs.syncing_switches.borrow_mut() = false;

    // Pending pair banner
    clear_children(&refs.pair_box);
    if let Some(ref pp) = snap.pending_pair {
        refs.pair_box.set_visible(true);
        let heading = gtk4::Label::new(Some(&match pp.direction {
            PairDirection::Incoming => format!("Pair request from {}", pp.peer_name),
            PairDirection::Outgoing => format!("Waiting for {} to confirm", pp.peer_name),
        }));
        heading.add_css_class("heading");
        let code_lbl = gtk4::Label::new(Some(&pp.code));
        code_lbl.add_css_class("vela-pair-code");
        refs.pair_box.append(&heading);
        refs.pair_box.append(&code_lbl);

        let btns = gtk4::Box::builder()
            .orientation(gtk4::Orientation::Horizontal)
            .spacing(8)
            .halign(gtk4::Align::Center)
            .build();
        if pp.direction == PairDirection::Incoming {
            let btn_acc = gtk4::Button::with_label("Accept");
            btn_acc.add_css_class("suggested-action");
            let btn_dec = gtk4::Button::with_label("Decline");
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

    // Active transfer banner
    clear_children(&refs.transfer_box);
    if let Some(ref tr) = snap.active_transfer {
        refs.transfer_box.set_visible(true);
        let top = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        let lbl = gtk4::Label::new(Some(&format!(
            "{} {} → {} ({}%)",
            tr.direction, tr.filename, tr.peer_name, tr.pct
        )));
        lbl.set_hexpand(true);
        lbl.set_halign(gtk4::Align::Start);
        lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        top.append(&lbl);
        if tr.direction == "Sending" {
            let btn_cancel = gtk4::Button::with_label("Cancel");
            btn_cancel.add_css_class("destructive-action");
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

    // Devices list
    clear_children(&refs.devices_box);
    if snap.devices.is_empty() {
        let empty = gtk4::Label::new(Some("No devices discovered yet. Ensure Vela is open on your phone or peer."));
        empty.add_css_class("dim-label");
        empty.set_wrap(true);
        refs.devices_box.append(&empty);
    } else {
        for dev in &snap.devices {
            let card = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
            card.add_css_class("vela-device-card");
            let is_selected = snap.active_target_id.as_deref() == Some(&dev.record.device_id);
            if is_selected {
                card.add_css_class("is-selected");
            }

            let icon_name = match dev.record.kind {
                DeviceKind::Phone => "phone-symbolic",
                DeviceKind::Server => "network-server-symbolic",
                DeviceKind::Pc => "computer-symbolic",
            };
            let icon = gtk4::Image::from_icon_name(icon_name);
            icon.set_pixel_size(24);
            card.append(&icon);

            let info_col = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
            info_col.set_hexpand(true);
            let name_lbl = gtk4::Label::new(Some(&dev.record.name));
            name_lbl.set_halign(gtk4::Align::Start);
            name_lbl.add_css_class("heading");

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
            let sub_lbl = gtk4::Label::new(Some(&route_str));
            sub_lbl.set_halign(gtk4::Align::Start);
            sub_lbl.add_css_class(if dev.record.online {
                "vela-badge-online"
            } else {
                "vela-badge-offline"
            });

            info_col.append(&name_lbl);
            info_col.append(&sub_lbl);
            card.append(&info_col);

            let btns = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
            if dev.record.paired {
                if !is_selected {
                    let btn_sel = gtk4::Button::with_label("Target");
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

                let btn_send = gtk4::Button::from_icon_name("document-send-symbolic");
                btn_send.set_tooltip_text(Some("Send files to this device"));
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

                let btn_unpair = gtk4::Button::from_icon_name("user-trash-symbolic");
                btn_unpair.set_tooltip_text(Some("Unpair device"));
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
                btn_pair.add_css_class("suggested-action");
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

    // Activity History
    clear_children(&refs.history_box);
    if snap.history.is_empty() {
        let empty = gtk4::Label::new(Some("No transfers yet."));
        empty.add_css_class("dim-label");
        refs.history_box.append(&empty);
    } else {
        for item in snap.history.iter().take(12) {
            let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
            row.add_css_class("vela-device-card");

            let col = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
            col.set_hexpand(true);
            let title = gtk4::Label::new(Some(&item.filename));
            title.set_halign(gtk4::Align::Start);
            title.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
            let dir_word = if item.direction == "in" { "From" } else { "To" };
            let status_word = if item.ok { "OK" } else { "Failed" };
            let sub = gtk4::Label::new(Some(&format!(
                "{} {} · {}",
                dir_word, item.peer_name, status_word
            )));
            sub.set_halign(gtk4::Align::Start);
            sub.add_css_class("dim-label");
            col.append(&title);
            col.append(&sub);
            row.append(&col);

            if let Some(ref sp) = item.saved_path {
                let btn_open = gtk4::Button::from_icon_name("document-open-symbolic");
                btn_open.set_tooltip_text(Some("Open"));
                let sp_c = sp.clone();
                btn_open.connect_clicked(move |_| {
                    sender::open_path_detached(std::path::Path::new(&sp_c));
                });
                row.append(&btn_open);

                let btn_dir = gtk4::Button::from_icon_name("folder-symbolic");
                btn_dir.set_tooltip_text(Some("Show in folder"));
                let sp_c2 = sp.clone();
                let drop_c = snap.drop_dir.clone();
                btn_dir.connect_clicked(move |_| {
                    sender::reveal_in_folder(std::path::Path::new(&sp_c2), &drop_c);
                });
                row.append(&btn_dir);
            }
            if item.kind == TransferKind::Clipboard {
                if let Some(ref txt) = item.text_preview {
                    let btn_cp = gtk4::Button::from_icon_name("edit-copy-symbolic");
                    btn_cp.set_tooltip_text(Some("Copy text"));
                    let t = txt.clone();
                    btn_cp.connect_clicked(move |_| clipboard::set_clipboard_text(&t));
                    row.append(&btn_cp);
                }
            }
            refs.history_box.append(&row);
        }
    }
}
