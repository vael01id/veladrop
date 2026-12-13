import { Eye, EyeOff, Monitor, Power } from 'lucide-react';
import { type RefObject, useEffect } from 'react';
import type { RemoteDesktopSnapshot } from '../../../shared/ipc';

export interface RemoteDesktopBannerProps {
  remoteDesktop?: RemoteDesktopSnapshot;
  bannerRef: RefObject<HTMLDivElement | null>;
  onReportInteractiveRects: () => void;
}

export function RemoteDesktopBanner({
  remoteDesktop,
  bannerRef,
  onReportInteractiveRects,
}: RemoteDesktopBannerProps) {
  const active = Boolean(remoteDesktop?.active);

  useEffect(() => {
    onReportInteractiveRects();
  }, [active, remoteDesktop?.privacyOn, remoteDesktop?.width, remoteDesktop?.height, onReportInteractiveRects]);

  if (!active || !remoteDesktop) return null;

  const peerName = remoteDesktop.peerName || 'Phone';
  const routeBadge = remoteDesktop.route === 'tailscale' ? 'TS' : 'LAN';
  const resText =
    remoteDesktop.width > 0 && remoteDesktop.height > 0
      ? `${remoteDesktop.width}x${remoteDesktop.height}`
      : 'Connecting';

  return (
    <div
      ref={bannerRef}
      className="vela-remote-banner celestial-island"
      onAnimationEnd={onReportInteractiveRects}
    >
      <div className="vela-remote-banner-info">
        <span className="vela-remote-dot" />
        <Monitor size={13} strokeWidth={1.8} />
        <span className="vela-remote-title">Remote: {peerName}</span>
        <span className="vela-remote-chip">{routeBadge}</span>
        <span className="vela-remote-meta">{resText}</span>
      </div>
      <div className="vela-remote-banner-actions">
        <button
          type="button"
          className={`vela-remote-icon-btn ${remoteDesktop.privacyOn ? 'is-active' : ''}`}
          title={remoteDesktop.privacyOn ? 'Wake PC Display' : 'Screen Privacy (Monitor Off)'}
          onClick={() => void window.vela.remoteDesktopSetPrivacy(!remoteDesktop.privacyOn)}
        >
          {remoteDesktop.privacyOn ? <Eye size={13} /> : <EyeOff size={13} />}
        </button>
        <button
          type="button"
          className="vela-remote-stop-btn"
          title="Emergency Disconnect Remote Desktop"
          onClick={() => void window.vela.remoteDesktopStop()}
        >
          <Power size={12} strokeWidth={2.1} />
          <span>Disconnect</span>
        </button>
      </div>
    </div>
  );
}
