import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {
  WEB_DROP_DURATION_MS,
  type WebDropSessionSnapshot,
  type WebDropSharedFile,
} from '../shared/ipc';
import { guessMime } from './mime';

// =========================================================
// Pure-TypeScript Offline QR Code Encoder (ISO/IEC 18004)
// Byte mode, Versions 1..6, ECC Level M (fallback L for V6)
// ZERO external dependencies, ZERO CDNs
// =========================================================

interface QrVersionSpec {
  version: number;
  ecLevelBits: number; // M = 0 (00), L = 1 (01)
  ecPerBlock: number;
  blockDataSizes: number[];
  alignment: number[];
}

const QR_SPECS: QrVersionSpec[] = [
  { version: 1, ecLevelBits: 0, ecPerBlock: 10, blockDataSizes: [16], alignment: [] },
  { version: 2, ecLevelBits: 0, ecPerBlock: 16, blockDataSizes: [28], alignment: [6, 18] },
  { version: 3, ecLevelBits: 0, ecPerBlock: 26, blockDataSizes: [44], alignment: [6, 22] },
  { version: 4, ecLevelBits: 0, ecPerBlock: 18, blockDataSizes: [32, 32], alignment: [6, 26] },
  { version: 5, ecLevelBits: 0, ecPerBlock: 24, blockDataSizes: [43, 43], alignment: [6, 30] },
  { version: 6, ecLevelBits: 0, ecPerBlock: 16, blockDataSizes: [27, 27, 27, 27], alignment: [6, 34] },
  { version: 6, ecLevelBits: 1, ecPerBlock: 18, blockDataSizes: [68, 68], alignment: [6, 34] },
];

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

function rsGeneratorPoly(degree: number): Uint8Array {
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

function rsComputeEc(data: Uint8Array, ecLen: number): Uint8Array {
  const gen = rsGeneratorPoly(ecLen);
  const rem = new Uint8Array(ecLen);
  for (let i = 0; i < data.length; i += 1) {
    const factor = data[i] ^ rem[0];
    rem.copyWithin(0, 1);
    rem[ecLen - 1] = 0;
    if (factor !== 0) {
      for (let j = 0; j < ecLen; j += 1) {
        rem[j] ^= gfMul(gen[j + 1], factor);
      }
    }
  }
  return rem;
}

function encodeDataCodewords(payload: Uint8Array, totalDataBytes: number): Uint8Array {
  const bits: number[] = [];
  const pushBits = (val: number, count: number) => {
    for (let i = count - 1; i >= 0; i -= 1) {
      bits.push((val >> i) & 1);
    }
  };

  // Byte mode indicator (0100) + 8-bit length (versions 1..9) + raw UTF-8 bytes
  pushBits(0b0100, 4);
  pushBits(payload.length, 8);
  for (let i = 0; i < payload.length; i += 1) {
    pushBits(payload[i], 8);
  }

  const maxBits = totalDataBytes * 8;
  const termLen = Math.min(4, maxBits - bits.length);
  pushBits(0, termLen);
  while (bits.length % 8 !== 0) bits.push(0);

  const out = new Uint8Array(totalDataBytes);
  const byteCount = bits.length / 8;
  for (let i = 0; i < byteCount; i += 1) {
    let b = 0;
    for (let k = 0; k < 8; k += 1) {
      b = (b << 1) | bits[i * 8 + k];
    }
    out[i] = b;
  }

  const padBytes = [0xec, 0x11];
  for (let i = byteCount; i < totalDataBytes; i += 1) {
    out[i] = padBytes[(i - byteCount) & 1];
  }
  return out;
}

function maskCondition(maskId: number, r: number, c: number): boolean {
  switch (maskId) {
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
    default:
      return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
  }
}

function computeFormatBits(ecLevelBits: number, maskId: number): number {
  const data = ((ecLevelBits & 0x3) << 3) | (maskId & 0x7);
  let rem = data << 10;
  for (let i = 4; i >= 0; i -= 1) {
    if ((rem >> (i + 10)) & 1) {
      rem ^= 0x537 << i;
    }
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function evaluatePenalty(matrix: boolean[][]): number {
  const n = matrix.length;
  let penalty = 0;

  // Rule 1: runs of >= 5 same color in rows & cols
  for (let r = 0; r < n; r += 1) {
    let runLen = 1;
    for (let c = 1; c < n; c += 1) {
      if (matrix[r][c] === matrix[r][c - 1]) {
        runLen += 1;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }
  for (let c = 0; c < n; c += 1) {
    let runLen = 1;
    for (let r = 1; r < n; r += 1) {
      if (matrix[r][c] === matrix[r - 1][c]) {
        runLen += 1;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }

  // Rule 2: 2x2 blocks of same color
  for (let r = 0; r < n - 1; r += 1) {
    for (let c = 0; c < n - 1; c += 1) {
      const v = matrix[r][c];
      if (matrix[r][c + 1] === v && matrix[r + 1][c] === v && matrix[r + 1][c + 1] === v) {
        penalty += 3;
      }
    }
  }

  // Rule 4: dark/light balance
  let dark = 0;
  for (let r = 0; r < n; r += 1) {
    for (let c = 0; c < n; c += 1) {
      if (matrix[r][c]) dark += 1;
    }
  }
  const pct = (dark * 100) / (n * n);
  penalty += Math.floor(Math.abs(pct - 50) / 5) * 10;

  return penalty;
}

export function generateQrMatrix(text: string): boolean[][] {
  const payload = Buffer.from(text, 'utf8');
  const spec = QR_SPECS.find((s) => {
    const cap = s.blockDataSizes.reduce((a, b) => a + b, 0);
    return payload.length + 2 <= cap;
  });
  if (!spec) {
    throw new Error(`QR payload too long (${payload.length} bytes, max 134 bytes)`);
  }

  const totalData = spec.blockDataSizes.reduce((a, b) => a + b, 0);
  const rawData = encodeDataCodewords(payload, totalData);

  const dataBlocks: Uint8Array[] = [];
  const ecBlocks: Uint8Array[] = [];
  let cursor = 0;
  for (const len of spec.blockDataSizes) {
    const block = rawData.subarray(cursor, cursor + len);
    cursor += len;
    dataBlocks.push(block);
    ecBlocks.push(rsComputeEc(block, spec.ecPerBlock));
  }

  const interleaved: number[] = [];
  const maxDataLen = Math.max(...spec.blockDataSizes);
  for (let i = 0; i < maxDataLen; i += 1) {
    for (const block of dataBlocks) {
      if (i < block.length) interleaved.push(block[i]);
    }
  }
  for (let i = 0; i < spec.ecPerBlock; i += 1) {
    for (const ec of ecBlocks) {
      interleaved.push(ec[i]);
    }
  }

  const size = 17 + spec.version * 4;
  const isFunction = Array.from({ length: size }, () => new Array<boolean>(size).fill(false));
  const base = Array.from({ length: size }, () => new Array<boolean>(size).fill(false));

  const setFn = (r: number, c: number, dark: boolean) => {
    if (r < 0 || r >= size || c < 0 || c >= size) return;
    isFunction[r][c] = true;
    base[r][c] = dark;
  };

  // Finder patterns + separators
  const drawFinder = (top: number, left: number) => {
    for (let dr = -1; dr <= 7; dr += 1) {
      for (let dc = -1; dc <= 7; dc += 1) {
        const r = top + dr;
        const c = left + dc;
        if (r < 0 || r >= size || c < 0 || c >= size) continue;
        const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const onBorder = dr === 0 || dr === 6 || dc === 0 || dc === 6;
        const inCore = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
        setFn(r, c, inOuter && (onBorder || inCore));
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  // Alignment patterns
  for (const ar of spec.alignment) {
    for (const ac of spec.alignment) {
      if (isFunction[ar][ac]) continue;
      for (let dr = -2; dr <= 2; dr += 1) {
        for (let dc = -2; dc <= 2; dc += 1) {
          const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
          setFn(ar + dr, ac + dc, dark);
        }
      }
    }
  }

  // Timing patterns
  for (let i = 8; i < size - 8; i += 1) {
    if (!isFunction[6][i]) setFn(6, i, i % 2 === 0);
    if (!isFunction[i][6]) setFn(i, 6, i % 2 === 0);
  }

  // Reserve format info cells & fixed dark module
  for (let i = 0; i <= 8; i += 1) {
    if (i !== 6) {
      isFunction[8][i] = true;
      isFunction[i][8] = true;
    }
  }
  for (let i = size - 8; i < size; i += 1) {
    isFunction[8][i] = true;
    isFunction[i][8] = true;
  }
  setFn(size - 8, 8, true);

  // Place interleaved bitstream
  const totalBits = interleaved.length * 8;
  const unmasked = base.map((row) => [...row]);
  let bitIdx = 0;
  let upward = true;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < size; step += 1) {
      const r = upward ? size - 1 - step : step;
      for (let dx = 0; dx < 2; dx += 1) {
        const c = right - dx;
        if (isFunction[r][c]) continue;
        let dark = false;
        if (bitIdx < totalBits) {
          const byteVal = interleaved[bitIdx >> 3];
          dark = ((byteVal >> (7 - (bitIdx & 7))) & 1) === 1;
          bitIdx += 1;
        }
        unmasked[r][c] = dark;
      }
    }
    upward = !upward;
  }

  // Evaluate all 8 masks and pick lowest penalty
  let bestMatrix: boolean[][] | null = null;
  let bestScore = Infinity;

  for (let maskId = 0; maskId < 8; maskId += 1) {
    const candidate = unmasked.map((row, r) =>
      row.map((val, c) => (isFunction[r][c] ? val : maskCondition(maskId, r, c) ? !val : val))
    );

    const fmt = computeFormatBits(spec.ecLevelBits, maskId);
    const bit = (idx: number) => ((fmt >> idx) & 1) === 1;

    // Copy 1 (top-left)
    const c1Cols = [0, 1, 2, 3, 4, 5, 7, 8];
    for (let i = 0; i < 8; i += 1) {
      candidate[8][c1Cols[i]] = bit(14 - i);
    }
    const c1Rows = [7, 5, 4, 3, 2, 1, 0];
    for (let i = 0; i < 7; i += 1) {
      candidate[c1Rows[i]][8] = bit(6 - i);
    }

    // Copy 2 (bottom-left & top-right)
    for (let i = 0; i < 7; i += 1) {
      candidate[size - 1 - i][8] = bit(14 - i);
    }
    for (let i = 0; i < 8; i += 1) {
      candidate[8][size - 8 + i] = bit(7 - i);
    }
    candidate[size - 8][8] = true;

    const score = evaluatePenalty(candidate);
    if (score < bestScore) {
      bestScore = score;
      bestMatrix = candidate;
    }
  }

  return bestMatrix!;
}

export function generateQrSvg(text: string): string {
  const matrix = generateQrMatrix(text);
  const n = matrix.length;
  const quiet = 3;
  const total = n + quiet * 2;
  const parts: string[] = [];

  for (let r = 0; r < n; r += 1) {
    for (let c = 0; c < n; c += 1) {
      if (matrix[r][c]) {
        parts.push(`M${c + quiet},${r + quiet}h1v1h-1z`);
      }
    }
  }

  return (
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" shape-rendering="crispEdges" role="img" aria-label="Vela Web Drop QR">` +
    `<rect width="${total}" height="${total}" rx="2" fill="#F4FAFF"/>` +
    `<path fill="#090D16" d="${parts.join('')}"/>` +
    `</svg>`
  );
}

// =========================================================
// Web Drop In-Memory Session Manager (Never Persisted!)
// =========================================================

interface InternalSharedFile extends WebDropSharedFile {
  filePath: string;
}

function safeCompare(a: string, b: string): boolean {
  if (!a || !b) return false;
  const ba = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  if (ba.length !== bb.length) return false;
  return crypto.timingSafeEqual(ba, bb);
}

export class WebDropManager {
  private active = false;
  private pin = '';
  private sessionToken = '';
  private expiresAt: number | null = null;
  private expiryTimer: NodeJS.Timeout | null = null;
  private sharedFiles = new Map<string, InternalSharedFile>();
  private failedAttempts = new Map<string, number[]>();

  constructor(private readonly onChanged: () => void = () => {}) {}

  public isActive(): boolean {
    if (!this.active) return false;
    if (this.expiresAt !== null && Date.now() >= this.expiresAt) {
      this.stop();
      return false;
    }
    return true;
  }

  public start(durationMs = WEB_DROP_DURATION_MS): void {
    if (this.expiryTimer) {
      clearTimeout(this.expiryTimer);
      this.expiryTimer = null;
    }
    this.active = true;
    this.pin = String(crypto.randomInt(100000, 1000000));
    this.sessionToken = crypto.randomBytes(32).toString('hex');
    this.expiresAt = Date.now() + durationMs;
    this.failedAttempts.clear();
    this.expiryTimer = setTimeout(() => {
      this.stop();
    }, durationMs);
    this.onChanged();
  }

  public stop(): void {
    const wasActive = this.active;
    if (this.expiryTimer) {
      clearTimeout(this.expiryTimer);
      this.expiryTimer = null;
    }
    this.active = false;
    this.pin = '';
    this.sessionToken = '';
    this.expiresAt = null;
    this.sharedFiles.clear();
    this.failedAttempts.clear();
    if (wasActive) this.onChanged();
  }

  public verifyPin(
    providedPin: string,
    remoteIp: string
  ): { ok: true; sessionToken: string } | { ok: false; rateLimited?: boolean; error: string } {
    if (!this.isActive()) {
      return { ok: false, error: 'web_drop_inactive' };
    }
    const now = Date.now();
    const key = remoteIp || 'unknown';
    const recent = (this.failedAttempts.get(key) || []).filter((ts) => now - ts < 60_000);
    if (recent.length >= 10) {
      this.failedAttempts.set(key, recent);
      return { ok: false, rateLimited: true, error: 'too_many_attempts' };
    }

    const cleanPin = (providedPin || '').replace(/\D/g, '');
    if (safeCompare(cleanPin, this.pin)) {
      this.failedAttempts.delete(key);
      return { ok: true, sessionToken: this.sessionToken };
    }
    recent.push(now);
    this.failedAttempts.set(key, recent);
    return { ok: false, error: 'invalid_pin' };
  }

  public verifyToken(token: string): boolean {
    if (!this.isActive() || !this.sessionToken) return false;
    return safeCompare((token || '').trim(), this.sessionToken);
  }

  public addSharedFiles(filePaths: string[]): WebDropSharedFile[] {
    if (!this.isActive()) this.start();
    const added: WebDropSharedFile[] = [];
    for (const fp of filePaths) {
      try {
        const st = fs.statSync(fp);
        if (!st.isFile()) continue;
        const name = path.basename(fp);
        const id = crypto.randomBytes(8).toString('hex');
        const rec: InternalSharedFile = {
          id,
          name,
          filePath: fp,
          sizeBytes: st.size,
          mime: guessMime(name),
        };
        this.sharedFiles.set(id, rec);
        added.push({ id: rec.id, name: rec.name, sizeBytes: rec.sizeBytes, mime: rec.mime });
      } catch {
        // Skip unreadable file
      }
    }
    if (added.length) this.onChanged();
    return added;
  }

  public removeSharedFile(id: string): boolean {
    const removed = this.sharedFiles.delete(id);
    if (removed) this.onChanged();
    return removed;
  }

  public listSharedFiles(): WebDropSharedFile[] {
    if (!this.isActive()) return [];
    const list: WebDropSharedFile[] = [];
    for (const [id, rec] of Array.from(this.sharedFiles.entries())) {
      if (!fs.existsSync(rec.filePath)) {
        this.sharedFiles.delete(id);
        continue;
      }
      list.push({ id: rec.id, name: rec.name, sizeBytes: rec.sizeBytes, mime: rec.mime });
    }
    return list;
  }

  public getSharedFile(id: string): InternalSharedFile | null {
    if (!this.isActive()) return null;
    const rec = this.sharedFiles.get(id);
    if (!rec || !fs.existsSync(rec.filePath)) return null;
    return rec;
  }

  public getSnapshot(hostIp: string, httpPort: number): WebDropSessionSnapshot {
    if (!this.isActive()) {
      return {
        active: false,
        url: '',
        pin: '',
        qrSvg: '',
        expiresAt: null,
        sharedFiles: [],
      };
    }
    const cleanHost = hostIp || '127.0.0.1';
    const url = `http://${cleanHost}:${httpPort}/drop?pin=${this.pin}`;
    let qrSvg = '';
    try {
      qrSvg = generateQrSvg(url);
    } catch {
      qrSvg = '';
    }
    return {
      active: true,
      url,
      pin: this.pin,
      qrSvg,
      expiresAt: this.expiresAt,
      sharedFiles: this.listSharedFiles(),
    };
  }
}

// =========================================================
// Flagship Celestial Smoked Obsidian & Pearl Web Drop HTML
// 100% Inline / Zero External CDNs or Fonts
// =========================================================

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export function renderWebDropHtml(opts: { deviceName: string; active: boolean }): string {
  const safeName = escapeHtml(opts.deviceName || 'Vela PC');
  const activeFlag = opts.active ? 'true' : 'false';

  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"/>
<title>Vela Web Drop · ${safeName}</title>
<style>
  :root {
    --bg-0: #05070d;
    --bg-1: #090d16;
    --card: rgba(16, 23, 38, 0.84);
    --inset: rgba(7, 11, 19, 0.62);
    --border: rgba(226, 240, 255, 0.12);
    --border-hi: rgba(226, 240, 255, 0.24);
    --text: #f4faff;
    --muted: #8fa5c2;
    --dim: #667b96;
    --accent: #93c5fd;
    --accent-soft: rgba(147, 197, 253, 0.12);
    --pearl: #f4faff;
    --pearl-ink: #090d16;
    --ok: #6ee7b7;
    --err: #fca5a5;
  }
  * { box-sizing: border-box; margin: 0; padding: 0; -webkit-font-smoothing: antialiased; }
  html, body {
    min-height: 100%;
    background: radial-gradient(85% 55% at 50% 0%, #15223c 0%, #090d16 48%, #05070d 100%);
    color: var(--text);
    font-family: system-ui, -apple-system, 'Segoe UI Variable Display', 'Segoe UI', sans-serif;
    font-variant-numeric: tabular-nums;
  }
  .wrap {
    max-width: 460px;
    margin: 0 auto;
    padding: 28px 18px 40px;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
  .glass {
    position: relative;
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 22px;
    box-shadow: 0 22px 54px rgba(0,0,0,0.52), inset 0 1px 0 rgba(226,240,255,0.18);
    backdrop-filter: blur(24px);
    -webkit-backdrop-filter: blur(24px);
    overflow: hidden;
  }
  .glass::after {
    content: '';
    position: absolute;
    inset: 0;
    background: radial-gradient(72% 30% at 50% 0%, rgba(215,236,255,0.12), transparent 72%);
    pointer-events: none;
  }
  .inner { position: relative; z-index: 1; padding: 20px; display: flex; flex-direction: column; gap: 16px; }
  .brand { display: flex; align-items: center; gap: 12px; }
  .mark {
    width: 38px; height: 38px; border-radius: 12px; overflow: hidden;
    box-shadow: 0 4px 14px rgba(0,0,0,0.4), 0 0 0 1px rgba(226,240,255,0.18);
    flex-shrink: 0;
  }
  .title { font-size: 17px; font-weight: 660; letter-spacing: -0.02em; }
  .sub { font-size: 12.5px; color: var(--muted); margin-top: 2px; display: flex; align-items: center; gap: 6px; }
  .dot { width: 7px; height: 7px; border-radius: 50%; background: var(--accent); box-shadow: 0 0 8px rgba(147,197,253,0.55); }
  .dot.off { background: var(--dim); box-shadow: none; }
  .section-label { font-size: 10.5px; font-weight: 640; letter-spacing: 0.07em; text-transform: uppercase; color: var(--dim); }
  .pin-form { display: flex; gap: 8px; }
  .input {
    flex: 1; min-width: 0; height: 42px; padding: 0 14px; border-radius: 13px;
    border: 1px solid var(--border); background: var(--inset); color: var(--text);
    font-size: 16px; font-weight: 600; letter-spacing: 0.22em; text-align: center;
    font-family: ui-monospace, Consolas, monospace; outline: none;
  }
  .input:focus { border-color: rgba(147,197,253,0.48); box-shadow: 0 0 0 3px var(--accent-soft); }
  .btn-pearl {
    height: 42px; padding: 0 18px; border-radius: 999px; border: none;
    background: var(--pearl); color: var(--pearl-ink); font-size: 13.5px; font-weight: 640;
    cursor: pointer; display: inline-flex; align-items: center; justify-content: center; gap: 6px;
    text-decoration: none; white-space: nowrap;
    box-shadow: 0 4px 14px rgba(0,0,0,0.34), inset 0 1px 0 #fff;
  }
  .btn-pearl:hover { background: #fff; }
  .btn-pearl:disabled { opacity: 0.45; cursor: not-allowed; }
  .btn-pearl.sm { height: 30px; padding: 0 12px; font-size: 12px; }
  .btn-quiet {
    height: 32px; padding: 0 12px; border-radius: 999px;
    border: 1px solid var(--border); background: rgba(255,255,255,0.06);
    color: var(--text); font-size: 12px; font-weight: 560; cursor: pointer;
    display: inline-flex; align-items: center; justify-content: center; gap: 5px;
  }
  .btn-quiet:hover { background: rgba(255,255,255,0.12); border-color: var(--border-hi); }
  .dropzone {
    padding: 26px 16px; border-radius: 16px; background: var(--inset);
    border: 1.5px dashed var(--border-hi); text-align: center; cursor: pointer;
    display: flex; flex-direction: column; align-items: center; gap: 8px;
    transition: border-color 140ms ease, background 140ms ease;
  }
  .dropzone.over { border-color: var(--accent); background: var(--accent-soft); }
  .dz-title { font-size: 14px; font-weight: 600; }
  .dz-sub { font-size: 12px; color: var(--muted); }
  .progress-wrap { height: 4px; width: 100%; border-radius: 999px; background: rgba(226,240,255,0.10); overflow: hidden; display: none; }
  .progress-bar { height: 100%; width: 0%; background: linear-gradient(90deg, #93c5fd, #f4faff); transition: width 100ms linear; }
  .status { font-size: 12.5px; color: var(--muted); min-height: 18px; }
  .status.ok { color: var(--ok); }
  .status.err { color: var(--err); }
  .files-head { display: flex; align-items: center; justify-content: space-between; }
  .file-list { display: flex; flex-direction: column; gap: 8px; }
  .file-row {
    display: flex; align-items: center; justify-content: space-between; gap: 10px;
    padding: 10px 12px; border-radius: 14px; background: var(--inset); border: 1px solid var(--border);
  }
  .file-meta { min-width: 0; flex: 1; }
  .file-name { font-size: 13px; font-weight: 590; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .file-size { font-size: 11px; color: var(--muted); margin-top: 2px; }
  .empty { font-size: 12.5px; color: var(--dim); padding: 12px; text-align: center; border-radius: 14px; background: var(--inset); border: 1px solid var(--border); }
  .hidden { display: none !important; }
</style>
</head>
<body>
<main class="wrap">
  <section class="glass"><div class="inner">
    <div class="brand">
      <div class="mark" aria-hidden="true">
        <svg viewBox="0 0 100 100" width="38" height="38">
          <defs>
            <linearGradient id="bg" x1="50%" y1="0%" x2="50%" y2="100%"><stop offset="0%" stop-color="#1C2842"/><stop offset="100%" stop-color="#090D16"/></linearGradient>
            <linearGradient id="fg" x1="88%" y1="12%" x2="14%" y2="92%"><stop offset="0%" stop-color="#D6ECFF"/><stop offset="100%" stop-color="#93C5FD"/></linearGradient>
          </defs>
          <rect width="100" height="100" rx="22" fill="url(#bg)"/>
          <path fill="url(#fg)" d="M 53.3,31.3 C 50.6,41.8 44.5,51.6 34.5,59.0 Q 25.6,60.2 18.5,64.0 C 24.4,54.8 39.2,43.0 53.3,31.3 Z"/>
          <path fill="#F4FAFF" d="M 58.2,20.6 C 70.5,27.5 78.8,41.8 76.5,56.5 Q 75.8,60.0 74.4,62.3 Q 58.8,57.4 41.5,58.9 C 51.8,50.8 58.6,37.8 58.2,20.6 Z"/>
          <path fill="#BAE6FD" d="M 11.8,73.2 Q 50.0,51.4 88.2,73.2 Q 50.0,58.9 11.8,73.2 Z"/>
        </svg>
      </div>
      <div>
        <div class="title">Vela Web Drop</div>
        <div class="sub"><span class="dot ${opts.active ? '' : 'off'}"></span><span>${safeName} · Local Wi-Fi</span></div>
      </div>
    </div>

    <div id="inactiveView" class="${opts.active ? 'hidden' : ''}">
      <div class="empty">Web Drop is currently inactive.<br/>Enable <strong>Web Drop / QR</strong> in Vela on ${safeName} to exchange files locally.</div>
    </div>

    <div id="authView" class="${opts.active ? '' : 'hidden'}">
      <div class="section-label" style="margin-bottom:8px;">Enter 6-Digit Session PIN</div>
      <form id="pinForm" class="pin-form">
        <input id="pinInput" class="input" type="text" inputmode="numeric" maxlength="6" placeholder="000000" autocomplete="one-time-code"/>
        <button class="btn-pearl" type="submit">Unlock</button>
      </form>
      <div id="authStatus" class="status" style="margin-top:8px;"></div>
    </div>

    <div id="dropView" class="hidden" style="display:flex;flex-direction:column;gap:16px;">
      <div>
        <div class="section-label" style="margin-bottom:8px;">Send to ${safeName}</div>
        <div id="dz" class="dropzone">
          <div class="dz-title">Tap or drop files to beam</div>
          <div class="dz-sub">100% local LAN · zero cloud</div>
          <button id="pickBtn" type="button" class="btn-pearl sm" style="margin-top:4px;">Choose Files</button>
          <input id="fileInput" type="file" multiple class="hidden"/>
        </div>
        <div id="progWrap" class="progress-wrap" style="margin-top:10px;"><div id="progBar" class="progress-bar"></div></div>
        <div id="upStatus" class="status" style="margin-top:8px;"></div>
      </div>

      <div>
        <div class="files-head" style="margin-bottom:8px;">
          <span class="section-label">Shared from ${safeName}</span>
          <button id="refreshBtn" type="button" class="btn-quiet">Refresh</button>
        </div>
        <div id="fileList" class="file-list"></div>
      </div>
    </div>
  </div></section>
</main>
<script>
(() => {
  const isActive = ${activeFlag};
  if (!isActive) return;
  let token = '';
  const authView = document.getElementById('authView');
  const dropView = document.getElementById('dropView');
  const pinForm = document.getElementById('pinForm');
  const pinInput = document.getElementById('pinInput');
  const authStatus = document.getElementById('authStatus');
  const dz = document.getElementById('dz');
  const pickBtn = document.getElementById('pickBtn');
  const fileInput = document.getElementById('fileInput');
  const progWrap = document.getElementById('progWrap');
  const progBar = document.getElementById('progBar');
  const upStatus = document.getElementById('upStatus');
  const fileList = document.getElementById('fileList');
  const refreshBtn = document.getElementById('refreshBtn');

  function fmtBytes(n) {
    if (!n || n <= 0) return '0 B';
    const u = ['B','KB','MB','GB'];
    const i = Math.min(u.length - 1, Math.floor(Math.log(n) / Math.log(1024)));
    const v = n / Math.pow(1024, i);
    return (v >= 10 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + ' ' + u[i];
  }

  function renderFiles(files) {
    fileList.innerHTML = '';
    if (!files || !files.length) {
      fileList.innerHTML = '<div class="empty">No files shared from PC yet.</div>';
      return;
    }
    for (const f of files) {
      const row = document.createElement('div');
      row.className = 'file-row';
      const meta = document.createElement('div');
      meta.className = 'file-meta';
      const name = document.createElement('div');
      name.className = 'file-name';
      name.textContent = f.name;
      const sz = document.createElement('div');
      sz.className = 'file-size';
      sz.textContent = fmtBytes(f.sizeBytes);
      meta.appendChild(name);
      meta.appendChild(sz);
      const a = document.createElement('a');
      a.className = 'btn-pearl sm';
      a.textContent = 'Download';
      a.href = '/drop/download/' + encodeURIComponent(f.id) + '?token=' + encodeURIComponent(token);
      a.download = f.name;
      row.appendChild(meta);
      row.appendChild(a);
      fileList.appendChild(row);
    }
  }

  async function refreshFiles() {
    if (!token) return;
    try {
      const r = await fetch('/drop/files', { headers: { 'X-Vela-Drop-Token': token } });
      if (!r.ok) return;
      const j = await r.json();
      renderFiles(j.files || []);
    } catch {}
  }

  async function doAuth(pin) {
    authStatus.className = 'status';
    authStatus.textContent = 'Verifying PIN…';
    try {
      const r = await fetch('/drop/auth', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin })
      });
      const j = await r.json();
      if (!r.ok || !j.ok) {
        authStatus.className = 'status err';
        authStatus.textContent = j.error === 'too_many_attempts' ? 'Too many attempts. Wait a minute.' : 'Invalid PIN. Check Vela on PC.';
        return;
      }
      token = j.sessionToken;
      authView.classList.add('hidden');
      dropView.classList.remove('hidden');
      renderFiles(j.sharedFiles || []);
      try { history.replaceState(null, '', '/drop'); } catch {}
    } catch {
      authStatus.className = 'status err';
      authStatus.textContent = 'Connection error.';
    }
  }

  pinForm.addEventListener('submit', (e) => {
    e.preventDefault();
    doAuth(pinInput.value.trim());
  });

  function uploadOne(file) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/drop/upload');
      xhr.setRequestHeader('X-Vela-Drop-Token', token);
      xhr.setRequestHeader('X-Vela-File-Name', encodeURIComponent(file.name));
      xhr.setRequestHeader('X-Vela-Mime-Type', file.type || 'application/octet-stream');
      xhr.upload.onprogress = (ev) => {
        if (ev.lengthComputable && ev.total > 0) {
          progBar.style.width = Math.min(99, Math.round((ev.loaded / ev.total) * 100)) + '%';
        }
      };
      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) resolve();
        else reject(new Error('HTTP ' + xhr.status));
      };
      xhr.onerror = () => reject(new Error('Network error'));
      xhr.send(file);
    });
  }

  async function uploadFiles(files) {
    if (!files || !files.length || !token) return;
    progWrap.style.display = 'block';
    upStatus.className = 'status';
    let sent = 0;
    for (const f of Array.from(files)) {
      progBar.style.width = '4%';
      upStatus.textContent = 'Sending ' + f.name + '…';
      try {
        await uploadOne(f);
        sent += 1;
        progBar.style.width = '100%';
      } catch (err) {
        upStatus.className = 'status err';
        upStatus.textContent = 'Failed: ' + f.name + ' (' + err.message + ')';
        return;
      }
    }
    upStatus.className = 'status ok';
    upStatus.textContent = 'Sent ' + sent + (sent === 1 ? ' file' : ' files') + ' to ${safeName}';
    setTimeout(() => { progWrap.style.display = 'none'; progBar.style.width = '0%'; }, 1400);
  }

  pickBtn.addEventListener('click', (e) => { e.stopPropagation(); fileInput.click(); });
  dz.addEventListener('click', () => fileInput.click());
  fileInput.addEventListener('change', () => { uploadFiles(fileInput.files); fileInput.value = ''; });
  dz.addEventListener('dragover', (e) => { e.preventDefault(); dz.classList.add('over'); });
  dz.addEventListener('dragleave', () => dz.classList.remove('over'));
  dz.addEventListener('drop', (e) => { e.preventDefault(); dz.classList.remove('over'); uploadFiles(e.dataTransfer.files); });
  refreshBtn.addEventListener('click', refreshFiles);

  const qp = new URLSearchParams(window.location.search).get('pin');
  if (qp && /^\\d{6}$/.test(qp)) {
    pinInput.value = qp;
    doAuth(qp);
  }
})();
</script>
</body>
</html>`;
}
