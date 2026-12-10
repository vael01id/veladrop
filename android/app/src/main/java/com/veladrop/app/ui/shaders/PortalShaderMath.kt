package com.veladrop.app.ui.shaders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

const val PORTAL_CANVAS_HEIGHT_DP = 260f
const val PORTAL_LIP_STRIP_HEIGHT_DP = 115f
const val CARD_HALO_PAD_DP = 10f
private const val PORTAL_REFERENCE_HEIGHT_DP = 450f
const val PORTAL_HEIGHT_SCALE = PORTAL_REFERENCE_HEIGHT_DP / PORTAL_CANVAS_HEIGHT_DP
internal const val STARDUST_MOTE_COUNT = 26

internal fun liquidExpEase(x: Float, k: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return ((exp((k * t).toDouble()) - 1.0) / (exp(k.toDouble()) - 1.0)).toFloat().coerceIn(0f, 1f)
}

internal fun agslFract(x: Float): Float = x - floor(x.toDouble()).toFloat()

internal fun agslHash11(pIn: Float): Float {
    var p = agslFract(pIn * 0.1031f)
    p *= p + 33.33f
    p *= p + p
    return agslFract(p)
}

internal fun agslSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val denom = edge1 - edge0
    if (abs(denom) < 1e-6f) return if (x >= edge1) 1f else 0f
    val t = ((x - edge0) / denom).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal val STARDUST_S1 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 17.31f + 3.7f) }
internal val STARDUST_S2 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 43.17f + 9.1f) }
internal val STARDUST_S3 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 91.73f + 1.3f) }

/**
 * Pixel-exact geometry of DOWNWARD_ARCH_PORTAL_AGSL's concave top-edge arch lip:
 * archY(x) = archPeakPx + archCurvePx * ((x - w * 0.5) / (w * spanFraction))^2
 * Rescaled proportionally (450/260) so 260dp portal canvas preserves 100% pixel parity with 450dp.
 */
data class PortalArchMetrics(
    val archPeakPx: Float,
    val archCurvePx: Float,
    val spanFraction: Float,
)

fun computePortalArchMetrics(
    portalHeightPx: Float,
    expand: Float,
    pull: Float = 0f,
    ingest: Float = 0f,
): PortalArchMetrics {
    val expn = expand.coerceIn(0f, 1f)
    val p = pull.coerceIn(0f, 1f)
    val ing = ingest.coerceIn(0f, 1f)
    val openEase = expn * expn * (3f - 2f * expn)
    val ingestActive = if (ing > 0.002f && ing < 0.998f) 1f else 0f
    val ingestPulse = sin(ing * PI.toFloat()) * ingestActive
    val spanFraction = 0.48f + 0.05f * p + 0.04f * ingestPulse
    val archPeakY = ((-0.03f + (0.048f - (-0.03f)) * openEase) + p * 0.014f + ingestPulse * 0.010f) * PORTAL_HEIGHT_SCALE
    return PortalArchMetrics(
        archPeakPx = (archPeakY * portalHeightPx).coerceAtLeast(0f),
        archCurvePx = (0.145f * PORTAL_HEIGHT_SCALE) * portalHeightPx,
        spanFraction = spanFraction,
    )
}

/**
 * Unified liquid-glass IN/OUT card kinematics ported 1:1 from PC WebGL2 PortalShaderCanvas.tsx:
 * - Independent exponential yTop / yBot stretch (yTop races ahead into archPeakPx on OUT; pinched neck releases last on IN)
 * - Exact cosine S-curve topWidth (1.0 -> 0.08) & botWidth (1.0 -> 0.16/0.18)
 * - Zero mid-air ghost fade (100% solid visibility until crossing archY(x))
 * - Piercing seam bloom geometry & lip-heat boundary metrics
 */
data class LiquidCardKinematics(
    val visible: Boolean,
    val yTopPx: Float,
    val yBotPx: Float,
    val translationYPx: Float,
    val scaleX: Float,
    val scaleY: Float,
    val warp: Float,
    val topWidth: Float,
    val botWidth: Float,
    val haloBoost: Float,
    val rimPower: Float,
    val lipHeat: Float,
    val throatGlow: Float,
    val blurPx: Float,
    val lipLocalY: Float,
    val lipDecayPx: Float,
    val pierceActive: Float,
    val seamWidthNorm: Float,
)

fun evaluateLiquidCardIn(
    progress: Float,
    settledTopPx: Float,
    cardHeightPx: Float,
    archPeakPx: Float,
    portalHeightPx: Float,
    padPx: Float,
    cardWidthNorm: Float = 0.84f,
): LiquidCardKinematics {
    val p = progress.coerceIn(0f, 1f)
    val hRef = max(portalHeightPx * PORTAL_HEIGHT_SCALE, 1f)
    val lipDecayPx = 0.055f * hRef
    if (p <= 0.001f) {
        return LiquidCardKinematics(
            visible = false,
            yTopPx = archPeakPx - 0.056f * hRef,
            yBotPx = archPeakPx - 0.014f * hRef,
            translationYPx = (archPeakPx - 0.056f * hRef) - settledTopPx,
            scaleX = 1f,
            scaleY = 0.14f,
            warp = 1f,
            topWidth = 0.08f,
            botWidth = 0.18f,
            haloBoost = 0f,
            rimPower = 0f,
            lipHeat = 0f,
            throatGlow = 0f,
            blurPx = 0f,
            lipLocalY = padPx,
            lipDecayPx = lipDecayPx,
            pierceActive = 0f,
            seamWidthNorm = cardWidthNorm * 0.12f,
        )
    }
    if (p >= 0.999f) {
        return LiquidCardKinematics(
            visible = true,
            yTopPx = settledTopPx,
            yBotPx = settledTopPx + cardHeightPx,
            translationYPx = 0f,
            scaleX = 1f,
            scaleY = 1f,
            warp = 0f,
            topWidth = 1f,
            botWidth = 1f,
            haloBoost = 0f,
            rimPower = 0f,
            lipHeat = 0f,
            throatGlow = 0f,
            blurPx = 0f,
            lipLocalY = padPx + (archPeakPx - settledTopPx),
            lipDecayPx = lipDecayPx,
            pierceActive = 0f,
            seamWidthNorm = cardWidthNorm,
        )
    }

    val u = 1f - (1f - p).pow(1.90f)
    val vac = (1f - u).coerceIn(0f, 1f)
    val settleOver = sin(((p - 0.74f) / 0.26f).coerceIn(0f, 1f) * PI.toFloat()) * 0.015f

    val yStartTop = settledTopPx
    val yStartBot = settledTopPx + cardHeightPx
    val topVac = agslSmoothstep(0f, 0.64f, vac)
    val botVac = agslSmoothstep(0.18f, 1f, vac)
    val yTop = yStartTop + ((archPeakPx - 0.056f * hRef) - yStartTop) * topVac.pow(0.80f) + settleOver * (0.008f * hRef)
    val yBot = yStartBot + ((archPeakPx - 0.014f * hRef) - yStartBot) * botVac.pow(1.35f) + settleOver * (0.016f * hRef)
    val spanY = max(4f, yBot - yTop)
    val scaleY = (spanY / max(cardHeightPx, 1f)).coerceIn(0.14f, 1.32f)
    val translationYPx = yTop - settledTopPx + padPx * (1f - scaleY)

    val topWidth = (1f + settleOver) + (0.08f - (1f + settleOver)) * agslSmoothstep(0f, 0.62f, vac).pow(0.78f)
    val botWidth = (1f + settleOver) + (0.18f - (1f + settleOver)) * agslSmoothstep(0.32f, 1f, vac).pow(1.35f)

    val pierceActive = agslSmoothstep(archPeakPx + 0.058f * hRef, archPeakPx - 0.005f * hRef, yTop) *
        agslSmoothstep(archPeakPx - 0.032f * hRef, archPeakPx + 0.030f * hRef, yBot)
    val tvLip = ((archPeakPx - yTop) / spanY).coerceIn(0f, 1f)
    val sLip = 0.5f - 0.5f * cos(PI.toFloat() * tvLip)
    val seamWidthNorm = max(0.018f, cardWidthNorm * (topWidth + (botWidth - topWidth) * sLip))

    return LiquidCardKinematics(
        visible = yBot > archPeakPx - 0.012f * hRef,
        yTopPx = yTop,
        yBotPx = yBot,
        translationYPx = translationYPx,
        scaleX = 1f + settleOver,
        scaleY = scaleY,
        warp = vac,
        topWidth = topWidth.coerceIn(0.08f, 1.05f),
        botWidth = botWidth.coerceIn(0.14f, 1.05f),
        haloBoost = agslSmoothstep(0.04f, 0.48f, vac) * 0.56f,
        rimPower = agslSmoothstep(0f, 0.36f, vac) * 0.72f,
        lipHeat = agslSmoothstep(0.06f, 0.44f, vac),
        throatGlow = agslSmoothstep(0.05f, 0.52f, vac) * 0.30f,
        blurPx = vac.pow(1.4f) * (0.010f * hRef),
        lipLocalY = padPx + (archPeakPx - yTop) / max(scaleY, 0.1f),
        lipDecayPx = lipDecayPx,
        pierceActive = pierceActive,
        seamWidthNorm = seamWidthNorm,
    )
}

fun evaluateLiquidCardOut(
    vacProgress: Float,
    startTopPx: Float,
    settledTopPx: Float,
    cardHeightPx: Float,
    archPeakPx: Float,
    portalHeightPx: Float,
    padPx: Float,
    cardWidthNorm: Float = 0.84f,
): LiquidCardKinematics {
    val vac = vacProgress.coerceIn(0f, 1f)
    val hRef = max(portalHeightPx * PORTAL_HEIGHT_SCALE, 1f)
    val lipDecayPx = 0.055f * hRef
    val yStartTop = startTopPx
    val yStartBot = startTopPx + cardHeightPx

    val eTop = liquidExpEase(vac / 0.46f, 2.3f)
    val yTop = yStartTop + (archPeakPx - yStartTop) * eTop - max(0f, vac - 0.46f) * (0.34f * hRef)
    val eBot = liquidExpEase((vac - 0.16f) / 0.84f, 2.85f)
    val yBot = yStartBot + ((archPeakPx - 0.032f * hRef) - yStartBot) * eBot

    val spanY = max(4f, yBot - yTop)
    val scaleY = (spanY / max(cardHeightPx, 1f)).coerceIn(0.14f, 1.32f)
    val translationYPx = yTop - settledTopPx + padPx * (1f - scaleY)

    val topWidth = 1f + (0.08f - 1f) * agslSmoothstep(0f, 0.52f, vac).pow(0.85f)
    val botWidth = 1f + (0.16f - 1f) * agslSmoothstep(0.28f, 1f, vac).pow(1.35f)

    val visible = vac < 0.996f && yBot > archPeakPx - 0.028f * hRef
    val pierceActive = if (!visible) {
        0f
    } else {
        agslSmoothstep(archPeakPx + 0.058f * hRef, archPeakPx - 0.005f * hRef, yTop) *
            agslSmoothstep(archPeakPx - 0.032f * hRef, archPeakPx + 0.030f * hRef, yBot)
    }
    val tvLip = ((archPeakPx - yTop) / spanY).coerceIn(0f, 1f)
    val sLip = 0.5f - 0.5f * cos(PI.toFloat() * tvLip)
    val seamWidthNorm = max(0.018f, cardWidthNorm * (topWidth + (botWidth - topWidth) * sLip))

    return LiquidCardKinematics(
        visible = visible,
        yTopPx = yTop,
        yBotPx = yBot,
        translationYPx = translationYPx,
        scaleX = 1f,
        scaleY = scaleY,
        warp = vac,
        topWidth = topWidth.coerceIn(0.08f, 1f),
        botWidth = botWidth.coerceIn(0.14f, 1f),
        haloBoost = agslSmoothstep(0.05f, 0.45f, vac) * 0.52f,
        rimPower = agslSmoothstep(0f, 0.32f, vac) * 0.68f,
        lipHeat = agslSmoothstep(0.10f, 0.42f, vac),
        throatGlow = agslSmoothstep(0.08f, 0.58f, vac) * 0.32f,
        blurPx = (vac * vac) * (0.016f * hRef),
        lipLocalY = padPx + (archPeakPx - yTop) / max(scaleY, 0.1f),
        lipDecayPx = lipDecayPx,
        pierceActive = pierceActive,
        seamWidthNorm = seamWidthNorm,
    )
}

/**
 * 120 FPS frame-synchronized time source driven by Choreographer via withFrameNanos.
 */
@Composable
fun rememberShaderTime(active: Boolean = true): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var startNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) startNanos = frameNanos
                time.floatValue = ((frameNanos - startNanos) / 1_000_000_000.0).toFloat()
            }
        }
    }
    return time
}
