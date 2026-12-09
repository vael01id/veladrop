import { ArrowUpRight } from 'lucide-react'
import { GITHUB_REPO_URL } from '../lib/githubRelease'
import { VelaLogo } from './VelaLogo'

interface FooterProps {
  version: string
}

export function Footer({ version }: FooterProps) {
  return (
    <footer className="border-t border-white/[0.06] bg-[#090b10] px-6 py-10">
      <div className="mx-auto flex max-w-5xl flex-col items-start justify-between gap-6 sm:flex-row sm:items-center">
        <div className="flex items-center gap-3">
          <VelaLogo className="h-[18px] w-[18px] text-[#f5f7fa]" />
          <div>
            <div className="flex items-center gap-2 text-[13.5px] font-semibold text-[#f5f7fa]">
              <span>Vela</span>
              <span className="font-mono text-[11px] font-normal text-[#6d778a]">
                {version}
              </span>
            </div>
            <p className="text-[12px] text-[#6d778a]">
              Local-first, zero-cloud P2P file &amp; clipboard bridge.
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-[12.5px] text-[#8b95a5]">
          <a
            href={GITHUB_REPO_URL}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1 transition-colors hover:text-[#f5f7fa]"
          >
            GitHub
            <ArrowUpRight className="h-3 w-3 opacity-60" />
          </a>
          <a
            href={`${GITHUB_REPO_URL}/releases`}
            target="_blank"
            rel="noreferrer"
            className="transition-colors hover:text-[#f5f7fa]"
          >
            Releases
          </a>
          <a
            href={`${GITHUB_REPO_URL}/blob/main/packaging/linux/PUBLISHING.md`}
            target="_blank"
            rel="noreferrer"
            className="transition-colors hover:text-[#f5f7fa]"
          >
            Linux Guide
          </a>
          <a
            href={`${GITHUB_REPO_URL}/blob/main/LICENSE`}
            target="_blank"
            rel="noreferrer"
            className="font-mono text-[11.5px] text-[#6d778a] transition-colors hover:text-[#f5f7fa]"
          >
            GPL-3.0
          </a>
        </div>
      </div>
    </footer>
  )
}
