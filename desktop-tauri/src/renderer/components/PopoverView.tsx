import {
  ArrowLeft,
  Check,
  ChevronRight,
  Clipboard,
  Copy,
  CornerDownLeft,
  FileText,
  Folder,
  FolderOpen,
  History,
  Image as ImageIcon,
  Laptop,
  Link2,
  Plus,
  QrCode,
  RefreshCw,
  Settings,
  Smartphone,
  Target,
  Trash2,
  Unlink,
  Upload,
  Video,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { DesktopStateSnapshot, EnrichedDevice, TransferHistoryItem } from '../../shared/ipc';
import { formatBytes, formatRelativeTime } from '../utils/format';

type TrayView = 'main' | 'settings' | 'connect' | 'activity';
type AppearancePref = 'auto' | 'dark' | 'light';

interface NavRow {
  key: string;
  kind: 'paired-online' | 'nearby' | 'quick-files' | 'quick-clipboard' | 'quick-downloads';
  device?: EnrichedDevice;
}

interface ActionMenuItem {
  id: string;
  label: string;
  icon: React.ReactNode;
  badge?: string;
  dividerBefore?: boolean;
  onSelect: () => void;
}

const APPEARANCE_STORAGE_KEY = 'vela.tray.appearance';

function readUrlQueryParam(name: string): string | null {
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

function readStoredAppearance(): AppearancePref {
  try {
    const raw = window.localStorage.getItem(APPEARANCE_STORAGE_KEY);
    if (raw === 'auto' || raw === 'dark' || raw === 'light') return raw;
  } catch {
    // Ignore storage restriction
  }
  return 'dark';
}

function normalizeFsPath(p?: string | null): string {
  return (p || '')
    .trim()
    .replace(/[\\/]+/g, '\\')
    .replace(/\\+$/, '')
    .toLowerCase();
}

function formatCompactDropDir(fullPath?: string | null): string {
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

function formatCountdown(expiresAt: number | null, nowMs: number): string | null {
  if (!expiresAt) return null;
  const sec = Math.max(0, Math.ceil((expiresAt - nowMs) / 1000));
  if (sec <= 0) return null;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}

function buildMockPreviewQrSvg(): string {
  // Deterministic 21x21 offline SVG pattern strictly for ?preview=mock QA visual capture
  const cells = [
    '111111101010101111111',
    '100000100101001000001',
    '101110101100101011101',
    '101110100011001011101',
    '101110101010101011101',
    '100000100100101000001',
    '111111101010101111111',
    '000000001101000000000',
    '101101110010110110101',
    '010010001101001001010',
    '110101101011010110011',
    '001010010100101001100',
    '101110101101011010110',
    '000000001010100101001',
    '111111100101101011010',
    '100000101010010100101',
    '101110101101101110110',
    '101110100010010001001',
    '101110101110101101101',
    '100000100101010010010',
    '111111101011001101011',
  ];
  const parts: string[] = [];
  for (let r = 0; r < cells.length; r += 1) {
    for (let c = 0; c < cells[r].length; c += 1) {
      if (cells[r][c] === '1') {
        parts.push(`M${c + 2},${r + 2}h1v1h-1z`);
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 25 25" shape-rendering="crispEdges"><rect width="25" height="25" fill="#F5F7FA"/><path fill="#14171E" d="${parts.join('')}"/></svg>`;
}

function buildMockPreviewState(
  base: DesktopStateSnapshot,
  webDropActive: boolean
): DesktopStateSnapshot {
  const now = Date.now();
  return {
    ...base,
    connectionState: 'connected',
    discoveryActive: true,
    selfDevice: {
      deviceId: 'mock-pc-self',
      name: 'MyBookHypeAMD',
      kind: 'pc',
      lanIp: '192.168.1.42',
      tailscaleIp: '100.91.173.67',
      httpPort: 3102,
      httpsPort: 3112,
      online: true,
      rttMs: 0,
      lastSeen: now,
      accentColor: '#CBD5E1',
    },
    devices: [
      {
        deviceId: 'mock-xiaomi',
        name: 'Xiaomi CPH2585',
        kind: 'phone',
        lanIp: '192.168.1.11',
        tailscaleIp: '100.105.204.104',
        httpPort: 3103,
        httpsPort: 3113,
        online: true,
        paired: true,
        rttMs: 4,
        lastSeen: now,
        accentColor: '#CBD5E1',
        route: 'lan',
        probeRttMs: 4,
      },
      {
        deviceId: 'mock-arch',
        name: 'Arch-Syid',
        kind: 'pc',
        lanIp: '192.168.1.58',
        tailscaleIp: '',
        httpPort: 3102,
        httpsPort: 3112,
        online: false,
        paired: true,
        rttMs: null,
        lastSeen: now - 3600_000,
        accentColor: '#8B95A5',
        route: 'offline',
        probeRttMs: null,
      },
      {
        deviceId: 'mock-vivo',
        name: 'Vivo V2322',
        kind: 'phone',
        lanIp: '192.168.1.74',
        tailscaleIp: '',
        httpPort: 3103,
        httpsPort: 3113,
        online: true,
        paired: false,
        rttMs: 9,
        lastSeen: now,
        accentColor: '#CBD5E1',
        route: 'lan',
        probeRttMs: 9,
      },
    ],
    pairedDeviceIds: ['mock-xiaomi', 'mock-arch'],
    activeTargetId: 'mock-xiaomi',
    pendingPairRequest: null,
    pendingGuestRequest: null,
    activeIncoming: null,
    activeIncomingBatch: null,
    activeOutgoing: null,
    activeOutgoingBatch: null,
    autoClipboardSync: true,
    autoOpenReceived: false,
    sortByCategory: true,
    bleProximityEnabled: true,
    startOnLogin: false,
    bleStatus: 'available',
    guestModeExpiresAt: null,
    webDrop: {
      active: webDropActive,
      url: 'http://192.168.1.42:3102/drop?pin=482910',
      pin: '482910',
      qrSvg: buildMockPreviewQrSvg(),
      expiresAt: now + 14 * 60 * 1000 + 38 * 1000,
      sharedFiles: [
        {
          id: 'mock-f1',
          name: 'Vela_Brand_Deck.pdf',
          sizeBytes: 3_420_000,
          mime: 'application/pdf',
        },
      ],
    },
    history: [
      {
        id: 'mock-h1',
        direction: 'in',
        peerId: 'mock-xiaomi',
        peerName: 'Xiaomi CPH2585',
        kind: 'image',
        filename: 'IMG_20261209_0814.jpg',
        sizeBytes: 3_460_000,
        via: 'direct_lan',
        savedPath: 'C:\\Users\\User\\Downloads\\Vela\\Images\\IMG_20261209_0814.jpg',
        savedFolder: 'Images',
        ok: true,
        timestamp: now - 120_000,
      },
      {
        id: 'mock-h2',
        direction: 'in',
        peerId: 'mock-xiaomi',
        peerName: 'Xiaomi CPH2585',
        kind: 'clipboard',
        filename: 'Clipboard text',
        textPreview: 'https://github.com/vael01id/veladrop',
        sizeBytes: 36,
        via: 'direct_lan',
        ok: true,
        timestamp: now - 420_000,
      },
    ],
    dropDir: base.dropDir || 'C:\\Users\\User\\Downloads\\Vela',
    defaultDropDir: base.defaultDropDir || 'C:\\Users\\User\\Downloads\\Vela',
  };
}

function VelaSailMark({ size = 20 }: { size?: number }) {
  return (
    <svg
      viewBox="0 0 100 100"
      width={size}
      height={size}
      className="tray-sail-svg"
      aria-hidden="true"
    >
      <path
        fill="currentColor"
        opacity="0.72"
        d="M 52.8,29.5 C 49.6,41.6 42.6,52.8 31.2,61.0 Q 21.8,62.4 13.8,66.8 C 20.6,56.2 37.2,42.8 52.8,29.5 Z"
      />
      <path
        fill="currentColor"
        d="M 58.6,17.2 C 72.4,25.0 81.8,41.2 79.2,57.8 Q 78.4,61.8 76.8,64.4 Q 59.2,58.8 39.8,60.6 C 51.4,51.4 59.0,36.6 58.6,17.2 Z"
      />
      <path
        fill="currentColor"
        opacity="0.88"
        d="M 9.6,76.8 Q 50.0,53.2 90.4,76.8 Q 50.0,61.4 9.6,76.8 Z"
      />
    </svg>
  );
}

function MonochromeSwitch({
  checked,
  disabled,
  size = 'md',
  label,
  onToggle,
}: {
  checked: boolean;
  disabled?: boolean;
  size?: 'sm' | 'md';
  label: string;
  onToggle: () => void;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      className={`tray-switch tray-switch-${size} ${checked ? 'is-on' : ''}`}
      onClick={(e) => {
        e.stopPropagation();
        if (!disabled) onToggle();
      }}
    >
      <span className="tray-switch-knob" />
    </button>
  );
}

function HistoryGlyph({ item }: { item: TransferHistoryItem }) {
  if (item.thumbBase64) {
    return (
      <img
        className="tray-hist-thumb"
        src={`data:image/jpeg;base64,${item.thumbBase64}`}
        alt=""
      />
    );
  }
  if (item.kind === 'clipboard') return <Clipboard size={15} />;
  if (item.kind === 'image') return <ImageIcon size={15} />;
  if (/\.(mp4|mkv|mov|webm|avi|m4v|mts|m2ts|mxf)$/i.test(item.filename)) {
    return <Video size={15} />;
  }
  return <FileText size={15} />;
}

export function PopoverView({ state: rawState }: { state: DesktopStateSnapshot }) {
  const isMockPreview = useMemo(() => readUrlQueryParam('preview') === 'mock', []);
  const initialQueryView = useMemo(() => readUrlQueryParam('view'), []);
  const queryTheme = useMemo(() => readUrlQueryParam('theme'), []);

  const state = useMemo(
    () => (isMockPreview ? buildMockPreviewState(rawState, initialQueryView === 'connect') : rawState),
    [initialQueryView, isMockPreview, rawState]
  );

  const [view, setView] = useState<TrayView>(() => {
    if (initialQueryView === 'settings') return 'settings';
    if (initialQueryView === 'connect') return 'connect';
    if (initialQueryView === 'activity') return 'activity';
    return 'main';
  });
  const [returnView, setReturnView] = useState<TrayView>('main');
  const [actionsOpen, setActionsOpen] = useState<boolean>(() => initialQueryView === 'actions');
  const [actionIdx, setActionIdx] = useState(0);
  const [actionTargetId, setActionTargetId] = useState<string | null>(null);

  const [appearance, setAppearance] = useState<AppearancePref>(() => {
    if (queryTheme === 'light' || queryTheme === 'dark') return queryTheme;
    return readStoredAppearance();
  });
  const [systemLight, setSystemLight] = useState<boolean>(() => {
    try {
      return window.matchMedia('(prefers-color-scheme: light)').matches;
    } catch {
      return false;
    }
  });

  const [searchQuery, setSearchQuery] = useState('');
  const [selectedIdx, setSelectedIdx] = useState(0);
  const [dropActive, setDropActive] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [copiedIp, setCopiedIp] = useState(false);
  const [copiedWebDrop, setCopiedWebDrop] = useState(false);
  const [manualIp, setManualIp] = useState('');
  const [manualBusy, setManualBusy] = useState(false);
  const [manualStatus, setManualStatus] = useState<string | null>(null);
  const [dropDirBusy, setDropDirBusy] = useState(false);
  const [dropDirError, setDropDirError] = useState<string | null>(null);
  const [mockDropDirOverride, setMockDropDirOverride] = useState<string | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const searchInputRef = useRef<HTMLInputElement | null>(null);
  const manualIpRef = useRef<HTMLInputElement | null>(null);
  const noticeTimerRef = useRef<number | null>(null);
  const rowRefs = useRef<Map<string, HTMLElement>>(new Map());
  const dragDepthRef = useRef(0);

  const resolvedTheme: 'dark' | 'light' = useMemo(() => {
    if (queryTheme === 'light' || queryTheme === 'dark') return queryTheme;
    if (appearance === 'light') return 'light';
    if (appearance === 'dark') return 'dark';
    return systemLight || !state.isDarkTheme ? 'light' : 'dark';
  }, [appearance, queryTheme, state.isDarkTheme, systemLight]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', resolvedTheme);
  }, [resolvedTheme]);

  useEffect(() => {
    const mq = window.matchMedia('(prefers-color-scheme: light)');
    const onChange = (ev: MediaQueryListEvent) => setSystemLight(ev.matches);
    setSystemLight(mq.matches);
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, []);

  // Countdown ticker only while Guest Mode or Web Drop is active
  const needsCountdown = Boolean(state.guestModeExpiresAt || state.webDrop?.active);
  useEffect(() => {
    if (!needsCountdown) return;
    setNowMs(Date.now());
    const id = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [needsCountdown]);

  useEffect(() => {
    return () => {
      if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
    };
  }, []);

  const flashNotice = useCallback((msg: string) => {
    setNotice(msg);
    if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
    noticeTimerRef.current = window.setTimeout(() => setNotice(null), 2400);
  }, []);

  const setAppearancePref = useCallback((next: AppearancePref) => {
    setAppearance(next);
    try {
      window.localStorage.setItem(APPEARANCE_STORAGE_KEY, next);
    } catch {
      // Ignore storage restriction
    }
  }, []);

  const pairedSet = useMemo(() => new Set(state.pairedDeviceIds), [state.pairedDeviceIds]);
  const queryNorm = searchQuery.trim().toLowerCase();

  const { pairedOnline, pairedOffline, nearbyDevices } = useMemo(() => {
    const pOnline: EnrichedDevice[] = [];
    const pOffline: EnrichedDevice[] = [];
    const nearby: EnrichedDevice[] = [];

    for (const dev of state.devices) {
      if (queryNorm && !dev.name.toLowerCase().includes(queryNorm)) continue;
      if (pairedSet.has(dev.deviceId)) {
        if (dev.online) pOnline.push(dev);
        else pOffline.push(dev);
      } else if (dev.online) {
        nearby.push(dev);
      }
    }

    pOnline.sort((a, b) => {
      if (a.deviceId === state.activeTargetId) return -1;
      if (b.deviceId === state.activeTargetId) return 1;
      return a.name.localeCompare(b.name);
    });
    pOffline.sort((a, b) => a.name.localeCompare(b.name));
    nearby.sort((a, b) => a.name.localeCompare(b.name));

    return { pairedOnline: pOnline, pairedOffline: pOffline, nearbyDevices: nearby };
  }, [pairedSet, queryNorm, state.activeTargetId, state.devices]);

  const portalTargetId = useMemo(() => {
    if (
      state.activeTargetId &&
      pairedOnline.some((d) => d.deviceId === state.activeTargetId)
    ) {
      return state.activeTargetId;
    }
    return pairedOnline[0]?.deviceId ?? null;
  }, [pairedOnline, state.activeTargetId]);

  const navRows: NavRow[] = useMemo(() => {
    const rows: NavRow[] = [];
    for (const dev of pairedOnline) {
      rows.push({ key: `paired:${dev.deviceId}`, kind: 'paired-online', device: dev });
    }
    for (const dev of nearbyDevices) {
      rows.push({ key: `nearby:${dev.deviceId}`, kind: 'nearby', device: dev });
    }
    rows.push({ key: 'quick:files', kind: 'quick-files' });
    rows.push({ key: 'quick:clipboard', kind: 'quick-clipboard' });
    rows.push({ key: 'quick:downloads', kind: 'quick-downloads' });
    return rows;
  }, [nearbyDevices, pairedOnline]);

  useEffect(() => {
    if (selectedIdx >= navRows.length) {
      setSelectedIdx(Math.max(0, navRows.length - 1));
    }
  }, [navRows.length, selectedIdx]);

  const activeNavRow = navRows[selectedIdx] ?? navRows[0] ?? null;

  // Primary send target: selected online paired device, else active portal target, else first online paired
  const effectiveTarget: EnrichedDevice | null = useMemo(() => {
    if (activeNavRow?.kind === 'paired-online' && activeNavRow.device) {
      return activeNavRow.device;
    }
    return (
      pairedOnline.find((d) => d.deviceId === portalTargetId) ||
      pairedOnline[0] ||
      state.devices.find((d) => pairedSet.has(d.deviceId) && d.online) ||
      null
    );
  }, [activeNavRow, pairedOnline, pairedSet, portalTargetId, state.devices]);

  // Context device for Actions [Ctrl+K] popover
  const contextDevice: EnrichedDevice | null = useMemo(() => {
    if (actionTargetId) {
      const explicit = state.devices.find((d) => d.deviceId === actionTargetId);
      if (explicit) return explicit;
    }
    if (activeNavRow?.device) return activeNavRow.device;
    return effectiveTarget || pairedOffline[0] || null;
  }, [actionTargetId, activeNavRow, effectiveTarget, pairedOffline, state.devices]);

  const openSubView = useCallback(
    (targetView: TrayView) => {
      setActionsOpen(false);
      setActionTargetId(null);
      setReturnView(view);
      setView(targetView);
    },
    [view]
  );

  const handleBack = useCallback(() => {
    setActionsOpen(false);
    setActionTargetId(null);
    if (view === 'connect' || view === 'activity') {
      setView(returnView === view ? 'main' : returnView);
      return;
    }
    if (view === 'settings') {
      setView('main');
      return;
    }
    window.vela.hidePopover();
  }, [returnView, view]);

  const handleSendFiles = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.pickAndSendFiles(target.deviceId);
      if (res.ok) {
        flashNotice(`Sending to ${target.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handleSendFolder = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.pickAndSendFolder(target.deviceId);
      if (res.ok) {
        flashNotice(`Sending folder to ${target.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handleSendClipboard = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.sendClipboard(target.deviceId);
      flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Clipboard empty');
    },
    [flashNotice]
  );

  const handlePairNearby = useCallback(
    async (dev: EnrichedDevice) => {
      const res = await window.vela.requestPair(dev.deviceId);
      if (res.ok) {
        flashNotice(res.code ? `Code ${res.code} sent to ${dev.name}` : `Pair request sent to ${dev.name}`);
      } else {
        flashNotice(res.error || 'Pair request failed');
      }
    },
    [flashNotice]
  );

  const handleGuestSend = useCallback(
    async (dev: EnrichedDevice) => {
      const res = await window.vela.pickAndSendGuestFile(dev.deviceId);
      if (res.ok) {
        flashNotice(`Guest file sent to ${dev.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handlePairByIp = useCallback(
    async (e?: React.FormEvent) => {
      e?.preventDefault();
      const addr = manualIp.trim();
      if (!addr || manualBusy) return;
      setManualBusy(true);
      setManualStatus(null);
      try {
        const res = await window.vela.pairByIp(addr);
        if (res.ok) {
          if (res.alreadyPaired) {
            setManualStatus(res.message || `${res.peerName || addr} already paired`);
          } else {
            setManualStatus(
              res.code
                ? `Code ${res.code} sent to ${res.peerName || addr}`
                : `Pair request sent to ${res.peerName || addr}`
            );
          }
          setManualIp('');
        } else {
          setManualStatus(res.error || 'Could not reach Vela device');
        }
      } finally {
        setManualBusy(false);
      }
    },
    [manualBusy, manualIp]
  );

  const handleCopyLocalIp = useCallback(async () => {
    const ip = state.selfDevice.tailscaleIp || state.selfDevice.lanIp;
    if (!ip) return;
    const ok = await window.vela.copyItem({ kind: 'clipboard', text: ip });
    if (!ok) {
      try {
        await navigator.clipboard.writeText(ip);
      } catch {
        // Ignore clipboard denial
      }
    }
    setCopiedIp(true);
    window.setTimeout(() => setCopiedIp(false), 1800);
  }, [state.selfDevice.lanIp, state.selfDevice.tailscaleIp]);

  const handleCopyHistory = useCallback(async (item: TransferHistoryItem) => {
    const ok = await window.vela.copyItem({
      kind: item.kind,
      savedPath: item.savedPath,
      text: item.textPreview,
    });
    if (ok) {
      setCopiedId(item.id);
      window.setTimeout(() => {
        setCopiedId((cur) => (cur === item.id ? null : cur));
      }, 1900);
    }
  }, []);

  const handleDropAnywhere = useCallback(
    async (e: React.DragEvent) => {
      e.preventDefault();
      e.stopPropagation();
      dragDepthRef.current = 0;
      setDropActive(false);

      const target = effectiveTarget;
      if (!target) {
        flashNotice('No online paired device');
        return;
      }

      const files = Array.from(e.dataTransfer.files || []);
      const paths = window.vela.getFilePaths(files);
      if (paths.length > 0) {
        const res = await window.vela.sendFiles(target.deviceId, paths);
        flashNotice(
          res.ok
            ? `Sending ${paths.length} ${paths.length === 1 ? 'item' : 'items'} to ${target.name}`
            : res.error || 'Transfer failed'
        );
        return;
      }

      const text = e.dataTransfer.getData('text/plain')?.trim();
      if (text) {
        const res = await window.vela.sendClipboard(target.deviceId, text);
        flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Failed');
      }
    },
    [effectiveTarget, flashNotice]
  );

  const executeNavRow = useCallback(
    (row: NavRow | null) => {
      if (!row) return;
      if (row.kind === 'paired-online' && row.device) {
        void handleSendFiles(row.device);
        return;
      }
      if (row.kind === 'nearby' && row.device) {
        void handlePairNearby(row.device);
        return;
      }
      if (row.kind === 'quick-files') {
        void handleSendFiles(effectiveTarget);
        return;
      }
      if (row.kind === 'quick-clipboard') {
        void handleSendClipboard(effectiveTarget);
        return;
      }
      if (row.kind === 'quick-downloads') {
        void window.vela.openDropFolder();
      }
    },
    [effectiveTarget, handlePairNearby, handleSendClipboard, handleSendFiles]
  );

  const actionMenuItems: ActionMenuItem[] = useMemo(() => {
    const items: ActionMenuItem[] = [];
    const dev = contextDevice;
    const isPaired = Boolean(dev && pairedSet.has(dev.deviceId));
    const isOnline = Boolean(dev && dev.online);

    if (dev && isPaired && isOnline) {
      if (dev.deviceId !== portalTargetId) {
        items.push({
          id: 'set-portal',
          label: 'Set as Portal Target',
          icon: <Target size={14} />,
          onSelect: () => {
            void window.vela.setActiveTarget(dev.deviceId);
            flashNotice(`${dev.name} set as Portal target`);
          },
        });
      }
      items.push({
        id: 'send-folder',
        label: 'Send Folder...',
        icon: <FolderOpen size={14} />,
        onSelect: () => void handleSendFolder(dev),
      });
      items.push({
        id: 'send-clipboard',
        label: 'Send Clipboard',
        icon: <Clipboard size={14} />,
        onSelect: () => void handleSendClipboard(dev),
      });
    } else if (dev && !isPaired && isOnline) {
      items.push({
        id: 'pair-device',
        label: `Pair with ${dev.name}`,
        icon: <Link2 size={14} />,
        onSelect: () => void handlePairNearby(dev),
      });
      if (dev.guestMode) {
        items.push({
          id: 'guest-send',
          label: 'Send File (Guest)',
          icon: <Upload size={14} />,
          onSelect: () => void handleGuestSend(dev),
        });
      }
    }

    items.push({
      id: 'web-drop',
      label: 'Web Drop / QR',
      icon: <QrCode size={14} />,
      dividerBefore: items.length > 0,
      onSelect: () => openSubView('connect'),
    });
    items.push({
      id: 'connect-manual',
      label: 'Connect Manually',
      icon: <Link2 size={14} />,
      onSelect: () => {
        openSubView('connect');
        window.setTimeout(() => manualIpRef.current?.focus(), 40);
      },
    });
    items.push({
      id: 'recent-activity',
      label: 'Recent Activity',
      icon: <History size={14} />,
      badge: state.history.length > 0 ? String(state.history.length) : undefined,
      onSelect: () => openSubView('activity'),
    });
    items.push({
      id: 'refresh-devices',
      label: 'Refresh Devices',
      icon: <RefreshCw size={14} />,
      onSelect: () => {
        window.vela.refreshDiscovery();
        flashNotice('Scanning local network...');
      },
    });

    if (dev && isPaired) {
      items.push({
        id: 'unpair-device',
        label: `Unpair ${dev.name}`,
        icon: <Unlink size={14} />,
        dividerBefore: true,
        onSelect: () => {
          void window.vela.unpairDevice(dev.deviceId);
          flashNotice(`Unpaired ${dev.name}`);
        },
      });
    }

    return items;
  }, [
    contextDevice,
    flashNotice,
    handleGuestSend,
    handlePairNearby,
    handleSendClipboard,
    handleSendFolder,
    openSubView,
    pairedSet,
    portalTargetId,
    state.history.length,
  ]);

  useEffect(() => {
    if (actionIdx >= actionMenuItems.length) {
      setActionIdx(Math.max(0, actionMenuItems.length - 1));
    }
  }, [actionIdx, actionMenuItems.length]);

  // Global keyboard shortcuts & Raycast navigation
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.ctrlKey || e.metaKey;
      const key = e.key.toLowerCase();

      if (e.key === 'Escape') {
        e.preventDefault();
        if (actionsOpen) {
          setActionsOpen(false);
          setActionTargetId(null);
          return;
        }
        if (view !== 'main') {
          handleBack();
          return;
        }
        if (searchQuery) {
          setSearchQuery('');
          return;
        }
        window.vela.hidePopover();
        return;
      }

      if (mod && key === 'k' && view === 'main') {
        e.preventDefault();
        setActionsOpen((prev) => {
          const next = !prev;
          if (next) setActionIdx(0);
          else setActionTargetId(null);
          return next;
        });
        return;
      }

      if (mod && key === ',') {
        e.preventDefault();
        setActionsOpen(false);
        setReturnView('main');
        setView('settings');
        return;
      }

      if (mod && e.shiftKey && key === 'v' && view === 'main') {
        e.preventDefault();
        setActionsOpen(false);
        void handleSendClipboard(effectiveTarget);
        return;
      }

      if (mod && key === 'd' && view === 'main') {
        e.preventDefault();
        setActionsOpen(false);
        void window.vela.openDropFolder();
        return;
      }

      if (actionsOpen) {
        if (e.key === 'ArrowDown') {
          e.preventDefault();
          setActionIdx((i) => (actionMenuItems.length ? (i + 1) % actionMenuItems.length : 0));
        } else if (e.key === 'ArrowUp') {
          e.preventDefault();
          setActionIdx((i) =>
            actionMenuItems.length ? (i - 1 + actionMenuItems.length) % actionMenuItems.length : 0
          );
        } else if (e.key === 'Enter') {
          e.preventDefault();
          const chosen = actionMenuItems[actionIdx];
          setActionsOpen(false);
          setActionTargetId(null);
          chosen?.onSelect();
        }
        return;
      }

      if (view === 'main') {
        if (e.key === 'ArrowDown') {
          e.preventDefault();
          setSelectedIdx((i) => {
            const next = navRows.length ? (i + 1) % navRows.length : 0;
            const row = navRows[next];
            if (row) rowRefs.current.get(row.key)?.scrollIntoView({ block: 'nearest' });
            return next;
          });
        } else if (e.key === 'ArrowUp') {
          e.preventDefault();
          setSelectedIdx((i) => {
            const next = navRows.length ? (i - 1 + navRows.length) % navRows.length : 0;
            const row = navRows[next];
            if (row) rowRefs.current.get(row.key)?.scrollIntoView({ block: 'nearest' });
            return next;
          });
        } else if (e.key === 'Enter') {
          e.preventDefault();
          executeNavRow(activeNavRow);
        }
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [
    actionIdx,
    actionMenuItems,
    actionsOpen,
    activeNavRow,
    effectiveTarget,
    executeNavRow,
    handleBack,
    handleSendClipboard,
    navRows,
    searchQuery,
    view,
  ]);

  const guestCountdown = formatCountdown(state.guestModeExpiresAt, nowMs);
  const guestActive = Boolean(guestCountdown);
  const webDropCountdown = formatCountdown(state.webDrop?.expiresAt ?? null, nowMs);

  const incomingPair =
    state.pendingPairRequest?.direction === 'incoming' ? state.pendingPairRequest : null;
  const incomingGuest = !incomingPair ? state.pendingGuestRequest : null;

  const activeTransferBanner = useMemo(() => {
    if (state.activeOutgoingBatch && state.activeOutgoingBatch.status === 'sending') {
      const b = state.activeOutgoingBatch;
      return {
        label: `Sending ${b.currentIndex + 1}/${b.totalFiles} · ${b.currentFilename}`,
        pct: b.pct,
        onCancel: () => void window.vela.cancelOutgoingBatch(b.batchId),
      };
    }
    if (state.activeOutgoing && state.activeOutgoing.status === 'sending') {
      const o = state.activeOutgoing;
      return {
        label: `Sending ${o.filename}`,
        pct: o.pct,
        onCancel: () => void window.vela.cancelOutgoingSingle(o.transferId),
      };
    }
    if (state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') {
      const b = state.activeIncomingBatch;
      return {
        label: `Receiving ${b.completedCount}/${b.totalFiles} from ${b.fromName}`,
        pct: b.pct,
        onCancel: () => void window.vela.cancelIncomingBatch(b.batchId),
      };
    }
    if (state.activeIncoming && state.activeIncoming.status === 'receiving') {
      const i = state.activeIncoming;
      return {
        label: `Receiving ${i.filename}`,
        pct: i.pct,
        onCancel: () => void window.vela.cancelIncomingSingle(i.transferId),
      };
    }
    return null;
  }, [
    state.activeIncoming,
    state.activeIncomingBatch,
    state.activeOutgoing,
    state.activeOutgoingBatch,
  ]);

  const primaryIpLabel = state.selfDevice.tailscaleIp ? 'Tailscale' : 'LAN IP';
  const primaryIpValue = state.selfDevice.tailscaleIp || state.selfDevice.lanIp || 'Unavailable';

  const effectiveDropDir = (isMockPreview && mockDropDirOverride) || state.dropDir || '';
  const isCustomDropDir = Boolean(
    state.defaultDropDir &&
      effectiveDropDir &&
      normalizeFsPath(effectiveDropDir) !== normalizeFsPath(state.defaultDropDir)
  );

  const handlePickDropDir = useCallback(async () => {
    if (dropDirBusy) return;
    setDropDirBusy(true);
    setDropDirError(null);
    try {
      const res = await window.vela.pickDropDir();
      if (res.cancelled) return;
      if (!res.ok) {
        setDropDirError(res.error || 'Selected folder is not writable');
        return;
      }
      if (isMockPreview && res.dropDir) {
        setMockDropDirOverride(res.dropDir);
      }
    } catch (err) {
      setDropDirError(err instanceof Error ? err.message : 'Could not change save folder');
    } finally {
      setDropDirBusy(false);
    }
  }, [dropDirBusy, isMockPreview]);

  const handleResetDropDir = useCallback(async () => {
    if (dropDirBusy) return;
    setDropDirBusy(true);
    setDropDirError(null);
    try {
      const res = await window.vela.resetDropDir();
      if (!res.ok) {
        setDropDirError(res.error || 'Could not reset save folder');
        return;
      }
      if (isMockPreview) {
        setMockDropDirOverride(res.dropDir || null);
      }
    } catch (err) {
      setDropDirError(err instanceof Error ? err.message : 'Could not reset save folder');
    } finally {
      setDropDirBusy(false);
    }
  }, [dropDirBusy, isMockPreview]);

  const registerRowRef = useCallback(
    (key: string) => (el: HTMLElement | null) => {
      if (el) rowRefs.current.set(key, el);
      else rowRefs.current.delete(key);
    },
    []
  );

  return (
    <div
      className={`tray-shell ${dropActive ? 'is-drop-active' : ''} ${isMockPreview ? 'is-preview-frame' : ''}`}
      data-theme={resolvedTheme}
      onDragEnter={(e) => {
        e.preventDefault();
        dragDepthRef.current += 1;
        setDropActive(true);
      }}
      onDragOver={(e) => {
        e.preventDefault();
        if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy';
        setDropActive(true);
      }}
      onDragLeave={() => {
        dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
        if (dragDepthRef.current === 0) setDropActive(false);
      }}
      onDrop={(e) => void handleDropAnywhere(e)}
    >
      {/* ==================== VIEW 1: MAIN TRAY ==================== */}
      {view === 'main' && (
        <>
          <header className="tray-header">
            <div className="tray-brand-icon" title="Vela">
              <VelaSailMark size={20} />
            </div>
            <input
              ref={searchInputRef}
              type="text"
              className="tray-search-input"
              placeholder="Drop files or search devices..."
              value={searchQuery}
              onChange={(e) => {
                setSearchQuery(e.target.value);
                setSelectedIdx(0);
              }}
              spellCheck={false}
              aria-label="Drop files or search devices"
            />
            {searchQuery && (
              <button
                type="button"
                className="tray-icon-btn"
                title="Clear search"
                onClick={() => setSearchQuery('')}
              >
                <X size={14} />
              </button>
            )}
            <div className="tray-header-icons">
              <button
                type="button"
                className={`tray-icon-btn ${state.webDrop?.active ? 'is-live' : ''}`}
                title="Web Drop / QR"
                onClick={() => openSubView('connect')}
              >
                <QrCode size={16} />
              </button>
              <button
                type="button"
                className="tray-icon-btn"
                title="Settings (Ctrl+,)"
                onClick={() => {
                  setActionsOpen(false);
                  setReturnView('main');
                  setView('settings');
                }}
              >
                <Settings size={16} />
              </button>
            </div>
          </header>

          <main className="tray-body">
            {/* Pending incoming pair or guest request */}
            {incomingPair && (
              <div className="tray-inline-banner">
                <div className="tray-banner-copy">
                  <div className="tray-banner-title">Pair with {incomingPair.peerName}?</div>
                  <div className="tray-banner-sub">
                    Verify code <span className="tray-mono">{incomingPair.code}</span>
                  </div>
                </div>
                <div className="tray-banner-actions">
                  <button
                    type="button"
                    className="tray-pill-btn"
                    onClick={() => void window.vela.respondPair(incomingPair.requestId, false)}
                  >
                    Decline
                  </button>
                  <button
                    type="button"
                    className="tray-pill-btn is-primary"
                    onClick={() => void window.vela.respondPair(incomingPair.requestId, true)}
                  >
                    Accept
                  </button>
                </div>
              </div>
            )}

            {incomingGuest && (
              <div className="tray-inline-banner">
                <div className="tray-banner-copy">
                  <div className="tray-banner-title">Guest file from {incomingGuest.fromName}</div>
                  <div className="tray-banner-sub">
                    {incomingGuest.fileName} · {formatBytes(incomingGuest.fileSize)}
                  </div>
                </div>
                <div className="tray-banner-actions">
                  <button
                    type="button"
                    className="tray-pill-btn"
                    onClick={() =>
                      void window.vela.respondGuestRequest(incomingGuest.requestId, false)
                    }
                  >
                    Decline
                  </button>
                  <button
                    type="button"
                    className="tray-pill-btn is-primary"
                    onClick={() =>
                      void window.vela.respondGuestRequest(incomingGuest.requestId, true)
                    }
                  >
                    Accept
                  </button>
                </div>
              </div>
            )}

            {/* Active Transfer Banner */}
            {activeTransferBanner && (
              <div className="tray-transfer-banner">
                <div className="tray-transfer-top">
                  <span className="tray-transfer-label">{activeTransferBanner.label}</span>
                  <span className="tray-transfer-pct">{activeTransferBanner.pct}%</span>
                  <button
                    type="button"
                    className="tray-icon-btn tray-icon-xs"
                    title="Cancel transfer"
                    onClick={activeTransferBanner.onCancel}
                  >
                    <X size={12} />
                  </button>
                </div>
                <div className="tray-transfer-track">
                  <div
                    className="tray-transfer-fill"
                    style={{ width: `${Math.max(4, Math.min(100, activeTransferBanner.pct))}%` }}
                  />
                </div>
              </div>
            )}

            {/* DEVICES SECTION */}
            <section className="tray-section">
              <div className="tray-section-title">DEVICES</div>
              {pairedOnline.length === 0 && pairedOffline.length === 0 ? (
                <div className="tray-empty-row">
                  {queryNorm
                    ? 'No matching paired devices'
                    : 'No paired devices yet — pair below or press Ctrl+K'}
                </div>
              ) : (
                <div className="tray-list">
                  {pairedOnline.map((dev) => {
                    const rowKey = `paired:${dev.deviceId}`;
                    const idx = navRows.findIndex((r) => r.key === rowKey);
                    const isSelected = idx === selectedIdx;
                    const isPortal = dev.deviceId === portalTargetId;
                    const routeLabel = dev.route === 'tailscale' ? 'Tailscale' : 'LAN';

                    return (
                      <div
                        key={dev.deviceId}
                        ref={registerRowRef(rowKey)}
                        role="button"
                        tabIndex={0}
                        className={`tray-row tray-device-row ${isSelected ? 'is-selected' : ''}`}
                        onClick={() => {
                          if (idx >= 0) setSelectedIdx(idx);
                          if (dev.deviceId !== state.activeTargetId) {
                            void window.vela.setActiveTarget(dev.deviceId);
                          }
                        }}
                        onDoubleClick={() => void handleSendFiles(dev)}
                        onContextMenu={(e) => {
                          e.preventDefault();
                          if (idx >= 0) setSelectedIdx(idx);
                          setActionTargetId(dev.deviceId);
                          setActionIdx(0);
                          setActionsOpen(true);
                        }}
                      >
                        <span className="tray-row-icon">
                          {dev.kind === 'phone' ? (
                            <Smartphone size={17} strokeWidth={1.7} />
                          ) : (
                            <Laptop size={17} strokeWidth={1.7} />
                          )}
                        </span>
                        <div className="tray-row-copy">
                          <div className="tray-row-name">{dev.name}</div>
                          <div className="tray-row-meta">
                            <span className="tray-online-dot" />
                            <span>{routeLabel}</span>
                          </div>
                        </div>
                        {isPortal && <span className="tray-portal-badge">Portal</span>}
                      </div>
                    );
                  })}

                  {pairedOffline.map((dev) => (
                    <div
                      key={dev.deviceId}
                      className="tray-row tray-device-row is-offline"
                      onContextMenu={(e) => {
                        e.preventDefault();
                        setActionTargetId(dev.deviceId);
                        setActionIdx(0);
                        setActionsOpen(true);
                      }}
                    >
                      <span className="tray-row-icon">
                        {dev.kind === 'phone' ? (
                          <Smartphone size={17} strokeWidth={1.7} />
                        ) : (
                          <Laptop size={17} strokeWidth={1.7} />
                        )}
                      </span>
                      <div className="tray-row-copy">
                        <div className="tray-row-name">{dev.name}</div>
                      </div>
                      <span className="tray-offline-label">Offline</span>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* NEARBY SECTION (only rendered when unpaired nearby devices exist) */}
            {nearbyDevices.length > 0 && (
              <section className="tray-section">
                <div className="tray-section-title">NEARBY</div>
                <div className="tray-list">
                  {nearbyDevices.map((dev) => {
                    const rowKey = `nearby:${dev.deviceId}`;
                    const idx = navRows.findIndex((r) => r.key === rowKey);
                    const isSelected = idx === selectedIdx;

                    return (
                      <div
                        key={dev.deviceId}
                        ref={registerRowRef(rowKey)}
                        role="button"
                        tabIndex={0}
                        className={`tray-row tray-device-row ${isSelected ? 'is-selected' : ''}`}
                        onClick={() => {
                          if (idx >= 0) setSelectedIdx(idx);
                        }}
                        onDoubleClick={() => void handlePairNearby(dev)}
                        onContextMenu={(e) => {
                          e.preventDefault();
                          if (idx >= 0) setSelectedIdx(idx);
                          setActionTargetId(dev.deviceId);
                          setActionIdx(0);
                          setActionsOpen(true);
                        }}
                      >
                        <span className="tray-row-icon">
                          {dev.kind === 'phone' ? (
                            <Smartphone size={17} strokeWidth={1.7} />
                          ) : (
                            <Laptop size={17} strokeWidth={1.7} />
                          )}
                        </span>
                        <div className="tray-row-copy">
                          <div className="tray-row-name">{dev.name}</div>
                          <div className="tray-row-meta">
                            {dev.guestMode ? (
                              <>
                                <span className="tray-online-dot" />
                                <span>Guest</span>
                              </>
                            ) : (
                              <span>Nearby</span>
                            )}
                          </div>
                        </div>
                        <div className="tray-nearby-actions">
                          {dev.guestMode && (
                            <button
                              type="button"
                              className="tray-pill-btn"
                              onClick={(e) => {
                                e.stopPropagation();
                                void handleGuestSend(dev);
                              }}
                            >
                              Guest
                            </button>
                          )}
                          <button
                            type="button"
                            className="tray-pill-btn"
                            onClick={(e) => {
                              e.stopPropagation();
                              void handlePairNearby(dev);
                            }}
                          >
                            Pair
                          </button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </section>
            )}

            {/* QUICK ACTIONS SECTION */}
            <section className="tray-section">
              <div className="tray-section-title">QUICK ACTIONS</div>
              <div className="tray-list">
                {(
                  [
                    {
                      key: 'quick:files',
                      icon: <Upload size={15} strokeWidth={1.75} />,
                      label: 'Choose Files to Send',
                      right: (
                        <span className="tray-quick-target">
                          {effectiveTarget?.name || 'No device'}
                        </span>
                      ),
                      onClick: () => void handleSendFiles(effectiveTarget),
                    },
                    {
                      key: 'quick:clipboard',
                      icon: <Clipboard size={15} strokeWidth={1.75} />,
                      label: 'Send Clipboard',
                      right: (
                        <span className="tray-keycaps">
                          <kbd>Ctrl</kbd>
                          <kbd aria-label="Shift">⇧</kbd>
                          <kbd>V</kbd>
                        </span>
                      ),
                      onClick: () => void handleSendClipboard(effectiveTarget),
                    },
                    {
                      key: 'quick:downloads',
                      icon: <Folder size={15} strokeWidth={1.75} />,
                      label: 'Open Downloads',
                      right: (
                        <span className="tray-keycaps">
                          <kbd>Ctrl</kbd>
                          <kbd>D</kbd>
                        </span>
                      ),
                      onClick: () => void window.vela.openDropFolder(),
                    },
                  ] as const
                ).map((item) => {
                  const idx = navRows.findIndex((r) => r.key === item.key);
                  const isSelected = idx === selectedIdx;
                  return (
                    <button
                      key={item.key}
                      ref={registerRowRef(item.key)}
                      type="button"
                      className={`tray-row tray-quick-row ${isSelected ? 'is-selected' : ''}`}
                      onMouseEnter={() => {
                        if (idx >= 0) setSelectedIdx(idx);
                      }}
                      onClick={item.onClick}
                    >
                      <span className="tray-row-icon">{item.icon}</span>
                      <span className="tray-quick-label">{item.label}</span>
                      <span className="tray-quick-right">{item.right}</span>
                    </button>
                  );
                })}
              </div>
            </section>
          </main>

          {/* Subtle status toast */}
          {notice && <div className="tray-toast">{notice}</div>}

          {/* Contextual Actions [Ctrl K] Popover */}
          {actionsOpen && (
            <>
              <div
                className="tray-menu-backdrop"
                onClick={() => {
                  setActionsOpen(false);
                  setActionTargetId(null);
                }}
              />
              <div className="tray-actions-menu" role="menu" aria-label="Actions">
                {actionMenuItems.map((item, i) => (
                  <div key={item.id}>
                    {item.dividerBefore && <div className="tray-menu-divider" />}
                    <button
                      type="button"
                      role="menuitem"
                      className={`tray-menu-item ${i === actionIdx ? 'is-selected' : ''}`}
                      onMouseEnter={() => setActionIdx(i)}
                      onClick={() => {
                        setActionsOpen(false);
                        setActionTargetId(null);
                        item.onSelect();
                      }}
                    >
                      <span className="tray-menu-icon">{item.icon}</span>
                      <span className="tray-menu-label">{item.label}</span>
                      {item.badge && <span className="tray-menu-badge">{item.badge}</span>}
                    </button>
                  </div>
                ))}
              </div>
            </>
          )}

          {/* PINNED MAIN FOOTER */}
          <footer className="tray-footer">
            <div className="tray-footer-left">
              <span className="tray-footer-guest-label">
                {guestActive ? `Everyone · ${guestCountdown}` : 'Everyone (10m)'}
              </span>
              <MonochromeSwitch
                size="sm"
                checked={guestActive}
                label="Everyone for 10 minutes"
                onToggle={() => {
                  void window.vela.setGuestMode(!guestActive);
                }}
              />
            </div>

            <div className="tray-footer-right">
              <button
                type="button"
                className="tray-footer-cmd"
                onClick={() => executeNavRow(activeNavRow)}
              >
                <span className="tray-footer-cmd-primary">Send</span>
                <kbd className="tray-kbd-sm">
                  <CornerDownLeft size={10} strokeWidth={2.2} />
                </kbd>
              </button>
              <span className="tray-footer-sep" />
              <button
                type="button"
                className={`tray-footer-cmd ${actionsOpen ? 'is-open' : ''}`}
                onClick={() => {
                  setActionsOpen((prev) => {
                    const next = !prev;
                    if (next) setActionIdx(0);
                    else setActionTargetId(null);
                    return next;
                  });
                }}
              >
                <span>Actions</span>
                <span className="tray-keycaps">
                  <kbd>Ctrl</kbd>
                  <kbd>K</kbd>
                </span>
              </button>
            </div>
          </footer>
        </>
      )}

      {/* ==================== VIEW 2: SETTINGS ==================== */}
      {view === 'settings' && (
        <>
          <header className="tray-header tray-sub-header">
            <button type="button" className="tray-back-btn" onClick={handleBack}>
              <ArrowLeft size={16} strokeWidth={1.85} />
              <span>Settings</span>
            </button>
            <button type="button" className="tray-esc-btn" onClick={handleBack}>
              <kbd>Esc</kbd>
            </button>
          </header>

          <main className="tray-body tray-settings-body">
            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Auto Clipboard</div>
                  <div className="tray-group-sub">Sync copied text &amp; images</div>
                </div>
                <MonochromeSwitch
                  checked={state.autoClipboardSync}
                  label="Auto Clipboard"
                  onToggle={() => void window.vela.setAutoClipboardSync(!state.autoClipboardSync)}
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Auto-Open Folder</div>
                </div>
                <MonochromeSwitch
                  checked={state.autoOpenReceived}
                  label="Auto-Open Folder"
                  onToggle={() => void window.vela.setAutoOpenReceived(!state.autoOpenReceived)}
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Sort by Category</div>
                </div>
                <MonochromeSwitch
                  checked={state.sortByCategory}
                  label="Sort by Category"
                  onToggle={() => void window.vela.setSortByCategory(!state.sortByCategory)}
                />
              </div>

              <div className="tray-group-row tray-save-folder-row">
                <button
                  type="button"
                  className="tray-save-folder-trigger"
                  title={effectiveDropDir || 'Downloads\\Vela'}
                  disabled={dropDirBusy}
                  onClick={() => void handlePickDropDir()}
                >
                  <div className="tray-group-label">Save Folder</div>
                  <div className="tray-group-sub tray-mono tray-save-folder-path">
                    {formatCompactDropDir(effectiveDropDir)}
                  </div>
                  {dropDirError && <div className="tray-inline-error">{dropDirError}</div>}
                </button>
                <div className="tray-save-folder-actions">
                  {isCustomDropDir && (
                    <button
                      type="button"
                      className="tray-ghost-link"
                      disabled={dropDirBusy}
                      onClick={() => void handleResetDropDir()}
                    >
                      Reset
                    </button>
                  )}
                  <button
                    type="button"
                    className="tray-pill-btn"
                    disabled={dropDirBusy}
                    onClick={() => void handlePickDropDir()}
                  >
                    Change
                  </button>
                </div>
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">BLE Proximity</div>
                </div>
                <MonochromeSwitch
                  checked={state.bleProximityEnabled}
                  disabled={state.bleStatus === 'unavailable'}
                  label="BLE Proximity"
                  onToggle={() =>
                    void window.vela.setBleProximityEnabled(!state.bleProximityEnabled)
                  }
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Start on Login</div>
                </div>
                <MonochromeSwitch
                  checked={state.startOnLogin}
                  label="Start on Login"
                  onToggle={() => void window.vela.setStartOnLogin(!state.startOnLogin)}
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Appearance</div>
                </div>
                <div className="tray-segmented" role="radiogroup" aria-label="Appearance">
                  {(['auto', 'dark', 'light'] as const).map((opt) => (
                    <button
                      key={opt}
                      type="button"
                      role="radio"
                      aria-checked={appearance === opt}
                      className={`tray-seg-btn ${appearance === opt ? 'is-active' : ''}`}
                      onClick={() => setAppearancePref(opt)}
                    >
                      {opt === 'auto' ? 'Auto' : opt === 'dark' ? 'Dark' : 'Light'}
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div className="tray-section-title tray-settings-sec-title">THIS DEVICE</div>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <span className="tray-group-label">Device</span>
                <span className="tray-group-val">{state.selfDevice.name}</span>
              </div>

              <div className="tray-group-row">
                <span className="tray-group-label">{primaryIpLabel}</span>
                <div className="tray-ip-wrap">
                  <span className="tray-mono tray-ip-val">{primaryIpValue}</span>
                  <button
                    type="button"
                    className={`tray-icon-btn tray-icon-xs ${copiedIp ? 'is-copied' : ''}`}
                    title={`Copy ${primaryIpLabel}`}
                    onClick={() => void handleCopyLocalIp()}
                  >
                    {copiedIp ? <Check size={13} /> : <Copy size={13} />}
                  </button>
                </div>
              </div>

              <button
                type="button"
                className="tray-group-row is-clickable"
                onClick={() => openSubView('connect')}
              >
                <span className="tray-group-label">Connect Manually</span>
                <span className="tray-group-link">
                  <span>QR / IP</span>
                  <ChevronRight size={14} />
                </span>
              </button>
            </div>
          </main>

          <footer className="tray-footer">
            <div className="tray-footer-brand">
              <VelaSailMark size={14} />
              <span>Vela 2.1</span>
            </div>
            <button type="button" className="tray-footer-cmd" onClick={handleBack}>
              <span>Back</span>
              <kbd>Esc</kbd>
            </button>
          </footer>
        </>
      )}

      {/* ==================== VIEW 3: CONNECT & WEB DROP ==================== */}
      {view === 'connect' && (
        <>
          <header className="tray-header tray-sub-header">
            <button type="button" className="tray-back-btn" onClick={handleBack}>
              <ArrowLeft size={16} strokeWidth={1.85} />
              <span>Connect &amp; Web Drop</span>
            </button>
            <button type="button" className="tray-esc-btn" onClick={handleBack}>
              <kbd>Esc</kbd>
            </button>
          </header>

          <main className="tray-body tray-settings-body">
            <div className="tray-section-title tray-first-sec-title">WEB DROP (OFFLINE BROWSER)</div>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">
                    {state.webDrop?.active && webDropCountdown
                      ? `Session Active · ${webDropCountdown}`
                      : 'Web Drop / QR'}
                  </div>
                  <div className="tray-group-sub">
                    Scan from any phone browser on the same Wi-Fi
                  </div>
                </div>
                <MonochromeSwitch
                  checked={Boolean(state.webDrop?.active)}
                  label="Toggle Web Drop session"
                  onToggle={() => {
                    if (state.webDrop?.active) {
                      void window.vela.stopWebDrop();
                    } else {
                      void window.vela.startWebDrop();
                    }
                  }}
                />
              </div>

              {state.webDrop?.active && (
                <>
                  <div className="tray-webdrop-body">
                    {state.webDrop.qrSvg && (
                      <div
                        className="tray-qr-frame"
                        dangerouslySetInnerHTML={{ __html: state.webDrop.qrSvg }}
                      />
                    )}
                    <div className="tray-webdrop-meta">
                      <div className="tray-webdrop-pin-row">
                        <span className="tray-group-sub">PIN</span>
                        <span className="tray-mono tray-pin-digits">{state.webDrop.pin}</span>
                      </div>
                      <div className="tray-webdrop-url-row">
                        <span className="tray-mono tray-url-text" title={state.webDrop.url}>
                          {state.webDrop.url.replace(/\?pin=.+$/, '')}
                        </span>
                        <button
                          type="button"
                          className={`tray-icon-btn tray-icon-xs ${copiedWebDrop ? 'is-copied' : ''}`}
                          title="Copy Web Drop URL"
                          onClick={async () => {
                            const ok = await window.vela.copyItem({
                              kind: 'clipboard',
                              text: state.webDrop.url,
                            });
                            if (!ok) {
                              try {
                                await navigator.clipboard.writeText(state.webDrop.url);
                              } catch {
                                // ignore
                              }
                            }
                            setCopiedWebDrop(true);
                            window.setTimeout(() => setCopiedWebDrop(false), 1800);
                          }}
                        >
                          {copiedWebDrop ? <Check size={13} /> : <Copy size={13} />}
                        </button>
                      </div>
                      <button
                        type="button"
                        className="tray-pill-btn tray-share-btn"
                        onClick={() => void window.vela.pickWebDropFiles()}
                      >
                        <Plus size={12} />
                        <span>Share File to Browser</span>
                      </button>
                    </div>
                  </div>

                  {state.webDrop.sharedFiles.length > 0 && (
                    <div className="tray-webdrop-files">
                      {state.webDrop.sharedFiles.map((f) => (
                        <div key={f.id} className="tray-webdrop-file-row">
                          <span className="tray-webdrop-file-name" title={f.name}>
                            {f.name}
                          </span>
                          <span className="tray-webdrop-file-size">
                            {formatBytes(f.sizeBytes)}
                          </span>
                          <button
                            type="button"
                            className="tray-icon-btn tray-icon-xs"
                            title="Remove shared file"
                            onClick={() => void window.vela.removeWebDropFile(f.id)}
                          >
                            <Trash2 size={12} />
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                </>
              )}
            </div>

            <div className="tray-section-title tray-settings-sec-title">PAIR VIA IP / TAILSCALE</div>
            <div className="tray-group-card">
              <form className="tray-manual-form" onSubmit={(e) => void handlePairByIp(e)}>
                <input
                  ref={manualIpRef}
                  type="text"
                  className="tray-manual-input tray-mono"
                  placeholder="100.x.y.z or 192.168.x.x"
                  value={manualIp}
                  onChange={(e) => setManualIp(e.target.value)}
                  spellCheck={false}
                />
                <button
                  type="submit"
                  className="tray-pill-btn is-primary"
                  disabled={!manualIp.trim() || manualBusy}
                >
                  {manualBusy ? 'Connecting...' : 'Connect'}
                </button>
              </form>
              {manualStatus && <div className="tray-manual-status">{manualStatus}</div>}
            </div>
          </main>

          <footer className="tray-footer">
            <div className="tray-footer-brand">
              <VelaSailMark size={14} />
              <span>Vela 2.1</span>
            </div>
            <button type="button" className="tray-footer-cmd" onClick={handleBack}>
              <span>Back</span>
              <kbd>Esc</kbd>
            </button>
          </footer>
        </>
      )}

      {/* ==================== VIEW 4: RECENT ACTIVITY ==================== */}
      {view === 'activity' && (
        <>
          <header className="tray-header tray-sub-header">
            <button type="button" className="tray-back-btn" onClick={handleBack}>
              <ArrowLeft size={16} strokeWidth={1.85} />
              <span>Recent Activity</span>
            </button>
            <button type="button" className="tray-esc-btn" onClick={handleBack}>
              <kbd>Esc</kbd>
            </button>
          </header>

          <main className="tray-body tray-settings-body">
            {state.history.length === 0 ? (
              <div className="tray-empty-row">No recent transfers yet.</div>
            ) : (
              <div className="tray-group-card">
                {state.history.slice(0, 15).map((item) => {
                  const isCopied = copiedId === item.id;
                  const title =
                    item.kind === 'clipboard' && item.textPreview
                      ? item.textPreview
                      : item.filename;
                  return (
                    <div key={item.id} className="tray-hist-row">
                      <div className="tray-hist-glyph">
                        <HistoryGlyph item={item} />
                      </div>
                      <div className="tray-hist-copy">
                        <div className="tray-hist-title" title={title}>
                          {title}
                        </div>
                        <div className={`tray-hist-meta ${isCopied ? 'is-copied' : ''}`}>
                          {isCopied
                            ? 'Copied · Ctrl+V'
                            : `${item.peerName} · ${formatBytes(item.sizeBytes)} · ${formatRelativeTime(item.timestamp)}`}
                        </div>
                      </div>
                      <div className="tray-hist-actions">
                        {item.savedPath && (
                          <button
                            type="button"
                            className="tray-pill-btn"
                            onClick={() => void window.vela.openPath(item.savedPath!)}
                          >
                            Open
                          </button>
                        )}
                        {(item.savedPath || item.textPreview) && (
                          <button
                            type="button"
                            className={`tray-icon-btn tray-icon-xs ${isCopied ? 'is-copied' : ''}`}
                            title="Copy"
                            onClick={() => void handleCopyHistory(item)}
                          >
                            {isCopied ? <Check size={13} /> : <Copy size={13} />}
                          </button>
                        )}
                        {item.savedPath && (
                          <button
                            type="button"
                            className="tray-icon-btn tray-icon-xs"
                            title="Show in Folder"
                            onClick={() => void window.vela.revealInFolder(item.savedPath!)}
                          >
                            <Folder size={13} />
                          </button>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </main>

          <footer className="tray-footer">
            <div className="tray-footer-brand">
              <VelaSailMark size={14} />
              <span>Vela 2.1</span>
            </div>
            <button type="button" className="tray-footer-cmd" onClick={handleBack}>
              <span>Back</span>
              <kbd>Esc</kbd>
            </button>
          </footer>
        </>
      )}
    </div>
  );
}
