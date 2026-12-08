import http from 'node:http';
import net from 'node:net';
import {
  PATHS,
  PORTS,
  normalizeCertFingerprint,
  type DeviceRecord,
  type EnrichedDevice,
  type PeerRoute,
} from '../shared/ipc';
import { pinnedHttpsGetJson } from './tls';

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

function httpHealthProbe(
  host: string,
  port: number,
  expectedDeviceId: string,
  timeoutMs = 800
): Promise<number | null> {
  return new Promise((resolve) => {
    if (!host || !port || !expectedDeviceId) {
      resolve(null);
      return;
    }
    const start = Date.now();
    let done = false;
    const finish = (rtt: number | null) => {
      if (done) return;
      done = true;
      resolve(rtt);
    };

    const req = http.get(
      {
        hostname: host,
        port,
        path: PATHS.health,
        timeout: timeoutMs,
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          if ((res.statusCode || 500) !== 200) {
            finish(null);
            return;
          }
          try {
            const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')) as {
              ok?: boolean;
              deviceId?: string;
            };
            if (parsed.ok === true && parsed.deviceId === expectedDeviceId) {
              finish(Math.max(1, Date.now() - start));
            } else {
              finish(null);
            }
          } catch {
            finish(null);
          }
        });
        res.on('error', () => finish(null));
      }
    );

    req.on('timeout', () => {
      req.destroy();
      finish(null);
    });
    req.on('error', () => finish(null));
  });
}

async function httpsPinnedHealthProbe(
  host: string,
  httpsPort: number,
  expectedDeviceId: string,
  expectedFingerprint: string,
  timeoutMs = 950
): Promise<number | null> {
  if (!host || !httpsPort || !expectedDeviceId || !expectedFingerprint) return null;
  const start = Date.now();
  try {
    const res = await pinnedHttpsGetJson<{ ok?: boolean; deviceId?: string }>(
      host,
      httpsPort,
      PATHS.health,
      expectedFingerprint,
      {},
      timeoutMs
    );
    if (res.status === 200 && res.data?.ok === true && res.data.deviceId === expectedDeviceId) {
      return Math.max(1, Date.now() - start);
    }
    return null;
  } catch {
    return null;
  }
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

        const pinnedFp = dev.paired ? normalizeCertFingerprint(dev.certFingerprint) : '';
        const httpsPort = dev.httpsPort || dev.httpPort + PORTS.httpsPortOffset;

        const probeHost = (host: string, timeoutMs: number): Promise<number | null> => {
          if (dev.alwaysOn && !dev.paired) {
            return tcpProbe(host, dev.httpPort, timeoutMs);
          }
          if (pinnedFp) {
            return httpsPinnedHealthProbe(host, httpsPort, dev.deviceId, pinnedFp, timeoutMs);
          }
          return httpHealthProbe(host, dev.httpPort, dev.deviceId, timeoutMs);
        };

        const lanRtt = await probeHost(dev.lanIp, 850);
        if (lanRtt !== null) {
          this.cache.set(dev.deviceId, { route: 'lan', rttMs: lanRtt, probedAt: Date.now() });
          return { ...dev, online: true, route: 'lan', probeRttMs: lanRtt };
        }

        const tsRtt = await probeHost(dev.tailscaleIp, 4000);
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
