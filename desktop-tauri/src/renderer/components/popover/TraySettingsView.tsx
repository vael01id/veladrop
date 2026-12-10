import { ArrowLeft, Check, ChevronRight, Copy } from 'lucide-react';
import type { DesktopStateSnapshot } from '../../../shared/ipc';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import { type AppearancePref, formatCompactDropDir } from './popoverUtils';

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
}: TraySettingsViewProps) {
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
      </main>

      <footer className="tray-footer">
        <div className="tray-footer-brand">
          <VelaMark size={14} />
          <span>Vela 2.1</span>
        </div>
        <button type="button" className="tray-footer-cmd" onClick={handleBack}>
          <span>Back</span>
          <kbd>Esc</kbd>
        </button>
      </footer>
    </>
  );
}
