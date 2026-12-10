import { Clipboard, FileText, Image as ImageIcon, Video } from 'lucide-react';
import type { TransferHistoryItem } from '../../../shared/ipc';

export function VelaMark({ size = 20 }: { size?: number }) {
  return (
    <svg
      viewBox="8 24 84 60"
      width={size}
      height={Math.round((size * 60) / 84)}
      className="tray-mark-svg"
      fill="none"
      aria-hidden="true"
    >
      <path
        fill="var(--tray-mark-wing-right)"
        d="M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z"
      />
      <path
        fill="var(--tray-mark-wing-left)"
        d="M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z"
      />
    </svg>
  );
}

export function MonochromeSwitch({
  checked,
  disabled,
  size = 'md',
  label,
  onToggle,
}: {
  checked: boolean;
  disabled?: boolean;
  size?: 'sm' | 'md';
  label: string;
  onToggle: () => void;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      className={`tray-switch tray-switch-${size} ${checked ? 'is-on' : ''}`}
      onClick={(e) => {
        e.stopPropagation();
        if (!disabled) onToggle();
      }}
    >
      <span className="tray-switch-knob" />
    </button>
  );
}

export function HistoryGlyph({ item }: { item: TransferHistoryItem }) {
  if (item.thumbBase64) {
    return (
      <img
        className="tray-hist-thumb"
        src={`data:image/jpeg;base64,${item.thumbBase64}`}
        alt=""
      />
    );
  }
  if (item.kind === 'clipboard') return <Clipboard size={15} />;
  if (item.kind === 'image') return <ImageIcon size={15} />;
  if (/\.(mp4|mkv|mov|webm|avi|m4v|mts|m2ts|mxf)$/i.test(item.filename)) {
    return <Video size={15} />;
  }
  return <FileText size={15} />;
}
