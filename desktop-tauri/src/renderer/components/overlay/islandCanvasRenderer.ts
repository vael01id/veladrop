import type { IncomingBatchState, IncomingCapsuleState } from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';

export function thumbSrcFromBase64(b64: string): string {
  if (b64.startsWith('data:')) return b64;
  const mime = b64.startsWith('iVBOR') ? 'image/png' : 'image/jpeg';
  return `data:${mime};base64,${b64}`;
}

export function extractUpperExt(filename: string): string {
  const idx = filename.lastIndexOf('.');
  if (idx < 0 || idx === filename.length - 1) return 'FILE';
  return filename.slice(idx + 1, idx + 6).toUpperCase();
}

export function isImageFile(file: File): boolean {
  if (file.type && file.type.startsWith('image/')) return true;
  return /\.(png|jpe?g|webp|gif|bmp|avif)$/i.test(file.name || '');
}

export function traceRoundedRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number
) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + w - r, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + r);
  ctx.lineTo(x + w, y + h - r);
  ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
  ctx.lineTo(x + r, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - r);
  ctx.lineTo(x, y + r);
  ctx.quadraticCurveTo(x, y, x + r, y);
  ctx.closePath();
}

export function drawTruncatedText(
  ctx: CanvasRenderingContext2D,
  text: string,
  x: number,
  y: number,
  maxWidth: number
) {
  let out = text;
  if (ctx.measureText(out).width > maxWidth) {
    while (out.length > 1 && ctx.measureText(`${out}…`).width > maxWidth) {
      out = out.slice(0, -1);
    }
    out = `${out}…`;
  }
  ctx.fillText(out, x, y);
}

async function loadImageSource(opts: {
  file?: File;
  previewUrl?: string;
}): Promise<{ source: CanvasImageSource; w: number; h: number; cleanup?: () => void } | null> {
  if (opts.file && typeof createImageBitmap === 'function') {
    try {
      const bmp = await createImageBitmap(opts.file);
      return { source: bmp, w: bmp.width, h: bmp.height, cleanup: () => bmp.close() };
    } catch {
      // Fallback to HTMLImageElement + object URL below
    }
  }
  let url = opts.previewUrl;
  let createdObjectUrl: string | null = null;
  if (!url && opts.file) {
    try {
      createdObjectUrl = URL.createObjectURL(opts.file);
      url = createdObjectUrl;
    } catch {
      return null;
    }
  }
  if (!url) return null;

  try {
    const img = new Image();
    img.decoding = 'async';
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error('Image load failed'));
      img.src = url!;
    });
    return {
      source: img,
      w: img.naturalWidth || img.width || 256,
      h: img.naturalHeight || img.height || 256,
      cleanup: createdObjectUrl ? () => URL.revokeObjectURL(createdObjectUrl!) : undefined,
    };
  } catch {
    if (createdObjectUrl) URL.revokeObjectURL(createdObjectUrl);
    return null;
  }
}

function isVideoExt(ext: string): boolean {
  const clean = ext.replace(/^\./, '').toUpperCase();
  return ['MP4', 'MOV', 'MKV', 'WEBM', 'AVI', 'M4V', 'WMV'].includes(clean);
}

function drawObsidianCardVectorIcon(
  ctx: CanvasRenderingContext2D,
  ext: string,
  cx: number,
  cy: number,
  size: number
) {
  const clean = ext.replace(/^\./, '').toUpperCase();
  const s = size / 32;
  ctx.save();
  ctx.translate(cx - size * 0.5, cy - size * 0.5);
  ctx.scale(s, s);
  ctx.strokeStyle = '#D6DDE8';
  ctx.fillStyle = '#D6DDE8';
  ctx.lineWidth = 2.4;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';

  if (clean === 'DIR') {
    // Minimal monochrome folder silhouette
    ctx.beginPath();
    ctx.moveTo(3, 9);
    ctx.lineTo(3, 25);
    ctx.quadraticCurveTo(3, 27, 5, 27);
    ctx.lineTo(27, 27);
    ctx.quadraticCurveTo(29, 27, 29, 25);
    ctx.lineTo(29, 12);
    ctx.quadraticCurveTo(29, 10, 27, 10);
    ctx.lineTo(15, 10);
    ctx.lineTo(12.5, 7);
    ctx.lineTo(5, 7);
    ctx.quadraticCurveTo(3, 7, 3, 9);
    ctx.closePath();
    ctx.stroke();
  } else if (isVideoExt(clean)) {
    // Minimal monochrome video camera glyph
    traceRoundedRect(ctx, 3, 8, 18, 16, 3.5);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(21, 13);
    ctx.lineTo(29, 9.5);
    ctx.lineTo(29, 22.5);
    ctx.lineTo(21, 19);
    ctx.closePath();
    ctx.stroke();
  } else if (clean === 'CLIP' || clean === 'TXT') {
    // Minimal monochrome clipboard / text glyph
    traceRoundedRect(ctx, 6, 6, 20, 22, 3.5);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(11, 13);
    ctx.lineTo(21, 13);
    ctx.moveTo(11, 18);
    ctx.lineTo(21, 18);
    ctx.moveTo(11, 23);
    ctx.lineTo(17, 23);
    ctx.stroke();
  } else {
    // Minimal monochrome document glyph
    ctx.beginPath();
    ctx.moveTo(7, 4);
    ctx.lineTo(19, 4);
    ctx.lineTo(25, 10);
    ctx.lineTo(25, 28);
    ctx.lineTo(7, 28);
    ctx.closePath();
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(19, 4);
    ctx.lineTo(19, 10);
    ctx.lineTo(25, 10);
    ctx.moveTo(11, 16);
    ctx.lineTo(21, 16);
    ctx.moveTo(11, 21);
    ctx.lineTo(18, 21);
    ctx.stroke();
  }
  ctx.restore();
}

function drawObsidianStackBackCard(
  ctx: CanvasRenderingContext2D,
  cx: number,
  cy: number,
  size: number,
  radius: number,
  deg: number,
  alpha: number
) {
  ctx.save();
  ctx.globalAlpha = alpha;
  ctx.translate(cx, cy);
  ctx.rotate((deg * Math.PI) / 180);
  traceRoundedRect(ctx, -size * 0.5, -size * 0.5, size, size, radius);
  const bg = ctx.createLinearGradient(0, -size * 0.5, 0, size * 0.5);
  bg.addColorStop(0, '#161B26');
  bg.addColorStop(1, '#0C0F16');
  ctx.fillStyle = bg;
  ctx.fill();
  ctx.strokeStyle = 'rgba(245, 247, 250, 0.24)';
  ctx.lineWidth = 2;
  ctx.stroke();
  ctx.restore();
}

export async function buildIngestCardCanvas(opts: {
  label: string;
  ext: string;
  count: number;
  isImage: boolean;
  file?: File;
  previewUrl?: string;
}): Promise<HTMLCanvasElement> {
  const S = 256;
  const canvas = document.createElement('canvas');
  canvas.width = S;
  canvas.height = S;
  const ctx = canvas.getContext('2d');
  if (!ctx) return canvas;

  // Always load previewUrl whenever present (supports Explorer video/PDF/HEIC thumbnails too!)
  const hasPreview = Boolean(opts.previewUrl || (opts.isImage && opts.file));
  const imgAsset = hasPreview
    ? await loadImageSource({ file: opts.file, previewUrl: opts.previewUrl })
    : null;

  try {
    ctx.clearRect(0, 0, S, S);
    const isStack = opts.count > 1;
    const cardSize = isStack ? 196 : S - 4;
    const cardX = isStack ? 26 : 2;
    const cardY = isStack ? 36 : 2;
    const cardR = isStack ? 42 : 52;

    // 1:1 Android QuickDragBeamLayer tilted dark obsidian stack silhouettes
    if (opts.count > 2) {
      drawObsidianStackBackCard(
        ctx,
        cardX + cardSize * 0.5 - 14,
        cardY + cardSize * 0.5 - 10,
        cardSize - 8,
        cardR - 2,
        -7,
        0.74
      );
    }
    if (isStack) {
      drawObsidianStackBackCard(
        ctx,
        cardX + cardSize * 0.5 + 13,
        cardY + cardSize * 0.5 - 7,
        cardSize - 4,
        cardR - 1,
        6,
        0.86
      );
    }

    // Main jewel-like dark obsidian square card
    ctx.save();
    traceRoundedRect(ctx, cardX, cardY, cardSize, cardSize, cardR);
    ctx.clip();

    if (imgAsset) {
      const scale = Math.max(cardSize / Math.max(1, imgAsset.w), cardSize / Math.max(1, imgAsset.h));
      const dw = imgAsset.w * scale;
      const dh = imgAsset.h * scale;
      ctx.drawImage(
        imgAsset.source,
        cardX + (cardSize - dw) * 0.5,
        cardY + (cardSize - dh) * 0.5,
        dw,
        dh
      );

      // Delicate top glass specular sheen (full-bleed photo/video tile, zero text clutter!)
      const sheen = ctx.createLinearGradient(0, cardY, 0, cardY + cardSize * 0.36);
      sheen.addColorStop(0, 'rgba(255, 255, 255, 0.22)');
      sheen.addColorStop(0.55, 'rgba(226, 232, 240, 0.05)');
      sheen.addColorStop(1, 'rgba(255, 255, 255, 0)');
      ctx.fillStyle = sheen;
      ctx.fillRect(cardX, cardY, cardSize, cardSize * 0.36);

      // Subtle bottom-left monochrome play badge for video thumbnails
      if (isVideoExt(opts.ext)) {
        const bx = cardX + 28;
        const by = cardY + cardSize - 28;
        ctx.beginPath();
        ctx.arc(bx, by, 17, 0, Math.PI * 2);
        ctx.fillStyle = 'rgba(11, 13, 18, 0.72)';
        ctx.fill();
        ctx.strokeStyle = 'rgba(245, 247, 250, 0.32)';
        ctx.lineWidth = 1.6;
        ctx.stroke();
        ctx.beginPath();
        ctx.moveTo(bx - 4.5, by - 6.5);
        ctx.lineTo(bx + 7, by);
        ctx.lineTo(bx - 4.5, by + 6.5);
        ctx.closePath();
        ctx.fillStyle = '#F5F7FA';
        ctx.fill();
      }
    } else {
      // Cool Slate-Obsidian dark glass square (matches Android QuickDragBeamLayer 1:1)
      const bg = ctx.createLinearGradient(0, cardY, 0, cardY + cardSize);
      bg.addColorStop(0, '#181D29');
      bg.addColorStop(0.52, '#121620');
      bg.addColorStop(1, '#0E1118');
      ctx.fillStyle = bg;
      ctx.fillRect(cardX, cardY, cardSize, cardSize);

      // Subtle lunar top-edge glass sheen
      const topGlow = ctx.createRadialGradient(
        cardX + cardSize * 0.5,
        cardY + cardSize * 0.08,
        8,
        cardX + cardSize * 0.5,
        cardY + cardSize * 0.14,
        cardSize * 0.72
      );
      topGlow.addColorStop(0, 'rgba(226, 232, 240, 0.12)');
      topGlow.addColorStop(1, 'rgba(226, 232, 240, 0)');
      ctx.fillStyle = topGlow;
      ctx.fillRect(cardX, cardY, cardSize, cardSize);

      // Centered monochrome vector icon
      drawObsidianCardVectorIcon(
        ctx,
        opts.ext,
        cardX + cardSize * 0.5,
        cardY + cardSize * 0.42,
        isStack ? 64 : 74
      );

      // Single clean centered truncated filename line (zero "Beam to device" / white slop)
      ctx.font = `600 ${isStack ? 20 : 23}px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif`;
      ctx.fillStyle = '#F5F7FA';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'alphabetic';
      drawTruncatedText(
        ctx,
        opts.label,
        cardX + cardSize * 0.5,
        cardY + cardSize - (isStack ? 26 : 34),
        cardSize - 32
      );
      ctx.textAlign = 'left';
    }
    ctx.restore();

    // Crisp pearlescent hairline specular border around the main square
    ctx.save();
    traceRoundedRect(ctx, cardX + 1.5, cardY + 1.5, cardSize - 3, cardSize - 3, cardR - 1);
    const rim = ctx.createLinearGradient(0, cardY, 0, cardY + cardSize);
    rim.addColorStop(0, 'rgba(245, 247, 250, 0.42)');
    rim.addColorStop(0.5, 'rgba(203, 213, 225, 0.18)');
    rim.addColorStop(1, 'rgba(148, 163, 184, 0.14)');
    ctx.strokeStyle = rim;
    ctx.lineWidth = 3;
    ctx.stroke();
    ctx.restore();

    // Monochrome Pearl Pill count badge at top-right (1:1 Android QuickDragBeamLayer)
    if (isStack) {
      const countText = opts.count <= 99 ? `${opts.count} items` : `${opts.count}`;
      ctx.save();
      ctx.font = '700 20px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
      const cw = Math.min(126, Math.max(58, ctx.measureText(countText).width + 26));
      const ch = 36;
      const bx = S - cw - 8;
      const by = 8;
      ctx.shadowColor = 'rgba(0, 0, 0, 0.48)';
      ctx.shadowBlur = 12;
      ctx.shadowOffsetY = 4;
      traceRoundedRect(ctx, bx, by, cw, ch, 18);
      ctx.fillStyle = '#F1F5F9';
      ctx.fill();
      ctx.shadowColor = 'transparent';
      ctx.fillStyle = '#0E1117';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(countText, bx + cw * 0.5, by + ch * 0.5 + 1);
      ctx.restore();
    }
  } finally {
    imgAsset?.cleanup?.();
  }

  return canvas;
}

export const thumbImageCache = new Map<string, HTMLImageElement>();

export function preloadThumbBase64(b64?: string): void {
  if (!b64 || thumbImageCache.has(b64)) return;
  const img = new Image();
  img.decoding = 'async';
  img.src = thumbSrcFromBase64(b64);
  if (thumbImageCache.size >= 24) {
    const oldest = thumbImageCache.keys().next().value;
    if (oldest) thumbImageCache.delete(oldest);
  }
  thumbImageCache.set(b64, img);
}

export function getReadyThumbImage(
  b64?: string,
  domEl?: HTMLElement | null
): HTMLImageElement | null {
  if (domEl) {
    const domImg = domEl.querySelector('img.hmos-incoming-thumb') as HTMLImageElement | null;
    if (domImg && domImg.complete && domImg.naturalWidth > 0) return domImg;
  }
  if (!b64) return null;
  const cached = thumbImageCache.get(b64);
  if (cached && cached.complete && cached.naturalWidth > 0) return cached;
  preloadThumbBase64(b64);
  return null;
}

export interface IslandCanvasSpec {
  variant: 'incoming-batch' | 'incoming-summary' | 'incoming-single' | 'outgoing-batch' | 'outgoing-pill';
  widthPx: number;
  heightPx: number;
  borderRadiusPx: number;
  isDark: boolean;
  title: string;
  meta?: string;
  thumbImg?: HTMLImageElement | null;
  glyph?: 'image' | 'file' | 'check' | 'clipboard';
  ringPct?: number;
  filamentPct?: number;
  showOpenPill?: boolean;
  showSkip?: boolean;
  showStop?: boolean;
  extraCircles?: number;
  sentCheck?: boolean;
}

// Synchronous <1ms Canvas 2D renderer mirroring Celestial Liquid Island for WebGL2 Genie In/Out pass
export function renderIslandCardToCanvas(spec: IslandCanvasSpec): HTMLCanvasElement {
  const scale = 2;
  const w = Math.max(120, Math.round(spec.widthPx));
  const h = Math.max(40, Math.round(spec.heightPx));
  const r = Math.min(spec.borderRadiusPx, h * 0.5);
  const canvas = document.createElement('canvas');
  canvas.width = w * scale;
  canvas.height = h * scale;
  const ctx = canvas.getContext('2d');
  if (!ctx) return canvas;

  ctx.scale(scale, scale);
  const dark = spec.isDark;

  ctx.save();
  traceRoundedRect(ctx, 0.5, 0.5, w - 1, h - 1, r);
  ctx.clip();

  // Smoked Obsidian Glass / Frosted Moonstone Mist base fill
  const bgGrad = ctx.createLinearGradient(0, 0, 0, h);
  if (dark) {
    bgGrad.addColorStop(0, 'rgba(16, 22, 36, 0.92)');
    bgGrad.addColorStop(1, 'rgba(11, 15, 24, 0.88)');
  } else {
    bgGrad.addColorStop(0, 'rgba(250, 252, 255, 0.94)');
    bgGrad.addColorStop(1, 'rgba(244, 248, 255, 0.90)');
  }
  ctx.fillStyle = bgGrad;
  ctx.fillRect(0, 0, w, h);

  // Subtle top-center inner radial bloom catching dome light
  const bloomGrad = ctx.createRadialGradient(w * 0.5, 0, 4, w * 0.5, 0, w * 0.44);
  if (dark) {
    bloomGrad.addColorStop(0, 'rgba(215, 236, 255, 0.20)');
    bloomGrad.addColorStop(0.55, 'rgba(195, 226, 255, 0.05)');
    bloomGrad.addColorStop(1, 'rgba(195, 226, 255, 0)');
  } else {
    bloomGrad.addColorStop(0, 'rgba(255, 255, 255, 0.58)');
    bloomGrad.addColorStop(0.55, 'rgba(220, 238, 255, 0.16)');
    bloomGrad.addColorStop(1, 'rgba(220, 238, 255, 0)');
  }
  ctx.fillStyle = bloomGrad;
  ctx.fillRect(0, 0, w, h);

  const inkPrimary = dark ? '#f4f8ff' : '#0e1525';
  const inkMuted = dark ? '#9cb0ca' : '#5b6b82';
  const btnBg = dark ? 'rgba(255, 255, 255, 0.09)' : 'rgba(14, 23, 42, 0.06)';
  const btnBorder = dark ? 'rgba(226, 240, 255, 0.15)' : 'rgba(14, 23, 42, 0.10)';
  const btnInk = dark ? '#dce7f7' : '#1e2b40';

  const isOutgoing = spec.variant === 'outgoing-batch' || spec.variant === 'outgoing-pill';

  // Compute right controls layout width
  let rightCursor = w - 12;
  const drawCircleBtn = (cx: number, cy: number, radius: number, kind: 'x' | 'dot') => {
    ctx.beginPath();
    ctx.arc(cx, cy, radius, 0, Math.PI * 2);
    ctx.fillStyle = btnBg;
    ctx.fill();
    ctx.strokeStyle = btnBorder;
    ctx.lineWidth = 1;
    ctx.stroke();
    ctx.strokeStyle = btnInk;
    ctx.lineWidth = 1.4;
    ctx.lineCap = 'round';
    if (kind === 'x') {
      const d = radius * 0.34;
      ctx.beginPath();
      ctx.moveTo(cx - d, cy - d);
      ctx.lineTo(cx + d, cy + d);
      ctx.moveTo(cx + d, cy - d);
      ctx.lineTo(cx - d, cy + d);
      ctx.stroke();
    } else {
      ctx.fillStyle = btnInk;
      ctx.beginPath();
      ctx.arc(cx, cy, 2.2, 0, Math.PI * 2);
      ctx.fill();
    }
  };

  if (spec.showStop) {
    const stopW = 44;
    const stopH = 26;
    const sx = rightCursor - stopW;
    const sy = (h - stopH) * 0.5;
    traceRoundedRect(ctx, sx, sy, stopW, stopH, 13);
    ctx.fillStyle = btnBg;
    ctx.fill();
    ctx.strokeStyle = btnBorder;
    ctx.lineWidth = 1;
    ctx.stroke();
    ctx.fillStyle = btnInk;
    ctx.font = '590 11px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('Stop', sx + stopW * 0.5, sy + stopH * 0.5 + 0.5);
    ctx.textAlign = 'left';
    rightCursor = sx - 5;
  }

  if (spec.showSkip) {
    const rad = spec.variant === 'outgoing-pill' ? 11 : 13;
    drawCircleBtn(rightCursor - rad, h * 0.5, rad, 'x');
    rightCursor -= rad * 2 + 6;
  }

  if (spec.extraCircles && spec.extraCircles > 0) {
    for (let i = 0; i < spec.extraCircles; i++) {
      drawCircleBtn(rightCursor - 13, h * 0.5, 13, 'dot');
      rightCursor -= 31;
    }
  }

  if (spec.showOpenPill) {
    const openW = 54;
    const openH = 28;
    const ox = rightCursor - openW;
    const oy = (h - openH) * 0.5;
    traceRoundedRect(ctx, ox, oy, openW, openH, 14);
    ctx.fillStyle = dark ? 'rgba(242, 247, 255, 0.92)' : '#0e172a';
    ctx.fill();
    ctx.fillStyle = dark ? '#0b1120' : '#f8fafc';
    ctx.font = '620 11.5px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('Open', ox + openW * 0.5, oy + openH * 0.5 + 0.5);
    ctx.textAlign = 'left';
    rightCursor = ox - 8;
  }

  let textStartX = 14;
  if (isOutgoing) {
    if (spec.sentCheck) {
      // Subtle luminous pearl checkmark badge matching DOM .island-sent-check
      const cx = 23;
      const cy = h * 0.5;
      const checkGlow = ctx.createRadialGradient(cx, cy, 4, cx, cy, 14);
      checkGlow.addColorStop(0, 'rgba(245, 247, 250, 0.28)');
      checkGlow.addColorStop(1, 'rgba(245, 247, 250, 0)');
      ctx.fillStyle = checkGlow;
      ctx.beginPath();
      ctx.arc(cx, cy, 14, 0, Math.PI * 2);
      ctx.fill();

      ctx.fillStyle = dark ? 'rgba(242, 247, 255, 0.92)' : '#0e172a';
      ctx.beginPath();
      ctx.arc(cx, cy, 10, 0, Math.PI * 2);
      ctx.fill();

      ctx.strokeStyle = dark ? '#0b1120' : '#f8fafc';
      ctx.lineWidth = 2.0;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      ctx.beginPath();
      ctx.moveTo(cx - 4.2, cy + 0.3);
      ctx.lineTo(cx - 1.2, cy + 3.4);
      ctx.lineTo(cx + 4.5, cy - 3.0);
      ctx.stroke();
      textStartX = 42;
    } else {
      // Luminous starlight pulse orb
      const ox = 18;
      const oy = h * 0.5;
      const orbGlow = ctx.createRadialGradient(ox, oy, 1, ox, oy, 11);
      orbGlow.addColorStop(0, 'rgba(245, 247, 250, 0.94)');
      orbGlow.addColorStop(0.4, 'rgba(203, 213, 225, 0.48)');
      orbGlow.addColorStop(1, 'rgba(203, 213, 225, 0)');
      ctx.fillStyle = orbGlow;
      ctx.beginPath();
      ctx.arc(ox, oy, 11, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = '#f4faff';
      ctx.beginPath();
      ctx.arc(ox, oy, 4, 0, Math.PI * 2);
      ctx.fill();
      textStartX = 31;
    }
  } else {
    // Left 40x40 squircle thumbnail + optional 46x46 progress squircle ring
    const ringX = 12;
    const ringY = (h - 46) * 0.5;
    if (spec.ringPct !== undefined) {
      traceRoundedRect(ctx, ringX + 1.2, ringY + 1.2, 43.6, 43.6, 13.4);
      ctx.strokeStyle = dark ? 'rgba(226, 240, 255, 0.16)' : 'rgba(14, 23, 42, 0.12)';
      ctx.lineWidth = 2.2;
      ctx.stroke();

      const ringGrad = ctx.createLinearGradient(ringX, ringY, ringX + 46, ringY + 46);
      ringGrad.addColorStop(0, '#F5F7FA');
      ringGrad.addColorStop(0.55, '#E2E8F0');
      ringGrad.addColorStop(1, '#CBD5E1');
      const perim = 152;
      const frac = Math.max(0.05, Math.min(1, spec.ringPct / 100));
      ctx.save();
      traceRoundedRect(ctx, ringX + 1.2, ringY + 1.2, 43.6, 43.6, 13.4);
      ctx.strokeStyle = ringGrad;
      ctx.lineWidth = 2.3;
      ctx.lineCap = 'round';
      ctx.setLineDash([perim * frac, perim]);
      ctx.stroke();
      ctx.restore();
    }

    const tx = 15;
    const ty = (h - 40) * 0.5;
    ctx.save();
    traceRoundedRect(ctx, tx, ty, 40, 40, 12);
    ctx.clip();
    if (spec.thumbImg && spec.thumbImg.complete && spec.thumbImg.naturalWidth > 0) {
      const iw = spec.thumbImg.naturalWidth;
      const ih = spec.thumbImg.naturalHeight;
      const s = Math.max(40 / iw, 40 / ih);
      ctx.drawImage(spec.thumbImg, tx + (40 - iw * s) * 0.5, ty + (40 - ih * s) * 0.5, iw * s, ih * s);
    } else {
      ctx.fillStyle = dark ? 'rgba(255, 255, 255, 0.08)' : 'rgba(14, 23, 42, 0.06)';
      ctx.fillRect(tx, ty, 40, 40);
      ctx.strokeStyle = dark ? '#d8e7fa' : '#23324a';
      ctx.lineWidth = 1.8;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      if (spec.glyph === 'check') {
        ctx.beginPath();
        ctx.moveTo(tx + 13, ty + 20.5);
        ctx.lineTo(tx + 18, ty + 25.5);
        ctx.lineTo(tx + 27.5, ty + 15.5);
        ctx.stroke();
      } else {
        traceRoundedRect(ctx, tx + 13, ty + 11, 14, 18, 2.5);
        ctx.stroke();
        ctx.beginPath();
        ctx.moveTo(tx + 16, ty + 17);
        ctx.lineTo(tx + 24, ty + 17);
        ctx.moveTo(tx + 16, ty + 22);
        ctx.lineTo(tx + 22, ty + 22);
        ctx.stroke();
      }
    }
    ctx.restore();

    traceRoundedRect(ctx, tx + 0.5, ty + 0.5, 39, 39, 12);
    ctx.strokeStyle = dark ? 'rgba(226, 240, 255, 0.16)' : 'rgba(14, 23, 42, 0.10)';
    ctx.lineWidth = 1;
    ctx.stroke();
    textStartX = 68;
  }

  // Title & meta text
  const maxTextW = Math.max(48, rightCursor - textStartX - 6);
  ctx.textAlign = 'left';
  if (spec.meta) {
    ctx.font = `${isOutgoing ? '600 12.5px' : '600 13px'} "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif`;
    ctx.fillStyle = inkPrimary;
    ctx.textBaseline = 'alphabetic';
    drawTruncatedText(ctx, spec.title, textStartX, h * 0.5 - 2.5, maxTextW);

    ctx.font = `${isOutgoing ? '500 11px' : '500 11.5px'} "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif`;
    ctx.fillStyle = inkMuted;
    drawTruncatedText(ctx, spec.meta, textStartX, h * 0.5 + 13.5, maxTextW);
  } else {
    ctx.font = '560 12px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
    ctx.fillStyle = inkPrimary;
    ctx.textBaseline = 'middle';
    drawTruncatedText(ctx, spec.title, textStartX, h * 0.5 + 0.5, maxTextW);
  }

  // Bottom 2px recessed luminous starlight filament
  if (spec.filamentPct !== undefined) {
    const fillW = Math.max(8, (w * Math.max(4, Math.min(100, spec.filamentPct))) / 100);
    ctx.fillStyle = dark ? 'rgba(226, 240, 255, 0.10)' : 'rgba(14, 23, 42, 0.08)';
    ctx.fillRect(0, h - 2.2, w, 2.2);
    const filGrad = ctx.createLinearGradient(0, 0, fillW, 0);
    filGrad.addColorStop(0, 'rgba(245, 247, 250, 0.85)');
    filGrad.addColorStop(0.62, '#CBD5E1');
    filGrad.addColorStop(1, '#F5F7FA');
    ctx.fillStyle = filGrad;
    ctx.fillRect(0, h - 2.2, fillW, 2.2);
  }

  ctx.restore();

  // Crisp 1px top-center ice-pearl specular border rim
  const rimGrad = ctx.createRadialGradient(w * 0.5, 0, 8, w * 0.5, 0, w * 0.62);
  if (dark) {
    rimGrad.addColorStop(0, 'rgba(236, 246, 255, 0.84)');
    rimGrad.addColorStop(0.5, 'rgba(196, 226, 255, 0.34)');
    rimGrad.addColorStop(1, 'rgba(175, 205, 240, 0.16)');
  } else {
    rimGrad.addColorStop(0, 'rgba(255, 255, 255, 0.96)');
    rimGrad.addColorStop(0.52, 'rgba(210, 228, 250, 0.58)');
    rimGrad.addColorStop(1, 'rgba(148, 163, 184, 0.28)');
  }
  traceRoundedRect(ctx, 0.75, 0.75, w - 1.5, h - 1.5, r);
  ctx.strokeStyle = rimGrad;
  ctx.lineWidth = 1.2;
  ctx.stroke();

  return canvas;
}

export function buildIncomingIslandCanvas(
  incomingBatch: IncomingBatchState | null,
  incoming: IncomingCapsuleState | null,
  isDark: boolean,
  domEl?: HTMLElement | null
): { canvas: HTMLCanvasElement; widthPx: number; heightPx: number } {
  if (incomingBatch) {
    if (incomingBatch.status === 'receiving') {
      const queue = incomingBatch.items.filter(
        (it) => it.status === 'peeling' || it.status === 'receiving' || it.status === 'queued'
      );
      const activeItem =
        queue[0] ?? incomingBatch.items[incomingBatch.currentIndex] ?? incomingBatch.items[0];
      const remaining = queue.length;
      const activeIdx = Math.min(
        incomingBatch.totalFiles,
        Math.max(1, incomingBatch.completedCount + (incomingBatch.skippedCount || 0) + 1)
      );
      const speedText =
        incomingBatch.speedMBps > 0 ? ` · ${incomingBatch.speedMBps.toFixed(1)} MB/s` : '';
      return {
        widthPx: 344,
        heightPx: 66,
        canvas: renderIslandCardToCanvas({
          variant: 'incoming-batch',
          widthPx: 344,
          heightPx: 66,
          borderRadiusPx: 22,
          isDark,
          title: activeItem?.filename || 'Receiving files…',
          meta: `${activeIdx} / ${incomingBatch.totalFiles} · ${incomingBatch.pct}%${speedText}`,
          thumbImg: getReadyThumbImage(activeItem?.thumbBase64, domEl),
          glyph: activeItem?.kind === 'image' ? 'image' : 'file',
          ringPct: activeItem?.pct ?? incomingBatch.pct,
          filamentPct: incomingBatch.pct,
          showSkip: true,
          showStop: remaining > 1,
        }),
      };
    }

    const firstThumb = incomingBatch.items.find((it) => Boolean(it.thumbBase64))?.thumbBase64;
    return {
      widthPx: 330,
      heightPx: 62,
      canvas: renderIslandCardToCanvas({
        variant: 'incoming-summary',
        widthPx: 330,
        heightPx: 62,
        borderRadiusPx: 22,
        isDark,
        title:
          incomingBatch.status === 'cancelled'
            ? `${incomingBatch.completedCount} saved · cancelled`
            : `${incomingBatch.completedCount} files saved`,
        meta: `${incomingBatch.fromName} · ${formatBytes(incomingBatch.receivedBytes)}`,
        thumbImg: getReadyThumbImage(firstThumb, domEl),
        glyph: 'check',
        showOpenPill: true,
      }),
    };
  }

  const inc = incoming!;
  const title =
    inc.kind === 'clipboard' && inc.textPreview ? inc.textPreview : inc.filename || 'Incoming file';
  const meta =
    inc.status === 'receiving'
      ? `Receiving · ${inc.pct}%`
      : inc.status === 'error'
        ? inc.error || 'Transfer failed'
        : inc.kind === 'clipboard'
          ? 'Copied · Ctrl+V'
          : formatBytes(inc.sizeBytes);
  return {
    widthPx: 344,
    heightPx: 66,
    canvas: renderIslandCardToCanvas({
      variant: 'incoming-single',
      widthPx: 344,
      heightPx: 66,
      borderRadiusPx: 22,
      isDark,
      title,
      meta,
      thumbImg: getReadyThumbImage(inc.thumbBase64, domEl),
      glyph: inc.kind === 'clipboard' ? 'clipboard' : inc.kind === 'image' ? 'image' : 'file',
      ringPct: inc.status === 'receiving' ? inc.pct : undefined,
      filamentPct: inc.status === 'receiving' ? inc.pct : undefined,
      showOpenPill: inc.status === 'complete' && Boolean(inc.savedPath),
      showSkip: inc.status !== 'complete',
      extraCircles: inc.status === 'complete' ? (inc.savedPath ? 2 : 1) : 0,
    }),
  };
}
