import crypto from 'node:crypto';
import {
  BLE_DEFAULT_TX_POWER,
  BLE_FLAG_HAS_LAN_IPV4,
  BLE_FLAG_HAS_PAIRED,
  BLE_FLAG_IS_PC,
  BLE_MAGIC_0,
  BLE_MAGIC_1,
  BLE_PAYLOAD_LEN,
} from '../../../shared/protocol';

export interface EncodeBleBeaconOptions {
  deviceId: string;
  isPc: boolean;
  hasPairedPeers: boolean;
  lanIp?: string;
  httpPort: number;
  txPower?: number;
  nonce?: number;
}

export interface DecodedBleBeacon {
  kind: 'pc' | 'android';
  hasPairedPeers: boolean;
  hasValidLanIpv4: boolean;
  deviceIdHash: string; // 12 lowercase hex chars (first 6 bytes of SHA-256(utf8(deviceId)))
  txPower: number; // signed int8
  lanIp: string; // dotted IPv4 or ''
  httpPort: number; // uint16
  nonce: number; // uint16
}

export type ProximityState =
  | 'IDLE'
  | 'DETECTED'
  | 'APPROACHING'
  | 'PROXIMITY_LOCKED'
  | 'COOLDOWN';

export interface ProximityIngestResult {
  deviceIdHash: string;
  state: ProximityState;
  triggered: boolean;
  emaRssi: number;
  windowMinEma: number;
  deltaDbm: number;
  beacon: DecodedBleBeacon;
}

export interface BleProximityEngineOptions {
  selfDeviceId?: string;
  emaAlpha?: number;
  windowMs?: number;
  silenceTimeoutMs?: number;
  approachDeltaDbm?: number;
  approachMinRssiDbm?: number;
  lockRssiDbm?: number;
  lockHoldMs?: number;
  cooldownMs?: number;
}

export function computeDeviceIdHashBytes(deviceId: string): Buffer {
  return crypto.createHash('sha256').update(deviceId, 'utf8').digest().subarray(0, 6);
}

export function computeDeviceIdHashHex(deviceId: string): string {
  return computeDeviceIdHashBytes(deviceId).toString('hex');
}

function parseIpv4Octets(ip?: string): [number, number, number, number] | null {
  if (!ip) return null;
  const parts = ip.trim().split('.');
  if (parts.length !== 4) return null;
  const nums: number[] = [];
  for (const p of parts) {
    if (!/^\d{1,3}$/.test(p)) return null;
    const n = Number(p);
    if (!Number.isInteger(n) || n < 0 || n > 255) return null;
    nums.push(n);
  }
  if (nums[0] === 0 && nums[1] === 0 && nums[2] === 0 && nums[3] === 0) return null;
  return [nums[0], nums[1], nums[2], nums[3]];
}

export function encodeBleBeacon(opts: EncodeBleBeaconOptions): Buffer {
  const buf = Buffer.alloc(BLE_PAYLOAD_LEN, 0);
  const ipv4 = parseIpv4Octets(opts.lanIp);
  let flags = 0;
  if (opts.isPc) flags |= BLE_FLAG_IS_PC;
  if (opts.hasPairedPeers) flags |= BLE_FLAG_HAS_PAIRED;
  if (ipv4) flags |= BLE_FLAG_HAS_LAN_IPV4;

  buf[0] = BLE_MAGIC_0;
  buf[1] = BLE_MAGIC_1;
  buf[2] = flags & 0xff;

  const hash = computeDeviceIdHashBytes(opts.deviceId);
  hash.copy(buf, 3, 0, 6);

  const txPower = Math.max(-128, Math.min(127, Math.round(opts.txPower ?? BLE_DEFAULT_TX_POWER)));
  buf.writeInt8(txPower, 9);

  if (ipv4) {
    buf[10] = ipv4[0];
    buf[11] = ipv4[1];
    buf[12] = ipv4[2];
    buf[13] = ipv4[3];
  }

  buf.writeUInt16BE(Math.max(0, Math.min(65535, opts.httpPort | 0)), 14);
  const nonce = opts.nonce !== undefined ? opts.nonce : crypto.randomBytes(2).readUInt16BE(0);
  buf.writeUInt16BE(nonce & 0xffff, 16);
  return buf;
}

export function encodeBleBeaconHex(opts: EncodeBleBeaconOptions): string {
  return encodeBleBeacon(opts).toString('hex').toUpperCase();
}

export function decodeBleBeacon(input: Buffer | string): DecodedBleBeacon | null {
  let buf: Buffer;
  if (typeof input === 'string') {
    const clean = input.trim();
    if (clean.length !== BLE_PAYLOAD_LEN * 2 || !/^[0-9a-fA-F]+$/.test(clean)) return null;
    buf = Buffer.from(clean, 'hex');
  } else {
    buf = input;
  }
  if (buf.length !== BLE_PAYLOAD_LEN) return null;
  if (buf[0] !== BLE_MAGIC_0 || buf[1] !== BLE_MAGIC_1) return null;

  const flags = buf[2];
  const isPc = (flags & BLE_FLAG_IS_PC) !== 0;
  const hasPairedPeers = (flags & BLE_FLAG_HAS_PAIRED) !== 0;
  const hasIpFlag = (flags & BLE_FLAG_HAS_LAN_IPV4) !== 0;
  const deviceIdHash = buf.subarray(3, 9).toString('hex').toLowerCase();
  const txPower = buf.readInt8(9);
  const ipNonZero = buf[10] !== 0 || buf[11] !== 0 || buf[12] !== 0 || buf[13] !== 0;
  const hasValidLanIpv4 = hasIpFlag && ipNonZero;
  const lanIp = hasValidLanIpv4 ? `${buf[10]}.${buf[11]}.${buf[12]}.${buf[13]}` : '';
  const httpPort = buf.readUInt16BE(14);
  const nonce = buf.readUInt16BE(16);

  return {
    kind: isPc ? 'pc' : 'android',
    hasPairedPeers,
    hasValidLanIpv4,
    deviceIdHash,
    txPower,
    lanIp,
    httpPort,
    nonce,
  };
}

interface PeerTrack {
  state: ProximityState;
  emaRssi: number | null;
  samples: Array<{ ts: number; ema: number }>;
  lastSeenMs: number;
  lockHoldStartMs: number | null;
  cooldownUntilMs: number;
}

export class BleProximityEngine {
  private readonly selfHash: string | null;
  private readonly emaAlpha: number;
  private readonly windowMs: number;
  private readonly silenceTimeoutMs: number;
  private readonly approachDeltaDbm: number;
  private readonly approachMinRssiDbm: number;
  private readonly lockRssiDbm: number;
  private readonly lockHoldMs: number;
  private readonly cooldownMs: number;
  private readonly tracks = new Map<string, PeerTrack>();

  constructor(opts: BleProximityEngineOptions = {}) {
    this.selfHash = opts.selfDeviceId ? computeDeviceIdHashHex(opts.selfDeviceId) : null;
    this.emaAlpha = opts.emaAlpha ?? 0.35;
    this.windowMs = opts.windowMs ?? 1800;
    this.silenceTimeoutMs = opts.silenceTimeoutMs ?? 6000;
    this.approachDeltaDbm = opts.approachDeltaDbm ?? 8.0;
    this.approachMinRssiDbm = opts.approachMinRssiDbm ?? -62.0;
    this.lockRssiDbm = opts.lockRssiDbm ?? -48.0;
    this.lockHoldMs = opts.lockHoldMs ?? 450;
    this.cooldownMs = opts.cooldownMs ?? 60_000;
  }

  public getState(deviceIdHash: string, nowMs = Date.now()): ProximityState {
    const t = this.tracks.get(deviceIdHash.toLowerCase());
    if (!t) return 'IDLE';
    if (t.state === 'COOLDOWN') {
      return nowMs < t.cooldownUntilMs ? 'COOLDOWN' : 'IDLE';
    }
    if (nowMs - t.lastSeenMs > this.silenceTimeoutMs) return 'IDLE';
    return t.state;
  }

  public triggerCooldown(deviceIdHash: string, nowMs = Date.now()): void {
    const key = deviceIdHash.toLowerCase();
    const t = this.tracks.get(key) ?? {
      state: 'IDLE' as ProximityState,
      emaRssi: null,
      samples: [],
      lastSeenMs: nowMs,
      lockHoldStartMs: null,
      cooldownUntilMs: 0,
    };
    t.state = 'COOLDOWN';
    t.cooldownUntilMs = nowMs + this.cooldownMs;
    t.lockHoldStartMs = null;
    t.samples = [];
    t.lastSeenMs = nowMs;
    this.tracks.set(key, t);
  }

  public clearCooldown(deviceIdHash: string): void {
    const key = deviceIdHash.toLowerCase();
    const t = this.tracks.get(key);
    if (t && t.state === 'COOLDOWN') {
      this.tracks.delete(key);
    }
  }

  public prune(nowMs = Date.now()): void {
    for (const [key, t] of this.tracks.entries()) {
      if (t.state === 'COOLDOWN') {
        if (nowMs >= t.cooldownUntilMs) this.tracks.delete(key);
      } else if (nowMs - t.lastSeenMs > this.silenceTimeoutMs) {
        this.tracks.delete(key);
      }
    }
  }

  public ingest(
    beacon: DecodedBleBeacon,
    rssi: number,
    nowMs = Date.now()
  ): ProximityIngestResult | null {
    const key = beacon.deviceIdHash.toLowerCase();
    if (this.selfHash && key === this.selfHash) return null;
    if (!Number.isFinite(rssi) || rssi >= 0 || rssi < -120) return null;

    let t = this.tracks.get(key);
    if (!t) {
      t = {
        state: 'IDLE',
        emaRssi: null,
        samples: [],
        lastSeenMs: nowMs,
        lockHoldStartMs: null,
        cooldownUntilMs: 0,
      };
      this.tracks.set(key, t);
    }

    if (t.state === 'COOLDOWN') {
      if (nowMs < t.cooldownUntilMs) {
        const ema = t.emaRssi === null ? rssi : this.emaAlpha * rssi + (1 - this.emaAlpha) * t.emaRssi;
        t.emaRssi = ema;
        t.lastSeenMs = nowMs;
        return {
          deviceIdHash: key,
          state: 'COOLDOWN',
          triggered: false,
          emaRssi: ema,
          windowMinEma: ema,
          deltaDbm: 0,
          beacon,
        };
      }
      t.state = 'IDLE';
      t.emaRssi = null;
      t.samples = [];
      t.lockHoldStartMs = null;
      t.cooldownUntilMs = 0;
    } else if (t.state !== 'IDLE' && nowMs - t.lastSeenMs > this.silenceTimeoutMs) {
      t.state = 'IDLE';
      t.emaRssi = null;
      t.samples = [];
      t.lockHoldStartMs = null;
    }

    const ema = t.emaRssi === null ? rssi : this.emaAlpha * rssi + (1 - this.emaAlpha) * t.emaRssi;
    t.emaRssi = ema;
    t.lastSeenMs = nowMs;

    t.samples.push({ ts: nowMs, ema });
    const minTs = nowMs - this.windowMs;
    while (t.samples.length > 1 && t.samples[0].ts < minTs) {
      t.samples.shift();
    }

    let windowMinEma = ema;
    for (const s of t.samples) {
      if (s.ema < windowMinEma) windowMinEma = s.ema;
    }
    const deltaDbm = ema - windowMinEma;

    if (t.state === 'IDLE') {
      t.state = 'DETECTED';
      return {
        deviceIdHash: key,
        state: 'DETECTED',
        triggered: false,
        emaRssi: ema,
        windowMinEma,
        deltaDbm,
        beacon,
      };
    }

    if (t.state === 'DETECTED') {
      if (deltaDbm >= this.approachDeltaDbm && ema >= this.approachMinRssiDbm) {
        t.state = 'APPROACHING';
        t.lockHoldStartMs = ema >= this.lockRssiDbm ? nowMs : null;
      }
      return {
        deviceIdHash: key,
        state: t.state,
        triggered: false,
        emaRssi: ema,
        windowMinEma,
        deltaDbm,
        beacon,
      };
    }

    if (t.state === 'APPROACHING') {
      if (ema < this.approachMinRssiDbm - 6) {
        t.state = 'DETECTED';
        t.lockHoldStartMs = null;
      } else if (ema >= this.lockRssiDbm) {
        if (t.lockHoldStartMs === null) {
          t.lockHoldStartMs = nowMs;
        }
        if (nowMs - t.lockHoldStartMs >= this.lockHoldMs) {
          t.state = 'COOLDOWN';
          t.cooldownUntilMs = nowMs + this.cooldownMs;
          t.lockHoldStartMs = null;
          t.samples = [];
          return {
            deviceIdHash: key,
            state: 'PROXIMITY_LOCKED',
            triggered: true,
            emaRssi: ema,
            windowMinEma,
            deltaDbm,
            beacon,
          };
        }
      } else {
        t.lockHoldStartMs = null;
      }
    }

    return {
      deviceIdHash: key,
      state: t.state,
      triggered: false,
      emaRssi: ema,
      windowMinEma,
      deltaDbm,
      beacon,
    };
  }
}
