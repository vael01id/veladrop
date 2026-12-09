import { Download, Info } from 'lucide-react'
import { motion } from 'motion/react'

export function Main() {
  return (
    <section id="main" className="px-6 py-24 sm:py-32">
      <motion.div
        initial={{ opacity: 0, y: 16 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.45, ease: 'easeOut' }}
        className="mx-auto max-w-3xl text-center"
      >
        <h1 className="text-4xl font-bold tracking-tight text-zinc-100 sm:text-5xl">
          VelaDrop
        </h1>
        <p className="mt-4 text-base text-zinc-400 sm:text-lg">
          Transfer dan bagikan file antar perangkat dengan cepat, sederhana, dan
          aman tanpa konfigurasi yang rumit.
        </p>

        <div className="mt-8 flex flex-wrap items-center justify-center gap-4">
          <a
            href="#downloads"
            className="inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-5 py-2.5 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-400"
          >
            <Download className="h-4 w-4" />
            Download Sekarang
          </a>
          <a
            href="#information"
            className="inline-flex items-center gap-2 rounded-lg border border-zinc-800 bg-zinc-900 px-5 py-2.5 text-sm font-medium text-zinc-200 transition-colors hover:bg-zinc-800"
          >
            <Info className="h-4 w-4" />
            Pelajari Lebih Lanjut
          </a>
        </div>
      </motion.div>
    </section>
  )
}
