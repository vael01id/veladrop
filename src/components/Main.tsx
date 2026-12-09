import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { Download } from 'lucide-react'
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react'
import { FeatureShowcase } from './FeatureShowcase'

interface MainProps {
  screenshotSrc?: string
}

interface RibbonSpec {
  id: string
  top: string
  left: string
  width: string
  height: string
  opacity: number
  layer: 'back' | 'front'
  background: string
  shadow?: string
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const RIBBONS: RibbonSpec[] = [
  {
    id: 'r1',
    top: '-22%',
    left: '-18%',
    width: '92%',
    height: '62px',
    opacity: 0.55,
    layer: 'back',
    background:
      'linear-gradient(180deg, rgba(255,108,108,0.45) 0%, rgba(168,20,28,0.6) 40%, rgba(10,10,12,0.1) 100%)',
  },
  {
    id: 'r2',
    top: '-6%',
    left: '-8%',
    width: '108%',
    height: '3px',
    opacity: 0.9,
    layer: 'front',
    background:
      'linear-gradient(90deg, transparent, rgba(255,130,130,0.9), rgba(255,205,205,0.85), transparent)',
    shadow: '0 0 20px rgba(255,99,99,0.7)',
  },
  {
    id: 'r3',
    top: '4%',
    left: '-24%',
    width: '122%',
    height: '88px',
    opacity: 0.85,
    layer: 'front',
    background:
      'linear-gradient(180deg, rgba(255,96,96,0.92) 0%, rgba(214,34,42,0.82) 22%, rgba(92,10,16,0.6) 68%, rgba(7,7,9,0.05) 100%)',
    shadow: '0 -2px 24px rgba(255,80,80,0.28)',
  },
  {
    id: 'r4',
    top: '23%',
    left: '-12%',
    width: '115%',
    height: '2px',
    opacity: 0.95,
    layer: 'front',
    background:
      'linear-gradient(90deg, transparent, rgba(255,140,140,0.95), rgba(255,220,220,0.9), transparent)',
    shadow: '0 0 18px rgba(255,99,99,0.75)',
  },
  {
    id: 'r5',
    top: '31%',
    left: '-14%',
    width: '126%',
    height: '96px',
    opacity: 0.92,
    layer: 'front',
    background:
      'linear-gradient(180deg, rgba(255,104,104,0.95) 0%, rgba(224,38,48,0.88) 18%, rgba(108,12,20,0.68) 65%, rgba(7,7,9,0.04) 100%)',
    shadow: '0 -4px 28px rgba(255,85,85,0.34)',
  },
  {
    id: 'r6',
    top: '53%',
    left: '-22%',
    width: '118%',
    height: '58px',
    opacity: 0.72,
    layer: 'back',
    background:
      'linear-gradient(180deg, rgba(255,88,88,0.75) 0%, rgba(155,18,28,0.58) 38%, rgba(7,7,9,0.04) 100%)',
  },
  {
    id: 'r7',
    top: '68%',
    left: '-6%',
    width: '110%',
    height: '2.5px',
    opacity: 0.85,
    layer: 'front',
    background:
      'linear-gradient(90deg, transparent, rgba(255,118,118,0.92), rgba(255,185,185,0.7), transparent)',
    shadow: '0 0 16px rgba(255,99,99,0.65)',
  },
  {
    id: 'r8',
    top: '76%',
    left: '-16%',
    width: '112%',
    height: '72px',
    opacity: 0.65,
    layer: 'back',
    background:
      'linear-gradient(180deg, rgba(240,68,74,0.72) 0%, rgba(128,14,22,0.52) 42%, rgba(7,7,9,0.02) 100%)',
  },
  {
    id: 'r9',
    top: '96%',
    left: '-10%',
    width: '96%',
    height: '44px',
    opacity: 0.48,
    layer: 'back',
    background:
      'linear-gradient(180deg, rgba(220,54,64,0.52) 0%, rgba(92,10,16,0.38) 50%, transparent 100%)',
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
    <section id="main" className="relative overflow-hidden bg-[#070709]">
      {/* Full-viewport Raycast-style hero */}
      <div
        ref={heroRef}
        onMouseMove={handleMouseMove}
        onMouseLeave={handleMouseLeave}
        className="relative flex min-h-screen flex-col items-center justify-center overflow-hidden px-6 pt-24 pb-16"
      >
        {/* Interactive diagonal crimson glass ribbons */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 flex items-center justify-center overflow-hidden select-none"
        >
          {/* Ambient central crimson bloom */}
          <motion.div
            initial={{ opacity: 0, scale: 0.85 }}
            animate={{ opacity: 1, scale: 1 }}
            transition={{ duration: 1.1, delay: 0.42, ease: EASE_OUT_EXPO }}
            className="absolute h-[540px] w-[540px] rounded-full bg-[radial-gradient(circle,rgba(239,68,68,0.22)_0%,rgba(153,27,27,0.12)_45%,transparent_72%)] blur-2xl sm:h-[680px] sm:w-[680px]"
          />

          {/* 45deg rotated ribbon cluster */}
          <div className="relative h-[620px] w-[720px] rotate-45 sm:h-[760px] sm:w-[920px]">
            {RIBBONS.map((ribbon, index) => {
              const isFront = ribbon.layer === 'front'
              return (
                <motion.div
                  key={ribbon.id}
                  style={{
                    x: isFront ? frontX : backX,
                    y: isFront ? frontY : backY,
                    top: ribbon.top,
                    left: ribbon.left,
                    width: ribbon.width,
                    height: ribbon.height,
                  }}
                  className="absolute"
                >
                  <motion.div
                    initial={{ opacity: 0, x: -75, scaleX: 0.55 }}
                    animate={{ opacity: ribbon.opacity, x: 0, scaleX: 1 }}
                    transition={{
                      duration: 0.95,
                      delay: 0.45 + index * 0.055,
                      ease: EASE_OUT_EXPO,
                    }}
                    style={{
                      background: ribbon.background,
                      boxShadow: ribbon.shadow,
                    }}
                    className="raycast-ribbon h-full w-full origin-left"
                  />
                </motion.div>
              )
            })}
          </div>

          {/* Cursor-following specular highlight */}
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ duration: 0.8, delay: 0.85 }}
            className="raycast-cursor-sheen absolute inset-0"
          />

          {/* Deep vignette edges */}
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_78%_75%_at_50%_48%,transparent_36%,#070709_92%)]" />
          <div className="absolute inset-x-0 bottom-0 h-36 bg-gradient-to-t from-[#070709] to-transparent" />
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
            className="mx-auto mt-5 max-w-lg text-base leading-relaxed text-[#b4b4ba] sm:text-[17px]"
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
              className="inline-flex items-center gap-2 rounded-xl bg-[#ececef] px-5 py-2.5 text-sm font-semibold text-[#0a0a0c] shadow-[0_8px_30px_rgba(0,0,0,0.5),inset_0_1px_0_rgba(255,255,255,0.85)] transition-colors hover:bg-white"
            >
              <Download className="h-4 w-4" />
              Download VelaDrop
            </motion.a>
          </motion.div>

          <motion.p
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.5, delay: 0.42, ease: EASE_OUT_EXPO }}
            className="mt-4 font-mono text-[11px] text-[#7a7a82]"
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
