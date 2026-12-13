import {
  Camera,
  Check,
  ChevronDown,
  ChevronRight,
  Clipboard,
  CornerDownLeft,
  ExternalLink,
  Eye,
  EyeOff,
  FileScan,
  FlipHorizontal2,
  Folder,
  Globe,
  History,
  Laptop,
  Monitor,
  MonitorSmartphone,
  Moon,
  MousePointer2,
  PenTool,
  QrCode,
  RefreshCw,
  RotateCw,
  Search,
  Settings,
  Smartphone,
  Square,
  Sun,
  Upload,
  Video,
  X,
} from 'lucide-react';
import { type RefObject, useState } from 'react';
import type {
  DesktopStateSnapshot,
  EnrichedDevice,
  UpdateStateSnapshot,
} from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import {
  type ActionMenuItem,
  type NavRow,
  type SettingsCategory,
  type TrayView,
  formatVersionTag,
} from './popoverUtils';

export interface TrayMainViewProps {
  state: DesktopStateSnapshot;
  searchInputRef: RefObject<HTMLInputElement | null>;
  searchQuery: string;
  onSearchChange: (q: string) => void;
  onClearSearch: () => void;
  switcherOpen: boolean;
  onToggleSwitcher: () => void;
  onCloseSwitcher: () => void;
  onRefreshDiscovery: () => void;
  openSubView: (view: TrayView) => void;
  onOpenSettings: () => void;
  onOpenSettingsCategory: (cat: SettingsCategory) => void;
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

function deviceStatusLabel(dev: EnrichedDevice | null): string {
  if (!dev || !dev.online) return 'Offline';
  return dev.route === 'tailscale' ? 'Tailscale' : 'Connected';
}

export function TrayMainView({
  state,
  searchInputRef,
  searchQuery,
  onSearchChange,
  onClearSearch,
  switcherOpen,
  onToggleSwitcher,
  onCloseSwitcher,
  onRefreshDiscovery,
  openSubView,
  onOpenSettings,
  onOpenSettingsCategory,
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
  const [offlineExpanded, setOfflineExpanded] = useState(false);

  const isLinux = (state.platform || '').toLowerCase() === 'linux';
  const latestTag = formatVersionTag(updateState?.latestVersion);
  const updatePct = Math.max(0, Math.min(100, Math.round(updateState?.downloadPct ?? 0)));

  const activeDevice = effectiveTarget ?? pairedOnline[0] ?? pairedOffline[0] ?? null;
  const activeStatus = deviceStatusLabel(activeDevice);
  const activeIsOnline = Boolean(activeDevice?.online);

  const continuityPhone =
    pairedOnline.find((d) => d.kind === 'phone' && d.deviceId === portalTargetId) ??
    pairedOnline.find((d) => d.kind === 'phone') ??
    null;

  const mirrorActive = Boolean(state.phoneMirror?.active);
  const mirrorScreenOff = Boolean(state.phoneMirror?.screenOff);
  const webcamActive = Boolean(state.webcam?.active);
  const remoteActive = Boolean(state.remoteDesktop?.active);
  const uc = state.universalControl;
  const ucActive = Boolean(uc?.active);
  const ucArmed = Boolean(uc?.enabled && uc.status === 'armed');

  const hasAnySession = Boolean(
    activeTransferBanner || webcamActive || mirrorActive || remoteActive || ucActive
  );

  const quickFilesIdx = navRows.findIndex((r) => r.key === 'quick:files');
  const quickClipIdx = navRows.findIndex((r) => r.key === 'quick:clipboard');
  const quickDlIdx = navRows.findIndex((r) => r.key === 'quick:downloads');

  return (
    <>
      <header className="tray-header">
        <div className="tray-brand-icon" title="Vela">
          <VelaMark size={18} />
        </div>

        <div className="tray-switcher-wrap">
          <button
            type="button"
            className={`tray-switcher-btn ${switcherOpen ? 'is-open' : ''}`}
            onClick={onToggleSwitcher}
            aria-expanded={switcherOpen}
            aria-label="Switch active device"
          >
            <span className={`tray-switcher-dot ${activeIsOnline ? 'is-online' : ''}`} />
            <span className="tray-switcher-name">
              {activeDevice ? activeDevice.name : 'No Device'}
            </span>
            <span className="tray-switcher-status">{activeStatus}</span>
            <ChevronDown size={13} className="tray-switcher-chev" />
          </button>

          {switcherOpen && (
            <>
              <div className="tray-switcher-backdrop" onClick={onCloseSwitcher} />
              <div className="tray-switcher-popover" role="dialog" aria-label="Devices">
                <div className="tray-switcher-search">
                  <Search size={13} />
                  <input
                    ref={searchInputRef}
                    type="text"
                    placeholder="Filter devices..."
                    value={searchQuery}
                    onChange={(e) => onSearchChange(e.target.value)}
                    spellCheck={false}
                    autoFocus
                  />
                  {searchQuery && (
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      onClick={onClearSearch}
                      title="Clear filter"
                    >
                      <X size={12} />
                    </button>
                  )}
                </div>

                <div className="tray-switcher-list">
                  {pairedOnline.length > 0 && (
                    <>
                      <div className="tray-switcher-group-label">Online</div>
                      {pairedOnline.map((dev) => {
                        const isTarget = dev.deviceId === portalTargetId;
                        return (
                          <button
                            key={dev.deviceId}
                            type="button"
                            className={`tray-switcher-row ${isTarget ? 'is-active' : ''}`}
                            onClick={() => {
                              if (dev.deviceId !== state.activeTargetId) {
                                void window.vela.setActiveTarget(dev.deviceId);
                              }
                              onCloseSwitcher();
                            }}
                            onContextMenu={(e) => {
                              e.preventDefault();
                              onOpenContextMenu(dev.deviceId, -1);
                            }}
                          >
                            {dev.kind === 'phone' ? (
                              <Smartphone size={15} strokeWidth={1.75} />
                            ) : (
                              <Laptop size={15} strokeWidth={1.75} />
                            )}
                            <div className="tray-switcher-row-copy">
                              <div className="tray-switcher-row-name">{dev.name}</div>
                              <div className="tray-switcher-row-sub">
                                {dev.route === 'tailscale' ? 'Tailscale' : 'Connected'}
                              </div>
                            </div>
                            {isTarget && <Check size={14} />}
                          </button>
                        );
                      })}
                    </>
                  )}

                  {nearbyDevices.length > 0 && (
                    <>
                      <div className="tray-switcher-group-label">Nearby</div>
                      {nearbyDevices.map((dev) => (
                        <div key={dev.deviceId} className="tray-switcher-row">
                          {dev.kind === 'phone' ? (
                            <Smartphone size={15} strokeWidth={1.75} />
                          ) : (
                            <Laptop size={15} strokeWidth={1.75} />
                          )}
                          <div className="tray-switcher-row-copy">
                            <div className="tray-switcher-row-name">{dev.name}</div>
                            <div className="tray-switcher-row-sub">
                              {dev.guestMode ? 'Guest Open' : 'Nearby'}
                            </div>
                          </div>
                          <div className="tray-nearby-actions">
                            {dev.guestMode && (
                              <button
                                type="button"
                                className="tray-pill-btn"
                                onClick={() => {
                                  onCloseSwitcher();
                                  onGuestSend(dev);
                                }}
                              >
                                Guest
                              </button>
                            )}
                            <button
                              type="button"
                              className="tray-pill-btn is-primary"
                              onClick={() => {
                                onCloseSwitcher();
                                onPairNearby(dev);
                              }}
                            >
                              Pair
                            </button>
                          </div>
                        </div>
                      ))}
                    </>
                  )}

                  {pairedOffline.length > 0 && (
                    <>
                      <button
                        type="button"
                        className="tray-offline-toggle"
                        onClick={() => setOfflineExpanded((v) => !v)}
                      >
                        <span>Offline ({pairedOffline.length})</span>
                        {offlineExpanded ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
                      </button>
                      {offlineExpanded &&
                        pairedOffline.map((dev) => (
                          <div
                            key={dev.deviceId}
                            className="tray-switcher-row is-offline"
                            onContextMenu={(e) => {
                              e.preventDefault();
                              onOpenContextMenu(dev.deviceId, -1);
                            }}
                          >
                            {dev.kind === 'phone' ? (
                              <Smartphone size={15} strokeWidth={1.75} />
                            ) : (
                              <Laptop size={15} strokeWidth={1.75} />
                            )}
                            <div className="tray-switcher-row-copy">
                              <div className="tray-switcher-row-name">{dev.name}</div>
                              <div className="tray-switcher-row-sub">Offline</div>
                            </div>
                          </div>
                        ))}
                    </>
                  )}

                  {pairedOnline.length === 0 &&
                    pairedOffline.length === 0 &&
                    nearbyDevices.length === 0 && (
                      <div className="tray-empty-card">No devices found</div>
                    )}
                </div>

                <div className="tray-switcher-foot">
                  <button
                    type="button"
                    className="tray-ghost-link"
                    onClick={() => {
                      onRefreshDiscovery();
                      onCloseSwitcher();
                    }}
                  >
                    Refresh
                  </button>
                  <button
                    type="button"
                    className="tray-pill-btn"
                    onClick={() => openSubView('connect')}
                  >
                    Pair QR / IP
                  </button>
                </div>
              </div>
            </>
          )}
        </div>

        <div className="tray-header-icons">
          <button
            type="button"
            className={`tray-icon-btn ${state.webDrop?.active ? 'is-live' : ''}`}
            title="Web Drop / QR"
            onClick={() => openSubView('connect')}
          >
            <QrCode size={15} />
          </button>
          <button
            type="button"
            className="tray-icon-btn"
            title="Recent Activity"
            onClick={() => openSubView('activity')}
          >
            <History size={15} />
            {state.history.length > 0 && <span className="tray-icon-dot" />}
          </button>
          <button
            type="button"
            className="tray-icon-btn"
            title="Settings (Ctrl+,)"
            onClick={onOpenSettings}
          >
            <Settings size={15} />
          </button>
          <span className="tray-header-sep" aria-hidden="true" />
          <button
            type="button"
            className="tray-icon-btn"
            title="Close (Esc)"
            aria-label="Close"
            onClick={() => window.vela.hidePopover()}
          >
            <X size={15} />
          </button>
        </div>
      </header>

      <main className="tray-body">
        {showUpdateBanner && updateState && (
          <div
            className={`tray-update-banner ${updateState.status !== 'available' ? 'is-busy' : ''}`}
            role="status"
            aria-live="polite"
          >
            {updateState.status === 'available' ? (
              <>
                <div className="tray-update-copy">
                  <div className="tray-update-title">
                    {latestTag ? `Vela ${latestTag} ready` : 'Update ready'}
                  </div>
                  {isLinux && <div className="tray-update-hint">Update via apt / dnf / AUR</div>}
                </div>
                <div className="tray-update-actions">
                  <button
                    type="button"
                    className="tray-pill-btn is-primary"
                    disabled={updateInstallBusy}
                    onClick={onInstallUpdate}
                  >
                    {isLinux ? 'AppImage' : 'Update'}
                  </button>
                  <button
                    type="button"
                    className="tray-icon-btn tray-icon-xs"
                    title="Dismiss"
                    onClick={onDismissUpdate}
                  >
                    <X size={12} />
                  </button>
                </div>
              </>
            ) : (
              <>
                <div className="tray-update-progress-top">
                  <span className="tray-update-title">
                    {updateState.status === 'downloading'
                      ? `Downloading ${updatePct}%`
                      : updateState.status === 'verifying'
                        ? 'Verifying update...'
                        : 'Restarting...'}
                  </span>
                  {latestTag && <span className="tray-update-ver tray-mono">{latestTag}</span>}
                </div>
                <div className="tray-update-track">
                  <div
                    className="tray-update-fill"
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

        {incomingPair && (
          <div className="tray-inline-banner">
            <div className="tray-banner-copy">
              <div className="tray-banner-title">Pair {incomingPair.peerName}?</div>
              <div className="tray-banner-sub">
                Code <span className="tray-mono">{incomingPair.code}</span>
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
              <div className="tray-banner-title">File from {incomingGuest.fromName}</div>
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

        {state.tabHandoff?.enabled && state.tabHandoff.remoteTab && (
          <div className="tray-handoff-pill" role="region" aria-label="Continue on tab handoff">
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
              <span className="tray-handoff-title">
                {state.tabHandoff.remoteTab.title || state.tabHandoff.remoteTab.host}
              </span>
              <ExternalLink size={12} className="tray-handoff-open" />
            </button>
            <button
              type="button"
              className="tray-icon-btn tray-icon-xs"
              title="Dismiss"
              aria-label="Dismiss tab handoff"
              onClick={() => void window.vela.dismissTabHandoff()}
            >
              <X size={12} />
            </button>
          </div>
        )}

        {hasAnySession && (
          <div className="tray-session-stack" role="status" aria-live="polite">
            {activeTransferBanner && (
              <div className="tray-session-pill">
                <div className="tray-session-top">
                  <div className="tray-session-info">
                    <span className="tray-session-dot" />
                    <span className="tray-session-label">{activeTransferBanner.label}</span>
                  </div>
                  <div className="tray-session-actions">
                    <span className="tray-session-sub">{activeTransferBanner.pct}%</span>
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Cancel transfer"
                      onClick={activeTransferBanner.onCancel}
                    >
                      <X size={12} />
                    </button>
                  </div>
                </div>
                <div className="tray-session-track">
                  <div
                    className="tray-session-fill"
                    style={{ width: `${Math.max(4, Math.min(100, activeTransferBanner.pct))}%` }}
                  />
                </div>
              </div>
            )}

            {mirrorActive && state.phoneMirror && (
              <div className="tray-session-pill">
                <div className="tray-session-top">
                  <div className="tray-session-info">
                    <span className="tray-session-dot" />
                    <span className="tray-session-label">
                      Mirroring {state.phoneMirror.deviceName || continuityPhone?.name || 'Phone'}
                    </span>
                  </div>
                  <div className="tray-session-actions">
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${mirrorScreenOff ? 'is-active' : ''}`}
                      title={mirrorScreenOff ? 'Screen On' : 'Screen Off'}
                      onClick={onMirrorToggleScreenOff}
                    >
                      {mirrorScreenOff ? <Sun size={12} /> : <Moon size={12} />}
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Stop Mirror"
                      onClick={onMirrorStop}
                    >
                      <Square size={11} />
                    </button>
                  </div>
                </div>
              </div>
            )}

            {webcamActive && state.webcam && (
              <div className="tray-session-pill">
                <div className="tray-session-top">
                  <div className="tray-session-info">
                    <span className="tray-session-dot" />
                    <span className="tray-session-label">
                      Vela Camera · {state.webcam.status === 'streaming' ? 'Live' : 'Connecting'}
                    </span>
                  </div>
                  <div className="tray-session-actions">
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Switch Camera"
                      onClick={onWebcamSwitchCamera}
                    >
                      <RefreshCw size={12} />
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Rotate"
                      onClick={onWebcamRotate}
                    >
                      <RotateCw size={12} />
                    </button>
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${state.webcam.mirrorH ? 'is-active' : ''}`}
                      title="Flip"
                      onClick={onWebcamMirror}
                    >
                      <FlipHorizontal2 size={12} />
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Stop Webcam"
                      onClick={onWebcamStop}
                    >
                      <Square size={11} />
                    </button>
                  </div>
                </div>
              </div>
            )}

            {remoteActive && state.remoteDesktop && (
              <div className="tray-session-pill">
                <div className="tray-session-top">
                  <div className="tray-session-info">
                    <span className="tray-session-dot" />
                    <span className="tray-session-label">
                      Remote PC · {state.remoteDesktop.peerName || 'Phone'}
                    </span>
                  </div>
                  <div className="tray-session-actions">
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${state.remoteDesktop.privacyOn ? 'is-active' : ''}`}
                      title={state.remoteDesktop.privacyOn ? 'Wake Display' : 'Screen Privacy'}
                      onClick={onRemoteDesktopTogglePrivacy}
                    >
                      {state.remoteDesktop.privacyOn ? <Eye size={12} /> : <EyeOff size={12} />}
                    </button>
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Disconnect"
                      onClick={onRemoteDesktopStop}
                    >
                      <Square size={11} />
                    </button>
                  </div>
                </div>
              </div>
            )}

            {ucActive && (
              <div className="tray-session-pill">
                <div className="tray-session-top">
                  <div className="tray-session-info">
                    <span className="tray-session-dot" />
                    <span className="tray-session-label">Controlling Phone</span>
                  </div>
                  <button
                    type="button"
                    className="tray-pill-btn is-primary"
                    onClick={onToggleUniversalControlQuick}
                  >
                    Release
                  </button>
                </div>
              </div>
            )}
          </div>
        )}

        <section className="tray-section">
          <div className="tray-section-head">
            <span className="tray-section-title">Quick Actions</span>
          </div>
          <div className="tray-quick-grid">
            <button
              ref={registerRowRef('quick:files')}
              type="button"
              className={`tray-quick-card is-primary-card ${selectedIdx === quickFilesIdx ? 'is-selected' : ''}`}
              onMouseEnter={() => quickFilesIdx >= 0 && onSelectIdx(quickFilesIdx)}
              onClick={() => onSendFiles(effectiveTarget)}
            >
              <span className="tray-quick-card-icon">
                <Upload size={17} strokeWidth={1.75} />
              </span>
              <span className="tray-quick-card-label">Send Files</span>
            </button>

            <button
              ref={registerRowRef('quick:clipboard')}
              type="button"
              className={`tray-quick-card ${selectedIdx === quickClipIdx ? 'is-selected' : ''}`}
              title="Send Clipboard (Ctrl+Shift+V)"
              onMouseEnter={() => quickClipIdx >= 0 && onSelectIdx(quickClipIdx)}
              onClick={() => onSendClipboard(effectiveTarget)}
            >
              <span className="tray-quick-card-icon">
                <Clipboard size={17} strokeWidth={1.75} />
              </span>
              <span className="tray-quick-card-label">Clipboard</span>
            </button>

            <button
              type="button"
              className={`tray-quick-card ${state.webDrop?.active ? 'is-selected' : ''}`}
              onClick={() => openSubView('connect')}
            >
              <span className="tray-quick-card-icon">
                <QrCode size={17} strokeWidth={1.75} />
              </span>
              <span className="tray-quick-card-label">Drop / QR</span>
            </button>
          </div>

          <button
            ref={registerRowRef('quick:downloads')}
            type="button"
            className={`tray-downloads-row ${selectedIdx === quickDlIdx ? 'is-selected' : ''}`}
            onMouseEnter={() => quickDlIdx >= 0 && onSelectIdx(quickDlIdx)}
            onClick={() => void window.vela.openDropFolder()}
          >
            <Folder size={14} strokeWidth={1.75} />
            <span className="tray-downloads-label">Open Downloads</span>
            <span className="tray-keycaps">
              <kbd>Ctrl</kbd>
              <kbd>D</kbd>
            </span>
          </button>
        </section>

        <section className="tray-section">
          <div className="tray-section-head">
            <span className="tray-section-title">Continuity</span>
            {continuityPhone && (
              <button
                type="button"
                className={`tray-edge-chip ${ucActive || ucArmed ? 'is-live' : ''}`}
                onClick={onToggleUniversalControlQuick}
              >
                <MousePointer2 size={11} />
                <span>{ucActive ? 'Controlling' : ucArmed ? 'Edge Armed' : 'Edge Ctrl'}</span>
              </button>
            )}
          </div>

          {continuityPhone ? (
            <div className="tray-continuity-grid">
              <button
                type="button"
                className={`tray-continuity-tile ${mirrorActive ? 'is-live' : ''}`}
                onClick={() => onToggleMirrorPhone(continuityPhone)}
              >
                {mirrorActive && <span className="tray-tile-live-dot" />}
                <MonitorSmartphone size={16} strokeWidth={1.7} />
                <span>Mirror</span>
              </button>

              <button
                type="button"
                className={`tray-continuity-tile ${remoteActive ? 'is-live' : ''}`}
                onClick={() => {
                  if (remoteActive) onRemoteDesktopStop();
                  else onOpenSettingsCategory('continuity');
                }}
              >
                {remoteActive && <span className="tray-tile-live-dot" />}
                <Monitor size={16} strokeWidth={1.7} />
                <span>{remoteActive ? 'Remote Live' : 'Remote PC'}</span>
              </button>

              <button
                type="button"
                className={`tray-continuity-tile ${webcamActive ? 'is-live' : ''}`}
                onClick={() => onToggleWebcam(continuityPhone)}
              >
                {webcamActive && <span className="tray-tile-live-dot" />}
                <Video size={16} strokeWidth={1.7} />
                <span>Webcam</span>
              </button>

              <button
                type="button"
                className="tray-continuity-tile"
                onClick={() => onRequestContinuityCapture(continuityPhone, 'photo')}
              >
                <Camera size={16} strokeWidth={1.7} />
                <span>Snap Photo</span>
              </button>

              <button
                type="button"
                className="tray-continuity-tile"
                onClick={() => onRequestContinuityCapture(continuityPhone, 'document')}
              >
                <FileScan size={16} strokeWidth={1.7} />
                <span>Scan Doc</span>
              </button>

              <button
                type="button"
                className="tray-continuity-tile"
                onClick={() => onRequestContinuityCapture(continuityPhone, 'sketch')}
              >
                <PenTool size={16} strokeWidth={1.7} />
                <span>Sketch</span>
              </button>
            </div>
          ) : (
            <div className="tray-empty-card">
              Connect a paired phone to use Mirror, Webcam, and Capture.
            </div>
          )}
        </section>

        {nearbyDevices.length > 0 && (
          <section className="tray-section">
            <div className="tray-section-head">
              <span className="tray-section-title">Nearby</span>
            </div>
            <div className="tray-nearby-list">
              {nearbyDevices.map((dev) => {
                const rowKey = `nearby:${dev.deviceId}`;
                const idx = navRows.findIndex((r) => r.key === rowKey);
                return (
                  <div
                    key={dev.deviceId}
                    ref={registerRowRef(rowKey)}
                    className="tray-nearby-row"
                    onContextMenu={(e) => {
                      e.preventDefault();
                      onOpenContextMenu(dev.deviceId, idx);
                    }}
                  >
                    {dev.kind === 'phone' ? (
                      <Smartphone size={15} strokeWidth={1.75} />
                    ) : (
                      <Laptop size={15} strokeWidth={1.75} />
                    )}
                    <div className="tray-nearby-copy">
                      <div className="tray-nearby-name">{dev.name}</div>
                      <div className="tray-nearby-sub">
                        {dev.guestMode ? 'Guest Open' : 'Ready to pair'}
                      </div>
                    </div>
                    <div className="tray-nearby-actions">
                      {dev.guestMode && (
                        <button
                          type="button"
                          className="tray-pill-btn"
                          onClick={() => onGuestSend(dev)}
                        >
                          Guest
                        </button>
                      )}
                      <button
                        type="button"
                        className="tray-pill-btn is-primary"
                        onClick={() => onPairNearby(dev)}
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
      </main>

      {notice && <div className="tray-toast">{notice}</div>}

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

      <footer className="tray-footer">
        <div className="tray-footer-left">
          <span className="tray-footer-guest-label">
            {guestActive ? `Everyone · ${guestCountdown}` : 'Everyone (10m)'}
          </span>
          <MonochromeSwitch
            size="sm"
            checked={guestActive}
            label="Everyone for 10 minutes"
            onToggle={() => void window.vela.setGuestMode(!guestActive)}
          />
        </div>

        <div className="tray-footer-right">
          <button
            type="button"
            className="tray-footer-cmd"
            onClick={() => executeNavRow(activeNavRow)}
          >
            <span className="tray-footer-cmd-primary">Send</span>
            <kbd>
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
