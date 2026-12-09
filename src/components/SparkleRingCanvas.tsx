import type { RefObject } from 'react'
import { useEffect, useRef, useState } from 'react'

export interface EclipseMotionState {
  targetAngle: number
  pointerActive: boolean
  hoverBoost: number
}

interface SparkleRingCanvasProps {
  motionRef?: RefObject<EclipseMotionState>
}

const MAX_CANVAS_PX = 1280
const MAX_DPR = 1.25
const DEFAULT_ANGLE = 0.72

const VERTEX_SHADER_SRC = `#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
void main() {
  gl_Position = vec4(aPos, 0.0, 1.0);
}
`

const FRAGMENT_SHADER_SRC = `#version 300 es
precision highp float;

uniform vec2 uResolution;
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

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

float stardustBand(
  vec2 p,
  float R,
  float t,
  float ign,
  float orbitSpeed,
  float sectors,
  float seedOffset,
  float px
) {
  float rotA = -t * orbitSpeed;
  float cs = cos(rotA);
  float sn = sin(rotA);
  vec2 pr = vec2(p.x * cs - p.y * sn, p.x * sn + p.y * cs);
  float aNorm = mod(atan(pr.y, pr.x) + TAU, TAU);
  float secW = TAU / sectors;
  float baseIdx = floor(aNorm / secW);
  float sum = 0.0;

  for (int j = -1; j <= 1; j++) {
    float idx = mod(baseIdx + float(j) + sectors, sectors);
    float h1 = hash12(vec2(idx, seedOffset + 1.3));
    float h2 = hash12(vec2(idx, seedOffset + 7.9));
    float h3 = hash12(vec2(idx, seedOffset + 19.7));

    float starA = (idx + 0.16 + 0.68 * h1) * secW;
    float localT = clamp((t - h2 * 0.42) / 2.75, 0.0, 1.0);
    float easeIn = 1.0 - pow(1.0 - localT, 3.0);
    float startR = R * (1.26 + h3 * 0.34);
    float endR = R * (0.99 + h1 * 0.15);
    float starR = mix(startR, endR, easeIn);

    vec2 starPos = vec2(cos(starA), sin(starA)) * starR;
    float dist = length(pr - starPos);
    float dotW = (1.1 + h3 * 1.35) * px;
    float fleck = exp(-(dist * dist) / max(dotW * dotW, 1e-8));

    float isAmbient = step(0.56, h1);
    float fadeIn = smoothstep(0.0, 0.5, t - h2 * 0.32);
    float mergeFade = mix(1.0 - smoothstep(0.7, 1.0, localT), 0.55, isAmbient);
    float twinkle = 0.55 + 0.45 * sin(t * (1.35 + h2 * 2.1) + h3 * TAU);

    sum += fleck * fadeIn * mergeFade * twinkle * (0.48 + 0.34 * (1.0 - ign));
  }

  return sum;
}

void main() {
  vec2 res = max(uResolution, vec2(1.0));
  float minDim = min(res.x, res.y);
  float px = 1.0 / minDim;
  float aspect = res.x / res.y;

  // Slightly lowered optical center keeps clean clearance below the top navbar
  vec2 center = vec2(res.x * 0.5, res.y * 0.475);
  vec2 p = (gl_FragCoord.xy - center) / minDim;

  float r = length(p);
  float angle = atan(p.y, p.x);
  vec2 ringDir = r > 1e-4 ? p / r : vec2(1.0, 0.0);

  // Adaptive eclipse radius with subtle inward pull on primary CTA hover
  float baseR = mix(0.415, 0.362, smoothstep(0.65, 1.25, aspect));
  float R = baseR * (1.0 - 0.012 * uHoverBoost);

  // Smooth ~3.2s cinematic ignition sweep from specular crest
  float ign = clamp((uTime - 0.08) / 3.12, 0.0, 1.0);
  float ignEase = 1.0 - pow(1.0 - ign, 3.0);
  float angDiff = atan(sin(angle - uMouseAngle), cos(angle - uMouseAngle));
  float absAng = abs(angDiff);
  float sweepFront = ignEase * (PI + 0.48);
  float ringReveal = 1.0 - smoothstep(sweepFront - 0.38, sweepFront + 0.08, absAng);
  float coronaReveal = smoothstep(0.05, 0.92, ignEase) * ringReveal;

  // Asymmetric crescent falloff tracking cursor specular angle
  float facing = 0.5 + 0.5 * cos(angDiff);
  float crescent = pow(facing, 1.9);
  float glint = pow(facing, 9.5);
  float backRim = pow(1.0 - facing, 5.5) * 0.12;

  // Subtle organic 2D simplex/fBM plasma modulation along the eclipse rim
  float nMain = fbm(ringDir * 2.3 + vec2(uTime * 0.07, -uTime * 0.055));
  float nFine = snoise(ringDir * 5.2 - vec2(uTime * 0.13, uTime * 0.095));
  float organicR = R + (nMain * 0.0028 + nFine * 0.001) * (0.45 + 0.55 * crescent);
  float d = r - organicR;

  // Precision thin core (2px-4px) tapering gracefully to a hairline on the shadow side
  float coreHalfW = mix(1.05, 2.15, crescent) * px * (1.0 + 0.1 * uHoverBoost);
  float core = exp(-(d * d) / max(coreHalfW * coreHalfW, 1e-8));
  float coreWeight = (0.14 + 0.86 * crescent + backRim) * (1.0 + 0.24 * uHoverBoost);

  // Tight inner lunar glow + restrained outward atmospheric corona
  float innerGlowW = (d > 0.0 ? 0.014 : 0.0075) * (0.75 + 0.45 * crescent);
  float innerGlow =
    exp(-abs(d) / innerGlowW) * (0.16 + 0.52 * crescent + 0.28 * glint);

  float coronaW =
    (d > 0.0 ? 0.068 : 0.022) * (1.0 + 0.28 * crescent + 0.22 * uHoverBoost);
  float plasma =
    0.76 + 0.32 * fbm(ringDir * 3.0 + vec2(-uTime * 0.09, uTime * 0.065) + d * 5.5);
  float outerCorona =
    exp(-(d * d) / (coronaW * coronaW)) *
    plasma *
    (0.08 + 0.46 * crescent) *
    (1.0 + 0.36 * uHoverBoost);

  // Twin ignition sweep comet tips dissolving smoothly by 3.2s
  float sweepEnv = sin(ign * PI);
  float headDist = abs(absAng - min(sweepFront, PI));
  float headCore = exp(-(d * d) / max((4.2 * px) * (4.2 * px), 1e-8));
  float sweepTip = exp(-(headDist * headDist) / 0.042) * sweepEnv * headCore * 0.82;

  // Ultra-faint 1px concentric outer ghost hairline
  float dGhost = r - R * 1.115;
  float ghostW = 0.82 * px;
  float ghostLine = exp(-(dGhost * dGhost) / max(ghostW * ghostW, 1e-8));
  float ghostArc = 0.16 + 0.84 * pow(facing, 1.35);
  float ghostReveal = smoothstep(0.32, 1.0, ignEase) * ringReveal;

  // Subtle inward-drifting stardust flecks
  float dust =
    stardustBand(p, R, uTime, ign, 0.02, 34.0, 3.0, px) +
    stardustBand(p, R, uTime, ign, -0.014, 24.0, 29.0, px) * 0.72;
  dust *= 0.85 + 0.3 * uHoverBoost;

  // Compose lunar silver-ice core + restrained ice-blue atmospheric bloom
  vec3 col = vec3(0.0);
  col += mix(COL_DEEP, COL_ICE, 0.44 + 0.34 * crescent) * outerCorona * coronaReveal * 0.68;
  col += mix(COL_ICE, COL_CORE, 0.42 * crescent + 0.42 * glint) * innerGlow * ringReveal * 0.56;
  col += mix(COL_ICE, COL_CORE, 0.55 + 0.45 * crescent) * core * coreWeight * ringReveal * 1.08;
  col += COL_CORE * glint * core * ringReveal * (0.45 + 0.25 * uHoverBoost);
  col += COL_CORE * sweepTip;
  col += mix(COL_ICE, COL_CORE, 0.48) * ghostLine * ghostArc * ghostReveal * (0.14 + 0.07 * uHoverBoost);
  col += mix(COL_ICE, COL_CORE, 0.62) * dust * 0.62;

  // Soft viewport framing fade so top clears navbar and bottom melts into #0b0d12
  float uvY = gl_FragCoord.y / res.y;
  float topFade = smoothstep(0.99, 0.89, uvY);
  float bottomFade = smoothstep(0.0, 0.14, uvY);
  float edgeFade = smoothstep(0.76, 0.46, length(p * vec2(0.84, 1.0)));
  col *= topFade * bottomFade * edgeFade;

  // Soft tone roll-off + valid premultiplied alpha output
  col = clamp(col / (1.0 + col * 0.16), 0.0, 1.0);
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

function createProgram(gl: WebGL2RenderingContext): WebGLProgram | null {
  const vert = compileShader(gl, gl.VERTEX_SHADER, VERTEX_SHADER_SRC)
  if (!vert) return null
  const frag = compileShader(gl, gl.FRAGMENT_SHADER, FRAGMENT_SHADER_SRC)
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

    const program = createProgram(gl)
    if (!program) {
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    const vao = gl.createVertexArray()
    const vbo = gl.createBuffer()
    if (!vao || !vbo) {
      if (vao) gl.deleteVertexArray(vao)
      if (vbo) gl.deleteBuffer(vbo)
      gl.deleteProgram(program)
      gl.getExtension('WEBGL_lose_context')?.loseContext()
      setUseFallback(true)
      return () => {
        motionQuery.removeEventListener('change', syncReducedMotion)
      }
    }

    gl.bindVertexArray(vao)
    gl.bindBuffer(gl.ARRAY_BUFFER, vbo)
    gl.bufferData(
      gl.ARRAY_BUFFER,
      new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]),
      gl.STATIC_DRAW,
    )
    gl.enableVertexAttribArray(0)
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0)
    gl.bindVertexArray(null)

    const uResolution = gl.getUniformLocation(program, 'uResolution')
    const uTime = gl.getUniformLocation(program, 'uTime')
    const uMouseAngle = gl.getUniformLocation(program, 'uMouseAngle')
    const uHoverBoost = gl.getUniformLocation(program, 'uHoverBoost')

    gl.disable(gl.DEPTH_TEST)
    gl.disable(gl.BLEND)
    gl.clearColor(0, 0, 0, 0)

    let bufW = 0
    let bufH = 0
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
      const idleAngle = DEFAULT_ANGLE + Math.sin(elapsed * 0.18) * 0.24
      const targetAngle = motion?.pointerActive ? motion.targetAngle : idleAngle
      let angleDelta = targetAngle - currentAngle
      while (angleDelta > Math.PI) angleDelta -= Math.PI * 2
      while (angleDelta < -Math.PI) angleDelta += Math.PI * 2
      currentAngle += angleDelta * (1 - Math.exp(-dt * 5.2))

      const targetHover = motion ? motion.hoverBoost : 0
      currentHover += (targetHover - currentHover) * (1 - Math.exp(-dt * 6.5))

      gl.useProgram(program)
      gl.bindVertexArray(vao)
      gl.uniform2f(uResolution, bufW, bufH)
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
        gl.deleteBuffer(vbo)
        gl.deleteVertexArray(vao)
        gl.deleteProgram(program)
        // Release GPU context only on true DOM unmount (preserves React StrictMode remount)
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
        className="pointer-events-none absolute inset-0 flex items-center justify-center overflow-hidden select-none"
      >
        <div className="relative translate-y-[2.5%] h-[330px] w-[330px] sm:h-[520px] sm:w-[520px] lg:h-[600px] lg:w-[600px] xl:h-[660px] xl:w-[660px]">
          <div className="eclipse-fallback-ghost absolute -inset-[11.5%]" />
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
