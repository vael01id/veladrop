import type { ReactNode } from 'react';
import type { EnrichedDevice, UpdateStateSnapshot } from '../../../shared/ipc';

export type TrayView = 'main' | 'settings' | 'connect' | 'activity';
export type SettingsCategory = 'general' | 'transfer' | 'continuity' | 'sound' | 'advanced';
export type AppearancePref = 'auto' | 'dark' | 'light';

export function isTimestampToday(ts: number): boolean {
  const now = new Date();
  const startOfDay = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  return ts >= startOfDay;
}

export interface NavRow {
  key: string;
  kind: 'paired-online' | 'nearby' | 'quick-files' | 'quick-clipboard' | 'quick-downloads';
  device?: EnrichedDevice;
}

export interface ActionMenuItem {
  id: string;
  label: string;
  icon: ReactNode;
  badge?: string;
  dividerBefore?: boolean;
  onSelect: () => void;
}

export const APPEARANCE_STORAGE_KEY = 'vela.tray.appearance';

export function readUrlQueryParam(name: string): string | null {
  try {
    const searchParams = new URLSearchParams(window.location.search);
    const fromSearch = searchParams.get(name);
    if (fromSearch !== null) return fromSearch;
    const hash = window.location.hash || '';
    const qIdx = hash.indexOf('?');
    if (qIdx >= 0) {
      return new URLSearchParams(hash.slice(qIdx + 1)).get(name);
    }
  } catch {
    // Ignore malformed query
  }
  return null;
}

export function readStoredAppearance(): AppearancePref {
  try {
    const raw = window.localStorage.getItem(APPEARANCE_STORAGE_KEY);
    if (raw === 'auto' || raw === 'dark' || raw === 'light') return raw;
  } catch {
    // Ignore storage restriction
  }
  return 'dark';
}

export function normalizeFsPath(p?: string | null): string {
  return (p || '')
    .trim()
    .replace(/[\\/]+/g, '\\')
    .replace(/\\+$/, '')
    .toLowerCase();
}

export function formatCompactDropDir(fullPath?: string | null): string {
  const clean = (fullPath || '').trim().replace(/[\\/]+$/, '');
  if (!clean) return 'Downloads\\Vela';
  const userMatch = clean.match(/^[A-Za-z]:\\Users\\[^\\]+\\(.+)$/i);
  if (userMatch && userMatch[1]) {
    return userMatch[1];
  }
  if (clean.length <= 28) return clean;
  const parts = clean.split(/[\\/]/).filter(Boolean);
  if (parts.length >= 3) {
    return `${parts[0]}\\…\\${parts[parts.length - 2]}\\${parts[parts.length - 1]}`;
  }
  return clean;
}

export function formatCountdown(expiresAt: number | null, nowMs: number): string | null {
  if (!expiresAt) return null;
  const sec = Math.max(0, Math.ceil((expiresAt - nowMs) / 1000));
  if (sec <= 0) return null;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}

export function normalizeVersionString(raw?: string | null): string {
  return (raw || '').trim().replace(/^v/i, '');
}

export function formatVersionTag(raw?: string | null): string {
  const clean = normalizeVersionString(raw);
  return clean ? `v${clean}` : '';
}

export function shouldShowUpdateBanner(
  updateState?: UpdateStateSnapshot | null,
  localDismissedVersion?: string | null
): boolean {
  if (!updateState) return false;
  if (
    updateState.status === 'downloading' ||
    updateState.status === 'verifying' ||
    updateState.status === 'ready_to_install'
  ) {
    return true;
  }
  if (updateState.status !== 'available') return false;
  const latest = normalizeVersionString(updateState.latestVersion);
  if (!latest) return false;
  const dismissed = normalizeVersionString(updateState.dismissedVersion);
  const localDismissed = normalizeVersionString(localDismissedVersion);
  return dismissed !== latest && localDismissed !== latest;
}
