package com.veladrop.app.ui.shaders

import org.intellij.lang.annotations.Language

/**
 * Layer 1 (BEHIND card): Ethereal Volumetric Celestial Light Dome (260dp, early-out uv.y > 0.72, 0 motes loop).
 * Paired with PORTAL_FOREGROUND_LIP_AGSL (Layer 3 IN FRONT of card neck) for true 3D overhang depth.
 */
@Language("AGSL")
internal const val DOWNWARD_ARCH_DOME_AGSL = """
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
internal const val PORTAL_FOREGROUND_LIP_AGSL = """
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
internal const val BACKDROP_PORTAL_WARP_AGSL = """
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
internal const val CARD_GENIE_WARP_AGSL = """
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
internal const val LIQUID_METABALL_MITOSIS_AGSL = """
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
