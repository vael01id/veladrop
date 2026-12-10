import { ArrowUp, FileText, HardDrive, Image as ImageIcon, Laptop, Smartphone } from 'lucide-react';
import { type RefObject, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { EnrichedDevice } from '../../../shared/ipc';
import { thumbSrcFromBase64 } from './islandCanvasRenderer';

export const SQUIRCLE_RING_PATH =
  'M 23 1.4 L 31.2 1.4 A 13.4 13.4 0 0 1 44.6 14.8 L 44.6 31.2 A 13.4 13.4 0 0 1 31.2 44.6 L 14.8 44.6 A 13.4 13.4 0 0 1 1.4 31.2 L 1.4 14.8 A 13.4 13.4 0 0 1 14.8 1.4 Z';

export function SquircleProgressRing({ pct }: { pct: number }) {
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

export function computeStadiumPerimeterPoint(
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

export function CelestialPerimeterPill({
  pillRef,
  pct,
  label,
  thumbBase64,
  isImage,
  isOutgoing = false,
  onExpand,
}: {
  pillRef: RefObject<HTMLButtonElement | null>;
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

export function DeviceIcon({ kind, size = 15 }: { kind: EnrichedDevice['kind']; size?: number }) {
  if (kind === 'phone') return <Smartphone size={size} strokeWidth={1.9} />;
  if (kind === 'server') return <HardDrive size={size} strokeWidth={1.9} />;
  return <Laptop size={size} strokeWidth={1.9} />;
}
