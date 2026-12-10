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
