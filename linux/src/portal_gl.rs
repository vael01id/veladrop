#![allow(non_camel_case_types, dead_code)]

use std::ffi::{c_char, c_int, c_uint, c_void, CStr, CString};
use std::ptr;

type EGLDisplay = *mut c_void;
type EGLConfig = *mut c_void;
type EGLContext = *mut c_void;
type EGLSurface = *mut c_void;
type EGLBoolean = c_uint;
type EGLint = i32;
type EGLenum = c_uint;
type GLenum = c_uint;
type GLuint = c_uint;
type GLint = i32;
type GLsizei = i32;
type GLfloat = f32;
type GLboolean = u8;
type GLbitfield = c_uint;
type GLsizeiptr = isize;

const EGL_NO_DISPLAY: EGLDisplay = ptr::null_mut();
const EGL_NO_CONTEXT: EGLContext = ptr::null_mut();
const EGL_NO_SURFACE: EGLSurface = ptr::null_mut();
const EGL_TRUE: EGLBoolean = 1;
const EGL_NONE: EGLint = 0x3038;
const EGL_RED_SIZE: EGLint = 0x3024;
const EGL_GREEN_SIZE: EGLint = 0x3023;
const EGL_BLUE_SIZE: EGLint = 0x3022;
const EGL_ALPHA_SIZE: EGLint = 0x3021;
const EGL_SURFACE_TYPE: EGLint = 0x3033;
const EGL_WINDOW_BIT: EGLint = 0x0004;
const EGL_RENDERABLE_TYPE: EGLint = 0x3040;
const EGL_OPENGL_ES3_BIT: EGLint = 0x0040;
const EGL_OPENGL_ES_API: EGLenum = 0x30A0;
const EGL_CONTEXT_MAJOR_VERSION: EGLint = 0x3098;
const EGL_PLATFORM_WAYLAND_KHR: EGLenum = 0x31D8;

const GL_COLOR_BUFFER_BIT: GLbitfield = 0x00004000;
const GL_TRIANGLES: GLenum = 0x0004;
const GL_POINTS: GLenum = 0x0000;
const GL_FLOAT: GLenum = 0x1406;
const GL_UNSIGNED_BYTE: GLenum = 0x1401;
const GL_ARRAY_BUFFER: GLenum = 0x8892;
const GL_STATIC_DRAW: GLenum = 0x88E4;
const GL_VERTEX_SHADER: GLenum = 0x8B31;
const GL_FRAGMENT_SHADER: GLenum = 0x8B30;
const GL_COMPILE_STATUS: GLenum = 0x8B81;
const GL_LINK_STATUS: GLenum = 0x8B82;
const GL_TEXTURE_2D: GLenum = 0x0DE1;
const GL_TEXTURE0: GLenum = 0x84C0;
const GL_TEXTURE_MIN_FILTER: GLenum = 0x2801;
const GL_TEXTURE_MAG_FILTER: GLenum = 0x2800;
const GL_TEXTURE_WRAP_S: GLenum = 0x2802;
const GL_TEXTURE_WRAP_T: GLenum = 0x2803;
const GL_LINEAR: GLint = 0x2601;
const GL_CLAMP_TO_EDGE: GLint = 0x812F;
const GL_RGBA: GLenum = 0x1908;
const GL_BLEND: GLenum = 0x0BE2;
const GL_ONE: GLenum = 1;
const GL_ONE_MINUS_SRC_ALPHA: GLenum = 0x0303;

const VERT_SHADER: &str = r#"#version 300 es
in vec2 a_pos;
out vec2 v_uv;
void main() {
  v_uv = a_pos * 0.5 + 0.5;
  gl_Position = vec4(a_pos, 0.0, 1.0);
}
"#;

// Exact HarmonyOS NEXT / Windows v2.0.1 Celestial Portal Dome + WebGL2 Cosine S-Curve Genie Pass
const FRAG_SHADER: &str = r#"#version 300 es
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
uniform float u_cardDir; // 0.0 = drop out, 1.0 = island out (coupled swallow), 2.0 = island in (unfurl)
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

  // 4. TRUE WEBGL2 COSINE S-CURVE GENIE FUNNEL CARD PASS (PER-PIXEL archY CLIP)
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

        endFade = 1.0;
        haloBoost = smoothstep(0.05, 0.45, vac) * 0.52;
        rimPower = smoothstep(0.0, 0.32, vac) * 0.68;
        lipHeatStrength = smoothstep(0.10, 0.42, vac);
        throatStrength = smoothstep(0.08, 0.58, vac) * 0.32;
      }
    } else {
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

          float rimBand = exp(-pow((sdf + 0.016) / 0.020, 2.0)) * shapeMask;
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

  float outA = domeAlpha;
  vec3 outRgb = domeRgb * domeAlpha;

  if (cardA > 0.001) {
    outRgb = cardRgb + outRgb * (1.0 - cardA);
    outA = clamp(cardA + outA * (1.0 - cardA), 0.0, 0.98);
  }

  float topLipA = clamp(canopyAlpha + creaseAlpha * (1.0 - canopyAlpha), 0.0, 0.86) * bottomFade;
  vec3 topLipRgb = canopyCol * canopyAlpha + creaseCol * creaseAlpha * (1.0 - canopyAlpha);
  outRgb = topLipRgb + outRgb * (1.0 - topLipA);
  outA = clamp(topLipA + outA * (1.0 - topLipA), 0.0, 0.94);

  if (seamBloomA > 0.001) {
    outRgb = seamBloomRgb + outRgb * (1.0 - seamBloomA * 0.30);
    outA = clamp(seamBloomA + outA * (1.0 - seamBloomA), 0.0, 0.96);
  }

  outRgb = rimSweepRgb + outRgb * (1.0 - rimSweepA * 0.35);
  outA = clamp(rimSweepA + outA * (1.0 - rimSweepA), 0.0, 0.96);

  fragColor = vec4(outRgb, outA);
}
"#;

const MOTE_VERT_SHADER: &str = r#"#version 300 es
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
"#;

const MOTE_FRAG_SHADER: &str = r#"#version 300 es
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
"#;

const OVERLAY_VERT_SHADER: &str = r#"#version 300 es
in vec2 a_uv;
uniform vec4 u_rect; // (x0, y0, x1, y1) in top-down normalized screen coords 0..1
out vec2 v_tex;
void main() {
  v_tex = a_uv;
  vec2 scr = mix(u_rect.xy, u_rect.zw, a_uv);
  vec2 ndc = vec2(scr.x * 2.0 - 1.0, (1.0 - scr.y) * 2.0 - 1.0);
  gl_Position = vec4(ndc, 0.0, 1.0);
}
"#;

const OVERLAY_FRAG_SHADER: &str = r#"#version 300 es
precision highp float;
in vec2 v_tex;
uniform sampler2D u_tex;
uniform float u_alpha;
out vec4 fragColor;
void main() {
  vec4 c = texture(u_tex, v_tex);
  fragColor = c * clamp(u_alpha, 0.0, 1.0);
}
"#;

struct GlFns {
    wl_egl_window_create: unsafe extern "C" fn(*mut c_void, c_int, c_int) -> *mut c_void,
    wl_egl_window_resize: unsafe extern "C" fn(*mut c_void, c_int, c_int, c_int, c_int),
    wl_egl_window_destroy: unsafe extern "C" fn(*mut c_void),

    egl_get_display: unsafe extern "C" fn(*mut c_void) -> EGLDisplay,
    egl_get_proc_address: unsafe extern "C" fn(*const c_char) -> *mut c_void,
    egl_initialize: unsafe extern "C" fn(EGLDisplay, *mut EGLint, *mut EGLint) -> EGLBoolean,
    egl_bind_api: unsafe extern "C" fn(EGLenum) -> EGLBoolean,
    egl_choose_config:
        unsafe extern "C" fn(EGLDisplay, *const EGLint, *mut EGLConfig, EGLint, *mut EGLint) -> EGLBoolean,
    egl_create_context:
        unsafe extern "C" fn(EGLDisplay, EGLConfig, EGLContext, *const EGLint) -> EGLContext,
    egl_create_window_surface:
        unsafe extern "C" fn(EGLDisplay, EGLConfig, *mut c_void, *const EGLint) -> EGLSurface,
    egl_make_current:
        unsafe extern "C" fn(EGLDisplay, EGLSurface, EGLSurface, EGLContext) -> EGLBoolean,
    egl_swap_interval: unsafe extern "C" fn(EGLDisplay, EGLint) -> EGLBoolean,
    egl_swap_buffers: unsafe extern "C" fn(EGLDisplay, EGLSurface) -> EGLBoolean,
    egl_destroy_surface: unsafe extern "C" fn(EGLDisplay, EGLSurface) -> EGLBoolean,
    egl_destroy_context: unsafe extern "C" fn(EGLDisplay, EGLContext) -> EGLBoolean,
    egl_terminate: unsafe extern "C" fn(EGLDisplay) -> EGLBoolean,

    gl_create_shader: unsafe extern "C" fn(GLenum) -> GLuint,
    gl_shader_source: unsafe extern "C" fn(GLuint, GLsizei, *const *const c_char, *const GLint),
    gl_compile_shader: unsafe extern "C" fn(GLuint),
    gl_get_shaderiv: unsafe extern "C" fn(GLuint, GLenum, *mut GLint),
    gl_get_shader_info_log: unsafe extern "C" fn(GLuint, GLsizei, *mut GLsizei, *mut c_char),
    gl_delete_shader: unsafe extern "C" fn(GLuint),
    gl_create_program: unsafe extern "C" fn() -> GLuint,
    gl_attach_shader: unsafe extern "C" fn(GLuint, GLuint),
    gl_link_program: unsafe extern "C" fn(GLuint),
    gl_get_programiv: unsafe extern "C" fn(GLuint, GLenum, *mut GLint),
    gl_get_program_info_log: unsafe extern "C" fn(GLuint, GLsizei, *mut GLsizei, *mut c_char),
    gl_delete_program: unsafe extern "C" fn(GLuint),
    gl_use_program: unsafe extern "C" fn(GLuint),
    gl_gen_buffers: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_bind_buffer: unsafe extern "C" fn(GLenum, GLuint),
    gl_buffer_data: unsafe extern "C" fn(GLenum, GLsizeiptr, *const c_void, GLenum),
    gl_delete_buffers: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_get_attrib_location: unsafe extern "C" fn(GLuint, *const c_char) -> GLint,
    gl_enable_vertex_attrib_array: unsafe extern "C" fn(GLuint),
    gl_disable_vertex_attrib_array: unsafe extern "C" fn(GLuint),
    gl_vertex_attrib_pointer:
        unsafe extern "C" fn(GLuint, GLint, GLenum, GLboolean, GLsizei, *const c_void),
    gl_get_uniform_location: unsafe extern "C" fn(GLuint, *const c_char) -> GLint,
    gl_uniform1f: unsafe extern "C" fn(GLint, GLfloat),
    gl_uniform2f: unsafe extern "C" fn(GLint, GLfloat, GLfloat),
    gl_uniform4f: unsafe extern "C" fn(GLint, GLfloat, GLfloat, GLfloat, GLfloat),
    gl_uniform1i: unsafe extern "C" fn(GLint, GLint),
    gl_gen_textures: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_bind_texture: unsafe extern "C" fn(GLenum, GLuint),
    gl_active_texture: unsafe extern "C" fn(GLenum),
    gl_tex_parameteri: unsafe extern "C" fn(GLenum, GLenum, GLint),
    gl_tex_image_2d:
        unsafe extern "C" fn(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, *const c_void),
    gl_delete_textures: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_viewport: unsafe extern "C" fn(GLint, GLint, GLsizei, GLsizei),
    gl_clear_color: unsafe extern "C" fn(GLfloat, GLfloat, GLfloat, GLfloat),
    gl_clear: unsafe extern "C" fn(GLbitfield),
    gl_enable: unsafe extern "C" fn(GLenum),
    gl_disable: unsafe extern "C" fn(GLenum),
    gl_blend_func: unsafe extern "C" fn(GLenum, GLenum),
    gl_draw_arrays: unsafe extern "C" fn(GLenum, GLint, GLsizei),
}

unsafe fn open_lib(names: &[&str]) -> Option<*mut c_void> {
    for name in names {
        let c = CString::new(*name).ok()?;
        let h = libc::dlopen(c.as_ptr(), libc::RTLD_LAZY | libc::RTLD_LOCAL);
        if !h.is_null() {
            return Some(h);
        }
    }
    None
}

unsafe fn load_sym<T: Copy>(lib: *mut c_void, name: &str) -> Option<T> {
    let c = CString::new(name).ok()?;
    let p = libc::dlsym(lib, c.as_ptr());
    if p.is_null() {
        None
    } else {
        Some(std::mem::transmute_copy(&p))
    }
}

impl GlFns {
    unsafe fn load() -> Option<Self> {
        let wl_egl = open_lib(&["libwayland-egl.so.1", "libwayland-egl.so"])?;
        let egl = open_lib(&["libEGL.so.1", "libEGL.so"])?;
        let gl = open_lib(&["libGLESv2.so.2", "libGLESv2.so"])?;

        Some(Self {
            wl_egl_window_create: load_sym(wl_egl, "wl_egl_window_create")?,
            wl_egl_window_resize: load_sym(wl_egl, "wl_egl_window_resize")?,
            wl_egl_window_destroy: load_sym(wl_egl, "wl_egl_window_destroy")?,

            egl_get_display: load_sym(egl, "eglGetDisplay")?,
            egl_get_proc_address: load_sym(egl, "eglGetProcAddress")?,
            egl_initialize: load_sym(egl, "eglInitialize")?,
            egl_bind_api: load_sym(egl, "eglBindAPI")?,
            egl_choose_config: load_sym(egl, "eglChooseConfig")?,
            egl_create_context: load_sym(egl, "eglCreateContext")?,
            egl_create_window_surface: load_sym(egl, "eglCreateWindowSurface")?,
            egl_make_current: load_sym(egl, "eglMakeCurrent")?,
            egl_swap_interval: load_sym(egl, "eglSwapInterval")?,
            egl_swap_buffers: load_sym(egl, "eglSwapBuffers")?,
            egl_destroy_surface: load_sym(egl, "eglDestroySurface")?,
            egl_destroy_context: load_sym(egl, "eglDestroyContext")?,
            egl_terminate: load_sym(egl, "eglTerminate")?,

            gl_create_shader: load_sym(gl, "glCreateShader")?,
            gl_shader_source: load_sym(gl, "glShaderSource")?,
            gl_compile_shader: load_sym(gl, "glCompileShader")?,
            gl_get_shaderiv: load_sym(gl, "glGetShaderiv")?,
            gl_get_shader_info_log: load_sym(gl, "glGetShaderInfoLog")?,
            gl_delete_shader: load_sym(gl, "glDeleteShader")?,
            gl_create_program: load_sym(gl, "glCreateProgram")?,
            gl_attach_shader: load_sym(gl, "glAttachShader")?,
            gl_link_program: load_sym(gl, "glLinkProgram")?,
            gl_get_programiv: load_sym(gl, "glGetProgramiv")?,
            gl_get_program_info_log: load_sym(gl, "glGetProgramInfoLog")?,
            gl_delete_program: load_sym(gl, "glDeleteProgram")?,
            gl_use_program: load_sym(gl, "glUseProgram")?,
            gl_gen_buffers: load_sym(gl, "glGenBuffers")?,
            gl_bind_buffer: load_sym(gl, "glBindBuffer")?,
            gl_buffer_data: load_sym(gl, "glBufferData")?,
            gl_delete_buffers: load_sym(gl, "glDeleteBuffers")?,
            gl_get_attrib_location: load_sym(gl, "glGetAttribLocation")?,
            gl_enable_vertex_attrib_array: load_sym(gl, "glEnableVertexAttribArray")?,
            gl_disable_vertex_attrib_array: load_sym(gl, "glDisableVertexAttribArray")?,
            gl_vertex_attrib_pointer: load_sym(gl, "glVertexAttribPointer")?,
            gl_get_uniform_location: load_sym(gl, "glGetUniformLocation")?,
            gl_uniform1f: load_sym(gl, "glUniform1f")?,
            gl_uniform2f: load_sym(gl, "glUniform2f")?,
            gl_uniform4f: load_sym(gl, "glUniform4f")?,
            gl_uniform1i: load_sym(gl, "glUniform1i")?,
            gl_gen_textures: load_sym(gl, "glGenTextures")?,
            gl_bind_texture: load_sym(gl, "glBindTexture")?,
            gl_active_texture: load_sym(gl, "glActiveTexture")?,
            gl_tex_parameteri: load_sym(gl, "glTexParameteri")?,
            gl_tex_image_2d: load_sym(gl, "glTexImage2D")?,
            gl_delete_textures: load_sym(gl, "glDeleteTextures")?,
            gl_viewport: load_sym(gl, "glViewport")?,
            gl_clear_color: load_sym(gl, "glClearColor")?,
            gl_clear: load_sym(gl, "glClear")?,
            gl_enable: load_sym(gl, "glEnable")?,
            gl_disable: load_sym(gl, "glDisable")?,
            gl_blend_func: load_sym(gl, "glBlendFunc")?,
            gl_draw_arrays: load_sym(gl, "glDrawArrays")?,
        })
    }

    unsafe fn compile_shader(&self, kind: GLenum, src: &str) -> Option<GLuint> {
        let shader = (self.gl_create_shader)(kind);
        if shader == 0 {
            return None;
        }
        let csrc = CString::new(src).ok()?;
        let ptr = csrc.as_ptr();
        (self.gl_shader_source)(shader, 1, &ptr, ptr::null());
        (self.gl_compile_shader)(shader);
        let mut ok: GLint = 0;
        (self.gl_get_shaderiv)(shader, GL_COMPILE_STATUS, &mut ok);
        if ok == 0 {
            let mut log = vec![0u8; 1024];
            let mut len: GLsizei = 0;
            (self.gl_get_shader_info_log)(shader, 1024, &mut len, log.as_mut_ptr() as *mut c_char);
            let msg = String::from_utf8_lossy(&log[..len.max(0) as usize]);
            eprintln!("[Vela GL] Shader compile error: {msg}");
            (self.gl_delete_shader)(shader);
            return None;
        }
        Some(shader)
    }

    unsafe fn link_program(&self, vs_src: &str, fs_src: &str) -> Option<GLuint> {
        let vs = self.compile_shader(GL_VERTEX_SHADER, vs_src)?;
        let fs = match self.compile_shader(GL_FRAGMENT_SHADER, fs_src) {
            Some(s) => s,
            None => {
                (self.gl_delete_shader)(vs);
                return None;
            }
        };
        let prog = (self.gl_create_program)();
        (self.gl_attach_shader)(prog, vs);
        (self.gl_attach_shader)(prog, fs);
        (self.gl_link_program)(prog);
        (self.gl_delete_shader)(vs);
        (self.gl_delete_shader)(fs);

        let mut ok: GLint = 0;
        (self.gl_get_programiv)(prog, GL_LINK_STATUS, &mut ok);
        if ok == 0 {
            let mut log = vec![0u8; 1024];
            let mut len: GLsizei = 0;
            (self.gl_get_program_info_log)(prog, 1024, &mut len, log.as_mut_ptr() as *mut c_char);
            let msg = String::from_utf8_lossy(&log[..len.max(0) as usize]);
            eprintln!("[Vela GL] Program link error: {msg}");
            (self.gl_delete_program)(prog);
            return None;
        }
        Some(prog)
    }

    unsafe fn uniform_loc(&self, prog: GLuint, name: &str) -> GLint {
        let c = CString::new(name).unwrap();
        (self.gl_get_uniform_location)(prog, c.as_ptr())
    }

    unsafe fn attrib_loc(&self, prog: GLuint, name: &str) -> GLint {
        let c = CString::new(name).unwrap();
        (self.gl_get_attrib_location)(prog, c.as_ptr())
    }
}

pub struct GlFrameParams {
    pub width: i32,
    pub height: i32,
    pub time: f32,
    pub intensity: f32,
    pub ingest: f32,
    pub mode: f32,
    pub pointer_x: f32,
    pub pull: f32,
    pub card_active: bool,
    pub card_p: f32,
    pub card_origin: (f32, f32),
    pub card_size: (f32, f32),
    pub card_dir: f32,
    pub card_aspect: f32,
    pub card_radius: f32,
    pub overlay_rect: (f32, f32, f32, f32),
    pub overlay_alpha: f32,
}

pub struct PortalGlRenderer {
    fns: GlFns,
    egl_display: EGLDisplay,
    egl_context: EGLContext,
    egl_surface: EGLSurface,
    egl_window: *mut c_void,

    prog: GLuint,
    vbo: GLuint,
    a_pos: GLint,
    u_time: GLint,
    u_resolution: GLint,
    u_intensity: GLint,
    u_ingest: GLint,
    u_mode: GLint,
    u_pointer_x: GLint,
    u_pull: GLint,
    u_card_tex: GLint,
    u_card_active: GLint,
    u_card_p: GLint,
    u_card_origin: GLint,
    u_card_size: GLint,
    u_card_dir: GLint,
    u_card_aspect: GLint,
    u_card_radius: GLint,
    card_tex: GLuint,

    mote_prog: GLuint,
    mote_vbo: GLuint,
    m_idx: GLint,
    m_time: GLint,
    m_resolution: GLint,
    m_intensity: GLint,
    m_ingest: GLint,
    m_mode: GLint,
    m_pointer_x: GLint,
    m_pull: GLint,

    ov_prog: GLuint,
    ov_vbo: GLuint,
    ov_a_uv: GLint,
    ov_u_rect: GLint,
    ov_u_tex: GLint,
    ov_u_alpha: GLint,
    overlay_tex: GLuint,

    cur_w: i32,
    cur_h: i32,
}

impl PortalGlRenderer {
    pub fn new(
        wl_display: *mut c_void,
        wl_surface: *mut c_void,
        width: i32,
        height: i32,
    ) -> Option<Self> {
        if wl_display.is_null() || wl_surface.is_null() {
            return None;
        }
        unsafe {
            let fns = GlFns::load()?;

            let platform_fn_name = CString::new("eglGetPlatformDisplay").ok()?;
            let platform_ptr = (fns.egl_get_proc_address)(platform_fn_name.as_ptr());
            let egl_display = if !platform_ptr.is_null() {
                let get_plat: unsafe extern "C" fn(EGLenum, *mut c_void, *const EGLint) -> EGLDisplay =
                    std::mem::transmute_copy(&platform_ptr);
                let d = get_plat(EGL_PLATFORM_WAYLAND_KHR, wl_display, ptr::null());
                if d == EGL_NO_DISPLAY {
                    (fns.egl_get_display)(wl_display)
                } else {
                    d
                }
            } else {
                (fns.egl_get_display)(wl_display)
            };
            if egl_display == EGL_NO_DISPLAY {
                eprintln!("[Vela GL] eglGetDisplay returned EGL_NO_DISPLAY");
                return None;
            }

            let mut maj = 0;
            let mut min = 0;
            if (fns.egl_initialize)(egl_display, &mut maj, &mut min) != EGL_TRUE {
                eprintln!("[Vela GL] eglInitialize failed");
                return None;
            }
            if (fns.egl_bind_api)(EGL_OPENGL_ES_API) != EGL_TRUE {
                (fns.egl_terminate)(egl_display);
                return None;
            }

            let cfg_attribs: [EGLint; 15] = [
                EGL_SURFACE_TYPE,
                EGL_WINDOW_BIT,
                EGL_RENDERABLE_TYPE,
                EGL_OPENGL_ES3_BIT,
                EGL_RED_SIZE,
                8,
                EGL_GREEN_SIZE,
                8,
                EGL_BLUE_SIZE,
                8,
                EGL_ALPHA_SIZE,
                8,
                EGL_NONE,
                EGL_NONE,
                EGL_NONE,
            ];
            let mut config: EGLConfig = ptr::null_mut();
            let mut num_cfg: EGLint = 0;
            if (fns.egl_choose_config)(egl_display, cfg_attribs.as_ptr(), &mut config, 1, &mut num_cfg)
                != EGL_TRUE
                || num_cfg < 1
                || config.is_null()
            {
                eprintln!("[Vela GL] eglChooseConfig failed");
                (fns.egl_terminate)(egl_display);
                return None;
            }

            let ctx_attribs: [EGLint; 3] = [EGL_CONTEXT_MAJOR_VERSION, 3, EGL_NONE];
            let egl_context =
                (fns.egl_create_context)(egl_display, config, EGL_NO_CONTEXT, ctx_attribs.as_ptr());
            if egl_context == EGL_NO_CONTEXT {
                eprintln!("[Vela GL] eglCreateContext(ES3) failed");
                (fns.egl_terminate)(egl_display);
                return None;
            }

            let w = width.max(1);
            let h = height.max(1);
            let egl_window = (fns.wl_egl_window_create)(wl_surface, w, h);
            if egl_window.is_null() {
                eprintln!("[Vela GL] wl_egl_window_create failed");
                (fns.egl_destroy_context)(egl_display, egl_context);
                (fns.egl_terminate)(egl_display);
                return None;
            }

            let egl_surface =
                (fns.egl_create_window_surface)(egl_display, config, egl_window, ptr::null());
            if egl_surface == EGL_NO_SURFACE {
                eprintln!("[Vela GL] eglCreateWindowSurface failed");
                (fns.wl_egl_window_destroy)(egl_window);
                (fns.egl_destroy_context)(egl_display, egl_context);
                (fns.egl_terminate)(egl_display);
                return None;
            }

            if (fns.egl_make_current)(egl_display, egl_surface, egl_surface, egl_context) != EGL_TRUE
            {
                eprintln!("[Vela GL] eglMakeCurrent failed");
                (fns.egl_destroy_surface)(egl_display, egl_surface);
                (fns.wl_egl_window_destroy)(egl_window);
                (fns.egl_destroy_context)(egl_display, egl_context);
                (fns.egl_terminate)(egl_display);
                return None;
            }
            (fns.egl_swap_interval)(egl_display, 0);

            let prog = match fns.link_program(VERT_SHADER, FRAG_SHADER) {
                Some(p) => p,
                None => {
                    (fns.egl_destroy_surface)(egl_display, egl_surface);
                    (fns.wl_egl_window_destroy)(egl_window);
                    (fns.egl_destroy_context)(egl_display, egl_context);
                    (fns.egl_terminate)(egl_display);
                    return None;
                }
            };
            let mote_prog = match fns.link_program(MOTE_VERT_SHADER, MOTE_FRAG_SHADER) {
                Some(p) => p,
                None => {
                    (fns.gl_delete_program)(prog);
                    (fns.egl_destroy_surface)(egl_display, egl_surface);
                    (fns.wl_egl_window_destroy)(egl_window);
                    (fns.egl_destroy_context)(egl_display, egl_context);
                    (fns.egl_terminate)(egl_display);
                    return None;
                }
            };
            let ov_prog = match fns.link_program(OVERLAY_VERT_SHADER, OVERLAY_FRAG_SHADER) {
                Some(p) => p,
                None => {
                    (fns.gl_delete_program)(mote_prog);
                    (fns.gl_delete_program)(prog);
                    (fns.egl_destroy_surface)(egl_display, egl_surface);
                    (fns.wl_egl_window_destroy)(egl_window);
                    (fns.egl_destroy_context)(egl_display, egl_context);
                    (fns.egl_terminate)(egl_display);
                    return None;
                }
            };

            let quad: [f32; 12] = [-1.0, -1.0, 1.0, -1.0, -1.0, 1.0, -1.0, 1.0, 1.0, -1.0, 1.0, 1.0];
            let mut vbo: GLuint = 0;
            (fns.gl_gen_buffers)(1, &mut vbo);
            (fns.gl_bind_buffer)(GL_ARRAY_BUFFER, vbo);
            (fns.gl_buffer_data)(
                GL_ARRAY_BUFFER,
                std::mem::size_of_val(&quad) as GLsizeiptr,
                quad.as_ptr() as *const c_void,
                GL_STATIC_DRAW,
            );

            let mut mote_indices = [0.0f32; 26];
            for (i, v) in mote_indices.iter_mut().enumerate() {
                *v = i as f32;
            }
            let mut mote_vbo: GLuint = 0;
            (fns.gl_gen_buffers)(1, &mut mote_vbo);
            (fns.gl_bind_buffer)(GL_ARRAY_BUFFER, mote_vbo);
            (fns.gl_buffer_data)(
                GL_ARRAY_BUFFER,
                std::mem::size_of_val(&mote_indices) as GLsizeiptr,
                mote_indices.as_ptr() as *const c_void,
                GL_STATIC_DRAW,
            );

            let ov_quad: [f32; 12] = [0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0, 1.0];
            let mut ov_vbo: GLuint = 0;
            (fns.gl_gen_buffers)(1, &mut ov_vbo);
            (fns.gl_bind_buffer)(GL_ARRAY_BUFFER, ov_vbo);
            (fns.gl_buffer_data)(
                GL_ARRAY_BUFFER,
                std::mem::size_of_val(&ov_quad) as GLsizeiptr,
                ov_quad.as_ptr() as *const c_void,
                GL_STATIC_DRAW,
            );

            let mut textures = [0 as GLuint; 2];
            (fns.gl_gen_textures)(2, textures.as_mut_ptr());
            let card_tex = textures[0];
            let overlay_tex = textures[1];
            let zero_px: [u8; 4] = [0, 0, 0, 0];
            for tex in [card_tex, overlay_tex] {
                (fns.gl_bind_texture)(GL_TEXTURE_2D, tex);
                (fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                (fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                (fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                (fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                (fns.gl_tex_image_2d)(
                    GL_TEXTURE_2D,
                    0,
                    GL_RGBA as GLint,
                    1,
                    1,
                    0,
                    GL_RGBA,
                    GL_UNSIGNED_BYTE,
                    zero_px.as_ptr() as *const c_void,
                );
            }

            let renderer = Self {
                a_pos: fns.attrib_loc(prog, "a_pos"),
                u_time: fns.uniform_loc(prog, "u_time"),
                u_resolution: fns.uniform_loc(prog, "u_resolution"),
                u_intensity: fns.uniform_loc(prog, "u_intensity"),
                u_ingest: fns.uniform_loc(prog, "u_ingest"),
                u_mode: fns.uniform_loc(prog, "u_mode"),
                u_pointer_x: fns.uniform_loc(prog, "u_pointerX"),
                u_pull: fns.uniform_loc(prog, "u_pull"),
                u_card_tex: fns.uniform_loc(prog, "u_cardTex"),
                u_card_active: fns.uniform_loc(prog, "u_cardActive"),
                u_card_p: fns.uniform_loc(prog, "u_cardP"),
                u_card_origin: fns.uniform_loc(prog, "u_cardOrigin"),
                u_card_size: fns.uniform_loc(prog, "u_cardSize"),
                u_card_dir: fns.uniform_loc(prog, "u_cardDir"),
                u_card_aspect: fns.uniform_loc(prog, "u_cardAspect"),
                u_card_radius: fns.uniform_loc(prog, "u_cardRadius"),
                card_tex,

                m_idx: fns.attrib_loc(mote_prog, "a_idx"),
                m_time: fns.uniform_loc(mote_prog, "u_time"),
                m_resolution: fns.uniform_loc(mote_prog, "u_resolution"),
                m_intensity: fns.uniform_loc(mote_prog, "u_intensity"),
                m_ingest: fns.uniform_loc(mote_prog, "u_ingest"),
                m_mode: fns.uniform_loc(mote_prog, "u_mode"),
                m_pointer_x: fns.uniform_loc(mote_prog, "u_pointerX"),
                m_pull: fns.uniform_loc(mote_prog, "u_pull"),

                ov_a_uv: fns.attrib_loc(ov_prog, "a_uv"),
                ov_u_rect: fns.uniform_loc(ov_prog, "u_rect"),
                ov_u_tex: fns.uniform_loc(ov_prog, "u_tex"),
                ov_u_alpha: fns.uniform_loc(ov_prog, "u_alpha"),
                overlay_tex,

                fns,
                egl_display,
                egl_context,
                egl_surface,
                egl_window,
                prog,
                vbo,
                mote_prog,
                mote_vbo,
                ov_prog,
                ov_vbo,
                cur_w: w,
                cur_h: h,
            };
            let _ = CStr::from_bytes_with_nul(b"ok\0");
            Some(renderer)
        }
    }

    pub fn resize(&mut self, width: i32, height: i32) {
        let w = width.max(1);
        let h = height.max(1);
        if w != self.cur_w || h != self.cur_h {
            self.cur_w = w;
            self.cur_h = h;
            unsafe {
                (self.fns.wl_egl_window_resize)(self.egl_window, w, h, 0, 0);
            }
        }
    }

    pub fn upload_genie_card_rgba(&mut self, w: i32, h: i32, rgba: &[u8]) {
        unsafe {
            (self.fns.gl_active_texture)(GL_TEXTURE0);
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, self.card_tex);
            (self.fns.gl_tex_image_2d)(
                GL_TEXTURE_2D,
                0,
                GL_RGBA as GLint,
                w,
                h,
                0,
                GL_RGBA,
                GL_UNSIGNED_BYTE,
                rgba.as_ptr() as *const c_void,
            );
        }
    }

    pub fn upload_genie_card(&mut self, surf: &mut cairo::ImageSurface) {
        let (w, h, rgba) = cairo_surface_to_rgba(surf, false);
        self.upload_genie_card_rgba(w, h, &rgba);
    }

    pub fn upload_overlay_capsule(&mut self, surf: &mut cairo::ImageSurface) {
        let (w, h, rgba) = cairo_surface_to_rgba(surf, true);
        unsafe {
            (self.fns.gl_active_texture)(GL_TEXTURE0);
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, self.overlay_tex);
            (self.fns.gl_tex_image_2d)(
                GL_TEXTURE_2D,
                0,
                GL_RGBA as GLint,
                w,
                h,
                0,
                GL_RGBA,
                GL_UNSIGNED_BYTE,
                rgba.as_ptr() as *const c_void,
            );
        }
    }

    pub fn render_idle_sensor(&mut self, width: i32, height: i32) {
        self.resize(width, height);
        unsafe {
            (self.fns.gl_viewport)(0, 0, self.cur_w, self.cur_h);
            (self.fns.gl_clear_color)(0.0, 0.0, 0.0, 1.0 / 255.0);
            (self.fns.gl_clear)(GL_COLOR_BUFFER_BIT);
            (self.fns.egl_swap_buffers)(self.egl_display, self.egl_surface);
        }
    }

    pub fn render_frame(&mut self, params: &GlFrameParams) {
        self.resize(params.width, params.height);
        unsafe {
            (self.fns.gl_viewport)(0, 0, self.cur_w, self.cur_h);
            (self.fns.gl_clear_color)(0.0, 0.0, 0.0, 0.0);
            (self.fns.gl_clear)(GL_COLOR_BUFFER_BIT);

            let active = params.intensity > 0.002 || params.ingest > 0.002 || params.card_active;
            if active {
                // Pass 1: Exact Windows WebGL2 Dome + Canopy + Rim Sweep + Genie Card
                (self.fns.gl_disable)(GL_BLEND);
                (self.fns.gl_use_program)(self.prog);
                (self.fns.gl_bind_buffer)(GL_ARRAY_BUFFER, self.vbo);
                if self.a_pos >= 0 {
                    (self.fns.gl_enable_vertex_attrib_array)(self.a_pos as GLuint);
                    (self.fns.gl_vertex_attrib_pointer)(
                        self.a_pos as GLuint,
                        2,
                        GL_FLOAT,
                        0,
                        0,
                        ptr::null(),
                    );
                }

                (self.fns.gl_active_texture)(GL_TEXTURE0);
                (self.fns.gl_bind_texture)(GL_TEXTURE_2D, self.card_tex);
                (self.fns.gl_uniform1i)(self.u_card_tex, 0);

                (self.fns.gl_uniform1f)(self.u_time, params.time);
                (self.fns.gl_uniform2f)(
                    self.u_resolution,
                    self.cur_w as f32,
                    self.cur_h as f32,
                );
                (self.fns.gl_uniform1f)(self.u_intensity, params.intensity);
                (self.fns.gl_uniform1f)(self.u_ingest, params.ingest);
                (self.fns.gl_uniform1f)(self.u_mode, params.mode);
                (self.fns.gl_uniform1f)(self.u_pointer_x, params.pointer_x);
                (self.fns.gl_uniform1f)(self.u_pull, params.pull);
                (self.fns.gl_uniform1f)(
                    self.u_card_active,
                    if params.card_active { 1.0 } else { 0.0 },
                );
                (self.fns.gl_uniform1f)(self.u_card_p, params.card_p.clamp(0.0, 1.0));
                (self.fns.gl_uniform2f)(self.u_card_origin, params.card_origin.0, params.card_origin.1);
                (self.fns.gl_uniform2f)(self.u_card_size, params.card_size.0, params.card_size.1);
                (self.fns.gl_uniform1f)(self.u_card_dir, params.card_dir);
                (self.fns.gl_uniform1f)(self.u_card_aspect, params.card_aspect);
                (self.fns.gl_uniform1f)(self.u_card_radius, params.card_radius);

                (self.fns.gl_draw_arrays)(GL_TRIANGLES, 0, 6);
                if self.a_pos >= 0 {
                    (self.fns.gl_disable_vertex_attrib_array)(self.a_pos as GLuint);
                }

                // Pass 2: 26 micro-stardust vortex motes via GL_POINTS
                if params.intensity > 0.002 && self.m_idx >= 0 {
                    (self.fns.gl_enable)(GL_BLEND);
                    (self.fns.gl_blend_func)(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                    (self.fns.gl_use_program)(self.mote_prog);
                    (self.fns.gl_bind_buffer)(GL_ARRAY_BUFFER, self.mote_vbo);
                    (self.fns.gl_enable_vertex_attrib_array)(self.m_idx as GLuint);
                    (self.fns.gl_vertex_attrib_pointer)(
                        self.m_idx as GLuint,
                        1,
                        GL_FLOAT,
                        0,
                        0,
                        ptr::null(),
                    );
                    (self.fns.gl_uniform1f)(self.m_time, params.time);
                    (self.fns.gl_uniform2f)(
                        self.m_resolution,
                        self.cur_w as f32,
                        self.cur_h as f32,
                    );
                    (self.fns.gl_uniform1f)(self.m_intensity, params.intensity);
                    (self.fns.gl_uniform1f)(self.m_ingest, params.ingest);
                    (self.fns.gl_uniform1f)(self.m_mode, params.mode);
                    (self.fns.gl_uniform1f)(self.m_pointer_x, params.pointer_x);
                    (self.fns.gl_uniform1f)(self.m_pull, params.pull);
                    (self.fns.gl_draw_arrays)(GL_POINTS, 0, 26);
                    (self.fns.gl_disable_vertex_attrib_array)(self.m_idx as GLuint);
                    (self.fns.gl_disable)(GL_BLEND);
                }
            }

            // Pass 3: Settled frosted capsule composited cleanly over dome
            if params.overlay_alpha > 0.01 && self.ov_a_uv >= 0 {
                (self.fns.gl_enable)(GL_BLEND);
                (self.fns.gl_blend_func)(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                (self.fns.gl_use_program)(self.ov_prog);
                (self.fns.gl_bind_buffer)(GL_ARRAY_BUFFER, self.ov_vbo);
                (self.fns.gl_enable_vertex_attrib_array)(self.ov_a_uv as GLuint);
                (self.fns.gl_vertex_attrib_pointer)(
                    self.ov_a_uv as GLuint,
                    2,
                    GL_FLOAT,
                    0,
                    0,
                    ptr::null(),
                );
                (self.fns.gl_active_texture)(GL_TEXTURE0);
                (self.fns.gl_bind_texture)(GL_TEXTURE_2D, self.overlay_tex);
                (self.fns.gl_uniform1i)(self.ov_u_tex, 0);
                (self.fns.gl_uniform4f)(
                    self.ov_u_rect,
                    params.overlay_rect.0,
                    params.overlay_rect.1,
                    params.overlay_rect.2,
                    params.overlay_rect.3,
                );
                (self.fns.gl_uniform1f)(self.ov_u_alpha, params.overlay_alpha);
                (self.fns.gl_draw_arrays)(GL_TRIANGLES, 0, 6);
                (self.fns.gl_disable_vertex_attrib_array)(self.ov_a_uv as GLuint);
                (self.fns.gl_disable)(GL_BLEND);
            }

            (self.fns.egl_swap_buffers)(self.egl_display, self.egl_surface);
        }
    }
}

impl Drop for PortalGlRenderer {
    fn drop(&mut self) {
        unsafe {
            let texs = [self.card_tex, self.overlay_tex];
            (self.fns.gl_delete_textures)(2, texs.as_ptr());
            let bufs = [self.vbo, self.mote_vbo, self.ov_vbo];
            (self.fns.gl_delete_buffers)(3, bufs.as_ptr());
            (self.fns.gl_delete_program)(self.prog);
            (self.fns.gl_delete_program)(self.mote_prog);
            (self.fns.gl_delete_program)(self.ov_prog);
            (self.fns.egl_make_current)(
                self.egl_display,
                EGL_NO_SURFACE,
                EGL_NO_SURFACE,
                EGL_NO_CONTEXT,
            );
            (self.fns.egl_destroy_surface)(self.egl_display, self.egl_surface);
            (self.fns.wl_egl_window_destroy)(self.egl_window);
            (self.fns.egl_destroy_context)(self.egl_display, self.egl_context);
            (self.fns.egl_terminate)(self.egl_display);
        }
    }
}

pub fn cairo_surface_to_rgba(surf: &mut cairo::ImageSurface, keep_premul: bool) -> (i32, i32, Vec<u8>) {
    surf.flush();
    let w = surf.width();
    let h = surf.height();
    let stride = surf.stride() as usize;
    let data = surf.data().expect("surface data");
    let mut out = Vec::with_capacity((w * h * 4) as usize);
    for y in 0..(h as usize) {
        let row = &data[y * stride..y * stride + (w as usize) * 4];
        for px in row.chunks_exact(4) {
            // Cairo ARgb32 on little-endian Linux is [B, G, R, A] premultiplied
            let b = px[0];
            let g = px[1];
            let r = px[2];
            let a = px[3];
            if keep_premul {
                out.extend_from_slice(&[r, g, b, a]);
            } else if a == 0 {
                out.extend_from_slice(&[0, 0, 0, 0]);
            } else if a == 255 {
                out.extend_from_slice(&[r, g, b, 255]);
            } else {
                let af = a as f32 / 255.0;
                out.push(((r as f32 / af).min(255.0)) as u8);
                out.push(((g as f32 / af).min(255.0)) as u8);
                out.push(((b as f32 / af).min(255.0)) as u8);
                out.push(a);
            }
        }
    }
    (w, h, out)
}
