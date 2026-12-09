import { useEffect, useState } from 'react'
import { ArrowUpRight, Download, Menu, X } from 'lucide-react'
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
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false)

  useEffect(() => {
    const syncScroll = () => {
      const next = window.scrollY >= HERO_SCROLL_THRESHOLD
      setScrolledPastHero((prev) => (prev === next ? prev : next))
    }

    syncScroll()
    window.addEventListener('scroll', syncScroll, { passive: true })
    return () => window.removeEventListener('scroll', syncScroll)
  }, [])

  useEffect(() => {
    if (!mobileMenuOpen) return
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setMobileMenuOpen(false)
      }
    }
    const mq = window.matchMedia('(min-width: 768px)')
    const handleResize = (event: MediaQueryListEvent) => {
      if (event.matches) setMobileMenuOpen(false)
    }
    window.addEventListener('keydown', handleKeyDown)
    mq.addEventListener('change', handleResize)
    return () => {
      window.removeEventListener('keydown', handleKeyDown)
      mq.removeEventListener('change', handleResize)
    }
  }, [mobileMenuOpen])

  const closeMobileMenu = () => setMobileMenuOpen(false)

  return (
    <header className="fixed inset-x-0 top-3 z-50 px-3 sm:top-4 sm:px-4">
      <div
        className={`mx-auto flex h-13 max-w-4xl items-center justify-between gap-3 rounded-2xl border px-3.5 backdrop-blur-xl transition-all duration-200 sm:h-14 sm:px-4 ${
          scrolledPastHero || mobileMenuOpen
            ? 'border-white/[0.11] bg-[#0b0d12]/88 shadow-[0_14px_40px_rgba(0,0,0,0.58),inset_0_1px_0_rgba(255,255,255,0.08)]'
            : 'border-white/[0.08] bg-[#0b0d12]/72 shadow-[0_10px_32px_rgba(0,0,0,0.42),inset_0_1px_0_rgba(255,255,255,0.06)]'
        }`}
      >
        <a
          href="#main"
          onClick={closeMobileMenu}
          className="flex shrink-0 items-center gap-2 text-[14px] font-semibold tracking-[-0.02em] text-[#f5f7fa] transition-opacity hover:opacity-90 sm:gap-2.5"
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

        <div className="flex shrink-0 items-center gap-2">
          <a
            href="#downloads"
            onClick={closeMobileMenu}
            className={`inline-flex items-center gap-1.5 rounded-full px-3.5 py-1.5 text-[12.5px] font-medium transition-all duration-200 sm:px-4 sm:text-[13px] ${
              scrolledPastHero
                ? 'border border-transparent bg-[#f5f7fa] font-semibold text-[#0b0d12] hover:bg-white'
                : 'border border-white/14 bg-white/[0.05] text-[#f5f7fa] hover:bg-white/[0.1]'
            }`}
          >
            <Download className="h-3.5 w-3.5" />
            Download
          </a>

          <button
            type="button"
            aria-label={mobileMenuOpen ? 'Close menu' : 'Open menu'}
            aria-expanded={mobileMenuOpen}
            aria-controls="mobile-nav-drawer"
            onClick={() => setMobileMenuOpen((open) => !open)}
            className="inline-flex h-8 w-8 cursor-pointer items-center justify-center rounded-full border border-white/14 bg-white/[0.05] text-[#f5f7fa] transition-colors hover:bg-white/[0.1] md:hidden"
          >
            {mobileMenuOpen ? (
              <X className="h-4 w-4" />
            ) : (
              <Menu className="h-4 w-4" />
            )}
          </button>
        </div>
      </div>

      {mobileMenuOpen && (
        <div id="mobile-nav-drawer" className="mx-auto mt-2 max-w-4xl md:hidden">
          <nav
            aria-label="Mobile"
            className="divide-y divide-white/[0.06] overflow-hidden rounded-2xl border border-white/[0.09] bg-[#14171e]/96 shadow-[0_20px_48px_rgba(0,0,0,0.68)] backdrop-blur-xl"
          >
            {NAV_LINKS.map((link) => (
              <a
                key={link.href}
                href={link.href}
                onClick={closeMobileMenu}
                className="flex items-center justify-between px-4 py-3 text-[14px] font-medium text-[#d6dde8] transition-colors hover:bg-[#1e2330] hover:text-[#f5f7fa]"
              >
                <span>{link.label}</span>
              </a>
            ))}
            <a
              href={GITHUB_REPO_URL}
              target="_blank"
              rel="noreferrer"
              onClick={closeMobileMenu}
              className="flex items-center justify-between px-4 py-3 text-[14px] font-medium text-[#d6dde8] transition-colors hover:bg-[#1e2330] hover:text-[#f5f7fa]"
            >
              <span>GitHub</span>
              <ArrowUpRight className="h-4 w-4 text-[#8b95a5]" />
            </a>
          </nav>
        </div>
      )}
    </header>
  )
}
