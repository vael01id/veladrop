import { ShieldCheck, Trash2, Video } from 'lucide-react';
import { useState } from 'react';
import type { WebcamSnapshot } from '../../../shared/ipc';

interface Props {
  webcam?: WebcamSnapshot;
}

export function WebcamSettingsSection({ webcam }: Props) {
  const [busy, setBusy] = useState(false);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);

  const registered = Boolean(webcam?.driverRegistered);
  const isLinux = webcam?.backend === 'v4l2loopback';

  const handleRegister = async () => {
    if (busy) return;
    setBusy(true);
    setStatusMsg(null);
    try {
      const res = await window.vela.webcamRegisterDriver();
      setStatusMsg(res.ok ? 'Virtual camera ready' : res.error || 'Setup failed');
    } finally {
      setBusy(false);
    }
  };

  const handleUnregister = async () => {
    if (busy) return;
    setBusy(true);
    setStatusMsg(null);
    try {
      const res = await window.vela.webcamUnregisterDriver();
      setStatusMsg(res.ok ? 'Virtual camera removed' : res.error || 'Remove failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="tray-group-card">
      <div className="tray-group-row">
        <div className="tray-group-copy">
          <div className="tray-group-head-inline">
            <Video size={13} strokeWidth={1.75} />
            <span className="tray-group-label">Virtual Camera</span>
            <span className={`tray-badge ${registered ? 'is-ready' : ''}`}>
              {registered ? 'Ready' : 'Setup Needed'}
            </span>
          </div>
          <div className="tray-group-sub">
            {statusMsg || 'Use your phone as a 1080p webcam on PC'}
          </div>
        </div>
        <div className="tray-row-actions">
          <button
            type="button"
            className="tray-pill-btn is-primary"
            disabled={busy}
            onClick={() => void handleRegister()}
          >
            <ShieldCheck size={12} strokeWidth={1.75} />
            <span>
              {busy
                ? 'Working...'
                : registered
                  ? isLinux
                    ? 'Reload'
                    : 'Re-register'
                  : 'Setup'}
            </span>
          </button>
          {registered && !isLinux && (
            <button
              type="button"
              className="tray-icon-btn tray-icon-xs"
              title="Unregister Virtual Camera"
              disabled={busy}
              onClick={() => void handleUnregister()}
            >
              <Trash2 size={13} />
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
