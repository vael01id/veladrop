package com.veladrop.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.BatchItemStatus
import com.veladrop.app.protocol.IncomingBatchItemState
import com.veladrop.app.protocol.IncomingBatchState
import com.veladrop.app.ui.shaders.CARD_HALO_PAD_DP
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.PortalForegroundLipOverlay
import com.veladrop.app.ui.shaders.WhitePearlPortalDomeCanvas
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.evaluateLiquidCardIn
import com.veladrop.app.ui.shaders.evaluateLiquidCardOut
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Vela v9 Receiver Multi-File Batch Celestial Liquid Island:
 * Collapses dual boxes into ONE compact sculpted smoked-glass capsule (~66dp tall, max 308dp wide)
 * with 2.2dp circular active-file ring, single quiet metadata line (`2 / 5 · 48% · 4.4 MB/s`),
 * bottom 2dp total-batch starlight filament, at most 2 subtle 4dp/8dp depth slivers, 1-by-1 peel-off,
 * and compact single-row Summary Island (`5 files saved · [Open]`).
 */
@Composable
fun IncomingBatchDeckCapsule(
    batch: IncomingBatchState,
    closing: Boolean = false,
    minimizing: Boolean = false,
    expandNonce: Int = 0,
    onOpenFolder: (saveDir: String?, primaryPath: String?) -> Unit,
    onSkipItem: (batchId: String, transferId: String) -> Unit = { _, _ -> },
    onStopAll: (batchId: String) -> Unit = {},
    onDismiss: () -> Unit,
    onMinimizeStart: () -> Unit = {},
    onMinimizeComplete: () -> Unit = {},
    onInteractionChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val latestBatch by rememberUpdatedState(batch)
    val densityObj = LocalDensity.current
    val density = densityObj.density

    val portalOpen = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val emerge = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val ingestAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val dismissAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val minimizeAnim = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val contentReveal = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val actionsReveal = remember(batch.batchId, expandNonce) { Animatable(0f) }
    val autoHideLine = remember(batch.batchId, expandNonce) { Animatable(1f) }

    var dragX by remember(batch.batchId, expandNonce) { mutableFloatStateOf(0f) }
    var dragY by remember(batch.batchId, expandNonce) { mutableFloatStateOf(0f) }
    var isTouching by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var isDismissing by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var isMinimizingLocal by remember(batch.batchId, expandNonce) { mutableStateOf(false) }
    var dismissStartDragY by remember(batch.batchId, expandNonce) { mutableFloatStateOf(0f) }
    var dismissJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // Dedicated 1:1 horizontal swipe state for active front card + detached fling-out overlay
    val swipeOffsetX = remember(batch.batchId) { Animatable(0f) }
    var flingingItem by remember(batch.batchId) { mutableStateOf<IncomingBatchItemState?>(null) }
    val flingOffsetX = remember(batch.batchId) { Animatable(0f) }
    var flingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val animDragX by animateFloatAsState(
        targetValue = dragX,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "batchDragX",
    )
    val animDragY by animateFloatAsState(
        targetValue = dragY,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "batchDragY",
    )

    fun triggerMinimizeToPill() {
        val cur = latestBatch
        if (cur.finished || isDismissing || isMinimizingLocal) return
        val bId = cur.batchId
        isMinimizingLocal = true
        isTouching = false
        onMinimizeStart()
        dismissJob?.cancel()
        dismissJob = scope.launch {
            launch { portalOpen.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
            minimizeAnim.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            val after = latestBatch
            if (after.batchId == bId && !after.finished) {
                onMinimizeComplete()
            }
        }
    }

    fun triggerWarpDismiss(upward: Boolean = true) {
        if (isDismissing) return
        val closingId = latestBatch.batchId
        dismissStartDragY = animDragY
        isDismissing = true
        isMinimizingLocal = false
        onInteractionChange?.invoke(true)
        dismissJob?.cancel()
        dismissJob = scope.launch {
            // Ensure Celestial Portal dome is visibly open (e.g. after un-minimizing from perimeter pill)
            // before running the liquid swallow into the open portal!
            if (portalOpen.value < 0.85f) {
                if (emerge.value < 0.85f) {
                    launch { emerge.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
                    launch { contentReveal.animateTo(1f, tween(150, easing = FastOutSlowInEasing)) }
                    launch { actionsReveal.animateTo(1f, tween(150, easing = FastOutSlowInEasing)) }
                }
                portalOpen.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
            }
            launch {
                delay(95L)
                ingestAnim.snapTo(0f)
                ingestAnim.animateTo(1f, tween(450, easing = LinearEasing))
                ingestAnim.snapTo(0f)
            }
            dismissAnim.animateTo(1f, tween(560, easing = LinearEasing))
            if (latestBatch.batchId == closingId) {
                onDismiss()
            }
        }
    }

    LaunchedEffect(batch.batchId, expandNonce) {
        dismissJob?.cancel()
        dismissJob = null
        flingJob?.cancel()
        flingJob = null
        flingingItem = null
        isDismissing = false
        isMinimizingLocal = false
        isTouching = false
        dragX = 0f
        dragY = 0f
        dismissStartDragY = 0f
        swipeOffsetX.snapTo(0f)
        flingOffsetX.snapTo(0f)
        portalOpen.snapTo(0f)
        emerge.snapTo(0f)
        ingestAnim.snapTo(0f)
        dismissAnim.snapTo(0f)
        minimizeAnim.snapTo(0f)
        contentReveal.snapTo(0f)
        actionsReveal.snapTo(0f)
        autoHideLine.snapTo(1f)

        if (closing) {
            // Freshly un-minimized cancelled batch: keep card visible while triggerWarpDismiss opens portal & swallows
            emerge.snapTo(1f)
            contentReveal.snapTo(1f)
            actionsReveal.snapTo(1f)
            return@LaunchedEffect
        }

        launch { portalOpen.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
        delay(240L)
        launch {
            ingestAnim.snapTo(0f)
            ingestAnim.animateTo(1f, tween(950, easing = LinearEasing))
            ingestAnim.snapTo(0f)
        }
        delay(20L)
        launch {
            emerge.animateTo(1f, tween(480, easing = LinearEasing))
        }
        delay(150L)
        launch { contentReveal.animateTo(1f, tween(210, easing = FastOutSlowInEasing)) }
        delay(60L)
        actionsReveal.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
    }

    LaunchedEffect(closing, batch.batchId, expandNonce) {
        if (closing) triggerWarpDismiss(upward = true)
    }

    LaunchedEffect(minimizing, batch.batchId, expandNonce) {
        if (minimizing && !batch.finished) triggerMinimizeToPill()
    }

    LaunchedEffect(batch.finished, batch.batchId) {
        if (batch.finished && !batch.cancelled && !isDismissing && !ingestAnim.isRunning) {
            ingestAnim.snapTo(0f)
            ingestAnim.animateTo(1f, tween(850, easing = LinearEasing))
            ingestAnim.snapTo(0f)
        }
    }

    LaunchedEffect(batch.finished, batch.cancelled, batch.batchId, isTouching, isDismissing) {
        if (batch.finished && !isTouching && !isDismissing) {
            val totalMs = if (batch.cancelled) 2_500 else 4_500
            val remainMs = (totalMs * autoHideLine.value).toInt().coerceAtLeast(180)
            autoHideLine.animateTo(0f, tween(remainMs, easing = LinearEasing))
        }
    }

    val shaderTime = rememberShaderTime(active = true)
    val eClamped = emerge.value.coerceIn(0f, 1f)
    val d = dismissAnim.value.coerceIn(0f, 1f)
    val upWarp = if (isDismissing) 0f else (-animDragY / 220f).coerceIn(0f, 1f)
    val sideNorm = (animDragX / 360f).coerceIn(-1f, 1f)
    val outVac = (d / 0.50f).coerceIn(0f, 1f)
    val outPullSurge = if (isDismissing && d < 0.54f) {
        (0.45f + 0.50f * (d / 0.30f).coerceIn(0f, 1f))
    } else if (isDismissing) {
        0.95f * (1f - ((d - 0.54f) / 0.46f).coerceIn(0f, 1f))
    } else 0f
    val emergePull = if (eClamped > 0.001f) (1f - eClamped) * 0.65f else 0f
    val archPull = maxOf(
        emergePull + portalOpen.value * (if (!batch.finished) 0.36f else 0.16f) + upWarp * 0.55f,
        outPullSurge,
    ).coerceIn(0f, 1f)
    val closePortalCollapse = ((d - 0.50f) / 0.50f).coerceIn(0f, 1f)
    val archExpand = (portalOpen.value * (1f - closePortalCollapse)).coerceIn(0f, 1f)

    val portalH = PORTAL_CANVAS_HEIGHT_DP * density
    val padPx = CARD_HALO_PAD_DP * density
    val cardHeightPx = (if (batch.finished) 66f else 74f) * density
    val archMetrics = computePortalArchMetrics(
        portalHeightPx = portalH,
        expand = archExpand,
        pull = archPull,
        ingest = ingestAnim.value,
    )
    val statusBarTopPx = WindowInsets.statusBars.getTop(densityObj).toFloat()
    val settledTopPx = statusBarTopPx + 72f * density
    val kin = if (isDismissing || d > 0.001f) {
        evaluateLiquidCardOut(
            vacProgress = outVac,
            startTopPx = settledTopPx + dismissStartDragY,
            settledTopPx = settledTopPx,
            cardHeightPx = cardHeightPx,
            archPeakPx = archMetrics.archPeakPx,
            portalHeightPx = portalH,
            padPx = padPx,
        )
    } else {
        evaluateLiquidCardIn(
            progress = eClamped,
            settledTopPx = settledTopPx,
            cardHeightPx = cardHeightPx,
            archPeakPx = archMetrics.archPeakPx,
            portalHeightPx = portalH,
            padPx = padPx,
        )
    }
    val effectiveWarp = if (isDismissing) kin.warp else maxOf(kin.warp, upWarp * 0.55f)
    val effectiveTopWidth = if (!isDismissing && kin.warp <= 0.004f && upWarp > 0.004f) -1f else kin.topWidth
    val effectiveBotWidth = if (!isDismissing && kin.warp <= 0.004f && upWarp > 0.004f) -1f else kin.botWidth
    val cardAlpha = if (kin.visible) 1f else 0f

    val contentP = contentReveal.value.coerceIn(0f, 1f)
    val actionsP = actionsReveal.value.coerceIn(0f, 1f)
    val aggProgress by animateFloatAsState(
        targetValue = (batch.aggregatePct / 100f).coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "batchAggPct",
    )

    val skipThresholdPx = 64f * density
    val liveFrontDragX = if (!batch.finished) swipeOffsetX.value else 0f
    val swipeProgress = if (!batch.finished) (abs(liveFrontDragX) / skipThresholdPx).coerceIn(0f, 1f) else 0f
    val isLiveDeckSwiping = !batch.finished && (isTouching && abs(liveFrontDragX) > 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PORTAL_CANVAS_HEIGHT_DP.dp),
    ) {
        // Layer 1 (BEHIND card): Volumetric Celestial Light Dome (260dp, early-out uv.y > 0.72)
        WhitePearlPortalDomeCanvas(
            expand = archExpand,
            focusX = 0.5f,
            timeProvider = { shaderTime.value },
            pull = archPull,
            ingest = ingestAnim.value,
            modifier = Modifier.fillMaxSize(),
        )

        // Layer 2 (MIDDLE): Concave arch pocket clip + liquid S-curve Genie deck with 10dp outer halo pad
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
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = (72f - CARD_HALO_PAD_DP).dp)
                    .graphicsLayer {
                        val minP = minimizeAnim.value.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        // Never shift the outer deck container horizontally during active multi-file swipe!
                        translationX = (if (batch.finished) animDragX * (1f - outVac * 0.85f) else 0f) - minP * 110f * density
                        translationY = kin.translationYPx + (if (isDismissing) 0f else animDragY) - minP * 58f * density
                        scaleX = kin.scaleX * (1f - minP * 0.52f)
                        scaleY = kin.scaleY * (1f - minP * 0.52f)
                        alpha = cardAlpha * (1f - minP)
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .portalCardWarp(
                            warp = effectiveWarp,
                            anchorX = 0.5f,
                            swipeX = if (batch.finished) sideNorm else 0f,
                            blurPx = kin.blurPx,
                            topWidth = effectiveTopWidth,
                            botWidth = effectiveBotWidth,
                            padPx = padPx,
                            cornerRadiusPx = 22f * density,
                            lipLocalY = kin.lipLocalY,
                            lipScaleY = kin.scaleY,
                            lipDecayPx = kin.lipDecayPx,
                            lipHeat = kin.lipHeat,
                            haloBoost = kin.haloBoost,
                            rimPower = kin.rimPower,
                            throatGlow = kin.throatGlow,
                            timeProvider = { shaderTime.value },
                        )
                        .padding(CARD_HALO_PAD_DP.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 324.dp)
                            .fillMaxWidth(0.86f)
                            .pointerInput(batch.batchId, batch.finished) {
                            var axisLocked = 0 // 0 = undecided, 1 = horizontal card skip, 2 = vertical deck pull
                            detectDragGestures(
                                onDragStart = {
                                    axisLocked = 0
                                    isTouching = true
                                    onInteractionChange?.invoke(true)
                                },
                                onDrag = { change, amount ->
                                    if (isDismissing || isMinimizingLocal) return@detectDragGestures
                                    change.consume()
                                    if (!latestBatch.finished) {
                                        if (axisLocked == 0 && (abs(amount.x) > 2f || abs(amount.y) > 2f)) {
                                            axisLocked = if (abs(amount.x) >= abs(amount.y) * 0.85f) 1 else 2
                                        }
                                        if (axisLocked == 1) {
                                            dragY = 0f
                                            val nextX = swipeOffsetX.value + amount.x
                                            scope.launch { swipeOffsetX.snapTo(nextX) }
                                        } else {
                                            dragY = (dragY + amount.y).coerceAtMost(56f)
                                        }
                                    } else {
                                        dragX += amount.x
                                        dragY = (dragY + amount.y).coerceAtMost(56f)
                                    }
                                },
                                onDragEnd = {
                                    if (isDismissing || isMinimizingLocal) return@detectDragGestures
                                    val curBatch = latestBatch
                                    val remainingActive = curBatch.items.filter {
                                        it.status == BatchItemStatus.QUEUED ||
                                            it.status == BatchItemStatus.RECEIVING ||
                                            it.status == BatchItemStatus.PEELING
                                    }
                                    val activeItem = remainingActive.firstOrNull()
                                    val curSwipeX = swipeOffsetX.value
                                    if (!curBatch.finished && axisLocked == 1) {
                                        if (activeItem != null && abs(curSwipeX) > skipThresholdPx) {
                                            // Detach front card to finish flinging out while slot 1 is ALREADY at scale 1.0, y = 0!
                                            val flingDir = if (curSwipeX >= 0f) 1f else -1f
                                            flingingItem = activeItem
                                            flingJob?.cancel()
                                            flingJob = scope.launch {
                                                flingOffsetX.snapTo(curSwipeX)
                                                flingOffsetX.animateTo(
                                                    targetValue = flingDir * 340f * density,
                                                    animationSpec = tween(160, easing = FastOutSlowInEasing),
                                                )
                                                flingingItem = null
                                            }
                                            scope.launch { swipeOffsetX.snapTo(0f) }
                                            if (remainingActive.size > 1) {
                                                onSkipItem(curBatch.batchId, activeItem.transferId)
                                            } else {
                                                onStopAll(curBatch.batchId)
                                            }
                                        } else {
                                            scope.launch {
                                                swipeOffsetX.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
                                                )
                                            }
                                        }
                                        dragY = 0f
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    } else if (dragY < -44f * density || (curBatch.finished && abs(dragX) > 100f * density)) {
                                        if (!curBatch.finished) {
                                            // Active receiving swipe-up minimizes into Celestial Perimeter Pill (never cancels!)
                                            triggerMinimizeToPill()
                                        } else {
                                            triggerWarpDismiss(upward = dragY < -44f * density)
                                        }
                                    } else {
                                        dragX = 0f
                                        dragY = 0f
                                        scope.launch { swipeOffsetX.animateTo(0f, spring(0.78f, Spring.StiffnessMedium)) }
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                                onDragCancel = {
                                    if (!isDismissing && !isMinimizingLocal) {
                                        dragX = 0f
                                        dragY = 0f
                                        scope.launch { swipeOffsetX.animateTo(0f, spring(0.78f, Spring.StiffnessMedium)) }
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                            )
                        },
                ) {
                    if (batch.finished) {
                        BatchSummaryIslandCard(
                            batch = batch,
                            contentP = contentP,
                            actionsP = actionsP,
                            autoHideProgress = autoHideLine.value,
                            density = density,
                            onOpenFolder = {
                                onOpenFolder(batch.saveDir, batch.primarySavedPath)
                                triggerWarpDismiss(upward = true)
                            },
                        )
                    } else {
                        // Active Batch Island + at most 2 ultra-delicate frosted slivers peeking 4dp & 8dp underneath
                        val remaining = batch.items.filter {
                            it.status == BatchItemStatus.QUEUED ||
                                it.status == BatchItemStatus.RECEIVING ||
                                it.status == BatchItemStatus.PEELING
                        }
                        val visibleDeck = remaining.take(3) // 0 = main capsule, 1 = 4dp sliver, 2 = 8dp sliver

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                        ) {
                            visibleDeck.indices.reversed().forEach { slotIdx ->
                                val item = visibleDeck[slotIdx]
                                key(item.transferId) {
                                    BatchIslandDeckLayer(
                                        item = item,
                                        slotIdx = slotIdx,
                                        batchTotal = batch.totalFiles,
                                        remainingFiles = remaining.size,
                                        aggProgress = aggProgress,
                                        throughputMbps = batch.throughputMbps,
                                        contentP = contentP,
                                        actionsP = actionsP,
                                        frontDragX = if (slotIdx == 0) liveFrontDragX else 0f,
                                        swipeProgress = swipeProgress,
                                        isLiveSwiping = isLiveDeckSwiping,
                                        density = density,
                                        onSkipItem = { onSkipItem(batch.batchId, item.transferId) },
                                        onStopAll = { onStopAll(batch.batchId) },
                                    )
                                }
                            }
                            // Detached front card gracefully completing its horizontal fling-out above the newly active card
                            flingingItem?.let { fling ->
                                key("fling-${fling.transferId}") {
                                    BatchIslandDeckLayer(
                                        item = fling,
                                        slotIdx = 0,
                                        batchTotal = batch.totalFiles,
                                        remainingFiles = (remaining.size + 1).coerceAtLeast(2),
                                        aggProgress = aggProgress,
                                        throughputMbps = batch.throughputMbps,
                                        contentP = 1f,
                                        actionsP = 1f,
                                        frontDragX = flingOffsetX.value,
                                        swipeProgress = 1f,
                                        isLiveSwiping = true,
                                        density = density,
                                        onSkipItem = {},
                                        onStopAll = {},
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        }

        // Layer 3 (IN FRONT of card neck, pointer-transparent): 3D Overhang Canopy + Piercing Seam + Rim Sweep + 26 Motes
        PortalForegroundLipOverlay(
            expand = archExpand,
            focusX = 0.5f,
            timeProvider = { shaderTime.value },
            pull = archPull,
            ingest = ingestAnim.value,
            pierce = kin.pierceActive,
            seamCx = 0.5f,
            seamWidth = kin.seamWidthNorm,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun BatchIslandDeckLayer(
    item: IncomingBatchItemState,
    slotIdx: Int,
    batchTotal: Int,
    remainingFiles: Int,
    aggProgress: Float,
    throughputMbps: Double,
    contentP: Float,
    actionsP: Float,
    frontDragX: Float,
    swipeProgress: Float,
    isLiveSwiping: Boolean,
    density: Float,
    onSkipItem: () -> Unit,
    onStopAll: () -> Unit,
) {
    val islandShape = RoundedCornerShape(22.dp)
    val isFront = slotIdx == 0
    val isPeeling = isFront && item.status == BatchItemStatus.PEELING

    // True live deck parallax: back cards stay at x=0 and advance smoothly 1:1 with front swipeProgress
    val targetScale = when (slotIdx) {
        0 -> 1.0f
        1 -> 0.94f + 0.06f * swipeProgress
        else -> 0.88f + 0.06f * swipeProgress
    }
    val targetOffsetY = when (slotIdx) {
        0 -> 0f
        1 -> 4f * (1f - swipeProgress)
        else -> 8f - 4f * swipeProgress
    }
    val targetAlpha = when (slotIdx) {
        0 -> 1.0f
        1 -> 0.65f + 0.35f * swipeProgress
        else -> 0.40f + 0.25f * swipeProgress
    }

    val scaleState = remember(item.transferId) { Animatable(targetScale) }
    val offsetYState = remember(item.transferId) { Animatable(targetOffsetY) }
    val alphaState = remember(item.transferId) { Animatable(targetAlpha) }

    LaunchedEffect(targetScale, isLiveSwiping) {
        if (isLiveSwiping || abs(scaleState.value - targetScale) < 0.004f) {
            scaleState.snapTo(targetScale)
        } else {
            scaleState.animateTo(targetScale, spring(dampingRatio = 0.78f, stiffness = 240f))
        }
    }
    LaunchedEffect(targetOffsetY, isLiveSwiping) {
        if (isLiveSwiping || abs(offsetYState.value - targetOffsetY) < 0.1f) {
            offsetYState.snapTo(targetOffsetY)
        } else {
            offsetYState.animateTo(targetOffsetY, spring(dampingRatio = 0.78f, stiffness = 240f))
        }
    }
    LaunchedEffect(targetAlpha, isLiveSwiping) {
        if (isLiveSwiping || abs(alphaState.value - targetAlpha) < 0.004f) {
            alphaState.snapTo(targetAlpha)
        } else {
            alphaState.animateTo(targetAlpha, tween(180, easing = FastOutSlowInEasing))
        }
    }

    val peelAnim = remember(item.transferId) { Animatable(0f) }
    LaunchedEffect(isPeeling) {
        if (isPeeling) {
            peelAnim.snapTo(0f)
            peelAnim.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
        } else {
            peelAnim.snapTo(0f)
        }
    }

    val itemProgress by animateFloatAsState(
        targetValue = (item.pct / 100f).coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "islandItemPct",
    )

    val thumbBmp = remember(item.thumbBase64, item.savedPath) {
        NetworkUtils.decodeThumbBase64(item.thumbBase64)?.asImageBitmap()
            ?: item.savedPath?.takeIf { item.mime.startsWith("image/") }?.let { path ->
                NetworkUtils.decodeSampledBitmap(path, 192)?.asImageBitmap()
            }
    }

    val peel = peelAnim.value
    val frontFadeOut = if (isFront) (1f - (abs(frontDragX) / (300f * density)).coerceIn(0f, 1f)) else 1f
    val showCardContent = isFront || (slotIdx == 1 && swipeProgress > 0.04f)
    val innerContentAlpha = if (isFront) contentP else (0.15f + 0.85f * swipeProgress).coerceIn(0f, 1f) * contentP

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp)
            .graphicsLayer {
                translationX = if (isFront) frontDragX else 0f
                rotationZ = if (isFront) ((frontDragX / 300f) * 4f).coerceIn(-8f, 8f) else 0f
                scaleX = scaleState.value * (1f - peel * 0.04f)
                scaleY = scaleState.value * (1f - peel * 0.04f)
                translationY = (offsetYState.value + peel * 22f) * density
                alpha = (alphaState.value * frontFadeOut * (1f - peel * 0.86f)).coerceIn(0f, 1f)
            }
            .shadow(
                elevation = if (isFront) 18.dp else (6 - slotIdx * 2).coerceAtLeast(2).dp,
                shape = islandShape,
                ambientColor = Color.Black.copy(alpha = if (isFront) 0.42f else 0.22f),
            )
            .celestialIslandSurface(
                cornerRadius = 22.dp,
                rimBoost = if (isFront) (if (isPeeling) 1.30f else 1.0f) else (0.55f + 0.45f * swipeProgress),
            ),
    ) {
        if (showCardContent) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.graphicsLayer {
                        alpha = innerContentAlpha
                        translationY = (1f - contentP) * 10f * density
                    },
                ) {
                    CelestialSquircleThumb(
                        thumb = thumbBmp,
                        icon = batchFileIcon(item.mime, item.filename),
                        progress = if (isPeeling) 1f else itemProgress,
                        checkFlash = isPeeling,
                    )
                }

                Spacer(Modifier.width(8.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer {
                            alpha = innerContentAlpha
                            translationY = (1f - contentP) * 10f * density
                        },
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = item.filename,
                        color = CelestialPalette.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    val speedText = NetworkUtils.formatThroughput(throughputMbps)
                    val curNum = (item.index + 1).coerceIn(1, batchTotal.coerceAtLeast(1))
                    val metaLine = buildString {
                        append("$curNum / $batchTotal · ${item.pct}%")
                        if (speedText.isNotEmpty()) append(" · $speedText")
                    }
                    Text(
                        text = metaLine,
                        color = if (isPeeling) CelestialPalette.IceCyanLight else CelestialPalette.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.width(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.graphicsLayer {
                        alpha = actionsP
                        translationY = (1f - actionsP) * 10f * density
                    },
                ) {
                    if (remainingFiles > 1) {
                        CelestialQuietIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Skip file",
                            size = 26.dp,
                            onClick = onSkipItem,
                        )
                        CelestialQuietStopPill(onClick = onStopAll)
                    } else {
                        CelestialQuietIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Cancel",
                            size = 26.dp,
                            onClick = onStopAll,
                        )
                    }
                }
            }

            // Custom 2dp bottom starlight filament showing aggregate batch progress
            CelestialBottomFilament(
                progress = aggProgress,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

@Composable
private fun BatchSummaryIslandCard(
    batch: IncomingBatchState,
    contentP: Float,
    actionsP: Float,
    autoHideProgress: Float,
    density: Float,
    onOpenFolder: () -> Unit,
) {
    val islandShape = RoundedCornerShape(22.dp)
    val savedCount = batch.completedCount
    val cancelledEmpty = batch.cancelled && savedCount == 0
    val headline = when {
        cancelledEmpty -> "Cancelled"
        batch.cancelled -> "$savedCount saved · Cancelled"
        batch.failedCount > 0 -> "$savedCount of ${batch.totalFiles} saved"
        else -> "$savedCount files saved"
    }
    val sizeLabel = NetworkUtils.formatBytes(batch.receivedBytes)
    val previewThumb = remember(batch.batchId, batch.items) {
        batch.items.firstNotNullOfOrNull { it.thumbBase64 }?.let { NetworkUtils.decodeThumbBase64(it)?.asImageBitmap() }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .shadow(18.dp, islandShape, ambientColor = Color.Black.copy(alpha = 0.42f))
            .celestialIslandSurface(cornerRadius = 22.dp, rimBoost = 1.12f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.graphicsLayer {
                    alpha = contentP
                    translationY = (1f - contentP) * 10f * density
                },
            ) {
                CelestialSquircleThumb(
                    thumb = previewThumb,
                    icon = if (cancelledEmpty) Icons.Rounded.Close else Icons.Rounded.Check,
                    progress = null,
                    checkBadge = previewThumb != null && !cancelledEmpty,
                )
            }

            Spacer(Modifier.width(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        alpha = contentP
                        translationY = (1f - contentP) * 10f * density
                    },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = headline,
                    color = CelestialPalette.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$sizeLabel · ",
                        color = CelestialPalette.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = batch.fromName,
                        color = CelestialPalette.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            if (!cancelledEmpty) {
                Spacer(Modifier.width(6.dp))

                // Compact inline Frosted Pearl-Glass Open pill (zero duplicate Dismiss button — swipe or auto-hide!)
                Box(
                    modifier = Modifier.graphicsLayer {
                        alpha = actionsP
                        translationY = (1f - actionsP) * 10f * density
                    },
                ) {
                    CelestialPearlPillButton(
                        label = "Open",
                        onClick = onOpenFolder,
                    )
                }
            }
        }

        CelestialBottomFilament(
            progress = autoHideProgress,
            modifier = Modifier.matchParentSize(),
        )
    }
}
