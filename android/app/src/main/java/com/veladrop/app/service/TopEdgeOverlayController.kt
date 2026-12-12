package com.veladrop.app.service

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.veladrop.app.VelaApp
import com.veladrop.app.QuickBeamSheetActivity
import com.veladrop.app.data.AutoMinimizeGate
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.PassiveClipBanner
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.ProximityNearbyBanner
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.IncomingBatchState
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PendingPairRequest
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.IncomingAuroraCapsule
import com.veladrop.app.ui.components.IncomingBatchDeckCapsule
import com.veladrop.app.ui.components.IncomingPerimeterPillOverlayContent
import com.veladrop.app.ui.components.OutgoingBatchPortalOverlay
import com.veladrop.app.ui.components.OutgoingPerimeterPillOverlayContent
import com.veladrop.app.ui.components.PassiveClipboardPill
import com.veladrop.app.ui.components.ProximityNearbyPill
import com.veladrop.app.ui.components.SEND_IMPACT_DELAY_MS
import com.veladrop.app.ui.components.SEND_IMPACT_INGEST_MS
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_MS
import com.veladrop.app.ui.components.SEND_PORTAL_HOLD_MS
import com.veladrop.app.ui.components.SEND_VACUUM_TOTAL_MS
import com.veladrop.app.ui.components.SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES
import com.veladrop.app.ui.components.TopEdgeSuperPortal
import com.veladrop.app.ui.components.archPocketClipShape
import com.veladrop.app.ui.components.celestialIslandSurface
import com.veladrop.app.ui.components.evaluatePortalIngestionPose
import com.veladrop.app.ui.shaders.CARD_HALO_PAD_DP
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.PortalForegroundLipOverlay
import com.veladrop.app.ui.shaders.WhitePearlPortalDomeCanvas
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.evaluateLiquidCardIn
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import com.veladrop.app.ui.theme.VelaTheme
import com.veladrop.app.ui.theme.HmosTheme
import com.veladrop.app.util.CelestialSfx
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.pow

/**
 * Manages:
 * 1) Global Top-Edge Cross-App Drag-and-Drop Overlay (TYPE_APPLICATION_OVERLAY + View.OnDragListener)
 *    using the canonical VelaRepository.sortTargetDevices order + measured pill hit-testing
 *    + visible shrink-to-portal warped drop-card over Gallery / any app.
 * 2) Always-On-Top HMOS NEXT Receiver Portal + Emerging Card Overlay with unhurried 420ms close.
 * 3) Whisper-quiet click-through frosted pill for passive clipboard sync.
 */
class TopEdgeOverlayController(
    private val app: VelaApp,
    private val scope: CoroutineScope,
) {
    private val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var dragRoot: FrameLayout? = null
    private var dragComposeView: ComposeView? = null
    private var dragLifecycle: OverlayLifecycleOwner? = null
    private val dragBubbleCenters = ConcurrentHashMap<String, Float>()
    private var dragActive by mutableStateOf(false)
    private var dragPortalVisible by mutableStateOf(false)
    private var dragClosing by mutableStateOf(false)
    private var dragProximity by mutableFloatStateOf(0f)
    private var dragHoveredDeviceId by mutableStateOf<String?>(null)
    private var dragWaveKey by mutableIntStateOf(0)
    private var dragDropAnim by mutableStateOf(false)
    private var dragDropThumb by mutableStateOf<Bitmap?>(null)
    private var dragDropOriginX by mutableFloatStateOf(0.5f)
    private var dragDropOriginY by mutableFloatStateOf(0.45f)
    private var dragDropTargetX by mutableFloatStateOf(0.5f)
    private var dragResetJob: Job? = null

    private var edgeHandleView: FrameLayout? = null

    private var incomingView: ComposeView? = null
    private var incomingLifecycle: OverlayLifecycleOwner? = null
    private var perimeterPillView: ComposeView? = null
    private var perimeterPillLifecycle: OverlayLifecycleOwner? = null
    private var incomingObserveJob: Job? = null
    private var autoDismissJob: Job? = null
    private var autoMinimizeJob: Job? = null
    private val incomingMinimizeGate = AutoMinimizeGate()
    private var incomingInteracting by mutableStateOf(false)
    private var incomingClosing by mutableStateOf(false)
    private var incomingMinimized by mutableStateOf(false)
    private var incomingMinimizing by mutableStateOf(false)
    private var incomingExpandNonce by mutableIntStateOf(0)
    private var lastIncomingId: String? = null
    private var lastCompletedId: String? = null

    private var clipPillView: ComposeView? = null
    private var clipPillLifecycle: OverlayLifecycleOwner? = null
    private var clipObserveJob: Job? = null

    private var proximityPillView: ComposeView? = null
    private var proximityPillLifecycle: OverlayLifecycleOwner? = null
    private var proximityObserveJob: Job? = null

    private var pairView: ComposeView? = null
    private var pairLifecycle: OverlayLifecycleOwner? = null
    private var pairObserveJob: Job? = null

    private var guestView: ComposeView? = null
    private var guestLifecycle: OverlayLifecycleOwner? = null
    private var guestObserveJob: Job? = null

    private var outgoingBatchView: ComposeView? = null
    private var outgoingBatchLifecycle: OverlayLifecycleOwner? = null
    private var outgoingPerimeterPillView: ComposeView? = null
    private var outgoingPerimeterPillLifecycle: OverlayLifecycleOwner? = null
    private var outgoingBatchObserveJob: Job? = null
    private var outgoingAutoMinimizeJob: Job? = null
    private val outgoingMinimizeGate = AutoMinimizeGate()
    private var lastActiveOutgoingBatch by mutableStateOf<OutgoingBatchState?>(null)
    private var outgoingBatchClosing by mutableStateOf(false)
    private var outgoingMinimized by mutableStateOf(false)
    private var outgoingMinimizing by mutableStateOf(false)
    private var outgoingInteracting by mutableStateOf(false)
    private var outgoingExpandNonce by mutableIntStateOf(0)
    private var activeOutgoingDemoStage by mutableStateOf<String?>(null)

    fun setOutgoingDemoStage(stage: String?) {
        mainHandler.post { activeOutgoingDemoStage = stage }
    }

    fun requestMinimizeIncomingNow() {
        mainHandler.post {
            val b = app.repository.activeIncomingBatch.value
            val s = app.repository.activeIncoming.value
            if ((b != null && !b.finished) || (b == null && s != null && !s.completed)) {
                lastIncomingId = b?.batchId ?: s?.transferId
                autoMinimizeJob?.cancel()
                autoMinimizeJob = null
                incomingMinimizeGate.disarm()
                incomingMinimizing = false
                incomingMinimized = true
                incomingInteracting = false
                removeIncomingViewOnly()
                ensurePerimeterPillOverlay()
            }
        }
    }

    fun requestMinimizeOutgoingNow() {
        mainHandler.post {
            val b = app.repository.activeOutgoingBatch.value
            if (b != null && !b.completed && b.shouldShowFloatingOverlay && !app.repository.mainActivityVisible.value) {
                lastActiveOutgoingBatch = b
                outgoingAutoMinimizeJob?.cancel()
                outgoingAutoMinimizeJob = null
                outgoingMinimizeGate.disarm()
                outgoingMinimizing = false
                outgoingMinimized = true
                outgoingInteracting = false
                removeOutgoingBatchViewOnly()
                ensureOutgoingPerimeterPillOverlay()
            }
        }
    }

    fun start() {
        mainHandler.post {
            ensureGlobalDragCatcher()
            ensureEdgeBeamHandle()
        }
        incomingObserveJob?.cancel()
        incomingObserveJob = scope.launch {
            combine(
                app.repository.activeIncoming,
                app.repository.activeIncomingBatch,
            ) { single, batch -> single to batch }
                .collectLatest { (single, batch) ->
                    mainHandler.post { syncIncomingSurface(single, batch) }
                }
        }
        outgoingBatchObserveJob?.cancel()
        outgoingBatchObserveJob = scope.launch {
            combine(
                app.repository.activeOutgoingBatch,
                app.repository.mainActivityVisible,
            ) { batch, mainVisible -> batch to mainVisible }
                .collectLatest { (batch, mainVisible) ->
                    mainHandler.post { syncOutgoingBatchOverlay(batch, mainVisible) }
                }
        }
        clipObserveJob?.cancel()
        clipObserveJob = scope.launch {
            app.repository.passiveClipBanner.collectLatest { banner ->
                mainHandler.post { syncPassiveClipPill(banner) }
            }
        }
        proximityObserveJob?.cancel()
        proximityObserveJob = scope.launch {
            app.repository.proximityNearbyBanner.collectLatest { banner ->
                mainHandler.post { syncProximityNearbyPill(banner) }
            }
        }
        pairObserveJob?.cancel()
        pairObserveJob = scope.launch {
            app.repository.pendingPairRequest.collectLatest { req ->
                mainHandler.post { syncPairRequestOverlay(req) }
            }
        }
        guestObserveJob?.cancel()
        guestObserveJob = scope.launch {
            app.repository.pendingGuestRequest.collectLatest { req ->
                mainHandler.post { syncGuestRequestOverlay(req) }
            }
        }
    }

    fun refreshOverlayPermission() {
        mainHandler.post {
            ensureGlobalDragCatcher()
            ensureEdgeBeamHandle()
            syncIncomingSurface(
                app.repository.activeIncoming.value,
                app.repository.activeIncomingBatch.value,
            )
            syncOutgoingBatchOverlay(
                app.repository.activeOutgoingBatch.value,
                app.repository.mainActivityVisible.value,
            )
            syncPassiveClipPill(app.repository.passiveClipBanner.value)
            syncProximityNearbyPill(app.repository.proximityNearbyBanner.value)
            syncPairRequestOverlay(app.repository.pendingPairRequest.value)
            syncGuestRequestOverlay(app.repository.pendingGuestRequest.value)
        }
    }

    fun stop() {
        incomingObserveJob?.cancel()
        outgoingBatchObserveJob?.cancel()
        clipObserveJob?.cancel()
        proximityObserveJob?.cancel()
        pairObserveJob?.cancel()
        guestObserveJob?.cancel()
        autoDismissJob?.cancel()
        autoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob?.cancel()
        dragResetJob?.cancel()
        mainHandler.post {
            removeDragOverlay()
            removeEdgeBeamHandle()
            removeIncomingOverlay()
            removeOutgoingBatchOverlay()
            removePassiveClipPill()
            removeProximityNearbyPill()
            removePairOverlay()
            removeGuestOverlay()
        }
    }

    private fun canDraw(): Boolean = Settings.canDrawOverlays(app)

    /**
     * Zero-Compose Idle Drag Catcher:
     * Mounts ONLY a lightweight native 18dp FrameLayout drag listener while idle (ZERO ComposeView,
     * ZERO Recomposer, ZERO Skia/RenderThread overlay surface). The Compose portal is lazily attached
     * on ACTION_DRAG_STARTED and disposed completely when drag collapses back to idle.
     */
    private fun ensureGlobalDragCatcher() {
        if (!canDraw() || dragRoot != null) return
        runCatching {
            val density = app.resources.displayMetrics.density
            val container = FrameLayout(app).apply {
                setOnDragListener { view, event -> handleGlobalDragEvent(view, event) }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (18 * density).toInt(),
                touchable = true,
            )
            wm.addView(container, params)
            dragRoot = container
            Log.i(TAG, "Native zero-Compose top-edge drag catcher attached")
        }.onFailure {
            Log.w(TAG, "Failed attaching global drag catcher: ${it.message}")
        }
    }

    private fun attachDragComposePortal() {
        val container = dragRoot ?: return
        if (dragComposeView != null) return
        runCatching {
            val density = app.resources.displayMetrics.density
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            container.setViewTreeLifecycleOwner(owner)
            container.setViewTreeSavedStateRegistryOwner(owner)
            container.setViewTreeViewModelStoreOwner(owner)
            val composeView = ComposeView(app).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val palette = HmosTheme.colors
                        val allDevices by app.repository.devices.collectAsState()
                        val activeTargetId by app.repository.activeTargetId.collectAsState()
                        val peers = remember(allDevices, activeTargetId) {
                            val sorted = VelaRepository.sortPairedTargetDevices(allDevices, app.config.deviceId)
                            if (activeTargetId == null) sorted
                            else sorted.sortedByDescending { it.deviceId == activeTargetId }
                        }
                        val suctionProgress = remember { Animatable(0f) }
                        val ingestProgress = remember { Animatable(0f) }
                        val impactPull = remember { Animatable(0f) }
                        var overlaySize by remember { mutableStateOf(IntSize(1080, 900)) }

                        val shaderTime = rememberShaderTime(
                            active = dragActive || dragDropAnim || dragClosing,
                        )

                        // 3-Phase Causal Global Drag-Drop Send:
                        // 0–70ms Anticipation + 70–520ms Exponential Gravitational Vacuum + Cosine S-Curve Genie pinch
                        // ~280–980ms Delayed impact uIngest + gentle concave arch lip tug, holding open to ~1020ms
                        LaunchedEffect(dragWaveKey) {
                            if (dragWaveKey > 0) {
                                suctionProgress.snapTo(0f)
                                ingestProgress.snapTo(0f)
                                impactPull.snapTo(0f)
                                launch {
                                    suctionProgress.animateTo(
                                        targetValue = 1f,
                                        animationSpec = tween(SEND_VACUUM_TOTAL_MS, easing = LinearEasing),
                                    )
                                }
                                delay(SEND_IMPACT_DELAY_MS)
                                launch {
                                    impactPull.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
                                    impactPull.animateTo(0.24f, tween(560, easing = FastOutSlowInEasing))
                                }
                                ingestProgress.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(SEND_IMPACT_INGEST_MS, easing = LinearEasing),
                                )
                                delay((SEND_PORTAL_HOLD_MS - SEND_IMPACT_DELAY_MS - SEND_IMPACT_INGEST_MS).coerceAtLeast(20L))
                                ingestProgress.snapTo(0f)
                                impactPull.snapTo(0f)
                            }
                        }

                        val dropPull = if (dragDropAnim) {
                            if (impactPull.value > 0.01f) {
                                (0.40f + 0.60f * impactPull.value).coerceIn(0f, 1f)
                            } else {
                                (0.42f + 0.16f * suctionProgress.value).coerceIn(0f, 1f)
                            }
                        } else {
                            dragProximity * 0.72f
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { overlaySize = it },
                        ) {
                            TopEdgeSuperPortal(
                                visible = (dragActive && dragPortalVisible) || dragDropAnim,
                                devices = peers,
                                hoveredDeviceId = dragHoveredDeviceId,
                                proximity = if (dragDropAnim) 1f else dragProximity,
                                pull = dropPull,
                                ingest = if (dragDropAnim) ingestProgress.value else 0f,
                                subtitle = "Drop into portal",
                                onBubbleCenterMeasured = { id, cx, _ ->
                                    dragBubbleCenters[id] = cx
                                },
                            )

                            if (dragDropAnim && suctionProgress.value < 0.998f && overlaySize.width > 4) {
                                val archMetrics = computePortalArchMetrics(
                                    portalHeightPx = PORTAL_CANVAS_HEIGHT_DP * density,
                                    expand = 1f,
                                    pull = dropPull,
                                    ingest = ingestProgress.value,
                                )
                                val pose = evaluatePortalIngestionPose(
                                    rawProgress = suctionProgress.value,
                                    origin = Offset(
                                        dragDropOriginX * overlaySize.width,
                                        dragDropOriginY * overlaySize.height,
                                    ),
                                    mouthCenter = Offset(
                                        overlaySize.width * 0.5f,
                                        archMetrics.archPeakPx - 14f * density,
                                    ),
                                    density = density,
                                )
                                val cardShape = RoundedCornerShape(20.dp)
                                val halfCardPx = 42f * density
                                val rimBrush = Brush.verticalGradient(
                                    listOf(
                                        androidx.compose.ui.graphics.Color(0xFFF5F7FA)
                                            .copy(alpha = (0.75f + 0.25f * pose.rimGlowAlpha).coerceIn(0f, 1f)),
                                        androidx.compose.ui.graphics.Color(0xFFCBD5E1)
                                            .copy(alpha = (0.45f + 0.55f * pose.rimGlowAlpha).coerceIn(0f, 1f)),
                                    ),
                                )

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(
                                            archPocketClipShape(
                                                archPeakPx = archMetrics.archPeakPx,
                                                archCurvePx = archMetrics.archCurvePx,
                                                spanFraction = archMetrics.spanFraction,
                                            ),
                                        ),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .graphicsLayer {
                                                translationX = pose.x - halfCardPx
                                                translationY = pose.y - halfCardPx
                                                scaleX = pose.scaleX
                                                scaleY = pose.scaleY
                                                rotationZ = pose.rotationDeg
                                                alpha = pose.alpha
                                            },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .portalCardWarp(
                                                    warp = pose.warp,
                                                    anchorX = pose.anchorX,
                                                    blurPx = pose.blurPx,
                                                    timeProvider = { shaderTime.value },
                                                )
                                                .size(84.dp)
                                                .clip(cardShape)
                                                .background(palette.liquidGlassTop)
                                                .border(
                                                    (1.0f + 1.1f * pose.rimGlowAlpha).dp,
                                                    rimBrush,
                                                    cardShape,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            val bmp = dragDropThumb
                                            if (bmp != null) {
                                                Image(
                                                    bitmap = bmp.asImageBitmap(),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Rounded.Description,
                                                    contentDescription = null,
                                                    tint = palette.accent,
                                                    modifier = Modifier.size(30.dp),
                                                )
                                            }
                                            if (pose.glowAlpha > 0.01f) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            Brush.verticalGradient(
                                                                listOf(
                                                                    androidx.compose.ui.graphics.Color(0xFFF5F7FA)
                                                                        .copy(alpha = pose.glowAlpha),
                                                                    androidx.compose.ui.graphics.Color(0xFFCBD5E1)
                                                                        .copy(alpha = pose.glowAlpha * 0.65f),
                                                                ),
                                                            ),
                                                        ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            container.addView(composeView)
            owner.onResume()
            dragComposeView = composeView
            dragLifecycle = owner
        }.onFailure {
            Log.w(TAG, "Failed attaching lazy drag Compose portal: ${it.message}")
        }
    }

    private fun detachDragComposePortal() {
        dragDropThumb = null
        dragBubbleCenters.clear()
        dragComposeView?.let { v ->
            runCatching { v.disposeComposition() }
        }
        dragRoot?.let { root ->
            runCatching { root.removeAllViews() }
            runCatching { root.setViewTreeLifecycleOwner(null) }
            runCatching { root.setViewTreeSavedStateRegistryOwner(null) }
            runCatching { root.setViewTreeViewModelStoreOwner(null) }
        }
        dragLifecycle?.onDestroy()
        dragComposeView = null
        dragLifecycle = null
    }

    private fun disposeComposeOverlay(view: ComposeView?, lifecycle: OverlayLifecycleOwner?) {
        view?.let { v ->
            runCatching { v.disposeComposition() }
            runCatching { wm.removeViewImmediate(v) }
        }
        lifecycle?.onDestroy()
    }

    private fun handleGlobalDragEvent(view: View, event: DragEvent): Boolean {
        val peers = app.repository.targetDevices()
        val density = app.resources.displayMetrics.density
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                dragResetJob?.cancel()
                dragDropAnim = false
                dragClosing = false
                dragDropThumb = null
                dragActive = true
                dragPortalVisible = true
                dragProximity = 0.22f
                dragHoveredDeviceId = null
                attachDragComposePortal()
                app.haptics.portalPull()
                app.sfxPlayer.play(CelestialSfx.PORTAL_OPEN)
                val stripPx = (230 * density).toInt()
                updateDragWindowBounds(
                    width = WindowManager.LayoutParams.MATCH_PARENT,
                    height = stripPx,
                )
                true
            }
            DragEvent.ACTION_DRAG_ENTERED -> {
                if (dragActive) {
                    dragPortalVisible = true
                }
                true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                if (dragActive && !dragDropAnim) {
                    dragHoveredDeviceId = null
                    dragProximity = 0f
                    dragPortalVisible = false
                }
                true
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                val commitMaxPx = 170f * density
                if (event.y <= commitMaxPx) {
                    dragPortalVisible = true
                    dragProximity = ((commitMaxPx - event.y) / (commitMaxPx * 0.78f)).coerceIn(0.45f, 1f)
                    if (peers.isNotEmpty() && view.width > 0) {
                        val nextId = resolveHoveredPeerId(event.x, view.width, peers)
                        if (nextId != dragHoveredDeviceId) {
                            dragHoveredDeviceId = nextId
                            app.haptics.hoverTick()
                        }
                    }
                } else {
                    // Pulled below 170dp commit zone: immediately disarm & retract portal for instant cancel feedback
                    dragHoveredDeviceId = null
                    dragProximity = ((230f * density - event.y) / (60f * density) * 0.25f).coerceIn(0f, 0.25f)
                }
                true
            }
            DragEvent.ACTION_DROP -> {
                val inCommitZone = event.y <= 170f * density
                val resolvedId = if (inCommitZone) {
                    dragHoveredDeviceId ?: if (peers.isNotEmpty() && view.width > 0) {
                        resolveHoveredPeerId(event.x, view.width, peers)
                    } else null
                } else null
                val chosen = resolvedId?.let { id -> peers.firstOrNull { it.deviceId == id } }
                val clip = event.clipData
                if (inCommitZone && chosen != null && clip != null) {
                    val dragPerms = app.requestDragPermissions(event)
                    val (staged, sentAnything) = try {
                        dispatchClipDataSynchronously(clip, chosen)
                    } finally {
                        runCatching { dragPerms?.release() }
                    }
                    if (!sentAnything) {
                        app.showToast("Source app blocked direct drag. Use Share -> Vela")
                        dragHoveredDeviceId = null
                        smoothCollapseDragCatcher(density)
                    } else {
                        app.haptics.suctionThud()
                        app.sfxPlayer.play(CelestialSfx.PORTAL_SWALLOW)
                        dragDropThumb = staged.firstOrNull()?.let { decodeDropThumb(it) }
                        val w = view.width.coerceAtLeast(1).toFloat()
                        val h = view.height.coerceAtLeast(1).toFloat()
                        dragDropOriginX = (event.x / w).coerceIn(0.12f, 0.88f)
                        dragDropOriginY = (event.y / h).coerceIn(0.18f, 0.84f)
                        dragDropTargetX = 0.5f
                        dragHoveredDeviceId = chosen.deviceId
                        dragClosing = false
                        dragDropAnim = true
                        dragWaveKey += 1
                        dragResetJob?.cancel()
                        dragResetJob = scope.launch {
                            delay(SEND_PORTAL_HOLD_MS)
                            mainHandler.post {
                                dragActive = false
                                dragDropAnim = false
                                dragClosing = true
                                dragProximity = 0f
                            }
                            delay(SEND_PORTAL_COLLAPSE_MS + 60L)
                            mainHandler.post { collapseDragCatcher(density) }
                        }
                    }
                } else {
                    dragHoveredDeviceId = null
                    smoothCollapseDragCatcher(density)
                }
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                if (!dragDropAnim) {
                    smoothCollapseDragCatcher(density)
                }
                true
            }
            else -> true
        }
    }

    private fun resolveHoveredPeerId(pointerX: Float, viewWidth: Int, peers: List<DeviceRecord>): String? {
        if (peers.isEmpty()) return null
        val online = peers.filter { it.online }
        val candidates = if (online.isNotEmpty()) online else peers
        if (candidates.size == 1) return candidates.first().deviceId
        val activeId = app.repository.activeTargetId.value
        val allMeasured = candidates.all { dragBubbleCenters.containsKey(it.deviceId) }
        if (allMeasured) {
            return candidates.minByOrNull { dev ->
                abs(pointerX - (dragBubbleCenters[dev.deviceId] ?: Float.MAX_VALUE))
            }?.deviceId
        }
        return candidates.firstOrNull { it.deviceId == activeId }?.deviceId ?: candidates.first().deviceId
    }

    private fun smoothCollapseDragCatcher(density: Float) {
        dragActive = false
        dragClosing = true
        dragProximity = 0f
        dragResetJob?.cancel()
        dragResetJob = scope.launch {
            delay(SEND_PORTAL_COLLAPSE_MS + 60L)
            mainHandler.post { collapseDragCatcher(density) }
        }
    }

    private fun collapseDragCatcher(density: Float) {
        dragDropAnim = false
        dragClosing = false
        dragDropThumb = null
        dragActive = false
        dragPortalVisible = false
        dragProximity = 0f
        dragHoveredDeviceId = null
        detachDragComposePortal()
        updateDragWindowBounds(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = (18 * density).toInt(),
        )
    }

    private fun decodeDropThumb(file: File): Bitmap? {
        val mime = NetworkUtils.guessMimeFromName(file.name)
        if (!mime.startsWith("image/")) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 160 && bounds.outHeight / (sample * 2) >= 160) {
                sample *= 2
            }
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    /**
     * Stages content:// URIs into local cache files SYNCHRONOUSLY inside ACTION_DROP before returning,
     * so Android's temporary DRAG_FLAG_GLOBAL_URI_READ grant never expires mid-upload.
     */
    private fun dispatchClipDataSynchronously(clip: ClipData, target: DeviceRecord): Pair<List<File>, Boolean> {
        val stagedFiles = mutableListOf<File>()
        var textPayload: String? = null
        val stageDir = File(app.cacheDir, "drop_stage").apply { mkdirs() }
        var fileSeq = 0

        fun collectUri(uri: Uri) {
            stageUriSync(uri, stageDir, fileSeq++)?.let { stagedFiles += it }
        }

        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val uri = item.uri
            if (uri != null) {
                collectUri(uri)
            } else {
                val intent = item.intent
                val intentUri = intent?.data
                val intentClip = intent?.clipData
                when {
                    intentUri != null -> collectUri(intentUri)
                    intentClip != null -> {
                        for (j in 0 until intentClip.itemCount) {
                            intentClip.getItemAt(j).uri?.let { collectUri(it) }
                        }
                    }
                    !item.text.isNullOrBlank() -> textPayload = item.text.toString()
                }
            }
        }

        return when {
            stagedFiles.isNotEmpty() -> {
                app.beamFiles(stagedFiles, target)
                stagedFiles to true
            }
            !textPayload.isNullOrBlank() -> {
                app.beamClipboard(textPayload, target)
                emptyList<File>() to true
            }
            else -> emptyList<File>() to false
        }
    }

    private fun stageUriSync(uri: Uri, stageDir: File, seq: Int): File? = runCatching {
        val fallbackLeaf = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() }
        val displayName = queryUriDisplayName(uri) ?: fallbackLeaf ?: "shared_${System.currentTimeMillis()}"
        val safeName = displayName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        val subDir = File(stageDir, "${System.currentTimeMillis()}_$seq").apply { mkdirs() }
        val outFile = File(subDir, safeName)
        app.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output, bufferSize = 65_536)
            }
        } ?: return null
        if (outFile.length() > 0L) outFile else {
            outFile.delete()
            null
        }
    }.getOrNull()

    private fun queryUriDisplayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private fun ensureEdgeBeamHandle() {
        if (!canDraw() || edgeHandleView != null) return
        runCatching {
            val dm = app.resources.displayMetrics
            val density = dm.density

            val pillView = View(app).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 99f * density
                    setColor(Color.argb(216, 244, 248, 255))
                    setStroke((0.8f * density).toInt().coerceAtLeast(1), Color.argb(190, 255, 255, 255))
                }
                alpha = 0.34f
            }

            val container = FrameLayout(app).apply {
                addView(
                    pillView,
                    FrameLayout.LayoutParams(
                        (5 * density).toInt(),
                        (52 * density).toInt(),
                        Gravity.END or Gravity.CENTER_VERTICAL,
                    ).apply {
                        marginEnd = (2 * density).toInt()
                    },
                )
            }

            val params = WindowManager.LayoutParams(
                (14 * density).toInt(),
                (64 * density).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.END or Gravity.TOP
                y = (dm.heightPixels * 0.26f).toInt()
            }

            var startRawX = 0f
            var startRawY = 0f
            var startWinY = params.y
            var movingVertically = false
            var sheetTriggered = false

            container.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startWinY = params.y
                        movingVertically = false
                        sheetTriggered = false
                        pillView.animate().alpha(0.95f).scaleX(1.25f).setDuration(120).start()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - startRawX
                        val dy = event.rawY - startRawY
                        if (!sheetTriggered && dx < -18f * density) {
                            sheetTriggered = true
                            launchGlobalQuickSheet()
                        } else if (!sheetTriggered && (movingVertically || (abs(dy) > 18f * density && abs(dx) < 14f * density))) {
                            movingVertically = true
                            params.y = (startWinY + dy.toInt()).coerceIn((64 * density).toInt(), (dm.heightPixels * 0.78f).toInt())
                            runCatching { wm.updateViewLayout(container, params) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val dx = event.rawX - startRawX
                        val dy = event.rawY - startRawY
                        if (!sheetTriggered && !movingVertically && abs(dx) < 10f * density && abs(dy) < 10f * density) {
                            launchGlobalQuickSheet()
                        }
                        pillView.animate().alpha(0.34f).scaleX(1f).setDuration(180).start()
                        true
                    }
                    else -> false
                }
            }

            wm.addView(container, params)
            edgeHandleView = container
            Log.i(TAG, "Global Edge-Beam handle attached")
        }.onFailure {
            Log.w(TAG, "Failed attaching edge handle: ${it.message}")
        }
    }

    private fun launchGlobalQuickSheet() {
        app.haptics.portalPull()
        app.sfxPlayer.play(CelestialSfx.PORTAL_OPEN)
        runCatching {
            val intent = Intent(app, QuickBeamSheetActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
            }
            app.startActivity(intent)
        }.onFailure {
            Log.w(TAG, "Failed launching QuickBeamSheetActivity from edge handle: ${it.message}")
        }
    }

    private fun updateDragWindowBounds(width: Int, height: Int) {
        val view = dragRoot ?: return
        runCatching {
            val lp = view.layoutParams as WindowManager.LayoutParams
            lp.width = width
            lp.height = height
            wm.updateViewLayout(view, lp)
        }
    }

    private fun resetIncomingTransientState() {
        autoDismissJob?.cancel()
        autoDismissJob = null
        autoMinimizeJob?.cancel()
        autoMinimizeJob = null
        incomingMinimizeGate.disarm()
        incomingInteracting = false
        incomingClosing = false
        incomingMinimized = false
        incomingMinimizing = false
        lastIncomingId = null
    }

    private fun scheduleAutoMinimizeIfNeeded(activeId: String) {
        if (!incomingMinimizeGate.tryArm(
                activeId = activeId,
                isActiveTransfer = true,
                isMinimized = incomingMinimized,
                isMinimizing = incomingMinimizing,
                isInteracting = incomingInteracting,
            )
        ) return
        autoMinimizeJob?.cancel()
        autoMinimizeJob = scope.launch {
            delay(3_500L)
            mainHandler.post {
                if (incomingInteracting || incomingClosing || incomingMinimized || incomingMinimizing) return@post
                val curBatch = app.repository.activeIncomingBatch.value
                val curSingle = app.repository.activeIncoming.value
                val stillReceiving = (curBatch != null && curBatch.batchId == activeId && !curBatch.finished) ||
                    (curBatch == null && curSingle != null && curSingle.transferId == activeId && !curSingle.completed)
                if (stillReceiving) {
                    incomingMinimizing = true
                    if (incomingView == null) {
                        completeMinimizeToPerimeterPill()
                    }
                }
            }
        }
    }

    private fun beginMinimizeToPerimeterPill() {
        autoMinimizeJob?.cancel()
        autoMinimizeJob = null
        incomingMinimizeGate.disarm()
        incomingInteracting = false
        incomingMinimizing = true
    }

    private fun completeMinimizeToPerimeterPill() {
        val curBatch = app.repository.activeIncomingBatch.value
        val curSingle = app.repository.activeIncoming.value
        val stillReceiving = (curBatch != null && !curBatch.finished) ||
            (curBatch == null && curSingle != null && !curSingle.completed)
        autoMinimizeJob?.cancel()
        autoMinimizeJob = null
        incomingMinimizeGate.disarm()
        incomingMinimizing = false
        if (!stillReceiving) return
        incomingMinimized = true
        incomingInteracting = false
        mainHandler.post {
            if (incomingMinimized) {
                removeIncomingViewOnly()
                ensurePerimeterPillOverlay()
            }
        }
    }

    private fun expandFromPerimeterPill() {
        incomingMinimized = false
        incomingMinimizing = false
        incomingInteracting = false
        autoMinimizeJob?.cancel()
        autoMinimizeJob = null
        incomingMinimizeGate.disarm()
        incomingExpandNonce += 1
        removePerimeterPillOverlay()
        syncIncomingSurface(
            app.repository.activeIncoming.value,
            app.repository.activeIncomingBatch.value,
        )
    }

    private fun syncIncomingSurface(single: IncomingBeamState?, batch: IncomingBatchState?) {
        if (single == null && batch == null) {
            resetIncomingTransientState()
            removeIncomingOverlay()
            return
        }
        if (!canDraw()) return

        if (batch != null) {
            if (batch.batchId != lastIncomingId) {
                resetIncomingTransientState()
                removePerimeterPillOverlay()
                lastIncomingId = batch.batchId
                app.haptics.incomingWave()
                if (!batch.finished) {
                    app.sfxPlayer.play(CelestialSfx.PORTAL_OPEN)
                }
            }
            if (batch.finished) {
                autoMinimizeJob?.cancel()
                autoMinimizeJob = null
                incomingMinimizeGate.disarm()
                if (incomingMinimized || incomingMinimizing) {
                    incomingMinimized = false
                    incomingMinimizing = false
                    incomingExpandNonce += 1
                    removePerimeterPillOverlay()
                }
                if (batch.batchId != lastCompletedId) {
                    lastCompletedId = batch.batchId
                    incomingInteracting = false
                    if (!batch.cancelled && batch.completedCount > 0) {
                        app.haptics.completeChime()
                    }
                }
                if (batch.cancelled) {
                    incomingInteracting = false
                    if (batch.completedCount == 0) {
                        autoDismissJob?.cancel()
                        autoDismissJob = null
                        incomingClosing = true
                    } else if (!incomingClosing) {
                        scheduleBatchAutoDismiss(batch)
                    }
                } else if (!incomingInteracting && !incomingClosing) {
                    scheduleBatchAutoDismiss(batch)
                }
            } else {
                autoDismissJob?.cancel()
                scheduleAutoMinimizeIfNeeded(batch.batchId)
            }
        } else if (single != null) {
            if (single.transferId != lastIncomingId) {
                resetIncomingTransientState()
                removePerimeterPillOverlay()
                lastIncomingId = single.transferId
                app.haptics.incomingWave()
                if (!single.completed) {
                    app.sfxPlayer.play(CelestialSfx.PORTAL_OPEN)
                }
            }
            if (single.completed) {
                autoMinimizeJob?.cancel()
                autoMinimizeJob = null
                incomingMinimizeGate.disarm()
                if (incomingMinimized || incomingMinimizing) {
                    incomingMinimized = false
                    incomingMinimizing = false
                    incomingExpandNonce += 1
                    removePerimeterPillOverlay()
                }
                val isCancelledSingle = !single.ok &&
                    single.error?.contains("cancel", ignoreCase = true) == true
                if (single.transferId != lastCompletedId) {
                    lastCompletedId = single.transferId
                    incomingInteracting = false
                    if (single.ok) {
                        app.haptics.completeChime()
                    }
                }
                if (isCancelledSingle) {
                    autoDismissJob?.cancel()
                    autoDismissJob = null
                    incomingInteracting = false
                    incomingClosing = true
                } else if (!incomingInteracting && !incomingClosing) {
                    scheduleAutoDismiss(single)
                }
            } else {
                autoDismissJob?.cancel()
                scheduleAutoMinimizeIfNeeded(single.transferId)
            }
        }

        if (incomingMinimized) {
            removeIncomingViewOnly()
            ensurePerimeterPillOverlay()
            return
        }

        removePerimeterPillOverlay()
        if (incomingView != null) return

        val density = app.resources.displayMetrics.density
        val stripPx = (PORTAL_CANVAS_HEIGHT_DP * density).toInt()
        runCatching {
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val curBatch by app.repository.activeIncomingBatch.collectAsState()
                        val curSingle by app.repository.activeIncoming.collectAsState()
                        val activeBatch = curBatch
                        if (activeBatch != null) {
                            IncomingBatchDeckCapsule(
                                batch = activeBatch,
                                closing = incomingClosing,
                                minimizing = incomingMinimizing,
                                expandNonce = incomingExpandNonce,
                                onOpenFolder = { dir, path -> app.openFolder(dir, path) },
                                onSkipItem = { bId, tId -> app.skipActiveIncomingBatchItem(bId, tId) },
                                onStopAll = { bId -> app.cancelActiveIncomingBatch(bId) },
                                onDismiss = {
                                    if (app.repository.activeIncomingBatch.value?.batchId == activeBatch.batchId) {
                                        resetIncomingTransientState()
                                        app.repository.dismissIncomingBatch(activeBatch.batchId)
                                    }
                                },
                                onMinimizeStart = { beginMinimizeToPerimeterPill() },
                                onMinimizeComplete = { completeMinimizeToPerimeterPill() },
                                onInteractionChange = { touching ->
                                    incomingInteracting = touching
                                    if (touching) {
                                        autoDismissJob?.cancel()
                                        autoMinimizeJob?.cancel()
                                        autoMinimizeJob = null
                                        incomingMinimizeGate.disarm()
                                    } else {
                                        val b = app.repository.activeIncomingBatch.value
                                        if (b != null) {
                                            if (b.finished && !incomingClosing) {
                                                scheduleBatchAutoDismiss(b)
                                            } else if (!b.finished && !incomingMinimized && !incomingMinimizing) {
                                                scheduleAutoMinimizeIfNeeded(b.batchId)
                                            }
                                        }
                                    }
                                },
                            )
                        } else {
                            curSingle?.let { incoming ->
                                IncomingAuroraCapsule(
                                    state = incoming,
                                    closing = incomingClosing,
                                    minimizing = incomingMinimizing,
                                    expandNonce = incomingExpandNonce,
                                    onOpen = { s ->
                                        s.savedPath?.let { app.openFile(it, s.mime) }
                                    },
                                    onShare = { s ->
                                        s.savedPath?.let { app.shareFile(it, s.mime) }
                                    },
                                    onCopy = { s ->
                                        app.copyIncomingAction(s)
                                    },
                                    onOpenLink = { url ->
                                        app.openExternalLink(url)
                                    },
                                    onCancelActive = { tid ->
                                        app.cancelActiveIncomingSingle(tid)
                                    },
                                    onDismiss = {
                                        if (app.repository.activeIncoming.value?.transferId == incoming.transferId) {
                                            resetIncomingTransientState()
                                            app.repository.dismissIncoming()
                                        }
                                    },
                                    onMinimizeStart = { beginMinimizeToPerimeterPill() },
                                    onMinimizeComplete = { completeMinimizeToPerimeterPill() },
                                    onInteractionChange = { touching ->
                                        incomingInteracting = touching
                                        if (touching) {
                                            autoDismissJob?.cancel()
                                            autoMinimizeJob?.cancel()
                                            autoMinimizeJob = null
                                            incomingMinimizeGate.disarm()
                                        } else {
                                            val s = app.repository.activeIncoming.value
                                            if (s != null) {
                                                if (s.completed && !incomingClosing) {
                                                    scheduleAutoDismiss(s)
                                                } else if (!s.completed && !incomingMinimized && !incomingMinimizing) {
                                                    scheduleAutoMinimizeIfNeeded(s.transferId)
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = stripPx,
                touchable = true,
            )
            wm.addView(view, params)
            owner.onResume()
            incomingView = view
            incomingLifecycle = owner
        }.onFailure { err ->
            Log.e(TAG, "Failed adding incoming portal overlay", err)
        }
    }

    private fun resolveStatusBarHeightPx(): Int {
        val density = app.resources.displayMetrics.density
        val insetsTop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wi = wm.currentWindowMetrics.windowInsets
                val barTop = wi.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
                val cutoutTop = wi.displayCutout?.safeInsetTop ?: 0
                maxOf(barTop, cutoutTop)
            }.getOrDefault(0)
        } else 0
        if (insetsTop > 0) return insetsTop
        val resId = app.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) app.resources.getDimensionPixelSize(resId) else (34f * density).toInt()
    }

    private fun buildPerimeterPillLayoutParams(stackIndex: Int = 0): WindowManager.LayoutParams {
        val density = app.resources.displayMetrics.density
        val statusBarH = resolveStatusBarHeightPx()
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Tight top-left placement: 14dp from left edge & 4dp below status bar (accounting for 4dp shadow pad)
            gravity = Gravity.TOP or Gravity.START
            x = (10f * density).toInt()
            y = statusBarH + (stackIndex * 34f * density).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun ensurePerimeterPillOverlay() {
        if (!canDraw() || perimeterPillView != null) return
        runCatching {
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val curBatch by app.repository.activeIncomingBatch.collectAsState()
                        val curSingle by app.repository.activeIncoming.collectAsState()
                        IncomingPerimeterPillOverlayContent(
                            single = curSingle,
                            batch = curBatch,
                            onExpand = {
                                app.haptics.hoverTick()
                                expandFromPerimeterPill()
                            },
                        )
                    }
                }
            }
            val params = buildPerimeterPillLayoutParams(stackIndex = 0)
            wm.addView(view, params)
            owner.onResume()
            perimeterPillView = view
            perimeterPillLifecycle = owner
        }.onFailure { err ->
            Log.w(TAG, "Failed adding Celestial Perimeter Pill overlay: ${err.message}")
        }
    }

    private fun removePerimeterPillOverlay() {
        disposeComposeOverlay(perimeterPillView, perimeterPillLifecycle)
        perimeterPillView = null
        perimeterPillLifecycle = null
    }

    private fun removeIncomingViewOnly() {
        disposeComposeOverlay(incomingView, incomingLifecycle)
        incomingView = null
        incomingLifecycle = null
    }

    private fun scheduleAutoDismiss(state: IncomingBeamState) {
        autoDismissJob?.cancel()
        autoDismissJob = scope.launch {
            val dismissDelay = if (state.autoOpened) 2_100L else 4_000L
            delay(dismissDelay)
            if (app.repository.activeIncoming.value?.transferId == state.transferId && !incomingInteracting) {
                mainHandler.post { incomingClosing = true }
            }
        }
    }

    private fun scheduleBatchAutoDismiss(batch: IncomingBatchState) {
        autoDismissJob?.cancel()
        autoDismissJob = scope.launch {
            delay(if (batch.cancelled) 2_000L else 4_000L)
            if (app.repository.activeIncomingBatch.value?.batchId == batch.batchId && !incomingInteracting) {
                mainHandler.post { incomingClosing = true }
            }
        }
    }

    private fun resetOutgoingTransientState() {
        outgoingAutoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob = null
        outgoingMinimizeGate.disarm()
        outgoingBatchClosing = false
        outgoingMinimized = false
        outgoingMinimizing = false
        outgoingInteracting = false
    }

    private fun scheduleOutgoingAutoMinimizeIfNeeded(batchId: String) {
        if (activeOutgoingDemoStage != null) return
        val total = lastActiveOutgoingBatch?.totalBytes ?: 0L
        if (total in 1L..SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES) return
        if (!outgoingMinimizeGate.tryArm(
                activeId = batchId,
                isActiveTransfer = true,
                isMinimized = outgoingMinimized,
                isMinimizing = outgoingMinimizing,
                isInteracting = outgoingInteracting,
            )
        ) return
        outgoingAutoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob = scope.launch {
            delay(3_500L)
            mainHandler.post {
                if (outgoingInteracting || outgoingBatchClosing || outgoingMinimized || outgoingMinimizing || activeOutgoingDemoStage != null) {
                    return@post
                }
                val cur = app.repository.activeOutgoingBatch.value
                val stillSending = cur != null && cur.batchId == batchId && !cur.completed && cur.shouldShowFloatingOverlay &&
                    !app.repository.mainActivityVisible.value
                if (stillSending) {
                    outgoingMinimizing = true
                    if (outgoingBatchView == null) {
                        completeOutgoingMinimizeToPerimeterPill()
                    }
                }
            }
        }
    }

    private fun beginOutgoingMinimizeToPerimeterPill() {
        outgoingAutoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob = null
        outgoingMinimizeGate.disarm()
        outgoingInteracting = false
        outgoingMinimizing = true
    }

    private fun completeOutgoingMinimizeToPerimeterPill() {
        val cur = app.repository.activeOutgoingBatch.value
        val stillSending = cur != null && !cur.completed && cur.shouldShowFloatingOverlay &&
            !app.repository.mainActivityVisible.value
        outgoingAutoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob = null
        outgoingMinimizeGate.disarm()
        outgoingMinimizing = false
        if (!stillSending) return
        outgoingMinimized = true
        outgoingInteracting = false
        mainHandler.post {
            if (outgoingMinimized) {
                removeOutgoingBatchViewOnly()
                ensureOutgoingPerimeterPillOverlay()
            }
        }
    }

    private fun expandFromOutgoingPerimeterPill() {
        outgoingMinimized = false
        outgoingMinimizing = false
        outgoingInteracting = false
        outgoingAutoMinimizeJob?.cancel()
        outgoingAutoMinimizeJob = null
        outgoingMinimizeGate.disarm()
        outgoingExpandNonce += 1
        removeOutgoingPerimeterPillOverlay()
        syncOutgoingBatchOverlay(
            app.repository.activeOutgoingBatch.value,
            app.repository.mainActivityVisible.value,
        )
    }

    private fun ensureOutgoingPerimeterPillOverlay() {
        if (!canDraw() || outgoingPerimeterPillView != null) return
        runCatching {
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val cur by app.repository.activeOutgoingBatch.collectAsState()
                        OutgoingPerimeterPillOverlayContent(
                            batch = cur,
                            onExpand = {
                                app.haptics.hoverTick()
                                expandFromOutgoingPerimeterPill()
                            },
                        )
                    }
                }
            }
            val stackIdx = if (perimeterPillView != null) 1 else 0
            val params = buildPerimeterPillLayoutParams(stackIndex = stackIdx)
            wm.addView(view, params)
            owner.onResume()
            outgoingPerimeterPillView = view
            outgoingPerimeterPillLifecycle = owner
        }.onFailure { err ->
            Log.w(TAG, "Failed adding Outgoing Celestial Perimeter Pill overlay: ${err.message}")
        }
    }

    private fun removeOutgoingPerimeterPillOverlay() {
        disposeComposeOverlay(outgoingPerimeterPillView, outgoingPerimeterPillLifecycle)
        outgoingPerimeterPillView = null
        outgoingPerimeterPillLifecycle = null
    }

    private fun removeOutgoingBatchViewOnly() {
        disposeComposeOverlay(outgoingBatchView, outgoingBatchLifecycle)
        outgoingBatchView = null
        outgoingBatchLifecycle = null
    }

    private fun syncOutgoingBatchOverlay(batch: OutgoingBatchState?, mainActivityVisible: Boolean) {
        if (mainActivityVisible || !canDraw()) {
            removeOutgoingBatchOverlay()
            return
        }
        if (batch == null || !batch.shouldShowFloatingOverlay) {
            outgoingAutoMinimizeJob?.cancel()
            outgoingAutoMinimizeJob = null
            outgoingMinimizeGate.disarm()
            removeOutgoingPerimeterPillOverlay()
            if (outgoingBatchView != null && lastActiveOutgoingBatch != null && !outgoingMinimized) {
                // Never vanish abruptly in 1 frame: trigger the calm 3-beat portal swallow before removing view
                outgoingBatchClosing = true
                return
            } else if (lastActiveOutgoingBatch != null && (outgoingMinimized || outgoingMinimizing)) {
                // Un-minimize from perimeter pill and mount closing swallow instead of 0ms vanish
                outgoingMinimized = false
                outgoingMinimizing = false
                outgoingInteracting = false
                outgoingExpandNonce += 1
                outgoingBatchClosing = true
            } else {
                removeOutgoingBatchOverlay()
                return
            }
        } else {
            if (lastActiveOutgoingBatch?.batchId != batch.batchId) {
                resetOutgoingTransientState()
                removeOutgoingPerimeterPillOverlay()
            }
            lastActiveOutgoingBatch = batch

            if (batch.completed) {
                outgoingAutoMinimizeJob?.cancel()
                outgoingAutoMinimizeJob = null
                outgoingMinimizeGate.disarm()
                if (outgoingMinimized || outgoingMinimizing) {
                    // Auto-expand on completion or cancel -> calm 3-beat portal swallow!
                    outgoingMinimized = false
                    outgoingMinimizing = false
                    outgoingExpandNonce += 1
                    removeOutgoingPerimeterPillOverlay()
                }
                if (batch.cancelled) {
                    outgoingInteracting = false
                    outgoingBatchClosing = true
                }
            } else {
                scheduleOutgoingAutoMinimizeIfNeeded(batch.batchId)
            }
        }

        if (outgoingMinimized) {
            removeOutgoingBatchViewOnly()
            ensureOutgoingPerimeterPillOverlay()
            return
        }

        removeOutgoingPerimeterPillOverlay()
        if (outgoingBatchView != null) return

        val density = app.resources.displayMetrics.density
        runCatching {
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val cur by app.repository.activeOutgoingBatch.collectAsState()
                        val active = cur ?: lastActiveOutgoingBatch
                        active?.let { outgoing ->
                            OutgoingBatchPortalOverlay(
                                batch = outgoing,
                                closing = outgoingBatchClosing,
                                minimizing = outgoingMinimizing,
                                expandNonce = outgoingExpandNonce,
                                demoStage = activeOutgoingDemoStage,
                                onSkipItem = { app.skipActiveOutgoingBatchItem(outgoing.batchId, outgoing.currentTransferId) },
                                onCancel = { app.cancelActiveOutgoingBatch(outgoing.batchId) },
                                onMinimizeStart = { beginOutgoingMinimizeToPerimeterPill() },
                                onMinimizeComplete = { completeOutgoingMinimizeToPerimeterPill() },
                                onInteractionChange = { touching ->
                                    outgoingInteracting = touching
                                    if (touching) {
                                        outgoingAutoMinimizeJob?.cancel()
                                        outgoingAutoMinimizeJob = null
                                        outgoingMinimizeGate.disarm()
                                    } else {
                                        val b = app.repository.activeOutgoingBatch.value
                                        if (b != null && !b.completed && !outgoingMinimized && !outgoingMinimizing) {
                                            scheduleOutgoingAutoMinimizeIfNeeded(b.batchId)
                                        }
                                    }
                                },
                                onFinishExit = {
                                    val finishedId = outgoing.batchId
                                    activeOutgoingDemoStage = null
                                    removeOutgoingBatchOverlay()
                                    if (app.repository.activeOutgoingBatch.value?.batchId == finishedId) {
                                        app.repository.setOutgoingBatch(null)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (PORTAL_CANVAS_HEIGHT_DP * density).toInt(),
                touchable = true,
            )
            wm.addView(view, params)
            owner.onResume()
            outgoingBatchView = view
            outgoingBatchLifecycle = owner
        }.onFailure { err ->
            Log.w(TAG, "Failed adding outgoing batch overlay: ${err.message}")
        }
    }

    private fun removeOutgoingBatchOverlay() {
        removeOutgoingBatchViewOnly()
        removeOutgoingPerimeterPillOverlay()
        resetOutgoingTransientState()
        lastActiveOutgoingBatch = null
        activeOutgoingDemoStage = null
    }

    private fun syncPassiveClipPill(banner: PassiveClipBanner?) {
        if (banner == null) {
            removePassiveClipPill()
            return
        }
        if (!canDraw() || clipPillView != null) return

        runCatching {
            val density = app.resources.displayMetrics.density
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val cur by app.repository.passiveClipBanner.collectAsState()
                        cur?.let { PassiveClipboardPill(banner = it) }
                    }
                }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (86 * density).toInt(),
                touchable = false, // Strictly click-through & non-focusable!
            )
            wm.addView(view, params)
            owner.onResume()
            clipPillView = view
            clipPillLifecycle = owner
        }.onFailure {
            Log.w(TAG, "Failed showing passive clip pill: ${it.message}")
        }
    }

    private fun syncProximityNearbyPill(banner: ProximityNearbyBanner?) {
        if (banner == null) {
            removeProximityNearbyPill()
            return
        }
        if (!canDraw() || proximityPillView != null) return

        runCatching {
            val density = app.resources.displayMetrics.density
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val cur by app.repository.proximityNearbyBanner.collectAsState()
                        cur?.let { ProximityNearbyPill(banner = it) }
                    }
                }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (86 * density).toInt(),
                touchable = false,
            )
            wm.addView(view, params)
            owner.onResume()
            proximityPillView = view
            proximityPillLifecycle = owner
        }.onFailure {
            Log.w(TAG, "Failed showing proximity nearby pill: ${it.message}")
        }
    }

    private fun removeProximityNearbyPill() {
        disposeComposeOverlay(proximityPillView, proximityPillLifecycle)
        proximityPillView = null
        proximityPillLifecycle = null
    }

    private fun removeDragOverlay() {
        detachDragComposePortal()
        dragRoot?.let { runCatching { wm.removeViewImmediate(it) } }
        dragRoot = null
    }

    private fun removeEdgeBeamHandle() {
        edgeHandleView?.let { runCatching { wm.removeViewImmediate(it) } }
        edgeHandleView = null
    }

    private fun removeIncomingOverlay() {
        removeIncomingViewOnly()
        removePerimeterPillOverlay()
    }

    private fun syncPairRequestOverlay(req: PendingPairRequest?) {
        if (req == null || req.direction != "incoming") {
            removePairOverlay()
            return
        }
        if (!canDraw()) return
        if (pairView != null) {
            removePairOverlay()
        }

        runCatching {
            val density = app.resources.displayMetrics.density
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val palette = HmosTheme.colors
                        val cur by app.repository.pendingPairRequest.collectAsState()
                        val shaderTime = rememberShaderTime(active = true)
                        cur?.takeIf { it.direction == "incoming" }?.let { pending ->
                            val densityObj = LocalDensity.current
                            val pairPortalOpen = remember(pending.requestId) { Animatable(0f) }
                            val pairIngest = remember(pending.requestId) { Animatable(0f) }
                            val pairEmerge = remember(pending.requestId) { Animatable(0f) }
                            LaunchedEffect(pending.requestId) {
                                pairPortalOpen.snapTo(0f)
                                pairIngest.snapTo(0f)
                                pairEmerge.snapTo(0f)
                                launch { pairPortalOpen.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
                                delay(240L)
                                launch {
                                    pairIngest.animateTo(1f, tween(950, easing = LinearEasing))
                                    pairIngest.snapTo(0f)
                                }
                                delay(20L)
                                pairEmerge.animateTo(1f, tween(480, easing = LinearEasing))
                            }
                            val eClamped = pairEmerge.value.coerceIn(0f, 1f)
                            val pairPull = ((if (eClamped > 0.001f) (1f - eClamped) * 0.60f else 0f) + pairPortalOpen.value * 0.22f).coerceIn(0f, 1f)
                            val portalH = PORTAL_CANVAS_HEIGHT_DP * density
                            val padPx = CARD_HALO_PAD_DP * density
                            val archMetrics = computePortalArchMetrics(
                                portalHeightPx = portalH,
                                expand = pairPortalOpen.value,
                                pull = pairPull,
                                ingest = pairIngest.value,
                            )
                            val settledTopPx = WindowInsets.statusBars.getTop(densityObj).toFloat() + 72f * density
                            val pairKin = evaluateLiquidCardIn(
                                progress = eClamped,
                                settledTopPx = settledTopPx,
                                cardHeightPx = 116f * density,
                                archPeakPx = archMetrics.archPeakPx,
                                portalHeightPx = portalH,
                                padPx = padPx,
                            )
                            val pairAlpha = if (pairKin.visible) 1f else 0f

                            Box(modifier = Modifier.fillMaxSize()) {
                                WhitePearlPortalDomeCanvas(
                                    expand = pairPortalOpen.value,
                                    focusX = 0.5f,
                                    timeProvider = { shaderTime.value },
                                    pull = pairPull,
                                    ingest = pairIngest.value,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(PORTAL_CANVAS_HEIGHT_DP.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(
                                            archPocketClipShape(
                                                archPeakPx = archMetrics.archPeakPx,
                                                archCurvePx = archMetrics.archCurvePx,
                                                spanFraction = archMetrics.spanFraction,
                                            ),
                                        ),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .statusBarsPadding()
                                            .padding(top = (72f - CARD_HALO_PAD_DP).dp)
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                transformOrigin = TransformOrigin(0.5f, 0f)
                                                translationY = pairKin.translationYPx
                                                scaleX = pairKin.scaleX
                                                scaleY = pairKin.scaleY
                                                alpha = pairAlpha
                                            },
                                        contentAlignment = Alignment.TopCenter,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .portalCardWarp(
                                                    warp = pairKin.warp,
                                                    anchorX = 0.5f,
                                                    blurPx = pairKin.blurPx,
                                                    topWidth = pairKin.topWidth,
                                                    botWidth = pairKin.botWidth,
                                                    padPx = padPx,
                                                    cornerRadiusPx = 22f * density,
                                                    lipLocalY = pairKin.lipLocalY,
                                                    lipScaleY = pairKin.scaleY,
                                                    lipDecayPx = pairKin.lipDecayPx,
                                                    lipHeat = pairKin.lipHeat,
                                                    haloBoost = pairKin.haloBoost,
                                                    rimPower = pairKin.rimPower,
                                                    throatGlow = pairKin.throatGlow,
                                                    timeProvider = { shaderTime.value },
                                                )
                                                .padding(CARD_HALO_PAD_DP.dp),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .widthIn(max = 308.dp)
                                                    .fillMaxWidth(0.84f)
                                                    .celestialIslandSurface(cornerRadius = 22.dp)
                                                    .padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .background(CelestialPalette.QuietButtonBg),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Link,
                                                        contentDescription = null,
                                                        tint = CelestialPalette.IceCyanLight,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    val routeTag = if (pending.peerLanIp.isNotBlank()) "LAN" else "Tailscale"
                                                    Text(
                                                        text = "${pending.peerName} wants to pair",
                                                        color = CelestialPalette.TextPrimary,
                                                        fontSize = 13.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "$routeTag · ${pending.code.replace("-", " ")}",
                                                        color = CelestialPalette.TextSecondary,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Row(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(99.dp))
                                                        .background(CelestialPalette.PearlPillBg)
                                                        .clickable { app.respondPair(pending.requestId, true) }
                                                        .padding(vertical = 8.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(Icons.Rounded.Check, null, tint = CelestialPalette.PearlPillInk, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("Accept", color = CelestialPalette.PearlPillInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(99.dp))
                                                        .background(CelestialPalette.QuietButtonBg)
                                                        .clickable { app.respondPair(pending.requestId, false) }
                                                        .padding(vertical = 8.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(Icons.Rounded.Close, null, tint = CelestialPalette.QuietIcon, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("Decline", color = CelestialPalette.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                                }
                                            }
                                            }
                                        }
                                    }
                                }
                                PortalForegroundLipOverlay(
                                    expand = pairPortalOpen.value,
                                    focusX = 0.5f,
                                    timeProvider = { shaderTime.value },
                                    pull = pairPull,
                                    ingest = pairIngest.value,
                                    pierce = pairKin.pierceActive,
                                    seamCx = 0.5f,
                                    seamWidth = pairKin.seamWidthNorm,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(PORTAL_CANVAS_HEIGHT_DP.dp),
                                )
                            }
                        }
                    }
                }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (280 * density).toInt(),
                touchable = true,
            )
            wm.addView(view, params)
            owner.onResume()
            pairView = view
            pairLifecycle = owner
        }.onFailure {
            Log.w(TAG, "Failed adding pair overlay: ${it.message}")
        }
    }

    private fun removePairOverlay() {
        disposeComposeOverlay(pairView, pairLifecycle)
        pairView = null
        pairLifecycle = null
    }

    private fun syncGuestRequestOverlay(req: PendingGuestRequest?) {
        if (req == null || !canDraw()) {
            removeGuestOverlay()
            return
        }
        if (guestView != null) return
        val density = app.resources.displayMetrics.density
        runCatching {
            val owner = OverlayLifecycleOwner().apply { onCreate() }
            val view = ComposeView(app).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    VelaTheme {
                        val cur by app.repository.pendingGuestRequest.collectAsState()
                        cur?.let { pending ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(top = 14.dp, start = 18.dp, end = 18.dp),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 324.dp)
                                        .fillMaxWidth()
                                        .shadow(20.dp, RoundedCornerShape(22.dp), ambientColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
                                        .celestialIslandSurface(cornerRadius = 22.dp, rimBoost = 1.15f)
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(CelestialPalette.QuietButtonBg),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Link,
                                                contentDescription = null,
                                                tint = CelestialPalette.IceCyanLight,
                                                modifier = Modifier.size(17.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${pending.fromName} (Guest)",
                                                color = CelestialPalette.TextPrimary,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${pending.fileName} · ${NetworkUtils.formatBytes(pending.fileSize)}",
                                                color = CelestialPalette.TextSecondary,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(CelestialPalette.PearlPillBg)
                                                .clickable { app.respondGuestRequest(pending.transferId, true) }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Icons.Rounded.Check, null, tint = CelestialPalette.PearlPillInk, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("Accept", color = CelestialPalette.PearlPillInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(CelestialPalette.QuietButtonBg)
                                                .border(0.8.dp, CelestialPalette.QuietButtonBorder, RoundedCornerShape(99.dp))
                                                .clickable { app.respondGuestRequest(pending.transferId, false) }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Icons.Rounded.Close, null, tint = CelestialPalette.QuietIcon, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("Decline", color = CelestialPalette.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val params = buildOverlayLayoutParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = (220 * density).toInt(),
                touchable = true,
            )
            wm.addView(view, params)
            owner.onResume()
            guestView = view
            guestLifecycle = owner
        }.onFailure {
            Log.w(TAG, "Failed adding guest request overlay: ${it.message}")
        }
    }

    private fun removeGuestOverlay() {
        disposeComposeOverlay(guestView, guestLifecycle)
        guestView = null
        guestLifecycle = null
    }

    private fun removePassiveClipPill() {
        disposeComposeOverlay(clipPillView, clipPillLifecycle)
        clipPillView = null
        clipPillLifecycle = null
    }

    private fun buildOverlayLayoutParams(width: Int, height: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        fun onCreate() {
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        fun onResume() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    companion object {
        private const val TAG = "TopEdgeOverlay"
    }
}
