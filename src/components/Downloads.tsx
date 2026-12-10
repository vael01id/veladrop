import { useEffect, useId, useRef, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  ArrowUpRight,
  Check,
  Copy,
  Download,
  FileCheck2,
  Monitor,
  Smartphone,
  Terminal,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import {
  detectVisitorLinuxArch,
  formatReleaseVersion,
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

type LinuxInstallMode = 'repo' | 'direct'
type LinuxDistroId = 'debian' | 'fedora' | 'arch'

const LINUX_MODE_OPTIONS: { id: LinuxInstallMode; label: string }[] = [
  { id: 'repo', label: 'Package Manager' },
  { id: 'direct', label: 'Direct Files' },
]

const LINUX_REPO_OPTIONS: {
  id: LinuxDistroId
  label: string
  mobileLabel: string
  subtitle: string
  command: string
  scriptUrl: string
}[] = [
  {
    id: 'debian',
    label: 'Debian / Ubuntu',
    mobileLabel: 'Debian',
    subtitle:
      'GPG-verified APT repository with automatic updates via apt upgrade.',
    command:
      'curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/apt.sh | bash',
    scriptUrl: `${GITHUB_REPO_URL}/blob/main/packaging/linux/apt.sh`,
  },
  {
    id: 'fedora',
    label: 'Fedora / RHEL',
    mobileLabel: 'Fedora',
    subtitle:
      'GPG-verified DNF repository with automatic updates via dnf upgrade.',
    command:
      'curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/rpm.sh | bash',
    scriptUrl: `${GITHUB_REPO_URL}/blob/main/packaging/linux/rpm.sh`,
  },
  {
    id: 'arch',
    label: 'Arch Linux',
    mobileLabel: 'Arch',
    subtitle:
      'GPG-verified Pacman repository with automatic updates via pacman -Syu.',
    command:
      'curl -fsSL https://raw.githubusercontent.com/vael01id/veladrop/main/packaging/linux/arch.sh | bash',
    scriptUrl: `${GITHUB_REPO_URL}/blob/main/packaging/linux/arch.sh`,
  },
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
  const [linuxMode, setLinuxMode] = useState<LinuxInstallMode>('repo')
  const [selectedLinuxDistro, setSelectedLinuxDistro] =
    useState<LinuxDistroId>('debian')
  const [selectedLinuxArch, setSelectedLinuxArch] = useState<LinuxArch>(() =>
    detectVisitorLinuxArch(),
  )
  const [copiedTarget, setCopiedTarget] = useState<'repo' | 'appimage' | null>(
    null,
  )
  const copyTimerRef = useRef<number | null>(null)
  const horizonUid = useId().replace(/:/g, '')

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current)
      }
    }
  }, [])

  const activeTab =
    PLATFORM_TABS.find((tab) => tab.id === selectedPlatform) ?? PLATFORM_TABS[0]
  const activeOptions = release.platforms[activeTab.id] ?? []

  const displayVersion = formatReleaseVersion(release.version)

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

  const secondaryLinuxOptions =
    activeTab.id === 'linux' && primaryOption
      ? linuxFilteredOptions.filter((option) => option.id !== primaryOption.id)
      : []

  const primaryCtaLabel =
    activeTab.id === 'windows'
      ? 'Download Installer'
      : activeTab.id === 'mobile'
        ? 'Download APK'
        : 'Download AppImage'

  const versionClean = release.version.replace(/^v/, '')
  const fallbackAppImageName = `Vela-${versionClean}-linux-${
    selectedLinuxArch === 'arm64' ? 'aarch64' : 'x86_64'
  }.AppImage`
  const activeAppImageName =
    activeTab.id === 'linux' && primaryOption?.format === 'AppImage'
      ? primaryOption.fileName
      : fallbackAppImageName
  const linuxQuickRunCmd = `chmod +x ${activeAppImageName} && ./${activeAppImageName}`

  const activeLinuxRepo =
    LINUX_REPO_OPTIONS.find((item) => item.id === selectedLinuxDistro) ??
    LINUX_REPO_OPTIONS[0]

  const clearCopied = () => {
    if (copyTimerRef.current !== null) {
      window.clearTimeout(copyTimerRef.current)
      copyTimerRef.current = null
    }
    setCopiedTarget(null)
  }

  const handleCopyCommand = (target: 'repo' | 'appimage', command: string) => {
    navigator.clipboard?.writeText(command).catch(() => {})
    setCopiedTarget(target)
    if (copyTimerRef.current !== null) {
      window.clearTimeout(copyTimerRef.current)
    }
    copyTimerRef.current = window.setTimeout(() => {
      setCopiedTarget(null)
      copyTimerRef.current = null
    }, 1800)
  }

  return (
    <section
      id="downloads"
      className="relative scroll-mt-28 overflow-hidden border-t border-white/[0.07] bg-[#0b0d12] px-4 pt-16 pb-24 sm:px-6 sm:pt-22 sm:pb-28 lg:pt-28 lg:pb-32"
    >
      {/* Celestial Portal Horizon Finale: inverted bottom twilight arch glow */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 bottom-0 h-[340px] sm:h-[380px]"
      >
        {/* Cool steel-slate astronomical twilight mist */}
        <div
          className="absolute inset-0"
          style={{
            background:
              'radial-gradient(ellipse 78% 68% at 50% 102%, rgba(94, 113, 143, 0.24) 0%, rgba(38, 51, 74, 0.14) 44%, transparent 78%)',
          }}
        />
        {/* Warm champagne-pearl apex highlight at bottom center */}
        <div
          className="absolute inset-0"
          style={{
            background:
              'radial-gradient(ellipse 36% 32% at 50% 100%, rgba(243, 234, 220, 0.18) 0%, rgba(232, 223, 210, 0.06) 52%, transparent 100%)',
          }}
        />
        {/* Razor-crisp inverted lunar horizon rim curve */}
        <svg
          viewBox="0 0 1440 160"
          preserveAspectRatio="none"
          className="absolute inset-x-0 bottom-0 h-[120px] w-full sm:h-[150px]"
        >
          <defs>
            <linearGradient
              id={`${horizonUid}-rim`}
              x1="0%"
              y1="0%"
              x2="100%"
              y2="0%"
            >
              <stop offset="0%" stopColor="#a9b9d0" stopOpacity="0" />
              <stop offset="22%" stopColor="#a9b9d0" stopOpacity="0.34" />
              <stop offset="50%" stopColor="#fffaf2" stopOpacity="0.88" />
              <stop offset="78%" stopColor="#a9b9d0" stopOpacity="0.34" />
              <stop offset="100%" stopColor="#a9b9d0" stopOpacity="0" />
            </linearGradient>
            <linearGradient
              id={`${horizonUid}-soft`}
              x1="0%"
              y1="0%"
              x2="100%"
              y2="0%"
            >
              <stop offset="0%" stopColor="#5e718f" stopOpacity="0" />
              <stop offset="28%" stopColor="#a9b9d0" stopOpacity="0.18" />
              <stop offset="50%" stopColor="#f3eadc" stopOpacity="0.36" />
              <stop offset="72%" stopColor="#a9b9d0" stopOpacity="0.18" />
              <stop offset="100%" stopColor="#5e718f" stopOpacity="0" />
            </linearGradient>
          </defs>
          <path
            d="M0,154 Q720,48 1440,154"
            fill="none"
            stroke={`url(#${horizonUid}-soft)`}
            strokeWidth="7"
          />
          <path
            d="M0,154 Q720,48 1440,154"
            fill="none"
            stroke={`url(#${horizonUid}-rim)`}
            strokeWidth="1.5"
          />
        </svg>
      </div>

      <div className="relative z-10 mx-auto max-w-5xl">
        {/* Compact section header with quiet monochrome version link shown once */}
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
            className="inline-flex shrink-0 items-center gap-2 rounded-full border border-white/[0.08] bg-[#14171e]/85 px-3 py-1.5 text-[12.5px] text-[#8b95a5] backdrop-blur-md transition-colors hover:border-white/[0.15] hover:text-[#f5f7fa]"
          >
            <span
              className={`h-1.5 w-1.5 rounded-full bg-[#f5f7fa] ${
                isLoading ? 'animate-pulse' : ''
              }`}
            />
            <span className="font-mono text-[#d6dde8]">{displayVersion}</span>
            {isLoading && <span className="text-[#6d778a]">Checking...</span>}
            <ArrowUpRight className="h-3.5 w-3.5 text-[#6d778a]" />
          </a>
        </div>

        {/* Platform tabs + Linux install mode sub-tabs */}
        <div className="mt-7 flex flex-col gap-2.5 sm:mt-8 sm:flex-row sm:items-center sm:justify-between sm:gap-3">
          <div
            role="tablist"
            aria-label="Choose download platform"
            className="grid w-full grid-cols-3 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e]/90 p-1 backdrop-blur-md sm:inline-flex sm:w-auto"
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
                  onClick={() => {
                    clearCopied()
                    setSelectedPlatform(platform.id)
                  }}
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
            <div
              role="tablist"
              aria-label="Linux install method"
              className="grid w-full grid-cols-2 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e]/90 p-1 backdrop-blur-md sm:inline-flex sm:w-auto"
            >
              {LINUX_MODE_OPTIONS.map((modeOption) => {
                const isActive = linuxMode === modeOption.id
                return (
                  <button
                    key={modeOption.id}
                    type="button"
                    role="tab"
                    aria-selected={isActive}
                    onClick={() => {
                      clearCopied()
                      setLinuxMode(modeOption.id)
                    }}
                    className="relative cursor-pointer rounded-lg px-3 py-1.5 text-[12.5px] font-medium whitespace-nowrap transition-colors sm:px-3.5"
                  >
                    {isActive && (
                      <motion.span
                        layoutId="downloads-linux-mode-slider"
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
                      {modeOption.label}
                    </span>
                  </button>
                )
              })}
            </div>
          )}
        </div>

        {/* Compact 2-zone platform content */}
        <div className="mt-5">
          <AnimatePresence mode="wait">
            <motion.div
              key={
                activeTab.id === 'linux'
                  ? linuxMode === 'repo'
                    ? 'linux-repo'
                    : `linux-direct-${selectedLinuxArch}`
                  : activeTab.id
              }
              role="tabpanel"
              initial={{ opacity: 0, y: 6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -6 }}
              transition={{ duration: 0.16, ease: 'easeOut' }}
            >
              {activeTab.id === 'linux' && linuxMode === 'repo' ? (
                <div className="space-y-3">
                  {/* Zone 1: Package Manager Install Card */}
                  <div className="rounded-2xl border border-white/[0.10] bg-[#14171e]/92 p-5 shadow-[inset_0_1px_0_rgba(255,255,255,0.08),0_20px_52px_-20px_rgba(0,0,0,0.8)] backdrop-blur-md sm:p-6">
                    <div className="flex flex-col gap-3.5 sm:flex-row sm:items-start sm:justify-between sm:gap-4">
                      <div className="min-w-0">
                        <h3 className="text-[16.5px] font-semibold tracking-[-0.02em] text-[#f5f7fa] sm:text-[17px]">
                          Install via Package Manager
                        </h3>
                        <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5] sm:text-[14px]">
                          {activeLinuxRepo.subtitle}
                        </p>
                      </div>

                      <div
                        role="group"
                        aria-label="Linux distribution"
                        className="grid w-full shrink-0 grid-cols-3 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#0b0d12]/75 p-1 sm:inline-flex sm:w-auto"
                      >
                        {LINUX_REPO_OPTIONS.map((distro) => {
                          const isActive = selectedLinuxDistro === distro.id
                          return (
                            <button
                              key={distro.id}
                              type="button"
                              aria-pressed={isActive}
                              onClick={() => {
                                clearCopied()
                                setSelectedLinuxDistro(distro.id)
                              }}
                              className="relative cursor-pointer rounded-lg px-2.5 py-1.5 text-[12px] font-medium whitespace-nowrap transition-colors sm:px-3"
                            >
                              {isActive && (
                                <motion.span
                                  layoutId="downloads-linux-distro-slider"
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
                                <span className="sm:hidden">
                                  {distro.mobileLabel}
                                </span>
                                <span className="hidden sm:inline">
                                  {distro.label}
                                </span>
                              </span>
                            </button>
                          )
                        })}
                      </div>
                    </div>

                    <div className="mt-5 flex flex-col gap-3 sm:flex-row sm:items-center">
                      <div className="min-w-0 flex-1 overflow-x-auto rounded-xl border border-white/[0.08] bg-[#0b0d12]/85 px-3.5 py-2.5">
                        <div className="flex items-center gap-2 font-mono text-[12px] whitespace-nowrap sm:text-[12.5px]">
                          <span
                            aria-hidden="true"
                            className="select-none text-[#5a6475]"
                          >
                            $
                          </span>
                          <code className="select-all text-[#e6ecf5]">
                            {activeLinuxRepo.command}
                          </code>
                        </div>
                      </div>

                      <motion.button
                        type="button"
                        onClick={() =>
                          handleCopyCommand('repo', activeLinuxRepo.command)
                        }
                        whileHover={{ scale: 1.01 }}
                        whileTap={{ scale: 0.99 }}
                        className="inline-flex w-full shrink-0 cursor-pointer items-center justify-center gap-2 rounded-full bg-[#f5f7fa] px-5 py-2.5 text-[13.5px] font-semibold text-[#0b0d12] shadow-[inset_0_1px_0_rgba(255,255,255,0.95),0_8px_24px_rgba(0,0,0,0.45)] transition-colors hover:bg-white sm:w-auto"
                      >
                        {copiedTarget === 'repo' ? (
                          <>
                            <Check className="h-4 w-4 shrink-0" />
                            Copied
                          </>
                        ) : (
                          <>
                            <Copy className="h-4 w-4 shrink-0" />
                            Copy command
                          </>
                        )}
                      </motion.button>
                    </div>

                    <div className="mt-3.5 flex flex-wrap items-center justify-between gap-x-4 gap-y-1.5 text-[12px] text-[#6d778a]">
                      <span>
                        Auto-detects x64 &amp; ARM64 · Verified with GPG signing
                        key
                      </span>
                      <a
                        href={activeLinuxRepo.scriptUrl}
                        target="_blank"
                        rel="noreferrer"
                        className="inline-flex items-center gap-1 text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
                      >
                        Inspect script
                        <ArrowUpRight className="h-3.5 w-3.5 text-[#6d778a]" />
                      </a>
                    </div>
                  </div>

                  {/* Zone 2: Compact switch to Direct Files */}
                  <div className="flex flex-col items-start justify-between gap-2 rounded-xl border border-[#232836] bg-[#1a1e28]/90 px-4 py-3 text-[12.5px] text-[#8b95a5] backdrop-blur-md sm:flex-row sm:items-center sm:text-[13px]">
                    <span>
                      Using another distribution or prefer a standalone package?
                    </span>
                    <button
                      type="button"
                      onClick={() => {
                        clearCopied()
                        setLinuxMode('direct')
                      }}
                      className="inline-flex shrink-0 cursor-pointer items-center gap-1 font-medium text-[#d6dde8] transition-colors hover:text-[#f5f7fa]"
                    >
                      Browse AppImage &amp; direct files
                    </button>
                  </div>
                </div>
              ) : !primaryOption ? (
                <div className="rounded-2xl border border-white/[0.09] bg-[#14171e]/92 p-6 text-center text-[13.5px] text-[#8b95a5] backdrop-blur-md">
                  No {activeTab.label} downloads available for this release.
                </div>
              ) : (
                <div className="space-y-3">
                  {activeTab.id === 'linux' && (
                    <div className="flex items-center justify-between gap-3">
                      <span className="text-[12.5px] text-[#8b95a5]">
                        Architecture
                      </span>
                      <div
                        role="group"
                        aria-label="Linux architecture"
                        className="inline-flex shrink-0 items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e]/90 p-1 backdrop-blur-md"
                      >
                        {LINUX_ARCH_OPTIONS.map((archOption) => {
                          const isActive = selectedLinuxArch === archOption.id
                          return (
                            <button
                              key={archOption.id}
                              type="button"
                              aria-pressed={isActive}
                              onClick={() => {
                                clearCopied()
                                setSelectedLinuxArch(archOption.id)
                              }}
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

                  {/* Zone 1: Primary Recommended Card */}
                  <div className="flex flex-col items-start justify-between gap-4 rounded-2xl border border-white/[0.10] bg-[#14171e]/92 p-5 shadow-[inset_0_1px_0_rgba(255,255,255,0.08),0_20px_52px_-20px_rgba(0,0,0,0.8)] backdrop-blur-md sm:flex-row sm:items-center sm:gap-6 sm:p-6">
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
                      className="inline-flex w-full shrink-0 cursor-pointer items-center justify-center gap-2 rounded-full bg-[#f5f7fa] px-5 py-2.5 text-[13.5px] font-semibold text-[#0b0d12] shadow-[inset_0_1px_0_rgba(255,255,255,0.95),0_8px_24px_rgba(0,0,0,0.45)] transition-colors hover:bg-white sm:w-auto"
                    >
                      <Download className="h-4 w-4 shrink-0" />
                      {primaryCtaLabel}
                    </motion.a>
                  </div>

                  {/* Zone 2: Windows secondary compact rows */}
                  {activeTab.id === 'windows' &&
                    secondaryWindowsOptions.length > 0 && (
                      <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28]/90 divide-y divide-[#232836] backdrop-blur-md">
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
                    <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28]/90 divide-y divide-[#232836] backdrop-blur-md">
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

                  {/* Zone 2: Linux compact package rows + copyable AppImage CLI bar */}
                  {activeTab.id === 'linux' && (
                    <>
                      {secondaryLinuxOptions.length > 0 && (
                        <div className="overflow-hidden rounded-xl border border-[#232836] bg-[#1a1e28]/90 divide-y divide-[#232836] backdrop-blur-md">
                          {secondaryLinuxOptions.map((option) => (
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

                      {/* Copyable AppImage CLI bar */}
                        <div className="flex items-center justify-between gap-3 rounded-xl border border-[#232836] bg-[#14171e]/90 px-4 py-2.5 backdrop-blur-md">
                          <div className="min-w-0 flex-1">
                            <span className="block font-mono text-[10.5px] text-[#6d778a]">
                              Quick run
                            </span>
                            <code className="mt-0.5 block truncate font-mono text-[11.5px] text-[#d6dde8] sm:text-[12px]">
                              {linuxQuickRunCmd}
                            </code>
                          </div>
                          <button
                            type="button"
                            onClick={() =>
                              handleCopyCommand('appimage', linuxQuickRunCmd)
                            }
                            className={`inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg border px-3 py-1.5 text-[12px] font-medium transition-colors ${
                              copiedTarget === 'appimage'
                                ? 'border-white/[0.14] bg-[#232936] text-[#f5f7fa]'
                                : 'border-white/[0.09] bg-[#1a1e28] text-[#d6dde8] hover:border-white/[0.16] hover:bg-[#1e2330] hover:text-[#f5f7fa]'
                            }`}
                          >
                            {copiedTarget === 'appimage' ? (
                              <>
                                <Check className="h-3.5 w-3.5 shrink-0 text-[#f5f7fa]" />
                                <span>Copied</span>
                              </>
                            ) : (
                              <>
                                <Copy className="h-3.5 w-3.5 shrink-0 text-[#8b95a5]" />
                                <span>Copy</span>
                              </>
                            )}
                          </button>
                        </div>
                    </>
                  )}
                </div>
              )}
            </motion.div>
          </AnimatePresence>
        </div>

        {/* Quiet bottom utility row: SHA256SUMS.txt + All releases on GitHub */}
        <div className="mt-5 flex flex-wrap items-center justify-between gap-x-4 gap-y-2 border-t border-white/[0.08] pt-4 text-[12.5px] text-[#8b95a5]">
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
