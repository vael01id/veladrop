import type { EnrichedDevice, TransferVia } from '../../shared/ipc';

export function hexToRgb01(hex: string): [number, number, number] {
  const clean = (hex || '#38BDF8').replace('#', '');
  const full =
    clean.length === 3
      ? clean
          .split('')
          .map((c) => c + c)
          .join('')
      : clean.padEnd(6, '0').slice(0, 6);
  const num = parseInt(full, 16);
  if (Number.isNaN(num)) return [0.22, 0.74, 0.97];
  return [((num >> 16) & 255) / 255, ((num >> 8) & 255) / 255, (num & 255) / 255];
}

export function formatBytes(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB'];
  const idx = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  const val = bytes / Math.pow(1024, idx);
  return `${val >= 10 || idx === 0 ? val.toFixed(0) : val.toFixed(1)} ${units[idx]}`;
}

export function formatDeviceStatus(dev: EnrichedDevice): {
  label: string;
  tone: 'ready' | 'always' | 'queue';
} {
  if (dev.alwaysOn) {
    const rtt = dev.probeRttMs ?? dev.rttMs;
    return {
      label: rtt !== null ? `Always-On · ${rtt}ms` : 'Always-On',
      tone: 'always',
    };
  }
  if (!dev.online) {
    return { label: 'Offline', tone: 'queue' };
  }
  const rtt = dev.probeRttMs ?? dev.rttMs;
  if (dev.route === 'lan') {
    return { label: rtt !== null ? `LAN · ${rtt}ms` : 'LAN Direct', tone: 'ready' };
  }
  if (dev.route === 'tailscale') {
    return { label: rtt !== null ? `Tailscale · ${rtt}ms` : 'Tailscale', tone: 'ready' };
  }
  return { label: 'Ready', tone: 'ready' };
}

export function formatViaBadge(via: TransferVia): string {
  switch (via) {
    case 'direct_lan':
      return 'LAN Direct';
    case 'direct_tailscale':
      return 'Tailscale';
    case 'homeserver_vault':
      return 'Sync Vault';
  }
}

export function formatRelativeTime(ts: number): string {
  const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diffSec < 10) return 'Just now';
  if (diffSec < 60) return `${diffSec}s ago`;
  const min = Math.floor(diffSec / 60);
  if (min < 60) return `${min}m ago`;
  const hr = Math.floor(min / 60);
  if (hr < 24) return `${hr}h ago`;
  return `${Math.floor(hr / 24)}d ago`;
}
