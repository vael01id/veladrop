import { Download, Send } from 'lucide-react'

export function Header() {
  return (
    <header className="sticky top-0 z-50 border-b border-zinc-800 bg-zinc-950/80 backdrop-blur">
      <div className="mx-auto flex max-w-5xl items-center justify-between px-6 py-4">
        <a
          href="#main"
          className="flex items-center gap-2 text-lg font-semibold tracking-tight text-zinc-100"
        >
          <span className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
            <Send className="h-4 w-4" />
          </span>
          VelaDrop
        </a>

        <nav className="hidden items-center gap-6 text-sm text-zinc-400 sm:flex">
          <a href="#main" className="transition-colors hover:text-zinc-100">
            Main
          </a>
          <a href="#information" className="transition-colors hover:text-zinc-100">
            Information
          </a>
          <a href="#downloads" className="transition-colors hover:text-zinc-100">
            Downloads
          </a>
        </nav>

        <a
          href="#downloads"
          className="inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-3.5 py-2 text-sm font-medium text-white transition-colors hover:bg-indigo-400"
        >
          <Download className="h-4 w-4" />
          Download
        </a>
      </div>
    </header>
  )
}
