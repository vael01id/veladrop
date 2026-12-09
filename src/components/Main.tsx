import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { Download } from 'lucide-react'
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react'
import { FeatureShowcase } from './FeatureShowcase'

interface MainProps {
  screenshotSrc?: string
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const
const EASE_DAWN_SWEEP = [0.22, 1, 0.36, 1] as const

export function Main({ screenshotSrc }: MainProps) {
  const heroRef = useRef<HTMLDivElement>(null)

  const rawX = useMotionValue(0)
  const rawY = useMotionValue(0)
  const springX = useSpring(rawX, { stiffness: 120, damping: 24 })
  const springY = useSpring(rawY, { stiffness: 120, damping: 24 })

  const ringX = useTransform(springX, [-0.5, 0.5], [-14, 14])
  const ringY = useTransform(springY, [-0.5, 0.5], [-14, 14])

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
      {/* Full-viewport hero with luminous blue "O" ring animation */}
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
          {/* Ambient Outer Blue Corona Halo */}
          <motion.div
            initial={{ opacity: 0, scale: 0.85 }}
            animate={{ opacity: 1, scale: 1 }}
            transition={{ duration: 1.2, delay: 0.55, ease: EASE_DAWN_SWEEP }}
            className="animate-o-ring-breathe absolute h-[460px] w-[460px] rounded-full bg-[radial-gradient(circle,rgba(37,99,235,0.32)_0%,rgba(14,165,233,0.14)_46%,transparent_72%)] blur-3xl sm:h-[680px] sm:w-[680px] lg:h-[800px] lg:w-[800px]"
          />

          {/* Monumental Luminous Blue "O" Ring */}
          <motion.div
            style={{ x: ringX, y: ringY }}
            initial={{ scale: 0.84, opacity: 0 }}
            animate={{ scale: 1, opacity: 1 }}
            transition={{ duration: 1.35, ease: EASE_DAWN_SWEEP }}
            className="relative flex h-[340px] w-[340px] items-center justify-center sm:h-[520px] sm:w-[520px] lg:h-[650px] lg:w-[650px]"
          >
            {/* Dawn Ignition Spark at 12 o'clock on the rim */}
            <motion.div
              initial={{ opacity: 0, scale: 0.2 }}
              animate={{
                opacity: [0, 1, 0.55, 0],
                scale: [0.2, 1.35, 1, 0.7],
              }}
              transition={{
                duration: 1.35,
                times: [0, 0.22, 0.65, 1],
                ease: 'easeOut',
              }}
              className="absolute top-[13.3%] left-1/2 z-10 h-16 w-16 -translate-x-1/2 -translate-y-1/2 rounded-full bg-[radial-gradient(circle,#ffffff_0%,#7dd3fc_36%,rgba(59,130,246,0.4)_65%,transparent_100%)] blur-md"
            />

            {/* Multi-layered Volumetric SVG "O" Ring */}
            <svg
              viewBox="0 0 600 600"
              overflow="visible"
              className="h-full w-full -rotate-90 overflow-visible"
            >
              <defs>
                <filter
                  id="o-blur-wide"
                  x="-40%"
                  y="-40%"
                  width="180%"
                  height="180%"
                >
                  <feGaussianBlur stdDeviation="22" />
                </filter>
                <filter
                  id="o-blur-mid"
                  x="-30%"
                  y="-30%"
                  width="160%"
                  height="160%"
                >
                  <feGaussianBlur stdDeviation="8" />
                </filter>
                <filter
                  id="o-blur-tight"
                  x="-20%"
                  y="-20%"
                  width="140%"
                  height="140%"
                >
                  <feGaussianBlur stdDeviation="2.5" />
                </filter>

                <linearGradient
                  id="o-ring-corona"
                  x1="0%"
                  y1="0%"
                  x2="100%"
                  y2="100%"
                >
                  <stop offset="0%" stopColor="#38bdf8" />
                  <stop offset="35%" stopColor="#2563eb" />
                  <stop offset="70%" stopColor="#1e3a8a" />
                  <stop offset="100%" stopColor="#60a5fa" />
                </linearGradient>

                <linearGradient
                  id="o-ring-body"
                  x1="0%"
                  y1="0%"
                  x2="100%"
                  y2="100%"
                >
                  <stop offset="0%" stopColor="#bae6fd" />
                  <stop offset="35%" stopColor="#3b82f6" />
                  <stop offset="70%" stopColor="#1d4ed8" />
                  <stop offset="100%" stopColor="#38bdf8" />
                </linearGradient>

                <linearGradient
                  id="o-ring-core"
                  x1="0%"
                  y1="0%"
                  x2="100%"
                  y2="100%"
                >
                  <stop offset="0%" stopColor="#ffffff" />
                  <stop offset="30%" stopColor="#7dd3fc" />
                  <stop offset="68%" stopColor="#3b82f6" />
                  <stop offset="100%" stopColor="#93c5fd" />
                </linearGradient>

                <linearGradient
                  id="o-ring-flare"
                  x1="0%"
                  y1="0%"
                  x2="100%"
                  y2="0%"
                >
                  <stop offset="0%" stopColor="#ffffff" stopOpacity="1" />
                  <stop offset="40%" stopColor="#7dd3fc" stopOpacity="0.9" />
                  <stop offset="75%" stopColor="#3b82f6" stopOpacity="0.35" />
                  <stop offset="100%" stopColor="#3b82f6" stopOpacity="0" />
                </linearGradient>
              </defs>

              {/* Layer 1: Wide Blue Volumetric Glow */}
              <motion.circle
                cx="300"
                cy="300"
                r="220"
                fill="none"
                stroke="url(#o-ring-corona)"
                strokeWidth="44"
                strokeLinecap="round"
                filter="url(#o-blur-wide)"
                initial={{ pathLength: 0, opacity: 0 }}
                animate={{ pathLength: 1, opacity: 0.85 }}
                transition={{
                  pathLength: {
                    duration: 1.35,
                    delay: 0.18,
                    ease: EASE_DAWN_SWEEP,
                  },
                  opacity: { duration: 0.6, delay: 0.18 },
                }}
              />

              {/* Layer 2: Rich Sculptural Blue Body */}
              <motion.circle
                cx="300"
                cy="300"
                r="220"
                fill="none"
                stroke="url(#o-ring-body)"
                strokeWidth="18"
                strokeLinecap="round"
                filter="url(#o-blur-mid)"
                initial={{ pathLength: 0, opacity: 0 }}
                animate={{ pathLength: 1, opacity: 0.95 }}
                transition={{
                  pathLength: {
                    duration: 1.25,
                    delay: 0.12,
                    ease: EASE_DAWN_SWEEP,
                  },
                  opacity: { duration: 0.5, delay: 0.12 },
                }}
              />

              {/* Layer 3: Razor-Sharp Luminous Eclipse Rim */}
              <motion.circle
                cx="300"
                cy="300"
                r="220"
                fill="none"
                stroke="url(#o-ring-core)"
                strokeWidth="4.5"
                strokeLinecap="round"
                filter="url(#o-blur-tight)"
                initial={{ pathLength: 0, opacity: 0 }}
                animate={{ pathLength: 1, opacity: 1 }}
                transition={{
                  pathLength: {
                    duration: 1.2,
                    delay: 0.08,
                    ease: EASE_DAWN_SWEEP,
                  },
                  opacity: { duration: 0.4, delay: 0.08 },
                }}
              />

              {/* Layer 4: Orbiting White-Cyan Dawn Crescent Highlight */}
              <g
                className="animate-o-ring-orbit"
                style={{ transformOrigin: '300px 300px' }}
              >
                <motion.circle
                  cx="300"
                  cy="300"
                  r="220"
                  fill="none"
                  stroke="url(#o-ring-flare)"
                  strokeWidth="8"
                  strokeLinecap="round"
                  strokeDasharray="240 1200"
                  filter="url(#o-blur-tight)"
                  initial={{ opacity: 0 }}
                  animate={{ opacity: 0.95 }}
                  transition={{ duration: 0.9, delay: 0.95 }}
                />
              </g>
            </svg>

            {/* Dark Eclipse Inner Core for crisp text contrast */}
            <div className="pointer-events-none absolute h-[62%] w-[62%] rounded-full bg-[radial-gradient(circle,rgba(6,8,15,0.9)_0%,rgba(6,8,15,0.6)_65%,transparent_100%)]" />
          </motion.div>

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
            initial={{ opacity: 0, y: 14, filter: 'blur(8px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.7, delay: 0.55, ease: EASE_OUT_EXPO }}
            className="text-5xl font-semibold tracking-[-0.035em] text-white sm:text-6xl lg:text-[72px] lg:leading-[1.06]"
          >
            Kirim file instan
            <br />
            lintas perangkat.
          </motion.h1>

          <motion.p
            initial={{ opacity: 0, y: 12, filter: 'blur(6px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.65, delay: 0.72, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-5 max-w-lg text-base leading-relaxed text-[#b2bfd4] sm:text-[17px]"
          >
            Transfer dan bagikan file antar perangkat dalam hitungan detik.
            Cepat, aman, dan langsung jalan tanpa ribet.
          </motion.p>

          <motion.div
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 0.86, ease: EASE_OUT_EXPO }}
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
            transition={{ duration: 0.5, delay: 0.96, ease: EASE_OUT_EXPO }}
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
