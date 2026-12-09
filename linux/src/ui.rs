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
use crate::protocol::{DeviceKind, DeviceRecord, PairDirection, PeerRoute, TransferKind};
use crate::sender;
use crate::state::{AppEngine, EnrichedDevice, UiEvent, UiSnapshot};
use crate::tray::TrayStatus;

#[derive(Clone)]
struct UiRefs {
    window: adw::ApplicationWindow,
    stack: gtk4::Stack,
    footer_label: gtk4::Label,
    footer_dot: gtk4::Label,
    toast_label: gtk4::Label,
    pair_box: gtk4::Box,
    transfer_box: gtk4::Box,
    devices_box: gtk4::Box,
    nearby_hdr: gtk4::Label,
    nearby_box: gtk4::Box,
    qa_target_label: gtk4::Label,
    history_box: gtk4::Box,
    settings_device_val: gtk4::Label,
    settings_ip_label: gtk4::Label,
    settings_ip_val: gtk4::Label,
    connect_lan_val: gtk4::Label,
    connect_ts_val: gtk4::Label,
    connect_port_val: gtk4::Label,
    search_entry: gtk4::Entry,
    btn_clear_search: gtk4::Button,
    sw_clipboard: gtk4::Switch,
    sw_auto_open: gtk4::Switch,
    sw_sort_cat: gtk4::Switch,
    sw_autostart: gtk4::Switch,
    seg_auto: gtk4::Button,
    seg_dark: gtk4::Button,
    seg_light: gtk4::Button,
    syncing_switches: Rc<RefCell<bool>>,
    is_dark: Rc<RefCell<bool>>,
    selected_device_id: Rc<RefCell<Option<String>>>,
    last_snap: Rc<RefCell<Option<UiSnapshot>>>,
    actions_popover: gtk4::Popover,
    actions_box: gtk4::Box,
    wayland_portal_tx: Option<std::sync::mpsc::Sender<PortalCommand>>,
    fallback_portal: gtk4::Window,
}

fn load_brand_pixbuf(size: i32) -> Option<gdk::gdk_pixbuf::Pixbuf> {
    let svg_bytes = include_bytes!("../../assets/vela-icon.svg");
    let stream = gio::MemoryInputStream::from_bytes(&glib::Bytes::from_static(svg_bytes));
    gdk::gdk_pixbuf::Pixbuf::from_stream_at_scale(&stream, size, size, true, gio::Cancellable::NONE)
        .ok()
}

fn make_brand_image(size: i32) -> Option<gtk4::Image> {
    load_brand_pixbuf(size).map(|pb| {
        let tex = gdk::Texture::for_pixbuf(&pb);
        let img = gtk4::Image::from_paintable(Some(&tex));
        img.set_pixel_size(size);
        img.set_valign(gtk4::Align::Center);
        img
    })
}

fn make_keycap(text: &str) -> gtk4::Label {
    let lbl = gtk4::Label::new(Some(text));
    lbl.add_css_class("tray-keycap");
    lbl.set_valign(gtk4::Align::Center);
    lbl.set_halign(gtk4::Align::Center);
    lbl
}

fn make_icon_btn(icon_name: &str, tooltip: &str, xs: bool) -> gtk4::Button {
    let btn = gtk4::Button::from_icon_name(icon_name);
    btn.set_tooltip_text(Some(tooltip));
    btn.set_valign(gtk4::Align::Center);
    btn.set_vexpand(false);
    btn.add_css_class("tray-icon-btn");
    if xs {
        btn.add_css_class("tray-icon-xs");
    }
    btn
}

fn make_sub_header(title_text: &str, stack: &gtk4::Stack) -> gtk4::WindowHandle {
    let handle = gtk4::WindowHandle::new();
    let hdr = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    hdr.add_css_class("tray-header");

    let btn_back = gtk4::Button::new();
    btn_back.add_css_class("tray-back-btn");
    btn_back.set_valign(gtk4::Align::Center);
    let back_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    let arrow = gtk4::Image::from_icon_name("go-previous-symbolic");
    arrow.set_pixel_size(15);
    let lbl = gtk4::Label::new(Some(title_text));
    lbl.add_css_class("tray-sub-title");
    back_row.append(&arrow);
    back_row.append(&lbl);
    btn_back.set_child(Some(&back_row));

    let spacer = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
    spacer.set_hexpand(true);

    let btn_esc = gtk4::Button::new();
    btn_esc.add_css_class("tray-esc-btn");
    btn_esc.set_valign(gtk4::Align::Center);
    btn_esc.set_child(Some(&make_keycap("Esc")));

    let st1 = stack.clone();
    btn_back.connect_clicked(move |_| st1.set_visible_child_name("main"));
    let st2 = stack.clone();
    btn_esc.connect_clicked(move |_| st2.set_visible_child_name("main"));

    hdr.append(&btn_back);
    hdr.append(&spacer);
    hdr.append(&btn_esc);
    handle.set_child(Some(&hdr));
    handle
}

fn make_sub_footer(stack: &gtk4::Stack) -> gtk4::Box {
    let footer = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    footer.add_css_class("tray-footer");

    let brand = gtk4::Box::new(gtk4::Orientation::Horizontal, 7);
    brand.set_valign(gtk4::Align::Center);
    brand.set_hexpand(true);
    if let Some(img) = make_brand_image(14) {
        brand.append(&img);
    }
    let ver_lbl = gtk4::Label::new(Some("Vela 2.1"));
    ver_lbl.add_css_class("tray-footer-status");
    brand.append(&ver_lbl);

    let btn_back = gtk4::Button::new();
    btn_back.add_css_class("tray-footer-cmd");
    btn_back.set_valign(gtk4::Align::Center);
    let back_inner = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let back_lbl = gtk4::Label::new(Some("Back"));
    back_inner.append(&back_lbl);
    back_inner.append(&make_keycap("Esc"));
    btn_back.set_child(Some(&back_inner));
    let st_c = stack.clone();
    btn_back.connect_clicked(move |_| st_c.set_visible_child_name("main"));

    footer.append(&brand);
    footer.append(&btn_back);
    footer
}

fn make_quick_action_row(
    icon_name: &str,
    title: &str,
    keycaps: &[&str],
) -> (gtk4::Button, gtk4::Label) {
    let btn = gtk4::Button::new();
    btn.add_css_class("tray-row");
    btn.add_css_class("tray-quick-row");
    btn.set_valign(gtk4::Align::Start);
    btn.set_vexpand(false);

    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
    row.set_valign(gtk4::Align::Center);

    let icon = gtk4::Image::from_icon_name(icon_name);
    icon.set_pixel_size(16);
    icon.add_css_class("tray-row-icon");
    row.append(&icon);

    let lbl = gtk4::Label::new(Some(title));
    lbl.set_halign(gtk4::Align::Start);
    lbl.set_hexpand(true);
    lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    lbl.add_css_class("tray-row-title");
    row.append(&lbl);

    let hint_lbl = gtk4::Label::new(None);
    hint_lbl.add_css_class("tray-row-hint");
    hint_lbl.set_visible(false);
    row.append(&hint_lbl);

    if !keycaps.is_empty() {
        let caps_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 3);
        caps_box.set_valign(gtk4::Align::Center);
        for kc in keycaps {
            caps_box.append(&make_keycap(kc));
        }
        row.append(&caps_box);
    }

    btn.set_child(Some(&row));
    (btn, hint_lbl)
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
        .default_height(560)
        .resizable(false)
        .build();
    window.set_size_request(396, 560);
    window.add_css_class("vela-window");

    let initial_dark = adw::StyleManager::default().is_dark();
    let is_dark = Rc::new(RefCell::new(initial_dark));
    apply_theme_class(&window, initial_dark);

    let shell = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    shell.add_css_class("tray-shell");

    let overlay = gtk4::Overlay::new();
    overlay.set_vexpand(true);
    overlay.set_hexpand(true);

    let stack = gtk4::Stack::builder()
        .transition_type(gtk4::StackTransitionType::Crossfade)
        .transition_duration(120)
        .vexpand(true)
        .build();

    // =========================================================
    // VIEW 1: MAIN RAYCAST TRAY
    // =========================================================
    let main_view = gtk4::Box::new(gtk4::Orientation::Vertical, 0);

    let handle = gtk4::WindowHandle::new();
    let header_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    header_box.add_css_class("tray-header");

    if let Some(img) = make_brand_image(20) {
        header_box.append(&img);
    }

    let search_entry = gtk4::Entry::builder()
        .placeholder_text("Drop files or search devices...")
        .hexpand(true)
        .build();
    search_entry.add_css_class("tray-search-input");
    header_box.append(&search_entry);

    let btn_clear_search = make_icon_btn("window-close-symbolic", "Clear search", true);
    btn_clear_search.set_visible(false);
    header_box.append(&btn_clear_search);

    let btn_connect = make_icon_btn(
        "network-wireless-symbolic",
        "Connect via IP / Tailscale",
        false,
    );
    let btn_settings = make_icon_btn("emblem-system-symbolic", "Settings (Ctrl+,)", false);
    header_box.append(&btn_connect);
    header_box.append(&btn_settings);

    handle.set_child(Some(&header_box));
    main_view.append(&handle);

    let main_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();

    let content = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(2)
        .margin_top(4)
        .margin_bottom(10)
        .margin_start(8)
        .margin_end(8)
        .build();
    main_scroll.set_child(Some(&content));
    main_view.append(&main_scroll);

    let pair_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    pair_box.add_css_class("tray-inline-card");
    pair_box.set_visible(false);
    content.append(&pair_box);

    let transfer_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    transfer_box.add_css_class("tray-inline-card");
    transfer_box.set_visible(false);
    content.append(&transfer_box);

    let dev_hdr = gtk4::Label::new(Some("DEVICES"));
    dev_hdr.set_halign(gtk4::Align::Start);
    dev_hdr.add_css_class("tray-section-title");
    content.append(&dev_hdr);

    let devices_box = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    content.append(&devices_box);

    let nearby_hdr = gtk4::Label::new(Some("NEARBY"));
    nearby_hdr.set_halign(gtk4::Align::Start);
    nearby_hdr.add_css_class("tray-section-title");
    nearby_hdr.set_visible(false);
    content.append(&nearby_hdr);

    let nearby_box = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    nearby_box.set_visible(false);
    content.append(&nearby_box);

    let quick_hdr = gtk4::Label::new(Some("QUICK ACTIONS"));
    quick_hdr.set_halign(gtk4::Align::Start);
    quick_hdr.add_css_class("tray-section-title");
    content.append(&quick_hdr);

    let quick_box = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    let (btn_qa_send, qa_target_label) =
        make_quick_action_row("document-send-symbolic", "Choose Files to Send", &[]);
    let (btn_qa_clip, _) =
        make_quick_action_row("edit-paste-symbolic", "Send Clipboard", &["Ctrl", "⇧", "V"]);
    let (btn_qa_folder, _) =
        make_quick_action_row("folder-open-symbolic", "Open Downloads", &["Ctrl", "D"]);
    quick_box.append(&btn_qa_send);
    quick_box.append(&btn_qa_clip);
    quick_box.append(&btn_qa_folder);
    content.append(&quick_box);

    // Pinned Main Footer
    let main_footer = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    main_footer.add_css_class("tray-footer");

    let footer_left = gtk4::Box::new(gtk4::Orientation::Horizontal, 7);
    footer_left.set_hexpand(true);
    footer_left.set_valign(gtk4::Align::Center);
    let footer_dot = gtk4::Label::new(Some("●"));
    footer_dot.add_css_class("tray-dot-muted");
    let footer_label = gtk4::Label::new(Some("Starting…"));
    footer_label.set_halign(gtk4::Align::Start);
    footer_label.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    footer_label.add_css_class("tray-footer-status");
    footer_left.append(&footer_dot);
    footer_left.append(&footer_label);

    let footer_right = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    footer_right.set_valign(gtk4::Align::Center);

    let btn_footer_send = gtk4::Button::new();
    btn_footer_send.add_css_class("tray-footer-cmd");
    btn_footer_send.add_css_class("is-primary");
    let send_inner = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    send_inner.append(&gtk4::Label::new(Some("Send")));
    send_inner.append(&make_keycap("↵"));
    btn_footer_send.set_child(Some(&send_inner));

    let footer_sep = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    footer_sep.add_css_class("tray-footer-sep");
    footer_sep.set_valign(gtk4::Align::Center);

    let btn_footer_actions = gtk4::Button::new();
    btn_footer_actions.add_css_class("tray-footer-cmd");
    let act_inner = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    act_inner.append(&gtk4::Label::new(Some("Actions")));
    act_inner.append(&make_keycap("Ctrl"));
    act_inner.append(&make_keycap("K"));
    btn_footer_actions.set_child(Some(&act_inner));

    let actions_popover = gtk4::Popover::new();
    actions_popover.add_css_class("tray-actions-popover");
    actions_popover.set_has_arrow(false);
    actions_popover.set_position(gtk4::PositionType::Top);
    actions_popover.set_parent(&btn_footer_actions);
    let actions_box = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(1)
        .width_request(214)
        .build();
    actions_popover.set_child(Some(&actions_box));

    footer_right.append(&btn_footer_send);
    footer_right.append(&footer_sep);
    footer_right.append(&btn_footer_actions);

    main_footer.append(&footer_left);
    main_footer.append(&footer_right);
    main_view.append(&main_footer);

    // =========================================================
    // VIEW 2: SETTINGS SUBVIEW
    // =========================================================
    let settings_view = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    settings_view.append(&make_sub_header("Settings", &stack));

    let settings_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();
    let settings_body = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(4)
        .margin_top(6)
        .margin_bottom(12)
        .margin_start(10)
        .margin_end(10)
        .build();
    settings_scroll.set_child(Some(&settings_body));

    let pref_hdr = gtk4::Label::new(Some("PREFERENCES"));
    pref_hdr.set_halign(gtk4::Align::Start);
    pref_hdr.add_css_class("tray-section-title");
    settings_body.append(&pref_hdr);

    let settings_card = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    settings_card.add_css_class("tray-group-card");

    let (r1, sw_clipboard) = build_setting_row("Auto Clipboard", false);
    let (r2, sw_auto_open) = build_setting_row("Auto-Open Folder", false);
    let (r3, sw_sort_cat) = build_setting_row("Sort by Category", false);
    let (r4, sw_autostart) = build_setting_row("Start on Login", false);

    let r5 = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    r5.add_css_class("tray-group-row");
    r5.add_css_class("is-last");
    let app_lbl = gtk4::Label::new(Some("Appearance"));
    app_lbl.set_halign(gtk4::Align::Start);
    app_lbl.set_hexpand(true);
    app_lbl.add_css_class("tray-group-label");
    let seg_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 2);
    seg_box.add_css_class("tray-segmented");
    seg_box.set_valign(gtk4::Align::Center);
    let seg_auto = gtk4::Button::with_label("Auto");
    let seg_dark = gtk4::Button::with_label("Dark");
    let seg_light = gtk4::Button::with_label("Light");
    seg_auto.add_css_class("tray-seg-btn");
    seg_dark.add_css_class("tray-seg-btn");
    seg_light.add_css_class("tray-seg-btn");
    seg_box.append(&seg_auto);
    seg_box.append(&seg_dark);
    seg_box.append(&seg_light);
    r5.append(&app_lbl);
    r5.append(&seg_box);

    settings_card.append(&r1);
    settings_card.append(&r2);
    settings_card.append(&r3);
    settings_card.append(&r4);
    settings_card.append(&r5);
    settings_body.append(&settings_card);

    let dev_info_hdr = gtk4::Label::new(Some("THIS DEVICE"));
    dev_info_hdr.set_halign(gtk4::Align::Start);
    dev_info_hdr.add_css_class("tray-section-title");
    settings_body.append(&dev_info_hdr);

    let this_dev_card = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    this_dev_card.add_css_class("tray-group-card");

    let (td_row1, settings_device_val) = build_kv_row("Device", "—", false);
    this_dev_card.append(&td_row1);

    let td_row2 = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    td_row2.add_css_class("tray-group-row");
    let settings_ip_label = gtk4::Label::new(Some("LAN IP"));
    settings_ip_label.set_halign(gtk4::Align::Start);
    settings_ip_label.set_hexpand(true);
    settings_ip_label.add_css_class("tray-group-label");
    let settings_ip_val = gtk4::Label::new(Some("—"));
    settings_ip_val.add_css_class("tray-group-val");
    settings_ip_val.add_css_class("tray-mono");
    let btn_copy_settings_ip = make_icon_btn("edit-copy-symbolic", "Copy IP", true);
    td_row2.append(&settings_ip_label);
    td_row2.append(&settings_ip_val);
    td_row2.append(&btn_copy_settings_ip);
    this_dev_card.append(&td_row2);

    let (td_row3, _) = build_kv_row(
        "Top-Edge Portal",
        if has_layer_shell {
            "Wayland EGL"
        } else {
            "Fallback Window"
        },
        false,
    );
    this_dev_card.append(&td_row3);

    let btn_settings_connect = gtk4::Button::new();
    btn_settings_connect.add_css_class("tray-group-btn");
    btn_settings_connect.add_css_class("is-last");
    let conn_link_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let conn_lbl = gtk4::Label::new(Some("Connect Manually"));
    conn_lbl.set_halign(gtk4::Align::Start);
    conn_lbl.set_hexpand(true);
    conn_lbl.add_css_class("tray-group-label");
    let conn_val = gtk4::Label::new(Some("IP / Tailscale"));
    conn_val.add_css_class("tray-group-sub");
    let chev = gtk4::Image::from_icon_name("go-next-symbolic");
    chev.set_pixel_size(14);
    chev.add_css_class("tray-row-icon");
    conn_link_row.append(&conn_lbl);
    conn_link_row.append(&conn_val);
    conn_link_row.append(&chev);
    btn_settings_connect.set_child(Some(&conn_link_row));
    this_dev_card.append(&btn_settings_connect);

    settings_body.append(&this_dev_card);
    settings_view.append(&settings_scroll);
    settings_view.append(&make_sub_footer(&stack));

    // =========================================================
    // VIEW 3: CONNECT SUBVIEW
    // =========================================================
    let connect_view = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    connect_view.append(&make_sub_header("Connect Device", &stack));

    let connect_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();
    let connect_body = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(4)
        .margin_top(6)
        .margin_bottom(12)
        .margin_start(10)
        .margin_end(10)
        .build();
    connect_scroll.set_child(Some(&connect_body));

    let pair_ip_hdr = gtk4::Label::new(Some("PAIR VIA IP / TAILSCALE"));
    pair_ip_hdr.set_halign(gtk4::Align::Start);
    pair_ip_hdr.add_css_class("tray-section-title");
    connect_body.append(&pair_ip_hdr);

    let pair_card = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    pair_card.add_css_class("tray-group-card");
    let ip_row = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Horizontal)
        .spacing(8)
        .margin_top(10)
        .margin_bottom(10)
        .margin_start(12)
        .margin_end(12)
        .build();
    let ip_entry = gtk4::Entry::builder()
        .placeholder_text("100.x.y.z or 192.168.x.x")
        .hexpand(true)
        .build();
    ip_entry.add_css_class("tray-manual-input");
    ip_entry.add_css_class("tray-mono");
    let btn_pair_ip = gtk4::Button::with_label("Connect");
    btn_pair_ip.set_valign(gtk4::Align::Center);
    btn_pair_ip.add_css_class("tray-pill-btn");
    btn_pair_ip.add_css_class("is-primary");
    ip_row.append(&ip_entry);
    ip_row.append(&btn_pair_ip);
    pair_card.append(&ip_row);
    connect_body.append(&pair_card);

    let net_hdr = gtk4::Label::new(Some("THIS DEVICE"));
    net_hdr.set_halign(gtk4::Align::Start);
    net_hdr.add_css_class("tray-section-title");
    connect_body.append(&net_hdr);

    let net_card = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    net_card.add_css_class("tray-group-card");
    let (cn_row1, connect_lan_val) = build_kv_row("LAN IP", "—", false);
    connect_lan_val.add_css_class("tray-mono");
    let (cn_row2, connect_ts_val) = build_kv_row("Tailscale IP", "—", false);
    connect_ts_val.add_css_class("tray-mono");
    let (cn_row3, connect_port_val) = build_kv_row("Port", "—", false);
    connect_port_val.add_css_class("tray-mono");

    let btn_scan = gtk4::Button::new();
    btn_scan.add_css_class("tray-group-btn");
    btn_scan.add_css_class("is-last");
    let scan_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    let scan_lbl = gtk4::Label::new(Some("Scan Local Network"));
    scan_lbl.set_halign(gtk4::Align::Start);
    scan_lbl.set_hexpand(true);
    scan_lbl.add_css_class("tray-group-label");
    let scan_icon = gtk4::Image::from_icon_name("view-refresh-symbolic");
    scan_icon.set_pixel_size(14);
    scan_icon.add_css_class("tray-row-icon");
    scan_row.append(&scan_lbl);
    scan_row.append(&scan_icon);
    btn_scan.set_child(Some(&scan_row));

    net_card.append(&cn_row1);
    net_card.append(&cn_row2);
    net_card.append(&cn_row3);
    net_card.append(&btn_scan);
    connect_body.append(&net_card);

    connect_view.append(&connect_scroll);
    connect_view.append(&make_sub_footer(&stack));

    // =========================================================
    // VIEW 4: RECENT ACTIVITY SUBVIEW
    // =========================================================
    let activity_view = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    activity_view.append(&make_sub_header("Recent Activity", &stack));
    let act_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();
    let history_box = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(6)
        .margin_top(10)
        .margin_bottom(12)
        .margin_start(10)
        .margin_end(10)
        .build();
    act_scroll.set_child(Some(&history_box));
    activity_view.append(&act_scroll);
    activity_view.append(&make_sub_footer(&stack));

    stack.add_named(&main_view, Some("main"));
    stack.add_named(&settings_view, Some("settings"));
    stack.add_named(&connect_view, Some("connect"));
    stack.add_named(&activity_view, Some("activity"));
    stack.set_visible_child_name("main");

    let toast_label = gtk4::Label::new(None);
    toast_label.add_css_class("tray-toast");
    toast_label.set_halign(gtk4::Align::Center);
    toast_label.set_valign(gtk4::Align::End);
    toast_label.set_margin_bottom(50);
    toast_label.set_can_target(false);
    toast_label.set_visible(false);

    overlay.set_child(Some(&stack));
    overlay.add_overlay(&toast_label);
    shell.append(&overlay);
    window.set_content(Some(&shell));

    // =========================================================
    // FALLBACK PORTAL & REFS
    // =========================================================
    let fallback_portal = build_fallback_portal(app, engine.clone(), rt.clone(), is_dark.clone());
    let syncing_switches = Rc::new(RefCell::new(false));
    let selected_device_id = Rc::new(RefCell::new(None));
    let last_snap_cell: Rc<RefCell<Option<UiSnapshot>>> = Rc::new(RefCell::new(None));

    let refs = UiRefs {
        window: window.clone(),
        stack: stack.clone(),
        footer_label,
        footer_dot,
        toast_label,
        pair_box,
        transfer_box,
        devices_box,
        nearby_hdr,
        nearby_box,
        qa_target_label,
        history_box,
        settings_device_val,
        settings_ip_label,
        settings_ip_val,
        connect_lan_val,
        connect_ts_val,
        connect_port_val,
        search_entry: search_entry.clone(),
        btn_clear_search: btn_clear_search.clone(),
        sw_clipboard,
        sw_auto_open,
        sw_sort_cat,
        sw_autostart,
        seg_auto: seg_auto.clone(),
        seg_dark: seg_dark.clone(),
        seg_light: seg_light.clone(),
        syncing_switches: syncing_switches.clone(),
        is_dark: is_dark.clone(),
        selected_device_id: selected_device_id.clone(),
        last_snap: last_snap_cell.clone(),
        actions_popover: actions_popover.clone(),
        actions_box: actions_box.clone(),
        wayland_portal_tx: wayland_portal_tx.clone(),
        fallback_portal: fallback_portal.clone(),
    };

    // =========================================================
    // SIGNALS & EVENT WIRING
    // =========================================================
    {
        let st = stack.clone();
        btn_connect.connect_clicked(move |_| st.set_visible_child_name("connect"));
    }
    {
        let st = stack.clone();
        btn_settings.connect_clicked(move |_| st.set_visible_child_name("settings"));
    }
    {
        let st = stack.clone();
        btn_settings_connect.connect_clicked(move |_| st.set_visible_child_name("connect"));
    }
    {
        let se = search_entry.clone();
        btn_clear_search.connect_clicked(move |_| {
            se.set_text("");
            se.grab_focus();
        });
    }

    {
        let eng = engine.clone();
        let rt_c = rt.clone();
        let entry = ip_entry.clone();
        let trigger = move || {
            let text = entry.text().to_string();
            if text.trim().is_empty() {
                return;
            }
            let eng = eng.clone();
            let entry_c = entry.clone();
            rt_c.spawn(async move {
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

    {
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_scan.connect_clicked(move |_| {
            let eng = eng.clone();
            rt_c.spawn(async move { eng.trigger_scan().await });
        });
    }

    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_copy_settings_ip.connect_clicked(move |_| {
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                let ip = if !snap.tailscale_ip.is_empty() && snap.lan_ip.is_empty() {
                    snap.tailscale_ip.clone()
                } else {
                    snap.lan_ip.clone()
                };
                if !ip.is_empty() {
                    clipboard::set_clipboard_text(&ip);
                    let eng2 = eng.clone();
                    rt_c.spawn(async move { eng2.flash_notice(&format!("Copied {ip}")).await });
                }
            }
        });
    }

    wire_switch(
        &refs.sw_clipboard,
        "auto_clipboard_sync",
        engine.clone(),
        rt.clone(),
        syncing_switches.clone(),
    );
    wire_switch(
        &refs.sw_auto_open,
        "auto_open_received",
        engine.clone(),
        rt.clone(),
        syncing_switches.clone(),
    );
    wire_switch(
        &refs.sw_sort_cat,
        "sort_by_category",
        engine.clone(),
        rt.clone(),
        syncing_switches.clone(),
    );
    wire_switch(
        &refs.sw_autostart,
        "start_on_login",
        engine.clone(),
        rt.clone(),
        syncing_switches.clone(),
    );

    wire_theme_btn(&seg_auto, None, &refs, engine.clone(), rt.clone());
    wire_theme_btn(&seg_dark, Some(true), &refs, engine.clone(), rt.clone());
    wire_theme_btn(&seg_light, Some(false), &refs, engine.clone(), rt.clone());

    // Quick Actions
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_qa_send.connect_clicked(move |_| {
            let target_id = resolve_action_target_id(&refs_c);
            open_send_files_dialog(&refs_c.window, eng.clone(), rt_c.clone(), target_id);
        });
    }
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_qa_clip.connect_clicked(move |_| {
            let target_id = resolve_action_target_id(&refs_c);
            trigger_send_clipboard(eng.clone(), rt_c.clone(), target_id);
        });
    }
    {
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_qa_folder.connect_clicked(move |_| {
            let eng = eng.clone();
            rt_c.spawn(async move {
                let (dir, _) = eng.storage_prefs().await;
                sender::open_path_detached(std::path::Path::new(&dir));
            });
        });
    }

    // Footer Send & Actions
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_footer_send.connect_clicked(move |_| {
            trigger_primary_send(&refs_c, eng.clone(), rt_c.clone());
        });
    }
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        btn_footer_actions.connect_clicked(move |_| {
            if refs_c.actions_popover.is_visible() {
                refs_c.actions_popover.popdown();
            } else {
                open_actions_menu(&refs_c, eng.clone(), rt_c.clone());
            }
        });
    }

    // Full-window DropTarget (no dashed dropzone box)
    let drop_target = gtk4::DropTarget::new(gdk::FileList::static_type(), gdk::DragAction::COPY);
    {
        let win_c = window.clone();
        drop_target.connect_enter(move |_, _, _| {
            win_c.add_css_class("is-drop-active");
            gdk::DragAction::COPY
        });
    }
    {
        let win_c = window.clone();
        drop_target.connect_leave(move |_| {
            win_c.remove_css_class("is-drop-active");
        });
    }
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        drop_target.connect_drop(move |_, val, _, _| {
            refs_c.window.remove_css_class("is-drop-active");
            if let Ok(file_list) = val.get::<gdk::FileList>() {
                let paths: Vec<PathBuf> = file_list
                    .files()
                    .into_iter()
                    .filter_map(|f| f.path())
                    .collect();
                if !paths.is_empty() {
                    let target_id = resolve_action_target_id(&refs_c);
                    dispatch_send_files(eng.clone(), rt_c.clone(), target_id, paths);
                    return true;
                }
            }
            false
        });
    }
    window.add_controller(drop_target);

    window.connect_close_request(|win| {
        win.set_visible(false);
        glib::Propagation::Stop
    });

    // Search entry live filter
    {
        let refs_c = refs.clone();
        let eng_c = engine.clone();
        let rt_c = rt.clone();
        search_entry.connect_changed(move |entry| {
            refs_c
                .btn_clear_search
                .set_visible(!entry.text().trim().is_empty());
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                render_snapshot(&refs_c, snap, eng_c.clone(), rt_c.clone());
            }
        });
    }

    // Keyboard Shortcuts (Raycast style)
    let key_ctl = gtk4::EventControllerKey::new();
    key_ctl.set_propagation_phase(gtk4::PropagationPhase::Capture);
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        key_ctl.connect_key_pressed(move |_, key, _, mods| {
            let ctrl = mods.contains(gdk::ModifierType::CONTROL_MASK);
            let shift = mods.contains(gdk::ModifierType::SHIFT_MASK);
            let on_main = refs_c.stack.visible_child_name().as_deref() == Some("main");

            if key == gdk::Key::Escape {
                if refs_c.actions_popover.is_visible() {
                    refs_c.actions_popover.popdown();
                    return glib::Propagation::Stop;
                }
                if !on_main {
                    refs_c.stack.set_visible_child_name("main");
                    return glib::Propagation::Stop;
                }
                if !refs_c.search_entry.text().is_empty() {
                    refs_c.search_entry.set_text("");
                    return glib::Propagation::Stop;
                }
                refs_c.window.set_visible(false);
                return glib::Propagation::Stop;
            }

            if ctrl && (key == gdk::Key::k || key == gdk::Key::K) && on_main {
                if refs_c.actions_popover.is_visible() {
                    refs_c.actions_popover.popdown();
                } else {
                    open_actions_menu(&refs_c, eng.clone(), rt_c.clone());
                }
                return glib::Propagation::Stop;
            }

            if ctrl && shift && (key == gdk::Key::v || key == gdk::Key::V) {
                let target_id = resolve_action_target_id(&refs_c);
                trigger_send_clipboard(eng.clone(), rt_c.clone(), target_id);
                return glib::Propagation::Stop;
            }

            if ctrl && (key == gdk::Key::d || key == gdk::Key::D) {
                let eng2 = eng.clone();
                rt_c.spawn(async move {
                    let (dir, _) = eng2.storage_prefs().await;
                    sender::open_path_detached(std::path::Path::new(&dir));
                });
                return glib::Propagation::Stop;
            }

            if ctrl && key == gdk::Key::comma {
                refs_c.stack.set_visible_child_name("settings");
                return glib::Propagation::Stop;
            }

            if on_main && !refs_c.actions_popover.is_visible() {
                if key == gdk::Key::Down || key == gdk::Key::Up {
                    move_selection(&refs_c, key == gdk::Key::Down, eng.clone(), rt_c.clone());
                    return glib::Propagation::Stop;
                }
                if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                    && refs_c.search_entry.has_focus()
                {
                    trigger_primary_send(&refs_c, eng.clone(), rt_c.clone());
                    return glib::Propagation::Stop;
                }
            }

            glib::Propagation::Proceed
        });
    }
    window.add_controller(key_ctl);

    clipboard::setup_clipboard_watcher(engine.clone(), rt.clone());

    let app_ref = app.clone();
    let refs_pump = refs.clone();
    let eng_pump = engine.clone();
    let rt_pump = rt.clone();

    glib::MainContext::default().spawn_local(async move {
        while let Ok(ev) = ui_rx.recv().await {
            match ev {
                UiEvent::StateUpdated(snap) => {
                    if let Ok(mut st) = tray_status.lock() {
                        st.paired_online = snap.paired_online_count;
                    }
                    if let Some(ref h) = tray_handle {
                        h.update(|_| {});
                    }
                    if let Some(ref tx) = refs_pump.wayland_portal_tx {
                        let _ = tx.send(PortalCommand::UpdateSnapshot(snap.clone()));
                    }
                    *refs_pump.last_snap.borrow_mut() = Some(snap.clone());
                    render_snapshot(&refs_pump, &snap, eng_pump.clone(), rt_pump.clone());
                }
                UiEvent::SetClipboardText(t) => clipboard::set_clipboard_text(&t),
                UiEvent::SetClipboardImagePng(b) => clipboard::set_clipboard_image_png(&b),
                UiEvent::SetClipboardFiles(p) => clipboard::set_clipboard_files(&p),
                UiEvent::TogglePortal => {
                    toggle_portal(&refs_pump);
                }
                UiEvent::BeamTriggered {
                    label,
                    ext,
                    count,
                    path,
                } => {
                    if let Some(ref tx) = refs_pump.wayland_portal_tx {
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
                    refs_pump.window.set_visible(true);
                    refs_pump.window.present();
                }
                UiEvent::ToggleWindow => {
                    if refs_pump.window.is_visible() {
                        refs_pump.window.set_visible(false);
                    } else {
                        refs_pump.window.set_visible(true);
                        refs_pump.window.present();
                    }
                }
                UiEvent::QuitApp => {
                    if let Some(ref tx) = refs_pump.wayland_portal_tx {
                        let _ = tx.send(PortalCommand::Shutdown);
                    }
                    app_ref.quit();
                }
            }
        }
    });

    if !start_hidden {
        window.present();
    }
    let eng_init = engine.clone();
    rt.spawn(async move {
        eng_init.emit_snapshot().await;
    });
}

fn wire_theme_btn(
    btn: &gtk4::Button,
    pref: Option<bool>,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) {
    let win_c = refs.window.clone();
    let dark_ref = refs.is_dark.clone();
    let s_auto = refs.seg_auto.clone();
    let s_dark = refs.seg_dark.clone();
    let s_light = refs.seg_light.clone();
    btn.connect_clicked(move |_| {
        let resolved_dark = pref.unwrap_or_else(|| adw::StyleManager::default().is_dark());
        *dark_ref.borrow_mut() = resolved_dark;
        apply_theme_class(&win_c, resolved_dark);
        update_segmented_active(&s_auto, &s_dark, &s_light, pref);
        let eng = engine.clone();
        rt.spawn(async move { eng.set_theme_preference(pref).await });
    });
}

fn update_segmented_active(
    seg_auto: &gtk4::Button,
    seg_dark: &gtk4::Button,
    seg_light: &gtk4::Button,
    pref: Option<bool>,
) {
    seg_auto.remove_css_class("is-active");
    seg_dark.remove_css_class("is-active");
    seg_light.remove_css_class("is-active");
    match pref {
        None => seg_auto.add_css_class("is-active"),
        Some(true) => seg_dark.add_css_class("is-active"),
        Some(false) => seg_light.add_css_class("is-active"),
    }
}

fn toggle_portal(refs: &UiRefs) {
    if let Some(ref tx) = refs.wayland_portal_tx {
        let _ = tx.send(PortalCommand::ToggleManualPortal);
    } else if refs.fallback_portal.is_visible() {
        refs.fallback_portal.set_visible(false);
    } else {
        refs.fallback_portal.set_visible(true);
        refs.fallback_portal.present();
    }
}

fn resolve_action_target_id(refs: &UiRefs) -> Option<String> {
    if let Some(id) = refs.selected_device_id.borrow().clone() {
        return Some(id);
    }
    refs.last_snap
        .borrow()
        .as_ref()
        .and_then(|s| s.active_target_id.clone())
}

fn selected_device<'a>(refs: &UiRefs, snap: &'a UiSnapshot) -> Option<&'a EnrichedDevice> {
    let sel = refs.selected_device_id.borrow().clone();
    if let Some(ref id) = sel {
        if let Some(d) = snap.devices.iter().find(|d| &d.record.device_id == id) {
            return Some(d);
        }
    }
    if let Some(ref id) = snap.active_target_id {
        if let Some(d) = snap.devices.iter().find(|d| &d.record.device_id == id) {
            return Some(d);
        }
    }
    snap.devices.iter().find(|d| d.record.paired && d.record.online)
}

fn move_selection(refs: &UiRefs, down: bool, engine: Arc<AppEngine>, rt: tokio::runtime::Handle) {
    let snap_opt = refs.last_snap.borrow().clone();
    let Some(snap) = snap_opt else {
        return;
    };
    let query = refs.search_entry.text().trim().to_ascii_lowercase();
    let filtered = filter_devices(&snap.devices, &query);
    let mut ordered_ids: Vec<String> = Vec::new();
    for d in filtered.iter().filter(|d| d.record.paired && d.record.online) {
        ordered_ids.push(d.record.device_id.clone());
    }
    for d in filtered.iter().filter(|d| d.record.paired && !d.record.online) {
        ordered_ids.push(d.record.device_id.clone());
    }
    for d in filtered.iter().filter(|d| !d.record.paired && d.record.online) {
        ordered_ids.push(d.record.device_id.clone());
    }
    if ordered_ids.is_empty() {
        return;
    }
    let cur = refs.selected_device_id.borrow().clone();
    let next_idx = match cur.and_then(|c| ordered_ids.iter().position(|id| id == &c)) {
        Some(idx) if down => (idx + 1) % ordered_ids.len(),
        Some(idx) => {
            if idx == 0 {
                ordered_ids.len() - 1
            } else {
                idx - 1
            }
        }
        None => 0,
    };
    *refs.selected_device_id.borrow_mut() = Some(ordered_ids[next_idx].clone());
    render_snapshot(refs, &snap, engine, rt);
}

fn trigger_primary_send(refs: &UiRefs, engine: Arc<AppEngine>, rt: tokio::runtime::Handle) {
    let snap_opt = refs.last_snap.borrow().clone();
    let Some(snap) = snap_opt else {
        return;
    };
    if let Some(dev) = selected_device(refs, &snap) {
        if dev.record.paired && dev.record.online {
            open_send_files_dialog(
                &refs.window,
                engine,
                rt,
                Some(dev.record.device_id.clone()),
            );
            return;
        }
        if !dev.record.paired && dev.record.online {
            let rec = dev.record.clone();
            rt.spawn(async move {
                match sender::request_pair(&engine, &rec).await {
                    Ok(m) => engine.flash_notice(&m).await,
                    Err(e) => engine.flash_notice(&e).await,
                }
            });
            return;
        }
    }
    rt.spawn(async move { engine.flash_notice("Pair with an online device first").await });
}

fn open_send_files_dialog(
    win: &adw::ApplicationWindow,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    target_id: Option<String>,
) {
    let dialog = gtk4::FileDialog::builder()
        .title("Select Files to Send")
        .modal(true)
        .build();
    dialog.open_multiple(Some(win), gio::Cancellable::NONE, move |res| {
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
                dispatch_send_files(engine.clone(), rt.clone(), target_id.clone(), paths);
            }
        }
    });
}

fn open_send_folder_dialog(
    win: &adw::ApplicationWindow,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    target_id: Option<String>,
) {
    let dialog = gtk4::FileDialog::builder()
        .title("Select Folder to Send")
        .modal(true)
        .build();
    dialog.select_folder(Some(win), gio::Cancellable::NONE, move |res| {
        if let Ok(folder) = res {
            if let Some(p) = folder.path() {
                dispatch_send_files(engine.clone(), rt.clone(), target_id.clone(), vec![p]);
            }
        }
    });
}

fn trigger_send_clipboard(
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    target_id: Option<String>,
) {
    if let Some(display) = gdk::Display::default() {
        display
            .clipboard()
            .read_text_async(gio::Cancellable::NONE, move |res| {
                if let Ok(Some(gstr)) = res {
                    let text = gstr.to_string();
                    let eng2 = engine.clone();
                    rt.spawn(async move {
                        let peer = match target_id {
                            Some(id) => eng2.find_device(&id).await,
                            None => eng2.active_target_device().await,
                        };
                        let Some(peer) = peer else {
                            eng2.flash_notice("Pair with a device first").await;
                            return;
                        };
                        if !peer.paired {
                            eng2.flash_notice("Pair with this device first").await;
                            return;
                        }
                        match sender::send_clipboard_text(&eng2, &peer, &text, false).await {
                            Ok(()) => {
                                eng2.flash_notice(&format!("Clipboard sent to {}", peer.name))
                                    .await
                            }
                            Err(e) => eng2.flash_notice(&e).await,
                        }
                    });
                } else {
                    let eng2 = engine.clone();
                    rt.spawn(async move { eng2.flash_notice("Clipboard has no text").await });
                }
            });
    }
}

fn make_menu_item(
    icon_name: &str,
    label_text: &str,
    badge: Option<&str>,
) -> gtk4::Button {
    let btn = gtk4::Button::new();
    btn.add_css_class("tray-menu-item");
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 9);
    let icon = gtk4::Image::from_icon_name(icon_name);
    icon.set_pixel_size(14);
    icon.add_css_class("tray-row-icon");
    let lbl = gtk4::Label::new(Some(label_text));
    lbl.set_halign(gtk4::Align::Start);
    lbl.set_hexpand(true);
    lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    row.append(&icon);
    row.append(&lbl);
    if let Some(b) = badge {
        let bl = gtk4::Label::new(Some(b));
        bl.add_css_class("tray-menu-badge");
        row.append(&bl);
    }
    btn.set_child(Some(&row));
    btn
}

fn open_actions_menu(refs: &UiRefs, engine: Arc<AppEngine>, rt: tokio::runtime::Handle) {
    clear_children(&refs.actions_box);
    let snap_opt = refs.last_snap.borrow().clone();
    let Some(snap) = snap_opt else {
        return;
    };
    let dev_opt = selected_device(refs, &snap).cloned();
    let mut has_top_items = false;

    if let Some(ref dev) = dev_opt {
        if dev.record.paired && dev.record.online {
            has_top_items = true;
            let b_files = make_menu_item("document-send-symbolic", "Send Files…", None);
            {
                let pop = refs.actions_popover.clone();
                let win = refs.window.clone();
                let eng = engine.clone();
                let rt_c = rt.clone();
                let id = dev.record.device_id.clone();
                b_files.connect_clicked(move |_| {
                    pop.popdown();
                    open_send_files_dialog(&win, eng.clone(), rt_c.clone(), Some(id.clone()));
                });
            }
            refs.actions_box.append(&b_files);

            let b_folder = make_menu_item("folder-symbolic", "Send Folder…", None);
            {
                let pop = refs.actions_popover.clone();
                let win = refs.window.clone();
                let eng = engine.clone();
                let rt_c = rt.clone();
                let id = dev.record.device_id.clone();
                b_folder.connect_clicked(move |_| {
                    pop.popdown();
                    open_send_folder_dialog(&win, eng.clone(), rt_c.clone(), Some(id.clone()));
                });
            }
            refs.actions_box.append(&b_folder);

            let b_clip = make_menu_item("edit-paste-symbolic", "Send Clipboard", None);
            {
                let pop = refs.actions_popover.clone();
                let eng = engine.clone();
                let rt_c = rt.clone();
                let id = dev.record.device_id.clone();
                b_clip.connect_clicked(move |_| {
                    pop.popdown();
                    trigger_send_clipboard(eng.clone(), rt_c.clone(), Some(id.clone()));
                });
            }
            refs.actions_box.append(&b_clip);

            if snap.active_target_id.as_deref() != Some(&dev.record.device_id) {
                let b_target = make_menu_item("emblem-default-symbolic", "Set as Portal Target", None);
                let pop = refs.actions_popover.clone();
                let eng = engine.clone();
                let rt_c = rt.clone();
                let id = dev.record.device_id.clone();
                let name = dev.record.name.clone();
                b_target.connect_clicked(move |_| {
                    pop.popdown();
                    let eng2 = eng.clone();
                    let id2 = id.clone();
                    let name2 = name.clone();
                    rt_c.spawn(async move {
                        eng2.set_active_target(&id2).await;
                        eng2.flash_notice(&format!("{name2} set as Portal target"))
                            .await;
                    });
                });
                refs.actions_box.append(&b_target);
            }
        } else if !dev.record.paired && dev.record.online {
            has_top_items = true;
            let b_pair = make_menu_item(
                "network-wireless-symbolic",
                &format!("Pair with {}", dev.record.name),
                None,
            );
            let pop = refs.actions_popover.clone();
            let eng = engine.clone();
            let rt_c = rt.clone();
            let rec = dev.record.clone();
            b_pair.connect_clicked(move |_| {
                pop.popdown();
                let eng2 = eng.clone();
                let rec2 = rec.clone();
                rt_c.spawn(async move {
                    match sender::request_pair(&eng2, &rec2).await {
                        Ok(m) => eng2.flash_notice(&m).await,
                        Err(e) => eng2.flash_notice(&e).await,
                    }
                });
            });
            refs.actions_box.append(&b_pair);
        }
    }

    if has_top_items {
        let div = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        div.add_css_class("tray-menu-divider");
        refs.actions_box.append(&div);
    }

    let b_connect = make_menu_item("network-wireless-symbolic", "Connect Manually", None);
    {
        let pop = refs.actions_popover.clone();
        let st = refs.stack.clone();
        b_connect.connect_clicked(move |_| {
            pop.popdown();
            st.set_visible_child_name("connect");
        });
    }
    refs.actions_box.append(&b_connect);

    let act_badge = if snap.history.is_empty() {
        None
    } else {
        Some(snap.history.len().to_string())
    };
    let b_activity = make_menu_item(
        "document-open-recent-symbolic",
        "Recent Activity",
        act_badge.as_deref(),
    );
    {
        let pop = refs.actions_popover.clone();
        let st = refs.stack.clone();
        b_activity.connect_clicked(move |_| {
            pop.popdown();
            st.set_visible_child_name("activity");
        });
    }
    refs.actions_box.append(&b_activity);

    let b_portal = make_menu_item("go-up-symbolic", "Toggle Top-Edge Portal", None);
    {
        let refs_c = refs.clone();
        b_portal.connect_clicked(move |_| {
            refs_c.actions_popover.popdown();
            toggle_portal(&refs_c);
        });
    }
    refs.actions_box.append(&b_portal);

    let b_refresh = make_menu_item("view-refresh-symbolic", "Refresh Devices", None);
    {
        let pop = refs.actions_popover.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        b_refresh.connect_clicked(move |_| {
            pop.popdown();
            let eng2 = eng.clone();
            rt_c.spawn(async move { eng2.trigger_scan().await });
        });
    }
    refs.actions_box.append(&b_refresh);

    let b_settings = make_menu_item("emblem-system-symbolic", "Settings", None);
    {
        let pop = refs.actions_popover.clone();
        let st = refs.stack.clone();
        b_settings.connect_clicked(move |_| {
            pop.popdown();
            st.set_visible_child_name("settings");
        });
    }
    refs.actions_box.append(&b_settings);

    let div2 = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
    div2.add_css_class("tray-menu-divider");
    refs.actions_box.append(&div2);

    if let Some(ref dev) = dev_opt {
        if dev.record.paired {
            let b_unpair = make_menu_item(
                "user-trash-symbolic",
                &format!("Unpair {}", dev.record.name),
                None,
            );
            let pop = refs.actions_popover.clone();
            let eng = engine.clone();
            let rt_c = rt.clone();
            let id = dev.record.device_id.clone();
            let name = dev.record.name.clone();
            b_unpair.connect_clicked(move |_| {
                pop.popdown();
                let eng2 = eng.clone();
                let id2 = id.clone();
                let name2 = name.clone();
                rt_c.spawn(async move {
                    sender::send_unpair(&eng2, &id2).await;
                    eng2.unpair_local(&id2).await;
                    eng2.flash_notice(&format!("Unpaired {name2}")).await;
                });
            });
            refs.actions_box.append(&b_unpair);
        }
    }

    let b_hide = make_menu_item("window-minimize-symbolic", "Hide to Tray", None);
    {
        let pop = refs.actions_popover.clone();
        let win = refs.window.clone();
        b_hide.connect_clicked(move |_| {
            pop.popdown();
            win.set_visible(false);
        });
    }
    refs.actions_box.append(&b_hide);

    let b_quit = make_menu_item("system-shutdown-symbolic", "Quit Vela", None);
    {
        let pop = refs.actions_popover.clone();
        let ui_tx = engine.ui_sender();
        b_quit.connect_clicked(move |_| {
            pop.popdown();
            let _ = ui_tx.send_blocking(UiEvent::QuitApp);
        });
    }
    refs.actions_box.append(&b_quit);

    refs.actions_popover.popup();
}

fn build_setting_row(title: &str, is_last: bool) -> (gtk4::Box, gtk4::Switch) {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    row.add_css_class("tray-group-row");
    if is_last {
        row.add_css_class("is-last");
    }

    let t = gtk4::Label::new(Some(title));
    t.set_halign(gtk4::Align::Start);
    t.set_hexpand(true);
    t.add_css_class("tray-group-label");

    let sw = gtk4::Switch::builder()
        .valign(gtk4::Align::Center)
        .vexpand(false)
        .build();
    row.append(&t);
    row.append(&sw);
    (row, sw)
}

fn build_kv_row(key: &str, val: &str, is_last: bool) -> (gtk4::Box, gtk4::Label) {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    row.add_css_class("tray-group-row");
    if is_last {
        row.add_css_class("is-last");
    }
    let k = gtk4::Label::new(Some(key));
    k.set_halign(gtk4::Align::Start);
    k.set_hexpand(true);
    k.add_css_class("tray-group-label");
    let v = gtk4::Label::new(Some(val));
    v.set_halign(gtk4::Align::End);
    v.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    v.add_css_class("tray-group-val");
    row.append(&k);
    row.append(&v);
    (row, v)
}

fn wire_switch(
    sw: &gtk4::Switch,
    key: &'static str,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
    guard: Rc<RefCell<bool>>,
) {
    sw.connect_state_set(move |_, active| {
        if *guard.borrow() {
            return glib::Propagation::Proceed;
        }
        let eng = engine.clone();
        rt.spawn(async move { eng.set_bool_setting(key, active).await });
        glib::Propagation::Proceed
    });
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

fn device_icon_name(kind: DeviceKind) -> &'static str {
    match kind {
        DeviceKind::Phone => "phone-symbolic",
        DeviceKind::Server => "network-server-symbolic",
        DeviceKind::Pc => "computer-symbolic",
    }
}

fn filter_devices<'a>(devices: &'a [EnrichedDevice], query: &str) -> Vec<&'a EnrichedDevice> {
    devices
        .iter()
        .filter(|d| {
            if query.is_empty() {
                true
            } else {
                d.record.name.to_ascii_lowercase().contains(query)
                    || d.record.lan_ip.to_ascii_lowercase().contains(query)
                    || d.record.tailscale_ip.to_ascii_lowercase().contains(query)
            }
        })
        .collect()
}

fn build_paired_online_row(
    dev: &EnrichedDevice,
    is_selected: bool,
    is_portal_target: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
    row.add_css_class("tray-row");
    row.add_css_class("tray-device-row");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = gtk4::Image::from_icon_name(device_icon_name(dev.record.kind));
    icon.set_pixel_size(17);
    icon.set_valign(gtk4::Align::Center);
    icon.add_css_class("tray-row-icon");
    row.append(&icon);

    let copy = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    copy.set_hexpand(true);
    copy.set_valign(gtk4::Align::Center);

    let name_lbl = gtk4::Label::new(Some(&dev.record.name));
    name_lbl.set_halign(gtk4::Align::Start);
    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    name_lbl.add_css_class("tray-row-title");
    copy.append(&name_lbl);

    let meta_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 5);
    let dot = gtk4::Label::new(Some("●"));
    dot.add_css_class("tray-dot-online");
    let route_txt = match dev.route {
        PeerRoute::Lan => "LAN",
        PeerRoute::Tailscale => "Tailscale",
        PeerRoute::Offline => "Offline",
    };
    let meta_lbl = gtk4::Label::new(Some(route_txt));
    meta_lbl.add_css_class("tray-row-meta");
    meta_row.append(&dot);
    meta_row.append(&meta_lbl);
    copy.append(&meta_row);
    row.append(&copy);

    if is_portal_target {
        let badge = gtk4::Label::new(Some("Portal"));
        badge.add_css_class("tray-portal-badge");
        badge.set_valign(gtk4::Align::Center);
        row.append(&badge);
    }

    // Left-click: single = select & set active portal target; double = send files
    let click1 = gtk4::GestureClick::new();
    click1.set_button(1);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click1.connect_pressed(move |_, n_press, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            if n_press >= 2 {
                open_send_files_dialog(&refs_c.window, eng.clone(), rt_c.clone(), Some(id.clone()));
            } else {
                let eng2 = eng.clone();
                let id2 = id.clone();
                rt_c.spawn(async move { eng2.set_active_target(&id2).await });
                if let Some(ref snap) = *refs_c.last_snap.borrow() {
                    render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
                }
            }
        });
    }
    row.add_controller(click1);

    // Right-click: select & open Actions popover
    let click3 = gtk4::GestureClick::new();
    click3.set_button(3);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click3.connect_pressed(move |_, _, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
            }
            open_actions_menu(&refs_c, eng.clone(), rt_c.clone());
        });
    }
    row.add_controller(click3);

    row
}

fn build_paired_offline_row(
    dev: &EnrichedDevice,
    is_selected: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
    row.add_css_class("tray-row");
    row.add_css_class("tray-offline-row");
    row.add_css_class("is-offline");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = gtk4::Image::from_icon_name(device_icon_name(dev.record.kind));
    icon.set_pixel_size(16);
    icon.set_valign(gtk4::Align::Center);
    icon.add_css_class("tray-row-icon");
    row.append(&icon);

    let name_lbl = gtk4::Label::new(Some(&dev.record.name));
    name_lbl.set_halign(gtk4::Align::Start);
    name_lbl.set_hexpand(true);
    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    name_lbl.add_css_class("tray-row-title");
    row.append(&name_lbl);

    let off_lbl = gtk4::Label::new(Some("Offline"));
    off_lbl.add_css_class("tray-offline-label");
    off_lbl.set_valign(gtk4::Align::Center);
    row.append(&off_lbl);

    let click1 = gtk4::GestureClick::new();
    click1.set_button(1);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click1.connect_pressed(move |_, _, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
            }
        });
    }
    row.add_controller(click1);

    let click3 = gtk4::GestureClick::new();
    click3.set_button(3);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click3.connect_pressed(move |_, _, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
            }
            open_actions_menu(&refs_c, eng.clone(), rt_c.clone());
        });
    }
    row.add_controller(click3);

    row
}

fn build_nearby_row(
    dev: &EnrichedDevice,
    is_selected: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
    row.add_css_class("tray-row");
    row.add_css_class("tray-device-row");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = gtk4::Image::from_icon_name(device_icon_name(dev.record.kind));
    icon.set_pixel_size(17);
    icon.set_valign(gtk4::Align::Center);
    icon.add_css_class("tray-row-icon");
    row.append(&icon);

    let copy = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    copy.set_hexpand(true);
    copy.set_valign(gtk4::Align::Center);
    let name_lbl = gtk4::Label::new(Some(&dev.record.name));
    name_lbl.set_halign(gtk4::Align::Start);
    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    name_lbl.add_css_class("tray-row-title");
    let meta_lbl = gtk4::Label::new(Some("Nearby"));
    meta_lbl.set_halign(gtk4::Align::Start);
    meta_lbl.add_css_class("tray-row-meta");
    copy.append(&name_lbl);
    copy.append(&meta_lbl);
    row.append(&copy);

    let btn_pair = gtk4::Button::with_label("Pair");
    btn_pair.add_css_class("tray-pill-btn");
    btn_pair.set_valign(gtk4::Align::Center);
    let peer_rec: DeviceRecord = dev.record.clone();
    let eng_p = engine.clone();
    let rt_p = rt.clone();
    btn_pair.connect_clicked(move |_| {
        let eng2 = eng_p.clone();
        let rec2 = peer_rec.clone();
        rt_p.spawn(async move {
            match sender::request_pair(&eng2, &rec2).await {
                Ok(m) => eng2.flash_notice(&m).await,
                Err(e) => eng2.flash_notice(&e).await,
            }
        });
    });
    row.append(&btn_pair);

    let click1 = gtk4::GestureClick::new();
    click1.set_button(1);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click1.connect_pressed(move |_, _, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            if let Some(ref snap) = *refs_c.last_snap.borrow() {
                render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
            }
        });
    }
    row.add_controller(click1);

    row
}

fn render_snapshot(
    refs: &UiRefs,
    snap: &UiSnapshot,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) {
    // Footer status
    if snap.paired_online_count > 0 {
        refs.footer_dot.remove_css_class("tray-dot-muted");
        refs.footer_dot.add_css_class("tray-dot-online");
        refs.footer_label.set_text(&format!(
            "{} · {} online",
            snap.self_name, snap.paired_online_count
        ));
    } else {
        refs.footer_dot.remove_css_class("tray-dot-online");
        refs.footer_dot.add_css_class("tray-dot-muted");
        let ip_part = if !snap.lan_ip.is_empty() {
            snap.lan_ip.as_str()
        } else if !snap.tailscale_ip.is_empty() {
            snap.tailscale_ip.as_str()
        } else {
            "Offline"
        };
        refs.footer_label
            .set_text(&format!("{} · {}", snap.self_name, ip_part));
    }

    // Settings & Connect Device Info
    refs.settings_device_val.set_text(&snap.self_name);
    if !snap.lan_ip.is_empty() {
        refs.settings_ip_label.set_text("LAN IP");
        refs.settings_ip_val.set_text(&snap.lan_ip);
    } else if !snap.tailscale_ip.is_empty() {
        refs.settings_ip_label.set_text("Tailscale IP");
        refs.settings_ip_val.set_text(&snap.tailscale_ip);
    } else {
        refs.settings_ip_label.set_text("LAN IP");
        refs.settings_ip_val.set_text("—");
    }
    refs.connect_lan_val
        .set_text(if snap.lan_ip.is_empty() { "—" } else { &snap.lan_ip });
    refs.connect_ts_val
        .set_text(if snap.tailscale_ip.is_empty() { "—" } else { &snap.tailscale_ip });
    refs.connect_port_val.set_text(&snap.http_port.to_string());

    // Theme
    let resolved_dark = snap
        .dark_theme
        .unwrap_or_else(|| adw::StyleManager::default().is_dark());
    if *refs.is_dark.borrow() != resolved_dark {
        *refs.is_dark.borrow_mut() = resolved_dark;
        apply_theme_class(&refs.window, resolved_dark);
    }
    update_segmented_active(&refs.seg_auto, &refs.seg_dark, &refs.seg_light, snap.dark_theme);

    *refs.syncing_switches.borrow_mut() = true;
    refs.sw_clipboard.set_active(snap.auto_clipboard_sync);
    refs.sw_auto_open.set_active(snap.auto_open_received);
    refs.sw_sort_cat.set_active(snap.sort_by_category);
    refs.sw_autostart.set_active(snap.start_on_login);
    *refs.syncing_switches.borrow_mut() = false;

    // Floating Toast
    if let Some(ref msg) = snap.notice {
        refs.toast_label.set_text(msg);
        refs.toast_label.set_visible(true);
    } else {
        refs.toast_label.set_visible(false);
    }

    // Inline Pair Banner
    clear_children(&refs.pair_box);
    if let Some(ref pp) = snap.pending_pair {
        refs.pair_box.set_visible(true);
        let heading = gtk4::Label::new(Some(match pp.direction {
            PairDirection::Incoming => format!("{} wants to pair", pp.peer_name),
            PairDirection::Outgoing => format!("Waiting for {} to confirm", pp.peer_name),
        }
        .as_str()));
        heading.add_css_class("tray-row-title");
        heading.set_halign(gtk4::Align::Center);
        let code_lbl = gtk4::Label::new(Some(&pp.code));
        code_lbl.add_css_class("tray-pair-code");
        code_lbl.add_css_class("tray-mono");
        code_lbl.set_halign(gtk4::Align::Center);
        refs.pair_box.append(&heading);
        refs.pair_box.append(&code_lbl);

        let btns = gtk4::Box::builder()
            .orientation(gtk4::Orientation::Horizontal)
            .spacing(8)
            .halign(gtk4::Align::Center)
            .build();
        if pp.direction == PairDirection::Incoming {
            let btn_acc = gtk4::Button::with_label("Accept");
            btn_acc.add_css_class("tray-pill-btn");
            btn_acc.add_css_class("is-primary");
            let btn_dec = gtk4::Button::with_label("Decline");
            btn_dec.add_css_class("tray-pill-btn");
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
            btn_cancel.add_css_class("tray-pill-btn");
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

    // Inline Active Transfer Banner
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
        lbl.add_css_class("tray-row-meta");
        top.append(&lbl);
        if tr.direction == "Sending" {
            let btn_cancel = gtk4::Button::with_label("Cancel");
            btn_cancel.add_css_class("tray-pill-btn");
            let eng = engine.clone();
            let rt_c = rt.clone();
            btn_cancel.connect_clicked(move |_| {
                let eng = eng.clone();
                rt_c.spawn(async move { eng.cancel_active_outgoing().await });
            });
            top.append(&btn_cancel);
        }
        let bar = gtk4::ProgressBar::new();
        bar.add_css_class("tray-progress");
        bar.set_fraction((tr.pct as f64 / 100.0).clamp(0.0, 1.0));
        refs.transfer_box.append(&top);
        refs.transfer_box.append(&bar);
    } else {
        refs.transfer_box.set_visible(false);
    }

    // Ensure selected_device_id stays valid
    let current_sel = refs.selected_device_id.borrow().clone();
    let sel_valid = current_sel
        .as_ref()
        .is_some_and(|id| snap.devices.iter().any(|d| &d.record.device_id == id));
    if !sel_valid {
        let fallback_id = snap
            .active_target_id
            .clone()
            .filter(|id| snap.devices.iter().any(|d| &d.record.device_id == id))
            .or_else(|| {
                snap.devices
                    .iter()
                    .find(|d| d.record.paired && d.record.online)
                    .or_else(|| snap.devices.first())
                    .map(|d| d.record.device_id.clone())
            });
        *refs.selected_device_id.borrow_mut() = fallback_id;
    }
    let selected_id = refs.selected_device_id.borrow().clone();

    // Update Quick Action target label
    let qa_target = selected_device(refs, snap)
        .filter(|d| d.record.paired)
        .map(|d| d.record.name.as_str())
        .unwrap_or("No device");
    refs.qa_target_label.set_text(qa_target);
    refs.qa_target_label.set_visible(true);

    // Render DEVICES (Paired Online + Paired Offline) and NEARBY (Unpaired Online)
    let query = refs.search_entry.text().trim().to_ascii_lowercase();
    let filtered = filter_devices(&snap.devices, &query);
    let paired_online: Vec<&EnrichedDevice> = filtered
        .iter()
        .copied()
        .filter(|d| d.record.paired && d.record.online)
        .collect();
    let paired_offline: Vec<&EnrichedDevice> = filtered
        .iter()
        .copied()
        .filter(|d| d.record.paired && !d.record.online)
        .collect();
    let nearby_online: Vec<&EnrichedDevice> = filtered
        .iter()
        .copied()
        .filter(|d| !d.record.paired && d.record.online)
        .collect();

    clear_children(&refs.devices_box);
    if paired_online.is_empty() && paired_offline.is_empty() {
        let msg = if query.is_empty() {
            "No paired devices yet"
        } else {
            "No devices match your search"
        };
        let empty = gtk4::Label::new(Some(msg));
        empty.set_halign(gtk4::Align::Start);
        empty.add_css_class("tray-empty-row");
        refs.devices_box.append(&empty);
    } else {
        for dev in paired_online {
            let is_sel = selected_id.as_deref() == Some(&dev.record.device_id);
            let is_portal = snap.active_target_id.as_deref() == Some(&dev.record.device_id);
            refs.devices_box.append(&build_paired_online_row(
                dev,
                is_sel,
                is_portal,
                refs,
                engine.clone(),
                rt.clone(),
            ));
        }
        for dev in paired_offline {
            let is_sel = selected_id.as_deref() == Some(&dev.record.device_id);
            refs.devices_box.append(&build_paired_offline_row(
                dev,
                is_sel,
                refs,
                engine.clone(),
                rt.clone(),
            ));
        }
    }

    clear_children(&refs.nearby_box);
    if nearby_online.is_empty() {
        refs.nearby_hdr.set_visible(false);
        refs.nearby_box.set_visible(false);
    } else {
        refs.nearby_hdr.set_visible(true);
        refs.nearby_box.set_visible(true);
        for dev in nearby_online {
            let is_sel = selected_id.as_deref() == Some(&dev.record.device_id);
            refs.nearby_box.append(&build_nearby_row(
                dev,
                is_sel,
                refs,
                engine.clone(),
                rt.clone(),
            ));
        }
    }

    // Render Recent Activity Subview
    clear_children(&refs.history_box);
    if snap.history.is_empty() {
        let empty = gtk4::Label::new(Some("No recent transfers yet."));
        empty.set_halign(gtk4::Align::Start);
        empty.add_css_class("tray-empty-row");
        refs.history_box.append(&empty);
    } else {
        let card = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
        card.add_css_class("tray-group-card");
        let items: Vec<_> = snap.history.iter().take(15).collect();
        let total = items.len();
        for (idx, item) in items.into_iter().enumerate() {
            let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
            row.add_css_class("tray-hist-row");
            if idx + 1 == total {
                row.add_css_class("is-last");
            }

            let glyph = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
            glyph.add_css_class("tray-hist-glyph");
            glyph.set_valign(gtk4::Align::Center);
            glyph.set_halign(gtk4::Align::Center);
            let icon_name = match item.kind {
                TransferKind::Clipboard => "edit-paste-symbolic",
                TransferKind::Image => "image-x-generic-symbolic",
                _ => "text-x-generic-symbolic",
            };
            let g_img = gtk4::Image::from_icon_name(icon_name);
            g_img.set_pixel_size(15);
            g_img.set_valign(gtk4::Align::Center);
            g_img.set_halign(gtk4::Align::Center);
            g_img.set_vexpand(true);
            glyph.append(&g_img);
            row.append(&glyph);

            let col = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
            col.set_hexpand(true);
            col.set_valign(gtk4::Align::Center);
            let display_title = if item.kind == TransferKind::Clipboard {
                item.text_preview
                    .as_deref()
                    .unwrap_or(&item.filename)
            } else {
                &item.filename
            };
            let title = gtk4::Label::new(Some(display_title));
            title.set_halign(gtk4::Align::Start);
            title.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
            title.add_css_class("tray-group-label");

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
            sub.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            sub.add_css_class("tray-group-sub");
            col.append(&title);
            col.append(&sub);
            row.append(&col);

            let acts = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
            acts.set_valign(gtk4::Align::Center);
            if let Some(ref sp) = item.saved_path {
                let btn_open = gtk4::Button::with_label("Open");
                btn_open.add_css_class("tray-pill-btn");
                let sp_c = sp.clone();
                btn_open.connect_clicked(move |_| {
                    sender::open_path_detached(std::path::Path::new(&sp_c));
                });
                acts.append(&btn_open);

                let btn_dir = make_icon_btn("folder-symbolic", "Show in Folder", true);
                let sp_c2 = sp.clone();
                let drop_c = snap.drop_dir.clone();
                btn_dir.connect_clicked(move |_| {
                    sender::reveal_in_folder(std::path::Path::new(&sp_c2), &drop_c);
                });
                acts.append(&btn_dir);
            }
            if item.kind == TransferKind::Clipboard {
                if let Some(ref txt) = item.text_preview {
                    let btn_cp = make_icon_btn("edit-copy-symbolic", "Copy text", true);
                    let t = txt.clone();
                    let eng2 = engine.clone();
                    let rt2 = rt.clone();
                    btn_cp.connect_clicked(move |_| {
                        clipboard::set_clipboard_text(&t);
                        let eng3 = eng2.clone();
                        rt2.spawn(async move { eng3.flash_notice("Copied · Ctrl+V").await });
                    });
                    acts.append(&btn_cp);
                }
            }
            row.append(&acts);
            card.append(&row);
        }
        refs.history_box.append(&card);
    }
}

fn build_fallback_portal(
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
