import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { Download } from 'lucide-react'
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react'
import { FeatureShowcase } from './FeatureShowcase'
import { SparkleRingCanvas } from './SparkleRingCanvas'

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
      {/* Full-viewport hero with glowing blue neon-tube "O" ring */}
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
          {/* Enlarged Glowing Blue Neon-Tube "O" Ring + Starfield-to-Ring Canvas */}
          <motion.div
            style={{ x: ringX, y: ringY }}
            className="relative flex h-[680px] w-[680px] shrink-0 items-center justify-center sm:h-[980px] sm:w-[980px] lg:h-[1320px] lg:w-[1320px] xl:h-[1480px] xl:w-[1480px]"
          >
            {/* 650-particle bokeh starfield condensing onto exact ring circumference */}
            <SparkleRingCanvas />

            {/* Crisp HiDPI GPU Neon-Tube "O" Ring */}
            <motion.div
              initial={{ opacity: 0, scale: 0.97 }}
              animate={{ opacity: 1, scale: 1 }}
              transition={{
                duration: 0.75,
                delay: 1.85,
                ease: EASE_DAWN_SWEEP,
              }}
              className="relative h-[73.3333%] w-[73.3333%]"
            >
              <div className="neon-o-ring-aura animate-o-ring-breathe absolute inset-0 rounded-full" />
              <div className="neon-o-ring absolute inset-0" />
              <div className="neon-o-ring-sheen animate-o-ring-orbit absolute inset-0 opacity-75" />
            </motion.div>
          </motion.div>

          {/* Cursor-following blue specular spotlight */}
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ duration: 0.8, delay: 2.1 }}
            className="hero-cursor-sheen absolute inset-0"
          />

          {/* Deep midnight vignette edges */}
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_92%_88%_at_50%_50%,transparent_58%,#06080f_100%)]" />
          <div className="absolute inset-x-0 bottom-0 h-36 bg-gradient-to-t from-[#06080f] to-transparent" />
        </div>

        {/* Centered Hero Typography & Single Crisp CTA */}
        <div className="relative z-10 mx-auto max-w-2xl text-center">
          <motion.h1
            initial={{ opacity: 0, y: 14, filter: 'blur(8px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.7, delay: 2.05, ease: EASE_OUT_EXPO }}
            className="text-5xl font-semibold tracking-[-0.035em] text-white sm:text-6xl lg:text-[72px] lg:leading-[1.06]"
          >
            Kirim file instan
            <br />
            lintas perangkat.
          </motion.h1>

          <motion.p
            initial={{ opacity: 0, y: 12, filter: 'blur(6px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.65, delay: 2.18, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-5 max-w-lg text-base leading-relaxed text-[#b2bfd4] sm:text-[17px]"
          >
            Transfer dan bagikan file antar perangkat dalam hitungan detik.
            Cepat, aman, dan langsung jalan tanpa ribet.
          </motion.p>

          <motion.div
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 2.3, ease: EASE_OUT_EXPO }}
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
            transition={{ duration: 0.5, delay: 2.4, ease: EASE_OUT_EXPO }}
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
