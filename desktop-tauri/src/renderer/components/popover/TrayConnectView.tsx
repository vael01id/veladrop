import { ArrowLeft, Check, Copy, Plus, Trash2 } from 'lucide-react';
import { type FormEvent, type RefObject, useMemo, useState } from 'react';
import type { DesktopStateSnapshot } from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';
import { renderBrandedQrSvg } from '../../utils/qrRenderer';
import { MonochromeSwitch, VelaMark } from './PopoverPrimitives';
import { normalizeVersionString } from './popoverUtils';

export interface TrayConnectViewProps {
  state: DesktopStateSnapshot;
  handleBack: () => void;
  webDropCountdown: string | null;
  copiedWebDrop: boolean;
  onCopyWebDropUrl: (url: string) => void;
  manualIpRef: RefObject<HTMLInputElement | null>;
  manualIp: string;
  onManualIpChange: (value: string) => void;
  manualBusy: boolean;
  manualStatus: string | null;
  onPairByIp: (e?: FormEvent) => void;
}

export function TrayConnectView({
  state,
  handleBack,
  webDropCountdown,
  copiedWebDrop,
  onCopyWebDropUrl,
  manualIpRef,
  manualIp,
  onManualIpChange,
  manualBusy,
  manualStatus,
  onPairByIp,
}: TrayConnectViewProps) {
  const [qrRoute, setQrRoute] = useState<'lan' | 'tailscale'>('lan');

  const tailscaleUrl = useMemo(() => {
    const direct = state.webDrop?.tailscaleUrl?.trim();
    if (direct) return direct;
    const tsIp = state.selfDevice.tailscaleIp?.trim();
    if (!tsIp) return '';
    const port = state.selfDevice.httpPort || 3102;
    return `http://${tsIp}:${port}/drop`;
  }, [state.selfDevice.httpPort, state.selfDevice.tailscaleIp, state.webDrop?.tailscaleUrl]);

  const hasTailscale = Boolean(tailscaleUrl);
  const effectiveQrRoute: 'lan' | 'tailscale' =
    hasTailscale && qrRoute === 'tailscale' ? 'tailscale' : 'lan';
  const activeUrl =
    effectiveQrRoute === 'tailscale' && tailscaleUrl
      ? tailscaleUrl
      : state.webDrop?.url || '';
  const fallbackQrSvg =
    effectiveQrRoute === 'tailscale'
      ? state.webDrop?.tailscaleQrSvg || state.webDrop?.qrSvg || ''
      : state.webDrop?.qrSvg || '';
  const brandedQrSvg = useMemo(
    () => (activeUrl ? renderBrandedQrSvg(activeUrl) || fallbackQrSvg : fallbackQrSvg),
    [activeUrl, fallbackQrSvg]
  );
  const displayUrl = activeUrl.replace(/\?pin=.+$/, '');
  const versionLabel =
    normalizeVersionString(state.appVersion || state.updateState?.currentVersion) || '3.0.0';

  return (
    <>
      <header className="tray-header tray-sub-header">
        <button type="button" className="tray-back-btn" onClick={handleBack}>
          <ArrowLeft size={15} strokeWidth={1.85} />
          <span>Web Drop &amp; Pair</span>
        </button>
        <button type="button" className="tray-esc-btn" onClick={handleBack}>
          <kbd>Esc</kbd>
        </button>
      </header>

      <main className="tray-body">
        <div className="tray-section-title">Web Drop</div>
        <div className="tray-group-card">
          <div className="tray-group-row">
            <div className="tray-group-copy">
              <div className="tray-group-label">
                {state.webDrop?.active && webDropCountdown
                  ? `Session Live · ${webDropCountdown}`
                  : 'Browser QR Drop'}
              </div>
              <div className="tray-group-sub">
                {state.webDrop?.active && effectiveQrRoute === 'tailscale'
                  ? 'Scan from any device on Tailscale'
                  : 'Scan from any browser on the same Wi-Fi'}
              </div>
            </div>
            <MonochromeSwitch
              checked={Boolean(state.webDrop?.active)}
              label="Toggle Web Drop session"
              onToggle={() => {
                if (state.webDrop?.active) void window.vela.stopWebDrop();
                else void window.vela.startWebDrop();
              }}
            />
          </div>

          {state.webDrop?.active && (
            <>
              <div className="tray-webdrop-body">
                {brandedQrSvg && (
                  <div className="tray-qr-col">
                    <div
                      className="tray-qr-frame"
                      dangerouslySetInnerHTML={{ __html: brandedQrSvg }}
                    />
                    {hasTailscale && (
                      <div
                        className="tray-segmented"
                        role="radiogroup"
                        aria-label="Web Drop network route"
                      >
                        <button
                          type="button"
                          role="radio"
                          aria-checked={effectiveQrRoute === 'lan'}
                          className={`tray-seg-btn ${effectiveQrRoute === 'lan' ? 'is-active' : ''}`}
                          onClick={() => setQrRoute('lan')}
                        >
                          LAN
                        </button>
                        <button
                          type="button"
                          role="radio"
                          aria-checked={effectiveQrRoute === 'tailscale'}
                          className={`tray-seg-btn ${effectiveQrRoute === 'tailscale' ? 'is-active' : ''}`}
                          onClick={() => setQrRoute('tailscale')}
                        >
                          Tailscale
                        </button>
                      </div>
                    )}
                  </div>
                )}

                <div className="tray-webdrop-meta">
                  <div className="tray-pin-box">
                    <span className="tray-group-sub">PIN</span>
                    <span className="tray-mono tray-pin-digits">{state.webDrop.pin}</span>
                  </div>
                  <div className="tray-url-row">
                    <span className="tray-mono tray-url-text" title={activeUrl}>
                      {displayUrl}
                    </span>
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${copiedWebDrop ? 'is-copied' : ''}`}
                      title="Copy Web Drop link"
                      onClick={() => onCopyWebDropUrl(activeUrl)}
                    >
                      {copiedWebDrop ? <Check size={12} /> : <Copy size={12} />}
                    </button>
                  </div>
                  <button
                    type="button"
                    className="tray-pill-btn is-primary"
                    onClick={() => void window.vela.pickWebDropFiles()}
                  >
                    <Plus size={12} />
                    <span>Share File</span>
                  </button>
                </div>
              </div>

              {state.webDrop.sharedFiles.length > 0 && (
                <div className="tray-webdrop-files">
                  <div className="tray-webdrop-files-head">
                    <span>
                      Shared · {state.webDrop.sharedFiles.length}{' '}
                      {state.webDrop.sharedFiles.length === 1 ? 'file' : 'files'}
                    </span>
                    <button
                      type="button"
                      className="tray-ghost-link"
                      onClick={() => {
                        state.webDrop?.sharedFiles.forEach((f) => {
                          void window.vela.removeWebDropFile(f.id);
                        });
                      }}
                    >
                      Clear all
                    </button>
                  </div>
                  {state.webDrop.sharedFiles.map((f) => (
                    <div key={f.id} className="tray-webdrop-file-row">
                      <span className="tray-webdrop-file-name" title={f.name}>
                        {f.name}
                      </span>
                      <span className="tray-webdrop-file-size">{formatBytes(f.sizeBytes)}</span>
                      <button
                        type="button"
                        className="tray-icon-btn tray-icon-xs"
                        title="Remove file"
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

        <div className="tray-section-title">Pair via IP / Tailscale</div>
        <div className="tray-group-card">
          <div className="tray-group-row is-stack">
            <form className="tray-form-row" onSubmit={onPairByIp}>
              <input
                ref={manualIpRef}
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
                {manualBusy ? 'Connecting...' : 'Connect'}
              </button>
            </form>
            {manualStatus && <div className="tray-group-sub">{manualStatus}</div>}
          </div>
        </div>
      </main>

      <footer className="tray-footer">
        <div className="tray-footer-brand">
          <VelaMark size={14} />
          <span>Vela {versionLabel}</span>
        </div>
        <button type="button" className="tray-footer-cmd" onClick={handleBack}>
          <span>Back</span>
          <kbd>Esc</kbd>
        </button>
      </footer>
    </>
  );
}
