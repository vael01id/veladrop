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

  // Tablet & desktop (>= 720px): grand circular Celestial Ring framing dark center
  const tAspect = Math.max(0, Math.min(1, (aspect - 0.6) / 0.65))
  const smoothAspect = tAspect * tAspect * (3 - 2 * tAspect)
  const desiredR = 0.452 + (0.478 - 0.452) * smoothAspect

  const topClearPx = safeH < 740 ? 48 : 50
  const bottomClearPx = safeH < 740 ? 16 : 18
  const maxVertR = Math.max(
    0.3,
    (safeH - topClearPx - bottomClearPx) / (2 * minDim),
  )
  const maxHorizR = (safeW * 0.472) / minDim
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

const QUAD_VERTEX_SRC = `#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
void main() {
  gl_Position = vec4(aPos, 0.0, 1.0);
}
`

const FLUTED_RING_FRAGMENT_SRC = `#version 300 es
precision highp float;

uniform vec2 uResolution;
uniform vec3 uRingLayout;
uniform float uTime;
uniform float uMouseAngle;
uniform float uHoverBoost;

out vec4 fragColor;

const float PI = 3.14159265359;
const float TAU = 6.28318530718;

// 38-degree diagonal fluted optical glass basis:
// Rib walls run top-left to bottom-right; N_AXIS crosses perpendicular bottom-left to top-right
const vec2 N_AXIS = vec2(0.7880108, 0.6156615);
const vec2 T_AXIS = vec2(-0.6156615, 0.7880108);

// Vela cool optical palette: obsidian, deep sapphire, cobalt, arctic cyan, lunar ice-white
const vec3 COL_COBALT = vec3(0.114, 0.306, 0.847);
const vec3 COL_SAPPHIRE = vec3(0.231, 0.510, 0.965);
const vec3 COL_SKY = vec3(0.376, 0.647, 0.980);
const vec3 COL_CYAN = vec3(0.220, 0.741, 0.973);
const vec3 COL_CYAN_HI = vec3(0.404, 0.910, 0.976);
const vec3 COL_ICE = vec3(0.961, 0.973, 1.000);

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

// Screen-locked interleaved gradient noise for crisp risograph stipple without banding
float stippleNoise(vec2 fragCoord) {
  vec2 cell = floor(fragCoord);
  float ign = fract(52.9829189 * fract(dot(cell, vec2(0.06711056, 0.00583715))));
  float fine = hash12(cell + 13.7);
  float coarse = hash12(floor(cell * 0.5) + 41.3);
  return ign * 0.45 + fine * 0.35 + coarse * 0.2;
}

// Evaluate Vela's overarching circular Celestial Ring light field at a refracted coordinate
vec2 sampleVelaRing(
  vec2 q,
  float R,
  float t,
  float mouseAngle,
  float hoverBoost,
  float isMobileArch,
  float revealEase
) {
  float r = length(q);
  float ang = atan(q.y, q.x);
  float d = r - R;

  // Smooth ~1.3s sweeping lunar entrance illumination around the ring
  float angDiff = atan(sin(ang - mouseAngle), cos(ang - mouseAngle));
  float absAng = abs(angDiff);
  float sweepFront = revealEase * (PI + 0.65);
  float revealMask =
    (1.0 - smoothstep(sweepFront - 0.58, sweepFront + 0.12, absAng)) *
    smoothstep(0.0, 0.2, revealEase);

  // Continuous asymmetric orbital crescent with opposite rim echo
  float facing = 0.5 + 0.5 * cos(angDiff);
  float crescent = pow(facing, 1.35);
  float crestBoost = pow(facing, 4.4);
  float oppositeEcho = pow(1.0 - facing, 2.8) * mix(0.32, 0.05, isMobileArch);

  // Gentle travelling orbital lunar pulse
  float pulseAng = mod(ang - t * 0.52 + PI, TAU) - PI;
  float orbitalPulse = exp(-(pulseAng * pulseAng) / 0.16) * 0.28 * revealEase;

  float angularLight =
    (mix(0.28, 0.06, isMobileArch) + 0.78 * crescent + 0.36 * crestBoost + oppositeEcho + orbitalPulse) *
    (1.0 + 0.28 * hoverBoost) *
    revealMask;

  // Tight inward falloff preserves a pure dark obsidian interior aperture for text contrast;
  // Sculpted outward band gives diagonal glass ribs rich sapphire body and tapered blades
  float innerW = mix(0.026, 0.017, isMobileArch);
  float outerW = mix(0.098, 0.086, isMobileArch) * (0.86 + 0.34 * crescent + 0.18 * hoverBoost);
  float bodyW = d > 0.0 ? outerW : innerW;
  float ringBody = exp(-(d * d) / max(bodyW * bodyW, 1e-6));

  float coreW = mix(0.015, 0.013, isMobileArch) * (0.88 + 0.28 * crescent);
  float ringCore = exp(-(d * d) / max(coreW * coreW, 1e-6));

  // On mobile arch mode, suppress distant lower arc below the hero text
  float upperArchMask = mix(1.0, smoothstep(-0.12, 0.36, sin(ang)), isMobileArch);

  return vec2(ringCore * angularLight, ringBody * angularLight) * upperArchMask;
}

void main() {
  vec2 res = max(uResolution, vec2(1.0));
  float minDim = min(res.x, res.y);
  vec2 center = vec2(res.x * 0.5, res.y * uRingLayout.x);
  vec2 p = (gl_FragCoord.xy - center) / minDim;

  float baseR = uRingLayout.y;
  float isMobileArch = uRingLayout.z;
  float breathe = 1.0 + 0.004 * sin(uTime * 0.85);
  float R = baseR * breathe * (1.0 - 0.012 * uHoverBoost);

  // Smooth ~1.3s cinematic entrance reveal
  float revealT = clamp(uTime / 1.32, 0.0, 1.0);
  float revealEase = 1.0 - pow(1.0 - revealT, 3.0);

  // Bold architectural ~38-degree fluted glass rib pitch (~9.2 wide flutes across ring diameter)
  float u = dot(p, N_AXIS);
  float fluteW = mix((2.0 * R) / 9.2, 1.0 / 6.8, isMobileArch);
  float f = fract(u / fluteW);

  // Asymmetric curved-prism refraction bending Vela's circular ring into sculpted diagonal blades
  float lensSigned = pow(clamp(f, 0.0, 1.0), 0.76) - 0.52;
  float curveArch = (f - 0.5) * (f - 0.5) - 0.12;
  float cursorTilt = sin(uMouseAngle) * 0.05;
  vec2 refractBase =
    N_AXIS * (-(lensSigned + cursorTilt) * fluteW * 0.96) +
    T_AXIS * (((f - 0.5) * 0.78 + curveArch * 0.42) * fluteW);

  // Deep pitch-black shadow troughs between adjacent convex ribs + sharp glossy drop-off
  float troughLeft = smoothstep(0.05, 0.24, f);
  float troughRight = 1.0 - smoothstep(0.925, 0.988, f);
  float ribEnvelope = troughLeft * troughRight;

  // Screen-pixel-locked risograph film grain (steady, tactile, zero TV static flicker)
  float grain = stippleNoise(gl_FragCoord.xy);

  // Chromatic prism dispersion across 3 refracted samples (Ice-White / Sapphire / Arctic Cyan)
  float dispAmt = fluteW * (0.145 + 0.05 * uHoverBoost);
  vec2 sIce = sampleVelaRing(
    p + refractBase - N_AXIS * (dispAmt * 0.85),
    R,
    uTime,
    uMouseAngle,
    uHoverBoost,
    isMobileArch,
    revealEase
  );
  vec2 sSapphire = sampleVelaRing(
    p + refractBase,
    R,
    uTime,
    uMouseAngle,
    uHoverBoost,
    isMobileArch,
    revealEase
  );
  vec2 sCyan = sampleVelaRing(
    p + refractBase + N_AXIS * (dispAmt * 1.18),
    R,
    uTime,
    uMouseAngle,
    uHoverBoost,
    isMobileArch,
    revealEase
  );

  // Glossy specular ridge along convex flute crest + sharp arctic cyan dispersion lip
  float crestProfile = exp(-pow((f - 0.855) / 0.115, 2.0));
  float ridgeKnife = smoothstep(0.82, 0.915, f) * (1.0 - smoothstep(0.935, 0.986, f));
  float cyanEdge =
    exp(-pow((f - 0.19) / 0.135, 2.0)) * 0.95 +
    exp(-pow((f - 0.928) / 0.036, 2.0)) * 0.72;

  float bodyBase = sSapphire.y * ribEnvelope;
  float coreBase = sIce.x * (0.45 + 0.85 * crestProfile) * ribEnvelope;
  float cyanBase = sCyan.y * cyanEdge * ribEnvelope;
  float totalRaw = max(bodyBase, max(coreBase, cyanBase));

  // Dithered risograph grain strictly in mid/low optical falloff transitions
  float tailSide = 1.0 - smoothstep(0.18, 0.78, f);
  float falloffBand =
    smoothstep(0.012, 0.26, totalRaw) *
    (1.0 - smoothstep(0.36, 0.84, totalRaw));
  float stippleStrength = clamp(falloffBand * (0.74 + 0.34 * tailSide), 0.0, 0.96);
  float ditherMask = smoothstep(grain - 0.13, grain + 0.13, totalRaw * 1.24);
  float grainMod = mix(1.0, 0.22 + 1.28 * ditherMask, stippleStrength);

  // Fine stippled risograph scatter along the trailing edge into dark shadow troughs
  float mistDensity = clamp(sSapphire.y * (1.0 - smoothstep(0.0, 0.34, f)) * 0.95, 0.0, 1.0);
  float edgeMist = step(grain, mistDensity * 0.62) * mistDensity * 0.56;

  vec3 col = vec3(0.0);

  // 1. Lush deep cobalt-to-sapphire refracted flute body
  vec3 sapphireTone = mix(COL_COBALT, COL_SAPPHIRE, smoothstep(0.14, 0.74, f));
  sapphireTone = mix(sapphireTone, COL_SKY, smoothstep(0.55, 0.92, f) * 0.58);
  col += sapphireTone * (bodyBase * grainMod * 1.15 + edgeMist * 0.88);

  // 2. Crisp arctic cyan prism dispersion along opposite curved glass edge
  vec3 cyanTone = mix(COL_CYAN, COL_CYAN_HI, smoothstep(0.32, 0.92, sCyan.x + ridgeKnife * 0.5));
  col += cyanTone * cyanBase * mix(grainMod, 1.0, 0.35) * (0.98 + 0.24 * uHoverBoost);

  // 3. Smooth glossy lunar ice-white leading ridge on every flute crossing the ring
  float specularCrest = (coreBase * 0.88 + sIce.x * ridgeKnife * 0.98) * mix(grainMod, 1.0, 0.64);
  col += COL_ICE * specularCrest * (1.04 + 0.22 * uHoverBoost);

  // 4. Carve true pitch-black shadow valleys between adjacent glass ribs for crisp 3D depth
  float valleyCarve = smoothstep(0.025, 0.13, f) * (1.0 - smoothstep(0.955, 0.992, f));
  col *= valleyCarve;

  // Clean dark interior aperture guard so hero typography stays at 100% contrast
  float rRaw = length(p);
  float apertureClear = mix(
    smoothstep(R * 0.74, R * 0.88, rRaw),
    smoothstep(R * 0.88, R * 0.95, rRaw),
    isMobileArch
  );
  col *= apertureClear;

  // Soft viewport framing fade so edges and bottom melt cleanly into #0b0d12
  float uvX = gl_FragCoord.x / res.x;
  float uvY = gl_FragCoord.y / res.y;
  float horizFade = smoothstep(0.0, 0.025, uvX) * smoothstep(1.0, 0.975, uvX);
  float topFade = smoothstep(1.0, 0.935, uvY);
  float bottomFade = smoothstep(0.0, 0.085, uvY);
  float edgeOut = mix(1.08, 1.65, isMobileArch);
  float edgeIn = mix(0.76, 1.12, isMobileArch);
  float edgeFade = smoothstep(edgeOut, edgeIn, length(p * vec2(0.74, 0.9)));
  col *= horizFade * topFade * bottomFade * edgeFade;

  // Soft filmic tone compression + valid premultiplied alpha output
  col = clamp(col / (1.0 + col * 0.2), 0.0, 1.0);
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
    })

    if (!gl || gl.isContextLost()) {
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const ringProgram = createProgram(
      gl,
      QUAD_VERTEX_SRC,
      FLUTED_RING_FRAGMENT_SRC,
    )
    if (!ringProgram) {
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
      gl.deleteProgram(ringProgram)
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

    const uResolution = gl.getUniformLocation(ringProgram, 'uResolution')
    const uRingLayout = gl.getUniformLocation(ringProgram, 'uRingLayout')
    const uTime = gl.getUniformLocation(ringProgram, 'uTime')
    const uMouseAngle = gl.getUniformLocation(ringProgram, 'uMouseAngle')
    const uHoverBoost = gl.getUniformLocation(ringProgram, 'uHoverBoost')

    gl.disable(gl.DEPTH_TEST)
    gl.disable(gl.BLEND)
    gl.clearColor(0, 0, 0, 0)

    let bufW = 0
    let bufH = 0
    let centerYNorm = 0.48
    let baseRNorm = 0.45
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
      // Gentle continuous orbital crescent glide on desktop; horizon sweep on mobile
      const idleAngle = isMobileArch
        ? Math.PI * 0.5 + Math.sin(elapsed * 0.42) * 0.55
        : DEFAULT_ANGLE - elapsed * 0.28
      const targetAngle = motion?.pointerActive ? motion.targetAngle : idleAngle
      let angleDelta = targetAngle - currentAngle
      while (angleDelta > Math.PI) angleDelta -= Math.PI * 2
      while (angleDelta < -Math.PI) angleDelta += Math.PI * 2
      currentAngle += angleDelta * (1 - Math.exp(-dt * 4.8))

      const targetHover = motion ? motion.hoverBoost : 0
      currentHover += (targetHover - currentHover) * (1 - Math.exp(-dt * 6.2))

      gl.useProgram(ringProgram)
      gl.bindVertexArray(quadVao)
      gl.uniform2f(uResolution, bufW, bufH)
      gl.uniform3f(uRingLayout, centerYNorm, baseRNorm, isMobileArch ? 1 : 0)
      gl.uniform1f(uTime, elapsed)
      gl.uniform1f(uMouseAngle, currentAngle)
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
        gl.deleteProgram(ringProgram)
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
        <div className="absolute inset-0 bg-[repeating-linear-gradient(128deg,rgba(7,9,14,0.52)_0px,rgba(7,9,14,0.52)_10px,transparent_10px,transparent_72px)]" />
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
