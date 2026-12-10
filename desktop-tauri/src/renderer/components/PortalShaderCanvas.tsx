import { useEffect, useRef, useState, type MutableRefObject } from 'react';

export interface LiveDragCardState {
  id: number;
  active: boolean;
  canvas: HTMLCanvasElement | null;
  widthPx: number;
  heightPx: number;
  borderRadiusPx: number;
  targetX: number;
  targetY: number;
  version: number;
  renderedX: number;
  renderedY: number;
  renderedP: number;
}

export interface GenieCardPayload {
  id: number;
  canvas: HTMLCanvasElement;
  direction?: 'out' | 'in'; // default 'out'
  kind?: 'drop' | 'island'; // 'drop' = file drop with anticipation; 'island' = v10 capsule Genie in/out
  startX: number; // card center X in CSS px
  startY: number; // card center Y in CSS px (settled top + height/2)
  widthPx: number; // settled visual width in CSS px
  heightPx: number; // settled visual height in CSS px
  borderRadiusPx?: number; // exact SDF corner radius in CSS px
  durationMs?: number; // 560 for island 'out', 480 for island 'in', 520 for file drop
  initialP?: number; // seamless handoff starting progress (0..0.85) from live hover warp
  onComplete?: () => void;
}

export interface PortalShaderCanvasProps {
  mode: 'idle' | 'portal' | 'capsule';
  pointerX: number; // 0..1 normalized horizontal anchor
  pull?: number; // 0..1 suction pull as file approaches/enters the Celestial Portal
  ingestPulse: number; // increment to trigger luxury dome bloom + silk rim sweep + vortex
  genieCard?: GenieCardPayload | null; // active WebGL2 textured Genie ingestion card
  liveDragRef?: MutableRefObject<LiveDragCardState | null>; // zero-rerender 60fps live hover drag card
  liveDragWake?: number; // increment on drag enter/leave/thumb upgrade to wake rAF loop
  className?: string;
}

const VERT_SHADER = `#version 300 es
in vec2 a_pos;
out vec2 v_uv;
void main() {
  v_uv = a_pos * 0.5 + 0.5;
  gl_Position = vec4(a_pos, 0.0, 1.0);
}
`;

// HarmonyOS NEXT Luxury Celestial Portal Dome + WebGL2 Cosine S-Curve Genie Pass (v11):
// 1) Snug top-edge sculpted 3D concave twilight horizon arch with early-out bounding box (uv.y <= 0.72)
// 2) Compact luminous ice-pearl volumetric dome with warm champagne-lilac iridescence surge on pull/ingest
// 3) Unified WebGL2 textured Genie funnel pass with true cosine S-curve bottleneck & per-pixel archY lip dissolve
// 4) Razor-thin 1-2px silk specular rim glint sweeping smoothly along the arch lip during u_ingest
// 5) 26 crisp micro-stardust pinpoints drawn in a dedicated 2nd gl.POINTS pass (0 fragment loop!)
const FRAG_SHADER = `#version 300 es
precision highp float;

in vec2 v_uv;
out vec4 fragColor;

uniform float u_time;
uniform vec2 u_resolution;
uniform float u_intensity;
uniform float u_ingest;
uniform float u_mode; // 1.0 = send portal, 2.0 = receiver portal
uniform float u_pointerX;
uniform float u_pull;

uniform sampler2D u_cardTex;
uniform float u_cardActive;
uniform float u_cardP;
uniform vec2 u_cardOrigin;
uniform vec2 u_cardSize;
uniform float u_cardDir; // 0.0 = drop out, 1.0 = island out (coupled swallow), 2.0 = island in (unfurl), 3.0 = live hover magnetic tension warp
uniform float u_cardAspect; // widthPx / heightPx
uniform float u_cardRadius; // borderRadiusPx / heightPx

float expEase(float t, float k) {
  float tc = clamp(t, 0.0, 1.0);
  return (exp(k * tc) - 1.0) / (exp(k) - 1.0);
}

float sdRoundBox(vec2 p, vec2 b, float r) {
  vec2 q = abs(p) - b + vec2(r);
  return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

void main() {
  float open = clamp(u_intensity, 0.0, 1.0);
  float ingest = clamp(u_ingest, 0.0, 1.0);
  if (open < 0.002 && ingest < 0.002 && u_cardActive < 0.5) {
    fragColor = vec4(0.0);
    return;
  }

  // uv.y = 0 at top monitor edge, uv.y = 1 at bottom of overlay (520px)
  vec2 uv = vec2(v_uv.x, 1.0 - v_uv.y);
  float aspect = u_resolution.x / max(1.0, u_resolution.y);
  float pull = clamp(u_pull, 0.0, 1.0);
  float isRecv = clamp(u_mode - 1.0, 0.0, 1.0);
  float focusX = mix(mix(0.5, u_pointerX, 0.22), 0.5, isRecv);
  float dx = (uv.x - focusX) * aspect;

  // Fast-attack / silky-exhale ingestion envelope (~760ms, zero hard rings)
  float ingestProg = 1.0 - ingest;
  float ingestActive = step(0.002, ingest) * step(ingest, 0.998);
  float ingestAttack = smoothstep(0.0, 0.085, ingestProg);
  float ingestExhale = pow(max(0.0, 1.0 - ingestProg), 1.42);
  float ingestEnv = ingestAttack * ingestExhale * ingestActive;
  float ingestBloom = pow(ingestEnv, 0.80);

  float portalSpan = mix(0.64, 0.56, isRecv) * (1.0 + 0.06 * pull + 0.09 * ingestBloom);
  bool inDomeBounds = (open > 0.002 || ingest > 0.002)
                    && uv.y <= 0.72
                    && abs(dx) <= portalSpan * 2.25;

  // Early-out outside dome bounding box when no Genie card is animating (~60% fewer shaded pixels)
  if (!inDomeBounds && u_cardActive < 0.5) {
    fragColor = vec4(0.0);
    return;
  }

  float openEase = smoothstep(0.0, 1.0, open);
  float archPeakY = mix(-0.05, mix(0.056, 0.048, isRecv), openEase)
                  + pull * 0.012
                  + ingestBloom * 0.012;
  float archCurve = mix(0.115, 0.128, isRecv);
  float xn = dx / max(portalSpan, 0.01);
  float archY = archPeakY + archCurve * xn * xn;
  float dLip = uv.y - archY;

  vec3 canopyCol = vec3(0.0);
  float canopyAlpha = 0.0;
  vec3 creaseCol = vec3(0.14, 0.21, 0.36);
  float creaseAlpha = 0.0;
  vec3 domeRgb = vec3(0.0);
  float domeAlpha = 0.0;
  vec3 rimSweepRgb = vec3(0.0);
  float rimSweepA = 0.0;
  float bottomFade = 0.0;

  if (inDomeBounds) {
    float breathe = 0.95 + 0.05 * sin(u_time * 1.15);
    float horizEnvelope = exp(-xn * xn * 1.18) * smoothstep(0.36, 0.09, uv.y);
    float topEnvelope = smoothstep(0.0, 0.012, uv.y);
    bottomFade = smoothstep(0.86, 0.34, uv.y);

    // 1. Sleek thin upper concave twilight canopy ABOVE arch lip
    float aboveMask = smoothstep(0.015, -0.018, dLip) * exp(-max(0.0, -dLip) * 6.2);
    float canopyDepth = clamp(uv.y / max(archY + 0.015, 0.05), 0.0, 1.0);
    vec3 canopyTopCol = vec3(0.20, 0.27, 0.44);
    vec3 canopyMidCol = vec3(0.42, 0.53, 0.74);
    vec3 canopyRimCol = vec3(0.68, 0.79, 0.94);
    canopyCol = mix(canopyTopCol, canopyMidCol, smoothstep(0.0, 0.72, canopyDepth));
    canopyCol = mix(canopyCol, canopyRimCol, smoothstep(0.62, 1.0, canopyDepth) * 0.58);
    canopyAlpha = aboveMask * (0.72 + 0.12 * pull) * horizEnvelope * openEase;

    // Subtle recessed 3D shadow crease tucked right under the curved overhang lip
    float creaseBand = exp(-pow((dLip + 0.005) / 0.016, 2.0)) * exp(-xn * xn * 2.1) * smoothstep(0.34, 0.09, uv.y);
    creaseAlpha = creaseBand * 0.34 * openEase;

    // Delicate silk edge highlight along the concave lip
    float lipRim = exp(-pow((dLip - 0.004) / 0.011, 2.0)) * exp(-xn * xn * 2.15) * topEnvelope;

    // 2. Volumetric dome breath & aperture bloom (Ice-Pearl + Champagne-Lilac)
    float belowMask = smoothstep(-0.018, 0.036, dLip);
    float yBelow = max(0.0, dLip);

    float domeRx = portalSpan * (0.82 + 0.11 * pull + 0.16 * ingestBloom);
    float domeRy = mix(0.245, 0.205, isRecv) * (0.94 + 0.14 * pull + 0.26 * ingestBloom);
    float domeR = length(vec2(dx / max(domeRx, 0.01), yBelow / max(domeRy, 0.01)));

    float coreGlow = exp(-domeR * domeR * 3.05) * belowMask;
    float midAura = exp(-domeR * domeR * 1.24) * belowMask;
    float outerMist = exp(-domeR * domeR * 0.64) * smoothstep(-0.06, 0.12, dLip);

    float iridCore = exp(-domeR * domeR * 1.95) * belowMask * (0.38 + 0.42 * pull + 0.72 * ingestBloom);
    float iridShift = 0.5 + 0.5 * sin(dx * 2.4 - u_time * 0.85 + ingestProg * 3.2);
    float apertureBloom = exp(-pow(dx / (portalSpan * 0.36), 2.0))
                        * exp(-pow(yBelow / 0.082, 2.0))
                        * belowMask
                        * (0.24 * pull + 0.78 * ingestBloom);

    vec3 pearlWhite = vec3(0.95, 0.99, 1.0);
    vec3 iceCyan = vec3(0.56, 0.88, 1.0);
    vec3 iceSky = vec3(0.60, 0.83, 1.0);
    vec3 champagnePearl = vec3(0.97, 0.88, 0.86);
    vec3 softLilac = vec3(0.84, 0.80, 0.98);
    vec3 twilightMist = vec3(0.28, 0.39, 0.62);
    vec3 iridCol = mix(champagnePearl, softLilac, iridShift);
    vec3 bloomCol = mix(iceCyan, pearlWhite, 0.48);

    domeRgb = twilightMist * (outerMist * 0.50)
            + iceSky * (midAura * 0.56)
            + iridCol * (iridCore * 0.38)
            + pearlWhite * (coreGlow * 0.76 + lipRim * 0.54)
            + bloomCol * (apertureBloom * 0.94);
    domeRgb *= breathe * (0.94 + 0.20 * pull + 0.28 * ingestBloom);

    domeAlpha = clamp(
      (coreGlow * 0.74 + midAura * 0.46 + outerMist * 0.34 + lipRim * 0.42 + apertureBloom * 0.58) *
        (0.88 + 0.16 * pull + 0.18 * ingestBloom),
      0.0,
      0.92
    ) * openEase * bottomFade;

    // 3. Razor-thin silk specular rim sweep (1-2px glint sweeping archY lip)
    float sweepX = pow(clamp(ingestProg, 0.0, 1.0), 0.70) * 1.48;
    float razorLip = exp(-pow((dLip - 0.002) / 0.0040, 2.0)) * topEnvelope;
    float sweepPacket = exp(-pow((abs(xn) - sweepX) / 0.17, 2.0)) * exp(-xn * xn * 1.05);
    float centerSpark = exp(-xn * xn * 12.0) * pow(max(0.0, 1.0 - ingestProg * 2.2), 1.45);
    float rimSweep = razorLip * (sweepPacket * 1.42 + centerSpark * 1.08) * ingestEnv;
    rimSweepRgb = mix(vec3(0.64, 0.93, 1.0), vec3(1.0, 1.0, 1.0), 0.64) * rimSweep;
    rimSweepA = clamp(rimSweep * 0.96, 0.0, 0.97);
  }

  // =========================================================================
  // 4. TRUE WEBGL2 COSINE S-CURVE GENIE FUNNEL CARD PASS (PER-PIXEL archY CLIP)
  // =========================================================================
  vec3 cardRgb = vec3(0.0);
  float cardA = 0.0;
  vec3 seamBloomRgb = vec3(0.0);
  float seamBloomA = 0.0;

  if (u_cardActive > 0.5) {
    float p = clamp(u_cardP, 0.0, 1.0);
    float mouthX = 0.5;
    bool skipCard = false;

    float vac = 0.0;
    float aEase = 0.0;
    float yTop = 0.0;
    float yBot = 0.0;
    float topWidth = 1.0;
    float botWidth = 1.0;
    float xTop = u_cardOrigin.x;
    float xBot = u_cardOrigin.x;
    float tiltShift = 0.0;
    float endFade = 1.0;
    float haloBoost = 0.0;
    float rimPower = 0.0;
    float lipHeatStrength = 0.0;
    float throatStrength = 0.0;

    if (u_cardDir < 0.5) {
      // Mode 0: v7 File-drop 3-phase Genie ingestion (0-70ms anticipation, 70-520ms vacuum)
      float a = clamp(p / 0.1346, 0.0, 1.0);
      aEase = sin(a * 1.5707963);
      vac = clamp((p - 0.1346) / 0.8654, 0.0, 1.0);

      float liftScale = 1.0 + 0.048 * aEase * (1.0 - smoothstep(0.0, 0.22, vac));
      float liftY = -0.022 * aEase;
      float yStartTop = (u_cardOrigin.y + liftY) - 0.5 * u_cardSize.y * liftScale;
      float yStartBot = (u_cardOrigin.y + liftY) + 0.5 * u_cardSize.y * liftScale;

      float eTop = expEase(vac / 0.48, 2.6);
      yTop = mix(yStartTop, archPeakY, eTop) - max(0.0, vac - 0.48) * 0.56;
      float eBot = expEase((vac - 0.05) / 0.95, 2.8);
      yBot = mix(yStartBot, archPeakY - 0.035, eBot);

      float dirToMouth = clamp((mouthX - u_cardOrigin.x) * aspect, -1.0, 1.0);
      tiltShift = dirToMouth * 0.018 * aEase * (1.0 - smoothstep(0.0, 0.35, vac));

      topWidth = mix(liftScale, 0.08, pow(smoothstep(0.0, 0.58, vac), 0.85));
      botWidth = mix(liftScale, 0.18, pow(smoothstep(0.28, 1.0, vac), 1.35));

      float xTopProg = smoothstep(0.0, 0.52, vac);
      float arcBulge = sin(xTopProg * 3.14159265) * (u_cardOrigin.x - mouthX) * 0.14;
      xTop = mix(u_cardOrigin.x, mouthX, xTopProg) + arcBulge;
      xBot = mix(u_cardOrigin.x, mouthX, pow(smoothstep(0.12, 1.0, vac), 1.35));

      endFade = 1.0 - smoothstep(0.90, 1.0, vac);
      haloBoost = 0.28 + 0.35 * aEase + 0.35 * smoothstep(0.2, 0.7, vac);
      rimPower = 0.68 * aEase + 0.55 * smoothstep(0.0, 0.5, vac);
      lipHeatStrength = smoothstep(0.15, 0.45, vac);
      throatStrength = smoothstep(0.15, 0.65, vac) * 0.36;
    } else if (u_cardDir < 1.5) {
      // Mode 1: v10 Island Card OUT (560ms coupled swallow; 0-50% full-visibility S-curve funnel into archY)
      if (p >= 0.52) {
        skipCard = true;
      } else {
        vac = clamp(p / 0.50, 0.0, 1.0);
        float yStartTop = u_cardOrigin.y - 0.5 * u_cardSize.y;
        float yStartBot = u_cardOrigin.y + 0.5 * u_cardSize.y;

        float eTop = expEase(vac / 0.46, 2.3);
        yTop = mix(yStartTop, archPeakY, eTop) - max(0.0, vac - 0.46) * 0.34;
        float eBot = expEase((vac - 0.16) / 0.84, 2.85);
        yBot = mix(yStartBot, archPeakY - 0.032, eBot);

        topWidth = mix(1.0, 0.08, pow(smoothstep(0.0, 0.52, vac), 0.85));
        botWidth = mix(1.0, 0.16, pow(smoothstep(0.28, 1.0, vac), 1.35));

        xTop = mix(u_cardOrigin.x, mouthX, smoothstep(0.0, 0.45, vac));
        xBot = mix(u_cardOrigin.x, mouthX, pow(smoothstep(0.14, 1.0, vac), 1.30));

        // ZERO mid-air ghost fade: full visibility until physically dissolved across concave archY(x)!
        endFade = 1.0;
        haloBoost = smoothstep(0.05, 0.45, vac) * 0.52;
        rimPower = smoothstep(0.0, 0.32, vac) * 0.68;
        lipHeatStrength = smoothstep(0.10, 0.42, vac);
        throatStrength = smoothstep(0.08, 0.58, vac) * 0.32;
      }
    } else if (u_cardDir < 2.5) {
      // Mode 2: v10 Island Card IN (480ms reversed S-curve unfurl out of concave archY(x) lip)
      float u = 1.0 - pow(1.0 - p, 1.90);
      vac = clamp(1.0 - u, 0.0, 1.0);
      float settleOver = sin(clamp((p - 0.74) / 0.26, 0.0, 1.0) * 3.14159265) * 0.015;

      float yStartTop = u_cardOrigin.y - 0.5 * u_cardSize.y;
      float yStartBot = u_cardOrigin.y + 0.5 * u_cardSize.y;

      float topVac = smoothstep(0.0, 0.64, vac);
      float botVac = smoothstep(0.18, 1.0, vac);
      yTop = mix(yStartTop, archPeakY - 0.056, pow(topVac, 0.80)) + settleOver * 0.008;
      yBot = mix(yStartBot, archPeakY - 0.014, pow(botVac, 1.35)) + settleOver * 0.016;

      topWidth = mix(1.0 + settleOver, 0.08, pow(smoothstep(0.0, 0.62, vac), 0.78));
      botWidth = mix(1.0 + settleOver, 0.18, pow(smoothstep(0.32, 1.0, vac), 1.35));

      xTop = mix(u_cardOrigin.x, mouthX, smoothstep(0.0, 0.55, vac));
      xBot = mix(u_cardOrigin.x, mouthX, smoothstep(0.15, 1.0, vac));

      endFade = 1.0;
      haloBoost = smoothstep(0.04, 0.48, vac) * 0.56;
      rimPower = smoothstep(0.0, 0.36, vac) * 0.72;
      lipHeatStrength = smoothstep(0.06, 0.44, vac);
      throatStrength = smoothstep(0.05, 0.52, vac) * 0.30;
    } else {
      // Mode 3: 1:1 Android QuickDragBeamLayer live hover magnetic tension warp (zero dead zone!)
      float w = clamp(p, 0.0, 1.0);
      float yStartTop = u_cardOrigin.y - 0.5 * u_cardSize.y;
      float yStartBot = u_cardOrigin.y + 0.5 * u_cardSize.y;

      // Vertical magnetic stretch pulling leading top edge toward archPeakY while base tracks cursor
      yTop = mix(yStartTop, archPeakY, w * 0.44);
      yBot = yStartBot - w * 0.012;

      // Unmistakable Cosine S-Curve teardrop bottleneck pinch
      topWidth = mix(1.0, 0.40, w);
      botWidth = mix(1.0, 0.88, w * w);

      // Curved magnetic spine leaning toward portal center mouth
      float dirToMouth = clamp((mouthX - u_cardOrigin.x) * aspect, -1.0, 1.0);
      tiltShift = dirToMouth * 0.022 * w;
      xTop = mix(u_cardOrigin.x, mouthX, w * 0.62);
      xBot = mix(u_cardOrigin.x, mouthX, w * 0.14);

      endFade = 1.0;
      haloBoost = 0.24 + 0.54 * w;
      rimPower = 0.34 + 0.74 * w;
      lipHeatStrength = smoothstep(0.12, 0.68, w);
      throatStrength = smoothstep(0.22, 0.78, w) * 0.28;
    }

    if (!skipCard) {
      float spanY = max(0.004, yBot - yTop);
      float tv = (uv.y - yTop) / spanY;

      if (tv >= -0.08 && tv <= 1.08) {
        float tvClamped = clamp(tv, 0.0, 1.0);
        float sCurve = 0.5 - 0.5 * cos(3.14159265 * tvClamped);
        float localWidth = max(0.001, u_cardSize.x * mix(topWidth, botWidth, sCurve));
        float cx = mix(xTop, xBot, sCurve) + (0.5 - tvClamped) * tiltShift;
        float tu = 0.5 + (uv.x - cx) / localWidth;

        if (tu >= -0.18 && tu <= 1.18) {
          // Per-pixel concave arch lip clip: cleanly dissolves pixels above archY(uv.x)
          float lipClip = smoothstep(-0.004, 0.018, dLip);

          float cardAspect = max(0.25, u_cardAspect);
          float cardRadius = clamp(u_cardRadius, 0.04, 0.5);
          vec2 cardLocal = vec2((tu - 0.5) * cardAspect, tv - 0.5);
          float sdf = sdRoundBox(cardLocal, vec2(0.5 * cardAspect, 0.5), cardRadius);
          float aaX = (1.35 / max(1.0, u_resolution.x)) * cardAspect / max(0.001, localWidth);
          float aaY = (1.35 / max(1.0, u_resolution.y)) / spanY;
          float aa = max(0.006, max(aaX, aaY));
          float shapeMask = 1.0 - smoothstep(-aa, aa, sdf);

          float outerHalo = exp(-max(0.0, sdf) * 14.0) * haloBoost;

          vec4 texCol = texture(u_cardTex, clamp(vec2(tu, tv), 0.002, 0.998));

          // Crisp luminous rim highlight along card perimeter
          float rimBand = exp(-pow((sdf + 0.016) / 0.020, 2.0)) * shapeMask;

          // Luminous pearl-cyan light absorption heat right along the arch lip seam
          float lipHeat = exp(-max(0.0, dLip) / 0.055) * lipHeatStrength;
          float throatGlow = (1.0 - sCurve) * throatStrength;
          vec3 litCard = mix(texCol.rgb, vec3(0.86, 0.97, 1.0), clamp(throatGlow + lipHeat * 0.72, 0.0, 0.88));
          litCard += vec3(0.84, 0.95, 1.0) * rimBand * rimPower * 0.78;

          float bodyA = texCol.a * shapeMask * lipClip * endFade;
          float haloA = outerHalo * (1.0 - shapeMask * 0.85) * lipClip * endFade * 0.48;
          vec3 haloCol = mix(vec3(0.68, 0.88, 1.0), vec3(0.95, 0.99, 1.0), 0.55);

          cardRgb = litCard * bodyA + haloCol * haloA;
          cardA = clamp(bodyA + haloA * (1.0 - bodyA), 0.0, 1.0);
        }
      }

      // Pearl-cyan optical absorption/birth seam right where the warped card neck crosses archY(x)
      float pierceActive = smoothstep(archPeakY + 0.058, archPeakY - 0.005, yTop)
                         * smoothstep(archPeakY - 0.032, archPeakY + 0.030, yBot);
      if (pierceActive > 0.002) {
        float tvLip = clamp((archY - yTop) / spanY, 0.0, 1.0);
        float sLip = 0.5 - 0.5 * cos(3.14159265 * tvLip);
        float lipW = max(0.012, u_cardSize.x * mix(topWidth, botWidth, sLip));
        float lipCx = mix(xTop, xBot, sLip);
        float seamX = exp(-pow((uv.x - lipCx) / max(0.018, lipW * 0.78), 2.0));
        float seamY = exp(-pow((dLip - 0.004) / 0.018, 2.0));
        float seamFlare = seamX * seamY * pierceActive;
        seamBloomRgb = mix(vec3(0.66, 0.93, 1.0), vec3(1.0, 1.0, 1.0), 0.62) * seamFlare * 1.18;
        seamBloomA = clamp(seamFlare * 0.90, 0.0, 0.94);
      }
    }
  }

  // =========================================================================
  // 6. PREMULTIPLIED COMPOSITE: Motes > Rim Sweep > Seam > Canopy > Genie Card > Dome
  // =========================================================================
  float outA = domeAlpha;
  vec3 outRgb = domeRgb * domeAlpha;

  // Textured S-curve Genie card flying over dome & dissolving into concave lip
  if (cardA > 0.001) {
    outRgb = cardRgb + outRgb * (1.0 - cardA);
    outA = clamp(cardA + outA * (1.0 - cardA), 0.0, 0.98);
  }

  // Sculpted 3D concave overhang canopy + recessed crease over dome lip & vanishing card neck
  float topLipA = clamp(canopyAlpha + creaseAlpha * (1.0 - canopyAlpha), 0.0, 0.86) * bottomFade;
  vec3 topLipRgb = canopyCol * canopyAlpha + creaseCol * creaseAlpha * (1.0 - canopyAlpha);
  outRgb = topLipRgb + outRgb * (1.0 - topLipA);
  outA = clamp(topLipA + outA * (1.0 - topLipA), 0.0, 0.94);

  // Luminous pearl-cyan lip absorption bloom right on the piercing seam
  if (seamBloomA > 0.001) {
    outRgb = seamBloomRgb + outRgb * (1.0 - seamBloomA * 0.30);
    outA = clamp(seamBloomA + outA * (1.0 - seamBloomA), 0.0, 0.96);
  }

  // Razor-thin silk specular rim sweep skimming right along the arch lip
  outRgb = rimSweepRgb + outRgb * (1.0 - rimSweepA * 0.35);
  outA = clamp(rimSweepA + outA * (1.0 - rimSweepA), 0.0, 0.96);

  fragColor = vec4(outRgb, outA);
}
`;

// Dedicated lightweight 2nd WebGL2 gl.POINTS pass for 26 micro-stardust motes (>50x less GPU work!)
const MOTE_VERT_SHADER = `#version 300 es
precision highp float;

in float a_idx;

uniform float u_time;
uniform vec2 u_resolution;
uniform float u_intensity;
uniform float u_ingest;
uniform float u_mode;
uniform float u_pointerX;
uniform float u_pull;

out float v_strength;
out float v_radiusRatio;

float hash11(float p) {
  p = fract(p * 0.1031);
  p *= p + 33.33;
  p *= p + p;
  return fract(p);
}

void main() {
  float open = clamp(u_intensity, 0.0, 1.0);
  if (open < 0.002) {
    gl_Position = vec4(2.0, 2.0, 0.0, 1.0);
    gl_PointSize = 0.0;
    v_strength = 0.0;
    v_radiusRatio = 0.25;
    return;
  }

  float aspect = u_resolution.x / max(1.0, u_resolution.y);
  float pull = clamp(u_pull, 0.0, 1.0);
  float ingest = clamp(u_ingest, 0.0, 1.0);
  float isRecv = clamp(u_mode - 1.0, 0.0, 1.0);
  float focusX = mix(mix(0.5, u_pointerX, 0.22), 0.5, isRecv);

  float ingestProg = 1.0 - ingest;
  float ingestActive = step(0.002, ingest) * step(ingest, 0.998);
  float ingestAttack = smoothstep(0.0, 0.085, ingestProg);
  float ingestExhale = pow(max(0.0, 1.0 - ingestProg), 1.42);
  float ingestEnv = ingestAttack * ingestExhale * ingestActive;
  float ingestBloom = pow(ingestEnv, 0.80);

  float portalSpan = mix(0.64, 0.56, isRecv) * (1.0 + 0.06 * pull + 0.09 * ingestBloom);
  float openEase = smoothstep(0.0, 1.0, open);
  float archPeakY = mix(-0.05, mix(0.056, 0.048, isRecv), openEase)
                  + pull * 0.012
                  + ingestBloom * 0.012;
  float archCurve = mix(0.115, 0.128, isRecv);

  float vortexBoost = pull * 0.65 + ingestBloom * 1.15;
  float moteSpeed = 0.18 + 0.30 * pull + 0.46 * ingestBloom;

  float fi = a_idx;
  float s1 = hash11(fi * 17.31 + 3.7);
  float s2 = hash11(fi * 43.17 + 9.1);
  float s3 = hash11(fi * 91.73 + 1.3);

  float life = fract(s2 + u_time * moteSpeed * (0.52 + 0.68 * s3));
  float curvedLife = pow(life, mix(1.0, 0.78, clamp(vortexBoost, 0.0, 1.0)));

  float my = mix(0.46, archPeakY + 0.012, curvedLife);
  float startSpread = portalSpan * 0.96;
  float endSpread = portalSpan * mix(0.24, 0.07, clamp(vortexBoost, 0.0, 1.0));
  float baseX = (s1 * 2.0 - 1.0) * mix(startSpread, endSpread, pow(curvedLife, 0.85));
  float swirl = sin(curvedLife * 4.4 + fi * 1.7 + u_time * (1.2 + s3)) * 0.032 * (1.0 - curvedLife) * (0.45 + vortexBoost);
  float mx = baseX + swirl;

  float xn = mx / max(portalSpan, 0.01);
  float moteArchY = archPeakY + archCurve * xn * xn;
  float bottomFade = smoothstep(0.86, 0.34, my);

  float lifeEnv = smoothstep(0.0, 0.14, life) * smoothstep(1.0, 0.78, life);
  float mouthBloom = 1.0 + smoothstep(0.62, 0.94, life) * (0.45 + 0.75 * ingestBloom);
  float twinkle = 0.55 + 0.45 * sin(u_time * (3.6 + s1 * 4.2) + fi * 5.7);
  float str = lifeEnv * twinkle * mouthBloom
            * (0.88 + 0.42 * pull + 0.55 * ingestBloom)
            * openEase * bottomFade
            * step(moteArchY - 0.005, my);

  if (str < 0.004) {
    gl_Position = vec4(2.0, 2.0, 0.0, 1.0);
    gl_PointSize = 0.0;
    v_strength = 0.0;
    v_radiusRatio = 0.25;
    return;
  }

  float uvX = focusX + mx / max(0.01, aspect);
  vec2 ndc = vec2(uvX * 2.0 - 1.0, (1.0 - my) * 2.0 - 1.0);
  gl_Position = vec4(ndc, 0.0, 1.0);

  float moteSize = mix(0.0016, 0.0034, s3);
  float radiusPx = moteSize * u_resolution.y;
  float pointSz = clamp(radiusPx * 8.0, 5.0, 28.0);
  gl_PointSize = pointSz;
  v_strength = str;
  v_radiusRatio = radiusPx / max(1.0, pointSz * 0.5);
}
`;

const MOTE_FRAG_SHADER = `#version 300 es
precision highp float;

in float v_strength;
in float v_radiusRatio;
out vec4 fragColor;

void main() {
  vec2 p = gl_PointCoord * 2.0 - 1.0;
  float dist = length(p);
  if (dist > 1.0) discard;
  float r = dist / max(0.05, v_radiusRatio);
  float coreDot = exp(-r * r);
  float tightGlint = exp(-pow(r / 2.15, 2.0)) * 0.22;
  float moteStr = clamp((coreDot + tightGlint) * v_strength, 0.0, 1.35);
  vec3 moteRgb = mix(vec3(0.90, 0.96, 1.0), vec3(1.0, 0.97, 0.99), 0.32) * moteStr;
  float moteA = clamp(moteStr * 0.92, 0.0, 0.96);
  fragColor = vec4(moteRgb, moteA);
}
`;

function compileShader(gl: WebGL2RenderingContext, type: number, src: string): WebGLShader | null {
  const shader = gl.createShader(type);
  if (!shader) return null;
  gl.shaderSource(shader, src);
  gl.compileShader(shader);
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    console.error('[PortalShaderCanvas] Shader compile error:', gl.getShaderInfoLog(shader));
    gl.deleteShader(shader);
    return null;
  }
  return shader;
}

export function PortalShaderCanvas({
  mode,
  pointerX,
  pull = 0,
  ingestPulse,
  genieCard = null,
  liveDragRef,
  liveDragWake = 0,
  className,
}: PortalShaderCanvasProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const [fallbackCss, setFallbackCss] = useState(false);

  const liveDragPropRef = useRef<MutableRefObject<LiveDragCardState | null> | undefined>(liveDragRef);
  liveDragPropRef.current = liveDragRef;

  const targetRef = useRef({
    intensity: 0,
    modeNum: 1,
    pointerX: 0.5,
    pull: 0,
    ingest: 0,
  });

  const wakeRef = useRef<(() => void) | null>(null);
  const pendingCardRef = useRef<GenieCardPayload | null>(null);
  const uploadCardRef = useRef<((payload: GenieCardPayload | null) => void) | null>(null);

  useEffect(() => {
    targetRef.current.intensity = mode === 'idle' ? 0 : 1;
    targetRef.current.modeNum = mode === 'capsule' ? 2 : 1;
    targetRef.current.pointerX = pointerX;
    targetRef.current.pull = pull;
    wakeRef.current?.();
  }, [mode, pointerX, pull]);

  useEffect(() => {
    if (liveDragWake > 0) {
      wakeRef.current?.();
    }
  }, [liveDragWake]);

  useEffect(() => {
    if (ingestPulse > 0) {
      targetRef.current.ingest = 1.0;
      wakeRef.current?.();
    }
  }, [ingestPulse]);

  useEffect(() => {
    pendingCardRef.current = genieCard;
    uploadCardRef.current?.(genieCard);
  }, [genieCard]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;

    const gl = canvas.getContext('webgl2', {
      alpha: true,
      premultipliedAlpha: true,
      antialias: true,
      depth: false,
      stencil: false,
      powerPreference: 'high-performance',
    });

    if (!gl) {
      setFallbackCss(true);
      return;
    }

    const vert = compileShader(gl, gl.VERTEX_SHADER, VERT_SHADER);
    const frag = compileShader(gl, gl.FRAGMENT_SHADER, FRAG_SHADER);
    if (!vert || !frag) {
      setFallbackCss(true);
      return;
    }

    const prog = gl.createProgram();
    if (!prog) {
      setFallbackCss(true);
      return;
    }
    gl.attachShader(prog, vert);
    gl.attachShader(prog, frag);
    gl.linkProgram(prog);
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
      console.error('[PortalShaderCanvas] Program link error:', gl.getProgramInfoLog(prog));
      setFallbackCss(true);
      return;
    }

    const quad = new Float32Array([-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1]);
    const vbo = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
    gl.bufferData(gl.ARRAY_BUFFER, quad, gl.STATIC_DRAW);

    // Lightweight 2nd WebGL2 program for 26 stardust gl.POINTS
    const moteVert = compileShader(gl, gl.VERTEX_SHADER, MOTE_VERT_SHADER);
    const moteFrag = compileShader(gl, gl.FRAGMENT_SHADER, MOTE_FRAG_SHADER);
    let moteProg: WebGLProgram | null = null;
    if (moteVert && moteFrag) {
      moteProg = gl.createProgram();
      if (moteProg) {
        gl.attachShader(moteProg, moteVert);
        gl.attachShader(moteProg, moteFrag);
        gl.linkProgram(moteProg);
        if (!gl.getProgramParameter(moteProg, gl.LINK_STATUS)) {
          console.error('[PortalShaderCanvas] Mote program link error:', gl.getProgramInfoLog(moteProg));
          gl.deleteProgram(moteProg);
          moteProg = null;
        }
      }
    }
    const moteIndices = new Float32Array(26);
    for (let i = 0; i < 26; i++) moteIndices[i] = i;
    const moteVbo = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, moteVbo);
    gl.bufferData(gl.ARRAY_BUFFER, moteIndices, gl.STATIC_DRAW);

    const mIdx = moteProg ? gl.getAttribLocation(moteProg, 'a_idx') : -1;
    const mTime = moteProg ? gl.getUniformLocation(moteProg, 'u_time') : null;
    const mResolution = moteProg ? gl.getUniformLocation(moteProg, 'u_resolution') : null;
    const mIntensity = moteProg ? gl.getUniformLocation(moteProg, 'u_intensity') : null;
    const mIngest = moteProg ? gl.getUniformLocation(moteProg, 'u_ingest') : null;
    const mMode = moteProg ? gl.getUniformLocation(moteProg, 'u_mode') : null;
    const mPointerX = moteProg ? gl.getUniformLocation(moteProg, 'u_pointerX') : null;
    const mPull = moteProg ? gl.getUniformLocation(moteProg, 'u_pull') : null;

    const aPos = gl.getAttribLocation(prog, 'a_pos');
    const uTime = gl.getUniformLocation(prog, 'u_time');
    const uResolution = gl.getUniformLocation(prog, 'u_resolution');
    const uIntensity = gl.getUniformLocation(prog, 'u_intensity');
    const uIngest = gl.getUniformLocation(prog, 'u_ingest');
    const uMode = gl.getUniformLocation(prog, 'u_mode');
    const uPointerX = gl.getUniformLocation(prog, 'u_pointerX');
    const uPull = gl.getUniformLocation(prog, 'u_pull');
    const uCardTex = gl.getUniformLocation(prog, 'u_cardTex');
    const uCardActive = gl.getUniformLocation(prog, 'u_cardActive');
    const uCardP = gl.getUniformLocation(prog, 'u_cardP');
    const uCardOrigin = gl.getUniformLocation(prog, 'u_cardOrigin');
    const uCardSize = gl.getUniformLocation(prog, 'u_cardSize');
    const uCardDir = gl.getUniformLocation(prog, 'u_cardDir');
    const uCardAspect = gl.getUniformLocation(prog, 'u_cardAspect');
    const uCardRadius = gl.getUniformLocation(prog, 'u_cardRadius');

    const cardTex = gl.createTexture();
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, cardTex);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.texImage2D(
      gl.TEXTURE_2D,
      0,
      gl.RGBA,
      1,
      1,
      0,
      gl.RGBA,
      gl.UNSIGNED_BYTE,
      new Uint8Array([0, 0, 0, 0])
    );

    const cardState = {
      active: false,
      id: -1,
      startMs: 0,
      durationMs: 520,
      initialP: 0,
      originX: 0.5,
      originY: 0.5,
      sizeW: 0.08,
      sizeH: 0.24,
      dirNum: 0,
      aspect: 1,
      radiusNorm: 0.14,
      onComplete: undefined as (() => void) | undefined,
    };

    let liveLastId = -1;
    let liveTexVersion = -1;
    let liveCurX = 0;
    let liveCurY = 0;

    // Adaptive resolution guard: crisp <=1.5 DPR by default; gently scales 0.85x only on sustained >14ms frames
    let resScale = 1.0;
    let slowFrames = 0;
    let fastFrames = 0;
    let prevDrawMs = 0;

    const resize = () => {
      const baseDpr = Math.min(window.devicePixelRatio || 1, 1.5);
      const effDpr = baseDpr * resScale;
      const w = Math.max(1, Math.floor(canvas.clientWidth * effDpr));
      const h = Math.max(1, Math.floor(canvas.clientHeight * effDpr));
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
    };
    resize();
    window.addEventListener('resize', resize);

    let rafId = 0;
    let running = false;
    let destroyed = false;
    const startMs = performance.now();
    let prevMs = startMs;
    const cur = {
      intensity: 0,
      modeNum: 1,
      pointerX: 0.5,
      pull: 0,
      ingest: 0,
    };

    const drawFrame = (nowMs: number) => {
      if (destroyed) return;
      const rawIntervalMs = prevDrawMs > 0 ? nowMs - prevDrawMs : 0;
      prevDrawMs = nowMs;
      if (rawIntervalMs > 1 && rawIntervalMs < 80) {
        if (rawIntervalMs > 14.5) {
          slowFrames += 1;
          fastFrames = 0;
          if (slowFrames >= 12 && resScale > 0.86) {
            resScale = 0.85;
            slowFrames = 0;
          }
        } else if (rawIntervalMs < 11.5) {
          fastFrames += 1;
          slowFrames = 0;
          if (fastFrames >= 24 && resScale < 0.99) {
            resScale = 1.0;
            fastFrames = 0;
          }
        }
      }

      const dt = Math.min(0.05, Math.max(0.001, (nowMs - prevMs) / 1000));
      prevMs = nowMs;

      const t = targetRef.current;
      const intRate = t.intensity > cur.intensity ? 10.5 : 5.2;
      cur.intensity += (t.intensity - cur.intensity) * Math.min(1, dt * intRate);
      cur.modeNum += (t.modeNum - cur.modeNum) * Math.min(1, dt * 8.5);
      cur.pointerX += (t.pointerX - cur.pointerX) * Math.min(1, dt * 9.0);
      cur.pull += (t.pull - cur.pull) * Math.min(1, dt * 7.5);

      if (t.ingest > 0) {
        cur.ingest = Math.max(cur.ingest, t.ingest);
        t.ingest = 0;
      }
      if (cur.ingest > 0) {
        // ~760ms fast-attack aperture bloom + silky dome exhale
        cur.ingest = Math.max(0, cur.ingest - dt / 0.76);
      }

      let cardP = 0;
      let completedCb: (() => void) | undefined;
      if (cardState.active) {
        const rawT = (nowMs - cardState.startMs) / Math.max(1, cardState.durationMs);
        cardP = cardState.initialP + (1.0 - cardState.initialP) * Math.min(1, Math.max(0, rawT));
        if (rawT >= 1.0) {
          cardState.active = false;
          cardP = 1.0;
          completedCb = cardState.onComplete;
          cardState.onComplete = undefined;
        }
      }

      const live = liveDragPropRef.current?.current ?? null;
      const liveActive = Boolean(!cardState.active && live && live.active && live.canvas);
      const vw = Math.max(1, canvas.clientWidth || window.innerWidth || 1920);
      const vh = Math.max(1, canvas.clientHeight || window.innerHeight || 520);

      let drawCardActive = cardState.active;
      let drawCardP = Math.max(0, Math.min(1, cardP));
      let drawOriginX = cardState.originX;
      let drawOriginY = cardState.originY;
      let drawSizeW = cardState.sizeW;
      let drawSizeH = cardState.sizeH;
      let drawDirNum = cardState.dirNum;
      let drawAspect = cardState.aspect;
      let drawRadiusNorm = cardState.radiusNorm;
      let drawPull = cur.pull;
      let drawPointerX = cur.pointerX;

      if (liveActive && live && live.canvas) {
        if (live.version !== liveTexVersion) {
          gl.activeTexture(gl.TEXTURE0);
          gl.bindTexture(gl.TEXTURE_2D, cardTex);
          gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
          gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
          gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, live.canvas);
          liveTexVersion = live.version;
        }

        const clampedTargetX = Math.max(vw * 0.08, Math.min(vw * 0.92, live.targetX));
        const clampedTargetY = Math.max(36, Math.min(vh * 0.88, live.targetY));
        if (live.id !== liveLastId) {
          liveCurX = clampedTargetX;
          liveCurY = clampedTargetY;
          liveLastId = live.id;
        } else {
          const followK = Math.min(1, dt * 24);
          liveCurX += (clampedTargetX - liveCurX) * followK;
          liveCurY += (clampedTargetY - liveCurY) * followK;
        }

        // Live gravitational magnetic tension warp (Mode 3, 1:1 Android QuickDragBeamLayer):
        // smoothly ramps w = 0.08 -> 0.72 as cursor moves from y=320 -> y=70!
        const prox = Math.max(0, Math.min(1, (320 - liveCurY) / 250));
        const smoothProx = prox * prox * (3 - 2 * prox);
        const hoverW = 0.08 + smoothProx * 0.64;

        live.renderedX = liveCurX;
        live.renderedY = liveCurY;
        live.renderedP = hoverW;

        drawCardActive = true;
        drawCardP = hoverW;
        drawOriginX = Math.max(0.08, Math.min(0.92, liveCurX / vw));
        drawOriginY = Math.max(0.04, Math.min(0.88, liveCurY / vh));
        drawSizeW = live.widthPx / vw;
        drawSizeH = live.heightPx / vh;
        drawDirNum = 3;
        drawAspect = live.widthPx / Math.max(1, live.heightPx);
        drawRadiusNorm = Math.max(0.04, Math.min(0.5, live.borderRadiusPx / Math.max(1, live.heightPx)));

        const targetLivePull = 0.26 + smoothProx * 0.64;
        cur.pull += (Math.max(t.pull, targetLivePull) - cur.pull) * Math.min(1, dt * 11.0);
        const targetLivePtr = Math.max(0.22, Math.min(0.78, liveCurX / vw));
        cur.pointerX += (targetLivePtr - cur.pointerX) * Math.min(1, dt * 14.0);
        drawPull = cur.pull;
        drawPointerX = cur.pointerX;
      }

      resize();
      gl.viewport(0, 0, canvas.width, canvas.height);
      gl.clearColor(0, 0, 0, 0);
      gl.clear(gl.COLOR_BUFFER_BIT);

      const isActive = cur.intensity > 0.002 || cur.ingest > 0.002 || drawCardActive;
      if (isActive) {
        const elapsedSec = (nowMs - startMs) / 1000;

        // Pass 1: Dome + Concave Canopy + Silk Rim Sweep + WebGL2 Genie Card
        gl.disable(gl.BLEND);
        gl.useProgram(prog);
        gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
        gl.enableVertexAttribArray(aPos);
        gl.vertexAttribPointer(aPos, 2, gl.FLOAT, false, 0, 0);

        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, cardTex);
        gl.uniform1i(uCardTex, 0);

        gl.uniform1f(uTime, elapsedSec);
        gl.uniform2f(uResolution, canvas.width, canvas.height);
        gl.uniform1f(uIntensity, cur.intensity);
        gl.uniform1f(uIngest, cur.ingest);
        gl.uniform1f(uMode, cur.modeNum);
        gl.uniform1f(uPointerX, drawPointerX);
        gl.uniform1f(uPull, drawPull);
        gl.uniform1f(uCardActive, drawCardActive ? 1.0 : 0.0);
        gl.uniform1f(uCardP, drawCardP);
        gl.uniform2f(uCardOrigin, drawOriginX, drawOriginY);
        gl.uniform2f(uCardSize, drawSizeW, drawSizeH);
        gl.uniform1f(uCardDir, drawDirNum);
        gl.uniform1f(uCardAspect, drawAspect);
        gl.uniform1f(uCardRadius, drawRadiusNorm);

        gl.drawArrays(gl.TRIANGLES, 0, 6);
        gl.disableVertexAttribArray(aPos);

        // Pass 2: 26 micro-stardust vortex motes via gl.POINTS (premultiplied blend over dome)
        if (moteProg && mIdx >= 0 && cur.intensity > 0.002) {
          gl.enable(gl.BLEND);
          gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
          gl.useProgram(moteProg);
          gl.bindBuffer(gl.ARRAY_BUFFER, moteVbo);
          gl.enableVertexAttribArray(mIdx);
          gl.vertexAttribPointer(mIdx, 1, gl.FLOAT, false, 0, 0);

          gl.uniform1f(mTime, elapsedSec);
          gl.uniform2f(mResolution, canvas.width, canvas.height);
          gl.uniform1f(mIntensity, cur.intensity);
          gl.uniform1f(mIngest, cur.ingest);
          gl.uniform1f(mMode, cur.modeNum);
          gl.uniform1f(mPointerX, drawPointerX);
          gl.uniform1f(mPull, drawPull);

          gl.drawArrays(gl.POINTS, 0, 26);
          gl.disableVertexAttribArray(mIdx);
          gl.disable(gl.BLEND);
        }

        rafId = requestAnimationFrame(drawFrame);
      } else {
        running = false;
        prevDrawMs = 0;
      }
      if (completedCb) {
        completedCb();
      }
    };

    const wake = () => {
      if (destroyed || running) return;
      running = true;
      prevMs = performance.now();
      rafId = requestAnimationFrame(drawFrame);
    };
    wakeRef.current = wake;

    const uploadCard = (payload: GenieCardPayload | null) => {
      if (destroyed) return;
      if (!payload) {
        cardState.active = false;
        cardState.onComplete = undefined;
        return;
      }
      if (payload.id === cardState.id) return;
      const vw = Math.max(1, canvas.clientWidth || window.innerWidth || 1920);
      const vh = Math.max(1, canvas.clientHeight || window.innerHeight || 520);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, cardTex);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, payload.canvas);

      cardState.id = payload.id;
      cardState.active = true;
      cardState.startMs = performance.now();
      cardState.initialP = Math.max(0, Math.min(0.85, payload.initialP ?? 0));
      liveTexVersion = -1;
      const dir = payload.direction ?? 'out';
      const kind = payload.kind ?? 'drop';
      cardState.dirNum = kind === 'drop' ? 0 : dir === 'in' ? 2 : 1;
      cardState.durationMs = payload.durationMs ?? (kind === 'island' ? (dir === 'in' ? 480 : 560) : 520);
      cardState.originX = Math.max(0.08, Math.min(0.92, payload.startX / vw));
      cardState.originY = Math.max(0.04, Math.min(0.88, payload.startY / vh));
      cardState.sizeW = payload.widthPx / vw;
      cardState.sizeH = payload.heightPx / vh;
      cardState.aspect = payload.widthPx / Math.max(1, payload.heightPx);
      const radiusPx = payload.borderRadiusPx ?? (kind === 'island' ? 22 : payload.heightPx * 0.14);
      cardState.radiusNorm = Math.max(0.04, Math.min(0.5, radiusPx / Math.max(1, payload.heightPx)));
      cardState.onComplete = payload.onComplete;
      wake();
    };
    uploadCardRef.current = uploadCard;
    if (pendingCardRef.current) {
      uploadCard(pendingCardRef.current);
    }
    wake();

    return () => {
      destroyed = true;
      wakeRef.current = null;
      uploadCardRef.current = null;
      cancelAnimationFrame(rafId);
      window.removeEventListener('resize', resize);
      gl.deleteTexture(cardTex);
      gl.deleteBuffer(vbo);
      gl.deleteBuffer(moteVbo);
      gl.deleteProgram(prog);
      gl.deleteShader(vert);
      gl.deleteShader(frag);
      if (moteProg) gl.deleteProgram(moteProg);
      if (moteVert) gl.deleteShader(moteVert);
      if (moteFrag) gl.deleteShader(moteFrag);
      try {
        gl.getExtension('WEBGL_lose_context')?.loseContext();
      } catch {
        // Ignore if context already lost
      }
    };
  }, []);

  if (fallbackCss) {
    return (
      <div
        className={`portal-fallback-aurora ${mode !== 'idle' ? 'is-active' : ''} ${className || ''}`}
      />
    );
  }

  return <canvas ref={canvasRef} className={className} />;
}
