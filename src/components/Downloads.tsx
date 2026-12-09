import { useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  ArrowUpRight,
  Download,
  FileCheck2,
  Monitor,
  Smartphone,
  Terminal,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import {
  detectVisitorLinuxArch,
  GITHUB_REPO_URL,
  type DownloadOption,
  type LinuxArch,
  type ParsedRelease,
  type PlatformId,
} from '../lib/githubRelease'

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

const LINUX_ARCH_OPTIONS: { id: LinuxArch; label: string }[] = [
  { id: 'x64', label: 'x64' },
  { id: 'arm64', label: 'ARM64' },
]

function getLinuxArchForOption(option: DownloadOption): LinuxArch {
  if (option.linuxArch) return option.linuxArch
  return option.arch.toLowerCase() === 'arm64' ? 'arm64' : 'x64'
}

export function Downloads({
  release,
  initialPlatform,
  isLoading = false,
}: DownloadsProps) {
  const [selectedPlatform, setSelectedPlatform] =
    useState<PlatformId>(initialPlatform)
  const [selectedLinuxArch, setSelectedLinuxArch] = useState<LinuxArch>(() =>
    detectVisitorLinuxArch(),
  )

  const activeTab =
    PLATFORM_TABS.find((tab) => tab.id === selectedPlatform) ?? PLATFORM_TABS[0]
  const activeOptions = release.platforms[activeTab.id] ?? []

  const displayVersion = release.version.startsWith('v')
    ? release.version
    : `v${release.version}`

  const linuxFilteredOptions =
    activeTab.id === 'linux'
      ? activeOptions.filter(
          (option) => getLinuxArchForOption(option) === selectedLinuxArch,
        )
      : []

  const primaryOption: DownloadOption | undefined =
    activeTab.id === 'linux'
      ? (linuxFilteredOptions.find((option) => option.format === 'AppImage') ??
        linuxFilteredOptions[0])
      : (activeOptions.find((option) => option.recommended) ?? activeOptions[0])

  const secondaryWindowsOptions =
    activeTab.id === 'windows' && primaryOption
      ? activeOptions.filter((option) => option.id !== primaryOption.id)
      : []

  const secondaryAndroidOptions =
    activeTab.id === 'mobile' && primaryOption
      ? activeOptions.filter((option) => option.id !== primaryOption.id)
      : []

  const primaryCtaLabel =
    activeTab.id === 'windows'
      ? 'Download Installer'
      : activeTab.id === 'mobile'
        ? 'Download APK'
        : 'Download AppImage'

  return (
    <section
      id="downloads"
      className="scroll-mt-28 border-t border-white/[0.08] px-4 py-16 sm:px-6 sm:py-20 lg:py-24"
    >
      <div className="mx-auto max-w-5xl">
        {/* Compact section header with quiet version link shown once */}
        <div className="flex flex-col items-start justify-between gap-3.5 sm:flex-row sm:items-end sm:gap-4">
          <div>
            <h2 className="text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-3xl">
              Download Vela
            </h2>
            <p className="mt-2 text-[14px] text-[#8b95a5] sm:text-[14.5px]">
              Direct packages from GitHub Releases for every desk and pocket.
            </p>
          </div>

          <a
            href={release.releaseUrl}
            target="_blank"
            rel="noreferrer"
            className="inline-flex shrink-0 items-center gap-2 text-[13px] text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
          >
            <span
              className={`h-1.5 w-1.5 rounded-full bg-[#34d399] ${
                isLoading ? 'animate-pulse' : ''
              }`}
            />
            <span className="font-mono text-[#d6dde8]">{displayVersion}</span>
            {isLoading && <span className="text-[#6d778a]">Checking...</span>}
            <ArrowUpRight className="h-3.5 w-3.5 text-[#6d778a]" />
          </a>
        </div>

        {/* Platform tabs + Linux architecture toggle */}
        <div className="mt-7 flex flex-col gap-2.5 sm:mt-8 sm:flex-row sm:items-center sm:justify-between sm:gap-3">
          <div
            role="tablist"
            aria-label="Choose download platform"
            className="grid w-full grid-cols-3 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1 sm:inline-flex sm:w-auto"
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
                  className="relative inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[12.5px] font-medium whitespace-nowrap transition-colors sm:px-4 sm:text-[13px]"
                >
                  {isActive && (
                    <motion.span
                      layoutId="downloads-platform-slider"
                      transition={{
                        type: 'spring',
                        stiffness: 450,
                        damping: 34,
                      }}
                      className="absolute inset-0 rounded-lg border border-white/[0.1] bg-[#1e2330]"
                    />
                  )}
                  <span
                    className={`relative z-10 inline-flex items-center gap-1.5 ${
                      isActive
                        ? 'text-[#f5f7fa]'
                        : 'text-[#8b95a5] hover:text-[#d6dde8]'
                    }`}
                  >
                    <Icon className="h-3.5 w-3.5 shrink-0" />
                    {platform.label}
                  </span>
                </button>
              )
            })}
          </div>

          {activeTab.id === 'linux' && (
            <div className="flex items-center justify-between gap-3 sm:justify-end">
              <span className="text-[12px] text-[#6d778a] sm:hidden">
                Architecture
              </span>
              <div
                role="group"
                aria-label="Linux architecture"
                className="inline-flex shrink-0 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1"
              >
                {LINUX_ARCH_OPTIONS.map((archOption) => {
                  const isActive = selectedLinuxArch === archOption.id
                  return (
                    <button
                      key={archOption.id}
                      type="button"
                      aria-pressed={isActive}
                      onClick={() => setSelectedLinuxArch(archOption.id)}
                      className="relative cursor-pointer rounded-lg px-3 py-1.5 font-mono text-[12px] font-medium whitespace-nowrap transition-colors"
                    >
                      {isActive && (
                        <motion.span
                          layoutId="downloads-arch-slider"
                          transition={{
                            type: 'spring',
                            stiffness: 450,
                            damping: 34,
                          }}
                          className="absolute inset-0 rounded-lg border border-white/[0.1] bg-[#1e2330]"
                        />
                      )}
                      <span
                        className={`relative z-10 ${
                          isActive
                            ? 'text-[#f5f7fa]'
                            : 'text-[#8b95a5] hover:text-[#d6dde8]'
                        }`}
                      >
                        {archOption.label}
                      </span>
                    </button>
                  )
                })}
              </div>
            </div>
          )}
        </div>

        {/* Compact 2-zone platform content */}
        <div className="mt-5">
          <AnimatePresence mode="wait">
            <motion.div
              key={
                activeTab.id === 'linux'
                  ? `linux-${selectedLinuxArch}`
                  : activeTab.id
              }
              role="tabpanel"
              initial={{ opacity: 0, y: 6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -6 }}
              transition={{ duration: 0.16, ease: 'easeOut' }}
            >
              {!primaryOption ? (
                <div className="rounded-2xl border border-white/[0.09] bg-[#14171e] p-6 text-center text-[13.5px] text-[#8b95a5]">
                  No {activeTab.label} downloads available for this release.
                </div>
              ) : (
                <div className="space-y-3">
                  {/* Zone 1: Primary Recommended Card */}
                  <div className="flex flex-col items-start justify-between gap-4 rounded-2xl border border-white/[0.09] bg-[#14171e] p-5 sm:flex-row sm:items-center sm:gap-6 sm:p-6">
                    <div className="w-full min-w-0 sm:flex-1">
                      <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
                        <h3 className="text-[16.5px] font-semibold tracking-[-0.02em] text-[#f5f7fa] sm:text-[17px]">
                          {primaryOption.title}
                        </h3>
                        {activeTab.id === 'linux' && (
                          <span className="font-mono text-[12px] text-[#8b95a5]">
                            {primaryOption.arch}
                          </span>
                        )}
                      </div>
                      <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5] sm:text-[14px]">
                        {primaryOption.description}
                      </p>
                      <p className="mt-2.5 truncate font-mono text-[11.5px] text-[#5a6475]">
                        {primaryOption.fileName} · {primaryOption.size}
                      </p>
                    </div>

                    <motion.a
                      href={primaryOption.downloadUrl}
                      download={primaryOption.fileName}
                      whileHover={{ scale: 1.01 }}
                      whileTap={{ scale: 0.99 }}
                      className="inline-flex w-full shrink-0 cursor-pointer items-center justify-center gap-2 rounded-xl bg-[#f5f7fa] px-5 py-2.5 text-[13.5px] font-semibold text-[#0b0d12] transition-colors hover:bg-white sm:w-auto"
                    >
                      <Download className="h-4 w-4 shrink-0" />
                      {primaryCtaLabel}
                    </motion.a>
                  </div>

                  {/* Zone 2: Windows secondary compact rows */}
                  {activeTab.id === 'windows' &&
                    secondaryWindowsOptions.length > 0 && (
                      <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28] divide-y divide-[#232836]">
                        {secondaryWindowsOptions.map((option) => (
                          <a
                            key={option.id}
                            href={option.downloadUrl}
                            download={option.fileName}
                            className="group flex items-center justify-between gap-3 px-4 py-3 transition-colors hover:bg-[#1e2330] sm:gap-4"
                          >
                            <div className="flex min-w-0 flex-col gap-0.5 sm:flex-row sm:items-baseline sm:gap-3">
                              <span className="shrink-0 text-[13.5px] font-medium text-[#f5f7fa]">
                                {option.title}
                              </span>
                              <span className="text-[12.5px] leading-snug text-[#8b95a5] sm:truncate sm:text-[13px]">
                                {option.description}
                              </span>
                            </div>

                            <div className="flex shrink-0 items-center gap-3 sm:gap-5">
                              <span className="font-mono text-[11.5px] tabular-nums text-[#6d778a] sm:text-[12px]">
                                {option.size}
                              </span>
                              <span className="inline-flex items-center gap-1.5 text-[12.5px] font-medium text-[#d6dde8] transition-colors group-hover:text-[#f5f7fa] sm:text-[13px]">
                                <Download className="h-3.5 w-3.5 shrink-0 text-[#8b95a5] transition-colors group-hover:text-[#f5f7fa]" />
                                Download
                              </span>
                            </div>
                          </a>
                        ))}
                      </div>
                    )}

                  {/* Zone 2: Android quiet install note (and extra APKs if present) */}
                  {activeTab.id === 'mobile' && (
                    <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28] divide-y divide-[#232836]">
                      {secondaryAndroidOptions.map((option) => (
                        <a
                          key={option.id}
                          href={option.downloadUrl}
                          download={option.fileName}
                          className="group flex items-center justify-between gap-3 px-4 py-3 transition-colors hover:bg-[#1e2330] sm:gap-4"
                        >
                          <span className="min-w-0 truncate text-[13.5px] font-medium text-[#f5f7fa]">
                            {option.fileName}
                          </span>
                          <div className="flex shrink-0 items-center gap-3 sm:gap-5">
                            <span className="font-mono text-[11.5px] tabular-nums text-[#6d778a] sm:text-[12px]">
                              {option.size}
                            </span>
                            <span className="inline-flex items-center gap-1.5 text-[12.5px] font-medium text-[#d6dde8] group-hover:text-[#f5f7fa] sm:text-[13px]">
                              <Download className="h-3.5 w-3.5 shrink-0 text-[#8b95a5] group-hover:text-[#f5f7fa]" />
                              Download
                            </span>
                          </div>
                        </a>
                      ))}
                      <div className="px-4 py-3 text-[12.5px] leading-relaxed text-[#8b95a5] sm:text-[13px]">
                        Open the downloaded file on your phone to install
                        directly, with no store or account required.
                      </div>
                    </div>
                  )}

                  {/* Zone 2: Linux compact package rows (stacked label/hint on < sm, aligned 1-line on sm+) */}
                  {activeTab.id === 'linux' &&
                    linuxFilteredOptions.length > 0 && (
                      <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28] divide-y divide-[#232836]">
                        {linuxFilteredOptions.map((option) => (
                          <a
                            key={option.id}
                            href={option.downloadUrl}
                            download={option.fileName}
                            className="group flex items-center justify-between gap-3 px-4 py-3 transition-colors hover:bg-[#1e2330] sm:gap-4"
                          >
                            <div className="flex min-w-0 flex-col gap-0.5 sm:flex-row sm:items-baseline sm:gap-5">
                              <span className="font-mono text-[12.5px] font-medium text-[#f5f7fa] sm:w-28 sm:shrink-0">
                                {option.format}
                              </span>
                              <span className="truncate text-[12.5px] text-[#8b95a5] sm:text-[13px]">
                                {option.distroHint ?? option.title}
                              </span>
                            </div>

                            <div className="flex shrink-0 items-center gap-3 sm:gap-6">
                              <span className="font-mono text-[11.5px] tabular-nums text-[#6d778a] sm:text-[12px]">
                                {option.size}
                              </span>
                              <span className="inline-flex items-center gap-1.5 text-[12.5px] font-medium text-[#d6dde8] transition-colors group-hover:text-[#f5f7fa] sm:text-[13px]">
                                <Download className="h-3.5 w-3.5 shrink-0 text-[#8b95a5] transition-colors group-hover:text-[#f5f7fa]" />
                                <span>Download</span>
                              </span>
                            </div>
                          </a>
                        ))}
                      </div>
                    )}
                </div>
              )}
            </motion.div>
          </AnimatePresence>
        </div>

        {/* Quiet bottom utility row: SHA256SUMS.txt + All releases on GitHub */}
        <div className="mt-5 flex flex-wrap items-center justify-between gap-x-4 gap-y-2 border-t border-white/[0.06] pt-4 text-[12.5px] text-[#8b95a5]">
          <div>
            {release.checksumUrl ? (
              <a
                href={release.checksumUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1.5 font-mono text-[12px] text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
              >
                <FileCheck2 className="h-3.5 w-3.5 shrink-0 text-[#6d778a]" />
                SHA256SUMS.txt
              </a>
            ) : (
              <span className="text-[#5a6475]">
                Verified builds from GitHub Releases
              </span>
            )}
          </div>

          <a
            href={`${GITHUB_REPO_URL}/releases`}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1 text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
          >
            All releases on GitHub
            <ArrowUpRight className="h-3.5 w-3.5 shrink-0 text-[#6d778a]" />
          </a>
        </div>
      </div>
    </section>
  )
}
