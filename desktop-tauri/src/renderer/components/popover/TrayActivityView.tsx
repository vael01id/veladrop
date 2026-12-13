import { ArrowLeft, Check, Copy, Folder } from 'lucide-react';
import type { TransferHistoryItem } from '../../../shared/ipc';
import { formatBytes, formatRelativeTime } from '../../utils/format';
import { HistoryGlyph, VelaMark } from './PopoverPrimitives';
import { isTimestampToday } from './popoverUtils';

export interface TrayActivityViewProps {
  history: TransferHistoryItem[];
  copiedId: string | null;
  versionLabel: string;
  handleBack: () => void;
  onCopyHistory: (item: TransferHistoryItem) => void;
}

export function TrayActivityView({
  history,
  copiedId,
  versionLabel,
  handleBack,
  onCopyHistory,
}: TrayActivityViewProps) {
  const recent = history.slice(0, 20);
  const todayItems = recent.filter((item) => isTimestampToday(item.timestamp));
  const earlierItems = recent.filter((item) => !isTimestampToday(item.timestamp));

  const renderGroup = (label: string, items: TransferHistoryItem[]) => {
    if (items.length === 0) return null;
    return (
      <section className="tray-section">
        <div className="tray-section-title">{label}</div>
        <div className="tray-group-card">
          {items.map((item) => {
            const isCopied = copiedId === item.id;
            const title =
              item.kind === 'clipboard' && item.textPreview ? item.textPreview : item.filename;
            return (
              <div key={item.id} className="tray-hist-row">
                <div className="tray-hist-glyph">
                  <HistoryGlyph item={item} />
                </div>
                <div className="tray-hist-copy">
                  <div className="tray-hist-title" title={title}>
                    {title}
                  </div>
                  <div className={`tray-hist-meta ${isCopied ? 'is-copied' : ''}`}>
                    {isCopied
                      ? 'Copied · Ctrl+V'
                      : `${item.peerName} · ${formatBytes(item.sizeBytes)} · ${formatRelativeTime(item.timestamp)}`}
                  </div>
                </div>
                <div className="tray-hist-actions">
                  {item.savedPath && (
                    <button
                      type="button"
                      className="tray-pill-btn"
                      onClick={() => void window.vela.openPath(item.savedPath!)}
                    >
                      Open
                    </button>
                  )}
                  {(item.savedPath || item.textPreview) && (
                    <button
                      type="button"
                      className={`tray-icon-btn tray-icon-xs ${isCopied ? 'is-copied' : ''}`}
                      title="Copy"
                      onClick={() => void onCopyHistory(item)}
                    >
                      {isCopied ? <Check size={12} /> : <Copy size={12} />}
                    </button>
                  )}
                  {item.savedPath && (
                    <button
                      type="button"
                      className="tray-icon-btn tray-icon-xs"
                      title="Show in Folder"
                      onClick={() => void window.vela.revealInFolder(item.savedPath!)}
                    >
                      <Folder size={12} />
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </section>
    );
  };

  return (
    <>
      <header className="tray-header tray-sub-header">
        <button type="button" className="tray-back-btn" onClick={handleBack}>
          <ArrowLeft size={15} strokeWidth={1.85} />
          <span>Activity</span>
        </button>
        <button type="button" className="tray-esc-btn" onClick={handleBack}>
          <kbd>Esc</kbd>
        </button>
      </header>

      <main className="tray-body">
        {recent.length === 0 ? (
          <div className="tray-empty-card">No recent transfers yet.</div>
        ) : (
          <>
            {renderGroup('Today', todayItems)}
            {renderGroup('Earlier', earlierItems)}
          </>
        )}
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
