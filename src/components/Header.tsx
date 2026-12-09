import { useEffect, useState } from 'react'
import { Send } from 'lucide-react'

export function Header() {
  const [scrolled, setScrolled] = useState(false)

  useEffect(() => {
    const handleScroll = () => {
      setScrolled(window.scrollY > 24)
    }

    handleScroll()
    window.addEventListener('scroll', handleScroll, { passive: true })
    return () => window.removeEventListener('scroll', handleScroll)
  }, [])

  return (
    <header
      className={`fixed inset-x-0 top-0 z-50 border-b transition-colors duration-300 ${
        scrolled
          ? 'border-white/10 bg-[#03050f]/80 backdrop-blur-md'
          : 'border-transparent bg-transparent'
      }`}
    >
      <div className="mx-auto flex max-w-6xl items-center justify-between px-6 py-5">
        <a
          href="#main"
          className="flex items-center gap-2.5 text-base font-semibold tracking-tight text-white"
        >
          <span className="flex h-8 w-8 items-center justify-center rounded-lg bg-white/10 text-white backdrop-blur-sm">
            <Send className="h-4 w-4" />
          </span>
          VelaDrop
        </a>

        <nav className="hidden items-center gap-8 text-sm font-medium text-white/80 md:flex">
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
          className="rounded-lg bg-white px-4 py-2 text-sm font-semibold text-zinc-950 shadow-sm transition-colors hover:bg-zinc-200"
        >
          Download
        </a>
      </div>
    </header>
  )
}
