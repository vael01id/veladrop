mod clipboard;
mod config;
mod discovery;
mod protocol;
mod receiver;
mod sender;
mod state;
mod tray;
mod ui;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use gtk4::prelude::*;
use libadwaita as adw;

use crate::state::{AppEngine, UiEvent};
use crate::tray::{TrayStatus, VelaTray};

const VERSION: &str = env!("CARGO_PKG_VERSION");

fn print_help() {
    println!(
        "Vela {VERSION} — Celestial P2P file & clipboard bridge for Linux\n\
         \n\
         USAGE:\n\
           veladrop [OPTIONS]\n\
         \n\
         OPTIONS:\n\
           --background, --minimized   Start quietly in the system tray\n\
           --x11                       Force GTK X11 backend (GDK_BACKEND=x11)\n\
           --wayland                   Force GTK Wayland backend (GDK_BACKEND=wayland)\n\
           -V, --version               Print version and exit\n\
           -h, --help                  Print this help message and exit"
    );
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.iter().any(|a| a == "--version" || a == "-V") {
        println!("veladrop {VERSION}");
        return;
    }
    if args.iter().any(|a| a == "--help" || a == "-h") {
        print_help();
        return;
    }

    let force_x11 = args.iter().any(|a| a == "--x11")
        || std::env::var("VELA_FORCE_X11").as_deref() == Ok("1");
    let force_wayland = args.iter().any(|a| a == "--wayland");
    let start_hidden = args
        .iter()
        .any(|a| a == "--background" || a == "--minimized");

    if force_x11 {
        std::env::set_var("GDK_BACKEND", "x11");
    } else if force_wayland {
        std::env::set_var("GDK_BACKEND", "wayland");
    }

    let rt = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .expect("Failed to build Tokio runtime");
    let rt_handle = rt.handle().clone();

    let (ui_tx, ui_rx) = async_channel::unbounded::<UiEvent>();
    let engine = AppEngine::new(ui_tx.clone());

    {
        let eng = engine.clone();
        rt.spawn(async move {
            let port = eng.http_port().await;
            let (scan_tx, scan_rx) = tokio::sync::mpsc::channel(8);
            eng.set_scan_sender(scan_tx).await;

            tokio::spawn(receiver::run_receiver(eng.clone(), port));
            tokio::spawn(discovery::run_discovery(eng.clone(), scan_rx));
            tokio::spawn(async move {
                let mut interval = tokio::time::interval(Duration::from_secs(8));
                loop {
                    interval.tick().await;
                    sender::poll_paired_reachability(&eng).await;
                }
            });
        });
    }

    let tray_status = Arc::new(Mutex::new(TrayStatus::default()));
    let tray_handle = VelaTray::spawn(engine.clone(), ui_tx, rt_handle.clone(), tray_status.clone());

    let app_id = std::env::var("FLATPAK_ID")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "com.veladrop.desktop".to_string());

    let app = adw::Application::builder().application_id(app_id).build();

    let built = std::cell::Cell::new(false);
    let ui_rx_cell = std::cell::RefCell::new(Some(ui_rx));
    let tray_handle_cell = std::cell::RefCell::new(tray_handle);

    app.connect_activate(move |app| {
        if !built.replace(true) {
            let rx = ui_rx_cell.borrow_mut().take().unwrap();
            let th = tray_handle_cell.borrow_mut().take();
            ui::build_ui(
                app,
                engine.clone(),
                rt_handle.clone(),
                rx,
                tray_status.clone(),
                th,
                start_hidden,
            );
        } else if let Some(win) = app.active_window().or_else(|| app.windows().into_iter().next()) {
            win.set_visible(true);
            win.present();
        }
    });

    app.run_with_args(&[] as &[&str]);
}
