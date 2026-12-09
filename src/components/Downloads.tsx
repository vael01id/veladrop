import type { LucideIcon } from 'lucide-react'
import { Download, Monitor, Smartphone, Terminal } from 'lucide-react'
import { motion } from 'motion/react'

interface DownloadItem {
  icon: LucideIcon
  platform: string
  subtitle: string
  version: string
}

const DOWNLOAD_ITEMS: DownloadItem[] = [
  {
    icon: Monitor,
    platform: 'Desktop',
    subtitle: 'Windows & macOS installer',
    version: 'v1.0.0',
  },
  {
    icon: Smartphone,
    platform: 'Mobile',
    subtitle: 'Android APK & iOS',
    version: 'v1.0.0',
  },
  {
    icon: Terminal,
    platform: 'Linux / CLI',
    subtitle: 'AppImage & package binary',
    version: 'v1.0.0',
  },
]

export function Downloads() {
  return (
    <section id="downloads" className="border-t border-zinc-900 px-6 py-20">
      <div className="mx-auto max-w-5xl">
        <div className="mx-auto max-w-2xl text-center">
          <h2 className="text-2xl font-semibold tracking-tight text-zinc-100 sm:text-3xl">
            Downloads
          </h2>
          <p className="mt-2 text-sm text-zinc-400 sm:text-base">
            Pilih versi VelaDrop sesuai perangkat yang Anda gunakan.
          </p>
        </div>

        <div className="mt-12 grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-3">
          {DOWNLOAD_ITEMS.map((item) => {
            const Icon = item.icon
            return (
              <div
                key={item.platform}
                className="flex flex-col justify-between rounded-2xl border border-zinc-800 bg-zinc-900/60 p-6"
              >
                <div>
                  <div className="mb-4 flex items-center justify-between">
                    <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
                      <Icon className="h-5 w-5" />
                    </div>
                    <span className="rounded-md bg-zinc-800 px-2.5 py-1 text-xs font-medium text-zinc-300">
                      {item.version}
                    </span>
                  </div>
                  <h3 className="text-base font-semibold text-zinc-100">
                    {item.platform}
                  </h3>
                  <p className="mt-1 text-sm text-zinc-400">{item.subtitle}</p>
                </div>

                <motion.button
                  type="button"
                  whileHover={{ scale: 1.02 }}
                  whileTap={{ scale: 0.98 }}
                  className="mt-6 inline-flex w-full items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white transition-colors hover:bg-indigo-400 cursor-pointer"
                >
                  <Download className="h-4 w-4" />
                  Download {item.platform}
                </motion.button>
              </div>
            )
          })}
        </div>
      </div>
    </section>
  )
}
