import zlib from 'node:zlib';
import { nativeImage } from 'electron';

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

// Clean HarmonyOS NEXT circular portal ring tray glyph (#0A59F7 active / neutral gray offline)
export function createTrayIcon(connected: boolean): Electron.NativeImage {
  const size = 32;
  const rgba = new Uint8Array(size * size * 4);
  const cx = (size - 1) / 2;
  const cy = (size - 1) / 2;

  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      const dx = (x - cx) / (size / 2);
      const dy = (y - cy) / (size / 2);
      const r = Math.hypot(dx, dy);
      const idx = (y * size + x) * 4;

      const disc = Math.max(0, Math.min(1, (0.86 - r) * 14));
      const ringDist = Math.abs(r - 0.5);
      const ring = Math.max(0, 1 - ringDist / 0.14);

      if (disc > 0.01) {
        const bgR = connected ? 10 : 120;
        const bgG = connected ? 89 : 126;
        const bgB = connected ? 247 : 138;

        const outR = Math.round(bgR * (1 - ring * 0.92) + 255 * (ring * 0.92));
        const outG = Math.round(bgG * (1 - ring * 0.92) + 255 * (ring * 0.92));
        const outB = Math.round(bgB * (1 - ring * 0.92) + 255 * (ring * 0.92));

        rgba[idx] = outR;
        rgba[idx + 1] = outG;
        rgba[idx + 2] = outB;
        rgba[idx + 3] = Math.round(disc * 255);
      }
    }
  }

  return nativeImage.createFromBuffer(encodePngRgba(size, size, rgba));
}
