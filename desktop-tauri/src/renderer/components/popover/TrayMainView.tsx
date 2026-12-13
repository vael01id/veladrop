import {
  Camera,
  Clipboard,
  CornerDownLeft,
  ExternalLink,
  FileScan,
  FlipHorizontal2,
  Folder,
  Globe,
  Laptop,
  Monitor,
  MonitorSmartphone,
  Moon,
  MousePointer2,
  PenTool,
  QrCode,
  RefreshCw,
  RotateCw,
  Settings,
  Smartphone,
  Square,
  Sun,
  Upload,
  Video,
  X,
} from 'lucide-react';
import type { RefObject } from 'react';
import type {
  DesktopStateSnapshot,
  EnrichedDevice,
  UpdateStateSnapshot,
} from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import { type ActionMenuItem, type NavRow, type TrayView, formatVersionTag } from './popoverUtils';

export interface TrayMainViewProps {
  state: DesktopStateSnapshot;
  searchInputRef: RefObject<HTMLInputElement | null>;
  searchQuery: string;
  onSearchChange: (q: string) => void;
  onClearSearch: () => void;
  openSubView: (view: TrayView) => void;
  onOpenSettings: () => void;
  incomingPair: DesktopStateSnapshot['pendingPairRequest'];
  incomingGuest: DesktopStateSnapshot['pendingGuestRequest'];
  activeTransferBanner: { label: string; pct: number; onCancel: () => void } | null;
  updateState?: UpdateStateSnapshot;
  showUpdateBanner: boolean;
  updateInstallBusy: boolean;
  onInstallUpdate: () => void;
  onDismissUpdate: () => void;
  pairedOnline: EnrichedDevice[];
  pairedOffline: EnrichedDevice[];
  nearbyDevices: EnrichedDevice[];
  queryNorm: string;
  navRows: NavRow[];
  selectedIdx: number;
  onSelectIdx: (idx: number) => void;
  portalTargetId: string | null;
  effectiveTarget: EnrichedDevice | null;
  registerRowRef: (key: string) => (el: HTMLElement | null) => void;
  onSendFiles: (dev: EnrichedDevice | null) => void;
  onSendClipboard: (dev: EnrichedDevice | null) => void;
  onPairNearby: (dev: EnrichedDevice) => void;
  onGuestSend: (dev: EnrichedDevice) => void;
  onRequestContinuityCapture: (
    dev: EnrichedDevice | null,
    mode: 'photo' | 'document' | 'sketch'
  ) => void;
  onToggleWebcam: (dev: EnrichedDevice | null) => void;
  onWebcamSwitchCamera: () => void;
  onWebcamRotate: () => void;
  onWebcamMirror: () => void;
  onWebcamStop: () => void;
  onWebcamRegister: () => void;
  onToggleMirrorPhone: (dev: EnrichedDevice | null) => void;
  onMirrorToggleScreenOff: () => void;
  onMirrorStop: () => void;
  onToggleUniversalControlQuick: () => void;
  onRemoteDesktopTogglePrivacy: () => void;
  onRemoteDesktopStop: () => void;
  onOpenContextMenu: (deviceId: string, navIdx: number) => void;
  notice: string | null;
  actionsOpen: boolean;
  actionIdx: number;
  setActionIdx: (idx: number) => void;
  onCloseActions: () => void;
  onToggleActions: () => void;
  actionMenuItems: ActionMenuItem[];
  guestActive: boolean;
  guestCountdown: string | null;
  activeNavRow: NavRow | null;
  executeNavRow: (row: NavRow | null) => void;
}

export function TrayMainView({
  state,
  searchInputRef,
  searchQuery,
  onSearchChange,
  onClearSearch,
  openSubView,
  onOpenSettings,
  incomingPair,
  incomingGuest,
  activeTransferBanner,
  updateState,
  showUpdateBanner,
  updateInstallBusy,
  onInstallUpdate,
  onDismissUpdate,
  pairedOnline,
  pairedOffline,
  nearbyDevices,
  queryNorm,
  navRows,
  selectedIdx,
  onSelectIdx,
  portalTargetId,
  effectiveTarget,
  registerRowRef,
  onSendFiles,
  onSendClipboard,
  onPairNearby,
  onGuestSend,
  onRequestContinuityCapture,
  onToggleWebcam,
  onWebcamSwitchCamera,
  onWebcamRotate,
  onWebcamMirror,
  onWebcamStop,
  onWebcamRegister,
  onToggleMirrorPhone,
  onMirrorToggleScreenOff,
  onMirrorStop,
  onToggleUniversalControlQuick,
  onRemoteDesktopTogglePrivacy,
  onRemoteDesktopStop,
  onOpenContextMenu,
  notice,
  actionsOpen,
  actionIdx,
  setActionIdx,
  onCloseActions,
  onToggleActions,
  actionMenuItems,
  guestActive,
  guestCountdown,
  activeNavRow,
  executeNavRow,
}: TrayMainViewProps) {
  const isLinux = (state.platform || '').toLowerCase() === 'linux';
  const latestTag = formatVersionTag(updateState?.latestVersion);
  const updatePct = Math.max(0, Math.min(100, Math.round(updateState?.downloadPct ?? 0)));

  return (
    <>
      <header className="tray-header">
        <div className="tray-brand-icon" title="Vela">
          <VelaMark size={20} />
        </div>
        <input
          ref={searchInputRef}
          type="text"
          className="tray-search-input"
          placeholder="Drop files or search devices..."
          value={searchQuery}
          onChange={(e) => onSearchChange(e.target.value)}
          spellCheck={false}
          aria-label="Drop files or search devices"
        />
        {searchQuery && (
          <button
            type="button"
            className="tray-icon-btn"
            title="Clear search"
            onClick={onClearSearch}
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
            onClick={onOpenSettings}
          >
            <Settings size={16} />
          </button>
          <span className="tray-header-sep" aria-hidden="true" />
          <button
            type="button"
            className="tray-icon-btn"
            title="Close (Esc)"
            aria-label="Close"
            onClick={() => window.vela.hidePopover()}
          >
            <X size={16} />
          </button>
        </div>
      </header>

      <main className="tray-body">
        {/* Compact monochrome in-app update banner */}
        {showUpdateBanner && updateState && (
          <div
            className={`tray-update-banner ${updateState.status !== 'available' ? 'is-busy' : ''}`}
            role="status"
            aria-live="polite"
          >
            {updateState.status === 'available' ? (
              <div className="tray-update-row-main">
                <div className="tray-update-copy">
                  <div className="tray-update-title">
                    {latestTag ? `Vela ${latestTag} available` : 'Vela update available'}
                  </div>
                  {isLinux && (
                    <div className="tray-update-hint">Update via apt / dnf / AUR</div>
                  )}
                </div>
                <div className="tray-update-actions">
                  <button
                    type="button"
                    className="tray-pill-btn is-primary tray-update-cta"
                    disabled={updateInstallBusy}
                    onClick={onInstallUpdate}
                  >
                    {isLinux ? 'AppImage' : 'Update & Restart'}
                  </button>
                  <button
                    type="button"
                    className="tray-icon-btn tray-icon-xs tray-update-dismiss"
                    title="Dismiss update"
                    aria-label="Dismiss update"
                    onClick={onDismissUpdate}
                  >
                    <X size={12} />
                  </button>
                </div>
              </div>
            ) : (
              <>
                <div className="tray-update-progress-top">
                  <span className="tray-update-title">
                    {updateState.status === 'downloading'
                      ? `Downloading ${updatePct}%`
                      : updateState.status === 'verifying'
                        ? 'Verifying SHA-256...'
                        : 'Launching installer...'}
                  </span>
                  {latestTag && <span className="tray-update-ver tray-mono">{latestTag}</span>}
                </div>
                <div className="tray-update-track">
                  <div
                    className={`tray-update-fill ${updateState.status === 'verifying' ? 'is-verifying' : ''}`}
                    style={{
                      width:
                        updateState.status === 'downloading'
                          ? `${Math.max(4, updatePct)}%`
                          : '100%',
                    }}
                  />
                </div>
              </>
            )}
          </div>
        )}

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

        {/* 1-Line Browser Tab Handoff Banner ("Continue on...") */}
        {state.tabHandoff?.enabled && state.tabHandoff.remoteTab && (
          <div className="tray-handoff-row" role="region" aria-label="Continue on tab handoff">
            <button
              type="button"
              className="tray-handoff-main"
              title={`${state.tabHandoff.remoteTab.title} (${state.tabHandoff.remoteTab.url})`}
              onClick={() => void window.vela.openTabHandoff()}
            >
              <Globe size={13} className="tray-handoff-icon" />
              <span className="tray-handoff-prefix">
                Continue on {state.tabHandoff.remoteTab.fromName}
              </span>
              <span className="tray-handoff-sep" aria-hidden="true">
                ·
              </span>
              <span className="tray-handoff-title">
                {state.tabHandoff.remoteTab.title || state.tabHandoff.remoteTab.host}
              </span>
              <ExternalLink size={12} className="tray-handoff-open" />
            </button>
            <button
              type="button"
              className="tray-icon-btn tray-icon-xs tray-handoff-dismiss"
              title="Dismiss tab handoff"
              aria-label="Dismiss tab handoff"
              onClick={() => void window.vela.dismissTabHandoff()}
            >
              <X size={12} />
            </button>
          </div>
        )}

        {/* DEVICES SECTION */}
        <section className="tray-section">
          <div className="tray-section-title">DEVICES</div>
          {pairedOnline.length === 0 && pairedOffline.length === 0 ? (
            <div className="tray-empty-row">
              {queryNorm
                ? 'No matching paired devices'
                : 'No paired devices yet. Pair below or press Ctrl+K'}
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
                      if (idx >= 0) onSelectIdx(idx);
                      if (dev.deviceId !== state.activeTargetId) {
                        void window.vela.setActiveTarget(dev.deviceId);
                      }
                    }}
                    onDoubleClick={() => void onSendFiles(dev)}
                    onContextMenu={(e) => {
                      e.preventDefault();
                      onOpenContextMenu(dev.deviceId, idx);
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
                    onOpenContextMenu(dev.deviceId, -1);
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
                      if (idx >= 0) onSelectIdx(idx);
                    }}
                    onDoubleClick={() => void onPairNearby(dev)}
                    onContextMenu={(e) => {
                      e.preventDefault();
                      onOpenContextMenu(dev.deviceId, idx);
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
                            void onGuestSend(dev);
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
                          void onPairNearby(dev);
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

        {/* CONTINUITY HUB v3.0 SECTION (only when an online paired phone is available) */}
        {(() => {
          const continuityPhone =
            pairedOnline.find((d) => d.kind === 'phone' && d.deviceId === portalTargetId) ??
            pairedOnline.find((d) => d.kind === 'phone') ??
            null;
          if (!continuityPhone) return null;
          const mirrorActive = Boolean(state.phoneMirror?.active);
          const mirrorScreenOff = Boolean(state.phoneMirror?.screenOff);
          const uc = state.universalControl;
          const ucArmedOrActive = Boolean(uc?.enabled && (uc.status === 'armed' || uc.status === 'active'));
          const adbReady = (state.wirelessAdb?.connectedDevices?.length ?? 0) > 0;
          return (
            <section className="tray-section">
              <div className="tray-section-head">
                <div className="tray-section-title">CONTINUITY · {continuityPhone.name}</div>
                {adbReady && <span className="tray-continuity-pill">ADB Ready</span>}
              </div>
              <div className="tray-continuity-grid">
                <button
                  type="button"
                  className="tray-continuity-tile"
                  onClick={() => onRequestContinuityCapture(continuityPhone, 'photo')}
                >
                  <Camera size={14} strokeWidth={1.75} />
                  <span>Snap Photo</span>
                </button>
                <button
                  type="button"
                  className="tray-continuity-tile"
                  onClick={() => onRequestContinuityCapture(continuityPhone, 'document')}
                >
                  <FileScan size={14} strokeWidth={1.75} />
                  <span>Scan Doc</span>
                </button>
                <button
                  type="button"
                  className="tray-continuity-tile"
                  onClick={() => onRequestContinuityCapture(continuityPhone, 'sketch')}
                >
                  <PenTool size={14} strokeWidth={1.75} />
                  <span>Sketch</span>
                </button>
                <button
                  type="button"
                  className={`tray-continuity-tile ${state.webcam?.active ? 'is-live' : ''}`}
                  onClick={() => onToggleWebcam(continuityPhone)}
                >
                  <Video size={14} strokeWidth={1.75} />
                  <span>{state.webcam?.active ? 'Live Cam' : 'Webcam'}</span>
                </button>
                <button
                  type="button"
                  className={`tray-continuity-tile ${mirrorActive ? 'is-live' : ''}`}
                  title={adbReady ? 'Mirror & control phone screen' : 'Requires Wireless ADB in Settings'}
                  onClick={() => onToggleMirrorPhone(continuityPhone)}
                >
                  <MonitorSmartphone size={14} strokeWidth={1.75} />
                  <span>{mirrorActive ? 'Mirroring' : 'Mirror'}</span>
                </button>
                <button
                  type="button"
                  className={`tray-continuity-tile ${ucArmedOrActive ? 'is-live' : ''}`}
                  title={
                    uc?.active
                      ? 'Controlling phone (click to return to PC)'
                      : uc?.enabled
                        ? `Edge Control (${uc.edge}) - click to engage`
                        : 'Configure PC to Phone cursor control'
                  }
                  onClick={onToggleUniversalControlQuick}
                >
                  <MousePointer2 size={14} strokeWidth={1.75} />
                  <span>{uc?.active ? 'Controlling' : uc?.status === 'armed' ? 'Edge Armed' : 'Edge Ctrl'}</span>
                </button>
              </div>
              {mirrorActive && state.phoneMirror && (
                <div className="tray-webcam-card" role="status" aria-live="polite">
                  <div className="tray-webcam-meta">
                    <span className="tray-webcam-dot" aria-hidden="true" />
                    <div className="tray-webcam-copy">
                      <div className="tray-webcam-title">
                        Phone Mirror · {state.phoneMirror.deviceName || continuityPhone.name}
                      </div>
                      <div className="tray-webcam-sub">
                        {state.phoneMirror.codec.toUpperCase()} · {state.phoneMirror.fps} fps
                        {mirrorScreenOff ? ' · Screen Off' : ''}
                      </div>
                    </div>
                  </div>
                  <div className="tray-webcam-actions">
                    <button
                      type="button"
                      className={`tray-icon-btn ${mirrorScreenOff ? 'is-active' : ''}`}
                      title={mirrorScreenOff ? 'Turn phone screen ON' : 'Turn phone screen OFF'}
                      onClick={onMirrorToggleScreenOff}
                    >
                      {mirrorScreenOff ? <Sun size={13} /> : <Moon size={13} />}
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-webcam-stop"
                      title="Stop Phone Mirror"
                      onClick={onMirrorStop}
                    >
                      <Square size={12} />
                    </button>
                  </div>
                </div>
              )}
              {uc?.enabled && (
                <div className="tray-uc-status-strip">
                  <span className="tray-uc-status-copy">
                    {uc.active
                      ? 'Controlling phone · Press Ctrl+Esc to return'
                      : uc.status === 'armed'
                        ? `Edge Control armed (${uc.edge} edge)`
                        : uc.statusDetail || 'Waiting for Wireless ADB'}
                  </span>
                  {uc.active && (
                    <button
                      type="button"
                      className="tray-pill-btn is-primary"
                      onClick={onToggleUniversalControlQuick}
                    >
                      Release
                    </button>
                  )}
                </div>
              )}
              {state.webcam?.active && (
                <div className="tray-webcam-card" role="status" aria-live="polite">
                  <div className="tray-webcam-meta">
                    <span className="tray-webcam-dot" aria-hidden="true" />
                    <div className="tray-webcam-copy">
                      <div className="tray-webcam-title">
                        Vela Camera · {state.webcam.status === 'streaming' ? 'Live' : 'Connecting...'}
                      </div>
                      <div className="tray-webcam-sub">
                        {state.webcam.width}x{state.webcam.height} ·{' '}
                        {state.webcam.decodedFps > 0 ? `${state.webcam.decodedFps} fps` : `${state.webcam.fps} fps`} ·{' '}
                        {state.webcam.facing === 'front' ? 'Front' : 'Back'}
                        {state.webcam.hwDecode ? ' · GPU' : ''}
                      </div>
                    </div>
                  </div>
                  <div className="tray-webcam-actions">
                    <button
                      type="button"
                      className="tray-icon-btn"
                      title="Switch Front / Back Camera"
                      onClick={onWebcamSwitchCamera}
                    >
                      <RefreshCw size={13} />
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn"
                      title="Rotate 90 deg"
                      onClick={onWebcamRotate}
                    >
                      <RotateCw size={13} />
                    </button>
                    <button
                      type="button"
                      className={`tray-icon-btn ${state.webcam.mirrorH ? 'is-active' : ''}`}
                      title="Flip Horizontal (Mirror)"
                      onClick={onWebcamMirror}
                    >
                      <FlipHorizontal2 size={13} />
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-webcam-stop"
                      title="Stop Virtual Webcam"
                      onClick={onWebcamStop}
                    >
                      <Square size={12} />
                    </button>
                  </div>
                </div>
              )}
              {state.remoteDesktop?.active && (
                <div className="tray-webcam-live-bar">
                  <div className="tray-webcam-live-meta">
                    <span className="tray-webcam-dot" />
                    <div className="tray-webcam-live-text">
                      <div className="tray-webcam-live-title">
                        Remote Desktop · {state.remoteDesktop.peerName || 'Phone'}
                      </div>
                      <div className="tray-webcam-live-sub">
                        {state.remoteDesktop.width > 0
                          ? `${state.remoteDesktop.width}x${state.remoteDesktop.height} · ${state.remoteDesktop.encodedFps || state.remoteDesktop.fps}fps`
                          : 'Connecting'}
                        {' · '}
                        {state.remoteDesktop.route === 'tailscale' ? 'Tailscale' : 'LAN'}
                        {state.remoteDesktop.hwEncode ? ' · GPU' : ''}
                      </div>
                    </div>
                  </div>
                  <div className="tray-webcam-actions">
                    <button
                      type="button"
                      className={`tray-icon-btn ${state.remoteDesktop.privacyOn ? 'is-active' : ''}`}
                      title={state.remoteDesktop.privacyOn ? 'Wake PC Display' : 'Screen Privacy (Monitor Off)'}
                      onClick={onRemoteDesktopTogglePrivacy}
                    >
                      <Monitor size={13} />
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-webcam-stop"
                      title="Disconnect Remote Desktop"
                      onClick={onRemoteDesktopStop}
                    >
                      <Square size={12} />
                    </button>
                  </div>
                </div>
              )}
              {!state.webcam?.active && state.webcam && !state.webcam.driverRegistered && (
                <div className="tray-webcam-reg-row">
                  <span className="tray-webcam-reg-text">
                    Virtual Camera not registered
                  </span>
                  <button
                    type="button"
                    className="tray-pill-btn"
                    onClick={onWebcamRegister}
                  >
                    {state.webcam.backend === 'v4l2loopback' ? 'Load v4l2loopback' : 'Register (1x Admin)'}
                  </button>
                </div>
              )}
            </section>
          );
        })()}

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
                  onClick: () => void onSendFiles(effectiveTarget),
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
                  onClick: () => void onSendClipboard(effectiveTarget),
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
                    if (idx >= 0) onSelectIdx(idx);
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
          <div className="tray-menu-backdrop" onClick={onCloseActions} />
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
                    onCloseActions();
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
            onClick={onToggleActions}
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
  );
}
