import { useEffect, useRef } from 'react'

interface SparkleParticle {
  targetAngle: number
  startRadiusFactor: number
  swirlAngle: number
  delay: number
  size: number
  isStar: boolean
  color: string
  ambient: boolean
  ambientSpeed: number
  ambientRadiusOffset: number
  twinklePhase: number
  twinkleSpeed: number
  prevX: number | null
  prevY: number | null
}

const SPARKLE_COLORS = [
  '#ffffff',
  '#e0f2fe',
  '#7dd3fc',
  '#38bdf8',
  '#3b82f6',
  '#60a5fa',
] as const

const PARTICLE_COUNT = 210

function easeInOutQuart(t: number): number {
  return t < 0.5 ? 8 * t * t * t * t : 1 - Math.pow(-2 * t + 2, 4) / 2
}

function easeOutCubic(t: number): number {
  return 1 - Math.pow(1 - t, 3)
}

function createParticles(): SparkleParticle[] {
  const particles: SparkleParticle[] = []

  for (let i = 0; i < PARTICLE_COUNT; i += 1) {
    const isOuter = i % 4 !== 0
    const startRadiusFactor = isOuter
      ? 1.3 + Math.random() * 1.35
      : 0.12 + Math.random() * 0.6
    const swirlDir = i % 2 === 0 ? 1 : -1

    particles.push({
      targetAngle: (i / PARTICLE_COUNT) * Math.PI * 2 + (Math.random() - 0.5) * 0.16,
      startRadiusFactor,
      swirlAngle: swirlDir * (0.6 + Math.random() * 1.25),
      delay: Math.random() * 0.26,
      size: 0.9 + Math.random() * 2.5,
      isStar: i % 4 === 0,
      color: SPARKLE_COLORS[i % SPARKLE_COLORS.length],
      ambient: i < 38,
      ambientSpeed: (i % 2 === 0 ? 1 : -1) * (0.08 + Math.random() * 0.16),
      ambientRadiusOffset: (Math.random() - 0.5) * 20,
      twinklePhase: Math.random() * Math.PI * 2,
      twinkleSpeed: 2.5 + Math.random() * 3.5,
      prevX: null,
      prevY: null,
    })
  }

  return particles
}

function drawStarFlare(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  armLength: number,
  color: string,
  alpha: number,
) {
  ctx.save()
  ctx.translate(x, y)
  ctx.globalAlpha = alpha
  ctx.fillStyle = color

  // Horizontal and vertical sharp 4-point star flare
  ctx.beginPath()
  ctx.moveTo(0, -armLength)
  ctx.quadraticCurveTo(0, 0, armLength, 0)
  ctx.quadraticCurveTo(0, 0, 0, armLength)
  ctx.quadraticCurveTo(0, 0, -armLength, 0)
  ctx.quadraticCurveTo(0, 0, 0, -armLength)
  ctx.closePath()
  ctx.fill()
  ctx.restore()
}

export function SparkleRingCanvas() {
  const canvasRef = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    const ctx = canvas.getContext('2d')
    if (!ctx) return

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

    const resizeObserver = new ResizeObserver(() => {
      updateSize()
    })
    resizeObserver.observe(canvas)

    let rafId = 0
    const startTime = performance.now()

    const renderFrame = (now: number) => {
      const elapsed = prefersReducedMotion ? 5 : (now - startTime) / 1000

      if (cssWidth > 0 && cssHeight > 0) {
        ctx.clearRect(0, 0, cssWidth, cssHeight)

        const cx = cssWidth / 2
        const cy = cssHeight / 2
        const ringRadius = cssWidth / 6

        ctx.save()
        ctx.globalCompositeOperation = 'lighter'

        // Fusion ignition flash pulse as sparkles lock onto the ring (t = 1.15s -> 1.75s)
        if (!prefersReducedMotion && elapsed >= 1.12 && elapsed <= 1.85) {
          const flashT = (elapsed - 1.12) / (1.85 - 1.12)
          const flashBell = Math.sin(flashT * Math.PI)
          const pulseAlpha = Math.pow(flashBell, 1.3) * 0.72

          ctx.save()
          ctx.globalAlpha = pulseAlpha
          ctx.strokeStyle = '#bae6fd'
          ctx.lineWidth = 3 + flashBell * 12
          ctx.shadowColor = '#38bdf8'
          ctx.shadowBlur = 28
          ctx.beginPath()
          ctx.arc(cx, cy, ringRadius, 0, Math.PI * 2)
          ctx.stroke()
          ctx.restore()
        }

        for (let i = 0; i < particles.length; i += 1) {
          const p = particles[i]
          const localTime = elapsed - p.delay
          if (localTime < 0) continue

          const twinkle =
            0.65 +
            0.35 * Math.sin(elapsed * p.twinkleSpeed + p.twinklePhase)

          let x = cx
          let y = cy
          let alpha = 0
          let drawTrail = false

          if (localTime < 0.28) {
            // Phase 1: Shattered sparkle burst & shimmer
            const burstT = easeOutCubic(localTime / 0.28)
            const r = ringRadius * (p.startRadiusFactor * (0.94 + 0.06 * burstT))
            const angle = p.targetAngle + p.swirlAngle
            x = cx + Math.cos(angle) * r
            y = cy + Math.sin(angle) * r
            alpha = burstT * twinkle
          } else if (localTime < 1.38) {
            // Phase 2: Swirl & coalesce along curved trajectories onto ring circumference
            const moveT = easeInOutQuart((localTime - 0.28) / 1.1)
            const r =
              ringRadius * (p.startRadiusFactor + (1 - p.startRadiusFactor) * moveT)
            const angle = p.targetAngle + p.swirlAngle * (1 - moveT)
            x = cx + Math.cos(angle) * r
            y = cy + Math.sin(angle) * r
            alpha = (0.85 + 0.15 * twinkle) * (moveT > 0.92 ? 1 : 0.95)
            drawTrail = moveT > 0.04 && moveT < 0.96
          } else {
            // Phase 3: Fused onto ring — ambient particles orbit gently, others dissolve into ring glow
            const postT = localTime - 1.38
            if (p.ambient) {
              const fadeStabilize = Math.min(1, postT / 0.4)
              const orbitAngle = p.targetAngle + postT * p.ambientSpeed
              const r = ringRadius + p.ambientRadiusOffset * fadeStabilize
              x = cx + Math.cos(orbitAngle) * r
              y = cy + Math.sin(orbitAngle) * r
              alpha = (0.35 + 0.45 * twinkle) * (0.45 + 0.55 * fadeStabilize)
            } else {
              const dissolveT = Math.min(1, postT / 0.45)
              x = cx + Math.cos(p.targetAngle) * ringRadius
              y = cy + Math.sin(p.targetAngle) * ringRadius
              alpha = (1 - dissolveT) * 0.9
            }
          }

          if (alpha > 0.01) {
            if (drawTrail && p.prevX !== null && p.prevY !== null) {
              ctx.save()
              ctx.globalAlpha = alpha * 0.42
              ctx.strokeStyle = p.color
              ctx.lineWidth = Math.max(0.8, p.size * 0.72)
              ctx.lineCap = 'round'
              ctx.beginPath()
              ctx.moveTo(p.prevX, p.prevY)
              ctx.lineTo(x, y)
              ctx.stroke()
              ctx.restore()
            }

            // Soft radial glow dot
            ctx.save()
            ctx.globalAlpha = alpha
            ctx.fillStyle = p.color
            ctx.shadowColor = '#38bdf8'
            ctx.shadowBlur = p.size * 4.5
            ctx.beginPath()
            ctx.arc(x, y, p.size, 0, Math.PI * 2)
            ctx.fill()
            ctx.restore()

            if (p.isStar) {
              drawStarFlare(ctx, x, y, p.size * 3.8, p.color, alpha * 0.9)
            }
          }

          p.prevX = x
          p.prevY = y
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
      className="pointer-events-none absolute top-1/2 left-1/2 h-[220%] w-[220%] -translate-x-1/2 -translate-y-1/2 select-none"
    />
  )
}
