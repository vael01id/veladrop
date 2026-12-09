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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.R
import com.veladrop.app.data.MediaAlbumBucket
import com.veladrop.app.data.MediaFilterKind
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuickDragBeamHost
import com.veladrop.app.ui.components.QuickDragGalleryTile
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.components.SEND_IMPACT_DELAY_MS
import com.veladrop.app.ui.components.SEND_IMPACT_INGEST_MS
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_EASING
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_MS
import com.veladrop.app.ui.components.SEND_PORTAL_HOLD_MS
import com.veladrop.app.ui.components.SEND_VACUUM_TOTAL_MS
import com.veladrop.app.ui.components.ThumbMemoryCache
import com.veladrop.app.ui.components.TopEdgeSuperPortal
import com.veladrop.app.ui.components.archPocketClipShape
import com.veladrop.app.ui.components.celestialGlassSurface
import com.veladrop.app.ui.components.celestialIslandSurface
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

private fun deviceIconFor(kind: String): ImageVector = when (kind) {
    "pc" -> Icons.Rounded.Computer
    "server" -> Icons.Rounded.CloudDone
    "phone" -> Icons.Rounded.Smartphone
    else -> Icons.Rounded.Devices
}

private fun compactRouteLabel(device: DeviceRecord): String {
    if (!device.online) return "Offline"
    val isTailscale = device.route == ProtocolConstants.VIA_DIRECT_TAILSCALE ||
        (device.lanIp.isBlank() && device.tailscaleIp.isNotBlank())
    return if (isTailscale) "Tailscale" else "LAN"
}

/**
 * Celestial Smoked Obsidian Share Sheet Target (ACTION_SEND / ACTION_SEND_MULTIPLE):
 * Deep obsidian blurred veil + Top-Edge Celestial Portal Dome + Smoked Obsidian preview card
 * with device selector rows, Pearl-Glass primary CTA, and 3-phase Genie suction send.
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
    initialSelectedTargetId: String? = null,
    nfcTriggeredTarget: DeviceRecord? = null,
) {
    val palette = HmosTheme.colors
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    var rootSize by remember { mutableStateOf(IntSize(1080, 2400)) }
    val bubbleCenters = remember { mutableStateMapOf<String, Offset>() }
    var hoveredId by remember { mutableStateOf<String?>(null) }
    var selectedTargetId by remember(devices, initialSelectedTargetId) {
        mutableStateOf(
            initialSelectedTargetId?.takeIf { id -> devices.any { it.deviceId == id } }
                ?: (devices.firstOrNull { it.online && !it.isAlwaysOn } ?: devices.firstOrNull())?.deviceId,
        )
    }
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

    val selectedTarget = remember(devices, selectedTargetId) {
        devices.firstOrNull { it.deviceId == selectedTargetId }
            ?: devices.firstOrNull { it.online && !it.isAlwaysOn }
            ?: devices.firstOrNull()
    }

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
        selectedTargetId = target.deviceId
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
        // Deep AMOLED obsidian veil behind the downward portal dome (pairs with native Android 12+ FLAG_BLUR_BEHIND)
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
            hoveredDeviceId = hoveredId ?: selectedTarget?.deviceId,
            proximity = portalProx,
            pull = portalPull,
            ingest = ingestAnim.value,
            subtitle = "Swipe up or tap Send",
            onBubbleTap = { dev -> fireBeam(dev, cardCenterRoot) },
            onBubbleCenterMeasured = { id, cx, cy -> bubbleCenters[id] = Offset(cx, cy) },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Centered Celestial Smoked Obsidian Preview Card with 3-Phase Causal Genie Ingestion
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
        val cardShape = RoundedCornerShape(26.dp)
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
                    .padding(top = 96.dp, start = 24.dp, end = 24.dp)
                    .widthIn(max = 356.dp),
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
                            .pointerInput(devices, selectedTarget) {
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
                                        val chosen = devices.firstOrNull { it.deviceId == hoveredId } ?: selectedTarget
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
                            .shadow(24.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.62f))
                            .celestialIslandSurface(
                                cornerRadius = 26.dp,
                                rimBoost = 1.08f + rimGlow * 0.42f,
                            )
                            .then(
                                if (rimGlow > 0.02f) {
                                    Modifier.border(
                                        (1.0f + 1.1f * rimGlow).dp,
                                        Brush.verticalGradient(
                                            listOf(
                                                Color(0xFFF5F7FA).copy(alpha = (0.78f + 0.22f * rimGlow).coerceIn(0f, 1f)),
                                                Color(0xFFCBD5E1).copy(alpha = (0.48f + 0.52f * rimGlow).coerceIn(0f, 1f)),
                                            ),
                                        ),
                                        cardShape,
                                    )
                                } else Modifier,
                            ),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                        ) {
                            // Top emblem + quiet close bar
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_launcher_vela),
                                        contentDescription = "Vela",
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Text(
                                        text = "Share via Vela",
                                        color = palette.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(palette.quietGlass)
                                        .border(0.75.dp, palette.quietGlassBorder, CircleShape)
                                        .clickable(enabled = launchingTarget == null && !isClosing, onClick = ::smoothDismiss),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Close",
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            // Smoked obsidian preview well
                            val thumbShape = RoundedCornerShape(18.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(if (previewThumb != null) 144.dp else 72.dp)
                                    .clip(thumbShape)
                                    .background(Color(0xFF070B14))
                                    .border(0.75.dp, palette.hairline, thumbShape),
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
                                        tint = CelestialPalette.IceCyanLight,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            Text(
                                text = title,
                                color = CelestialPalette.TextPrimary,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                color = CelestialPalette.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            Spacer(Modifier.height(14.dp))

                            // Compact device selector rows
                            if (devices.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    devices.take(3).forEach { dev ->
                                        val isSelected = selectedTarget?.deviceId == dev.deviceId
                                        val rowShape = RoundedCornerShape(14.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(rowShape)
                                                .background(if (isSelected) palette.pillSurface else Color(0xFF1A1E28))
                                                .border(
                                                    0.8.dp,
                                                    if (isSelected) Color(0x33FFFFFF) else palette.hairline,
                                                    rowShape,
                                                )
                                                .clickable(enabled = launchingTarget == null && !isClosing) {
                                                    selectedTargetId = dev.deviceId
                                                    haptics.hoverTick()
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = deviceIconFor(dev.kind),
                                                contentDescription = dev.name,
                                                tint = if (isSelected) CelestialPalette.IceCyanLight else palette.textSecondary,
                                                modifier = Modifier.size(17.dp),
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = dev.name,
                                                    color = palette.textPrimary,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(5.5.dp)
                                                            .clip(CircleShape)
                                                            .background(if (dev.online) palette.onlineDot else Color(0x38FFFFFF)),
                                                    )
                                                    Spacer(Modifier.width(5.dp))
                                                    Text(
                                                        text = compactRouteLabel(dev),
                                                        color = palette.textSecondary,
                                                        fontSize = 11.sp,
                                                    )
                                                }
                                            }
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = "Selected",
                                                    tint = CelestialPalette.IceCyanLight,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                if (selectedTarget != null) {
                                    PearlPrimaryButton(
                                        text = "Send to ${selectedTarget.name}",
                                        icon = Icons.Rounded.ArrowUpward,
                                        height = 40.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = launchingTarget == null && !isClosing,
                                        onClick = { fireBeam(selectedTarget, cardCenterRoot) },
                                    )
                                }
                            } else {
                                Text(
                                    text = "No paired devices yet. Open Vela to pair a PC or phone.",
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                )
                                Spacer(Modifier.height(12.dp))
                                QuietGlassButton(
                                    text = "Close",
                                    height = 38.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = ::smoothDismiss,
                                )
                            }
                        }

                        if (ingestionPose != null && ingestionPose.glowAlpha > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                Color(0xFFF5F7FA).copy(alpha = ingestionPose.glowAlpha),
                                                Color(0xFFCBD5E1).copy(alpha = ingestionPose.glowAlpha * 0.65f),
                                            ),
                                        ),
                                    ),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Celestial Smoked Obsidian "Swipe up to beam" whisper pill
                if (launchingTarget == null && !isClosing && devices.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .celestialIslandSurface(cornerRadius = 99.dp, rimBoost = 0.85f)
                            .padding(horizontal = 15.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = null,
                            tint = CelestialPalette.IceCyanLight,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Swipe up to beam",
                            color = CelestialPalette.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Cool Slate-Obsidian Full Mini-Gallery Quick-Beam Sheet launched by Edge-Beam Handle,
 * Quick Settings Tile, or Home shortcut. Online devices always sort first; tapping any tile
 * immediately selects/deselects (zero mode switch); long-press & drag beams single or stack
 * into the top Celestial Portal; clipboard sits in its own sleek 1-line strip above the 4-col grid.
 */
@Composable
fun QuickBeamSheetOverlayScreen(
    devices: List<DeviceRecord>,
    items: List<QuickBeamItem>,
    albums: List<MediaAlbumBucket> = emptyList(),
    clipboardText: String? = null,
    hasMediaPermission: Boolean = true,
    onRequestMediaPermission: () -> Unit = {},
    activeFilter: MediaFilterKind = MediaFilterKind.ALL,
    activeBucket: String? = null,
    hasMore: Boolean = false,
    isLoadingMore: Boolean = false,
    haptics: VelaHaptics,
    onSelectFilter: (MediaFilterKind, String?) -> Unit = { _, _ -> },
    onLoadMore: () -> Unit = {},
    onPickAllFiles: (DeviceRecord?) -> Unit = {},
    onPickFolder: (DeviceRecord?) -> Unit = {},
    onSendClipboard: (String, DeviceRecord) -> Unit = { _, _ -> },
    onBeamItem: (QuickBeamItem, DeviceRecord) -> Unit,
    onBeamItems: (List<QuickBeamItem>, DeviceRecord) -> Unit = { list, target ->
        list.firstOrNull()?.let { onBeamItem(it, target) }
    },
    onDismiss: () -> Unit,
    nfcTriggeredTarget: DeviceRecord? = null,
) {
    val palette = HmosTheme.colors
    val scope = rememberCoroutineScope()
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    var isClosing by remember { mutableStateOf(false) }
    val closeAnim = remember { Animatable(0f) }

    val sortedDevices = remember(devices) {
        VelaRepository.sortQuickTargetDevices(devices)
    }

    var selectedTargetId by remember(sortedDevices) {
        mutableStateOf(
            (sortedDevices.firstOrNull { it.online && !it.isAlwaysOn } ?: sortedDevices.firstOrNull())?.deviceId,
        )
    }
    var selectedOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    val selectedCache = remember { mutableStateMapOf<String, QuickBeamItem>() }

    val selectedTarget = remember(sortedDevices, selectedTargetId) {
        sortedDevices.firstOrNull { it.deviceId == selectedTargetId }
            ?: sortedDevices.firstOrNull { it.online && !it.isAlwaysOn }
            ?: sortedDevices.firstOrNull()
    }
    val selectedBatchItems = remember(selectedOrder, items) {
        val byId = items.associateBy { it.id }
        selectedOrder.mapNotNull { id -> byId[id] ?: selectedCache[id] }
    }

    val gridState = rememberLazyGridState()
    val shouldLoadMore by remember(items.size, hasMore, isLoadingMore) {
        derivedStateOf {
            if (!hasMore || isLoadingMore || items.isEmpty()) false
            else {
                val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= (items.size - 16).coerceAtLeast(0)
            }
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) onLoadMore()
    }
    LaunchedEffect(activeFilter, activeBucket) {
        gridState.scrollToItem(0)
    }

    fun smoothDismiss(afterPortalCollapse: Boolean = false) {
        if (isClosing) return
        isClosing = true
        scope.launch {
            val durMs = if (afterPortalCollapse) SEND_PORTAL_COLLAPSE_MS + 40 else 360
            closeAnim.animateTo(1f, tween(durMs, easing = SEND_PORTAL_COLLAPSE_EASING))
            onDismiss()
        }
    }

    val c = closeAnim.value.coerceIn(0f, 1f)

    QuickDragBeamHost(
        devices = sortedDevices,
        haptics = haptics,
        onBeamItem = onBeamItem,
        modifier = Modifier.background(Color(0xFF0B0D12).copy(alpha = 0.66f * (1f - c))),
    ) { portalState ->
        fun launchBeamBatch(
            batch: List<QuickBeamItem>,
            target: DeviceRecord,
            origin: Offset? = null,
            leadThumb: Bitmap? = null,
        ) {
            if (batch.isEmpty() || isClosing || portalState.suctionAnim != null) return
            val lead = batch.first()
            val targetCenter = portalState.bubbleCenters[target.deviceId]
                ?: Offset(portalState.rootSize.width * 0.5f, 36f)
            val resolvedOrigin = origin ?: Offset(
                portalState.rootSize.width * 0.5f,
                portalState.rootSize.height * 0.72f,
            )
            val resolvedThumb = leadThumb ?: lead.uri?.toString()?.let { ThumbMemoryCache.get(it) }
            haptics.suctionThud()
            portalState.suctionAnim = ActiveSuctionAnim(
                item = lead,
                target = target,
                originPx = resolvedOrigin,
                targetPx = targetCenter,
                thumb = resolvedThumb,
                count = batch.size,
            )
            if (batch.size == 1) {
                onBeamItem(lead, target)
            } else {
                onBeamItems(batch, target)
            }
            scope.launch {
                delay(SEND_PORTAL_HOLD_MS)
                smoothDismiss(afterPortalCollapse = true)
            }
        }

        LaunchedEffect(nfcTriggeredTarget?.deviceId, items.size) {
            val target = nfcTriggeredTarget ?: return@LaunchedEffect
            val batch = if (selectedBatchItems.isNotEmpty()) {
                selectedBatchItems
            } else {
                listOfNotNull(items.firstOrNull())
            }
            if (batch.isNotEmpty()) launchBeamBatch(batch, target)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = portalState.draggedItem == null && !isClosing,
                    onClick = { smoothDismiss() },
                ),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.76f)
                    .graphicsLayer {
                        translationY = c * 220f
                        val sc = 1f - c * 0.05f
                        scaleX = sc
                        scaleY = sc
                        alpha = (1f - c).coerceIn(0f, 1f)
                    }
                    .shadow(24.dp, sheetShape, ambientColor = Color.Black.copy(alpha = 0.65f))
                    .clip(sheetShape)
                    .drawWithContent {
                        val cr = 24.dp.toPx()
                        val rRect = CornerRadius(cr, cr)
                        drawRoundRect(
                            color = Color(0xFF14171E),
                            cornerRadius = rRect,
                        )
                        drawContent()
                        val strokePx = 1.dp.toPx()
                        val half = strokePx * 0.5f
                        drawRoundRect(
                            color = Color(0x18FFFFFF),
                            topLeft = Offset(half, half),
                            size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height + cr).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius((cr - half).coerceAtLeast(0f), (cr - half).coerceAtLeast(0f)),
                            style = Stroke(width = strokePx),
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(top = 10.dp, bottom = 14.dp),
            ) {
                // Quiet monochrome grab handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 34.dp, height = 3.5.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF2B3140)),
                )
                Spacer(Modifier.height(11.dp))

                // Decluttered header: Vela mark + Quick Beam on left; Clear (when selecting) or Folder + Files + Close on right
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_launcher_vela),
                            contentDescription = "Vela",
                            modifier = Modifier.size(25.dp),
                        )
                        Text(
                            text = "Quick Beam",
                            color = palette.textPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (selectedOrder.isNotEmpty()) {
                            QuietGlassButton(
                                text = "Clear",
                                textColor = palette.textSecondary,
                                height = 30.dp,
                                horizontalPadding = 10.dp,
                                onClick = {
                                    haptics.hoverTick()
                                    selectedOrder = emptyList()
                                    selectedCache.clear()
                                },
                            )
                        } else {
                            QuickHeaderActionPill(
                                label = "Folder",
                                icon = Icons.Rounded.FolderOpen,
                                onClick = { onPickFolder(selectedTarget) },
                            )
                            QuickHeaderActionPill(
                                label = "Files",
                                icon = Icons.Rounded.AttachFile,
                                onClick = { onPickAllFiles(selectedTarget) },
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(palette.pillSurface)
                                .border(0.75.dp, Color(0x1CFFFFFF), CircleShape)
                                .clickable(onClick = { smoothDismiss() }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Target device selector chips (Online devices strictly FIRST!)
                if (sortedDevices.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        items(sortedDevices, key = { it.deviceId }) { dev ->
                            val isSelected = selectedTarget?.deviceId == dev.deviceId
                            val chipShape = RoundedCornerShape(10.dp)
                            val rowAlpha = if (dev.online || isSelected) 1f else 0.55f
                            Row(
                                modifier = Modifier
                                    .graphicsLayer { alpha = rowAlpha }
                                    .clip(chipShape)
                                    .background(if (isSelected) palette.pillSurface else Color(0xFF1A1E28))
                                    .border(
                                        0.85.dp,
                                        if (isSelected) Color(0x33FFFFFF) else palette.hairline,
                                        chipShape,
                                    )
                                    .clickable {
                                        selectedTargetId = dev.deviceId
                                        haptics.hoverTick()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = deviceIconFor(dev.kind),
                                    contentDescription = dev.name,
                                    tint = if (isSelected) palette.textPrimary else palette.textSecondary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = dev.name,
                                    color = if (isSelected) palette.textPrimary else palette.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Box(
                                    modifier = Modifier
                                        .size(5.5.dp)
                                        .clip(CircleShape)
                                        .background(if (dev.online) palette.onlineDot else Color(0x38FFFFFF)),
                                )
                            }
                        }
                    }
                }

                // Sleek 1-line Clipboard strip ABOVE the photo grid (never hijacks a gallery slot!)
                val cleanClip = remember(clipboardText) {
                    clipboardText?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() }
                }
                if (cleanClip != null && !clipboardText.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    val clipShape = RoundedCornerShape(11.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(clipShape)
                            .background(Color(0xFF1A1E28))
                            .border(0.8.dp, palette.hairline, clipShape)
                            .padding(start = 11.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = "Clipboard",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = cleanClip,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val clipTarget = selectedTarget
                        QuietGlassButton(
                            text = "Send",
                            height = 26.dp,
                            horizontalPadding = 10.dp,
                            enabled = clipTarget != null && !isClosing,
                            onClick = {
                                if (clipTarget != null) {
                                    onSendClipboard(clipboardText, clipTarget)
                                    smoothDismiss()
                                }
                            },
                        )
                    }
                }

                // Compact Album Filter Chips (shown once Photos & Videos access is granted)
                if (hasMediaPermission) {
                    Spacer(Modifier.height(9.dp))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item(key = "filter_all") {
                            QuickAlbumChip(
                                label = "All",
                                selected = activeFilter == MediaFilterKind.ALL,
                                onClick = {
                                    haptics.hoverTick()
                                    onSelectFilter(MediaFilterKind.ALL, null)
                                },
                            )
                        }
                        item(key = "filter_photos") {
                            QuickAlbumChip(
                                label = "Photos",
                                selected = activeFilter == MediaFilterKind.PHOTOS,
                                onClick = {
                                    haptics.hoverTick()
                                    onSelectFilter(MediaFilterKind.PHOTOS, null)
                                },
                            )
                        }
                        item(key = "filter_videos") {
                            QuickAlbumChip(
                                label = "Videos",
                                selected = activeFilter == MediaFilterKind.VIDEOS,
                                onClick = {
                                    haptics.hoverTick()
                                    onSelectFilter(MediaFilterKind.VIDEOS, null)
                                },
                            )
                        }
                        items(albums, key = { "album_${it.name}" }) { album ->
                            val isSel = activeFilter == MediaFilterKind.ALBUM && activeBucket == album.name
                            QuickAlbumChip(
                                label = album.name,
                                count = album.count,
                                selected = isSel,
                                onClick = {
                                    haptics.hoverTick()
                                    onSelectFilter(MediaFilterKind.ALBUM, album.name)
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(9.dp))

                // Modern dense 4-column Paginated Gallery Grid (or calm JIT Photos & Videos prompt card)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    if (!hasMediaPermission) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF1A1E28))
                                .border(0.8.dp, Color(0x1CFFFFFF), RoundedCornerShape(16.dp))
                                .padding(horizontal = 16.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Browse Recent Photos & Videos",
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Allow gallery access to pick or drag recent media straight into Vela. Files, Folder, and Clipboard already work without it.",
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                            PearlPrimaryButton(
                                text = "Allow Photos & Videos",
                                height = 36.dp,
                                onClick = {
                                    haptics.hoverTick()
                                    onRequestMediaPermission()
                                },
                            )
                        }
                    } else if (items.isEmpty() && !isLoadingMore) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1A1E28))
                                .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
                                .padding(16.dp),
                        ) {
                            Text(
                                text = "No media in this album yet. Tap Files above to send any document or archive.",
                                color = palette.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(items, key = { it.id }) { item ->
                                val selIdx = selectedOrder.indexOf(item.id) + 1
                                QuickDragGalleryTile(
                                    item = item,
                                    devices = sortedDevices,
                                    portalState = portalState,
                                    haptics = haptics,
                                    selectionIndex = selIdx,
                                    stackCountForDrag = if (selIdx > 0) selectedOrder.size else 1,
                                    stackThumbsProvider = {
                                        selectedBatchItems
                                            .take(3)
                                            .mapNotNull { it.uri?.toString()?.let { k -> ThumbMemoryCache.get(k) } }
                                    },
                                    onTap = {
                                        haptics.hoverTick()
                                        val next = VelaRepository.toggleMultiSelectOrder(selectedOrder, item.id)
                                        selectedOrder = next
                                        if (item.id in next) {
                                            selectedCache[item.id] = item
                                        } else {
                                            selectedCache.remove(item.id)
                                        }
                                    },
                                    onDropToTarget = { droppedItem, target, releasePos, thumb ->
                                        val isPartOfMulti = droppedItem.id in selectedOrder && selectedBatchItems.size > 1
                                        val payload = if (isPartOfMulti) selectedBatchItems else listOf(droppedItem)
                                        launchBeamBatch(payload, target, origin = releasePos, leadThumb = thumb)
                                    },
                                )
                            }
                            if (isLoadingMore && hasMore) {
                                item(span = { GridItemSpan(4) }, key = "loading_more_footer") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = palette.textPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Bottom Pearl-Glass CTA (active whenever 1+ items selected, calm hint otherwise)
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    if (selectedTarget != null && selectedBatchItems.isNotEmpty()) {
                        val ctaText = if (selectedBatchItems.size > 1) {
                            "Send ${selectedBatchItems.size} to ${selectedTarget.name}"
                        } else {
                            "Send to ${selectedTarget.name}"
                        }
                        PearlPrimaryButton(
                            text = ctaText,
                            icon = Icons.Rounded.ArrowUpward,
                            height = 42.dp,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isClosing && portalState.suctionAnim == null,
                            onClick = { launchBeamBatch(selectedBatchItems, selectedTarget) },
                        )
                    } else if (sortedDevices.isEmpty()) {
                        QuietGlassButton(
                            text = "Pair a device in Vela to beam",
                            height = 40.dp,
                            modifier = Modifier.fillMaxWidth(),
                            textColor = palette.textSecondary,
                            onClick = { smoothDismiss() },
                        )
                    } else {
                        QuietGlassButton(
                            text = "Tap photos to select or hold & drag up",
                            height = 40.dp,
                            modifier = Modifier.fillMaxWidth(),
                            textColor = palette.textMuted,
                            enabled = false,
                            onClick = {},
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAlbumChip(
    label: String,
    selected: Boolean,
    count: Int? = null,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(9.dp)
    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(shape)
            .background(if (selected) palette.quietGlass else Color(0xFF1A1E28))
            .border(
                0.8.dp,
                if (selected) Color(0x2EFFFFFF) else Color.Transparent,
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            color = if (selected) palette.textPrimary else palette.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
        if (count != null && count > 0) {
            Text(
                text = "$count",
                color = if (selected) palette.textSecondary else palette.textMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuickHeaderActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(palette.pillSurface)
            .border(0.8.dp, Color(0x1CFFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = palette.textPrimary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}
