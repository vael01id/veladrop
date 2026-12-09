import { useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import { Download, Monitor, Smartphone, Terminal } from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'

type PlatformId = 'windows' | 'linux' | 'mobile'

interface DownloadOption {
  title: string
  format: string
  arch: string
  description: string
  size: string
}

interface DownloadPlatform {
  id: PlatformId
  label: string
  icon: LucideIcon
  version: string
  requirement: string
  summary: string
  options: DownloadOption[]
}

const DOWNLOAD_PLATFORMS: DownloadPlatform[] = [
  {
    id: 'windows',
    label: 'Windows',
    icon: Monitor,
    version: 'v1.0.0',
    requirement: 'Windows 10 / 11',
    summary: 'Aplikasi desktop native dengan integrasi sistem Windows.',
    options: [
      {
        title: 'Installer',
        format: '.exe',
        arch: 'x64',
        description:
          'Rekomendasi untuk instalasi standar dengan pembaruan otomatis.',
        size: '~24 MB',
      },
      {
        title: 'Portable',
        format: '.zip',
        arch: 'x64',
        description: 'Jalankan langsung tanpa perlu proses instalasi.',
        size: '~22 MB',
      },
      {
        title: 'ARM64 Installer',
        format: '.exe',
        arch: 'ARM64',
        description: 'Dioptimalkan untuk perangkat Windows berbasis ARM.',
        size: '~23 MB',
      },
    ],
  },
  {
    id: 'linux',
    label: 'Linux',
    icon: Terminal,
    version: 'v1.0.0',
    requirement: 'Distro Linux 64-bit',
    summary: 'Tersedia dalam format AppImage maupun paket distro populer.',
    options: [
      {
        title: 'AppImage',
        format: '.AppImage',
        arch: 'x64',
        description:
          'Universal binary yang dapat dijalankan di hampir semua distro.',
        size: '~25 MB',
      },
      {
        title: 'Debian / Ubuntu',
        format: '.deb',
        arch: 'x64',
        description:
          'Paket instalasi untuk Ubuntu, Debian, Linux Mint, dan turunannya.',
        size: '~21 MB',
      },
      {
        title: 'Fedora / RHEL',
        format: '.rpm',
        arch: 'x64',
        description: 'Paket instalasi untuk Fedora, RHEL, dan openSUSE.',
        size: '~21 MB',
      },
    ],
  },
  {
    id: 'mobile',
    label: 'Mobile',
    icon: Smartphone,
    version: 'v1.0.0',
    requirement: 'Android 10+ & iOS 16+',
    summary: 'Kirim dan terima file langsung dari genggaman Anda.',
    options: [
      {
        title: 'Android APK',
        format: '.apk',
        arch: 'Universal',
        description: 'Unduh langsung dan pasang di perangkat Android Anda.',
        size: '~16 MB',
      },
    ],
  },
]

export function Downloads() {
  const [selectedPlatform, setSelectedPlatform] =
    useState<PlatformId>('windows')

  const activePlatform =
    DOWNLOAD_PLATFORMS.find((platform) => platform.id === selectedPlatform) ??
    DOWNLOAD_PLATFORMS[0]

  const gridClass =
    activePlatform.options.length === 1
      ? 'mx-auto grid max-w-md grid-cols-1 gap-6'
      : activePlatform.options.length === 2
        ? 'grid grid-cols-1 gap-6 sm:grid-cols-2'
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
            Pilih platform terlebih dahulu untuk melihat paket unduhan yang
            tersedia.
          </p>
        </div>

        <div className="mt-8 flex justify-center">
          <div
            role="tablist"
            aria-label="Pilihan platform unduhan"
            className="inline-flex flex-wrap items-center justify-center gap-1 rounded-full border border-white/[0.08] bg-white/[0.03] p-1.5 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)]"
          >
            {DOWNLOAD_PLATFORMS.map((platform) => {
              const Icon = platform.icon
              const isActive = platform.id === activePlatform.id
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
              key={activePlatform.id}
              role="tabpanel"
              initial={{ opacity: 0, y: 10 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -10 }}
              transition={{ duration: 0.2, ease: 'easeOut' }}
            >
              <div className={gridClass}>
                {activePlatform.options.map((option) => (
                  <div
                    key={option.title}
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
                    </div>

                    <motion.button
                      type="button"
                      whileHover={{ scale: 1.02 }}
                      whileTap={{ scale: 0.98 }}
                      className="mt-6 inline-flex w-full items-center justify-center gap-2 rounded-full bg-[#e8edf5] px-4 py-2.5 text-sm font-semibold text-[#06080f] shadow-[inset_0_1px_0_rgba(255,255,255,0.85)] transition-colors hover:bg-white cursor-pointer"
                    >
                      <Download className="h-4 w-4" />
                      Download {option.title}
                    </motion.button>
                  </div>
                ))}
              </div>
            </motion.div>
          </AnimatePresence>
        </div>
      </div>
    </section>
  )
}
