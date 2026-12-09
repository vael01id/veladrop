package com.veladrop.app.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.util.Size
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.North
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.portalBackdropWarp
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import com.veladrop.app.ui.theme.HmosTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.pow

object ThumbMemoryCache {
    private val cache = object : LruCache<String, Bitmap>(2048) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bmp: Bitmap) {
        cache.put(key, bmp)
    }
    fun clear() {
        cache.evictAll()
    }
}

@Composable
fun rememberMediaThumbnail(uri: Uri?, kind: String): Bitmap? {
    val context = LocalContext.current
    val key = uri?.toString()
    val state by produceState<Bitmap?>(initialValue = key?.let { ThumbMemoryCache.get(it) }, key, kind) {
        if (uri == null || (kind != "image" && kind != "video")) {
            value = null
            return@produceState
        }
        val cached = ThumbMemoryCache.get(uri.toString())
        if (cached != null) {
            value = cached
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(uri, Size(168, 168), null)
            }.getOrNull()?.also { ThumbMemoryCache.put(uri.toString(), it) }
        }
    }
    return state
}

data class ActiveSuctionAnim(
    val item: QuickBeamItem,
    val target: DeviceRecord,
    val originPx: Offset,
    val targetPx: Offset,
    val thumb: Bitmap?,
    val count: Int = 1,
)

class DragPortalState {
    var draggedItem by mutableStateOf<QuickBeamItem?>(null)
    var draggedThumb by mutableStateOf<Bitmap?>(null)
    var draggedCount by mutableIntStateOf(1)
    var draggedStackThumbs by mutableStateOf<List<Bitmap>>(emptyList())
    var pointerRoot by mutableStateOf(Offset.Zero)
    var hoveredDeviceId by mutableStateOf<String?>(null)
    var rootSize by mutableStateOf(IntSize(1080, 2400))
    val bubbleCenters = mutableStateMapOf<String, Offset>()
    var suctionAnim by mutableStateOf<ActiveSuctionAnim?>(null)

    // Portal peeks only in top 42% of screen; target lock & drop commit only in top 26% (~210dp)
    fun dragProximity(): Float {
        if (draggedItem == null) return 0f
        val h = rootSize.height.coerceAtLeast(1).toFloat()
        val peekEdge = h * 0.42f
        if (pointerRoot.y > peekEdge) return 0f
        return ((peekEdge - pointerRoot.y) / (h * 0.24f)).coerceIn(0f, 1f)
    }

    fun isInCommitZone(): Boolean {
        if (draggedItem == null) return false
        val h = rootSize.height.coerceAtLeast(1).toFloat()
        return pointerRoot.y <= h * 0.26f
    }
}

@Composable
fun QuickDragBeamHost(
    devices: List<DeviceRecord>,
    haptics: VelaHaptics,
    onBeamItem: (QuickBeamItem, DeviceRecord) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (DragPortalState) -> Unit,
) {
    val palette = HmosTheme.colors
    val density = LocalDensity.current.density
    val state = remember { DragPortalState() }
    val suctionProgress = remember { Animatable(0f) }
    val ingestAnim = remember { Animatable(0f) }
    val impactPull = remember { Animatable(0f) }
    var ingestKey by remember { mutableIntStateOf(0) }
    var portalHoldActive by remember { mutableStateOf(false) }

    val isDragging = state.draggedItem != null
    val isIngesting = ingestAnim.value > 0.002f && ingestAnim.value < 0.998f
    val dragProx = if (state.suctionAnim != null || isIngesting || portalHoldActive) 1f else state.dragProximity()
    val portalVisible = (isDragging && dragProx > 0.01f) || state.suctionAnim != null || isIngesting || portalHoldActive

    val backdropTarget = when {
        state.suctionAnim != null || isIngesting || portalHoldActive -> 1f
        isDragging && dragProx > 0.01f -> (0.26f + 0.74f * dragProx).coerceIn(0f, 1f)
        else -> 0f
    }
    val backdropOpen by animateFloatAsState(
        targetValue = backdropTarget,
        animationSpec = if (backdropTarget <= 0.01f) {
            tween(durationMillis = SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING)
        } else {
            spring(dampingRatio = 0.92f, stiffness = 135f)
        },
        label = "backdropOpen",
    )

    val shaderTime = rememberShaderTime(
        active = portalVisible || isIngesting || backdropOpen > 0.003f,
    )

    val portalPull by animateFloatAsState(
        targetValue = when {
            impactPull.value > 0.01f -> (0.38f + 0.62f * impactPull.value).coerceIn(0f, 1f)
            state.suctionAnim != null -> 0.42f + 0.18f * suctionProgress.value
            isIngesting -> (0.24f + 0.22f * (1f - ingestAnim.value)).coerceIn(0f, 1f)
            portalHoldActive -> 0.24f
            isDragging && state.hoveredDeviceId != null -> 0.55f + 0.45f * dragProx
            isDragging -> dragProx * 0.45f
            else -> 0f
        },
        animationSpec = if (!isDragging && state.suctionAnim == null && !isIngesting && !portalHoldActive) {
            tween(durationMillis = SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING)
        } else {
            spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
        },
        label = "portalPull",
    )

    val activeTargetId = state.hoveredDeviceId ?: state.suctionAnim?.target?.deviceId
    val focusX = 0.5f

    // Phase 3 (280–980ms impact bloom & silk rim sweep + 980–1380ms calm exhale pause) -> 420ms easeOutCubic collapse
    LaunchedEffect(ingestKey) {
        if (ingestKey > 0) {
            portalHoldActive = true
            ingestAnim.snapTo(0f)
            impactPull.snapTo(0f)
            delay(SEND_IMPACT_DELAY_MS)
            launch {
                impactPull.animateTo(1f, tween(durationMillis = 140, easing = FastOutSlowInEasing))
                impactPull.animateTo(0.24f, tween(durationMillis = 560, easing = FastOutSlowInEasing))
            }
            ingestAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = SEND_IMPACT_INGEST_MS, easing = LinearEasing),
            )
            delay((SEND_PORTAL_HOLD_MS - SEND_IMPACT_DELAY_MS - SEND_IMPACT_INGEST_MS).coerceAtLeast(20L))
            ingestAnim.snapTo(0f)
            impactPull.snapTo(0f)
            portalHoldActive = false
        }
    }

    // Phases 1–2 (0–70ms Anticipation + 70–520ms Exponential Gravitational Vacuum)
    LaunchedEffect(state.suctionAnim) {
        val anim = state.suctionAnim
        if (anim != null) {
            ingestKey += 1
            suctionProgress.snapTo(0f)
            suctionProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = SEND_VACUUM_TOTAL_MS, easing = LinearEasing),
            )
            state.suctionAnim = null
            suctionProgress.snapTo(0f)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> state.rootSize = coords.size },
    ) {
        // Local in-app smooth meniscus lensing (zero harsh donut rings)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .portalBackdropWarp(
                    open = backdropOpen,
                    focusX = focusX,
                    pull = portalPull,
                    timeProvider = { shaderTime.value },
                    regionHeightNorm = 0.56f,
                    dropBurst = ingestAnim.value,
                ),
        ) {
            content(state)
        }

        TopEdgeSuperPortal(
            visible = portalVisible,
            devices = devices,
            hoveredDeviceId = activeTargetId,
            proximity = dragProx,
            pull = portalPull,
            ingest = ingestAnim.value,
            subtitle = "Release to send",
            onBubbleCenterMeasured = { id, cx, cy ->
                state.bubbleCenters[id] = Offset(cx, cy)
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Liquid Glass dragged card (or sleek stacked preview for multi-select) tracking finger
        val curDragged = state.draggedItem
        if (curDragged != null) {
            val tensionWarp = ((dragProx - 0.45f) / 0.55f).coerceIn(0f, 1f) *
                (if (state.hoveredDeviceId != null) 0.34f else 0.22f)
            val dragScale = if (state.hoveredDeviceId != null) 0.88f else (1.02f - dragProx * 0.06f)
            val cardShape = RoundedCornerShape(22.dp)
            val stackCount = state.draggedCount.coerceAtLeast(1)
            val stackThumbs = state.draggedStackThumbs
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        translationX = state.pointerRoot.x - 132f
                        translationY = state.pointerRoot.y - 132f
                        scaleX = dragScale * (1f - tensionWarp * 0.14f)
                        scaleY = dragScale * (1f - tensionWarp * 0.08f)
                        rotationZ = ((state.pointerRoot.x / state.rootSize.width.coerceAtLeast(1)) - 0.5f) * 6f
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (stackCount > 2) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = -10f
                                translationY = -7f
                                rotationZ = -7f
                                alpha = 0.72f
                            }
                            .size(90.dp)
                            .celestialIslandSurface(cornerRadius = 21.dp, rimBoost = 0.7f),
                        contentAlignment = Alignment.Center,
                    ) {
                        stackThumbs.getOrNull(2)?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(21.dp)),
                            )
                        }
                    }
                }
                if (stackCount > 1) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = 9f
                                translationY = -5f
                                rotationZ = 6f
                                alpha = 0.86f
                            }
                            .size(92.dp)
                            .celestialIslandSurface(cornerRadius = 21.dp, rimBoost = 0.85f),
                        contentAlignment = Alignment.Center,
                    ) {
                        stackThumbs.getOrNull(1)?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(21.dp)),
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .portalCardWarp(
                            warp = tensionWarp,
                            anchorX = focusX,
                            timeProvider = { shaderTime.value },
                        )
                        .size(94.dp)
                        .shadow(16.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.36f))
                        .celestialIslandSurface(
                            cornerRadius = 22.dp,
                            rimBoost = if (state.hoveredDeviceId != null) 1.35f else 0.90f,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = state.draggedThumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = curDragged.label,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp),
                        ) {
                            Icon(
                                imageVector = when (curDragged.kind) {
                                    "clipboard" -> Icons.Rounded.ContentPaste
                                    "video" -> Icons.Rounded.Videocam
                                    else -> Icons.Rounded.Description
                                },
                                contentDescription = null,
                                tint = CelestialPalette.IceCyanLight,
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = curDragged.label,
                                color = CelestialPalette.TextPrimary,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (stackCount > 1) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .graphicsLayer {
                                translationX = 12f
                                translationY = -10f
                            }
                            .shadow(8.dp, RoundedCornerShape(99.dp))
                            .clip(RoundedCornerShape(99.dp))
                            .background(CelestialPalette.PearlPillBg)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "$stackCount items",
                            color = CelestialPalette.PearlPillInk,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // 3-Phase Causal Bezier + Cosine S-Curve Genie ingestion clipped cleanly inside the concave arch lip
        val suction = state.suctionAnim
        if (suction != null && state.rootSize.width > 0 && state.rootSize.height > 0) {
            val archMetrics = computePortalArchMetrics(
                portalHeightPx = PORTAL_CANVAS_HEIGHT_DP * density,
                expand = 1f,
                pull = portalPull,
                ingest = ingestAnim.value,
            )
            val pose = evaluatePortalIngestionPose(
                rawProgress = suctionProgress.value,
                origin = suction.originPx,
                mouthCenter = Offset(state.rootSize.width * 0.5f, archMetrics.archPeakPx - 14f * density),
                density = density,
            )
            val shape = RoundedCornerShape(20.dp)
            val halfCardPx = 38f * density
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
                    val rimBrush = Brush.verticalGradient(
                        listOf(
                            Color(0xFFF2FAFF).copy(alpha = (0.75f + 0.25f * pose.rimGlowAlpha).coerceIn(0f, 1f)),
                            Color(0xFF7DD3FC).copy(alpha = (0.45f + 0.55f * pose.rimGlowAlpha).coerceIn(0f, 1f)),
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .portalCardWarp(
                                warp = pose.warp,
                                anchorX = pose.anchorX,
                                blurPx = pose.blurPx,
                                timeProvider = { shaderTime.value },
                            )
                            .size(76.dp)
                            .clip(shape)
                            .background(CelestialPalette.GlassTop)
                            .border((1.0f + 1.1f * pose.rimGlowAlpha).dp, rimBrush, shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (suction.thumb != null) {
                            Image(
                                bitmap = suction.thumb.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.North,
                                contentDescription = null,
                                tint = CelestialPalette.IceCyanLight,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        if (suction.count > 1) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(5.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(CelestialPalette.PearlPillBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "${suction.count}",
                                    color = CelestialPalette.PearlPillInk,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        if (pose.glowAlpha > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                Color(0xFFF2FAFF).copy(alpha = pose.glowAlpha),
                                                Color(0xFF7DD3FC).copy(alpha = pose.glowAlpha * 0.65f),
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

    LaunchedEffect(devices) {
        if (state.hoveredDeviceId != null && devices.none { it.deviceId == state.hoveredDeviceId }) {
            state.hoveredDeviceId = null
        }
    }
}

@Composable
fun QuickDragMediaStrip(
    items: List<QuickBeamItem>,
    devices: List<DeviceRecord>,
    portalState: DragPortalState,
    haptics: VelaHaptics,
    onQuickTapItem: (QuickBeamItem) -> Unit,
    onDropToTarget: (QuickBeamItem, DeviceRecord, Offset, Bitmap?) -> Unit,
    modifier: Modifier = Modifier,
    selectedItemId: String? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        items(items, key = { it.id }) { item ->
            QuickDragItemCard(
                item = item,
                devices = devices,
                portalState = portalState,
                haptics = haptics,
                isSelected = selectedItemId == item.id,
                onTap = { onQuickTapItem(item) },
                onDropToTarget = onDropToTarget,
            )
        }
    }
}

@Composable
private fun QuickDragItemCard(
    item: QuickBeamItem,
    devices: List<DeviceRecord>,
    portalState: DragPortalState,
    haptics: VelaHaptics,
    isSelected: Boolean,
    onTap: () -> Unit,
    onDropToTarget: (QuickBeamItem, DeviceRecord, Offset, Bitmap?) -> Unit,
) {
    val palette = HmosTheme.colors
    val thumb = rememberMediaThumbnail(item.uri, item.kind)
    var cardRootOrigin by remember { mutableStateOf(Offset.Zero) }
    val shape = RoundedCornerShape(19.dp)
    val thumbShape = RoundedCornerShape(13.dp)

    Column(
        modifier = Modifier
            .width(118.dp)
            .shadow(4.dp, shape, ambientColor = Color.Black.copy(alpha = 0.42f))
            .celestialGlassSurface(
                cornerRadius = 19.dp,
                elevated = isSelected,
                accentRim = isSelected,
            )
            .onGloballyPositioned { coords ->
                cardRootOrigin = coords.positionInRoot()
            }
            .pointerInput(item.id, devices) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localOffset ->
                        haptics.portalPull()
                        portalState.draggedItem = item
                        portalState.draggedThumb = thumb
                        portalState.draggedCount = 1
                        portalState.draggedStackThumbs = emptyList()
                        portalState.pointerRoot = cardRootOrigin + localOffset
                        portalState.hoveredDeviceId = null
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val nextPos = portalState.pointerRoot + dragAmount
                        portalState.pointerRoot = nextPos

                        // Lock target ONLY inside top 26% commit zone; pulling slightly down immediately disarms
                        val newHover = if (portalState.isInCommitZone() && devices.isNotEmpty()) {
                            findNearestDevice(nextPos, devices, portalState.bubbleCenters, portalState.rootSize.width)
                        } else null

                        if (newHover != portalState.hoveredDeviceId) {
                            portalState.hoveredDeviceId = newHover
                            if (newHover != null) haptics.hoverTick()
                        }
                    },
                    onDragEnd = {
                        val inCommitZone = portalState.isInCommitZone()
                        val targetId = if (inCommitZone) portalState.hoveredDeviceId else null
                        val releasePos = portalState.pointerRoot
                        val target = if (targetId != null) devices.firstOrNull { it.deviceId == targetId } else null
                        portalState.draggedItem = null
                        portalState.draggedThumb = null
                        portalState.draggedCount = 1
                        portalState.draggedStackThumbs = emptyList()
                        portalState.hoveredDeviceId = null
                        if (inCommitZone && target != null) {
                            onDropToTarget(item, target, releasePos, thumb)
                        }
                    },
                    onDragCancel = {
                        portalState.draggedItem = null
                        portalState.draggedThumb = null
                        portalState.draggedCount = 1
                        portalState.draggedStackThumbs = emptyList()
                        portalState.hoveredDeviceId = null
                    },
                )
            }
            .clickable(onClick = onTap)
            .padding(9.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .clip(thumbShape)
                .background(Color(0xFF070B14))
                .border(0.7.dp, Color(0x1AE2F0FF), thumbShape),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = item.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = when (item.kind) {
                        "clipboard" -> Icons.Rounded.ContentPaste
                        "image" -> Icons.Rounded.Image
                        else -> Icons.Rounded.Description
                    },
                    contentDescription = item.label,
                    tint = CelestialPalette.IceCyanLight,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.label,
            color = palette.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = item.subtitle,
            color = palette.textSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun QuickDragGalleryTile(
    item: QuickBeamItem,
    devices: List<DeviceRecord>,
    portalState: DragPortalState,
    haptics: VelaHaptics,
    multiSelectActive: Boolean,
    selectionIndex: Int, // 1-based when selected, 0 when unselected
    isSingleFocused: Boolean,
    stackCountForDrag: Int,
    stackThumbsProvider: () -> List<Bitmap>,
    onTap: () -> Unit,
    onDropToTarget: (QuickBeamItem, DeviceRecord, Offset, Bitmap?) -> Unit,
) {
    val palette = HmosTheme.colors
    val thumb = rememberMediaThumbnail(item.uri, item.kind)
    var tileRootOrigin by remember { mutableStateOf(Offset.Zero) }
    val selected = selectionIndex > 0
    val tileShape = RoundedCornerShape(16.dp)
    val rimColor = when {
        selected -> Color(0xCCBAE6FD)
        isSingleFocused -> Color(0x66BAE6FD)
        else -> Color(0x20E2F0FF)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer {
                val sc = if (selected) 0.96f else 1f
                scaleX = sc
                scaleY = sc
            }
            .clip(tileShape)
            .background(Color(0xFF0A101D))
            .border(if (selected) 1.5.dp else 0.75.dp, rimColor, tileShape)
            .onGloballyPositioned { coords ->
                tileRootOrigin = coords.positionInRoot()
            }
            .pointerInput(item.id, devices, selected, stackCountForDrag) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localOffset ->
                        haptics.portalPull()
                        val effectiveCount = if (selected && stackCountForDrag > 1) stackCountForDrag else 1
                        portalState.draggedItem = item
                        portalState.draggedThumb = thumb
                        portalState.draggedCount = effectiveCount
                        portalState.draggedStackThumbs = if (effectiveCount > 1) stackThumbsProvider() else emptyList()
                        portalState.pointerRoot = tileRootOrigin + localOffset
                        portalState.hoveredDeviceId = null
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val nextPos = portalState.pointerRoot + dragAmount
                        portalState.pointerRoot = nextPos
                        val newHover = if (portalState.isInCommitZone() && devices.isNotEmpty()) {
                            findNearestDevice(nextPos, devices, portalState.bubbleCenters, portalState.rootSize.width)
                        } else null
                        if (newHover != portalState.hoveredDeviceId) {
                            portalState.hoveredDeviceId = newHover
                            if (newHover != null) haptics.hoverTick()
                        }
                    },
                    onDragEnd = {
                        val inCommitZone = portalState.isInCommitZone()
                        val targetId = if (inCommitZone) portalState.hoveredDeviceId else null
                        val releasePos = portalState.pointerRoot
                        val target = if (targetId != null) devices.firstOrNull { it.deviceId == targetId } else null
                        portalState.draggedItem = null
                        portalState.draggedThumb = null
                        portalState.draggedCount = 1
                        portalState.draggedStackThumbs = emptyList()
                        portalState.hoveredDeviceId = null
                        if (inCommitZone && target != null) {
                            onDropToTarget(item, target, releasePos, thumb)
                        }
                    },
                    onDragCancel = {
                        portalState.draggedItem = null
                        portalState.draggedThumb = null
                        portalState.draggedCount = 1
                        portalState.draggedStackThumbs = emptyList()
                        portalState.hoveredDeviceId = null
                    },
                )
            }
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb.asImageBitmap(),
                contentDescription = item.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x2805070D)),
                )
            }
        } else if (item.kind == "clipboard") {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF131D31), Color(0xFF090E18))))
                    .padding(10.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = "Clipboard",
                    tint = CelestialPalette.IceCyanLight,
                    modifier = Modifier.size(18.dp),
                )
                Column {
                    Text(
                        text = "Clipboard",
                        color = palette.textPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = item.subtitle,
                        color = palette.textSecondary,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(8.dp),
            ) {
                Icon(
                    imageVector = when (item.kind) {
                        "video" -> Icons.Rounded.Videocam
                        "image" -> Icons.Rounded.Image
                        else -> Icons.Rounded.Description
                    },
                    contentDescription = item.label,
                    tint = CelestialPalette.IceCyanLight,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.label,
                    color = palette.textSecondary,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Video duration micro-pill
        if (item.kind == "video") {
            val totalSec = (item.durationMs / 1000L).coerceAtLeast(0L)
            val durLabel = "${totalSec / 60}:${(totalSec % 60).toString().padStart(2, '0')}"
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color(0xB8070B14))
                    .border(0.6.dp, Color(0x2CE2F0FF), RoundedCornerShape(99.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = CelestialPalette.Starlight,
                    modifier = Modifier.size(11.dp),
                )
                Text(
                    text = durLabel,
                    color = CelestialPalette.Starlight,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        // Multi-select numbered Lunar Pearl badge (or subtle ring when select mode active)
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .shadow(4.dp, CircleShape)
                    .clip(CircleShape)
                    .background(CelestialPalette.PearlPillBg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "$selectionIndex",
                    color = CelestialPalette.PearlPillInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        } else if (multiSelectActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0x70070B14))
                    .border(1.2.dp, Color(0x90E2F0FF), CircleShape),
            )
        }
    }
}

fun findNearestDevice(
    pointer: Offset,
    devices: List<DeviceRecord>,
    bubbleCenters: Map<String, Offset>,
    rootWidth: Int,
): String? {
    if (devices.isEmpty()) return null
    val online = devices.filter { it.online }
    val candidates = if (online.isNotEmpty()) online else devices
    if (candidates.size == 1) return candidates.first().deviceId
    if (bubbleCenters.isNotEmpty() && candidates.all { bubbleCenters.containsKey(it.deviceId) }) {
        return candidates.minByOrNull { dev ->
            val center = bubbleCenters[dev.deviceId]
            if (center != null) abs(pointer.x - center.x) else Float.MAX_VALUE
        }?.deviceId
    }
    return candidates.first().deviceId
}
