import {
  Clipboard,
  Cpu,
  FolderTree,
  Lock,
  MousePointerClick,
  Terminal,
} from 'lucide-react'
import { motion } from 'motion/react'

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const FOOTPRINT_BARS = [
  {
    label: 'Windows Idle RAM',
    vela: '5.7 MB',
    velaPct: 6,
    legacy: '628 MB Electron',
  },
  {
    label: 'Windows Installer',
    vela: '2.6 MB',
    velaPct: 8,
    legacy: '84.5 MB Electron',
  },
  {
    label: 'Android Signed APK',
    vela: '3.2 MB',
    velaPct: 11,
    legacy: '43.1 MB Unminified',
  },
]

export function Information() {
  return (
    <section
      id="architecture"
      className="border-t border-white/[0.06] px-6 py-24"
    >
      <div className="mx-auto max-w-5xl">
        <motion.div
          initial={{ opacity: 0, y: 12 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.3 }}
          transition={{ duration: 0.45, ease: EASE_OUT_EXPO }}
          className="max-w-2xl"
        >
          <p className="font-mono text-[11px] uppercase tracking-[0.14em] text-[#6d778a]">
            Architecture
          </p>
          <h2 className="mt-2.5 text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-3xl">
            Built native per OS. Engineered to stay invisible.
          </h2>
          <p className="mt-3 text-[15px] leading-relaxed text-[#8b95a5]">
            No Electron bloat, no cloud relay throttling, no background browser
            eating gigabytes of memory while waiting for a file.
          </p>
        </motion.div>

        <div className="mt-12 grid grid-cols-1 gap-4 lg:grid-cols-12">
          {/* Wide Bento Card: Measured Native Footprint */}
          <motion.div
            initial={{ opacity: 0, y: 14 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, ease: EASE_OUT_EXPO }}
            className="obsidian-card rounded-2xl p-6 lg:col-span-7"
          >
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-[#f5f7fa]">
                <Cpu className="h-4 w-4 text-[#8b95a5]" />
                Measured Native Footprint
              </div>
              <span className="rounded-md border border-white/[0.08] bg-[#1a1e28] px-2 py-0.5 font-mono text-[10.5px] text-[#34d399]">
                0 Idle WebView2
              </span>
            </div>
            <p className="mt-2 text-[13.5px] leading-relaxed text-[#8b95a5]">
              Rewritten from Electron to pure Rust + Tauri v2 on Windows, R8
              minified Compose on Android, and native GTK4 on Linux.
            </p>

            <div className="mt-6 space-y-4">
              {FOOTPRINT_BARS.map((metric) => (
                <div key={metric.label} className="space-y-1.5">
                  <div className="flex items-baseline justify-between text-[12px]">
                    <span className="font-medium text-[#d6dde8]">
                      {metric.label}
                    </span>
                    <span className="font-mono text-[11px] text-[#6d778a]">
                      <strong className="font-semibold text-[#f5f7fa]">
                        {metric.vela}
                      </strong>{' '}
                      <span className="mx-1">vs</span>
                      <span>{metric.legacy}</span>
                    </span>
                  </div>
                  <div className="relative h-2 overflow-hidden rounded-full bg-white/[0.05]">
                    <div
                      style={{ width: `${metric.velaPct}%` }}
                      className="h-full rounded-full bg-[#f5f7fa]"
                    />
                  </div>
                </div>
              ))}
            </div>
          </motion.div>

          {/* Bento Card: Zero Cloud & TLS 1.3 Pinning */}
          <motion.div
            initial={{ opacity: 0, y: 14 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.06, ease: EASE_OUT_EXPO }}
            className="obsidian-card flex flex-col justify-between rounded-2xl p-6 lg:col-span-5"
          >
            <div>
              <div className="flex items-center gap-2 text-[13px] font-semibold text-[#f5f7fa]">
                <Lock className="h-4 w-4 text-[#8b95a5]" />
                Zero Cloud. Pinned TLS 1.3.
              </div>
              <p className="mt-2 text-[13.5px] leading-relaxed text-[#8b95a5]">
                Every transfer travels directly over LAN or your private
                Tailscale mesh. Peers pin self-signed TLS certificate
                fingerprints and shared secrets on pairing.
              </p>
            </div>

            <div className="obsidian-subsurface mt-6 divide-y divide-white/[0.06] rounded-xl font-mono text-[11.5px]">
              <div className="flex items-center justify-between px-3.5 py-2">
                <span className="text-[#6d778a]">Transport</span>
                <span className="text-[#e5eaf2]">HTTPS · TLS 1.3</span>
              </div>
              <div className="flex items-center justify-between px-3.5 py-2">
                <span className="text-[#6d778a]">Trust Model</span>
                <span className="text-[#e5eaf2]">Cert Fingerprint Pin</span>
              </div>
              <div className="flex items-center justify-between px-3.5 py-2">
                <span className="text-[#6d778a]">Cloud / Telemetry</span>
                <span className="text-[#34d399]">None (100% Local)</span>
              </div>
            </div>
          </motion.div>

          {/* Bottom 3 Compact Precision Cards */}
          {[
            {
              icon: MousePointerClick,
              title: '0ms Native Win32 Drag Probe',
              desc: 'An invisible native IDropTarget HWND detects real file drags at the screen edge without spawning WebView2 on normal window drags.',
            },
            {
              icon: Clipboard,
              title: 'Two-Way Clipboard & Smart Folders',
              desc: 'Auto-sync copied text and images between paired devices, and organize received drops into Images, Videos, Documents, and Archives.',
              extra: FolderTree,
            },
            {
              icon: Terminal,
              title: 'First-Class Linux (GTK4 / libadwaita)',
              desc: 'Native Wayland & X11 support with AppIndicator tray, XDG autostart, and signed packages for AppImage, Debian, Fedora, and Arch.',
            },
          ].map((card, index) => {
            const Icon = card.icon
            return (
              <motion.div
                key={card.title}
                initial={{ opacity: 0, y: 14 }}
                whileInView={{ opacity: 1, y: 0 }}
                viewport={{ once: true, amount: 0.2 }}
                transition={{
                  duration: 0.45,
                  delay: 0.08 + index * 0.05,
                  ease: EASE_OUT_EXPO,
                }}
                className="obsidian-card rounded-2xl p-5 lg:col-span-4"
              >
                <Icon className="h-4 w-4 text-[#9aa4b5]" />
                <h3 className="mt-3.5 text-[14.5px] font-semibold tracking-[-0.015em] text-[#f5f7fa]">
                  {card.title}
                </h3>
                <p className="mt-1.5 text-[13px] leading-relaxed text-[#8b95a5]">
                  {card.desc}
                </p>
              </motion.div>
            )
          })}
        </div>
      </div>
    </section>
  )
}
