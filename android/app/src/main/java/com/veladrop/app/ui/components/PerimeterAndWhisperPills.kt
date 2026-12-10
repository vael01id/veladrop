package com.veladrop.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.PassiveClipBanner
import com.veladrop.app.data.ProximityNearbyBanner
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.IncomingBatchState
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.ui.shaders.portalCardWarp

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
                                        0f to Color(0xFFF5F7FA),
                                        0.45f to Color(0x55CBD5E1),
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
