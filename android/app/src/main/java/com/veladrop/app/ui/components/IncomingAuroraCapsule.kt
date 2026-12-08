package com.veladrop.app.ui.components

import android.graphics.BitmapFactory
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.PassiveClipBanner
import com.veladrop.app.data.ProximityNearbyBanner
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.BatchItemStatus
import com.veladrop.app.protocol.IncomingBatchItemState
import com.veladrop.app.protocol.IncomingBatchState
import com.veladrop.app.protocol.OutgoingBatchState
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
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

const val SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES = 8L * 1024L * 1024L

/**
 * Vela v9 Single-File Receiver Celestial Liquid Island:
 * Compact centered smoked-obsidian glass capsule (~66dp tall, max 308dp wide) beneath the
 * snug Celestial Dome, preserving the exact v7 4-beat causal Genie unfurl & concave arch clip-mask.
 */
@Composable
fun IncomingAuroraCapsule(
    state: IncomingBeamState,
    closing: Boolean = false,
    minimizing: Boolean = false,
    expandNonce: Int = 0,
    onOpen: (IncomingBeamState) -> Unit,
    onShare: (IncomingBeamState) -> Unit,
    onCopy: (IncomingBeamState) -> Unit,
    onOpenLink: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onMinimizeStart: () -> Unit = {},
    onMinimizeComplete: () -> Unit = {},
    onCancelActive: ((String) -> Unit)? = null,
    onInteractionChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val latestState by rememberUpdatedState(state)
    val densityObj = LocalDensity.current
    val density = densityObj.density
    val portalOpen = remember(state.transferId, expandNonce) { Animatable(0f) }
    val emerge = remember(state.transferId, expandNonce) { Animatable(0f) }
    val ingestAnim = remember(state.transferId, expandNonce) { Animatable(0f) }
    val dismissAnim = remember(state.transferId, expandNonce) { Animatable(0f) }
    val minimizeAnim = remember(state.transferId, expandNonce) { Animatable(0f) }
    val contentReveal = remember(state.transferId, expandNonce) { Animatable(0f) }
    val actionsReveal = remember(state.transferId, expandNonce) { Animatable(0f) }
    val autoHideLine = remember(state.transferId, expandNonce) { Animatable(1f) }
    val wasInitiallyCompleted = remember(state.transferId, expandNonce) { state.completed }

    var dragX by remember(state.transferId, expandNonce) { mutableFloatStateOf(0f) }
    var dragY by remember(state.transferId, expandNonce) { mutableFloatStateOf(0f) }
    var isTouching by remember(state.transferId, expandNonce) { mutableStateOf(false) }
    var isDismissing by remember(state.transferId, expandNonce) { mutableStateOf(false) }
    var isMinimizingLocal by remember(state.transferId, expandNonce) { mutableStateOf(false) }
    var dismissStartDragY by remember(state.transferId, expandNonce) { mutableFloatStateOf(0f) }
    var dismissJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val animDragX by animateFloatAsState(
        targetValue = dragX,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "incDragX",
    )
    val animDragY by animateFloatAsState(
        targetValue = dragY,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "incDragY",
    )

    fun triggerMinimizeToPill() {
        val cur = latestState
        if (cur.completed || isDismissing || isMinimizingLocal) return
        val tid = cur.transferId
        isMinimizingLocal = true
        isTouching = false
        onMinimizeStart()
        dismissJob?.cancel()
        dismissJob = scope.launch {
            launch { portalOpen.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
            minimizeAnim.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            val after = latestState
            if (after.transferId == tid && !after.completed) {
                onMinimizeComplete()
            }
        }
    }

    fun triggerWarpDismiss(upward: Boolean = true) {
        if (isDismissing) return
        val closingId = state.transferId
        dismissStartDragY = animDragY
        isDismissing = true
        onInteractionChange?.invoke(true)
        dismissJob?.cancel()
        dismissJob = scope.launch {
            launch {
                delay(95L)
                ingestAnim.snapTo(0f)
                ingestAnim.animateTo(1f, tween(450, easing = LinearEasing))
                ingestAnim.snapTo(0f)
            }
            dismissAnim.animateTo(1f, tween(560, easing = LinearEasing))
            if (state.transferId == closingId) {
                onDismiss()
            }
        }
    }

    // 4-Beat Causal Receive Choreography (0–260ms portal alone -> 240ms birth pulse -> 260–740ms liquid Genie IN -> reveal)
    LaunchedEffect(state.transferId, expandNonce) {
        dismissJob?.cancel()
        dismissJob = null
        isDismissing = false
        isMinimizingLocal = false
        isTouching = false
        dragX = 0f
        dragY = 0f
        dismissStartDragY = 0f
        portalOpen.snapTo(0f)
        emerge.snapTo(0f)
        ingestAnim.snapTo(0f)
        dismissAnim.snapTo(0f)
        minimizeAnim.snapTo(0f)
        contentReveal.snapTo(0f)
        actionsReveal.snapTo(0f)
        autoHideLine.snapTo(1f)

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

    LaunchedEffect(closing, state.transferId) {
        if (closing) triggerWarpDismiss(upward = true)
    }

    LaunchedEffect(minimizing, state.transferId, expandNonce) {
        if (minimizing && !state.completed) triggerMinimizeToPill()
    }

    LaunchedEffect(state.completed, state.transferId) {
        if (!wasInitiallyCompleted && state.completed && state.ok && !isDismissing && !ingestAnim.isRunning) {
            ingestAnim.snapTo(0f)
            ingestAnim.animateTo(1f, tween(950, easing = LinearEasing))
            ingestAnim.snapTo(0f)
        }
    }

    LaunchedEffect(state.completed, state.transferId, isTouching, isDismissing) {
        if (state.completed && !isTouching && !isDismissing) {
            val totalMs = if (state.autoOpened) 2_100 else 3_600
            val remainMs = (totalMs * autoHideLine.value).toInt().coerceAtLeast(180)
            autoHideLine.animateTo(0f, tween(remainMs, easing = LinearEasing))
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = (state.pct / 100f).coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "incomingPct",
    )

    val thumbBitmap = remember(state.thumbBase64, state.savedPath) {
        NetworkUtils.decodeThumbBase64(state.thumbBase64)?.asImageBitmap()
            ?: state.savedPath?.takeIf { state.mime.startsWith("image/") }?.let { path ->
                runCatching {
                    val f = File(path)
                    if (f.exists()) BitmapFactory.decodeFile(path)?.asImageBitmap() else null
                }.getOrNull()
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
        emergePull + portalOpen.value * (if (!state.completed) 0.34f else 0.16f) + upWarp * 0.55f,
        outPullSurge,
    ).coerceIn(0f, 1f)
    val closePortalCollapse = ((d - 0.50f) / 0.50f).coerceIn(0f, 1f)
    val archExpand = (portalOpen.value * (1f - closePortalCollapse)).coerceIn(0f, 1f)

    val portalH = PORTAL_CANVAS_HEIGHT_DP * density
    val padPx = CARD_HALO_PAD_DP * density
    val cardHeightPx = 66f * density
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
    val cardGlowAlpha = 0f

    val contentP = contentReveal.value.coerceIn(0f, 1f)
    val actionsP = actionsReveal.value.coerceIn(0f, 1f)
    val islandShape = RoundedCornerShape(22.dp)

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

        // Layer 2 (MIDDLE): Concave arch pocket clip + liquid S-curve Genie card with 10dp outer halo pad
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
                        translationX = animDragX * (1f - outVac * 0.85f) - minP * 110f * density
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
                            swipeX = sideNorm,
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
                            .height(66.dp)
                            .pointerInput(state.transferId, state.completed) {
                            detectDragGestures(
                                onDragStart = {
                                    isTouching = true
                                    onInteractionChange?.invoke(true)
                                },
                                onDrag = { change, amount ->
                                    if (isDismissing || isMinimizingLocal) return@detectDragGestures
                                    change.consume()
                                    dragX += amount.x
                                    dragY = (dragY + amount.y).coerceAtMost(56f)
                                },
                                onDragEnd = {
                                    if (isDismissing || isMinimizingLocal) return@detectDragGestures
                                    if (!state.completed) {
                                        if (dragY < -44f * density) {
                                            // Active receiving swipe-up minimizes into Celestial Perimeter Pill (never cancels!)
                                            triggerMinimizeToPill()
                                        } else {
                                            dragX = 0f
                                            dragY = 0f
                                            isTouching = false
                                            onInteractionChange?.invoke(false)
                                        }
                                    } else if (dragY < -44f * density || abs(dragX) > 100f * density) {
                                        triggerWarpDismiss(upward = dragY < -44f * density)
                                    } else {
                                        dragX = 0f
                                        dragY = 0f
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                                onDragCancel = {
                                    if (!isDismissing && !isMinimizingLocal) {
                                        dragX = 0f
                                        dragY = 0f
                                        isTouching = false
                                        onInteractionChange?.invoke(false)
                                    }
                                },
                            )
                        }
                        .shadow(18.dp, islandShape, ambientColor = Color.Black.copy(alpha = 0.42f), spotColor = Color.Black.copy(alpha = 0.45f))
                        .celestialIslandSurface(cornerRadius = 22.dp),
                ) {
                    val handoffUrl = remember(state.kind, state.textContent) {
                        if (state.kind == "clipboard") NetworkUtils.extractSingleHandoffUrl(state.textContent) else null
                    }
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
                                thumb = thumbBitmap,
                                icon = if (handoffUrl != null) Icons.Rounded.Link else singleFileIcon(state),
                                progress = if (!state.completed) animatedProgress else null,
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
                                text = when {
                                    handoffUrl != null -> handoffUrl.removePrefix("https://").removePrefix("http://")
                                    state.kind == "clipboard" && !state.textContent.isNullOrBlank() ->
                                        state.textContent.trim().replace('\n', ' ')
                                    else -> state.filename
                                },
                                color = CelestialPalette.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            val subline = when {
                                !state.ok -> state.error ?: "Transfer failed"
                                !state.completed -> "${state.pct}% · ${NetworkUtils.formatBytes(state.sizeBytes)}"
                                handoffUrl != null -> "${NetworkUtils.extractHandoffDomain(handoffUrl)} · ${state.fromName}"
                                state.kind == "clipboard" -> "Copied · ${state.fromName}"
                                else -> "${NetworkUtils.formatBytes(state.sizeBytes)} · ${state.fromName}"
                            }
                            Text(
                                text = subline,
                                color = CelestialPalette.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Spacer(Modifier.width(6.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.graphicsLayer {
                                alpha = actionsP
                                translationY = (1f - actionsP) * 10f * density
                            },
                        ) {
                            if (!state.completed) {
                                CelestialQuietIconButton(
                                    icon = Icons.Rounded.Close,
                                    contentDescription = "Cancel",
                                    size = 26.dp,
                                    onClick = {
                                        onCancelActive?.invoke(state.transferId) ?: triggerWarpDismiss(upward = true)
                                    },
                                )
                            } else if (state.kind != "clipboard" && !state.savedPath.isNullOrBlank()) {
                                CelestialPearlPillButton(
                                    label = "Open",
                                    onClick = {
                                        onOpen(state)
                                        triggerWarpDismiss(upward = true)
                                    },
                                )
                                CelestialQuietIconButton(
                                    icon = Icons.Rounded.Share,
                                    contentDescription = "Share",
                                    onClick = {
                                        onShare(state)
                                        triggerWarpDismiss(upward = true)
                                    },
                                )
                            } else if (handoffUrl != null) {
                                CelestialPearlPillButton(
                                    label = "Open Link",
                                    onClick = {
                                        onOpenLink?.invoke(handoffUrl)
                                        triggerWarpDismiss(upward = true)
                                    },
                                )
                                CelestialQuietIconButton(
                                    icon = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy",
                                    size = 26.dp,
                                    onClick = {
                                        onCopy(state)
                                        triggerWarpDismiss(upward = true)
                                    },
                                )
                            } else if (state.kind == "clipboard") {
                                CelestialPearlPillButton(
                                    label = "Copy",
                                    onClick = {
                                        onCopy(state)
                                        triggerWarpDismiss(upward = true)
                                    },
                                )
                            } else {
                                CelestialQuietIconButton(
                                    icon = Icons.Rounded.Close,
                                    contentDescription = "Close",
                                    onClick = { triggerWarpDismiss(upward = true) },
                                )
                            }
                        }
                    }

                    // Bottom 2dp luminous starlight filament (active transfer progress OR quiet auto-hide timer)
                    CelestialBottomFilament(
                        progress = if (!state.completed) animatedProgress else autoHideLine.value,
                        modifier = Modifier.matchParentSize(),
                    )

                    if (cardGlowAlpha > 0.01f) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color(0xFFF2FAFF).copy(alpha = cardGlowAlpha),
                                            Color(0xFF7DD3FC).copy(alpha = cardGlowAlpha * 0.45f),
                                            Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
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
        val closingId = batch.batchId
        dismissStartDragY = animDragY
        isDismissing = true
        onInteractionChange?.invoke(true)
        dismissJob?.cancel()
        dismissJob = scope.launch {
            launch {
                delay(95L)
                ingestAnim.snapTo(0f)
                ingestAnim.animateTo(1f, tween(450, easing = LinearEasing))
                ingestAnim.snapTo(0f)
            }
            dismissAnim.animateTo(1f, tween(560, easing = LinearEasing))
            if (batch.batchId == closingId) {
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

    LaunchedEffect(closing, batch.batchId) {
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
                runCatching {
                    val f = File(path)
                    if (f.exists()) BitmapFactory.decodeFile(path)?.asImageBitmap() else null
                }.getOrNull()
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
    val headline = when {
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
                    icon = Icons.Rounded.Check,
                    progress = null,
                    checkBadge = previewThumb != null,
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

        CelestialBottomFilament(
            progress = autoHideProgress,
            modifier = Modifier.matchParentSize(),
        )
    }
}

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

    // Hold "Sent" pill (1.1s) with pearl checkmark, then calmly trigger 3-beat portal swallow
    LaunchedEffect(batch.batchId, batch.completed, isTouching, expandNonce, demoStage) {
        if (batch.completed && !isTouching && !isSwallowing && (demoStage == null || demoStage == "sent")) {
            delay(1_100L)
            if (!isTouching && !isSwallowing) {
                triggerThreeBeatSwallow()
            }
        }
    }

    LaunchedEffect(closing, batch.batchId) {
        if (closing && !isSwallowing && demoStage == null) {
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

/**
 * Whisper-quiet 1.3s non-focusable Celestial Smoked Glass pill for passive clipboard sync.
 */
@Composable
fun PassiveClipboardPill(
    banner: PassiveClipBanner,
    closing: Boolean = false,
    onClosed: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(99.dp)
    val emerge = remember(banner.id) { Animatable(0f) }
    val closeAnim = remember(banner.id) { Animatable(0f) }

    LaunchedEffect(banner.id) {
        emerge.snapTo(0f)
        closeAnim.snapTo(0f)
        emerge.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 260f))
    }
    LaunchedEffect(closing, banner.id) {
        if (closing) {
            closeAnim.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
            onClosed?.invoke()
        }
    }

    val e = emerge.value.coerceIn(0f, 1f)
    val c = closeAnim.value.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier
                .graphicsLayer {
                    translationY = (1f - e) * -32f - c * 36f
                    val sc = (0.72f + 0.28f * e) * (1f - c * 0.42f)
                    scaleX = sc
                    scaleY = sc
                    alpha = (e * (1f - c)).coerceIn(0f, 1f)
                }
                .portalCardWarp(warp = ((1f - e) * 0.40f + c * 0.55f).coerceIn(0f, 0.8f), anchorX = 0.5f)
                .shadow(12.dp, shape, ambientColor = Color.Black.copy(alpha = 0.36f))
                .celestialIslandSurface(cornerRadius = 99.dp, rimBoost = 0.92f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (banner.isImage) Icons.Rounded.Image else Icons.Rounded.ContentPaste,
                contentDescription = null,
                tint = CelestialPalette.IceCyanLight,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = banner.customLabel ?: if (banner.isImage) "Image copied from ${banner.fromName}" else "Copied from ${banner.fromName}",
                color = CelestialPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Subtle Celestial Smoked Glass "Nearby · <PeerName>" pill shown on BLE/NFC proximity lock.
 */
@Composable
fun ProximityNearbyPill(
    banner: ProximityNearbyBanner,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(99.dp)
    val emerge = remember(banner.id) { Animatable(0f) }

    LaunchedEffect(banner.id) {
        emerge.snapTo(0f)
        emerge.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 260f))
    }

    val e = emerge.value.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier
                .graphicsLayer {
                    translationY = (1f - e) * -28f
                    val sc = 0.78f + 0.22f * e
                    scaleX = sc
                    scaleY = sc
                    alpha = e
                }
                .shadow(12.dp, shape, ambientColor = Color.Black.copy(alpha = 0.36f))
                .celestialIslandSurface(cornerRadius = 99.dp, rimBoost = 1.05f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(CelestialPalette.IceCyanLight),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Nearby · ${banner.peerName}",
                color = CelestialPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Vela v12 Left-Aligned Celestial Perimeter Pill (26dp tall, ~78-96dp wide):
 * - Smoked Celestial Obsidian (#0A0F1A @ 94%) + recessed track (rgba(255,255,255,0.14))
 * - 2dp luminous Starlight -> Ice-Cyan stroke sweeping clockwise 0% -> 100% from 12 o'clock around entire perimeter via PathMeasure
 * - Subtle glowing leading tip dot + 14dp squircle thumbnail/icon + tabular percentage
 * - Tap to expand cleanly back into full Celestial Liquid Island
 */
@Composable
fun CelestialPerimeterPill(
    progress: Float,
    label: String,
    thumbBitmap: ImageBitmap? = null,
    icon: ImageVector = Icons.Rounded.Description,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(99.dp)
    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.snapTo(0f)
        enterAnim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 280f))
    }
    val animProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "perimeterPillPct",
    )
    val trackPath = remember { Path() }
    val progressPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    val e = enterAnim.value.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .padding(4.dp)
            .graphicsLayer {
                translationY = (1f - e) * -8f * density
                val sc = 0.74f + 0.26f * e
                scaleX = sc
                scaleY = sc
                alpha = e
            },
    ) {
        Box(
            modifier = Modifier
                .height(26.dp)
                .widthIn(min = 74.dp, max = 124.dp)
                .shadow(8.dp, pillShape, ambientColor = Color.Black.copy(alpha = 0.55f), spotColor = Color.Black.copy(alpha = 0.55f))
                .clip(pillShape)
                .background(Color(0xF00A0F1A))
                .clickable(onClick = onExpand),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                if (w <= 4f || h <= 4f) return@Canvas
                val strokePx = 2.dp.toPx()
                val inset = strokePx * 0.5f
                val left = inset
                val top = inset
                val right = w - inset
                val bottom = h - inset
                val r = ((bottom - top) * 0.5f).coerceAtLeast(1f)
                val midX = (left + right) * 0.5f

                // Clockwise rounded-capsule outline starting at exact 12 o'clock top-center
                trackPath.reset()
                trackPath.moveTo(midX, top)
                trackPath.lineTo((right - r).coerceAtLeast(midX), top)
                trackPath.arcTo(
                    rect = Rect(right - 2f * r, top, right, bottom),
                    startAngleDegrees = -90f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                trackPath.lineTo((left + r).coerceAtMost(midX), bottom)
                trackPath.arcTo(
                    rect = Rect(left, top, left + 2f * r, bottom),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                trackPath.lineTo(midX, top)

                // Recessed perimeter track (rgba(255,255,255,0.14))
                drawPath(
                    path = trackPath,
                    color = Color(0x24FFFFFF),
                    style = Stroke(width = strokePx),
                )

                val p = animProgress.coerceIn(0f, 1f)
                if (p > 0.004f) {
                    pathMeasure.setPath(trackPath, forceClosed = false)
                    val totalLen = pathMeasure.length
                    val sweepLen = (totalLen * p).coerceAtLeast(0f)
                    if (sweepLen > 1f) {
                        progressPath.reset()
                        pathMeasure.getSegment(0f, sweepLen, progressPath, startWithMoveTo = true)
                        drawPath(
                            path = progressPath,
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    CelestialPalette.Starlight,
                                    CelestialPalette.IceCyanLight,
                                    CelestialPalette.IceCyan,
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(w, h),
                            ),
                            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        if (p < 0.995f) {
                            val tip = pathMeasure.getPosition(sweepLen)
                            if (tip != Offset.Unspecified) {
                                val haloR = 4.5.dp.toPx()
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0f to Color(0xFFF2FAFF),
                                        0.45f to Color(0x887DD3FC),
                                        1f to Color.Transparent,
                                        center = tip,
                                        radius = haloR,
                                    ),
                                    radius = haloR,
                                    center = tip,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x1EFFFFFF)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (thumbBitmap != null) {
                        Image(
                            bitmap = thumbBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = CelestialPalette.IceCyanLight,
                            modifier = Modifier.size(10.dp),
                        )
                    }
                }
                Text(
                    text = label,
                    color = CelestialPalette.Starlight,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
fun IncomingPerimeterPillOverlayContent(
    single: IncomingBeamState?,
    batch: IncomingBatchState?,
    onExpand: () -> Unit,
) {
    if (batch != null) {
        val activeItem = batch.items.getOrNull(batch.activeIndex) ?: batch.items.firstOrNull()
        val thumbBmp = remember(activeItem?.thumbBase64, activeItem?.savedPath) {
            NetworkUtils.decodeThumbBase64(activeItem?.thumbBase64)?.asImageBitmap()
        }
        val activeNum = (batch.activeIndex + 1).coerceIn(1, batch.totalFiles.coerceAtLeast(1))
        CelestialPerimeterPill(
            progress = batch.aggregatePct / 100f,
            label = "$activeNum/${batch.totalFiles} · ${batch.aggregatePct}%",
            thumbBitmap = thumbBmp,
            icon = activeItem?.let { batchFileIcon(it.mime, it.filename) } ?: Icons.Rounded.Description,
            onExpand = onExpand,
        )
    } else if (single != null) {
        val thumbBmp = remember(single.thumbBase64) {
            NetworkUtils.decodeThumbBase64(single.thumbBase64)?.asImageBitmap()
        }
        CelestialPerimeterPill(
            progress = single.pct / 100f,
            label = "${single.pct}%",
            thumbBitmap = thumbBmp,
            icon = singleFileIcon(single),
            onExpand = onExpand,
        )
    }
}

@Composable
fun OutgoingPerimeterPillOverlayContent(
    batch: OutgoingBatchState?,
    onExpand: () -> Unit,
) {
    val active = batch ?: return
    val currentNum = (active.currentIndex + 1).coerceIn(1, active.totalFiles.coerceAtLeast(1))
    val label = if (active.totalFiles > 1) "$currentNum/${active.totalFiles} · ${active.pct}%" else "${active.pct}%"
    CelestialPerimeterPill(
        progress = active.pct / 100f,
        label = label,
        thumbBitmap = null,
        icon = Icons.Rounded.ArrowUpward,
        onExpand = onExpand,
    )
}

@Composable
private fun CelestialSquircleThumb(
    thumb: ImageBitmap?,
    icon: ImageVector,
    progress: Float?,
    checkFlash: Boolean = false,
    checkBadge: Boolean = false,
) {
    if (progress != null) {
        // 44dp luminous circular progress ring (2.2dp) wrapping 36dp squircle thumbnail cleanly
        Box(
            modifier = Modifier.size(44.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 2.2.dp.toPx()
                val inset = strokePx * 0.5f
                drawArc(
                    color = Color(0x1CFFFFFF),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    style = Stroke(width = strokePx),
                )
                val p = progress.coerceIn(0.03f, 1f)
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
                        sweepAngle = 360f * p,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - strokePx, size.height - strokePx),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
            val innerShape = RoundedCornerShape(14.dp)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(innerShape)
                    .background(Color(0x14FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = CelestialPalette.QuietIcon,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (checkFlash) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC0D1B2E)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Saved",
                            tint = CelestialPalette.Starlight,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    } else {
        // Settled 40x40 squircle thumbnail or minimal monochrome frosted pearl square
        val squircle = RoundedCornerShape(12.dp)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(squircle)
                .background(Color(0x16D7ECFF))
                .border(0.7.dp, Color(0x30DCE7F7), squircle),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CelestialPalette.Starlight,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (checkBadge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(Color(0xE60B1120))
                        .border(0.7.dp, CelestialPalette.RimTopPeak, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = CelestialPalette.Starlight,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CelestialPearlPillButton(
    label: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(CelestialPalette.PearlPillBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = CelestialPalette.PearlPillInk,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CelestialQuietIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp = 28.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(CelestialPalette.QuietButtonBg)
            .border(0.7.dp, CelestialPalette.QuietButtonBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = CelestialPalette.QuietIcon,
            modifier = Modifier.size(13.5.dp),
        )
    }
}

@Composable
private fun CelestialQuietStopPill(
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = Modifier
            .height(26.dp)
            .clip(shape)
            .background(if (pressed) Color(0x2EF47282) else CelestialPalette.QuietButtonBg)
            .border(0.7.dp, CelestialPalette.QuietButtonBorder, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Stop",
            color = if (pressed) Color(0xFFFFD6DC) else CelestialPalette.QuietIcon,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun singleFileIcon(state: IncomingBeamState): ImageVector = when {
    state.completed && !state.ok -> Icons.Rounded.ErrorOutline
    state.kind == "clipboard" -> Icons.Rounded.ContentCopy
    state.kind == "image" -> Icons.Rounded.Image
    else -> batchFileIcon(state.mime, state.filename)
}

private fun batchFileIcon(mime: String, filename: String): ImageVector {
    val cat = NetworkUtils.classifyFileCategory(filename, mime)
    return when (cat) {
        "Images" -> Icons.Rounded.Image
        "Videos" -> Icons.Rounded.VideoFile
        "Audio" -> Icons.Rounded.AudioFile
        "Archives" -> Icons.Rounded.FolderZip
        else -> Icons.Rounded.Description
    }
}
