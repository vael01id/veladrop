import dgram from 'node:dgram';
import { EventEmitter } from 'node:events';
import os from 'node:os';
import {
  DISCOVERY_MULTICAST_ADDR,
  PORTS,
  normalizeCertFingerprint,
  type DeviceRecord,
  type DiscoveryBeacon,
} from '../shared/ipc';
import { detectLocalIps, isVirtualAdapter, type DesktopConfig } from './config';

function computeBroadcastAddresses(): string[] {
  const targets = new Set<string>(['255.255.255.255', DISCOVERY_MULTICAST_ADDR]);
  const nets = os.networkInterfaces();
  for (const [iface, entries] of Object.entries(nets)) {
    if (!entries || isVirtualAdapter(iface)) continue;
    for (const entry of entries) {
      if (entry.family !== 'IPv4' || entry.internal || !entry.netmask) continue;
      if (entry.address.startsWith('169.254.')) continue;
      const ipParts = entry.address.split('.').map(Number);
      const maskParts = entry.netmask.split('.').map(Number);
      if (ipParts.length === 4 && maskParts.length === 4) {
        const bcast = ipParts.map((oct, i) => (oct | (~maskParts[i] & 255)) & 255).join('.');
        targets.add(bcast);
      }
    }
  }
  return Array.from(targets);
}

export class LanDiscovery extends EventEmitter {
  private socket: dgram.Socket | null = null;
  private beaconTimer: NodeJS.Timeout | null = null;
  private pruneTimer: NodeJS.Timeout | null = null;
  private sweepTimer: NodeJS.Timeout | null = null;
  private peers = new Map<string, DeviceRecord>();
  private lastUnicastReply = new Map<string, number>();
  private sweepRunning = false;
  public active = false;

  constructor(
    private readonly config: DesktopConfig,
    private readonly certFingerprint: string = '',
    private readonly getGuestStatus: () => { active: boolean; expiresInSec: number } = () => ({
      active: false,
      expiresInSec: 0,
    })
  ) {
    super();
  }

  public start(): void {
    if (this.socket) return;
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    this.socket = sock;

    sock.on('error', (err) => {
      console.warn('[Vela] UDP discovery socket warning:', err.message);
    });

    sock.on('message', (buf, rinfo) => {
      this.handlePacket(buf, rinfo.address);
    });

    sock.bind(PORTS.discoveryUdp, () => {
      try {
        sock.setBroadcast(true);
      } catch {
        // Ignore broadcast flag errors
      }
      const lanIp = detectLocalIps().lanIp || this.config.lanIp;
      try {
        sock.setMulticastTTL(2);
        if (lanIp) {
          sock.setMulticastInterface(lanIp);
          sock.addMembership(DISCOVERY_MULTICAST_ADDR, lanIp);
        } else {
          sock.addMembership(DISCOVERY_MULTICAST_ADDR);
        }
      } catch {
        // Multicast membership optional if LAN broadcast/unicast works
      }
      this.active = true;
      this.emit('status', true);
      this.scanNow();
      this.beaconTimer = setInterval(() => this.sendPeriodicBeacons(), 2200);
      this.pruneTimer = setInterval(() => this.pruneStalePeers(), 3000);
      this.sweepTimer = setInterval(() => {
        if (this.peers.size === 0) void this.sweepLocalSubnet();
      }, 12_000);
      console.log(`[Vela] LAN auto-discovery listening on UDP :${PORTS.discoveryUdp} (${lanIp || '0.0.0.0'})`);
    });
  }

  public stop(): void {
    this.active = false;
    if (this.beaconTimer) {
      clearInterval(this.beaconTimer);
      this.beaconTimer = null;
    }
    if (this.pruneTimer) {
      clearInterval(this.pruneTimer);
      this.pruneTimer = null;
    }
    if (this.sweepTimer) {
      clearInterval(this.sweepTimer);
      this.sweepTimer = null;
    }
    if (this.socket) {
      try {
        this.socket.close();
      } catch {
        // Ignore
      }
      this.socket = null;
    }
    this.peers.clear();
    this.lastUnicastReply.clear();
  }

  public scanNow(): void {
    this.sendPacket('vela_probe');
    this.sendPacket('vela_beacon');
    void this.sweepLocalSubnet();
  }

  public getDiscoveredPeers(): DeviceRecord[] {
    return Array.from(this.peers.values());
  }

  private buildBeacon(type: 'vela_beacon' | 'vela_probe'): DiscoveryBeacon {
    const ips = detectLocalIps();
    if (ips.lanIp) this.config.lanIp = ips.lanIp;
    if (ips.tailscaleIp) this.config.tailscaleIp = ips.tailscaleIp;
    const guest = this.getGuestStatus();
    return {
      type,
      deviceId: this.config.deviceId,
      name: this.config.name,
      kind: this.config.kind,
      lanIp: this.config.lanIp,
      tailscaleIp: this.config.tailscaleIp,
      httpPort: this.config.httpPort,
      httpsPort: this.config.httpsPort,
      ...(this.certFingerprint ? { certFingerprint: this.certFingerprint } : {}),
      ...(guest.active
        ? { guestMode: true, guestExpiresInSec: Math.max(0, Math.round(guest.expiresInSec)) }
        : { guestMode: false }),
      accentColor: this.config.accentColor,
      ts: Date.now(),
    };
  }

  private sendPeriodicBeacons(): void {
    this.sendPacket('vela_beacon');
    // Unicast directly to known peers too so AP multicast/broadcast power-save filters never drop presence
    for (const dev of this.peers.values()) {
      if (dev.lanIp) {
        this.sendPacket('vela_beacon', dev.lanIp);
      }
    }
  }

  private sendPacket(type: 'vela_beacon' | 'vela_probe', unicastIp?: string): void {
    if (!this.socket) return;
    const payload = Buffer.from(JSON.stringify(this.buildBeacon(type)), 'utf8');
    const destinations = unicastIp ? [unicastIp] : computeBroadcastAddresses();
    for (const addr of destinations) {
      try {
        this.socket.send(payload, 0, payload.length, PORTS.discoveryUdp, addr);
      } catch {
        // Ignore per-interface send errors
      }
    }
  }

  // Fast unicast /24 subnet sweep: bypasses routers & APs that drop Wi-Fi broadcast/multicast
  private async sweepLocalSubnet(): Promise<void> {
    if (this.sweepRunning || !this.socket) return;
    const lanIp = detectLocalIps().lanIp || this.config.lanIp;
    const parts = lanIp.split('.');
    if (parts.length !== 4) return;
    const prefix = `${parts[0]}.${parts[1]}.${parts[2]}.`;
    const selfOctet = Number(parts[3]);

    this.sweepRunning = true;
    try {
      const payload = Buffer.from(JSON.stringify(this.buildBeacon('vela_probe')), 'utf8');
      for (let i = 1; i <= 254; i++) {
        if (!this.socket || !this.active) break;
        if (i === selfOctet) continue;
        try {
          this.socket.send(payload, 0, payload.length, PORTS.discoveryUdp, `${prefix}${i}`);
        } catch {
          // Ignore individual host errors
        }
        if (i % 32 === 0) {
          await new Promise((r) => setTimeout(r, 12));
        }
      }
    } finally {
      this.sweepRunning = false;
    }
  }

  private handlePacket(buf: Buffer, remoteIp: string): void {
    let msg: Partial<DiscoveryBeacon>;
    try {
      msg = JSON.parse(buf.toString('utf8')) as Partial<DiscoveryBeacon>;
    } catch {
      return;
    }
    if (msg.type !== 'vela_beacon' && msg.type !== 'vela_probe') return;
    if (!msg.deviceId || msg.deviceId === this.config.deviceId) return;
    if (!msg.httpPort || typeof msg.httpPort !== 'number') return;

    const cleanLanIp =
      (msg.lanIp && msg.lanIp !== '0.0.0.0' ? msg.lanIp : remoteIp) || remoteIp;
    const prev = this.peers.get(msg.deviceId);
    const now = Date.now();
    const msgFp = normalizeCertFingerprint(msg.certFingerprint);
    const msgHttpsPort =
      typeof msg.httpsPort === 'number' && msg.httpsPort > 0
        ? msg.httpsPort
        : prev?.httpsPort;

    const updated: DeviceRecord = {
      deviceId: msg.deviceId,
      name: (msg.name || msg.deviceId).slice(0, 48),
      kind: msg.kind === 'phone' || msg.kind === 'server' ? msg.kind : 'pc',
      online: true,
      lanIp: cleanLanIp,
      tailscaleIp: msg.tailscaleIp || prev?.tailscaleIp || '',
      httpPort: msg.httpPort,
      ...(msgHttpsPort ? { httpsPort: msgHttpsPort } : {}),
      ...(msgFp || prev?.certFingerprint ? { certFingerprint: msgFp || prev?.certFingerprint } : {}),
      ...(typeof msg.guestMode === 'boolean' ? { guestMode: msg.guestMode } : {}),
      ...(typeof msg.guestExpiresInSec === 'number' && msg.guestMode
        ? { guestExpiresInSec: Math.max(0, Math.round(msg.guestExpiresInSec)) }
        : {}),
      rttMs: prev?.rttMs ?? null,
      lastSeen: now,
      accentColor: msg.accentColor || '#0A59F7',
    };

    const changed =
      !prev ||
      prev.name !== updated.name ||
      prev.lanIp !== updated.lanIp ||
      prev.httpPort !== updated.httpPort ||
      Boolean(prev.guestMode) !== Boolean(updated.guestMode) ||
      !prev.online;
    this.peers.set(msg.deviceId, updated);

    // Always unicast reply to probes OR newly seen peers (guarantees 2-way discovery on asymmetric routers!)
    const lastReply = this.lastUnicastReply.get(msg.deviceId) || 0;
    if (remoteIp && (msg.type === 'vela_probe' || !prev || now - lastReply > 3000)) {
      this.lastUnicastReply.set(msg.deviceId, now);
      this.sendPacket('vela_beacon', remoteIp);
    }

    if (changed) {
      this.emit('peers', this.getDiscoveredPeers());
    }
  }

  private pruneStalePeers(): void {
    const now = Date.now();
    let changed = false;
    for (const [id, dev] of this.peers.entries()) {
      if (now - dev.lastSeen > 12_000) {
        this.peers.delete(id);
        this.lastUnicastReply.delete(id);
        changed = true;
      }
    }
    if (changed) {
      this.emit('peers', this.getDiscoveredPeers());
    }
  }
}
