import { Download, Send } from 'lucide-react'
import { motion } from 'motion/react'

export function Header() {
  return (
    <motion.header
      initial={{ opacity: 0, y: -12 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.5, delay: 0.15, ease: [0.16, 1, 0.3, 1] }}
      className="fixed inset-x-0 top-4 z-50 px-4"
    >
      <div className="mx-auto flex max-w-5xl items-center justify-between rounded-2xl border border-white/[0.08] bg-[#0b0e17]/75 px-4 py-2.5 shadow-[0_8px_32px_rgba(0,0,0,0.45),inset_0_1px_0_rgba(255,255,255,0.06)] backdrop-blur-xl">
        <a
          href="#main"
          className="flex items-center gap-2.5 text-sm font-semibold tracking-tight text-white"
        >
          <span className="flex h-7 w-7 items-center justify-center rounded-lg bg-gradient-to-b from-sky-400 to-blue-600 text-white shadow-[0_0_16px_rgba(59,130,246,0.45)]">
            <Send className="h-3.5 w-3.5" />
          </span>
          VelaDrop
        </a>

        <nav className="hidden items-center gap-7 text-[13px] font-medium text-[#94a3b8] md:flex">
          <a href="#main" className="transition-colors hover:text-white">
            Main
          </a>
          <a href="#information" className="transition-colors hover:text-white">
            Information
          </a>
          <a href="#downloads" className="transition-colors hover:text-white">
            Downloads
          </a>
        </nav>

        <a
          href="#downloads"
          className="inline-flex items-center gap-1.5 rounded-lg bg-[#e8edf5] px-3.5 py-1.5 text-[13px] font-semibold text-[#06080f] shadow-[inset_0_1px_0_rgba(255,255,255,0.85)] transition-colors hover:bg-white"
        >
          <Download className="h-3.5 w-3.5" />
          Download
        </a>
      </div>
    </motion.header>
  )
}
