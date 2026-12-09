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
}

const PARTICLE_COUNT = 220
const AMBIENT_COUNT = 72
const MAX_CANVAS_PX = 960

const SPRITE_COLORS: ReadonlyArray<[string, string, string]> = [
  ['rgba(255, 255, 255, 1)', 'rgba(241, 245, 249, 0.5)', 'rgba(255, 255, 255, 0)'],
  ['rgba(239, 246, 255, 0.96)', 'rgba(219, 234, 254, 0.45)', 'rgba(191, 219, 254, 0)'],
  ['rgba(219, 234, 254, 0.9)', 'rgba(147, 197, 253, 0.4)', 'rgba(96, 165, 250, 0)'],
  ['rgba(191, 219, 254, 0.85)', 'rgba(96, 165, 250, 0.35)', 'rgba(59, 130, 246, 0)'],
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
    sprite.width = 20
    sprite.height = 20
    const sCtx = sprite.getContext('2d')
    if (sCtx) {
      const grad = sCtx.createRadialGradient(10, 10, 0.5, 10, 10, 9.5)
      grad.addColorStop(0, inner)
      grad.addColorStop(0.26, mid)
      grad.addColorStop(1, outer)
      sCtx.fillStyle = grad
      sCtx.fillRect(0, 0, 20, 20)
    }
    return sprite
  })
}

function createParticles(): StarParticle[] {
  const particles: StarParticle[] = []

  for (let i = 0; i < PARTICLE_COUNT; i += 1) {
    const roll = Math.random()
    const spriteIndex = roll < 0.46 ? 0 : roll < 0.74 ? 1 : roll < 0.91 ? 2 : 3
    const isSpark = i % 10 === 0
    const baseSize = isSpark
      ? 3.8 + Math.random() * 1.8
      : 1.5 + Math.random() * 2.1

    const swirlDir = i % 3 === 0 ? -1 : 1
    const ambient = i < AMBIENT_COUNT

    particles.push({
      startNX: (Math.random() - 0.5) * 0.96,
      startNY: (Math.random() - 0.5) * 0.8,
      ringAngle:
        (i / PARTICLE_COUNT) * Math.PI * 2 + (Math.random() - 0.5) * 0.2,
      swirlRadians: swirlDir * (0.4 + Math.random() * 0.7),
      cloudOffsetFactor: -0.06 + Math.pow(Math.random(), 1.3) * 0.34,
      finalOffsetFactor: ambient
        ? -0.045 + Math.random() * 0.14
        : -0.025 + Math.random() * 0.05,
      baseSize,
      spriteIndex,
      delay: Math.random() * 0.36 + (i % 7 === 0 ? 0.16 : 0),
      ambient,
      ambientSpeed: (i % 5 === 0 ? -1 : 1) * (0.045 + Math.random() * 0.08),
      ambientWaveAmp: 0.008 + Math.random() * 0.02,
      ambientWaveFreq: 2 + (i % 4),
      twinklePhase: Math.random() * Math.PI * 2,
      twinkleSpeed: 1.1 + Math.random() * 1.8,
    })
  }

  return particles
}

export function SparkleRingCanvas() {
  const canvasRef = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    const ctx = canvas.getContext('2d', { alpha: true })
    if (!ctx) return

    const sprites = createBokehSprites()
    const particles = createParticles()
    const prefersReducedMotion = window.matchMedia(
      '(prefers-reduced-motion: reduce)',
    ).matches

    let bufW = 0
    let bufH = 0
    let isVisible = true

    const updateSize = () => {
      const rect = canvas.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      // Cap internal backing buffer to <= 960px for locked 60/120fps low GPU fill-rate
      const scale = Math.min(1, MAX_CANVAS_PX / Math.max(rect.width, rect.height))
      bufW = Math.max(1, Math.round(rect.width * scale))
      bufH = Math.max(1, Math.round(rect.height * scale))
      canvas.width = bufW
      canvas.height = bufH
    }

    updateSize()

    const resizeObserver = new ResizeObserver(() => updateSize())
    resizeObserver.observe(canvas)

    const intersectionObserver = new IntersectionObserver(
      ([entry]) => {
        isVisible = entry?.isIntersecting ?? true
      },
      { threshold: 0.01 },
    )
    intersectionObserver.observe(canvas)

    let rafId = 0
    const startTime = performance.now()

    // Zero-shadowBlur 2-pass soft comet arc (super cheap on GPU)
    const drawCometArc = (
      cx: number,
      cy: number,
      radius: number,
      headAngle: number,
      arcLen: number,
      alpha: number,
    ) => {
      ctx.lineCap = 'round'
      // Soft outer halo pass
      ctx.beginPath()
      ctx.arc(cx, cy, radius, headAngle - arcLen, headAngle)
      ctx.strokeStyle = `rgba(147, 197, 253, ${(alpha * 0.22).toFixed(3)})`
      ctx.lineWidth = 10
      ctx.stroke()
      // Crisp bright head pass
      ctx.beginPath()
      ctx.arc(cx, cy, radius, headAngle - arcLen * 0.45, headAngle)
      ctx.strokeStyle = `rgba(238, 245, 255, ${(alpha * 0.65).toFixed(3)})`
      ctx.lineWidth = 3.2
      ctx.stroke()
    }

    const renderFrame = (now: number) => {
      if (!prefersReducedMotion) {
        rafId = window.requestAnimationFrame(renderFrame)
      }
      if (!isVisible || bufW === 0 || bufH === 0) return

      const elapsed = prefersReducedMotion ? 8 : (now - startTime) / 1000
      ctx.clearRect(0, 0, bufW, bufH)

      const cx = bufW * 0.5
      const cy = bufH * 0.5
      const ringRadius = (bufW * 5) / 18
      const sizeScale = bufW / 900

      ctx.globalCompositeOperation = 'lighter'

      // Twin luminous comet arcs igniting the ring (2.0s -> 3.8s)
      if (!prefersReducedMotion && elapsed >= 2.0 && elapsed <= 3.9) {
        const ignT = Math.min(1, (elapsed - 2.0) / 1.8)
        const envelope = Math.sin(Math.min(1, (elapsed - 2.0) / 1.9) * Math.PI)
        const baseA = -Math.PI * 0.5 + easeInOutSine(ignT) * Math.PI * 1.4
        drawCometArc(cx, cy, ringRadius, baseA, 0.85, envelope * 0.6)
        drawCometArc(cx, cy, ringRadius, baseA + Math.PI, 0.85, envelope * 0.48)
      }

      // Calm eternal orbital glints after ignition (3.4s+)
      if (!prefersReducedMotion && elapsed > 3.4) {
        const calmFade = Math.min(1, (elapsed - 3.4) / 1.4)
        const orbit = (elapsed - 3.4) * 0.22
        drawCometArc(cx, cy, ringRadius, orbit - 0.6, 0.5, calmFade * 0.34)
        drawCometArc(cx, cy, ringRadius, -orbit * 0.65 + 2.4, 0.38, calmFade * 0.22)
      }

      for (let i = 0; i < particles.length; i += 1) {
        const p = particles[i]
        const t = elapsed - p.delay
        if (t < 0) continue

        // Skip finished non-ambient particles immediately (O(1) zero draw!)
        if (!p.ambient && t > 5.0) continue

        const twinkle =
          0.55 + 0.45 * Math.sin(elapsed * p.twinkleSpeed + p.twinklePhase)

        const startX = cx + p.startNX * bufW * 0.92
        const startY = cy + p.startNY * bufH * 0.84
        const cloudR = ringRadius * (1 + p.cloudOffsetFactor)
        const cloudAngle = p.ringAngle + p.swirlRadians
        const finalR = ringRadius * (1 + p.finalOffsetFactor)

        let x = startX
        let y = startY
        let alpha = 0

        if (t < 0.85) {
          const introT = easeOutCubic(t / 0.85)
          const drift = t * 6 * sizeScale
          x = startX + Math.cos(p.ringAngle) * drift
          y = startY + Math.sin(p.ringAngle) * drift
          alpha = introT * twinkle * 0.72
        } else if (t < 2.6) {
          const moveT = easeInOutQuint((t - 0.85) / 1.75)
          const targetX = cx + Math.cos(cloudAngle) * cloudR
          const targetY = cy + Math.sin(cloudAngle) * cloudR
          const linX = startX + (targetX - startX) * moveT
          const linY = startY + (targetY - startY) * moveT
          const spiralArc = Math.sin(moveT * Math.PI) * p.swirlRadians * 0.34
          const relX = linX - cx
          const relY = linY - cy
          const cosS = Math.cos(spiralArc)
          const sinS = Math.sin(spiralArc)
          x = cx + relX * cosS - relY * sinS
          y = cy + relX * sinS + relY * cosS
          alpha = (0.58 + 0.34 * twinkle) * (0.72 + 0.28 * moveT)
        } else if (t < 3.8) {
          const compT = easeInOutSine((t - 2.6) / 1.2)
          const angle = p.ringAngle + p.swirlRadians * (1 - compT)
          const r = cloudR + (finalR - cloudR) * compT
          x = cx + Math.cos(angle) * r
          y = cy + Math.sin(angle) * r
          alpha = (0.66 + 0.28 * twinkle) * (0.85 + 0.15 * compT)
        } else {
          const postT = t - 3.8
          if (p.ambient) {
            const settleT = Math.min(1, postT / 1.2)
            const orbitAngle = p.ringAngle + postT * p.ambientSpeed
            const wave =
              Math.sin(orbitAngle * p.ambientWaveFreq + elapsed * 0.75) *
              ringRadius *
              p.ambientWaveAmp
            const livingR = finalR + wave * settleT
            x = cx + Math.cos(orbitAngle) * livingR
            y = cy + Math.sin(orbitAngle) * livingR
            alpha = (0.2 + 0.34 * twinkle) * (0.65 + 0.35 * settleT)
          } else {
            const fadeT = Math.min(1, postT / 1.1)
            const gentleAngle = p.ringAngle + postT * 0.04
            x = cx + Math.cos(gentleAngle) * finalR
            y = cy + Math.sin(gentleAngle) * finalR
            alpha = (1 - easeOutCubic(fadeT)) * 0.76
          }
        }

        if (alpha > 0.015) {
          const d = p.baseSize * 2.5 * sizeScale
          const half = d * 0.5
          ctx.globalAlpha = alpha > 1 ? 1 : alpha
          ctx.drawImage(sprites[p.spriteIndex], x - half, y - half, d, d)
        }
      }

      ctx.globalAlpha = 1
      ctx.globalCompositeOperation = 'source-over'
    }

    rafId = window.requestAnimationFrame(renderFrame)

    return () => {
      window.cancelAnimationFrame(rafId)
      resizeObserver.disconnect()
      intersectionObserver.disconnect()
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
