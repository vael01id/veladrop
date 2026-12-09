import { useEffect, useRef, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  ArrowLeft,
  Check,
  ChevronRight,
  Clipboard,
  Copy,
  Folder,
  FolderOpen,
  Globe,
  Laptop,
  Play,
  QrCode,
  RotateCcw,
  Settings,
  Smartphone,
  Sparkles,
  Upload,
  Wifi,
  X,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import {
  CinemaReelThumb,
  SceneArtwork,
  type ArtSceneId,
} from './ShowcaseArt'
import { VelaLogo } from './VelaLogo'

interface FeatureShowcaseProps {
  version?: string
}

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
    subtitle: 'Search devices, send files, or toggle guest access right from your keyboard.',
    icon: Laptop,
  },
  {
    id: 'portal',
    label: 'Celestial Portal',
    subtitle: 'Drag files to the top edge of your screen and catch incoming drops cleanly.',
    icon: Sparkles,
  },
  {
    id: 'android',
    label: 'Mini-Gallery',
    subtitle: 'Slide open recent photos, videos, and screenshots over any Android app.',
    icon: Smartphone,
  },
  {
    id: 'pairing',
    label: 'Pairing & QR',
    subtitle: 'Tap two phones together, scan from any browser, or send over Wi-Fi and Tailscale.',
    icon: QrCode,
  },
]

function copyTextSafe(value: string) {
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    void navigator.clipboard.writeText(value).catch(() => {
      // Ignore clipboard permission errors in restricted contexts
    })
  }
}

function formatCountdown(totalSeconds: number): string {
  const mins = Math.floor(totalSeconds / 60)
  const secs = totalSeconds % 60
  return `${mins}:${secs.toString().padStart(2, '0')}`
}

export function FeatureShowcase({
  version = '2.1.1',
}: FeatureShowcaseProps = {}) {
  const [activeTab, setActiveTab] = useState<StageTabId>('tray')
  const currentTab = STAGE_TABS.find((t) => t.id === activeTab) ?? STAGE_TABS[0]

  return (
    <div id="showcase" className="mx-auto w-full scroll-mt-28">
      {/* Quiet intro + locked single-row tab bar */}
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
          className="no-scrollbar inline-flex max-w-full shrink-0 flex-nowrap items-center gap-1 overflow-x-auto rounded-xl border border-white/[0.08] bg-[#14171e] p-1 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)]"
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
                className="relative inline-flex shrink-0 cursor-pointer items-center gap-1.5 whitespace-nowrap rounded-lg px-3 py-1.5 text-[12.5px] font-medium transition-colors"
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

      {/* Zero-shift locked desktop stage container */}
      <div className="stage-grid-bg relative flex flex-col justify-center overflow-hidden rounded-[22px] border border-white/[0.09] p-4 shadow-[0_32px_90px_rgba(0,0,0,0.72),inset_0_1px_0_rgba(255,255,255,0.08)] sm:p-8 lg:min-h-[578px]">
        <AnimatePresence mode="wait">
          <motion.div
            key={activeTab}
            initial={{ opacity: 0, y: 7 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -7 }}
            transition={{ duration: 0.2, ease: [0.16, 1, 0.3, 1] }}
            className="flex w-full flex-col justify-center lg:min-h-[512px]"
          >
            {activeTab === 'tray' && <InteractiveTrayStage version={version} />}
            {activeTab === 'portal' && <InteractivePortalStage />}
            {activeTab === 'android' && <InteractiveAndroidStage />}
            {activeTab === 'pairing' && <InteractivePairingStage />}
          </motion.div>
        </AnimatePresence>
      </div>
    </div>
  )
}

/* ============================================================================
 * 1. INTERACTIVE VELA v2.1 DESKTOP TRAY (Main, Settings, Actions, Countdown)
 * ============================================================================ */

interface MockDevice {
  id: string
  name: string
  kind: 'phone' | 'laptop'
  status: 'LAN' | 'Offline'
  removable?: boolean
}

const BASE_DEVICES: MockDevice[] = [
  { id: 'pixel', name: 'Pixel 9 Pro', kind: 'phone', status: 'LAN' },
  { id: 'workstation', name: 'Linux Workstation', kind: 'laptop', status: 'Offline' },
]

function ToggleSwitch({
  checked,
  onChange,
  label,
}: {
  checked: boolean
  onChange: () => void
  label: string
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      onClick={onChange}
      className={`relative inline-flex h-[20px] w-[36px] shrink-0 cursor-pointer items-center rounded-full p-0.5 transition-colors ${
        checked ? 'bg-[#f5f7fa]' : 'border border-white/[0.08] bg-[#252b38]'
      }`}
    >
      <span
        className={`h-[14px] w-[14px] rounded-full transition-transform ${
          checked
            ? 'translate-x-[16px] bg-[#0b0d12]'
            : 'translate-x-0 bg-[#8b95a5]'
        }`}
      />
    </button>
  )
}

function InteractiveTrayStage({ version }: { version: string }) {
  const [query, setQuery] = useState('')
  const [selectedId, setSelectedId] = useState('pixel')
  const [portalTargetId, setPortalTargetId] = useState('pixel')
  const [view, setView] = useState<'main' | 'settings'>('main')
  const [actionsOpen, setActionsOpen] = useState(false)
  const [everyoneRemaining, setEveryoneRemaining] = useState(0)
  const [pairedGalaxy, setPairedGalaxy] = useState(false)
  const [copiedField, setCopiedField] = useState<'tailscale' | 'lan' | null>(null)
  const [toast, setToast] = useState<string | null>(null)

  const [autoClipboard, setAutoClipboard] = useState(true)
  const [autoOpen, setAutoOpen] = useState(false)
  const [sortCategory, setSortCategory] = useState(true)
  const [bleProximity, setBleProximity] = useState(true)
  const [appearance, setAppearance] = useState<'Auto' | 'Dark' | 'Light'>('Dark')

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 2200)
    return () => window.clearTimeout(timer)
  }, [toast])

  const everyoneOn = everyoneRemaining > 0

  useEffect(() => {
    if (!everyoneOn) return
    const interval = window.setInterval(() => {
      setEveryoneRemaining((prev) => (prev > 1 ? prev - 1 : 0))
    }, 1000)
    return () => window.clearInterval(interval)
  }, [everyoneOn])

  const allPaired: MockDevice[] = pairedGalaxy
    ? [
        ...BASE_DEVICES,
        {
          id: 'galaxy',
          name: 'Galaxy S25',
          kind: 'phone',
          status: 'LAN',
          removable: true,
        },
      ]
    : BASE_DEVICES

  const q = query.trim().toLowerCase()
  const filteredPaired = allPaired.filter((d) =>
    d.name.toLowerCase().includes(q),
  )
  const showNearby = !pairedGalaxy && ('galaxy s25'.includes(q) || q === '')
  const activeDevice =
    allPaired.find((d) => d.id === selectedId && d.status === 'LAN') ??
    allPaired[0]

  const triggerToast = (msg: string) => {
    setToast(msg)
    setActionsOpen(false)
  }

  const handleUnpairGalaxy = () => {
    setPairedGalaxy(false)
    if (selectedId === 'galaxy') {
      setSelectedId('pixel')
    }
    if (portalTargetId === 'galaxy') {
      setPortalTargetId('pixel')
    }
    triggerToast('Unpaired Galaxy S25')
  }

  const handleToggleEveryone = () => {
    if (everyoneOn) {
      setEveryoneRemaining(0)
      triggerToast('Guest visibility turned off')
    } else {
      setEveryoneRemaining(600)
      triggerToast('Visible to everyone for 10 minutes')
    }
  }

  const handleCopyAddress = (kind: 'tailscale' | 'lan', address: string) => {
    copyTextSafe(address)
    setCopiedField(kind)
    triggerToast(`Copied ${address}`)
    window.setTimeout(() => {
      setCopiedField((prev) => (prev === kind ? null : prev))
    }, 1600)
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: Cool Slate-Obsidian Interactive Tray */}
      <div className="mx-auto w-full max-w-[392px] lg:col-span-6">
        <div
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              if (actionsOpen) setActionsOpen(false)
              else if (view === 'settings') setView('main')
            } else if (
              (e.ctrlKey || e.metaKey) &&
              e.key.toLowerCase() === 'k' &&
              view === 'main'
            ) {
              e.preventDefault()
              setActionsOpen((prev) => !prev)
            }
          }}
          className="obsidian-panel relative flex h-[512px] flex-col overflow-hidden rounded-2xl text-left"
        >
          {view === 'main' ? (
            <>
              {/* Top Search and Drop Bar */}
              <div className="flex items-center gap-2.5 border-b border-white/[0.08] px-4 py-3">
                <VelaLogo className="h-[18px] w-[18px] shrink-0 text-[#f5f7fa]" />
                <input
                  type="text"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder="Drop files or search devices..."
                  className="w-full bg-transparent text-[13.5px] text-[#f5f7fa] placeholder-[#6f7a8c] outline-none"
                />
                {query && (
                  <button
                    type="button"
                    onClick={() => setQuery('')}
                    aria-label="Clear search"
                    className="cursor-pointer rounded-md p-1 text-[#6d778a] transition-colors hover:bg-white/[0.06] hover:text-[#f5f7fa]"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    onClick={() =>
                      triggerToast('Browser Drop QR ready on 192.168.1.24:3102')
                    }
                    title="Browser Drop QR"
                    className="cursor-pointer rounded-md p-1.5 text-[#8b95a5] transition-colors hover:bg-white/[0.06] hover:text-[#f5f7fa]"
                  >
                    <QrCode className="h-4 w-4" />
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setActionsOpen(false)
                      setView('settings')
                    }}
                    title="Settings"
                    className="cursor-pointer rounded-md p-1.5 text-[#8b95a5] transition-colors hover:bg-white/[0.06] hover:text-[#f5f7fa]"
                  >
                    <Settings className="h-4 w-4" />
                  </button>
                </div>
              </div>

              {/* Scrollable Body */}
              <div className="thin-dark-scroll flex-1 space-y-4 overflow-y-auto px-3 py-3.5">
                {/* DEVICES */}
                <div>
                  <div className="px-2 pb-1.5 font-mono text-[10.5px] font-medium uppercase tracking-[0.08em] text-[#6d778a]">
                    Devices
                  </div>

                  {filteredPaired.length === 0 && !showNearby ? (
                    <div className="rounded-[10px] border border-dashed border-white/[0.08] px-3 py-5 text-center text-[12.5px] text-[#6d778a]">
                      No matching devices for &ldquo;{query.trim()}&rdquo;
                    </div>
                  ) : (
                    <div className="space-y-1">
                      {filteredPaired.map((device) => {
                        const isOnline = device.status === 'LAN'
                        const isSelected = selectedId === device.id && isOnline
                        const isPortal = portalTargetId === device.id && isOnline
                        const Icon = device.kind === 'phone' ? Smartphone : Laptop

                        if (!isOnline) {
                          return (
                            <button
                              key={device.id}
                              type="button"
                              onClick={() =>
                                triggerToast(`${device.name} is currently offline`)
                              }
                              className="flex w-full cursor-pointer items-center justify-between rounded-[10px] px-2.5 py-2 text-left opacity-45 transition-opacity hover:opacity-60"
                            >
                              <div className="flex items-center gap-2.5">
                                <Icon className="h-4 w-4 shrink-0 text-[#8b95a5]" />
                                <div className="text-[13px] font-medium leading-tight text-[#d6dde8]">
                                  {device.name}
                                </div>
                              </div>
                              <span className="text-[11.5px] text-[#8b95a5]">
                                Offline
                              </span>
                            </button>
                          )
                        }

                        return (
                          <div
                            key={device.id}
                            className={`flex w-full items-center justify-between rounded-[10px] px-2.5 py-2 transition-colors ${
                              isSelected
                                ? 'bg-[#1e2330] text-[#f5f7fa]'
                                : 'text-[#d6dde8] hover:bg-white/[0.04]'
                            }`}
                          >
                            <button
                              type="button"
                              onClick={() => setSelectedId(device.id)}
                              className="flex min-w-0 flex-1 cursor-pointer items-center gap-2.5 text-left"
                            >
                              <Icon className="h-4 w-4 shrink-0 text-[#9aa4b5]" />
                              <div className="min-w-0">
                                <div className="truncate text-[13px] font-medium leading-tight">
                                  {device.name}
                                </div>
                                <div className="mt-0.5 flex items-center gap-1.5 text-[11px] text-[#8b95a5]">
                                  <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
                                  <span>LAN</span>
                                </div>
                              </div>
                            </button>

                            <div className="flex shrink-0 items-center gap-1.5">
                              {isPortal && (
                                <span className="rounded-md border border-white/[0.08] bg-[#282f40] px-2 py-0.5 text-[11px] font-medium text-[#d6dde8]">
                                  Portal
                                </span>
                              )}
                              {device.removable && (
                                <button
                                  type="button"
                                  onClick={handleUnpairGalaxy}
                                  className="cursor-pointer rounded-md border border-white/[0.08] bg-[#14171e] px-2 py-0.5 text-[11px] font-medium text-[#8b95a5] transition-colors hover:border-white/[0.16] hover:text-[#f5f7fa]"
                                >
                                  Unpair
                                </button>
                              )}
                            </div>
                          </div>
                        )
                      })}
                    </div>
                  )}
                </div>

                {/* NEARBY */}
                {showNearby && (
                  <div>
                    <div className="px-2 pb-1.5 font-mono text-[10.5px] font-medium uppercase tracking-[0.08em] text-[#6d778a]">
                      Nearby
                    </div>
                    <div className="flex items-center justify-between rounded-[10px] px-2.5 py-2 transition-colors hover:bg-white/[0.03]">
                      <div className="flex items-center gap-2.5">
                        <Smartphone className="h-4 w-4 text-[#8b95a5]" />
                        <div>
                          <div className="text-[13px] font-medium leading-tight text-[#f5f7fa]">
                            Galaxy S25
                          </div>
                          <div className="mt-0.5 text-[11px] text-[#6d778a]">
                            Nearby
                          </div>
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={() => {
                          setPairedGalaxy(true)
                          setSelectedId('galaxy')
                          triggerToast('Paired with Galaxy S25')
                        }}
                        className="cursor-pointer rounded-lg border border-white/[0.1] bg-[#242a38] px-3 py-1 text-[12px] font-medium text-[#f5f7fa] transition-colors hover:bg-[#2d3547]"
                      >
                        Pair
                      </button>
                    </div>
                  </div>
                )}

                {/* QUICK ACTIONS */}
                <div>
                  <div className="px-2 pb-1.5 font-mono text-[10.5px] font-medium uppercase tracking-[0.08em] text-[#6d778a]">
                    Quick Actions
                  </div>
                  <div className="space-y-0.5">
                    <button
                      type="button"
                      onClick={() =>
                        triggerToast(`Choose files to send to ${activeDevice.name}`)
                      }
                      className="flex w-full cursor-pointer items-center justify-between rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Upload className="h-3.5 w-3.5 text-[#8b95a5]" />
                        Choose Files to Send
                      </span>
                      <span className="text-[11.5px] text-[#6d778a]">
                        {activeDevice.name}
                      </span>
                    </button>

                    <button
                      type="button"
                      onClick={() =>
                        triggerToast(`Shared clipboard with ${activeDevice.name}`)
                      }
                      className="flex w-full cursor-pointer items-center justify-between rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Clipboard className="h-3.5 w-3.5 text-[#8b95a5]" />
                        Send Clipboard
                      </span>
                      <span className="flex items-center gap-1">
                        <kbd className="kbd-cap">Ctrl</kbd>
                        <kbd className="kbd-cap">Shift</kbd>
                        <kbd className="kbd-cap">V</kbd>
                      </span>
                    </button>

                    <button
                      type="button"
                      onClick={() => triggerToast('Opened Vela Downloads folder')}
                      className="flex w-full cursor-pointer items-center justify-between rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Folder className="h-3.5 w-3.5 text-[#8b95a5]" />
                        Open Downloads
                      </span>
                      <span className="flex items-center gap-1">
                        <kbd className="kbd-cap">Ctrl</kbd>
                        <kbd className="kbd-cap">D</kbd>
                      </span>
                    </button>
                  </div>
                </div>
              </div>

              {/* Contextual Actions [Ctrl K] Popover */}
              <AnimatePresence>
                {actionsOpen && (
                  <motion.div
                    initial={{ opacity: 0, y: 6, scale: 0.98 }}
                    animate={{ opacity: 1, y: 0, scale: 1 }}
                    exit={{ opacity: 0, y: 6, scale: 0.98 }}
                    transition={{ duration: 0.14 }}
                    className="absolute right-3 bottom-12 z-20 w-56 rounded-xl border border-white/[0.12] bg-[#1a1e28] p-1.5 shadow-[0_18px_40px_rgba(0,0,0,0.75)]"
                  >
                    <button
                      type="button"
                      onClick={() => {
                        setPortalTargetId(activeDevice.id)
                        triggerToast(`${activeDevice.name} set as Portal target`)
                      }}
                      className="flex w-full cursor-pointer items-center justify-between rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[#e5eaf2] transition-colors hover:bg-[#252c3c]"
                    >
                      <span>Set as Portal Target</span>
                      {portalTargetId === activeDevice.id && (
                        <Check className="h-3.5 w-3.5 text-[#34d399]" />
                      )}
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        triggerToast(`Picking folder for ${activeDevice.name}`)
                      }
                      className="flex w-full cursor-pointer items-center rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[#e5eaf2] transition-colors hover:bg-[#252c3c]"
                    >
                      Send Folder
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        triggerToast('Browser Drop QR ready on 192.168.1.24:3102')
                      }
                      className="flex w-full cursor-pointer items-center rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[#e5eaf2] transition-colors hover:bg-[#252c3c]"
                    >
                      Browser Drop QR
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        setActionsOpen(false)
                        setView('settings')
                      }}
                      className="flex w-full cursor-pointer items-center rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[#e5eaf2] transition-colors hover:bg-[#252c3c]"
                    >
                      Connect by IP or Tailscale
                    </button>
                    {pairedGalaxy && (
                      <button
                        type="button"
                        onClick={handleUnpairGalaxy}
                        className="mt-1 flex w-full cursor-pointer items-center rounded-lg border-t border-white/[0.06] px-2.5 pt-2 pb-1.5 text-left text-[12.5px] text-[#fda4af] transition-colors hover:bg-[#252c3c]"
                      >
                        Unpair Galaxy S25
                      </button>
                    )}
                  </motion.div>
                )}
              </AnimatePresence>

              {/* Pinned Tray Footer */}
              <div className="flex items-center justify-between border-t border-white/[0.08] bg-[#101319] px-3.5 py-2.5">
                <div className="flex items-center gap-2">
                  <span className="inline-flex items-center gap-1.5 text-[11.5px] text-[#8b95a5]">
                    {everyoneOn && (
                      <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
                    )}
                    <span className={everyoneOn ? 'font-mono text-[#f5f7fa]' : ''}>
                      {everyoneOn
                        ? `Everyone (${formatCountdown(everyoneRemaining)})`
                        : 'Everyone (10m)'}
                    </span>
                  </span>
                  <ToggleSwitch
                    checked={everyoneOn}
                    onChange={handleToggleEveryone}
                    label="Everyone 10 minutes"
                  />
                </div>

                <div className="flex items-center gap-2.5 text-[11.5px]">
                  <button
                    type="button"
                    onClick={() =>
                      triggerToast(`Ready to send to ${activeDevice.name}`)
                    }
                    className="inline-flex cursor-pointer items-center gap-1.5 font-medium text-[#f5f7fa]"
                  >
                    Send <kbd className="kbd-cap">↵</kbd>
                  </button>
                  <span className="h-3.5 w-px bg-white/[0.1]" />
                  <button
                    type="button"
                    onClick={() => setActionsOpen((prev) => !prev)}
                    className={`inline-flex cursor-pointer items-center gap-1.5 transition-colors ${
                      actionsOpen
                        ? 'text-[#f5f7fa]'
                        : 'text-[#8b95a5] hover:text-[#f5f7fa]'
                    }`}
                  >
                    Actions
                    <kbd className="kbd-cap">Ctrl</kbd>
                    <kbd className="kbd-cap">K</kbd>
                  </button>
                </div>
              </div>
            </>
          ) : (
            /* IN-WINDOW SETTINGS VIEW */
            <>
              <div className="flex items-center justify-between border-b border-white/[0.08] px-4 py-3">
                <button
                  type="button"
                  onClick={() => setView('main')}
                  className="inline-flex cursor-pointer items-center gap-2 text-[14px] font-semibold text-[#f5f7fa]"
                >
                  <ArrowLeft className="h-4 w-4 text-[#8b95a5]" />
                  Settings
                </button>
                <button
                  type="button"
                  onClick={() => setView('main')}
                  className="cursor-pointer"
                  aria-label="Back to main tray"
                >
                  <kbd className="kbd-cap">Esc</kbd>
                </button>
              </div>

              <div className="thin-dark-scroll flex-1 space-y-3.5 overflow-y-auto px-3.5 py-3.5">
                <div className="obsidian-subsurface divide-y divide-white/[0.06] rounded-xl">
                  <div className="flex items-center justify-between px-3.5 py-2.5">
                    <div>
                      <div className="text-[13px] font-medium text-[#f5f7fa]">
                        Auto Clipboard
                      </div>
                      <div className="text-[11px] text-[#6d778a]">
                        Sync copied text and images
                      </div>
                    </div>
                    <ToggleSwitch
                      checked={autoClipboard}
                      onChange={() => setAutoClipboard((v) => !v)}
                      label="Auto Clipboard"
                    />
                  </div>
                  <div className="flex items-center justify-between px-3.5 py-2.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Auto-Open Folder
                    </span>
                    <ToggleSwitch
                      checked={autoOpen}
                      onChange={() => setAutoOpen((v) => !v)}
                      label="Auto-Open Folder"
                    />
                  </div>
                  <div className="flex items-center justify-between px-3.5 py-2.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Sort by Category
                    </span>
                    <ToggleSwitch
                      checked={sortCategory}
                      onChange={() => setSortCategory((v) => !v)}
                      label="Sort by Category"
                    />
                  </div>
                  <div className="flex items-center justify-between px-3.5 py-2.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      BLE Proximity
                    </span>
                    <ToggleSwitch
                      checked={bleProximity}
                      onChange={() => setBleProximity((v) => !v)}
                      label="BLE Proximity"
                    />
                  </div>
                  <div className="flex items-center justify-between px-3.5 py-2.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Appearance
                    </span>
                    <div className="inline-flex rounded-lg border border-white/[0.08] bg-[#14171e] p-0.5 text-[11px]">
                      {(['Auto', 'Dark', 'Light'] as const).map((mode) => (
                        <button
                          key={mode}
                          type="button"
                          onClick={() => setAppearance(mode)}
                          className={`cursor-pointer rounded-md px-2 py-0.5 font-medium transition-colors ${
                            appearance === mode
                              ? 'bg-[#2a3142] text-[#f5f7fa]'
                              : 'text-[#6d778a] hover:text-[#b4bece]'
                          }`}
                        >
                          {mode}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>

                <div>
                  <div className="px-1 pb-1.5 font-mono text-[10.5px] font-medium uppercase tracking-[0.08em] text-[#6d778a]">
                    This Device
                  </div>
                  <div className="obsidian-subsurface divide-y divide-white/[0.06] rounded-xl text-[12.5px]">
                    <div className="flex items-center justify-between px-3.5 py-2.5">
                      <span className="text-[#d6dde8]">Device</span>
                      <span className="text-[#8b95a5]">Studio Desktop</span>
                    </div>
                    <div className="flex items-center justify-between px-3.5 py-2.5">
                      <span className="text-[#d6dde8]">Tailscale</span>
                      <button
                        type="button"
                        onClick={() =>
                          handleCopyAddress('tailscale', '100.64.0.12')
                        }
                        className="inline-flex cursor-pointer items-center gap-1.5 font-mono text-[#d6dde8] transition-colors hover:text-white"
                      >
                        100.64.0.12
                        {copiedField === 'tailscale' ? (
                          <Check className="h-3.5 w-3.5 text-[#34d399]" />
                        ) : (
                          <Copy className="h-3.5 w-3.5 text-[#6d778a]" />
                        )}
                      </button>
                    </div>
                    <div className="flex items-center justify-between px-3.5 py-2.5">
                      <span className="text-[#d6dde8]">Local Wi-Fi</span>
                      <button
                        type="button"
                        onClick={() => handleCopyAddress('lan', '192.168.1.24')}
                        className="inline-flex cursor-pointer items-center gap-1.5 font-mono text-[#d6dde8] transition-colors hover:text-white"
                      >
                        192.168.1.24
                        {copiedField === 'lan' ? (
                          <Check className="h-3.5 w-3.5 text-[#34d399]" />
                        ) : (
                          <Copy className="h-3.5 w-3.5 text-[#6d778a]" />
                        )}
                      </button>
                    </div>
                    <button
                      type="button"
                      onClick={() =>
                        triggerToast('Manual IP and QR entry ready')
                      }
                      className="flex w-full cursor-pointer items-center justify-between px-3.5 py-2.5 text-left transition-colors hover:bg-white/[0.03]"
                    >
                      <span className="text-[#d6dde8]">Connect Manually</span>
                      <span className="inline-flex items-center gap-1 text-[#8b95a5]">
                        QR / IP <ChevronRight className="h-3.5 w-3.5" />
                      </span>
                    </button>
                  </div>
                </div>
              </div>

              <div className="flex items-center justify-between border-t border-white/[0.08] bg-[#101319] px-3.5 py-2.5 text-[11.5px] text-[#6d778a]">
                <span className="inline-flex items-center gap-1.5">
                  <VelaLogo className="h-3.5 w-3.5 text-[#8b95a5]" />
                  Vela {version.replace(/^v/, '')}
                </span>
                <button
                  type="button"
                  onClick={() => setView('main')}
                  className="inline-flex cursor-pointer items-center gap-1.5 text-[#8b95a5] hover:text-[#f5f7fa]"
                >
                  Back <kbd className="kbd-cap">Esc</kbd>
                </button>
              </div>
            </>
          )}

          {/* Live feedback toast inside tray */}
          <AnimatePresence>
            {toast && (
              <motion.div
                initial={{ opacity: 0, y: 8 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: 8 }}
                className="pointer-events-none absolute inset-x-4 bottom-12 z-30 flex items-center justify-center"
              >
                <span className="rounded-lg border border-white/[0.12] bg-[#0b0d12]/95 px-3 py-1.5 text-[12px] font-medium text-[#f5f7fa] shadow-lg">
                  {toast}
                </span>
              </motion.div>
            )}
          </AnimatePresence>
        </div>
      </div>

      {/* Right: Calm Editorial Guide + Keyboard Shortcuts */}
      <div className="space-y-5 lg:col-span-6">
        <div>
          <h3 className="text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa]">
            Fast from the keyboard. Quiet in the tray.
          </h3>
          <p className="mt-2.5 text-[14.5px] leading-relaxed text-[#8b95a5]">
            Search paired devices, add a nearby phone in one click, open{' '}
            <span className="text-[#d6dde8]">Actions</span>, or enable{' '}
            <span className="text-[#d6dde8]">Everyone (10m)</span> when a friend
            needs to send something. Close the panel and Vela fades right back
            into the background.
          </p>
        </div>

        <div className="obsidian-card divide-y divide-white/[0.06] rounded-xl text-[13px]">
          {[
            { label: 'Move between devices and actions', keys: ['↑', '↓'] },
            { label: 'Send files or pair selected device', keys: ['↵'] },
            { label: 'Share clipboard immediately', keys: ['Ctrl', 'Shift', 'V'] },
            { label: 'Open device actions menu', keys: ['Ctrl', 'K'] },
            { label: 'Open Downloads folder', keys: ['Ctrl', 'D'] },
          ].map((row) => (
            <div
              key={row.label}
              className="flex items-center justify-between px-4 py-2.5"
            >
              <span className="text-[#9aa4b5]">{row.label}</span>
              <span className="flex items-center gap-1">
                {row.keys.map((k) => (
                  <kbd key={k} className="kbd-cap">
                    {k}
                  </kbd>
                ))}
              </span>
            </div>
          ))}
        </div>
      </div>
    </div>
  )
}

/* ============================================================================
 * 2. CELESTIAL PORTAL TOP-EDGE DESKTOP VIEWPORT CHOREOGRAPHY
 * ============================================================================ */

type PortalPhase = 'gliding' | 'intake' | 'received'

function InteractivePortalStage() {
  const [phase, setPhase] = useState<PortalPhase>('gliding')
  const [cycleId, setCycleId] = useState(0)
  const [cardFeedback, setCardFeedback] = useState<string | null>(null)
  const pauseReplayUntilRef = useRef(0)

  useEffect(() => {
    const t1 = window.setTimeout(() => setPhase('intake'), 1350)
    const t2 = window.setTimeout(() => setPhase('received'), 2150)

    const replayTimer = window.setInterval(() => {
      if (Date.now() < pauseReplayUntilRef.current) return
      setCardFeedback(null)
      setPhase('gliding')
      setCycleId((n) => n + 1)
    }, 8400)

    return () => {
      window.clearTimeout(t1)
      window.clearTimeout(t2)
      window.clearInterval(replayTimer)
    }
  }, [cycleId])

  const triggerReplay = () => {
    pauseReplayUntilRef.current = 0
    setCardFeedback(null)
    setPhase('gliding')
    setCycleId((n) => n + 1)
  }

  const handleCardAction = (message: string) => {
    pauseReplayUntilRef.current = Date.now() + 6500
    setCardFeedback(message)
  }

  return (
    <div className="flex w-full flex-col">
      {/* Atmospheric Desktop Screen Top-Edge Viewport */}
      <div className="relative h-[436px] w-full overflow-hidden rounded-2xl border border-white/[0.1] bg-[#0b0e15] shadow-[0_24px_64px_rgba(0,0,0,0.68),inset_0_1px_0_rgba(255,255,255,0.08)]">
        {/* Soft horizon dark wallpaper atmosphere */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0"
        >
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_78%_52%_at_50%_0%,rgba(147,197,253,0.16),rgba(30,41,59,0.22)_46%,#0b0e15_86%)]" />
          <div className="absolute inset-x-0 bottom-0 h-56 bg-[radial-gradient(ellipse_90%_80%_at_50%_100%,rgba(59,130,246,0.12),transparent_72%)]" />
          {/* Subtle lunar horizon silhouette */}
          <svg
            viewBox="0 0 960 440"
            preserveAspectRatio="xMidYMax slice"
            className="absolute inset-0 h-full w-full opacity-55"
          >
            <path
              d="M0 370 Q240 318 480 342 T960 326 L960 440 L0 440 Z"
              fill="#0e1320"
            />
            <path
              d="M0 392 Q310 354 580 376 T960 360 L960 440 L0 440 Z"
              fill="#090c13"
            />
            <path
              d="M120 342 Q480 314 840 338"
              fill="none"
              stroke="#93c5fd"
              strokeOpacity="0.14"
              strokeWidth="1.2"
            />
          </svg>

          {/* Subtle blurred desktop background workspace panes */}
          <div className="hidden sm:block">
            <div className="absolute top-16 left-6 h-44 w-52 rounded-xl border border-white/[0.04] bg-[#14171e]/38 p-3.5 backdrop-blur-sm">
              <div className="flex items-center gap-1.5 opacity-45">
                <span className="h-2 w-2 rounded-full bg-white/25" />
                <span className="h-2 w-2 rounded-full bg-white/15" />
                <span className="h-2 w-2 rounded-full bg-white/15" />
              </div>
              <div className="mt-4 space-y-2 opacity-35">
                <div className="h-2 w-24 rounded-full bg-white/25" />
                <div className="h-2 w-36 rounded-full bg-white/15" />
                <div className="h-2 w-28 rounded-full bg-white/12" />
                <div className="h-2 w-32 rounded-full bg-white/12" />
              </div>
            </div>

            <div className="absolute top-20 right-6 h-40 w-48 rounded-xl border border-white/[0.04] bg-[#14171e]/34 p-3.5 backdrop-blur-sm">
              <div className="h-16 rounded-lg bg-gradient-to-br from-[#1e2638]/70 to-[#111622]/70" />
              <div className="mt-3 space-y-1.5 opacity-35">
                <div className="h-2 w-28 rounded-full bg-white/20" />
                <div className="h-2 w-20 rounded-full bg-white/12" />
              </div>
            </div>
          </div>
        </div>

        {/* Neutral Minimal Desktop Top Strip */}
        <div className="relative z-10 flex h-8 items-center justify-between border-b border-white/[0.05] bg-[#0b0d12]/55 px-4 text-[11px] text-[#8b95a5] backdrop-blur-md">
          <span className="inline-flex items-center gap-1.5 font-medium text-[#b4bece]">
            <VelaLogo className="h-3.5 w-3.5 text-[#f5f7fa]" />
            Studio Desktop
          </span>
          <span className="inline-flex items-center gap-2 font-mono text-[10.5px] text-[#8b95a5]">
            <Wifi className="h-3 w-3 text-[#34d399]" />
            <span>09:42</span>
          </span>
        </div>

        {/* Luminous Intake Wave along Top Screen Bezel */}
        <AnimatePresence>
          {phase === 'intake' && (
            <motion.div
              key={`wave-${cycleId}`}
              initial={{ opacity: 0.95, scaleX: 0.16 }}
              animate={{ opacity: 0, scaleX: 1.05 }}
              exit={{ opacity: 0 }}
              transition={{ duration: 0.8, ease: [0.16, 1, 0.3, 1] }}
              className="pointer-events-none absolute top-0 left-1/2 z-20 h-[2px] w-[82%] -translate-x-1/2 bg-gradient-to-r from-transparent via-[#dbeafe] to-transparent shadow-[0_0_24px_4px_rgba(147,197,253,0.75)]"
            />
          )}
        </AnimatePresence>

        {/* Top-Bezel Luminous Celestial Portal Dome */}
        <div className="pointer-events-none absolute top-0 left-1/2 z-20 flex -translate-x-1/2 flex-col items-center">
          <motion.div
            animate={{
              width: phase === 'intake' ? 304 : phase === 'gliding' ? 276 : 252,
              boxShadow:
                phase === 'intake'
                  ? '0 14px 48px rgba(147,197,253,0.42), inset 0 -1px 0 rgba(219,234,254,0.65)'
                  : '0 10px 34px rgba(147,197,253,0.18), inset 0 -1px 0 rgba(255,255,255,0.16)',
            }}
            transition={{ type: 'spring', stiffness: 320, damping: 28 }}
            className="relative flex h-10 items-center justify-center overflow-hidden rounded-b-[24px] border-x border-b border-white/[0.14] bg-[#121620]/95 px-5 backdrop-blur-xl"
          >
            {/* Subtle glowing rim under dome */}
            <div
              className={`pointer-events-none absolute inset-x-6 bottom-0 h-[1.5px] bg-gradient-to-r from-transparent via-[#bfdbfe] to-transparent transition-opacity duration-300 ${
                phase === 'intake' ? 'opacity-100' : 'opacity-45'
              }`}
            />

            <div className="flex items-center gap-2 whitespace-nowrap text-[12px] font-medium text-[#f5f7fa]">
              <span
                className={`h-2 w-2 rounded-full transition-colors ${
                  phase === 'received'
                    ? 'bg-[#34d399]'
                    : phase === 'intake'
                      ? 'animate-pulse bg-[#dbeafe]'
                      : 'bg-[#93c5fd]'
                }`}
              />
              <span>
                {phase === 'gliding' && 'Drop into Celestial Portal'}
                {phase === 'intake' && 'Receiving studio-reel.mov'}
                {phase === 'received' && 'Celestial Portal · Ready'}
              </span>
            </div>
          </motion.div>

          {/* Soft lunar halo blooming beneath dome during intake */}
          <motion.div
            animate={{
              opacity: phase === 'intake' ? 0.9 : phase === 'gliding' ? 0.45 : 0.2,
              scaleX: phase === 'intake' ? 1.15 : 0.9,
            }}
            transition={{ duration: 0.45 }}
            className="h-12 w-72 -translate-y-2 rounded-full bg-[radial-gradient(ellipse_at_top,rgba(191,219,254,0.28),transparent_72%)] blur-md"
          />
        </div>

        {/* Center Choreography Arena */}
        <div className="relative z-10 flex h-[calc(100%-32px)] flex-col items-center justify-center px-4">
          <AnimatePresence mode="wait">
            {phase === 'gliding' && (
              <motion.div
                key={`glide-${cycleId}`}
                initial={{ opacity: 0, y: 126, scale: 1 }}
                animate={{
                  opacity: [0, 1, 1, 0],
                  y: [126, 74, -46, -138],
                  scale: [0.97, 1, 0.94, 0.7],
                }}
                exit={{ opacity: 0 }}
                transition={{
                  duration: 1.32,
                  times: [0, 0.22, 0.72, 1],
                  ease: [0.22, 1, 0.36, 1],
                }}
                className="flex flex-col items-center"
              >
                {/* Floating dragged file capsule */}
                <div className="flex items-center gap-3 rounded-2xl border border-white/[0.15] bg-[#14171e]/95 px-3.5 py-2.5 shadow-[0_24px_56px_rgba(0,0,0,0.72),0_0_24px_rgba(147,197,253,0.16)] backdrop-blur-xl">
                  <div className="relative h-10 w-14 shrink-0 overflow-hidden rounded-lg border border-white/[0.1]">
                    <CinemaReelThumb />
                  </div>
                  <div className="text-left">
                    <div className="text-[13px] font-semibold text-[#f5f7fa]">
                      studio-reel.mov
                    </div>
                    <div className="mt-0.5 font-mono text-[11px] text-[#8b95a5]">
                      48.2 MB
                    </div>
                  </div>
                </div>
                <span className="mt-2.5 h-10 w-px bg-gradient-to-b from-[#bfdbfe]/55 to-transparent" />
              </motion.div>
            )}

            {phase === 'intake' && (
              <motion.div
                key={`intake-${cycleId}`}
                initial={{ opacity: 0, y: -64, scale: 0.92 }}
                animate={{ opacity: 1, y: -42, scale: 1 }}
                exit={{ opacity: 0, y: -24 }}
                transition={{ duration: 0.3, ease: [0.16, 1, 0.3, 1] }}
                className="w-full max-w-[300px] rounded-xl border border-white/[0.1] bg-[#14171e]/88 px-4 py-3 text-center shadow-[0_20px_50px_rgba(0,0,0,0.6)] backdrop-blur-xl"
              >
                <div className="text-[12px] font-medium text-[#d6dde8]">
                  Landing from Pixel 9 Pro
                </div>
                <div className="mt-2.5 h-1 overflow-hidden rounded-full bg-white/[0.08]">
                  <motion.div
                    initial={{ width: '14%' }}
                    animate={{ width: '100%' }}
                    transition={{ duration: 0.72, ease: [0.16, 1, 0.3, 1] }}
                    className="h-full rounded-full bg-gradient-to-r from-[#93c5fd] to-[#f5f7fa]"
                  />
                </div>
              </motion.div>
            )}

            {phase === 'received' && (
              <motion.div
                key={`received-${cycleId}`}
                initial={{ opacity: 0, y: -76, scale: 0.94 }}
                animate={{ opacity: 1, y: -18, scale: 1 }}
                exit={{ opacity: 0, y: -36, scale: 0.96 }}
                transition={{ type: 'spring', stiffness: 360, damping: 28 }}
                className="w-full max-w-[404px] rounded-2xl border border-white/[0.12] bg-[#14171e]/95 p-4 shadow-[0_28px_72px_rgba(0,0,0,0.78),inset_0_1px_0_rgba(255,255,255,0.09)] backdrop-blur-xl"
              >
                <div className="flex items-center gap-3.5">
                  {/* Rich miniature video thumbnail */}
                  <div className="relative h-[58px] w-[86px] shrink-0 overflow-hidden rounded-xl border border-white/[0.12]">
                    <CinemaReelThumb />
                    <span className="absolute inset-0 flex items-center justify-center bg-black/15">
                      <span className="flex h-6 w-6 items-center justify-center rounded-full bg-[#0b0d12]/75 text-[#f5f7fa] backdrop-blur-sm">
                        <Play className="ml-0.5 h-3 w-3 fill-current" />
                      </span>
                    </span>
                    <span className="absolute right-1 bottom-1 rounded bg-[#0b0d12]/80 px-1 py-0.5 font-mono text-[9px] text-[#f5f7fa]">
                      0:18
                    </span>
                  </div>

                  <div className="min-w-0 flex-1 text-left">
                    <div className="truncate text-[14px] font-semibold text-[#f5f7fa]">
                      studio-reel.mov
                    </div>
                    <div className="mt-0.5 text-[12px] text-[#8b95a5]">
                      48.2 MB · From Pixel 9 Pro
                    </div>
                    <div className="mt-1.5 inline-flex items-center gap-1.5 text-[11px] font-medium text-[#34d399]">
                      <Check className="h-3 w-3" />
                      <span>Saved to Vela/Videos</span>
                    </div>
                  </div>
                </div>

                {/* Working interactive Open and Folder buttons */}
                <div className="mt-4 flex items-center justify-between gap-3 border-t border-white/[0.07] pt-3">
                  <span className="truncate text-[11.5px] text-[#8b95a5]">
                    {cardFeedback ? (
                      <span className="inline-flex items-center gap-1.5 text-[#34d399]">
                        <Check className="h-3 w-3 shrink-0" />
                        {cardFeedback}
                      </span>
                    ) : (
                      'Ready on Studio Desktop'
                    )}
                  </span>

                  <div className="flex shrink-0 items-center gap-2">
                    <motion.button
                      type="button"
                      whileTap={{ scale: 0.96 }}
                      onClick={() => handleCardAction('Opened Vela/Videos')}
                      className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.09] bg-[#1a1e28] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.16] hover:bg-[#1e2330] hover:text-white"
                    >
                      <FolderOpen className="h-3.5 w-3.5 text-[#8b95a5]" />
                      Folder
                    </motion.button>
                    <motion.button
                      type="button"
                      whileTap={{ scale: 0.96 }}
                      onClick={() => handleCardAction('Opened studio-reel.mov')}
                      className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg bg-[#f5f7fa] px-3.5 py-1.5 text-[12px] font-semibold text-[#0b0d12] transition-colors hover:bg-white"
                    >
                      Open
                    </motion.button>
                  </div>
                </div>
              </motion.div>
            )}
          </AnimatePresence>
        </div>
      </div>

      {/* Quiet bottom stage controls */}
      <div className="mt-4 flex flex-wrap items-center justify-between gap-3 px-1">
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[12.5px]">
          {[
            { id: 'gliding' as const, label: '1. Drag to top edge' },
            { id: 'intake' as const, label: '2. Portal intake' },
            { id: 'received' as const, label: '3. Open or reveal' },
          ].map((step) => {
            const active = phase === step.id
            return (
              <span
                key={step.id}
                className={`inline-flex items-center gap-1.5 transition-colors ${
                  active ? 'font-medium text-[#f5f7fa]' : 'text-[#6d778a]'
                }`}
              >
                <span
                  className={`h-1.5 w-1.5 rounded-full ${
                    active ? 'bg-[#34d399]' : 'bg-white/15'
                  }`}
                />
                {step.label}
              </span>
            )
          })}
        </div>

        <button
          type="button"
          onClick={triggerReplay}
          className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.1] bg-[#14171e] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:bg-[#1e2330] hover:text-white"
        >
          <RotateCcw className="h-3.5 w-3.5 text-[#8b95a5]" />
          Replay sample
        </button>
      </div>
    </div>
  )
}

/* ============================================================================
 * 3. ANDROID QUICK BEAM MINI-GALLERY BOTTOM SHEET
 * ============================================================================ */

type AlbumFilter = 'All' | 'Photos' | 'Videos' | 'Camera' | 'Screenshots'

interface GalleryItem {
  id: string
  scene: ArtSceneId
  title: string
  duration?: string
  albums: Exclude<AlbumFilter, 'All'>[]
}

const GALLERY_ITEMS: GalleryItem[] = [
  {
    id: 'alpine',
    scene: 'alpine',
    title: 'Alpine Twilight',
    albums: ['Photos', 'Camera'],
  },
  {
    id: 'tokyo',
    scene: 'tokyo',
    title: 'Tokyo Rain',
    duration: '0:14',
    albums: ['Videos', 'Camera'],
  },
  {
    id: 'brutalist',
    scene: 'brutalist',
    title: 'Concrete Light',
    albums: ['Photos', 'Camera'],
  },
  {
    id: 'coast',
    scene: 'coast',
    title: 'Golden Coast',
    albums: ['Photos', 'Camera'],
  },
  {
    id: 'botanical',
    scene: 'botanical',
    title: 'Studio Leaf',
    albums: ['Photos'],
  },
  {
    id: 'nebula',
    scene: 'nebula',
    title: 'Night Skyline',
    duration: '0:42',
    albums: ['Videos', 'Camera'],
  },
  {
    id: 'trayshot',
    scene: 'trayshot',
    title: 'Tray Capture',
    albums: ['Screenshots'],
  },
  {
    id: 'desk',
    scene: 'desk',
    title: 'Desk Dusk',
    duration: '0:26',
    albums: ['Videos', 'Camera'],
  },
  {
    id: 'specshot',
    scene: 'specshot',
    title: 'Layout Spec',
    albums: ['Screenshots'],
  },
]

const ALBUM_CHIPS: AlbumFilter[] = [
  'All',
  'Photos',
  'Videos',
  'Camera',
  'Screenshots',
]

function InteractiveAndroidStage() {
  const [album, setAlbum] = useState<AlbumFilter>('All')
  const [selectMode, setSelectMode] = useState(true)
  const [selectedIds, setSelectedIds] = useState<string[]>([
    'alpine',
    'tokyo',
    'brutalist',
  ])
  const [sentMessage, setSentMessage] = useState<string | null>(null)

  useEffect(() => {
    if (!sentMessage) return
    const timer = window.setTimeout(() => setSentMessage(null), 2200)
    return () => window.clearTimeout(timer)
  }, [sentMessage])

  const visibleItems =
    album === 'All'
      ? GALLERY_ITEMS
      : GALLERY_ITEMS.filter((item) => item.albums.includes(album))

  const selectedItems = selectedIds
    .map((id) => GALLERY_ITEMS.find((item) => item.id === id))
    .filter((item): item is GalleryItem => Boolean(item))

  const handleTileTap = (item: GalleryItem) => {
    if (!selectMode) {
      setSentMessage(`Sent ${item.title} to Studio Desktop`)
      return
    }
    setSentMessage(null)
    setSelectedIds((prev) =>
      prev.includes(item.id)
        ? prev.filter((id) => id !== item.id)
        : [...prev, item.id],
    )
  }

  const handleToggleSelectMode = () => {
    setSentMessage(null)
    setSelectMode((prev) => !prev)
  }

  const handleSendStack = () => {
    if (!selectMode) {
      setSelectMode(true)
      return
    }
    if (selectedIds.length === 0) {
      const fallback = visibleItems[0]
      if (fallback) {
        setSelectedIds([fallback.id])
      }
      return
    }
    const count = selectedIds.length
    setSentMessage(
      `Sent ${count} ${count === 1 ? 'item' : 'items'} to Studio Desktop`,
    )
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: Android Quick Beam Bottom-Sheet Mockup */}
      <div className="mx-auto w-full max-w-[356px] lg:col-span-6">
        <div className="relative overflow-hidden rounded-[30px] border border-white/[0.1] bg-[#0c0f16] p-2.5 shadow-[0_24px_64px_rgba(0,0,0,0.72)]">
          {/* Status bar */}
          <div className="flex items-center justify-between px-3 pt-0.5 pb-2 font-mono text-[10.5px] text-[#6d778a]">
            <span>09:42</span>
            <span className="h-3.5 w-16 rounded-full bg-[#07090e]" />
            <span>5G · 94%</span>
          </div>

          {/* Faint dimmed app backdrop above sheet */}
          <div
            aria-hidden="true"
            className="mx-2 mb-2 flex items-center justify-between rounded-xl border border-white/[0.04] bg-[#121620]/55 px-3 py-2 opacity-55"
          >
            <div className="space-y-1">
              <div className="h-2 w-20 rounded-full bg-white/25" />
              <div className="h-1.5 w-32 rounded-full bg-white/12" />
            </div>
            <div className="h-5 w-5 rounded-full bg-white/10" />
          </div>

          {/* Obsidian Quick Beam Bottom Sheet */}
          <div className="rounded-[22px] border border-white/[0.09] bg-[#14171e] p-3 shadow-[inset_0_1px_0_rgba(255,255,255,0.07)]">
            {/* Drag handle */}
            <div className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-white/20" />

            {/* Sheet Header + Target Chip + Select Toggle */}
            <div className="flex items-center justify-between gap-2">
              <div className="flex min-w-0 items-center gap-2">
                <VelaLogo className="h-4 w-4 shrink-0 text-[#f5f7fa]" />
                <span className="inline-flex min-w-0 items-center gap-1.5 rounded-full border border-white/[0.08] bg-[#1a1e28] px-2.5 py-0.5 text-[11px] font-medium text-[#d6dde8]">
                  <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[#34d399]" />
                  <span className="truncate">Studio Desktop</span>
                </span>
              </div>

              <button
                type="button"
                onClick={handleToggleSelectMode}
                className={`shrink-0 cursor-pointer rounded-full px-2.5 py-1 text-[11px] font-medium transition-colors ${
                  selectMode
                    ? 'bg-[#f5f7fa] text-[#0b0d12]'
                    : 'border border-white/[0.09] bg-[#1a1e28] text-[#b4bece] hover:text-[#f5f7fa]'
                }`}
              >
                {selectMode ? 'Select: On' : 'Select'}
              </button>
            </div>

            {/* Album Filter Chips */}
            <div className="no-scrollbar mt-2.5 flex flex-nowrap gap-1 overflow-x-auto pb-0.5">
              {ALBUM_CHIPS.map((chip) => {
                const isActive = album === chip
                return (
                  <button
                    key={chip}
                    type="button"
                    onClick={() => setAlbum(chip)}
                    className={`shrink-0 cursor-pointer whitespace-nowrap rounded-full px-2.5 py-1 text-[11px] font-medium transition-colors ${
                      isActive
                        ? 'bg-[#f5f7fa] text-[#0b0d12]'
                        : 'bg-[#1a1e28] text-[#8b95a5] hover:text-[#f5f7fa]'
                    }`}
                  >
                    {chip}
                  </button>
                )
              })}
            </div>

            {/* Curated Artwork Grid */}
            <div className="thin-dark-scroll mt-2.5 grid h-[242px] grid-cols-3 content-start gap-1.5 overflow-y-auto pr-0.5">
              {visibleItems.map((item) => {
                const orderIndex = selectedIds.indexOf(item.id)
                const isPicked = selectMode && orderIndex !== -1
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => handleTileTap(item)}
                    aria-label={item.title}
                    className={`group relative aspect-square cursor-pointer overflow-hidden rounded-xl border transition-all ${
                      isPicked
                        ? 'border-[#f5f7fa] ring-1 ring-[#f5f7fa]/50'
                        : 'border-white/[0.08] hover:border-white/[0.22]'
                    }`}
                  >
                    <SceneArtwork
                      scene={item.scene}
                      className="h-full w-full transition-transform duration-300 group-hover:scale-[1.04]"
                    />

                    {/* Subtle edge vignette for legibility */}
                    <div className="pointer-events-none absolute inset-0 bg-gradient-to-t from-black/50 via-transparent to-black/20" />

                    {/* Pearl Numbered Selection Badge */}
                    {selectMode && (
                      <span className="absolute top-1.5 right-1.5 flex h-[18px] w-[18px] items-center justify-center rounded-full text-[10px] font-bold shadow-sm">
                        {isPicked ? (
                          <span className="flex h-[18px] w-[18px] items-center justify-center rounded-full bg-[#f5f7fa] text-[#0b0d12]">
                            {orderIndex + 1}
                          </span>
                        ) : (
                          <span className="h-[16px] w-[16px] rounded-full border border-white/45 bg-black/35" />
                        )}
                      </span>
                    )}

                    {/* Video Duration Pill */}
                    {item.duration && (
                      <span className="absolute right-1.5 bottom-1.5 inline-flex items-center gap-0.5 rounded-md bg-[#0b0d12]/80 px-1.5 py-0.5 font-mono text-[9.5px] font-medium text-[#f5f7fa] backdrop-blur-sm">
                        <Play className="h-2 w-2 fill-current" />
                        {item.duration}
                      </span>
                    )}
                  </button>
                )
              })}
            </div>

            {/* Bottom Live Stacked Preview Badge + Send CTA */}
            <div className="mt-3 flex items-center gap-2">
              {/* Live stacked thumbnail preview */}
              {selectMode && selectedItems.length > 0 && (
                <div
                  aria-label={`${selectedItems.length} items stacked`}
                  className="relative flex h-9 w-11 shrink-0 items-center justify-center"
                >
                  {selectedItems.slice(0, 3).map((item, idx) => (
                    <div
                      key={item.id}
                      style={{
                        transform: `translateX(${(idx - 1) * 4}px) rotate(${(idx - 1) * 7}deg)`,
                        zIndex: idx + 1,
                      }}
                      className="absolute h-7 w-7 overflow-hidden rounded-md border border-white/30 shadow-md"
                    >
                      <SceneArtwork scene={item.scene} />
                    </div>
                  ))}
                  <span className="absolute -top-1 -right-0.5 z-10 flex h-4 min-w-[16px] items-center justify-center rounded-full bg-[#f5f7fa] px-1 font-mono text-[9.5px] font-bold text-[#0b0d12] shadow">
                    {selectedItems.length}
                  </span>
                </div>
              )}

              <button
                type="button"
                onClick={handleSendStack}
                className={`flex flex-1 cursor-pointer items-center justify-center gap-1.5 rounded-xl py-2.5 text-[12px] font-semibold transition-colors ${
                  sentMessage
                    ? 'border border-[#34d399]/35 bg-[#34d399]/15 text-[#34d399]'
                    : selectMode && selectedIds.length > 0
                      ? 'bg-[#f5f7fa] text-[#0b0d12] hover:bg-white'
                      : 'border border-white/[0.1] bg-[#1a1e28] text-[#d6dde8] hover:bg-[#1e2330]'
                }`}
              >
                {sentMessage ? (
                  <>
                    <Check className="h-3.5 w-3.5" />
                    <span className="truncate px-1">{sentMessage}</span>
                  </>
                ) : !selectMode ? (
                  'Tap any tile to send now'
                ) : selectedIds.length > 0 ? (
                  `Send ${selectedIds.length} to Studio Desktop`
                ) : (
                  'Tap photos to select'
                )}
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Right: Natural End-User Explanation */}
      <div className="space-y-5 lg:col-span-6">
        <div>
          <h3 className="text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa]">
            Pick photos from any app. Send in one gesture.
          </h3>
          <p className="mt-2.5 text-[14.5px] leading-relaxed text-[#8b95a5]">
            Pull open the compact gallery sheet over whatever you are viewing on
            Android. Filter by album, tap photos or videos in the order you want
            them, and send the whole stack straight to{' '}
            <span className="text-[#d6dde8]">Studio Desktop</span>.
          </p>
        </div>

        <div className="obsidian-card divide-y divide-white/[0.06] rounded-xl">
          <div className="px-4 py-3.5">
            <div className="text-[13.5px] font-semibold text-[#f5f7fa]">
              Stays above your current screen
            </div>
            <p className="mt-1 text-[13px] leading-relaxed text-[#8b95a5]">
              Grab screenshots, camera shots, or clips without leaving chats,
              notes, or your browser.
            </p>
          </div>
          <div className="px-4 py-3.5">
            <div className="text-[13.5px] font-semibold text-[#f5f7fa]">
              Original quality over local Wi-Fi
            </div>
            <p className="mt-1 text-[13px] leading-relaxed text-[#8b95a5]">
              Photos and videos arrive untouched at full resolution with no
              re-encoding and no cloud upload.
            </p>
          </div>
        </div>
      </div>
    </div>
  )
}

/* ============================================================================
 * 4. PAIRING & QR (Browser Drop QR vs Direct Device Pairing)
 * ============================================================================ */

type PairingMode = 'qr' | 'touch' | 'network'

function InteractivePairingStage() {
  const [mode, setMode] = useState<PairingMode>('qr')
  const [copiedTarget, setCopiedTarget] = useState<'pin' | 'url' | null>(null)
  const [tapPaired, setTapPaired] = useState(false)
  const [activeRoute, setActiveRoute] = useState<'wifi' | 'tailscale'>('wifi')

  const isBrowserDrop = mode === 'qr'

  const handleCopy = (target: 'pin' | 'url', value: string) => {
    copyTextSafe(value)
    setCopiedTarget(target)
    window.setTimeout(() => {
      setCopiedTarget((prev) => (prev === target ? null : prev))
    }, 1600)
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: Mode Switcher + Natural Capability Cards */}
      <div className="space-y-3 lg:col-span-5">
        {/* Interactive Switcher: Browser Drop QR vs Direct Device Pairing */}
        <div
          role="tablist"
          aria-label="Connection methods"
          className="grid grid-cols-2 gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1"
        >
          <button
            type="button"
            role="tab"
            aria-selected={isBrowserDrop}
            onClick={() => setMode('qr')}
            className={`cursor-pointer rounded-lg px-2.5 py-1.5 text-[12px] font-medium transition-colors ${
              isBrowserDrop
                ? 'bg-[#1e2330] text-[#f5f7fa] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)]'
                : 'text-[#8b95a5] hover:text-[#d6dde8]'
            }`}
          >
            Browser Drop QR
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={!isBrowserDrop}
            onClick={() => setMode(mode === 'network' ? 'network' : 'touch')}
            className={`cursor-pointer rounded-lg px-2.5 py-1.5 text-[12px] font-medium transition-colors ${
              !isBrowserDrop
                ? 'bg-[#1e2330] text-[#f5f7fa] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)]'
                : 'text-[#8b95a5] hover:text-[#d6dde8]'
            }`}
          >
            Direct Device Pairing
          </button>
        </div>

        {/* Three natural end-user pairing cards */}
        <div className="space-y-2">
          {[
            {
              id: 'qr' as const,
              icon: QrCode,
              title: 'Scan from any browser',
              desc: 'Let iPhone, Mac, or any laptop send files on the same Wi-Fi without installing an app.',
            },
            {
              id: 'touch' as const,
              icon: Smartphone,
              title: 'Tap two phones together',
              desc: 'Hold two phones back-to-back to pair privately in a second with no codes to type.',
            },
            {
              id: 'network' as const,
              icon: Wifi,
              title: 'Works on Wi-Fi or Tailscale',
              desc: 'Send at full speed at home, or stay connected across networks with Tailscale.',
            },
          ].map((item) => {
            const Icon = item.icon
            const active = mode === item.id
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setMode(item.id)}
                className={`flex w-full cursor-pointer items-start gap-3 rounded-xl border p-3.5 text-left transition-colors ${
                  active
                    ? 'border-white/[0.14] bg-[#1e2330]'
                    : 'border-white/[0.06] bg-[#14171e]/75 hover:border-white/[0.11]'
                }`}
              >
                <Icon
                  className={`mt-0.5 h-4 w-4 shrink-0 ${
                    active ? 'text-[#f5f7fa]' : 'text-[#6d778a]'
                  }`}
                />
                <div>
                  <div className="text-[13.5px] font-semibold text-[#f5f7fa]">
                    {item.title}
                  </div>
                  <p className="mt-0.5 text-[12.5px] leading-relaxed text-[#8b95a5]">
                    {item.desc}
                  </p>
                </div>
              </button>
            )
          })}
        </div>
      </div>

      {/* Right: Interactive Visual Surface */}
      <div className="lg:col-span-7">
        <div className="obsidian-panel flex min-h-[364px] flex-col items-center justify-center rounded-2xl p-6 text-center">
          <AnimatePresence mode="wait">
            {mode === 'qr' && (
              <motion.div
                key="qr-panel"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18 }}
                className="flex w-full max-w-md flex-col items-center"
              >
                {/* Clean Scannable-Style Vector QR Card */}
                <div className="rounded-2xl bg-[#f5f7fa] p-3.5 shadow-[0_16px_40px_rgba(0,0,0,0.48)]">
                  <svg
                    viewBox="0 0 25 25"
                    className="h-32 w-32 text-[#0b0d12]"
                    fill="currentColor"
                    aria-hidden="true"
                  >
                    {/* Finder patterns */}
                    <path d="M0 0h7v7H0V0zm1 1v5h5V1H1zm1 1h3v3H2V2zm16-2h7v7h-7V0zm1 1v5h5V1h-5zm1 1h3v3h-3V2zM0 18h7v7H0v-7zm1 1v5h5v-5H1zm1 1h3v3H2v-3z" />
                    {/* Timing & data modules */}
                    <path d="M9 1h2v2H9V1zm3 0h1v3h-1V1zm2 1h2v2h-2V2zM9 5h3v1H9V5zm5 0h2v2h-2V5zM1 9h2v2H1V9zm3 0h3v1H4V9zm5-1h2v3H9V8zm3 1h3v2h-3V9zm4-1h2v2h-2V8zm3 1h3v2h-3V9zm4 0h1v3h-1V9zM1 12h3v2H1v-2zm4 1h2v2H5v-2zm3-1h2v3H8v-3zm3 1h2v2h-2v-2zm3-1h3v2h-3v-2zm4 1h2v3h-2v-3zm3-1h3v2h-3v-2zM1 15h2v2H1v-2zm4 1h2v1H5v-1zm4-1h2v2H9v-2zm3 1h3v2h-3v-2zm4-1h2v2h-2v-2zm4 1h3v2h-3v-2zM9 19h2v2H9v-2zm3 0h2v3h-2v-3zm3 1h2v2h-2v-2zm3-1h3v2h-3v-2zm4 1h2v3h-2v-3zM9 22h3v2H9v-2zm5 1h2v2h-2v-2zm3-1h2v3h-2v-3zm3 1h2v2h-2v-2z" />
                  </svg>
                </div>

                <div className="mt-4 text-[14.5px] font-semibold text-[#f5f7fa]">
                  Scan from any browser
                </div>
                <p className="mt-1 text-[12.5px] text-[#8b95a5]">
                  Works on iPhone, Mac, Windows, or Linux with nothing to install.
                </p>

                {/* PIN + URL row */}
                <div className="mt-4 flex w-full flex-col gap-2 sm:flex-row sm:items-center sm:justify-center">
                  <button
                    type="button"
                    onClick={() => handleCopy('pin', '482 910')}
                    className="inline-flex cursor-pointer items-center justify-center gap-2 rounded-xl border border-white/[0.09] bg-[#1a1e28] px-3 py-2 text-[12px] transition-colors hover:border-white/[0.18]"
                  >
                    <span className="text-[#8b95a5]">PIN</span>
                    <span className="font-mono font-semibold tracking-[0.12em] text-[#f5f7fa]">
                      482 910
                    </span>
                    {copiedTarget === 'pin' ? (
                      <Check className="h-3.5 w-3.5 text-[#34d399]" />
                    ) : (
                      <Copy className="h-3.5 w-3.5 text-[#6d778a]" />
                    )}
                  </button>

                  <button
                    type="button"
                    onClick={() =>
                      handleCopy('url', 'http://192.168.1.24:3102/drop')
                    }
                    className="inline-flex cursor-pointer items-center justify-center gap-2 rounded-xl border border-white/[0.09] bg-[#1a1e28] px-3 py-2 font-mono text-[11.5px] text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:text-white"
                  >
                    <span className="truncate">
                      http://192.168.1.24:3102/drop
                    </span>
                    {copiedTarget === 'url' ? (
                      <Check className="h-3.5 w-3.5 shrink-0 text-[#34d399]" />
                    ) : (
                      <Copy className="h-3.5 w-3.5 shrink-0 text-[#6d778a]" />
                    )}
                  </button>
                </div>
              </motion.div>
            )}

            {mode === 'touch' && (
              <motion.div
                key="touch-panel"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18 }}
                className="flex w-full max-w-sm flex-col items-center"
              >
                {/* Proximity touch visual */}
                <div className="relative flex h-36 w-full items-center justify-center">
                  {/* Concentric proximity wave rings */}
                  <motion.span
                    animate={{
                      scale: tapPaired ? [0.85, 1.35] : [0.9, 1.18, 0.9],
                      opacity: tapPaired ? [0.65, 0] : [0.3, 0.1, 0.3],
                    }}
                    transition={{
                      duration: tapPaired ? 1.2 : 2.6,
                      repeat: Infinity,
                      ease: 'easeOut',
                    }}
                    className={`pointer-events-none absolute h-24 w-24 rounded-full border ${
                      tapPaired
                        ? 'border-[#34d399]/60'
                        : 'border-[#93c5fd]/35'
                    }`}
                  />
                  <span className="pointer-events-none absolute h-32 w-32 rounded-full border border-white/[0.06]" />

                  {/* Two minimal phone silhouettes */}
                  <motion.div
                    animate={{ x: tapPaired ? 8 : -16, rotate: tapPaired ? -4 : -9 }}
                    transition={{ type: 'spring', stiffness: 280, damping: 24 }}
                    className="relative z-10 flex h-24 w-14 flex-col items-center justify-between rounded-2xl border border-white/[0.15] bg-[#1a1e28] p-2 shadow-xl"
                  >
                    <span className="h-1 w-5 rounded-full bg-white/20" />
                    <VelaLogo className="h-4 w-4 text-[#f5f7fa]" />
                    <span className="text-[8.5px] text-[#8b95a5]">Pixel 9</span>
                  </motion.div>

                  <motion.div
                    animate={{ x: tapPaired ? -8 : 16, rotate: tapPaired ? 4 : 9 }}
                    transition={{ type: 'spring', stiffness: 280, damping: 24 }}
                    className="relative z-10 flex h-24 w-14 flex-col items-center justify-between rounded-2xl border border-white/[0.15] bg-[#1e2330] p-2 shadow-xl"
                  >
                    <span className="h-1 w-5 rounded-full bg-white/20" />
                    <VelaLogo className="h-4 w-4 text-[#f5f7fa]" />
                    <span className="text-[8.5px] text-[#8b95a5]">Galaxy</span>
                  </motion.div>
                </div>

                <div className="mt-2 text-[15px] font-semibold text-[#f5f7fa]">
                  Tap two phones together
                </div>
                <p className="mt-1.5 text-[13px] leading-relaxed text-[#8b95a5]">
                  Bring the backs of two phones close to exchange private
                  pairing keys automatically. Ready to send right away.
                </p>

                <div className="mt-4 flex items-center gap-2.5">
                  <button
                    type="button"
                    onClick={() => setTapPaired((prev) => !prev)}
                    className={`inline-flex cursor-pointer items-center gap-1.5 rounded-xl px-4 py-2 text-[12.5px] font-semibold transition-colors ${
                      tapPaired
                        ? 'border border-[#34d399]/35 bg-[#34d399]/15 text-[#34d399]'
                        : 'bg-[#f5f7fa] text-[#0b0d12] hover:bg-white'
                    }`}
                  >
                    {tapPaired ? (
                      <>
                        <Check className="h-3.5 w-3.5" />
                        Paired Pixel 9 Pro &amp; Galaxy S25
                      </>
                    ) : (
                      'Simulate phone tap'
                    )}
                  </button>
                </div>
              </motion.div>
            )}

            {mode === 'network' && (
              <motion.div
                key="network-panel"
                initial={{ opacity: 0, y: 6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -6 }}
                transition={{ duration: 0.18 }}
                className="w-full max-w-md space-y-4 text-left"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <div className="text-[14.5px] font-semibold text-[#f5f7fa]">
                      Works on Wi-Fi or Tailscale
                    </div>
                    <div className="text-[12px] text-[#8b95a5]">
                      Automatic route selection between home and away
                    </div>
                  </div>

                  <div className="inline-flex rounded-lg border border-white/[0.08] bg-[#1a1e28] p-0.5 text-[11.5px]">
                    <button
                      type="button"
                      onClick={() => setActiveRoute('wifi')}
                      className={`cursor-pointer rounded-md px-2.5 py-1 font-medium transition-colors ${
                        activeRoute === 'wifi'
                          ? 'bg-[#2a3142] text-[#f5f7fa]'
                          : 'text-[#8b95a5] hover:text-[#f5f7fa]'
                      }`}
                    >
                      Wi-Fi
                    </button>
                    <button
                      type="button"
                      onClick={() => setActiveRoute('tailscale')}
                      className={`cursor-pointer rounded-md px-2.5 py-1 font-medium transition-colors ${
                        activeRoute === 'tailscale'
                          ? 'bg-[#2a3142] text-[#f5f7fa]'
                          : 'text-[#8b95a5] hover:text-[#f5f7fa]'
                      }`}
                    >
                      Tailscale
                    </button>
                  </div>
                </div>

                <div className="obsidian-subsurface divide-y divide-white/[0.06] rounded-xl text-[13px]">
                  <div
                    className={`flex items-center justify-between px-3.5 py-3 transition-colors ${
                      activeRoute === 'wifi' ? 'bg-[#1e2330]/90' : ''
                    }`}
                  >
                    <div className="flex items-center gap-2.5">
                      <Wifi
                        className={`h-4 w-4 ${
                          activeRoute === 'wifi'
                            ? 'text-[#34d399]'
                            : 'text-[#6d778a]'
                        }`}
                      />
                      <div>
                        <div className="font-medium text-[#f5f7fa]">
                          Home Wi-Fi
                        </div>
                        <div className="text-[11px] text-[#8b95a5]">
                          Direct local connection
                        </div>
                      </div>
                    </div>
                    <span className="font-mono text-[12px] text-[#d6dde8]">
                      192.168.1.24
                    </span>
                  </div>

                  <div
                    className={`flex items-center justify-between px-3.5 py-3 transition-colors ${
                      activeRoute === 'tailscale' ? 'bg-[#1e2330]/90' : ''
                    }`}
                  >
                    <div className="flex items-center gap-2.5">
                      <Globe
                        className={`h-4 w-4 ${
                          activeRoute === 'tailscale'
                            ? 'text-[#34d399]'
                            : 'text-[#6d778a]'
                        }`}
                      />
                      <div>
                        <div className="font-medium text-[#f5f7fa]">
                          Tailscale
                        </div>
                        <div className="text-[11px] text-[#8b95a5]">
                          Encrypted remote route
                        </div>
                      </div>
                    </div>
                    <span className="font-mono text-[12px] text-[#d6dde8]">
                      100.64.0.12
                    </span>
                  </div>
                </div>

                <div className="flex items-center justify-between rounded-xl border border-white/[0.07] bg-[#101319] px-3.5 py-2.5 text-[12px]">
                  <span className="inline-flex items-center gap-2 text-[#d6dde8]">
                    <span className="h-2 w-2 rounded-full bg-[#34d399]" />
                    Studio Desktop to Pixel 9 Pro
                  </span>
                  <span className="font-mono text-[11px] text-[#34d399]">
                    {activeRoute === 'wifi'
                      ? 'Active on 192.168.1.24'
                      : 'Active on 100.64.0.12'}
                  </span>
                </div>
              </motion.div>
            )}
          </AnimatePresence>
        </div>
      </div>
    </div>
  )
}
