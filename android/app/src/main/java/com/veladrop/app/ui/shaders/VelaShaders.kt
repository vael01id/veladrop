package com.veladrop.app.ui.shaders

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
 * 60fps zero-alloc Canvas fallback for API 26..32 (Android 8..12) where AGSL RuntimeShader is unavailable.
 * Reproduces DOWNWARD_ARCH_DOME_AGSL's exact parabolic arch curve and luminous pearl/ice-sky/champagne
 * volumetric dome so the Celestial Portal is unmistakably visible on both light and dark wallpapers.
 */
private fun DrawScope.drawCompatPortalDome(
    expn: Float,
    focusX: Float,
    pull: Float,
    ingest: Float,
    time: Float,
    domeClipPath: Path,
) {
    val metrics = computePortalArchMetrics(
        portalHeightPx = size.height,
        expand = expn,
        pull = pull,
        ingest = ingest,
    )
    val openEase = expn * expn * (3f - 2f * expn)
    val ingestActive = if (ingest > 0.002f && ingest < 0.998f) 1f else 0f
    val ingestPulse = sin(ingest * PI.toFloat()) * ingestActive
    val ingestBloom = agslSmoothstep(0f, 0.26f, ingest) * agslSmoothstep(1f, 0.34f, ingest) * ingestActive
    val breathe = 0.94f + 0.06f * sin(time * 1.15f)

    val cx = size.width * (0.5f + (focusX - 0.5f) * 0.18f)
    val hw = max(cx, size.width - cx).coerceAtLeast(1f)
    val spanPx = max(size.width * metrics.spanFraction, 1f)
    val edgeRatio = hw / spanPx
    val yEdge = metrics.archPeakPx + metrics.archCurvePx * edgeRatio * edgeRatio
    val yCtrl = 2f * metrics.archPeakPx - yEdge
    val liftPx = 6f * density
    val bottomY = min(size.height * 0.78f, metrics.archPeakPx + size.height * 0.62f)

    // Clip below the exact parabolic arch so light radiates cleanly out from underneath the top lip
    domeClipPath.reset()
    domeClipPath.moveTo(cx - hw, yEdge - liftPx)
    domeClipPath.quadraticTo(cx, yCtrl - liftPx, cx + hw, yEdge - liftPx)
    domeClipPath.lineTo(cx + hw, bottomY)
    domeClipPath.lineTo(cx - hw, bottomY)
    domeClipPath.close()

    val pearlWhite = Color(0xFFF2FCFF)
    val iceSky = Color(0xFFADD8FF)
    val champagneLilac = Color(0xFFF0DFF5)
    val twilightMist = Color(0xFF5C709E)

    val outerRadius = max(
        size.width * (0.64f + 0.09f * pull + 0.12f * ingestPulse),
        metrics.archPeakPx * 2.45f,
    ).coerceAtLeast(1f)
    val coreRadius = max(
        size.width * (0.38f + 0.08f * pull + 0.13f * ingestPulse),
        metrics.archPeakPx * 1.55f,
    ).coerceAtLeast(1f)
    val shimmerOffsetX = sin(time * 0.55f) * size.width * 0.07f

    clipPath(domeClipPath) {
        // 1. Wide twilight atmospheric mist + ice-sky aura
        val mistCenter = Offset(cx, metrics.archPeakPx + 16f * density)
        drawRect(
            brush = Brush.radialGradient(
                0f to iceSky.copy(alpha = ((0.62f + 0.16f * pull + 0.18f * ingestBloom) * openEase * breathe).coerceIn(0f, 0.90f)),
                0.38f to champagneLilac.copy(alpha = ((0.36f + 0.14f * pull + 0.20f * ingestBloom) * openEase * breathe).coerceIn(0f, 0.72f)),
                0.70f to twilightMist.copy(alpha = ((0.38f + 0.10f * pull) * openEase).coerceIn(0f, 0.56f)),
                1f to Color.Transparent,
                center = mistCenter,
                radius = outerRadius,
            ),
            topLeft = Offset.Zero,
            size = Size(size.width, bottomY),
        )

        // 2. Subtle drifting champagne-lilac aurora breath
        val shimmerCenter = Offset(cx + shimmerOffsetX, metrics.archPeakPx + 22f * density)
        drawCircle(
            brush = Brush.radialGradient(
                0f to champagneLilac.copy(alpha = ((0.24f + 0.30f * ingestBloom + 0.10f * pull) * openEase * breathe).coerceIn(0f, 0.64f)),
                0.62f to iceSky.copy(alpha = ((0.12f + 0.14f * ingestBloom) * openEase).coerceIn(0f, 0.34f)),
                1f to Color.Transparent,
                center = shimmerCenter,
                radius = coreRadius * 1.25f,
            ),
            radius = coreRadius * 1.25f,
            center = shimmerCenter,
        )

        // 3. Luminous pearl-white core surge hugging the arch mouth
        val coreCenter = Offset(cx, metrics.archPeakPx + 6f * density)
        drawCircle(
            brush = Brush.radialGradient(
                0f to pearlWhite.copy(alpha = ((0.88f + 0.08f * pull + 0.10f * ingestBloom).coerceAtMost(0.92f) * openEase * breathe).coerceIn(0f, 0.92f)),
                0.34f to iceSky.copy(alpha = ((0.58f + 0.16f * pull + 0.18f * ingestBloom).coerceAtMost(0.84f) * openEase * breathe).coerceIn(0f, 0.84f)),
                0.72f to champagneLilac.copy(alpha = ((0.22f + 0.18f * ingestBloom) * openEase).coerceIn(0f, 0.48f)),
                1f to Color.Transparent,
                center = coreCenter,
                radius = coreRadius,
            ),
            radius = coreRadius,
            center = coreCenter,
        )
    }
}

/**
 * Layer 3 (IN FRONT of card neck) Canvas fallback for API 26..32:
 * - Sculpted curved overhang eyelid strictly ABOVE archY(x) (never dims the glowing dome below)
 * - Multi-pass luminous crescent rim along the exact quadratic Bezier arch
 * - Concentrated piercing seam bloom at (seamX, archPeakPx) during ingest/pierce
 */
private fun DrawScope.drawCompatPortalLip(
    expn: Float,
    focusX: Float,
    pull: Float,
    ingest: Float,
    pierce: Float,
    seamCx: Float,
    seamWidth: Float,
    canopyPath: Path,
    archPath: Path,
) {
    val metrics = computePortalArchMetrics(
        portalHeightPx = size.height,
        expand = expn,
        pull = pull,
        ingest = ingest,
    )
    val openEase = expn * expn * (3f - 2f * expn)
    val ingestActive = if (ingest > 0.002f && ingest < 0.998f) 1f else 0f
    val ingestPulse = sin(ingest * PI.toFloat()) * ingestActive
    val ingestBloom = agslSmoothstep(0f, 0.26f, ingest) * agslSmoothstep(1f, 0.34f, ingest) * ingestActive

    val cx = size.width * (0.5f + (focusX - 0.5f) * 0.18f)
    val hw = max(cx, size.width - cx).coerceAtLeast(1f)
    val spanPx = max(size.width * metrics.spanFraction, 1f)
    val edgeRatio = hw / spanPx
    val yEdge = metrics.archPeakPx + metrics.archCurvePx * edgeRatio * edgeRatio
    val yCtrl = 2f * metrics.archPeakPx - yEdge

    // 1. Curved smoked obsidian overhang eyelid strictly ABOVE archY(x) so cards dive underneath it
    canopyPath.reset()
    canopyPath.moveTo(cx - hw, 0f)
    canopyPath.lineTo(cx + hw, 0f)
    canopyPath.lineTo(cx + hw, yEdge)
    canopyPath.quadraticTo(cx, yCtrl, cx - hw, yEdge)
    canopyPath.close()

    val canopyAlpha = ((0.76f + 0.12f * pull + 0.06f * ingestPulse) * openEase).coerceIn(0f, 0.88f)
    drawPath(
        path = canopyPath,
        brush = Brush.verticalGradient(
            0f to Color(0xFF0E1320).copy(alpha = canopyAlpha),
            0.62f to Color(0xFF1F2B44).copy(alpha = canopyAlpha * 0.90f),
            1f to Color(0xFF42547A).copy(alpha = canopyAlpha * 0.72f),
            startY = 0f,
            endY = max(metrics.archPeakPx + 14f * density, 24f),
        ),
    )

    // 2. Crisp multi-pass luminous crescent rim along exact quadratic Bezier archY(x)
    archPath.reset()
    archPath.moveTo(cx - hw, yEdge)
    archPath.quadraticTo(cx, yCtrl, cx + hw, yEdge)

    val rimRadius = max(size.width * (0.54f + 0.06f * pull + 0.08f * ingestPulse), 1f)
    val outerBloomAlpha = ((0.56f + 0.20f * pull + 0.24f * ingestPulse) * openEase).coerceIn(0f, 0.92f)
    drawPath(
        path = archPath,
        brush = Brush.radialGradient(
            0f to Color(0xFFADD8FF).copy(alpha = outerBloomAlpha),
            0.52f to Color(0xFFF0DFF5).copy(alpha = outerBloomAlpha * 0.52f),
            1f to Color.Transparent,
            center = Offset(cx, metrics.archPeakPx),
            radius = rimRadius,
        ),
        style = Stroke(
            width = (5.5f + 1.6f * pull + 2.0f * ingestPulse) * density,
            cap = StrokeCap.Round,
        ),
    )

    val filamentAlpha = ((0.88f + 0.12f * pull + 0.12f * ingestPulse) * openEase).coerceIn(0f, 1f)
    drawPath(
        path = archPath,
        brush = Brush.radialGradient(
            0f to Color.White.copy(alpha = filamentAlpha),
            0.46f to Color(0xFFF2FCFF).copy(alpha = filamentAlpha * 0.72f),
            0.88f to Color(0xFFADD8FF).copy(alpha = filamentAlpha * 0.18f),
            1f to Color.Transparent,
            center = Offset(cx, metrics.archPeakPx),
            radius = rimRadius * 0.92f,
        ),
        style = Stroke(
            width = (2.0f + 0.55f * pull + 0.65f * ingestPulse) * density,
            cap = StrokeCap.Round,
        ),
    )

    // 3. Concentrated piercing seam bloom at (seamX, archPeakPx) during ingest / card throat pierce
    val seamEnergy = max(pierce.coerceIn(0f, 1f), ingestBloom * 0.92f)
    if (seamEnergy > 0.01f) {
        val sx = size.width * seamCx.coerceIn(0.12f, 0.88f)
        val seamRx = max(size.width * max(seamWidth, 0.14f) * 0.95f, 36f * density)
        val seamCenter = Offset(sx, metrics.archPeakPx + 2f * density)
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color.White.copy(alpha = (0.94f * seamEnergy * openEase).coerceIn(0f, 0.96f)),
                0.38f to Color(0xFFA8EDFF).copy(alpha = (0.64f * seamEnergy * openEase).coerceIn(0f, 0.78f)),
                0.76f to Color(0xFFF0DFF5).copy(alpha = (0.24f * seamEnergy * openEase).coerceIn(0f, 0.36f)),
                1f to Color.Transparent,
                center = seamCenter,
                radius = seamRx,
            ),
            radius = seamRx,
            center = seamCenter,
        )
    }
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
        val domeClipPath = remember { Path() }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            drawCompatPortalDome(
                expn = expn,
                focusX = focusX.coerceIn(0.12f, 0.88f),
                pull = pull.coerceIn(0f, 1f),
                ingest = ingest.coerceIn(0f, 1f),
                time = timeProvider(),
                domeClipPath = domeClipPath,
            )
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
        val canopyPath = remember { Path() }
        val archPath = remember { Path() }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)
            drawCompatPortalLip(
                expn = expn,
                focusX = fX,
                pull = p,
                ingest = ing,
                pierce = pierce.coerceIn(0f, 1f),
                seamCx = seamCx.coerceIn(0.1f, 0.9f),
                seamWidth = seamWidth.coerceIn(0.018f, 1f),
                canopyPath = canopyPath,
                archPath = archPath,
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
        val domeClipPath = remember { Path() }
        val canopyPath = remember { Path() }
        val archPath = remember { Path() }
        Canvas(modifier = modifier) {
            val expn = expand.coerceIn(0f, 1f)
            if (size.width < 2f || size.height < 2f || expn <= 0.004f) return@Canvas
            val t = timeProvider()
            val fX = focusX.coerceIn(0.12f, 0.88f)
            val p = pull.coerceIn(0f, 1f)
            val ing = ingest.coerceIn(0f, 1f)
            drawCompatPortalDome(
                expn = expn,
                focusX = fX,
                pull = p,
                ingest = ing,
                time = t,
                domeClipPath = domeClipPath,
            )
            drawCompatPortalLip(
                expn = expn,
                focusX = fX,
                pull = p,
                ingest = ing,
                pierce = 0f,
                seamCx = 0.5f,
                seamWidth = 0.16f,
                canopyPath = canopyPath,
                archPath = archPath,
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
                    // Smooth 60fps graphicsLayer elastic funnel fallback for Android 8..12 (API 26..32)
                    transformOrigin = TransformOrigin(anchorX.coerceIn(0.1f, 0.9f), 0f)
                    val targetFunnelX = if (topWidth > 0f && botWidth > 0f) {
                        (topWidth * 0.65f + botWidth * 0.35f).coerceIn(0.20f, 1f)
                    } else {
                        (1f - w * 0.42f).coerceIn(0.45f, 1f)
                    }
                    scaleX = (1f + (targetFunnelX - 1f) * w).coerceIn(0.22f, 1f)
                    scaleY = (1f + w * 0.14f - (w * w) * 0.26f).coerceIn(0.78f, 1.08f)
                    translationX = sw * size.width * 0.16f
                    translationY = -(w * w) * 18f
                    alpha = (1f - (w * w * w) * 0.42f).coerceIn(0f, 1f)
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
