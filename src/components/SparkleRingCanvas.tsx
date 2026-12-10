import type { RefObject } from 'react'
import { useEffect, useRef, useState } from 'react'

export interface EclipseMotionState {
  mouseX: number
  pointerActive: boolean
  hoverBoost: number
}

interface HorizonLayout {
  apexYNorm: number
  radiusNorm: number
  isMobile: boolean
}

function computeHorizonLayout(width: number, height: number): HorizonLayout {
  const safeW = Math.max(width, 1)
  const safeH = Math.max(height, 1)
  const aspect = safeW / safeH
  const isMobile = safeW < 720

  // Concave astronomical twilight horizon arch centered far above the viewport top:
  // Mobile (< 720px): crowns at ~29.5% down so arch frames gracefully above the headline
  // Desktop / tablet (>= 720px): crowns at ~36.5% down (35.5% on short 720p laptops)
  const apexFromTop = isMobile ? 0.295 : safeH < 740 ? 0.355 : 0.368
  const apexYNorm = 1 - apexFromTop

  const tAspect = Math.max(0, Math.min(1, (aspect - 0.65) / 1.05))
  const smoothAspect = tAspect * tAspect * (3 - 2 * tAspect)
  const sagitta = isMobile ? 0.092 : 0.115 + (0.22 - 0.115) * smoothAspect

  const halfW = 0.5 * aspect
  const radiusNorm = (halfW * halfW + sagitta * sagitta) / (2 * sagitta)

  return { apexYNorm, radiusNorm, isMobile }
}

interface SparkleRingCanvasProps {
  motionRef?: RefObject<EclipseMotionState>
}

const MAX_CANVAS_PX = 1280
const MAX_DPR = 1.25

const QUAD_VERTEX_SRC = `#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
void main() {
  gl_Position = vec4(aPos, 0.0, 1.0);
}
`

const PORTAL_HORIZON_FRAGMENT_SRC = `#version 300 es
precision highp float;

uniform vec2 uResolution;
uniform vec3 uArchLayout;
uniform float uTime;
uniform float uMouseX;
uniform float uHoverBoost;

out vec4 fragColor;

const float TAU = 6.28318530718;

// Astronomical twilight palette: steel-sapphire slate mist warming to champagne-silver pearl
const vec3 COL_MIST_DEEP = vec3(0.055, 0.075, 0.122);
const vec3 COL_MIST_MID = vec3(0.165, 0.215, 0.305);
const vec3 COL_MIST_HIGH = vec3(0.395, 0.468, 0.585);
const vec3 COL_SILVER_ICE = vec3(0.663, 0.725, 0.816);
const vec3 COL_CHAMPAGNE = vec3(0.953, 0.918, 0.863);
const vec3 COL_PEARL_WARM = vec3(1.000, 0.980, 0.945);

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

vec2 hash22(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.xx + p3.yz) * p3.zy);
}

// Sparse ~45 pinpoint astronomical stars drifting gently upward inside the twilight mist
float pinpointStars(vec2 p, float dAbove, float t, float px, float apexProx) {
  float zoneMask = smoothstep(0.008, 0.052, dAbove) * smoothstep(0.46, 0.08, dAbove);
  if (zoneMask <= 0.001) return 0.0;

  // Two subtle tiled cellular layers for organic depth without looping over particles
  float sum = 0.0;

  vec2 uv1 = vec2(p.x, p.y - t * 0.011) * 14.5;
  vec2 id1 = floor(uv1);
  vec2 f1 = fract(uv1);
  vec2 rnd1 = hash22(id1 + 17.3);
  float active1 = step(0.62, hash12(id1 + 5.1));
  vec2 starPos1 = 0.18 + 0.64 * rnd1;
  float dist1 = length(f1 - starPos1) / 14.5;
  float r1 = (0.85 + rnd1.x * 0.65) * px;
  float tw1 = 0.48 + 0.52 * sin(t * (0.85 + rnd1.y * 1.35) + rnd1.x * TAU);
  sum += active1 * exp(-(dist1 * dist1) / max(r1 * r1, 1e-8)) * tw1 * 0.78;

  vec2 uv2 = vec2(p.x + 1.37, p.y - t * 0.007) * 21.0;
  vec2 id2 = floor(uv2);
  vec2 f2 = fract(uv2);
  vec2 rnd2 = hash22(id2 + 43.9);
  float active2 = step(0.76, hash12(id2 + 29.7));
  vec2 starPos2 = 0.2 + 0.6 * rnd2;
  float dist2 = length(f2 - starPos2) / 21.0;
  float r2 = (0.7 + rnd2.y * 0.48) * px;
  float tw2 = 0.45 + 0.55 * sin(t * (1.1 + rnd2.x * 1.5) + rnd2.y * TAU);
  sum += active2 * exp(-(dist2 * dist2) / max(r2 * r2, 1e-8)) * tw2 * 0.52;

  return sum * zoneMask * (0.55 + 0.65 * apexProx);
}

void main() {
  vec2 res = max(uResolution, vec2(1.0));
  float px = 1.0 / res.y;
  float aspect = res.x / res.y;
  float halfW = 0.5 * aspect;

  // Height-normalized screen coordinates: x in [-halfW, +halfW], y in [0, 1]
  vec2 p = vec2((gl_FragCoord.x - res.x * 0.5) / res.y, gl_FragCoord.y / res.y);

  float apexY = uArchLayout.x;
  float R = uArchLayout.y;
  float isMobile = uArchLayout.z;

  // Concave circle centered far above the viewport top edge
  vec2 archCenter = vec2(0.0, apexY + R);
  float distToCenter = length(p - archCenter);

  // Signed distance: d == 0 on rim, d > 0 in volumetric sky above, d < 0 in dark obsidian below
  float d = R - distToCenter;

  // Smooth ~1.1s entrance illumination sweep outward from center apex
  float revealT = clamp(uTime / 1.15, 0.0, 1.0);
  float revealEase = 1.0 - pow(1.0 - revealT, 3.0);
  float sweepSpan = revealEase * (halfW + 0.42);
  float revealMask =
    (1.0 - smoothstep(sweepSpan - 0.36, sweepSpan + 0.08, abs(p.x))) *
    smoothstep(0.0, 0.18, revealEase);

  // Slow astronomical breathing + smooth horizontal cursor tracking along the curved rim
  float breathe = 1.0 + 0.032 * sin(uTime * 0.62);
  float apexShiftX = uMouseX * 0.28 * halfW;
  float xFromApex = p.x - apexShiftX;

  float apexSpread = mix(0.24, 0.028, isMobile);
  float wideSpread = mix(0.75, 0.14, isMobile);
  float apexProx = exp(-(xFromApex * xFromApex) / max(apexSpread, 1e-4));
  float wingProx = exp(-(p.x * p.x) / max(wideSpread, 1e-4));

  // 1. Volumetric astronomical twilight atmosphere ABOVE the concave rim (d > 0)
  float aboveMask = smoothstep(-1.5 * px, 2.0 * px, d);
  float dAbove = max(0.0, d);

  // Smooth vertical twilight decay from glowing lower bowl up into deep zenith night
  float skyScale = mix(0.24, 0.17, isMobile) * (0.85 + 0.25 * (1.0 - wingProx));
  float bowlMist = exp(-dAbove / skyScale);
  float lowerMist = exp(-dAbove / mix(0.082, 0.062, isMobile));
  float apexBloom = exp(-dAbove / mix(0.115, 0.082, isMobile)) * apexProx;

  // Keep the top-center zenith calm and dark behind the floating obsidian pill navbar
  float zenithCanopy =
    1.0 -
    smoothstep(0.74, 0.99, p.y) *
      exp(-(p.x * p.x) / max(halfW * halfW * 0.55, 0.04)) *
      mix(0.78, 0.62, isMobile);

  // Subtle translucent atmospheric lip shelf right above the rim
  float rimShelf = exp(-pow(dAbove / (7.0 * px), 2.0)) * (0.28 + 0.22 * apexProx);

  vec3 mistCool = mix(COL_MIST_DEEP, COL_MIST_MID, smoothstep(0.0, 0.55, bowlMist));
  mistCool = mix(mistCool, COL_MIST_HIGH, smoothstep(0.2, 0.95, lowerMist) * 0.85);
  vec3 skyCol = mistCool * (0.28 + 0.72 * bowlMist) * zenithCanopy;
  skyCol += COL_SILVER_ICE * rimShelf * 0.42;
  skyCol +=
    mix(COL_SILVER_ICE, COL_CHAMPAGNE, 0.76) *
    apexBloom *
    (0.56 + 0.2 * uHoverBoost) *
    breathe *
    zenithCanopy;
  skyCol *= aboveMask;

  // 2. Razor-crisp ~2px luminous pearl-white rim curving cleanly along d == 0
  float rimHalfW = mix(1.45, 2.25, apexProx) * px * (1.0 + 0.1 * uHoverBoost);
  float rimCore = exp(-(d * d) / max(rimHalfW * rimHalfW, 1e-8));
  float rimGlowTight = exp(-abs(d) / (mix(4.2, 7.5, apexProx) * px));

  vec3 rimColor = mix(COL_SILVER_ICE, COL_PEARL_WARM, 0.35 + 0.65 * apexProx);
  float rimIntensity = (0.52 + 0.56 * apexProx) * (1.0 + 0.2 * uHoverBoost) * breathe;

  // 3. Restrained soft downward lunar bleed BELOW the rim (d < 0), fading well before headline
  float belowMask = 1.0 - smoothstep(-2.0 * px, 1.5 * px, d);
  float dBelow = max(0.0, -d);
  float bleedDecay = mix(0.032, 0.064, apexProx) * mix(1.0, 0.72, isMobile);
  float downBleed = exp(-dBelow / bleedDecay) * belowMask;
  // Tight cutoff ensures zero glow reaches the hero headline below
  float headlineGuard = 1.0 - smoothstep(mix(0.075, 0.048, isMobile), mix(0.19, 0.12, isMobile), dBelow);
  vec3 bleedColor = mix(COL_MIST_MID, COL_CHAMPAGNE, 0.18 + 0.55 * apexProx);
  vec3 belowCol =
    bleedColor *
    downBleed *
    headlineGuard *
    (0.16 + 0.26 * apexProx) *
    (1.0 + 0.22 * uHoverBoost) *
    breathe;

  // 4. Delicate pinpoint stars drifting softly upward inside the twilight sky
  float stars = pinpointStars(p, dAbove, uTime, px, apexProx) * zenithCanopy * aboveMask;
  vec3 starCol = mix(COL_SILVER_ICE, COL_PEARL_WARM, 0.35 + 0.55 * apexProx) * stars;

  vec3 col = skyCol + belowCol + rimColor * (rimCore * 1.15 + rimGlowTight * 0.32) * rimIntensity + starCol;
  col *= revealMask;

  // 5. Ultra-fine steady screen-space film-grain stipple strictly within lit twilight regions
  float skyLuma = max(col.r, max(col.g, col.b));
  float fineGrain = (hash12(floor(gl_FragCoord.xy)) - 0.5) * 0.052;
  float grainMask = smoothstep(0.015, 0.18, skyLuma) * (1.0 - smoothstep(0.75, 1.0, skyLuma));
  col = max(vec3(0.0), col + fineGrain * grainMask);

  // Soft filmic tone compression + valid premultiplied alpha seamlessly blending into #0b0d12
  col = clamp(col / (1.0 + col * 0.18), 0.0, 1.0);
  float alpha = max(col.r, max(col.g, col.b));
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
      failIfMajorPerformanceCaveat: true,
    })

    if (!gl || gl.isContextLost()) {
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const renderer = String(gl.getParameter(gl.RENDERER) ?? '')
    if (/swiftshader|llvmpipe|software|basic render/i.test(renderer)) {
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const program = createProgram(
      gl,
      QUAD_VERTEX_SRC,
      PORTAL_HORIZON_FRAGMENT_SRC,
    )
    if (!program) {
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const quadVao = gl.createVertexArray()
    const quadVbo = gl.createBuffer()
    if (!quadVao || !quadVbo) {
      if (quadVao) gl.deleteVertexArray(quadVao)
      if (quadVbo) gl.deleteBuffer(quadVbo)
      gl.deleteProgram(program)
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    gl.bindVertexArray(quadVao)
    gl.bindBuffer(gl.ARRAY_BUFFER, quadVbo)
    gl.bufferData(
      gl.ARRAY_BUFFER,
      new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]),
      gl.STATIC_DRAW,
    )
    gl.enableVertexAttribArray(0)
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0)
    gl.bindVertexArray(null)

    const uResolution = gl.getUniformLocation(program, 'uResolution')
    const uArchLayout = gl.getUniformLocation(program, 'uArchLayout')
    const uTime = gl.getUniformLocation(program, 'uTime')
    const uMouseX = gl.getUniformLocation(program, 'uMouseX')
    const uHoverBoost = gl.getUniformLocation(program, 'uHoverBoost')

    gl.disable(gl.DEPTH_TEST)
    gl.disable(gl.BLEND)
    gl.clearColor(0, 0, 0, 0)

    let bufW = 0
    let bufH = 0
    let apexYNorm = 0.632
    let radiusNorm = 1.9
    let isMobile = false
    let isVisible = true
    let isPageVisible = !document.hidden
    let isContextLost = false
    let rafId = 0
    let startTime = performance.now()
    let lastFrameTime = startTime
    let pausedAt = 0
    let currentMouseX = 0
    let currentHover = 0

    const updateSize = () => {
      if (isContextLost) return
      const rect = canvas.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const layout = computeHorizonLayout(rect.width, rect.height)
      apexYNorm = layout.apexYNorm
      radiusNorm = layout.radiusNorm
      isMobile = layout.isMobile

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
      const idleMouseX = Math.sin(elapsed * 0.26) * 0.08
      const targetMouseX = motion?.pointerActive ? motion.mouseX : idleMouseX
      currentMouseX += (targetMouseX - currentMouseX) * (1 - Math.exp(-dt * 4.5))

      const targetHover = motion ? motion.hoverBoost : 0
      currentHover += (targetHover - currentHover) * (1 - Math.exp(-dt * 6.0))

      gl.useProgram(program)
      gl.bindVertexArray(quadVao)
      gl.uniform2f(uResolution, bufW, bufH)
      gl.uniform3f(uArchLayout, apexYNorm, radiusNorm, isMobile ? 1 : 0)
      gl.uniform1f(uTime, elapsed)
      gl.uniform1f(uMouseX, currentMouseX)
      gl.uniform1f(uHoverBoost, currentHover)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)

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
        gl.deleteProgram(program)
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
        className="pointer-events-none absolute inset-0 overflow-hidden select-none"
      >
        <div className="absolute inset-x-0 top-0 h-[38%] bg-[radial-gradient(ellipse_78%_95%_at_50%_100%,rgba(243,234,220,0.34)_0%,rgba(94,113,143,0.28)_34%,rgba(38,51,74,0.16)_65%,transparent_100%)]" />
        <div className="absolute left-1/2 top-[29.5%] h-[680px] w-[680px] -translate-x-1/2 -translate-y-full rounded-full border-b-2 border-[#f3eadc]/90 min-[720px]:top-[36.5%] min-[720px]:h-[2400px] min-[720px]:w-[2400px]" />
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
