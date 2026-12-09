package com.veladrop.app.ui.shaders

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import org.intellij.lang.annotations.Language

const val PORTAL_CANVAS_HEIGHT_DP = 260f
const val PORTAL_LIP_STRIP_HEIGHT_DP = 115f
const val CARD_HALO_PAD_DP = 10f
private const val PORTAL_REFERENCE_HEIGHT_DP = 450f
const val PORTAL_HEIGHT_SCALE = PORTAL_REFERENCE_HEIGHT_DP / PORTAL_CANVAS_HEIGHT_DP
private const val STARDUST_MOTE_COUNT = 26

private fun liquidExpEase(x: Float, k: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return ((exp((k * t).toDouble()) - 1.0) / (exp(k.toDouble()) - 1.0)).toFloat().coerceIn(0f, 1f)
}

private fun agslFract(x: Float): Float = x - floor(x.toDouble()).toFloat()

private fun agslHash11(pIn: Float): Float {
    var p = agslFract(pIn * 0.1031f)
    p *= p + 33.33f
    p *= p + p
    return agslFract(p)
}

private fun agslSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val denom = edge1 - edge0
    if (abs(denom) < 1e-6f) return if (x >= edge1) 1f else 0f
    val t = ((x - edge0) / denom).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private val STARDUST_S1 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 17.31f + 3.7f) }
private val STARDUST_S2 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 43.17f + 9.1f) }
private val STARDUST_S3 = FloatArray(STARDUST_MOTE_COUNT) { i -> agslHash11(i * 91.73f + 1.3f) }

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

/**
 * Layer 1 (BEHIND card): Ethereal Volumetric Celestial Light Dome (260dp, early-out uv.y > 0.72, 0 motes loop).
 * Paired with PORTAL_FOREGROUND_LIP_AGSL (Layer 3 IN FRONT of card neck) for true 3D overhang depth.
 */
@Language("AGSL")
private const val DOWNWARD_ARCH_DOME_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float uExpand;
uniform float uFocusX;
uniform float uPull;
uniform float uIngest;

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float expn = clamp(uExpand, 0.0, 1.0);
    if (expn <= 0.004 || uv.y > 0.72) return half4(0.0);

    float hScale = 1.7307692;
    float aspect = res.x / res.y;
    float pull = clamp(uPull, 0.0, 1.0);
    float ingest = clamp(uIngest, 0.0, 1.0);
    float ingestActive = step(0.002, ingest) * step(ingest, 0.998);
    float ingestPulse = sin(ingest * 3.14159265) * ingestActive;
    float ingestBloom = smoothstep(0.0, 0.26, ingest) * smoothstep(1.0, 0.34, ingest) * ingestActive;

    float cx = mix(0.5, uFocusX, 0.18);
    float dx = (uv.x - cx) * aspect;
    float openEase = smoothstep(0.0, 1.0, expn);
    float breathe = 0.94 + 0.06 * sin(iTime * 1.15);

    float portalSpan = aspect * (0.48 + 0.05 * pull + 0.04 * ingestPulse);
    float archPeakY = (mix(-0.03, 0.048, openEase) + pull * 0.014 + ingestPulse * 0.010) * hScale;
    float archCurve = 0.145 * hScale;
    float xn = dx / max(portalSpan, 0.01);
    float xn2 = xn * xn;
    float archY = archPeakY + archCurve * xn2;
    float dLip = uv.y - archY;

    float topEnv = smoothstep(0.0, 0.010 * hScale, uv.y);
    float bottomFade = smoothstep(0.72, 0.38, uv.y);

    // Delicate inner glow along the arch mouth rim
    float lipN = (dLip - 0.005 * hScale) / (0.013 * hScale);
    float lipRim = exp(-lipN * lipN) * exp(-xn2 * 2.25) * topEnv;

    // Volumetric Light Dome Breath & Aperture Bloom (smooth core surge, zero concentric rings)
    float belowMask = smoothstep(-0.020 * hScale, 0.042 * hScale, dLip);
    float yBelow = max(0.0, dLip);
    float domeRx = portalSpan * (0.86 + 0.12 * pull + 0.18 * ingestPulse);
    float domeRy = (0.29 * hScale) * (0.92 + 0.16 * pull + 0.18 * ingestPulse);
    float domeR = length(float2(dx / max(domeRx, 0.01), yBelow / max(domeRy, 0.01)));
    float domeR2 = domeR * domeR;

    float coreGlow = exp(-domeR2 * 2.40) * belowMask;
    float midAura = exp(-domeR2 * 1.12) * belowMask;
    float outerMist = exp(-domeR2 * 0.56) * smoothstep(-0.06 * hScale, 0.14 * hScale, dLip);
    float apertureBloom = exp(-domeR2 * 1.85) * belowMask * ingestBloom;
    float champagneAura = exp(-domeR2 * 0.88) * belowMask * (0.20 + 0.72 * ingestBloom) * (0.58 + 0.42 * sin(dx * (2.1 / hScale) + iTime * 0.55));

    float3 pearlWhite = float3(0.95, 0.99, 1.0);
    float3 iceSky = float3(0.68, 0.86, 1.0);
    float3 champagneLilac = float3(0.94, 0.87, 0.96);
    float3 twilightMist = float3(0.36, 0.44, 0.62);

    float3 domeRgb = twilightMist * (outerMist * 0.56)
                   + iceSky * (midAura * 0.64 + apertureBloom * 0.42)
                   + champagneLilac * (champagneAura * 0.36 + apertureBloom * 0.32)
                   + pearlWhite * (coreGlow * 0.84 + apertureBloom * 0.72 + lipRim * 0.42);
    domeRgb *= breathe * (0.95 + 0.20 * pull + 0.24 * ingestPulse);

    float domeA = clamp(
        (coreGlow * 0.80 + midAura * 0.48 + outerMist * 0.42 + apertureBloom * 0.46 + lipRim * 0.30) * (0.90 + 0.15 * pull + 0.12 * ingestPulse),
        0.0,
        0.95
    ) * openEase * bottomFade;

    return half4(domeRgb * domeA, domeA);
}
"""

/**
 * Layer 3 (IN FRONT of card neck, ~115dp strip only):
 * 1) Sculpted 3D twilight overhang canopy + recessed crease so vanishing/emerging card dives UNDERNEATH eyelid
 * 2) Concentrated pearl-cyan Piercing Seam Bloom right along archY(x) matched to live card neck width
 * 3) Razor-thin 1-2px silk specular rim sweep traveling outward along archY(x) during uIngest
 */
@Language("AGSL")
private const val PORTAL_FOREGROUND_LIP_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float uExpand;
uniform float uFocusX;
uniform float uPull;
uniform float uIngest;
uniform float uPierce;
uniform float uSeamCx;
uniform float uSeamWidth;

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float expn = clamp(uExpand, 0.0, 1.0);
    if (expn <= 0.004 || uv.y > 0.48) return half4(0.0);

    float hScale = 1.7307692;
    float aspect = res.x / res.y;
    float pull = clamp(uPull, 0.0, 1.0);
    float ingest = clamp(uIngest, 0.0, 1.0);
    float ingestActive = step(0.002, ingest) * step(ingest, 0.998);
    float ingestPulse = sin(ingest * 3.14159265) * ingestActive;
    float ingestBloom = smoothstep(0.0, 0.26, ingest) * smoothstep(1.0, 0.34, ingest) * ingestActive;

    float cx = mix(0.5, uFocusX, 0.18);
    float dx = (uv.x - cx) * aspect;
    float openEase = smoothstep(0.0, 1.0, expn);
    float breathe = 0.94 + 0.06 * sin(iTime * 1.15);

    float portalSpan = aspect * (0.48 + 0.05 * pull + 0.04 * ingestPulse);
    float archPeakY = (mix(-0.03, 0.048, openEase) + pull * 0.014 + ingestPulse * 0.010) * hScale;
    float archCurve = 0.145 * hScale;
    float xn = dx / max(portalSpan, 0.01);
    float xn2 = xn * xn;
    float archY = archPeakY + archCurve * xn2;
    float dLip = uv.y - archY;

    float horizEnv = exp(-xn2 * 1.15) * smoothstep(0.48, 0.12 * hScale, uv.y);
    float topEnv = smoothstep(0.0, 0.010 * hScale, uv.y);
    float stripFade = smoothstep(0.48, 0.34, uv.y);

    // 1. Upper twilight slate-indigo sculpted 3D overhang canopy + recessed shadow crease
    float aboveMask = smoothstep(0.020 * hScale, -0.024 * hScale, dLip) * exp(-max(0.0, -dLip) * (4.8 / hScale));
    float canopyDepth = clamp(uv.y / max(archY + 0.018 * hScale, 0.06 * hScale), 0.0, 1.0);
    float3 canopyCol = mix(float3(0.24, 0.31, 0.48), float3(0.45, 0.55, 0.75), smoothstep(0.0, 0.72, canopyDepth));
    canopyCol = mix(canopyCol, float3(0.66, 0.77, 0.93), smoothstep(0.64, 1.0, canopyDepth) * (0.55 + 0.25 * ingestBloom));
    float canopyA = aboveMask * (0.68 + 0.14 * pull + 0.08 * ingestPulse) * horizEnv * openEase;

    float creaseN = (dLip + 0.007 * hScale) / (0.020 * hScale);
    float creaseBand = exp(-creaseN * creaseN) * exp(-xn2 * 2.20) * smoothstep(0.48, 0.14 * hScale, uv.y);
    float creaseA = creaseBand * 0.36 * openEase;
    float3 creaseCol = float3(0.16, 0.23, 0.39);

    float outA = clamp(canopyA + creaseA * (1.0 - canopyA), 0.0, 0.86) * stripFade;
    float3 outRgb = (canopyCol * canopyA + creaseCol * creaseA * (1.0 - canopyA)) * stripFade;

    // 2. Concentrated pearl-cyan Piercing Seam Bloom right where the warped card neck slices archY(x)
    float pierce = clamp(uPierce, 0.0, 1.0);
    if (pierce > 0.002) {
        float lipW = max(0.018, uSeamWidth);
        float seamX = exp(-pow((uv.x - uSeamCx) / max(0.018, lipW * 0.78), 2.0));
        float seamY = exp(-pow((dLip - 0.004 * hScale) / (0.018 * hScale), 2.0));
        float seamFlare = seamX * seamY * pierce * openEase * stripFade;
        float3 seamRgb = mix(float3(0.66, 0.93, 1.0), float3(1.0, 1.0, 1.0), 0.62) * seamFlare * 1.18;
        float seamA = clamp(seamFlare * 0.90, 0.0, 0.94);
        outRgb = seamRgb + outRgb * (1.0 - seamA * 0.30);
        outA = clamp(seamA + outA * (1.0 - seamA), 0.0, 0.96);
    }

    // 3. Delicate resting silk rim + razor-thin 1-2px specular rim sweep traveling outward along archY
    float lipN = (dLip - 0.005 * hScale) / (0.013 * hScale);
    float lipRim = exp(-lipN * lipN) * exp(-xn2 * 2.25) * topEnv;
    float sweepPos = mix(0.0, 1.20, smoothstep(0.04, 0.88, ingest));
    float sweepEnv = smoothstep(0.02, 0.15, ingest) * smoothstep(0.96, 0.44, ingest) * ingestActive;
    float sweepDn = (abs(xn) - sweepPos) / 0.135;
    float sweepHoriz = exp(-sweepDn * sweepDn);
    float razorW = max(1.65 / res.y, 0.0026 * hScale);
    float razorN = (dLip - 0.002 * hScale) / razorW;
    float razorSoftN = (dLip - 0.003 * hScale) / (0.011 * hScale);
    float silkSweep = (exp(-razorN * razorN) + exp(-razorSoftN * razorSoftN) * 0.42) * sweepHoriz * sweepEnv * exp(-xn2 * 0.85) * topEnv;

    float rimStr = (lipRim * 0.24 + silkSweep * 1.25) * breathe * openEase * stripFade;
    float rimA = clamp((lipRim * 0.22 + silkSweep * 0.88) * openEase * stripFade, 0.0, 0.94);
    float3 rimRgb = float3(0.95, 0.99, 1.0) * rimStr;
    outRgb = rimRgb + outRgb * (1.0 - rimA * 0.35);
    outA = clamp(rimA + outA * (1.0 - rimA), 0.0, 0.96);

    return half4(outRgb, outA);
}
"""

/**
 * Smooth, wobble-free local in-app optical meniscus lensing (zero harsh donut rings).
 */
@Language("AGSL")
private const val BACKDROP_PORTAL_WARP_AGSL = """
uniform shader composable;
uniform float2 iResolution;
uniform float iTime;
uniform float uOpen;
uniform float uFocusX;
uniform float uPull;
uniform float uRegionHeightNorm;
uniform float uFeatherBottom;
uniform float uDropBurst;

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float open = clamp(uOpen, 0.0, 1.0);
    float ingest = clamp(uDropBurst, 0.0, 1.0);
    float ingestPulse = sin(ingest * 3.14159265) * step(0.002, ingest) * step(ingest, 0.998);
    if (open <= 0.003 && ingestPulse <= 0.003) {
        return uFeatherBottom > 0.5 ? half4(0.0) : composable.eval(fragCoord);
    }

    float2 uv = fragCoord / res;
    float regionH = max(uRegionHeightNorm, 0.25);
    float yNorm = uv.y / regionH;
    if (yNorm >= 1.0) {
        return uFeatherBottom > 0.5 ? half4(0.0) : composable.eval(fragCoord);
    }

    float regionPxH = max(res.y * regionH, 1.0);
    float regionAspect = res.x / regionPxH;
    float2 pCirc = float2((uv.x - uFocusX) * regionAspect, max(yNorm, 0.0));
    float r = length(pCirc);
    float2 dir = pCirc / max(r, 0.0001);

    float spatial = smoothstep(1.04, 0.60, r) * smoothstep(0.96, 0.62, yNorm);
    float pull = clamp(uPull, 0.0, 1.0);
    float lensEnv = max(open * (0.45 + 0.55 * pull), ingestPulse * 0.90);
    float meniscus = -exp(-r * r * 2.15) * (0.022 + 0.016 * pull + 0.018 * ingestPulse) * lensEnv * spatial;

    float2 uvDisp = float2(dir.x / max(regionAspect, 0.1), dir.y * regionH) * meniscus;
    float2 sampleCoord = clamp((uv + uvDisp) * res, float2(0.5), res - float2(0.5));

    float caPx = exp(-r * r * 2.4) * 0.0014 * lensEnv * spatial * res.x;
    half4 cG = composable.eval(sampleCoord);
    half4 cR = composable.eval(clamp(sampleCoord + dir * caPx, float2(0.5), res - float2(0.5)));
    half4 cB = composable.eval(clamp(sampleCoord - dir * caPx, float2(0.5), res - float2(0.5)));

    half3 rgb = half3(cR.r, cG.g, cB.b);
    float sheen = exp(-r * r * 2.6) * (0.032 * open + 0.055 * ingestPulse) * spatial;
    rgb += half3(0.06, 0.08, 0.11) * half(sheen) * cG.a;
    return half4(rgb, cG.a);
}
"""

/**
 * True Cosine S-Curve Genie Funnel Shader for Cards & Popups (PC v10 Parity):
 * - Cosine S-curve bottleneck (explicit uTopWidth/uBotWidth or warp-derived 1.0 -> 0.08)
 * - ZERO mid-air ghost fade (endFade = 1.0; solid visibility until crossing concave archY(x))
 * - Single-pass integrated optical glass blur (uBlurPx)
 * - Lip-heat pearl-cyan melt along the arch boundary (half3(0.86, 0.97, 1.0)) + crisp perimeter rim
 * - Soft pearl-ice outer luminous halo hugging the pinched S-curve edges inside uPadPx transparent padding
 */
@Language("AGSL")
private const val CARD_GENIE_WARP_AGSL = """
uniform shader composable;
uniform float2 iResolution;
uniform float iTime;
uniform float uWarp;
uniform float uAnchorX;
uniform float uSwipeX;
uniform float uBlurPx;
uniform float uTopWidth;
uniform float uBotWidth;
uniform float uPadPx;
uniform float uCornerRadiusPx;
uniform float uLipLocalY;
uniform float uLipScaleY;
uniform float uLipDecayPx;
uniform float uLipHeat;
uniform float uHaloBoost;
uniform float uRimPower;
uniform float uThroat;

half4 main(float2 fragCoord) {
    float2 res = max(iResolution, float2(1.0, 1.0));
    float w = clamp(uWarp, 0.0, 1.0);
    float sw = clamp(uSwipeX, -1.0, 1.0);
    if (w <= 0.004 && abs(sw) <= 0.004) {
        return composable.eval(fragCoord);
    }

    float pad = max(0.0, uPadPx);
    float2 cardRes = max(res - float2(2.0 * pad), float2(1.0, 1.0));
    float2 cuv = (fragCoord - float2(pad)) / cardRes;
    float tvClamped = clamp(cuv.y, 0.0, 1.0);

    // 1. Cosine S-curve Genie bottleneck (explicit topWidth/botWidth or fallback warp pinch)
    float sCurve = 0.5 - 0.5 * cos(3.14159265 * tvClamped);
    float leadWeight = 1.0 - sCurve;
    float leadWidth;
    float trailWidth;
    float tv;
    if (uTopWidth >= 0.0) {
        leadWidth = max(0.06, uTopWidth);
        trailWidth = max(0.10, uBotWidth);
        tv = cuv.y;
    } else {
        float wLead = clamp(w * (1.20 - 0.20 * w), 0.0, 1.0);
        leadWidth = mix(1.0, 0.08, wLead);
        trailWidth = mix(1.0, 0.56, w * w);
        float yStretch = mix(cuv.y, cuv.y * cuv.y, 0.38 * w);
        tv = yStretch / mix(1.0, 1.14, w) + w * 0.03;
    }
    float rowWidth = mix(leadWidth, trailWidth, sCurve);

    // Curved spine bending gracefully toward uAnchorX at the leading bottleneck
    float spineBias = leadWeight * w * 0.86 + sCurve * w * 0.22;
    float spineX = mix(0.5, uAnchorX, spineBias);

    // 2. Horizontal inverse mapping + smooth monotonic swipe shear
    float shearX = sw * 0.14 * (1.0 - tvClamped);
    float tu = 0.5 + (cuv.x - spineX) / max(rowWidth, 0.06) - shearX;

    if (tu < -0.22 || tu > 1.22 || tv < -0.22 || tv > 1.22) {
        return half4(0.0);
    }

    // Exact rounded-box SDF in card-aspect-normalized coords for crisp silhouette, rim & outer halo
    float cardAspect = max(0.25, cardRes.x / cardRes.y);
    float crPx = (uCornerRadiusPx > 0.5) ? uCornerRadiusPx : min(cardRes.x, cardRes.y) * 0.28;
    float cardRadius = clamp(crPx / cardRes.y, 0.04, 0.5);
    float2 cardLocal = float2((tu - 0.5) * cardAspect, tv - 0.5);
    float2 halfExt = float2(0.5 * cardAspect, 0.5);
    float2 q = abs(cardLocal) - (halfExt - float2(cardRadius));
    float sdf = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - cardRadius;

    float aaX = (1.45 / max(1.0, cardRes.x)) * cardAspect / max(0.04, rowWidth);
    float aaY = 1.45 / max(1.0, cardRes.y);
    float aa = max(0.008, max(aaX, aaY));
    float shapeMask = 1.0 - smoothstep(-aa, aa, sdf);

    float swipeFade = 1.0 - smoothstep(0.56, 1.0, abs(sw)) * 0.78;
    float haloBoost = (uHaloBoost > 0.001) ? uHaloBoost : (smoothstep(0.05, 0.45, w) * 0.46);
    float outerHalo = (pad > 0.5) ? exp(-max(0.0, sdf) * 14.0) * haloBoost : 0.0;
    float haloA = outerHalo * (1.0 - shapeMask * 0.85) * swipeFade * 0.48;

    if (shapeMask <= 0.002 && haloA <= 0.002) {
        return half4(0.0);
    }

    half3 haloCol = mix(half3(0.68, 0.88, 1.0), half3(0.95, 0.99, 1.0), half(0.55));
    if (shapeMask <= 0.002) {
        return half4(haloCol * half(haloA), half(haloA));
    }

    float2 sampleMin = float2(pad + 0.5);
    float2 sampleMax = res - float2(pad + 0.5);
    float2 srcCoord = clamp(float2(pad) + clamp(float2(tu, tv), float2(0.001), float2(0.999)) * cardRes, sampleMin, sampleMax);

    // Single-pass optical glass blur + neutral CA (zero stacked double RenderEffect FBO passes)
    float blurR = clamp(uBlurPx, 0.0, 18.0);
    half4 sR;
    half4 sG;
    half4 sB;
    if (blurR > 0.5) {
        float2 bX = float2(blurR * 0.55, 0.0);
        float2 bY = float2(0.0, blurR * 0.85);
        float2 bD1 = float2(blurR * 0.42, blurR * 0.62);
        float2 bD2 = float2(blurR * 0.42, -blurR * 0.62);
        half4 c0 = composable.eval(srcCoord);
        half4 c1 = composable.eval(clamp(srcCoord + bX, sampleMin, sampleMax));
        half4 c2 = composable.eval(clamp(srcCoord - bX, sampleMin, sampleMax));
        half4 c3 = composable.eval(clamp(srcCoord + bY, sampleMin, sampleMax));
        half4 c4 = composable.eval(clamp(srcCoord - bY, sampleMin, sampleMax));
        half4 c5 = composable.eval(clamp(srcCoord + bD1, sampleMin, sampleMax));
        half4 c6 = composable.eval(clamp(srcCoord - bD1, sampleMin, sampleMax));
        half4 c7 = composable.eval(clamp(srcCoord + bD2, sampleMin, sampleMax));
        half4 c8 = composable.eval(clamp(srcCoord - bD2, sampleMin, sampleMax));
        half4 blurred = c0 * half(0.24)
                      + (c1 + c2 + c3 + c4) * half(0.115)
                      + (c5 + c6 + c7 + c8) * half(0.075);
        sR = blurred;
        sG = blurred;
        sB = blurred;
    } else {
        float ca = (w * 0.0022 * (0.40 + 0.60 * leadWeight) + abs(sw) * 0.0014) * cardRes.x;
        sR = composable.eval(clamp(srcCoord + float2(ca, 0.0), sampleMin, sampleMax));
        sG = composable.eval(srcCoord);
        sB = composable.eval(clamp(srcCoord - float2(ca, 0.0), sampleMin, sampleMax));
    }

    // 3. Lip-heat pearl-cyan melt along arch boundary + crisp rim highlight (ZERO mid-air ghost fade!)
    half3 rgb = half3(sR.r, sG.g, sB.b);
    float rimBand = exp(-pow((sdf + 0.016) / 0.020, 2.0)) * shapeMask;
    float rimPower = (uRimPower > 0.001) ? uRimPower : (smoothstep(0.0, 0.36, w) * 0.65);
    float distBelowLip = max(0.0, (fragCoord.y - uLipLocalY) * max(uLipScaleY, 0.1));
    float lipHeat = (uLipHeat > 0.002)
        ? exp(-distBelowLip / max(uLipDecayPx, 1.0)) * clamp(uLipHeat, 0.0, 1.0)
        : (w * leadWeight * 0.55);
    float throat = leadWeight * ((uThroat > 0.001) ? uThroat : (smoothstep(0.08, 0.58, w) * 0.30));
    float melt = clamp(throat + lipHeat * 0.72, 0.0, 0.88);
    half3 pearlMelt = half3(0.86, 0.97, 1.0) * sG.a;
    half3 litCard = mix(rgb, pearlMelt, half(melt));
    litCard += half3(0.84, 0.95, 1.0) * half(rimBand * rimPower * 0.78) * sG.a;
    litCard = min(litCard, half3(sG.a));

    float bodyA = sG.a * shapeMask * swipeFade;
    float outA = clamp(bodyA + haloA * (1.0 - bodyA), 0.0, 1.0);
    half3 outRgb = min(litCard * half(shapeMask * swipeFade) + haloCol * half(haloA), half3(outA));

    return half4(outRgb, half(outA));
}
"""

/**
 * Pixel-Exact Single-Surface Liquid Metaball Mitosis Shader (2-Device Emergence / Close).
 * Draws ONE unified sculpted Liquid Glass silhouette + bevel rim + drop shadow from the exact
 * pixel rectangles (cx, cy, hw, hh) used by Compose foreground content — zero double borders.
 */
@Language("AGSL")
private const val LIQUID_METABALL_MITOSIS_AGSL = """
uniform float2 iResolution;
uniform float4 uRect0;
uniform float4 uRect1;
uniform float uRadius;
uniform float uK;
uniform float uAlpha;
uniform float uHoverIdx;
uniform float uDark;
uniform float uStrokePx;
uniform float uSnapFlash;

float sdRoundRectPx(float2 p, float2 center, float2 halfSize, float radius) {
    float r = min(radius, min(halfSize.x, halfSize.y));
    float2 q = abs(p - center) - (halfSize - float2(r));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float sminPoly(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / max(k, 0.0001), 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

half4 main(float2 fragCoord) {
    float overallA = clamp(uAlpha, 0.0, 1.0);
    if (overallA <= 0.004) return half4(0.0);

    float d0 = sdRoundRectPx(fragCoord, uRect0.xy, uRect0.zw, uRadius);
    float d1 = sdRoundRectPx(fragCoord, uRect1.xy, uRect1.zw, uRadius);
    float d = (uK > 0.5) ? sminPoly(d0, d1, uK) : min(d0, d1);

    float fillMask = smoothstep(0.9, -0.9, d);

    float dS0 = sdRoundRectPx(fragCoord - float2(0.0, 5.0), uRect0.xy, uRect0.zw, uRadius);
    float dS1 = sdRoundRectPx(fragCoord - float2(0.0, 5.0), uRect1.xy, uRect1.zw, uRadius);
    float dShadow = (uK > 0.5) ? sminPoly(dS0, dS1, uK) : min(dS0, dS1);
    float shadowA = smoothstep(20.0, -3.0, dShadow) * (1.0 - fillMask) * (uDark > 0.5 ? 0.34 : 0.14);

    if (fillMask <= 0.002 && shadowA <= 0.002) return half4(0.0);

    float isPill1 = step(d1, d0);
    float rectCy = mix(uRect0.y, uRect1.y, isPill1);
    float rectHh = mix(uRect0.w, uRect1.w, isPill1);
    float localY = clamp((fragCoord.y - (rectCy - rectHh)) / max(rectHh * 2.0, 1.0), 0.0, 1.0);

    float hasHover = step(-0.5, uHoverIdx);
    float hoverMatch = hasHover * (1.0 - step(0.3, abs(isPill1 - uHoverIdx)));
    float siblingDim = mix(1.0, mix(0.82, 1.0, hoverMatch), hasHover);

    // Sculpted Liquid Glass body + subtle optical top sheen
    float3 darkTop = float3(0.145, 0.161, 0.208);
    float3 darkBot = float3(0.102, 0.114, 0.149);
    float3 lightTop = float3(1.0, 1.0, 1.0);
    float3 lightBot = float3(0.953, 0.965, 0.988);
    float3 glassRgb = mix(mix(lightTop, lightBot, localY), mix(darkTop, darkBot, localY), uDark);
    float sheen = smoothstep(0.42, 0.0, localY) * (uDark > 0.5 ? 0.10 : 0.45);
    glassRgb = clamp(glassRgb + float3(sheen), 0.0, 1.0);

    // ONE crisp continuous bevel rim (blue highlight on hovered capsule)
    float stroke = max(uStrokePx, 1.0);
    float rimMask = smoothstep(stroke + 0.9, max(stroke - 0.6, 0.05), abs(d)) * smoothstep(1.0, -0.2, d);
    float3 neutralRim = mix(
        mix(float3(1.0), float3(0.80, 0.84, 0.88), localY),
        mix(float3(1.0), float3(0.32, 0.35, 0.40), localY),
        uDark
    );
    float rimBaseA = mix(mix(0.95, 0.42, localY), mix(0.46, 0.14, localY), uDark);
    float3 accentCol = uDark > 0.5 ? float3(0.231, 0.510, 0.965) : float3(0.039, 0.349, 0.969);
    float3 rimCol = mix(neutralRim, accentCol, hoverMatch);
    float rimAlpha = mix(rimBaseA, 0.96, hoverMatch) * rimMask;

    // Subtle pearl glint at midpoint when liquid bridge snaps cleanly
    float2 mid = (uRect0.xy + uRect1.xy) * 0.5;
    float snapGlint = exp(-length(fragCoord - mid) / max(uRadius * 1.4, 8.0)) *
                      clamp(uSnapFlash, 0.0, 1.0) * 0.65 * fillMask;

    float bodyA = fillMask * siblingDim;
    float3 fgRgb = clamp(mix(glassRgb, rimCol, clamp(rimAlpha, 0.0, 1.0)) + float3(snapGlint), 0.0, 1.0);
    float outA = clamp(max(bodyA, shadowA) * overallA, 0.0, 1.0);
    float3 outRgb = fgRgb * bodyA * overallA;

    return half4(outRgb, outA);
}
"""

private fun DrawScope.drawPortalStardustMotes(
    expn: Float,
    fX: Float,
    p: Float,
    ing: Float,
    t: Float,
    pearlMoteBrush: Brush,
    bloomMoteBrush: Brush,
) {
    val openEase = expn * expn * (3f - 2f * expn)
    val ingestActive = if (ing > 0.002f && ing < 0.998f) 1f else 0f
    val ingestPulse = sin(ing * PI.toFloat()) * ingestActive
    val ingestBloom = agslSmoothstep(0f, 0.26f, ing) * agslSmoothstep(1f, 0.34f, ing) * ingestActive
    val hRef = size.height * PORTAL_HEIGHT_SCALE
    val cxPx = size.width * (0.5f + (fX - 0.5f) * 0.18f)
    val spanFrac = 0.48f + 0.05f * p + 0.04f * ingestPulse
    val portalSpanPx = max(size.width * spanFrac, 1f)
    val archPeakPx = ((-0.03f + 0.078f * openEase) + p * 0.014f + ingestPulse * 0.010f) * hRef
    val archCurvePx = 0.145f * hRef
    val startY = min(0.55f * hRef, size.height * 0.92f)
    val targetY = archPeakPx + 0.018f * hRef
    val moteSpeed = 0.22f + 0.34f * p + 0.56f * ingestPulse
    val vortexTwist = 0.45f + 1.05f * p + 1.65f * ingestPulse
    val strengthBoost = (0.95f + 0.45f * p + 0.65f * ingestBloom) * openEase
    val moteBrush = if (ingestBloom > 0.28f) bloomMoteBrush else pearlMoteBrush

    for (i in 0 until STARDUST_MOTE_COUNT) {
        val s1 = STARDUST_S1[i]
        val s2 = STARDUST_S2[i]
        val s3 = STARDUST_S3[i]
        val fi = i.toFloat()

        val rawLife = agslFract(s2 + t * moteSpeed * (0.48f + 0.70f * s3))
        val life = rawLife * rawLife * (0.35f + 0.65f * rawLife)
        val myPx = startY + (targetY - startY) * life
        val spiralR = portalSpanPx * (0.90f - 0.76f * life)
        val spiralAngle = (s1 * 2f - 1f) * 1.15f + life * vortexTwist * (if (s1 > 0.5f) 1f else -1f)
        val wobblePx = cos(t * (0.9f + s3) + fi * 2.7f) * (0.014f * hRef) * (1f - life * 0.7f)
        val mxPx = cxPx + sin(spiralAngle) * spiralR + wobblePx

        val xn = (mxPx - cxPx) / portalSpanPx
        val archYPx = archPeakPx + archCurvePx * xn * xn
        if (myPx < archYPx - 0.008f * hRef) continue

        val lifeEnv = agslSmoothstep(0f, 0.14f, rawLife) * agslSmoothstep(1f, 0.80f, rawLife)
        val twinkle = 0.55f + 0.45f * sin(t * (3.4f + s1 * 4.0f) + fi * 5.7f)
        val bottomFade = agslSmoothstep(size.height * 0.96f, size.height * 0.54f, myPx)
        val moteStr = (lifeEnv * twinkle * strengthBoost * bottomFade).coerceIn(0f, 1.35f)
        val moteAlpha = (moteStr * 0.90f).coerceIn(0f, 0.96f)
        if (moteAlpha <= 0.01f) continue

        val coreR = (0.0018f + 0.0020f * s3) * hRef * (1f + 0.18f * ingestBloom)
        val outerR = coreR * 2.65f
        withTransform({
            translate(left = mxPx, top = myPx)
            scale(scaleX = outerR, scaleY = outerR, pivot = Offset.Zero)
        }) {
            drawCircle(
                brush = moteBrush,
                radius = 1f,
                center = Offset.Zero,
                alpha = moteAlpha,
            )
        }
    }
}

@Composable
private fun rememberPortalMoteBrushes(): Pair<Brush, Brush> {
    val pearl = remember {
        Brush.radialGradient(
            0.00f to Color(0xFFF2FCFF),
            0.22f to Color(0xF0F2FCFF),
            0.38f to Color(0x8FF2FCFF),
            0.58f to Color(0x42F2FCFF),
            0.80f to Color(0x1CF2FCFF),
            1.00f to Color.Transparent,
            center = Offset.Zero,
            radius = 1f,
        )
    }
    val bloom = remember {
        Brush.radialGradient(
            0.00f to Color(0xFFFAEDFF),
            0.22f to Color(0xF0FAEDFF),
            0.38f to Color(0x8FFAEDFF),
            0.58f to Color(0x42FAEDFF),
            0.80f to Color(0x1CFAEDFF),
            1.00f to Color.Transparent,
            center = Offset.Zero,
            radius = 1f,
        )
    }
    return pearl to bloom
}

/**
 * 60fps Canvas fallback for API 26..32 (Android 8..12) where AGSL RuntimeShader is unavailable.
 * Draws a crisp monochrome Obsidian & Lunar Pearl twilight portal dome matching the AGSL geometry.
 */
private fun DrawScope.drawCompatPortalDome(
    expn: Float,
    focusX: Float,
    pull: Float,
    ingest: Float,
) {
    val metrics = computePortalArchMetrics(
        portalHeightPx = size.height,
        expand = expn,
        pull = pull,
        ingest = ingest,
    )
    val fx = size.width * focusX.coerceIn(0.12f, 0.88f)
    val domeRadius = max(size.width * 0.62f, metrics.archPeakPx * 2.15f).coerceAtLeast(1f)
    val alphaBoost = (expn * (0.86f + 0.14f * pull + 0.14f * ingest)).coerceIn(0f, 1f)

    // Twilight obsidian-slate atmospheric veil
    drawRect(
        brush = Brush.radialGradient(
            0f to Color(0xFF283142).copy(alpha = 0.72f * alphaBoost),
            0.42f to Color(0xFF151A24).copy(alpha = 0.56f * alphaBoost),
            0.78f to Color(0xFF0B0E14).copy(alpha = 0.22f * alphaBoost),
            1f to Color.Transparent,
            center = Offset(fx, -size.height * 0.04f),
            radius = domeRadius,
        ),
    )

    // Restrained warm pearl-silver core bloom at portal mouth
    val coreR = max(size.width * 0.34f, metrics.archPeakPx * 1.18f).coerceAtLeast(1f)
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFFF5F7FA).copy(alpha = (0.34f + 0.22f * pull + 0.20f * ingest) * expn),
            0.45f to Color(0xFFCBD5E1).copy(alpha = (0.14f + 0.10f * pull) * expn),
            1f to Color.Transparent,
            center = Offset(fx, metrics.archPeakPx * 0.38f),
            radius = coreR,
        ),
        radius = coreR,
        center = Offset(fx, metrics.archPeakPx * 0.38f),
    )
}

private fun DrawScope.drawCompatPortalLip(
    expn: Float,
    focusX: Float,
    pull: Float,
    ingest: Float,
) {
    val metrics = computePortalArchMetrics(
        portalHeightPx = size.height,
        expand = expn,
        pull = pull,
        ingest = ingest,
    )
    val stripPx = min(size.height, PORTAL_LIP_STRIP_HEIGHT_DP * density)
    val fx = size.width * focusX.coerceIn(0.12f, 0.88f)
    val rimAlpha = ((0.38f + 0.24f * pull + 0.24f * ingest) * expn).coerceIn(0f, 0.85f)

    // Subtle smoked obsidian overhang canopy fading smoothly downward
    drawRect(
        brush = Brush.verticalGradient(
            0f to Color(0xCC0B0D12).copy(alpha = 0.82f * expn),
            0.58f to Color(0x6614171E).copy(alpha = 0.42f * expn),
            1f to Color.Transparent,
            startY = 0f,
            endY = stripPx,
        ),
        topLeft = Offset.Zero,
        size = Size(size.width, stripPx),
    )

    // Luminous lunar-white horizon rim arc along arch peak
    val ovalW = size.width * 1.18f
    val ovalH = max(metrics.archPeakPx * 2f, 24f)
    drawOval(
        brush = Brush.radialGradient(
            0f to Color(0xFFF5F7FA).copy(alpha = rimAlpha),
            0.65f to Color(0xFFCBD5E1).copy(alpha = rimAlpha * 0.48f),
            1f to Color.Transparent,
            center = Offset(fx, metrics.archPeakPx),
            radius = max(size.width * 0.56f, 1f),
        ),
        topLeft = Offset((size.width - ovalW) * 0.5f, -ovalH * 0.5f),
        size = Size(ovalW, ovalH),
        style = Stroke(width = (1.6f + 0.7f * pull) * density),
    )
}

/**
 * Layer 1 (BEHIND card): Volumetric Celestial Light Dome (260dp tall, early-out uv.y > 0.72, 0 motes loop).
 * Uses full AGSL RuntimeShader on Android 13+ (API 33+) and crisp 60fps Canvas fallback on API 26..32.
 */
@Composable
fun WhitePearlPortalDomeCanvas(
    expand: Float,
    focusX: Float,
    timeProvider: () -> Float,
    pull: Float = 0f,
    ingest: Float = 0f,
    modifier: Modifier = Modifier,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(DOWNWARD_ARCH_DOME_AGSL) }
        val brush = remember(shader) { ShaderBrush(shader) }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            shader.setFloatUniform("iResolution", size.width, size.height)
            shader.setFloatUniform("iTime", timeProvider())
            shader.setFloatUniform("uExpand", expn)
            shader.setFloatUniform("uFocusX", focusX.coerceIn(0.12f, 0.88f))
            shader.setFloatUniform("uPull", pull.coerceIn(0f, 1f))
            shader.setFloatUniform("uIngest", ingest.coerceIn(0f, 1f))
            drawRect(brush = brush)
        }
    } else {
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            drawCompatPortalDome(expn, focusX, pull.coerceIn(0f, 1f), ingest.coerceIn(0f, 1f))
        }
    }
}

/**
 * Layer 3 (IN FRONT of card neck, pointer-transparent):
 * Draws the sculpted 3D overhang canopy + piercing seam bloom + silk rim sweep strictly inside the top ~115dp strip,
 * followed by the 26 crisp native drawCircle() stardust motes floating cleanly in front.
 */
@Composable
fun PortalForegroundLipOverlay(
    expand: Float,
    focusX: Float,
    timeProvider: () -> Float,
    pull: Float = 0f,
    ingest: Float = 0f,
    pierce: Float = 0f,
    seamCx: Float = 0.5f,
    seamWidth: Float = 0.16f,
    modifier: Modifier = Modifier,
) {
    val (pearlMoteBrush, bloomMoteBrush) = rememberPortalMoteBrushes()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val lipShader = remember { RuntimeShader(PORTAL_FOREGROUND_LIP_AGSL) }
        val lipBrush = remember(lipShader) { ShaderBrush(lipShader) }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)
            val stripPx = min(size.height, PORTAL_LIP_STRIP_HEIGHT_DP * density)

            lipShader.setFloatUniform("iResolution", size.width, size.height)
            lipShader.setFloatUniform("iTime", t)
            lipShader.setFloatUniform("uExpand", expn)
            lipShader.setFloatUniform("uFocusX", fX)
            lipShader.setFloatUniform("uPull", p)
            lipShader.setFloatUniform("uIngest", ing)
            lipShader.setFloatUniform("uPierce", pierce.coerceIn(0f, 1f))
            lipShader.setFloatUniform("uSeamCx", seamCx.coerceIn(0.1f, 0.9f))
            lipShader.setFloatUniform("uSeamWidth", seamWidth.coerceIn(0.018f, 1f))
            drawRect(
                brush = lipBrush,
                topLeft = Offset.Zero,
                size = Size(size.width, stripPx),
            )
            drawPortalStardustMotes(
                expn = expn,
                fX = fX,
                p = p,
                ing = ing,
                t = t,
                pearlMoteBrush = pearlMoteBrush,
                bloomMoteBrush = bloomMoteBrush,
            )
        }
    } else {
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)
            drawCompatPortalLip(expn, fX, p, ing)
            drawPortalStardustMotes(
                expn = expn,
                fX = fX,
                p = p,
                ing = ing,
                t = t,
                pearlMoteBrush = pearlMoteBrush,
                bloomMoteBrush = bloomMoteBrush,
            )
        }
    }
}

/**
 * Combined single-Canvas Celestial Dome + Overhang Canopy + 26 native drawCircle() motes
 * for surfaces without a card sandwiched between dome and lip (e.g., TopEdgeSuperPortal).
 */
@Composable
fun WhitePearlPortalCanvas(
    expand: Float,
    focusX: Float,
    timeProvider: () -> Float,
    ringRadius: Float = 0.24f,
    pull: Float = 0f,
    ingest: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val (pearlMoteBrush, bloomMoteBrush) = rememberPortalMoteBrushes()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val domeShader = remember { RuntimeShader(DOWNWARD_ARCH_DOME_AGSL) }
        val domeBrush = remember(domeShader) { ShaderBrush(domeShader) }
        val lipShader = remember { RuntimeShader(PORTAL_FOREGROUND_LIP_AGSL) }
        val lipBrush = remember(lipShader) { ShaderBrush(lipShader) }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)

            domeShader.setFloatUniform("iResolution", size.width, size.height)
            domeShader.setFloatUniform("iTime", t)
            domeShader.setFloatUniform("uExpand", expn)
            domeShader.setFloatUniform("uFocusX", fX)
            domeShader.setFloatUniform("uPull", p)
            domeShader.setFloatUniform("uIngest", ing)
            drawRect(brush = domeBrush)

            val stripPx = min(size.height, PORTAL_LIP_STRIP_HEIGHT_DP * density)
            lipShader.setFloatUniform("iResolution", size.width, size.height)
            lipShader.setFloatUniform("iTime", t)
            lipShader.setFloatUniform("uExpand", expn)
            lipShader.setFloatUniform("uFocusX", fX)
            lipShader.setFloatUniform("uPull", p)
            lipShader.setFloatUniform("uIngest", ing)
            lipShader.setFloatUniform("uPierce", 0f)
            lipShader.setFloatUniform("uSeamCx", 0.5f)
            lipShader.setFloatUniform("uSeamWidth", 0.16f)
            drawRect(
                brush = lipBrush,
                topLeft = Offset.Zero,
                size = Size(size.width, stripPx),
            )

            drawPortalStardustMotes(
                expn = expn,
                fX = fX,
                p = p,
                ing = ing,
                t = t,
                pearlMoteBrush = pearlMoteBrush,
                bloomMoteBrush = bloomMoteBrush,
            )
        }
    } else {
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)
            drawCompatPortalDome(expn, fX, p, ing)
            drawCompatPortalLip(expn, fX, p, ing)
            drawPortalStardustMotes(
                expn = expn,
                fX = fX,
                p = p,
                ing = ing,
                t = t,
                pearlMoteBrush = pearlMoteBrush,
                bloomMoteBrush = bloomMoteBrush,
            )
        }
    }
}

@Composable
fun LiquidMitosisCanvas(
    cx0: Float,
    cy0: Float,
    hw0: Float,
    hh0: Float,
    cx1: Float,
    cy1: Float,
    hw1: Float,
    hh1: Float,
    cornerRadiusPx: Float,
    viscosityPx: Float,
    alpha: Float,
    hoveredIndex: Int,
    isDark: Boolean,
    strokePx: Float,
    snapFlash: Float,
    modifier: Modifier = Modifier,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(LIQUID_METABALL_MITOSIS_AGSL) }
        val brush = remember(shader) { ShaderBrush(shader) }
        Canvas(modifier = modifier) {
            if (size.width < 4f || size.height < 4f || alpha <= 0.005f || hw0 <= 1f || hh0 <= 1f) return@Canvas
            shader.setFloatUniform("iResolution", size.width, size.height)
            shader.setFloatUniform("uRect0", cx0, cy0, hw0, hh0)
            shader.setFloatUniform("uRect1", cx1, cy1, hw1, hh1)
            shader.setFloatUniform("uRadius", cornerRadiusPx.coerceAtLeast(1f))
            shader.setFloatUniform("uK", viscosityPx.coerceAtLeast(0f))
            shader.setFloatUniform("uAlpha", alpha.coerceIn(0f, 1f))
            shader.setFloatUniform("uHoverIdx", hoveredIndex.toFloat())
            shader.setFloatUniform("uDark", if (isDark) 1f else 0f)
            shader.setFloatUniform("uStrokePx", strokePx.coerceAtLeast(1f))
            shader.setFloatUniform("uSnapFlash", snapFlash.coerceIn(0f, 1f))
            drawRect(brush = brush)
        }
    } else {
        Canvas(modifier = modifier) {
            if (size.width < 4f || size.height < 4f || alpha <= 0.005f || hw0 <= 1f || hh0 <= 1f) return@Canvas
            val a = alpha.coerceIn(0f, 1f)
            val fillBase = if (isDark) Color(0xE814171E) else Color(0xE8F5F7FA)
            val rimBase = if (isDark) Color(0x28FFFFFF) else Color(0x2814171E)
            val rimHover = if (isDark) Color(0x55F5F7FA) else Color(0x5514171E)
            val cr = CornerRadius(cornerRadiusPx.coerceAtLeast(1f), cornerRadiusPx.coerceAtLeast(1f))

            fun drawPill(cx: Float, cy: Float, hw: Float, hh: Float, hovered: Boolean) {
                if (hw <= 1f || hh <= 1f) return
                val tl = Offset(cx - hw, cy - hh)
                val sz = Size(hw * 2f, hh * 2f)
                drawRoundRect(color = fillBase.copy(alpha = fillBase.alpha * a), topLeft = tl, size = sz, cornerRadius = cr)
                val rim = if (hovered) rimHover else rimBase
                drawRoundRect(
                    color = rim.copy(alpha = (rim.alpha + snapFlash * 0.25f).coerceIn(0f, 1f) * a),
                    topLeft = tl,
                    size = sz,
                    cornerRadius = cr,
                    style = Stroke(width = strokePx.coerceAtLeast(1f)),
                )
            }
            drawPill(cx0, cy0, hw0, hh0, hoveredIndex == 0)
            drawPill(cx1, cy1, hw1, hh1, hoveredIndex == 1)
        }
    }
}

/**
 * Applies smooth, wobble-free GPU backdrop lensing to UI behind the top-edge downward portal.
 * Pure Draw/Layer-phase ModifierNodeElement (no deprecated composed modifier, zero per-frame RuntimeShader allocs).
 */
fun Modifier.portalBackdropWarp(
    open: Float,
    focusX: Float,
    pull: Float,
    timeProvider: () -> Float,
    regionHeightNorm: Float = 0.44f,
    featherBottom: Boolean = false,
    dropBurst: Float = 0f,
): Modifier = this then PortalBackdropWarpElement(
    open = open,
    focusX = focusX,
    pull = pull,
    timeProvider = timeProvider,
    regionHeightNorm = regionHeightNorm,
    featherBottom = featherBottom,
    dropBurst = dropBurst,
)

private data class PortalBackdropWarpElement(
    val open: Float,
    val focusX: Float,
    val pull: Float,
    val timeProvider: () -> Float,
    val regionHeightNorm: Float,
    val featherBottom: Boolean,
    val dropBurst: Float,
) : ModifierNodeElement<PortalBackdropWarpNode>() {
    override fun create() = PortalBackdropWarpNode(
        open = open,
        focusX = focusX,
        pull = pull,
        timeProvider = timeProvider,
        regionHeightNorm = regionHeightNorm,
        featherBottom = featherBottom,
        dropBurst = dropBurst,
    )

    override fun update(node: PortalBackdropWarpNode) {
        node.open = open
        node.focusX = focusX
        node.pull = pull
        node.timeProvider = timeProvider
        node.regionHeightNorm = regionHeightNorm
        node.featherBottom = featherBottom
        node.dropBurst = dropBurst
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "portalBackdropWarp"
    }
}

private class PortalBackdropWarpNode(
    open: Float,
    focusX: Float,
    pull: Float,
    timeProvider: () -> Float,
    regionHeightNorm: Float,
    featherBottom: Boolean,
    dropBurst: Float,
) : Modifier.Node(), LayoutModifierNode {
    var open by mutableFloatStateOf(open)
    var focusX by mutableFloatStateOf(focusX)
    var pull by mutableFloatStateOf(pull)
    var timeProvider by mutableStateOf(timeProvider)
    var regionHeightNorm by mutableFloatStateOf(regionHeightNorm)
    var featherBottom by mutableStateOf(featherBottom)
    var dropBurst by mutableFloatStateOf(dropBurst)
    private val shader: RuntimeShader? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RuntimeShader(BACKDROP_PORTAL_WARP_AGSL) else null

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val o = open.coerceIn(0f, 1f)
                val b = dropBurst.coerceIn(0f, 1f)
                val hasBurst = b > 0.002f && b < 0.998f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                    if ((o > 0.004f || hasBurst) && size.width > 4f && size.height > 4f) {
                        shader.setFloatUniform("iResolution", size.width, size.height)
                        shader.setFloatUniform("iTime", timeProvider())
                        shader.setFloatUniform("uOpen", o)
                        shader.setFloatUniform("uFocusX", focusX.coerceIn(0.12f, 0.88f))
                        shader.setFloatUniform("uPull", pull.coerceIn(0f, 1f))
                        shader.setFloatUniform("uRegionHeightNorm", regionHeightNorm.coerceIn(0.25f, 1f))
                        shader.setFloatUniform("uFeatherBottom", if (featherBottom) 1f else 0f)
                        shader.setFloatUniform("uDropBurst", b)
                        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "composable")
                            .asComposeRenderEffect()
                    } else {
                        renderEffect = null
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val blurR = (o * 8f + pull * 4f).coerceIn(0f, 14f)
                    renderEffect = if (blurR > 0.75f && size.width > 4f && size.height > 4f) {
                        RenderEffect.createBlurEffect(blurR, blurR, Shader.TileMode.CLAMP).asComposeRenderEffect()
                    } else {
                        null
                    }
                } else {
                    renderEffect = null
                }
            }
        }
    }
}

/**
 * Single-pass cosine S-curve Genie funnel warp + integrated optical blur + lip-heat melt + outer halo.
 * Pure Draw/Layer-phase ModifierNodeElement (no deprecated composed modifier, zero double RenderEffect,
 * renderEffect = null when settled/idle so 0 GPU shader work runs at rest).
 */
fun Modifier.portalCardWarp(
    warp: Float,
    anchorX: Float = 0.5f,
    swipeX: Float = 0f,
    blurPx: Float = 0f,
    topWidth: Float = -1f,
    botWidth: Float = -1f,
    padPx: Float = 0f,
    cornerRadiusPx: Float = 0f,
    lipLocalY: Float = -10000f,
    lipScaleY: Float = 1f,
    lipDecayPx: Float = 60f,
    lipHeat: Float = 0f,
    haloBoost: Float = 0f,
    rimPower: Float = 0f,
    throatGlow: Float = 0f,
    timeProvider: () -> Float = { 0f },
): Modifier = this then PortalCardWarpElement(
    warp = warp,
    anchorX = anchorX,
    swipeX = swipeX,
    blurPx = blurPx,
    topWidth = topWidth,
    botWidth = botWidth,
    padPx = padPx,
    cornerRadiusPx = cornerRadiusPx,
    lipLocalY = lipLocalY,
    lipScaleY = lipScaleY,
    lipDecayPx = lipDecayPx,
    lipHeat = lipHeat,
    haloBoost = haloBoost,
    rimPower = rimPower,
    throatGlow = throatGlow,
    timeProvider = timeProvider,
)

private data class PortalCardWarpElement(
    val warp: Float,
    val anchorX: Float,
    val swipeX: Float,
    val blurPx: Float,
    val topWidth: Float,
    val botWidth: Float,
    val padPx: Float,
    val cornerRadiusPx: Float,
    val lipLocalY: Float,
    val lipScaleY: Float,
    val lipDecayPx: Float,
    val lipHeat: Float,
    val haloBoost: Float,
    val rimPower: Float,
    val throatGlow: Float,
    val timeProvider: () -> Float,
) : ModifierNodeElement<PortalCardWarpNode>() {
    override fun create() = PortalCardWarpNode(
        warp = warp,
        anchorX = anchorX,
        swipeX = swipeX,
        blurPx = blurPx,
        topWidth = topWidth,
        botWidth = botWidth,
        padPx = padPx,
        cornerRadiusPx = cornerRadiusPx,
        lipLocalY = lipLocalY,
        lipScaleY = lipScaleY,
        lipDecayPx = lipDecayPx,
        lipHeat = lipHeat,
        haloBoost = haloBoost,
        rimPower = rimPower,
        throatGlow = throatGlow,
        timeProvider = timeProvider,
    )

    override fun update(node: PortalCardWarpNode) {
        node.warp = warp
        node.anchorX = anchorX
        node.swipeX = swipeX
        node.blurPx = blurPx
        node.topWidth = topWidth
        node.botWidth = botWidth
        node.padPx = padPx
        node.cornerRadiusPx = cornerRadiusPx
        node.lipLocalY = lipLocalY
        node.lipScaleY = lipScaleY
        node.lipDecayPx = lipDecayPx
        node.lipHeat = lipHeat
        node.haloBoost = haloBoost
        node.rimPower = rimPower
        node.throatGlow = throatGlow
        node.timeProvider = timeProvider
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "portalCardWarp"
    }
}

private class PortalCardWarpNode(
    warp: Float,
    anchorX: Float,
    swipeX: Float,
    blurPx: Float,
    topWidth: Float,
    botWidth: Float,
    padPx: Float,
    cornerRadiusPx: Float,
    lipLocalY: Float,
    lipScaleY: Float,
    lipDecayPx: Float,
    lipHeat: Float,
    haloBoost: Float,
    rimPower: Float,
    throatGlow: Float,
    timeProvider: () -> Float,
) : Modifier.Node(), LayoutModifierNode {
    var warp by mutableFloatStateOf(warp)
    var anchorX by mutableFloatStateOf(anchorX)
    var swipeX by mutableFloatStateOf(swipeX)
    var blurPx by mutableFloatStateOf(blurPx)
    var topWidth by mutableFloatStateOf(topWidth)
    var botWidth by mutableFloatStateOf(botWidth)
    var padPx by mutableFloatStateOf(padPx)
    var cornerRadiusPx by mutableFloatStateOf(cornerRadiusPx)
    var lipLocalY by mutableFloatStateOf(lipLocalY)
    var lipScaleY by mutableFloatStateOf(lipScaleY)
    var lipDecayPx by mutableFloatStateOf(lipDecayPx)
    var lipHeat by mutableFloatStateOf(lipHeat)
    var haloBoost by mutableFloatStateOf(haloBoost)
    var rimPower by mutableFloatStateOf(rimPower)
    var throatGlow by mutableFloatStateOf(throatGlow)
    var timeProvider by mutableStateOf(timeProvider)
    private val shader: RuntimeShader? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RuntimeShader(CARD_GENIE_WARP_AGSL) else null

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val w = warp.coerceIn(0f, 1f)
                val sw = swipeX.coerceIn(-1f, 1f)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                    if ((w > 0.004f || abs(sw) > 0.004f) && size.width > 4f && size.height > 4f) {
                        shader.setFloatUniform("iResolution", size.width, size.height)
                        shader.setFloatUniform("iTime", timeProvider())
                        shader.setFloatUniform("uWarp", w)
                        shader.setFloatUniform("uAnchorX", anchorX.coerceIn(0.1f, 0.9f))
                        shader.setFloatUniform("uSwipeX", sw)
                        shader.setFloatUniform("uBlurPx", blurPx.coerceAtLeast(0f))
                        shader.setFloatUniform("uTopWidth", topWidth)
                        shader.setFloatUniform("uBotWidth", botWidth)
                        shader.setFloatUniform("uPadPx", padPx.coerceAtLeast(0f))
                        shader.setFloatUniform("uCornerRadiusPx", cornerRadiusPx.coerceAtLeast(0f))
                        shader.setFloatUniform("uLipLocalY", lipLocalY)
                        shader.setFloatUniform("uLipScaleY", lipScaleY.coerceAtLeast(0.1f))
                        shader.setFloatUniform("uLipDecayPx", lipDecayPx.coerceAtLeast(1f))
                        shader.setFloatUniform("uLipHeat", lipHeat.coerceIn(0f, 1f))
                        shader.setFloatUniform("uHaloBoost", haloBoost.coerceIn(0f, 0.75f))
                        shader.setFloatUniform("uRimPower", rimPower.coerceIn(0f, 1f))
                        shader.setFloatUniform("uThroat", throatGlow.coerceIn(0f, 0.45f))
                        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "composable")
                            .asComposeRenderEffect()
                    } else {
                        renderEffect = null
                    }
                } else {
                    // Smooth 60fps graphicsLayer Genie fallback for Android 8..12 (API 26..32)
                    transformOrigin = TransformOrigin(anchorX.coerceIn(0.1f, 0.9f), 0f)
                    scaleX = (1f - w * 0.24f).coerceIn(0.72f, 1f)
                    scaleY = (1f - w * 0.14f).coerceIn(0.82f, 1f)
                    translationX = sw * size.width * 0.16f
                    alpha = (1f - w * 0.18f).coerceIn(0f, 1f)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurPx > 0.75f && size.width > 4f && size.height > 4f) {
                        val br = blurPx.coerceIn(0.75f, 18f)
                        renderEffect = RenderEffect.createBlurEffect(br, br, Shader.TileMode.CLAMP).asComposeRenderEffect()
                    } else {
                        renderEffect = null
                    }
                }
            }
        }
    }
}
