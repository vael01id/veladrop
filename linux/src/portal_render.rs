use std::f64::consts::PI;
use std::path::PathBuf;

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
        batch_label: Option<String>,
        pct: u8,
        can_cancel: bool,
        hovered: bool,
        dark: bool,
    },
    PerimeterPill {
        is_outgoing: bool,
        is_image: bool,
        label: String,
        pct: u8,
        hovered: bool,
        dark: bool,
    },
    IncomingComplete {
        filename: String,
        peer_name: String,
        dark: bool,
    },
    OutgoingComplete {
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

#[derive(Debug, Clone)]
pub struct GenieCardSpec {
    pub label: String,
    pub ext: String,
    pub count: usize,
    pub thumb_path: Option<PathBuf>,
    pub start_x: f64,
    pub start_y: f64,
    pub progress: f64,
    pub dark: bool,
}

#[derive(Debug, Clone, Copy)]
pub struct PortalAnim {
    pub time: f64,
    pub open: f64,
    pub opening: bool,
    pub pull: f64,
    pub ingest: f64,
    pub pointer_x: f64,
    pub genie_in: f64,
    pub genie_out: f64,
    pub capsule_hidden: bool,
}

impl Default for PortalAnim {
    fn default() -> Self {
        Self {
            time: 0.0,
            open: 1.0,
            opening: true,
            pull: 0.0,
            ingest: 0.0,
            pointer_x: 0.5,
            genie_in: 0.0,
            genie_out: 0.0,
            capsule_hidden: false,
        }
    }
}

#[inline]
fn clamp01(x: f64) -> f64 {
    x.clamp(0.0, 1.0)
}

#[inline]
fn smoothstep(edge0: f64, edge1: f64, x: f64) -> f64 {
    let t = clamp01((x - edge0) / (edge1 - edge0).max(1e-6));
    t * t * (3.0 - 2.0 * t)
}

#[inline]
fn exp_ease(t: f64, k: f64) -> f64 {
    let tc = clamp01(t);
    ((k * tc).exp() - 1.0) / (k.exp() - 1.0)
}

#[inline]
fn ease_out_back(t: f64) -> f64 {
    let x = clamp01(t);
    let c1 = 1.15;
    let c3 = c1 + 1.0;
    1.0 + c3 * (x - 1.0).powi(3) + c1 * (x - 1.0).powi(2)
}

#[inline]
fn hash11(p: f64) -> f64 {
    let mut x = (p * 0.1031).fract();
    x *= x + 33.33;
    x *= x + x;
    x.fract()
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

fn draw_aurora_dome(
    cr: &cairo::Context,
    armed: bool,
    dark: bool,
    anim: &PortalAnim,
    open_e: f64,
    ingest_prog: f64,
    ingest_env: f64,
    ingest_bloom: f64,
    focus_x: f64,
    arch_w: f64,
    arch_peak_y: f64,
) {
    if open_e <= 0.002 && ingest_bloom <= 0.002 {
        return;
    }

    let pull = clamp01(anim.pull);
    let breathe = 0.95 + 0.05 * (anim.time * 1.15).sin();
    let dome_rx = (335.0 + 42.0 * pull + 68.0 * ingest_bloom) * (0.45 + 0.55 * open_e) * breathe;
    let dome_ry = (if armed { 148.0 } else { 132.0 } + 24.0 * pull + 38.0 * ingest_bloom)
        * (0.28 + 0.72 * open_e)
        * breathe;

    let _ = cr.save();
    cr.translate(focus_x, 0.0);
    cr.scale(1.0, (dome_ry / dome_rx.max(1.0)).max(0.05));

    // Outer twilight mist & ice-sky volumetric aura
    let boost = (if armed { 1.0 } else { 0.88 })
        * (0.90 + 0.18 * pull + 0.38 * ingest_bloom)
        * open_e;
    let grad = cairo::RadialGradient::new(0.0, 6.0, 6.0, 0.0, 6.0, dome_rx);
    if dark {
        grad.add_color_stop_rgba(0.0, 0.96, 0.99, 1.0, (0.94 * boost).min(0.98));
        grad.add_color_stop_rgba(0.32, 0.58, 0.86, 1.0, (0.58 * boost).min(0.92));
        grad.add_color_stop_rgba(0.65, 0.32, 0.48, 0.80, (0.28 * boost).min(0.78));
        grad.add_color_stop_rgba(1.0, 0.10, 0.16, 0.28, 0.0);
    } else {
        grad.add_color_stop_rgba(0.0, 1.0, 1.0, 1.0, (0.96 * boost).min(0.98));
        grad.add_color_stop_rgba(0.36, 0.64, 0.84, 1.0, (0.58 * boost).min(0.92));
        grad.add_color_stop_rgba(0.70, 0.45, 0.65, 0.92, (0.24 * boost).min(0.78));
        grad.add_color_stop_rgba(1.0, 0.45, 0.65, 0.92, 0.0);
    }
    let _ = cr.set_source(&grad);
    cr.arc(0.0, 0.0, dome_rx, 0.0, PI);
    let _ = cr.fill();

    // Champagne-Pearl / Soft-Lilac shifting iridescent inner lobe
    let irid_shift = 0.5 + 0.5 * (anim.time * 0.85 + ingest_prog * 3.2).sin();
    let irid_offset = (anim.time * 0.65).sin() * 34.0;
    let irid_r = 0.97 * (1.0 - irid_shift) + 0.84 * irid_shift;
    let irid_g = 0.88 * (1.0 - irid_shift) + 0.80 * irid_shift;
    let irid_b = 0.86 * (1.0 - irid_shift) + 0.98 * irid_shift;
    let irid_alpha = (0.30 + 0.26 * pull + 0.48 * ingest_bloom) * open_e;
    let irid_grad = cairo::RadialGradient::new(
        irid_offset,
        16.0,
        3.0,
        irid_offset,
        16.0,
        dome_rx * 0.60,
    );
    irid_grad.add_color_stop_rgba(0.0, irid_r, irid_g, irid_b, irid_alpha.min(0.88));
    irid_grad.add_color_stop_rgba(0.55, irid_r, irid_g, irid_b, irid_alpha * 0.36);
    irid_grad.add_color_stop_rgba(1.0, irid_r, irid_g, irid_b, 0.0);
    let _ = cr.set_source(&irid_grad);
    cr.arc(0.0, 0.0, dome_rx * 0.66, 0.0, PI);
    let _ = cr.fill();

    // Aperture bloom flare on pull / ingestion
    if pull > 0.02 || ingest_bloom > 0.01 {
        let bloom_a = (0.24 * pull + 0.80 * ingest_bloom) * open_e;
        let bgrad = cairo::RadialGradient::new(0.0, 10.0, 3.0, 0.0, 10.0, dome_rx * 0.48);
        bgrad.add_color_stop_rgba(0.0, 0.94, 0.99, 1.0, bloom_a.min(0.97));
        bgrad.add_color_stop_rgba(0.5, 0.56, 0.88, 1.0, bloom_a * 0.48);
        bgrad.add_color_stop_rgba(1.0, 0.56, 0.88, 1.0, 0.0);
        let _ = cr.set_source(&bgrad);
        cr.arc(0.0, 0.0, dome_rx * 0.50, 0.0, PI);
        let _ = cr.fill();
    }
    let _ = cr.restore();

    // Sculpted 3D concave twilight canopy arch along top edge
    let _ = cr.save();
    cr.move_to(focus_x - arch_w, 0.0);
    cr.line_to(focus_x + arch_w, 0.0);
    cr.curve_to(
        focus_x + arch_w * 0.45,
        arch_peak_y,
        focus_x - arch_w * 0.45,
        arch_peak_y,
        focus_x - arch_w,
        0.0,
    );
    cr.close_path();
    let canopy_grad = cairo::LinearGradient::new(focus_x, 0.0, focus_x, arch_peak_y);
    if dark {
        canopy_grad.add_color_stop_rgba(0.0, 0.16, 0.22, 0.38, 0.78 * open_e);
        canopy_grad.add_color_stop_rgba(0.70, 0.36, 0.48, 0.72, 0.56 * open_e);
        canopy_grad.add_color_stop_rgba(1.0, 0.72, 0.84, 0.98, 0.44 * open_e);
    } else {
        canopy_grad.add_color_stop_rgba(0.0, 0.72, 0.82, 0.96, 0.65 * open_e);
        canopy_grad.add_color_stop_rgba(1.0, 0.95, 0.98, 1.0, 0.40 * open_e);
    }
    let _ = cr.set_source(&canopy_grad);
    let _ = cr.fill();

    // Silk lip highlight along the arch curve
    let arch_y = |x: f64| -> f64 {
        let xn = (x - focus_x) / arch_w;
        arch_peak_y * (1.0 - xn * xn).max(0.0)
    };
    let steps = 40;
    cr.set_line_width(if armed { 2.0 } else { 1.35 });
    for i in 0..steps {
        let t0 = -1.0 + 2.0 * (i as f64 / steps as f64);
        let t1 = -1.0 + 2.0 * ((i + 1) as f64 / steps as f64);
        let x0 = focus_x + t0 * arch_w * 0.90;
        let x1 = focus_x + t1 * arch_w * 0.90;
        let tm = 0.5 * (t0 + t1);
        let edge_fade = (1.0 - tm * tm).max(0.0).powf(1.25);
        let alpha = (if armed { 0.86 } else { 0.58 }) * edge_fade * open_e;
        if dark {
            cr.set_source_rgba(0.90, 0.97, 1.0, alpha);
        } else {
            cr.set_source_rgba(1.0, 1.0, 1.0, (alpha * 1.15).min(0.96));
        }
        cr.move_to(x0, arch_y(x0));
        cr.line_to(x1, arch_y(x1));
        let _ = cr.stroke();
    }

    // Dual razor-thin silk specular rim glint sweeping symmetrically outward during ingestion
    if ingest_env > 0.002 {
        let sweep_frac = clamp01(ingest_prog).powf(0.68) * 1.16;
        let center_spark = (1.0 - ingest_prog * 2.1).max(0.0).powf(1.40);
        cr.set_line_width(3.0);
        for i in 0..48 {
            let t0 = -1.0 + 2.0 * (i as f64 / 48.0);
            let t1 = -1.0 + 2.0 * ((i + 1) as f64 / 48.0);
            let tm = 0.5 * (t0 + t1);
            let packet = (-((tm.abs() - sweep_frac) / 0.17).powi(2)).exp()
                * (-(tm * tm * 1.05)).exp();
            let spark = (-(tm * tm * 10.0)).exp() * center_spark;
            let glint = (packet * 1.48 + spark * 1.15) * ingest_env;
            if glint > 0.02 {
                let x0 = focus_x + t0 * arch_w * 0.94;
                let x1 = focus_x + t1 * arch_w * 0.94;
                cr.set_source_rgba(0.88, 0.99, 1.0, glint.min(0.99));
                cr.move_to(x0, arch_y(x0));
                cr.line_to(x1, arch_y(x1));
                let _ = cr.stroke();
            }
        }
    }
    let _ = cr.restore();
}

fn draw_stardust_motes(
    cr: &cairo::Context,
    height: f64,
    anim: &PortalAnim,
    open_e: f64,
    ingest_bloom: f64,
    focus_x: f64,
    arch_peak_y: f64,
) {
    if open_e <= 0.04 {
        return;
    }
    let pull = clamp01(anim.pull);
    let vortex = clamp01(pull * 0.65 + ingest_bloom * 1.15);
    let mote_speed = 0.20 + 0.32 * pull + 0.48 * ingest_bloom;
    let start_y = (height - 24.0).min(255.0).max(120.0);
    let end_y = (arch_peak_y - 4.0).max(14.0);

    for i in 0..36 {
        let fi = i as f64;
        let s1 = hash11(fi * 17.31 + 3.7);
        let s2 = hash11(fi * 43.17 + 9.1);
        let s3 = hash11(fi * 91.73 + 1.3);

        let life = (s2 + anim.time * mote_speed * (0.52 + 0.68 * s3)).fract();
        let curved_life = life.powf(1.0 - 0.22 * vortex);
        let my = start_y + (end_y - start_y) * curved_life;

        let start_spread = 300.0;
        let end_spread = 62.0 - 42.0 * vortex;
        let spread = start_spread + (end_spread - start_spread) * curved_life.powf(0.85);
        let base_x = (s1 * 2.0 - 1.0) * spread;
        let swirl = (curved_life * 4.4 + fi * 1.7 + anim.time * (1.2 + s3)).sin()
            * 15.0
            * (1.0 - curved_life)
            * (0.45 + vortex);
        let mx = focus_x + base_x + swirl;

        let life_env = smoothstep(0.0, 0.14, life) * smoothstep(1.0, 0.78, life);
        let mouth_bloom = 1.0 + smoothstep(0.62, 0.94, life) * (0.48 + 0.78 * ingest_bloom);
        let twinkle = 0.58 + 0.42 * (anim.time * (3.6 + s1 * 4.2) + fi * 5.7).sin();
        let str = life_env
            * twinkle
            * mouth_bloom
            * open_e
            * (0.78 + 0.40 * pull + 0.48 * ingest_bloom);
        if str < 0.03 {
            continue;
        }

        let r = 1.4 + 1.7 * s3;
        cr.arc(mx, my, r * 2.6, 0.0, 2.0 * PI);
        cr.set_source_rgba(0.68, 0.92, 1.0, (str * 0.28).min(0.50));
        let _ = cr.fill();

        cr.arc(mx, my, r, 0.0, 2.0 * PI);
        cr.set_source_rgba(0.97, 0.99, 1.0, (str * 0.92).min(0.98));
        let _ = cr.fill();
    }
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
    time: f64,
) {
    rounded_rect(cr, x, y + 4.0, w, h, radius);
    cr.set_source_rgba(0.0, 0.0, 0.0, if dark { 0.42 } else { 0.16 });
    let _ = cr.fill();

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

    let breath = 0.85 + 0.15 * (time * 2.1).sin();
    cr.set_line_width(if armed { 1.65 } else { 1.15 });
    if dark {
        if armed {
            cr.set_source_rgba(0.73, 0.90, 0.99, 0.78 * breath);
        } else {
            cr.set_source_rgba(0.84, 0.92, 1.0, 0.32 * breath);
        }
    } else if armed {
        cr.set_source_rgba(0.04, 0.35, 0.97, 0.68 * breath);
    } else {
        cr.set_source_rgba(0.58, 0.64, 0.74, 0.36 * breath);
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

/// Build the Windows-matched Moonstone Pearl frosted glass file card (or full-bleed photo tile).
/// Cached once per beam by the Wayland portal loop to keep 60fps rendering allocation-free.
pub fn build_file_card_surface(spec: &GenieCardSpec) -> cairo::ImageSurface {
    // Try image thumbnail first via gtk4::gdk_pixbuf
    if let Some(ref p) = spec.thumb_path {
        let is_img = p
            .extension()
            .and_then(|e| e.to_str())
            .map(|e| {
                matches!(
                    e.to_ascii_lowercase().as_str(),
                    "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp"
                )
            })
            .unwrap_or(false);
        if is_img {
            if let Ok(meta) = std::fs::metadata(p) {
                if meta.len() < 8_000_000 {
                    if let Ok(pb) = gtk4::gdk_pixbuf::Pixbuf::from_file_at_scale(p, 144, 144, true)
                    {
                        use gtk4::prelude::GdkCairoContextExt;
                        let s = 144;
                        let surf = cairo::ImageSurface::create(cairo::Format::ARgb32, s, s)
                            .expect("img card surface");
                        let cr = cairo::Context::new(&surf).expect("img card cr");

                        let _ = cr.save();
                        rounded_rect(&cr, 2.0, 2.0, (s - 4) as f64, (s - 4) as f64, 22.0);
                        cr.clip();
                        let scale = ((s - 4) as f64 / pb.width().max(1) as f64)
                            .max((s - 4) as f64 / pb.height().max(1) as f64);
                        let dw = pb.width() as f64 * scale;
                        let dh = pb.height() as f64 * scale;
                        cr.translate((s as f64 - dw) * 0.5, (s as f64 - dh) * 0.5);
                        cr.scale(scale, scale);
                        cr.set_source_pixbuf(&pb, 0.0, 0.0);
                        let _ = cr.paint();
                        let _ = cr.restore();

                        // Luminous top glass specular sheen
                        let _ = cr.save();
                        rounded_rect(&cr, 2.0, 2.0, (s - 4) as f64, (s - 4) as f64, 22.0);
                        cr.clip();
                        let sheen = cairo::LinearGradient::new(0.0, 2.0, 0.0, s as f64 * 0.5);
                        sheen.add_color_stop_rgba(0.0, 1.0, 1.0, 1.0, 0.36);
                        sheen.add_color_stop_rgba(0.55, 0.92, 0.96, 1.0, 0.08);
                        sheen.add_color_stop_rgba(1.0, 1.0, 1.0, 1.0, 0.0);
                        let _ = cr.set_source(&sheen);
                        cr.rectangle(0.0, 0.0, s as f64, s as f64 * 0.5);
                        let _ = cr.fill();
                        let _ = cr.restore();

                        // Crisp pearl rim border
                        rounded_rect(&cr, 2.0, 2.0, (s - 4) as f64, (s - 4) as f64, 22.0);
                        cr.set_line_width(1.6);
                        cr.set_source_rgba(0.90, 0.96, 1.0, 0.72);
                        let _ = cr.stroke();

                        if spec.count > 1 {
                            let badge = format!("+{}", spec.count - 1);
                            rounded_rect(&cr, 100.0, 10.0, 34.0, 20.0, 10.0);
                            cr.set_source_rgba(0.95, 0.98, 1.0, 0.95);
                            let _ = cr.fill();
                            draw_text(&cr, 109.0, 24.0, &badge, 10.5, true, 0.04, 0.35, 0.97, 1.0);
                        }
                        surf.flush();
                        return surf;
                    }
                }
            }
        }
    }

    // Moonstone Pearl frosted glass file card (exact match to Windows OverlayView.tsx)
    let cw = 156;
    let ch = 136;
    let surf = cairo::ImageSurface::create(cairo::Format::ARgb32, cw, ch).expect("card surface");
    let cr = cairo::Context::new(&surf).expect("card cr");

    rounded_rect(&cr, 2.0, 2.0, (cw - 4) as f64, (ch - 4) as f64, 22.0);
    let bg = cairo::LinearGradient::new(0.0, 2.0, cw as f64, ch as f64);
    bg.add_color_stop_rgba(0.0, 1.0, 1.0, 1.0, 0.97);
    bg.add_color_stop_rgba(0.55, 0.945, 0.969, 1.0, 0.95);
    bg.add_color_stop_rgba(1.0, 0.890, 0.933, 1.0, 0.93);
    let _ = cr.set_source(&bg);
    let _ = cr.fill_preserve();

    // Soft ambient celestial top highlight
    let _ = cr.save();
    cr.clip();
    let glow = cairo::RadialGradient::new(46.0, 24.0, 6.0, 46.0, 26.0, 120.0);
    glow.add_color_stop_rgba(0.0, 0.73, 0.88, 1.0, 0.36);
    glow.add_color_stop_rgba(1.0, 1.0, 1.0, 1.0, 0.0);
    let _ = cr.set_source(&glow);
    cr.rectangle(0.0, 0.0, cw as f64, ch as f64);
    let _ = cr.fill();
    let _ = cr.restore();

    // Outer ice-pearl rim border
    rounded_rect(&cr, 2.0, 2.0, (cw - 4) as f64, (ch - 4) as f64, 22.0);
    cr.set_line_width(1.5);
    cr.set_source_rgba(0.75, 0.88, 1.0, 0.78);
    let _ = cr.stroke();

    // Top-left blue/slate icon tile (46x46)
    rounded_rect(&cr, 16.0, 16.0, 46.0, 46.0, 12.0);
    cr.set_source_rgba(0.039, 0.349, 0.969, 0.11);
    let _ = cr.fill_preserve();
    cr.set_line_width(1.2);
    cr.set_source_rgba(0.039, 0.349, 0.969, 0.20);
    let _ = cr.stroke();

    // Crisp #0a59f7 vector folded-page document glyph
    let _ = cr.save();
    cr.translate(28.0, 25.0);
    cr.set_source_rgba(0.039, 0.349, 0.969, 0.98);
    cr.set_line_width(2.0);
    cr.set_line_join(cairo::LineJoin::Round);
    cr.set_line_cap(cairo::LineCap::Round);
    cr.move_to(2.0, 1.0);
    cr.line_to(13.0, 1.0);
    cr.line_to(20.0, 8.0);
    cr.line_to(20.0, 26.0);
    cr.line_to(2.0, 26.0);
    cr.close_path();
    let _ = cr.stroke();
    cr.move_to(12.5, 1.0);
    cr.line_to(12.5, 8.5);
    cr.line_to(20.0, 8.5);
    cr.move_to(6.5, 14.5);
    cr.line_to(15.5, 14.5);
    cr.move_to(6.5, 19.5);
    cr.line_to(13.5, 19.5);
    let _ = cr.stroke();
    let _ = cr.restore();

    // Uppercase extension pill (.TXT, .PDF, .ZIP, etc.)
    let ext_raw = ellipsize(&spec.ext, 5);
    let ext_label = if ext_raw.starts_with('.') {
        ext_raw
    } else {
        format!(".{ext_raw}")
    };
    let badge_w = (ext_label.len() as f64 * 7.6 + 18.0).clamp(44.0, 68.0);
    let badge_x = cw as f64 - 16.0 - badge_w;
    rounded_rect(&cr, badge_x, 22.0, badge_w, 24.0, 12.0);
    cr.set_source_rgba(0.039, 0.349, 0.969, 0.13);
    let _ = cr.fill();
    draw_text(
        &cr,
        badge_x + 9.0,
        38.0,
        &ext_label,
        11.0,
        true,
        0.039,
        0.349,
        0.969,
        1.0,
    );

    // Bottom filename & subtitle
    let name = ellipsize(&spec.label, 16);
    draw_text(&cr, 16.0, 92.0, &name, 12.5, true, 0.059, 0.090, 0.165, 1.0);

    let sub = if spec.count > 1 {
        format!("+{} more files", spec.count - 1)
    } else {
        "Beaming…".to_string()
    };
    draw_text(&cr, 16.0, 111.0, &sub, 10.5, false, 0.278, 0.333, 0.412, 0.90);

    surf.flush();
    surf
}

fn draw_scurve_genie_surface(
    cr: &cairo::Context,
    card_surf: &cairo::ImageSurface,
    width: f64,
    height: f64,
    focus_x: f64,
    arch_w: f64,
    arch_peak_y: f64,
    start_x: f64,
    start_y: f64,
    p_raw: f64,
    mode_in: bool,
) {
    let p = clamp01(p_raw);
    let sw = card_surf.width() as f64;
    let sh = card_surf.height() as f64;

    let (y_top, y_bot, top_w, bot_w, x_top, x_bot, alpha, halo_boost) = if !mode_in {
        // Anticipation + smooth cosine S-curve suction UP into concave arch lip
        let a = clamp01(p / 0.135);
        let a_ease = (a * PI * 0.5).sin();
        let vac = clamp01((p - 0.135) / 0.865);

        let lift_scale = 1.0 + 0.048 * a_ease * (1.0 - smoothstep(0.0, 0.22, vac));
        let lift_y = -6.0 * a_ease;
        let y_start_top = (start_y + lift_y) - 0.5 * sh * lift_scale;
        let y_start_bot = (start_y + lift_y) + 0.5 * sh * lift_scale;

        let e_top = exp_ease(vac / 0.56, 2.2);
        let y_top = y_start_top + (arch_peak_y - y_start_top) * e_top
            - (vac - 0.56).max(0.0) * 115.0;
        let e_bot = exp_ease((vac - 0.04) / 0.96, 2.35);
        let y_bot = y_start_bot + ((arch_peak_y - 8.0) - y_start_bot) * e_bot;

        let top_w = lift_scale + (0.10 - lift_scale) * smoothstep(0.0, 0.62, vac).powf(0.85);
        let bot_w = lift_scale + (0.24 - lift_scale) * smoothstep(0.28, 1.0, vac).powf(1.30);

        let x_top_prog = smoothstep(0.0, 0.54, vac);
        let arc_bulge = (x_top_prog * PI).sin() * (start_x - focus_x) * 0.14;
        let x_top = start_x + (focus_x - start_x) * x_top_prog + arc_bulge;
        let x_bot = start_x + (focus_x - start_x) * smoothstep(0.12, 1.0, vac).powf(1.30);
        let alpha = 1.0 - smoothstep(0.90, 1.0, vac);
        let halo = 0.25 + 0.35 * a_ease + 0.35 * smoothstep(0.2, 0.7, vac);
        (y_top, y_bot, top_w, bot_w, x_top, x_bot, alpha, halo)
    } else {
        // Reversed S-curve Genie unfurl OUT of concave archY(x) lip
        let u = 1.0 - (1.0 - p).powf(1.90);
        let vac = clamp01(1.0 - u);
        let settle_over = (clamp01((p - 0.74) / 0.26) * PI).sin() * 0.015;

        let y_start_top = start_y - 0.5 * sh;
        let y_start_bot = start_y + 0.5 * sh;

        let top_vac = smoothstep(0.0, 0.64, vac).powf(0.80);
        let bot_vac = smoothstep(0.18, 1.0, vac).powf(1.35);
        let y_top = y_start_top + ((arch_peak_y - 14.0) - y_start_top) * top_vac + settle_over * 2.5;
        let y_bot = y_start_bot + ((arch_peak_y - 4.0) - y_start_bot) * bot_vac + settle_over * 4.5;

        let base_w = 1.0 + settle_over;
        let top_w = base_w + (0.10 - base_w) * smoothstep(0.0, 0.62, vac).powf(0.78);
        let bot_w = base_w + (0.22 - base_w) * smoothstep(0.32, 1.0, vac).powf(1.35);

        let x_top = start_x + (focus_x - start_x) * smoothstep(0.0, 0.55, vac);
        let x_bot = start_x + (focus_x - start_x) * smoothstep(0.15, 1.0, vac);
        let halo = smoothstep(0.04, 0.48, vac) * 0.50;
        (y_top, y_bot, top_w, bot_w, x_top, x_bot, 1.0, halo)
    };

    let span_y = (y_bot - y_top).max(4.0);

    // Clip cleanly below the curved concave arch lip archY(x)
    let _ = cr.save();
    cr.move_to(0.0, 0.0);
    cr.line_to((focus_x - arch_w).max(0.0), 0.0);
    cr.curve_to(
        focus_x - arch_w * 0.45,
        arch_peak_y,
        focus_x + arch_w * 0.45,
        arch_peak_y,
        (focus_x + arch_w).min(width),
        0.0,
    );
    cr.line_to(width, 0.0);
    cr.line_to(width, height);
    cr.line_to(0.0, height);
    cr.close_path();
    cr.clip();

    // Soft pearl-cyan outer halo behind flying card
    if halo_boost > 0.02 && alpha > 0.02 {
        let mid_cx = 0.5 * (x_top + x_bot);
        let mid_cy = 0.5 * (y_top + y_bot);
        let halo_r = (sw * 0.5 * (top_w + bot_w) * 0.65).max(36.0);
        let hgrad = cairo::RadialGradient::new(mid_cx, mid_cy, 4.0, mid_cx, mid_cy, halo_r);
        hgrad.add_color_stop_rgba(0.0, 0.68, 0.88, 1.0, 0.28 * halo_boost * alpha);
        hgrad.add_color_stop_rgba(1.0, 0.68, 0.88, 1.0, 0.0);
        let _ = cr.set_source(&hgrad);
        cr.arc(mid_cx, mid_cy, halo_r, 0.0, 2.0 * PI);
        let _ = cr.fill();
    }

    // Blit 96 horizontal cosine S-curve slices for razor-smooth shader-like edges
    let slices = 96;
    let slice_src_h = sh / slices as f64;
    for i in 0..slices {
        let tv0 = i as f64 / slices as f64;
        let tv1 = (i + 1) as f64 / slices as f64;
        let tvm = 0.5 * (tv0 + tv1);
        let s_curve = 0.5 - 0.5 * (PI * tvm).cos();

        let local_w = (sw * (top_w + (bot_w - top_w) * s_curve)).max(2.0);
        let cx = x_top + (x_bot - x_top) * s_curve;
        let dy0 = y_top + tv0 * span_y;
        let dy1 = y_top + tv1 * span_y;
        let slice_dst_h = (dy1 - dy0).max(0.5);

        if dy1 < 0.0 || dy0 > height {
            continue;
        }

        // Smooth optical dissolve right across the concave arch lip
        let lip_fade = smoothstep(arch_peak_y - 18.0, arch_peak_y + 8.0, dy0);
        let slice_alpha = alpha * lip_fade;
        if slice_alpha <= 0.01 {
            continue;
        }

        let _ = cr.save();
        cr.rectangle(cx - local_w * 0.5, dy0, local_w, slice_dst_h + 0.8);
        cr.clip();
        cr.translate(cx - local_w * 0.5, dy0);
        cr.scale(local_w / sw, (slice_dst_h + 0.4) / slice_src_h);
        cr.translate(0.0, -(tv0 * sh));
        let _ = cr.set_source_surface(card_surf, 0.0, 0.0);
        let _ = cr.paint_with_alpha(slice_alpha);

        // Luminous pearl-cyan throat glow near the arch lip
        let throat = (1.0 - s_curve) * smoothstep(arch_peak_y + 72.0, arch_peak_y, dy0) * 0.46;
        if throat > 0.01 {
            cr.set_source_rgba(0.86, 0.97, 1.0, throat * slice_alpha);
            let _ = cr.paint();
        }
        let _ = cr.restore();
    }
    let _ = cr.restore();

    // Pearl-cyan optical absorption / birth seam flare right where card neck crosses archY(x)
    if y_top <= arch_peak_y + 22.0 && y_bot >= arch_peak_y - 8.0 {
        let tv_lip = clamp01((arch_peak_y - y_top) / span_y);
        let s_lip = 0.5 - 0.5 * (PI * tv_lip).cos();
        let lip_cx = x_top + (x_bot - x_top) * s_lip;
        let seam_r = (sw * (top_w + (bot_w - top_w) * s_lip) * 0.78).clamp(32.0, 96.0);
        let sgrad = cairo::RadialGradient::new(
            lip_cx,
            arch_peak_y + 2.0,
            2.0,
            lip_cx,
            arch_peak_y + 2.0,
            seam_r,
        );
        sgrad.add_color_stop_rgba(0.0, 0.96, 1.0, 1.0, 0.96 * alpha);
        sgrad.add_color_stop_rgba(0.45, 0.66, 0.93, 1.0, 0.54 * alpha);
        sgrad.add_color_stop_rgba(1.0, 0.66, 0.93, 1.0, 0.0);
        let _ = cr.set_source(&sgrad);
        cr.arc(lip_cx, arch_peak_y + 2.0, seam_r, 0.0, 2.0 * PI);
        let _ = cr.fill();
    }
}

pub fn perimeter_pill_width(label: &str) -> f64 {
    if label.contains('/') {
        (72.0 + label.len() as f64 * 5.2).clamp(96.0, 124.0)
    } else {
        84.0
    }
}

pub fn compute_stadium_perimeter_point(w: f64, h: f64, inset: f64, frac: f64) -> (f64, f64) {
    let rx = (h * 0.5 - inset).max(1.0);
    let x_l = inset + rx;
    let x_r = x_l.max(w - inset - rx);
    let y_t = inset;
    let y_b = h - inset;
    let cx = w * 0.5;
    let cy = h * 0.5;

    let s_top_half = (x_r - cx).max(0.0);
    let s_full = (x_r - x_l).max(0.0);
    let s_arc = PI * rx;
    let total_len = (2.0 * s_full + 2.0 * s_arc).max(1.0);
    let dist = frac.clamp(0.0, 1.0) * total_len;

    if dist <= s_top_half {
        (cx + dist, y_t)
    } else if dist <= s_top_half + s_arc {
        let a = -PI * 0.5 + (dist - s_top_half) / rx;
        (x_r + rx * a.cos(), cy + rx * a.sin())
    } else if dist <= s_top_half + s_arc + s_full {
        (x_r - (dist - s_top_half - s_arc), y_b)
    } else if dist <= s_top_half + 2.0 * s_arc + s_full {
        let a = PI * 0.5 + (dist - s_top_half - s_arc - s_full) / rx;
        (x_l + rx * a.cos(), cy + rx * a.sin())
    } else {
        (x_l + (dist - s_top_half - 2.0 * s_arc - s_full), y_t)
    }
}

fn trace_stadium_arc(cr: &cairo::Context, x: f64, y: f64, w: f64, h: f64, inset: f64, frac: f64) {
    let rx = (h * 0.5 - inset).max(1.0);
    let x_l = x + inset + rx;
    let x_r = x_l.max(x + w - inset - rx);
    let y_t = y + inset;
    let y_b = y + h - inset;
    let cx = x + w * 0.5;
    let cy = y + h * 0.5;

    let s_top_half = (x_r - cx).max(0.0);
    let s_full = (x_r - x_l).max(0.0);
    let s_arc = PI * rx;
    let total_len = (2.0 * s_full + 2.0 * s_arc).max(1.0);
    let mut rem = frac.clamp(0.0, 1.0) * total_len;

    cr.new_path();
    cr.move_to(cx, y_t);

    if rem <= s_top_half {
        cr.line_to(cx + rem, y_t);
        return;
    }
    cr.line_to(x_r, y_t);
    rem -= s_top_half;

    if rem <= s_arc {
        let end_a = -PI * 0.5 + rem / rx;
        cr.arc(x_r, cy, rx, -PI * 0.5, end_a);
        return;
    }
    cr.arc(x_r, cy, rx, -PI * 0.5, PI * 0.5);
    rem -= s_arc;

    if rem <= s_full {
        cr.line_to(x_r - rem, y_b);
        return;
    }
    cr.line_to(x_l, y_b);
    rem -= s_full;

    if rem <= s_arc {
        let end_a = PI * 0.5 + rem / rx;
        cr.arc(x_l, cy, rx, PI * 0.5, end_a);
        return;
    }
    cr.arc(x_l, cy, rx, PI * 0.5, 1.5 * PI);
    rem -= s_arc;

    let seg5 = rem.min(s_top_half);
    cr.line_to(x_l + seg5, y_t);
}

fn draw_micro_circle_btn(
    cr: &cairo::Context,
    cx: f64,
    cy: f64,
    is_cancel: bool,
    dark: bool,
    hovered: bool,
) {
    let r = 10.5;
    cr.arc(cx, cy, r, 0.0, 2.0 * PI);
    if dark {
        cr.set_source_rgba(1.0, 1.0, 1.0, if hovered { 0.14 } else { 0.08 });
    } else {
        cr.set_source_rgba(0.06, 0.09, 0.15, if hovered { 0.12 } else { 0.07 });
    }
    let _ = cr.fill();

    if dark {
        cr.set_source_rgba(0.95, 0.97, 1.0, 0.88);
    } else {
        cr.set_source_rgba(0.06, 0.09, 0.15, 0.82);
    }
    cr.set_line_width(1.65);
    cr.set_line_cap(cairo::LineCap::Round);
    cr.set_line_join(cairo::LineJoin::Round);
    if is_cancel {
        cr.move_to(cx - 3.3, cy - 3.3);
        cr.line_to(cx + 3.3, cy + 3.3);
        cr.move_to(cx + 3.3, cy - 3.3);
        cr.line_to(cx - 3.3, cy + 3.3);
    } else {
        cr.move_to(cx - 3.8, cy + 1.6);
        cr.line_to(cx, cy - 2.2);
        cr.line_to(cx + 3.8, cy + 1.6);
    }
    let _ = cr.stroke();
}

fn draw_capsule_contents(
    cr: &cairo::Context,
    cap_x: f64,
    cap_y: f64,
    cap_w: f64,
    cap_h: f64,
    state: &PortalVisualState,
    anim: &PortalAnim,
) {
    match state {
        PortalVisualState::DragPortal {
            target_name,
            armed,
            dark,
        } => {
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 24.0, *dark, *armed, anim.time);
            let bob = (anim.time * 2.4).sin() * 1.4;
            draw_vela_glyph(cr, cap_x + 34.0, cap_y + 36.0 + bob, 0.34, *dark);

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
            draw_text(
                cr,
                cap_x + 64.0,
                cap_y + 32.0,
                &title,
                13.5,
                true,
                tr,
                tg,
                tb,
                1.0,
            );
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
            batch_label,
            pct,
            can_cancel,
            hovered,
            dark,
        } => {
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, false, anim.time);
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

            let title = ellipsize(filename, 22);
            draw_text(
                cr,
                cap_x + 58.0,
                cap_y + 27.0,
                &title,
                13.0,
                true,
                tr,
                tg,
                tb,
                1.0,
            );
            let dir_str = match batch_label {
                Some(b) => format!("{direction} {b}"),
                None => direction.clone(),
            };
            let sub = ellipsize(&format!("{dir_str} · {peer_name} · {pct}%"), 32);
            draw_text(
                cr,
                cap_x + 58.0,
                cap_y + 44.0,
                &sub,
                11.0,
                false,
                mr,
                mg,
                mb,
                0.95,
            );

            // Top-right Minimize & Cancel micro-buttons
            let min_cx = cap_x + cap_w - if *can_cancel { 48.0 } else { 22.0 };
            draw_micro_circle_btn(cr, min_cx, cap_y + 22.0, false, *dark, *hovered);
            if *can_cancel {
                draw_micro_circle_btn(cr, cap_x + cap_w - 22.0, cap_y + 22.0, true, *dark, *hovered);
            }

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

            let sweep_pos = ((anim.time * 0.85).fract() * (fill_w + 48.0)) - 24.0;
            if fill_w > 12.0 {
                let _ = cr.save();
                rounded_rect(cr, bar_x, bar_y, fill_w, 4.0, 2.0);
                cr.clip();
                let sgrad = cairo::LinearGradient::new(
                    bar_x + sweep_pos - 22.0,
                    bar_y,
                    bar_x + sweep_pos + 22.0,
                    bar_y,
                );
                sgrad.add_color_stop_rgba(0.0, 1.0, 1.0, 1.0, 0.0);
                sgrad.add_color_stop_rgba(0.5, 0.95, 0.99, 1.0, 0.85);
                sgrad.add_color_stop_rgba(1.0, 1.0, 1.0, 1.0, 0.0);
                let _ = cr.set_source(&sgrad);
                cr.rectangle(bar_x + sweep_pos - 22.0, bar_y, 44.0, 4.0);
                let _ = cr.fill();
                let _ = cr.restore();
            }
            cr.arc(bar_x + fill_w, bar_y + 2.0, 3.2, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.88, 0.97, 1.0, 0.92);
            let _ = cr.fill();
        }
        PortalVisualState::PerimeterPill {
            is_outgoing,
            is_image,
            label,
            pct,
            hovered,
            dark: _,
        } => {
            let rad = cap_h * 0.5;
            // Soft drop shadow + optional hover halo
            rounded_rect(cr, cap_x, cap_y + 3.0, cap_w, cap_h, rad);
            cr.set_source_rgba(0.0, 0.0, 0.0, 0.45);
            let _ = cr.fill();

            if *hovered {
                rounded_rect(cr, cap_x - 2.0, cap_y - 2.0, cap_w + 4.0, cap_h + 4.0, rad + 2.0);
                cr.set_source_rgba(0.73, 0.90, 0.99, 0.22);
                let _ = cr.fill();
            }

            // Obsidian glass capsule body
            rounded_rect(cr, cap_x, cap_y, cap_w, cap_h, rad);
            cr.set_source_rgba(10.0 / 255.0, 15.0 / 255.0, 26.0 / 255.0, 0.94);
            let _ = cr.fill();

            // Full perimeter track
            trace_stadium_arc(cr, cap_x, cap_y, cap_w, cap_h, 1.25, 1.0);
            cr.set_source_rgba(1.0, 1.0, 1.0, 0.14);
            cr.set_line_width(1.9);
            let _ = cr.stroke();

            // Clockwise luminous progress arc starting from 12 o'clock
            let frac = (*pct).clamp(2, 100) as f64 / 100.0;
            cr.set_line_cap(cairo::LineCap::Round);
            cr.set_line_join(cairo::LineJoin::Round);

            trace_stadium_arc(cr, cap_x, cap_y, cap_w, cap_h, 1.25, frac);
            cr.set_source_rgba(0.73, 0.90, 0.99, 0.36);
            cr.set_line_width(4.2);
            let _ = cr.stroke();

            trace_stadium_arc(cr, cap_x, cap_y, cap_w, cap_h, 1.25, frac);
            let grad = cairo::LinearGradient::new(cap_x, cap_y, cap_x + cap_w, cap_y + cap_h);
            grad.add_color_stop_rgba(0.0, 0.73, 0.90, 0.99, 0.95);
            grad.add_color_stop_rgba(0.5, 0.49, 0.83, 0.99, 0.98);
            grad.add_color_stop_rgba(1.0, 1.0, 1.0, 1.0, 1.0);
            let _ = cr.set_source(&grad);
            cr.set_line_width(2.0);
            let _ = cr.stroke();

            // Glowing white comet tip
            let (rel_x, rel_y) = compute_stadium_perimeter_point(cap_w, cap_h, 1.25, frac);
            let tip_x = cap_x + rel_x;
            let tip_y = cap_y + rel_y;
            cr.arc(tip_x, tip_y, 4.2, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.73, 0.90, 0.99, 0.36);
            let _ = cr.fill();
            cr.arc(tip_x, tip_y, 1.85, 0.0, 2.0 * PI);
            cr.set_source_rgba(1.0, 1.0, 1.0, 1.0);
            let _ = cr.fill();

            // Left circular icon badge
            let badge_cx = cap_x + 13.0;
            let badge_cy = cap_y + cap_h * 0.5;
            cr.arc(badge_cx, badge_cy, 8.0, 0.0, 2.0 * PI);
            cr.set_source_rgba(1.0, 1.0, 1.0, 0.10);
            let _ = cr.fill();

            cr.set_source_rgba(0.96, 0.97, 1.0, 0.95);
            cr.set_line_width(1.55);
            cr.set_line_cap(cairo::LineCap::Round);
            cr.set_line_join(cairo::LineJoin::Round);
            if *is_outgoing {
                cr.move_to(badge_cx, badge_cy + 3.2);
                cr.line_to(badge_cx, badge_cy - 3.2);
                cr.move_to(badge_cx - 2.8, badge_cy - 0.5);
                cr.line_to(badge_cx, badge_cy - 3.2);
                cr.line_to(badge_cx + 2.8, badge_cy - 0.5);
                let _ = cr.stroke();
            } else if *is_image {
                rounded_rect(cr, badge_cx - 3.6, badge_cy - 3.2, 7.2, 6.4, 1.2);
                let _ = cr.stroke();
                cr.arc(badge_cx - 1.3, badge_cy - 1.0, 0.8, 0.0, 2.0 * PI);
                let _ = cr.fill();
            } else {
                rounded_rect(cr, badge_cx - 2.8, badge_cy - 3.4, 5.6, 6.8, 1.0);
                let _ = cr.stroke();
            }

            // Percentage / batch label
            draw_text(
                cr,
                cap_x + 25.5,
                cap_y + 17.0,
                label,
                11.2,
                true,
                0.96,
                0.97,
                1.0,
                0.98,
            );
        }
        PortalVisualState::IncomingComplete {
            filename,
            peer_name,
            dark,
        } => {
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, false, anim.time);

            let ripple_p = (anim.time * 0.75).fract();
            let ripple_r = 8.0 + 13.0 * ripple_p;
            let ripple_a = (1.0 - ripple_p).powf(1.4) * 0.55;
            cr.arc(cap_x + 30.0, cap_y + 34.0, ripple_r, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.20, 0.83, 0.60, ripple_a);
            cr.set_line_width(1.6);
            let _ = cr.stroke();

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
            draw_text(
                cr,
                cap_x + 52.0,
                cap_y + 29.0,
                &title,
                13.0,
                true,
                tr,
                tg,
                tb,
                1.0,
            );
            let sub = ellipsize(&format!("Received from {peer_name} · Click to open"), 38);
            draw_text(
                cr,
                cap_x + 52.0,
                cap_y + 48.0,
                &sub,
                11.0,
                false,
                mr,
                mg,
                mb,
                0.95,
            );
        }
        PortalVisualState::OutgoingComplete {
            filename,
            peer_name,
            dark,
        } => {
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 24.0, *dark, true, anim.time);

            let ripple_p = (anim.time * 0.85).fract();
            cr.arc(cap_x + 30.0, cap_y + 32.0, 9.0 + 11.0 * ripple_p, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.56, 0.88, 1.0, (1.0 - ripple_p).powf(1.3) * 0.50);
            cr.set_line_width(1.6);
            let _ = cr.stroke();

            cr.arc(cap_x + 30.0, cap_y + 32.0, 9.5, 0.0, 2.0 * PI);
            cr.set_source_rgba(0.20, 0.83, 0.60, 0.94);
            let _ = cr.fill();
            cr.set_source_rgba(0.98, 1.0, 1.0, 0.98);
            cr.set_line_width(2.0);
            cr.move_to(cap_x + 25.5, cap_y + 32.0);
            cr.line_to(cap_x + 29.0, cap_y + 35.5);
            cr.line_to(cap_x + 35.0, cap_y + 28.5);
            let _ = cr.stroke();

            let (tr, tg, tb) = if *dark {
                (0.96, 0.97, 1.0)
            } else {
                (0.06, 0.09, 0.15)
            };
            let (mr, mg, mb) = if *dark {
                (0.65, 0.78, 0.92)
            } else {
                (0.32, 0.42, 0.55)
            };

            let title = ellipsize(&format!("Sent {filename}"), 30);
            draw_text(
                cr,
                cap_x + 52.0,
                cap_y + 27.0,
                &title,
                13.0,
                true,
                tr,
                tg,
                tb,
                1.0,
            );
            let sub = ellipsize(&format!("Beamed to {peer_name}"), 36);
            draw_text(
                cr,
                cap_x + 52.0,
                cap_y + 45.0,
                &sub,
                11.0,
                false,
                mr,
                mg,
                mb,
                0.95,
            );
        }
        PortalVisualState::PairCard {
            peer_name,
            code,
            dark,
        } => {
            draw_island_shell(cr, cap_x, cap_y, cap_w, cap_h, 22.0, *dark, true, anim.time);
            let bob = (anim.time * 2.4).sin() * 1.2;
            draw_vela_glyph(cr, cap_x + 32.0, cap_y + 38.0 + bob, 0.30, *dark);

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
            draw_text(
                cr,
                cap_x + 58.0,
                cap_y + 28.0,
                &title,
                12.5,
                true,
                tr,
                tg,
                tb,
                1.0,
            );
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
        PortalVisualState::IdleSensor => {}
    }
}

/// Render ONLY the settled capsule onto a tight offscreen surface for GPU Pass 3 or Genie warp.
/// Returns `(surface, cap_w, cap_h, settled_top_y, border_radius_px)`.
pub fn render_capsule_surface(
    state: &PortalVisualState,
    anim: &PortalAnim,
) -> Option<(cairo::ImageSurface, f64, f64, f64, f64)> {
    let (cap_w, cap_h, cap_y, radius, pad): (f64, f64, f64, f64, f64) = match state {
        PortalVisualState::DragPortal { .. } => (340.0, 72.0, 86.0, 24.0, 8.0),
        PortalVisualState::TransferCapsule { .. } => (356.0, 72.0, 86.0, 22.0, 8.0),
        PortalVisualState::PerimeterPill { label, .. } => {
            (perimeter_pill_width(label), 26.0, 10.0, 13.0, 12.0)
        }
        PortalVisualState::IncomingComplete { .. } => (350.0, 68.0, 86.0, 22.0, 8.0),
        PortalVisualState::OutgoingComplete { .. } => (340.0, 64.0, 86.0, 24.0, 8.0),
        PortalVisualState::PairCard { .. } => (350.0, 76.0, 86.0, 22.0, 8.0),
        PortalVisualState::IdleSensor => return None,
    };
    let sw = (cap_w + pad * 2.0).ceil() as i32;
    let sh = (cap_h + pad * 2.0).ceil() as i32;
    let surf = cairo::ImageSurface::create(cairo::Format::ARgb32, sw, sh).ok()?;
    {
        let cr = cairo::Context::new(&surf).ok()?;
        draw_capsule_contents(&cr, pad, pad, cap_w, cap_h, state, anim);
    }
    surf.flush();
    Some((surf, cap_w + pad * 2.0, cap_h + pad * 2.0, cap_y - pad, radius))
}

pub fn render_portal_cairo(
    cr: &cairo::Context,
    width: f64,
    height: f64,
    state: &PortalVisualState,
    anim: &PortalAnim,
    genie_card: Option<&GenieCardSpec>,
    cached_card: Option<&cairo::ImageSurface>,
) {
    cr.set_operator(cairo::Operator::Clear);
    let _ = cr.paint();
    cr.set_operator(cairo::Operator::Over);

    if matches!(state, PortalVisualState::IdleSensor) && genie_card.is_none() {
        cr.set_operator(cairo::Operator::Source);
        cr.set_source_rgba(0.0, 0.0, 0.0, 1.0 / 255.0);
        let _ = cr.paint();
        return;
    }

    let open_e = smoothstep(0.0, 1.0, anim.open);
    let pull = clamp01(anim.pull);
    let ingest_prog = 1.0 - clamp01(anim.ingest);
    let ingest_active = if anim.ingest > 0.002 && anim.ingest < 0.998 {
        1.0
    } else {
        0.0
    };
    let ingest_env = smoothstep(0.0, 0.085, ingest_prog)
        * (1.0 - ingest_prog).max(0.0).powf(1.42)
        * ingest_active;
    let ingest_bloom = ingest_env.powf(0.80);
    let focus_x = width * (0.5 + (anim.pointer_x.clamp(0.15, 0.85) - 0.5) * 0.22);
    let arch_w = 310.0 + 36.0 * pull + 54.0 * ingest_bloom;
    let arch_peak_y = 30.0 * open_e + pull * 5.0 + ingest_bloom * 6.0;

    let armed = matches!(
        state,
        PortalVisualState::DragPortal { armed: true, .. }
            | PortalVisualState::PairCard { .. }
            | PortalVisualState::OutgoingComplete { .. }
    ) || genie_card.is_some();
    let dark = match state {
        PortalVisualState::DragPortal { dark, .. }
        | PortalVisualState::TransferCapsule { dark, .. }
        | PortalVisualState::PerimeterPill { dark, .. }
        | PortalVisualState::IncomingComplete { dark, .. }
        | PortalVisualState::OutgoingComplete { dark, .. }
        | PortalVisualState::PairCard { dark, .. } => *dark,
        PortalVisualState::IdleSensor => genie_card.map(|g| g.dark).unwrap_or(true),
    };

    if !matches!(state, PortalVisualState::PerimeterPill { .. }) {
        // 1. Aurora volumetric dome + canopy + dual silk rim glint sweep
        draw_aurora_dome(
            cr,
            armed,
            dark,
            anim,
            open_e,
            ingest_prog,
            ingest_env,
            ingest_bloom,
            focus_x,
            arch_w,
            arch_peak_y,
        );

        // 2. 36 rising micro-stardust motes
        draw_stardust_motes(cr, height, anim, open_e, ingest_bloom, focus_x, arch_peak_y);
    }

    // 3. Flying Genie File Card (96-slice Moonstone Pearl S-curve suction up into the arch lip)
    if let Some(card) = genie_card {
        let owned_surf;
        let card_surf = match cached_card {
            Some(s) => s,
            None => {
                owned_surf = build_file_card_surface(card);
                &owned_surf
            }
        };
        let start_x = width * card.start_x.clamp(0.20, 0.80);
        let start_y = card.start_y.clamp(115.0, (height - 76.0).max(120.0));
        draw_scurve_genie_surface(
            cr,
            card_surf,
            width,
            height,
            focus_x,
            arch_w,
            arch_peak_y,
            start_x,
            start_y,
            card.progress,
            false,
        );
    }

    // 4. Capsule (either S-curve Genie IN/OUT warped or spring open/retract)
    if !anim.capsule_hidden && !matches!(state, PortalVisualState::IdleSensor) {
        let (cap_w, cap_h, cap_y): (f64, f64, f64) = match state {
            PortalVisualState::DragPortal { .. } => (340.0, 72.0, 72.0),
            PortalVisualState::TransferCapsule { .. } => (356.0, 72.0, 70.0),
            PortalVisualState::PerimeterPill { label, .. } => {
                (perimeter_pill_width(label), 26.0, 10.0)
            }
            PortalVisualState::IncomingComplete { .. } => (350.0, 68.0, 70.0),
            PortalVisualState::OutgoingComplete { .. } => (340.0, 64.0, 70.0),
            PortalVisualState::PairCard { .. } => (350.0, 76.0, 70.0),
            PortalVisualState::IdleSensor => (0.0, 0.0, 0.0),
        };

        if anim.genie_out > 0.001 || (anim.genie_in > 0.001 && anim.genie_in < 0.999) {
            let pad = 12.0;
            let off_w = (cap_w + pad * 2.0).ceil() as i32;
            let off_h = (cap_h + pad * 2.0).ceil() as i32;
            let off_surf =
                cairo::ImageSurface::create(cairo::Format::ARgb32, off_w, off_h).expect("off surf");
            {
                let ocr = cairo::Context::new(&off_surf).expect("off cr");
                draw_capsule_contents(&ocr, pad, pad, cap_w, cap_h, state, anim);
            }
            off_surf.flush();
            let (p, mode_in) = if anim.genie_out > 0.001 {
                (anim.genie_out, false)
            } else {
                (anim.genie_in, true)
            };
            draw_scurve_genie_surface(
                cr,
                &off_surf,
                width,
                height,
                focus_x,
                arch_w,
                arch_peak_y,
                width / 2.0,
                cap_y + cap_h / 2.0,
                p,
                mode_in,
            );
        } else {
            let cap_x = (width - cap_w) / 2.0;
            let cap_cx = width / 2.0;
            let cap_cy = cap_y + cap_h / 2.0;
            let capsule_alpha = if anim.opening {
                smoothstep(0.0, 0.55, anim.open)
            } else {
                open_e
            };
            if capsule_alpha > 0.01 {
                let _ = cr.save();
                let spring_t = if anim.opening {
                    ease_out_back(anim.open)
                } else {
                    open_e
                };
                let ty = (1.0 - spring_t) * if anim.opening { -74.0 } else { -66.0 };
                let sx = 0.78 + 0.22 * spring_t.min(1.03);
                let sy = 0.62 + 0.38 * spring_t.min(1.03);
                cr.translate(cap_cx, cap_cy + ty);
                cr.scale(sx, sy);
                cr.translate(-cap_cx, -cap_cy);

                let use_group = capsule_alpha < 0.995;
                if use_group {
                    cr.push_group();
                }
                draw_capsule_contents(cr, cap_x, cap_y, cap_w, cap_h, state, anim);
                if use_group {
                    let _ = cr.pop_group_to_source();
                    let _ = cr.paint_with_alpha(capsule_alpha);
                }
                let _ = cr.restore();
            }
        }
    }
}

pub fn render_to_argb_buffer(
    width: i32,
    height: i32,
    state: &PortalVisualState,
    anim: &PortalAnim,
    genie_card: Option<&GenieCardSpec>,
    cached_card: Option<&cairo::ImageSurface>,
) -> Vec<u8> {
    let mut surface =
        cairo::ImageSurface::create(cairo::Format::ARgb32, width, height).expect("cairo surface");
    {
        let cr = cairo::Context::new(&surface).expect("cairo context");
        render_portal_cairo(&cr, width as f64, height as f64, state, anim, genie_card, cached_card);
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

#[cfg(test)]
mod tests {
    use super::{
        build_file_card_surface, compute_stadium_perimeter_point, render_capsule_surface,
        render_to_argb_buffer, GenieCardSpec, PortalAnim, PortalVisualState,
    };

    #[test]
    fn renders_all_animation_phases_without_panic() {
        let states = [
            PortalVisualState::IdleSensor,
            PortalVisualState::DragPortal {
                target_name: "Vivo V2322".into(),
                armed: true,
                dark: true,
            },
            PortalVisualState::TransferCapsule {
                direction: "Sending".into(),
                filename: "demo.zip".into(),
                peer_name: "Vivo V2322".into(),
                batch_label: Some("2/3".into()),
                pct: 64,
                can_cancel: true,
                hovered: false,
                dark: true,
            },
            PortalVisualState::PerimeterPill {
                is_outgoing: false,
                is_image: true,
                label: "2/3 · 64%".into(),
                pct: 64,
                hovered: true,
                dark: true,
            },
            PortalVisualState::OutgoingComplete {
                filename: "demo.zip".into(),
                peer_name: "Vivo V2322".into(),
                dark: true,
            },
            PortalVisualState::IncomingComplete {
                filename: "photo.png".into(),
                peer_name: "Vivo V2322".into(),
                dark: false,
            },
            PortalVisualState::PairCard {
                peer_name: "Pixel".into(),
                code: "482910".into(),
                dark: true,
            },
        ];
        let genie = GenieCardSpec {
            label: "results.txt".into(),
            ext: "TXT".into(),
            count: 2,
            thumb_path: None,
            start_x: 0.48,
            start_y: 148.0,
            progress: 0.42,
            dark: true,
        };
        let cached = build_file_card_surface(&genie);
        let anims = [
            PortalAnim {
                time: 0.2,
                open: 0.65,
                opening: true,
                pull: 0.6,
                ingest: 0.0,
                pointer_x: 0.35,
                genie_in: 0.0,
                genie_out: 0.0,
                capsule_hidden: true,
            },
            PortalAnim {
                time: 1.5,
                open: 1.0,
                opening: true,
                pull: 0.85,
                ingest: 0.65,
                pointer_x: 0.5,
                genie_in: 0.45,
                genie_out: 0.0,
                capsule_hidden: false,
            },
            PortalAnim {
                time: 2.1,
                open: 0.9,
                opening: false,
                pull: 0.4,
                ingest: 0.6,
                pointer_x: 0.65,
                genie_in: 0.0,
                genie_out: 0.5,
                capsule_hidden: false,
            },
        ];

        for st in &states {
            for an in &anims {
                let buf_cached = render_to_argb_buffer(1200, 300, st, an, Some(&genie), Some(&cached));
                assert_eq!(buf_cached.len(), 1200 * 300 * 4);
                let buf_uncached = render_to_argb_buffer(1200, 300, st, an, Some(&genie), None);
                assert_eq!(buf_uncached.len(), 1200 * 300 * 4);
            }
        }
    }

    #[test]
    fn perimeter_point_walks_clockwise_from_top_center() {
        let w = 96.0;
        let h = 26.0;
        let (x0, y0) = compute_stadium_perimeter_point(w, h, 1.25, 0.0);
        assert!((x0 - 48.0).abs() < 1e-6);
        assert!((y0 - 1.25).abs() < 1e-6);

        let (x50, y50) = compute_stadium_perimeter_point(w, h, 1.25, 0.5);
        assert!((x50 - 48.0).abs() < 0.5);
        assert!((y50 - (h - 1.25)).abs() < 1e-6);

        let (x100, y100) = compute_stadium_perimeter_point(w, h, 1.25, 1.0);
        assert!((x100 - 48.0).abs() < 0.5);
        assert!((y100 - 1.25).abs() < 1e-6);
    }

    #[test]
    fn renders_perimeter_pill_surface() {
        let st = PortalVisualState::PerimeterPill {
            is_outgoing: true,
            is_image: false,
            label: "1/3 · 42%".into(),
            pct: 42,
            hovered: false,
            dark: true,
        };
        let surf = render_capsule_surface(&st, &PortalAnim::default());
        assert!(surf.is_some());
    }
}
