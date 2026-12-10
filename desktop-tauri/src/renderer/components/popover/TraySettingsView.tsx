import { ArrowLeft, Check, ChevronRight, Copy } from 'lucide-react';
import type { DesktopStateSnapshot, UpdateStateSnapshot } from '../../../shared/ipc';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import {
  type AppearancePref,
  formatCompactDropDir,
  formatVersionTag,
  normalizeVersionString,
} from './popoverUtils';

export interface TraySettingsViewProps {
  state: DesktopStateSnapshot;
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
}

export function TraySettingsView({
  state,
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
}: TraySettingsViewProps) {
  const currentVersionRaw = state.appVersion || updateState?.currentVersion || '2.1.8';
  const currentVersionClean = normalizeVersionString(currentVersionRaw) || '2.1';
  const currentVersionTag = formatVersionTag(currentVersionRaw) || 'v2.1';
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
    if (status === 'verifying') return 'Verifying SHA-256...';
    if (status === 'ready_to_install') return 'Launching installer...';
    if (status === 'error') return `Error: ${updateState?.error || 'Update check failed'}`;
    return 'Not checked yet';
  })();

  return (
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
              onClick={onPickDropDir}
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
                  onClick={() => onSetAppearance(opt)}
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
                onClick={onCopyLocalIp}
              >
                {copiedIp ? <Check size={13} /> : <Copy size={13} />}
              </button>
            </div>
          </div>

          <button
            type="button"
            className="tray-group-row is-clickable"
            onClick={onOpenConnect}
          >
            <span className="tray-group-label">Connect Manually</span>
            <span className="tray-group-link">
              <span>QR / IP</span>
              <ChevronRight size={14} />
            </span>
          </button>
        </div>

        <div className="tray-section-title tray-settings-sec-title">UPDATES</div>
        <div className="tray-group-card">
          <div className="tray-group-row">
            <div className="tray-group-copy">
              <div className="tray-group-label">Automatic Update Checks</div>
              <div className="tray-group-sub">
                Check once every 24h (turn off for 100% offline)
              </div>
            </div>
            <MonochromeSwitch
              checked={autoCheckUpdates}
              label="Automatic Update Checks"
              onToggle={onToggleAutoCheckUpdates}
            />
          </div>

          <div className="tray-group-row tray-update-settings-row">
            <div className="tray-update-settings-top">
              <div className="tray-group-copy">
                <div className="tray-update-settings-head">
                  <span className="tray-group-label">Updates</span>
                  <span className="tray-version-pill tray-mono">{currentVersionTag}</span>
                </div>
                <div
                  className={
                    status === 'error'
                      ? 'tray-inline-error'
                      : 'tray-group-sub tray-update-status-line'
                  }
                >
                  {statusText}
                </div>
              </div>
              <button
                type="button"
                className="tray-pill-btn"
                disabled={checkDisabled}
                onClick={onCheckForUpdates}
              >
                {isChecking ? 'Checking...' : 'Check for Updates'}
              </button>
            </div>

            {isInstalling && (
              <div className="tray-update-track">
                <div
                  className={`tray-update-fill ${status === 'verifying' ? 'is-verifying' : ''}`}
                  style={{
                    width: status === 'downloading' ? `${Math.max(4, updatePct)}%` : '100%',
                  }}
                />
              </div>
            )}

            {status === 'available' && (
              <div className="tray-update-settings-actions">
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
                    Open Release
                  </button>
                )}
              </div>
            )}

            {isLinux && (
              <div className="tray-group-sub tray-update-linux-note">
                Linux packages: apt / dnf / AUR
              </div>
            )}
          </div>
        </div>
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
