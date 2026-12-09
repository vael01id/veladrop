use std::sync::{Arc, Mutex};

use ksni::menu::{CheckmarkItem, MenuItem, StandardItem};
use ksni::Tray;

use crate::state::{AppEngine, UiEvent};

#[derive(Clone, Default)]
pub struct TrayStatus {
    pub paired_online: usize,
    pub auto_clipboard_sync: bool,
    pub sort_by_category: bool,
    pub start_on_login: bool,
    pub drop_dir: String,
}

pub struct VelaTray {
    engine: Arc<AppEngine>,
    ui_tx: async_channel::Sender<UiEvent>,
    rt: tokio::runtime::Handle,
    status: Arc<Mutex<TrayStatus>>,
    icon_argb: Vec<ksni::Icon>,
}

fn load_embedded_icon() -> Vec<ksni::Icon> {
    let png_bytes = include_bytes!("../../assets/png/vela-icon-32.png");
    let Ok(img) = image::load_from_memory(png_bytes) else {
        return Vec::new();
    };
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    let mut argb = Vec::with_capacity((w * h * 4) as usize);
    for px in rgba.pixels() {
        // ksni expects ARGB32 in network byte order: [A, R, G, B]
        argb.push(px[3]);
        argb.push(px[0]);
        argb.push(px[1]);
        argb.push(px[2]);
    }
    vec![ksni::Icon {
        width: w as i32,
        height: h as i32,
        data: argb,
    }]
}

impl VelaTray {
    pub fn spawn(
        engine: Arc<AppEngine>,
        ui_tx: async_channel::Sender<UiEvent>,
        rt: tokio::runtime::Handle,
        status: Arc<Mutex<TrayStatus>>,
    ) -> Option<ksni::Handle<Self>> {
        let tray = Self {
            engine,
            ui_tx,
            rt,
            status,
            icon_argb: load_embedded_icon(),
        };
        let service = ksni::TrayService::new(tray);
        let handle = service.handle();
        service.spawn();
        Some(handle)
    }
}

impl Tray for VelaTray {
    fn id(&self) -> String {
        "com.veladrop.desktop".to_string()
    }

    fn title(&self) -> String {
        "Vela".to_string()
    }

    fn icon_pixmap(&self) -> Vec<ksni::Icon> {
        self.icon_argb.clone()
    }

    fn tool_tip(&self) -> ksni::ToolTip {
        let st = self.status.lock().unwrap().clone();
        let desc = if st.paired_online > 0 {
            format!("{} paired device(s) online", st.paired_online)
        } else {
            "LAN discovery active".to_string()
        };
        ksni::ToolTip {
            title: "Vela".to_string(),
            description: desc,
            icon_name: String::new(),
            icon_pixmap: Vec::new(),
        }
    }

    fn activate(&mut self, _x: i32, _y: i32) {
        let _ = self.ui_tx.send_blocking(UiEvent::ToggleWindow);
    }

    fn menu(&self) -> Vec<MenuItem<Self>> {
        let st = self.status.lock().unwrap().clone();
        let status_label = if st.paired_online > 0 {
            format!("LAN Ready · {} paired online", st.paired_online)
        } else {
            "LAN Discovery Active".to_string()
        };

        vec![
            StandardItem {
                label: status_label,
                enabled: false,
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            StandardItem {
                label: "Open Top Portal".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.ui_tx.send_blocking(UiEvent::TogglePortal);
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Open Vela Panel".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.ui_tx.send_blocking(UiEvent::ShowWindow);
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Scan Nearby Devices".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let eng = this.engine.clone();
                    this.rt.spawn(async move { eng.trigger_scan().await });
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Open Downloads Folder".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let dir = this.status.lock().unwrap().drop_dir.clone();
                    if !dir.is_empty() {
                        crate::sender::open_path_detached(std::path::Path::new(&dir));
                    }
                }),
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            CheckmarkItem {
                label: "Auto Clipboard Sync".to_string(),
                checked: st.auto_clipboard_sync,
                activate: Box::new(|this: &mut Self| {
                    let next = !this.status.lock().unwrap().auto_clipboard_sync;
                    let eng = this.engine.clone();
                    this.rt.spawn(async move {
                        eng.set_bool_setting("auto_clipboard_sync", next).await;
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Auto-Sort by Category".to_string(),
                checked: st.sort_by_category,
                activate: Box::new(|this: &mut Self| {
                    let next = !this.status.lock().unwrap().sort_by_category;
                    let eng = this.engine.clone();
                    this.rt.spawn(async move {
                        eng.set_bool_setting("sort_by_category", next).await;
                    });
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Start on Login".to_string(),
                checked: st.start_on_login,
                activate: Box::new(|this: &mut Self| {
                    let next = !this.status.lock().unwrap().start_on_login;
                    let eng = this.engine.clone();
                    this.rt.spawn(async move {
                        eng.set_bool_setting("start_on_login", next).await;
                    });
                }),
                ..Default::default()
            }
            .into(),
            MenuItem::Separator,
            StandardItem {
                label: "Quit Vela".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.ui_tx.send_blocking(UiEvent::QuitApp);
                }),
                ..Default::default()
            }
            .into(),
        ]
    }
}
