import { MousePointer2 } from 'lucide-react';
import { useState } from 'react';
import type { UniversalControlSnapshot, WirelessAdbSnapshot } from '../../../shared/ipc';
import { MonochromeSwitch } from './PopoverPrimitives';

interface Props {
  universalControl?: UniversalControlSnapshot;
  wirelessAdb?: WirelessAdbSnapshot;
}

function statusBadgeText(uc?: UniversalControlSnapshot): string {
  if (!uc?.enabled) return 'Off';
  switch (uc.status) {
    case 'active':
      return 'Controlling';
    case 'armed':
      return 'Armed';
    case 'waiting_adb':
      return 'Waiting ADB';
    case 'error':
      return 'Error';
    default:
      return 'Ready';
  }
}

export function UniversalControlSettingsSection({ universalControl, wirelessAdb }: Props) {
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<string | null>(null);

  const enabled = Boolean(universalControl?.enabled);
  const active = Boolean(universalControl?.active);
  const edge = universalControl?.edge === 'left' ? 'left' : 'right';
  const sensitivity = universalControl?.sensitivity ?? 1.0;
  const adbConnected = (wirelessAdb?.connectedDevices?.length ?? 0) > 0;

  const handleToggle = async () => {
    if (busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      const next = !enabled;
      const snap = await window.vela.setUniversalControlEnabled(next);
      if (snap.lastError) {
        setFeedback(snap.lastError);
      } else if (next && !adbConnected) {
        setFeedback('Enable & connect Wireless ADB below to arm edge crossing');
      }
    } finally {
      setBusy(false);
    }
  };

  const handleEdge = async (nextEdge: 'left' | 'right') => {
    await window.vela.setUniversalControlEdge(nextEdge);
  };

  const handleSensitivity = async (val: number) => {
    await window.vela.setUniversalControlSensitivity(val);
  };

  const handleEngageToggle = async () => {
    setFeedback(null);
    try {
      if (active) {
        await window.vela.universalControlRelease();
      } else {
        await window.vela.universalControlEngage();
      }
    } catch (err) {
      setFeedback(err instanceof Error ? err.message : 'Unable to engage Universal Control');
    }
  };

  return (
    <>
      <div className="tray-section-title tray-settings-sec-title">UNIVERSAL CONTROL (PC TO PHONE)</div>
      <div className="tray-group-card">
        <div className="tray-group-row">
          <div className="tray-group-copy">
            <div className="tray-group-label tray-webcam-settings-head">
              <MousePointer2 size={13} strokeWidth={1.75} />
              <span>Slide Cursor to Phone</span>
              <span className={`tray-webcam-badge ${enabled && adbConnected ? 'is-ready' : ''}`}>
                {statusBadgeText(universalControl)}
              </span>
            </div>
            <div className="tray-group-sub">
              Glide mouse past screen edge to control & type on phone via Wireless ADB (0 MB idle)
            </div>
          </div>
          <MonochromeSwitch
            checked={enabled}
            disabled={busy}
            label="Slide Cursor to Phone"
            onToggle={() => void handleToggle()}
          />
        </div>

        {enabled && (
          <div className="tray-group-row tray-uc-panel">
            <div className="tray-uc-row">
              <span className="tray-group-sub">Phone Position</span>
              <div className="tray-seg-control" role="radiogroup" aria-label="Trigger screen edge">
                <button
                  type="button"
                  role="radio"
                  aria-checked={edge === 'left'}
                  className={`tray-seg-btn ${edge === 'left' ? 'is-active' : ''}`}
                  onClick={() => void handleEdge('left')}
                >
                  Left Edge
                </button>
                <button
                  type="button"
                  role="radio"
                  aria-checked={edge === 'right'}
                  className={`tray-seg-btn ${edge === 'right' ? 'is-active' : ''}`}
                  onClick={() => void handleEdge('right')}
                >
                  Right Edge
                </button>
              </div>
            </div>

            <div className="tray-uc-row">
              <span className="tray-group-sub">Cursor Speed ({sensitivity.toFixed(1)}x)</span>
              <input
                type="range"
                min={0.5}
                max={2.5}
                step={0.1}
                value={sensitivity}
                className="tray-volume-slider tray-uc-slider"
                aria-label="Universal Control cursor speed"
                onChange={(e) => void handleSensitivity(Number(e.target.value))}
              />
            </div>

            <div className="tray-uc-row">
              <span className="tray-group-sub">
                {universalControl?.statusDetail || 'Press Ctrl+Esc or Win anytime to return to PC'}
              </span>
              {adbConnected && (
                <button
                  type="button"
                  className={`tray-pill-btn ${active ? 'is-primary' : ''}`}
                  onClick={() => void handleEngageToggle()}
                >
                  {active ? 'Return to PC' : 'Control Now'}
                </button>
              )}
            </div>

            {(feedback || universalControl?.lastError) && (
              <div className="tray-group-sub tray-adb-feedback">
                {feedback || universalControl?.lastError}
              </div>
            )}
          </div>
        )}
      </div>
    </>
  );
}
