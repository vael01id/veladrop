package com.veladrop.app.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.WhitePearlPortalCanvas
import com.veladrop.app.ui.shaders.rememberShaderTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Shared Celestial Liquid Island Design System:
 * Translucent Smoked Obsidian Glass + Portal Top-Edge Specular Rim Lighting + Starlight/Ice-Cyan Palette.
 */
object CelestialPalette {
    val GlassTop = Color(0xE80A0F1A)
    val GlassBottom = Color(0xF00E1525)
    val RimTopPeak = Color(0xC2ECF6FF)
    val RimShoulder = Color(0x5CC7E2FA)
    val RimBottom = Color(0x24AFCFF0)
    val TopBloomPeak = Color(0x26D7ECFF)
    val TextPrimary = Color(0xFFF4F8FF)
    val TextSecondary = Color(0xFF9CB0CA)
    val Starlight = Color(0xFFF2FAFF)
    val IceCyanLight = Color(0xFFBAE6FD)
    val IceCyan = Color(0xFF7DD3FC)
    val PearlPillBg = Color(0xEBF2F7FF)
    val PearlPillInk = Color(0xFF0B1120)
    val QuietButtonBg = Color(0x14FFFFFF)
    val QuietButtonBorder = Color(0x28DCE7F7)
    val QuietIcon = Color(0xFFDCE7F7)
}

/**
 * Renders translucent Smoked Celestial Obsidian Glass with:
 * 1) Inner top-down radial specular bloom anchored at top-center (~48% height wash from portal)
 * 2) 1dp top-center-illuminated ice-pearl specular rim fading softly toward the bottom edge
 */
fun Modifier.celestialIslandSurface(
    cornerRadius: Dp = 22.dp,
    rimBoost: Float = 1f,
    fillAlpha: Float = 1f,
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .drawWithContent {
        val cr = cornerRadius.toPx()
        val rRect = CornerRadius(cr, cr)
        val a = fillAlpha.coerceIn(0f, 1f)
        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(
                    CelestialPalette.GlassTop.copy(alpha = CelestialPalette.GlassTop.alpha * a),
                    CelestialPalette.GlassBottom.copy(alpha = CelestialPalette.GlassBottom.alpha * a),
                ),
            ),
            cornerRadius = rRect,
        )
        val bloomRadius = max(size.width * 0.56f, size.height * 0.96f).coerceAtLeast(1f)
        drawRoundRect(
            brush = Brush.radialGradient(
                0.0f to CelestialPalette.TopBloomPeak.copy(
                    alpha = (CelestialPalette.TopBloomPeak.alpha * a * rimBoost).coerceIn(0f, 0.35f),
                ),
                0.48f to CelestialPalette.TopBloomPeak.copy(alpha = 0.04f * a),
                1.0f to Color.Transparent,
                center = Offset(size.width * 0.5f, 0f),
                radius = bloomRadius,
            ),
            cornerRadius = rRect,
        )
        drawContent()
        val strokePx = 1.dp.toPx()
        val half = strokePx * 0.5f
        val rimRadius = max(size.width * 0.64f, size.height * 1.15f).coerceAtLeast(1f)
        drawRoundRect(
            brush = Brush.radialGradient(
                0.0f to CelestialPalette.RimTopPeak.copy(alpha = (CelestialPalette.RimTopPeak.alpha * rimBoost * a).coerceIn(0f, 1f)),
                0.46f to CelestialPalette.RimShoulder.copy(alpha = (CelestialPalette.RimShoulder.alpha * rimBoost * a).coerceIn(0f, 1f)),
                1.0f to CelestialPalette.RimBottom.copy(alpha = (CelestialPalette.RimBottom.alpha * a).coerceIn(0f, 1f)),
                center = Offset(size.width * 0.5f, 0f),
                radius = rimRadius,
            ),
            topLeft = Offset(half, half),
            size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
            cornerRadius = CornerRadius((cr - half).coerceAtLeast(0f), (cr - half).coerceAtLeast(0f)),
            style = Stroke(width = strokePx),
        )
    }

/**
 * Custom 2dp edge-to-edge luminous starlight-to-ice-cyan filament recessed along the capsule's bottom edge
 * with a subtle glowing tip (zero Material 3 LinearProgressIndicator stop-dots).
 */
@Composable
fun CelestialBottomFilament(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val p = progress.coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        if (size.width <= 2f || size.height <= 2f) return@Canvas
        val strokePx = 2.dp.toPx()
        val y = size.height - strokePx * 0.5f
        drawLine(
            color = Color(0x14FFFFFF),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = strokePx,
        )
        if (p > 0.004f) {
            val endX = (size.width * p).coerceIn(strokePx, size.width)
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        CelestialPalette.IceCyan,
                        CelestialPalette.IceCyanLight,
                        CelestialPalette.Starlight,
                    ),
                    startX = 0f,
                    endX = endX,
                ),
                start = Offset(0f, y),
                end = Offset(endX, y),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
            if (p < 0.995f) {
                val haloR = 7.dp.toPx()
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to Color(0xCCF2FAFF),
                        0.45f to Color(0x557DD3FC),
                        1f to Color.Transparent,
                        center = Offset(endX, y),
                        radius = haloR,
                    ),
                    radius = haloR,
                    center = Offset(endX, y),
                )
            }
        }
    }
}

const val SEND_ANTICIPATION_MS = 70
const val SEND_VACUUM_TOTAL_MS = 520
const val SEND_IMPACT_DELAY_MS = 280L
const val SEND_IMPACT_INGEST_MS = 700
const val SEND_PORTAL_HOLD_MS = 1380L
const val SEND_PORTAL_COLLAPSE_MS = 420
val SEND_PORTAL_COLLAPSE_EASING = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)

data class BezierIngestionPose(
    val x: Float,
    val y: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotationDeg: Float,
    val alpha: Float,
    val blurPx: Float,
    val glowAlpha: Float,
    val rimGlowAlpha: Float,
    val warp: Float,
    val anchorX: Float,
)

/**
 * Evaluates 2-stage card trajectory over 520ms (paired with Phase 3 delayed ~280ms portal impact):
 * - 0–70ms (Anticipation): slight lift/hold + aim tilt toward (0.5, archPeakY) + pearl-cyan rim glow ignites.
 * - 70–520ms (Exponential Gravitational Vacuum): accelerating curved Bezier arc toward (0.5, archPeakY)
 *   with optical elongation, cosine S-curve Genie pinch (warp 0 -> 1.0), and lip blur-dissolve.
 */
fun evaluatePortalIngestionPose(
    rawProgress: Float,
    origin: Offset,
    mouthCenter: Offset,
    density: Float,
): BezierIngestionPose {
    val p = rawProgress.coerceIn(0f, 1f)
    val antSplit = SEND_ANTICIPATION_MS.toFloat() / SEND_VACUUM_TOTAL_MS.toFloat()
    val safeOrigin = Offset(
        x = origin.x,
        y = origin.y.coerceAtLeast(mouthCenter.y + 84f * density),
    )

    // Base aim angle from release point toward (0.5, archPeakY)
    val aimDx = mouthCenter.x - safeOrigin.x
    val aimDy = (safeOrigin.y - mouthCenter.y).coerceAtLeast(1f)
    val aimDeg = (atan2(aimDx.toDouble(), aimDy.toDouble()).toFloat() * 180f / PI.toFloat() * 0.36f)
        .coerceIn(-14f, 14f)

    // Phase 1: 0–70ms Anticipation (slight lift/hold + aim tilt + pearl-cyan rim glow ignites)
    if (p <= antSplit) {
        val a = (p / antSplit).coerceIn(0f, 1f)
        val aEase = sin(a * (PI.toFloat() * 0.5f))
        val liftY = safeOrigin.y - 8f * density * aEase
        val liftScale = 1f + 0.045f * aEase
        val anchorX = (0.5f + ((mouthCenter.x - safeOrigin.x) / (420f * density)).coerceIn(-0.26f, 0.26f))
            .coerceIn(0.24f, 0.76f)
        return BezierIngestionPose(
            x = safeOrigin.x,
            y = liftY,
            scaleX = liftScale,
            scaleY = liftScale,
            rotationDeg = aimDeg * aEase,
            alpha = 1f,
            blurPx = 0f,
            glowAlpha = aEase * 0.18f,
            rimGlowAlpha = aEase * 0.90f,
            warp = aEase * 0.08f,
            anchorX = anchorX,
        )
    }

    // Phase 2: 70–520ms Exponential Gravitational Vacuum
    val v = ((p - antSplit) / (1f - antSplit)).coerceIn(0f, 1f)
    val expK = 1.65f
    val t = ((exp(expK * v) - 1f) / (exp(expK) - 1f)).coerceIn(0f, 1f)
    val oneMinusT = 1f - t

    val liftOrigin = Offset(safeOrigin.x, safeOrigin.y - 8f * density)
    val ctrlX = liftOrigin.x + (mouthCenter.x - liftOrigin.x) * 0.44f
    val ctrlY = liftOrigin.y + (mouthCenter.y - liftOrigin.y) * 0.70f - 46f * density

    val x = oneMinusT * oneMinusT * liftOrigin.x + 2f * oneMinusT * t * ctrlX + t * t * mouthCenter.x
    val y = oneMinusT * oneMinusT * liftOrigin.y + 2f * oneMinusT * t * ctrlY + t * t * mouthCenter.y

    val dx = 2f * oneMinusT * (ctrlX - liftOrigin.x) + 2f * t * (mouthCenter.x - ctrlX)
    val dy = 2f * oneMinusT * (ctrlY - liftOrigin.y) + 2f * t * (mouthCenter.y - ctrlY)
    val tangentDeg = (atan2(dx.toDouble(), (-dy).coerceAtLeast(1f).toDouble()).toFloat() * 180f / PI.toFloat() * 0.36f)
        .coerceIn(-15f, 15f)
    val tiltDeg = (aimDeg * (1f - v) + tangentDeg * v) * (1f - t * 0.72f)

    // Optical elongation mid-suction + tight horizontal bottleneck into portal mouth
    val stretchPulse = sin(v * PI.toFloat()).coerceIn(0f, 1f)
    val baseScaleX = (1.045f - 0.88f * t).coerceAtLeast(0.14f)
    val baseScaleY = (1.045f - 0.62f * t).coerceAtLeast(0.24f)
    val scaleX = baseScaleX * (1f - stretchPulse * 0.16f)
    val scaleY = baseScaleY * (1f + stretchPulse * 0.30f)

    // Blur-dissolve & specular ice-pearl/cyan absorption peaking right at the arch lip seam
    val blurT = ((v - 0.34f) / 0.66f).coerceIn(0f, 1f)
    val blurPx = (blurT * blurT) * 18f * density
    val glowTail = 1f - ((v - 0.84f) / 0.16f).coerceIn(0f, 1f)
    val glowAlpha = ((0.18f + 0.66f * v) * glowTail).coerceIn(0f, 0.84f)
    val rimGlowAlpha = ((0.90f + 0.10f * stretchPulse) * glowTail).coerceIn(0f, 1f)
    val alpha = (1f - ((v - 0.78f) / 0.22f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
    val warp = (0.08f + 0.92f * v.pow(1.15f)).coerceIn(0f, 1f)
    val anchorX = (0.5f + ((mouthCenter.x - x) / (420f * density)).coerceIn(-0.26f, 0.26f))
        .coerceIn(0.24f, 0.76f)

    return BezierIngestionPose(
        x = x,
        y = y,
        scaleX = scaleX,
        scaleY = scaleY,
        rotationDeg = tiltDeg,
        alpha = alpha,
        blurPx = blurPx,
        glowAlpha = glowAlpha,
        rimGlowAlpha = rimGlowAlpha,
        warp = warp,
        anchorX = anchorX,
    )
}

/**
 * Exact concave arch-lip pocket clip matching DOWNWARD_ARCH_PORTAL_AGSL:
 * clips everything ABOVE archPeakPx + archCurvePx * xn^2 so cards emerge from & vanish inside the 3D pocket.
 */
fun archPocketClipShape(
    archPeakPx: Float,
    archCurvePx: Float,
    spanFraction: Float = 0.48f,
): Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@GenericShape
    val steps = 36
    val span = (w * spanFraction.coerceAtLeast(0.1f)).coerceAtLeast(1f)
    for (i in 0..steps) {
        val frac = i.toFloat() / steps.toFloat()
        val x = frac * w
        val xn = (x - w * 0.5f) / span
        val y = (archPeakPx + archCurvePx * xn * xn).coerceIn(0f, h)
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    lineTo(w, h)
    lineTo(0f, h)
    close()
}

/**
 * Pure HarmonyOS NEXT Luxury Celestial Portal Dome (Direct-Into-Portal UX).
 * Eliminates bulky 2-device selection boxes: drag straight up into ONE glowing concave Celestial Dome!
 * Shows only an ultra-minimal translucent whisper pill (plus tiny inline switcher chips ONLY if 2+ paired peers are online).
 */
@Composable
fun TopEdgeSuperPortal(
    visible: Boolean,
    devices: List<DeviceRecord>,
    hoveredDeviceId: String?,
    proximity: Float = 1f,
    pull: Float = 0f,
    ingest: Float = 0f,
    subtitle: String = "Drop into portal to send",
    onBubbleTap: ((DeviceRecord) -> Unit)? = null,
    onBubbleCenterMeasured: ((deviceId: String, centerX: Float, centerY: Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val prox = proximity.coerceIn(0f, 1f)
    val targetArchExpand = if (visible) max(0.36f + 0.64f * prox, pull.coerceIn(0f, 1f)) else 0f

    val expand by animateFloatAsState(
        targetValue = targetArchExpand,
        animationSpec = if (visible) {
            spring(dampingRatio = 0.86f, stiffness = 185f)
        } else {
            tween(durationMillis = SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING)
        },
        label = "celestialExpand",
    )

    val cueTarget = if (visible && prox >= 0.20f) {
        ((prox - 0.18f) / 0.42f).coerceIn(0f, 1f)
    } else 0f
    val cueReveal by animateFloatAsState(
        targetValue = cueTarget,
        animationSpec = if (visible) {
            spring(dampingRatio = 0.84f, stiffness = 175f)
        } else {
            tween(durationMillis = 320, easing = SEND_PORTAL_COLLAPSE_EASING)
        },
        label = "celestialCue",
    )

    val pullAnim by animateFloatAsState(
        targetValue = if (visible) pull.coerceIn(0f, 1f) else 0f,
        animationSpec = if (visible) {
            spring(dampingRatio = 0.84f, stiffness = 195f)
        } else {
            tween(durationMillis = SEND_PORTAL_COLLAPSE_MS, easing = SEND_PORTAL_COLLAPSE_EASING)
        },
        label = "celestialPull",
    )

    if (expand <= 0.002f && cueReveal <= 0.002f && !visible) return

    val onlinePaired = devices.filter { it.online }
    val activeDevice = devices.firstOrNull { it.deviceId == hoveredDeviceId }
        ?: onlinePaired.firstOrNull()
        ?: devices.firstOrNull()

    val isIngesting = ingest > 0.002f && ingest < 0.998f
    val shaderTime = rememberShaderTime(active = expand > 0.006f || cueReveal > 0.006f || isIngesting)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PORTAL_CANVAS_HEIGHT_DP.dp),
    ) {
        // Luxury 3D concave top-edge arch horizon + volumetric celestial light dome + 26 native drawCircle stardust motes
        WhitePearlPortalCanvas(
            expand = expand,
            focusX = 0.5f,
            timeProvider = { shaderTime.value },
            pull = pullAnim,
            ingest = ingest,
            modifier = Modifier.fillMaxSize(),
        )

        if (cueReveal > 0.006f) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 18.dp, start = 20.dp, end = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val pillText = when {
                    activeDevice == null -> "Pair a nearby device in Vela"
                    hoveredDeviceId != null -> "Release · ${activeDevice.name}"
                    else -> "${activeDevice.name} · $subtitle"
                }

                // Celestial Smoked Obsidian Glass whisper pill with portal top-edge pearl specular rim
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .graphicsLayer {
                            translationY = (1f - cueReveal) * -28f * density
                            val sc = (0.72f + 0.28f * cueReveal) * (1f + pullAnim * 0.045f)
                            scaleX = sc
                            scaleY = sc
                            alpha = cueReveal.coerceIn(0f, 1f)
                        }
                        .onGloballyPositioned { coords ->
                            if (activeDevice != null && onlinePaired.size <= 1) {
                                val pos = coords.positionInRoot()
                                onBubbleCenterMeasured?.invoke(
                                    activeDevice.deviceId,
                                    pos.x + coords.size.width / 2f,
                                    pos.y + coords.size.height / 2f,
                                )
                            }
                        }
                        .celestialIslandSurface(
                            cornerRadius = 99.dp,
                            rimBoost = if (hoveredDeviceId != null) 1.25f else 0.92f,
                        )
                        .then(
                            if (onBubbleTap != null && activeDevice != null) {
                                Modifier.clickable { onBubbleTap(activeDevice) }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 15.dp, vertical = 8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (activeDevice?.online == true) CelestialPalette.IceCyanLight
                                else CelestialPalette.TextSecondary.copy(alpha = 0.45f),
                            ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = pillText,
                        color = CelestialPalette.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // ONLY when 2+ paired online peers exist: matching Celestial Smoked Glass switcher chips
                if (onlinePaired.size > 1) {
                    Spacer(Modifier.height(9.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.graphicsLayer {
                            translationY = (1f - cueReveal) * -18f * density
                            alpha = cueReveal.coerceIn(0f, 1f)
                        },
                    ) {
                        onlinePaired.take(3).forEach { dev ->
                            val isSelected = activeDevice?.deviceId == dev.deviceId
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .onGloballyPositioned { coords ->
                                        val pos = coords.positionInRoot()
                                        onBubbleCenterMeasured?.invoke(
                                            dev.deviceId,
                                            pos.x + coords.size.width / 2f,
                                            pos.y + coords.size.height / 2f,
                                        )
                                    }
                                    .celestialIslandSurface(
                                        cornerRadius = 99.dp,
                                        rimBoost = if (isSelected) 1.30f else 0.65f,
                                        fillAlpha = if (isSelected) 1f else 0.78f,
                                    )
                                    .then(
                                        if (onBubbleTap != null) {
                                            Modifier.clickable { onBubbleTap(dev) }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = when (dev.kind) {
                                        "pc" -> Icons.Rounded.Computer
                                        "server" -> Icons.Rounded.CloudDone
                                        "phone" -> Icons.Rounded.Smartphone
                                        else -> Icons.Rounded.Devices
                                    },
                                    contentDescription = dev.name,
                                    tint = if (isSelected) CelestialPalette.Starlight else CelestialPalette.TextSecondary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = dev.name,
                                    color = if (isSelected) CelestialPalette.TextPrimary else CelestialPalette.TextSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
