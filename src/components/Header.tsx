import { ArrowUpRight, Download } from 'lucide-react'
import { motion } from 'motion/react'
import { GITHUB_REPO_URL } from '../lib/githubRelease'
import { VelaLogo } from './VelaLogo'

interface HeaderProps {
  version: string
}

const NAV_LINKS = [
  { label: 'Experience', href: '#showcase' },
  { label: 'Architecture', href: '#architecture' },
  { label: 'Downloads', href: '#downloads' },
]

export function Header({ version }: HeaderProps) {
  return (
    <motion.header
      initial={{ opacity: 0, y: -10 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.45, ease: [0.16, 1, 0.3, 1] }}
      className="fixed inset-x-0 top-4 z-50 px-4"
    >
      <div className="mx-auto flex max-w-5xl items-center justify-between rounded-2xl border border-white/[0.08] bg-[#14171e]/82 px-4 py-2.5 shadow-[0_12px_36px_rgba(0,0,0,0.55),inset_0_1px_0_rgba(255,255,255,0.07)] backdrop-blur-xl">
        <a
          href="#main"
          className="flex items-center gap-2.5 text-[14px] font-semibold tracking-[-0.02em] text-[#f5f7fa] transition-opacity hover:opacity-90"
        >
          <VelaLogo className="h-[18px] w-[18px] text-[#f5f7fa]" />
          <span>Vela</span>
          <span className="hidden rounded-md border border-white/[0.08] bg-[#1a1e28] px-1.5 py-0.5 font-mono text-[10px] font-medium text-[#8b95a5] sm:inline-block">
            {version}
          </span>
        </a>

        <nav
          aria-label="Primary"
          className="hidden items-center gap-1 md:flex"
        >
          {NAV_LINKS.map((link) => (
            <a
              key={link.href}
              href={link.href}
              className="rounded-lg px-3 py-1.5 text-[13px] font-medium text-[#8b95a5] transition-colors hover:bg-white/[0.05] hover:text-[#f5f7fa]"
            >
              {link.label}
            </a>
          ))}
          <a
            href={GITHUB_REPO_URL}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1 rounded-lg px-3 py-1.5 text-[13px] font-medium text-[#8b95a5] transition-colors hover:bg-white/[0.05] hover:text-[#f5f7fa]"
          >
            GitHub
            <ArrowUpRight className="h-3.5 w-3.5 opacity-60" />
          </a>
        </nav>

        <a
          href="#downloads"
          className="inline-flex items-center gap-1.5 rounded-lg bg-[#f5f7fa] px-3.5 py-1.5 text-[13px] font-semibold text-[#0b0d12] shadow-[inset_0_1px_0_rgba(255,255,255,0.9)] transition-colors hover:bg-white"
        >
          <Download className="h-3.5 w-3.5" />
          Download
        </a>
      </div>
    </motion.header>
  )
}
