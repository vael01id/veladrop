package com.veladrop.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.ui.shaders.CARD_HALO_PAD_DP
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.PortalForegroundLipOverlay
import com.veladrop.app.ui.shaders.WhitePearlPortalDomeCanvas
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.evaluateLiquidCardOut
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Vela v11 Calm 3-Beat Outgoing Completion Portal Swallow Overlay:
 * - Enter: smooth unfold from top edge (scale 0.72 -> 1.0, y -28dp -> 0, alpha 0 -> 1)
 * - Complete ("Sent"): holds ~1.0s with pearl checkmark ->
 *   Beat 1 (0–240ms): Celestial Portal opens fully FIRST while "Sent" pill stays 100% steady beneath it
 *   Beat 2 (240–580ms): Pill funnels smoothly UP via elastic AGSL S-curve Genie warp (top 0.08, endFade=1.0,
 *     lip-heat pearl melt, outer halo, piercing seam bloom & 3D overhang eyelid IN FRONT) while portal surges pull=0.95
 *   Beat 3 (580–880ms): ONLY after pill is swallowed, Celestial Dome smoothly collapses -> onFinishExit()
 * - Manual swipe-up or dismiss triggers the exact same 3-beat swallow!
 */
@Composable
fun OutgoingBatchPortalOverlay(
    batch: OutgoingBatchState,
    closing: Boolean = false,
    minimizing: Boolean = false,
    expandNonce: Int = 0,
    demoStage: String? = null,
    onSkipItem: () -> Unit,
    onCancel: () -> Unit,
    onFinishExit: () -> Unit,
    onMinimizeStart: () -> Unit = {},
    onMinimizeComplete: () -> Unit = {},
    onInteractionChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val latestBatch by rememberUpdatedState(batch)
    val densityObj = LocalDensity.current
    val density = densityObj.density

    val enterAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val portalExpand = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val portalPull = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val ingestAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val swallowAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val minimizeAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }

    var dragY by remember(batch.batchId, expandNonce) { mutableFloatStateOf(0f) }
    var swallowStartDragY by remember(batch.batchId, expandNonce) { mutableFloatStateOf(0f) }
    var isTouching by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var isSwallowing by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var isMinimizingLocal by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var swallowJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val animDragY by animateFloatAsState(
        targetValue = dragY,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMedium),
        label = "outPortalDragY",
    )

    fun triggerMinimizeToPill() {
        val cur = latestBatch
        if (cur.completed || isSwallowing || isMinimizingLocal) return
        val bId = cur.batchId
        isMinimizingLocal = true
        isTouching = false
        onMinimizeStart()
        swallowJob?.cancel()
        swallowJob = scope.launch {
            launch { portalExpand.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
            minimizeAnim.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            val after = latestBatch
            if (after.batchId == bId && !after.completed) {
                onMinimizeComplete()
            }
        }
    }

    val isSmallSeamlessPortal = remember(batch.batchId) {
        batch.totalBytes in 1L..SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES
    }

    fun triggerThreeBeatSwallow() {
        if (isSwallowing) return
        val exitId = latestBatch.batchId
        swallowStartDragY = animDragY
        isSwallowing = true
        isMinimizingLocal = false
        swallowJob?.cancel()
        swallowJob = scope.launch {
            if (enterAnim.value < 0.85f) {
                launch { enterAnim.animateTo(1f, tween(160, easing = FastOutSlowInEasing)) }
            }
            // Skip Beat 1 re-open gap when small-file portal dome is ALREADY continuously open!
            if (portalExpand.value < 0.85f) {
                launch { portalPull.animateTo(0.28f, tween(320, easing = FastOutSlowInEasing)) }
                portalExpand.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
            }

            // Beat 2 (460ms): Elastic liquid S-curve Genie suction UP into surging open portal (pull = 0.95)
            launch { portalPull.animateTo(0.95f, tween(220, easing = FastOutSlowInEasing)) }
            launch {
                delay(110L)
                ingestAnim.snapTo(0f)
                ingestAnim.animateTo(1f, tween(460, easing = LinearEasing))
                ingestAnim.snapTo(0f)
            }
            swallowAnim.animateTo(1f, tween(460, easing = CubicBezierEasing(0.32f, 0f, 0.82f, 0.36f)))

            // Beat 3 (420ms): Calm dome exhale/collapse (easeOutCubic) -> ONLY THEN unmount
            launch { portalPull.animateTo(0f, tween(340, easing = SEND_PORTAL_COLLAPSE_EASING)) }
            portalExpand.animateTo(0f, tween(SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING))
            ingestAnim.snapTo(0f)
            if (latestBatch.batchId == exitId) {
                onFinishExit()
            }
        }
    }

    // Enter smooth unfold (or deterministic demo beat lock for live QA capture)
    LaunchedEffect(batch.batchId, expandNonce, demoStage) {
        swallowJob?.cancel()
        swallowJob = null
        isSwallowing = false
        isMinimizingLocal = false
        isTouching = false
        dragY = 0f
        swallowStartDragY = 0f
        minimizeAnim.snapTo(0f)

        when (demoStage) {
            "beat1" -> {
                enterAnim.snapTo(1f)
                swallowAnim.snapTo(0f)
                ingestAnim.snapTo(0f)
                portalExpand.snapTo(0f)
                portalPull.snapTo(0f)
                launch { portalPull.animateTo(0.28f, tween(320, easing = FastOutSlowInEasing)) }
                portalExpand.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
                delay(3_400L)
                isSwallowing = true
                launch { portalPull.animateTo(0.95f, tween(220, easing = FastOutSlowInEasing)) }
                launch {
                    delay(110L)
                    ingestAnim.snapTo(0f)
                    ingestAnim.animateTo(1f, tween(460, easing = LinearEasing))
                    ingestAnim.snapTo(0f)
                }
                swallowAnim.animateTo(1f, tween(460, easing = CubicBezierEasing(0.32f, 0f, 0.82f, 0.36f)))
                launch { portalPull.animateTo(0f, tween(340, easing = SEND_PORTAL_COLLAPSE_EASING)) }
                portalExpand.animateTo(0f, tween(SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING))
                onFinishExit()
            }
            "beat2", "swallow" -> {
                isSwallowing = true
                enterAnim.snapTo(1f)
                portalExpand.snapTo(1f)
                portalPull.snapTo(0.95f)
                ingestAnim.snapTo(0.42f)
                swallowAnim.snapTo(0.48f)
                delay(3_400L)
                launch { ingestAnim.animateTo(1f, tween(280, easing = LinearEasing)) }
                swallowAnim.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
                launch { portalPull.animateTo(0f, tween(340, easing = SEND_PORTAL_COLLAPSE_EASING)) }
                portalExpand.animateTo(0f, tween(SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING))
                ingestAnim.snapTo(0f)
                onFinishExit()
            }
            "beat3" -> {
                isSwallowing = true
                enterAnim.snapTo(1f)
                swallowAnim.snapTo(1f)
                ingestAnim.snapTo(0f)
                portalExpand.snapTo(0.56f)
                portalPull.snapTo(0.14f)
                delay(2_400L)
                launch { portalPull.animateTo(0f, tween(340, easing = SEND_PORTAL_COLLAPSE_EASING)) }
                portalExpand.animateTo(0f, tween(SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING))
                onFinishExit()
            }
            else -> {
                if (isSmallSeamlessPortal && expandNonce == 0) {
                    // Seamless small-file (<= 8 MB) continuous dome: stay open from drop through Sent swallow!
                    portalExpand.snapTo(1f)
                    portalPull.snapTo(0.24f)
                } else {
                    portalExpand.snapTo(0f)
                    portalPull.snapTo(0f)
                }
                ingestAnim.snapTo(0f)
                swallowAnim.snapTo(0f)
                enterAnim.snapTo(0f)
                enterAnim.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 210f))
            }
        }
    }

    // Hold "Sent" pill (1.1s) with pearl checkmark, then calmly trigger 3-beat portal swallow.
    // Cancelled batches skip the 1.1s hold and swallow immediately!
    LaunchedEffect(batch.batchId, batch.completed, batch.cancelled, isTouching, expandNonce, demoStage) {
        if (batch.completed && !batch.cancelled && !isTouching && !isSwallowing && (demoStage == null || demoStage == "sent")) {
            delay(1_100L)
            if (!isTouching && !isSwallowing) {
                triggerThreeBeatSwallow()
            }
        }
    }

    LaunchedEffect(closing, batch.cancelled, batch.batchId, expandNonce, demoStage) {
        if ((closing || batch.cancelled) && !isSwallowing && demoStage == null) {
            triggerThreeBeatSwallow()
        }
    }

    LaunchedEffect(minimizing, batch.batchId, expandNonce) {
        if (minimizing && !batch.completed && demoStage == null) {
            triggerMinimizeToPill()
        }
    }

    val shaderActive = portalExpand.value > 0.004f || swallowAnim.value > 0.004f || animDragY < -2f
    val shaderTime = rememberShaderTime(active = shaderActive)

    val portalH = PORTAL_CANVAS_HEIGHT_DP * density
    val padPx = CARD_HALO_PAD_DP * density
    val cardHeightPx = 52f * density
    val archExpand = portalExpand.value.coerceIn(0f, 1f)
    val archPull = portalPull.value.coerceIn(0f, 1f)
    val archMetrics = computePortalArchMetrics(
        portalHeightPx = portalH,
        expand = archExpand,
        pull = archPull,
        ingest = ingestAnim.value,
    )
    val statusBarTopPx = WindowInsets.statusBars.getTop(densityObj).toFloat()
    val settledTopPx = statusBarTopPx + 72f * density
    val eEnter = enterAnim.value.coerceIn(0f, 1f)
    val swallowP = swallowAnim.value.coerceIn(0f, 1f)
    val upDragWarp = if (isSwallowing) 0f else (-animDragY / (150f * density)).coerceIn(0f, 0.45f)

    val outKin = if (swallowP > 0.001f) {
        evaluateLiquidCardOut(
            vacProgress = swallowP,
            startTopPx = settledTopPx + swallowStartDragY,
            settledTopPx = settledTopPx,
            cardHeightPx = cardHeightPx,
            archPeakPx = archMetrics.archPeakPx,
            portalHeightPx = portalH,
            padPx = padPx,
            cardWidthNorm = 0.78f,
        )
    } else null

    val effectiveWarp = outKin?.warp ?: upDragWarp
    val cardVisible = outKin?.visible ?: true
    val cardAlpha = if (!cardVisible) 0f else eEnter
    val enterScale = 0.72f + 0.28f * eEnter
    val enterOffsetY = (1f - eEnter) * -28f * density

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PORTAL_CANVAS_HEIGHT_DP.dp),
    ) {
        // Layer 1 (BEHIND pill): Volumetric Celestial Light Dome (260dp, early-out uv.y > 0.72)
        WhitePearlPortalDomeCanvas(
            expand = archExpand,
            focusX = 0.5f,
            timeProvider = { shaderTime.value },
            pull = archPull,
            ingest = ingestAnim.value,
            modifier = Modifier.fillMaxSize(),
        )

        // Layer 2 (MIDDLE): Concave arch pocket clip + Outgoing pill funneling UP into open portal
        Box(
            modifier = Modifier
                .fillMaxSize()
                .let { mod ->
                    if (archExpand > 0.01f || swallowP > 0.001f) {
                        mod.clip(
                            archPocketClipShape(
                                archPeakPx = archMetrics.archPeakPx,
                                archCurvePx = archMetrics.archCurvePx,
                                spanFraction = archMetrics.spanFraction,
                            ),
                        )
                    } else mod
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = (72f - CARD_HALO_PAD_DP).dp)
                    .graphicsLayer {
                        val minP = minimizeAnim.value.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        translationX = -minP * 110f * density
                        translationY = (if (outKin != null) {
                            outKin.translationYPx
                        } else {
                            enterOffsetY + animDragY
                        }) - minP * 58f * density
                        scaleX = (if (outKin != null) outKin.scaleX else enterScale) * (1f - minP * 0.52f)
                        scaleY = (if (outKin != null) outKin.scaleY else enterScale) * (1f - minP * 0.52f)
                        alpha = cardAlpha * (1f - minP)
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .portalCardWarp(
                            warp = effectiveWarp,
                            anchorX = 0.5f,
                            blurPx = outKin?.blurPx ?: 0f,
                            topWidth = outKin?.topWidth ?: -1f,
                            botWidth = outKin?.botWidth ?: -1f,
                            padPx = padPx,
                            cornerRadiusPx = 26f * density,
                            lipLocalY = outKin?.lipLocalY ?: -10000f,
                            lipScaleY = outKin?.scaleY ?: 1f,
                            lipDecayPx = outKin?.lipDecayPx ?: (0.055f * portalH * 1.7307692f),
                            lipHeat = outKin?.lipHeat ?: 0f,
                            haloBoost = outKin?.haloBoost ?: 0f,
                            rimPower = outKin?.rimPower ?: 0f,
                            throatGlow = outKin?.throatGlow ?: 0f,
                            timeProvider = { shaderTime.value },
                        )
                        .padding(CARD_HALO_PAD_DP.dp)
                        .pointerInput(batch.batchId, batch.completed) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    if (!isSwallowing && !isMinimizingLocal) {
                                        isTouching = true
                                        onInteractionChange?.invoke(true)
                                    }
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    if (isSwallowing || isMinimizingLocal) return@detectVerticalDragGestures
                                    change.consume()
                                    dragY = (dragY + dragAmount).coerceIn(-96f * density, 16f * density)
                                },
                                onDragEnd = {
                                    if (isSwallowing || isMinimizingLocal) return@detectVerticalDragGestures
                                    if (dragY < -44f * density) {
                                        if (!latestBatch.completed) {
                                            // Active sending swipe-up minimizes into Celestial Perimeter Pill (never cancels!)
                                            triggerMinimizeToPill()
                                        } else {
                                            isTouching = false
                                            onInteractionChange?.invoke(false)
                                            triggerThreeBeatSwallow()
                                        }
                                    } else {
                                        dragY = 0f
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                                onDragCancel = {
                                    if (!isSwallowing && !isMinimizingLocal) {
                                        isTouching = false
                                        dragY = 0f
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                            )
                        },
                ) {
                    OutgoingBatchProgressCapsule(
                        batch = batch,
                        onSkipItem = onSkipItem,
                        onCancel = onCancel,
                        onDismiss = { triggerThreeBeatSwallow() },
                    )
                }
            }
        }

        // Layer 3 (IN FRONT of pill neck, pointer-transparent): 3D Overhang Canopy + Piercing Seam + Rim Sweep + 26 Motes
        PortalForegroundLipOverlay(
            expand = archExpand,
            focusX = 0.5f,
            timeProvider = { shaderTime.value },
            pull = archPull,
            ingest = ingestAnim.value,
            pierce = outKin?.pierceActive ?: 0f,
            seamCx = 0.5f,
            seamWidth = outKin?.seamWidthNorm ?: 0.16f,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Vela v9 Outgoing Dynamic Island Pill:
 */
@Composable
fun OutgoingBatchProgressCapsule(
    batch: OutgoingBatchState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onSkipItem: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val islandShape = RoundedCornerShape(26.dp)
    val progressAnim by animateFloatAsState(
        targetValue = (batch.pct / 100f).coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "outIslandPct",
    )
    val pulseTransition = rememberInfiniteTransition(label = "pearlPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pearlPulseAlpha",
    )

    val currentNum = (batch.currentIndex + 1).coerceIn(1, batch.totalFiles.coerceAtLeast(1))
    val remainingFiles = (batch.totalFiles - batch.completedFiles - batch.skippedFiles - batch.failedFiles)
        .coerceAtLeast(if (batch.completed) 0 else 1)
    val line1 = when {
        batch.cancelled -> "Transfer cancelled"
        batch.completed && batch.ok -> {
            val word = if (batch.completedFiles == 1) "file" else "files"
            "Sent ${batch.completedFiles} $word"
        }
        batch.completed -> {
            val reason = BeamTransferEngine.formatConciseFailureReason(batch.error)
            if (reason.isNotEmpty()) "Send failed · $reason" else "Send failed"
        }
        batch.totalFiles > 1 -> "Sending $currentNum / ${batch.totalFiles} · ${batch.pct}%"
        else -> "Sending · ${batch.pct}%"
    }
    val speedLabel = NetworkUtils.formatThroughput(batch.throughputMbps)

    Box(
        modifier = modifier
            .widthIn(min = 264.dp, max = 304.dp)
            .height(52.dp)
            .shadow(16.dp, islandShape, ambientColor = Color.Black.copy(alpha = 0.42f))
            .celestialIslandSurface(cornerRadius = 26.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Pulsing ice-pearl dot inside compact 20dp circular progress ring (or pearl check when done)
            Box(
                modifier = Modifier.size(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (batch.completed && batch.ok && !batch.cancelled) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(0x22D7ECFF))
                            .border(0.8.dp, CelestialPalette.RimShoulder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Sent",
                            tint = CelestialPalette.Starlight,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                } else {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 1.8.dp.toPx()
                        val inset = strokePx * 0.5f
                        drawArc(
                            color = Color(0x1EFFFFFF),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - strokePx, size.height - strokePx),
                            style = Stroke(width = strokePx),
                        )
                        if (!batch.cancelled && progressAnim > 0.01f) {
                            rotate(-90f) {
                                drawArc(
                                    brush = Brush.sweepGradient(
                                        listOf(
                                            CelestialPalette.IceCyan,
                                            CelestialPalette.IceCyanLight,
                                            CelestialPalette.Starlight,
                                            CelestialPalette.IceCyan,
                                        ),
                                    ),
                                    startAngle = 0f,
                                    sweepAngle = 360f * progressAnim.coerceIn(0f, 1f),
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = Size(size.width - strokePx, size.height - strokePx),
                                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                                )
                            }
                        }
                        val dotAlpha = if (batch.completed) 0.45f else pulseAlpha
                        drawCircle(
                            color = CelestialPalette.Starlight.copy(alpha = dotAlpha),
                            radius = 3.dp.toPx(),
                            center = center,
                        )
                    }
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = line1,
                    color = CelestialPalette.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val leftSub = when {
                        batch.completed && !batch.ok -> {
                            val filePart = batch.currentFilename.takeIf { it.isNotBlank() }
                            if (filePart != null) "${batch.targetName} · $filePart" else batch.targetName
                        }
                        batch.completed -> "${batch.targetName} · ${NetworkUtils.formatBytes(batch.sentBytes)}"
                        else -> batch.currentFilename.ifBlank { "Preparing…" }
                    }
                    Text(
                        text = leftSub,
                        color = CelestialPalette.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!batch.completed && speedLabel.isNotEmpty()) {
                        Text(
                            text = " · $speedLabel",
                            color = CelestialPalette.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (!batch.completed && remainingFiles > 1 && onSkipItem != null) {
                    CelestialQuietIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Skip file",
                        size = 26.dp,
                        onClick = onSkipItem,
                    )
                    CelestialQuietStopPill(onClick = onCancel)
                } else {
                    CelestialQuietIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = if (batch.completed) "Dismiss" else "Cancel",
                        size = 26.dp,
                        onClick = if (batch.completed) onDismiss else onCancel,
                    )
                }
            }
        }

        CelestialBottomFilament(
            progress = if (batch.cancelled) 0f else progressAnim,
            modifier = Modifier.matchParentSize(),
        )
    }
}
