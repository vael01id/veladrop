import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowUp,
  Check,
  Clipboard,
  Copy,
  ExternalLink,
  FileText,
  FolderOpen,
  GripHorizontal,
  HardDrive,
  Image as ImageIcon,
  Laptop,
  Link2,
  Radio,
  Smartphone,
  X,
} from 'lucide-react';
import {
  SMALL_OUTGOING_PORTAL_MAX_BYTES,
  extractSingleHandoffUrl,
  type DesktopStateSnapshot,
  type EnrichedDevice,
  type IncomingBatchItemState,
  type IncomingBatchState,
  type IncomingCapsuleState,
  type InteractiveRect,
  type OutgoingBatchState,
  type OutgoingTransferState,
} from '../../shared/ipc';
import { formatBytes } from '../utils/format';
import { PortalShaderCanvas, type GenieCardPayload } from './PortalShaderCanvas';

const SQUIRCLE_RING_PATH =
  'M 23 1.4 L 31.2 1.4 A 13.4 13.4 0 0 1 44.6 14.8 L 44.6 31.2 A 13.4 13.4 0 0 1 31.2 44.6 L 14.8 44.6 A 13.4 13.4 0 0 1 1.4 31.2 L 1.4 14.8 A 13.4 13.4 0 0 1 14.8 1.4 Z';

function SquircleProgressRing({ pct }: { pct: number }) {
  const clamped = Math.max(4, Math.min(100, pct));
  return (
    <svg className="island-squircle-ring" viewBox="0 0 46 46" aria-hidden="true">
      <path d={SQUIRCLE_RING_PATH} className="island-ring-track" />
      <path
        d={SQUIRCLE_RING_PATH}
        pathLength={100}
        className="island-ring-arc"
        strokeDasharray="100"
        strokeDashoffset={100 - clamped}
      />
    </svg>
  );
}

function computeStadiumPerimeterPoint(
  w: number,
  h: number,
  inset: number,
  frac: number
): { d: string; tipX: number; tipY: number } {
  const rx = Math.max(2, (h - inset * 2) * 0.5);
  const xL = inset + rx;
  const xR = Math.max(xL, w - inset - rx);
  const yT = inset;
  const yB = h - inset;
  const cx = w * 0.5;
  const cy = h * 0.5;

  // Clockwise path starting at exact 12 o'clock (top-center) around entire capsule perimeter
  const d = `M ${cx.toFixed(2)} ${yT.toFixed(2)} L ${xR.toFixed(2)} ${yT.toFixed(2)} A ${rx.toFixed(2)} ${rx.toFixed(2)} 0 0 1 ${xR.toFixed(2)} ${yB.toFixed(2)} L ${xL.toFixed(2)} ${yB.toFixed(2)} A ${rx.toFixed(2)} ${rx.toFixed(2)} 0 0 1 ${xL.toFixed(2)} ${yT.toFixed(2)} Z`;

  const sTopHalf = Math.max(0, xR - cx);
  const sFull = Math.max(0, xR - xL);
  const sArc = Math.PI * rx;
  const totalLen = Math.max(1, 2 * sFull + 2 * sArc);
  const dist = Math.max(0, Math.min(1, frac)) * totalLen;

  let tipX = cx;
  let tipY = yT;
  if (dist <= sTopHalf) {
    tipX = cx + dist;
    tipY = yT;
  } else if (dist <= sTopHalf + sArc) {
    const a = -Math.PI * 0.5 + (dist - sTopHalf) / rx;
    tipX = xR + rx * Math.cos(a);
    tipY = cy + rx * Math.sin(a);
  } else if (dist <= sTopHalf + sArc + sFull) {
    tipX = xR - (dist - sTopHalf - sArc);
    tipY = yB;
  } else if (dist <= sTopHalf + 2 * sArc + sFull) {
    const a = Math.PI * 0.5 + (dist - sTopHalf - sArc - sFull) / rx;
    tipX = xL + rx * Math.cos(a);
    tipY = cy + rx * Math.sin(a);
  } else {
    tipX = xL + (dist - sTopHalf - 2 * sArc - sFull);
    tipY = yT;
  }

  return { d, tipX, tipY };
}

function CelestialPerimeterPill({
  pillRef,
  pct,
  label,
  thumbBase64,
  isImage,
  isOutgoing = false,
  onExpand,
}: {
  pillRef: React.RefObject<HTMLButtonElement | null>;
  pct: number;
  label: string;
  thumbBase64?: string;
  isImage: boolean;
  isOutgoing?: boolean;
  onExpand: () => void;
}) {
  const [size, setSize] = useState(() => ({ w: label.includes('/') ? 96 : 80, h: 26 }));

  useLayoutEffect(() => {
    const el = pillRef.current;
    if (!el) return;
    const measure = () => {
      const r = el.getBoundingClientRect();
      if (r.width > 20 && r.height > 10) {
        setSize((prev) =>
          Math.abs(prev.w - r.width) > 0.5 || Math.abs(prev.h - r.height) > 0.5
            ? { w: r.width, h: r.height }
            : prev
        );
      }
    };
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, [pillRef, label]);

  const clampedPct = Math.max(2, Math.min(100, pct));
  const { d, tipX, tipY } = useMemo(
    () => computeStadiumPerimeterPoint(size.w, size.h, 1.25, clampedPct / 100),
    [size.w, size.h, clampedPct]
  );

  const expandedRef = useRef(0);
  const triggerExpand = () => {
    const now = Date.now();
    if (now - expandedRef.current < 350) return;
    expandedRef.current = now;
    onExpand();
  };

  return (
    <button
      ref={pillRef}
      type="button"
      className="celestial-perimeter-pill"
      title="Click to expand active transfer"
      onMouseDown={(e) => e.stopPropagation()}
      onPointerDown={(e) => {
        e.stopPropagation();
        if (e.button === 0) triggerExpand();
      }}
      onClick={(e) => {
        e.stopPropagation();
        triggerExpand();
      }}
    >
      <svg
        className="celestial-perimeter-svg"
        viewBox={`0 0 ${size.w.toFixed(1)} ${size.h.toFixed(1)}`}
        aria-hidden="true"
      >
        <path d={d} className="celestial-perimeter-track" />
        <path
          d={d}
          pathLength={100}
          className="celestial-perimeter-stroke"
          strokeDasharray="100"
          strokeDashoffset={100 - clampedPct}
        />
        <circle cx={tipX} cy={tipY} r={4.2} fill="rgba(245, 247, 250, 0.28)" />
        <circle cx={tipX} cy={tipY} r={1.85} fill="#FFFFFF" />
      </svg>

      <span className="celestial-perimeter-thumb" aria-hidden="true">
        {thumbBase64 ? (
          <img src={thumbSrcFromBase64(thumbBase64)} alt="" />
        ) : isOutgoing ? (
          <ArrowUp size={10} strokeWidth={2.4} />
        ) : isImage ? (
          <ImageIcon size={10} strokeWidth={2.1} />
        ) : (
          <FileText size={10} strokeWidth={2.1} />
        )}
      </span>
      <span className="celestial-perimeter-label">{label}</span>
    </button>
  );
}

function DeviceIcon({ kind, size = 15 }: { kind: EnrichedDevice['kind']; size?: number }) {
  if (kind === 'phone') return <Smartphone size={size} strokeWidth={1.9} />;
  if (kind === 'server') return <HardDrive size={size} strokeWidth={1.9} />;
  return <Laptop size={size} strokeWidth={1.9} />;
}

type ReceivePhase = 'idle' | 'portal-open' | 'genie-in' | 'settled';
type IngestStage = 'idle' | 'approaching' | 'impact' | 'exhale';
type SwallowPhase = 'idle' | 'swallowing' | 'collapsing';
type OutSwallowPhase = 'idle' | 'beat1-portal' | 'beat2-swallow' | 'beat3-collapse';
type DragAxis = 'none' | 'x' | 'y';

const ISLAND_SETTLED_TOP_PX = 86;
const INCOMING_CLOSE_MS = 560;
const INCOMING_COLLAPSE_START_MS = 252; // 45% of 560ms: dome holds open 0-45%, collapses 45-100%
const INCOMING_LIP_PULSE_MS = 95;
const OUTGOING_SENT_HOLD_MS = 1100;
const OUTGOING_BEAT1_PORTAL_MS = 320; // 0-320ms: portal opens calmly above steady "Sent" pill
const OUTGOING_BEAT2_SWALLOW_MS = 460; // 320-780ms: WebGL2 S-curve Genie suction UP across archY
const OUTGOING_BEAT3_COLLAPSE_MS = 420; // 780-1200ms: dome exhales smoothly after pill swallowed
const OUTGOING_LIP_PULSE_MS = 110;
const RECEIVE_BIRTH_PULSE_MS = 240;
const RECEIVE_UNFURL_START_MS = 260;
const RECEIVE_UNFURL_DURATION_MS = 480;
const RECEIVE_SETTLE_MS = 740;
const GENIE_DURATION_MS = 520;
const SEND_IMPACT_DELAY_MS = 280;
const PORTAL_CLOSE_AFTER_INGEST_MS = 1380;
const DROP_COMMIT_MAX_Y = 210;
const SKIP_SWIPE_THRESHOLD_PX = 64;
const MINIMIZE_SWIPE_UP_PX = 44;
const AUTO_MINIMIZE_DELAY_MS = 3500;

function thumbSrcFromBase64(b64: string): string {
  if (b64.startsWith('data:')) return b64;
  const mime = b64.startsWith('iVBOR') ? 'image/png' : 'image/jpeg';
  return `data:${mime};base64,${b64}`;
}

function extractUpperExt(filename: string): string {
  const idx = filename.lastIndexOf('.');
  if (idx < 0 || idx === filename.length - 1) return 'FILE';
  return filename.slice(idx + 1, idx + 6).toUpperCase();
}

function isImageFile(file: File): boolean {
  if (file.type && file.type.startsWith('image/')) return true;
  return /\.(png|jpe?g|webp|gif|bmp|avif)$/i.test(file.name || '');
}

function traceRoundedRect(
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

function drawTruncatedText(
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

async function buildIngestCardCanvas(opts: {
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

  const imgAsset = opts.isImage
    ? await loadImageSource({ file: opts.file, previewUrl: opts.previewUrl })
    : null;

  try {
    ctx.clearRect(0, 0, S, S);
    ctx.save();
    traceRoundedRect(ctx, 2, 2, S - 4, S - 4, 34);
    ctx.clip();

    if (imgAsset) {
      const scale = Math.max(S / Math.max(1, imgAsset.w), S / Math.max(1, imgAsset.h));
      const dw = imgAsset.w * scale;
      const dh = imgAsset.h * scale;
      ctx.drawImage(imgAsset.source, (S - dw) * 0.5, (S - dh) * 0.5, dw, dh);

      // Luminous top glass specular sheen (clean full-bleed photo tile)
      const sheen = ctx.createLinearGradient(0, 0, 0, S * 0.48);
      sheen.addColorStop(0, 'rgba(255, 255, 255, 0.36)');
      sheen.addColorStop(0.52, 'rgba(235, 246, 255, 0.08)');
      sheen.addColorStop(1, 'rgba(255, 255, 255, 0)');
      ctx.fillStyle = sheen;
      ctx.fillRect(0, 0, S, S * 0.48);
    } else {
      // Sleek frosted glass file card
      const bg = ctx.createLinearGradient(0, 0, S, S);
      bg.addColorStop(0, 'rgba(255, 255, 255, 0.97)');
      bg.addColorStop(0.55, 'rgba(241, 247, 255, 0.95)');
      bg.addColorStop(1, 'rgba(227, 238, 255, 0.93)');
      ctx.fillStyle = bg;
      ctx.fillRect(0, 0, S, S);

      // Soft ambient celestial top highlight
      const glow = ctx.createRadialGradient(S * 0.3, S * 0.16, 10, S * 0.3, S * 0.2, S * 0.85);
      glow.addColorStop(0, 'rgba(186, 224, 255, 0.36)');
      glow.addColorStop(1, 'rgba(255, 255, 255, 0)');
      ctx.fillStyle = glow;
      ctx.fillRect(0, 0, S, S);

      // Slate monochrome icon tile
      traceRoundedRect(ctx, 24, 26, 76, 76, 20);
      ctx.fillStyle = 'rgba(20, 23, 30, 0.08)';
      ctx.fill();
      ctx.strokeStyle = 'rgba(20, 23, 30, 0.14)';
      ctx.lineWidth = 2;
      ctx.stroke();

      // Vector file icon glyph
      ctx.save();
      ctx.translate(45, 43);
      ctx.strokeStyle = '#1e2330';
      ctx.lineWidth = 3.2;
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(4, 2);
      ctx.lineTo(21, 2);
      ctx.lineTo(31, 12);
      ctx.lineTo(31, 40);
      ctx.lineTo(4, 40);
      ctx.closePath();
      ctx.stroke();
      ctx.beginPath();
      ctx.moveTo(20, 2);
      ctx.lineTo(20, 13);
      ctx.lineTo(31, 13);
      ctx.moveTo(11, 23);
      ctx.lineTo(24, 23);
      ctx.moveTo(11, 31);
      ctx.lineTo(21, 31);
      ctx.stroke();
      ctx.restore();

      // Uppercase extension badge pill (.PDF, .MP4, .ZIP, etc.)
      const extLabel = opts.ext.startsWith('.') ? opts.ext : `.${opts.ext}`;
      ctx.font = '700 19px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
      const badgeW = Math.min(114, Math.max(66, ctx.measureText(extLabel).width + 26));
      const badgeX = S - 24 - badgeW;
      traceRoundedRect(ctx, badgeX, 34, badgeW, 38, 19);
      ctx.fillStyle = 'rgba(20, 23, 30, 0.10)';
      ctx.fill();
      ctx.fillStyle = '#1e2330';
      ctx.textBaseline = 'middle';
      ctx.textAlign = 'center';
      ctx.fillText(extLabel, badgeX + badgeW * 0.5, 54);
      ctx.textAlign = 'left';

      // Crisp filename label
      ctx.font = '650 22px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
      ctx.fillStyle = '#16233b';
      ctx.textBaseline = 'alphabetic';
      drawTruncatedText(ctx, opts.label, 24, 168, S - 48);

      // Secondary slate meta label
      ctx.font = '500 16px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
      ctx.fillStyle = '#5f6b82';
      const meta = opts.count > 1 ? `${opts.count} items · Beam to device` : 'Beam to device';
      drawTruncatedText(ctx, meta, 24, 202, S - 48);
    }

    if (opts.count > 1) {
      const countText = `+${opts.count - 1}`;
      ctx.font = '700 18px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif';
      const cw = Math.max(46, ctx.measureText(countText).width + 20);
      traceRoundedRect(ctx, S - cw - 16, 16, cw, 32, 16);
      ctx.fillStyle = 'rgba(20, 23, 30, 0.92)';
      ctx.fill();
      ctx.fillStyle = '#ffffff';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(countText, S - cw * 0.5 - 16, 33);
      ctx.textAlign = 'left';
    }

    // Crisp luminous glass border
    traceRoundedRect(ctx, 3, 3, S - 6, S - 6, 33);
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.94)';
    ctx.lineWidth = 4;
    ctx.stroke();
    ctx.restore();
  } finally {
    imgAsset?.cleanup?.();
  }

  return canvas;
}

const thumbImageCache = new Map<string, HTMLImageElement>();

function preloadThumbBase64(b64?: string): void {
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

function getReadyThumbImage(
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

interface IslandCanvasSpec {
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
function renderIslandCardToCanvas(spec: IslandCanvasSpec): HTMLCanvasElement {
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

function buildIncomingIslandCanvas(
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

export function OverlayView({ state }: { state: DesktopStateSnapshot }) {
  const [draggingFiles, setDraggingFiles] = useState(false);
  const [inDropZone, setInDropZone] = useState(true);
  const [pointerX, setPointerX] = useState(0.5);
  const [ingestPulse, setIngestPulse] = useState(0);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [genieCard, setGenieCard] = useState<GenieCardPayload | null>(null);
  const [ingestStage, setIngestStage] = useState<IngestStage>('idle');
  const [shaderKeepAlive, setShaderKeepAlive] = useState(false);
  const [viewport, setViewport] = useState(() => ({
    w: window.innerWidth || 1920,
    h: window.innerHeight || 520,
  }));

  // 4-Beat causal incoming emergence, coupled 560ms Genie swallow & true interactive deck swipe
  const [incPhase, setIncPhase] = useState<ReceivePhase>('idle');
  const [swallowPhase, setSwallowPhase] = useState<SwallowPhase>('idle');
  const [outSwallowPhase, setOutSwallowPhase] = useState<OutSwallowPhase>('idle');
  const [incomingMinimized, setIncomingMinimized] = useState(false);
  const [autoMinResetSeq, setAutoMinResetSeq] = useState(0);
  const [outgoingMinimized, setOutgoingMinimized] = useState(false);
  const [outAutoMinResetSeq, setOutAutoMinResetSeq] = useState(0);
  const [reExpandSeq, setReExpandSeq] = useState(0);
  const lastReExpandSeqRef = useRef(0);
  const wasMinimizedRef = useRef(false);
  const perimeterPillRef = useRef<HTMLButtonElement | null>(null);
  const [incDrag, setIncDrag] = useState<{ x: number; y: number; axis: DragAxis; active: boolean }>({
    x: 0,
    y: 0,
    axis: 'none',
    active: false,
  });
  const [flyingOutCard, setFlyingOutCard] = useState<{
    item: IncomingBatchItemState;
    humanIndex: number;
    startX: number;
    dir: 1 | -1;
    launched: boolean;
  } | null>(null);
  const incPointerStart = useRef<{ x: number; y: number } | null>(null);
  const incBeatTimersRef = useRef<number[]>([]);
  const swallowTimersRef = useRef<number[]>([]);
  const outGenieTimersRef = useRef<number[]>([]);
  const outSwallowTokenRef = useRef(0);
  const outSwallowStartedForRef = useRef<string | null>(null);
  const flyoutTimerRef = useRef<number | null>(null);
  const genieSeqRef = useRef(1);
  const receiveTokenRef = useRef(0);
  const stateRef = useRef(state);
  stateRef.current = state;

  // Outgoing pill swipe-to-dismiss & 3-beat completion swallow state
  const [dismissedOutId, setDismissedOutId] = useState<string | null>(null);
  const [dismissedOutBatchId, setDismissedOutBatchId] = useState<string | null>(null);
  const [outDrag, setOutDrag] = useState({ x: 0, y: 0, active: false });
  const [outBatchDrag, setOutBatchDrag] = useState({ x: 0, y: 0, active: false });
  const outPointerStart = useRef<{ x: number; y: number } | null>(null);
  const outBatchPointerStart = useRef<{ x: number; y: number } | null>(null);
  const prevClosingRef = useRef(false);
  const swallowGenieIdRef = useRef<number | null>(null);

  const capsuleRef = useRef<HTMLDivElement | null>(null);
  const batchDeckRef = useRef<HTMLDivElement | null>(null);
  const outgoingRef = useRef<HTMLDivElement | null>(null);
  const outgoingBatchRef = useRef<HTMLDivElement | null>(null);
  const pairCardRef = useRef<HTMLDivElement | null>(null);
  const pairRespondedRef = useRef<string | null>(null);
  const guestRespondedRef = useRef<string | null>(null);
  const lastBtnActionRef = useRef<{ key: string; at: number } | null>(null);
  const copiedTimerRef = useRef<number | null>(null);
  const runButtonOnce = useCallback((key: string, fn: () => void) => {
    const now = Date.now();
    const prev = lastBtnActionRef.current;
    if (prev && prev.key === key && now - prev.at < 420) return;
    lastBtnActionRef.current = { key, at: now };
    fn();
  }, []);
  const lastIncomingIdRef = useRef<string | null>(null);
  const lastDemoIngestIdRef = useRef<number | null>(null);
  const ingestTokenRef = useRef(0);
  const ingestTimersRef = useRef<number[]>([]);
  const portalCloseTimerRef = useRef<number | null>(null);
  const dragDepthRef = useRef(0);
  const leaveTimerRef = useRef<number | null>(null);

  useEffect(() => {
    const onResize = () => {
      setViewport({
        w: window.innerWidth || 1920,
        h: window.innerHeight || 520,
      });
    };
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  // Exact SVG concave arch clip-mask matching shader archY(x) = archPeakY + archCurve * xn^2
  const concaveArchClipPath = useMemo(() => {
    const aspect = viewport.w / Math.max(1, viewport.h);
    const archPeakY = 0.056;
    const portalSpan = 0.59;
    const archCurve = 0.128;
    const r = Math.min(0.46, (1.08 * portalSpan) / Math.max(0.5, aspect));
    const k = archCurve * (aspect / portalSpan) * (aspect / portalSpan);
    const yEdge = Math.min(0.215, archPeakY + k * r * r);
    const yCtrl = archPeakY - (yEdge - archPeakY);
    const x0 = (0.5 - r).toFixed(4);
    const x1 = (0.5 + r).toFixed(4);
    const yE = yEdge.toFixed(4);
    const yC = yCtrl.toFixed(4);
    return `M 0 ${yE} L ${x0} ${yE} Q 0.5 ${yC} ${x1} ${yE} L 1 ${yE} L 1 1 L 0 1 Z`;
  }, [viewport.w, viewport.h]);

  // STRICTLY paired devices only in the Celestial Portal!
  const pairedTargets = useMemo(() => {
    const others = state.devices.filter(
      (d) => d.deviceId !== state.selfDevice.deviceId && Boolean(d.paired)
    );
    return [...others].sort((a, b) => {
      if (a.online !== b.online) return a.online ? -1 : 1;
      return a.name.localeCompare(b.name);
    });
  }, [state.devices, state.selfDevice.deviceId]);

  const onlinePairedTargets = useMemo(
    () => pairedTargets.filter((d) => d.online),
    [pairedTargets]
  );

  const activeTarget = useMemo(() => {
    if (state.activeTargetId) {
      const matchedOnline = onlinePairedTargets.find((t) => t.deviceId === state.activeTargetId);
      if (matchedOnline) return matchedOnline;
    }
    if (onlinePairedTargets.length > 0) return onlinePairedTargets[0];
    if (state.activeTargetId) {
      const matched = pairedTargets.find((t) => t.deviceId === state.activeTargetId);
      if (matched) return matched;
    }
    return pairedTargets[0] ?? null;
  }, [onlinePairedTargets, pairedTargets, state.activeTargetId]);

  const isIncomingReceiving = Boolean(
    !state.pendingPairRequest &&
      ((state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') ||
        (!state.activeIncomingBatch &&
          state.activeIncoming &&
          state.activeIncoming.status === 'receiving'))
  );
  const isMinimized = Boolean(
    isIncomingReceiving &&
      !state.incomingClosing &&
      swallowPhase === 'idle' &&
      (incomingMinimized || state.demoMinimized)
  );

  const activeOutgoingKey =
    state.activeOutgoingBatch?.batchId || state.activeOutgoing?.transferId || null;
  const isOutgoingSending = Boolean(
    !state.pendingPairRequest &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      state.overlayMode === 'idle' &&
      ((state.activeOutgoingBatch && state.activeOutgoingBatch.status === 'sending') ||
        (!state.activeOutgoingBatch &&
          state.activeOutgoing &&
          state.activeOutgoing.status === 'sending'))
  );
  const isOutgoingMinimized = Boolean(isOutgoingSending && outgoingMinimized);

  const portalPull = useMemo(() => {
    if (ingestStage === 'impact') return 0.98;
    if (ingestStage === 'approaching') return 0.56;
    if (ingestStage === 'exhale') return 0.24;
    if (swallowPhase === 'swallowing' || outSwallowPhase === 'beat2-swallow') return 0.95;
    if (swallowPhase === 'collapsing' || outSwallowPhase === 'beat3-collapse') return 0.14;
    if (outSwallowPhase === 'beat1-portal') return 0.36;
    if (isMinimized && state.overlayMode !== 'portal') return 0;
    if (incPhase === 'genie-in') return 0.88;
    if (incPhase === 'portal-open') return 0.34;
    if (incDrag.active && incDrag.axis === 'y' && incDrag.y < 0) {
      return Math.min(0.84, Math.abs(incDrag.y) / 130);
    }
    if (draggingFiles) return inDropZone ? (activeTarget ? 0.82 : 0.45) : 0;
    if (state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') return 0.50;
    if (state.activeIncoming && state.activeIncoming.status === 'receiving') return 0.50;
    return 0;
  }, [
    ingestStage,
    isMinimized,
    state.overlayMode,
    swallowPhase,
    outSwallowPhase,
    incPhase,
    incDrag,
    draggingFiles,
    inDropZone,
    activeTarget,
    state.activeIncoming,
    state.activeIncomingBatch,
  ]);

  const clearReceiveBeatTimers = useCallback(() => {
    receiveTokenRef.current += 1;
    for (const id of incBeatTimersRef.current) {
      window.clearTimeout(id);
    }
    incBeatTimersRef.current = [];
  }, []);

  const clearSwallowTimers = useCallback(() => {
    for (const id of swallowTimersRef.current) {
      window.clearTimeout(id);
    }
    swallowTimersRef.current = [];
  }, []);

  const clearOutGenieTimers = useCallback(() => {
    outSwallowTokenRef.current += 1;
    for (const id of outGenieTimersRef.current) {
      window.clearTimeout(id);
    }
    outGenieTimersRef.current = [];
  }, []);

  const clearIngestVisual = useCallback(() => {
    ingestTokenRef.current += 1;
    for (const id of ingestTimersRef.current) {
      window.clearTimeout(id);
    }
    ingestTimersRef.current = [];
    setGenieCard(null);
    setIngestStage('idle');
  }, []);

  // Report exact bounding rects of ALL interactive floating cards (including Celestial Perimeter Pill) to main hit-tester!
  const reportInteractiveRects = useCallback(() => {
    const rects: InteractiveRect[] = [];
    if (isMinimized || isOutgoingMinimized) {
      const pill = perimeterPillRef.current;
      if (pill) {
        const r = pill.getBoundingClientRect();
        if (r.width > 4 && r.height > 4) {
          rects.push({
            x: Math.round(r.left),
            y: Math.round(r.top),
            width: Math.round(r.width),
            height: Math.round(r.height),
          });
        }
      }
      window.vela.setInteractiveRects(rects);
      return;
    }

    for (const ref of [capsuleRef, batchDeckRef, outgoingRef, outgoingBatchRef, pairCardRef]) {
      const el = ref.current;
      if (!el) continue;
      if (
        (ref === capsuleRef || ref === batchDeckRef) &&
        (incPhase === 'portal-open' || incPhase === 'genie-in' || swallowPhase !== 'idle')
      ) {
        continue;
      }
      if (
        (ref === outgoingRef || ref === outgoingBatchRef) &&
        (outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse')
      ) {
        continue;
      }
      const r = el.getBoundingClientRect();
      if (r.width > 4 && r.height > 4) {
        rects.push({
          x: Math.round(r.left),
          y: Math.round(r.top),
          width: Math.round(r.width),
          height: Math.round(r.height),
        });
      }
    }
    window.vela.setInteractiveRects(rects);
  }, [isMinimized, isOutgoingMinimized, incPhase, swallowPhase, outSwallowPhase]);

  useEffect(() => {
    reportInteractiveRects();
    const rafId = window.requestAnimationFrame(() => reportInteractiveRects());
    const t1 = window.setTimeout(reportInteractiveRects, 120);
    const t2 = window.setTimeout(reportInteractiveRects, 360);
    const t3 = window.setTimeout(reportInteractiveRects, 620);
    const t4 = window.setTimeout(reportInteractiveRects, 780);

    const ro = new ResizeObserver(() => reportInteractiveRects());
    if (capsuleRef.current) ro.observe(capsuleRef.current);
    if (batchDeckRef.current) ro.observe(batchDeckRef.current);
    if (outgoingRef.current) ro.observe(outgoingRef.current);
    if (outgoingBatchRef.current) ro.observe(outgoingBatchRef.current);
    if (pairCardRef.current) ro.observe(pairCardRef.current);
    if (perimeterPillRef.current) ro.observe(perimeterPillRef.current);

    return () => {
      window.cancelAnimationFrame(rafId);
      window.clearTimeout(t1);
      window.clearTimeout(t2);
      window.clearTimeout(t3);
      window.clearTimeout(t4);
      ro.disconnect();
    };
  }, [
    reportInteractiveRects,
    state.activeIncoming?.transferId,
    state.activeIncoming?.status,
    state.activeIncomingBatch?.batchId,
    state.activeIncomingBatch?.status,
    state.activeIncomingBatch?.completedCount,
    state.activeOutgoing?.transferId,
    state.activeOutgoingBatch?.batchId,
    state.activeOutgoingBatch?.status,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.overlayMode,
    state.incomingClosing,
    incPhase,
    isMinimized,
    isOutgoingMinimized,
  ]);

  const reportRectsRef = useRef(reportInteractiveRects);
  reportRectsRef.current = reportInteractiveRects;

  const activeIncomingKey =
    state.activeIncomingBatch?.batchId || state.activeIncoming?.transferId || null;

  // Pre-decode incoming thumbnails during Beat 1 so Canvas 2D Genie capture runs in <1ms synchronously
  useEffect(() => {
    if (state.activeIncoming?.thumbBase64) {
      preloadThumbBase64(state.activeIncoming.thumbBase64);
    }
    if (state.activeIncomingBatch) {
      for (const item of state.activeIncomingBatch.items) {
        if (item.thumbBase64) preloadThumbBase64(item.thumbBase64);
      }
    }
  }, [state.activeIncoming?.thumbBase64, state.activeIncomingBatch]);

  // 4-Beat Causal RECEIVE Choreography with WebGL2 S-Curve Genie 'in' pass:
  // Triggered on new transferId/batchId OR when expanding from minimized Perimeter Pill (incl. auto-expand at 100% complete!)
  useEffect(() => {
    const id = activeIncomingKey;
    const isNewId = Boolean(id && id !== lastIncomingIdRef.current);
    const isReExpand = Boolean(id && reExpandSeq !== lastReExpandSeqRef.current);
    if (id && (isNewId || isReExpand)) {
      lastReExpandSeqRef.current = reExpandSeq;
      if (isNewId) {
        setIncomingMinimized(false);
        wasMinimizedRef.current = false;
      }
      if (state.demoMinimized && isNewId) {
        lastIncomingIdRef.current = id;
        setIncPhase('settled');
        return;
      }
      clearReceiveBeatTimers();
      clearSwallowTimers();
      clearOutGenieTimers();
      setOutSwallowPhase('idle');
      setSwallowPhase('idle');
      setFlyingOutCard(null);
      const token = receiveTokenRef.current;
      lastIncomingIdRef.current = id;
      if (isNewId) setCopiedId(null);
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      setIncPhase('portal-open');

      const tBirth = window.setTimeout(() => {
        if (token !== receiveTokenRef.current) return;
        setIngestPulse((p) => p + 1);
      }, RECEIVE_BIRTH_PULSE_MS);

      let settled = false;
      let launchedGenieId = -1;
      const finishUnfurl = () => {
        if (settled || token !== receiveTokenRef.current) return;
        settled = true;
        setGenieCard((cur) => (cur && cur.id === launchedGenieId ? null : cur));
        setIncPhase('settled');
        reportRectsRef.current();
      };

      const tUnfurl = window.setTimeout(() => {
        if (token !== receiveTokenRef.current) return;
        const latest = stateRef.current;
        if (!latest.activeIncomingBatch && !latest.activeIncoming) return;
        const { canvas, widthPx, heightPx } = buildIncomingIslandCanvas(
          latest.activeIncomingBatch,
          latest.activeIncoming,
          latest.isDarkTheme
        );
        const vw = window.innerWidth || 1920;
        launchedGenieId = ++genieSeqRef.current;
        setIncPhase('genie-in');
        setGenieCard({
          id: launchedGenieId,
          canvas,
          kind: 'island',
          direction: 'in',
          startX: vw * 0.5,
          startY: ISLAND_SETTLED_TOP_PX + heightPx * 0.5,
          widthPx,
          heightPx,
          borderRadiusPx: 22,
          durationMs: RECEIVE_UNFURL_DURATION_MS,
          onComplete: finishUnfurl,
        });
      }, RECEIVE_UNFURL_START_MS);

      const tSettle = window.setTimeout(finishUnfurl, RECEIVE_SETTLE_MS + 24);

      incBeatTimersRef.current = [tBirth, tUnfurl, tSettle];
    } else if (!id) {
      clearReceiveBeatTimers();
      clearSwallowTimers();
      lastIncomingIdRef.current = null;
      wasMinimizedRef.current = false;
      setIncomingMinimized(false);
      setIncPhase('idle');
      setSwallowPhase('idle');
      setFlyingOutCard(null);
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
    }
  }, [
    activeIncomingKey,
    reExpandSeq,
    state.demoMinimized,
    clearReceiveBeatTimers,
    clearSwallowTimers,
    clearOutGenieTimers,
  ]);

  // 3.5s Auto-Minimize during active receiving transfer (pauses on hover/touch; resets on manual expand)
  useEffect(() => {
    if (
      !isIncomingReceiving ||
      isMinimized ||
      incPhase !== 'settled' ||
      state.cursorOverCard ||
      incDrag.active ||
      state.captureBackdrop
    ) {
      return undefined;
    }
    const timer = window.setTimeout(() => {
      setIncomingMinimized(true);
    }, AUTO_MINIMIZE_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [
    activeIncomingKey,
    isIncomingReceiving,
    isMinimized,
    incPhase,
    state.cursorOverCard,
    incDrag.active,
    state.captureBackdrop,
    autoMinResetSeq,
  ]);

  // Auto-Expand on 100% completion (or cancelled summary): dismiss Perimeter Pill & emerge completed island with Celestial Portal!
  useEffect(() => {
    if (isMinimized) {
      wasMinimizedRef.current = true;
      return;
    }
    const completedNow =
      !isIncomingReceiving &&
      Boolean(
        (state.activeIncoming &&
          (state.activeIncoming.status === 'complete' || state.activeIncoming.status === 'error')) ||
          (state.activeIncomingBatch &&
            (state.activeIncomingBatch.status === 'complete' ||
              state.activeIncomingBatch.status === 'cancelled'))
      );
    if (completedNow && (incomingMinimized || wasMinimizedRef.current)) {
      wasMinimizedRef.current = false;
      setIncomingMinimized(false);
      setReExpandSeq((s) => s + 1);
    }
  }, [
    isMinimized,
    isIncomingReceiving,
    incomingMinimized,
    state.activeIncoming?.status,
    state.activeIncomingBatch?.status,
  ]);

  const handleExpandFromPerimeterPill = useCallback(() => {
    wasMinimizedRef.current = false;
    setIncomingMinimized(false);
    setAutoMinResetSeq((s) => s + 1);
    setReExpandSeq((s) => s + 1);
  }, []);

  // Reset outgoing minimized state on new transfer ID or when transfer completes/stops (100% auto-expands for "Sent" hold + 3-beat swallow)
  useEffect(() => {
    if (!isOutgoingSending) {
      setOutgoingMinimized(false);
    }
  }, [activeOutgoingKey, isOutgoingSending]);

  // 3.5s Auto-Minimize during active outgoing sending (depends strictly on ID + sending status + hover/drag, NEVER pct/sentBytes)
  useEffect(() => {
    if (
      !isOutgoingSending ||
      isOutgoingMinimized ||
      state.cursorOverCard ||
      outDrag.active ||
      outBatchDrag.active ||
      state.captureBackdrop
    ) {
      return undefined;
    }
    const timer = window.setTimeout(() => {
      setOutgoingMinimized(true);
    }, AUTO_MINIMIZE_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [
    activeOutgoingKey,
    isOutgoingSending,
    isOutgoingMinimized,
    state.cursorOverCard,
    outDrag.active,
    outBatchDrag.active,
    state.captureBackdrop,
    outAutoMinResetSeq,
  ]);

  const handleExpandOutgoingFromPerimeterPill = useCallback(() => {
    setOutgoingMinimized(false);
    setOutAutoMinResetSeq((s) => s + 1);
  }, []);

  // Coupled 560ms WebGL2 S-Curve Genie 'out' Swallow when authoritative main-process closes incoming card:
  // 0-45% (0-252ms): Portal stays 100% open + surges pull (+0.45) + lip contact pulse while card funnels into archY(x)
  // 45-100% (252-560ms): Portal dome smoothly collapses AFTER card is swallowed! Zero mid-air ghost fade!
  useLayoutEffect(() => {
    const closing = Boolean(state.incomingClosing);
    if (closing && !prevClosingRef.current) {
      prevClosingRef.current = true;
      setIncomingMinimized(false);
      clearReceiveBeatTimers();
      clearSwallowTimers();
      const latest = stateRef.current;
      if (!latest.activeIncomingBatch && !latest.activeIncoming) return;

      const wrapEl = batchDeckRef.current || capsuleRef.current;
      const capsuleEl =
        (batchDeckRef.current?.querySelector('.island-capsule') as HTMLElement | null) || wrapEl;
      const { canvas, widthPx, heightPx } = buildIncomingIslandCanvas(
        latest.activeIncomingBatch,
        latest.activeIncoming,
        latest.isDarkTheme,
        capsuleEl
      );
      const rect = capsuleEl?.getBoundingClientRect();
      const vw = window.innerWidth || 1920;
      const hasRect = Boolean(rect && rect.width > 40 && rect.height > 20);
      const startX = hasRect ? rect!.left + rect!.width * 0.5 : vw * 0.5;
      const startY = hasRect
        ? rect!.top + rect!.height * 0.5
        : ISLAND_SETTLED_TOP_PX + heightPx * 0.5;
      const cardW = hasRect ? rect!.width : widthPx;
      const cardH = hasRect ? rect!.height : heightPx;

      const genieId = ++genieSeqRef.current;
      swallowGenieIdRef.current = genieId;
      setSwallowPhase('swallowing');
      setGenieCard({
        id: genieId,
        canvas,
        kind: 'island',
        direction: 'out',
        startX,
        startY,
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        durationMs: INCOMING_CLOSE_MS,
      });

      const tLipPulse = window.setTimeout(() => {
        setIngestPulse((p) => p + 1);
      }, INCOMING_LIP_PULSE_MS);

      const tCollapse = window.setTimeout(() => {
        setSwallowPhase('collapsing');
      }, INCOMING_COLLAPSE_START_MS);

      const tDone = window.setTimeout(() => {
        if (swallowGenieIdRef.current === genieId) swallowGenieIdRef.current = null;
        setGenieCard((cur) => (cur && cur.id === genieId ? null : cur));
      }, INCOMING_CLOSE_MS + 40);

      swallowTimersRef.current = [tLipPulse, tCollapse, tDone];
    } else if (!closing && prevClosingRef.current) {
      prevClosingRef.current = false;
      clearSwallowTimers();
      setSwallowPhase('idle');
      const staleId = swallowGenieIdRef.current;
      swallowGenieIdRef.current = null;
      if (staleId !== null) {
        setGenieCard((cur) => (cur && cur.id === staleId ? null : cur));
      }
    }
  }, [state.incomingClosing, clearReceiveBeatTimers, clearSwallowTimers]);

  const startWebGLGenieIngestion = useCallback(
    async (opts: {
      id?: number;
      label: string;
      ext: string;
      count: number;
      isImage: boolean;
      file?: File;
      previewUrl?: string;
      startX: number;
      startY: number;
    }) => {
      clearIngestVisual();
      const token = ingestTokenRef.current;
      const canvas = await buildIngestCardCanvas({
        label: opts.label,
        ext: opts.ext,
        count: opts.count,
        isImage: opts.isImage,
        file: opts.file,
        previewUrl: opts.previewUrl,
      });
      if (token !== ingestTokenRef.current) return;

      // Center portal focus so concave arch peak aligns cleanly at (0.5, archPeakY)
      setPointerX(0.5);
      // Phase 1 (0-70ms Anticipation) + Phase 2 (70-520ms Exponential Gravitational Vacuum)
      // Do NOT fire u_ingest at 0ms!
      setIngestStage('approaching');
      setGenieCard({
        id: opts.id ?? Date.now(),
        canvas,
        startX: opts.startX,
        startY: opts.startY,
        widthPx: opts.isImage ? 136 : 154,
        heightPx: opts.isImage ? 136 : 132,
        durationMs: GENIE_DURATION_MS,
      });

      // Phase 3 (~280-980ms Delayed Impact Reaction): trigger ONLY right as leading edge pierces archY
      const tImpact = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setIngestStage('impact');
        setIngestPulse((p) => p + 1);
      }, SEND_IMPACT_DELAY_MS);

      const tExhale = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setIngestStage('exhale');
      }, GENIE_DURATION_MS + 20);

      const tClear = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setGenieCard(null);
        setIngestStage('idle');
      }, PORTAL_CLOSE_AFTER_INGEST_MS - 40);

      ingestTimersRef.current = [tImpact, tExhale, tClear];
    },
    [clearIngestVisual]
  );

  // Support isolated --capture-only demo ingest preview (never active in normal runtime)
  useEffect(() => {
    const demo = state.demoIngest;
    if (!demo) {
      if (lastDemoIngestIdRef.current !== null) {
        lastDemoIngestIdRef.current = null;
        clearIngestVisual();
      }
      return;
    }
    if (demo.id !== lastDemoIngestIdRef.current) {
      lastDemoIngestIdRef.current = demo.id;
      void startWebGLGenieIngestion({
        id: demo.id,
        label: demo.label,
        ext: demo.ext,
        count: 1,
        isImage: demo.isImage,
        previewUrl: demo.previewDataUrl,
        startX: demo.startX,
        startY: demo.startY,
      });
    }
  }, [state.demoIngest, clearIngestVisual, startWebGLGenieIngestion]);

  useEffect(() => {
    return () => {
      clearReceiveBeatTimers();
      clearSwallowTimers();
      clearOutGenieTimers();
      if (flyoutTimerRef.current) window.clearTimeout(flyoutTimerRef.current);
      if (portalCloseTimerRef.current) window.clearTimeout(portalCloseTimerRef.current);
      clearIngestVisual();
    };
  }, [clearReceiveBeatTimers, clearSwallowTimers, clearOutGenieTimers, clearIngestVisual]);

  useEffect(() => {
    if (state.overlayMode !== 'portal') {
      setDraggingFiles(false);
      setInDropZone(true);
      setPointerX(0.5);
      dragDepthRef.current = 0;
    }
  }, [state.overlayMode]);

  const buildOutgoingBatchCanvasSpec = useCallback(
    (b: OutgoingBatchState, isDark: boolean): IslandCanvasSpec => {
      const remaining = Math.max(0, b.totalFiles - b.completedCount - (b.skippedCount || 0));
      const hasStop = b.status === 'sending' && remaining > 1;
      const title =
        b.status === 'complete'
          ? `Sent ${b.totalFiles > 1 ? `${b.completedCount} files` : 'file'}`
          : b.status === 'cancelled'
            ? 'Transfer cancelled'
            : b.status === 'error'
              ? b.error || 'Transfer failed'
              : b.totalFiles > 1
                ? `Sending ${Math.min(b.totalFiles, b.currentIndex + 1)} / ${b.totalFiles} · ${b.pct}%`
                : `Sending · ${b.pct}%`;
      return {
        variant: 'outgoing-batch',
        widthPx: hasStop ? 304 : 280,
        heightPx: 52,
        borderRadiusPx: 26,
        isDark,
        title,
        meta: b.currentFilename,
        filamentPct: b.status === 'complete' ? 100 : b.pct,
        showSkip: b.status === 'sending',
        showStop: hasStop,
        sentCheck: b.status === 'complete',
      };
    },
    []
  );

  const buildOutgoingSingleCanvasSpec = useCallback(
    (o: OutgoingTransferState, isDark: boolean, rect: DOMRect | null): IslandCanvasSpec => {
      const label =
        o.status === 'complete'
          ? `Sent ${o.filename}`
          : o.status === 'error'
            ? o.error || 'Transfer failed'
            : `Sending ${o.filename} · ${o.pct}%`;
      return {
        variant: 'outgoing-pill',
        widthPx: rect?.width || 240,
        heightPx: rect?.height || 38,
        borderRadiusPx: 20,
        isDark,
        title: label,
        showSkip: true,
        sentCheck: o.status === 'complete',
      };
    },
    []
  );

  // Calm 3-Beat Outgoing Completion / Dismiss Portal Swallow:
  // Beat 1 (0-240ms): Celestial Portal opens fully FIRST while pill stays 100% steady beneath it
  // Beat 2 (240-580ms): Pill funnels UP via WebGL2 S-curve Genie suction across concave archY(x) lip + pull surge
  // Beat 3 (580-880ms): ONLY after swallowed inside portal, dome smoothly collapses (1 -> 0) and clears!
  const startOutgoing3BeatSwallow = useCallback(
    (opts: {
      id: string;
      kind: 'batch' | 'single';
      skipBeat1?: boolean;
      buildSpec: (rect: DOMRect | null) => IslandCanvasSpec;
      getRect: () => DOMRect | null;
    }) => {
      clearOutGenieTimers();
      const token = outSwallowTokenRef.current;
      outSwallowStartedForRef.current = opts.id;
      setOutDrag({ x: 0, y: 0, active: false });
      setOutBatchDrag({ x: 0, y: 0, active: false });
      const beat1Delay = opts.skipBeat1 ? 0 : OUTGOING_BEAT1_PORTAL_MS;
      if (!opts.skipBeat1) {
        setOutSwallowPhase('beat1-portal');
      }

      let launchedGenieId = -1;
      const launchBeat2 = () => {
        if (token !== outSwallowTokenRef.current) return;
        const rect = opts.getRect();
        const spec = opts.buildSpec(rect);
        const canvas = renderIslandCardToCanvas(spec);
        const vw = window.innerWidth || 1920;
        const hasRect = Boolean(rect && rect.width > 40 && rect.height > 20);
        const startX = hasRect ? rect!.left + rect!.width * 0.5 : vw * 0.5;
        const startY = hasRect
          ? rect!.top + rect!.height * 0.5
          : ISLAND_SETTLED_TOP_PX + spec.heightPx * 0.5;
        const cardW = hasRect ? rect!.width : spec.widthPx;
        const cardH = hasRect ? rect!.height : spec.heightPx;
        launchedGenieId = ++genieSeqRef.current;

        setOutSwallowPhase('beat2-swallow');
        setGenieCard({
          id: launchedGenieId,
          canvas,
          kind: 'island',
          direction: 'out',
          startX,
          startY,
          widthPx: cardW,
          heightPx: cardH,
          borderRadiusPx: spec.borderRadiusPx,
          // Mode 1 crosses archY over 0-50% -> 2x Beat 2 gives exact 340ms full-visibility funnel!
          durationMs: OUTGOING_BEAT2_SWALLOW_MS * 2,
        });
      };

      const tBeat2 =
        beat1Delay === 0
          ? (launchBeat2(), 0)
          : window.setTimeout(launchBeat2, beat1Delay);

      const tLipPulse = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setIngestPulse((p) => p + 1);
      }, beat1Delay + OUTGOING_LIP_PULSE_MS);

      const tBeat3 = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setOutSwallowPhase('beat3-collapse');
        setGenieCard((cur) => (cur && cur.id === launchedGenieId ? null : cur));
      }, beat1Delay + OUTGOING_BEAT2_SWALLOW_MS);

      const tDone = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setOutSwallowPhase('idle');
        if (opts.kind === 'batch') {
          setDismissedOutBatchId(opts.id);
        } else {
          setDismissedOutId(opts.id);
        }
      }, beat1Delay + OUTGOING_BEAT2_SWALLOW_MS + OUTGOING_BEAT3_COLLAPSE_MS);

      outGenieTimersRef.current = tBeat2 ? [tBeat2, tLipPulse, tBeat3, tDone] : [tLipPulse, tBeat3, tDone];
    },
    [clearOutGenieTimers]
  );

  // Auto-hold "Sent" pill ~1.0s on 100% completion, then execute Calm 3-Beat Portal Swallow
  useEffect(() => {
    const b = state.activeOutgoingBatch;
    if (!b) {
      if (dismissedOutBatchId) setDismissedOutBatchId(null);
      if (outSwallowStartedForRef.current && !state.activeOutgoing) {
        outSwallowStartedForRef.current = null;
      }
      return;
    }
    if (b.status === 'sending') {
      if (dismissedOutBatchId === b.batchId) setDismissedOutBatchId(null);
      if (outSwallowStartedForRef.current === b.batchId) outSwallowStartedForRef.current = null;
      return;
    }
    if (
      b.status === 'complete' &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      !state.pendingPairRequest &&
      state.overlayMode === 'idle' &&
      dismissedOutBatchId !== b.batchId &&
      outSwallowStartedForRef.current !== b.batchId
    ) {
      outSwallowStartedForRef.current = b.batchId;
      const batchId = b.batchId;
      const holdTimer = window.setTimeout(() => {
        const latest = stateRef.current;
        const curBatch = latest.activeOutgoingBatch;
        if (
          !curBatch ||
          curBatch.batchId !== batchId ||
          latest.activeIncoming ||
          latest.activeIncomingBatch ||
          latest.overlayMode !== 'idle'
        ) {
          return;
        }
        const portalAlreadyOpen =
          !outgoingMinimized && curBatch.totalBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
        startOutgoing3BeatSwallow({
          id: batchId,
          kind: 'batch',
          skipBeat1: portalAlreadyOpen,
          buildSpec: () => buildOutgoingBatchCanvasSpec(curBatch, latest.isDarkTheme),
          getRect: () => outgoingBatchRef.current?.getBoundingClientRect() ?? null,
        });
      }, OUTGOING_SENT_HOLD_MS);
      return () => window.clearTimeout(holdTimer);
    }
    return undefined;
  }, [
    state.activeOutgoingBatch?.batchId,
    state.activeOutgoingBatch?.status,
    state.activeOutgoing?.transferId,
    state.activeIncoming?.transferId,
    state.activeIncomingBatch?.batchId,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.overlayMode,
    dismissedOutBatchId,
    startOutgoing3BeatSwallow,
    buildOutgoingBatchCanvasSpec,
  ]);

  useEffect(() => {
    const o = state.activeOutgoing;
    if (!o) {
      if (dismissedOutId) setDismissedOutId(null);
      return;
    }
    if (o.status === 'sending') {
      if (dismissedOutId === o.transferId) setDismissedOutId(null);
      if (outSwallowStartedForRef.current === o.transferId) outSwallowStartedForRef.current = null;
      return;
    }
    if (
      o.status === 'complete' &&
      !state.activeOutgoingBatch &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      !state.pendingPairRequest &&
      state.overlayMode === 'idle' &&
      dismissedOutId !== o.transferId &&
      outSwallowStartedForRef.current !== o.transferId
    ) {
      outSwallowStartedForRef.current = o.transferId;
      const transferId = o.transferId;
      const holdTimer = window.setTimeout(() => {
        const latest = stateRef.current;
        const curOut = latest.activeOutgoing;
        if (
          !curOut ||
          curOut.transferId !== transferId ||
          latest.activeOutgoingBatch ||
          latest.activeIncoming ||
          latest.activeIncomingBatch ||
          latest.overlayMode !== 'idle'
        ) {
          return;
        }
        const portalAlreadyOpen =
          !outgoingMinimized && curOut.sizeBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
        startOutgoing3BeatSwallow({
          id: transferId,
          kind: 'single',
          skipBeat1: portalAlreadyOpen,
          buildSpec: (rect) => buildOutgoingSingleCanvasSpec(curOut, latest.isDarkTheme, rect),
          getRect: () => outgoingRef.current?.getBoundingClientRect() ?? null,
        });
      }, OUTGOING_SENT_HOLD_MS);
      return () => window.clearTimeout(holdTimer);
    }
    return undefined;
  }, [
    state.activeOutgoing?.transferId,
    state.activeOutgoing?.status,
    state.activeOutgoingBatch?.batchId,
    state.activeIncoming?.transferId,
    state.activeIncomingBatch?.batchId,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.overlayMode,
    dismissedOutId,
    startOutgoing3BeatSwallow,
    buildOutgoingSingleCanvasSpec,
  ]);

  const triggerIncomingWarpDismiss = useCallback(() => {
    const targetId = state.activeIncomingBatch?.batchId || state.activeIncoming?.transferId;
    if (!targetId || state.incomingClosing) return;
    window.vela.beginIncomingClose(targetId);
  }, [state.activeIncomingBatch?.batchId, state.activeIncoming?.transferId, state.incomingClosing]);

  const triggerOutgoingSmoothDismiss = useCallback(
    (transferId: string) => {
      const latest = stateRef.current;
      const o = latest.activeOutgoing;
      if (!o || o.transferId !== transferId) {
        setDismissedOutId(transferId);
        return;
      }
      if (o.status === 'sending') {
        void window.vela.cancelOutgoingSingle(transferId);
      }
      startOutgoing3BeatSwallow({
        id: transferId,
        kind: 'single',
        buildSpec: (rect) => buildOutgoingSingleCanvasSpec(o, latest.isDarkTheme, rect),
        getRect: () => outgoingRef.current?.getBoundingClientRect() ?? null,
      });
    },
    [startOutgoing3BeatSwallow, buildOutgoingSingleCanvasSpec]
  );

  const triggerOutgoingBatchSwallowDismiss = useCallback(
    (batchId: string) => {
      const latest = stateRef.current;
      const b = latest.activeOutgoingBatch;
      if (!b || b.batchId !== batchId) {
        setDismissedOutBatchId(batchId);
        return;
      }
      if (b.status === 'sending') {
        void window.vela.cancelOutgoingBatch(batchId);
      }
      startOutgoing3BeatSwallow({
        id: batchId,
        kind: 'batch',
        buildSpec: () => buildOutgoingBatchCanvasSpec(b, latest.isDarkTheme),
        getRect: () => outgoingBatchRef.current?.getBoundingClientRect() ?? null,
      });
    },
    [startOutgoing3BeatSwallow, buildOutgoingBatchCanvasSpec]
  );

  // Global HTML5 OLE drag detection -> confirms real file/text drag & opens Celestial Portal!
  useEffect(() => {
    const hasFileOrTextDrag = (dt: DataTransfer | null): boolean => {
      if (!dt) return false;
      const types = Array.from(dt.types || []);
      return types.includes('Files') || types.includes('text/uri-list');
    };

    const onDragEnter = (e: DragEvent) => {
      if (!hasFileOrTextDrag(e.dataTransfer)) return;
      e.preventDefault();
      if (leaveTimerRef.current) {
        window.clearTimeout(leaveTimerRef.current);
        leaveTimerRef.current = null;
      }
      dragDepthRef.current += 1;
      const inside = e.clientY <= DROP_COMMIT_MAX_Y;
      setInDropZone(inside);
      if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
      setDraggingFiles(true);
      if (state.overlayMode !== 'portal') {
        window.vela.confirmFileDrag();
      }
    };

    const onDragOver = (e: DragEvent) => {
      if (!hasFileOrTextDrag(e.dataTransfer)) return;
      e.preventDefault();
      const inside = e.clientY <= DROP_COMMIT_MAX_Y;
      setInDropZone(inside);
      if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
      if (window.innerWidth > 0) {
        setPointerX(Math.max(0.22, Math.min(0.78, e.clientX / window.innerWidth)));
      }
      if (!draggingFiles) setDraggingFiles(true);
      if (state.overlayMode !== 'portal') {
        window.vela.confirmFileDrag();
      }
    };

    const onDragLeave = () => {
      dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
      if (dragDepthRef.current === 0) {
        if (leaveTimerRef.current) window.clearTimeout(leaveTimerRef.current);
        leaveTimerRef.current = window.setTimeout(() => {
          setDraggingFiles(false);
          setInDropZone(true);
          if (state.overlayMode === 'portal') {
            window.vela.closePortal();
          }
        }, 160);
      }
    };

    const onDrop = (e: DragEvent) => {
      e.preventDefault();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);
    };

    window.addEventListener('dragenter', onDragEnter);
    window.addEventListener('dragover', onDragOver);
    window.addEventListener('dragleave', onDragLeave);
    window.addEventListener('drop', onDrop);
    return () => {
      window.removeEventListener('dragenter', onDragEnter);
      window.removeEventListener('dragover', onDragOver);
      window.removeEventListener('dragleave', onDragLeave);
      window.removeEventListener('drop', onDrop);
      if (leaveTimerRef.current) window.clearTimeout(leaveTimerRef.current);
    };
  }, [state.overlayMode, draggingFiles]);

  const showTempStatus = useCallback((msg: string) => {
    setStatusMessage(msg);
    window.setTimeout(() => setStatusMessage(null), 2400);
  }, []);

  const schedulePortalCloseAfterIngest = useCallback(() => {
    if (portalCloseTimerRef.current) window.clearTimeout(portalCloseTimerRef.current);
    portalCloseTimerRef.current = window.setTimeout(() => {
      portalCloseTimerRef.current = null;
      window.vela.closePortal();
    }, PORTAL_CLOSE_AFTER_INGEST_MS);
  }, []);

  const handleDropIntoPortal = useCallback(
    async (e: React.DragEvent) => {
      e.preventDefault();
      e.stopPropagation();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);
      window.vela.notifyPortalDrop();

      // Tightened active commit zone: dropping below 210px cleanly cancels & closes portal
      if (e.clientY > DROP_COMMIT_MAX_Y) {
        window.vela.closePortal();
        return;
      }

      if (!activeTarget) {
        showTempStatus('Pair a nearby device first');
        window.setTimeout(() => window.vela.closePortal(), 1300);
        return;
      }

      const startX = e.clientX || Math.round(window.innerWidth * 0.5);
      const startY = Math.max(120, Math.min(360, e.clientY || 220));
      const files = Array.from(e.dataTransfer.files || []);
      const paths = window.vela.getFilePaths(files);

      if (paths.length > 0) {
        const first = files[0];
        const firstName = first?.name || paths[0].split(/[\\/]/).pop() || 'File';
        const isImg = Boolean(first && isImageFile(first));
        void startWebGLGenieIngestion({
          label: firstName,
          ext: extractUpperExt(firstName),
          count: paths.length,
          isImage: isImg,
          file: isImg ? first : undefined,
          startX,
          startY,
        });
        schedulePortalCloseAfterIngest();
        const res = await window.vela.sendFiles(activeTarget.deviceId, paths);
        if (!res.ok) showTempStatus(res.error || 'Transfer failed');
        return;
      }

      const droppedText = e.dataTransfer.getData('text/plain')?.trim();
      if (droppedText) {
        void startWebGLGenieIngestion({
          label: droppedText.slice(0, 28),
          ext: 'TXT',
          count: 1,
          isImage: false,
          startX,
          startY,
        });
        schedulePortalCloseAfterIngest();
        const res = await window.vela.sendClipboard(activeTarget.deviceId, droppedText);
        if (!res.ok) showTempStatus(res.error || 'Clipboard send failed');
        return;
      }

      showTempStatus('Drop a local file or text');
    },
    [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]
  );

  const handlePickFiles = useCallback(async () => {
    if (!activeTarget) return;
    const res = await window.vela.pickAndSendFiles(activeTarget.deviceId);
    if (res.ok) {
      void startWebGLGenieIngestion({
        label: `Sent to ${activeTarget.name}`,
        ext: 'FILE',
        count: 1,
        isImage: false,
        startX: Math.round(window.innerWidth * 0.5),
        startY: 230,
      });
      schedulePortalCloseAfterIngest();
    } else if (res.error && res.error !== 'Cancelled') {
      showTempStatus(res.error);
    }
  }, [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]);

  const handleClipboardSend = useCallback(async () => {
    if (!activeTarget) return;
    void startWebGLGenieIngestion({
      label: 'Clipboard',
      ext: 'CLIP',
      count: 1,
      isImage: false,
      startX: Math.round(window.innerWidth * 0.5),
      startY: 215,
    });
    schedulePortalCloseAfterIngest();
    const res = await window.vela.sendClipboard(activeTarget.deviceId);
    if (!res.ok) showTempStatus(res.error || 'Clipboard is empty');
  }, [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]);

  const handleCopyIncoming = async () => {
    const inc = state.activeIncoming;
    if (!inc) return;
    if (copiedTimerRef.current) {
      window.clearTimeout(copiedTimerRef.current);
      copiedTimerRef.current = null;
    }
    setCopiedId(inc.transferId);
    const ok = await window.vela.copyItem({
      kind: inc.kind,
      savedPath: inc.savedPath,
      text: inc.fullText || inc.textPreview,
    });
    if (ok) {
      copiedTimerRef.current = window.setTimeout(() => {
        copiedTimerRef.current = null;
        setCopiedId((cur) => (cur === inc.transferId ? null : cur));
      }, 1800);
    } else {
      setCopiedId((cur) => (cur === inc.transferId ? null : cur));
    }
  };

  const handleStartDragOut = (e: React.DragEvent) => {
    e.preventDefault();
    const savedPath = state.activeIncoming?.savedPath;
    if (!savedPath) return;
    runButtonOnce(`drag:${savedPath}`, () => window.vela.startDrag(savedPath));
  };

  const handlePointerDragOutDown = (e: React.PointerEvent) => {
    e.stopPropagation();
    if (e.button !== 0) return;
    const savedPath = state.activeIncoming?.savedPath;
    if (!savedPath) return;
    const startX = e.clientX;
    const startY = e.clientY;
    let started = false;
    const cleanup = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', cleanup);
      window.removeEventListener('pointercancel', cleanup);
    };
    const onMove = (ev: PointerEvent) => {
      if (started) return;
      if (Math.hypot(ev.clientX - startX, ev.clientY - startY) >= 4) {
        started = true;
        cleanup();
        runButtonOnce(`drag:${savedPath}`, () => window.vela.startDrag(savedPath));
      }
    };
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', cleanup);
    window.addEventListener('pointercancel', cleanup);
  };

  // Incoming card swipe-to-dismiss / live interactive deck swipe pointer handlers
  const onIncPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    const target = e.target as HTMLElement;
    if (target.closest('button, a, input, [draggable="true"]')) return;
    incPointerStart.current = { x: e.clientX, y: e.clientY };
    e.currentTarget.setPointerCapture(e.pointerId);
  };

  const onIncPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!incPointerStart.current) return;
    const dx = e.clientX - incPointerStart.current.x;
    const dy = e.clientY - incPointerStart.current.y;
    if (Math.abs(dx) > 6 || Math.abs(dy) > 6) {
      const batchReceiving = state.activeIncomingBatch?.status === 'receiving';
      setIncDrag((prev) => {
        let axis: DragAxis = prev.axis;
        if (axis === 'none') {
          axis = dy < -6 && Math.abs(dy) > Math.abs(dx) ? 'y' : 'x';
        }
        if (batchReceiving) {
          return axis === 'x'
            ? { x: dx, y: 0, axis: 'x', active: true }
            : { x: 0, y: Math.min(16, dy), axis: 'y', active: true };
        }
        return { x: dx, y: Math.min(24, dy), axis, active: true };
      });
    }
  };

  const onIncPointerUp = () => {
    if (!incPointerStart.current) return;
    incPointerStart.current = null;
    if (!incDrag.active) return;
    const batch = state.activeIncomingBatch;
    if (batch && batch.status === 'receiving') {
      const queue = batch.items.filter(
        (it) =>
          (it.status === 'receiving' || it.status === 'queued' || it.status === 'peeling') &&
          it.transferId !== flyingOutCard?.item.transferId
      );
      const activeItem = queue[0];
      if (incDrag.axis === 'x' && Math.abs(incDrag.x) > SKIP_SWIPE_THRESHOLD_PX && activeItem) {
        const startX = incDrag.x;
        const dir: 1 | -1 = startX >= 0 ? 1 : -1;
        const humanIdx = Math.min(
          batch.totalFiles,
          Math.max(1, batch.completedCount + (batch.skippedCount || 0) + 1)
        );
        // Zero blank frame / zero jump: detach flying front card while card #2 stays anchored at scale 1, y=0!
        if (flyoutTimerRef.current) window.clearTimeout(flyoutTimerRef.current);
        setFlyingOutCard({ item: activeItem, humanIndex: humanIdx, startX, dir, launched: false });
        setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
        requestAnimationFrame(() => {
          setFlyingOutCard((cur) =>
            cur && cur.item.transferId === activeItem.transferId ? { ...cur, launched: true } : cur
          );
        });
        flyoutTimerRef.current = window.setTimeout(() => {
          flyoutTimerRef.current = null;
          setFlyingOutCard(null);
        }, 210);
        void window.vela.skipIncomingBatchItem(batch.batchId, activeItem.transferId);
        return;
      }
      if (incDrag.axis === 'y' && incDrag.y < -MINIMIZE_SWIPE_UP_PX) {
        // Swipe UP on active receiving batch immediately minimizes into Celestial Perimeter Pill (never cancels!)
        setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
        setIncomingMinimized(true);
        return;
      }
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      return;
    }
    const singleReceiving = Boolean(
      !state.activeIncomingBatch &&
        state.activeIncoming &&
        state.activeIncoming.status === 'receiving'
    );
    if (singleReceiving && incDrag.y < -MINIMIZE_SWIPE_UP_PX) {
      // Swipe UP on active receiving single file immediately minimizes into Celestial Perimeter Pill (never cancels!)
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      setIncomingMinimized(true);
      return;
    }
    if (incDrag.y < -52 || Math.abs(incDrag.x) > 108) {
      triggerIncomingWarpDismiss();
    } else {
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
    }
  };

  const incoming = state.activeIncoming;
  const incomingBatch = state.activeIncomingBatch;
  const outgoing = state.activeOutgoing;
  const outgoingBatch = state.activeOutgoingBatch;
  const incomingPair =
    state.pendingPairRequest?.direction === 'incoming' ? state.pendingPairRequest : null;
  const incomingGuest = !incomingPair ? state.pendingGuestRequest : null;

  // Seamless Small-File Outgoing Portal Polish (<= 8 MB & not minimized):
  // Keep Celestial Portal dome continuously open from drop through "Sent" -> swallow -> single collapse!
  const keepSmallOutgoingPortalOpen = Boolean(
    !outgoingMinimized &&
      !incoming &&
      !incomingBatch &&
      !incomingPair &&
      !incomingGuest &&
      outSwallowPhase !== 'beat3-collapse' &&
      ((outgoingBatch &&
        outgoingBatch.totalBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES &&
        (outgoingBatch.status === 'sending' ||
          (outgoingBatch.status === 'complete' && dismissedOutBatchId !== outgoingBatch.batchId))) ||
        (outgoing &&
          !outgoingBatch &&
          outgoing.sizeBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES &&
          (outgoing.status === 'sending' ||
            (outgoing.status === 'complete' && dismissedOutId !== outgoing.transferId))))
  );

  const shaderMode =
    state.overlayMode === 'portal'
      ? 'portal'
      : swallowPhase === 'swallowing' ||
          outSwallowPhase === 'beat1-portal' ||
          outSwallowPhase === 'beat2-swallow'
        ? 'capsule'
        : isMinimized || swallowPhase === 'collapsing' || outSwallowPhase === 'beat3-collapse'
          ? 'idle'
          : keepSmallOutgoingPortalOpen ||
              state.overlayMode === 'capsule' ||
              incomingPair ||
              incomingGuest ||
              incomingBatch
            ? 'capsule'
            : 'idle';

  // Idle GPU release: omit WebGL2 canvas completely when overlay is idle & settled,
  // mount synchronously on first active frame, and keep alive 1400ms for smooth collapse exhale.
  const isOverlayShaderNeeded = Boolean(
    shaderMode !== 'idle' ||
      state.overlayMode !== 'idle' ||
      draggingFiles ||
      genieCard !== null ||
      ingestStage !== 'idle' ||
      swallowPhase !== 'idle' ||
      outSwallowPhase !== 'idle' ||
      state.incomingClosing ||
      incoming ||
      incomingBatch ||
      outgoing ||
      outgoingBatch ||
      incomingPair ||
      incomingGuest ||
      state.demoIngest
  );

  useEffect(() => {
    if (isOverlayShaderNeeded) {
      setShaderKeepAlive(true);
      return;
    }
    if (!shaderKeepAlive) return;
    const timer = window.setTimeout(() => setShaderKeepAlive(false), 1400);
    return () => window.clearTimeout(timer);
  }, [isOverlayShaderNeeded, shaderKeepAlive]);

  const shouldMountPortalShader = isOverlayShaderNeeded || shaderKeepAlive;

  const portalDimmedByCancelZone = state.overlayMode === 'portal' && draggingFiles && !inDropZone;

  const incUpRatio = incDrag.y < 0 ? Math.min(1, Math.abs(incDrag.y) / 145) : 0;
  const incSideRatio = Math.min(1, Math.abs(incDrag.x) / 230);
  const incCardStyle: React.CSSProperties =
    swallowPhase !== 'idle' || incPhase === 'genie-in'
      ? {}
      : incDrag.active
        ? {
            transform: `translate(${incDrag.x}px, ${incDrag.y}px) perspective(680px) rotateX(${incUpRatio * 18}deg) scaleX(${1 - incUpRatio * 0.34}) scaleY(${1 - incUpRatio * 0.16})`,
            opacity: Math.max(0.3, 1 - incUpRatio * 0.4 - incSideRatio * 0.42),
            transition: 'none',
          }
        : {};

  // Outer batch wrapper ONLY responds to upward swipe (never horizontal dragX or fade!)
  const batchWrapStyle: React.CSSProperties =
    swallowPhase !== 'idle' || incPhase === 'genie-in'
      ? {}
      : incDrag.active && incDrag.axis === 'y' && incDrag.y < 0
        ? {
            transform: `translate3d(0, ${incDrag.y}px, 0) perspective(680px) rotateX(${incUpRatio * 18}deg) scaleX(${1 - incUpRatio * 0.34}) scaleY(${1 - incUpRatio * 0.16})`,
            opacity: Math.max(0.32, 1 - incUpRatio * 0.38),
            transition: 'none',
          }
        : {};

  const incCardPhaseClass =
    swallowPhase !== 'idle' || state.incomingClosing
      ? 'is-genie-proxy is-closing'
      : incPhase === 'settled'
        ? 'is-settled is-revealed'
        : incPhase === 'genie-in'
          ? 'is-genie-proxy'
          : 'is-portal-hidden';

  const themeMode = state.isDarkTheme ? 'dark' : 'light';

  return (
    <div
      className={`overlay-root ${state.captureBackdrop ? 'is-capture-backdrop' : ''}`}
      data-theme={themeMode}
    >
      {/* Dynamic SVG concave arch clip-mask + shared starlight-cyan progress gradient */}
      <svg className="concave-arch-svg-defs" width="0" height="0" aria-hidden="true">
        <defs>
          <clipPath id="concave-arch-clip" clipPathUnits="objectBoundingBox">
            <path d={concaveArchClipPath} />
          </clipPath>
          <linearGradient id="island-ring-grad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#F5F7FA" />
            <stop offset="55%" stopColor="#E2E8F0" />
            <stop offset="100%" stopColor="#CBD5E1" />
          </linearGradient>
          <linearGradient id="perimeter-pill-grad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#F5F7FA" />
            <stop offset="55%" stopColor="#E2E8F0" />
            <stop offset="100%" stopColor="#CBD5E1" />
          </linearGradient>
        </defs>
      </svg>

      {shouldMountPortalShader && (
        <PortalShaderCanvas
          mode={shaderMode}
          pointerX={state.overlayMode === 'portal' ? pointerX : 0.5}
          pull={portalPull}
          ingestPulse={ingestPulse}
          genieCard={genieCard}
          className={`portal-shader-canvas ${portalDimmedByCancelZone ? 'is-cancel-retract' : ''}`}
        />
      )}

      {/* DIRECT-INTO-CELESTIAL-PORTAL DROP ZONE */}
      <div
        className={`celestial-drop-stage ${state.overlayMode === 'portal' ? 'is-open' : ''} ${
          draggingFiles && inDropZone ? 'is-dragging' : ''
        } ${portalDimmedByCancelZone ? 'is-cancel-zone' : ''}`}
        onDragEnter={(e) => {
          e.preventDefault();
          const inside = e.clientY <= DROP_COMMIT_MAX_Y;
          setInDropZone(inside);
          if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
          setDraggingFiles(true);
        }}
        onDragOver={(e) => {
          e.preventDefault();
          const inside = e.clientY <= DROP_COMMIT_MAX_Y;
          setInDropZone(inside);
          if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
          setDraggingFiles(true);
        }}
        onDrop={(e) => void handleDropIntoPortal(e)}
        onClick={(e) => {
          if (e.target === e.currentTarget && !draggingFiles) {
            window.vela.closePortal();
          }
        }}
      >
        <div
          className={`celestial-whisper-stack ${
            ingestStage !== 'idle' || genieCard ? 'is-ingesting' : ''
          }`}
        >
          <div
            className={`celestial-whisper-pill celestial-island ${
              draggingFiles && inDropZone ? 'is-armed' : ''
            } ${portalDimmedByCancelZone ? 'is-cancel-zone' : ''} ${
              !activeTarget ? 'is-unpaired' : ''
            }`}
            onClick={() => void handlePickFiles()}
            title={activeTarget ? `Click to pick files for ${activeTarget.name}` : undefined}
          >
            <span
              className={`celestial-whisper-dot ${
                portalDimmedByCancelZone
                  ? 'is-offline'
                  : activeTarget?.online
                    ? 'is-online'
                    : 'is-offline'
              }`}
            />
            <span className="celestial-whisper-text">
              {statusMessage
                ? statusMessage
                : !activeTarget
                  ? 'No paired device nearby'
                  : portalDimmedByCancelZone
                    ? 'Release to cancel'
                    : draggingFiles
                      ? `Release to send · ${activeTarget.name}`
                      : state.proximityLockedDeviceId === activeTarget.deviceId
                        ? `Drop to send · ${activeTarget.name} · Nearby`
                        : `Drop to send · ${activeTarget.name}`}
            </span>

            {activeTarget && (
              <button
                type="button"
                className="celestial-mini-icon-btn"
                title={`Send clipboard to ${activeTarget.name}`}
                onPointerDown={(e) => e.stopPropagation()}
                onClick={(e) => {
                  e.stopPropagation();
                  void handleClipboardSend();
                }}
              >
                <Clipboard size={12} />
              </button>
            )}

            <button
              type="button"
              className="celestial-mini-icon-btn"
              title="Close (Esc)"
              onPointerDown={(e) => e.stopPropagation()}
              onClick={(e) => {
                e.stopPropagation();
                window.vela.closePortal();
              }}
            >
              <X size={12} />
            </button>
          </div>

          {onlinePairedTargets.length > 1 && (
            <div className="celestial-peer-switcher">
              {onlinePairedTargets.map((dev) => {
                const isSelected = activeTarget?.deviceId === dev.deviceId;
                return (
                  <button
                    key={dev.deviceId}
                    type="button"
                    className={`celestial-peer-chip celestial-island ${isSelected ? 'is-active' : ''}`}
                    onPointerDown={(e) => e.stopPropagation()}
                    onDragEnter={(e) => {
                      e.preventDefault();
                      void window.vela.setActiveTarget(dev.deviceId);
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      void window.vela.setActiveTarget(dev.deviceId);
                    }}
                  >
                    <span className={`celestial-peer-dot ${isSelected ? 'is-active' : ''}`} />
                    <DeviceIcon kind={dev.kind} size={12} />
                    <span>{dev.name}</span>
                  </button>
                );
              })}
            </div>
          )}
        </div>
      </div>

      {/* INCOMING PAIR REQUEST FLOATING CELESTIAL ISLAND (1-TAP AIRDROP/HMOS) */}
      {incomingPair && (() => {
        const pairDigits = incomingPair.code.replace(/\D/g, '');
        const quietCode =
          pairDigits.length === 6
            ? `${pairDigits.slice(0, 3)} ${pairDigits.slice(3)}`
            : incomingPair.code.replace(/-/g, ' ');
        const pairRoute = incomingPair.peerLanIp
          ? 'LAN'
          : incomingPair.peerTailscaleIp
            ? 'Tailscale'
            : 'Nearby';
        return (
          <div
            ref={pairCardRef}
            className="hmos-pair-card celestial-island is-open"
            onAnimationEnd={() => reportInteractiveRects()}
          >
            <div className="hmos-pair-top">
              <div className="hmos-pair-badge">
                <Link2 size={15} />
              </div>
              <div className="hmos-pair-copy">
                <div className="hmos-pair-title">{incomingPair.peerName} wants to pair</div>
                <div className="hmos-pair-sub">
                  {pairRoute} · {quietCode}
                </div>
              </div>
            </div>

            <div className="hmos-pair-actions">
              <button
                type="button"
                className="island-pearl-btn"
                onMouseDown={(e) => {
                  e.stopPropagation();
                }}
                onPointerDown={(e) => {
                  e.stopPropagation();
                  if (e.button === 0 && pairRespondedRef.current !== incomingPair.requestId) {
                    pairRespondedRef.current = incomingPair.requestId;
                    void window.vela.respondPair(incomingPair.requestId, true);
                  }
                }}
                onClick={(e) => {
                  e.stopPropagation();
                  if (pairRespondedRef.current !== incomingPair.requestId) {
                    pairRespondedRef.current = incomingPair.requestId;
                    void window.vela.respondPair(incomingPair.requestId, true);
                  }
                }}
              >
                <Check size={13} />
                <span>Accept</span>
              </button>
              <button
                type="button"
                className="island-quiet-btn"
                onMouseDown={(e) => {
                  e.stopPropagation();
                }}
                onPointerDown={(e) => {
                  e.stopPropagation();
                  if (e.button === 0 && pairRespondedRef.current !== incomingPair.requestId) {
                    pairRespondedRef.current = incomingPair.requestId;
                    void window.vela.respondPair(incomingPair.requestId, false);
                  }
                }}
                onClick={(e) => {
                  e.stopPropagation();
                  if (pairRespondedRef.current !== incomingPair.requestId) {
                    pairRespondedRef.current = incomingPair.requestId;
                    void window.vela.respondPair(incomingPair.requestId, false);
                  }
                }}
              >
                <X size={13} />
                <span>Decline</span>
              </button>
            </div>
          </div>
        );
      })()}

      {/* INCOMING GUEST SHARE (EVERYONE 10m) APPROVAL CARD */}
      {incomingGuest && (
        <div
          ref={pairCardRef}
          className="hmos-pair-card celestial-island is-open"
          onAnimationEnd={() => reportInteractiveRects()}
        >
          <div className="hmos-pair-top">
            <div className="hmos-pair-badge">
              <Radio size={15} />
            </div>
            <div className="hmos-pair-copy">
              <div className="hmos-pair-title">{incomingGuest.fromName} wants to send (Guest)</div>
              <div className="hmos-pair-sub">
                {incomingGuest.fileName} · {formatBytes(incomingGuest.fileSize)}
              </div>
            </div>
          </div>

          <div className="hmos-pair-actions">
            <button
              type="button"
              className="island-pearl-btn"
              onMouseDown={(e) => {
                e.stopPropagation();
              }}
              onPointerDown={(e) => {
                e.stopPropagation();
                if (e.button === 0 && guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, true);
                }
              }}
              onClick={(e) => {
                e.stopPropagation();
                if (guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, true);
                }
              }}
            >
              <Check size={13} />
              <span>Accept</span>
            </button>
            <button
              type="button"
              className="island-quiet-btn"
              onMouseDown={(e) => {
                e.stopPropagation();
              }}
              onPointerDown={(e) => {
                e.stopPropagation();
                if (e.button === 0 && guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, false);
                }
              }}
              onClick={(e) => {
                e.stopPropagation();
                if (guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, false);
                }
              }}
            >
              <X size={13} />
              <span>Decline</span>
            </button>
          </div>
        </div>
      )}

      {/* v12 CELESTIAL PERIMETER PILL (LEFT-OF-CENTER 26px MINIMIZED RECEIVING PILL, PORTAL CLOSED) */}
      {isMinimized &&
        !incomingPair &&
        (() => {
          if (incomingBatch && incomingBatch.status === 'receiving') {
            const queue = incomingBatch.items.filter(
              (it) => it.status === 'peeling' || it.status === 'receiving' || it.status === 'queued'
            );
            const activeItem =
              queue[0] ?? incomingBatch.items[incomingBatch.currentIndex] ?? incomingBatch.items[0];
            const activeHumanIndex = Math.min(
              incomingBatch.totalFiles,
              Math.max(1, incomingBatch.completedCount + (incomingBatch.skippedCount || 0) + 1)
            );
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={incomingBatch.pct}
                label={`${activeHumanIndex}/${incomingBatch.totalFiles} · ${incomingBatch.pct}%`}
                thumbBase64={activeItem?.thumbBase64}
                isImage={activeItem?.kind === 'image'}
                onExpand={handleExpandFromPerimeterPill}
              />
            );
          }
          if (incoming && incoming.status === 'receiving') {
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={incoming.pct}
                label={`${incoming.pct}%`}
                thumbBase64={incoming.thumbBase64}
                isImage={incoming.kind === 'image'}
                onExpand={handleExpandFromPerimeterPill}
              />
            );
          }
          return null;
        })()}

      {/* v12.1 CELESTIAL PERIMETER PILL FOR ACTIVE OUTGOING TRANSFERS */}
      {isOutgoingMinimized &&
        !isMinimized &&
        !incomingPair &&
        (() => {
          if (outgoingBatch && outgoingBatch.status === 'sending') {
            const activeIdx = Math.min(outgoingBatch.totalFiles, outgoingBatch.currentIndex + 1);
            const label =
              outgoingBatch.totalFiles > 1
                ? `${activeIdx}/${outgoingBatch.totalFiles} · ${outgoingBatch.pct}%`
                : `${outgoingBatch.pct}%`;
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={outgoingBatch.pct}
                label={label}
                isImage={false}
                isOutgoing
                onExpand={handleExpandOutgoingFromPerimeterPill}
              />
            );
          }
          if (outgoing && outgoing.status === 'sending') {
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={outgoing.pct}
                label={`${outgoing.pct}%`}
                isImage={false}
                isOutgoing
                onExpand={handleExpandOutgoingFromPerimeterPill}
              />
            );
          }
          return null;
        })()}

      {/* v9 CELESTIAL LIQUID ISLAND — RECEIVING BATCH & SUMMARY */}
      {incomingBatch && !incomingPair && !isMinimized && (
        <div
          className={`hmos-incoming-clip-stage ${
            incPhase === 'settled' && swallowPhase === 'idle' ? 'is-settled' : ''
          }`}
        >
          {incomingBatch.status === 'receiving' ? (
            (() => {
              const queue = incomingBatch.items.filter(
                (it) =>
                  (it.status === 'peeling' || it.status === 'receiving' || it.status === 'queued') &&
                  it.transferId !== flyingOutCard?.item.transferId
              );
              const activeItem =
                queue[0] ?? incomingBatch.items[incomingBatch.currentIndex] ?? incomingBatch.items[0];
              const secondItem = queue.length >= 2 ? queue[1] : null;
              const remainingFiles = queue.length;
              const isPeeling = activeItem?.status === 'peeling';
              const activeHumanIndex = Math.min(
                incomingBatch.totalFiles,
                Math.max(1, incomingBatch.completedCount + (incomingBatch.skippedCount || 0) + 1)
              );

              // Live interactive deck swipe: ONLY slot 0 moves horizontally; slot 1 & 2 stay anchored at x=0 and advance live!
              const effectiveSwipeX =
                incDrag.active && incDrag.axis === 'x' ? incDrag.x : (state.demoSwipeX ?? 0);
              const isSwipingHoriz = Math.abs(effectiveSwipeX) > 0.5;
              const swipeProgress = Math.min(1, Math.abs(effectiveSwipeX) / SKIP_SWIPE_THRESHOLD_PX);
              const deckAdvance = isPeeling ? 1 : swipeProgress;

              const slot1Scale = 0.94 + 0.06 * deckAdvance;
              const slot1Y = 4 * (1 - deckAdvance);
              const slot1Opacity = 0.65 + 0.35 * deckAdvance;

              const slot2Scale = 0.88 + 0.06 * deckAdvance;
              const slot2Y = 8 - 4 * deckAdvance;
              const slot2Opacity = 0.40 + 0.25 * deckAdvance;

              const frontTiltDeg = (effectiveSwipeX / 300) * 4;
              const frontOpacity = isSwipingHoriz
                ? Math.max(0.22, 1 - Math.max(0, Math.abs(effectiveSwipeX) - 64) / 220)
                : 1;
              const frontStyle: React.CSSProperties = isSwipingHoriz
                ? {
                    transform: `translate3d(${effectiveSwipeX.toFixed(1)}px, 0, 0) rotate(${frontTiltDeg.toFixed(3)}deg)`,
                    opacity: frontOpacity,
                    transition: 'none',
                  }
                : {};

              return (
                <div
                  key={incomingBatch.batchId}
                  ref={batchDeckRef}
                  style={batchWrapStyle}
                  className={`island-batch-wrap ${incCardPhaseClass}`}
                  onPointerDown={onIncPointerDown}
                  onPointerMove={onIncPointerMove}
                  onPointerUp={onIncPointerUp}
                  onPointerCancel={onIncPointerUp}
                >
                  {/* Slot 2: deepest depth sliver anchored at x=0, advancing 0.88->0.94, 8px->4px, 0.40->0.65 */}
                  {remainingFiles >= 3 && (
                    <div
                      className="island-depth-sliver is-slot-2"
                      style={{
                        transform: `translate3d(0, ${slot2Y.toFixed(2)}px, 0) scale(${slot2Scale.toFixed(4)})`,
                        opacity: slot2Opacity,
                        transition: isSwipingHoriz ? 'none' : undefined,
                      }}
                      aria-hidden="true"
                    />
                  )}

                  {/* Slot 1: real back card #2 anchored at x=0, advancing LIVE 0.94->1.0, 4px->0px, 0.65->1.0 */}
                  {secondItem && (
                    <div
                      className="island-depth-card celestial-island"
                      style={{
                        transform: `translate3d(0, ${slot1Y.toFixed(2)}px, 0) scale(${slot1Scale.toFixed(4)})`,
                        opacity: slot1Opacity,
                        transition: isSwipingHoriz ? 'none' : undefined,
                      }}
                      aria-hidden="true"
                    >
                      <div className="island-thumb-ring-wrap">
                        <SquircleProgressRing pct={secondItem.pct || 4} />
                        <div className="island-squircle-thumb">
                          {secondItem.thumbBase64 ? (
                            <img
                              src={thumbSrcFromBase64(secondItem.thumbBase64)}
                              alt=""
                              className="hmos-incoming-thumb"
                            />
                          ) : secondItem.kind === 'image' ? (
                            <ImageIcon size={17} strokeWidth={1.8} />
                          ) : (
                            <FileText size={17} strokeWidth={1.8} />
                          )}
                        </div>
                      </div>
                      <div className="island-copy">
                        <div className="island-title">{secondItem.filename}</div>
                        <div className="island-meta">
                          {Math.min(incomingBatch.totalFiles, activeHumanIndex + 1)} /{' '}
                          {incomingBatch.totalFiles} · Up next
                        </div>
                      </div>
                      <div className="island-right-actions">
                        <span className="island-circle-btn is-skip">
                          <X size={12} />
                        </span>
                        {remainingFiles > 2 && (
                          <span className="island-stop-btn">
                            <span>Stop</span>
                          </span>
                        )}
                      </div>
                    </div>
                  )}

                  {/* Slot 0: active front sculpted capsule (ONLY slot 0 moves horizontally & tilts) */}
                  <div
                    key={activeItem?.transferId || incomingBatch.batchId}
                    style={frontStyle}
                    className={`island-capsule celestial-island ${isPeeling ? 'is-peeling' : ''} ${isSwipingHoriz ? 'is-swiping-front' : ''}`}
                  >
                    <div className="island-thumb-ring-wrap">
                      <SquircleProgressRing pct={isPeeling ? 100 : activeItem?.pct ?? incomingBatch.pct} />
                      <div className="island-squircle-thumb">
                        {isPeeling ? (
                          <Check size={17} strokeWidth={2.5} className="island-peel-check-glyph" />
                        ) : activeItem?.thumbBase64 ? (
                          <img
                            src={thumbSrcFromBase64(activeItem.thumbBase64)}
                            alt={activeItem.filename}
                            className="hmos-incoming-thumb"
                          />
                        ) : activeItem?.kind === 'image' ? (
                          <ImageIcon size={17} strokeWidth={1.8} />
                        ) : (
                          <FileText size={17} strokeWidth={1.8} />
                        )}
                      </div>
                    </div>

                    <div className="island-copy">
                      <div className="island-title" title={activeItem?.filename}>
                        {activeItem?.filename || 'Receiving files…'}
                      </div>
                      <div className="island-meta">
                        {activeHumanIndex} / {incomingBatch.totalFiles} · {incomingBatch.pct}%
                        {incomingBatch.speedMBps > 0
                          ? ` · ${incomingBatch.speedMBps.toFixed(1)} MB/s`
                          : ''}
                      </div>
                    </div>

                    <div className="island-right-actions">
                      <button
                        type="button"
                        className="island-circle-btn is-skip"
                        title={remainingFiles > 1 ? 'Skip this file' : 'Cancel transfer'}
                        onMouseDown={(e) => e.stopPropagation()}
                        onPointerDown={(e) => {
                          e.stopPropagation();
                          if (e.button !== 0) return;
                          runButtonOnce(
                            `batch-skip:${incomingBatch.batchId}:${activeItem?.transferId || 'all'}`,
                            () => {
                              if (remainingFiles > 1 && activeItem) {
                                void window.vela.skipIncomingBatchItem(
                                  incomingBatch.batchId,
                                  activeItem.transferId
                                );
                              } else {
                                void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                              }
                            }
                          );
                        }}
                        onClick={(e) => {
                          e.stopPropagation();
                          runButtonOnce(
                            `batch-skip:${incomingBatch.batchId}:${activeItem?.transferId || 'all'}`,
                            () => {
                              if (remainingFiles > 1 && activeItem) {
                                void window.vela.skipIncomingBatchItem(
                                  incomingBatch.batchId,
                                  activeItem.transferId
                                );
                              } else {
                                void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                              }
                            }
                          );
                        }}
                      >
                        <X size={12} />
                      </button>

                      {remainingFiles > 1 && (
                        <button
                          type="button"
                          className="island-stop-btn"
                          title="Stop entire batch"
                          onMouseDown={(e) => e.stopPropagation()}
                          onPointerDown={(e) => {
                            e.stopPropagation();
                            if (e.button !== 0) return;
                            runButtonOnce(`batch-stop:${incomingBatch.batchId}`, () => {
                              void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                            });
                          }}
                          onClick={(e) => {
                            e.stopPropagation();
                            runButtonOnce(`batch-stop:${incomingBatch.batchId}`, () => {
                              void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                            });
                          }}
                        >
                          <span>Stop</span>
                        </button>
                      )}
                    </div>

                    {/* 2px Recessed Edge-to-Edge Luminous Starlight Filament (Total Batch %) */}
                    <div className="island-filament-track" aria-hidden="true">
                      <div
                        className="island-filament-fill"
                        style={{ width: `${Math.max(4, incomingBatch.pct)}%` }}
                      />
                    </div>
                  </div>

                  {/* Detached flyout overlay finishing sideways exit while promoted card #2 sits at scale 1, y=0 */}
                  {flyingOutCard && (
                    <div
                      className="island-capsule island-capsule-flyout celestial-island"
                      style={{
                        transform: flyingOutCard.launched
                          ? `translate3d(${flyingOutCard.dir * 260}px, 0, 0) rotate(${flyingOutCard.dir * 4.5}deg)`
                          : `translate3d(${flyingOutCard.startX}px, 0, 0) rotate(${((flyingOutCard.startX / 300) * 4).toFixed(3)}deg)`,
                        opacity: flyingOutCard.launched
                          ? 0
                          : Math.max(0.24, 1 - Math.abs(flyingOutCard.startX) / 220),
                      }}
                      aria-hidden="true"
                    >
                      <div className="island-thumb-ring-wrap">
                        <SquircleProgressRing pct={flyingOutCard.item.pct} />
                        <div className="island-squircle-thumb">
                          {flyingOutCard.item.thumbBase64 ? (
                            <img
                              src={thumbSrcFromBase64(flyingOutCard.item.thumbBase64)}
                              alt=""
                              className="hmos-incoming-thumb"
                            />
                          ) : flyingOutCard.item.kind === 'image' ? (
                            <ImageIcon size={17} strokeWidth={1.8} />
                          ) : (
                            <FileText size={17} strokeWidth={1.8} />
                          )}
                        </div>
                      </div>
                      <div className="island-copy">
                        <div className="island-title">{flyingOutCard.item.filename}</div>
                        <div className="island-meta">
                          {flyingOutCard.humanIndex} / {incomingBatch.totalFiles} · Skipping…
                        </div>
                      </div>
                    </div>
                  )}
                </div>
              );
            })()
          ) : (
            (() => {
              const previewThumbs = incomingBatch.items
                .filter((it) => Boolean(it.thumbBase64))
                .slice(0, 2);

              return (
                /* Batch Completed Summary Island (~330x62px, Pearl-Glass Open pill, swipe + auto-hide filament) */
                <div
                  key={`${incomingBatch.batchId}-summary`}
                  ref={batchDeckRef}
                  style={incCardStyle}
                  className={`hmos-incoming-card island-capsule island-summary-capsule celestial-island ${incCardPhaseClass}`}
                  onPointerDown={onIncPointerDown}
                  onPointerMove={onIncPointerMove}
                  onPointerUp={onIncPointerUp}
                  onPointerCancel={onIncPointerUp}
                >
                  {previewThumbs.length > 0 ? (
                    <div className="island-layered-thumbs" aria-hidden="true">
                      {previewThumbs.length > 1 && (
                        <div className="island-layered-back">
                          <img
                            src={thumbSrcFromBase64(previewThumbs[1].thumbBase64!)}
                            alt=""
                            className="hmos-incoming-thumb"
                          />
                        </div>
                      )}
                      <div className="island-squircle-thumb island-layered-front">
                        <img
                          src={thumbSrcFromBase64(previewThumbs[0].thumbBase64!)}
                          alt=""
                          className="hmos-incoming-thumb"
                        />
                      </div>
                    </div>
                  ) : (
                    <div className="island-squircle-thumb island-pearl-check-tile">
                      <Check size={17} strokeWidth={2.4} />
                    </div>
                  )}

                  <div className="island-copy">
                    <div className="island-title">
                      {incomingBatch.status === 'cancelled'
                        ? `${incomingBatch.completedCount} saved · cancelled`
                        : `${incomingBatch.completedCount} files saved`}
                    </div>
                    <div className="island-meta">
                      {incomingBatch.fromName} · {formatBytes(incomingBatch.receivedBytes)}
                    </div>
                  </div>

                  <button
                    type="button"
                    className="island-pearl-btn"
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(`batch-open:${incomingBatch.batchId}`, () => {
                        void window.vela.openPath(incomingBatch.saveDir);
                        triggerIncomingWarpDismiss();
                      });
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(`batch-open:${incomingBatch.batchId}`, () => {
                        void window.vela.openPath(incomingBatch.saveDir);
                        triggerIncomingWarpDismiss();
                      });
                    }}
                  >
                    <span>Open</span>
                  </button>

                  {!state.incomingClosing && (
                    <div
                      key={`batch-bar-${incomingBatch.batchId}-${incomingBatch.status}`}
                      className="hmos-autohide-line"
                      style={{
                        animationDuration: `${state.incomingAutoDismissMs || 4500}ms`,
                        animationPlayState:
                          state.cursorOverCard || incDrag.active || incPhase !== 'settled'
                            ? 'paused'
                            : 'running',
                      }}
                    />
                  )}
                </div>
              );
            })()
          )}
        </div>
      )}

      {/* v9 CELESTIAL LIQUID ISLAND — SINGLE-FILE COMPLETED / RECEIVING (340x66px, v7 4-beat Genie Unfurl) */}
      {incoming && !incomingBatch && !incomingPair && !isMinimized && (
        <div
          className={`hmos-incoming-clip-stage ${
            incPhase === 'settled' && swallowPhase === 'idle' ? 'is-settled' : ''
          }`}
        >
          <div
            key={incoming.transferId}
            ref={capsuleRef}
            style={incCardStyle}
            className={`hmos-incoming-card island-capsule island-single-capsule celestial-island ${incCardPhaseClass}`}
            onTransitionEnd={() => reportInteractiveRects()}
            onPointerDown={onIncPointerDown}
            onPointerMove={onIncPointerMove}
            onPointerUp={onIncPointerUp}
            onPointerCancel={onIncPointerUp}
          >
            {/* Stage 3a luminous compact birth-core preview + celestial sheen */}
            <div className="hmos-emerge-sheen" aria-hidden="true" />
            <div className="hmos-emerge-core" aria-hidden="true">
              {incoming.thumbBase64 ? (
                <img
                  src={thumbSrcFromBase64(incoming.thumbBase64)}
                  alt=""
                  className="hmos-emerge-core-thumb"
                />
              ) : incoming.kind === 'clipboard' ? (
                <Clipboard size={22} />
              ) : incoming.kind === 'image' ? (
                <ImageIcon size={22} />
              ) : (
                <FileText size={22} />
              )}
            </div>

            <div className="hmos-incoming-thumb-wrap island-thumb-ring-wrap">
              {incoming.status === 'receiving' && <SquircleProgressRing pct={incoming.pct} />}
              <div
                className={`island-squircle-thumb ${incoming.savedPath ? 'is-draggable' : ''}`}
                draggable={Boolean(incoming.savedPath && incoming.status === 'complete')}
                onMouseDown={(e) => e.stopPropagation()}
                onPointerDown={
                  incoming.savedPath && incoming.status === 'complete'
                    ? handlePointerDragOutDown
                    : (e) => e.stopPropagation()
                }
                onDragStart={handleStartDragOut}
                title={incoming.savedPath ? 'Drag directly into another app' : incoming.filename}
              >
                {incoming.thumbBase64 ? (
                  <img
                    src={thumbSrcFromBase64(incoming.thumbBase64)}
                    alt={incoming.filename}
                    className="hmos-incoming-thumb"
                  />
                ) : incoming.kind === 'clipboard' ? (
                  <Clipboard size={17} strokeWidth={1.8} />
                ) : incoming.kind === 'image' ? (
                  <ImageIcon size={17} strokeWidth={1.8} />
                ) : (
                  <FileText size={17} strokeWidth={1.8} />
                )}
              </div>
            </div>

            {(() => {
              const handoffUrl =
                incoming.kind === 'clipboard'
                  ? extractSingleHandoffUrl(incoming.fullText || incoming.textPreview || '')
                  : null;
              const handoffHost = handoffUrl
                ? (() => {
                    try {
                      return new URL(handoffUrl).hostname.replace(/^www\./, '');
                    } catch {
                      return null;
                    }
                  })()
                : null;
              return (
                <>
                  <div className="hmos-incoming-copy island-copy">
                    <div className="island-title" title={handoffUrl || incoming.filename}>
                      {handoffHost
                        ? handoffHost
                        : incoming.kind === 'clipboard' && incoming.textPreview
                          ? incoming.textPreview
                          : incoming.filename}
                    </div>
                    <div
                      className={`island-meta ${
                        incoming.status === 'error'
                          ? 'is-error'
                          : copiedId === incoming.transferId
                            ? 'is-copied'
                            : ''
                      }`}
                    >
                      {incoming.status === 'receiving'
                        ? `Receiving · ${incoming.pct}%`
                        : incoming.status === 'error'
                          ? incoming.error || 'Transfer failed'
                          : copiedId === incoming.transferId
                            ? 'Copied · Ctrl+V'
                            : handoffUrl
                              ? 'Link ready · Ctrl+V'
                              : incoming.kind === 'clipboard'
                                ? 'Copied · Ctrl+V'
                                : formatBytes(incoming.sizeBytes)}
                    </div>
                  </div>
                </>
              );
            })()}

            <div className="hmos-incoming-actions island-inline-actions">
              {incoming.status === 'complete' ? (
                <>
                  {(() => {
                    const handoffUrl =
                      incoming.kind === 'clipboard'
                        ? extractSingleHandoffUrl(incoming.fullText || incoming.textPreview || '')
                        : null;
                    if (handoffUrl) {
                      return (
                        <button
                          type="button"
                          className="island-pearl-btn"
                          onMouseDown={(e) => e.stopPropagation()}
                          onPointerDown={(e) => {
                            e.stopPropagation();
                            if (e.button !== 0) return;
                            runButtonOnce(`openlink:${incoming.transferId}`, () => {
                              void window.vela.openExternalUrl(handoffUrl);
                              triggerIncomingWarpDismiss();
                            });
                          }}
                          onClick={(e) => {
                            e.stopPropagation();
                            runButtonOnce(`openlink:${incoming.transferId}`, () => {
                              void window.vela.openExternalUrl(handoffUrl);
                              triggerIncomingWarpDismiss();
                            });
                          }}
                        >
                          <ExternalLink size={12} />
                          <span>Open Link</span>
                        </button>
                      );
                    }
                    if (!incoming.savedPath) return null;
                    const targetPath = incoming.savedPath;
                    return (
                      <button
                        type="button"
                        className="island-pearl-btn"
                        onMouseDown={(e) => e.stopPropagation()}
                        onPointerDown={(e) => {
                          e.stopPropagation();
                          if (e.button !== 0) return;
                          runButtonOnce(`open:${incoming.transferId}`, () => {
                            void window.vela.openPath(targetPath);
                            triggerIncomingWarpDismiss();
                          });
                        }}
                        onClick={(e) => {
                          e.stopPropagation();
                          runButtonOnce(`open:${incoming.transferId}`, () => {
                            void window.vela.openPath(targetPath);
                            triggerIncomingWarpDismiss();
                          });
                        }}
                      >
                        <span>Open</span>
                      </button>
                    );
                  })()}

                  <button
                    type="button"
                    className={`island-circle-btn ${copiedId === incoming.transferId ? 'is-copied' : ''}`}
                    title={
                      copiedId === incoming.transferId
                        ? 'Copied'
                        : incoming.kind === 'clipboard'
                          ? 'Copy Text'
                          : 'Copy File'
                    }
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(`copy:${incoming.transferId}`, () => {
                        void handleCopyIncoming();
                      });
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(`copy:${incoming.transferId}`, () => {
                        void handleCopyIncoming();
                      });
                    }}
                  >
                    {copiedId === incoming.transferId ? (
                      <Check size={14} strokeWidth={2.5} />
                    ) : (
                      <Copy size={13} />
                    )}
                  </button>

                  {incoming.savedPath && (
                    <button
                      type="button"
                      className="island-circle-btn"
                      title="Show in Folder"
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={(e) => {
                        e.stopPropagation();
                        if (e.button !== 0 || !incoming.savedPath) return;
                        const targetPath = incoming.savedPath;
                        runButtonOnce(`reveal:${incoming.transferId}`, () => {
                          void window.vela.revealInFolder(targetPath);
                          triggerIncomingWarpDismiss();
                        });
                      }}
                      onClick={(e) => {
                        e.stopPropagation();
                        if (!incoming.savedPath) return;
                        const targetPath = incoming.savedPath;
                        runButtonOnce(`reveal:${incoming.transferId}`, () => {
                          void window.vela.revealInFolder(targetPath);
                          triggerIncomingWarpDismiss();
                        });
                      }}
                    >
                      <FolderOpen size={13} />
                    </button>
                  )}

                  {incoming.savedPath && (
                    <div
                      className="island-circle-btn is-draggable"
                      draggable
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={handlePointerDragOutDown}
                      onDragStart={handleStartDragOut}
                      title="Drag into any app"
                    >
                      <GripHorizontal size={13} />
                    </div>
                  )}
                </>
              ) : (
                <button
                  type="button"
                  className="island-circle-btn"
                  title={incoming.status === 'receiving' ? 'Cancel transfer' : 'Dismiss'}
                  onMouseDown={(e) => e.stopPropagation()}
                  onPointerDown={(e) => {
                    e.stopPropagation();
                    if (e.button !== 0) return;
                    runButtonOnce(`cancel-inc:${incoming.transferId}`, () => {
                      if (incoming.status === 'receiving') {
                        void window.vela.cancelIncomingSingle(incoming.transferId);
                      } else {
                        triggerIncomingWarpDismiss();
                      }
                    });
                  }}
                  onClick={(e) => {
                    e.stopPropagation();
                    runButtonOnce(`cancel-inc:${incoming.transferId}`, () => {
                      if (incoming.status === 'receiving') {
                        void window.vela.cancelIncomingSingle(incoming.transferId);
                      } else {
                        triggerIncomingWarpDismiss();
                      }
                    });
                  }}
                >
                  <X size={13} />
                </button>
              )}
            </div>

            {incoming.status === 'receiving' && (
              <div className="island-filament-track" aria-hidden="true">
                <div
                  className="island-filament-fill"
                  style={{ width: `${Math.max(4, incoming.pct)}%` }}
                />
              </div>
            )}

            {/* Authoritative auto-hide 2px starlight filament (pauses via main-process cursorOverCard) */}
            {(incoming.status === 'complete' || incoming.status === 'error') &&
              !state.incomingClosing && (
                <div
                  key={`bar-${incoming.transferId}-${incoming.status}`}
                  className="hmos-autohide-line"
                  style={{
                    animationDuration: `${state.incomingAutoDismissMs || 4000}ms`,
                    animationPlayState:
                      state.cursorOverCard || incDrag.active || incPhase !== 'settled'
                        ? 'paused'
                        : 'running',
                  }}
                />
              )}
          </div>
        </div>
      )}

      {/* v11 OUTGOING DYNAMIC ISLAND (CALM 3-BEAT COMPLETION PORTAL SWALLOW + 2-WAY SKIP/STOP) */}
      {outgoingBatch &&
        !isOutgoingMinimized &&
        !incoming &&
        !incomingBatch &&
        !incomingPair &&
        outgoingBatch.status !== 'cancelled' &&
        dismissedOutBatchId !== outgoingBatch.batchId &&
        (() => {
          const remainingOut = Math.max(
            0,
            outgoingBatch.totalFiles -
              outgoingBatch.completedCount -
              (outgoingBatch.skippedCount || 0)
          );
          const showMultiCancel = outgoingBatch.status === 'sending' && remainingOut > 1;
          const isOutBelowPortal =
            state.overlayMode === 'portal' ||
            outgoingBatch.status === 'complete' ||
            outSwallowPhase !== 'idle';
          const isOutGenieHidden =
            outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse';
          return (
            <div
              ref={outgoingBatchRef}
              className={`island-outgoing-pill celestial-island ${
                isOutBelowPortal ? 'is-below-portal' : ''
              } ${showMultiCancel ? 'has-stop' : ''} ${isOutGenieHidden ? 'is-genie-proxy' : ''}`}
              style={
                !isOutGenieHidden && outBatchDrag.active
                  ? {
                      transform: `translate(${outBatchDrag.x}px, ${outBatchDrag.y}px)`,
                      opacity: Math.max(0.4, 1 - Math.abs(outBatchDrag.x) / 200),
                      transition: 'none',
                    }
                  : undefined
              }
              onPointerDown={(e) => {
                if ((e.target as HTMLElement).closest('button')) return;
                outBatchPointerStart.current = { x: e.clientX, y: e.clientY };
                e.currentTarget.setPointerCapture(e.pointerId);
              }}
              onPointerMove={(e) => {
                if (!outBatchPointerStart.current) return;
                const dx = e.clientX - outBatchPointerStart.current.x;
                const dy = e.clientY - outBatchPointerStart.current.y;
                if (Math.abs(dx) > 5 || Math.abs(dy) > 5) {
                  setOutBatchDrag({ x: dx, y: Math.min(16, dy), active: true });
                }
              }}
              onPointerUp={() => {
                if (!outBatchPointerStart.current) return;
                outBatchPointerStart.current = null;
                if (outgoingBatch.status === 'sending') {
                  if (
                    outBatchDrag.active &&
                    outBatchDrag.y < -MINIMIZE_SWIPE_UP_PX &&
                    Math.abs(outBatchDrag.y) >= Math.abs(outBatchDrag.x)
                  ) {
                    setOutBatchDrag({ x: 0, y: 0, active: false });
                    setOutgoingMinimized(true);
                  } else if (outBatchDrag.active && Math.abs(outBatchDrag.x) > 84) {
                    triggerOutgoingBatchSwallowDismiss(outgoingBatch.batchId);
                  } else {
                    setOutBatchDrag({ x: 0, y: 0, active: false });
                  }
                } else if (outBatchDrag.active && (outBatchDrag.y < -36 || Math.abs(outBatchDrag.x) > 84)) {
                  triggerOutgoingBatchSwallowDismiss(outgoingBatch.batchId);
                } else {
                  setOutBatchDrag({ x: 0, y: 0, active: false });
                }
              }}
              onPointerCancel={() => {
                outBatchPointerStart.current = null;
                setOutBatchDrag({ x: 0, y: 0, active: false });
              }}
            >
              {outgoingBatch.status === 'complete' ? (
                <span className="island-sent-check" aria-hidden="true">
                  <Check size={12} strokeWidth={2.6} />
                </span>
              ) : (
                <span
                  className={`island-pulse-orb ${
                    outgoingBatch.status === 'sending' ? 'is-pulsing' : 'is-settled'
                  }`}
                  aria-hidden="true"
                />
              )}

              <div className="island-copy">
                <div className="island-outgoing-title">
                  {outgoingBatch.status === 'complete'
                    ? `Sent ${outgoingBatch.totalFiles > 1 ? `${outgoingBatch.completedCount} files` : 'file'}`
                    : outgoingBatch.status === 'error'
                      ? outgoingBatch.error || 'Transfer failed'
                      : outgoingBatch.totalFiles > 1
                        ? `Sending ${Math.min(outgoingBatch.totalFiles, outgoingBatch.currentIndex + 1)} / ${outgoingBatch.totalFiles} · ${outgoingBatch.pct}%`
                        : `Sending · ${outgoingBatch.pct}%`}
                </div>
                <div className="island-outgoing-meta" title={outgoingBatch.currentFilename}>
                  <span className="island-outgoing-file">{outgoingBatch.currentFilename}</span>
                  {outgoingBatch.speedMBps > 0 && outgoingBatch.status === 'sending' && (
                    <span className="island-outgoing-speed">
                      · {outgoingBatch.speedMBps.toFixed(1)} MB/s
                    </span>
                  )}
                </div>
              </div>

              {outgoingBatch.status === 'sending' && (
                <div className="island-right-actions">
                  <button
                    type="button"
                    className="island-circle-btn is-skip"
                    title={showMultiCancel ? 'Skip this file' : 'Cancel transfer'}
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(
                        `out-skip:${outgoingBatch.batchId}:${outgoingBatch.activeItemTransferId || 'all'}`,
                        () => {
                          if (showMultiCancel) {
                            void window.vela.skipOutgoingBatchItem(
                              outgoingBatch.batchId,
                              outgoingBatch.activeItemTransferId
                            );
                          } else {
                            void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                          }
                        }
                      );
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(
                        `out-skip:${outgoingBatch.batchId}:${outgoingBatch.activeItemTransferId || 'all'}`,
                        () => {
                          if (showMultiCancel) {
                            void window.vela.skipOutgoingBatchItem(
                              outgoingBatch.batchId,
                              outgoingBatch.activeItemTransferId
                            );
                          } else {
                            void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                          }
                        }
                      );
                    }}
                  >
                    <X size={12} />
                  </button>

                  {showMultiCancel && (
                    <button
                      type="button"
                      className="island-stop-btn"
                      title="Stop entire batch"
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={(e) => {
                        e.stopPropagation();
                        if (e.button !== 0) return;
                        runButtonOnce(`out-stop:${outgoingBatch.batchId}`, () => {
                          void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                        });
                      }}
                      onClick={(e) => {
                        e.stopPropagation();
                        runButtonOnce(`out-stop:${outgoingBatch.batchId}`, () => {
                          void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                        });
                      }}
                    >
                      <span>Stop</span>
                    </button>
                  )}
                </div>
              )}

              {/* 2px Recessed Starlight Filament */}
              <div className="island-filament-track" aria-hidden="true">
                <div
                  className="island-filament-fill"
                  style={{
                    width: `${
                      outgoingBatch.status === 'complete' ? 100 : Math.max(4, outgoingBatch.pct)
                    }%`,
                  }}
                />
              </div>
            </div>
          );
        })()}

      {/* COMPACT OUTGOING PROGRESS PILL (SINGLE SMALL FILE / CLIPBOARD) */}
      {outgoing &&
        !isOutgoingMinimized &&
        !outgoingBatch &&
        state.overlayMode === 'idle' &&
        !incoming &&
        !incomingBatch &&
        !incomingPair &&
        outgoing.status !== 'cancelled' &&
        dismissedOutId !== outgoing.transferId &&
        (() => {
          const isSingleOutBelowPortal =
            outgoing.status === 'complete' || outSwallowPhase !== 'idle';
          const isSingleOutGenieHidden =
            outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse';
          return (
            <div
              ref={outgoingRef}
              className={`hmos-outgoing-pill celestial-island ${
                isSingleOutBelowPortal ? 'is-below-portal' : ''
              } ${isSingleOutGenieHidden ? 'is-genie-proxy' : ''}`}
              style={
                !isSingleOutGenieHidden && outDrag.active
                  ? {
                      transform: `translate(${outDrag.x}px, ${outDrag.y}px)`,
                      opacity: Math.max(0.35, 1 - Math.abs(outDrag.x) / 180),
                      transition: 'none',
                    }
                  : undefined
              }
              onPointerDown={(e) => {
                if ((e.target as HTMLElement).closest('button')) return;
                outPointerStart.current = { x: e.clientX, y: e.clientY };
                e.currentTarget.setPointerCapture(e.pointerId);
              }}
              onPointerMove={(e) => {
                if (!outPointerStart.current) return;
                const dx = e.clientX - outPointerStart.current.x;
                const dy = e.clientY - outPointerStart.current.y;
                if (Math.abs(dx) > 5 || Math.abs(dy) > 5) {
                  setOutDrag({ x: dx, y: Math.min(18, dy), active: true });
                }
              }}
              onPointerUp={() => {
                if (!outPointerStart.current) return;
                outPointerStart.current = null;
                if (outgoing.status === 'sending') {
                  if (
                    outDrag.active &&
                    outDrag.y < -MINIMIZE_SWIPE_UP_PX &&
                    Math.abs(outDrag.y) >= Math.abs(outDrag.x)
                  ) {
                    setOutDrag({ x: 0, y: 0, active: false });
                    setOutgoingMinimized(true);
                  } else if (outDrag.active && Math.abs(outDrag.x) > 84) {
                    triggerOutgoingSmoothDismiss(outgoing.transferId);
                  } else {
                    setOutDrag({ x: 0, y: 0, active: false });
                  }
                } else if (outDrag.active && (outDrag.y < -36 || Math.abs(outDrag.x) > 84)) {
                  triggerOutgoingSmoothDismiss(outgoing.transferId);
                } else {
                  setOutDrag({ x: 0, y: 0, active: false });
                }
              }}
            >
              {outgoing.status === 'complete' ? (
                <span className="island-sent-check" aria-hidden="true">
                  <Check size={12} strokeWidth={2.6} />
                </span>
              ) : (
                <span className="island-pulse-orb is-settled" />
              )}
              <span className="hmos-outgoing-text">
                {outgoing.status === 'complete'
                  ? `Sent ${outgoing.filename}`
                  : outgoing.status === 'error'
                    ? outgoing.error || 'Transfer failed'
                    : `Sending ${outgoing.filename} · ${outgoing.pct}%`}
              </span>
              <button
                type="button"
                className="island-circle-btn is-sm"
                title="Dismiss"
                onMouseDown={(e) => e.stopPropagation()}
                onPointerDown={(e) => {
                  e.stopPropagation();
                  if (e.button !== 0) return;
                  runButtonOnce(`out-dismiss:${outgoing.transferId}`, () => {
                    triggerOutgoingSmoothDismiss(outgoing.transferId);
                  });
                }}
                onClick={() =>
                  runButtonOnce(`out-dismiss:${outgoing.transferId}`, () => {
                    triggerOutgoingSmoothDismiss(outgoing.transferId);
                  })
                }
              >
                <X size={11} />
              </button>
            </div>
          );
        })()}

      {/* WHISPER-QUIET PASSIVE CLIPBOARD / PAIRING SYNC PILL */}
      {state.passiveNotice &&
        state.overlayMode === 'idle' &&
        !incoming &&
        !incomingBatch &&
        !outgoingBatch &&
        !incomingPair && (
        <div key={state.passiveNotice.id} className="hmos-passive-pill celestial-island">
          <Clipboard size={12} />
          <span>{state.passiveNotice.text}</span>
        </div>
      )}
    </div>
  );
}
