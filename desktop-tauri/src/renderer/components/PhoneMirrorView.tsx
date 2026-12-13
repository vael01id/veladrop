import {
  ChevronLeft,
  Circle,
  Moon,
  Power,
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

function concatBytes(a: Uint8Array, b: Uint8Array): Uint8Array<ArrayBuffer> {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

export function PhoneMirrorView({ state }: { state: DesktopStateSnapshot }) {
  const mirror = state.phoneMirror;
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const pointerDownRef = useRef(false);
  const lastMoveSentRef = useRef(0);

  const [decodedFps, setDecodedFps] = useState(0);
  const [decoderMode, setDecoderMode] = useState<'gpu' | 'fallback' | 'connecting'>('connecting');
  const [fallbackSrc, setFallbackSrc] = useState<string | null>(null);
  const [streamError, setStreamError] = useState<string | null>(null);

  const streamUrl = mirror?.streamUrl ?? null;
  const fallbackUrl = mirror?.frameFallbackUrl ?? null;

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', state.isDarkTheme ? 'dark' : 'light');
  }, [state.isDarkTheme]);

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
    let frameCount = 0;
    let fpsTimer = window.setInterval(() => {
      setDecodedFps(frameCount);
      frameCount = 0;
    }, 1000);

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
            if (ctx) {
              ctx.drawImage(frame, 0, 0, canvas.width, canvas.height);
            }
          }
          frame.close();
          frameCount += 1;
          setDecoderMode('gpu');
        },
        error: (err) => {
          setStreamError(`Decoder reset: ${err.message}`);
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
          throw new Error(`Stream HTTP ${resp.status}`);
        }
        const reader = resp.body.getReader();
        let pending: Uint8Array = new Uint8Array(0);

        while (!abort.signal.aborted) {
          const { value, done } = await reader.read();
          if (done) break;
          if (!value || value.length === 0) continue;

          pending = pending.length === 0 ? value : concatBytes(pending, value);

          while (pending.length >= VLM1_HEADER_SIZE) {
            // Verify VLM1 magic
            if (
              pending[0] !== 0x56 ||
              pending[1] !== 0x4c ||
              pending[2] !== 0x4d ||
              pending[3] !== 0x31
            ) {
              // Resync to next VLM1 magic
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

            if (pending.length < VLM1_HEADER_SIZE + payloadLen) {
              break;
            }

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

            // Drop queued delta frames if decoder falls behind to keep latency < 45ms
            if (activeDecoder.decodeQueueSize > 3 && !isKey) {
              continue;
            }

            if (waitingForKeyframe) {
              if (!isKey) continue;
              const data = cachedConfig ? concatBytes(cachedConfig, payload) : payload;
              activeDecoder.decode(
                new EncodedVideoChunk({
                  type: 'key',
                  timestamp: ptsUs,
                  data,
                })
              );
              waitingForKeyframe = false;
            } else {
              const data = isKey && cachedConfig ? concatBytes(cachedConfig, payload) : payload;
              activeDecoder.decode(
                new EncodedVideoChunk({
                  type: isKey ? 'key' : 'delta',
                  timestamp: ptsUs,
                  data,
                })
              );
            }
          }
        }
      } catch (err) {
        if (!abort.signal.aborted) {
          setStreamError(err instanceof Error ? err.message : 'Mirror stream interrupted');
        }
      }
    })();

    return () => {
      abort.abort();
      window.clearInterval(fpsTimer);
      if (decoder && decoder.state !== 'closed') {
        try {
          decoder.close();
        } catch {
          // ignore
        }
      }
    };
  }, [fallbackUrl, mirror?.active, streamUrl]);

  const toNormCoords = useCallback((clientX: number, clientY: number): { x: number; y: number } | null => {
    const el = canvasRef.current ?? stageRef.current;
    if (!el) return null;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return null;
    const x = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
    const y = Math.max(0, Math.min(1, (clientY - rect.top) / rect.height));
    return { x, y };
  }, []);

  const handlePointerDown = useCallback(
    (e: React.PointerEvent) => {
      e.preventDefault();
      (e.currentTarget as HTMLElement).focus();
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
      const now = performance.now();
      if (now - lastMoveSentRef.current < 12) return;
      lastMoveSentRef.current = now;
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      const buttons = pointerDownRef.current ? 1 : 0;
      void window.vela.mirrorInput({ kind: 'move', x: pt.x, y: pt.y, buttons });
    },
    [toNormCoords]
  );

  const handlePointerUp = useCallback(
    (e: React.PointerEvent) => {
      const pt = toNormCoords(e.clientX, e.clientY);
      if (!pt) return;
      const button = e.button === 2 ? 2 : e.button === 1 ? 4 : 1;
      if (button === 1) {
        pointerDownRef.current = false;
      }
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

  const screenOff = Boolean(mirror?.screenOff);

  return (
    <div className="mirror-shell">
      <header className="mirror-topbar">
        <div className="mirror-title-group">
          <span className={`mirror-dot ${mirror?.active ? 'is-live' : ''}`} />
          <div className="mirror-title-copy">
            <div className="mirror-title">{mirror?.deviceName || 'Android Phone'}</div>
            <div className="mirror-sub">
              {(mirror?.codec || 'h264').toUpperCase()}
              {decoderMode === 'gpu' ? ' · GPU' : decoderMode === 'fallback' ? ' · Compat' : ''}
              {decodedFps > 0 ? ` · ${decodedFps} fps` : ''}
              {mirror?.engine === 'screenrecord' ? ' · sys' : ''}
            </div>
          </div>
        </div>
        <div className="mirror-top-actions">
          <button
            type="button"
            className={`mirror-btn ${screenOff ? 'is-active' : ''}`}
            title={screenOff ? 'Turn phone screen ON' : 'Turn phone screen OFF while mirroring'}
            onClick={() => void window.vela.mirrorSetScreenOff(!screenOff)}
          >
            {screenOff ? <Sun size={14} /> : <Moon size={14} />}
            <span>{screenOff ? 'Screen On' : 'Screen Off'}</span>
          </button>
          <button
            type="button"
            className="mirror-icon-btn"
            title="Power / Wake"
            onClick={() => sendNav('power')}
          >
            <Power size={14} />
          </button>
          <button
            type="button"
            className="mirror-icon-btn is-danger"
            title="Stop Mirroring"
            onClick={() => void window.vela.mirrorStop()}
          >
            <X size={14} />
          </button>
        </div>
      </header>

      <div
        ref={stageRef}
        className="mirror-stage"
        tabIndex={0}
        onKeyDown={handleKeyDown}
        onKeyUp={handleKeyUp}
        onContextMenu={(e) => e.preventDefault()}
      >
        {decoderMode === 'fallback' && fallbackSrc ? (
          <img
            src={fallbackSrc}
            alt="Phone Mirror"
            className="mirror-canvas"
            draggable={false}
            onPointerDown={handlePointerDown}
            onPointerMove={handlePointerMove}
            onPointerUp={handlePointerUp}
            onWheel={handleWheel}
          />
        ) : (
          <canvas
            ref={canvasRef}
            className="mirror-canvas"
            onPointerDown={handlePointerDown}
            onPointerMove={handlePointerMove}
            onPointerUp={handlePointerUp}
            onWheel={handleWheel}
          />
        )}

        {(!mirror?.active || (decoderMode === 'connecting' && !streamError)) && (
          <div className="mirror-overlay-msg">
            {mirror?.lastError || 'Connecting hardware video stream...'}
          </div>
        )}
        {streamError && <div className="mirror-overlay-msg">{streamError}</div>}
      </div>

      <footer className="mirror-navbar">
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
        <span className="mirror-nav-sep" />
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
      </footer>
    </div>
  );
}
