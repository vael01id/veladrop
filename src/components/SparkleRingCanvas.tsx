import { useEffect, useRef } from 'react'

interface BokehParticle {
  startNX: number
  startNY: number
  ringAngle: number
  swirlOffset: number
  cloudOffsetFactor: number
  finalOffsetFactor: number
  baseSize: number
  spriteIndex: number
  delay: number
  isStrayOuter: boolean
  ambient: boolean
  ambientSpeed: number
  twinklePhase: number
  twinkleSpeed: number
}

const PARTICLE_COUNT = 650

const SPRITE_COLORS: ReadonlyArray<[string, string, string]> = [
  ['rgba(255, 255, 255, 1)', 'rgba(255, 255, 255, 0.5)', 'rgba(255, 255, 255, 0)'],
  ['rgba(239, 246, 255, 1)', 'rgba(191, 219, 254, 0.5)', 'rgba(147, 197, 253, 0)'],
  ['rgba(224, 242, 254, 1)', 'rgba(125, 211, 252, 0.45)', 'rgba(56, 189, 248, 0)'],
  ['rgba(147, 197, 253, 0.95)', 'rgba(96, 165, 250, 0.45)', 'rgba(59, 130, 246, 0)'],
  ['rgba(96, 165, 250, 0.95)', 'rgba(59, 130, 246, 0.45)', 'rgba(37, 99, 235, 0)'],
]

function easeInOutCubic(t: number): number {
  return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2
}

function easeOutQuart(t: number): number {
  return 1 - Math.pow(1 - t, 4)
}

function createBokehSprites(): HTMLCanvasElement[] {
  return SPRITE_COLORS.map(([inner, mid, outer]) => {
    const sprite = document.createElement('canvas')
    sprite.width = 32
    sprite.height = 32
    const sCtx = sprite.getContext('2d')
    if (sCtx) {
      const grad = sCtx.createRadialGradient(16, 16, 0.5, 16, 16, 15.5)
      grad.addColorStop(0, inner)
      grad.addColorStop(0.28, mid)
      grad.addColorStop(1, outer)
      sCtx.fillStyle = grad
      sCtx.fillRect(0, 0, 32, 32)
    }
    return sprite
  })
}

function createParticles(): BokehParticle[] {
  const particles: BokehParticle[] = []

  for (let i = 0; i < PARTICLE_COUNT; i += 1) {
    // Weighted toward pure white & ice-white like the reference frames 5.6s-6.4s
    const colorRoll = Math.random()
    const spriteIndex =
      colorRoll < 0.48
        ? 0
        : colorRoll < 0.72
          ? 1
          : colorRoll < 0.86
            ? 2
            : colorRoll < 0.95
              ? 3
              : 4

    const isBigBokeh = i % 15 === 0
    const baseSize = isBigBokeh
      ? 5.2 + Math.random() * 2.3
      : 1.8 + Math.random() * 2.8

    const isStrayOuter = i % 10 === 0
    const swirlDir = i % 2 === 0 ? 1 : -1

    particles.push({
      startNX: (Math.random() - 0.5) * 0.96,
      startNY: (Math.random() - 0.5) * 0.72,
      ringAngle:
        (i / PARTICLE_COUNT) * Math.PI * 2 + (Math.random() - 0.5) * 0.25,
      swirlOffset: swirlDir * (0.18 + Math.random() * 0.37),
      // Wide hollow-center donut cloud during 5.1s-5.6s
      cloudOffsetFactor: -0.06 + Math.pow(Math.random(), 1.35) * 0.38,
      // Tight compressed sparkling ring band during 6.0s-6.4s
      finalOffsetFactor: -0.048 + Math.random() * 0.103,
      baseSize,
      spriteIndex,
      delay: Math.random() * 0.18 + (isStrayOuter ? 0.18 + Math.random() * 0.17 : 0),
      isStrayOuter,
      ambient: i < 48,
      ambientSpeed: (i % 2 === 0 ? 1 : -1) * (0.06 + Math.random() * 0.12),
      twinklePhase: Math.random() * Math.PI * 2,
      twinkleSpeed: 2.2 + Math.random() * 3.4,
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

        // Subtle blue-white ring energy flash during solidification (1.85s -> 2.45s)
        if (!prefersReducedMotion && elapsed >= 1.82 && elapsed <= 2.45) {
          const flashT = (elapsed - 1.82) / (2.45 - 1.82)
          const flashBell = Math.sin(flashT * Math.PI)
          ctx.save()
          ctx.globalAlpha = Math.pow(flashBell, 1.4) * 0.45
          ctx.strokeStyle = '#bae6fd'
          ctx.lineWidth = 6 + flashBell * 16
          ctx.beginPath()
          ctx.arc(cx, cy, ringRadius, 0, Math.PI * 2)
          ctx.stroke()
          ctx.restore()
        }

        for (let i = 0; i < particles.length; i += 1) {
          const p = particles[i]
          const t = elapsed - p.delay
          if (t < 0) continue

          const twinkle =
            0.62 + 0.38 * Math.sin(elapsed * p.twinkleSpeed + p.twinklePhase)

          const startX = cx + p.startNX * cssWidth * 0.72
          const startY = cy + p.startNY * cssHeight * 0.72

          const cloudR = ringRadius * (1 + p.cloudOffsetFactor)
          const cloudAngle = p.ringAngle + p.swirlOffset
          const cloudX = cx + Math.cos(cloudAngle) * cloudR
          const cloudY = cy + Math.sin(cloudAngle) * cloudR

          const finalR = ringRadius * (1 + p.finalOffsetFactor)
          const finalX = cx + Math.cos(p.ringAngle) * finalR
          const finalY = cy + Math.sin(p.ringAngle) * finalR

          let x = startX
          let y = startY
          let alpha = 0
          let stretch = 1
          let motionAngle = 0

          if (t < 0.45) {
            // Stage 1: Deep-space bokeh starfield (frame 4.6s)
            const introT = easeOutQuart(t / 0.45)
            x = startX
            y = startY
            alpha = introT * twinkle * 0.9
          } else if (t < 1.25) {
            // Stage 2: Hollow-center radial implosion into wide shimmering ring cloud (5.1s -> 5.6s)
            const moveT = easeInOutCubic((t - 0.45) / 0.8)
            x = startX + (cloudX - startX) * moveT
            y = startY + (cloudY - startY) * moveT
            alpha = (0.7 + 0.3 * twinkle) * (0.85 + 0.15 * moveT)
            const speedBell = Math.sin(moveT * Math.PI)
            stretch = 1 + speedBell * 1.4
            motionAngle = Math.atan2(cloudY - startY, cloudX - startX)
          } else if (t < 1.95) {
            // Stage 3: Dense sparkling band compression (6.0s -> 6.4s)
            const compT = easeInOutCubic((t - 1.25) / 0.7)
            const angle = p.ringAngle + p.swirlOffset * (1 - compT)
            const r = cloudR + (finalR - cloudR) * compT
            x = cx + Math.cos(angle) * r
            y = cy + Math.sin(angle) * r
            alpha = (0.78 + 0.22 * twinkle) * (0.9 + 0.1 * compT)
            const speedBell = Math.sin(compT * Math.PI)
            stretch = 1 + speedBell * 0.65
            motionAngle = angle
          } else {
            // Stage 4: Solidification into bold luminous O ring (6.4s -> 6.8s)
            const postT = t - 1.95
            if (p.ambient) {
              const settleT = Math.min(1, postT / 0.45)
              const orbitAngle = p.ringAngle + postT * p.ambientSpeed
              const outerR =
                finalR +
                (ringRadius * 0.08 + Math.abs(p.finalOffsetFactor) * ringRadius) *
                  settleT
              x = cx + Math.cos(orbitAngle) * outerR
              y = cy + Math.sin(orbitAngle) * outerR
              alpha = (0.28 + 0.42 * twinkle) * (0.5 + 0.5 * settleT)
            } else {
              const fadeT = Math.min(1, postT / 0.55)
              x = finalX
              y = finalY
              alpha = (1 - easeOutQuart(fadeT)) * 0.95
            }
          }

          if (alpha > 0.015) {
            const sprite = sprites[p.spriteIndex]
            const drawDiameter = p.baseSize * 2.6

            ctx.save()
            ctx.globalAlpha = Math.min(1, alpha)
            ctx.translate(x, y)
            if (stretch > 1.05) {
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
      className="pointer-events-none absolute top-1/2 left-1/2 h-[220%] w-[220%] -translate-x-1/2 -translate-y-1/2 select-none"
    />
  )
}
