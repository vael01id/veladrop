import { ArrowUpRight, Image, Sparkles } from 'lucide-react'
import { motion } from 'motion/react'

interface MainProps {
  screenshotSrc?: string
}

export function Main({ screenshotSrc }: MainProps) {
  return (
    <section
      id="main"
      className="hero-aurora relative overflow-hidden pt-32 sm:pt-40"
    >
      <div
        aria-hidden="true"
        className="hero-fluted pointer-events-none absolute inset-0 select-none opacity-90"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 bottom-0 h-40 select-none bg-gradient-to-t from-zinc-950 via-zinc-950/70 to-transparent"
      />

      <div className="relative z-10 mx-auto max-w-5xl px-6 text-center">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.5, ease: 'easeOut' }}
        >
          <div className="inline-flex items-center gap-2 rounded-full border border-white/20 bg-white/10 px-3.5 py-1.5 text-xs font-medium text-white/95 backdrop-blur-md">
            <Sparkles className="h-3.5 w-3.5 text-emerald-300" />
            Transfer File Cepat &amp; Privat • v1.0
          </div>

          <h1 className="mx-auto mt-7 max-w-3xl text-4xl font-semibold tracking-tight text-white sm:text-6xl sm:leading-[1.08]">
            Kirim File Lebih Cepat
            <br />
            Lintas Perangkat
          </h1>

          <p className="mx-auto mt-5 max-w-xl text-sm leading-relaxed text-white/75 sm:text-base">
            Transfer dan bagikan file antar perangkat dalam hitungan detik.
            Ringan, aman, dan langsung jalan tanpa konfigurasi yang rumit.
          </p>

          <motion.a
            href="#downloads"
            whileHover={{ scale: 1.02 }}
            whileTap={{ scale: 0.98 }}
            className="mt-8 inline-flex items-center gap-2 rounded-lg bg-white px-6 py-3 text-sm font-semibold text-zinc-950 shadow-lg shadow-black/30 transition-colors hover:bg-zinc-100"
          >
            Download VelaDrop
            <ArrowUpRight className="h-4 w-4" />
          </motion.a>
        </motion.div>
      </div>

      <motion.div
        initial={{ opacity: 0, y: 28 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.6, delay: 0.12, ease: 'easeOut' }}
        className="relative z-10 mx-auto mt-16 max-w-5xl px-4 sm:mt-20 sm:px-6"
      >
        <div
          aria-hidden="true"
          className="pointer-events-none absolute -left-2 bottom-0 hidden h-56 w-64 rounded-t-2xl border border-b-0 border-white/15 bg-white/[0.06] p-2 pb-0 backdrop-blur-md md:block"
        >
          <div className="h-full w-full rounded-t-xl border border-b-0 border-white/10 bg-zinc-950/75" />
        </div>

        <div className="relative mx-auto max-w-4xl rounded-t-2xl border border-b-0 border-white/25 bg-white/10 p-2 pb-0 shadow-[0_-12px_64px_-12px_rgba(37,99,235,0.45)] backdrop-blur-xl">
          <div className="overflow-hidden rounded-t-xl border border-b-0 border-white/15 bg-zinc-950/90">
            <div className="flex items-center gap-2 border-b border-white/10 bg-zinc-900/70 px-4 py-2.5">
              <span className="h-2.5 w-2.5 rounded-full bg-white/20" />
              <span className="h-2.5 w-2.5 rounded-full bg-white/20" />
              <span className="h-2.5 w-2.5 rounded-full bg-white/20" />
              <span className="ml-2 text-xs font-medium text-zinc-400">
                VelaDrop
              </span>
            </div>

            {screenshotSrc ? (
              <img
                src={screenshotSrc}
                alt="VelaDrop App Screenshot"
                className="block h-auto w-full"
              />
            ) : (
              <div className="flex aspect-[16/9] flex-col items-center justify-center gap-3 bg-gradient-to-b from-zinc-900/90 to-zinc-950 px-6 text-center">
                <div className="flex h-12 w-12 items-center justify-center rounded-xl border border-white/10 bg-white/5 text-zinc-300">
                  <Image className="h-6 w-6" />
                </div>
                <p className="text-sm font-medium text-zinc-200">
                  App Screenshot Preview
                </p>
                <p className="max-w-sm text-xs text-zinc-500">
                  Area screenshot aplikasi VelaDrop — siap diganti gambar asli.
                </p>
              </div>
            )}
          </div>
        </div>
      </motion.div>
    </section>
  )
}
