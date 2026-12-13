import {
  ArrowLeft,
  Bell,
  Check,
  ChevronRight,
  Copy,
  Eye,
  EyeOff,
  Monitor,
  RefreshCw,
} from 'lucide-react';
import { type CSSProperties, type FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import type { DesktopStateSnapshot, UpdateStateSnapshot } from '../../../shared/ipc';
import { clampSoundVolume, playCelestialSfx } from '../../utils/sfxPlayer';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import { UniversalControlSettingsSection } from './UniversalControlSettingsSection';
import { WebcamSettingsSection } from './WebcamSettingsSection';
import { WirelessAdbSettingsSection } from './WirelessAdbSettingsSection';
import {
  type AppearancePref,
  type SettingsCategory,
  formatCompactDropDir,
  formatVersionTag,
  normalizeVersionString,
} from './popoverUtils';

export interface TraySettingsViewProps {
  state: DesktopStateSnapshot;
  category: SettingsCategory;
  onSelectCategory: (cat: SettingsCategory) => void;
  handleBack: () => void;
  effectiveDropDir: string;
  isCustomDropDir: boolean;
  dropDirBusy: boolean;
  dropDirError: string | null;
  onPickDropDir: () => void;
  onResetDropDir: () => void;
  appearance: AppearancePref;
  onSetAppearance: (next: AppearancePref) => void;
  primaryIpLabel: string;
  primaryIpValue: string;
  copiedIp: boolean;
  onCopyLocalIp: () => void;
  onOpenConnect: () => void;
  autoCheckUpdates: boolean;
  updateState?: UpdateStateSnapshot;
  updateCheckBusy: boolean;
  updateInstallBusy: boolean;
  onToggleAutoCheckUpdates: () => void;
  onCheckForUpdates: () => void;
  onInstallUpdate: () => void;
  onOpenRelease: () => void;
  soundEnabled: boolean;
  soundVolume: number;
  clipboardSoundEnabled: boolean;
  onToggleSoundEnabled: () => void;
  onChangeSoundVolume: (volume: number) => void;
  onToggleClipboardSoundEnabled: () => void;
  manualIp: string;
  onManualIpChange: (value: string) => void;
  manualBusy: boolean;
  manualStatus: string | null;
  onPairByIp: (e?: FormEvent) => void;
  onRemoteDesktopTogglePrivacy: () => void;
  onRemoteDesktopStop: () => void;
}

const CATEGORIES: { id: SettingsCategory; label: string }[] = [
  { id: 'general', label: 'General' },
  { id: 'transfer', label: 'Transfer' },
  { id: 'continuity', label: 'Continuity' },
  { id: 'sound', label: 'Sound' },
  { id: 'advanced', label: 'Advanced' },
];

export function TraySettingsView({
  state,
  category,
  onSelectCategory,
  handleBack,
  effectiveDropDir,
  isCustomDropDir,
  dropDirBusy,
  dropDirError,
  onPickDropDir,
  onResetDropDir,
  appearance,
  onSetAppearance,
  primaryIpLabel,
  primaryIpValue,
  copiedIp,
  onCopyLocalIp,
  onOpenConnect,
  autoCheckUpdates,
  updateState,
  updateCheckBusy,
  updateInstallBusy,
  onToggleAutoCheckUpdates,
  onCheckForUpdates,
  onInstallUpdate,
  onOpenRelease,
  soundEnabled,
  soundVolume,
  clipboardSoundEnabled,
  onToggleSoundEnabled,
  onChangeSoundVolume,
  onToggleClipboardSoundEnabled,
  manualIp,
  onManualIpChange,
  manualBusy,
  manualStatus,
  onPairByIp,
  onRemoteDesktopTogglePrivacy,
  onRemoteDesktopStop,
}: TraySettingsViewProps) {
  const normalizedSoundVolume = clampSoundVolume(soundVolume);
  const [draftVolume, setDraftVolume] = useState(normalizedSoundVolume);
  const [copiedExtToken, setCopiedExtToken] = useState(false);
  const [regenBusy, setRegenBusy] = useState(false);
  const isDraggingVolumeRef = useRef(false);
  const volumeCommitTimerRef = useRef<number | null>(null);
  const volumePreviewTimerRef = useRef<number | null>(null);
  const lastPreviewRef = useRef<{ value: number; at: number }>({ value: -1, at: 0 });
  const pendingVolumeRef = useRef<number | null>(null);

  useEffect(() => {
    if (!isDraggingVolumeRef.current) setDraftVolume(normalizedSoundVolume);
  }, [normalizedSoundVolume]);

  useEffect(() => {
    return () => {
      if (volumeCommitTimerRef.current !== null) window.clearTimeout(volumeCommitTimerRef.current);
      if (volumePreviewTimerRef.current !== null) window.clearTimeout(volumePreviewTimerRef.current);
    };
  }, []);

  const playVolumePreview = useCallback(
    (vol: number) => {
      if (!soundEnabled || vol <= 0) return;
      const now = typeof performance !== 'undefined' ? performance.now() : Date.now();
      if (lastPreviewRef.current.value === vol && now - lastPreviewRef.current.at < 140) return;
      lastPreviewRef.current = { value: vol, at: now };
      playCelestialSfx('incoming_arrive', { enabled: true, volume: vol });
    },
    [soundEnabled]
  );

  const flushVolumeChange = useCallback(
    (vol: number, playPreview: boolean) => {
      const clamped = clampSoundVolume(vol);
      if (volumeCommitTimerRef.current !== null) {
        window.clearTimeout(volumeCommitTimerRef.current);
        volumeCommitTimerRef.current = null;
      }
      if (volumePreviewTimerRef.current !== null) {
        window.clearTimeout(volumePreviewTimerRef.current);
        volumePreviewTimerRef.current = null;
      }
      pendingVolumeRef.current = null;
      onChangeSoundVolume(clamped);
      if (playPreview) playVolumePreview(clamped);
    },
    [onChangeSoundVolume, playVolumePreview]
  );

  const handleVolumeInput = useCallback(
    (nextRaw: number) => {
      const next = clampSoundVolume(nextRaw);
      setDraftVolume(next);
      pendingVolumeRef.current = next;

      if (volumeCommitTimerRef.current !== null) window.clearTimeout(volumeCommitTimerRef.current);
      volumeCommitTimerRef.current = window.setTimeout(() => {
        volumeCommitTimerRef.current = null;
        if (pendingVolumeRef.current !== null) onChangeSoundVolume(pendingVolumeRef.current);
      }, 120);

      if (volumePreviewTimerRef.current !== null) window.clearTimeout(volumePreviewTimerRef.current);
      volumePreviewTimerRef.current = window.setTimeout(() => {
        volumePreviewTimerRef.current = null;
        playVolumePreview(next);
      }, 180);
    },
    [onChangeSoundVolume, playVolumePreview]
  );

  const handleVolumeCommit = useCallback(() => {
    isDraggingVolumeRef.current = false;
    flushVolumeChange(pendingVolumeRef.current ?? draftVolume, true);
  }, [draftVolume, flushVolumeChange]);

  const currentVersionRaw = state.appVersion || updateState?.currentVersion || '3.0.0';
  const currentVersionClean = normalizeVersionString(currentVersionRaw) || '3.0.0';
  const currentVersionTag = formatVersionTag(currentVersionRaw) || 'v3.0.0';
  const latestVersionTag = formatVersionTag(updateState?.latestVersion);
  const isLinux = (state.platform || '').toLowerCase() === 'linux';
  const status = updateState?.status ?? 'idle';
  const updatePct = Math.max(0, Math.min(100, Math.round(updateState?.downloadPct ?? 0)));
  const isChecking = updateCheckBusy || status === 'checking';
  const isInstalling =
    status === 'downloading' || status === 'verifying' || status === 'ready_to_install';
  const checkDisabled = isChecking || isInstalling;

  const statusText = (() => {
    if (isChecking) return 'Checking...';
    if (status === 'up_to_date') return 'Up to date';
    if (status === 'available') {
      return latestVersionTag ? `${latestVersionTag} available` : 'Update available';
    }
    if (status === 'downloading') return `Downloading ${updatePct}%`;
    if (status === 'verifying') return 'Verifying update...';
    if (status === 'ready_to_install') return 'Restarting...';
    if (status === 'error') return updateState?.error || 'Update check failed';
    return 'Not checked yet';
  })();

  const tabHandoff = state.tabHandoff;
  const tabHandoffEnabled = tabHandoff?.enabled ?? true;
  const tabHandoffToken = tabHandoff?.token ?? '';
  const maskedExtToken = tabHandoffToken
    ? `${tabHandoffToken.slice(0, 6)}...${tabHandoffToken.slice(-4)}`
    : 'Not generated';

  const handleCopyExtToken = useCallback(async () => {
    if (!tabHandoffToken) return;
    try {
      await window.vela.copyItem({ kind: 'clipboard', text: tabHandoffToken, suppressSync: true });
      setCopiedExtToken(true);
      window.setTimeout(() => setCopiedExtToken(false), 1600);
    } catch {
      // Ignore clipboard write failure
    }
  }, [tabHandoffToken]);

  const handleRegenerateExtToken = useCallback(async () => {
    if (regenBusy) return;
    setRegenBusy(true);
    try {
      await window.vela.regenerateTabHandoffToken();
    } finally {
      setRegenBusy(false);
    }
  }, [regenBusy]);

  const activeNotifCount = state.mirroredNotifications?.length ?? 0;

  return (
    <>
      <header className="tray-header tray-sub-header">
        <button type="button" className="tray-back-btn" onClick={handleBack}>
          <ArrowLeft size={15} strokeWidth={1.85} />
          <span>Settings</span>
        </button>
        <button type="button" className="tray-esc-btn" onClick={handleBack}>
          <kbd>Esc</kbd>
        </button>
      </header>

      <nav className="tray-tabs-bar" role="tablist" aria-label="Settings categories">
        {CATEGORIES.map((tab) => (
          <button
            key={tab.id}
            type="button"
            role="tab"
            aria-selected={category === tab.id}
            className={`tray-tab-btn ${category === tab.id ? 'is-active' : ''}`}
            onClick={() => onSelectCategory(tab.id)}
          >
            {tab.label}
          </button>
        ))}
      </nav>

      <main className="tray-body">
        {category === 'general' && (
          <>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <span className="tray-group-label">Device Name</span>
                <span className="tray-group-val">{state.selfDevice.name}</span>
              </div>

              <div className="tray-group-row">
                <button
                  type="button"
                  className="tray-save-trigger"
                  title={effectiveDropDir || 'Downloads\\Vela'}
                  disabled={dropDirBusy}
                  onClick={onPickDropDir}
                >
                  <span className="tray-group-label">Save Folder</span>
                  <span className="tray-group-sub tray-mono">
                    {formatCompactDropDir(effectiveDropDir)}
                  </span>
                  {dropDirError && <span className="tray-inline-error">{dropDirError}</span>}
                </button>
                <div className="tray-save-actions">
                  {isCustomDropDir && (
                    <button
                      type="button"
                      className="tray-ghost-link"
                      disabled={dropDirBusy}
                      onClick={onResetDropDir}
                    >
                      Reset
                    </button>
                  )}
                  <button
                    type="button"
                    className="tray-pill-btn"
                    disabled={dropDirBusy}
                    onClick={onPickDropDir}
                  >
                    Change
                  </button>
                </div>
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Sort by Category</div>
                  <div className="tray-group-sub">Group downloads into folders</div>
                </div>
                <MonochromeSwitch
                  checked={state.sortByCategory}
                  label="Sort by Category"
                  onToggle={() => void window.vela.setSortByCategory(!state.sortByCategory)}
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
                <span className="tray-group-label">Appearance</span>
                <div className="tray-segmented" role="radiogroup" aria-label="Appearance">
                  {(['auto', 'dark', 'light'] as const).map((opt) => (
                    <button
                      key={opt}
                      type="button"
                      role="radio"
                      aria-checked={appearance === opt}
                      className={`tray-seg-btn ${appearance === opt ? 'is-active' : ''}`}
                      onClick={() => onSetAppearance(opt)}
                    >
                      {opt === 'auto' ? 'Auto' : opt === 'dark' ? 'Dark' : 'Light'}
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div className="tray-section-title">Updates</div>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Auto-Check Updates</div>
                  <div className="tray-group-sub">Turn off for 100% offline mode</div>
                </div>
                <MonochromeSwitch
                  checked={autoCheckUpdates}
                  label="Automatic Update Checks"
                  onToggle={onToggleAutoCheckUpdates}
                />
              </div>

              <div className="tray-group-row is-stack">
                <div className="tray-slider-head">
                  <div className="tray-group-copy">
                    <div className="tray-group-head-inline">
                      <span className="tray-group-label">Vela</span>
                      <span className="tray-badge tray-mono">{currentVersionTag}</span>
                    </div>
                    <div className={status === 'error' ? 'tray-inline-error' : 'tray-group-sub'}>
                      {statusText}
                    </div>
                  </div>
                  <button
                    type="button"
                    className="tray-pill-btn"
                    disabled={checkDisabled}
                    onClick={onCheckForUpdates}
                  >
                    {isChecking ? 'Checking...' : 'Check'}
                  </button>
                </div>

                {isInstalling && (
                  <div className="tray-update-track">
                    <div
                      className="tray-update-fill"
                      style={{
                        width: status === 'downloading' ? `${Math.max(4, updatePct)}%` : '100%',
                      }}
                    />
                  </div>
                )}

                {status === 'available' && (
                  <div className="tray-row-actions">
                    <button
                      type="button"
                      className="tray-pill-btn is-primary"
                      disabled={updateInstallBusy}
                      onClick={onInstallUpdate}
                    >
                      {isLinux ? 'AppImage' : 'Update & Restart'}
                    </button>
                    {(updateState?.releaseUrl || updateState?.assetUrl) && (
                      <button
                        type="button"
                        className="tray-ghost-link"
                        onClick={onOpenRelease}
                      >
                        Release Notes
                      </button>
                    )}
                  </div>
                )}
              </div>
            </div>
          </>
        )}

        {category === 'transfer' && (
          <>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Auto Clipboard</div>
                  <div className="tray-group-sub">Sync copied text and images</div>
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
                  <div className="tray-group-sub">Open save folder when transfer completes</div>
                </div>
                <MonochromeSwitch
                  checked={state.autoOpenReceived}
                  label="Auto-Open Folder"
                  onToggle={() => void window.vela.setAutoOpenReceived(!state.autoOpenReceived)}
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Proximity Target</div>
                  <div className="tray-group-sub">Auto-select nearest paired device</div>
                </div>
                <MonochromeSwitch
                  checked={state.bleProximityEnabled}
                  disabled={state.bleStatus === 'unavailable'}
                  label="Proximity Target"
                  onToggle={() =>
                    void window.vela.setBleProximityEnabled(!state.bleProximityEnabled)
                  }
                />
              </div>

              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-label">Browser Tab Handoff</div>
                  <div className="tray-group-sub">Continue active browser tab on PC or phone</div>
                </div>
                <MonochromeSwitch
                  checked={tabHandoffEnabled}
                  label="Browser Tab Handoff"
                  onToggle={() => void window.vela.setTabHandoffEnabled(!tabHandoffEnabled)}
                />
              </div>
            </div>

            <div className="tray-group-card">
              <button
                type="button"
                className="tray-group-row is-clickable"
                onClick={onOpenConnect}
              >
                <div className="tray-group-copy">
                  <div className="tray-group-label">Web Drop &amp; QR</div>
                  <div className="tray-group-sub">
                    {state.webDrop?.active ? 'Session active' : 'Share files with any phone browser'}
                  </div>
                </div>
                <span className="tray-group-link">
                  <span>Open</span>
                  <ChevronRight size={14} />
                </span>
              </button>
            </div>
          </>
        )}

        {category === 'continuity' && (
          <>
            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-head-inline">
                    <Bell size={13} strokeWidth={1.75} />
                    <span className="tray-group-label">Notifications &amp; OTP</span>
                  </div>
                  <div className="tray-group-sub">
                    {activeNotifCount > 0
                      ? `${activeNotifCount} active from phone`
                      : 'Auto-synced with 1-click OTP copy and reply'}
                  </div>
                </div>
                <span className="tray-badge is-ready">Ready</span>
              </div>
            </div>

            <WebcamSettingsSection webcam={state.webcam} />

            <UniversalControlSettingsSection
              universalControl={state.universalControl}
              wirelessAdb={state.wirelessAdb}
            />

            <div className="tray-group-card">
              <div className="tray-group-row">
                <div className="tray-group-copy">
                  <div className="tray-group-head-inline">
                    <Monitor size={13} strokeWidth={1.75} />
                    <span className="tray-group-label">Remote Desktop</span>
                    <span className={`tray-badge ${state.remoteDesktop?.active ? 'is-ready' : ''}`}>
                      {state.remoteDesktop?.active ? 'Live' : 'Standby'}
                    </span>
                  </div>
                  <div className="tray-group-sub">
                    {state.remoteDesktop?.active
                      ? `Connected to ${state.remoteDesktop.peerName || 'Phone'}`
                      : 'Start from your paired Android phone'}
                  </div>
                </div>
                {state.remoteDesktop?.active && (
                  <div className="tray-row-actions">
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${state.remoteDesktop.privacyOn ? 'is-active' : ''}`}
                      title={state.remoteDesktop.privacyOn ? 'Wake Display' : 'Screen Privacy'}
                      onClick={onRemoteDesktopTogglePrivacy}
                    >
                      {state.remoteDesktop.privacyOn ? <Eye size={13} /> : <EyeOff size={13} />}
                    </button>
                    <button
                      type="button"
                      className="tray-pill-btn"
                      onClick={onRemoteDesktopStop}
                    >
                      Disconnect
                    </button>
                  </div>
                )}
              </div>
            </div>
          </>
        )}

        {category === 'sound' && (
          <div className="tray-group-card">
            <div className="tray-group-row">
              <div className="tray-group-copy">
                <div className="tray-group-label">Portal Sounds</div>
                <div className="tray-group-sub">Audio cues for portal and transfers</div>
              </div>
              <MonochromeSwitch
                checked={soundEnabled}
                label="Portal Sounds"
                onToggle={onToggleSoundEnabled}
              />
            </div>

            <div className={`tray-group-row is-stack ${!soundEnabled ? 'is-disabled' : ''}`}>
              <div className="tray-slider-head">
                <label className="tray-group-label" htmlFor="vela-sound-volume">
                  Volume
                </label>
                <span className="tray-group-sub tray-mono">{draftVolume}%</span>
              </div>
              <input
                id="vela-sound-volume"
                type="range"
                min={0}
                max={100}
                step={1}
                value={draftVolume}
                disabled={!soundEnabled}
                aria-label="Portal Sounds Volume"
                className="tray-range"
                style={{ '--slider-pct': `${draftVolume}%` } as CSSProperties}
                onPointerDown={() => {
                  isDraggingVolumeRef.current = true;
                }}
                onChange={(e) => handleVolumeInput(Number(e.target.value))}
                onPointerUp={handleVolumeCommit}
                onKeyUp={(e) => {
                  if (
                    e.key === 'ArrowLeft' ||
                    e.key === 'ArrowRight' ||
                    e.key === 'ArrowUp' ||
                    e.key === 'ArrowDown' ||
                    e.key === 'Home' ||
                    e.key === 'End' ||
                    e.key === 'PageUp' ||
                    e.key === 'PageDown'
                  ) {
                    handleVolumeCommit();
                  }
                }}
                onBlur={() => {
                  if (isDraggingVolumeRef.current || pendingVolumeRef.current !== null) {
                    handleVolumeCommit();
                  }
                }}
              />
            </div>

            <div className={`tray-group-row ${!soundEnabled ? 'is-disabled' : ''}`}>
              <div className="tray-group-copy">
                <div className="tray-group-label">Clipboard Sync Tick</div>
                <div className="tray-group-sub">Soft tick when clipboard syncs</div>
              </div>
              <MonochromeSwitch
                checked={clipboardSoundEnabled}
                disabled={!soundEnabled}
                label="Clipboard Sync Sound"
                onToggle={onToggleClipboardSoundEnabled}
              />
            </div>
          </div>
        )}

        {category === 'advanced' && (
          <>
            <WirelessAdbSettingsSection wirelessAdb={state.wirelessAdb} />

            <div className="tray-section-title">Manual IP / Tailscale Pair</div>
            <div className="tray-group-card">
              <div className="tray-group-row is-stack">
                <form className="tray-form-row" onSubmit={onPairByIp}>
                  <input
                    type="text"
                    className="tray-input tray-mono"
                    placeholder="100.x.y.z or 192.168.x.x"
                    value={manualIp}
                    onChange={(e) => onManualIpChange(e.target.value)}
                    spellCheck={false}
                  />
                  <button
                    type="submit"
                    className="tray-pill-btn is-primary"
                    disabled={!manualIp.trim() || manualBusy}
                  >
                    {manualBusy ? 'Connecting...' : 'Pair'}
                  </button>
                </form>
                {manualStatus && <div className="tray-group-sub">{manualStatus}</div>}
              </div>
            </div>

            <div className="tray-section-title">Diagnostics</div>
            <div className="tray-group-card">
              <div className="tray-diag-row">
                <span className="tray-diag-key">{primaryIpLabel}</span>
                <div className="tray-row-actions">
                  <span className="tray-diag-val tray-mono">{primaryIpValue}</span>
                  <button
                    type="button"
                    className={`tray-icon-btn tray-icon-xs ${copiedIp ? 'is-copied' : ''}`}
                    title={`Copy ${primaryIpLabel}`}
                    onClick={onCopyLocalIp}
                  >
                    {copiedIp ? <Check size={12} /> : <Copy size={12} />}
                  </button>
                </div>
              </div>

              {state.selfDevice.tailscaleIp && state.selfDevice.lanIp && (
                <div className="tray-diag-row">
                  <span className="tray-diag-key">LAN IP</span>
                  <span className="tray-diag-val tray-mono">{state.selfDevice.lanIp}</span>
                </div>
              )}

              <div className="tray-diag-row">
                <span className="tray-diag-key">Ports</span>
                <span className="tray-diag-val tray-mono">
                  {state.selfDevice.httpPort || 3102} / 3112
                </span>
              </div>

              <div className="tray-diag-row">
                <span className="tray-diag-key">Discovery &amp; BLE</span>
                <span className="tray-diag-val">
                  {state.discoveryActive ? 'mDNS Active' : 'mDNS Idle'} · BLE {state.bleStatus}
                  {state.serverRttMs !== null ? ` · ${state.serverRttMs}ms` : ''}
                </span>
              </div>

              {state.webcam?.backend && (
                <div className="tray-diag-row">
                  <span className="tray-diag-key">Virtual Camera</span>
                  <span className="tray-diag-val tray-mono">
                    {state.webcam.backend} ({state.webcam.driverRegistered ? 'OK' : 'unregistered'})
                  </span>
                </div>
              )}

              {state.webcam?.driverHint && (
                <div className="tray-diag-row">
                  <span className="tray-diag-key">Camera Detail</span>
                  <span className="tray-diag-val" title={state.webcam.driverHint}>
                    {state.webcam.driverHint}
                  </span>
                </div>
              )}

              <div className="tray-diag-row">
                <span className="tray-diag-key">Tab Handoff URL</span>
                <span
                  className="tray-diag-val tray-mono"
                  title={tabHandoff?.localEndpoint || 'http://127.0.0.1:3102/local/tab-handoff'}
                >
                  {tabHandoff?.localEndpoint || '127.0.0.1:3102/local/tab-handoff'}
                </span>
              </div>

              <div className="tray-diag-row">
                <span className="tray-diag-key">Extension Token</span>
                <div className="tray-row-actions">
                  <span className="tray-diag-val tray-mono">{maskedExtToken}</span>
                  <button
                    type="button"
                    className="tray-icon-btn tray-icon-xs"
                    disabled={!tabHandoffToken}
                    title="Copy token"
                    onClick={() => void handleCopyExtToken()}
                  >
                    {copiedExtToken ? <Check size={12} /> : <Copy size={12} />}
                  </button>
                  <button
                    type="button"
                    className="tray-icon-btn tray-icon-xs"
                    disabled={regenBusy}
                    title="Regenerate token"
                    onClick={() => void handleRegenerateExtToken()}
                  >
                    <RefreshCw size={12} />
                  </button>
                </div>
              </div>

              <div className="tray-diag-row">
                <span className="tray-diag-key">Build</span>
                <span className="tray-diag-val tray-mono">
                  {currentVersionTag} · {state.platform || 'desktop'}
                </span>
              </div>
            </div>
          </>
        )}
      </main>

      <footer className="tray-footer">
        <div className="tray-footer-brand">
          <VelaMark size={14} />
          <span>Vela {currentVersionClean}</span>
        </div>
        <button type="button" className="tray-footer-cmd" onClick={handleBack}>
          <span>Back</span>
          <kbd>Esc</kbd>
        </button>
      </footer>
    </>
  );
}
