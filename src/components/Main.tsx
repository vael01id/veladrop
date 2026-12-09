import { ArrowUpRight, Download } from 'lucide-react'
import { motion } from 'motion/react'
import { FeatureShowcase } from './FeatureShowcase'

interface MainProps {
  screenshotSrc?: string
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

export function Main({ screenshotSrc }: MainProps) {
  return (
    <section
      id="main"
      className="raycast-hero-glow relative overflow-hidden pt-36 pb-20 sm:pt-44 sm:pb-28"
    >
      <motion.div
        aria-hidden="true"
        initial={{ opacity: 0, scale: 1.08 }}
        animate={{ opacity: 1, scale: 1 }}
        transition={{ duration: 1.1, ease: EASE_OUT_EXPO }}
        className="raycast-stripes pointer-events-none absolute inset-0 select-none"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 bottom-0 h-36 select-none bg-gradient-to-t from-[#07080a] to-transparent"
      />

      <div className="relative z-10 mx-auto max-w-4xl px-6 text-center">
        <motion.div
          initial={{ opacity: 0, y: 18, filter: 'blur(8px)' }}
          animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
          transition={{ duration: 0.6, delay: 0.08, ease: EASE_OUT_EXPO }}
          className="inline-flex items-center gap-2 rounded-full border border-white/[0.1] bg-white/[0.04] px-3.5 py-1 text-xs font-medium text-[#e6e6e6] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)] backdrop-blur-md"
        >
          <span className="h-1.5 w-1.5 rounded-full bg-[#FF6363] shadow-[0_0_8px_#FF6363]" />
          VelaDrop v1.0 — Cepat, Privat &amp; Lintas Perangkat
        </motion.div>

        <h1 className="mx-auto mt-6 max-w-3xl text-4xl font-semibold tracking-[-0.035em] sm:text-6xl lg:text-[66px] lg:leading-[1.06]">
          <motion.span
            initial={{ opacity: 0, y: 18, filter: 'blur(8px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.65, delay: 0.16, ease: EASE_OUT_EXPO }}
            className="block bg-gradient-to-b from-white via-white to-white/75 bg-clip-text text-transparent"
          >
            Kirim File Lebih Cepat
          </motion.span>
          <motion.span
            initial={{ opacity: 0, y: 18, filter: 'blur(8px)' }}
            animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
            transition={{ duration: 0.65, delay: 0.24, ease: EASE_OUT_EXPO }}
            className="block bg-gradient-to-b from-white via-white to-white/65 bg-clip-text text-transparent"
          >
            Lintas Perangkat.
          </motion.span>
        </h1>

        <motion.p
          initial={{ opacity: 0, y: 18, filter: 'blur(8px)' }}
          animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
          transition={{ duration: 0.65, delay: 0.32, ease: EASE_OUT_EXPO }}
          className="mx-auto mt-5 max-w-xl text-base leading-relaxed text-[#9c9c9d] sm:text-lg"
        >
          Transfer dan bagikan file antar perangkat dalam hitungan detik.
          Ringan, aman, dan langsung jalan tanpa konfigurasi yang rumit.
        </motion.p>

        <motion.div
          initial={{ opacity: 0, y: 18, filter: 'blur(8px)' }}
          animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
          transition={{ duration: 0.65, delay: 0.4, ease: EASE_OUT_EXPO }}
          className="mt-8 flex flex-wrap items-center justify-center gap-3"
        >
          <motion.a
            href="#downloads"
            whileHover={{ scale: 1.02 }}
            whileTap={{ scale: 0.98 }}
            className="inline-flex items-center gap-2 rounded-xl bg-[#e6e6e6] px-5 py-2.5 text-sm font-semibold text-[#07080a] shadow-[0_1px_2px_rgba(0,0,0,0.45),inset_0_1px_0_rgba(255,255,255,0.7)] transition-colors hover:bg-white"
          >
            <Download className="h-4 w-4" />
            Download VelaDrop
          </motion.a>
          <a
            href="#information"
            className="inline-flex items-center gap-1.5 rounded-xl border border-white/[0.12] bg-white/[0.06] px-5 py-2.5 text-sm font-medium text-white backdrop-blur-md transition-colors hover:bg-white/[0.1]"
          >
            Pelajari Fitur
            <ArrowUpRight className="h-4 w-4 text-[#9c9c9d]" />
          </a>
        </motion.div>

        <motion.p
          initial={{ opacity: 0, y: 12 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.55, delay: 0.48, ease: EASE_OUT_EXPO }}
          className="mt-4 font-mono text-xs text-[#6f7074]"
        >
          v1.0.0 &nbsp;•&nbsp; Windows, Linux &amp; Android
        </motion.p>
      </div>

      <motion.div
        initial={{ opacity: 0, y: 36, scale: 0.96 }}
        animate={{ opacity: 1, y: 0, scale: 1 }}
        transition={{ duration: 0.75, delay: 0.52, ease: EASE_OUT_EXPO }}
        className="relative z-10 mx-auto mt-14 px-4 sm:mt-16 sm:px-6"
      >
        <FeatureShowcase screenshotSrc={screenshotSrc} />
      </motion.div>
    </section>
  )
}
