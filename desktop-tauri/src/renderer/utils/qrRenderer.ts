// Zero-dependency ISO/IEC 18004 QR encoder (Versions 1..10, EC Level Q)
// and Cool Slate-Obsidian branded rounded SVG renderer.

export interface WifiQrOptions {
  ssid: string;
  password?: string;
  security?: 'WPA' | 'WEP' | 'nopass';
  hidden?: boolean;
}

interface QrVersionSpec {
  version: number;
  size: number;
  maxBytes: number;
  totalDataCw: number;
  ecPerBlock: number;
  g1Blocks: number;
  g1DataCw: number;
  g2Blocks: number;
  g2DataCw: number;
  alignCenters: readonly number[];
}

// ISO/IEC 18004 Table 7 & Table 9 (Byte mode, Error Correction Level Q)
const QR_SPECS_Q: readonly QrVersionSpec[] = [
  { version: 1, size: 21, maxBytes: 11, totalDataCw: 13, ecPerBlock: 13, g1Blocks: 1, g1DataCw: 13, g2Blocks: 0, g2DataCw: 0, alignCenters: [] },
  { version: 2, size: 25, maxBytes: 20, totalDataCw: 22, ecPerBlock: 22, g1Blocks: 1, g1DataCw: 22, g2Blocks: 0, g2DataCw: 0, alignCenters: [6, 18] },
  { version: 3, size: 29, maxBytes: 32, totalDataCw: 34, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 17, g2Blocks: 0, g2DataCw: 0, alignCenters: [6, 22] },
  { version: 4, size: 33, maxBytes: 46, totalDataCw: 48, ecPerBlock: 26, g1Blocks: 2, g1DataCw: 24, g2Blocks: 0, g2DataCw: 0, alignCenters: [6, 26] },
  { version: 5, size: 37, maxBytes: 60, totalDataCw: 62, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 15, g2Blocks: 2, g2DataCw: 16, alignCenters: [6, 30] },
  { version: 6, size: 41, maxBytes: 74, totalDataCw: 76, ecPerBlock: 24, g1Blocks: 4, g1DataCw: 19, g2Blocks: 0, g2DataCw: 0, alignCenters: [6, 34] },
  { version: 7, size: 45, maxBytes: 86, totalDataCw: 88, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 14, g2Blocks: 4, g2DataCw: 15, alignCenters: [6, 22, 38] },
  { version: 8, size: 49, maxBytes: 108, totalDataCw: 110, ecPerBlock: 22, g1Blocks: 4, g1DataCw: 18, g2Blocks: 2, g2DataCw: 19, alignCenters: [6, 24, 42] },
  { version: 9, size: 53, maxBytes: 130, totalDataCw: 132, ecPerBlock: 20, g1Blocks: 4, g1DataCw: 16, g2Blocks: 4, g2DataCw: 17, alignCenters: [6, 26, 46] },
  { version: 10, size: 57, maxBytes: 151, totalDataCw: 154, ecPerBlock: 24, g1Blocks: 6, g1DataCw: 19, g2Blocks: 2, g2DataCw: 20, alignCenters: [6, 28, 50] },
];

// GF(256) lookup tables with primitive polynomial 0x11D
const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i += 1) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i += 1) {
    GF_EXP[i] = GF_EXP[i - 255];
  }
})();

function gfMul(a: number, b: number): number {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function buildRsGenerator(degree: number): Uint8Array {
  let poly = new Uint8Array([1]);
  for (let i = 0; i < degree; i += 1) {
    const next = new Uint8Array(poly.length + 1);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j += 1) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function computeRsEcc(data: Uint8Array, ecLen: number): Uint8Array {
  const gen = buildRsGenerator(ecLen);
  const rem = new Uint8Array(ecLen);
  for (let i = 0; i < data.length; i += 1) {
    const factor = data[i] ^ rem[0];
    for (let j = 0; j < ecLen - 1; j += 1) {
      rem[j] = rem[j + 1] ^ gfMul(gen[j + 1], factor);
    }
    rem[ecLen - 1] = gfMul(gen[ecLen], factor);
  }
  return rem;
}

function encodeDataCodewords(bytes: Uint8Array, spec: QrVersionSpec): Uint8Array {
  const bits: number[] = [];
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i -= 1) {
      bits.push((val >>> i) & 1);
    }
  };

  // Byte mode indicator (0100) + character count (8 bits for V1..9, 16 bits for V10)
  pushBits(0b0100, 4);
  pushBits(bytes.length, spec.version <= 9 ? 8 : 16);
  for (let i = 0; i < bytes.length; i += 1) {
    pushBits(bytes[i], 8);
  }

  const totalDataBits = spec.totalDataCw * 8;
  const terminatorLen = Math.min(4, totalDataBits - bits.length);
  for (let i = 0; i < terminatorLen; i += 1) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);

  const out = new Uint8Array(spec.totalDataCw);
  const byteCount = bits.length / 8;
  for (let i = 0; i < byteCount; i += 1) {
    let b = 0;
    for (let j = 0; j < 8; j += 1) {
      b = (b << 1) | bits[i * 8 + j];
    }
    out[i] = b;
  }

  let padIdx = 0;
  for (let i = byteCount; i < spec.totalDataCw; i += 1) {
    out[i] = padIdx % 2 === 0 ? 0xec : 0x11;
    padIdx += 1;
  }
  return out;
}

function interleaveBlocks(dataCw: Uint8Array, spec: QrVersionSpec): Uint8Array {
  const dataBlocks: Uint8Array[] = [];
  const ecBlocks: Uint8Array[] = [];
  let offset = 0;

  for (let i = 0; i < spec.g1Blocks; i += 1) {
    const block = dataCw.subarray(offset, offset + spec.g1DataCw);
    offset += spec.g1DataCw;
    dataBlocks.push(block);
    ecBlocks.push(computeRsEcc(block, spec.ecPerBlock));
  }
  for (let i = 0; i < spec.g2Blocks; i += 1) {
    const block = dataCw.subarray(offset, offset + spec.g2DataCw);
    offset += spec.g2DataCw;
    dataBlocks.push(block);
    ecBlocks.push(computeRsEcc(block, spec.ecPerBlock));
  }

  const totalBlocks = dataBlocks.length;
  const totalOut = spec.totalDataCw + totalBlocks * spec.ecPerBlock;
  const interleaved = new Uint8Array(totalOut);
  let pos = 0;

  const maxDataLen = Math.max(spec.g1DataCw, spec.g2DataCw);
  for (let i = 0; i < maxDataLen; i += 1) {
    for (let b = 0; b < totalBlocks; b += 1) {
      if (i < dataBlocks[b].length) {
        interleaved[pos++] = dataBlocks[b][i];
      }
    }
  }
  for (let i = 0; i < spec.ecPerBlock; i += 1) {
    for (let b = 0; b < totalBlocks; b += 1) {
      interleaved[pos++] = ecBlocks[b][i];
    }
  }
  return interleaved;
}

function computeFormatBitsQ(mask: number): number {
  // EC Level Q indicator = 0b11
  const data = (0b11 << 3) | (mask & 0b111);
  let rem = data << 10;
  for (let bit = 14; bit >= 10; bit -= 1) {
    if (rem & (1 << bit)) {
      rem ^= 0x537 << (bit - 10);
    }
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function computeVersionBits(version: number): number {
  let rem = version << 12;
  for (let bit = 17; bit >= 12; bit -= 1) {
    if (rem & (1 << bit)) {
      rem ^= 0x1f25 << (bit - 12);
    }
  }
  return (version << 12) | rem;
}

function shouldFlipMask(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0:
      return (r + c) % 2 === 0;
    case 1:
      return r % 2 === 0;
    case 2:
      return c % 3 === 0;
    case 3:
      return (r + c) % 3 === 0;
    case 4:
      return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5:
      return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6:
      return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    case 7:
      return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    default:
      return false;
  }
}

function writeFormatInfo(modules: boolean[][], size: number, mask: number): void {
  const bits = computeFormatBitsQ(mask);
  const bitAt = (i: number) => Boolean((bits >>> (14 - i)) & 1);

  // Copy 1 around top-left finder
  for (let i = 0; i <= 5; i += 1) modules[8][i] = bitAt(i);
  modules[8][7] = bitAt(6);
  modules[8][8] = bitAt(7);
  modules[7][8] = bitAt(8);
  for (let i = 0; i <= 5; i += 1) modules[5 - i][8] = bitAt(9 + i);

  // Copy 2 along bottom-left and top-right finders
  for (let i = 0; i <= 6; i += 1) modules[size - 1 - i][8] = bitAt(i);
  for (let i = 0; i <= 7; i += 1) modules[8][size - 8 + i] = bitAt(7 + i);
}

function evaluatePenalty(modules: boolean[][], size: number): number {
  let penalty = 0;

  // Rule 1: runs of 5+ same-colored modules in rows and columns
  for (let r = 0; r < size; r += 1) {
    let runColor = modules[r][0];
    let runLen = 1;
    for (let c = 1; c < size; c += 1) {
      if (modules[r][c] === runColor) {
        runLen += 1;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runColor = modules[r][c];
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }
  for (let c = 0; c < size; c += 1) {
    let runColor = modules[0][c];
    let runLen = 1;
    for (let r = 1; r < size; r += 1) {
      if (modules[r][c] === runColor) {
        runLen += 1;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runColor = modules[r][c];
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }

  // Rule 2: 2x2 blocks of same color
  for (let r = 0; r < size - 1; r += 1) {
    for (let c = 0; c < size - 1; c += 1) {
      const color = modules[r][c];
      if (
        color === modules[r][c + 1] &&
        color === modules[r + 1][c] &&
        color === modules[r + 1][c + 1]
      ) {
        penalty += 3;
      }
    }
  }

  // Rule 3: finder-like 1:1:3:1:1 patterns with 4-module light quiet side
  const isFinderSeq = (get: (idx: number) => boolean, start: number): boolean => {
    const a =
      !get(start) &&
      !get(start + 1) &&
      !get(start + 2) &&
      !get(start + 3) &&
      get(start + 4) &&
      !get(start + 5) &&
      get(start + 6) &&
      get(start + 7) &&
      get(start + 8) &&
      !get(start + 9) &&
      get(start + 10);
    if (a) return true;
    return (
      get(start) &&
      !get(start + 1) &&
      get(start + 2) &&
      get(start + 3) &&
      get(start + 4) &&
      !get(start + 5) &&
      get(start + 6) &&
      !get(start + 7) &&
      !get(start + 8) &&
      !get(start + 9) &&
      !get(start + 10)
    );
  };
  for (let r = 0; r < size; r += 1) {
    const row = modules[r];
    for (let c = 0; c <= size - 11; c += 1) {
      if (isFinderSeq((i) => row[i], c)) penalty += 40;
    }
  }
  for (let c = 0; c < size; c += 1) {
    for (let r = 0; r <= size - 11; r += 1) {
      if (isFinderSeq((i) => modules[i][c], r)) penalty += 40;
    }
  }

  // Rule 4: dark/light balance
  let dark = 0;
  for (let r = 0; r < size; r += 1) {
    for (let c = 0; c < size; c += 1) {
      if (modules[r][c]) dark += 1;
    }
  }
  const total = size * size;
  const k = Math.floor(Math.abs(dark * 20 - total * 10) / total);
  penalty += k * 10;

  return penalty;
}

export function generateQrMatrix(text: string): boolean[][] | null {
  if (!text) return null;
  const bytes = new TextEncoder().encode(text);
  if (bytes.length === 0) return null;

  const spec = QR_SPECS_Q.find((s) => bytes.length <= s.maxBytes);
  if (!spec) return null;

  const size = spec.size;
  const base: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false));
  const isFn: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false));

  const setFn = (r: number, c: number, dark: boolean) => {
    if (r >= 0 && r < size && c >= 0 && c < size) {
      base[r][c] = dark;
      isFn[r][c] = true;
    }
  };

  // 3 Finder patterns + 1-module separators
  const drawFinder = (top: number, left: number) => {
    for (let dr = -1; dr <= 7; dr += 1) {
      for (let dc = -1; dc <= 7; dc += 1) {
        const r = top + dr;
        const c = left + dc;
        if (r < 0 || r >= size || c < 0 || c >= size) continue;
        const inside = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const dark =
          inside &&
          (dr === 0 ||
            dr === 6 ||
            dc === 0 ||
            dc === 6 ||
            (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
        setFn(r, c, dark);
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  // Timing patterns
  for (let i = 8; i < size - 8; i += 1) {
    setFn(6, i, i % 2 === 0);
    setFn(i, 6, i % 2 === 0);
  }

  // Alignment patterns
  const centers = spec.alignCenters;
  for (let i = 0; i < centers.length; i += 1) {
    for (let j = 0; j < centers.length; j += 1) {
      const cr = centers[i];
      const cc = centers[j];
      const overlapsFinder =
        (i === 0 && j === 0) ||
        (i === 0 && j === centers.length - 1) ||
        (i === centers.length - 1 && j === 0);
      if (overlapsFinder) continue;
      for (let dr = -2; dr <= 2; dr += 1) {
        for (let dc = -2; dc <= 2; dc += 1) {
          const dist = Math.max(Math.abs(dr), Math.abs(dc));
          setFn(cr + dr, cc + dc, dist !== 1);
        }
      }
    }
  }

  // Reserve format info cells + fixed dark module
  for (let i = 0; i <= 8; i += 1) {
    if (i !== 6) {
      isFn[8][i] = true;
      isFn[i][8] = true;
    }
  }
  for (let i = 0; i < 8; i += 1) {
    isFn[8][size - 1 - i] = true;
    isFn[size - 1 - i][8] = true;
  }
  setFn(size - 8, 8, true);

  // Version information for V7..V10
  if (spec.version >= 7) {
    const vBits = computeVersionBits(spec.version);
    for (let i = 0; i < 18; i += 1) {
      const dark = Boolean((vBits >>> i) & 1);
      const a = Math.floor(i / 3);
      const b = size - 11 + (i % 3);
      setFn(a, b, dark);
      setFn(b, a, dark);
    }
  }

  // Interleaved data + RS error correction bits
  const dataCw = encodeDataCodewords(bytes, spec);
  const codewords = interleaveBlocks(dataCw, spec);
  let bitIdx = 0;
  const totalBits = codewords.length * 8;

  let upward = true;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < size; step += 1) {
      const r = upward ? size - 1 - step : step;
      for (let dx = 0; dx < 2; dx += 1) {
        const c = right - dx;
        if (isFn[r][c]) continue;
        let bit = false;
        if (bitIdx < totalBits) {
          bit = Boolean((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1);
          bitIdx += 1;
        }
        base[r][c] = bit;
      }
    }
    upward = !upward;
  }

  // Evaluate all 8 masks and select the lowest penalty
  let bestMask = 0;
  let bestPenalty = Number.POSITIVE_INFINITY;
  let bestMatrix: boolean[][] = base;

  for (let mask = 0; mask < 8; mask += 1) {
    const candidate: boolean[][] = Array.from({ length: size }, (_, r) => {
      const row = base[r].slice();
      for (let c = 0; c < size; c += 1) {
        if (!isFn[r][c] && shouldFlipMask(mask, r, c)) {
          row[c] = !row[c];
        }
      }
      return row;
    });
    writeFormatInfo(candidate, size, mask);
    const score = evaluatePenalty(candidate, size);
    if (score < bestPenalty) {
      bestPenalty = score;
      bestMask = mask;
      bestMatrix = candidate;
    }
  }

  void bestMask;
  return bestMatrix;
}

function isInsideFinder(r: number, c: number, size: number): boolean {
  return (
    (r < 7 && c < 7) ||
    (r < 7 && c >= size - 7) ||
    (r >= size - 7 && c < 7)
  );
}

function fmtNum(n: number): string {
  return Number(n.toFixed(3)).toString();
}

export function renderBrandedQrSvg(text: string): string | null {
  const matrix = generateQrMatrix(text);
  if (!matrix) return null;

  const n = matrix.length;
  const quiet = 2;
  const viewSize = n + quiet * 2;
  const center = n / 2;

  // Keep total quiet cutout strictly <= 18% of QR matrix width
  const cutoutSize = Math.floor(n * 0.18 * 100) / 100;
  const cutoutHalf = cutoutSize / 2;
  const cutoutMin = center - cutoutHalf;
  const cutoutMax = center + cutoutHalf;

  const badgeSize = cutoutSize * 0.84;
  const badgeX = quiet + center - badgeSize / 2;
  const badgeY = quiet + center - badgeSize / 2;
  const badgeRx = badgeSize * 0.28;

  const rects: string[] = [];
  for (let r = 0; r < n; r += 1) {
    for (let c = 0; c < n; c += 1) {
      if (!matrix[r][c]) continue;
      if (isInsideFinder(r, c, n)) continue;
      const mx = c + 0.5;
      const my = r + 0.5;
      if (mx >= cutoutMin && mx <= cutoutMax && my >= cutoutMin && my <= cutoutMax) {
        continue;
      }
      rects.push(
        `<rect x="${fmtNum(quiet + c + 0.04)}" y="${fmtNum(quiet + r + 0.04)}" width="0.92" height="0.92" rx="0.28"/>`
      );
    }
  }

  // Rounded outer finder frames and inner finder eyes
  const finderOrigins: readonly [number, number][] = [
    [0, 0],
    [0, n - 7],
    [n - 7, 0],
  ];
  const finders = finderOrigins
    .map(([fr, fc]) => {
      const fx = quiet + fc;
      const fy = quiet + fr;
      return [
        `<rect x="${fmtNum(fx + 0.5)}" y="${fmtNum(fy + 0.5)}" width="6" height="6" rx="1.45" fill="none" stroke="#14171E" stroke-width="1"/>`,
        `<rect x="${fmtNum(fx + 2)}" y="${fmtNum(fy + 2)}" width="3" height="3" rx="0.85" fill="#14171E"/>`,
      ].join('');
    })
    .join('');

  // Centered Obsidian Pearl V-Wing mark inside compact dark slate badge
  // Original V-Wing geometry bounds: x in [8, 92] (w=84), y in [24, 84] (h=60), center=(50, 54)
  const emblemW = badgeSize * 0.72;
  const emblemScale = emblemW / 84;
  const emblemTx = quiet + center - 50 * emblemScale;
  const emblemTy = quiet + center - 54 * emblemScale;

  const cutoutRect = `<rect x="${fmtNum(quiet + cutoutMin)}" y="${fmtNum(quiet + cutoutMin)}" width="${fmtNum(cutoutSize)}" height="${fmtNum(cutoutSize)}" rx="${fmtNum(cutoutSize * 0.3)}" fill="#F5F7FA"/>`;
  const badgeRect = `<rect x="${fmtNum(badgeX)}" y="${fmtNum(badgeY)}" width="${fmtNum(badgeSize)}" height="${fmtNum(badgeSize)}" rx="${fmtNum(badgeRx)}" fill="#14171E"/>`;
  const vWing = [
    `<g transform="translate(${fmtNum(emblemTx)} ${fmtNum(emblemTy)}) scale(${fmtNum(emblemScale)})">`,
    '<path fill="#A69F95" d="M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z"/>',
    '<path fill="#F5F7FA" d="M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z"/>',
    '</g>',
  ].join('');

  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${viewSize} ${viewSize}" role="img" aria-label="Vela QR code"><rect width="${viewSize}" height="${viewSize}" fill="#F5F7FA"/><g fill="#14171E">${rects.join('')}</g>${finders}${cutoutRect}${badgeRect}${vWing}</svg>`;
}

function escapeWifiQrField(raw: string): string {
  return raw.replace(/([\\;,:"])/g, '\\$1');
}

export function formatWifiQrPayload(opts: WifiQrOptions): string {
  const sec: 'WPA' | 'WEP' | 'nopass' =
    opts.security ?? (opts.password ? 'WPA' : 'nopass');
  const parts = [`T:${sec}`, `S:${escapeWifiQrField(opts.ssid)}`];
  if (sec !== 'nopass') {
    parts.push(`P:${escapeWifiQrField(opts.password ?? '')}`);
  }
  if (opts.hidden) {
    parts.push('H:true');
  }
  return `WIFI:${parts.join(';')};;`;
}
