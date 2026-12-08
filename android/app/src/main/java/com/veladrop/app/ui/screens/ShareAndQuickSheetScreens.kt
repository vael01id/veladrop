package com.veladrop.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.QuickDragBeamHost
import com.veladrop.app.ui.components.QuickDragMediaStrip
import com.veladrop.app.ui.components.SEND_IMPACT_DELAY_MS
import com.veladrop.app.ui.components.SEND_IMPACT_INGEST_MS
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_EASING
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_MS
import com.veladrop.app.ui.components.SEND_PORTAL_HOLD_MS
import com.veladrop.app.ui.components.SEND_VACUUM_TOTAL_MS
import com.veladrop.app.ui.components.ThumbMemoryCache
import com.veladrop.app.ui.components.TopEdgeSuperPortal
import com.veladrop.app.ui.components.archPocketClipShape
import com.veladrop.app.ui.components.evaluatePortalIngestionPose
import com.veladrop.app.ui.components.findNearestDevice
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import com.veladrop.app.ui.theme.HmosTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * HarmonyOS NEXT Share Sheet Target (ACTION_SEND / ACTION_SEND_MULTIPLE):
 * Clean translucent blurred veil + Top-Edge Downward Portal Ring + single-point fan-out pills
 * + centered preview card with smooth shrink-to-portal send and unhurried 400ms close.
 */
@Composable
fun SharePortalOverlayScreen(
    title: String,
    subtitle: String,
    isClipboard: Boolean,
    previewThumb: Bitmap?,
    devices: List<DeviceRecord>,
    haptics: VelaHaptics,
    onSelectTarget: (DeviceRecord) -> Unit,
    onDismiss: () -> Unit,
    nfcTriggeredTarget: DeviceRecord? = null,
) {
    val palette = HmosTheme.colors
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    var rootSize by remember { mutableStateOf(IntSize(1080, 2400)) }
    val bubbleCenters = remember { mutableStateMapOf<String, Offset>() }
    var hoveredId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var cardCenterRoot by remember { mutableStateOf(Offset(540f, 1450f)) }
    var launchingTarget by remember { mutableStateOf<DeviceRecord?>(null) }
    var isClosing by remember { mutableStateOf(false) }
    var suctionOrigin by remember { mutableStateOf(Offset(540f, 1450f)) }
    val suctionAnim = remember { Animatable(0f) }
    val ingestAnim = remember { Animatable(0f) }
    val impactPull = remember { Animatable(0f) }
    val closeAnim = remember { Animatable(0f) }
    val shaderTime = rememberShaderTime(active = true)

    val animatedDrag by animateOffsetAsState(
        targetValue = dragOffset,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "shareCardDrag",
    )

    val swipeProx = (-animatedDrag.y / 380f).coerceIn(0f, 1f)
    val portalProx = when {
        isClosing -> 0f
        launchingTarget != null -> 1f
        else -> 0.72f + swipeProx * 0.28f
    }
    val portalPull by animateFloatAsState(
        targetValue = when {
            isClosing -> 0f
            launchingTarget != null -> if (impactPull.value > 0.01f) {
                (0.40f + 0.60f * impactPull.value).coerceIn(0f, 1f)
            } else {
                (0.42f + 0.18f * suctionAnim.value).coerceIn(0f, 1f)
            }
            else -> swipeProx * 0.68f
        },
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 200f),
        label = "sharePull",
    )

    val targetIdx = devices.indexOfFirst { it.deviceId == hoveredId }
    val focusX = if (targetIdx >= 0 && devices.isNotEmpty()) {
        (targetIdx + 0.5f) / devices.size.toFloat()
    } else 0.5f

    fun smoothDismiss() {
        if (isClosing || launchingTarget != null) return
        isClosing = true
        scope.launch {
            closeAnim.animateTo(1f, tween(400, easing = FastOutSlowInEasing))
            onDismiss()
        }
    }

    // 3-Phase Causal Share Send:
    // 0–70ms Anticipation + 70–520ms Exponential Gravitational Vacuum + Cosine S-Curve Genie pinch
    // 280–980ms Delayed impact bloom & silk rim sweep + 980–1380ms calm exhale pause -> 420ms easeOutCubic collapse
    fun fireBeam(target: DeviceRecord, origin: Offset) {
        if (launchingTarget != null || isClosing) return
        launchingTarget = target
        hoveredId = target.deviceId
        suctionOrigin = origin
        haptics.suctionThud()
        onSelectTarget(target)
        scope.launch {
            suctionAnim.snapTo(0f)
            ingestAnim.snapTo(0f)
            impactPull.snapTo(0f)
            launch {
                suctionAnim.animateTo(1f, tween(SEND_VACUUM_TOTAL_MS, easing = LinearEasing))
            }
            delay(SEND_IMPACT_DELAY_MS)
            launch {
                impactPull.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
                impactPull.animateTo(0.24f, tween(560, easing = FastOutSlowInEasing))
            }
            ingestAnim.animateTo(1f, tween(SEND_IMPACT_INGEST_MS, easing = LinearEasing))
            delay((SEND_PORTAL_HOLD_MS - SEND_IMPACT_DELAY_MS - SEND_IMPACT_INGEST_MS).coerceAtLeast(20L))
            ingestAnim.snapTo(0f)
            impactPull.snapTo(0f)
            isClosing = true
            closeAnim.animateTo(1f, tween(SEND_PORTAL_COLLAPSE_MS + 40, easing = SEND_PORTAL_COLLAPSE_EASING))
            onDismiss()
        }
    }

    LaunchedEffect(nfcTriggeredTarget?.deviceId) {
        val target = nfcTriggeredTarget ?: return@LaunchedEffect
        fireBeam(target, cardCenterRoot)
    }

    val closeP = closeAnim.value.coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootSize = it.size },
    ) {
        // Soft frosted scrim behind the downward portal ring (pairs with native Android 12+ FLAG_BLUR_BEHIND)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - closeP }
                .background(palette.overlayScrim)
                .clickable(enabled = launchingTarget == null && !isClosing, onClick = ::smoothDismiss),
        )

        // Top-Edge Celestial Portal Dome
        TopEdgeSuperPortal(
            visible = !isClosing,
            devices = devices,
            hoveredDeviceId = hoveredId,
            proximity = portalProx,
            pull = portalPull,
            ingest = ingestAnim.value,
            subtitle = "Swipe up to send",
            onBubbleTap = { dev -> fireBeam(dev, cardCenterRoot) },
            onBubbleCenterMeasured = { id, cx, cy -> bubbleCenters[id] = Offset(cx, cy) },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Centered Liquid Glass Preview Card ("Swipe up to send") with 3-Phase Causal Genie Ingestion
        val archMetrics = computePortalArchMetrics(
            portalHeightPx = PORTAL_CANVAS_HEIGHT_DP * density,
            expand = if (isClosing) 0f else 1f,
            pull = portalPull,
            ingest = ingestAnim.value,
        )
        val ingestionPose = if (launchingTarget != null) {
            evaluatePortalIngestionPose(
                rawProgress = suctionAnim.value,
                origin = suctionOrigin,
                mouthCenter = Offset(rootSize.width * 0.5f, archMetrics.archPeakPx - 14f * density),
                density = density,
            )
        } else null
        val anchorNormX = ingestionPose?.anchorX ?: 0.5f
        val cardShape = RoundedCornerShape(28.dp)
        val cardWarp = when {
            ingestionPose != null -> ingestionPose.warp
            isClosing -> (closeP * 0.55f).coerceIn(0f, 0.55f)
            else -> (swipeProx * 0.30f).coerceIn(0f, 0.30f)
        }
        val rimGlow = ingestionPose?.rimGlowAlpha ?: 0f

        Box(
            modifier = Modifier
                .fillMaxSize()
                .let { mod ->
                    if (launchingTarget != null) {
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
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 110.dp, start = 32.dp, end = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            if (launchingTarget == null && dragOffset == Offset.Zero) {
                                val pos = coords.positionInRoot()
                                cardCenterRoot = Offset(pos.x + coords.size.width / 2f, pos.y + coords.size.height / 2f)
                            }
                        }
                        .graphicsLayer {
                            if (ingestionPose != null) {
                                translationX = ingestionPose.x - cardCenterRoot.x
                                translationY = ingestionPose.y - cardCenterRoot.y
                                scaleX = ingestionPose.scaleX
                                scaleY = ingestionPose.scaleY
                                rotationZ = ingestionPose.rotationDeg
                                alpha = ingestionPose.alpha
                            } else if (isClosing) {
                                translationX = animatedDrag.x
                                translationY = animatedDrag.y - closeP * 84f
                                val sc = (1f - closeP * 0.45f).coerceAtLeast(0.55f)
                                scaleX = sc
                                scaleY = sc
                                alpha = (1f - closeP).coerceIn(0f, 1f)
                            } else {
                                translationX = animatedDrag.x
                                translationY = animatedDrag.y
                                rotationZ = (animatedDrag.x / 56f).coerceIn(-6f, 6f)
                            }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .portalCardWarp(
                                warp = cardWarp,
                                anchorX = anchorNormX,
                                swipeX = if (launchingTarget == null && !isClosing) (animatedDrag.x / 460f).coerceIn(-0.45f, 0.45f) else 0f,
                                blurPx = ingestionPose?.blurPx ?: 0f,
                                timeProvider = { shaderTime.value },
                            )
                    .pointerInput(devices) {
                        detectDragGestures(
                            onDragStart = { haptics.portalPull() },
                            onDrag = { change, amount ->
                                if (isClosing || launchingTarget != null) return@detectDragGestures
                                change.consume()
                                dragOffset += amount
                                val curPos = cardCenterRoot + dragOffset
                                val nextHover = if (dragOffset.y < -64f && devices.isNotEmpty()) {
                                    findNearestDevice(curPos, devices, bubbleCenters, rootSize.width)
                                } else null
                                if (nextHover != hoveredId) {
                                    hoveredId = nextHover
                                    if (nextHover != null) haptics.hoverTick()
                                }
                            },
                            onDragEnd = {
                                val chosen = devices.firstOrNull { it.deviceId == hoveredId }
                                if (chosen != null && dragOffset.y < -90f) {
                                    fireBeam(chosen, cardCenterRoot + dragOffset)
                                } else {
                                    dragOffset = Offset.Zero
                                    hoveredId = null
                                }
                            },
                            onDragCancel = {
                                dragOffset = Offset.Zero
                                hoveredId = null
                            },
                        )
                    }
                    .fillMaxWidth()
                    .shadow(20.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.14f))
                    .clip(cardShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(palette.liquidGlassTop, palette.liquidGlassBottom),
                        ),
                    )
                    .border(
                        (0.9f + 1.3f * rimGlow).dp,
                        if (rimGlow > 0.02f) {
                            Brush.verticalGradient(
                                listOf(
                                    Color(0xFFF2FAFF).copy(alpha = (0.80f + 0.20f * rimGlow).coerceIn(0f, 1f)),
                                    Color(0xFF7DD3FC).copy(alpha = (0.50f + 0.50f * rimGlow).coerceIn(0f, 1f)),
                                ),
                            )
                        } else {
                            Brush.verticalGradient(listOf(palette.liquidRimTop, palette.liquidRimBottom))
                        },
                        cardShape,
                    ),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (previewThumb != null) 180.dp else 92.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(palette.pillSurface),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewThumb != null) {
                            Image(
                                bitmap = previewThumb.asImageBitmap(),
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = if (isClipboard) Icons.Rounded.ContentPaste else Icons.Rounded.Description,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = title,
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ingestionPose != null && ingestionPose.glowAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color(0xFFF2FAFF).copy(alpha = ingestionPose.glowAlpha),
                                        Color(0xFF7DD3FC).copy(alpha = ingestionPose.glowAlpha * 0.65f),
                                    ),
                                ),
                            ),
                    )
                }
            }
            }

            Spacer(Modifier.height(22.dp))

            // Liquid Glass "Swipe up to send" cue
            if (launchingTarget == null && !isClosing) {
                val cueShape = RoundedCornerShape(99.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .clip(cueShape)
                        .background(
                            Brush.verticalGradient(listOf(palette.liquidGlassTop, palette.liquidGlassBottom)),
                        )
                        .border(
                            0.8.dp,
                            Brush.verticalGradient(listOf(palette.liquidRimTop, palette.liquidRimBottom)),
                            cueShape,
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Swipe up to send",
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        }
    }
}

/**
 * Clean HarmonyOS Bottom Quick-Drag Sheet launched by Quick Settings Tile / Edge Handle.
 * Uses unhurried 400ms smooth shrink/fade close before finishing the activity.
 */
@Composable
fun QuickBeamSheetOverlayScreen(
    devices: List<DeviceRecord>,
    items: List<QuickBeamItem>,
    haptics: VelaHaptics,
    onBeamItem: (QuickBeamItem, DeviceRecord) -> Unit,
    onDismiss: () -> Unit,
    nfcTriggeredTarget: DeviceRecord? = null,
) {
    val palette = HmosTheme.colors
    val scope = rememberCoroutineScope()
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    var isClosing by remember { mutableStateOf(false) }
    val closeAnim = remember { Animatable(0f) }

    fun smoothDismiss(afterPortalCollapse: Boolean = false) {
        if (isClosing) return
        isClosing = true
        scope.launch {
            val durMs = if (afterPortalCollapse) SEND_PORTAL_COLLAPSE_MS + 40 else 400
            closeAnim.animateTo(1f, tween(durMs, easing = SEND_PORTAL_COLLAPSE_EASING))
            onDismiss()
        }
    }

    val c = closeAnim.value.coerceIn(0f, 1f)

    QuickDragBeamHost(
        devices = devices,
        haptics = haptics,
        onBeamItem = onBeamItem,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.22f * (1f - c))),
    ) { portalState ->
        LaunchedEffect(nfcTriggeredTarget?.deviceId, items.size) {
            val target = nfcTriggeredTarget ?: return@LaunchedEffect
            val item = items.firstOrNull() ?: return@LaunchedEffect
            if (!isClosing && portalState.suctionAnim == null) {
                val targetCenter = portalState.bubbleCenters[target.deviceId]
                    ?: Offset(portalState.rootSize.width * 0.5f, 36f)
                val origin = Offset(
                    portalState.rootSize.width * 0.5f,
                    portalState.rootSize.height * 0.78f,
                )
                val cachedThumb = item.uri?.toString()?.let { ThumbMemoryCache.get(it) }
                haptics.suctionThud()
                portalState.suctionAnim = ActiveSuctionAnim(
                    item = item,
                    target = target,
                    originPx = origin,
                    targetPx = targetCenter,
                    thumb = cachedThumb,
                )
                onBeamItem(item, target)
                delay(SEND_PORTAL_HOLD_MS)
                smoothDismiss(afterPortalCollapse = true)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(enabled = portalState.draggedItem == null && !isClosing, onClick = { smoothDismiss() }),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = c * 180f
                        val sc = 1f - c * 0.08f
                        scaleX = sc
                        scaleY = sc
                        alpha = (1f - c).coerceIn(0f, 1f)
                    }
                    .shadow(18.dp, sheetShape, ambientColor = Color.Black.copy(alpha = 0.16f))
                    .clip(sheetShape)
                    .background(
                        Brush.verticalGradient(listOf(palette.liquidGlassTop, palette.liquidGlassBottom)),
                    )
                    .border(
                        0.8.dp,
                        Brush.verticalGradient(listOf(palette.liquidRimTop, palette.liquidRimBottom)),
                        sheetShape,
                    )
                    .navigationBarsPadding()
                    .padding(vertical = 18.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "Vela",
                            color = palette.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Long-press & drag upward to send",
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(palette.pillSurface)
                            .clickable(onClick = { smoothDismiss() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
                QuickDragMediaStrip(
                    items = items,
                    devices = devices,
                    portalState = portalState,
                    haptics = haptics,
                    onQuickTapItem = { item ->
                        val primary = devices.firstOrNull { it.online && !it.isAlwaysOn } ?: devices.firstOrNull()
                        if (primary != null && !isClosing && portalState.suctionAnim == null) {
                            val targetCenter = portalState.bubbleCenters[primary.deviceId]
                                ?: Offset(portalState.rootSize.width * 0.5f, 36f)
                            val origin = Offset(
                                portalState.rootSize.width * 0.5f,
                                portalState.rootSize.height * 0.78f,
                            )
                            val cachedThumb = item.uri?.toString()?.let { ThumbMemoryCache.get(it) }
                            haptics.suctionThud()
                            portalState.suctionAnim = ActiveSuctionAnim(
                                item = item,
                                target = primary,
                                originPx = origin,
                                targetPx = targetCenter,
                                thumb = cachedThumb,
                            )
                            onBeamItem(item, primary)
                            scope.launch {
                                delay(SEND_PORTAL_HOLD_MS)
                                smoothDismiss(afterPortalCollapse = true)
                            }
                        }
                    },
                    onDropToTarget = { item, target, releasePos, thumb ->
                        val targetCenter = portalState.bubbleCenters[target.deviceId]
                            ?: Offset(portalState.rootSize.width * 0.5f, 36f)
                        haptics.suctionThud()
                        portalState.suctionAnim = ActiveSuctionAnim(
                            item = item,
                            target = target,
                            originPx = releasePos,
                            targetPx = targetCenter,
                            thumb = thumb,
                        )
                        onBeamItem(item, target)
                        scope.launch {
                            delay(SEND_PORTAL_HOLD_MS)
                            smoothDismiss(afterPortalCollapse = true)
                        }
                    },
                )
            }
        }
    }
}
