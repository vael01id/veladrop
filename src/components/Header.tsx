import { useEffect, useState } from 'react'
import { ArrowUpRight, Download } from 'lucide-react'
import { GITHUB_REPO_URL } from '../lib/githubRelease'
import { VelaLogo } from './VelaLogo'

const NAV_LINKS = [
  { label: 'Features', href: '#showcase' },
  { label: 'Details', href: '#details' },
  { label: 'Download', href: '#downloads' },
]

const HERO_SCROLL_THRESHOLD = 420

export function Header() {
  const [scrolledPastHero, setScrolledPastHero] = useState(false)

  useEffect(() => {
    const syncScroll = () => {
      const next = window.scrollY >= HERO_SCROLL_THRESHOLD
      setScrolledPastHero((prev) => (prev === next ? prev : next))
    }

    syncScroll()
    window.addEventListener('scroll', syncScroll, { passive: true })
    return () => window.removeEventListener('scroll', syncScroll)
  }, [])

  return (
    <header
      className={`fixed inset-x-0 top-0 z-50 border-b backdrop-blur-md transition-colors duration-200 ${
        scrolledPastHero
          ? 'border-white/[0.08] bg-[#0b0d12]/88'
          : 'border-white/[0.05] bg-[#0b0d12]/62'
      }`}
    >
      <div className="mx-auto flex h-14 max-w-5xl items-center justify-between px-4 sm:px-6">
        <a
          href="#main"
          className="flex items-center gap-2.5 text-[14px] font-semibold tracking-[-0.02em] text-[#f5f7fa] transition-opacity hover:opacity-90"
        >
          <VelaLogo className="h-[18px] w-[18px] text-[#f5f7fa]" />
          <span>Vela</span>
        </a>

        <nav aria-label="Primary" className="hidden items-center gap-1 md:flex">
          {NAV_LINKS.map((link) => (
            <a
              key={link.href}
              href={link.href}
              className="rounded-lg px-3 py-1.5 text-[13px] font-medium text-[#8b95a5] transition-colors hover:bg-white/[0.04] hover:text-[#f5f7fa]"
            >
              {link.label}
            </a>
          ))}
          <a
            href={GITHUB_REPO_URL}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1 rounded-lg px-3 py-1.5 text-[13px] font-medium text-[#8b95a5] transition-colors hover:bg-white/[0.04] hover:text-[#f5f7fa]"
          >
            GitHub
            <ArrowUpRight className="h-3.5 w-3.5 opacity-60" />
          </a>
        </nav>

        <a
          href="#downloads"
          className={`inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-[13px] font-medium transition-all duration-200 ${
            scrolledPastHero
              ? 'border border-transparent bg-[#f5f7fa] font-semibold text-[#0b0d12] hover:bg-white'
              : 'border border-white/12 bg-white/[0.04] text-[#f5f7fa] hover:bg-white/[0.08]'
          }`}
        >
          <Download className="h-3.5 w-3.5" />
          Download
        </a>
      </div>
    </header>
  )
}
