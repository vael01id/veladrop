import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { Download } from 'lucide-react'
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react'
import { FeatureShowcase } from './FeatureShowcase'

interface MainProps {
  screenshotSrc?: string
}

interface RingSpec {
  id: string
  size: number
  opacity: number
  layer: 'back' | 'front'
  borderColor: string
  background: string
  shadow: string
  arcClass?: string
  arcGradient?: string
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const RINGS: RingSpec[] = [
  {
    id: 'ring-1',
    size: 280,
    opacity: 0.9,
    layer: 'front',
    borderColor: 'rgba(125, 211, 252, 0.36)',
    background:
      'radial-gradient(circle, rgba(56, 189, 248, 0.14) 0%, rgba(37, 99, 235, 0.06) 60%, transparent 78%)',
    shadow:
      '0 0 42px rgba(56, 189, 248, 0.22), inset 0 0 24px rgba(96, 165, 250, 0.14)',
  },
  {
    id: 'ring-2',
    size: 410,
    opacity: 0.88,
    layer: 'back',
    borderColor: 'rgba(96, 165, 250, 0.3)',
    background:
      'radial-gradient(circle, transparent 58%, rgba(59, 130, 246, 0.08) 100%)',
    shadow:
      '0 0 54px rgba(59, 130, 246, 0.18), inset 0 0 30px rgba(59, 130, 246, 0.1)',
    arcClass: 'animate-ring-spin-slow',
    arcGradient:
      'conic-gradient(from 0deg, transparent 0deg, rgba(125, 211, 252, 0.92) 48deg, rgba(59, 130, 246, 0.28) 96deg, transparent 155deg)',
  },
  {
    id: 'ring-3',
    size: 550,
    opacity: 0.82,
    layer: 'front',
    borderColor: 'rgba(59, 130, 246, 0.26)',
    background:
      'radial-gradient(circle, transparent 66%, rgba(37, 99, 235, 0.06) 100%)',
    shadow:
      '0 0 60px rgba(37, 99, 235, 0.16), inset 0 0 24px rgba(96, 165, 250, 0.08)',
  },
  {
    id: 'ring-4',
    size: 700,
    opacity: 0.74,
    layer: 'back',
    borderColor: 'rgba(96, 165, 250, 0.2)',
    background: 'transparent',
    shadow: '0 0 64px rgba(37, 99, 235, 0.12)',
    arcClass: 'animate-ring-spin-reverse',
    arcGradient:
      'conic-gradient(from 160deg, transparent 0deg, rgba(96, 165, 250, 0.8) 54deg, rgba(56, 189, 248, 0.2) 105deg, transparent 168deg)',
  },
  {
    id: 'ring-5',
    size: 860,
    opacity: 0.58,
    layer: 'front',
    borderColor: 'rgba(59, 130, 246, 0.15)',
    background: 'transparent',
    shadow: '0 0 70px rgba(37, 99, 235, 0.08)',
  },
  {
    id: 'ring-6',
    size: 1040,
    opacity: 0.4,
    layer: 'back',
    borderColor: 'rgba(56, 189, 248, 0.1)',
    background: 'transparent',
    shadow: 'none',
  },
]

export function Main({ screenshotSrc }: MainProps) {
  const heroRef = useRef<HTMLDivElement>(null)

  const rawX = useMotionValue(0)
  const rawY = useMotionValue(0)
  const springX = useSpring(rawX, { stiffness: 120, damping: 24 })
  const springY = useSpring(rawY, { stiffness: 120, damping: 24 })

  const frontX = useTransform(springX, [-0.5, 0.5], [-18, 18])
  const frontY = useTransform(springY, [-0.5, 0.5], [-18, 18])
  const backX = useTransform(springX, [-0.5, 0.5], [8, -8])
  const backY = useTransform(springY, [-0.5, 0.5], [8, -8])

  const handleMouseMove = (event: MouseEvent<HTMLDivElement>) => {
    const el = heroRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    const x = event.clientX - rect.left
    const y = event.clientY - rect.top
    el.style.setProperty('--mx', `${x}px`)
    el.style.setProperty('--my', `${y}px`)
    rawX.set(x / rect.width - 0.5)
    rawY.set(y / rect.height - 0.5)
  }

  const handleMouseLeave = () => {
    rawX.set(0)
    rawY.set(0)
  }

  return (
    <section id="main" className="relative overflow-hidden bg-[#06080f]">
      {/* Full-viewport hero with concentric glowing blue rings */}
      <div
        ref={heroRef}
        onMouseMove={handleMouseMove}
        onMouseLeave={handleMouseLeave}
        className="relative flex min-h-screen flex-col items-center justify-center overflow-hidden px-6 pt-24 pb-16"
      >
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 flex items-center justify-center overflow-hidden select-none"
        >
          {/* Ambient central electric blue bloom */}
          <motion.div
            initial={{ opacity: 0, scale: 0.8 }}
            animate={{ opacity: 1, scale: 1 }}
            transition={{ duration: 1.1, delay: 0.4, ease: EASE_OUT_EXPO }}
            className="absolute h-[520px] w-[520px] rounded-full bg-[radial-gradient(circle,rgba(59,130,246,0.28)_0%,rgba(37,99,235,0.14)_45%,transparent_72%)] blur-2xl sm:h-[680px] sm:w-[680px]"
          />

          {/* Concentric glowing blue rings */}
          {RINGS.map((ring, index) => {
            const isFront = ring.layer === 'front'
            return (
              <motion.div
                key={ring.id}
                style={{
                  x: isFront ? frontX : backX,
                  y: isFront ? frontY : backY,
                  width: ring.size,
                  height: ring.size,
                }}
                className="absolute flex items-center justify-center"
              >
                <motion.div
                  initial={{ opacity: 0, scale: 0.68 }}
                  animate={{ opacity: ring.opacity, scale: 1 }}
                  transition={{
                    duration: 0.95,
                    delay: 0.44 + index * 0.075,
                    ease: EASE_OUT_EXPO,
                  }}
                  style={{
                    borderColor: ring.borderColor,
                    background: ring.background,
                    boxShadow: ring.shadow,
                  }}
                  className="relative h-full w-full rounded-full border"
                >
                  {ring.arcClass && ring.arcGradient && (
                    <motion.div
                      initial={{ opacity: 0 }}
                      animate={{ opacity: 1 }}
                      transition={{ duration: 0.9, delay: 0.75 }}
                      style={{ background: ring.arcGradient }}
                      className={`hero-ring-arc ${ring.arcClass} pointer-events-none absolute inset-[-1px]`}
                    />
                  )}
                </motion.div>
              </motion.div>
            )
          })}

          {/* Cursor-following blue specular spotlight */}
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ duration: 0.8, delay: 0.85 }}
            className="hero-cursor-sheen absolute inset-0"
          />

          {/* Deep midnight vignette edges */}
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_78%_75%_at_50%_48%,transparent_36%,#06080f_92%)]" />
          <div className="absolute inset-x-0 bottom-0 h-36 bg-gradient-to-t from-[#06080f] to-transparent" />
        </div>

        {/* Centered Hero Typography & Single Crisp CTA */}
        <div className="relative z-10 mx-auto max-w-3xl text-center">
          <motion.h1
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 0.05, ease: EASE_OUT_EXPO }}
            className="text-5xl font-semibold tracking-[-0.035em] text-white sm:text-6xl lg:text-[72px] lg:leading-[1.06]"
          >
            Kirim file instan
            <br />
            lintas perangkat.
          </motion.h1>

          <motion.p
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 0.2, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-5 max-w-lg text-base leading-relaxed text-[#b2bfd4] sm:text-[17px]"
          >
            Transfer dan bagikan file antar perangkat dalam hitungan detik.
            Cepat, aman, dan langsung jalan tanpa ribet.
          </motion.p>

          <motion.div
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.5, delay: 0.34, ease: EASE_OUT_EXPO }}
            className="mt-12 sm:mt-16"
          >
            <motion.a
              href="#downloads"
              whileHover={{ scale: 1.02 }}
              whileTap={{ scale: 0.98 }}
              className="inline-flex items-center gap-2 rounded-xl bg-[#e8edf5] px-5 py-2.5 text-sm font-semibold text-[#06080f] shadow-[0_8px_30px_rgba(0,0,0,0.5),inset_0_1px_0_rgba(255,255,255,0.85)] transition-colors hover:bg-white"
            >
              <Download className="h-4 w-4" />
              Download VelaDrop
            </motion.a>
          </motion.div>

          <motion.p
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.5, delay: 0.42, ease: EASE_OUT_EXPO }}
            className="mt-4 font-mono text-[11px] text-[#76859e]"
          >
            v1.0.0 &nbsp;•&nbsp; Windows, Linux &amp; Android
          </motion.p>
        </div>
      </div>

      {/* Interactive Feature Showcase directly below the 100vh hero */}
      <motion.div
        initial={{ opacity: 0, y: 32, scale: 0.97 }}
        whileInView={{ opacity: 1, y: 0, scale: 1 }}
        viewport={{ once: true, amount: 0.15 }}
        transition={{ duration: 0.7, ease: EASE_OUT_EXPO }}
        className="relative z-10 mx-auto px-4 pb-24 sm:px-6"
      >
        <FeatureShowcase screenshotSrc={screenshotSrc} />
      </motion.div>
    </section>
  )
}
