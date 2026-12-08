import { useEffect, useMemo, useState } from 'react';
import {
  ArrowDownLeft,
  ArrowUpRight,
  Bluetooth,
  Check,
  Clipboard,
  Copy,
  ExternalLink,
  FolderOpen,
  FolderTree,
  Globe,
  HardDrive,
  Laptop,
  Link2,
  Radar,
  RefreshCw,
  Smartphone,
  Unlink,
  Upload,
  X,
} from 'lucide-react';
import type { DesktopStateSnapshot, EnrichedDevice } from '../../shared/ipc';
import {
  formatBytes,
  formatDeviceStatus,
  formatRelativeTime,
  formatViaBadge,
} from '../utils/format';

function DeviceGlyph({ kind, size = 17 }: { kind: EnrichedDevice['kind']; size?: number }) {
  if (kind === 'phone') return <Smartphone size={size} strokeWidth={1.85} />;
  if (kind === 'server') return <HardDrive size={size} strokeWidth={1.85} />;
  return <Laptop size={size} strokeWidth={1.85} />;
}

export function PopoverView({ state }: { state: DesktopStateSnapshot }) {
  const [dropActive, setDropActive] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [pairingId, setPairingId] = useState<string | null>(null);
  const [showIpPair, setShowIpPair] = useState(false);
  const [ipInput, setIpInput] = useState('');
  const [ipPairing, setIpPairing] = useState(false);
  const [ipStatus, setIpStatus] = useState<{ text: string; isError: boolean } | null>(null);
  const [copiedTsIp, setCopiedTsIp] = useState(false);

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
      const m = pairedDevices.find((d) => d.deviceId === state.activeTargetId);
      if (m) return m;
    }
    return pairedDevices.find((d) => d.online) || pairedDevices[0] || null;
  }, [pairedDevices, state.activeTargetId]);

  useEffect(() => {
    if (!state.pendingPairRequest) setPairingId(null);
  }, [state.pendingPairRequest]);

  const flashNotice = (msg: string) => {
    setNotice(msg);
    window.setTimeout(() => setNotice(null), 2600);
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
      const msg = res.code ? `Pair request sent to ${label} (${res.code.replace('-', ' ')})` : `Connected to ${label}`;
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
      window.setTimeout(() => setCopiedTsIp(false), 1600);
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

  const handleBrowseFiles = async () => {
    if (!selectedTarget) return;
    const res = await window.vela.pickAndSendFiles(selectedTarget.deviceId);
    if (res.ok) {
      flashNotice(`Sent to ${selectedTarget.name}`);
    } else if (res.error && res.error !== 'Cancelled') {
      flashNotice(res.error);
    }
  };

  const handleManualClipboard = async () => {
    if (!selectedTarget) return;
    const res = await window.vela.sendClipboard(selectedTarget.deviceId);
    flashNotice(res.ok ? `Clipboard sent to ${selectedTarget.name}` : res.error || 'Empty');
  };

  const pairedOnlineCount = pairedDevices.filter((d) => d.online).length;
  const pendingPair = state.pendingPairRequest;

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
                  <stop offset="100%" stopColor="#0A0F1A" />
                </linearGradient>
                <linearGradient id="pop-vela-fore" x1="88%" y1="12%" x2="14%" y2="92%">
                  <stop offset="0%" stopColor="#C7E3FF" />
                  <stop offset="48%" stopColor="#9AC9FD" />
                  <stop offset="100%" stopColor="#7EB9FB" />
                </linearGradient>
                <linearGradient id="pop-vela-main" x1="45%" y1="0%" x2="55%" y2="100%">
                  <stop offset="0%" stopColor="#FFFFFF" />
                  <stop offset="68%" stopColor="#F6F9FE" />
                  <stop offset="100%" stopColor="#EAF2FE" />
                </linearGradient>
                <linearGradient id="pop-vela-arc" x1="0%" y1="50%" x2="100%" y2="50%">
                  <stop offset="0%" stopColor="#FFFFFF" />
                  <stop offset="46%" stopColor="#F1F7FF" />
                  <stop offset="76%" stopColor="#B9DCFE" />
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
          <div>
            <div className="popover-title">Vela</div>
            <div className="popover-subtitle">
              <span className={`status-dot ${pairedOnlineCount > 0 ? 'dot-ready' : 'dot-always'}`} />
              <span>
                {state.selfDevice.name} ·{' '}
                {pairedOnlineCount > 0
                  ? `${pairedOnlineCount} paired online`
                  : nearbyUnpaired.length > 0
                    ? `${nearbyUnpaired.length} nearby to pair`
                    : 'LAN Discovery Active'}
              </span>
            </div>
          </div>
        </div>

        <div className="popover-header-actions">
          <button
            type="button"
            className="icon-btn"
            title="Scan nearby devices"
            onClick={() => {
              window.vela.refreshDiscovery();
              flashNotice('Scanning local network…');
            }}
          >
            <RefreshCw size={14} />
          </button>
          <button
            type="button"
            className="icon-btn"
            title="Open Downloads folder"
            onClick={() => void window.vela.openDropFolder()}
          >
            <FolderOpen size={15} />
          </button>
          <button
            type="button"
            className="icon-btn"
            title="Open Top Portal (Ctrl+Shift+B)"
            onClick={() => {
              window.vela.hidePopover();
              window.vela.openPortal();
            }}
          >
            <Upload size={15} />
          </button>
          <button
            type="button"
            className="icon-btn"
            title="Close"
            onClick={() => window.vela.hidePopover()}
          >
            <X size={15} />
          </button>
        </div>
      </header>

      {/* Pending Pair Banner (1-Tap AirDrop/HMOS) */}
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
                  {pairRoute} · {quietCode}
                </div>
              </div>
            </div>
            {pendingPair.direction === 'incoming' ? (
              <div className="popover-pair-btn-row">
                <button
                  type="button"
                  className="hmos-action-pill primary"
                  onClick={() => void window.vela.respondPair(pendingPair.requestId, true)}
                >
                  <Check size={13} />
                  <span>Accept</span>
                </button>
                <button
                  type="button"
                  className="hmos-action-pill"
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
                  className="hmos-action-pill"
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

      {/* Paired Devices */}
      <section className="popover-section">
        <div className="popover-section-row">
          <span className="popover-section-label">Paired Devices</span>
          <span className="popover-count">{pairedDevices.length}</span>
        </div>

        {pairedDevices.length === 0 ? (
          <div className="popover-empty-card">
            <Radar size={16} />
            <span>No paired devices yet. Pair a nearby device below to start beaming.</span>
          </div>
        ) : (
          <div className="popover-device-list">
            {pairedDevices.map((dev) => {
              const st = formatDeviceStatus(dev);
              const isSel = selectedTarget?.deviceId === dev.deviceId;
              return (
                <div
                  key={dev.deviceId}
                  className={`popover-device-row ${isSel ? 'is-selected' : ''}`}
                  onClick={() => void window.vela.setActiveTarget(dev.deviceId)}
                  onDragOver={(e) => {
                    e.preventDefault();
                    void window.vela.setActiveTarget(dev.deviceId);
                  }}
                  onDrop={(e) => void handleDropFiles(e, dev)}
                >
                  <div className={`hmos-device-well small ${isSel ? 'is-active' : ''}`}>
                    <DeviceGlyph kind={dev.kind} size={16} />
                  </div>
                  <div className="popover-device-meta">
                    <div className="device-card-name">
                      {dev.name}
                      {state.proximityLockedDeviceId === dev.deviceId && (
                        <span className="active-pill">Nearby</span>
                      )}
                      {isSel && <span className="active-pill">Portal Target</span>}
                    </div>
                    <div className="device-card-status">
                      <span className={`status-dot dot-${st.tone}`} />
                      <span>{st.label}</span>
                    </div>
                  </div>
                  <button
                    type="button"
                    className="micro-btn"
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
              );
            })}
          </div>
        )}
      </section>

      {/* Nearby Unpaired LAN Devices + Optional Pair via IP / Tailscale */}
      <section className="popover-section">
        <div className="popover-section-row">
          <span className="popover-section-label">Nearby on Wi-Fi / LAN</span>
          <div className="popover-section-tools">
            <button
              type="button"
              className={`popover-ip-toggle ${showIpPair ? 'is-open' : ''}`}
              onClick={() => {
                setShowIpPair((v) => !v);
                setIpStatus(null);
              }}
            >
              <Globe size={11} />
              <span>Pair via IP / Tailscale</span>
            </button>
            <span className="popover-count">{nearbyUnpaired.length}</span>
          </div>
        </div>

        {state.selfDevice.tailscaleIp && (
          <div className="popover-tailscale-bar">
            <div className="popover-tailscale-copy">
              <span className="popover-tailscale-label">My Tailscale IP</span>
              <span className="popover-tailscale-val">{state.selfDevice.tailscaleIp}</span>
            </div>
            <button
              type="button"
              className={`popover-tailscale-btn ${copiedTsIp ? 'is-copied' : ''}`}
              onClick={() => void handleCopyTailscaleIp()}
            >
              {copiedTsIp ? <Check size={11} strokeWidth={2.5} /> : <Copy size={11} />}
              <span>{copiedTsIp ? 'Copied' : 'Copy'}</span>
            </button>
          </div>
        )}

        {showIpPair && (
          <form className="popover-ip-form" onSubmit={(e) => void handlePairByIp(e)}>
            <div className="popover-ip-row">
              <input
                type="text"
                className="popover-ip-input"
                placeholder="100.x.y.z or IP:port"
                value={ipInput}
                onChange={(e) => setIpInput(e.target.value)}
                disabled={ipPairing}
              />
              <button
                type="submit"
                className="popover-pair-cta"
                disabled={ipPairing || !ipInput.trim()}
              >
                <Link2 size={12} />
                <span>{ipPairing ? 'Probing…' : 'Pair'}</span>
              </button>
            </div>
            {ipStatus && (
              <div className={`popover-ip-status ${ipStatus.isError ? 'is-err' : 'is-ok'}`}>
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
            {nearbyUnpaired.map((dev) => (
              <div key={dev.deviceId} className="popover-device-row">
                <div className="hmos-device-well small">
                  <DeviceGlyph kind={dev.kind} size={16} />
                </div>
                <div className="popover-device-meta">
                  <div className="device-card-name">{dev.name}</div>
                  <div className="device-card-status">
                    <span className="status-dot dot-ready" />
                    <span>{dev.lanIp}</span>
                  </div>
                </div>
                <button
                  type="button"
                  className="popover-pair-cta"
                  disabled={pairingId === dev.deviceId}
                  onClick={() => void handleRequestPair(dev)}
                >
                  <Link2 size={12} />
                  <span>
                    {pairingId === dev.deviceId ||
                    (pendingPair?.direction === 'outgoing' && pendingPair.peerId === dev.deviceId)
                      ? 'Sent…'
                      : 'Pair'}
                  </span>
                </button>
              </div>
            ))}
          </div>
        )}
      </section>

      {/* Seamless Sync Toggles */}
      <section className="popover-clip-card">
        <div className="popover-clip-left">
          <div className="popover-clip-icon">
            <Clipboard size={15} />
          </div>
          <div>
            <div className="popover-clip-title">Auto Clipboard Sync</div>
            <div className="popover-clip-sub">Sync copied text across paired devices</div>
          </div>
        </div>

        <button
          type="button"
          role="switch"
          aria-checked={state.autoClipboardSync}
          className={`hmos-switch ${state.autoClipboardSync ? 'is-on' : ''}`}
          onClick={async () => {
            const next = await window.vela.setAutoClipboardSync(!state.autoClipboardSync);
            flashNotice(next ? 'Auto clipboard sync ON' : 'Auto clipboard sync paused');
          }}
        >
          <span className="hmos-switch-thumb" />
        </button>
      </section>

      <section className="popover-clip-card">
        <div className="popover-clip-left">
          <div className="popover-clip-icon">
            <FolderOpen size={15} />
          </div>
          <div>
            <div className="popover-clip-title">Auto-Open Saved Folder</div>
            <div className="popover-clip-sub">Reveal received photos, videos &amp; files</div>
          </div>
        </div>

        <button
          type="button"
          role="switch"
          aria-checked={state.autoOpenReceived}
          className={`hmos-switch ${state.autoOpenReceived ? 'is-on' : ''}`}
          onClick={async () => {
            const next = await window.vela.setAutoOpenReceived(!state.autoOpenReceived);
            flashNotice(next ? 'Auto-open folder ON' : 'Auto-open folder OFF');
          }}
        >
          <span className="hmos-switch-thumb" />
        </button>
      </section>

      <section className="popover-clip-card">
        <div className="popover-clip-left">
          <div className="popover-clip-icon">
            <FolderTree size={15} />
          </div>
          <div>
            <div className="popover-clip-title">Auto-Sort by File Category</div>
            <div className="popover-clip-sub">
              Organize default folder into Images, Videos, Documents…
            </div>
          </div>
        </div>

        <button
          type="button"
          role="switch"
          aria-checked={state.sortByCategory}
          className={`hmos-switch ${state.sortByCategory ? 'is-on' : ''}`}
          onClick={async () => {
            const next = await window.vela.setSortByCategory(!state.sortByCategory);
            flashNotice(next ? 'Auto-sort by category ON' : 'Auto-sort by category OFF');
          }}
        >
          <span className="hmos-switch-thumb" />
        </button>
      </section>

      <section className="popover-clip-card">
        <div className="popover-clip-left">
          <div className="popover-clip-icon">
            <Bluetooth size={15} />
          </div>
          <div>
            <div className="popover-clip-title">BLE Proximity</div>
            <div className="popover-clip-sub">
              {!state.bleProximityEnabled
                ? 'Paused'
                : state.bleStatus === 'available'
                  ? 'Ready · Bring paired phone close'
                  : state.bleStatus === 'disabled'
                    ? 'BT Off · Turn on Bluetooth to auto-target'
                    : 'Unavailable · Bluetooth LE adapter not found'}
            </div>
          </div>
        </div>

        <button
          type="button"
          role="switch"
          aria-checked={state.bleProximityEnabled}
          className={`hmos-switch ${state.bleProximityEnabled ? 'is-on' : ''}`}
          onClick={async () => {
            const next = await window.vela.setBleProximityEnabled(!state.bleProximityEnabled);
            flashNotice(next ? 'BLE Proximity ON' : 'BLE Proximity paused');
          }}
        >
          <span className="hmos-switch-thumb" />
        </button>
      </section>

      {/* Direct Send Drop Zone */}
      {selectedTarget && (
        <section className="popover-send-block">
          <div
            className={`hmos-dropzone ${dropActive ? 'is-active' : ''}`}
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
            onClick={() => void handleBrowseFiles()}
          >
            <div className="hmos-dropzone-icon">
              <Upload size={16} />
            </div>
            <div className="hmos-dropzone-copy">
              <div className="hmos-dropzone-main">Send files to {selectedTarget.name}</div>
              <div className="hmos-dropzone-sub">
                {selectedTarget.online
                  ? 'Drop here, drag to top Celestial Portal, or click to browse'
                  : 'Device offline · Waiting for LAN connection'}
              </div>
            </div>
          </div>

          <div className="popover-quick-actions">
            <button
              type="button"
              className="hmos-secondary-btn"
              disabled={!selectedTarget.online}
              onClick={() => void handleManualClipboard()}
            >
              <Clipboard size={13} />
              <span>Send Clipboard Now</span>
            </button>
          </div>
        </section>
      )}

      {(notice || state.activeOutgoing) && (
        <div className="popover-notice">
          {state.activeOutgoing
            ? `${state.activeOutgoing.status === 'complete' ? 'Sent' : `${state.activeOutgoing.pct}%`} · ${state.activeOutgoing.filename} → ${state.activeOutgoing.toName}`
            : notice}
        </div>
      )}

      {/* Recent Transfers */}
      <section className="popover-history">
        <div className="popover-section-row">
          <span className="popover-section-label">Recent Transfers</span>
          <span className="popover-count">{state.history.length}</span>
        </div>

        {state.history.length === 0 ? (
          <div className="popover-empty">
            <p>
              Drag any file straight up into the top Celestial Portal or press{' '}
              <kbd>Ctrl+Shift+B</kbd>.
            </p>
          </div>
        ) : (
          <div className="popover-history-list">
            {state.history.map((item) => (
              <div key={item.id} className="popover-history-row">
                <div className={`history-dir-icon ${item.direction}`}>
                  {item.direction === 'in' ? (
                    <ArrowDownLeft size={13} />
                  ) : (
                    <ArrowUpRight size={13} />
                  )}
                </div>

                <div className="history-info">
                  <div className="history-filename" title={item.filename}>
                    {item.filename}
                  </div>
                  <div className="history-meta-line">
                    <span>
                      {item.direction === 'in' ? `From ${item.peerName}` : `To ${item.peerName}`}
                    </span>
                    <span>·</span>
                    <span>{item.savedFolder || formatViaBadge(item.via)}</span>
                    <span>·</span>
                    <span>{formatBytes(item.sizeBytes)}</span>
                    <span>·</span>
                    <span>{formatRelativeTime(item.timestamp)}</span>
                  </div>
                </div>

                <div className="history-row-actions">
                  {item.kind === 'clipboard' ? (
                    <button
                      type="button"
                      className={`micro-btn ${copiedId === item.id ? 'is-copied' : ''}`}
                      title={copiedId === item.id ? 'Copied' : 'Copy text'}
                      onClick={async () => {
                        setCopiedId(item.id);
                        await window.vela.copyItem({
                          kind: 'clipboard',
                          text: item.textPreview || item.filename,
                        });
                        window.setTimeout(() => setCopiedId((cur) => (cur === item.id ? null : cur)), 1600);
                      }}
                    >
                      {copiedId === item.id ? <Check size={12} strokeWidth={2.5} /> : <Copy size={12} />}
                    </button>
                  ) : (
                    item.savedPath && (
                      <>
                        <button
                          type="button"
                          className="micro-btn"
                          title="Open"
                          onClick={() => void window.vela.openPath(item.savedPath!)}
                        >
                          <ExternalLink size={12} />
                        </button>
                        <button
                          type="button"
                          className="micro-btn"
                          title="Show in Folder"
                          onClick={() => void window.vela.revealInFolder(item.savedPath!)}
                        >
                          <FolderOpen size={12} />
                        </button>
                      </>
                    )
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    </div>
  );
}
