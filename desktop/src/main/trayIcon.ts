import zlib from 'node:zlib';
import { nativeImage, nativeTheme } from 'electron';

function crc32(buf: Buffer): number {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i += 1) {
    c ^= buf[i];
    for (let k = 0; k < 8; k += 1) {
      c = (c >>> 1) ^ (0xedb88320 & -(c & 1));
    }
  }
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type: string, data: Buffer): Buffer {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const tag = Buffer.from(type, 'ascii');
  const body = Buffer.concat([tag, data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body), 0);
  return Buffer.concat([len, body, crc]);
}

function encodePngRgba(width: number, height: number, rgba: Uint8Array): Buffer {
  const raw = Buffer.alloc((width * 4 + 1) * height);
  for (let y = 0; y < height; y += 1) {
    const rowStart = y * (width * 4 + 1);
    raw[rowStart] = 0;
    raw.set(rgba.subarray(y * width * 4, (y + 1) * width * 4), rowStart + 1);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;

  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', zlib.deflateSync(raw)),
    pngChunk('IEND', Buffer.alloc(0)),
  ]);
}

type Pt = [number, number];

function sampleCubic(p0: Pt, p1: Pt, p2: Pt, p3: Pt, steps: number, out: Pt[]): void {
  for (let i = 1; i <= steps; i += 1) {
    const t = i / steps;
    const mt = 1 - t;
    const x =
      mt * mt * mt * p0[0] +
      3 * mt * mt * t * p1[0] +
      3 * mt * t * t * p2[0] +
      t * t * t * p3[0];
    const y =
      mt * mt * mt * p0[1] +
      3 * mt * mt * t * p1[1] +
      3 * mt * t * t * p2[1] +
      t * t * t * p3[1];
    out.push([x, y]);
  }
}

function sampleQuad(p0: Pt, p1: Pt, p2: Pt, steps: number, out: Pt[]): void {
  for (let i = 1; i <= steps; i += 1) {
    const t = i / steps;
    const mt = 1 - t;
    out.push([
      mt * mt * p0[0] + 2 * mt * t * p1[0] + t * t * p2[0],
      mt * mt * p0[1] + 2 * mt * t * p1[1] + t * t * p2[1],
    ]);
  }
}

function pointInPoly(px: number, py: number, poly: Pt[]): boolean {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i, i += 1) {
    const xi = poly[i][0];
    const yi = poly[i][1];
    const xj = poly[j][0];
    const yj = poly[j][1];
    if (yi > py !== yj > py && px < ((xj - xi) * (py - yi)) / (yj - yi) + xi) {
      inside = !inside;
    }
  }
  return inside;
}

// Exact Vela twin-sail + tapered horizon silhouette (mapped from assets/vela-mark-mono.svg into [0..100] with tight tray framing)
function buildVelaMarkPolygons(): Pt[][] {
  // Zoom mark (originally bbox x:11.8..88.2, y:20.6..73.2) cleanly into 4..96 horizontally, vertically centered
  const scale = 1.18;
  const mapPt = ([x, y]: Pt): Pt => [50 + (x - 50) * scale, 50 + (y - 47) * scale];

  const foresail: Pt[] = [[53.3, 31.3]];
  sampleCubic([53.3, 31.3], [50.6, 41.8], [44.5, 51.6], [34.5, 59.0], 18, foresail);
  sampleQuad([34.5, 59.0], [25.6, 60.2], [18.5, 64.0], 12, foresail);
  sampleCubic([18.5, 64.0], [24.4, 54.8], [39.2, 43.0], [53.3, 31.3], 18, foresail);

  const mainsail: Pt[] = [[58.2, 20.6]];
  sampleCubic([58.2, 20.6], [70.5, 27.5], [78.8, 41.8], [76.5, 56.5], 20, mainsail);
  sampleQuad([76.5, 56.5], [75.8, 60.0], [74.4, 62.3], 8, mainsail);
  sampleQuad([74.4, 62.3], [58.8, 57.4], [41.5, 58.9], 14, mainsail);
  sampleCubic([41.5, 58.9], [51.8, 50.8], [58.6, 37.8], [58.2, 20.6], 20, mainsail);

  // Slightly bolder horizon arc (+1.2% belly) so it stays razor-crisp at 16px taskbar DPI
  const horizon: Pt[] = [[11.8, 73.2]];
  sampleQuad([11.8, 73.2], [50.0, 50.6], [88.2, 73.2], 22, horizon);
  sampleQuad([88.2, 73.2], [50.0, 60.0], [11.8, 73.2], 22, horizon);

  return [foresail.map(mapPt), mainsail.map(mapPt), horizon.map(mapPt)];
}

const VELA_MARK_POLYS = buildVelaMarkPolygons();

function renderVelaTrayPng(size: number, connected: boolean, darkTaskbar: boolean): Buffer {
  const rgba = new Uint8Array(size * size * 4);
  const sub = 4; // 4x4 supersampling for crisp anti-aliased edges at 16px & 32px
  const invSub2 = 1 / (sub * sub);

  const [r, g, b] = darkTaskbar
    ? connected
      ? [248, 250, 252]
      : [156, 168, 184]
    : connected
      ? [15, 23, 42]
      : [100, 116, 139];
  const maxAlpha = connected ? 255 : 210;

  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      let hits = 0;
      for (let sy = 0; sy < sub; sy += 1) {
        const py = ((y + (sy + 0.5) / sub) / size) * 100;
        for (let sx = 0; sx < sub; sx += 1) {
          const px = ((x + (sx + 0.5) / sub) / size) * 100;
          if (
            pointInPoly(px, py, VELA_MARK_POLYS[0]) ||
            pointInPoly(px, py, VELA_MARK_POLYS[1]) ||
            pointInPoly(px, py, VELA_MARK_POLYS[2])
          ) {
            hits += 1;
          }
        }
      }
      if (hits > 0) {
        const idx = (y * size + x) * 4;
        rgba[idx] = r;
        rgba[idx + 1] = g;
        rgba[idx + 2] = b;
        rgba[idx + 3] = Math.round(hits * invSub2 * maxAlpha);
      }
    }
  }

  return encodePngRgba(size, size, rgba);
}

// Crisp transparent monochrome Vela twin-sail + horizon silhouette tray glyph (16px + 32px HiDPI)
export function createTrayIcon(connected: boolean): Electron.NativeImage {
  const darkTaskbar = nativeTheme.shouldUseDarkColors;
  const img = nativeImage.createEmpty();
  img.addRepresentation({
    scaleFactor: 1.0,
    width: 16,
    height: 16,
    buffer: renderVelaTrayPng(16, connected, darkTaskbar),
  });
  img.addRepresentation({
    scaleFactor: 2.0,
    width: 32,
    height: 32,
    buffer: renderVelaTrayPng(32, connected, darkTaskbar),
  });
  return img;
}
