import type { RefObject } from 'react'
import { useEffect, useRef, useState } from 'react'

export interface EclipseMotionState {
  targetAngle: number
  pointerActive: boolean
  hoverBoost: number
  centerYNorm: number
}

interface EclipseLayout {
  centerYNorm: number
  baseRNorm: number
  isMobileArch: boolean
}

function computeEclipseLayout(width: number, height: number): EclipseLayout {
  const safeW = Math.max(width, 1)
  const safeH = Math.max(height, 1)
  const minDim = Math.min(safeW, safeH)
  const aspect = safeW / safeH

  // Portrait / mobile (< 720px): sweeping celestial horizon crown above hero text
  if (safeW < 720) {
    const rPx = Math.max(safeW * 0.82, 295)
    const topArchY = Math.max(96, safeH * 0.14)
    const targetCenterFromTop = topArchY + rPx
    const centerYNorm = Math.max(
      -0.25,
      Math.min(0.56, 1 - targetCenterFromTop / safeH),
    )
    return {
      centerYNorm,
      baseRNorm: rPx / minDim,
      isMobileArch: true,
    }
  }

  // Tablet & desktop (>= 720px): full 360-degree optical eclipse framing centered text
  const tAspect = Math.max(0, Math.min(1, (aspect - 0.6) / 0.65))
  const smoothAspect = tAspect * tAspect * (3 - 2 * tAspect)
  const desiredR = 0.455 + (0.482 - 0.455) * smoothAspect

  const topClearPx = safeH < 740 ? 48 : 50
  const bottomClearPx = safeH < 740 ? 16 : 18
  const maxVertR = Math.max(
    0.3,
    (safeH - topClearPx - bottomClearPx) / (2 * minDim),
  )
  const maxHorizR = (safeW * 0.475) / minDim
  const baseRNorm = Math.min(desiredR, maxVertR, maxHorizR)

  const targetCenterFromTop =
    aspect < 1
      ? safeH * 0.505
      : Math.max(topClearPx + baseRNorm * minDim, safeH * 0.515)
  const centerYNorm = Math.max(
    0.42,
    Math.min(0.54, 1 - targetCenterFromTop / safeH),
  )

  return { centerYNorm, baseRNorm, isMobileArch: false }
}

interface SparkleRingCanvasProps {
  motionRef?: RefObject<EclipseMotionState>
}

const MAX_CANVAS_PX = 1280
const MAX_DPR = 1.25
const DEFAULT_ANGLE = 0.72
const SPARKLE_COUNT = 260

const QUAD_VERTEX_SRC = `#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
void main() {
  gl_Position = vec4(aPos, 0.0, 1.0);
}
`

const RING_FRAGMENT_SRC = `#version 300 es
precision highp float;

uniform vec2 uResolution;
uniform vec3 uRingLayout;
uniform float uTime;
uniform float uMouseAngle;
uniform float uHoverBoost;

out vec4 fragColor;

const float PI = 3.14159265359;
const float TAU = 6.28318530718;

const vec3 COL_CORE = vec3(0.957, 0.973, 1.0);
const vec3 COL_ICE = vec3(0.576, 0.773, 0.992);
const vec3 COL_DEEP = vec3(0.231, 0.510, 0.965);

vec3 mod289(vec3 x) {
  return x - floor(x * (1.0 / 289.0)) * 289.0;
}

vec2 mod289(vec2 x) {
  return x - floor(x * (1.0 / 289.0)) * 289.0;
}

vec3 permute(vec3 x) {
  return mod289(((x * 34.0) + 1.0) * x);
}

float snoise(vec2 v) {
  const vec4 C = vec4(
    0.211324865405187,
    0.366025403784439,
    -0.577350269189626,
    0.024390243902439
  );
  vec2 i = floor(v + dot(v, C.yy));
  vec2 x0 = v - i + dot(i, C.xx);
  vec2 i1 = x0.x > x0.y ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
  vec4 x12 = x0.xyxy + C.xxzz;
  x12.xy -= i1;
  i = mod289(i);
  vec3 p = permute(
    permute(i.y + vec3(0.0, i1.y, 1.0)) + i.x + vec3(0.0, i1.x, 1.0)
  );
  vec3 m = max(
    0.5 - vec3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)),
    0.0
  );
  m = m * m;
  m = m * m;
  vec3 x = 2.0 * fract(p * C.www) - 1.0;
  vec3 h = abs(x) - 0.5;
  vec3 ox = floor(x + 0.5);
  vec3 a0 = x - ox;
  m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
  vec3 g;
  g.x = a0.x * x0.x + h.x * x0.y;
  g.yz = a0.yz * x12.xz + h.yz * x12.yw;
  return 130.0 * dot(m, g);
}

float fbm(vec2 p) {
  float val = 0.0;
  float amp = 0.5;
  mat2 rot = mat2(0.8, 0.6, -0.6, 0.8);
  for (int i = 0; i < 3; i++) {
    val += amp * snoise(p);
    p = rot * p * 2.03 + vec2(17.1, 31.7);
    amp *= 0.5;
  }
  return val;
}

void main() {
  vec2 res = max(uResolution, vec2(1.0));
  float minDim = min(res.x, res.y);
  float px = 1.0 / minDim;

  vec2 center = vec2(res.x * 0.5, res.y * uRingLayout.x);
  vec2 p = (gl_FragCoord.xy - center) / minDim;

  float r = length(p);
  float angle = atan(p.y, p.x);
  vec2 ringDir = r > 1e-4 ? p / r : vec2(1.0, 0.0);

  // Adaptive optical circle radius framing headline and buttons cleanly
  float baseR = uRingLayout.y;
  float isMobileArch = uRingLayout.z;
  float breathe = 1.0 + 0.005 * sin(uTime * 0.95);
  float R = baseR * breathe * (1.0 - 0.015 * uHoverBoost);

  // Ring materializes as scattered sparkle shards converge (1.0s -> 2.75s)
  float formT = clamp((uTime - 0.95) / 1.85, 0.0, 1.0);
  float formEase = 1.0 - pow(1.0 - formT, 3.0);
  float fusionFlash = sin(clamp((uTime - 1.55) / 1.25, 0.0, 1.0) * PI);

  float angDiff = atan(sin(angle - uMouseAngle), cos(angle - uMouseAngle));
  float absAng = abs(angDiff);
  float sweepFront = formEase * (PI + 0.55);
  float ringReveal =
    (1.0 - smoothstep(sweepFront - 0.55, sweepFront + 0.14, absAng)) *
    smoothstep(0.0, 0.25, formT);
  float coronaReveal = smoothstep(0.1, 0.95, formEase) * ringReveal;

  // Asymmetric crescent falloff continuously revolving or tracking cursor
  float facing = 0.5 + 0.5 * cos(angDiff);
  float crescent = pow(facing, 1.75);
  float glint = pow(facing, 8.5);
  float backRim = pow(1.0 - facing, 4.8) * mix(0.16, 0.04, isMobileArch);

  // Mathematically pure optical circle core with zero radial wobble
  float d = r - R;

  // Precision thin core (2px-4px) with fusion bloom when shards lock in
  float coreHalfW =
    mix(1.05, 2.25, crescent) * px * (1.0 + 0.14 * uHoverBoost + 0.3 * fusionFlash);
  float core = exp(-(d * d) / max(coreHalfW * coreHalfW, 1e-8));
  float coreWeight =
    (mix(0.18, 0.08, isMobileArch) + 0.84 * crescent + backRim) *
    (1.0 + 0.25 * uHoverBoost + 0.3 * fusionFlash);

  // Primary traveling orbital comet arc gliding cleanly along the pure circle
  float pulseWeight = mix(1.0, 0.28 + 0.72 * facing, isMobileArch);
  float pulseA = mod(angle - uTime * 0.78 + PI, TAU) - PI;
  float pulseTail = exp(-max(0.0, -pulseA) * 2.1) * smoothstep(0.28, -0.02, pulseA);
  float pulseHead = exp(-(pulseA * pulseA) / 0.032);
  float rimPulse =
    (pulseHead * 0.9 + pulseTail * 0.45) *
    exp(-(d * d) / max((3.2 * px) * (3.2 * px), 1e-8)) *
    formEase *
    pulseWeight;

  // Secondary subtle harmonic pulse on opposite side
  float pulse2A = mod(angle + uTime * 0.46 + 1.4 + PI, TAU) - PI;
  float pulse2 =
    exp(-(pulse2A * pulse2A) / 0.045) *
    exp(-(d * d) / max((2.4 * px) * (2.4 * px), 1e-8)) *
    0.46 *
    formEase *
    pulseWeight;

  // Inner lunar glow and diffuse outer atmospheric corona with silky fBM plasma
  float innerGlowW = (d > 0.0 ? 0.017 : 0.0085) * (0.76 + 0.48 * crescent);
  float innerGlow =
    exp(-abs(d) / innerGlowW) * (0.16 + 0.54 * crescent + 0.32 * glint);

  float coronaW =
    (d > 0.0 ? 0.082 : 0.024) * (1.0 + 0.3 * crescent + 0.24 * uHoverBoost);
  float outerOnly = smoothstep(-0.002, 0.02, d);
  float plasma = mix(
    1.0,
    0.72 + 0.38 * fbm(ringDir * 3.0 + vec2(-uTime * 0.26, uTime * 0.2) + d * 4.8),
    outerOnly
  );
  float outerCorona =
    exp(-(d * d) / (coronaW * coronaW)) *
    plasma *
    (0.09 + 0.48 * crescent) *
    (1.0 + 0.38 * uHoverBoost + 0.26 * fusionFlash);

  // Outer concentric 1px ghost orbit with counter-rotating silver spark
  float dGhost = r - R * mix(1.09, 1.065, isMobileArch);
  float ghostW = 0.85 * px;
  float ghostLine = exp(-(dGhost * dGhost) / max(ghostW * ghostW, 1e-8));
  float ghostArc = 0.16 + 0.84 * pow(facing, 1.3);
  float ghostSparkA = mod(angle + uTime * 0.52 + PI, TAU) - PI;
  float ghostSpark =
    exp(-(ghostSparkA * ghostSparkA) / 0.05) *
    exp(-(dGhost * dGhost) / max((2.5 * px) * (2.5 * px), 1e-8)) *
    0.72 *
    pulseWeight;
  float ghostReveal = smoothstep(0.25, 1.0, formEase) * ringReveal;

  vec3 col = vec3(0.0);
  col += mix(COL_DEEP, COL_ICE, 0.44 + 0.34 * crescent) * outerCorona * coronaReveal * 0.72;
  col += mix(COL_ICE, COL_CORE, 0.42 * crescent + 0.42 * glint) * innerGlow * ringReveal * 0.58;
  col += mix(COL_ICE, COL_CORE, 0.55 + 0.45 * crescent) * core * coreWeight * ringReveal * 1.1;
  col += COL_CORE * glint * core * ringReveal * (0.48 + 0.28 * uHoverBoost);
  col += mix(COL_ICE, COL_CORE, 0.74) * (rimPulse + pulse2) * (0.72 + 0.24 * uHoverBoost);
  col += mix(COL_ICE, COL_CORE, 0.54) * (ghostLine * ghostArc * (0.16 + 0.08 * uHoverBoost) + ghostSpark) * ghostReveal;

  float uvX = gl_FragCoord.x / res.x;
  float uvY = gl_FragCoord.y / res.y;
  float horizFade = smoothstep(0.0, 0.015, uvX) * smoothstep(1.0, 0.985, uvX);
  float topFade = smoothstep(1.0, 0.955, uvY);
  float bottomFade = smoothstep(0.0, 0.065, uvY);
  float edgeOut = mix(1.04, 1.62, isMobileArch);
  float edgeIn = mix(0.72, 1.08, isMobileArch);
  float edgeFade = smoothstep(edgeOut, edgeIn, length(p * vec2(0.72, 0.88)));
  col *= horizFade * topFade * bottomFade * edgeFade;

  col = clamp(col / (1.0 + col * 0.16), 0.0, 1.0);
  float alpha = max(col.r, max(col.g, col.b));
  fragColor = vec4(col, alpha);
}
`

const SPARKLE_VERTEX_SRC = `#version 300 es
precision highp float;

// aSeed: (startOffsetX, startOffsetY, targetAngle, delaySec)
layout(location = 0) in vec4 aSeed;
// aMeta: (baseSizePx, orbitSpeed, twinklePhase, flags: <0.5 fuse-out, >=0.5 keep-orbiting)
layout(location = 1) in vec4 aMeta;

uniform vec2 uResolution;
uniform vec3 uRingLayout;
uniform float uTime;
uniform float uHoverBoost;

out float vAlpha;
out float vTint;
out float vSpin;

const float TAU = 6.28318530718;

void main() {
  vec2 res = max(uResolution, vec2(1.0));
  float minDim = min(res.x, res.y);
  vec2 center = vec2(res.x * 0.5, res.y * uRingLayout.x);

  float baseR = uRingLayout.y;
  float isMobileArch = uRingLayout.z;
  float breathe = 1.0 + 0.005 * sin(uTime * 0.95);
  float R = baseR * breathe * (1.0 - 0.015 * uHoverBoost);

  float delay = aSeed.w;
  float gatherDur = 1.65 + fract(aMeta.z * 3.17) * 0.65;
  float prog = clamp((uTime - delay) / gatherDur, 0.0, 1.0);
  // Smooth quintic spring convergence like scattered glass/stardust snapping into orbit
  float ease = 1.0 - pow(1.0 - prog, 4.0);

  // Spiral swirl angle during gather so shards sweep gracefully instead of moving in stiff straight lines
  float swirl = (1.0 - ease) * (1.15 * sign(aMeta.y));
  float targetA = aSeed.z + uTime * aMeta.y;
  float curA = targetA + swirl;

  // Radial band around the ring once converged
  float isKeeper = step(0.5, aMeta.w);
  float radialJitter = (fract(aMeta.z * 7.13) - 0.45) * mix(0.012, 0.048, isKeeper);
  float radialWave = sin(uTime * (1.15 + abs(aMeta.y) * 2.5) + aMeta.z * TAU) * 0.009 * isKeeper;
  float finalR = R * (1.0 + radialJitter + radialWave);

  vec2 targetPos = vec2(cos(curA), sin(curA)) * finalR;

  // Scattered initial shard position scaled proportionally to ring span
  float scatterScale = mix(1.0, R / 0.46, isMobileArch);
  vec2 startPos = aSeed.xy * scatterScale;
  // Add subtle ambient float while waiting to launch
  startPos += vec2(sin(uTime * 0.9 + aMeta.z * TAU), cos(uTime * 0.8 + aSeed.z)) * 0.012 * (1.0 - ease);

  vec2 posNorm = mix(startPos, targetPos, ease);
  vec2 posPx = center + posNorm * minDim;
  vec2 ndc = (posPx / res) * 2.0 - 1.0;

  gl_Position = vec4(ndc, 0.0, 1.0);

  // Twinkle and visibility envelope:
  // 1) All 260 shards illuminate brightly during scatter -> converge -> fusion flash
  // 2) Non-keepers dissolve smoothly into the ring core after locking on
  // 3) ~85 keeper sparkles continue orbiting and twinkling indefinitely along the living ring
  float appear = smoothstep(0.0, 0.16, prog);
  float fusionBurst = exp(-pow((prog - 0.92) / 0.11, 2.0));
  float fadeAfterFuse = mix(1.0 - smoothstep(0.86, 1.0, clamp((uTime - (delay + gatherDur - 0.15)) / 0.65, 0.0, 1.0)), 0.85, isKeeper);
  float twinkle = 0.55 + 0.45 * sin(uTime * (3.1 + fract(aMeta.z * 5.3) * 3.4) + aMeta.z * TAU);

  float uvY = posPx.y / res.y;
  float frameMask = smoothstep(1.0, 0.955, uvY) * smoothstep(0.0, 0.065, uvY);

  vAlpha = appear * fadeAfterFuse * twinkle * (0.78 + 0.55 * fusionBurst + 0.25 * uHoverBoost) * frameMask;
  vTint = fract(aMeta.z * 11.7);
  vSpin = uTime * (0.9 + fract(aMeta.z * 4.1)) + aMeta.z * TAU;

  float scaleFactor = minDim / 720.0;
  float sizeBoost = 1.0 + 0.55 * fusionBurst + 0.18 * uHoverBoost;
  gl_PointSize = clamp(aMeta.x * scaleFactor * sizeBoost, 2.5, 22.0);
}
`

const SPARKLE_FRAGMENT_SRC = `#version 300 es
precision highp float;

in float vAlpha;
in float vTint;
in float vSpin;

out vec4 fragColor;

const vec3 COL_CORE = vec3(0.97, 0.985, 1.0);
const vec3 COL_ICE = vec3(0.576, 0.773, 0.992);

void main() {
  if (vAlpha <= 0.004) discard;
  vec2 uv = gl_PointCoord * 2.0 - 1.0;

  // Rotate each sparkle shard subtly for organic crystal shimmer
  float cs = cos(vSpin * 0.35);
  float sn = sin(vSpin * 0.35);
  vec2 p = vec2(uv.x * cs - uv.y * sn, uv.x * sn + uv.y * cs);

  float r = length(p);
  if (r > 1.0) discard;

  // Crisp 4-point celestial diamond star + bright specular core
  float core = exp(-r * r * 14.0);
  float spikeH = exp(-abs(p.y) * 14.0) * exp(-abs(p.x) * 3.2);
  float spikeV = exp(-abs(p.x) * 14.0) * exp(-abs(p.y) * 3.2);
  float diamond = (spikeH + spikeV) * 0.72;
  float halo = exp(-r * r * 3.8) * 0.32;

  float intensity = (core * 1.15 + diamond + halo) * vAlpha;
  vec3 tint = mix(COL_CORE, COL_ICE, vTint * 0.65);
  vec3 col = mix(tint, COL_CORE, clamp(core, 0.0, 1.0)) * intensity;
  float alpha = clamp(max(col.r, max(col.g, col.b)), 0.0, 1.0);
  fragColor = vec4(col, alpha);
}
`

function compileShader(
  gl: WebGL2RenderingContext,
  type: number,
  source: string,
): WebGLShader | null {
  const shader = gl.createShader(type)
  if (!shader) return null
  gl.shaderSource(shader, source)
  gl.compileShader(shader)
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    gl.deleteShader(shader)
    return null
  }
  return shader
}

function createProgram(
  gl: WebGL2RenderingContext,
  vertSrc: string,
  fragSrc: string,
): WebGLProgram | null {
  const vert = compileShader(gl, gl.VERTEX_SHADER, vertSrc)
  if (!vert) return null
  const frag = compileShader(gl, gl.FRAGMENT_SHADER, fragSrc)
  if (!frag) {
    gl.deleteShader(vert)
    return null
  }
  const program = gl.createProgram()
  if (!program) {
    gl.deleteShader(vert)
    gl.deleteShader(frag)
    return null
  }
  gl.attachShader(program, vert)
  gl.attachShader(program, frag)
  gl.linkProgram(program)
  gl.deleteShader(vert)
  gl.deleteShader(frag)
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    gl.deleteProgram(program)
    return null
  }
  return program
}

function buildSparkleAttributes(): Float32Array {
  // Deterministic PRNG so layout is consistently balanced on every load
  let seed = 0x5f3759df
  const nextRand = () => {
    seed = (seed * 1664525 + 1013904223) >>> 0
    return seed / 4294967296
  }

  // 8 floats per particle: aSeed(4) + aMeta(4)
  const data = new Float32Array(SPARKLE_COUNT * 8)
  for (let i = 0; i < SPARKLE_COUNT; i++) {
    const base = i * 8
    const targetAngle = (i / SPARKLE_COUNT) * Math.PI * 2 + (nextRand() - 0.5) * 0.18
    // Scatter shards widely: outer constellation ring + inner starburst dispersion
    const fromInner = nextRand() < 0.28
    const scatterRadius = fromInner
      ? 0.06 + nextRand() * 0.28
      : 0.58 + nextRand() * 0.54
    const scatterAngle = targetAngle + (nextRand() - 0.5) * 1.45
    const startX = Math.cos(scatterAngle) * scatterRadius * (1.05 + nextRand() * 0.22)
    const startY = Math.sin(scatterAngle) * scatterRadius * (0.92 + nextRand() * 0.16)
    const delay = nextRand() * 0.62

    const isKeeper = i % 3 === 0 ? 1 : 0
    const baseSize = isKeeper
      ? 5.5 + nextRand() * 6.5
      : 4.5 + nextRand() * 8.5
    const dir = nextRand() < 0.72 ? -1 : 1
    const orbitSpeed = dir * (0.14 + nextRand() * 0.24)
    const twinklePhase = nextRand()

    data[base] = startX
    data[base + 1] = startY
    data[base + 2] = targetAngle
    data[base + 3] = delay
    data[base + 4] = baseSize
    data[base + 5] = orbitSpeed
    data[base + 6] = twinklePhase
    data[base + 7] = isKeeper
  }
  return data
}

export function SparkleRingCanvas({ motionRef }: SparkleRingCanvasProps) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const [useFallback, setUseFallback] = useState(() => {
    if (typeof window === 'undefined') return false
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches
  })

  useEffect(() => {
    const motionQuery = window.matchMedia('(prefers-reduced-motion: reduce)')
    const syncReducedMotion = (event: MediaQueryListEvent) => {
      setUseFallback(event.matches)
    }
    motionQuery.addEventListener('change', syncReducedMotion)

    if (useFallback || motionQuery.matches) {
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const canvas = canvasRef.current
    if (!canvas) {
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const gl = canvas.getContext('webgl2', {
      alpha: true,
      antialias: false,
      depth: false,
      stencil: false,
      premultipliedAlpha: true,
      powerPreference: 'high-performance',
    })

    if (!gl || gl.isContextLost()) {
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const ringProgram = createProgram(gl, QUAD_VERTEX_SRC, RING_FRAGMENT_SRC)
    const sparkleProgram = createProgram(gl, SPARKLE_VERTEX_SRC, SPARKLE_FRAGMENT_SRC)
    if (!ringProgram || !sparkleProgram) {
      if (ringProgram) gl.deleteProgram(ringProgram)
      if (sparkleProgram) gl.deleteProgram(sparkleProgram)
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const quadVao = gl.createVertexArray()
    const quadVbo = gl.createBuffer()
    const sparkleVao = gl.createVertexArray()
    const sparkleVbo = gl.createBuffer()
    if (!quadVao || !quadVbo || !sparkleVao || !sparkleVbo) {
      if (quadVao) gl.deleteVertexArray(quadVao)
      if (quadVbo) gl.deleteBuffer(quadVbo)
      if (sparkleVao) gl.deleteVertexArray(sparkleVao)
      if (sparkleVbo) gl.deleteBuffer(sparkleVbo)
      gl.deleteProgram(ringProgram)
      gl.deleteProgram(sparkleProgram)
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    // Fullscreen quad VAO
    gl.bindVertexArray(quadVao)
    gl.bindBuffer(gl.ARRAY_BUFFER, quadVbo)
    gl.bufferData(
      gl.ARRAY_BUFFER,
      new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]),
      gl.STATIC_DRAW,
    )
    gl.enableVertexAttribArray(0)
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0)

    // Static GPU-resident sparkle shards VAO (zero per-frame uploads)
    gl.bindVertexArray(sparkleVao)
    gl.bindBuffer(gl.ARRAY_BUFFER, sparkleVbo)
    gl.bufferData(gl.ARRAY_BUFFER, buildSparkleAttributes(), gl.STATIC_DRAW)
    gl.enableVertexAttribArray(0)
    gl.vertexAttribPointer(0, 4, gl.FLOAT, false, 32, 0)
    gl.enableVertexAttribArray(1)
    gl.vertexAttribPointer(1, 4, gl.FLOAT, false, 32, 16)
    gl.bindVertexArray(null)

    const rRes = gl.getUniformLocation(ringProgram, 'uResolution')
    const rLayout = gl.getUniformLocation(ringProgram, 'uRingLayout')
    const rTime = gl.getUniformLocation(ringProgram, 'uTime')
    const rMouse = gl.getUniformLocation(ringProgram, 'uMouseAngle')
    const rHover = gl.getUniformLocation(ringProgram, 'uHoverBoost')

    const sRes = gl.getUniformLocation(sparkleProgram, 'uResolution')
    const sLayout = gl.getUniformLocation(sparkleProgram, 'uRingLayout')
    const sTime = gl.getUniformLocation(sparkleProgram, 'uTime')
    const sHover = gl.getUniformLocation(sparkleProgram, 'uHoverBoost')

    gl.disable(gl.DEPTH_TEST)
    gl.clearColor(0, 0, 0, 0)

    let bufW = 0
    let bufH = 0
    let centerYNorm = 0.48
    let baseRNorm = 0.44
    let isMobileArch = false
    let isVisible = true
    let isPageVisible = !document.hidden
    let isContextLost = false
    let rafId = 0
    let startTime = performance.now()
    let lastFrameTime = startTime
    let pausedAt = 0
    let currentAngle = DEFAULT_ANGLE
    let currentHover = 0

    const updateSize = () => {
      if (isContextLost) return
      const rect = canvas.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const layout = computeEclipseLayout(rect.width, rect.height)
      centerYNorm = layout.centerYNorm
      baseRNorm = layout.baseRNorm
      if (layout.isMobileArch !== isMobileArch) {
        isMobileArch = layout.isMobileArch
        if (isMobileArch) {
          currentAngle = Math.PI * 0.5
        }
      }
      if (motionRef?.current) {
        motionRef.current.centerYNorm = layout.centerYNorm
      }

      const dpr = Math.min(window.devicePixelRatio || 1, MAX_DPR)
      const rawW = rect.width * dpr
      const rawH = rect.height * dpr
      const clampScale = Math.min(1, MAX_CANVAS_PX / Math.max(rawW, rawH))
      const nextW = Math.max(1, Math.min(MAX_CANVAS_PX, Math.round(rawW * clampScale)))
      const nextH = Math.max(1, Math.min(MAX_CANVAS_PX, Math.round(rawH * clampScale)))
      if (nextW === bufW && nextH === bufH) return
      bufW = nextW
      bufH = nextH
      canvas.width = bufW
      canvas.height = bufH
      gl.viewport(0, 0, bufW, bufH)
    }

    const renderFrame = (now: number) => {
      rafId = 0
      if (!isVisible || !isPageVisible || isContextLost) return
      if (bufW === 0 || bufH === 0) {
        rafId = window.requestAnimationFrame(renderFrame)
        return
      }

      const dt = Math.min(0.05, Math.max(0.001, (now - lastFrameTime) / 1000))
      lastFrameTime = now
      const elapsed = (now - startTime) / 1000

      const motion = motionRef?.current
      // Smooth 360-degree revolution on desktop; graceful crowning horizon arc on mobile
      const idleAngle = isMobileArch
        ? Math.PI * 0.5 + Math.sin(elapsed * 0.45) * 0.55
        : DEFAULT_ANGLE - elapsed * 0.42
      const targetAngle = motion?.pointerActive ? motion.targetAngle : idleAngle
      let angleDelta = targetAngle - currentAngle
      while (angleDelta > Math.PI) angleDelta -= Math.PI * 2
      while (angleDelta < -Math.PI) angleDelta += Math.PI * 2
      currentAngle += angleDelta * (1 - Math.exp(-dt * 5.2))

      const targetHover = motion ? motion.hoverBoost : 0
      currentHover += (targetHover - currentHover) * (1 - Math.exp(-dt * 6.5))

      gl.clear(gl.COLOR_BUFFER_BIT)

      const archFlag = isMobileArch ? 1 : 0

      // Pass 1: Living Celestial Eclipse Ring
      gl.disable(gl.BLEND)
      gl.useProgram(ringProgram)
      gl.bindVertexArray(quadVao)
      gl.uniform2f(rRes, bufW, bufH)
      gl.uniform3f(rLayout, centerYNorm, baseRNorm, archFlag)
      gl.uniform1f(rTime, elapsed)
      gl.uniform1f(rMouse, currentAngle)
      gl.uniform1f(rHover, currentHover)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)

      // Pass 2: 260 GPU 4-point diamond sparkle shards (scatter -> fuse -> living orbit)
      gl.enable(gl.BLEND)
      gl.blendFunc(gl.ONE, gl.ONE)
      gl.useProgram(sparkleProgram)
      gl.bindVertexArray(sparkleVao)
      gl.uniform2f(sRes, bufW, bufH)
      gl.uniform3f(sLayout, centerYNorm, baseRNorm, archFlag)
      gl.uniform1f(sTime, elapsed)
      gl.uniform1f(sHover, currentHover)
      gl.drawArrays(gl.POINTS, 0, SPARKLE_COUNT)

      rafId = window.requestAnimationFrame(renderFrame)
    }

    const stopLoop = () => {
      if (rafId !== 0) {
        window.cancelAnimationFrame(rafId)
        rafId = 0
      }
      if (pausedAt === 0) {
        pausedAt = performance.now()
      }
    }

    const startLoop = () => {
      if (!isVisible || !isPageVisible || isContextLost || rafId !== 0) return
      if (pausedAt !== 0) {
        const now = performance.now()
        startTime += now - pausedAt
        lastFrameTime = now
        pausedAt = 0
      }
      rafId = window.requestAnimationFrame(renderFrame)
    }

    updateSize()

    const resizeObserver = new ResizeObserver(() => updateSize())
    resizeObserver.observe(canvas)

    const intersectionObserver = new IntersectionObserver(
      ([entry]) => {
        isVisible = entry?.isIntersecting ?? true
        if (isVisible) {
          startLoop()
        } else {
          stopLoop()
        }
      },
      { threshold: 0.01 },
    )
    intersectionObserver.observe(canvas)

    const handleVisibilityChange = () => {
      isPageVisible = !document.hidden
      if (isPageVisible) {
        startLoop()
      } else {
        stopLoop()
      }
    }
    document.addEventListener('visibilitychange', handleVisibilityChange)

    const handleContextLost = (event: Event) => {
      event.preventDefault()
      isContextLost = true
      stopLoop()
      if (canvas.isConnected) {
        setUseFallback(true)
      }
    }
    canvas.addEventListener('webglcontextlost', handleContextLost)

    startLoop()

    return () => {
      stopLoop()
      resizeObserver.disconnect()
      intersectionObserver.disconnect()
      document.removeEventListener('visibilitychange', handleVisibilityChange)
      canvas.removeEventListener('webglcontextlost', handleContextLost)
      motionQuery.removeEventListener('change', syncReducedMotion)

      if (!isContextLost) {
        gl.bindVertexArray(null)
        gl.bindBuffer(gl.ARRAY_BUFFER, null)
        gl.deleteBuffer(quadVbo)
        gl.deleteVertexArray(quadVao)
        gl.deleteBuffer(sparkleVbo)
        gl.deleteVertexArray(sparkleVao)
        gl.deleteProgram(ringProgram)
        gl.deleteProgram(sparkleProgram)
        queueMicrotask(() => {
          if (!canvas.isConnected) {
            gl.getExtension('WEBGL_lose_context')?.loseContext()
          }
        })
      }
    }
  }, [motionRef, useFallback])

  if (useFallback) {
    return (
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-0 flex items-start justify-center overflow-hidden select-none min-[720px]:items-center"
      >
        <div className="relative mt-[max(96px,14svh)] h-[max(590px,164vw)] w-[max(590px,164vw)] shrink-0 min-[720px]:mt-0 min-[720px]:translate-y-[1.5%] min-[720px]:h-[min(86vw,680px)] min-[720px]:w-[min(86vw,680px)] lg:h-[min(88vh,820px)] lg:w-[min(88vh,820px)] xl:h-[min(90vh,860px)] xl:w-[min(90vh,860px)]">
          <div className="eclipse-fallback-ghost absolute -inset-[8.5%]" />
          <div className="eclipse-fallback-ring absolute inset-0" />
          <div className="eclipse-fallback-crescent absolute inset-0 opacity-90" />
        </div>
      </div>
    )
  }

  return (
    <canvas
      ref={canvasRef}
      aria-hidden="true"
      className="pointer-events-none absolute inset-0 h-full w-full select-none"
    />
  )
}
