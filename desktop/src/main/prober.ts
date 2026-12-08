import net from 'node:net';
import type { DeviceRecord, EnrichedDevice, PeerRoute } from '../shared/ipc';

function tcpProbe(host: string, port: number, timeoutMs = 800): Promise<number | null> {
  return new Promise((resolve) => {
    if (!host || !port) {
      resolve(null);
      return;
    }
    const start = Date.now();
    const socket = net.createConnection({ host, port });
    let done = false;

    const finish = (rtt: number | null) => {
      if (done) return;
      done = true;
      socket.destroy();
      resolve(rtt);
    };

    socket.setTimeout(timeoutMs);
    socket.on('connect', () => finish(Math.max(1, Date.now() - start)));
    socket.on('timeout', () => finish(null));
    socket.on('error', () => finish(null));
  });
}

export class PeerProber {
  private cache = new Map<string, { route: PeerRoute; rttMs: number | null; probedAt: number }>();

  public clearCache(): void {
    this.cache.clear();
  }

  public async probeDevices(devices: DeviceRecord[], selfId: string): Promise<EnrichedDevice[]> {
    return Promise.all(
      devices.map(async (dev): Promise<EnrichedDevice> => {
        if (dev.deviceId === selfId) {
          return { ...dev, route: 'lan', probeRttMs: 0 };
        }
        if (
          !dev.online &&
          !dev.alwaysOn &&
          !(dev.paired && (dev.tailscaleIp || dev.lanIp) && dev.httpPort)
        ) {
          return { ...dev, route: 'offline', probeRttMs: null };
        }

        const cached = this.cache.get(dev.deviceId);
        if (cached && Date.now() - cached.probedAt < 8000) {
          const cachedOnline =
            cached.route === 'lan' || cached.route === 'tailscale' ? true : dev.online;
          return { ...dev, online: cachedOnline, route: cached.route, probeRttMs: cached.rttMs };
        }

        const lanRtt = await tcpProbe(dev.lanIp, dev.httpPort, 650);
        if (lanRtt !== null) {
          this.cache.set(dev.deviceId, { route: 'lan', rttMs: lanRtt, probedAt: Date.now() });
          return { ...dev, online: true, route: 'lan', probeRttMs: lanRtt };
        }

        const tsRtt = await tcpProbe(dev.tailscaleIp, dev.httpPort, 4000);
        if (tsRtt !== null) {
          this.cache.set(dev.deviceId, { route: 'tailscale', rttMs: tsRtt, probedAt: Date.now() });
          return { ...dev, online: true, route: 'tailscale', probeRttMs: tsRtt };
        }

        const fallbackRoute: PeerRoute = dev.alwaysOn ? 'vault' : 'offline';
        this.cache.set(dev.deviceId, { route: fallbackRoute, rttMs: null, probedAt: Date.now() });
        return { ...dev, online: dev.alwaysOn ? dev.online : false, route: fallbackRoute, probeRttMs: null };
      })
    );
  }

  public enrichCached(devices: DeviceRecord[], selfId: string): EnrichedDevice[] {
    return devices.map((dev) => {
      if (dev.deviceId === selfId) return { ...dev, route: 'lan', probeRttMs: 0 };
      const cached = this.cache.get(dev.deviceId);
      if (dev.alwaysOn) {
        return { ...dev, route: cached?.route ?? 'vault', probeRttMs: cached?.rttMs ?? dev.rttMs };
      }
      if (!dev.online) {
        if (
          dev.paired &&
          cached &&
          (cached.route === 'lan' || cached.route === 'tailscale') &&
          Date.now() - cached.probedAt < 15000
        ) {
          return { ...dev, online: true, route: cached.route, probeRttMs: cached.rttMs };
        }
        return { ...dev, route: 'offline', probeRttMs: null };
      }
      return {
        ...dev,
        route: cached?.route ?? 'lan',
        probeRttMs: cached?.rttMs ?? dev.rttMs,
      };
    });
  }
}
