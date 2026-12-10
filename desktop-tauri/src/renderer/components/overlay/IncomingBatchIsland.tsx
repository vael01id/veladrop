import { Check, FileText, Image as ImageIcon, X } from 'lucide-react';
import type { CSSProperties, PointerEvent, RefObject } from 'react';
import type { IncomingBatchItemState, IncomingBatchState } from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';
import { SquircleProgressRing } from './OverlayPrimitives';
import { thumbSrcFromBase64 } from './islandCanvasRenderer';
import {
  type DragAxis,
  type ReceivePhase,
  SKIP_SWIPE_THRESHOLD_PX,
  type SwallowPhase,
} from './overlayConstants';

export interface FlyingOutCardState {
  item: IncomingBatchItemState;
  humanIndex: number;
  startX: number;
  dir: 1 | -1;
  launched: boolean;
}

export interface IncomingBatchIslandProps {
  incomingBatch: IncomingBatchState;
  batchDeckRef: RefObject<HTMLDivElement | null>;
  incPhase: ReceivePhase;
  swallowPhase: SwallowPhase;
  incDrag: { x: number; y: number; axis: DragAxis; active: boolean };
  demoSwipeX?: number;
  flyingOutCard: FlyingOutCardState | null;
  batchWrapStyle: CSSProperties;
  incCardStyle: CSSProperties;
  incCardPhaseClass: string;
  incomingClosing?: boolean;
  incomingAutoDismissMs?: number;
  cursorOverCard?: boolean;
  onIncPointerDown: (e: PointerEvent<HTMLDivElement>) => void;
  onIncPointerMove: (e: PointerEvent<HTMLDivElement>) => void;
  onIncPointerUp: () => void;
  runButtonOnce: (key: string, fn: () => void) => void;
  triggerIncomingWarpDismiss: () => void;
}

export function IncomingBatchIsland({
  incomingBatch,
  batchDeckRef,
  incPhase,
  swallowPhase,
  incDrag,
  demoSwipeX,
  flyingOutCard,
  batchWrapStyle,
  incCardStyle,
  incCardPhaseClass,
  incomingClosing,
  incomingAutoDismissMs,
  cursorOverCard,
  onIncPointerDown,
  onIncPointerMove,
  onIncPointerUp,
  runButtonOnce,
  triggerIncomingWarpDismiss,
}: IncomingBatchIslandProps) {
  return (
    <div
      className={`hmos-incoming-clip-stage ${
        incPhase === 'settled' && swallowPhase === 'idle' ? 'is-settled' : ''
      }`}
    >
      {incomingBatch.status === 'receiving' ? (
        (() => {
          const queue = incomingBatch.items.filter(
            (it) =>
              (it.status === 'peeling' || it.status === 'receiving' || it.status === 'queued') &&
              it.transferId !== flyingOutCard?.item.transferId
          );
          const activeItem =
            queue[0] ?? incomingBatch.items[incomingBatch.currentIndex] ?? incomingBatch.items[0];
          const secondItem = queue.length >= 2 ? queue[1] : null;
          const remainingFiles = queue.length;
          const isPeeling = activeItem?.status === 'peeling';
          const activeHumanIndex = Math.min(
            incomingBatch.totalFiles,
            Math.max(1, incomingBatch.completedCount + (incomingBatch.skippedCount || 0) + 1)
          );

          // Live interactive deck swipe: ONLY slot 0 moves horizontally; slot 1 & 2 stay anchored at x=0 and advance live!
          const effectiveSwipeX =
            incDrag.active && incDrag.axis === 'x' ? incDrag.x : (demoSwipeX ?? 0);
          const isSwipingHoriz = Math.abs(effectiveSwipeX) > 0.5;
          const swipeProgress = Math.min(1, Math.abs(effectiveSwipeX) / SKIP_SWIPE_THRESHOLD_PX);
          const deckAdvance = isPeeling ? 1 : swipeProgress;

          const slot1Scale = 0.94 + 0.06 * deckAdvance;
          const slot1Y = 4 * (1 - deckAdvance);
          const slot1Opacity = 0.65 + 0.35 * deckAdvance;

          const slot2Scale = 0.88 + 0.06 * deckAdvance;
          const slot2Y = 8 - 4 * deckAdvance;
          const slot2Opacity = 0.40 + 0.25 * deckAdvance;

          const frontTiltDeg = (effectiveSwipeX / 300) * 4;
          const frontOpacity = isSwipingHoriz
            ? Math.max(0.22, 1 - Math.max(0, Math.abs(effectiveSwipeX) - 64) / 220)
            : 1;
          const frontStyle: CSSProperties = isSwipingHoriz
            ? {
                transform: `translate3d(${effectiveSwipeX.toFixed(1)}px, 0, 0) rotate(${frontTiltDeg.toFixed(3)}deg)`,
                opacity: frontOpacity,
                transition: 'none',
              }
            : {};

          return (
            <div
              key={incomingBatch.batchId}
              ref={batchDeckRef}
              style={batchWrapStyle}
              className={`island-batch-wrap ${incCardPhaseClass}`}
              onPointerDown={onIncPointerDown}
              onPointerMove={onIncPointerMove}
              onPointerUp={onIncPointerUp}
              onPointerCancel={onIncPointerUp}
            >
              {/* Slot 2: deepest depth sliver anchored at x=0, advancing 0.88->0.94, 8px->4px, 0.40->0.65 */}
              {remainingFiles >= 3 && (
                <div
                  className="island-depth-sliver is-slot-2"
                  style={{
                    transform: `translate3d(0, ${slot2Y.toFixed(2)}px, 0) scale(${slot2Scale.toFixed(4)})`,
                    opacity: slot2Opacity,
                    transition: isSwipingHoriz ? 'none' : undefined,
                  }}
                  aria-hidden="true"
                />
              )}

              {/* Slot 1: real back card #2 anchored at x=0, advancing LIVE 0.94->1.0, 4px->0px, 0.65->1.0 */}
              {secondItem && (
                <div
                  className="island-depth-card celestial-island"
                  style={{
                    transform: `translate3d(0, ${slot1Y.toFixed(2)}px, 0) scale(${slot1Scale.toFixed(4)})`,
                    opacity: slot1Opacity,
                    transition: isSwipingHoriz ? 'none' : undefined,
                  }}
                  aria-hidden="true"
                >
                  <div className="island-thumb-ring-wrap">
                    <SquircleProgressRing pct={secondItem.pct || 4} />
                    <div className="island-squircle-thumb">
                      {secondItem.thumbBase64 ? (
                        <img
                          src={thumbSrcFromBase64(secondItem.thumbBase64)}
                          alt=""
                          className="hmos-incoming-thumb"
                        />
                      ) : secondItem.kind === 'image' ? (
                        <ImageIcon size={17} strokeWidth={1.8} />
                      ) : (
                        <FileText size={17} strokeWidth={1.8} />
                      )}
                    </div>
                  </div>
                  <div className="island-copy">
                    <div className="island-title">{secondItem.filename}</div>
                    <div className="island-meta">
                      {Math.min(incomingBatch.totalFiles, activeHumanIndex + 1)} /{' '}
                      {incomingBatch.totalFiles} · Up next
                    </div>
                  </div>
                  <div className="island-right-actions">
                    <span className="island-circle-btn is-skip">
                      <X size={12} />
                    </span>
                    {remainingFiles > 2 && (
                      <span className="island-stop-btn">
                        <span>Stop</span>
                      </span>
                    )}
                  </div>
                </div>
              )}

              {/* Slot 0: active front sculpted capsule (ONLY slot 0 moves horizontally & tilts) */}
              <div
                key={activeItem?.transferId || incomingBatch.batchId}
                style={frontStyle}
                className={`island-capsule celestial-island ${isPeeling ? 'is-peeling' : ''} ${isSwipingHoriz ? 'is-swiping-front' : ''}`}
              >
                <div className="island-thumb-ring-wrap">
                  <SquircleProgressRing pct={isPeeling ? 100 : activeItem?.pct ?? incomingBatch.pct} />
                  <div className="island-squircle-thumb">
                    {isPeeling ? (
                      <Check size={17} strokeWidth={2.5} className="island-peel-check-glyph" />
                    ) : activeItem?.thumbBase64 ? (
                      <img
                        src={thumbSrcFromBase64(activeItem.thumbBase64)}
                        alt={activeItem.filename}
                        className="hmos-incoming-thumb"
                      />
                    ) : activeItem?.kind === 'image' ? (
                      <ImageIcon size={17} strokeWidth={1.8} />
                    ) : (
                      <FileText size={17} strokeWidth={1.8} />
                    )}
                  </div>
                </div>

                <div className="island-copy">
                  <div className="island-title" title={activeItem?.filename}>
                    {activeItem?.filename || 'Receiving files…'}
                  </div>
                  <div className="island-meta">
                    {activeHumanIndex} / {incomingBatch.totalFiles} · {incomingBatch.pct}%
                    {incomingBatch.speedMBps > 0
                      ? ` · ${incomingBatch.speedMBps.toFixed(1)} MB/s`
                      : ''}
                  </div>
                </div>

                <div className="island-right-actions">
                  <button
                    type="button"
                    className="island-circle-btn is-skip"
                    title={remainingFiles > 1 ? 'Skip this file' : 'Cancel transfer'}
                    onMouseDown={(e) => e.stopPropagation()}
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      if (e.button !== 0) return;
                      runButtonOnce(
                        `batch-skip:${incomingBatch.batchId}:${activeItem?.transferId || 'all'}`,
                        () => {
                          if (remainingFiles > 1 && activeItem) {
                            void window.vela.skipIncomingBatchItem(
                              incomingBatch.batchId,
                              activeItem.transferId
                            );
                          } else {
                            void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                          }
                        }
                      );
                    }}
                    onClick={(e) => {
                      e.stopPropagation();
                      runButtonOnce(
                        `batch-skip:${incomingBatch.batchId}:${activeItem?.transferId || 'all'}`,
                        () => {
                          if (remainingFiles > 1 && activeItem) {
                            void window.vela.skipIncomingBatchItem(
                              incomingBatch.batchId,
                              activeItem.transferId
                            );
                          } else {
                            void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                          }
                        }
                      );
                    }}
                  >
                    <X size={12} />
                  </button>

                  {remainingFiles > 1 && (
                    <button
                      type="button"
                      className="island-stop-btn"
                      title="Stop entire batch"
                      onMouseDown={(e) => e.stopPropagation()}
                      onPointerDown={(e) => {
                        e.stopPropagation();
                        if (e.button !== 0) return;
                        runButtonOnce(`batch-stop:${incomingBatch.batchId}`, () => {
                          void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                        });
                      }}
                      onClick={(e) => {
                        e.stopPropagation();
                        runButtonOnce(`batch-stop:${incomingBatch.batchId}`, () => {
                          void window.vela.cancelIncomingBatch(incomingBatch.batchId);
                        });
                      }}
                    >
                      <span>Stop</span>
                    </button>
                  )}
                </div>

                {/* 2px Recessed Edge-to-Edge Luminous Starlight Filament (Total Batch %) */}
                <div className="island-filament-track" aria-hidden="true">
                  <div
                    className="island-filament-fill"
                    style={{ width: `${Math.max(4, incomingBatch.pct)}%` }}
                  />
                </div>
              </div>

              {/* Detached flyout overlay finishing sideways exit while promoted card #2 sits at scale 1, y=0 */}
              {flyingOutCard && (
                <div
                  className="island-capsule island-capsule-flyout celestial-island"
                  style={{
                    transform: flyingOutCard.launched
                      ? `translate3d(${flyingOutCard.dir * 260}px, 0, 0) rotate(${flyingOutCard.dir * 4.5}deg)`
                      : `translate3d(${flyingOutCard.startX}px, 0, 0) rotate(${((flyingOutCard.startX / 300) * 4).toFixed(3)}deg)`,
                    opacity: flyingOutCard.launched
                      ? 0
                      : Math.max(0.24, 1 - Math.abs(flyingOutCard.startX) / 220),
                  }}
                  aria-hidden="true"
                >
                  <div className="island-thumb-ring-wrap">
                    <SquircleProgressRing pct={flyingOutCard.item.pct} />
                    <div className="island-squircle-thumb">
                      {flyingOutCard.item.thumbBase64 ? (
                        <img
                          src={thumbSrcFromBase64(flyingOutCard.item.thumbBase64)}
                          alt=""
                          className="hmos-incoming-thumb"
                        />
                      ) : flyingOutCard.item.kind === 'image' ? (
                        <ImageIcon size={17} strokeWidth={1.8} />
                      ) : (
                        <FileText size={17} strokeWidth={1.8} />
                      )}
                    </div>
                  </div>
                  <div className="island-copy">
                    <div className="island-title">{flyingOutCard.item.filename}</div>
                    <div className="island-meta">
                      {flyingOutCard.humanIndex} / {incomingBatch.totalFiles} · Skipping…
                    </div>
                  </div>
                </div>
              )}
            </div>
          );
        })()
      ) : (
        (() => {
          const previewThumbs = incomingBatch.items
            .filter((it) => Boolean(it.thumbBase64))
            .slice(0, 2);

          return (
            /* Batch Completed Summary Island (~330x62px, Pearl-Glass Open pill, swipe + auto-hide filament) */
            <div
              key={`${incomingBatch.batchId}-summary`}
              ref={batchDeckRef}
              style={incCardStyle}
              className={`hmos-incoming-card island-capsule island-summary-capsule celestial-island ${incCardPhaseClass}`}
              onPointerDown={onIncPointerDown}
              onPointerMove={onIncPointerMove}
              onPointerUp={onIncPointerUp}
              onPointerCancel={onIncPointerUp}
            >
              {previewThumbs.length > 0 ? (
                <div className="island-layered-thumbs" aria-hidden="true">
                  {previewThumbs.length > 1 && (
                    <div className="island-layered-back">
                      <img
                        src={thumbSrcFromBase64(previewThumbs[1].thumbBase64!)}
                        alt=""
                        className="hmos-incoming-thumb"
                      />
                    </div>
                  )}
                  <div className="island-squircle-thumb island-layered-front">
                    <img
                      src={thumbSrcFromBase64(previewThumbs[0].thumbBase64!)}
                      alt=""
                      className="hmos-incoming-thumb"
                    />
                  </div>
                </div>
              ) : (
                <div className="island-squircle-thumb island-pearl-check-tile">
                  <Check size={17} strokeWidth={2.4} />
                </div>
              )}

              <div className="island-copy">
                <div className="island-title">
                  {incomingBatch.status === 'cancelled'
                    ? `${incomingBatch.completedCount} saved · cancelled`
                    : `${incomingBatch.completedCount} files saved`}
                </div>
                <div className="island-meta">
                  {incomingBatch.fromName} · {formatBytes(incomingBatch.receivedBytes)}
                </div>
              </div>

              <button
                type="button"
                className="island-pearl-btn"
                onMouseDown={(e) => e.stopPropagation()}
                onPointerDown={(e) => {
                  e.stopPropagation();
                  if (e.button !== 0) return;
                  runButtonOnce(`batch-open:${incomingBatch.batchId}`, () => {
                    void window.vela.openPath(incomingBatch.saveDir);
                    triggerIncomingWarpDismiss();
                  });
                }}
                onClick={(e) => {
                  e.stopPropagation();
                  runButtonOnce(`batch-open:${incomingBatch.batchId}`, () => {
                    void window.vela.openPath(incomingBatch.saveDir);
                    triggerIncomingWarpDismiss();
                  });
                }}
              >
                <span>Open</span>
              </button>

              {!incomingClosing && (
                <div
                  key={`batch-bar-${incomingBatch.batchId}-${incomingBatch.status}`}
                  className="hmos-autohide-line"
                  style={{
                    animationDuration: `${incomingAutoDismissMs || 4500}ms`,
                    animationPlayState:
                      cursorOverCard || incDrag.active || incPhase !== 'settled'
                        ? 'paused'
                        : 'running',
                  }}
                />
              )}
            </div>
          );
        })()
      )}
    </div>
  );
}
