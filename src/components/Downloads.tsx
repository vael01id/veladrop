import { useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import { Download, Laptop, Monitor, Smartphone, Terminal } from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'

type PlatformId = 'windows' | 'macos' | 'linux' | 'mobile'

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
    id: 'macos',
    label: 'macOS',
    icon: Laptop,
    version: 'v1.0.0',
    requirement: 'macOS 13 Ventura atau lebih baru',
    summary: 'Paket disk image siap pakai untuk Mac Apple Silicon dan Intel.',
    options: [
      {
        title: 'Apple Silicon',
        format: '.dmg',
        arch: 'M1 – M4',
        description: 'Performa native untuk Mac dengan chip Apple Silicon.',
        size: '~26 MB',
      },
      {
        title: 'Intel Mac',
        format: '.dmg',
        arch: 'x64',
        description: 'Untuk perangkat Mac berbasis prosesor Intel.',
        size: '~27 MB',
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
      {
        title: 'iOS App',
        format: 'App Store',
        arch: 'iPhone & iPad',
        description:
          'Tersedia untuk iPhone dan iPad dengan sinkronisasi cepat.',
        size: '~18 MB',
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
  const ActiveIcon = activePlatform.icon

  return (
    <section id="downloads" className="border-t border-zinc-900 px-6 py-20">
      <div className="mx-auto max-w-5xl">
        <div className="mx-auto max-w-2xl text-center">
          <h2 className="text-2xl font-semibold tracking-tight text-zinc-100 sm:text-3xl">
            Downloads
          </h2>
          <p className="mt-2 text-sm text-zinc-400 sm:text-base">
            Pilih platform terlebih dahulu untuk melihat paket unduhan yang
            tersedia.
          </p>
        </div>

        <div className="mt-8 flex justify-center">
          <div
            role="tablist"
            aria-label="Pilihan platform unduhan"
            className="inline-flex flex-wrap items-center justify-center gap-1 rounded-xl border border-zinc-800 bg-zinc-900/80 p-1.5"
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
                  className="relative inline-flex items-center gap-2 rounded-lg px-4 py-2 text-sm font-medium transition-colors cursor-pointer"
                >
                  {isActive && (
                    <motion.span
                      layoutId="downloads-platform-slider"
                      transition={{
                        type: 'spring',
                        stiffness: 420,
                        damping: 32,
                      }}
                      className="absolute inset-0 rounded-lg bg-indigo-500 shadow-sm"
                    />
                  )}
                  <span
                    className={`relative z-10 inline-flex items-center gap-2 ${
                      isActive
                        ? 'text-white'
                        : 'text-zinc-400 hover:text-zinc-100'
                    }`}
                  >
                    <Icon className="h-4 w-4" />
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
              <div className="mb-6 flex flex-col gap-3 rounded-2xl border border-zinc-800 bg-zinc-900/40 p-5 sm:flex-row sm:items-center sm:justify-between">
                <div className="flex items-center gap-3.5">
                  <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
                    <ActiveIcon className="h-5 w-5" />
                  </div>
                  <div>
                    <h3 className="text-base font-semibold text-zinc-100">
                      VelaDrop untuk {activePlatform.label}
                    </h3>
                    <p className="text-sm text-zinc-400">
                      {activePlatform.summary}
                    </p>
                  </div>
                </div>
                <div className="flex flex-wrap items-center gap-2 text-xs">
                  <span className="rounded-md border border-zinc-800 bg-zinc-900 px-2.5 py-1 text-zinc-300">
                    {activePlatform.requirement}
                  </span>
                  <span className="rounded-md bg-indigo-500/15 px-2.5 py-1 font-medium text-indigo-300">
                    {activePlatform.version}
                  </span>
                </div>
              </div>

              <div
                className={`grid grid-cols-1 gap-6 sm:grid-cols-2 ${
                  activePlatform.options.length === 2
                    ? 'lg:grid-cols-2'
                    : 'lg:grid-cols-3'
                }`}
              >
                {activePlatform.options.map((option) => (
                  <div
                    key={option.title}
                    className="flex flex-col justify-between rounded-2xl border border-zinc-800 bg-zinc-900/60 p-6"
                  >
                    <div>
                      <div className="mb-4 flex items-center justify-between gap-2">
                        <span className="rounded-md bg-zinc-800 px-2.5 py-1 text-xs font-medium text-zinc-200">
                          {option.format}
                        </span>
                        <span className="text-xs font-medium text-zinc-400">
                          {option.arch} • {option.size}
                        </span>
                      </div>
                      <h4 className="text-base font-semibold text-zinc-100">
                        {option.title}
                      </h4>
                      <p className="mt-1.5 text-sm leading-relaxed text-zinc-400">
                        {option.description}
                      </p>
                    </div>

                    <motion.button
                      type="button"
                      whileHover={{ scale: 1.02 }}
                      whileTap={{ scale: 0.98 }}
                      className="mt-6 inline-flex w-full items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white transition-colors hover:bg-indigo-400 cursor-pointer"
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
