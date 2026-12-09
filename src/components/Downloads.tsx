import { useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  Check,
  Copy,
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
  initialPlatform: PlatformId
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
  { id: 'mobile', label: 'Android', icon: Smartphone },
]

export function Downloads({
  release,
  initialPlatform,
  isLoading = false,
}: DownloadsProps) {
  const [selectedPlatform, setSelectedPlatform] =
    useState<PlatformId>(initialPlatform)
  const [copiedCmd, setCopiedCmd] = useState(false)

  const activeTab =
    PLATFORM_TABS.find((tab) => tab.id === selectedPlatform) ?? PLATFORM_TABS[0]
  const activeOptions = release.platforms[activeTab.id] ?? []

  const versionClean = release.version.replace(/^v/, '')
  const linuxQuickCmd = `chmod +x Vela-${versionClean}-linux-x86_64.AppImage && ./Vela-${versionClean}-linux-x86_64.AppImage`

  const handleCopyCmd = () => {
    navigator.clipboard?.writeText(linuxQuickCmd).catch(() => {})
    setCopiedCmd(true)
    window.setTimeout(() => setCopiedCmd(false), 1800)
  }

  const gridClass =
    activeOptions.length === 1
      ? 'mx-auto grid max-w-md grid-cols-1 gap-4'
      : activeOptions.length === 2
        ? 'mx-auto grid max-w-3xl grid-cols-1 gap-4 sm:grid-cols-2'
        : 'grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3'

  return (
    <section
      id="downloads"
      className="border-t border-white/[0.06] px-6 py-24"
    >
      <div className="mx-auto max-w-5xl">
        <div className="flex flex-col items-start justify-between gap-6 sm:flex-row sm:items-end">
          <div>
            <p className="font-mono text-[11px] uppercase tracking-[0.14em] text-[#6d778a]">
              Downloads
            </p>
            <h2 className="mt-2 text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-3xl">
              Get Vela for your devices
            </h2>
            <p className="mt-2 text-[14.5px] text-[#8b95a5]">
              Signed artifacts fetched live from GitHub Releases.
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-[12px]">
            <a
              href={release.releaseUrl}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1.5 rounded-lg border border-white/[0.08] bg-[#14171e] px-3 py-1.5 font-mono text-[#d6dde8] transition-colors hover:border-white/[0.16] hover:text-white"
            >
              <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
              <span>{release.version}</span>
              <span className="text-[#5a6475]">·</span>
              <span className="text-[#8b95a5]">
                {isLoading
                  ? 'Checking…'
                  : release.isFallback
                    ? 'Latest'
                    : 'Live'}
              </span>
              <ExternalLink className="h-3 w-3 text-[#6d778a]" />
            </a>

            {release.checksumUrl && (
              <a
                href={release.checksumUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1.5 rounded-lg border border-white/[0.08] bg-[#14171e] px-3 py-1.5 font-mono text-[#8b95a5] transition-colors hover:border-white/[0.16] hover:text-[#f5f7fa]"
              >
                <FileCheck2 className="h-3.5 w-3.5" />
                SHA256SUMS.txt
              </a>
            )}
          </div>
        </div>

        {/* Raycast-style Segmented Platform Selector */}
        <div className="mt-8 flex items-center justify-between gap-4">
          <div
            role="tablist"
            aria-label="Choose download platform"
            className="inline-flex items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)]"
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
                  className="relative inline-flex cursor-pointer items-center gap-2 rounded-lg px-4 py-1.5 text-[13px] font-medium transition-colors"
                >
                  {isActive && (
                    <motion.span
                      layoutId="downloads-platform-slider"
                      transition={{
                        type: 'spring',
                        stiffness: 450,
                        damping: 34,
                      }}
                      className="absolute inset-0 rounded-lg border border-white/[0.1] bg-[#1e2330] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)]"
                    />
                  )}
                  <span
                    className={`relative z-10 inline-flex items-center gap-1.5 ${
                      isActive
                        ? 'text-[#f5f7fa]'
                        : 'text-[#8b95a5] hover:text-[#d6dde8]'
                    }`}
                  >
                    <Icon className="h-3.5 w-3.5" />
                    {platform.label}
                  </span>
                </button>
              )
            })}
          </div>
        </div>

        <div className="mt-6">
          <AnimatePresence mode="wait">
            <motion.div
              key={activeTab.id}
              role="tabpanel"
              initial={{ opacity: 0, y: 8 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -8 }}
              transition={{ duration: 0.18, ease: 'easeOut' }}
            >
              {activeOptions.length === 0 ? (
                <div className="obsidian-card mx-auto max-w-md rounded-2xl p-6 text-center text-[13.5px] text-[#8b95a5]">
                  No {activeTab.label} assets found for {release.version}.
                </div>
              ) : (
                <div className={gridClass}>
                  {activeOptions.map((option) => (
                    <div
                      key={option.id}
                      className={`obsidian-card flex flex-col justify-between rounded-2xl p-5 transition-colors hover:border-white/[0.15] ${
                        option.recommended
                          ? 'border-white/[0.13] bg-[#171b24]'
                          : ''
                      }`}
                    >
                      <div>
                        <div className="flex items-center justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <span className="rounded-md border border-white/[0.08] bg-[#1a1e28] px-2 py-0.5 font-mono text-[11px] font-medium text-[#d6dde8]">
                              {option.format}
                            </span>
                            {option.recommended && (
                              <span className="rounded-md bg-[#f5f7fa]/10 px-2 py-0.5 text-[10.5px] font-medium text-[#f5f7fa]">
                                Recommended
                              </span>
                            )}
                          </div>
                          <span className="font-mono text-[11px] text-[#6d778a]">
                            {option.arch} · {option.size}
                          </span>
                        </div>

                        <h3 className="mt-4 text-[15px] font-semibold tracking-[-0.015em] text-[#f5f7fa]">
                          {option.title}
                        </h3>
                        <p className="mt-1.5 text-[13px] leading-relaxed text-[#8b95a5]">
                          {option.description}
                        </p>
                        <p className="mt-3 truncate font-mono text-[11px] text-[#5a6475]">
                          {option.fileName}
                        </p>
                      </div>

                      <motion.a
                        href={option.downloadUrl}
                        download={option.fileName}
                        whileHover={{ scale: 1.01 }}
                        whileTap={{ scale: 0.99 }}
                        className={`mt-5 inline-flex w-full cursor-pointer items-center justify-center gap-2 rounded-xl px-4 py-2.5 text-[13px] font-semibold transition-colors ${
                          option.recommended
                            ? 'bg-[#f5f7fa] text-[#0b0d12] shadow-[inset_0_1px_0_rgba(255,255,255,0.9)] hover:bg-white'
                            : 'border border-white/[0.1] bg-[#1e2330] text-[#f5f7fa] hover:border-white/[0.18] hover:bg-[#252b3b]'
                        }`}
                      >
                        <Download className="h-3.5 w-3.5" />
                        Download {option.format}
                      </motion.a>
                    </div>
                  ))}
                </div>
              )}

              {/* Quick CLI bar when Linux tab is selected */}
              {activeTab.id === 'linux' && (
                <div className="obsidian-subsurface mt-5 flex flex-col items-start justify-between gap-3 rounded-xl px-4 py-3 sm:flex-row sm:items-center">
                  <div className="min-w-0 flex-1">
                    <div className="font-mono text-[10.5px] uppercase tracking-[0.08em] text-[#6d778a]">
                      Quick Run (AppImage)
                    </div>
                    <code className="mt-0.5 block truncate font-mono text-[12px] text-[#d6dde8]">
                      {linuxQuickCmd}
                    </code>
                  </div>
                  <button
                    type="button"
                    onClick={handleCopyCmd}
                    className="inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.1] bg-[#14171e] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:text-white"
                  >
                    {copiedCmd ? (
                      <>
                        <Check className="h-3.5 w-3.5 text-[#34d399]" />
                        Copied
                      </>
                    ) : (
                      <>
                        <Copy className="h-3.5 w-3.5 text-[#8b95a5]" />
                        Copy
                      </>
                    )}
                  </button>
                </div>
              )}
            </motion.div>
          </AnimatePresence>
        </div>
      </div>
    </section>
  )
}
