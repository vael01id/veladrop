import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { PORTS, type PairedDeviceRecord } from '../shared/ipc';

export type FileCategory =
  | 'Images'
  | 'Videos'
  | 'Audio'
  | 'Documents'
  | 'Archives'
  | 'Apps'
  | 'Others';

const IMAGE_EXTS = new Set([
  '.jpg',
  '.jpeg',
  '.png',
  '.webp',
  '.gif',
  '.bmp',
  '.heic',
  '.heif',
  '.svg',
  '.ico',
  '.avif',
  '.tiff',
  '.arw',
  '.dng',
  '.cr2',
  '.cr3',
  '.nef',
  '.raf',
  '.orf',
  '.rw2',
  '.pef',
  '.srw',
  '.raw',
]);
const VIDEO_EXTS = new Set([
  '.mp4',
  '.mov',
  '.mkv',
  '.webm',
  '.avi',
  '.m4v',
  '.3gp',
  '.flv',
  '.wmv',
  '.mts',
  '.m2ts',
  '.ts',
  '.mpg',
  '.mpeg',
  '.mxf',
]);
const AUDIO_EXTS = new Set(['.mp3', '.wav', '.flac', '.m4a', '.aac', '.ogg', '.opus', '.wma']);
const DOCUMENT_EXTS = new Set([
  '.pdf',
  '.doc',
  '.docx',
  '.xls',
  '.xlsx',
  '.ppt',
  '.pptx',
  '.txt',
  '.md',
  '.csv',
  '.json',
  '.xml',
  '.rtf',
  '.odt',
  '.ods',
  '.odp',
  '.epub',
  '.log',
  '.yaml',
  '.yml',
]);
const ARCHIVE_EXTS = new Set([
  '.zip',
  '.rar',
  '.7z',
  '.tar',
  '.gz',
  '.tgz',
  '.bz2',
  '.xz',
  '.iso',
]);
const APP_EXTS = new Set([
  '.apk',
  '.apks',
  '.xapk',
  '.exe',
  '.msi',
  '.msix',
  '.dmg',
  '.deb',
  '.rpm',
  '.appimage',
]);

export function classifyFileCategory(filename: string, mime?: string): FileCategory {
  const ext = path.extname(filename || '').toLowerCase();
  const cleanMime = (mime || '').split(';')[0].trim().toLowerCase();

  if (IMAGE_EXTS.has(ext) || cleanMime.startsWith('image/')) return 'Images';
  if (VIDEO_EXTS.has(ext) || cleanMime.startsWith('video/')) return 'Videos';
  if (AUDIO_EXTS.has(ext) || cleanMime.startsWith('audio/')) return 'Audio';
  if (ARCHIVE_EXTS.has(ext)) return 'Archives';
  if (APP_EXTS.has(ext)) return 'Apps';
  if (
    DOCUMENT_EXTS.has(ext) ||
    cleanMime.startsWith('text/') ||
    cleanMime === 'application/pdf' ||
    cleanMime === 'application/rtf' ||
    cleanMime === 'application/json' ||
    cleanMime === 'application/xml' ||
    cleanMime === 'application/msword' ||
    cleanMime === 'application/vnd.ms-excel' ||
    cleanMime === 'application/vnd.ms-powerpoint' ||
    cleanMime.includes('officedocument') ||
    cleanMime.includes('opendocument')
  ) {
    return 'Documents';
  }
  if (
    cleanMime === 'application/zip' ||
    cleanMime === 'application/x-7z-compressed' ||
    cleanMime === 'application/vnd.rar' ||
    cleanMime === 'application/gzip' ||
    cleanMime === 'application/x-tar'
  ) {
    return 'Archives';
  }
  if (
    cleanMime === 'application/vnd.android.package-archive' ||
    cleanMime === 'application/x-msdownload' ||
    cleanMime === 'application/x-msi'
  ) {
    return 'Apps';
  }
  return 'Others';
}

export interface DesktopConfig {
  token: string;
  deviceId: string;
  name: string;
  kind: 'pc';
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  httpsPort: number;
  accentColor: string;
  signalingUrls: string[];
  vaultUrls: string[];
  dropDir: string;
  autoClipboardSync: boolean;
  autoOpenReceived: boolean;
  sortByCategory: boolean;
  bleProximityEnabled: boolean;
  startOnLogin: boolean;
  activeTargetId: string | null;
  configPath: string;
  pairedPath: string;
  tlsCertPath: string;
  tlsKeyPath: string;
}

interface StoredConfig {
  token?: string;
  deviceId?: string;
  name?: string;
  lanIp?: string;
  tailscaleIp?: string;
  httpPort?: number;
  accentColor?: string;
  signalingUrls?: string[];
  vaultUrls?: string[];
  dropDir?: string;
  autoClipboardSync?: boolean;
  autoOpenReceived?: boolean;
  sortByCategory?: boolean;
  bleProximityEnabled?: boolean;
  startOnLogin?: boolean;
  activeTargetId?: string | null;
}

export function isTailscaleIp(ip: string): boolean {
  const parts = ip.trim().split('.').map(Number);
  return (
    parts.length === 4 &&
    parts.every((n) => Number.isInteger(n) && n >= 0 && n <= 255) &&
    parts[0] === 100 &&
    parts[1] >= 64 &&
    parts[1] <= 127
  );
}

export function isGenuineLanIp(ip: string): boolean {
  const clean = (ip || '').trim();
  if (!clean || isTailscaleIp(clean)) return false;
  const parts = clean.split('.').map(Number);
  if (parts.length !== 4 || !parts.every((n) => Number.isInteger(n) && n >= 0 && n <= 255)) {
    return false;
  }
  const [a, b] = parts;
  if (a === 127 || a === 0 || (a === 169 && b === 254)) return false;
  if (a === 192 && b === 168) return true;
  if (a === 10) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  return false;
}

export function isVirtualAdapter(name: string): boolean {
  return /vethernet|wsl|docker|hyper-v|vmware|virtualbox|utun|vgate|tailscale|loopback|nordlynx|zerotier|wireguard|wintun|openvpn|hamachi|radmin|bluetooth|tap-windows|\bwg\d*\b/i.test(
    name
  );
}

export function detectLocalIps(): { lanIp: string; tailscaleIp: string } {
  const nets = os.networkInterfaces();
  let preferredLan = '';
  let fallbackLan = '';
  let tailscaleIp = '';

  for (const [iface, entries] of Object.entries(nets)) {
    if (!entries) continue;
    for (const entry of entries) {
      if (entry.family !== 'IPv4' || entry.internal) continue;
      const ip = entry.address;

      if (isTailscaleIp(ip)) {
        if (!tailscaleIp || /tailscale/i.test(iface)) {
          tailscaleIp = ip;
        }
        continue;
      }

      if (ip.startsWith('169.254.')) continue;

      if (!isVirtualAdapter(iface)) {
        if (ip.startsWith('192.168.')) {
          preferredLan = ip;
        } else if (!fallbackLan && (ip.startsWith('10.') || ip.startsWith('172.'))) {
          fallbackLan = ip;
        }
      }
    }
  }

  return {
    lanIp: preferredLan || fallbackLan || '',
    tailscaleIp,
  };
}

export function loadConfig(): DesktopConfig {
  const appDataDir =
    process.env.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming');
  const legacyDir = path.join(appDataDir, 'FluxBeam');
  const configDir = path.join(appDataDir, 'Vela');
  const configPath = path.join(configDir, 'config.json');
  const pairedPath = path.join(configDir, 'paired.json');
  const defaultDropDir = path.join(os.homedir(), 'Downloads', 'Vela');

  // One-time auto-migration from legacy %APPDATA%\FluxBeam -> %APPDATA%\Vela
  if (!fs.existsSync(configDir) && fs.existsSync(legacyDir)) {
    try {
      fs.mkdirSync(configDir, { recursive: true });
      const legacyPaired = path.join(legacyDir, 'paired.json');
      if (fs.existsSync(legacyPaired)) {
        fs.copyFileSync(legacyPaired, pairedPath);
      }
      const legacyConfig = path.join(legacyDir, 'config.json');
      if (fs.existsSync(legacyConfig)) {
        try {
          const parsed = JSON.parse(fs.readFileSync(legacyConfig, 'utf8')) as StoredConfig;
          if (parsed.dropDir && /[\\/]Downloads[\\/]FluxBeam[\\/]?$/i.test(parsed.dropDir.trim())) {
            parsed.dropDir = defaultDropDir;
          }
          fs.writeFileSync(configPath, JSON.stringify(parsed, null, 2), 'utf8');
        } catch {
          fs.copyFileSync(legacyConfig, configPath);
        }
      }
    } catch {
      // Non-fatal migration error; fresh config created below
    }
  }

  let stored: StoredConfig = {};
  try {
    if (fs.existsSync(configPath)) {
      stored = JSON.parse(fs.readFileSync(configPath, 'utf8')) as StoredConfig;
    }
  } catch {
    stored = {};
  }

  let dirty = false;
  let deviceId = stored.deviceId?.trim() || '';
  if (!deviceId) {
    deviceId = `pc-${crypto.randomBytes(4).toString('hex')}`;
    stored.deviceId = deviceId;
    dirty = true;
  }

  let name = stored.name?.trim() || '';
  if (!name) {
    name = os.hostname() || 'Windows PC';
    stored.name = name;
    dirty = true;
  }

  const detected = detectLocalIps();
  const token =
    (stored.token && stored.token.trim()) ||
    (process.env.VELA_TOKEN && process.env.VELA_TOKEN.trim()) ||
    '';

  const dropDir = stored.dropDir?.trim() || defaultDropDir;
  try {
    fs.mkdirSync(dropDir, { recursive: true });
  } catch {
    // Fallback created later if unavailable
  }

  if (dirty) {
    saveUserPreference(configPath, { deviceId, name });
  }

  const httpPort = stored.httpPort || PORTS.desktop;
  const httpsPort = httpPort + PORTS.httpsPortOffset;
  const dataDir = path.dirname(configPath);
  const tlsCertPath = path.join(dataDir, 'tls-cert.pem');
  const tlsKeyPath = path.join(dataDir, 'tls-key.pem');

  return {
    token,
    deviceId,
    name,
    kind: 'pc',
    lanIp: stored.lanIp?.trim() || detected.lanIp,
    tailscaleIp: stored.tailscaleIp?.trim() || detected.tailscaleIp,
    httpPort,
    httpsPort,
    accentColor: stored.accentColor || '#0A59F7',
    signalingUrls: Array.isArray(stored.signalingUrls) ? stored.signalingUrls.filter(Boolean) : [],
    vaultUrls: Array.isArray(stored.vaultUrls) ? stored.vaultUrls.filter(Boolean) : [],
    dropDir,
    autoClipboardSync: stored.autoClipboardSync !== false,
    autoOpenReceived: stored.autoOpenReceived !== false,
    sortByCategory: stored.sortByCategory !== false,
    bleProximityEnabled: stored.bleProximityEnabled !== false,
    startOnLogin: stored.startOnLogin === true,
    activeTargetId: stored.activeTargetId ?? null,
    configPath,
    pairedPath,
    tlsCertPath,
    tlsKeyPath,
  };
}

export function loadPairedDevices(pairedPath: string): PairedDeviceRecord[] {
  try {
    if (!fs.existsSync(pairedPath)) return [];
    const raw = JSON.parse(fs.readFileSync(pairedPath, 'utf8'));
    if (!Array.isArray(raw)) return [];
    return raw.filter(
      (item): item is PairedDeviceRecord =>
        item &&
        typeof item.deviceId === 'string' &&
        typeof item.sharedSecret === 'string' &&
        item.deviceId.length > 0 &&
        item.sharedSecret.length > 0
    );
  } catch {
    return [];
  }
}

export function savePairedDevices(pairedPath: string, list: PairedDeviceRecord[]): void {
  try {
    fs.mkdirSync(path.dirname(pairedPath), { recursive: true });
    fs.writeFileSync(pairedPath, JSON.stringify(list, null, 2), 'utf8');
  } catch {
    // Ignore non-fatal write error
  }
}

export function saveUserPreference(configPath: string, patch: Partial<StoredConfig>): void {
  try {
    fs.mkdirSync(path.dirname(configPath), { recursive: true });
    let current: StoredConfig = {};
    if (fs.existsSync(configPath)) {
      current = JSON.parse(fs.readFileSync(configPath, 'utf8')) as StoredConfig;
    }
    fs.writeFileSync(configPath, JSON.stringify({ ...current, ...patch }, null, 2), 'utf8');
  } catch {
    // Ignore non-fatal preference write failure
  }
}

export function sanitizeFilename(raw: string): string {
  const base = path.basename(raw || 'beam-file').replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').trim();
  if (!base || base === '.' || base === '..') return `beam-${Date.now()}.bin`;
  return base.slice(0, 180);
}

export function uniqueFilePath(dir: string, filename: string): { finalName: string; finalPath: string } {
  fs.mkdirSync(dir, { recursive: true });
  const safe = sanitizeFilename(filename);
  const ext = path.extname(safe);
  const stem = ext ? safe.slice(0, -ext.length) : safe;

  let candidate = safe;
  let fullPath = path.join(dir, candidate);
  let idx = 1;
  while (fs.existsSync(fullPath)) {
    candidate = `${stem} (${idx})${ext}`;
    fullPath = path.join(dir, candidate);
    idx += 1;
  }
  return { finalName: candidate, finalPath: fullPath };
}
