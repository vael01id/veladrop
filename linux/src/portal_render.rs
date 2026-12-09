use std::f64::consts::PI;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PortalVisualState {
    IdleSensor,
    DragPortal {
        target_name: String,
        armed: bool,
        dark: bool,
    },
    TransferCapsule {
        direction: String,
        filename: String,
        peer_name: String,
        pct: u8,
        dark: bool,
    },
    IncomingComplete {
        filename: String,
        peer_name: String,
        dark: bool,
    },
    PairCard {
        peer_name: String,
        code: String,
        dark: bool,
    },
}

fn rounded_rect(cr: &cairo::Context, x: f64, y: f64, w: f64, h: f64, r: f64) {
    let r = r.min(w / 2.0).min(h / 2.0);
    cr.new_sub_path();
    cr.arc(x + w - r, y + r, r, -PI / 2.0, 0.0);
    cr.arc(x + w - r, y + h - r, r, 0.0, PI / 2.0);
    cr.arc(x + r, y + h - r, r, PI / 2.0, PI);
    cr.arc(x + r, y + r, r, PI, 3.0 * PI / 2.0);
    cr.close_path();
}

fn draw_vela_glyph(cr: &cairo::Context, cx: f64, cy: f64, scale: f64, dark: bool) {
    let _ = cr.save();
    cr.translate(cx - 50.0 * scale, cy - 50.0 * scale);
    cr.scale(scale, scale);

    // Foresail
    cr.move_to(53.3, 31.3);
    cr.curve_to(50.6, 41.8, 44.5, 51.6, 34.5, 59.0);
    cr.curve_to(28.5, 59.8, 23.0, 61.5, 18.5, 64.0);
    cr.curve_to(24.4, 54.8, 39.2, 43.0, 53.3, 31.3);
    cr.close_path();
    if dark {
        cr.set_source_rgba(0.65, 0.83, 1.0, 0.92);
    } else {
        cr.set_source_rgba(0.05, 0.35, 0.97, 0.85);
    }
    let _ = cr.fill();

    // Mainsail
    cr.move_to(58.2, 20.6);
    cr.curve_to(70.5, 27.5, 78.8, 41.8, 76.5, 56.5);
    cr.curve_to(76.0, 58.8, 75.3, 60.8, 74.4, 62.3);
    cr.curve_to(64.0, 59.0, 52.8, 57.9, 41.5, 58.9);
    cr.curve_to(51.8, 50.8, 58.6, 37.8, 58.2, 20.6);
    cr.close_path();
    if dark {
        cr.set_source_rgba(0.96, 0.98, 1.0, 0.98);
    } else {
        cr.set_source_rgba(0.06, 0.09, 0.16, 0.96);
    }
    let _ = cr.fill();

    // Horizon arc
    cr.move_to(11.8, 73.2);
    cr.curve_to(36.0, 58.5, 64.0, 58.5, 88.2, 73.2);
    cr.curve_to(64.0, 63.5, 36.0, 63.5, 11.8, 73.2);
    cr.close_path();
    if dark {
        cr.set_source_rgba(0.73, 0.90, 0.99, 0.95);
    } else {
        cr.set_source_rgba(0.05, 0.35, 0.97, 0.92);
    }
    let _ = cr.fill();

    let _ = cr.restore();
}

fn draw_aurora_dome(cr: &cairo::Context, width: f64, armed: bool, dark: bool) {
    let cx = width / 2.0;
    let dome_rx = 220.0;
    let dome_ry = if armed { 86.0 } else { 76.0 };

    let _ = cr.save();
    cr.translate(cx, 0.0);
    cr.scale(1.0, dome_ry / dome_rx);
    let grad = cairo::RadialGradient::new(0.0, 6.0, 4.0, 0.0, 6.0, dome_rx);
    if dark {
        let boost = if armed { 1.0 } else { 0.85 };
        grad.add_color_stop_rgba(0.0, 0.91, 0.96, 1.0, 0.88 * boost);
        grad.add_color_stop_rgba(0.38, 0.65, 0.81, 1.0, 0.44 * boost);
        grad.add_color_stop_rgba(0.72, 0.30, 0.46, 0.72, 0.16 * boost);
        grad.add_color_stop_rgba(1.0, 0.10, 0.16, 0.28, 0.0);
    } else {
        grad.add_color_stop_rgba(0.0, 1.0, 1.0, 1.0, 0.95);
        grad.add_color_stop_rgba(0.40, 0.68, 0.84, 1.0, 0.50);
        grad.add_color_stop_rgba(0.74, 0.45, 0.65, 0.92, 0.16);
        grad.add_color_stop_rgba(1.0, 0.45, 0.65, 0.92, 0.0);
    }
    let _ = cr.set_source(&grad);
    cr.arc(0.0, 0.0, dome_rx, 0.0, PI);
    let _ = cr.fill();

    // Razor-thin silk rim highlight along dome bottom
    cr.set_line_width(if armed { 2.0 } else { 1.3 });
    if dark {
        cr.set_source_rgba(0.88, 0.95, 1.0, if armed { 0.85 } else { 0.55 });
    } else {
        cr.set_source_rgba(1.0, 1.0, 1.0, 0.92);
    }
    cr.arc(0.0, 0.0, dome_rx * 0.78, 0.18 * PI, 0.82 * PI);
    let _ = cr.stroke();
    let _ = cr.restore();
}

fn draw_island_shell(
    cr: &cairo::Context,
    x: f64,
    y: f64,
    w: f64,
    h: f64,
    radius: f64,
    dark: bool,
    armed: bool,
) {
    // Soft outer shadow
    rounded_rect(cr, x, y + 4.0, w, h, radius);
    cr.set_source_rgba(0.0, 0.0, 0.0, if dark { 0.42 } else { 0.16 });
    let _ = cr.fill();

    // Smoked Obsidian / Moonstone Pearl surface
    rounded_rect(cr, x, y, w, h, radius);
    let bg = cairo::LinearGradient::new(x, y, x, y + h);
    if dark {
        bg.add_color_stop_rgba(0.0, 0.078, 0.110, 0.180, 0.94);
        bg.add_color_stop_rgba(1.0, 0.043, 0.060, 0.098, 0.92);
    } else {
        bg.add_color_stop_rgba(0.0, 0.98, 0.99, 1.0, 0.95);
        bg.add_color_stop_rgba(1.0, 0.94, 0.96, 1.0, 0.92);
    }
    let _ = cr.set_source(&bg);
    let _ = cr.fill_preserve();

    // Specular rim border
    cr.set_line_width(if armed { 1.6 } else { 1.1 });
    if dark {
        if armed {
            cr.set_source_rgba(0.73, 0.90, 0.99, 0.78);
        } else {
            cr.set_source_rgba(0.84, 0.92, 1.0, 0.30);
        }
    } else if armed {
        cr.set_source_rgba(0.04, 0.35, 0.97, 0.68);
    } else {
        cr.set_source_rgba(0.58, 0.64, 0.74, 0.35);
    }
    let _ = cr.stroke();
}

fn draw_text(
    cr: &cairo::Context,
    x: f64,
    y: f64,
    text: &str,
    size: f64,
    bold: bool,
    r: f64,
    g: f64,
    b: f64,
    a: f64,
) {
    cr.select_font_face(
        "sans-serif",
        cairo::FontSlant::Normal,
        if bold {
            cairo::FontWeight::Bold
        } else {
            cairo::FontWeight::Normal
        },
    );
    cr.set_font_size(size);
    cr.set_source_rgba(r, g, b, a);
    cr.move_to(x, y);
    let _ = cr.show_text(text);
}

fn ellipsize(s: &str, max_chars: usize) -> String {
    let count = s.chars().count();
    if count <= max_chars {
        s.to_string()
    } else {
        let head: String = s.chars().take(max_chars.saturating_sub(1)).collect();
        format!("{head}…")
    }
}

pub fn render_portal_cairo(
    cr: &cairo::Context,
    width: f64,
    _height: f64,
    state: &PortalVisualState,
) {
    cr.set_operator(cairo::Operator::Clear);
    let _ = cr.paint();
    cr.set_operator(cairo::Operator::Over);

    match state {
        PortalVisualState::IdleSensor => {
            // 1/255 alpha ensures compositors keep the top-edge DnD input region active
            cr.set_operator(cairo::Operator::Source);
            cr.set_source_rgba(0.0, 0.0, 0.0, 1.0 / 255.0);
            let _ = cr.paint();
        }
        PortalVisualState::DragPortal {
            target_name,
            armed,
            dark,
        } => {
            draw_aurora_dome(cr, width, *armed, *dark);
            let cap_w = 340.0;
            let cap_h = 72.0;
            let cap_x = (width - cap_w) / 2.0;
            let cap_y = 66.0;
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 24.0, *dark, *armed);
            draw_vela_glyph(cr, cap_x + 34.0, cap_y + 36.0, 0.34, *dark);

            let (tr, tg, tb) = if *dark {
                (0.96, 0.97, 1.0)
            } else {
                (0.06, 0.09, 0.15)
            };
            let (mr, mg, mb) = if *dark {
                (0.61, 0.69, 0.79)
            } else {
                (0.36, 0.42, 0.51)
            };

            let title = if target_name.is_empty() {
                "Drop files to send".to_string()
            } else {
                ellipsize(&format!("Drop to beam -> {target_name}"), 31)
            };
            draw_text(cr, cap_x + 64.0, cap_y + 32.0, &title, 13.5, true, tr, tg, tb, 1.0);
            draw_text(
                cr,
                cap_x + 64.0,
                cap_y + 51.0,
                "Release to transfer  ·  Esc to close",
                11.0,
                false,
                mr,
                mg,
                mb,
                0.95,
            );
        }
        PortalVisualState::TransferCapsule {
            direction,
            filename,
            peer_name,
            pct,
            dark,
        } => {
            draw_aurora_dome(cr, width, false, *dark);
            let cap_w = 356.0;
            let cap_h = 72.0;
            let cap_x = (width - cap_w) / 2.0;
            let cap_y = 64.0;
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, false);
            draw_vela_glyph(cr, cap_x + 30.0, cap_y + 36.0, 0.30, *dark);

            let (tr, tg, tb) = if *dark {
                (0.96, 0.97, 1.0)
            } else {
                (0.06, 0.09, 0.15)
            };
            let (mr, mg, mb) = if *dark {
                (0.61, 0.69, 0.79)
            } else {
                (0.36, 0.42, 0.51)
            };

            let title = ellipsize(filename, 28);
            draw_text(cr, cap_x + 58.0, cap_y + 27.0, &title, 13.0, true, tr, tg, tb, 1.0);
            let sub = ellipsize(&format!("{direction} · {peer_name} · {pct}%"), 36);
            draw_text(cr, cap_x + 58.0, cap_y + 44.0, &sub, 11.0, false, mr, mg, mb, 0.95);

            // Progress bar track
            let bar_x = cap_x + 58.0;
            let bar_y = cap_y + 54.0;
            let bar_w = cap_w - 76.0;
            rounded_rect(cr, bar_x, bar_y, bar_w, 4.0, 2.0);
            cr.set_source_rgba(0.58, 0.77, 0.99, 0.22);
            let _ = cr.fill();

            let fill_w = (bar_w * (*pct as f64 / 100.0)).max(6.0).min(bar_w);
            rounded_rect(cr, bar_x, bar_y, fill_w, 4.0, 2.0);
            if *dark {
                cr.set_source_rgba(0.58, 0.77, 0.99, 0.95);
            } else {
                cr.set_source_rgba(0.04, 0.35, 0.97, 0.95);
            }
            let _ = cr.fill();
        }
        PortalVisualState::IncomingComplete {
            filename,
            peer_name,
            dark,
        } => {
            draw_aurora_dome(cr, width, false, *dark);
            let cap_w = 350.0;
            let cap_h = 68.0;
            let cap_x = (width - cap_w) / 2.0;
            let cap_y = 64.0;
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, false);

            // Emerald completion dot
            cr.arc(cap_x + 30.0, cap_y + 34.0, 8.0, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.20, 0.83, 0.60, 0.95);
            let _ = cr.fill();

            let (tr, tg, tb) = if *dark {
                (0.96, 0.97, 1.0)
            } else {
                (0.06, 0.09, 0.15)
            };
            let (mr, mg, mb) = if *dark {
                (0.61, 0.69, 0.79)
            } else {
                (0.36, 0.42, 0.51)
            };

            let title = ellipsize(filename, 30);
            draw_text(cr, cap_x + 52.0, cap_y + 29.0, &title, 13.0, true, tr, tg, tb, 1.0);
            let sub = ellipsize(&format!("Received from {peer_name} · Click to open"), 38);
            draw_text(cr, cap_x + 52.0, cap_y + 48.0, &sub, 11.0, false, mr, mg, mb, 0.95);
        }
        PortalVisualState::PairCard {
            peer_name,
            code,
            dark,
        } => {
            draw_aurora_dome(cr, width, true, *dark);
            let cap_w = 350.0;
            let cap_h = 76.0;
            let cap_x = (width - cap_w) / 2.0;
            let cap_y = 64.0;
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, true);
            draw_vela_glyph(cr, cap_x + 32.0, cap_y + 38.0, 0.30, *dark);

            let (tr, tg, tb) = if *dark {
                (0.96, 0.97, 1.0)
            } else {
                (0.06, 0.09, 0.15)
            };
            let (mr, mg, mb) = if *dark {
                (0.58, 0.77, 0.99)
            } else {
                (0.04, 0.35, 0.97)
            };

            let title = ellipsize(&format!("Pair request · {peer_name}"), 30);
            draw_text(cr, cap_x + 58.0, cap_y + 28.0, &title, 12.5, true, tr, tg, tb, 1.0);
            draw_text(
                cr,
                cap_x + 58.0,
                cap_y + 52.0,
                &format!("Code: {code}  ·  Click to respond"),
                13.5,
                true,
                mr,
                mg,
                mb,
                1.0,
            );
        }
    }
}

pub fn render_to_argb_buffer(width: i32, height: i32, state: &PortalVisualState) -> Vec<u8> {
    let mut surface =
        cairo::ImageSurface::create(cairo::Format::ARgb32, width, height).expect("cairo surface");
    {
        let cr = cairo::Context::new(&surface).expect("cairo context");
        render_portal_cairo(&cr, width as f64, height as f64, state);
    }
    surface.flush();
    let stride = surface.stride() as usize;
    let row_bytes = (width as usize) * 4;
    let data = surface.data().expect("surface data");
    if stride == row_bytes {
        data.to_vec()
    } else {
        let mut out = Vec::with_capacity(row_bytes * height as usize);
        for row in 0..(height as usize) {
            let start = row * stride;
            out.extend_from_slice(&data[start..start + row_bytes]);
        }
        out
    }
}
