import { useState } from 'react';
import { ShieldCheck, Trash2, Video } from 'lucide-react';
import type { WebcamSnapshot } from '../../../shared/ipc';

interface Props {
  webcam?: WebcamSnapshot;
}

function backendLabel(backend?: string): string {
  switch (backend) {
    case 'mf_virtual_camera':
      return 'Windows 11 Virtual Camera (MF)';
    case 'directshow':
      return 'Windows 10 DirectShow Filter';
    case 'v4l2loopback':
      return 'Linux v4l2loopback';
    default:
      return 'Virtual Camera';
  }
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
      setStatusMsg(res.ok ? 'Virtual camera registered' : res.error || 'Registration failed');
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
      setStatusMsg(res.ok ? 'Virtual camera unregistered' : res.error || 'Unregister failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <div className="tray-section-title tray-settings-sec-title">VIRTUAL WEBCAM (1080P60)</div>
      <div className="tray-group-card">
        <div className="tray-group-row tray-webcam-settings-row">
          <div className="tray-group-copy">
            <div className="tray-group-label tray-webcam-settings-head">
              <Video size={13} strokeWidth={1.75} />
              <span>Vela Camera</span>
              <span className={`tray-webcam-badge ${registered ? 'is-ready' : ''}`}>
                {registered ? 'Registered' : 'Not registered'}
              </span>
            </div>
            <div className="tray-group-sub">
              {backendLabel(webcam?.backend)} · Zero kernel driver · 0 MB idle
            </div>
            {webcam?.driverHint && (
              <div className="tray-group-sub tray-webcam-hint">{webcam.driverHint}</div>
            )}
            {statusMsg && <div className="tray-group-sub tray-webcam-msg">{statusMsg}</div>}
          </div>
          <div className="tray-webcam-settings-actions">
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
                    : isLinux
                      ? 'Load Module'
                      : 'Register (1x Admin)'}
              </span>
            </button>
            {registered && !isLinux && (
              <button
                type="button"
                className="tray-icon-btn"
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
    </>
  );
}
