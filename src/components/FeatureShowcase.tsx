import { Suspense, lazy, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import { Laptop, QrCode, Smartphone, Sparkles } from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import '../styles/vela-replicas.css'
import { DesktopTrayReplica } from './showcase/DesktopTrayReplica'

const CelestialPortalReplica = lazy(() =>
  import('./showcase/CelestialPortalReplica').then((m) => ({
    default: m.CelestialPortalReplica,
  })),
)
const MiniGalleryReplica = lazy(() =>
  import('./showcase/MiniGalleryReplica').then((m) => ({
    default: m.MiniGalleryReplica,
  })),
)
const PairingQrReplica = lazy(() =>
  import('./showcase/PairingQrReplica').then((m) => ({
    default: m.PairingQrReplica,
  })),
)

type StageTabId = 'tray' | 'portal' | 'android' | 'pairing'

interface StageTab {
  id: StageTabId
  label: string
  subtitle: string
  icon: LucideIcon
}

const STAGE_TABS: StageTab[] = [
  {
    id: 'tray',
    label: 'Desktop Tray',
    subtitle: 'Search devices, toggle Appearance, or open Actions right from your keyboard.',
    icon: Laptop,
  },
  {
    id: 'portal',
    label: 'Celestial Portal',
    subtitle: 'Watch incoming drops emerge from the top bezel and outgoing pills glide back in.',
    icon: Sparkles,
  },
  {
    id: 'android',
    label: 'Mini-Gallery',
    subtitle: 'Pull open recent photos, videos, and screenshots over any Android app.',
    icon: Smartphone,
  },
  {
    id: 'pairing',
    label: 'Pairing & QR',
    subtitle: 'Drop files from any browser or connect paired devices over Wi-Fi and Tailscale.',
    icon: QrCode,
  },
]

export function FeatureShowcase() {
  const [activeTab, setActiveTab] = useState<StageTabId>('tray')
  const currentTab = STAGE_TABS.find((t) => t.id === activeTab) ?? STAGE_TABS[0]

  return (
    <div id="showcase" className="mx-auto w-full scroll-mt-28">
      {/* Quiet intro + 2x2 mobile / locked 1-row desktop tab bar */}
      <div className="mb-5 flex flex-col items-start justify-between gap-4 lg:flex-row lg:items-end">
        <div className="min-w-0">
          <h2 className="text-[19px] font-semibold tracking-[-0.025em] text-[#f5f7fa] sm:text-[21px]">
            Built for every screen you use
          </h2>
          <p className="mt-1 text-[13.5px] leading-relaxed text-[#8b95a5]">
            {currentTab.subtitle}
          </p>
        </div>

        <div
          role="tablist"
          aria-label="Vela product surfaces"
          className="grid w-full grid-cols-2 gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)] sm:inline-flex sm:w-auto sm:shrink-0 sm:flex-nowrap sm:items-center"
        >
          {STAGE_TABS.map((tab) => {
            const Icon = tab.icon
            const isActive = tab.id === activeTab
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={isActive}
                onClick={() => setActiveTab(tab.id)}
                className="relative inline-flex shrink-0 cursor-pointer items-center justify-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 py-2 text-[12px] font-medium transition-colors sm:px-3 sm:py-1.5 sm:text-[12.5px]"
              >
                {isActive && (
                  <motion.span
                    layoutId="vela-stage-tab"
                    transition={{ type: 'spring', stiffness: 460, damping: 35 }}
                    className="absolute inset-0 rounded-lg border border-white/[0.1] bg-[#1e2330] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)]"
                  />
                )}
                <span
                  className={`relative z-10 inline-flex items-center gap-1.5 whitespace-nowrap ${
                    isActive
                      ? 'text-[#f5f7fa]'
                      : 'text-[#8b95a5] hover:text-[#d6dde8]'
                  }`}
                >
                  <Icon className="h-3.5 w-3.5 shrink-0" />
                  {tab.label}
                </span>
              </button>
            )
          })}
        </div>
      </div>

      {/* Zero-shift locked desktop showcase stage */}
      <div className="stage-grid-bg relative flex flex-col justify-center overflow-hidden rounded-[22px] border border-white/[0.09] p-3 shadow-[0_32px_90px_rgba(0,0,0,0.72),inset_0_1px_0_rgba(255,255,255,0.08)] sm:p-6 lg:min-h-[608px] lg:p-8">
        <AnimatePresence mode="wait">
          <motion.div
            key={activeTab}
            initial={{ opacity: 0, y: 7 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -7 }}
            transition={{ duration: 0.2, ease: [0.16, 1, 0.3, 1] }}
            className="flex w-full flex-col justify-center lg:min-h-[542px]"
          >
            {activeTab === 'tray' && <DesktopTrayReplica />}
            <Suspense fallback={null}>
              {activeTab === 'portal' && <CelestialPortalReplica />}
              {activeTab === 'android' && <MiniGalleryReplica />}
              {activeTab === 'pairing' && <PairingQrReplica />}
            </Suspense>
          </motion.div>
        </AnimatePresence>
      </div>
    </div>
  )
}
