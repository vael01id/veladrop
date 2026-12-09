import { useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  Download,
  ExternalLink,
  FileCheck2,
  Monitor,
  Smartphone,
  Terminal,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import type { ParsedRelease, PlatformId } from '../lib/githubRelease'

interface DownloadsProps {
  release: ParsedRelease
  isLoading?: boolean
}

interface PlatformTab {
  id: PlatformId
  label: string
  icon: LucideIcon
}

const PLATFORM_TABS: PlatformTab[] = [
  { id: 'windows', label: 'Windows', icon: Monitor },
  { id: 'linux', label: 'Linux', icon: Terminal },
  { id: 'mobile', label: 'Mobile', icon: Smartphone },
]

export function Downloads({ release, isLoading = false }: DownloadsProps) {
  const [selectedPlatform, setSelectedPlatform] =
    useState<PlatformId>('windows')

  const activeTab =
    PLATFORM_TABS.find((tab) => tab.id === selectedPlatform) ?? PLATFORM_TABS[0]
  const activeOptions = release.platforms[activeTab.id] ?? []

  const gridClass =
    activeOptions.length === 1
      ? 'mx-auto grid max-w-md grid-cols-1 gap-6'
      : activeOptions.length === 2
        ? 'mx-auto grid max-w-3xl grid-cols-1 gap-6 sm:grid-cols-2'
        : 'grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-3'

  return (
    <section
      id="downloads"
      className="border-t border-white/[0.06] px-6 py-24"
    >
      <div className="mx-auto max-w-5xl">
        <div className="mx-auto max-w-2xl text-center">
          <h2 className="text-2xl font-semibold tracking-[-0.025em] text-white sm:text-3xl">
            Downloads
          </h2>
          <p className="mt-2.5 text-sm text-[#94a3b8] sm:text-base">
            Rilis terbaru diambil otomatis langsung dari GitHub Releases.
          </p>

          <div className="mt-4 flex flex-wrap items-center justify-center gap-2 text-xs">
            <a
              href={release.releaseUrl}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1.5 rounded-full border border-blue-400/25 bg-blue-500/10 px-3 py-1 font-mono text-blue-300 transition-colors hover:border-blue-400/45 hover:text-white"
            >
              <span>{release.version}</span>
              <span className="text-blue-400/60">•</span>
              <span>
                {isLoading
                  ? 'Memeriksa GitHub...'
                  : release.isFallback
                    ? 'Latest Release'
                    : 'GitHub Live'}
              </span>
              <ExternalLink className="h-3 w-3" />
            </a>

            {release.checksumUrl && (
              <a
                href={release.checksumUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.08] bg-white/[0.03] px-3 py-1 font-mono text-[#94a3b8] transition-colors hover:border-white/[0.18] hover:text-white"
              >
                <FileCheck2 className="h-3.5 w-3.5 text-blue-400" />
                SHA256SUMS.txt
              </a>
            )}
          </div>
        </div>

        <div className="mt-8 flex justify-center">
          <div
            role="tablist"
            aria-label="Pilihan platform unduhan"
            className="inline-flex flex-wrap items-center justify-center gap-1 rounded-full border border-white/[0.08] bg-white/[0.03] p-1.5 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)]"
          >
            {PLATFORM_TABS.map((platform) => {
              const Icon = platform.icon
              const isActive = platform.id === activeTab.id
              return (
                <button
                  key={platform.id}
                  type="button"
                  role="tab"
                  aria-selected={isActive}
                  onClick={() => setSelectedPlatform(platform.id)}
                  className="relative inline-flex items-center gap-2 rounded-full px-4 py-2 text-sm font-medium transition-colors cursor-pointer"
                >
                  {isActive && (
                    <motion.span
                      layoutId="downloads-platform-slider"
                      transition={{
                        type: 'spring',
                        stiffness: 420,
                        damping: 32,
                      }}
                      className="absolute inset-0 rounded-full border border-blue-400/30 bg-blue-500/15 shadow-[0_0_20px_rgba(59,130,246,0.2),inset_0_1px_0_rgba(147,197,253,0.2)]"
                    />
                  )}
                  <span
                    className={`relative z-10 inline-flex items-center gap-2 ${
                      isActive
                        ? 'text-white'
                        : 'text-[#94a3b8] hover:text-white'
                    }`}
                  >
                    <Icon
                      className={`h-4 w-4 ${isActive ? 'text-blue-400' : ''}`}
                    />
                    {platform.label}
                  </span>
                </button>
              )
            })}
          </div>
        </div>

        <div className="mt-10">
          <AnimatePresence mode="wait">
            <motion.div
              key={activeTab.id}
              role="tabpanel"
              initial={{ opacity: 0, y: 10 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -10 }}
              transition={{ duration: 0.2, ease: 'easeOut' }}
            >
              {activeOptions.length === 0 ? (
                <div className="mx-auto max-w-md rounded-2xl border border-white/[0.08] bg-white/[0.025] p-6 text-center text-sm text-[#94a3b8]">
                  Belum ada aset untuk platform {activeTab.label} pada rilis{' '}
                  {release.version}.
                </div>
              ) : (
                <div className={gridClass}>
                  {activeOptions.map((option) => (
                    <div
                      key={option.id}
                      className="flex flex-col justify-between rounded-2xl border border-white/[0.08] bg-white/[0.025] p-6 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)] transition-colors hover:border-blue-400/25"
                    >
                      <div>
                        <div className="mb-4 flex items-center justify-between gap-2">
                          <span className="rounded-full border border-white/[0.08] bg-white/[0.05] px-2.5 py-1 font-mono text-xs font-medium text-[#e8edf5]">
                            {option.format}
                          </span>
                          <span className="font-mono text-xs text-[#7d8ba1]">
                            {option.arch} • {option.size}
                          </span>
                        </div>
                        <h4 className="text-base font-semibold text-white">
                          {option.title}
                        </h4>
                        <p className="mt-1.5 text-sm leading-relaxed text-[#94a3b8]">
                          {option.description}
                        </p>
                        <p className="mt-3 truncate font-mono text-[11px] text-[#6d7c94]">
                          {option.fileName}
                        </p>
                      </div>

                      <motion.a
                        href={option.downloadUrl}
                        download={option.fileName}
                        whileHover={{ scale: 1.02 }}
                        whileTap={{ scale: 0.98 }}
                        className="mt-6 inline-flex w-full items-center justify-center gap-2 rounded-full bg-[#e8edf5] px-4 py-2.5 text-sm font-semibold text-[#06080f] shadow-[inset_0_1px_0_rgba(255,255,255,0.85)] transition-colors hover:bg-white cursor-pointer"
                      >
                        <Download className="h-4 w-4" />
                        Download {option.title}
                      </motion.a>
                    </div>
                  ))}
                </div>
              )}
            </motion.div>
          </AnimatePresence>
        </div>
      </div>
    </section>
  )
}
