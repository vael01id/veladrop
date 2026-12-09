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
use crate::state::{now_ms, AppEngine, EnrichedDevice, UiEvent, UiSnapshot};
use crate::tray::TrayStatus;

#[derive(Clone)]
struct UiRefs {
    window: adw::ApplicationWindow,
    stack: gtk4::Stack,
    footer_guest_label: gtk4::Label,
    sw_guest: gtk4::Switch,
    toast_label: gtk4::Label,
    pair_box: gtk4::Box,
    guest_box: gtk4::Box,
    transfer_box: gtk4::Box,
    devices_box: gtk4::Box,
    nearby_hdr: gtk4::Label,
    nearby_box: gtk4::Box,
    qa_target_label: gtk4::Label,
    qa_send_icon: gtk4::Image,
    qa_clip_icon: gtk4::Image,
    qa_folder_icon: gtk4::Image,
    hdr_qr_icon: gtk4::Image,
    hdr_settings_icon: gtk4::Image,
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
    keyboard_nav_active: Rc<RefCell<bool>>,
    last_snap: Rc<RefCell<Option<UiSnapshot>>>,
    actions_popover: gtk4::Popover,
    actions_box: gtk4::Box,
    wayland_portal_tx: Option<std::sync::mpsc::Sender<PortalCommand>>,
    fallback_portal: gtk4::Window,
}

fn lucide_inner_paths(name: &str) -> &'static str {
    match name {
        "qr-code" => concat!(
            r#"<rect width="5" height="5" x="3" y="3" rx="1"/>"#,
            r#"<rect width="5" height="5" x="16" y="3" rx="1"/>"#,
            r#"<rect width="5" height="5" x="3" y="16" rx="1"/>"#,
            r#"<path d="M21 16h-3a2 2 0 0 0-2 2v3"/>"#,
            r#"<path d="M21 21v.01"/><path d="M12 7v3a2 2 0 0 1-2 2H7"/>"#,
            r#"<path d="M3 12h.01"/><path d="M12 3h.01"/><path d="M12 16v.01"/>"#,
            r#"<path d="M16 12h1"/><path d="M21 12v.01"/><path d="M12 21v-1"/>"#
        ),
        "settings" => concat!(
            r#"<path d="M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z"/>"#,
            r#"<circle cx="12" cy="12" r="3"/>"#
        ),
        "smartphone" => concat!(
            r#"<rect width="14" height="20" x="5" y="2" rx="2" ry="2"/>"#,
            r#"<path d="M12 18h.01"/>"#
        ),
        "laptop" => concat!(
            r#"<path d="M20 16V7a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v9m16 0H4m16 0 1.28 2.55a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45L4 16"/>"#
        ),
        "server" => concat!(
            r#"<rect width="20" height="8" x="2" y="2" rx="2" ry="2"/>"#,
            r#"<rect width="20" height="8" x="2" y="14" rx="2" ry="2"/>"#,
            r#"<line x1="6" x2="6.01" y1="6" y2="6"/>"#,
            r#"<line x1="6" x2="6.01" y1="18" y2="18"/>"#
        ),
        "upload" => concat!(
            r#"<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>"#,
            r#"<polyline points="17 8 12 3 7 8"/>"#,
            r#"<line x1="12" x2="12" y1="3" y2="15"/>"#
        ),
        "clipboard" => concat!(
            r#"<rect width="8" height="4" x="8" y="2" rx="1" ry="1"/>"#,
            r#"<path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2"/>"#
        ),
        "folder" => concat!(
            r#"<path d="M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z"/>"#
        ),
        "folder-open" => concat!(
            r#"<path d="m6 14 1.5-2.9A2 2 0 0 1 9.24 10H20a2 2 0 0 1 1.94 2.5l-1.54 6a2 2 0 0 1-1.95 1.5H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H18a2 2 0 0 1 2 2v2"/>"#
        ),
        "arrow-left" => r#"<path d="m12 19-7-7 7-7"/><path d="M19 12H5"/>"#,
        "x" => r#"<path d="M18 6 6 18"/><path d="m6 6 12 12"/>"#,
        "copy" => concat!(
            r#"<rect width="14" height="14" x="8" y="8" rx="2" ry="2"/>"#,
            r#"<path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/>"#
        ),
        "chevron-right" => r#"<path d="m9 18 6-6-6-6"/>"#,
        "refresh-cw" => concat!(
            r#"<path d="M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8"/>"#,
            r#"<path d="M21 3v5h-5"/>"#,
            r#"<path d="M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16"/>"#,
            r#"<path d="M8 16H3v5"/>"#
        ),
        "link-2" => concat!(
            r#"<path d="M9 17H7A5 5 0 0 1 7 7h2"/>"#,
            r#"<path d="M15 7h2a5 5 0 1 1 0 10h-2"/>"#,
            r#"<line x1="8" x2="16" y1="12" y2="12"/>"#
        ),
        "history" => concat!(
            r#"<path d="M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/>"#,
            r#"<path d="M3 3v5h5"/><path d="M12 7v5l4 2"/>"#
        ),
        "unlink" => concat!(
            r#"<path d="m18.84 12.25 1.72-1.71h-.02a5.004 5.004 0 0 0-.12-7.07 5.006 5.006 0 0 0-6.95 0l-1.72 1.71"/>"#,
            r#"<path d="m5.17 11.75-1.71 1.71a5.004 5.004 0 0 0 .12 7.07 5.006 5.006 0 0 0 6.95 0l1.71-1.71"/>"#,
            r#"<line x1="8" x2="8" y1="2" y2="5"/><line x1="2" x2="5" y1="8" y2="8"/>"#,
            r#"<line x1="16" x2="16" y1="19" y2="22"/><line x1="19" x2="22" y1="16" y2="16"/>"#
        ),
        "target" => concat!(
            r#"<circle cx="12" cy="12" r="10"/>"#,
            r#"<circle cx="12" cy="12" r="6"/>"#,
            r#"<circle cx="12" cy="12" r="2"/>"#
        ),
        "arrow-up" => r#"<path d="m5 12 7-7 7 7"/><path d="M12 19V5"/>"#,
        "eye-off" => concat!(
            r#"<path d="M9.88 9.88a3 3 0 1 0 4.24 4.24"/>"#,
            r#"<path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68"/>"#,
            r#"<path d="M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61"/>"#,
            r#"<line x1="2" x2="22" y1="2" y2="22"/>"#
        ),
        "power" => r#"<path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.77.04"/>"#,
        "image" => concat!(
            r#"<rect width="18" height="18" x="3" y="3" rx="2" ry="2"/>"#,
            r#"<circle cx="9" cy="9" r="2"/>"#,
            r#"<path d="m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21"/>"#
        ),
        _ => concat!(
            r#"<path d="M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z"/>"#,
            r#"<path d="M14 2v4a2 2 0 0 0 2 2h4"/>"#
        ),
    }
}

fn render_lucide_texture(name: &str, size: i32, color: &str) -> Option<gdk::Texture> {
    let inner = lucide_inner_paths(name);
    let svg = format!(
        r#"<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="{color}" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">{inner}</svg>"#
    );
    let bytes = glib::Bytes::from_owned(svg.into_bytes());
    let stream = gio::MemoryInputStream::from_bytes(&bytes);
    let pb = gdk::gdk_pixbuf::Pixbuf::from_stream_at_scale(
        &stream,
        size * 2,
        size * 2,
        true,
        gio::Cancellable::NONE,
    )
    .ok()?;
    Some(gdk::Texture::for_pixbuf(&pb))
}

fn make_lucide_icon(name: &str, size: i32, color: &str) -> gtk4::Image {
    let img = match render_lucide_texture(name, size, color) {
        Some(tex) => gtk4::Image::from_paintable(Some(&tex)),
        None => gtk4::Image::new(),
    };
    img.set_pixel_size(size);
    img.set_valign(gtk4::Align::Center);
    img
}

fn update_lucide_image(img: &gtk4::Image, name: &str, size: i32, color: &str) {
    if let Some(tex) = render_lucide_texture(name, size, color) {
        img.set_paintable(Some(&tex));
        img.set_pixel_size(size);
    }
}

fn icon_color(dark: bool) -> &'static str {
    if dark {
        "#9aa5b6"
    } else {
        "#5b6475"
    }
}

fn load_brand_pixbuf(size: i32) -> Option<gdk::gdk_pixbuf::Pixbuf> {
    let svg_bytes = include_bytes!("../../assets/vela-icon.svg");
    let stream = gio::MemoryInputStream::from_bytes(&glib::Bytes::from_static(svg_bytes));
    gdk::gdk_pixbuf::Pixbuf::from_stream_at_scale(
        &stream,
        size * 2,
        size * 2,
        true,
        gio::Cancellable::NONE,
    )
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

fn make_lucide_icon_btn(
    icon_name: &str,
    size: i32,
    tooltip: &str,
    xs: bool,
    dark: bool,
) -> (gtk4::Button, gtk4::Image) {
    let btn = gtk4::Button::new();
    let img = make_lucide_icon(icon_name, size, icon_color(dark));
    btn.set_child(Some(&img));
    btn.set_tooltip_text(Some(tooltip));
    btn.set_valign(gtk4::Align::Center);
    btn.set_vexpand(false);
    btn.add_css_class("tray-icon-btn");
    if xs {
        btn.add_css_class("tray-icon-xs");
    }
    (btn, img)
}

fn make_sub_header(title_text: &str, stack: &gtk4::Stack, dark: bool) -> gtk4::WindowHandle {
    let handle = gtk4::WindowHandle::new();
    let hdr = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    hdr.add_css_class("tray-header");

    let btn_back = gtk4::Button::new();
    btn_back.add_css_class("tray-back-btn");
    btn_back.set_valign(gtk4::Align::Center);
    let back_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    back_row.append(&make_lucide_icon("arrow-left", 16, icon_color(dark)));
    let lbl = gtk4::Label::new(Some(title_text));
    lbl.add_css_class("tray-sub-title");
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
    back_inner.append(&gtk4::Label::new(Some("Back")));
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
    dark: bool,
) -> (gtk4::Button, gtk4::Image, gtk4::Label) {
    let btn = gtk4::Button::new();
    btn.add_css_class("tray-row");
    btn.add_css_class("tray-quick-row");
    btn.set_valign(gtk4::Align::Start);
    btn.set_vexpand(false);

    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 14);
    row.set_valign(gtk4::Align::Center);

    let icon = make_lucide_icon(icon_name, 17, icon_color(dark));
    row.append(&icon);

    let lbl = gtk4::Label::new(Some(title));
    lbl.set_halign(gtk4::Align::Start);
    lbl.set_hexpand(true);
    lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    lbl.add_css_class("tray-quick-title");
    row.append(&lbl);

    let hint_lbl = gtk4::Label::new(None);
    hint_lbl.add_css_class("tray-row-hint");
    hint_lbl.set_visible(false);
    row.append(&hint_lbl);

    if !keycaps.is_empty() {
        let caps_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
        caps_box.set_valign(gtk4::Align::Center);
        for kc in keycaps {
            caps_box.append(&make_keycap(kc));
        }
        row.append(&caps_box);
    }

    btn.set_child(Some(&row));
    (btn, icon, hint_lbl)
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
        .default_width(412)
        .default_height(596)
        .resizable(false)
        .build();
    window.set_size_request(412, 596);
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
    let header_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 12);
    header_box.add_css_class("tray-header");

    if let Some(img) = make_brand_image(22) {
        header_box.append(&img);
    }

    let search_entry = gtk4::Entry::builder()
        .placeholder_text("Drop files or search devices...")
        .hexpand(true)
        .build();
    search_entry.add_css_class("tray-search-input");
    header_box.append(&search_entry);

    let hdr_btns = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
    hdr_btns.set_valign(gtk4::Align::Center);
    let (btn_clear_search, _) =
        make_lucide_icon_btn("x", 15, "Clear search", true, initial_dark);
    btn_clear_search.set_visible(false);
    let (btn_connect, hdr_qr_icon) = make_lucide_icon_btn(
        "qr-code",
        18,
        "Connect via IP / Tailscale",
        false,
        initial_dark,
    );
    let (btn_settings, hdr_settings_icon) =
        make_lucide_icon_btn("settings", 18, "Settings (Ctrl+,)", false, initial_dark);
    hdr_btns.append(&btn_clear_search);
    hdr_btns.append(&btn_connect);
    hdr_btns.append(&btn_settings);
    header_box.append(&hdr_btns);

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
        .margin_top(2)
        .margin_bottom(12)
        .margin_start(10)
        .margin_end(10)
        .build();
    main_scroll.set_child(Some(&content));
    main_view.append(&main_scroll);

    let pair_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    pair_box.add_css_class("tray-inline-card");
    pair_box.set_visible(false);
    content.append(&pair_box);

    let guest_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
    guest_box.add_css_class("tray-inline-card");
    guest_box.set_visible(false);
    content.append(&guest_box);

    let transfer_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
    transfer_box.add_css_class("tray-inline-card");
    transfer_box.set_visible(false);
    content.append(&transfer_box);

    let dev_hdr = gtk4::Label::new(Some("DEVICES"));
    dev_hdr.set_halign(gtk4::Align::Start);
    dev_hdr.add_css_class("tray-section-title");
    dev_hdr.add_css_class("is-first");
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
    let (btn_qa_send, qa_send_icon, qa_target_label) =
        make_quick_action_row("upload", "Choose Files to Send", &[], initial_dark);
    let (btn_qa_clip, qa_clip_icon, _) = make_quick_action_row(
        "clipboard",
        "Send Clipboard",
        &["Ctrl", "↑", "V"],
        initial_dark,
    );
    let (btn_qa_folder, qa_folder_icon, _) =
        make_quick_action_row("folder", "Open Downloads", &["Ctrl", "D"], initial_dark);
    quick_box.append(&btn_qa_send);
    quick_box.append(&btn_qa_clip);
    quick_box.append(&btn_qa_folder);
    content.append(&quick_box);

    // Pinned Main Footer
    let main_footer = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    main_footer.add_css_class("tray-footer");

    let footer_left = gtk4::Box::new(gtk4::Orientation::Horizontal, 9);
    footer_left.set_hexpand(true);
    footer_left.set_valign(gtk4::Align::Center);
    let footer_guest_label = gtk4::Label::new(Some("Everyone (10m)"));
    footer_guest_label.set_halign(gtk4::Align::Start);
    footer_guest_label.add_css_class("tray-footer-status");
    let sw_guest = gtk4::Switch::builder()
        .valign(gtk4::Align::Center)
        .vexpand(false)
        .build();
    sw_guest.set_tooltip_text(Some("Allow anyone nearby to send files for 10 minutes"));
    footer_left.append(&footer_guest_label);
    footer_left.append(&sw_guest);

    let footer_right = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
    footer_right.set_valign(gtk4::Align::Center);

    let btn_footer_send = gtk4::Button::new();
    btn_footer_send.add_css_class("tray-footer-cmd");
    btn_footer_send.add_css_class("is-primary");
    let send_inner = gtk4::Box::new(gtk4::Orientation::Horizontal, 7);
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
        .width_request(218)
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
    settings_view.append(&make_sub_header("Settings", &stack, initial_dark));

    let settings_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();
    let settings_body = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(4)
        .margin_top(4)
        .margin_bottom(12)
        .margin_start(12)
        .margin_end(12)
        .build();
    settings_scroll.set_child(Some(&settings_body));

    let pref_hdr = gtk4::Label::new(Some("PREFERENCES"));
    pref_hdr.set_halign(gtk4::Align::Start);
    pref_hdr.add_css_class("tray-section-title");
    pref_hdr.add_css_class("is-first");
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
    let (btn_copy_settings_ip, _) =
        make_lucide_icon_btn("copy", 14, "Copy IP", true, initial_dark);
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
    conn_link_row.append(&conn_lbl);
    conn_link_row.append(&conn_val);
    conn_link_row.append(&make_lucide_icon("chevron-right", 14, icon_color(initial_dark)));
    btn_settings_connect.set_child(Some(&conn_link_row));
    this_dev_card.append(&btn_settings_connect);

    settings_body.append(&this_dev_card);
    settings_view.append(&settings_scroll);
    settings_view.append(&make_sub_footer(&stack));

    // =========================================================
    // VIEW 3: CONNECT SUBVIEW
    // =========================================================
    let connect_view = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
    connect_view.append(&make_sub_header("Connect Device", &stack, initial_dark));

    let connect_scroll = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .vscrollbar_policy(gtk4::PolicyType::Automatic)
        .vexpand(true)
        .build();
    let connect_body = gtk4::Box::builder()
        .orientation(gtk4::Orientation::Vertical)
        .spacing(4)
        .margin_top(4)
        .margin_bottom(12)
        .margin_start(12)
        .margin_end(12)
        .build();
    connect_scroll.set_child(Some(&connect_body));

    let pair_ip_hdr = gtk4::Label::new(Some("PAIR VIA IP / TAILSCALE"));
    pair_ip_hdr.set_halign(gtk4::Align::Start);
    pair_ip_hdr.add_css_class("tray-section-title");
    pair_ip_hdr.add_css_class("is-first");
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
    scan_row.append(&scan_lbl);
    scan_row.append(&make_lucide_icon("refresh-cw", 14, icon_color(initial_dark)));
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
    activity_view.append(&make_sub_header("Recent Activity", &stack, initial_dark));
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
        .margin_start(12)
        .margin_end(12)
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
    toast_label.set_margin_bottom(54);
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
    let keyboard_nav_active = Rc::new(RefCell::new(false));
    let last_snap_cell: Rc<RefCell<Option<UiSnapshot>>> = Rc::new(RefCell::new(None));

    let refs = UiRefs {
        window: window.clone(),
        stack: stack.clone(),
        footer_guest_label,
        sw_guest: sw_guest.clone(),
        toast_label,
        pair_box,
        guest_box,
        transfer_box,
        devices_box,
        nearby_hdr,
        nearby_box,
        qa_target_label,
        qa_send_icon,
        qa_clip_icon,
        qa_folder_icon,
        hdr_qr_icon,
        hdr_settings_icon,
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
        keyboard_nav_active: keyboard_nav_active.clone(),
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

    {
        let eng = engine.clone();
        let rt_c = rt.clone();
        let guard = syncing_switches.clone();
        refs.sw_guest.connect_state_set(move |_, active| {
            if *guard.borrow() {
                return glib::Propagation::Proceed;
            }
            let eng2 = eng.clone();
            rt_c.spawn(async move { eng2.set_guest_mode(active).await });
            glib::Propagation::Proceed
        });
    }

    // 1-second timer to update "Everyone · M:SS" countdown in footer
    {
        let refs_c = refs.clone();
        glib::timeout_add_seconds_local(1, move || {
            let exp_opt = refs_c
                .last_snap
                .borrow()
                .as_ref()
                .and_then(|s| s.guest_mode_expires_at);
            update_guest_footer_label(&refs_c.footer_guest_label, exp_opt);
            glib::ControlFlow::Continue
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

    // Clear keyboard-only highlight when pointer moves over the main list
    let motion_ctl = gtk4::EventControllerMotion::new();
    {
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        motion_ctl.connect_motion(move |_, _, _| {
            if *refs_c.keyboard_nav_active.borrow() {
                *refs_c.keyboard_nav_active.borrow_mut() = false;
                if let Some(ref snap) = *refs_c.last_snap.borrow() {
                    render_snapshot(&refs_c, snap, eng.clone(), rt_c.clone());
                }
            }
        });
    }
    main_scroll.add_controller(motion_ctl);

    // Full-window DropTarget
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

    // Keyboard Shortcuts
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
                UiEvent::TogglePortal => toggle_portal(&refs_pump),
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

fn update_guest_footer_label(label: &gtk4::Label, expires_at: Option<u64>) {
    if let Some(exp) = expires_at {
        let now = now_ms();
        if exp > now {
            let rem_sec = (exp - now).div_ceil(1000);
            let mins = rem_sec / 60;
            let secs = rem_sec % 60;
            label.set_text(&format!("Everyone · {mins}:{secs:02}"));
            label.add_css_class("is-active");
            return;
        }
    }
    label.set_text("Everyone (10m)");
    label.remove_css_class("is-active");
}

fn refresh_static_lucide_icons(refs: &UiRefs, dark: bool) {
    let c = icon_color(dark);
    update_lucide_image(&refs.hdr_qr_icon, "qr-code", 18, c);
    update_lucide_image(&refs.hdr_settings_icon, "settings", 18, c);
    update_lucide_image(&refs.qa_send_icon, "upload", 17, c);
    update_lucide_image(&refs.qa_clip_icon, "clipboard", 17, c);
    update_lucide_image(&refs.qa_folder_icon, "folder", 17, c);
}

fn wire_theme_btn(
    btn: &gtk4::Button,
    pref: Option<bool>,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) {
    let refs_c = refs.clone();
    btn.connect_clicked(move |_| {
        let resolved_dark = pref.unwrap_or_else(|| adw::StyleManager::default().is_dark());
        *refs_c.is_dark.borrow_mut() = resolved_dark;
        apply_theme_class(&refs_c.window, resolved_dark);
        refresh_static_lucide_icons(&refs_c, resolved_dark);
        update_segmented_active(&refs_c.seg_auto, &refs_c.seg_dark, &refs_c.seg_light, pref);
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
    *refs.keyboard_nav_active.borrow_mut() = true;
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
    dark: bool,
) -> gtk4::Button {
    let btn = gtk4::Button::new();
    btn.add_css_class("tray-menu-item");
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 9);
    row.append(&make_lucide_icon(icon_name, 14, icon_color(dark)));
    let lbl = gtk4::Label::new(Some(label_text));
    lbl.set_halign(gtk4::Align::Start);
    lbl.set_hexpand(true);
    lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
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
    let dark = *refs.is_dark.borrow();
    let dev_opt = selected_device(refs, &snap).cloned();
    let mut has_top_items = false;

    if let Some(ref dev) = dev_opt {
        if dev.record.paired && dev.record.online {
            has_top_items = true;
            let b_files = make_menu_item("upload", "Send Files…", None, dark);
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

            let b_folder = make_menu_item("folder-open", "Send Folder…", None, dark);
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

            let b_clip = make_menu_item("clipboard", "Send Clipboard", None, dark);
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
                let b_target = make_menu_item("target", "Set as Portal Target", None, dark);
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
                "link-2",
                &format!("Pair with {}", dev.record.name),
                None,
                dark,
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

    let b_connect = make_menu_item("link-2", "Connect Manually", None, dark);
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
    let b_activity = make_menu_item("history", "Recent Activity", act_badge.as_deref(), dark);
    {
        let pop = refs.actions_popover.clone();
        let st = refs.stack.clone();
        b_activity.connect_clicked(move |_| {
            pop.popdown();
            st.set_visible_child_name("activity");
        });
    }
    refs.actions_box.append(&b_activity);

    let b_portal = make_menu_item("arrow-up", "Toggle Top-Edge Portal", None, dark);
    {
        let refs_c = refs.clone();
        b_portal.connect_clicked(move |_| {
            refs_c.actions_popover.popdown();
            toggle_portal(&refs_c);
        });
    }
    refs.actions_box.append(&b_portal);

    let b_refresh = make_menu_item("refresh-cw", "Refresh Devices", None, dark);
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

    let b_settings = make_menu_item("settings", "Settings", None, dark);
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
                "unlink",
                &format!("Unpair {}", dev.record.name),
                None,
                dark,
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

    let b_hide = make_menu_item("eye-off", "Hide to Tray", None, dark);
    {
        let pop = refs.actions_popover.clone();
        let win = refs.window.clone();
        b_hide.connect_clicked(move |_| {
            pop.popdown();
            win.set_visible(false);
        });
    }
    refs.actions_box.append(&b_hide);

    let b_quit = make_menu_item("power", "Quit Vela", None, dark);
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

fn device_lucide_name(kind: DeviceKind) -> &'static str {
    match kind {
        DeviceKind::Phone => "smartphone",
        DeviceKind::Server => "server",
        DeviceKind::Pc => "laptop",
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
    dark: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 14);
    row.add_css_class("tray-row");
    row.add_css_class("tray-device-row");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = make_lucide_icon(device_lucide_name(dev.record.kind), 18, icon_color(dark));
    row.append(&icon);

    let copy = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
    copy.set_hexpand(true);
    copy.set_valign(gtk4::Align::Center);

    let name_lbl = gtk4::Label::new(Some(&dev.record.name));
    name_lbl.set_halign(gtk4::Align::Start);
    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    name_lbl.add_css_class("tray-row-title");
    copy.append(&name_lbl);

    let meta_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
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

    let click1 = gtk4::GestureClick::new();
    click1.set_button(1);
    {
        let id = dev.record.device_id.clone();
        let refs_c = refs.clone();
        let eng = engine.clone();
        let rt_c = rt.clone();
        click1.connect_pressed(move |_, n_press, _, _| {
            *refs_c.selected_device_id.borrow_mut() = Some(id.clone());
            *refs_c.keyboard_nav_active.borrow_mut() = false;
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
    dark: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 14);
    row.add_css_class("tray-row");
    row.add_css_class("tray-offline-row");
    row.add_css_class("is-offline");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = make_lucide_icon(device_lucide_name(dev.record.kind), 17, icon_color(dark));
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
            *refs_c.keyboard_nav_active.borrow_mut() = false;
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
    dark: bool,
    refs: &UiRefs,
    engine: Arc<AppEngine>,
    rt: tokio::runtime::Handle,
) -> gtk4::Box {
    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 14);
    row.add_css_class("tray-row");
    row.add_css_class("tray-device-row");
    if is_selected {
        row.add_css_class("is-selected");
    }
    row.set_valign(gtk4::Align::Start);
    row.set_vexpand(false);

    let icon = make_lucide_icon(device_lucide_name(dev.record.kind), 18, icon_color(dark));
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
            *refs_c.keyboard_nav_active.borrow_mut() = false;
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
    // Footer Everyone (10m) state
    update_guest_footer_label(&refs.footer_guest_label, snap.guest_mode_expires_at);
    let guest_on = snap
        .guest_mode_expires_at
        .is_some_and(|exp| exp > now_ms());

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
        refresh_static_lucide_icons(refs, resolved_dark);
    }
    update_segmented_active(&refs.seg_auto, &refs.seg_dark, &refs.seg_light, snap.dark_theme);

    *refs.syncing_switches.borrow_mut() = true;
    refs.sw_clipboard.set_active(snap.auto_clipboard_sync);
    refs.sw_auto_open.set_active(snap.auto_open_received);
    refs.sw_sort_cat.set_active(snap.sort_by_category);
    refs.sw_autostart.set_active(snap.start_on_login);
    refs.sw_guest.set_active(guest_on);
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

    // Inline Guest Request Banner
    clear_children(&refs.guest_box);
    if let Some(ref pg) = snap.pending_guest {
        refs.guest_box.set_visible(true);
        let title = gtk4::Label::new(Some(&format!(
            "{} wants to send {}",
            pg.from_name, pg.file_name
        )));
        title.add_css_class("tray-row-title");
        title.set_halign(gtk4::Align::Start);
        title.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        let sub = gtk4::Label::new(Some(&format_bytes(pg.file_size)));
        sub.add_css_class("tray-row-meta");
        sub.set_halign(gtk4::Align::Start);
        refs.guest_box.append(&title);
        refs.guest_box.append(&sub);

        let btns = gtk4::Box::builder()
            .orientation(gtk4::Orientation::Horizontal)
            .spacing(8)
            .halign(gtk4::Align::End)
            .build();
        let btn_dec = gtk4::Button::with_label("Decline");
        btn_dec.add_css_class("tray-pill-btn");
        let btn_acc = gtk4::Button::with_label("Accept");
        btn_acc.add_css_class("tray-pill-btn");
        btn_acc.add_css_class("is-primary");
        let rid1 = pg.request_id.clone();
        let rid2 = pg.request_id.clone();
        let eng1 = engine.clone();
        let rt1 = rt.clone();
        btn_acc.connect_clicked(move |_| {
            let eng = eng1.clone();
            let rid = rid1.clone();
            rt1.spawn(async move { eng.resolve_guest_request(&rid, true).await });
        });
        let eng2 = engine.clone();
        let rt2 = rt.clone();
        btn_dec.connect_clicked(move |_| {
            let eng = eng2.clone();
            let rid = rid2.clone();
            rt2.spawn(async move { eng.resolve_guest_request(&rid, false).await });
        });
        btns.append(&btn_dec);
        btns.append(&btn_acc);
        refs.guest_box.append(&btns);
    } else {
        refs.guest_box.set_visible(false);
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
    let kbd_highlight = *refs.keyboard_nav_active.borrow();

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
            let is_sel = kbd_highlight && selected_id.as_deref() == Some(&dev.record.device_id);
            let is_portal = snap.active_target_id.as_deref() == Some(&dev.record.device_id);
            refs.devices_box.append(&build_paired_online_row(
                dev,
                is_sel,
                is_portal,
                resolved_dark,
                refs,
                engine.clone(),
                rt.clone(),
            ));
        }
        for dev in paired_offline {
            let is_sel = kbd_highlight && selected_id.as_deref() == Some(&dev.record.device_id);
            refs.devices_box.append(&build_paired_offline_row(
                dev,
                is_sel,
                resolved_dark,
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
            let is_sel = kbd_highlight && selected_id.as_deref() == Some(&dev.record.device_id);
            refs.nearby_box.append(&build_nearby_row(
                dev,
                is_sel,
                resolved_dark,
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
                TransferKind::Clipboard => "clipboard",
                TransferKind::Image => "image",
                _ => "file",
            };
            let g_img = make_lucide_icon(icon_name, 15, icon_color(resolved_dark));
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

                let (btn_dir, _) =
                    make_lucide_icon_btn("folder", 14, "Show in Folder", true, resolved_dark);
                let sp_c2 = sp.clone();
                let drop_c = snap.drop_dir.clone();
                btn_dir.connect_clicked(move |_| {
                    sender::reveal_in_folder(std::path::Path::new(&sp_c2), &drop_c);
                });
                acts.append(&btn_dir);
            }
            if item.kind == TransferKind::Clipboard {
                if let Some(ref txt) = item.text_preview {
                    let (btn_cp, _) =
                        make_lucide_icon_btn("copy", 14, "Copy text", true, resolved_dark);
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
