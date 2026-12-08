import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Archive,
  ArrowDownLeft,
  ArrowUpRight,
  Bluetooth,
  Check,
  Clipboard,
  Copy,
  FileText,
  Film,
  FolderOpen,
  FolderTree,
  Globe,
  HardDrive,
  Image as ImageIcon,
  Laptop,
  Link2,
  Moon,
  Music,
  Power,
  QrCode,
  Radar,
  Radio,
  RefreshCw,
  Smartphone,
  Sun,
  Unlink,
  Upload,
  X,
} from 'lucide-react';
import type { DesktopStateSnapshot, EnrichedDevice, TransferHistoryItem } from '../../shared/ipc';
import {
  formatBytes,
  formatDeviceStatus,
  formatRelativeTime,
  formatViaBadge,
} from '../utils/format';

type PopoverTheme = 'dark' | 'light';

function readUrlTheme(): PopoverTheme | null {
  const fromSearch = new URLSearchParams(window.location.search).get('theme');
  if (fromSearch === 'dark' || fromSearch === 'light') return fromSearch;
  const hashQuery = window.location.hash.split('?')[1];
  if (hashQuery) {
    const fromHash = new URLSearchParams(hashQuery).get('theme');
    if (fromHash === 'dark' || fromHash === 'light') return fromHash;
  }
  return null;
}

function thumbSrcFromBase64(b64: string): string {
  if (b64.startsWith('data:')) return b64;
  const mime = b64.startsWith('iVBOR') ? 'image/png' : 'image/jpeg';
  return `data:${mime};base64,${b64}`;
}

function DeviceGlyph({ kind, size = 16 }: { kind: EnrichedDevice['kind']; size?: number }) {
  if (kind === 'phone') return <Smartphone size={size} strokeWidth={1.8} />;
  if (kind === 'server') return <HardDrive size={size} strokeWidth={1.8} />;
  return <Laptop size={size} strokeWidth={1.8} />;
}

function HistoryFileGlyph({ item }: { item: TransferHistoryItem }) {
  if (item.kind === 'clipboard') return <Clipboard size={15} strokeWidth={1.8} />;
  if (item.kind === 'image' || /\.(png|jpe?g|webp|gif|bmp|avif|heic|dng|arw|cr2|nef)$/i.test(item.filename)) {
    return <ImageIcon size={15} strokeWidth={1.8} />;
  }
  if (/\.(mp4|mov|mkv|webm|avi|m4v|mts|m2ts|mxf)$/i.test(item.filename)) {
    return <Film size={15} strokeWidth={1.8} />;
  }
  if (/\.(mp3|wav|flac|m4a|ogg|aac|opus)$/i.test(item.filename)) {
    return <Music size={15} strokeWidth={1.8} />;
  }
  if (/\.(zip|7z|rar|tar|gz|bz2|xz)$/i.test(item.filename)) {
    return <Archive size={15} strokeWidth={1.8} />;
  }
  return <FileText size={15} strokeWidth={1.8} />;
}

export function PopoverView({ state }: { state: DesktopStateSnapshot }) {
  const urlTheme = useMemo(() => readUrlTheme(), []);
  const [manualTheme, setManualTheme] = useState<PopoverTheme | null>(null);
  const resolvedTheme: PopoverTheme = manualTheme ?? urlTheme ?? (state.isDarkTheme ? 'dark' : 'light');

  const [dropActive, setDropActive] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [pairingId, setPairingId] = useState<string | null>(null);
  const [showIpPair, setShowIpPair] = useState(false);
  const [ipInput, setIpInput] = useState('');
  const [ipPairing, setIpPairing] = useState(false);
  const [ipStatus, setIpStatus] = useState<{ text: string; isError: boolean } | null>(null);
  const [copiedTsIp, setCopiedTsIp] = useState(false);
  const [showWebDrop, setShowWebDrop] = useState(false);
  const [copiedDropUrl, setCopiedDropUrl] = useState(false);
  const [guestSendingId, setGuestSendingId] = useState<string | null>(null);
  const [nowTick, setNowTick] = useState(() => Date.now());

  const noticeTimerRef = useRef<number | null>(null);
  const copiedTimerRef = useRef<number | null>(null);
  const tsTimerRef = useRef<number | null>(null);
  const dropCopyTimerRef = useRef<number | null>(null);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', resolvedTheme);
  }, [resolvedTheme]);

  useEffect(() => {
    if (!state.guestModeExpiresAt && !state.webDrop?.expiresAt) return;
    setNowTick(Date.now());
    const id = window.setInterval(() => setNowTick(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [state.guestModeExpiresAt, state.webDrop?.expiresAt]);

  useEffect(() => {
    return () => {
      if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
      if (copiedTimerRef.current) window.clearTimeout(copiedTimerRef.current);
      if (tsTimerRef.current) window.clearTimeout(tsTimerRef.current);
      if (dropCopyTimerRef.current) window.clearTimeout(dropCopyTimerRef.current);
    };
  }, []);

  const pairedDevices = useMemo(
    () =>
      state.devices
        .filter((d) => d.deviceId !== state.selfDevice.deviceId && Boolean(d.paired))
        .sort((a, b) => (a.online !== b.online ? (a.online ? -1 : 1) : a.name.localeCompare(b.name))),
    [state.devices, state.selfDevice.deviceId]
  );

  const nearbyUnpaired = useMemo(
    () =>
      state.devices
        .filter((d) => d.deviceId !== state.selfDevice.deviceId && !d.paired && d.online)
        .sort((a, b) => a.name.localeCompare(b.name)),
    [state.devices, state.selfDevice.deviceId]
  );

  const selectedTarget = useMemo(() => {
    if (state.activeTargetId) {
      const match = pairedDevices.find((d) => d.deviceId === state.activeTargetId);
      if (match) return match;
    }
    return pairedDevices.find((d) => d.online) || pairedDevices[0] || null;
  }, [pairedDevices, state.activeTargetId]);

  useEffect(() => {
    if (!state.pendingPairRequest) setPairingId(null);
  }, [state.pendingPairRequest]);

  const flashNotice = (msg: string) => {
    setNotice(msg);
    if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
    noticeTimerRef.current = window.setTimeout(() => {
      noticeTimerRef.current = null;
      setNotice(null);
    }, 2600);
  };

  const handleRequestPair = async (dev: EnrichedDevice) => {
    setPairingId(dev.deviceId);
    try {
      const res = await window.vela.requestPair(dev.deviceId);
      if (!res.ok) {
        flashNotice(res.error || `Failed to reach ${dev.name}`);
      } else {
        flashNotice(`Pair request sent to ${dev.name}`);
      }
    } finally {
      setPairingId(null);
    }
  };

  const handlePairByIp = async (e: React.FormEvent) => {
    e.preventDefault();
    const addr = ipInput.trim();
    if (!addr || ipPairing) return;
    setIpPairing(true);
    setIpStatus(null);
    const res = await window.vela.pairByIp(addr);
    setIpPairing(false);
    if (!res.ok) {
      setIpStatus({ text: res.error || 'Could not reach device', isError: true });
    } else if (res.message) {
      setIpStatus({ text: res.message, isError: false });
      flashNotice(res.message);
      setIpInput('');
    } else {
      const label = res.peerName || addr;
      const msg = res.code
        ? `Pair request sent to ${label} (${res.code.replace('-', ' ')})`
        : `Connected to ${label}`;
      setIpStatus({ text: msg, isError: false });
      flashNotice(msg);
      setIpInput('');
    }
  };

  const handleCopyTailscaleIp = async () => {
    const tsIp = state.selfDevice.tailscaleIp;
    if (!tsIp) return;
    const ok = await window.vela.copyItem({ kind: 'clipboard', text: tsIp });
    if (ok) {
      setCopiedTsIp(true);
      if (tsTimerRef.current) window.clearTimeout(tsTimerRef.current);
      tsTimerRef.current = window.setTimeout(() => {
        tsTimerRef.current = null;
        setCopiedTsIp(false);
      }, 1700);
    }
  };

  const handleDropFiles = async (e: React.DragEvent, target: EnrichedDevice | null) => {
    e.preventDefault();
    setDropActive(false);
    if (!target) {
      flashNotice('Pair with a nearby device first');
      return;
    }

    const files = Array.from(e.dataTransfer.files || []);
    const paths = window.vela.getFilePaths(files);
    if (!paths.length) {
      const text = e.dataTransfer.getData('text/plain')?.trim();
      if (text) {
        const res = await window.vela.sendClipboard(target.deviceId, text);
        flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Failed');
      }
      return;
    }

    const res = await window.vela.sendFiles(target.deviceId, paths);
    flashNotice(
      res.ok
        ? `Sent ${paths.length} ${paths.length === 1 ? 'file' : 'files'} to ${target.name}`
        : res.error || 'Transfer failed'
    );
  };

  const handleSendFilesTo = async (target: EnrichedDevice) => {
    const res = await window.vela.pickAndSendFiles(target.deviceId);
    if (res.ok) {
      flashNotice(`Sent to ${target.name}`);
    } else if (res.error && res.error !== 'Cancelled') {
      flashNotice(res.error);
    }
  };

  const handleSendFolderTo = async (target: EnrichedDevice) => {
    const res = await window.vela.pickAndSendFolder(target.deviceId);
    if (res.ok) {
      flashNotice(`Sent folder to ${target.name}`);
    } else if (res.error && res.error !== 'Cancelled') {
      flashNotice(res.error);
    }
  };

  const handleSendClipboardTo = async (target: EnrichedDevice) => {
    const res = await window.vela.sendClipboard(target.deviceId);
    flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Clipboard empty');
  };

  const handleCopyHistoryItem = async (item: TransferHistoryItem) => {
    if (copiedTimerRef.current) {
      window.clearTimeout(copiedTimerRef.current);
      copiedTimerRef.current = null;
    }
    setCopiedId(item.id);
    const ok = await window.vela.copyItem(
      item.kind === 'clipboard'
        ? { kind: 'clipboard', text: item.textPreview || item.filename }
        : { kind: item.kind, savedPath: item.savedPath, text: item.textPreview }
    );
    if (ok) {
      copiedTimerRef.current = window.setTimeout(() => {
        copiedTimerRef.current = null;
        setCopiedId((cur) => (cur === item.id ? null : cur));
      }, 1800);
    } else {
      setCopiedId((cur) => (cur === item.id ? null : cur));
      flashNotice('Item no longer available to copy');
    }
  };

  const handleCopyWebDropUrl = async () => {
    const url = state.webDrop?.url;
    if (!url) return;
    const ok = await window.vela.copyItem({ kind: 'clipboard', text: url });
    if (ok) {
      setCopiedDropUrl(true);
      if (dropCopyTimerRef.current) window.clearTimeout(dropCopyTimerRef.current);
      dropCopyTimerRef.current = window.setTimeout(() => {
        dropCopyTimerRef.current = null;
        setCopiedDropUrl(false);
      }, 1700);
    }
  };

  const handleGuestSendTo = async (dev: EnrichedDevice) => {
    setGuestSendingId(dev.deviceId);
    try {
      const res = await window.vela.pickAndSendGuestFile(dev.deviceId);
      if (res.ok) {
        flashNotice(`Guest file sent to ${dev.name}`);
      } else if (res.error && res.error !== 'Cancelled') {
        flashNotice(res.error);
      }
    } finally {
      setGuestSendingId(null);
    }
  };

  const formatCountdown = (expiresAt: number | null | undefined): string => {
    if (!expiresAt) return '';
    const remSec = Math.max(0, Math.ceil((expiresAt - nowTick) / 1000));
    const m = Math.floor(remSec / 60);
    const s = remSec % 60;
    return `${m}:${String(s).padStart(2, '0')}`;
  };

  const guestActive = Boolean(state.guestModeExpiresAt && state.guestModeExpiresAt > nowTick);
  const guestCountdown = guestActive ? formatCountdown(state.guestModeExpiresAt) : '';
  const webDrop = state.webDrop;
  const webDropActive = Boolean(webDrop?.active && (!webDrop.expiresAt || webDrop.expiresAt > nowTick));
  const webDropCountdown = webDropActive ? formatCountdown(webDrop.expiresAt) : '';
  const pendingGuest = state.pendingGuestRequest;

  const pairedOnlineCount = pairedDevices.filter((d) => d.online).length;
  const pendingPair = state.pendingPairRequest;
  const networkSummary =
    pairedOnlineCount > 0
      ? `${pairedOnlineCount} paired online`
      : nearbyUnpaired.length > 0
        ? `${nearbyUnpaired.length} nearby`
        : 'LAN Ready';

  return (
    <div className="popover-shell">
      <header className="popover-header">
        <div className="popover-brand">
          <div className="popover-brand-mark" aria-hidden="true">
            <svg viewBox="0 0 100 100" width="32" height="32" className="vela-brand-svg">
              <defs>
                <linearGradient id="pop-vela-bg" x1="50%" y1="0%" x2="50%" y2="100%">
                  <stop offset="0%" stopColor="#1C2842" />
                  <stop offset="52%" stopColor="#111829" />
                  <stop offset="100%" stopColor="#090D16" />
                </linearGradient>
                <linearGradient id="pop-vela-fore" x1="88%" y1="12%" x2="14%" y2="92%">
                  <stop offset="0%" stopColor="#D6ECFF" />
                  <stop offset="48%" stopColor="#A5D2FE" />
                  <stop offset="100%" stopColor="#93C5FD" />
                </linearGradient>
                <linearGradient id="pop-vela-main" x1="45%" y1="0%" x2="55%" y2="100%">
                  <stop offset="0%" stopColor="#FFFFFF" />
                  <stop offset="68%" stopColor="#F4FAFF" />
                  <stop offset="100%" stopColor="#E4F0FD" />
                </linearGradient>
                <linearGradient id="pop-vela-arc" x1="0%" y1="50%" x2="100%" y2="50%">
                  <stop offset="0%" stopColor="#FFFFFF" />
                  <stop offset="48%" stopColor="#ECF5FF" />
                  <stop offset="78%" stopColor="#BAE6FD" />
                  <stop offset="100%" stopColor="#93C5FD" />
                </linearGradient>
              </defs>
              <path
                fill="url(#pop-vela-bg)"
                d="M 50,0 C 83.2,0 100,16.8 100,50 C 100,83.2 83.2,100 50,100 C 16.8,100 0,83.2 0,50 C 0,16.8 16.8,0 50,0 Z"
              />
              <path
                fill="url(#pop-vela-fore)"
                d="M 53.3,31.3 C 50.6,41.8 44.5,51.6 34.5,59.0 Q 25.6,60.2 18.5,64.0 C 24.4,54.8 39.2,43.0 53.3,31.3 Z"
              />
              <path
                fill="url(#pop-vela-main)"
                d="M 58.2,20.6 C 70.5,27.5 78.8,41.8 76.5,56.5 Q 75.8,60.0 74.4,62.3 Q 58.8,57.4 41.5,58.9 C 51.8,50.8 58.6,37.8 58.2,20.6 Z"
              />
              <path
                fill="url(#pop-vela-arc)"
                d="M 11.8,73.2 Q 50.0,51.4 88.2,73.2 Q 50.0,58.9 11.8,73.2 Z"
              />
            </svg>
          </div>
          <div className="popover-brand-copy">
            <div className="popover-title">Vela</div>
            <div className="popover-subtitle">
              <span className={`pop-dot ${pairedOnlineCount > 0 ? 'is-ready' : 'is-live'}`} />
              <span className="popover-subtitle-text">
                {state.selfDevice.name} · {networkSummary}
              </span>
            </div>
          </div>
        </div>

        <div className="popover-header-actions">
          <button
            type="button"
            className="pop-icon-btn"
            title="Scan local network"
            onClick={() => {
              window.vela.refreshDiscovery();
              flashNotice('Scanning local network…');
            }}
          >
            <RefreshCw size={13} />
          </button>
          <button
            type="button"
            className="pop-icon-btn"
            title="Open Downloads folder"
            onClick={() => void window.vela.openDropFolder()}
          >
            <FolderOpen size={14} />
          </button>
          <button
            type="button"
            className="pop-icon-btn"
            title="Open Celestial Portal (Ctrl+Shift+B)"
            onClick={() => {
              window.vela.hidePopover();
              window.vela.openPortal();
            }}
          >
            <Upload size={14} />
          </button>
          <button
            type="button"
            className="pop-icon-btn"
            title={
              resolvedTheme === 'dark' ? 'Switch to Moonstone Light' : 'Switch to Smoked Obsidian'
            }
            onClick={() => setManualTheme(resolvedTheme === 'dark' ? 'light' : 'dark')}
          >
            {resolvedTheme === 'dark' ? <Sun size={13} /> : <Moon size={13} />}
          </button>
          <button
            type="button"
            className="pop-icon-btn"
            title="Close"
            onClick={() => window.vela.hidePopover()}
          >
            <X size={14} />
          </button>
        </div>
      </header>

      <div className="popover-body">
        {(notice || state.activeOutgoing) && (
          <div className="popover-notice">
            <span className="pop-dot is-live" />
            <span className="popover-notice-text">
              {state.activeOutgoing
                ? `${state.activeOutgoing.status === 'complete' ? 'Sent' : `${state.activeOutgoing.pct}%`} · ${state.activeOutgoing.filename} → ${state.activeOutgoing.toName}`
                : notice}
            </span>
          </div>
        )}

        {/* Pending Pair Banner */}
        {pendingPair && (() => {
          const pairDigits = pendingPair.code.replace(/\D/g, '');
          const quietCode =
            pairDigits.length === 6
              ? `${pairDigits.slice(0, 3)} ${pairDigits.slice(3)}`
              : pendingPair.code.replace(/-/g, ' ');
          const pairRoute = pendingPair.peerLanIp
            ? 'LAN'
            : pendingPair.peerTailscaleIp
              ? 'Tailscale'
              : 'Nearby';
          return (
            <section className="popover-pair-banner">
              <div className="popover-pair-banner-top">
                <div className="popover-pair-icon">
                  <Link2 size={14} />
                </div>
                <div className="popover-pair-info">
                  <div className="popover-pair-heading">
                    {pendingPair.direction === 'incoming'
                      ? `${pendingPair.peerName} wants to pair`
                      : `Pairing with ${pendingPair.peerName}…`}
                  </div>
                  <div className="popover-pair-code-line">
                    {pairRoute} · <span className="pop-mono">{quietCode}</span>
                  </div>
                </div>
              </div>
              {pendingPair.direction === 'incoming' ? (
                <div className="popover-pair-btn-row">
                  <button
                    type="button"
                    className="pop-btn-pearl"
                    onClick={() => void window.vela.respondPair(pendingPair.requestId, true)}
                  >
                    <Check size={13} strokeWidth={2.3} />
                    <span>Accept</span>
                  </button>
                  <button
                    type="button"
                    className="pop-btn-quiet"
                    onClick={() => void window.vela.respondPair(pendingPair.requestId, false)}
                  >
                    <X size={13} />
                    <span>Decline</span>
                  </button>
                </div>
              ) : (
                <div className="popover-pair-btn-row">
                  <button
                    type="button"
                    className="pop-btn-quiet"
                    onClick={() => void window.vela.respondPair(pendingPair.requestId, false)}
                  >
                    <X size={13} />
                    <span>Cancel</span>
                  </button>
                </div>
              )}
            </section>
          );
        })()}

        {/* Pending Guest Share Banner */}
        {pendingGuest && (
          <section className="popover-pair-banner">
            <div className="popover-pair-banner-top">
              <div className="popover-pair-icon">
                <Radio size={14} />
              </div>
              <div className="popover-pair-info">
                <div className="popover-pair-heading">
                  {pendingGuest.fromName} wants to send (Guest)
                </div>
                <div className="popover-pair-code-line">
                  {pendingGuest.fileName} · {formatBytes(pendingGuest.fileSize)}
                </div>
              </div>
            </div>
            <div className="popover-pair-btn-row">
              <button
                type="button"
                className="pop-btn-pearl"
                onClick={() => void window.vela.respondGuestRequest(pendingGuest.requestId, true)}
              >
                <Check size={13} strokeWidth={2.3} />
                <span>Accept</span>
              </button>
              <button
                type="button"
                className="pop-btn-quiet"
                onClick={() => void window.vela.respondGuestRequest(pendingGuest.requestId, false)}
              >
                <X size={13} />
                <span>Decline</span>
              </button>
            </div>
          </section>
        )}

        {/* Paired Devices */}
        <section className="popover-section">
          <div className="popover-section-row">
            <span className="popover-section-label">Paired Devices</span>
            <span className="popover-count">{pairedDevices.length}</span>
          </div>

          {pairedDevices.length === 0 ? (
            <div className="popover-empty-card">
              <Radar size={15} />
              <span>No paired devices yet. Pair a nearby device below to start beaming.</span>
            </div>
          ) : (
            <div className="popover-device-list">
              {pairedDevices.map((dev) => {
                const st = formatDeviceStatus(dev);
                const isSel = selectedTarget?.deviceId === dev.deviceId;
                const isProximity = state.proximityLockedDeviceId === dev.deviceId;
                const dotClass =
                  st.tone === 'ready'
                    ? 'is-ready'
                    : st.tone === 'always'
                      ? 'is-live'
                      : 'is-offline';
                return (
                  <div
                    key={dev.deviceId}
                    className={`pop-device-card ${isSel ? 'is-selected' : ''}`}
                    onClick={() => void window.vela.setActiveTarget(dev.deviceId)}
                    onDragOver={(e) => {
                      e.preventDefault();
                      void window.vela.setActiveTarget(dev.deviceId);
                    }}
                    onDrop={(e) => void handleDropFiles(e, dev)}
                  >
                    <div className={`pop-device-well ${isSel ? 'is-selected' : ''}`}>
                      <DeviceGlyph kind={dev.kind} size={16} />
                    </div>
                    <div className="pop-device-meta">
                      <div className="pop-device-name">
                        <span className="pop-device-name-text">{dev.name}</span>
                        {isSel && <span className="pop-target-tag">Portal</span>}
                      </div>
                      <div className="pop-device-status">
                        <span className={`pop-dot ${dotClass}`} />
                        <span>{st.label}</span>
                        {isProximity && <span className="pop-proximity-note">· Nearby</span>}
                      </div>
                    </div>
                    <div className="pop-device-actions">
                      <button
                        type="button"
                        className="pop-micro-btn"
                        title={dev.online ? `Send files to ${dev.name}` : `${dev.name} is offline`}
                        disabled={!dev.online}
                        onClick={(e) => {
                          e.stopPropagation();
                          void handleSendFilesTo(dev);
                        }}
                      >
                        <Upload size={12} />
                      </button>
                      <button
                        type="button"
                        className="pop-micro-btn"
                        title={
                          dev.online ? `Send clipboard to ${dev.name}` : `${dev.name} is offline`
                        }
                        disabled={!dev.online}
                        onClick={(e) => {
                          e.stopPropagation();
                          void handleSendClipboardTo(dev);
                        }}
                      >
                        <Clipboard size={12} />
                      </button>
                      <button
                        type="button"
                        className="pop-micro-btn is-danger"
                        title={`Unpair ${dev.name}`}
                        onClick={(e) => {
                          e.stopPropagation();
                          void window.vela.unpairDevice(dev.deviceId);
                          flashNotice(`Unpaired ${dev.name}`);
                        }}
                      >
                        <Unlink size={12} />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {selectedTarget && (
            <div
              className={`pop-dropzone ${dropActive ? 'is-active' : ''}`}
              onDragEnter={(e) => {
                e.preventDefault();
                setDropActive(true);
              }}
              onDragOver={(e) => {
                e.preventDefault();
                if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy';
                setDropActive(true);
              }}
              onDragLeave={() => setDropActive(false)}
              onDrop={(e) => void handleDropFiles(e, selectedTarget)}
              onClick={() => void handleSendFilesTo(selectedTarget)}
            >
              <div className="pop-dropzone-copy">
                <div className="pop-dropzone-main">Drop files or folders for {selectedTarget.name}</div>
                <div className="pop-dropzone-sub">
                  {selectedTarget.online
                    ? 'Or drag straight into the top Celestial Portal'
                    : 'Waiting for LAN or Tailscale connection'}
                </div>
              </div>
              <div className="pop-dropzone-actions">
                <button
                  type="button"
                  className="pop-micro-btn"
                  title={`Send folder to ${selectedTarget.name}`}
                  disabled={!selectedTarget.online}
                  onClick={(e) => {
                    e.stopPropagation();
                    void handleSendFolderTo(selectedTarget);
                  }}
                >
                  <FolderOpen size={12} />
                </button>
                <button
                  type="button"
                  className="pop-btn-pearl is-sm"
                  disabled={!selectedTarget.online}
                  onClick={(e) => {
                    e.stopPropagation();
                    void handleSendFilesTo(selectedTarget);
                  }}
                >
                  <Upload size={12} />
                  <span>Send</span>
                </button>
              </div>
            </div>
          )}
        </section>

        {/* Nearby, Web Drop / QR & Pair via IP / Tailscale */}
        <section className="popover-section">
          <div className="popover-section-row">
            <span className="popover-section-label">Nearby</span>
            <div className="popover-section-tools">
              <button
                type="button"
                className={`pop-ip-toggle ${showWebDrop || webDropActive ? 'is-open' : ''}`}
                onClick={() => setShowWebDrop((v) => !v)}
              >
                <QrCode size={11} />
                <span>{webDropActive ? `Web Drop · ${webDropCountdown}` : 'Web Drop / QR'}</span>
              </button>
              <button
                type="button"
                className={`pop-ip-toggle ${showIpPair ? 'is-open' : ''}`}
                onClick={() => {
                  setShowIpPair((v) => !v);
                  setIpStatus(null);
                }}
              >
                <Globe size={11} />
                <span>IP / Tailscale</span>
              </button>
              <span className="popover-count">{nearbyUnpaired.length}</span>
            </div>
          </div>

          {(showWebDrop || webDropActive) && (
            <div className="pop-webdrop-card">
              <div className="pop-webdrop-head">
                <div className="pop-webdrop-title-wrap">
                  <span className={`pop-dot ${webDropActive ? 'is-ready' : 'is-offline'}`} />
                  <span className="pop-webdrop-title">Zero-Install Web Drop</span>
                  {webDropActive && (
                    <span className="pop-webdrop-timer pop-mono">{webDropCountdown}</span>
                  )}
                </div>
                {webDropActive ? (
                  <button
                    type="button"
                    className="pop-ts-btn"
                    onClick={async () => {
                      await window.vela.stopWebDrop();
                      flashNotice('Web Drop stopped');
                    }}
                  >
                    <X size={11} />
                    <span>Stop</span>
                  </button>
                ) : (
                  <button
                    type="button"
                    className="pop-btn-pearl is-xs"
                    onClick={async () => {
                      await window.vela.startWebDrop();
                      setShowWebDrop(true);
                      flashNotice('Web Drop active for 15m');
                    }}
                  >
                    <QrCode size={11} />
                    <span>Start</span>
                  </button>
                )}
              </div>

              {webDropActive && webDrop ? (
                <>
                  <div className="pop-webdrop-grid">
                    {webDrop.qrSvg && (
                      <div
                        className="pop-webdrop-qr"
                        dangerouslySetInnerHTML={{ __html: webDrop.qrSvg }}
                      />
                    )}
                    <div className="pop-webdrop-meta">
                      <div className="pop-webdrop-pin-row">
                        <span className="pop-ts-label">PIN</span>
                        <span className="pop-webdrop-pin pop-mono">
                          {webDrop.pin.length === 6
                            ? `${webDrop.pin.slice(0, 3)} ${webDrop.pin.slice(3)}`
                            : webDrop.pin}
                        </span>
                      </div>
                      <div className="pop-webdrop-url pop-mono" title={webDrop.url}>
                        {webDrop.url.replace(/\?pin=.*/, '')}
                      </div>
                      <div className="pop-webdrop-actions">
                        <button
                          type="button"
                          className={`pop-ts-btn ${copiedDropUrl ? 'is-copied' : ''}`}
                          onClick={() => void handleCopyWebDropUrl()}
                        >
                          {copiedDropUrl ? <Check size={11} strokeWidth={2.5} /> : <Copy size={11} />}
                          <span>{copiedDropUrl ? 'Copied' : 'Copy URL'}</span>
                        </button>
                        <button
                          type="button"
                          className="pop-ts-btn"
                          onClick={() => void window.vela.pickWebDropFiles()}
                        >
                          <Upload size={11} />
                          <span>Share File</span>
                        </button>
                      </div>
                    </div>
                  </div>

                  {webDrop.sharedFiles.length > 0 && (
                    <div className="pop-webdrop-files">
                      {webDrop.sharedFiles.map((f) => (
                        <div key={f.id} className="pop-webdrop-file-row">
                          <span className="pop-webdrop-file-name" title={f.name}>
                            {f.name}
                          </span>
                          <span className="pop-webdrop-file-size">{formatBytes(f.sizeBytes)}</span>
                          <button
                            type="button"
                            className="pop-webdrop-rm"
                            title="Remove shared file"
                            onClick={() => void window.vela.removeWebDropFile(f.id)}
                          >
                            <X size={11} />
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                </>
              ) : (
                <div className="pop-webdrop-sub">
                  Share &amp; receive files with any iPhone, Mac, or Linux browser on the same Wi-Fi — zero app install.
                </div>
              )}
            </div>
          )}

          {state.selfDevice.tailscaleIp && (
            <div className="pop-ts-bar">
              <div className="pop-ts-copy">
                <span className="pop-ts-label">Tailscale</span>
                <span className="pop-ts-val">{state.selfDevice.tailscaleIp}</span>
              </div>
              <button
                type="button"
                className={`pop-ts-btn ${copiedTsIp ? 'is-copied' : ''}`}
                onClick={() => void handleCopyTailscaleIp()}
              >
                {copiedTsIp ? <Check size={11} strokeWidth={2.5} /> : <Copy size={11} />}
                <span>{copiedTsIp ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
          )}

          {showIpPair && (
            <form className="pop-ip-form" onSubmit={(e) => void handlePairByIp(e)}>
              <div className="pop-ip-row">
                <input
                  type="text"
                  className="pop-ip-input"
                  placeholder="100.x.y.z or IP:port"
                  value={ipInput}
                  onChange={(e) => setIpInput(e.target.value)}
                  disabled={ipPairing}
                />
                <button
                  type="submit"
                  className="pop-btn-pearl is-sm"
                  disabled={ipPairing || !ipInput.trim()}
                >
                  <Link2 size={12} />
                  <span>{ipPairing ? 'Probing…' : 'Pair'}</span>
                </button>
              </div>
              {ipStatus && (
                <div className={`pop-ip-status ${ipStatus.isError ? 'is-err' : 'is-ok'}`}>
                  {ipStatus.text}
                </div>
              )}
            </form>
          )}

          {nearbyUnpaired.length === 0 ? (
            <div className="popover-empty-subtle">
              Open Vela on another PC or Android on the same Wi-Fi to pair.
            </div>
          ) : (
            <div className="popover-device-list">
              {nearbyUnpaired.map((dev) => {
                const isSending =
                  pairingId === dev.deviceId ||
                  (pendingPair?.direction === 'outgoing' && pendingPair.peerId === dev.deviceId);
                return (
                  <div key={dev.deviceId} className="pop-device-card">
                    <div className="pop-device-well">
                      <DeviceGlyph kind={dev.kind} size={16} />
                    </div>
                    <div className="pop-device-meta">
                      <div className="pop-device-name">
                        <span className="pop-device-name-text">{dev.name}</span>
                        {dev.guestMode && <span className="pop-target-tag">Guest</span>}
                      </div>
                      <div className="pop-device-status">
                        <span className="pop-dot is-ready" />
                        <span className="pop-mono">{dev.lanIp || dev.tailscaleIp || 'LAN'}</span>
                      </div>
                    </div>
                    <div className="pop-device-actions">
                      {dev.guestMode && (
                        <button
                          type="button"
                          className="pop-btn-quiet is-sm"
                          disabled={guestSendingId === dev.deviceId}
                          onClick={() => void handleGuestSendTo(dev)}
                        >
                          <Upload size={11} />
                          <span>{guestSendingId === dev.deviceId ? 'Wait…' : 'Send (Guest)'}</span>
                        </button>
                      )}
                      <button
                        type="button"
                        className="pop-btn-pearl is-sm"
                        disabled={pairingId === dev.deviceId}
                        onClick={() => void handleRequestPair(dev)}
                      >
                        <Link2 size={12} />
                        <span>{isSending ? 'Sent…' : 'Pair'}</span>
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>

        {/* Preferences & Celestial Toggles */}
        <section className="popover-section">
          <div className="popover-section-row">
            <span className="popover-section-label">Preferences</span>
          </div>

          <div className="pop-settings-group">
            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <Radio size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">
                    Everyone (10m)
                    {guestActive && (
                      <span className="pop-guest-countdown pop-mono"> · {guestCountdown}</span>
                    )}
                  </div>
                  <div className="pop-setting-sub">
                    {guestActive
                      ? 'Visible to nearby guests · Approval required'
                      : 'Receive files from nearby guests without pairing'}
                  </div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={guestActive}
                aria-label="Everyone (10m)"
                className={`celestial-switch ${guestActive ? 'is-on' : ''}`}
                onClick={async () => {
                  const res = await window.vela.setGuestMode(!guestActive);
                  flashNotice(res.active ? 'Everyone (10m) Guest Share ON' : 'Guest Share OFF');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>

            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <Clipboard size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">Auto Clipboard</div>
                  <div className="pop-setting-sub">Sync copied text &amp; images across devices</div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={state.autoClipboardSync}
                aria-label="Auto Clipboard"
                className={`celestial-switch ${state.autoClipboardSync ? 'is-on' : ''}`}
                onClick={async () => {
                  const next = await window.vela.setAutoClipboardSync(!state.autoClipboardSync);
                  flashNotice(next ? 'Auto clipboard ON' : 'Auto clipboard paused');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>

            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <FolderOpen size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">Auto-Open Folder</div>
                  <div className="pop-setting-sub">Reveal saved photos, videos &amp; files</div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={state.autoOpenReceived}
                aria-label="Auto-Open Folder"
                className={`celestial-switch ${state.autoOpenReceived ? 'is-on' : ''}`}
                onClick={async () => {
                  const next = await window.vela.setAutoOpenReceived(!state.autoOpenReceived);
                  flashNotice(next ? 'Auto-open folder ON' : 'Auto-open folder OFF');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>

            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <FolderTree size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">Sort by Category</div>
                  <div className="pop-setting-sub">Organize into Images, Videos, Documents…</div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={state.sortByCategory}
                aria-label="Sort by Category"
                className={`celestial-switch ${state.sortByCategory ? 'is-on' : ''}`}
                onClick={async () => {
                  const next = await window.vela.setSortByCategory(!state.sortByCategory);
                  flashNotice(next ? 'Sort by category ON' : 'Sort by category OFF');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>

            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <Bluetooth size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">BLE Proximity</div>
                  <div className="pop-setting-sub">
                    {!state.bleProximityEnabled
                      ? 'Paused'
                      : state.bleStatus === 'available'
                        ? 'Ready · Bring paired phone close'
                        : state.bleStatus === 'disabled'
                          ? 'Bluetooth off · Enable to auto-target'
                          : 'Bluetooth LE adapter unavailable'}
                  </div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={state.bleProximityEnabled}
                aria-label="BLE Proximity"
                className={`celestial-switch ${state.bleProximityEnabled ? 'is-on' : ''}`}
                onClick={async () => {
                  const next = await window.vela.setBleProximityEnabled(!state.bleProximityEnabled);
                  flashNotice(next ? 'BLE Proximity ON' : 'BLE Proximity paused');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>

            <div className="pop-setting-row">
              <div className="pop-setting-left">
                <div className="pop-setting-icon">
                  <Power size={14} />
                </div>
                <div className="pop-setting-copy">
                  <div className="pop-setting-title">Start on Login</div>
                  <div className="pop-setting-sub">Launch quietly in the system tray</div>
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={state.startOnLogin}
                aria-label="Start on Login"
                className={`celestial-switch ${state.startOnLogin ? 'is-on' : ''}`}
                onClick={async () => {
                  const next = await window.vela.setStartOnLogin(!state.startOnLogin);
                  flashNotice(next ? 'Start on login enabled' : 'Start on login disabled');
                }}
              >
                <span className="celestial-switch-thumb" />
              </button>
            </div>
          </div>
        </section>

        {/* Activity History */}
        <section className="popover-history">
          <div className="popover-section-row">
            <span className="popover-section-label">Activity History</span>
            <span className="popover-count">{state.history.length}</span>
          </div>

          {state.history.length === 0 ? (
            <div className="popover-empty">
              <p>
                Drag any file into the top Celestial Portal or press <kbd>Ctrl+Shift+B</kbd>.
              </p>
            </div>
          ) : (
            <div className="popover-history-list">
              {state.history.map((item) => {
                const isCopied = copiedId === item.id;
                const canCopy = item.kind === 'clipboard' || Boolean(item.savedPath);
                return (
                  <div key={item.id} className="pop-history-row">
                    <div className="pop-history-thumb">
                      {item.thumbBase64 ? (
                        <img
                          src={thumbSrcFromBase64(item.thumbBase64)}
                          alt=""
                          className="pop-history-img"
                        />
                      ) : (
                        <HistoryFileGlyph item={item} />
                      )}
                      <span
                        className={`pop-history-dir ${item.direction}`}
                        aria-hidden="true"
                      >
                        {item.direction === 'in' ? (
                          <ArrowDownLeft size={9} strokeWidth={2.4} />
                        ) : (
                          <ArrowUpRight size={9} strokeWidth={2.4} />
                        )}
                      </span>
                    </div>

                    <div className="pop-history-info">
                      <div className="pop-history-filename" title={item.filename}>
                        {item.kind === 'clipboard' && item.textPreview
                          ? item.textPreview
                          : item.filename}
                      </div>
                      <div className={`pop-history-meta ${isCopied ? 'is-copied' : ''}`}>
                        {isCopied
                          ? 'Copied · Ctrl+V'
                          : `${item.peerName} · ${item.savedFolder || formatViaBadge(item.via)} · ${formatBytes(item.sizeBytes)} · ${formatRelativeTime(item.timestamp)}`}
                      </div>
                    </div>

                    <div className="pop-history-actions">
                      {item.savedPath && (
                        <button
                          type="button"
                          className="pop-btn-pearl is-xs"
                          title="Open"
                          onClick={() => void window.vela.openPath(item.savedPath!)}
                        >
                          <span>Open</span>
                        </button>
                      )}
                      {canCopy && (
                        <button
                          type="button"
                          data-qa-copy-btn={item.id}
                          className={`pop-micro-btn ${isCopied ? 'is-copied' : ''}`}
                          title={
                            isCopied
                              ? 'Copied · Ctrl+V'
                              : item.kind === 'clipboard'
                                ? 'Copy text'
                                : 'Copy file'
                          }
                          onClick={() => void handleCopyHistoryItem(item)}
                        >
                          {isCopied ? <Check size={12} strokeWidth={2.5} /> : <Copy size={12} />}
                        </button>
                      )}
                      {item.savedPath && (
                        <button
                          type="button"
                          className="pop-micro-btn"
                          title="Show in Folder"
                          onClick={() => void window.vela.revealInFolder(item.savedPath!)}
                        >
                          <FolderOpen size={12} />
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
