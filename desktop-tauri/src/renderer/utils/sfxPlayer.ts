import cancelDismissWav from '../assets/sfx/cancel_dismiss.wav';
import clipboardTickWav from '../assets/sfx/clipboard_tick.wav';
import incomingArriveWav from '../assets/sfx/incoming_arrive.wav';
import portalOpenWav from '../assets/sfx/portal_open.wav';
import portalSwallowWav from '../assets/sfx/portal_swallow.wav';

export type CelestialSfxKind =
  | 'portal_open'
  | 'portal_swallow'
  | 'incoming_arrive'
  | 'cancel_dismiss'
  | 'clipboard_tick';

export interface PlayCelestialSfxOptions {
  enabled?: boolean;
  volume?: number;
  ignoreDebounce?: boolean;
}

const DEFAULT_SOUND_VOLUME = 40;
const PORTAL_OPEN_COOLDOWN_MS = 280;
const IDLE_RELEASE_MS = 12_000;

const SFX_ASSET_URLS: Record<CelestialSfxKind, string> = {
  portal_open: portalOpenWav,
  portal_swallow: portalSwallowWav,
  incoming_arrive: incomingArriveWav,
  cancel_dismiss: cancelDismissWav,
  clipboard_tick: clipboardTickWav,
};

let audioCtx: AudioContext | null = null;
let contextGeneration = 0;
let idleReleaseTimer: number | null = null;
let lastPortalOpenAt = 0;

const decodedBuffers = new Map<CelestialSfxKind, AudioBuffer>();
const inflightDecodes = new Map<CelestialSfxKind, Promise<AudioBuffer | null>>();

export function clampSoundVolume(v: number): number {
  if (!Number.isFinite(v)) return 0;
  return Math.max(0, Math.min(100, Math.round(v)));
}

export function perceptualGain(volume: number): number {
  return Math.pow(clampSoundVolume(volume) / 100, 1.6);
}

function getAudioContextCtor(): typeof AudioContext | null {
  if (typeof window === 'undefined') return null;
  if (typeof AudioContext !== 'undefined') return AudioContext;
  const w = window as Window & { webkitAudioContext?: typeof AudioContext };
  return w.webkitAudioContext ?? null;
}

function isContextActive(ctx: AudioContext, gen: number): boolean {
  return gen === contextGeneration && ctx.state !== 'closed';
}

function isContextRunning(ctx: AudioContext, gen: number): boolean {
  return gen === contextGeneration && ctx.state === 'running';
}

function clearIdleReleaseTimer(): void {
  if (idleReleaseTimer !== null) {
    window.clearTimeout(idleReleaseTimer);
    idleReleaseTimer = null;
  }
}

function scheduleIdleRelease(): void {
  if (typeof window === 'undefined') return;
  clearIdleReleaseTimer();
  idleReleaseTimer = window.setTimeout(() => {
    idleReleaseTimer = null;
    releaseSfxAudio();
  }, IDLE_RELEASE_MS);
}

function ensureAudioContext(): { ctx: AudioContext; gen: number } | null {
  if (audioCtx && audioCtx.state !== 'closed') {
    return { ctx: audioCtx, gen: contextGeneration };
  }
  const Ctor = getAudioContextCtor();
  if (!Ctor) return null;
  try {
    audioCtx = new Ctor();
    contextGeneration += 1;
    decodedBuffers.clear();
    inflightDecodes.clear();
    return { ctx: audioCtx, gen: contextGeneration };
  } catch {
    audioCtx = null;
    return null;
  }
}

async function loadAssetBytes(src: string): Promise<ArrayBuffer | null> {
  if (!src) return null;
  if (src.startsWith('data:')) {
    const commaIdx = src.indexOf(',');
    if (commaIdx < 0) return null;
    const meta = src.slice(0, commaIdx);
    const payload = src.slice(commaIdx + 1);
    if (meta.includes(';base64')) {
      const bin = atob(payload);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i += 1) {
        bytes[i] = bin.charCodeAt(i);
      }
      return bytes.buffer;
    }
  }
  const response = await fetch(src);
  if (!response.ok) return null;
  return response.arrayBuffer();
}

function getDecodedBuffer(
  ctx: AudioContext,
  gen: number,
  kind: CelestialSfxKind
): Promise<AudioBuffer | null> {
  const cached = decodedBuffers.get(kind);
  if (cached) return Promise.resolve(cached);

  const pending = inflightDecodes.get(kind);
  if (pending) return pending;

  const promise = (async (): Promise<AudioBuffer | null> => {
    try {
      const bytes = await loadAssetBytes(SFX_ASSET_URLS[kind]);
      if (!bytes || !isContextActive(ctx, gen)) {
        return null;
      }
      const decoded = await ctx.decodeAudioData(bytes);
      if (!isContextActive(ctx, gen)) {
        return null;
      }
      decodedBuffers.set(kind, decoded);
      return decoded;
    } catch {
      return null;
    }
  })().finally(() => {
    if (inflightDecodes.get(kind) === promise) {
      inflightDecodes.delete(kind);
    }
  });

  inflightDecodes.set(kind, promise);
  return promise;
}

export function playCelestialSfx(
  kind: CelestialSfxKind,
  options?: PlayCelestialSfxOptions
): void {
  if (options?.enabled === false) return;
  const gain = perceptualGain(options?.volume ?? DEFAULT_SOUND_VOLUME);
  if (gain <= 0) return;

  const now = typeof performance !== 'undefined' ? performance.now() : Date.now();
  if (kind === 'portal_open' && !options?.ignoreDebounce) {
    if (now - lastPortalOpenAt < PORTAL_OPEN_COOLDOWN_MS) return;
    lastPortalOpenAt = now;
  }

  const handle = ensureAudioContext();
  if (!handle) return;
  const { ctx, gen } = handle;
  scheduleIdleRelease();

  void (async () => {
    try {
      if (ctx.state === 'suspended') {
        await ctx.resume();
      }
      if (!isContextRunning(ctx, gen)) {
        return;
      }
      const buffer = await getDecodedBuffer(ctx, gen, kind);
      if (!buffer || !isContextRunning(ctx, gen)) {
        return;
      }
      const source = ctx.createBufferSource();
      const gainNode = ctx.createGain();
      source.buffer = buffer;
      gainNode.gain.setValueAtTime(gain, ctx.currentTime);
      source.connect(gainNode);
      gainNode.connect(ctx.destination);
      source.onended = () => {
        try {
          source.disconnect();
          gainNode.disconnect();
        } catch {
          // Ignore disconnect errors after context teardown
        }
      };
      source.start(0);
      scheduleIdleRelease();
    } catch {
      // Silently ignore autoplay policy blocks or WebView audio errors
    }
  })();
}

export function releaseSfxAudio(): void {
  clearIdleReleaseTimer();
  contextGeneration += 1;
  lastPortalOpenAt = 0;
  decodedBuffers.clear();
  inflightDecodes.clear();
  const ctx = audioCtx;
  audioCtx = null;
  if (ctx && ctx.state !== 'closed') {
    void ctx.close().catch(() => {});
  }
}
