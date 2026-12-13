import { QrCode, RefreshCw, ShieldCheck, Terminal, Wifi, X } from 'lucide-react';
import { type FormEvent, useCallback, useState } from 'react';
import type { WirelessAdbSnapshot } from '../../../shared/ipc';
import { MonochromeSwitch } from './PopoverPrimitives';

interface WirelessAdbSettingsSectionProps {
  wirelessAdb?: WirelessAdbSnapshot;
}

export function WirelessAdbSettingsSection({ wirelessAdb }: WirelessAdbSettingsSectionProps) {
  const enabled = wirelessAdb?.enabled ?? false;
  const autoConnect = wirelessAdb?.autoConnect ?? true;
  const status = wirelessAdb?.status ?? 'disabled';
  const connected = wirelessAdb?.connectedDevices ?? [];
  const connectEndpoints = wirelessAdb?.discoveredConnect ?? [];
  const pairingEndpoints = wirelessAdb?.discoveredPairing ?? [];
  const qrSession = wirelessAdb?.qrSession;

  const [pairTab, setPairTab] = useState<'qr' | 'code'>('qr');
  const [pairAddr, setPairAddr] = useState('');
  const [pairCode, setPairCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<string | null>(null);

  const statusBadge = (() => {
    if (status === 'connected') return 'Connected';
    if (status === 'pairing') return 'Pairing';
    if (status === 'connecting') return 'Connecting';
    if (status === 'scanning') return 'Scanning';
    if (status === 'adb_missing') return 'ADB Missing';
    if (status === 'error') return 'Error';
    return 'Ready';
  })();

  const handleToggleEnabled = useCallback(async () => {
    setFeedback(null);
    try {
      await window.vela.setWirelessAdbEnabled(!enabled);
    } catch {
      setFeedback('Could not update Wireless ADB state');
    }
  }, [enabled]);

  const handleStartQr = useCallback(async () => {
    if (busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      await window.vela.wirelessAdbStartQr();
    } catch (err) {
      setFeedback(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }, [busy]);

  const handlePairCode = useCallback(
    async (e: FormEvent) => {
      e.preventDefault();
      if (busy) return;
      setBusy(true);
      setFeedback(null);
      try {
        const res = await window.vela.wirelessAdbPairCode(pairAddr.trim(), pairCode.trim());
        if (res.ok) {
          setPairCode('');
          setFeedback('Paired permanently. Scanning for device...');
        } else {
          setFeedback(res.error || 'Pairing failed');
        }
      } catch {
        setFeedback('Pairing failed');
      } finally {
        setBusy(false);
      }
    },
    [busy, pairAddr, pairCode]
  );

  const handleConnect = useCallback(
    async (addr?: string) => {
      if (busy) return;
      setBusy(true);
      setFeedback(null);
      try {
        const res = await window.vela.wirelessAdbConnect(addr);
        setFeedback(res.ok ? 'Wireless ADB connected' : res.error || 'Connect failed');
      } finally {
        setBusy(false);
      }
    },
    [busy]
  );

  const handleDisconnect = useCallback(async () => {
    if (busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      await window.vela.wirelessAdbDisconnect();
      setFeedback('Wireless ADB disconnected');
    } finally {
      setBusy(false);
    }
  }, [busy]);

  const handleGrantSecure = useCallback(
    async (serial?: string) => {
      if (busy) return;
      setBusy(true);
      setFeedback(null);
      try {
        const res = await window.vela.wirelessAdbGrantSecureSettings(serial);
        setFeedback(res.ok ? 'Auto-enable permission granted' : res.error || 'Permission grant failed');
      } finally {
        setBusy(false);
      }
    },
    [busy]
  );

  return (
    <>
      <div className="tray-section-title">Wireless ADB (Opt-In)</div>
      <div className="tray-group-card">
        <div className="tray-group-row">
          <div className="tray-group-copy">
            <div className="tray-group-head-inline">
              <Terminal size={13} />
              <span className="tray-group-label">Wireless ADB</span>
              {enabled && (
                <span className={`tray-badge ${status === 'connected' ? 'is-ready' : ''}`}>
                  {statusBadge}
                </span>
              )}
            </div>
            <div className="tray-group-sub">Required for Phone Mirror and Edge Control</div>
          </div>
          <MonochromeSwitch
            checked={enabled}
            label="Wireless ADB Auto-Connect"
            onToggle={() => void handleToggleEnabled()}
          />
        </div>

        {enabled && (
          <>
            <div className="tray-group-row">
              <div className="tray-group-copy">
                <div className="tray-group-label">Auto-Connect on Wi-Fi</div>
                {wirelessAdb?.statusDetail && (
                  <div className="tray-group-sub">{wirelessAdb.statusDetail}</div>
                )}
              </div>
              <div className="tray-row-actions">
                <button
                  type="button"
                  className="tray-icon-btn tray-icon-xs"
                  title="Scan for Wireless Debugging"
                  onClick={() => void window.vela.wirelessAdbScan()}
                >
                  <RefreshCw size={12} />
                </button>
                <MonochromeSwitch
                  size="sm"
                  checked={autoConnect}
                  label="Auto-connect Wireless ADB on LAN"
                  onToggle={() => void window.vela.setWirelessAdbAutoConnect(!autoConnect)}
                />
              </div>
            </div>

            <div className="tray-group-row is-stack">
              <div className="tray-slider-head">
                <span className="tray-group-sub">Pairing Method</span>
                <div className="tray-segmented">
                  <button
                    type="button"
                    className={`tray-seg-btn ${pairTab === 'qr' ? 'is-active' : ''}`}
                    onClick={() => setPairTab('qr')}
                  >
                    <QrCode size={11} />
                    <span>QR</span>
                  </button>
                  <button
                    type="button"
                    className={`tray-seg-btn ${pairTab === 'code' ? 'is-active' : ''}`}
                    onClick={() => setPairTab('code')}
                  >
                    <Wifi size={11} />
                    <span>6-Digit</span>
                  </button>
                </div>
              </div>

              {pairTab === 'qr' ? (
                <div className="tray-adb-qr-box">
                  {qrSession ? (
                    <>
                      <div
                        className="tray-adb-qr-svg"
                        dangerouslySetInnerHTML={{ __html: qrSession.qrSvg }}
                      />
                      <div className="tray-group-sub">
                        Developer Options -&gt; Wireless debugging -&gt; Pair with QR
                      </div>
                      <div className="tray-group-sub tray-mono">
                        {qrSession.serviceName} · PIN {qrSession.password}
                      </div>
                      <button
                        type="button"
                        className="tray-pill-btn"
                        onClick={() => void window.vela.wirelessAdbCancelQr()}
                      >
                        <X size={12} />
                        <span>Cancel QR</span>
                      </button>
                    </>
                  ) : (
                    <button
                      type="button"
                      className="tray-pill-btn is-primary"
                      disabled={busy || !wirelessAdb?.adbAvailable}
                      onClick={() => void handleStartQr()}
                    >
                      <QrCode size={12} />
                      <span>Start 1-Time QR Pairing</span>
                    </button>
                  )}
                </div>
              ) : (
                <form className="tray-group-copy" onSubmit={(e) => void handlePairCode(e)}>
                  {pairingEndpoints.length > 0 && (
                    <div className="tray-adb-chips">
                      {pairingEndpoints.map((ep) => {
                        const addr = `${ep.ip}:${ep.port}`;
                        return (
                          <button
                            key={addr}
                            type="button"
                            className="tray-pill-btn"
                            onClick={() => setPairAddr(addr)}
                          >
                            {addr}
                          </button>
                        );
                      })}
                    </div>
                  )}
                  <div className="tray-form-row">
                    <input
                      type="text"
                      className="tray-input tray-mono"
                      placeholder="IP:Port"
                      value={pairAddr}
                      onChange={(e) => setPairAddr(e.target.value)}
                      spellCheck={false}
                    />
                    <input
                      type="text"
                      className="tray-input tray-input-code tray-mono"
                      placeholder="6-digit"
                      maxLength={8}
                      value={pairCode}
                      onChange={(e) => setPairCode(e.target.value)}
                      spellCheck={false}
                    />
                    <button
                      type="submit"
                      className="tray-pill-btn is-primary"
                      disabled={busy || !pairAddr.trim() || !pairCode.trim()}
                    >
                      Pair
                    </button>
                  </div>
                </form>
              )}

              {connectEndpoints.length > 0 && (
                <div className="tray-group-copy">
                  {connectEndpoints.map((ep) => {
                    const addr = `${ep.ip}:${ep.port}`;
                    const isConn = connected.includes(addr);
                    return (
                      <div key={addr} className="tray-adb-item">
                        <span className="tray-mono">{addr}</span>
                        <button
                          type="button"
                          className="tray-pill-btn"
                          disabled={busy || isConn}
                          onClick={() => void handleConnect(addr)}
                        >
                          {isConn ? 'Connected' : 'Connect'}
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}

              {connected.length > 0 && (
                <div className="tray-row-actions">
                  <button
                    type="button"
                    className="tray-pill-btn"
                    disabled={busy}
                    onClick={() => void handleGrantSecure(connected[0])}
                  >
                    <ShieldCheck size={12} />
                    <span>Grant Auto-Enable</span>
                  </button>
                  <button
                    type="button"
                    className="tray-pill-btn"
                    disabled={busy}
                    onClick={() => void handleDisconnect()}
                  >
                    Disconnect
                  </button>
                </div>
              )}

              {(feedback || wirelessAdb?.lastError) && (
                <div className="tray-inline-error">{feedback || wirelessAdb?.lastError}</div>
              )}
            </div>
          </>
        )}
      </div>
    </>
  );
}
