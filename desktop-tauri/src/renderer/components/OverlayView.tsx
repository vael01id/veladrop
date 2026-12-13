import { Clipboard } from 'lucide-react';
import {
  type CSSProperties,
  type DragEvent as ReactDragEvent,
  type PointerEvent as ReactPointerEvent,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import {
  SMALL_OUTGOING_PORTAL_MAX_BYTES,
  type DesktopStateSnapshot,
  type InteractiveRect,
  type NativeDragPreview,
  type OutgoingBatchState,
  type OutgoingTransferState,
} from '../../shared/ipc';
import {
  PortalShaderCanvas,
  type GenieCardPayload,
  type LiveDragCardState,
} from './PortalShaderCanvas';
import { type FlyingOutCardState, IncomingBatchIsland } from './overlay/IncomingBatchIsland';
import { IncomingSingleIsland } from './overlay/IncomingSingleIsland';
import { MirroredNotificationCards } from './overlay/MirroredNotificationCards';
import { OutgoingIsland } from './overlay/OutgoingIsland';
import { CelestialPerimeterPill } from './overlay/OverlayPrimitives';
import { PairApprovalCards } from './overlay/PairApprovalCards';
import { PortalDropZone } from './overlay/PortalDropZone';
import { RemoteDesktopBanner } from './overlay/RemoteDesktopBanner';
import {
  type IslandCanvasSpec,
  buildIncomingIslandCanvas,
  buildIngestCardCanvas,
  extractUpperExt,
  isImageFile,
  preloadThumbBase64,
  renderIslandCardToCanvas,
} from './overlay/islandCanvasRenderer';
import {
  AUTO_MINIMIZE_DELAY_MS,
  DROP_COMMIT_MAX_Y,
  type DragAxis,
  GENIE_DURATION_MS,
  INCOMING_CLOSE_MS,
  INCOMING_COLLAPSE_START_MS,
  INCOMING_LIP_PULSE_MS,
  ISLAND_SETTLED_TOP_PX,
  type IngestStage,
  MINIMIZE_SWIPE_UP_PX,
  OUTGOING_BEAT1_PORTAL_MS,
  OUTGOING_BEAT2_SWALLOW_MS,
  OUTGOING_BEAT3_COLLAPSE_MS,
  OUTGOING_CANCEL_HOLD_MS,
  OUTGOING_ERROR_HOLD_MS,
  OUTGOING_LIP_PULSE_MS,
  OUTGOING_SENT_HOLD_MS,
  type OutSwallowPhase,
  PORTAL_CLOSE_AFTER_INGEST_MS,
  RECEIVE_BIRTH_PULSE_MS,
  RECEIVE_SETTLE_MS,
  RECEIVE_UNFURL_DURATION_MS,
  RECEIVE_UNFURL_START_MS,
  type ReceivePhase,
  SEND_IMPACT_DELAY_MS,
  SKIP_SWIPE_THRESHOLD_PX,
  type SwallowPhase,
} from './overlay/overlayConstants';
import {
  type CelestialSfxKind,
  playCelestialSfx,
  releaseSfxAudio,
} from '../utils/sfxPlayer';

export function OverlayView({ state }: { state: DesktopStateSnapshot }) {
  const [draggingFiles, setDraggingFiles] = useState(false);
  const [inDropZone, setInDropZone] = useState(true);
  const [pointerX, setPointerX] = useState(0.5);
  const [ingestPulse, setIngestPulse] = useState(0);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [genieCard, setGenieCard] = useState<GenieCardPayload | null>(null);
  const [liveDragWake, setLiveDragWake] = useState(0);
  const liveDragCardRef = useRef<LiveDragCardState | null>(null);
  const liveDragCanvasKeyRef = useRef<string | null>(null);
  const liveDragInZoneRef = useRef<boolean>(true);
  const [ingestStage, setIngestStage] = useState<IngestStage>('idle');
  const [shaderKeepAlive, setShaderKeepAlive] = useState(false);
  const [viewport, setViewport] = useState(() => ({
    w: window.innerWidth || 1920,
    h: window.innerHeight || 520,
  }));

  // 4-Beat causal incoming emergence, coupled 560ms Genie swallow & true interactive deck swipe
  const [incPhase, setIncPhase] = useState<ReceivePhase>('idle');
  const [swallowPhase, setSwallowPhase] = useState<SwallowPhase>('idle');
  const [outSwallowPhase, setOutSwallowPhase] = useState<OutSwallowPhase>('idle');
  const [incomingMinimized, setIncomingMinimized] = useState(false);
  const [autoMinResetSeq, setAutoMinResetSeq] = useState(0);
  const [outgoingMinimized, setOutgoingMinimized] = useState(false);
  const outgoingMinimizedRef = useRef(outgoingMinimized);
  outgoingMinimizedRef.current = outgoingMinimized;
  const [outAutoMinResetSeq, setOutAutoMinResetSeq] = useState(0);
  const [reExpandSeq, setReExpandSeq] = useState(0);
  const lastReExpandSeqRef = useRef(0);
  const wasMinimizedRef = useRef(false);
  const perimeterPillRef = useRef<HTMLButtonElement | null>(null);
  const [incDrag, setIncDrag] = useState<{ x: number; y: number; axis: DragAxis; active: boolean }>({
    x: 0,
    y: 0,
    axis: 'none',
    active: false,
  });
  const [flyingOutCard, setFlyingOutCard] = useState<FlyingOutCardState | null>(null);
  const incPointerStart = useRef<{ x: number; y: number } | null>(null);
  const incBeatTimersRef = useRef<number[]>([]);
  const swallowTimersRef = useRef<number[]>([]);
  const outGenieTimersRef = useRef<number[]>([]);
  const outSwallowTokenRef = useRef(0);
  const outSwallowStartedForRef = useRef<string | null>(null);
  const outSwallowGenieIdRef = useRef<number | null>(null);
  const flyoutTimerRef = useRef<number | null>(null);
  const genieSeqRef = useRef(1);
  const receiveTokenRef = useRef(0);
  const stateRef = useRef(state);
  stateRef.current = state;

  // Outgoing pill swipe-to-dismiss & 3-beat completion swallow state
  const [dismissedOutId, setDismissedOutId] = useState<string | null>(null);
  const [dismissedOutBatchId, setDismissedOutBatchId] = useState<string | null>(null);
  const [outDrag, setOutDrag] = useState({ x: 0, y: 0, active: false });
  const [outBatchDrag, setOutBatchDrag] = useState({ x: 0, y: 0, active: false });
  const outPointerStart = useRef<{ x: number; y: number } | null>(null);
  const outBatchPointerStart = useRef<{ x: number; y: number } | null>(null);
  const prevClosingRef = useRef(false);
  const swallowGenieIdRef = useRef<number | null>(null);

  // Celestial SFX transition tracking refs (prevent double-play across re-renders)
  const prevOverlayModeSfxRef = useRef<DesktopStateSnapshot['overlayMode']>('idle');
  const prevIngestStageSfxRef = useRef<IngestStage>('idle');
  const prevOutSwallowPhaseSfxRef = useRef<OutSwallowPhase>('idle');
  const prevSwallowPhaseSfxRef = useRef<SwallowPhase>('idle');
  const prevIncomingKeySfxRef = useRef<string | null>(null);
  const prevApprovalKeySfxRef = useRef<string | null>(null);
  const prevPassiveNoticeIdSfxRef = useRef<string | null>(null);
  const prevTransferStatusSfxRef = useRef<{
    inSingle: string | null;
    inBatch: string | null;
    outSingle: string | null;
    outBatch: string | null;
  }>({
    inSingle: null,
    inBatch: null,
    outSingle: null,
    outBatch: null,
  });

  const triggerSfx = useCallback((kind: CelestialSfxKind) => {
    const latest = stateRef.current;
    const enabled = latest.soundEnabled ?? true;
    if (!enabled) return;
    if (kind === 'clipboard_tick' && !(latest.clipboardSoundEnabled ?? false)) {
      return;
    }
    playCelestialSfx(kind, {
      enabled,
      volume: latest.soundVolume ?? 40,
    });
  }, []);

  const capsuleRef = useRef<HTMLDivElement | null>(null);
  const batchDeckRef = useRef<HTMLDivElement | null>(null);
  const outgoingRef = useRef<HTMLDivElement | null>(null);
  const outgoingBatchRef = useRef<HTMLDivElement | null>(null);
  const pairCardRef = useRef<HTMLDivElement | null>(null);
  const notifStackRef = useRef<HTMLDivElement | null>(null);
  const remoteBannerRef = useRef<HTMLDivElement | null>(null);
  const pairRespondedRef = useRef<string | null>(null);
  const guestRespondedRef = useRef<string | null>(null);
  const lastBtnActionRef = useRef<{ key: string; at: number } | null>(null);
  const copiedTimerRef = useRef<number | null>(null);
  const runButtonOnce = useCallback((key: string, fn: () => void) => {
    const now = Date.now();
    const prev = lastBtnActionRef.current;
    if (prev && prev.key === key && now - prev.at < 420) return;
    lastBtnActionRef.current = { key, at: now };
    fn();
  }, []);
  const lastIncomingIdRef = useRef<string | null>(null);
  const lastDemoIngestIdRef = useRef<number | null>(null);
  const ingestTokenRef = useRef(0);
  const ingestTimersRef = useRef<number[]>([]);
  const portalCloseTimerRef = useRef<number | null>(null);
  const dragDepthRef = useRef(0);
  const leaveTimerRef = useRef<number | null>(null);

  useEffect(() => {
    const onResize = () => {
      setViewport({
        w: window.innerWidth || 1920,
        h: window.innerHeight || 520,
      });
    };
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  // Exact SVG concave arch clip-mask matching shader archY(x) = archPeakY + archCurve * xn^2
  const concaveArchClipPath = useMemo(() => {
    const aspect = viewport.w / Math.max(1, viewport.h);
    const archPeakY = 0.056;
    const portalSpan = 0.59;
    const archCurve = 0.128;
    const r = Math.min(0.46, (1.08 * portalSpan) / Math.max(0.5, aspect));
    const k = archCurve * (aspect / portalSpan) * (aspect / portalSpan);
    const yEdge = Math.min(0.215, archPeakY + k * r * r);
    const yCtrl = archPeakY - (yEdge - archPeakY);
    const x0 = (0.5 - r).toFixed(4);
    const x1 = (0.5 + r).toFixed(4);
    const yE = yEdge.toFixed(4);
    const yC = yCtrl.toFixed(4);
    return `M 0 ${yE} L ${x0} ${yE} Q 0.5 ${yC} ${x1} ${yE} L 1 ${yE} L 1 1 L 0 1 Z`;
  }, [viewport.w, viewport.h]);

  // STRICTLY paired devices only in the Celestial Portal!
  const pairedTargets = useMemo(() => {
    const others = state.devices.filter(
      (d) => d.deviceId !== state.selfDevice.deviceId && Boolean(d.paired)
    );
    return [...others].sort((a, b) => {
      if (a.online !== b.online) return a.online ? -1 : 1;
      return a.name.localeCompare(b.name);
    });
  }, [state.devices, state.selfDevice.deviceId]);

  const onlinePairedTargets = useMemo(
    () => pairedTargets.filter((d) => d.online),
    [pairedTargets]
  );

  const activeTarget = useMemo(() => {
    if (state.activeTargetId) {
      const matchedOnline = onlinePairedTargets.find((t) => t.deviceId === state.activeTargetId);
      if (matchedOnline) return matchedOnline;
    }
    if (onlinePairedTargets.length > 0) return onlinePairedTargets[0];
    if (state.activeTargetId) {
      const matched = pairedTargets.find((t) => t.deviceId === state.activeTargetId);
      if (matched) return matched;
    }
    return pairedTargets[0] ?? null;
  }, [onlinePairedTargets, pairedTargets, state.activeTargetId]);

  const isIncomingReceiving = Boolean(
    !state.pendingPairRequest &&
      ((state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') ||
        (!state.activeIncomingBatch &&
          state.activeIncoming &&
          state.activeIncoming.status === 'receiving'))
  );
  const isMinimized = Boolean(
    isIncomingReceiving &&
      !state.incomingClosing &&
      swallowPhase === 'idle' &&
      (incomingMinimized || state.demoMinimized)
  );

  const activeOutgoingKey =
    state.activeOutgoingBatch?.batchId || state.activeOutgoing?.transferId || null;
  const isOutgoingSending = Boolean(
    !state.pendingPairRequest &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      state.overlayMode === 'idle' &&
      ((state.activeOutgoingBatch && state.activeOutgoingBatch.status === 'sending') ||
        (!state.activeOutgoingBatch &&
          state.activeOutgoing &&
          state.activeOutgoing.status === 'sending'))
  );
  const isOutgoingMinimized = Boolean(isOutgoingSending && outgoingMinimized);

  const portalPull = useMemo(() => {
    if (ingestStage === 'impact') return 0.98;
    if (ingestStage === 'approaching') return 0.56;
    if (ingestStage === 'exhale') return 0.24;
    if (swallowPhase === 'swallowing' || outSwallowPhase === 'beat2-swallow') return 0.95;
    if (swallowPhase === 'collapsing' || outSwallowPhase === 'beat3-collapse') return 0.14;
    if (outSwallowPhase === 'beat1-portal') return 0.36;
    if (isMinimized && state.overlayMode !== 'portal') return 0;
    if (incPhase === 'genie-in') return 0.88;
    if (incPhase === 'portal-open') return 0.34;
    if (incDrag.active && incDrag.axis === 'y' && incDrag.y < 0) {
      return Math.min(0.84, Math.abs(incDrag.y) / 130);
    }
    if (draggingFiles) return inDropZone ? (activeTarget ? 0.82 : 0.45) : 0;
    if (state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') return 0.50;
    if (state.activeIncoming && state.activeIncoming.status === 'receiving') return 0.50;
    return 0;
  }, [
    ingestStage,
    isMinimized,
    state.overlayMode,
    swallowPhase,
    outSwallowPhase,
    incPhase,
    incDrag,
    draggingFiles,
    inDropZone,
    activeTarget,
    state.activeIncoming,
    state.activeIncomingBatch,
  ]);

  const clearReceiveBeatTimers = useCallback(() => {
    receiveTokenRef.current += 1;
    for (const id of incBeatTimersRef.current) {
      window.clearTimeout(id);
    }
    incBeatTimersRef.current = [];
  }, []);

  const clearSwallowTimers = useCallback(() => {
    for (const id of swallowTimersRef.current) {
      window.clearTimeout(id);
    }
    swallowTimersRef.current = [];
  }, []);

  const clearOutGenieTimers = useCallback(() => {
    outSwallowTokenRef.current += 1;
    for (const id of outGenieTimersRef.current) {
      window.clearTimeout(id);
    }
    outGenieTimersRef.current = [];
  }, []);

  const clearIngestVisual = useCallback(() => {
    ingestTokenRef.current += 1;
    for (const id of ingestTimersRef.current) {
      window.clearTimeout(id);
    }
    ingestTimersRef.current = [];
    setGenieCard(null);
    setIngestStage('idle');
  }, []);

  // Report exact bounding rects of ALL interactive floating cards (including Celestial Perimeter Pill) to main hit-tester!
  const reportInteractiveRects = useCallback(() => {
    const rects: InteractiveRect[] = [];
    if (isMinimized || isOutgoingMinimized) {
      const pill = perimeterPillRef.current;
      if (pill) {
        const r = pill.getBoundingClientRect();
        if (r.width > 4 && r.height > 4) {
          rects.push({
            x: Math.round(r.left),
            y: Math.round(r.top),
            width: Math.round(r.width),
            height: Math.round(r.height),
          });
        }
      }
      window.vela.setInteractiveRects(rects);
      return;
    }

    for (const ref of [capsuleRef, batchDeckRef, outgoingRef, outgoingBatchRef, pairCardRef, notifStackRef, remoteBannerRef]) {
      const el = ref.current;
      if (!el) continue;
      if (
        (ref === capsuleRef || ref === batchDeckRef) &&
        (incPhase === 'portal-open' || incPhase === 'genie-in' || swallowPhase !== 'idle')
      ) {
        continue;
      }
      if (
        (ref === outgoingRef || ref === outgoingBatchRef) &&
        (outSwallowPhase === 'beat2-swallow' || outSwallowPhase === 'beat3-collapse')
      ) {
        continue;
      }
      const r = el.getBoundingClientRect();
      if (r.width > 4 && r.height > 4) {
        rects.push({
          x: Math.round(r.left),
          y: Math.round(r.top),
          width: Math.round(r.width),
          height: Math.round(r.height),
        });
      }
    }
    window.vela.setInteractiveRects(rects);
  }, [isMinimized, isOutgoingMinimized, incPhase, swallowPhase, outSwallowPhase]);

  useEffect(() => {
    reportInteractiveRects();
    const rafId = window.requestAnimationFrame(() => reportInteractiveRects());
    const t1 = window.setTimeout(reportInteractiveRects, 120);
    const t2 = window.setTimeout(reportInteractiveRects, 360);
    const t3 = window.setTimeout(reportInteractiveRects, 620);
    const t4 = window.setTimeout(reportInteractiveRects, 780);

    const ro = new ResizeObserver(() => reportInteractiveRects());
    if (capsuleRef.current) ro.observe(capsuleRef.current);
    if (batchDeckRef.current) ro.observe(batchDeckRef.current);
    if (outgoingRef.current) ro.observe(outgoingRef.current);
    if (outgoingBatchRef.current) ro.observe(outgoingBatchRef.current);
    if (pairCardRef.current) ro.observe(pairCardRef.current);
    if (notifStackRef.current) ro.observe(notifStackRef.current);
    if (remoteBannerRef.current) ro.observe(remoteBannerRef.current);
    if (perimeterPillRef.current) ro.observe(perimeterPillRef.current);

    return () => {
      window.cancelAnimationFrame(rafId);
      window.clearTimeout(t1);
      window.clearTimeout(t2);
      window.clearTimeout(t3);
      window.clearTimeout(t4);
      ro.disconnect();
    };
  }, [
    reportInteractiveRects,
    state.activeIncoming?.transferId,
    state.activeIncoming?.status,
    state.activeIncomingBatch?.batchId,
    state.activeIncomingBatch?.status,
    state.activeIncomingBatch?.completedCount,
    state.activeOutgoing?.transferId,
    state.activeOutgoing?.status,
    state.activeOutgoingBatch?.batchId,
    state.activeOutgoingBatch?.status,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.mirroredNotifications?.length,
    state.mirroredNotifications?.[0]?.id,
    state.overlayMode,
    state.incomingClosing,
    incPhase,
    isMinimized,
    isOutgoingMinimized,
  ]);

  const reportRectsRef = useRef(reportInteractiveRects);
  reportRectsRef.current = reportInteractiveRects;

  const activeIncomingKey =
    state.activeIncomingBatch?.batchId || state.activeIncoming?.transferId || null;

  const incomingApprovalKey =
    state.pendingPairRequest?.direction === 'incoming'
      ? `pair:${state.pendingPairRequest.requestId}`
      : state.pendingGuestRequest
        ? `guest:${state.pendingGuestRequest.requestId}`
        : null;

  // Celestial SFX triggers on overlay state transitions
  useEffect(() => {
    const prev = prevOverlayModeSfxRef.current;
    prevOverlayModeSfxRef.current = state.overlayMode;
    if (state.overlayMode === 'portal' && prev !== 'portal') {
      triggerSfx('portal_open');
    }
  }, [state.overlayMode, triggerSfx]);

  useEffect(() => {
    const prev = prevIngestStageSfxRef.current;
    prevIngestStageSfxRef.current = ingestStage;
    if (ingestStage === 'impact' && prev !== 'impact') {
      triggerSfx('portal_swallow');
    }
  }, [ingestStage, triggerSfx]);

  useEffect(() => {
    const prev = prevOutSwallowPhaseSfxRef.current;
    prevOutSwallowPhaseSfxRef.current = outSwallowPhase;
    if (outSwallowPhase === 'beat2-swallow' && prev !== 'beat2-swallow') {
      const latest = stateRef.current;
      const status = latest.activeOutgoingBatch
        ? latest.activeOutgoingBatch.status
        : latest.activeOutgoing?.status;
      if (status === 'complete') {
        triggerSfx('portal_swallow');
      }
    }
  }, [outSwallowPhase, triggerSfx]);

  useEffect(() => {
    const prev = prevSwallowPhaseSfxRef.current;
    prevSwallowPhaseSfxRef.current = swallowPhase;
    if (swallowPhase === 'swallowing' && prev !== 'swallowing') {
      const latest = stateRef.current;
      const status = latest.activeIncomingBatch
        ? latest.activeIncomingBatch.status
        : latest.activeIncoming?.status;
      if (status !== 'cancelled' && status !== 'error') {
        triggerSfx('portal_swallow');
      }
    }
  }, [swallowPhase, triggerSfx]);

  useEffect(() => {
    const prev = prevIncomingKeySfxRef.current;
    prevIncomingKeySfxRef.current = activeIncomingKey;
    if (activeIncomingKey && activeIncomingKey !== prev) {
      const latest = stateRef.current;
      const status = latest.activeIncomingBatch
        ? latest.activeIncomingBatch.status
        : latest.activeIncoming?.status;
      if (status !== 'cancelled' && status !== 'error') {
        triggerSfx('incoming_arrive');
      }
    }
  }, [activeIncomingKey, triggerSfx]);

  useEffect(() => {
    const prev = prevApprovalKeySfxRef.current;
    prevApprovalKeySfxRef.current = incomingApprovalKey;
    if (incomingApprovalKey && incomingApprovalKey !== prev) {
      triggerSfx('incoming_arrive');
    }
  }, [incomingApprovalKey, triggerSfx]);

  useEffect(() => {
    const nextInSingle = state.activeIncoming
      ? `${state.activeIncoming.transferId}:${state.activeIncoming.status}`
      : null;
    const nextInBatch = state.activeIncomingBatch
      ? `${state.activeIncomingBatch.batchId}:${state.activeIncomingBatch.status}`
      : null;
    const nextOutSingle = state.activeOutgoing
      ? `${state.activeOutgoing.transferId}:${state.activeOutgoing.status}`
      : null;
    const nextOutBatch = state.activeOutgoingBatch
      ? `${state.activeOutgoingBatch.batchId}:${state.activeOutgoingBatch.status}`
      : null;

    const prev = prevTransferStatusSfxRef.current;
    const enteredCancelOrError =
      (nextInSingle !== prev.inSingle && state.activeIncoming?.status === 'error') ||
      (nextInBatch !== prev.inBatch &&
        (state.activeIncomingBatch?.status === 'cancelled' ||
          state.activeIncomingBatch?.status === 'error')) ||
      (nextOutSingle !== prev.outSingle &&
        (state.activeOutgoing?.status === 'cancelled' ||
          state.activeOutgoing?.status === 'error')) ||
      (nextOutBatch !== prev.outBatch &&
        (state.activeOutgoingBatch?.status === 'cancelled' ||
          state.activeOutgoingBatch?.status === 'error'));

    prevTransferStatusSfxRef.current = {
      inSingle: nextInSingle,
      inBatch: nextInBatch,
      outSingle: nextOutSingle,
      outBatch: nextOutBatch,
    };

    if (enteredCancelOrError) {
      triggerSfx('cancel_dismiss');
    }
  }, [
    state.activeIncoming?.transferId,
    state.activeIncoming?.status,
    state.activeIncomingBatch?.batchId,
    state.activeIncomingBatch?.status,
    state.activeOutgoing?.transferId,
    state.activeOutgoing?.status,
    state.activeOutgoingBatch?.batchId,
    state.activeOutgoingBatch?.status,
    triggerSfx,
  ]);

  useEffect(() => {
    const nextId = state.passiveNotice?.id ?? null;
    const prevId = prevPassiveNoticeIdSfxRef.current;
    prevPassiveNoticeIdSfxRef.current = nextId;
    if (nextId && nextId !== prevId) {
      triggerSfx('clipboard_tick');
    }
  }, [state.passiveNotice?.id, triggerSfx]);

  // Pre-decode incoming thumbnails during Beat 1 so Canvas 2D Genie capture runs in <1ms synchronously
  useEffect(() => {
    if (state.activeIncoming?.thumbBase64) {
      preloadThumbBase64(state.activeIncoming.thumbBase64);
    }
    if (state.activeIncomingBatch) {
      for (const item of state.activeIncomingBatch.items) {
        if (item.thumbBase64) preloadThumbBase64(item.thumbBase64);
      }
    }
  }, [state.activeIncoming?.thumbBase64, state.activeIncomingBatch]);

  // 4-Beat Causal RECEIVE Choreography with WebGL2 S-Curve Genie 'in' pass:
  // Triggered on new transferId/batchId OR when expanding from minimized Perimeter Pill (incl. auto-expand at 100% complete!)
  useEffect(() => {
    const id = activeIncomingKey;
    const isNewId = Boolean(id && id !== lastIncomingIdRef.current);
    const isReExpand = Boolean(id && reExpandSeq !== lastReExpandSeqRef.current);
    if (id && (isNewId || isReExpand)) {
      lastReExpandSeqRef.current = reExpandSeq;
      if (isNewId) {
        setIncomingMinimized(false);
        wasMinimizedRef.current = false;
      }
      if (state.demoMinimized && isNewId) {
        lastIncomingIdRef.current = id;
        setIncPhase('settled');
        return;
      }
      clearReceiveBeatTimers();
      clearSwallowTimers();
      clearOutGenieTimers();
      setOutSwallowPhase('idle');
      setSwallowPhase('idle');
      setFlyingOutCard(null);
      const token = receiveTokenRef.current;
      lastIncomingIdRef.current = id;
      if (isNewId) setCopiedId(null);
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      setIncPhase('portal-open');

      const tBirth = window.setTimeout(() => {
        if (token !== receiveTokenRef.current) return;
        setIngestPulse((p) => p + 1);
      }, RECEIVE_BIRTH_PULSE_MS);

      let settled = false;
      let launchedGenieId = -1;
      const finishUnfurl = () => {
        if (settled || token !== receiveTokenRef.current) return;
        settled = true;
        setGenieCard((cur) => (cur && cur.id === launchedGenieId ? null : cur));
        setIncPhase('settled');
        reportRectsRef.current();
      };

      const tUnfurl = window.setTimeout(() => {
        if (token !== receiveTokenRef.current) return;
        const latest = stateRef.current;
        if (!latest.activeIncomingBatch && !latest.activeIncoming) return;
        const { canvas, widthPx, heightPx } = buildIncomingIslandCanvas(
          latest.activeIncomingBatch,
          latest.activeIncoming,
          latest.isDarkTheme
        );
        const vw = window.innerWidth || 1920;
        launchedGenieId = ++genieSeqRef.current;
        setIncPhase('genie-in');
        setGenieCard({
          id: launchedGenieId,
          canvas,
          kind: 'island',
          direction: 'in',
          startX: vw * 0.5,
          startY: ISLAND_SETTLED_TOP_PX + heightPx * 0.5,
          widthPx,
          heightPx,
          borderRadiusPx: 22,
          durationMs: RECEIVE_UNFURL_DURATION_MS,
          onComplete: finishUnfurl,
        });
      }, RECEIVE_UNFURL_START_MS);

      const tSettle = window.setTimeout(finishUnfurl, RECEIVE_SETTLE_MS + 24);

      incBeatTimersRef.current = [tBirth, tUnfurl, tSettle];
    } else if (!id) {
      clearReceiveBeatTimers();
      clearSwallowTimers();
      lastIncomingIdRef.current = null;
      wasMinimizedRef.current = false;
      setIncomingMinimized(false);
      setIncPhase('idle');
      setSwallowPhase('idle');
      setFlyingOutCard(null);
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
    }
  }, [
    activeIncomingKey,
    reExpandSeq,
    state.demoMinimized,
    clearReceiveBeatTimers,
    clearSwallowTimers,
    clearOutGenieTimers,
  ]);

  // 3.5s Auto-Minimize during active receiving transfer (pauses on hover/touch; resets on manual expand)
  useEffect(() => {
    if (
      !isIncomingReceiving ||
      isMinimized ||
      incPhase !== 'settled' ||
      state.cursorOverCard ||
      incDrag.active ||
      state.captureBackdrop
    ) {
      return undefined;
    }
    const timer = window.setTimeout(() => {
      setIncomingMinimized(true);
    }, AUTO_MINIMIZE_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [
    activeIncomingKey,
    isIncomingReceiving,
    isMinimized,
    incPhase,
    state.cursorOverCard,
    incDrag.active,
    state.captureBackdrop,
    autoMinResetSeq,
  ]);

  // Auto-Expand on 100% completion (or cancelled summary): dismiss Perimeter Pill & emerge completed island with Celestial Portal!
  useEffect(() => {
    if (isMinimized) {
      wasMinimizedRef.current = true;
      return;
    }
    const completedNow =
      !isIncomingReceiving &&
      Boolean(
        (state.activeIncoming &&
          (state.activeIncoming.status === 'complete' || state.activeIncoming.status === 'error')) ||
          (state.activeIncomingBatch &&
            (state.activeIncomingBatch.status === 'complete' ||
              state.activeIncomingBatch.status === 'cancelled'))
      );
    if (completedNow && (incomingMinimized || wasMinimizedRef.current)) {
      wasMinimizedRef.current = false;
      setIncomingMinimized(false);
      setReExpandSeq((s) => s + 1);
    }
  }, [
    isMinimized,
    isIncomingReceiving,
    incomingMinimized,
    state.activeIncoming?.status,
    state.activeIncomingBatch?.status,
  ]);

  const handleExpandFromPerimeterPill = useCallback(() => {
    wasMinimizedRef.current = false;
    setIncomingMinimized(false);
    setAutoMinResetSeq((s) => s + 1);
    setReExpandSeq((s) => s + 1);
  }, []);

  // Reset outgoing minimized state on new transfer ID or when transfer completes/stops (100% auto-expands for "Sent" hold + 3-beat swallow)
  useEffect(() => {
    if (!isOutgoingSending) {
      setOutgoingMinimized(false);
    }
  }, [activeOutgoingKey, isOutgoingSending]);

  // 3.5s Auto-Minimize during active outgoing sending (depends strictly on ID + sending status + hover/drag, NEVER pct/sentBytes)
  useEffect(() => {
    if (
      !isOutgoingSending ||
      isOutgoingMinimized ||
      state.cursorOverCard ||
      outDrag.active ||
      outBatchDrag.active ||
      state.captureBackdrop
    ) {
      return undefined;
    }
    const timer = window.setTimeout(() => {
      setOutgoingMinimized(true);
    }, AUTO_MINIMIZE_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [
    activeOutgoingKey,
    isOutgoingSending,
    isOutgoingMinimized,
    state.cursorOverCard,
    outDrag.active,
    outBatchDrag.active,
    state.captureBackdrop,
    outAutoMinResetSeq,
  ]);

  const handleExpandOutgoingFromPerimeterPill = useCallback(() => {
    setOutgoingMinimized(false);
    setOutAutoMinResetSeq((s) => s + 1);
  }, []);

  // Coupled 560ms WebGL2 S-Curve Genie 'out' Swallow when authoritative main-process closes incoming card:
  // 0-45% (0-252ms): Portal stays 100% open + surges pull (+0.45) + lip contact pulse while card funnels into archY(x)
  // 45-100% (252-560ms): Portal dome smoothly collapses AFTER card is swallowed! Zero mid-air ghost fade!
  useLayoutEffect(() => {
    const closing = Boolean(state.incomingClosing);
    if (closing && !prevClosingRef.current) {
      prevClosingRef.current = true;
      setIncomingMinimized(false);
      clearReceiveBeatTimers();
      clearSwallowTimers();
      const latest = stateRef.current;
      if (!latest.activeIncomingBatch && !latest.activeIncoming) return;

      const wrapEl = batchDeckRef.current || capsuleRef.current;
      const capsuleEl =
        (batchDeckRef.current?.querySelector('.island-capsule') as HTMLElement | null) || wrapEl;
      const { canvas, widthPx, heightPx } = buildIncomingIslandCanvas(
        latest.activeIncomingBatch,
        latest.activeIncoming,
        latest.isDarkTheme,
        capsuleEl
      );
      const rect = capsuleEl?.getBoundingClientRect();
      const vw = window.innerWidth || 1920;
      const hasRect = Boolean(rect && rect.width > 40 && rect.height > 20);
      const startX = hasRect ? rect!.left + rect!.width * 0.5 : vw * 0.5;
      const startY = hasRect
        ? rect!.top + rect!.height * 0.5
        : ISLAND_SETTLED_TOP_PX + heightPx * 0.5;
      const cardW = hasRect ? rect!.width : widthPx;
      const cardH = hasRect ? rect!.height : heightPx;

      const genieId = ++genieSeqRef.current;
      swallowGenieIdRef.current = genieId;
      setSwallowPhase('swallowing');
      setGenieCard({
        id: genieId,
        canvas,
        kind: 'island',
        direction: 'out',
        startX,
        startY,
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        durationMs: INCOMING_CLOSE_MS,
      });

      const tLipPulse = window.setTimeout(() => {
        setIngestPulse((p) => p + 1);
      }, INCOMING_LIP_PULSE_MS);

      const tCollapse = window.setTimeout(() => {
        setSwallowPhase('collapsing');
      }, INCOMING_COLLAPSE_START_MS);

      const tDone = window.setTimeout(() => {
        if (swallowGenieIdRef.current === genieId) swallowGenieIdRef.current = null;
        setGenieCard((cur) => (cur && cur.id === genieId ? null : cur));
      }, INCOMING_CLOSE_MS + 40);

      swallowTimersRef.current = [tLipPulse, tCollapse, tDone];
    } else if (!closing && prevClosingRef.current) {
      prevClosingRef.current = false;
      clearSwallowTimers();
      setSwallowPhase('idle');
      const staleId = swallowGenieIdRef.current;
      swallowGenieIdRef.current = null;
      if (staleId !== null) {
        setGenieCard((cur) => (cur && cur.id === staleId ? null : cur));
      }
    }
  }, [state.incomingClosing, clearReceiveBeatTimers, clearSwallowTimers]);

  const startWebGLGenieIngestion = useCallback(
    async (opts: {
      id?: number;
      label: string;
      ext: string;
      count: number;
      isImage: boolean;
      file?: File;
      previewUrl?: string;
      startX: number;
      startY: number;
      initialP?: number;
      prebuiltCanvas?: HTMLCanvasElement;
    }) => {
      clearIngestVisual();
      const token = ingestTokenRef.current;
      const canvas =
        opts.prebuiltCanvas ??
        (await buildIngestCardCanvas({
          label: opts.label,
          ext: opts.ext,
          count: opts.count,
          isImage: opts.isImage,
          file: opts.file,
          previewUrl: opts.previewUrl,
        }));
      if (token !== ingestTokenRef.current) return;

      const initP = Math.max(0, Math.min(0.85, opts.initialP ?? 0));
      const durationMs =
        initP > 0.01 ? Math.round(Math.max(360, 440 * (1 - initP) + 95)) : GENIE_DURATION_MS;
      const impactDelayMs =
        initP > 0.01
          ? Math.round(Math.max(35, ((0.52 - initP) / Math.max(0.15, 1 - initP)) * durationMs))
          : SEND_IMPACT_DELAY_MS;

      const isStack = opts.count > 1;
      const cardDim = isStack ? 122 : 104;
      const cardRadius = isStack ? 5 : 22;

      // Center portal focus so concave arch peak aligns cleanly at (0.5, archPeakY)
      setPointerX(0.5);
      // Phase 1 (0-70ms Anticipation) + Phase 2 (70-520ms Exponential Gravitational Vacuum)
      // On live hover handoff (initP >= 0.14), skips dead anticipation zone and surges straight into bottleneck!
      setIngestStage('approaching');
      setGenieCard({
        id: opts.id ?? Date.now(),
        canvas,
        startX: opts.startX,
        startY: opts.startY,
        widthPx: cardDim,
        heightPx: cardDim,
        borderRadiusPx: cardRadius,
        durationMs,
        initialP: initP,
      });

      // Phase 3: Delayed Impact Reaction right as leading edge pierces archY
      const tImpact = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setIngestStage('impact');
        setIngestPulse((p) => p + 1);
      }, impactDelayMs);

      const tExhale = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setIngestStage('exhale');
      }, durationMs + 20);

      const tClear = window.setTimeout(() => {
        if (token !== ingestTokenRef.current) return;
        setGenieCard(null);
        setIngestStage('idle');
      }, PORTAL_CLOSE_AFTER_INGEST_MS - 40);

      ingestTimersRef.current = [tImpact, tExhale, tClear];
    },
    [clearIngestVisual]
  );

  // Support isolated --capture-only demo ingest preview (never active in normal runtime)
  useEffect(() => {
    const demo = state.demoIngest;
    if (!demo) {
      if (lastDemoIngestIdRef.current !== null) {
        lastDemoIngestIdRef.current = null;
        clearIngestVisual();
      }
      return;
    }
    if (demo.id !== lastDemoIngestIdRef.current) {
      lastDemoIngestIdRef.current = demo.id;
      void startWebGLGenieIngestion({
        id: demo.id,
        label: demo.label,
        ext: demo.ext,
        count: 1,
        isImage: demo.isImage,
        previewUrl: demo.previewDataUrl,
        startX: demo.startX,
        startY: demo.startY,
      });
    }
  }, [state.demoIngest, clearIngestVisual, startWebGLGenieIngestion]);

  useEffect(() => {
    return () => {
      clearReceiveBeatTimers();
      clearSwallowTimers();
      clearOutGenieTimers();
      if (flyoutTimerRef.current) window.clearTimeout(flyoutTimerRef.current);
      if (portalCloseTimerRef.current) window.clearTimeout(portalCloseTimerRef.current);
      clearIngestVisual();
      releaseSfxAudio();
    };
  }, [clearReceiveBeatTimers, clearSwallowTimers, clearOutGenieTimers, clearIngestVisual]);

  useEffect(() => {
    if (state.overlayMode !== 'portal') {
      setDraggingFiles(false);
      setInDropZone(true);
      setPointerX(0.5);
      dragDepthRef.current = 0;
    }
  }, [state.overlayMode]);

  const buildOutgoingBatchCanvasSpec = useCallback(
    (b: OutgoingBatchState, isDark: boolean): IslandCanvasSpec => {
      const remaining = Math.max(0, b.totalFiles - b.completedCount - (b.skippedCount || 0));
      const hasStop = b.status === 'sending' && remaining > 1;
      const title =
        b.status === 'complete'
          ? `Sent ${b.totalFiles > 1 ? `${b.completedCount} files` : 'file'}`
          : b.status === 'cancelled'
            ? 'Cancelled'
            : b.status === 'error'
              ? b.error || 'Transfer failed'
              : b.totalFiles > 1
                ? `Sending ${Math.min(b.totalFiles, b.currentIndex + 1)} / ${b.totalFiles} · ${b.pct}%`
                : `Sending · ${b.pct}%`;
      return {
        variant: 'outgoing-batch',
        widthPx: hasStop ? 304 : 280,
        heightPx: 52,
        borderRadiusPx: 26,
        isDark,
        title,
        meta: b.currentFilename,
        filamentPct:
          b.status === 'complete' ? 100 : b.status === 'cancelled' || b.status === 'error' ? 0 : b.pct,
        showSkip: b.status === 'sending',
        showStop: hasStop,
        sentCheck: b.status === 'complete',
      };
    },
    []
  );

  const buildOutgoingSingleCanvasSpec = useCallback(
    (o: OutgoingTransferState, isDark: boolean, rect: DOMRect | null): IslandCanvasSpec => {
      const label =
        o.status === 'complete'
          ? `Sent ${o.filename}`
          : o.status === 'cancelled'
            ? 'Cancelled'
            : o.status === 'error'
              ? o.error || 'Transfer failed'
              : `Sending ${o.filename} · ${o.pct}%`;
      return {
        variant: 'outgoing-pill',
        widthPx: rect?.width || 240,
        heightPx: rect?.height || 38,
        borderRadiusPx: 20,
        isDark,
        title: label,
        showSkip: o.status === 'sending' || o.status === 'complete',
        sentCheck: o.status === 'complete',
      };
    },
    []
  );

  // Calm 3-Beat Outgoing Completion / Dismiss Portal Swallow:
  // Beat 1 (0-240ms): Celestial Portal opens fully FIRST while pill stays 100% steady beneath it
  // Beat 2 (240-580ms): Pill funnels UP via WebGL2 S-curve Genie suction across concave archY(x) lip + pull surge
  // Beat 3 (580-880ms): ONLY after swallowed inside portal, dome smoothly collapses (1 -> 0) and clears!
  const startOutgoing3BeatSwallow = useCallback(
    (opts: {
      id: string;
      kind: 'batch' | 'single';
      skipBeat1?: boolean;
      buildSpec: (rect: DOMRect | null) => IslandCanvasSpec;
      getRect: () => DOMRect | null;
    }) => {
      clearOutGenieTimers();
      const token = outSwallowTokenRef.current;
      outSwallowStartedForRef.current = opts.id;
      setOutDrag({ x: 0, y: 0, active: false });
      setOutBatchDrag({ x: 0, y: 0, active: false });
      const beat1Delay = opts.skipBeat1 ? 0 : OUTGOING_BEAT1_PORTAL_MS;
      if (!opts.skipBeat1) {
        setOutSwallowPhase('beat1-portal');
      }

      let launchedGenieId = -1;
      const launchBeat2 = () => {
        if (token !== outSwallowTokenRef.current) return;
        const rect = opts.getRect();
        const spec = opts.buildSpec(rect);
        const canvas = renderIslandCardToCanvas(spec);
        const vw = window.innerWidth || 1920;
        const hasRect = Boolean(rect && rect.width > 40 && rect.height > 20);
        const startX = hasRect ? rect!.left + rect!.width * 0.5 : vw * 0.5;
        const startY = hasRect
          ? rect!.top + rect!.height * 0.5
          : ISLAND_SETTLED_TOP_PX + spec.heightPx * 0.5;
        const cardW = hasRect ? rect!.width : spec.widthPx;
        const cardH = hasRect ? rect!.height : spec.heightPx;
        launchedGenieId = ++genieSeqRef.current;
        outSwallowGenieIdRef.current = launchedGenieId;

        setOutSwallowPhase('beat2-swallow');
        setGenieCard({
          id: launchedGenieId,
          canvas,
          kind: 'island',
          direction: 'out',
          startX,
          startY,
          widthPx: cardW,
          heightPx: cardH,
          borderRadiusPx: spec.borderRadiusPx,
          // Mode 1 crosses archY over 0-50% -> 2x Beat 2 gives exact 340ms full-visibility funnel!
          durationMs: OUTGOING_BEAT2_SWALLOW_MS * 2,
        });
      };

      const tBeat2 =
        beat1Delay === 0
          ? (launchBeat2(), 0)
          : window.setTimeout(launchBeat2, beat1Delay);

      const tLipPulse = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setIngestPulse((p) => p + 1);
      }, beat1Delay + OUTGOING_LIP_PULSE_MS);

      const tBeat3 = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setOutSwallowPhase('beat3-collapse');
        if (outSwallowGenieIdRef.current === launchedGenieId) {
          outSwallowGenieIdRef.current = null;
        }
        setGenieCard((cur) => (cur && cur.id === launchedGenieId ? null : cur));
      }, beat1Delay + OUTGOING_BEAT2_SWALLOW_MS);

      const tDone = window.setTimeout(() => {
        if (token !== outSwallowTokenRef.current) return;
        setOutSwallowPhase('idle');
        if (opts.kind === 'batch') {
          setDismissedOutBatchId(opts.id);
        } else {
          setDismissedOutId(opts.id);
        }
      }, beat1Delay + OUTGOING_BEAT2_SWALLOW_MS + OUTGOING_BEAT3_COLLAPSE_MS);

      outGenieTimersRef.current = tBeat2 ? [tBeat2, tLipPulse, tBeat3, tDone] : [tLipPulse, tBeat3, tDone];
    },
    [clearOutGenieTimers]
  );

  // Auto-hold terminal outgoing batch pill ("Sent" 1100ms, "Cancelled" 120ms, "Error" 1200ms) -> Calm 3-Beat Portal Swallow
  useEffect(() => {
    const b = state.activeOutgoingBatch;
    if (!b) {
      if (dismissedOutBatchId) setDismissedOutBatchId(null);
      if (outSwallowStartedForRef.current && !state.activeOutgoing) {
        outSwallowStartedForRef.current = null;
      }
      return;
    }
    if (b.status === 'sending') {
      if (dismissedOutBatchId === b.batchId) setDismissedOutBatchId(null);
      if (outSwallowStartedForRef.current !== null) {
        outSwallowStartedForRef.current = null;
      }
      clearOutGenieTimers();
      setOutSwallowPhase('idle');
      if (outSwallowGenieIdRef.current !== null) {
        const staleId = outSwallowGenieIdRef.current;
        outSwallowGenieIdRef.current = null;
        setGenieCard((cur) => (cur && cur.id === staleId ? null : cur));
      }
      return;
    }
    if (
      (b.status === 'complete' || b.status === 'cancelled' || b.status === 'error') &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      !state.pendingPairRequest &&
      !state.pendingGuestRequest &&
      state.overlayMode === 'idle' &&
      dismissedOutBatchId !== b.batchId &&
      outSwallowStartedForRef.current !== b.batchId
    ) {
      const wasMinimized = outgoingMinimizedRef.current;
      if (b.status === 'cancelled' || b.status === 'error') {
        setOutgoingMinimized(false);
      }
      outSwallowStartedForRef.current = b.batchId;
      const batchId = b.batchId;
      const holdMs =
        b.status === 'complete'
          ? OUTGOING_SENT_HOLD_MS
          : b.status === 'cancelled'
            ? OUTGOING_CANCEL_HOLD_MS
            : OUTGOING_ERROR_HOLD_MS;
      let fired = false;
      const holdTimer = window.setTimeout(() => {
        fired = true;
        const latest = stateRef.current;
        const curBatch = latest.activeOutgoingBatch;
        if (
          !curBatch ||
          curBatch.batchId !== batchId ||
          latest.activeIncoming ||
          latest.activeIncomingBatch ||
          latest.pendingPairRequest ||
          latest.pendingGuestRequest ||
          latest.overlayMode !== 'idle'
        ) {
          if (outSwallowStartedForRef.current === batchId) {
            outSwallowStartedForRef.current = null;
          }
          return;
        }
        const portalAlreadyOpen =
          !wasMinimized && curBatch.totalBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
        startOutgoing3BeatSwallow({
          id: batchId,
          kind: 'batch',
          skipBeat1: portalAlreadyOpen,
          buildSpec: () => buildOutgoingBatchCanvasSpec(curBatch, latest.isDarkTheme),
          getRect: () => outgoingBatchRef.current?.getBoundingClientRect() ?? null,
        });
      }, holdMs);
      return () => {
        window.clearTimeout(holdTimer);
        if (!fired && outSwallowStartedForRef.current === batchId) {
          outSwallowStartedForRef.current = null;
        }
      };
    }
    return undefined;
  }, [
    state.activeOutgoingBatch?.batchId,
    state.activeOutgoingBatch?.status,
    state.activeOutgoing?.transferId,
    state.activeIncoming?.transferId,
    state.activeIncomingBatch?.batchId,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.mirroredNotifications?.length,
    state.mirroredNotifications?.[0]?.id,
    state.overlayMode,
    dismissedOutBatchId,
    clearOutGenieTimers,
    startOutgoing3BeatSwallow,
    buildOutgoingBatchCanvasSpec,
  ]);

  useEffect(() => {
    const o = state.activeOutgoing;
    if (!o) {
      if (dismissedOutId) setDismissedOutId(null);
      if (outSwallowStartedForRef.current && !state.activeOutgoingBatch) {
        outSwallowStartedForRef.current = null;
      }
      return;
    }
    if (o.status === 'sending') {
      if (dismissedOutId === o.transferId) setDismissedOutId(null);
      if (outSwallowStartedForRef.current !== null) {
        outSwallowStartedForRef.current = null;
      }
      clearOutGenieTimers();
      setOutSwallowPhase('idle');
      if (outSwallowGenieIdRef.current !== null) {
        const staleId = outSwallowGenieIdRef.current;
        outSwallowGenieIdRef.current = null;
        setGenieCard((cur) => (cur && cur.id === staleId ? null : cur));
      }
      return;
    }
    if (
      (o.status === 'complete' || o.status === 'cancelled' || o.status === 'error') &&
      !state.activeOutgoingBatch &&
      !state.activeIncoming &&
      !state.activeIncomingBatch &&
      !state.pendingPairRequest &&
      !state.pendingGuestRequest &&
      state.overlayMode === 'idle' &&
      dismissedOutId !== o.transferId &&
      outSwallowStartedForRef.current !== o.transferId
    ) {
      const wasMinimized = outgoingMinimizedRef.current;
      if (o.status === 'cancelled' || o.status === 'error') {
        setOutgoingMinimized(false);
      }
      outSwallowStartedForRef.current = o.transferId;
      const transferId = o.transferId;
      const holdMs =
        o.status === 'complete'
          ? OUTGOING_SENT_HOLD_MS
          : o.status === 'cancelled'
            ? OUTGOING_CANCEL_HOLD_MS
            : OUTGOING_ERROR_HOLD_MS;
      let fired = false;
      const holdTimer = window.setTimeout(() => {
        fired = true;
        const latest = stateRef.current;
        const curOut = latest.activeOutgoing;
        if (
          !curOut ||
          curOut.transferId !== transferId ||
          latest.activeOutgoingBatch ||
          latest.activeIncoming ||
          latest.activeIncomingBatch ||
          latest.pendingPairRequest ||
          latest.pendingGuestRequest ||
          latest.overlayMode !== 'idle'
        ) {
          if (outSwallowStartedForRef.current === transferId) {
            outSwallowStartedForRef.current = null;
          }
          return;
        }
        const portalAlreadyOpen =
          !wasMinimized && curOut.sizeBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
        startOutgoing3BeatSwallow({
          id: transferId,
          kind: 'single',
          skipBeat1: portalAlreadyOpen,
          buildSpec: (rect) => buildOutgoingSingleCanvasSpec(curOut, latest.isDarkTheme, rect),
          getRect: () => outgoingRef.current?.getBoundingClientRect() ?? null,
        });
      }, holdMs);
      return () => {
        window.clearTimeout(holdTimer);
        if (!fired && outSwallowStartedForRef.current === transferId) {
          outSwallowStartedForRef.current = null;
        }
      };
    }
    return undefined;
  }, [
    state.activeOutgoing?.transferId,
    state.activeOutgoing?.status,
    state.activeOutgoingBatch?.batchId,
    state.activeIncoming?.transferId,
    state.activeIncomingBatch?.batchId,
    state.pendingPairRequest?.requestId,
    state.pendingGuestRequest?.requestId,
    state.mirroredNotifications?.length,
    state.mirroredNotifications?.[0]?.id,
    state.overlayMode,
    dismissedOutId,
    clearOutGenieTimers,
    startOutgoing3BeatSwallow,
    buildOutgoingSingleCanvasSpec,
  ]);

  const triggerIncomingWarpDismiss = useCallback(() => {
    const targetId = state.activeIncomingBatch?.batchId || state.activeIncoming?.transferId;
    if (!targetId || state.incomingClosing) return;
    window.vela.beginIncomingClose(targetId);
  }, [state.activeIncomingBatch?.batchId, state.activeIncoming?.transferId, state.incomingClosing]);

  const triggerOutgoingSmoothDismiss = useCallback(
    (transferId: string) => {
      const latest = stateRef.current;
      const o = latest.activeOutgoing;
      if (!o || o.transferId !== transferId) {
        setDismissedOutId(transferId);
        return;
      }
      const wasSending = o.status === 'sending';
      if (wasSending) {
        void window.vela.cancelOutgoingSingle(transferId);
      }
      const portalAlreadyOpen =
        !outgoingMinimizedRef.current && o.sizeBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
      startOutgoing3BeatSwallow({
        id: transferId,
        kind: 'single',
        skipBeat1: portalAlreadyOpen,
        buildSpec: (rect) => {
          const cur = stateRef.current.activeOutgoing;
          const specSource =
            cur && cur.transferId === transferId
              ? cur
              : wasSending
                ? { ...o, status: 'cancelled' as const }
                : o;
          return buildOutgoingSingleCanvasSpec(specSource, stateRef.current.isDarkTheme, rect);
        },
        getRect: () => outgoingRef.current?.getBoundingClientRect() ?? null,
      });
    },
    [startOutgoing3BeatSwallow, buildOutgoingSingleCanvasSpec]
  );

  const triggerOutgoingBatchSwallowDismiss = useCallback(
    (batchId: string) => {
      const latest = stateRef.current;
      const b = latest.activeOutgoingBatch;
      if (!b || b.batchId !== batchId) {
        setDismissedOutBatchId(batchId);
        return;
      }
      const wasSending = b.status === 'sending';
      if (wasSending) {
        void window.vela.cancelOutgoingBatch(batchId);
      }
      const portalAlreadyOpen =
        !outgoingMinimizedRef.current && b.totalBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES;
      startOutgoing3BeatSwallow({
        id: batchId,
        kind: 'batch',
        skipBeat1: portalAlreadyOpen,
        buildSpec: () => {
          const cur = stateRef.current.activeOutgoingBatch;
          const specSource =
            cur && cur.batchId === batchId
              ? cur
              : wasSending
                ? { ...b, status: 'cancelled' as const }
                : b;
          return buildOutgoingBatchCanvasSpec(specSource, stateRef.current.isDarkTheme);
        },
        getRect: () => outgoingBatchRef.current?.getBoundingClientRect() ?? null,
      });
    },
    [startOutgoing3BeatSwallow, buildOutgoingBatchCanvasSpec]
  );

  // Global HTML5 OLE drag detection -> confirms real file/text drag & opens Celestial Portal!
  useEffect(() => {
    const hasFileOrTextDrag = (dt: DataTransfer | null): boolean => {
      if (!dt) return false;
      const types = Array.from(dt.types || []);
      return types.includes('Files') || types.includes('text/uri-list');
    };

    const onDragEnter = (e: DragEvent) => {
      if (!hasFileOrTextDrag(e.dataTransfer)) return;
      e.preventDefault();
      if (leaveTimerRef.current) {
        window.clearTimeout(leaveTimerRef.current);
        leaveTimerRef.current = null;
      }
      dragDepthRef.current += 1;
      const inside = e.clientY <= DROP_COMMIT_MAX_Y;
      setInDropZone(inside);
      if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
      setDraggingFiles(true);
      if (state.overlayMode !== 'portal') {
        window.vela.confirmFileDrag();
      }
    };

    const onDragOver = (e: DragEvent) => {
      if (!hasFileOrTextDrag(e.dataTransfer)) return;
      e.preventDefault();
      const inside = e.clientY <= DROP_COMMIT_MAX_Y;
      setInDropZone(inside);
      if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
      if (window.innerWidth > 0 && !liveDragCardRef.current?.active) {
        setPointerX(Math.max(0.22, Math.min(0.78, e.clientX / window.innerWidth)));
      }
      if (!draggingFiles) setDraggingFiles(true);
      if (state.overlayMode !== 'portal') {
        window.vela.confirmFileDrag();
      }
    };

    const onDragLeave = () => {
      dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
      if (dragDepthRef.current === 0) {
        if (leaveTimerRef.current) window.clearTimeout(leaveTimerRef.current);
        leaveTimerRef.current = window.setTimeout(() => {
          setDraggingFiles(false);
          setInDropZone(true);
          if (state.overlayMode === 'portal') {
            window.vela.closePortal();
          }
        }, 160);
      }
    };

    const onDrop = (e: DragEvent) => {
      e.preventDefault();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);
    };

    window.addEventListener('dragenter', onDragEnter);
    window.addEventListener('dragover', onDragOver);
    window.addEventListener('dragleave', onDragLeave);
    window.addEventListener('drop', onDrop);
    return () => {
      window.removeEventListener('dragenter', onDragEnter);
      window.removeEventListener('dragover', onDragOver);
      window.removeEventListener('dragleave', onDragLeave);
      window.removeEventListener('drop', onDrop);
      if (leaveTimerRef.current) window.clearTimeout(leaveTimerRef.current);
    };
  }, [state.overlayMode, draggingFiles]);

  const showTempStatus = useCallback((msg: string) => {
    setStatusMessage(msg);
    window.setTimeout(() => setStatusMessage(null), 2400);
  }, []);

  const schedulePortalCloseAfterIngest = useCallback(() => {
    if (portalCloseTimerRef.current) window.clearTimeout(portalCloseTimerRef.current);
    portalCloseTimerRef.current = window.setTimeout(() => {
      portalCloseTimerRef.current = null;
      window.vela.closePortal();
    }, PORTAL_CLOSE_AFTER_INGEST_MS);
  }, []);

  const applyNativeDragPreview = useCallback((preview: NativeDragPreview) => {
    const key = `${preview.id}:${preview.previewDataUrl ? 'thumb' : 'meta'}`;
    const isStack = preview.count > 1;
    const widthPx = isStack ? 122 : 104;
    const heightPx = isStack ? 122 : 104;
    const borderRadiusPx = isStack ? 5 : 22;
    const prev = liveDragCardRef.current;
    if (prev && prev.id === preview.id) {
      prev.active = true;
      prev.targetX = preview.x;
      prev.targetY = preview.y;
      prev.widthPx = widthPx;
      prev.heightPx = heightPx;
      prev.borderRadiusPx = borderRadiusPx;
    } else {
      liveDragCardRef.current = {
        id: preview.id,
        active: true,
        canvas: null,
        widthPx,
        heightPx,
        borderRadiusPx,
        targetX: preview.x,
        targetY: preview.y,
        version: 0,
        renderedX: preview.x,
        renderedY: preview.y,
        renderedP: 0.08,
      };
    }

    const inside = preview.y <= DROP_COMMIT_MAX_Y;
    liveDragInZoneRef.current = inside;
    setInDropZone(inside);
    setDraggingFiles(true);

    if (liveDragCanvasKeyRef.current === key && liveDragCardRef.current?.canvas) {
      setLiveDragWake((w) => w + 1);
      return;
    }
    liveDragCanvasKeyRef.current = key;
    void buildIngestCardCanvas({
      label: preview.label,
      ext: preview.ext,
      count: preview.count,
      isImage: preview.isImage,
      previewUrl: preview.previewDataUrl,
    }).then((canvas) => {
      const cur = liveDragCardRef.current;
      if (!cur || !cur.active || cur.id !== preview.id) return;
      cur.canvas = canvas;
      cur.version += 1;
      setLiveDragWake((w) => w + 1);
    });
  }, []);

  const clearLiveDragCard = useCallback(() => {
    if (liveDragCardRef.current) {
      liveDragCardRef.current.active = false;
      liveDragCardRef.current = null;
    }
    liveDragCanvasKeyRef.current = null;
    liveDragInZoneRef.current = true;
    setLiveDragWake((w) => w + 1);
  }, []);

  // Cold-start hydration: pick up active nativeDragPreview from initial DesktopStateSnapshot
  useEffect(() => {
    const preview = state.nativeDragPreview;
    if (state.overlayMode === 'portal' && preview) {
      applyNativeDragPreview(preview);
    } else if (state.overlayMode !== 'portal' && liveDragCardRef.current?.active) {
      clearLiveDragCard();
    }
  }, [state.overlayMode, state.nativeDragPreview, applyNativeDragPreview, clearLiveDragCard]);

  // 60fps native Windows probe drag card listeners (zero React re-renders during DragOver move!)
  useEffect(() => {
    const offPreview = window.vela.onNativeDragPreview?.((preview) => {
      applyNativeDragPreview(preview);
    });
    const offMove = window.vela.onNativeDragMove?.(({ x, y }) => {
      const cur = liveDragCardRef.current;
      if (cur && cur.active) {
        cur.targetX = x;
        cur.targetY = y;
      }
      const inside = y <= DROP_COMMIT_MAX_Y;
      if (inside !== liveDragInZoneRef.current) {
        liveDragInZoneRef.current = inside;
        setInDropZone(inside);
      }
    });
    const offDrop = window.vela.onNativeDragDrop?.((preview) => {
      const live = liveDragCardRef.current;
      const hasLive = Boolean(live && live.active);
      const startX = hasLive && live ? live.renderedX : preview.x;
      const startY = hasLive && live ? live.renderedY : preview.y;
      // Skip Mode 0's 0..0.1346 dead anticipation zone so release surges immediately into bottleneck melt!
      const initialP = hasLive && live ? Math.max(0.14, Math.min(0.55, live.renderedP * 0.55)) : 0.14;
      const prebuiltCanvas = hasLive && live?.canvas ? live.canvas : undefined;

      clearLiveDragCard();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);

      void startWebGLGenieIngestion({
        id: preview.id || Date.now(),
        label: preview.label,
        ext: preview.ext,
        count: preview.count,
        isImage: preview.isImage,
        previewUrl: preview.previewDataUrl,
        startX,
        startY,
        initialP,
        prebuiltCanvas,
      });
      schedulePortalCloseAfterIngest();
    });
    const offLeave = window.vela.onNativeDragLeave?.(() => {
      clearLiveDragCard();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);
    });
    return () => {
      offPreview?.();
      offMove?.();
      offDrop?.();
      offLeave?.();
    };
  }, [
    applyNativeDragPreview,
    clearLiveDragCard,
    startWebGLGenieIngestion,
    schedulePortalCloseAfterIngest,
  ]);

  const handleDropIntoPortal = useCallback(
    async (e: ReactDragEvent) => {
      e.preventDefault();
      e.stopPropagation();
      dragDepthRef.current = 0;
      setDraggingFiles(false);
      setInDropZone(true);
      window.vela.notifyPortalDrop();

      // Tightened active commit zone: dropping below 210px cleanly cancels & closes portal
      if (e.clientY > DROP_COMMIT_MAX_Y) {
        window.vela.closePortal();
        return;
      }

      if (!activeTarget) {
        showTempStatus('Pair a nearby device first');
        window.setTimeout(() => window.vela.closePortal(), 1300);
        return;
      }

      const startX = e.clientX || Math.round(window.innerWidth * 0.5);
      const startY = Math.max(120, Math.min(360, e.clientY || 220));
      const files = Array.from(e.dataTransfer.files || []);
      const paths = window.vela.getFilePaths(files);

      if (paths.length > 0) {
        const first = files[0];
        const firstName = first?.name || paths[0].split(/[\\/]/).pop() || 'File';
        const isImg = Boolean(first && isImageFile(first));
        void startWebGLGenieIngestion({
          label: firstName,
          ext: extractUpperExt(firstName),
          count: paths.length,
          isImage: isImg,
          file: isImg ? first : undefined,
          startX,
          startY,
        });
        schedulePortalCloseAfterIngest();
        const res = await window.vela.sendFiles(activeTarget.deviceId, paths);
        if (!res.ok && res.error !== 'Cancelled') showTempStatus(res.error || 'Transfer failed');
        return;
      }

      const droppedText = e.dataTransfer.getData('text/plain')?.trim();
      if (droppedText) {
        void startWebGLGenieIngestion({
          label: droppedText.slice(0, 28),
          ext: 'TXT',
          count: 1,
          isImage: false,
          startX,
          startY,
        });
        schedulePortalCloseAfterIngest();
        const res = await window.vela.sendClipboard(activeTarget.deviceId, droppedText);
        if (!res.ok) showTempStatus(res.error || 'Clipboard send failed');
        return;
      }

      showTempStatus('Drop a local file or text');
    },
    [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]
  );

  const handlePickFiles = useCallback(async () => {
    if (!activeTarget) return;
    const res = await window.vela.pickAndSendFiles(activeTarget.deviceId);
    if (res.ok) {
      void startWebGLGenieIngestion({
        label: `Sent to ${activeTarget.name}`,
        ext: 'FILE',
        count: 1,
        isImage: false,
        startX: Math.round(window.innerWidth * 0.5),
        startY: 230,
      });
      schedulePortalCloseAfterIngest();
    } else if (res.error === 'Cancelled') {
      const latest = stateRef.current;
      if (
        latest.overlayMode === 'portal' &&
        (latest.activeOutgoing?.status === 'cancelled' ||
          latest.activeOutgoingBatch?.status === 'cancelled')
      ) {
        window.vela.closePortal();
      }
    } else if (res.error) {
      showTempStatus(res.error);
    }
  }, [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]);

  const handleClipboardSend = useCallback(async () => {
    if (!activeTarget) return;
    void startWebGLGenieIngestion({
      label: 'Clipboard',
      ext: 'CLIP',
      count: 1,
      isImage: false,
      startX: Math.round(window.innerWidth * 0.5),
      startY: 215,
    });
    schedulePortalCloseAfterIngest();
    const res = await window.vela.sendClipboard(activeTarget.deviceId);
    if (!res.ok) showTempStatus(res.error || 'Clipboard is empty');
  }, [activeTarget, showTempStatus, startWebGLGenieIngestion, schedulePortalCloseAfterIngest]);

  const handleCopyIncoming = async () => {
    const inc = state.activeIncoming;
    if (!inc) return;
    if (copiedTimerRef.current) {
      window.clearTimeout(copiedTimerRef.current);
      copiedTimerRef.current = null;
    }
    setCopiedId(inc.transferId);
    const ok = await window.vela.copyItem({
      kind: inc.kind,
      savedPath: inc.savedPath,
      text: inc.fullText || inc.textPreview,
      suppressSync: true,
    });
    if (ok) {
      copiedTimerRef.current = window.setTimeout(() => {
        copiedTimerRef.current = null;
        setCopiedId((cur) => (cur === inc.transferId ? null : cur));
      }, 1800);
    } else {
      setCopiedId((cur) => (cur === inc.transferId ? null : cur));
    }
  };

  const handleStartDragOut = (e: ReactDragEvent) => {
    e.preventDefault();
    const savedPath = state.activeIncoming?.savedPath;
    if (!savedPath) return;
    runButtonOnce(`drag:${savedPath}`, () => window.vela.startDrag(savedPath));
  };

  const handlePointerDragOutDown = (e: ReactPointerEvent) => {
    e.stopPropagation();
    if (e.button !== 0) return;
    const savedPath = state.activeIncoming?.savedPath;
    if (!savedPath) return;
    const startX = e.clientX;
    const startY = e.clientY;
    let started = false;
    const cleanup = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', cleanup);
      window.removeEventListener('pointercancel', cleanup);
    };
    const onMove = (ev: PointerEvent) => {
      if (started) return;
      if (Math.hypot(ev.clientX - startX, ev.clientY - startY) >= 4) {
        started = true;
        cleanup();
        runButtonOnce(`drag:${savedPath}`, () => window.vela.startDrag(savedPath));
      }
    };
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', cleanup);
    window.addEventListener('pointercancel', cleanup);
  };

  // Incoming card swipe-to-dismiss / live interactive deck swipe pointer handlers
  const onIncPointerDown = (e: ReactPointerEvent<HTMLDivElement>) => {
    const target = e.target as HTMLElement;
    if (target.closest('button, a, input, [draggable="true"]')) return;
    incPointerStart.current = { x: e.clientX, y: e.clientY };
    e.currentTarget.setPointerCapture(e.pointerId);
  };

  const onIncPointerMove = (e: ReactPointerEvent<HTMLDivElement>) => {
    if (!incPointerStart.current) return;
    const dx = e.clientX - incPointerStart.current.x;
    const dy = e.clientY - incPointerStart.current.y;
    if (Math.abs(dx) > 6 || Math.abs(dy) > 6) {
      const batchReceiving = state.activeIncomingBatch?.status === 'receiving';
      setIncDrag((prev) => {
        let axis: DragAxis = prev.axis;
        if (axis === 'none') {
          axis = dy < -6 && Math.abs(dy) > Math.abs(dx) ? 'y' : 'x';
        }
        if (batchReceiving) {
          return axis === 'x'
            ? { x: dx, y: 0, axis: 'x', active: true }
            : { x: 0, y: Math.min(16, dy), axis: 'y', active: true };
        }
        return { x: dx, y: Math.min(24, dy), axis, active: true };
      });
    }
  };

  const onIncPointerUp = () => {
    if (!incPointerStart.current) return;
    incPointerStart.current = null;
    if (!incDrag.active) return;
    const batch = state.activeIncomingBatch;
    if (batch && batch.status === 'receiving') {
      const queue = batch.items.filter(
        (it) =>
          (it.status === 'receiving' || it.status === 'queued' || it.status === 'peeling') &&
          it.transferId !== flyingOutCard?.item.transferId
      );
      const activeItem = queue[0];
      if (incDrag.axis === 'x' && Math.abs(incDrag.x) > SKIP_SWIPE_THRESHOLD_PX && activeItem) {
        const startX = incDrag.x;
        const dir: 1 | -1 = startX >= 0 ? 1 : -1;
        const humanIdx = Math.min(
          batch.totalFiles,
          Math.max(1, batch.completedCount + (batch.skippedCount || 0) + 1)
        );
        // Zero blank frame / zero jump: detach flying front card while card #2 stays anchored at scale 1, y=0!
        if (flyoutTimerRef.current) window.clearTimeout(flyoutTimerRef.current);
        setFlyingOutCard({ item: activeItem, humanIndex: humanIdx, startX, dir, launched: false });
        setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
        requestAnimationFrame(() => {
          setFlyingOutCard((cur) =>
            cur && cur.item.transferId === activeItem.transferId ? { ...cur, launched: true } : cur
          );
        });
        flyoutTimerRef.current = window.setTimeout(() => {
          flyoutTimerRef.current = null;
          setFlyingOutCard(null);
        }, 210);
        void window.vela.skipIncomingBatchItem(batch.batchId, activeItem.transferId);
        return;
      }
      if (incDrag.axis === 'y' && incDrag.y < -MINIMIZE_SWIPE_UP_PX) {
        // Swipe UP on active receiving batch immediately minimizes into Celestial Perimeter Pill (never cancels!)
        setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
        setIncomingMinimized(true);
        return;
      }
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      return;
    }
    const singleReceiving = Boolean(
      !state.activeIncomingBatch &&
        state.activeIncoming &&
        state.activeIncoming.status === 'receiving'
    );
    if (singleReceiving && incDrag.y < -MINIMIZE_SWIPE_UP_PX) {
      // Swipe UP on active receiving single file immediately minimizes into Celestial Perimeter Pill (never cancels!)
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
      setIncomingMinimized(true);
      return;
    }
    if (incDrag.y < -52 || Math.abs(incDrag.x) > 108) {
      triggerIncomingWarpDismiss();
    } else {
      setIncDrag({ x: 0, y: 0, axis: 'none', active: false });
    }
  };

  const incoming = state.activeIncoming;
  const incomingBatch = state.activeIncomingBatch;
  const outgoing = state.activeOutgoing;
  const outgoingBatch = state.activeOutgoingBatch;
  const incomingPair =
    state.pendingPairRequest?.direction === 'incoming' ? state.pendingPairRequest : null;
  const incomingGuest = !incomingPair ? state.pendingGuestRequest : null;

  // Seamless Small-File Outgoing Portal Polish (<= 8 MB & not minimized):
  // Keep Celestial Portal dome continuously open from drop through "Sent" -> swallow -> single collapse!
  const keepSmallOutgoingPortalOpen = Boolean(
    !outgoingMinimized &&
      !incoming &&
      !incomingBatch &&
      !incomingPair &&
      !incomingGuest &&
      outSwallowPhase !== 'beat3-collapse' &&
      ((outgoingBatch &&
        outgoingBatch.totalBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES &&
        (outgoingBatch.status === 'sending' ||
          ((outgoingBatch.status === 'complete' ||
            outgoingBatch.status === 'cancelled' ||
            outgoingBatch.status === 'error') &&
            dismissedOutBatchId !== outgoingBatch.batchId))) ||
        (outgoing &&
          !outgoingBatch &&
          outgoing.sizeBytes <= SMALL_OUTGOING_PORTAL_MAX_BYTES &&
          (outgoing.status === 'sending' ||
            ((outgoing.status === 'complete' ||
              outgoing.status === 'cancelled' ||
              outgoing.status === 'error') &&
              dismissedOutId !== outgoing.transferId))))
  );

  const shaderMode =
    state.overlayMode === 'portal'
      ? 'portal'
      : swallowPhase === 'swallowing' ||
          outSwallowPhase === 'beat1-portal' ||
          outSwallowPhase === 'beat2-swallow'
        ? 'capsule'
        : isMinimized || swallowPhase === 'collapsing' || outSwallowPhase === 'beat3-collapse'
          ? 'idle'
          : keepSmallOutgoingPortalOpen ||
              state.overlayMode === 'capsule' ||
              incomingPair ||
              incomingGuest ||
              incomingBatch
            ? 'capsule'
            : 'idle';

  // Idle GPU release: omit WebGL2 canvas completely when overlay is idle & settled,
  // mount synchronously on first active frame, and keep alive 1400ms for smooth collapse exhale.
  const isOverlayShaderNeeded = Boolean(
    shaderMode !== 'idle' ||
      state.overlayMode !== 'idle' ||
      draggingFiles ||
      genieCard !== null ||
      ingestStage !== 'idle' ||
      swallowPhase !== 'idle' ||
      outSwallowPhase !== 'idle' ||
      state.incomingClosing ||
      incoming ||
      incomingBatch ||
      outgoing ||
      outgoingBatch ||
      incomingPair ||
      incomingGuest ||
      state.demoIngest
  );

  useEffect(() => {
    if (isOverlayShaderNeeded) {
      setShaderKeepAlive(true);
      return;
    }
    if (!shaderKeepAlive) return;
    const timer = window.setTimeout(() => setShaderKeepAlive(false), 1400);
    return () => window.clearTimeout(timer);
  }, [isOverlayShaderNeeded, shaderKeepAlive]);

  const shouldMountPortalShader = isOverlayShaderNeeded || shaderKeepAlive;

  const portalDimmedByCancelZone = state.overlayMode === 'portal' && draggingFiles && !inDropZone;

  const incUpRatio = incDrag.y < 0 ? Math.min(1, Math.abs(incDrag.y) / 145) : 0;
  const incSideRatio = Math.min(1, Math.abs(incDrag.x) / 230);
  const incCardStyle: CSSProperties =
    swallowPhase !== 'idle' || incPhase === 'genie-in'
      ? {}
      : incDrag.active
        ? {
            transform: `translate(${incDrag.x}px, ${incDrag.y}px) perspective(680px) rotateX(${incUpRatio * 18}deg) scaleX(${1 - incUpRatio * 0.34}) scaleY(${1 - incUpRatio * 0.16})`,
            opacity: Math.max(0.3, 1 - incUpRatio * 0.4 - incSideRatio * 0.42),
            transition: 'none',
          }
        : {};

  // Outer batch wrapper ONLY responds to upward swipe (never horizontal dragX or fade!)
  const batchWrapStyle: CSSProperties =
    swallowPhase !== 'idle' || incPhase === 'genie-in'
      ? {}
      : incDrag.active && incDrag.axis === 'y' && incDrag.y < 0
        ? {
            transform: `translate3d(0, ${incDrag.y}px, 0) perspective(680px) rotateX(${incUpRatio * 18}deg) scaleX(${1 - incUpRatio * 0.34}) scaleY(${1 - incUpRatio * 0.16})`,
            opacity: Math.max(0.32, 1 - incUpRatio * 0.38),
            transition: 'none',
          }
        : {};

  const incCardPhaseClass =
    swallowPhase !== 'idle' || state.incomingClosing
      ? 'is-genie-proxy is-closing'
      : incPhase === 'settled'
        ? 'is-settled is-revealed'
        : incPhase === 'genie-in'
          ? 'is-genie-proxy'
          : 'is-portal-hidden';

  const themeMode = state.isDarkTheme ? 'dark' : 'light';

  return (
    <div
      className={`overlay-root ${state.captureBackdrop ? 'is-capture-backdrop' : ''}`}
      data-theme={themeMode}
    >
      {/* Dynamic SVG concave arch clip-mask + shared starlight-cyan progress gradient */}
      <svg className="concave-arch-svg-defs" width="0" height="0" aria-hidden="true">
        <defs>
          <clipPath id="concave-arch-clip" clipPathUnits="objectBoundingBox">
            <path d={concaveArchClipPath} />
          </clipPath>
          <linearGradient id="island-ring-grad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#F5F7FA" />
            <stop offset="55%" stopColor="#E2E8F0" />
            <stop offset="100%" stopColor="#CBD5E1" />
          </linearGradient>
          <linearGradient id="perimeter-pill-grad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#F5F7FA" />
            <stop offset="55%" stopColor="#E2E8F0" />
            <stop offset="100%" stopColor="#CBD5E1" />
          </linearGradient>
        </defs>
      </svg>

      {shouldMountPortalShader && (
        <PortalShaderCanvas
          mode={shaderMode}
          pointerX={state.overlayMode === 'portal' ? pointerX : 0.5}
          pull={portalPull}
          ingestPulse={ingestPulse}
          genieCard={genieCard}
          liveDragRef={liveDragCardRef}
          liveDragWake={liveDragWake}
          className={`portal-shader-canvas ${portalDimmedByCancelZone ? 'is-cancel-retract' : ''}`}
        />
      )}

      <PortalDropZone
        overlayMode={state.overlayMode}
        draggingFiles={draggingFiles}
        inDropZone={inDropZone}
        portalDimmedByCancelZone={portalDimmedByCancelZone}
        ingestStage={ingestStage}
        hasGenieCard={Boolean(genieCard)}
        activeTarget={activeTarget}
        statusMessage={statusMessage}
        proximityLockedDeviceId={state.proximityLockedDeviceId}
        onlinePairedTargets={onlinePairedTargets}
        onSetInDropZone={setInDropZone}
        onSetDraggingFiles={setDraggingFiles}
        onDropIntoPortal={(e) => void handleDropIntoPortal(e)}
        onPickFiles={() => void handlePickFiles()}
        onClipboardSend={() => void handleClipboardSend()}
      />

      <PairApprovalCards
        incomingPair={incomingPair}
        incomingGuest={incomingGuest}
        pairCardRef={pairCardRef}
        pairRespondedRef={pairRespondedRef}
        guestRespondedRef={guestRespondedRef}
        onReportInteractiveRects={reportInteractiveRects}
      />

      {!incomingPair && !incomingGuest && (
        <MirroredNotificationCards
          notifications={state.mirroredNotifications ?? []}
          stackRef={notifStackRef}
          onReportInteractiveRects={reportInteractiveRects}
        />
      )}

      <RemoteDesktopBanner
        remoteDesktop={state.remoteDesktop}
        bannerRef={remoteBannerRef}
        onReportInteractiveRects={reportInteractiveRects}
      />

      {/* v12 CELESTIAL PERIMETER PILL (LEFT-OF-CENTER 26px MINIMIZED RECEIVING PILL, PORTAL CLOSED) */}
      {isMinimized &&
        !incomingPair &&
        (() => {
          if (incomingBatch && incomingBatch.status === 'receiving') {
            const queue = incomingBatch.items.filter(
              (it) => it.status === 'peeling' || it.status === 'receiving' || it.status === 'queued'
            );
            const activeItem =
              queue[0] ?? incomingBatch.items[incomingBatch.currentIndex] ?? incomingBatch.items[0];
            const activeHumanIndex = Math.min(
              incomingBatch.totalFiles,
              Math.max(1, incomingBatch.completedCount + (incomingBatch.skippedCount || 0) + 1)
            );
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={incomingBatch.pct}
                label={`${activeHumanIndex}/${incomingBatch.totalFiles} · ${incomingBatch.pct}%`}
                thumbBase64={activeItem?.thumbBase64}
                isImage={activeItem?.kind === 'image'}
                onExpand={handleExpandFromPerimeterPill}
              />
            );
          }
          if (incoming && incoming.status === 'receiving') {
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={incoming.pct}
                label={`${incoming.pct}%`}
                thumbBase64={incoming.thumbBase64}
                isImage={incoming.kind === 'image'}
                onExpand={handleExpandFromPerimeterPill}
              />
            );
          }
          return null;
        })()}

      {/* v12.1 CELESTIAL PERIMETER PILL FOR ACTIVE OUTGOING TRANSFERS */}
      {isOutgoingMinimized &&
        !isMinimized &&
        !incomingPair &&
        (() => {
          if (outgoingBatch && outgoingBatch.status === 'sending') {
            const activeIdx = Math.min(outgoingBatch.totalFiles, outgoingBatch.currentIndex + 1);
            const label =
              outgoingBatch.totalFiles > 1
                ? `${activeIdx}/${outgoingBatch.totalFiles} · ${outgoingBatch.pct}%`
                : `${outgoingBatch.pct}%`;
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={outgoingBatch.pct}
                label={label}
                isImage={false}
                isOutgoing
                onExpand={handleExpandOutgoingFromPerimeterPill}
              />
            );
          }
          if (outgoing && outgoing.status === 'sending') {
            return (
              <CelestialPerimeterPill
                pillRef={perimeterPillRef}
                pct={outgoing.pct}
                label={`${outgoing.pct}%`}
                isImage={false}
                isOutgoing
                onExpand={handleExpandOutgoingFromPerimeterPill}
              />
            );
          }
          return null;
        })()}

      {/* v9 CELESTIAL LIQUID ISLAND — RECEIVING BATCH & SUMMARY */}
      {incomingBatch && !incomingPair && !isMinimized && (
        <IncomingBatchIsland
          incomingBatch={incomingBatch}
          batchDeckRef={batchDeckRef}
          incPhase={incPhase}
          swallowPhase={swallowPhase}
          incDrag={incDrag}
          demoSwipeX={state.demoSwipeX}
          flyingOutCard={flyingOutCard}
          batchWrapStyle={batchWrapStyle}
          incCardStyle={incCardStyle}
          incCardPhaseClass={incCardPhaseClass}
          incomingClosing={state.incomingClosing}
          incomingAutoDismissMs={state.incomingAutoDismissMs}
          cursorOverCard={state.cursorOverCard}
          onIncPointerDown={onIncPointerDown}
          onIncPointerMove={onIncPointerMove}
          onIncPointerUp={onIncPointerUp}
          runButtonOnce={runButtonOnce}
          triggerIncomingWarpDismiss={triggerIncomingWarpDismiss}
        />
      )}

      {/* v9 CELESTIAL LIQUID ISLAND — SINGLE-FILE COMPLETED / RECEIVING (340x66px, v7 4-beat Genie Unfurl) */}
      {incoming && !incomingBatch && !incomingPair && !isMinimized && (
        <IncomingSingleIsland
          incoming={incoming}
          capsuleRef={capsuleRef}
          incPhase={incPhase}
          swallowPhase={swallowPhase}
          incCardStyle={incCardStyle}
          incCardPhaseClass={incCardPhaseClass}
          copiedId={copiedId}
          incomingClosing={state.incomingClosing}
          incomingAutoDismissMs={state.incomingAutoDismissMs}
          cursorOverCard={state.cursorOverCard}
          incDragActive={incDrag.active}
          onReportInteractiveRects={reportInteractiveRects}
          onIncPointerDown={onIncPointerDown}
          onIncPointerMove={onIncPointerMove}
          onIncPointerUp={onIncPointerUp}
          onPointerDragOutDown={handlePointerDragOutDown}
          onStartDragOut={handleStartDragOut}
          onCopyIncoming={() => void handleCopyIncoming()}
          runButtonOnce={runButtonOnce}
          triggerIncomingWarpDismiss={triggerIncomingWarpDismiss}
        />
      )}

      <OutgoingIsland
        outgoingBatch={outgoingBatch}
        outgoing={outgoing}
        overlayMode={state.overlayMode}
        isOutgoingMinimized={isOutgoingMinimized}
        hasIncomingOverlay={Boolean(incoming || incomingBatch || incomingPair)}
        outSwallowPhase={outSwallowPhase}
        dismissedOutBatchId={dismissedOutBatchId}
        dismissedOutId={dismissedOutId}
        outgoingBatchRef={outgoingBatchRef}
        outgoingRef={outgoingRef}
        outBatchPointerStart={outBatchPointerStart}
        outPointerStart={outPointerStart}
        outBatchDrag={outBatchDrag}
        outDrag={outDrag}
        setOutBatchDrag={setOutBatchDrag}
        setOutDrag={setOutDrag}
        setOutgoingMinimized={setOutgoingMinimized}
        triggerOutgoingBatchSwallowDismiss={triggerOutgoingBatchSwallowDismiss}
        triggerOutgoingSmoothDismiss={triggerOutgoingSmoothDismiss}
        runButtonOnce={runButtonOnce}
      />

      {/* WHISPER-QUIET PASSIVE CLIPBOARD / PAIRING SYNC PILL */}
      {state.passiveNotice &&
        state.overlayMode === 'idle' &&
        !incoming &&
        !incomingBatch &&
        !outgoingBatch &&
        !incomingPair && (
          <div key={state.passiveNotice.id} className="hmos-passive-pill celestial-island">
            <Clipboard size={12} />
            <span>{state.passiveNotice.text}</span>
          </div>
        )}
    </div>
  );
}
