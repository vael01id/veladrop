import { MousePointer2 } from 'lucide-react';
import { type CSSProperties, useState } from 'react';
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
      return 'Needs Link';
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
  const speedPct = Math.round(((sensitivity - 0.3) / 2.2) * 100);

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
        setFeedback('Connect Wireless ADB in Advanced to arm edge crossing');
      }
    } finally {
      setBusy(false);
    }
  };

  const handleEngageToggle = async () => {
    setFeedback(null);
    try {
      if (active) await window.vela.universalControlRelease();
      else await window.vela.universalControlEngage();
    } catch (err) {
      setFeedback(err instanceof Error ? err.message : 'Unable to engage Edge Control');
    }
  };

  return (
    <div className="tray-group-card">
      <div className="tray-group-row">
        <div className="tray-group-copy">
          <div className="tray-group-head-inline">
            <MousePointer2 size={13} strokeWidth={1.75} />
            <span className="tray-group-label">Universal Control</span>
            <span className={`tray-badge ${enabled && adbConnected ? 'is-ready' : ''}`}>
              {statusBadgeText(universalControl)}
            </span>
          </div>
          <div className="tray-group-sub">Slide PC cursor past screen edge onto phone</div>
        </div>
        <MonochromeSwitch
          checked={enabled}
          disabled={busy}
          label="Universal Control"
          onToggle={() => void handleToggle()}
        />
      </div>

      {enabled && (
        <>
          <div className="tray-group-row">
            <span className="tray-group-sub">Screen Edge</span>
            <div className="tray-segmented" role="radiogroup" aria-label="Trigger screen edge">
              <button
                type="button"
                role="radio"
                aria-checked={edge === 'left'}
                className={`tray-seg-btn ${edge === 'left' ? 'is-active' : ''}`}
                onClick={() => void window.vela.setUniversalControlEdge('left')}
              >
                Left
              </button>
              <button
                type="button"
                role="radio"
                aria-checked={edge === 'right'}
                className={`tray-seg-btn ${edge === 'right' ? 'is-active' : ''}`}
                onClick={() => void window.vela.setUniversalControlEdge('right')}
              >
                Right
              </button>
            </div>
          </div>

          <div className="tray-group-row is-stack">
            <div className="tray-slider-head">
              <span className="tray-group-sub">Cursor Speed</span>
              <span className="tray-group-sub tray-mono">{sensitivity.toFixed(1)}x</span>
            </div>
            <input
              type="range"
              min={0.3}
              max={2.5}
              step={0.1}
              value={sensitivity}
              className="tray-range"
              style={{ '--slider-pct': `${speedPct}%` } as CSSProperties}
              aria-label="Universal Control cursor speed"
              onChange={(e) => void window.vela.setUniversalControlSensitivity(Number(e.target.value))}
            />
          </div>

          <div className="tray-group-row">
            <span className="tray-group-sub">
              {feedback || universalControl?.lastError || 'Press Ctrl+Esc to return to PC'}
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
        </>
      )}
    </div>
  );
}
