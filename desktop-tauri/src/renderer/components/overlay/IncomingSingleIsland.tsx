import {
  Check,
  Clipboard,
  Copy,
  ExternalLink,
  FileText,
  FolderOpen,
  GripHorizontal,
  Image as ImageIcon,
  X,
} from 'lucide-react';
import type { CSSProperties, DragEvent, PointerEvent, RefObject } from 'react';
import { extractSingleHandoffUrl, type IncomingCapsuleState } from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';
import { SquircleProgressRing } from './OverlayPrimitives';
import { thumbSrcFromBase64 } from './islandCanvasRenderer';
import type { ReceivePhase, SwallowPhase } from './overlayConstants';

export interface IncomingSingleIslandProps {
  incoming: IncomingCapsuleState;
  capsuleRef: RefObject<HTMLDivElement | null>;
  incPhase: ReceivePhase;
  swallowPhase: SwallowPhase;
  incCardStyle: CSSProperties;
  incCardPhaseClass: string;
  copiedId: string | null;
  incomingClosing?: boolean;
  incomingAutoDismissMs?: number;
  cursorOverCard?: boolean;
  incDragActive: boolean;
  onReportInteractiveRects: () => void;
  onIncPointerDown: (e: PointerEvent<HTMLDivElement>) => void;
  onIncPointerMove: (e: PointerEvent<HTMLDivElement>) => void;
  onIncPointerUp: () => void;
  onPointerDragOutDown: (e: PointerEvent) => void;
  onStartDragOut: (e: DragEvent) => void;
  onCopyIncoming: () => void;
  runButtonOnce: (key: string, fn: () => void) => void;
  triggerIncomingWarpDismiss: () => void;
}

export function IncomingSingleIsland({
  incoming,
  capsuleRef,
  incPhase,
  swallowPhase,
  incCardStyle,
  incCardPhaseClass,
  copiedId,
  incomingClosing,
  incomingAutoDismissMs,
  cursorOverCard,
  incDragActive,
  onReportInteractiveRects,
  onIncPointerDown,
  onIncPointerMove,
  onIncPointerUp,
  onPointerDragOutDown,
  onStartDragOut,
  onCopyIncoming,
  runButtonOnce,
  triggerIncomingWarpDismiss,
}: IncomingSingleIslandProps) {
  return (
    <div
      className={`hmos-incoming-clip-stage ${
        incPhase === 'settled' && swallowPhase === 'idle' ? 'is-settled' : ''
      }`}
    >
      <div
        key={incoming.transferId}
        ref={capsuleRef}
        style={incCardStyle}
        className={`hmos-incoming-card island-capsule island-single-capsule celestial-island ${incCardPhaseClass}`}
        onTransitionEnd={onReportInteractiveRects}
        onPointerDown={onIncPointerDown}
        onPointerMove={onIncPointerMove}
        onPointerUp={onIncPointerUp}
        onPointerCancel={onIncPointerUp}
      >
        {/* Stage 3a luminous compact birth-core preview + celestial sheen */}
        <div className="hmos-emerge-sheen" aria-hidden="true" />
        <div className="hmos-emerge-core" aria-hidden="true">
          {incoming.thumbBase64 ? (
            <img
              src={thumbSrcFromBase64(incoming.thumbBase64)}
              alt=""
              className="hmos-emerge-core-thumb"
            />
          ) : incoming.kind === 'clipboard' ? (
            <Clipboard size={22} />
          ) : incoming.kind === 'image' ? (
            <ImageIcon size={22} />
          ) : (
            <FileText size={22} />
          )}
        </div>

        <div className="hmos-incoming-thumb-wrap island-thumb-ring-wrap">
          {incoming.status === 'receiving' && <SquircleProgressRing pct={incoming.pct} />}
          <div
            className={`island-squircle-thumb ${incoming.savedPath ? 'is-draggable' : ''}`}
            draggable={Boolean(incoming.savedPath && incoming.status === 'complete')}
            onMouseDown={(e) => e.stopPropagation()}
            onPointerDown={
              incoming.savedPath && incoming.status === 'complete'
                ? onPointerDragOutDown
                : (e) => e.stopPropagation()
            }
            onDragStart={onStartDragOut}
            title={incoming.savedPath ? 'Drag directly into another app' : incoming.filename}
          >
            {incoming.thumbBase64 ? (
              <img
                src={thumbSrcFromBase64(incoming.thumbBase64)}
                alt={incoming.filename}
                className="hmos-incoming-thumb"
              />
            ) : incoming.kind === 'clipboard' ? (
              <Clipboard size={17} strokeWidth={1.8} />
            ) : incoming.kind === 'image' ? (
              <ImageIcon size={17} strokeWidth={1.8} />
            ) : (
              <FileText size={17} strokeWidth={1.8} />
            )}
          </div>
        </div>

        {(() => {
          const handoffUrl =
            incoming.kind === 'clipboard'
              ? extractSingleHandoffUrl(incoming.fullText || incoming.textPreview || '')
              : null;
          const handoffHost = handoffUrl
            ? (() => {
                try {
                  return new URL(handoffUrl).hostname.replace(/^www\./, '');
                } catch {
                  return null;
                }
              })()
            : null;
          return (
            <>
              <div className="hmos-incoming-copy island-copy">
                <div className="island-title" title={handoffUrl || incoming.filename}>
                  {handoffHost
                    ? handoffHost
                    : incoming.kind === 'clipboard' && incoming.textPreview
                      ? incoming.textPreview
                      : incoming.filename}
                </div>
                <div
                  className={`island-meta ${
                    incoming.status === 'error'
                      ? 'is-error'
                      : copiedId === incoming.transferId
                        ? 'is-copied'
                        : ''
                  }`}
                >
                  {incoming.status === 'receiving'
                    ? `Receiving · ${incoming.pct}%`
                    : incoming.status === 'error'
                      ? incoming.error || 'Transfer failed'
                      : copiedId === incoming.transferId
                        ? 'Copied · Ctrl+V'
                        : handoffUrl
                          ? 'Link ready · Ctrl+V'
                          : incoming.kind === 'clipboard'
                            ? 'Copied · Ctrl+V'
                            : formatBytes(incoming.sizeBytes)}
                </div>
              </div>
            </>
          );
        })()}

        <div className="hmos-incoming-actions island-inline-actions">
          {incoming.status === 'complete' ? (
            <>
              {(() => {
                const handoffUrl =
                  incoming.kind === 'clipboard'
                    ? extractSingleHandoffUrl(incoming.fullText || incoming.textPreview || '')
                    : null;
                if (handoffUrl) {
                  return (
                    <button
                      type="button"
                      className="island-pearl-btn"
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={(e) => {
                        e.stopPropagation();
                        if (e.button !== 0) return;
                        runButtonOnce(`openlink:${incoming.transferId}`, () => {
                          void window.vela.openExternalUrl(handoffUrl);
                          triggerIncomingWarpDismiss();
                        });
                      }}
                      onClick={(e) => {
                        e.stopPropagation();
                        runButtonOnce(`openlink:${incoming.transferId}`, () => {
                          void window.vela.openExternalUrl(handoffUrl);
                          triggerIncomingWarpDismiss();
                        });
                      }}
                    >
                      <ExternalLink size={12} />
                      <span>Open Link</span>
                    </button>
                  );
                }
                if (!incoming.savedPath) return null;
                const targetPath = incoming.savedPath;
                return (
                  <button
                    type="button"
                    className="island-pearl-btn"
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(`open:${incoming.transferId}`, () => {
                        void window.vela.openPath(targetPath);
                        triggerIncomingWarpDismiss();
                      });
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(`open:${incoming.transferId}`, () => {
                        void window.vela.openPath(targetPath);
                        triggerIncomingWarpDismiss();
                      });
                    }}
                  >
                    <span>Open</span>
                  </button>
                );
              })()}

              <button
                type="button"
                className={`island-circle-btn ${copiedId === incoming.transferId ? 'is-copied' : ''}`}
                title={
                  copiedId === incoming.transferId
                    ? 'Copied'
                    : incoming.kind === 'clipboard'
                      ? 'Copy Text'
                      : 'Copy File'
                }
                onMouseDown={(e) => e.stopPropagation()}
                onPointerDown={(e) => {
                  e.stopPropagation();
                  if (e.button !== 0) return;
                  runButtonOnce(`copy:${incoming.transferId}`, onCopyIncoming);
                }}
                onClick={(e) => {
                  e.stopPropagation();
                  runButtonOnce(`copy:${incoming.transferId}`, onCopyIncoming);
                }}
              >
                {copiedId === incoming.transferId ? (
                  <Check size={14} strokeWidth={2.5} />
                ) : (
                  <Copy size={13} />
                )}
              </button>

              {incoming.savedPath && (
                <button
                  type="button"
                  className="island-circle-btn"
                  title="Show in Folder"
                  onMouseDown={(e) => e.stopPropagation()}
                  onPointerDown={(e) => {
                    e.stopPropagation();
                    if (e.button !== 0 || !incoming.savedPath) return;
                    const targetPath = incoming.savedPath;
                    runButtonOnce(`reveal:${incoming.transferId}`, () => {
                      void window.vela.revealInFolder(targetPath);
                      triggerIncomingWarpDismiss();
                    });
                  }}
                  onClick={(e) => {
                    e.stopPropagation();
                    if (!incoming.savedPath) return;
                    const targetPath = incoming.savedPath;
                    runButtonOnce(`reveal:${incoming.transferId}`, () => {
                      void window.vela.revealInFolder(targetPath);
                      triggerIncomingWarpDismiss();
                    });
                  }}
                >
                  <FolderOpen size={13} />
                </button>
              )}

              {incoming.savedPath && (
                <div
                  className="island-circle-btn is-draggable"
                  draggable
                  onMouseDown={(e) => e.stopPropagation()}
                  onPointerDown={onPointerDragOutDown}
                  onDragStart={onStartDragOut}
                  title="Drag into any app"
                >
                  <GripHorizontal size={13} />
                </div>
              )}
            </>
          ) : (
            <button
              type="button"
              className="island-circle-btn"
              title={incoming.status === 'receiving' ? 'Cancel transfer' : 'Dismiss'}
              onMouseDown={(e) => e.stopPropagation()}
              onPointerDown={(e) => {
                e.stopPropagation();
                if (e.button !== 0) return;
                runButtonOnce(`cancel-inc:${incoming.transferId}`, () => {
                  if (incoming.status === 'receiving') {
                    void window.vela.cancelIncomingSingle(incoming.transferId);
                  } else {
                    triggerIncomingWarpDismiss();
                  }
                });
              }}
              onClick={(e) => {
                e.stopPropagation();
                runButtonOnce(`cancel-inc:${incoming.transferId}`, () => {
                  if (incoming.status === 'receiving') {
                    void window.vela.cancelIncomingSingle(incoming.transferId);
                  } else {
                    triggerIncomingWarpDismiss();
                  }
                });
              }}
            >
              <X size={13} />
            </button>
          )}
        </div>

        {incoming.status === 'receiving' && (
          <div className="island-filament-track" aria-hidden="true">
            <div
              className="island-filament-fill"
              style={{ width: `${Math.max(4, incoming.pct)}%` }}
            />
          </div>
        )}

        {/* Authoritative auto-hide 2px starlight filament (pauses via main-process cursorOverCard) */}
        {(incoming.status === 'complete' || incoming.status === 'error') && !incomingClosing && (
          <div
            key={`bar-${incoming.transferId}-${incoming.status}`}
            className="hmos-autohide-line"
            style={{
              animationDuration: `${incomingAutoDismissMs || 4000}ms`,
              animationPlayState:
                cursorOverCard || incDragActive || incPhase !== 'settled'
                  ? 'paused'
                  : 'running',
            }}
          />
        )}
      </div>
    </div>
  );
}
