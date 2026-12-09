import { useEffect, useRef } from 'react'

interface StarParticle {
  startNX: number
  startNY: number
  ringAngle: number
  swirlRadians: number
  cloudOffsetFactor: number
  finalOffsetFactor: number
  baseSize: number
  spriteIndex: number
  delay: number
  ambient: boolean
  ambientSpeed: number
  ambientWaveAmp: number
  ambientWaveFreq: number
  twinklePhase: number
  twinkleSpeed: number
  isSpark: boolean
}

const PARTICLE_COUNT = 680
const AMBIENT_COUNT = 165

const SPRITE_COLORS: ReadonlyArray<[string, string, string]> = [
  ['rgba(255, 255, 255, 1)', 'rgba(241, 245, 249, 0.52)', 'rgba(255, 255, 255, 0)'],
  ['rgba(239, 246, 255, 0.96)', 'rgba(219, 234, 254, 0.46)', 'rgba(191, 219, 254, 0)'],
  ['rgba(219, 234, 254, 0.92)', 'rgba(147, 197, 253, 0.42)', 'rgba(96, 165, 250, 0)'],
  ['rgba(191, 219, 254, 0.88)', 'rgba(96, 165, 250, 0.36)', 'rgba(59, 130, 246, 0)'],
]

function easeInOutQuint(t: number): number {
  return t < 0.5 ? 16 * t * t * t * t * t : 1 - Math.pow(-2 * t + 2, 5) / 2
}

function easeInOutSine(t: number): number {
  return -(Math.cos(Math.PI * t) - 1) / 2
}

function easeOutCubic(t: number): number {
  return 1 - Math.pow(1 - t, 3)
}

function createBokehSprites(): HTMLCanvasElement[] {
  return SPRITE_COLORS.map(([inner, mid, outer]) => {
    const sprite = document.createElement('canvas')
    sprite.width = 24
    sprite.height = 24
    const sCtx = sprite.getContext('2d')
    if (sCtx) {
      const grad = sCtx.createRadialGradient(12, 12, 0.5, 12, 12, 11.5)
      grad.addColorStop(0, inner)
      grad.addColorStop(0.24, mid)
      grad.addColorStop(1, outer)
      sCtx.fillStyle = grad
      sCtx.fillRect(0, 0, 24, 24)
    }
    return sprite
  })
}

function createParticles(): StarParticle[] {
  const particles: StarParticle[] = []

  for (let i = 0; i < PARTICLE_COUNT; i += 1) {
    const roll = Math.random()
    const spriteIndex = roll < 0.46 ? 0 : roll < 0.74 ? 1 : roll < 0.91 ? 2 : 3
    const isSpark = i % 14 === 0
    const baseSize = isSpark
      ? 4.2 + Math.random() * 2.2
      : 1.4 + Math.random() * 2.3

    const isOuterDrift = i % 7 === 0
    const swirlDir = i % 3 === 0 ? -1 : 1
    const ambient = i < AMBIENT_COUNT

    particles.push({
      startNX: (Math.random() - 0.5) * 0.98,
      startNY: (Math.random() - 0.5) * 0.82,
      ringAngle:
        (i / PARTICLE_COUNT) * Math.PI * 2 + (Math.random() - 0.5) * 0.22,
      swirlRadians: swirlDir * (0.42 + Math.random() * 0.78),
      cloudOffsetFactor: -0.07 + Math.pow(Math.random(), 1.3) * 0.36,
      finalOffsetFactor: ambient
        ? -0.045 + Math.random() * 0.145
        : -0.03 + Math.random() * 0.06,
      baseSize,
      spriteIndex,
      delay: Math.random() * 0.42 + (isOuterDrift ? 0.18 + Math.random() * 0.24 : 0),
      ambient,
      ambientSpeed: (i % 5 === 0 ? -1 : 1) * (0.045 + Math.random() * 0.085),
      ambientWaveAmp: 0.008 + Math.random() * 0.024,
      ambientWaveFreq: 2 + (i % 4),
      twinklePhase: Math.random() * Math.PI * 2,
      twinkleSpeed: 1.1 + Math.random() * 1.9,
      isSpark,
    })
  }

  return particles
}

export function SparkleRingCanvas() {
  const canvasRef = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    const ctx = canvas.getContext('2d')
    if (!ctx) return

    const sprites = createBokehSprites()
    const particles = createParticles()
    const prefersReducedMotion = window.matchMedia(
      '(prefers-reduced-motion: reduce)',
    ).matches

    let cssWidth = 0
    let cssHeight = 0
    let dpr = 1

    const updateSize = () => {
      const rect = canvas.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      dpr = Math.min(window.devicePixelRatio || 1, 2)
      cssWidth = rect.width
      cssHeight = rect.height
      canvas.width = Math.round(cssWidth * dpr)
      canvas.height = Math.round(cssHeight * dpr)
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    }

    updateSize()

    const resizeObserver = new ResizeObserver(() => updateSize())
    resizeObserver.observe(canvas)

    let rafId = 0
    const startTime = performance.now()

    const drawCometArc = (
      cx: number,
      cy: number,
      radius: number,
      headAngle: number,
      arcLen: number,
      alpha: number,
      lineWidth: number,
    ) => {
      const steps = 18
      for (let s = 0; s < steps; s += 1) {
        const f0 = s / steps
        const f1 = (s + 1) / steps
        const a0 = headAngle - arcLen * (1 - f0)
        const a1 = headAngle - arcLen * (1 - f1)
        const segAlpha = Math.pow(f1, 2.2) * alpha
        ctx.beginPath()
        ctx.arc(cx, cy, radius, a0, a1)
        ctx.strokeStyle = `rgba(226, 240, 255, ${segAlpha.toFixed(4)})`
        ctx.lineWidth = lineWidth * (0.35 + 0.65 * f1)
        ctx.lineCap = 'round'
        ctx.stroke()
      }
    }

    const renderFrame = (now: number) => {
      const elapsed = prefersReducedMotion ? 8 : (now - startTime) / 1000

      if (cssWidth > 0 && cssHeight > 0) {
        ctx.clearRect(0, 0, cssWidth, cssHeight)

        const cx = cssWidth / 2
        const cy = cssHeight / 2
        const ringRadius = (cssWidth * 5) / 18

        ctx.save()
        ctx.globalCompositeOperation = 'lighter'

        // Stage 3 -> 4 Ignition: twin luminous comet arcs gracefully tracing the circumference (2.1s -> 3.9s)
        if (!prefersReducedMotion && elapsed >= 2.1 && elapsed <= 4.1) {
          const ignT = Math.min(1, (elapsed - 2.1) / 1.8)
          const envelope = Math.sin(Math.min(1, (elapsed - 2.1) / 2.0) * Math.PI)
          const sweep = easeInOutSine(ignT) * Math.PI * 1.45
          const baseA = -Math.PI * 0.5 + sweep

          ctx.save()
          ctx.shadowColor = 'rgba(147, 197, 253, 0.75)'
          ctx.shadowBlur = 22
          drawCometArc(cx, cy, ringRadius, baseA, 0.85, envelope * 0.55, 6.5)
          drawCometArc(cx, cy, ringRadius, baseA + Math.PI, 0.85, envelope * 0.45, 5.5)
          ctx.restore()
        }

        // Eternal slow orbital comet glints gliding smoothly along the solid ring after ignition (3.4s+)
        if (!prefersReducedMotion && elapsed > 3.4) {
          const calmFade = Math.min(1, (elapsed - 3.4) / 1.4)
          const slowOrbit = (elapsed - 3.4) * 0.24
          ctx.save()
          ctx.shadowColor = 'rgba(191, 219, 254, 0.65)'
          ctx.shadowBlur = 16
          drawCometArc(cx, cy, ringRadius, slowOrbit - 0.6, 0.55, calmFade * 0.34, 4.2)
          drawCometArc(
            cx,
            cy,
            ringRadius,
            -slowOrbit * 0.65 + 2.4,
            0.42,
            calmFade * 0.22,
            3.2,
          )
          ctx.restore()
        }

        // Particles: slow, velvety 4-stage celestial condensation & eternal orbit
        for (let i = 0; i < particles.length; i += 1) {
          const p = particles[i]
          const t = elapsed - p.delay
          if (t < 0) continue

          const twinkle =
            0.55 + 0.45 * Math.sin(elapsed * p.twinkleSpeed + p.twinklePhase)

          const startX = cx + p.startNX * cssWidth * 0.92
          const startY = cy + p.startNY * cssHeight * 0.84
          const startDist = Math.hypot(startX - cx, startY - cy)
          const startAngle = Math.atan2(startY - cy, startX - cx)

          const cloudR = ringRadius * (1 + p.cloudOffsetFactor)
          const cloudAngle = p.ringAngle + p.swirlRadians
          const finalR = ringRadius * (1 + p.finalOffsetFactor)

          let x = startX
          let y = startY
          let alpha = 0
          let stretch = 1
          let motionAngle = 0

          if (t < 0.85) {
            // Stage 1 (0.0 -> 0.85s): serene starfield awakening with subtle floating drift
            const introT = easeOutCubic(t / 0.85)
            const drift = t * 10
            x = startX + Math.cos(startAngle + 1.2) * drift
            y = startY + Math.sin(startAngle + 1.2) * drift
            alpha = introT * twinkle * 0.72
          } else if (t < 2.65) {
            // Stage 2 (0.85 -> 2.65s): slow, graceful spiral gravitational curve toward ring halo
            const moveT = easeInOutQuint((t - 0.85) / 1.8)
            const driftEndX = startX + Math.cos(startAngle + 1.2) * 8.5
            const driftEndY = startY + Math.sin(startAngle + 1.2) * 8.5
            const curR = startDist + (cloudR - startDist) * moveT

            // Interpolate smoothly along curved spiral rather than harsh straight line
            const targetX = cx + Math.cos(cloudAngle) * cloudR
            const targetY = cy + Math.sin(cloudAngle) * cloudR
            const linX = driftEndX + (targetX - driftEndX) * moveT
            const linY = driftEndY + (targetY - driftEndY) * moveT
            const spiralArc = Math.sin(moveT * Math.PI) * p.swirlRadians * 0.35
            const relX = linX - cx
            const relY = linY - cy
            const cosS = Math.cos(spiralArc)
            const sinS = Math.sin(spiralArc)
            x = cx + relX * cosS - relY * sinS
            y = cy + relX * sinS + relY * cosS

            // Subtle pull toward orbital radius near end of curve
            const actualDist = Math.hypot(x - cx, y - cy) || 1
            const blendR = actualDist + (curR - actualDist) * moveT * 0.5
            x = cx + ((x - cx) / actualDist) * blendR
            y = cy + ((y - cy) / actualDist) * blendR

            alpha = (0.58 + 0.34 * twinkle) * (0.72 + 0.28 * moveT)
            const speedBell = Math.sin(moveT * Math.PI)
            stretch = 1 + speedBell * 0.95
            motionAngle = Math.atan2(targetY - driftEndY, targetX - driftEndX) + spiralArc
          } else if (t < 3.85) {
            // Stage 3 (2.65 -> 3.85s): smooth orbital band compression
            const compT = easeInOutSine((t - 2.65) / 1.2)
            const angle = p.ringAngle + p.swirlRadians * (1 - compT)
            const r = cloudR + (finalR - cloudR) * compT
            x = cx + Math.cos(angle) * r
            y = cy + Math.sin(angle) * r
            alpha = (0.65 + 0.3 * twinkle) * (0.85 + 0.15 * compT)
            const speedBell = Math.sin(compT * Math.PI)
            stretch = 1 + speedBell * 0.45
            motionAngle = angle + Math.PI * 0.5
          } else {
            // Stage 4 (3.85s+): 165 persistent stardust particles gliding eternally around the ring
            const postT = t - 3.85
            if (p.ambient) {
              const settleT = Math.min(1, postT / 1.2)
              const orbitAngle = p.ringAngle + postT * p.ambientSpeed
              const harmonicWave =
                Math.sin(orbitAngle * p.ambientWaveFreq + elapsed * 0.75) *
                ringRadius *
                p.ambientWaveAmp
              const livingR = finalR + harmonicWave * settleT
              x = cx + Math.cos(orbitAngle) * livingR
              y = cy + Math.sin(orbitAngle) * livingR
              alpha = (0.18 + 0.34 * twinkle) * (0.65 + 0.35 * settleT)
            } else {
              const fadeT = Math.min(1, postT / 1.15)
              const gentleAngle = p.ringAngle + postT * 0.04
              x = cx + Math.cos(gentleAngle) * finalR
              y = cy + Math.sin(gentleAngle) * finalR
              alpha = (1 - easeOutCubic(fadeT)) * 0.78
            }
          }

          if (alpha > 0.012) {
            const sprite = sprites[p.spriteIndex]
            const drawDiameter = p.baseSize * 2.55

            ctx.save()
            ctx.globalAlpha = Math.min(1, alpha)
            ctx.translate(x, y)
            if (stretch > 1.04) {
              ctx.rotate(motionAngle)
              ctx.scale(stretch, 1 / Math.sqrt(stretch))
            }
            ctx.drawImage(
              sprite,
              -drawDiameter / 2,
              -drawDiameter / 2,
              drawDiameter,
              drawDiameter,
            )
            ctx.restore()
          }
        }

        ctx.restore()
      }

      if (!prefersReducedMotion) {
        rafId = window.requestAnimationFrame(renderFrame)
      }
    }

    rafId = window.requestAnimationFrame(renderFrame)

    return () => {
      window.cancelAnimationFrame(rafId)
      resizeObserver.disconnect()
    }
  }, [])

  return (
    <canvas
      ref={canvasRef}
      aria-hidden="true"
      className="pointer-events-none absolute top-1/2 left-1/2 h-[132%] w-[132%] -translate-x-1/2 -translate-y-1/2 select-none"
    />
  )
}
