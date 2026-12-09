import { ArrowUpRight, Download, Image } from 'lucide-react'
import { motion } from 'motion/react'

interface MainProps {
  screenshotSrc?: string
}

export function Main({ screenshotSrc }: MainProps) {
  return (
    <section
      id="main"
      className="raycast-hero-glow relative overflow-hidden pt-36 pb-20 sm:pt-44 sm:pb-28"
    >
      <div
        aria-hidden="true"
        className="raycast-stripes pointer-events-none absolute inset-0 select-none"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 bottom-0 h-36 select-none bg-gradient-to-t from-[#07080a] to-transparent"
      />

      <div className="relative z-10 mx-auto max-w-4xl px-6 text-center">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.45, ease: 'easeOut' }}
        >
          <div className="inline-flex items-center gap-2 rounded-full border border-white/[0.1] bg-white/[0.04] px-3.5 py-1 text-xs font-medium text-[#e6e6e6] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)] backdrop-blur-md">
            <span className="h-1.5 w-1.5 rounded-full bg-[#FF6363] shadow-[0_0_8px_#FF6363]" />
            VelaDrop v1.0 — Cepat, Privat &amp; Lintas Perangkat
          </div>

          <h1 className="mx-auto mt-6 max-w-3xl bg-gradient-to-b from-white via-white to-white/70 bg-clip-text text-4xl font-semibold tracking-[-0.035em] text-transparent sm:text-6xl lg:text-[66px] lg:leading-[1.06]">
            Kirim File Lebih Cepat
            <br />
            Lintas Perangkat.
          </h1>

          <p className="mx-auto mt-5 max-w-xl text-base leading-relaxed text-[#9c9c9d] sm:text-lg">
            Transfer dan bagikan file antar perangkat dalam hitungan detik.
            Ringan, aman, dan langsung jalan tanpa konfigurasi yang rumit.
          </p>

          <div className="mt-8 flex flex-wrap items-center justify-center gap-3">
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
          </div>

          <p className="mt-4 font-mono text-xs text-[#6f7074]">
            v1.0.0 &nbsp;•&nbsp; Windows, Linux &amp; Android
          </p>
        </motion.div>
      </div>

      <motion.div
        initial={{ opacity: 0, y: 24 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.55, delay: 0.12, ease: 'easeOut' }}
        className="relative z-10 mx-auto mt-16 max-w-4xl px-4 sm:mt-20 sm:px-6"
      >
        <div className="overflow-hidden rounded-2xl border border-white/[0.12] bg-[#0e0f12]/90 shadow-[0_24px_80px_rgba(0,0,0,0.85),0_0_90px_-25px_rgba(255,99,99,0.28),inset_0_1px_0_rgba(255,255,255,0.12)] backdrop-blur-2xl">
          <div className="flex items-center justify-between border-b border-white/[0.07] bg-white/[0.02] px-4 py-3">
            <div className="flex items-center gap-2">
              <span className="h-2.5 w-2.5 rounded-full bg-white/15" />
              <span className="h-2.5 w-2.5 rounded-full bg-white/15" />
              <span className="h-2.5 w-2.5 rounded-full bg-white/15" />
            </div>
            <span className="text-xs font-medium text-[#9c9c9d]">VelaDrop</span>
            <span className="rounded-md border border-white/[0.08] bg-white/[0.04] px-2 py-0.5 font-mono text-[11px] text-[#8a8b8e]">
              v1.0
            </span>
          </div>

          {screenshotSrc ? (
            <img
              src={screenshotSrc}
              alt="VelaDrop App Screenshot"
              className="block h-auto w-full"
            />
          ) : (
            <div className="flex aspect-[16/9] flex-col items-center justify-center gap-3 bg-[radial-gradient(ellipse_at_top,rgba(255,99,99,0.08),transparent_65%)] px-6 text-center">
              <div className="flex h-12 w-12 items-center justify-center rounded-xl border border-white/[0.1] bg-white/[0.04] text-[#e6e6e6]">
                <Image className="h-6 w-6" />
              </div>
              <p className="text-sm font-medium text-white">
                App Screenshot Preview
              </p>
              <p className="max-w-sm text-xs text-[#8a8b8e]">
                Area screenshot aplikasi VelaDrop — siap diganti gambar asli.
              </p>
            </div>
          )}
        </div>
      </motion.div>
    </section>
  )
}
