use base64::Engine;
use image::ImageReader;
use std::path::Path;

pub fn guess_mime(filename: &str) -> &'static str {
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    match ext.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "bmp" => "image/bmp",
        "svg" => "image/svg+xml",
        "heic" => "image/heic",
        "mp4" => "video/mp4",
        "mov" => "video/quicktime",
        "webm" => "video/webm",
        "mkv" => "video/x-matroska",
        "mp3" => "audio/mpeg",
        "wav" => "audio/wav",
        "flac" => "audio/flac",
        "pdf" => "application/pdf",
        "zip" => "application/zip",
        "7z" => "application/x-7z-compressed",
        "rar" => "application/vnd.rar",
        "apk" => "application/vnd.android.package-archive",
        "txt" => "text/plain",
        "md" => "text/markdown",
        "json" => "application/json",
        "csv" => "text/csv",
        "doc" => "application/msword",
        "docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" => "application/vnd.ms-excel",
        "xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" => "application/vnd.ms-powerpoint",
        "pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        _ => "application/octet-stream",
    }
}

pub fn is_image_mime(mime: &str, filename: &str) -> bool {
    if mime.to_ascii_lowercase().starts_with("image/") {
        return true;
    }
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    matches!(ext.as_str(), "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp")
}

pub fn is_video_mime(mime: &str, filename: &str) -> bool {
    if mime.to_ascii_lowercase().starts_with("video/") {
        return true;
    }
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    matches!(ext.as_str(), "mp4" | "mov" | "webm" | "mkv" | "avi" | "m4v")
}

pub fn classify_file_category(filename: &str, mime: &str) -> &'static str {
    let ext = Path::new(filename)
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    let clean_mime = mime
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();

    if matches!(
        ext.as_str(),
        "jpg"
            | "jpeg"
            | "png"
            | "webp"
            | "gif"
            | "bmp"
            | "heic"
            | "heif"
            | "svg"
            | "ico"
            | "avif"
            | "tiff"
            | "arw"
            | "dng"
            | "cr2"
            | "cr3"
            | "nef"
            | "raf"
            | "orf"
            | "rw2"
            | "pef"
            | "srw"
            | "raw"
    ) || clean_mime.starts_with("image/")
    {
        return "Images";
    }
    if matches!(
        ext.as_str(),
        "mp4"
            | "mov"
            | "mkv"
            | "webm"
            | "avi"
            | "m4v"
            | "3gp"
            | "flv"
            | "wmv"
            | "mts"
            | "m2ts"
            | "ts"
            | "mpg"
            | "mpeg"
            | "mxf"
    ) || clean_mime.starts_with("video/")
    {
        return "Videos";
    }
    if matches!(
        ext.as_str(),
        "mp3" | "wav" | "flac" | "m4a" | "aac" | "ogg" | "opus" | "wma"
    ) || clean_mime.starts_with("audio/")
    {
        return "Audio";
    }
    if matches!(
        ext.as_str(),
        "zip" | "rar" | "7z" | "tar" | "gz" | "tgz" | "bz2" | "xz" | "iso"
    ) {
        return "Archives";
    }
    if matches!(
        ext.as_str(),
        "apk" | "apks" | "xapk" | "exe" | "msi" | "msix" | "dmg" | "deb" | "rpm" | "appimage"
    ) {
        return "Apps";
    }
    if matches!(
        ext.as_str(),
        "pdf"
            | "doc"
            | "docx"
            | "xls"
            | "xlsx"
            | "ppt"
            | "pptx"
            | "txt"
            | "md"
            | "csv"
            | "json"
            | "xml"
            | "rtf"
            | "odt"
            | "ods"
            | "odp"
            | "epub"
            | "log"
            | "yaml"
            | "yml"
    ) || clean_mime.starts_with("text/")
        || matches!(
            clean_mime.as_str(),
            "application/pdf"
                | "application/rtf"
                | "application/json"
                | "application/xml"
                | "application/msword"
                | "application/vnd.ms-excel"
                | "application/vnd.ms-powerpoint"
        )
        || clean_mime.contains("officedocument")
        || clean_mime.contains("opendocument")
    {
        return "Documents";
    }
    if matches!(
        clean_mime.as_str(),
        "application/zip"
            | "application/x-7z-compressed"
            | "application/vnd.rar"
            | "application/gzip"
            | "application/x-tar"
    ) {
        return "Archives";
    }
    if matches!(
        clean_mime.as_str(),
        "application/vnd.android.package-archive"
            | "application/x-msdownload"
            | "application/x-msi"
    ) {
        return "Apps";
    }
    "Others"
}

fn encode_jpeg_thumb(path: &Path, max_dim: u32, quality: u8, max_bytes: Option<usize>) -> Option<String> {
    let reader = ImageReader::open(path).ok()?.with_guessed_format().ok()?;
    let img = reader.decode().ok()?;
    let resized = img.thumbnail(max_dim, max_dim).to_rgb8();
    let mut buf = Vec::new();
    let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut buf, quality);
    enc.encode_image(&resized).ok()?;
    if buf.is_empty() {
        return None;
    }
    if let Some(limit) = max_bytes {
        if buf.len() > limit {
            return None;
        }
    }
    Some(base64::engine::general_purpose::STANDARD.encode(buf))
}

pub fn create_micro_thumbnail_base64(path: &Path) -> Option<String> {
    if !is_image_mime("", path.to_string_lossy().as_ref()) {
        return None;
    }
    encode_jpeg_thumb(path, 96, 62, Some(5120))
}

pub fn create_thumbnail_base64(path: &Path) -> Option<String> {
    if !is_image_mime("", path.to_string_lossy().as_ref()) {
        return None;
    }
    encode_jpeg_thumb(path, 220, 68, None)
}

type Pt = (f64, f64);

fn sample_cubic(p0: Pt, p1: Pt, p2: Pt, p3: Pt, steps: usize, out: &mut Vec<Pt>) {
    for i in 1..=steps {
        let t = i as f64 / steps as f64;
        let mt = 1.0 - t;
        let x = mt * mt * mt * p0.0
            + 3.0 * mt * mt * t * p1.0
            + 3.0 * mt * t * t * p2.0
            + t * t * t * p3.0;
        let y = mt * mt * mt * p0.1
            + 3.0 * mt * mt * t * p1.1
            + 3.0 * mt * t * t * p2.1
            + t * t * t * p3.1;
        out.push((x, y));
    }
}

fn point_in_poly(px: f64, py: f64, poly: &[Pt]) -> bool {
    let mut inside = false;
    let n = poly.len();
    let mut j = n.saturating_sub(1);
    for i in 0..n {
        let (xi, yi) = poly[i];
        let (xj, yj) = poly[j];
        if ((yi > py) != (yj > py)) && (px < (xj - xi) * (py - yi) / (yj - yi) + xi) {
            inside = !inside;
        }
        j = i;
    }
    inside
}

fn build_vela_mark_polygons() -> [Vec<Pt>; 2] {
    let scale = 1.18;
    let map_pt = |(x, y): Pt| (50.0 + (x - 50.0) * scale, 50.0 + (y - 54.9) * scale);

    // Right Recessed Wing
    let mut right_wing = vec![(86.4, 31.0)];
    sample_cubic((86.4, 31.0), (81.4, 40.4), (75.6, 50.0), (69.2, 56.6), 18, &mut right_wing);
    sample_cubic((69.2, 56.6), (63.6, 61.6), (56.8, 61.2), (51.4, 54.4), 16, &mut right_wing);
    sample_cubic((51.4, 54.4), (56.8, 43.4), (65.4, 31.4), (79.0, 31.0), 18, &mut right_wing);

    // Left Foreground Wing
    let mut left_wing = vec![(13.6, 31.0)];
    sample_cubic((13.6, 31.0), (27.6, 30.8), (36.2, 35.0), (44.2, 48.2), 18, &mut left_wing);
    sample_cubic((44.2, 48.2), (49.6, 57.0), (55.2, 65.0), (65.8, 63.4), 16, &mut left_wing);
    sample_cubic((65.8, 63.4), (67.6, 63.1), (69.2, 62.4), (70.6, 61.4), 8, &mut left_wing);
    sample_cubic((70.6, 61.4), (65.0, 70.6), (58.6, 78.6), (49.8, 78.8), 16, &mut left_wing);
    sample_cubic((49.8, 78.8), (41.6, 79.0), (36.8, 73.4), (31.2, 63.4), 16, &mut left_wing);
    sample_cubic((31.2, 63.4), (25.0, 52.2), (19.2, 41.2), (13.6, 31.0), 18, &mut left_wing);

    [
        right_wing.into_iter().map(map_pt).collect(),
        left_wing.into_iter().map(map_pt).collect(),
    ]
}

/// 4x4 supersampled monochrome Vela Obsidian Pearl V-wing RGBA glyph for tray icon
pub fn render_tray_rgba(size: u32, connected: bool, dark_taskbar: bool) -> Vec<u8> {
    let polys = build_vela_mark_polygons();
    let mut rgba = vec![0u8; (size * size * 4) as usize];
    let sub = 4u32;
    let inv_sub2 = 1.0 / (sub * sub) as f64;
    let (r, g, b): (u8, u8, u8) = match (dark_taskbar, connected) {
        (true, true) => (248, 250, 252),
        (true, false) => (156, 168, 184),
        (false, true) => (15, 23, 42),
        (false, false) => (100, 116, 139),
    };
    let max_alpha = if connected { 255.0 } else { 210.0 };

    for y in 0..size {
        for x in 0..size {
            let mut hits = 0u32;
            for sy in 0..sub {
                let py = ((y as f64 + (sy as f64 + 0.5) / sub as f64) / size as f64) * 100.0;
                for sx in 0..sub {
                    let px = ((x as f64 + (sx as f64 + 0.5) / sub as f64) / size as f64) * 100.0;
                    if point_in_poly(px, py, &polys[0]) || point_in_poly(px, py, &polys[1]) {
                        hits += 1;
                    }
                }
            }
            if hits > 0 {
                let idx = ((y * size + x) * 4) as usize;
                rgba[idx] = r;
                rgba[idx + 1] = g;
                rgba[idx + 2] = b;
                rgba[idx + 3] = (hits as f64 * inv_sub2 * max_alpha).round() as u8;
            }
        }
    }
    rgba
}
