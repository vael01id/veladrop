import { Bell, Check, Copy, CornerUpLeft, Send, X } from 'lucide-react';
import { type FormEvent, type RefObject, useEffect, useState } from 'react';
import type { MirroredNotification } from '../../../shared/ipc';

export interface MirroredNotificationCardsProps {
  notifications: MirroredNotification[];
  stackRef: RefObject<HTMLDivElement | null>;
  onReportInteractiveRects: () => void;
}

export function MirroredNotificationCards({
  notifications,
  stackRef,
  onReportInteractiveRects,
}: MirroredNotificationCardsProps) {
  const [replyOpenKey, setReplyOpenKey] = useState<string | null>(null);
  const [replyDraft, setReplyDraft] = useState('');
  const [replyBusyKey, setReplyBusyKey] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [replyError, setReplyError] = useState<string | null>(null);

  const visible = notifications.slice(0, 2);

  useEffect(() => {
    onReportInteractiveRects();
  }, [visible.length, replyOpenKey, onReportInteractiveRects]);

  if (visible.length === 0) return null;

  const handleCopyOtp = async (item: MirroredNotification) => {
    if (!item.otpCode) return;
    setCopiedId(item.id);
    await window.vela.copyNotificationOtp(item.fromId, item.key, item.otpCode);
  };

  const handleDismiss = async (item: MirroredNotification) => {
    if (replyOpenKey === item.id) {
      setReplyOpenKey(null);
      setReplyDraft('');
      setReplyError(null);
    }
    await window.vela.dismissNotification(item.fromId, item.key);
  };

  const handleSubmitReply = async (e: FormEvent, item: MirroredNotification) => {
    e.preventDefault();
    const cleaned = replyDraft.trim();
    if (!cleaned || replyBusyKey === item.id) return;
    setReplyBusyKey(item.id);
    setReplyError(null);
    const res = await window.vela.replyNotification(item.fromId, item.key, cleaned);
    setReplyBusyKey(null);
    if (res.ok) {
      setReplyOpenKey(null);
      setReplyDraft('');
    } else {
      setReplyError(res.error || 'Reply failed');
    }
  };

  return (
    <div
      ref={stackRef}
      className="vela-notif-stack"
      onAnimationEnd={onReportInteractiveRects}
    >
      {visible.map((item) => {
        const isReplying = replyOpenKey === item.id;
        const isBusy = replyBusyKey === item.id;
        return (
          <div key={item.id} className="vela-notif-card celestial-island">
            <div className="vela-notif-head">
              <div className="vela-notif-meta">
                <Bell size={12} />
                <span className="vela-notif-app">{item.appName}</span>
                <span className="vela-notif-sep">·</span>
                <span className="vela-notif-device">{item.fromName}</span>
              </div>
              <button
                type="button"
                className="vela-notif-close"
                title="Dismiss"
                onClick={() => void handleDismiss(item)}
              >
                <X size={12} />
              </button>
            </div>

            {item.title && <div className="vela-notif-title">{item.title}</div>}
            {item.text && <div className="vela-notif-body">{item.text}</div>}

            <div className="vela-notif-actions">
              {item.otpCode && (
                <button
                  type="button"
                  className="island-pearl-btn vela-notif-otp-btn"
                  onClick={() => void handleCopyOtp(item)}
                >
                  {copiedId === item.id ? <Check size={12} /> : <Copy size={12} />}
                  <span className="vela-notif-otp-code">{item.otpCode}</span>
                  <span>{copiedId === item.id ? 'Copied' : 'Copy OTP'}</span>
                </button>
              )}

              {item.canReply && (
                <button
                  type="button"
                  className="island-quiet-btn vela-notif-reply-toggle"
                  onClick={() => {
                    if (isReplying) {
                      setReplyOpenKey(null);
                      setReplyDraft('');
                      setReplyError(null);
                    } else {
                      setReplyOpenKey(item.id);
                      setReplyDraft('');
                      setReplyError(null);
                    }
                  }}
                >
                  <CornerUpLeft size={12} />
                  <span>{isReplying ? 'Cancel' : 'Reply'}</span>
                </button>
              )}
            </div>

            {isReplying && (
              <form
                className="vela-notif-reply-form"
                onSubmit={(e) => void handleSubmitReply(e, item)}
              >
                <input
                  type="text"
                  className="vela-notif-reply-input"
                  placeholder={item.replyHint || 'Type reply...'}
                  value={replyDraft}
                  onChange={(e) => setReplyDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Escape') {
                      setReplyOpenKey(null);
                      setReplyDraft('');
                    }
                  }}
                  autoFocus
                  disabled={isBusy}
                />
                <button
                  type="submit"
                  className="island-pearl-btn vela-notif-send-btn"
                  disabled={isBusy || !replyDraft.trim()}
                  title="Send reply"
                >
                  <Send size={12} />
                </button>
              </form>
            )}
            {isReplying && replyError && (
              <div className="vela-notif-error">{replyError}</div>
            )}
            <div
              className="vela-notif-progress"
              style={{ animationDuration: `${item.ttlMs || (item.otpCode ? 12000 : 6000)}ms` }}
              aria-hidden="true"
            />
          </div>
        );
      })}
    </div>
  );
}
