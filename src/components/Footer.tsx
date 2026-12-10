import { ArrowUpRight } from 'lucide-react'
import { GITHUB_REPO_URL } from '../lib/githubRelease'
import { VelaLogo } from './VelaLogo'

interface FooterProps {
  version: string
}

export function Footer({ version }: FooterProps) {
  return (
    <footer
      data-version={version}
      className="border-t border-white/[0.08] bg-[#0b0d12] px-5 py-9 sm:px-6 sm:py-10"
    >
      <div className="mx-auto flex max-w-5xl flex-col items-start justify-between gap-5 sm:flex-row sm:items-center">
        <div className="flex min-w-0 items-start gap-3 sm:items-center">
          <VelaLogo className="mt-0.5 h-[18px] w-[18px] shrink-0 text-[#f5f7fa] sm:mt-0" />
          <div className="flex min-w-0 flex-col gap-0.5 sm:flex-row sm:flex-wrap sm:items-center sm:gap-x-2.5 sm:gap-y-0.5">
            <span className="text-[13.5px] font-semibold tracking-[-0.015em] text-[#f5f7fa]">
              Vela
            </span>
            <span className="text-[12.5px] leading-relaxed text-[#8b95a5]">
              Direct local file and clipboard sharing.
            </span>
            <span
              aria-hidden="true"
              className="hidden text-[#4b5568] sm:inline"
            >
              ·
            </span>
            <span className="text-[12.5px] leading-relaxed text-[#8b95a5]">
              Built by{' '}
              <a
                href="https://github.com/vael01id"
                target="_blank"
                rel="noreferrer"
                className="text-[#c5cdd9] transition-colors hover:text-[#f5f7fa]"
              >
                vael01id
              </a>{' '}
              &amp;{' '}
              <a
                href="https://github.com/Rasyid2567"
                target="_blank"
                rel="noreferrer"
                className="text-[#c5cdd9] transition-colors hover:text-[#f5f7fa]"
              >
                Rasyid2567
              </a>
            </span>
          </div>
        </div>

        <nav
          aria-label="Footer"
          className="flex flex-wrap items-center gap-x-5 gap-y-2.5 text-[12.5px] text-[#8b95a5]"
        >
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
            href={`${GITHUB_REPO_URL}/blob/main/LICENSE`}
            target="_blank"
            rel="noreferrer"
            className="transition-colors hover:text-[#f5f7fa]"
          >
            License GPL-3.0
          </a>
        </nav>
      </div>
    </footer>
  )
}
