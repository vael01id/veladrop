import { Check, X } from 'lucide-react';
import type { MutableRefObject, RefObject } from 'react';
import type { OutgoingBatchState, OutgoingTransferState } from '../../../shared/ipc';
import { MINIMIZE_SWIPE_UP_PX, type OutSwallowPhase } from './overlayConstants';

export interface OutgoingIslandProps {
  outgoingBatch: OutgoingBatchState | null;
  outgoing: OutgoingTransferState | null;
  overlayMode: 'idle' | 'portal' | 'capsule';
  isOutgoingMinimized: boolean;
  hasIncomingOverlay: boolean;
  outSwallowPhase: OutSwallowPhase;
  dismissedOutBatchId: string | null;
  dismissedOutId: string | null;
  outgoingBatchRef: RefObject<HTMLDivElement | null>;
  outgoingRef: RefObject<HTMLDivElement | null>;
  outBatchPointerStart: MutableRefObject<{ x: number; y: number } | null>;
  outPointerStart: MutableRefObject<{ x: number; y: number } | null>;
  outBatchDrag: { x: number; y: number; active: boolean };
  outDrag: { x: number; y: number; active: boolean };
  setOutBatchDrag: (drag: { x: number; y: number; active: boolean }) => void;
  setOutDrag: (drag: { x: number; y: number; active: boolean }) => void;
  setOutgoingMinimized: (minimized: boolean) => void;
  triggerOutgoingBatchSwallowDismiss: (batchId: string) => void;
  triggerOutgoingSmoothDismiss: (transferId: string) => void;
  runButtonOnce: (key: string, fn: () => void) => void;
}

export function OutgoingIsland({
  outgoingBatch,
  outgoing,
  overlayMode,
  isOutgoingMinimized,
  hasIncomingOverlay,
  outSwallowPhase,
  dismissedOutBatchId,
  dismissedOutId,
  outgoingBatchRef,
  outgoingRef,
  outBatchPointerStart,
  outPointerStart,
  outBatchDrag,
  outDrag,
  setOutBatchDrag,
  setOutDrag,
  setOutgoingMinimized,
  triggerOutgoingBatchSwallowDismiss,
  triggerOutgoingSmoothDismiss,
  runButtonOnce,
}: OutgoingIslandProps) {
  return (
    <>
      {/* v11 OUTGOING DYNAMIC ISLAND (CALM 3-BEAT COMPLETION PORTAL SWALLOW + 2-WAY SKIP/STOP) */}
      {outgoingBatch &&
        !isOutgoingMinimized &&
        !hasIncomingOverlay &&
        dismissedOutBatchId !== outgoingBatch.batchId &&
        (() => {
          const remainingOut = Math.max(
            0,
            outgoingBatch.totalFiles -
              outgoingBatch.completedCount -
              (outgoingBatch.skippedCount || 0)
          );
          const showMultiCancel = outgoingBatch.status === 'sending' && remainingOut > 1;
          const isOutBelowPortal =
            overlayMode === 'portal' ||
            outgoingBatch.status !== 'sending' ||
            outSwallowPhase !== 'idle';
          const isOutGenieHidden =
            outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse';
          return (
            <div
              ref={outgoingBatchRef}
              className={`island-outgoing-pill celestial-island ${
                isOutBelowPortal ? 'is-below-portal' : ''
              } ${showMultiCancel ? 'has-stop' : ''} ${isOutGenieHidden ? 'is-genie-proxy' : ''}`}
              style={
                !isOutGenieHidden && outBatchDrag.active
                  ? {
                      transform: `translate(${outBatchDrag.x}px, ${outBatchDrag.y}px)`,
                      opacity: Math.max(0.4, 1 - Math.abs(outBatchDrag.x) / 200),
                      transition: 'none',
                    }
                  : undefined
              }
              onPointerDown={(e) => {
                if ((e.target as HTMLElement).closest('button')) return;
                outBatchPointerStart.current = { x: e.clientX, y: e.clientY };
                e.currentTarget.setPointerCapture(e.pointerId);
              }}
              onPointerMove={(e) => {
                if (!outBatchPointerStart.current) return;
                const dx = e.clientX - outBatchPointerStart.current.x;
                const dy = e.clientY - outBatchPointerStart.current.y;
                if (Math.abs(dx) > 5 || Math.abs(dy) > 5) {
                  setOutBatchDrag({ x: dx, y: Math.min(16, dy), active: true });
                }
              }}
              onPointerUp={() => {
                if (!outBatchPointerStart.current) return;
                outBatchPointerStart.current = null;
                if (outgoingBatch.status === 'sending') {
                  if (
                    outBatchDrag.active &&
                    outBatchDrag.y < -MINIMIZE_SWIPE_UP_PX &&
                    Math.abs(outBatchDrag.y) >= Math.abs(outBatchDrag.x)
                  ) {
                    setOutBatchDrag({ x: 0, y: 0, active: false });
                    setOutgoingMinimized(true);
                  } else if (outBatchDrag.active && Math.abs(outBatchDrag.x) > 84) {
                    triggerOutgoingBatchSwallowDismiss(outgoingBatch.batchId);
                  } else {
                    setOutBatchDrag({ x: 0, y: 0, active: false });
                  }
                } else if (outBatchDrag.active && (outBatchDrag.y < -36 || Math.abs(outBatchDrag.x) > 84)) {
                  triggerOutgoingBatchSwallowDismiss(outgoingBatch.batchId);
                } else {
                  setOutBatchDrag({ x: 0, y: 0, active: false });
                }
              }}
              onPointerCancel={() => {
                outBatchPointerStart.current = null;
                setOutBatchDrag({ x: 0, y: 0, active: false });
              }}
            >
              {outgoingBatch.status === 'complete' ? (
                <span className="island-sent-check" aria-hidden="true">
                  <Check size={12} strokeWidth={2.6} />
                </span>
              ) : (
                <span
                  className={`island-pulse-orb ${
                    outgoingBatch.status === 'sending' ? 'is-pulsing' : 'is-settled'
                  }`}
                  aria-hidden="true"
                />
              )}

              <div className="island-copy">
                <div className="island-outgoing-title">
                  {outgoingBatch.status === 'complete'
                    ? `Sent ${outgoingBatch.totalFiles > 1 ? `${outgoingBatch.completedCount} files` : 'file'}`
                    : outgoingBatch.status === 'cancelled'
                      ? 'Cancelled'
                      : outgoingBatch.status === 'error'
                        ? outgoingBatch.error || 'Transfer failed'
                        : outgoingBatch.totalFiles > 1
                          ? `Sending ${Math.min(outgoingBatch.totalFiles, outgoingBatch.currentIndex + 1)} / ${outgoingBatch.totalFiles} · ${outgoingBatch.pct}%`
                          : `Sending · ${outgoingBatch.pct}%`}
                </div>
                <div className="island-outgoing-meta" title={outgoingBatch.currentFilename}>
                  <span className="island-outgoing-file">{outgoingBatch.currentFilename}</span>
                  {outgoingBatch.speedMBps > 0 && outgoingBatch.status === 'sending' && (
                    <span className="island-outgoing-speed">
                      · {outgoingBatch.speedMBps.toFixed(1)} MB/s
                    </span>
                  )}
                </div>
              </div>

              {outgoingBatch.status === 'sending' && (
                <div className="island-right-actions">
                  <button
                    type="button"
                    className="island-circle-btn is-skip"
                    title={showMultiCancel ? 'Skip this file' : 'Cancel transfer'}
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(
                        `out-skip:${outgoingBatch.batchId}:${outgoingBatch.activeItemTransferId || 'all'}`,
                        () => {
                          if (showMultiCancel) {
                            void window.vela.skipOutgoingBatchItem(
                              outgoingBatch.batchId,
                              outgoingBatch.activeItemTransferId
                            );
                          } else {
                            void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                          }
                        }
                      );
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(
                        `out-skip:${outgoingBatch.batchId}:${outgoingBatch.activeItemTransferId || 'all'}`,
                        () => {
                          if (showMultiCancel) {
                            void window.vela.skipOutgoingBatchItem(
                              outgoingBatch.batchId,
                              outgoingBatch.activeItemTransferId
                            );
                          } else {
                            void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                          }
                        }
                      );
                    }}
                  >
                    <X size={12} />
                  </button>

                  {showMultiCancel && (
                    <button
                      type="button"
                      className="island-stop-btn"
                      title="Stop entire batch"
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={(e) => {
                        e.stopPropagation();
                        if (e.button !== 0) return;
                        runButtonOnce(`out-stop:${outgoingBatch.batchId}`, () => {
                          void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                        });
                      }}
                      onClick={(e) => {
                        e.stopPropagation();
                        runButtonOnce(`out-stop:${outgoingBatch.batchId}`, () => {
                          void window.vela.cancelOutgoingBatch(outgoingBatch.batchId);
                        });
                      }}
                    >
                      <span>Stop</span>
                    </button>
                  )}
                </div>
              )}

              {/* 2px Recessed Starlight Filament */}
              <div className="island-filament-track" aria-hidden="true">
                <div
                  className="island-filament-fill"
                  style={{
                    width: `${
                      outgoingBatch.status === 'complete'
                        ? 100
                        : outgoingBatch.status === 'cancelled' || outgoingBatch.status === 'error'
                          ? 0
                          : Math.max(4, outgoingBatch.pct)
                    }%`,
                  }}
                />
              </div>
            </div>
          );
        })()}

      {/* COMPACT OUTGOING PROGRESS PILL (SINGLE SMALL FILE / CLIPBOARD) */}
      {outgoing &&
        !isOutgoingMinimized &&
        !outgoingBatch &&
        overlayMode === 'idle' &&
        !hasIncomingOverlay &&
        dismissedOutId !== outgoing.transferId &&
        (() => {
          const isSingleOutBelowPortal =
            outgoing.status !== 'sending' || outSwallowPhase !== 'idle';
          const isSingleOutGenieHidden =
            outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse';
          return (
            <div
              ref={outgoingRef}
              className={`hmos-outgoing-pill celestial-island ${
                isSingleOutBelowPortal ? 'is-below-portal' : ''
              } ${isSingleOutGenieHidden ? 'is-genie-proxy' : ''}`}
              style={
                !isSingleOutGenieHidden && outDrag.active
                  ? {
                      transform: `translate(${outDrag.x}px, ${outDrag.y}px)`,
                      opacity: Math.max(0.35, 1 - Math.abs(outDrag.x) / 180),
                      transition: 'none',
                    }
                  : undefined
              }
              onPointerDown={(e) => {
                if ((e.target as HTMLElement).closest('button')) return;
                outPointerStart.current = { x: e.clientX, y: e.clientY };
                e.currentTarget.setPointerCapture(e.pointerId);
              }}
              onPointerMove={(e) => {
                if (!outPointerStart.current) return;
                const dx = e.clientX - outPointerStart.current.x;
                const dy = e.clientY - outPointerStart.current.y;
                if (Math.abs(dx) > 5 || Math.abs(dy) > 5) {
                  setOutDrag({ x: dx, y: Math.min(18, dy), active: true });
                }
              }}
              onPointerUp={() => {
                if (!outPointerStart.current) return;
                outPointerStart.current = null;
                if (outgoing.status === 'sending') {
                  if (
                    outDrag.active &&
                    outDrag.y < -MINIMIZE_SWIPE_UP_PX &&
                    Math.abs(outDrag.y) >= Math.abs(outDrag.x)
                  ) {
                    setOutDrag({ x: 0, y: 0, active: false });
                    setOutgoingMinimized(true);
                  } else if (outDrag.active && Math.abs(outDrag.x) > 84) {
                    triggerOutgoingSmoothDismiss(outgoing.transferId);
                  } else {
                    setOutDrag({ x: 0, y: 0, active: false });
                  }
                } else if (outDrag.active && (outDrag.y < -36 || Math.abs(outDrag.x) > 84)) {
                  triggerOutgoingSmoothDismiss(outgoing.transferId);
                } else {
                  setOutDrag({ x: 0, y: 0, active: false });
                }
              }}
            >
              {outgoing.status === 'complete' ? (
                <span className="island-sent-check" aria-hidden="true">
                  <Check size={12} strokeWidth={2.6} />
                </span>
              ) : (
                <span className="island-pulse-orb is-settled" />
              )}
              <span className="hmos-outgoing-text">
                {outgoing.status === 'complete'
                  ? `Sent ${outgoing.filename}`
                  : outgoing.status === 'cancelled'
                    ? 'Cancelled'
                    : outgoing.status === 'error'
                      ? outgoing.error || 'Transfer failed'
                      : `Sending ${outgoing.filename} · ${outgoing.pct}%`}
              </span>
              {(outgoing.status === 'sending' || outgoing.status === 'complete') && (
                <button
                  type="button"
                  className="island-circle-btn is-sm"
                  title={outgoing.status === 'sending' ? 'Cancel transfer' : 'Dismiss'}
                  onMouseDown={(e) => e.stopPropagation()}
                  onPointerDown={(e) => {
                    e.stopPropagation();
                    if (e.button !== 0) return;
                    runButtonOnce(`out-dismiss:${outgoing.transferId}`, () => {
                      triggerOutgoingSmoothDismiss(outgoing.transferId);
                    });
                  }}
                  onClick={() =>
                    runButtonOnce(`out-dismiss:${outgoing.transferId}`, () => {
                      triggerOutgoingSmoothDismiss(outgoing.transferId);
                    })
                  }
                >
                  <X size={11} />
                </button>
              )}
            </div>
          );
        })()}
    </>
  );
}
