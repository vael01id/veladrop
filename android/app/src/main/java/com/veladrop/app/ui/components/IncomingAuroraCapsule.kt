package com.veladrop.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.ui.graphics.Brush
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
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.net.NetworkUtils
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
        val closingId = latestState.transferId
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
            if (latestState.transferId == closingId) {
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

        if (closing) {
            // Freshly un-minimized cancelled card: keep card visible while triggerWarpDismiss opens portal & swallows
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

    LaunchedEffect(closing, state.transferId, expandNonce) {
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
                NetworkUtils.decodeSampledBitmap(path, 192)?.asImageBitmap()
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
                                            Color(0xFFF5F7FA).copy(alpha = cardGlowAlpha),
                                            Color(0xFFCBD5E1).copy(alpha = cardGlowAlpha * 0.45f),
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
