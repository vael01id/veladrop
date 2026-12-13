import { getCurrentWindow } from '@tauri-apps/api/window';
import {
  Camera,
  ChevronLeft,
  Circle,
  Moon,
  Pin,
  PinOff,
  Power,
  RotateCw,
  Square,
  Sun,
  Volume1,
  Volume2,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { DesktopStateSnapshot } from '../../shared/ipc';

const VLM1_HEADER_SIZE = 22;
const FLAG_CONFIG = 1;
const FLAG_KEYFRAME = 2;
const HUD_IDLE_MS = 2200;

function concatBytes(a: Uint8Array, b: Uint8Array): Uint8Array<ArrayBuffer> {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

export function PhoneMirrorView({ state }: { state: DesktopStateSnapshot }) {
  const mirror = state.phoneMirror;
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const fallbackImgRef = useRef<HTMLImageElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pointerDownRef = useRef(false);
  const lastMoveSentRef = useRef(0);
  const hudTimerRef = useRef<number | null>(null);
  const hudPinnedHoverRef = useRef(false);
  const toastTimerRef = useRef<number | null>(null);

  const [decoderMode, setDecoderMode] = useState<'gpu' | 'fallback' | 'connecting'>('connecting');
  const [fallbackSrc, setFallbackSrc] = useState<string | null>(null);
  const [streamError, setStreamError] = useState<string | null>(null);
  const [hudVisible, setHudVisible] = useState(true);
  const [rotation, setRotation] = useState<0 | 90 | 180 | 270>(0);
  const [alwaysOnTop, setAlwaysOnTop] = useState(false);
  const [toast, setToast] = useState<string | null>(null);

  const streamUrl = mirror?.streamUrl ?? null;
  const fallbackUrl = mirror?.frameFallbackUrl ?? null;

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', state.isDarkTheme ? 'dark' : 'light');
  }, [state.isDarkTheme]);

  useEffect(() => {
    return () => {
      if (hudTimerRef.current !== null) window.clearTimeout(hudTimerRef.current);
      if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current);
    };
  }, []);

  const flashToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => {
      toastTimerRef.current = null;
      setToast(null);
    }, 1800);
  }, []);

  const revealHud = useCallback((keepOpen = false) => {
    setHudVisible(true);
    if (hudTimerRef.current !== null) {
      window.clearTimeout(hudTimerRef.current);
      hudTimerRef.current = null;
    }
    if (!keepOpen && !hudPinnedHoverRef.current) {
      hudTimerRef.current = window.setTimeout(() => {
        hudTimerRef.current = null;
        if (!hudPinnedHoverRef.current) setHudVisible(false);
      }, HUD_IDLE_MS);
    }
  }, []);

  // WebCodecs GPU VideoDecoder stream consumer (or PNG fallback when WebCodecs is unavailable)
  useEffect(() => {
    if (!streamUrl || !mirror?.active) {
      setDecoderMode('connecting');
      return;
    }

    const hasWebCodecs = typeof window !== 'undefined' && 'VideoDecoder' in window;
    if (!hasWebCodecs) {
      setDecoderMode('fallback');
      if (!fallbackUrl) return;
      let cancelled = false;
      const tick = () => {
        if (cancelled) return;
        setFallbackSrc(`${fallbackUrl}&t=${Date.now()}`);
      };
      tick();
      const id = window.setInterval(tick, 180);
      return () => {
        cancelled = true;
        window.clearInterval(id);
      };
    }

    const abort = new AbortController();
    let decoder: VideoDecoder | null = null;
    let configured = false;
    let waitingForKeyframe = true;
    let cachedConfig: Uint8Array | null = null;

    const ensureDecoder = (codecId: number, width: number, height: number): VideoDecoder => {
      if (decoder && decoder.state !== 'closed' && configured) return decoder;
      if (decoder && decoder.state !== 'closed') {
        try {
          decoder.close();
        } catch {
          // ignore
        }
      }
      const codecStr = codecId === 1 ? 'hvc1.1.6.L120.B0' : 'avc1.640028';
      const nextDecoder = new VideoDecoder({
        output: (frame: VideoFrame) => {
          const canvas = canvasRef.current;
          if (canvas) {
            if (canvas.width !== frame.displayWidth || canvas.height !== frame.displayHeight) {
              canvas.width = frame.displayWidth;
              canvas.height = frame.displayHeight;
            }
            const ctx = canvas.getContext('2d');
            if (ctx) ctx.drawImage(frame, 0, 0, canvas.width, canvas.height);
          }
          frame.close();
          setDecoderMode('gpu');
        },
        error: () => {
          configured = false;
          waitingForKeyframe = true;
        },
      });
      nextDecoder.configure({
        codec: codecStr,
        codedWidth: width > 0 ? width : undefined,
        codedHeight: height > 0 ? height : undefined,
        hardwareAcceleration: 'prefer-hardware',
        optimizeForLatency: true,
      });
      decoder = nextDecoder;
      configured = true;
      waitingForKeyframe = true;
      return nextDecoder;
    };

    (async () => {
      try {
        setStreamError(null);
        const resp = await fetch(streamUrl, { signal: abort.signal });
        if (!resp.ok || !resp.body) {
          throw new Error('Stream unavailable');
        }
        const reader = resp.body.getReader();
        let pending: Uint8Array = new Uint8Array(0);

        while (!abort.signal.aborted) {
          const { value, done } = await reader.read();
          if (done) break;
          if (!value || value.length === 0) continue;

          pending = pending.length === 0 ? value : concatBytes(pending, value);

          while (pending.length >= VLM1_HEADER_SIZE) {
            if (
              pending[0] !== 0x56 ||
              pending[1] !== 0x4c ||
              pending[2] !== 0x4d ||
              pending[3] !== 0x31
            ) {
              let nextIdx = -1;
              for (let i = 1; i + 3 < pending.length; i++) {
                if (
                  pending[i] === 0x56 &&
                  pending[i + 1] === 0x4c &&
                  pending[i + 2] === 0x4d &&
                  pending[i + 3] === 0x31
                ) {
                  nextIdx = i;
                  break;
                }
              }
              pending = nextIdx >= 0 ? pending.subarray(nextIdx) : new Uint8Array(0);
              break;
            }

            const view = new DataView(pending.buffer, pending.byteOffset, pending.byteLength);
            const codecId = view.getUint8(4);
            const flags = view.getUint8(5);
            const width = view.getUint16(6, false);
            const height = view.getUint16(8, false);
            const ptsHi = view.getUint32(10, false);
            const ptsLo = view.getUint32(14, false);
            const ptsUs = ptsHi * 4294967296 + ptsLo;
            const payloadLen = view.getUint32(18, false);

            if (pending.length < VLM1_HEADER_SIZE + payloadLen) break;

            const payload = pending.slice(VLM1_HEADER_SIZE, VLM1_HEADER_SIZE + payloadLen);
            pending = pending.subarray(VLM1_HEADER_SIZE + payloadLen);

            const isConfig = (flags & FLAG_CONFIG) !== 0;
            const isKey = (flags & FLAG_KEYFRAME) !== 0;

            if (isConfig) {
              cachedConfig = payload;
              ensureDecoder(codecId, width, height);
              continue;
            }

            const activeDecoder = ensureDecoder(codecId, width, height);
            if (activeDecoder.state !== 'configured') continue;
            if (activeDecoder.decodeQueueSize > 3 && !isKey) continue;

            if (waitingForKeyframe) {
              if (!isKey) continue;
              const data = cachedConfig ? concatBytes(cachedConfig, payload) : payload;
              activeDecoder.decode(new EncodedVideoChunk({ type: 'key', timestamp: ptsUs, data }));
              waitingForKeyframe = false;
            } else {
              const data = isKey && cachedConfig ? concatBytes(cachedConfig, payload) : payload;
              activeDecoder.decode(
                new EncodedVideoChunk({ type: isKey ? 'key' : 'delta', timestamp: ptsUs, data })
              );
            }
          }
        }
      } catch {
        if (!abort.signal.aborted) {
          setStreamError('Connection interrupted');
        }
      }
    })();

    return () => {
      abort.abort();
      if (decoder && decoder.state !== 'closed') {
        try {
          decoder.close();
        } catch {
          // ignore
        }
      }
    };
  }, [fallbackUrl, mirror?.active, streamUrl]);

  const toNormCoords = useCallback(
    (clientX: number, clientY: number): { x: number; y: number } | null => {
      const el =
        decoderMode === 'fallback'
          ? (fallbackImgRef.current ?? stageRef.current)
          : (canvasRef.current ?? stageRef.current);
      if (!el) return null;
      const rect = el.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return null;
      const vx = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
      const vy = Math.max(0, Math.min(1, (clientY - rect.top) / rect.height));
      if (rotation === 90) return { x: vy, y: 1 - vx };
      if (rotation === 180) return { x: 1 - vx, y: 1 - vy };
      if (rotation === 270) return { x: 1 - vy, y: vx };
      return { x: vx, y: vy };
    },
    [decoderMode, rotation]
  );

  const handlePointerDown = useCallback(
    (e: React.PointerEvent) => {
      e.preventDefault();
      stageRef.current?.focus();
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      const button = e.button === 2 ? 2 : e.button === 1 ? 4 : 1;
      if (button === 1) {
        pointerDownRef.current = true;
        try {
          (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
        } catch {
          // ignore
        }
      }
      void window.vela.mirrorInput({ kind: 'down', x: pt.x, y: pt.y, button });
    },
    [toNormCoords]
  );

  const handlePointerMove = useCallback(
    (e: React.PointerEvent) => {
      if (!pointerDownRef.current) return;
      const now = performance.now();
      if (now - lastMoveSentRef.current < 12) return;
      lastMoveSentRef.current = now;
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      void window.vela.mirrorInput({ kind: 'move', x: pt.x, y: pt.y, buttons: 1 });
    },
    [toNormCoords]
  );

  const handlePointerUp = useCallback(
    (e: React.PointerEvent) => {
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      const button = e.button === 2 ? 2 : e.button === 1 ? 4 : 1;
      if (button === 1) pointerDownRef.current = false;
      void window.vela.mirrorInput({ kind: 'up', x: pt.x, y: pt.y, button });
    },
    [toNormCoords]
  );

  const handleWheel = useCallback(
    (e: React.WheelEvent) => {
      e.preventDefault();
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      const dx = Math.max(-5, Math.min(5, -e.deltaX / 100));
      const dy = Math.max(-5, Math.min(5, -e.deltaY / 100));
      void window.vela.mirrorInput({ kind: 'scroll', x: pt.x, y: pt.y, dx, dy });
    },
    [toNormCoords]
  );

  const handleKeyDown = useCallback((e: React.KeyboardEvent) => {
    if (e.metaKey) return;
    e.preventDefault();
    if (e.key.length === 1 && !e.ctrlKey && !e.altKey) {
      void window.vela.mirrorInput({ kind: 'text', text: e.key });
      return;
    }
    void window.vela.mirrorInput({
      kind: 'key',
      code: e.code,
      key: e.key,
      keyAction: 'down',
      ctrl: e.ctrlKey,
      alt: e.altKey,
      shift: e.shiftKey,
    });
  }, []);

  const handleKeyUp = useCallback((e: React.KeyboardEvent) => {
    if (e.metaKey) return;
    if (e.key.length === 1 && !e.ctrlKey && !e.altKey) return;
    e.preventDefault();
    void window.vela.mirrorInput({
      kind: 'key',
      code: e.code,
      key: e.key,
      keyAction: 'up',
      ctrl: e.ctrlKey,
      alt: e.altKey,
      shift: e.shiftKey,
    });
  }, []);

  const sendNav = useCallback(
    (nav: 'back' | 'home' | 'recents' | 'power' | 'wake' | 'vol_up' | 'vol_down') => {
      void window.vela.mirrorInput({ kind: 'nav', nav });
    },
    []
  );

  const handleTogglePin = useCallback(async () => {
    const next = !alwaysOnTop;
    try {
      await getCurrentWindow().setAlwaysOnTop(next);
      setAlwaysOnTop(next);
      flashToast(next ? 'Pinned on top' : 'Unpinned');
    } catch {
      flashToast('Always-on-top unavailable');
    }
  }, [alwaysOnTop, flashToast]);

  const handleRotate = useCallback(() => {
    setRotation((prev) => ((prev + 90) % 360) as 0 | 90 | 180 | 270);
  }, []);

  const handleScreenshot = useCallback(async () => {
    const srcCanvas = canvasRef.current;
    const srcImg = fallbackImgRef.current;
    const width = decoderMode === 'fallback' ? (srcImg?.naturalWidth ?? 0) : (srcCanvas?.width ?? 0);
    const height =
      decoderMode === 'fallback' ? (srcImg?.naturalHeight ?? 0) : (srcCanvas?.height ?? 0);
    if (width <= 0 || height <= 0) {
      flashToast('No frame available');
      return;
    }

    const out = document.createElement('canvas');
    const swapped = rotation === 90 || rotation === 270;
    out.width = swapped ? height : width;
    out.height = swapped ? width : height;
    const ctx = out.getContext('2d');
    if (!ctx) return;

    ctx.translate(out.width / 2, out.height / 2);
    ctx.rotate((rotation * Math.PI) / 180);
    if (decoderMode === 'fallback' && srcImg) {
      ctx.drawImage(srcImg, -width / 2, -height / 2, width, height);
    } else if (srcCanvas) {
      ctx.drawImage(srcCanvas, -width / 2, -height / 2, width, height);
    }

    const blob = await new Promise<Blob | null>((resolve) => out.toBlob(resolve, 'image/png'));
    if (!blob) return;

    try {
      if (typeof ClipboardItem !== 'undefined' && navigator.clipboard?.write) {
        await navigator.clipboard.write([new ClipboardItem({ 'image/png': blob })]);
        flashToast('Screenshot copied');
        return;
      }
    } catch {
      // Fallback to PNG download
    }

    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `vela-mirror-${Date.now()}.png`;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    flashToast('Screenshot saved');
  }, [decoderMode, flashToast, rotation]);

  const screenOff = Boolean(mirror?.screenOff);
  const deviceLabel = mirror?.deviceName || 'Phone';
  const showStateOverlay = !mirror?.active || decoderMode === 'connecting' || Boolean(streamError);
  const pillsVisible = hudVisible || showStateOverlay;
  const isSideRotated = rotation === 90 || rotation === 270;

  return (
    <div
      className="mirror-cinema-shell"
      onMouseMove={(e) => {
        const nearEdge = e.clientY <= 72 || e.clientY >= window.innerHeight - 72;
        revealHud(nearEdge);
      }}
      onMouseLeave={() => {
        if (!hudPinnedHoverRef.current && !showStateOverlay) setHudVisible(false);
      }}
    >
      <div
        className={`mirror-float-pill mirror-float-top ${pillsVisible ? 'is-visible' : ''}`}
        onMouseEnter={() => {
          hudPinnedHoverRef.current = true;
          revealHud(true);
        }}
        onMouseLeave={() => {
          hudPinnedHoverRef.current = false;
          revealHud(false);
        }}
      >
        <div className="mirror-pill-id">
          <span className={`mirror-live-dot ${mirror?.active && !streamError ? 'is-live' : ''}`} />
          <span className="mirror-pill-name">{deviceLabel}</span>
        </div>

        <span className="mirror-pill-sep" />

        <button
          type="button"
          className={`mirror-pill-btn ${screenOff ? 'is-active' : ''}`}
          title={screenOff ? 'Turn phone screen on' : 'Turn phone screen off'}
          onClick={() => void window.vela.mirrorSetScreenOff(!screenOff)}
        >
          {screenOff ? <Sun size={14} /> : <Moon size={14} />}
        </button>

        <button
          type="button"
          className="mirror-pill-btn"
          title="Rotate 90 deg"
          onClick={handleRotate}
        >
          <RotateCw size={14} />
        </button>

        <button
          type="button"
          className="mirror-pill-btn"
          title="Screenshot"
          onClick={() => void handleScreenshot()}
        >
          <Camera size={14} />
        </button>

        <button
          type="button"
          className={`mirror-pill-btn ${alwaysOnTop ? 'is-active' : ''}`}
          title={alwaysOnTop ? 'Unpin window' : 'Pin always on top'}
          onClick={() => void handleTogglePin()}
        >
          {alwaysOnTop ? <PinOff size={14} /> : <Pin size={14} />}
        </button>

        <button
          type="button"
          className="mirror-pill-btn"
          title="Power / Wake"
          onClick={() => sendNav('power')}
        >
          <Power size={14} />
        </button>

        <span className="mirror-pill-sep" />

        <button
          type="button"
          className="mirror-pill-btn is-stop"
          title="Disconnect"
          onClick={() => void window.vela.mirrorStop()}
        >
          <X size={14} />
        </button>
      </div>

      <div
        ref={stageRef}
        className="mirror-cinema-stage"
        tabIndex={0}
        onKeyDown={handleKeyDown}
        onKeyUp={handleKeyUp}
        onContextMenu={(e) => e.preventDefault()}
      >
        <div
          className={`mirror-cinema-canvas-wrap ${isSideRotated ? 'is-rotated-side' : ''}`}
          style={rotation !== 0 ? { transform: `rotate(${rotation}deg)` } : undefined}
        >
          {decoderMode === 'fallback' && fallbackSrc ? (
            <img
              ref={fallbackImgRef}
              src={fallbackSrc}
              alt="Phone Mirror"
              className="mirror-cinema-canvas"
              draggable={false}
              onPointerDown={handlePointerDown}
              onPointerMove={handlePointerMove}
              onPointerUp={handlePointerUp}
              onWheel={handleWheel}
            />
          ) : (
            <canvas
              ref={canvasRef}
              className="mirror-cinema-canvas"
              onPointerDown={handlePointerDown}
              onPointerMove={handlePointerMove}
              onPointerUp={handlePointerUp}
              onWheel={handleWheel}
            />
          )}
        </div>

        {showStateOverlay && (
          <div className="mirror-state-overlay">
            <div className="mirror-state-card">
              {!streamError && !mirror?.lastError && <span className="mirror-pulse-ring" />}
              <div className="mirror-state-title">
                {streamError || mirror?.lastError
                  ? 'Mirror Interrupted'
                  : mirror?.active
                    ? `Connecting to ${deviceLabel}`
                    : 'Reconnecting...'}
              </div>
              <div className="mirror-state-sub">
                {streamError ||
                  mirror?.lastError ||
                  'Waiting for your phone screen to start streaming.'}
              </div>
              <button
                type="button"
                className="mirror-state-btn"
                onClick={() => void window.vela.mirrorStop()}
              >
                Disconnect
              </button>
            </div>
          </div>
        )}
      </div>

      {toast && <div className="mirror-toast">{toast}</div>}

      <div
        className={`mirror-float-pill mirror-float-bottom ${pillsVisible ? 'is-visible' : ''}`}
        onMouseEnter={() => {
          hudPinnedHoverRef.current = true;
          revealHud(true);
        }}
        onMouseLeave={() => {
          hudPinnedHoverRef.current = false;
          revealHud(false);
        }}
      >
        <button type="button" className="mirror-nav-btn" title="Back" onClick={() => sendNav('back')}>
          <ChevronLeft size={16} />
        </button>
        <button type="button" className="mirror-nav-btn" title="Home" onClick={() => sendNav('home')}>
          <Circle size={13} />
        </button>
        <button
          type="button"
          className="mirror-nav-btn"
          title="Recents"
          onClick={() => sendNav('recents')}
        >
          <Square size={12} />
        </button>
        <span className="mirror-pill-sep" />
        <button
          type="button"
          className="mirror-nav-btn"
          title="Volume Down"
          onClick={() => sendNav('vol_down')}
        >
          <Volume1 size={15} />
        </button>
        <button
          type="button"
          className="mirror-nav-btn"
          title="Volume Up"
          onClick={() => sendNav('vol_up')}
        >
          <Volume2 size={15} />
        </button>
      </div>
    </div>
  );
}
