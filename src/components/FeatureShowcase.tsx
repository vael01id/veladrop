import { useEffect, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  ArrowLeft,
  ArrowUp,
  Check,
  ChevronRight,
  Clipboard,
  Copy,
  FileArchive,
  FileImage,
  FileText,
  Folder,
  FolderOpen,
  Image,
  Laptop,
  Nfc,
  QrCode,
  Radio,
  Search,
  Settings,
  Smartphone,
  Sparkles,
  Upload,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import { VelaLogo } from './VelaLogo'

interface FeatureShowcaseProps {
  version: string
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
    subtitle: 'Keyboard-first command palette in 5 MB RAM',
    icon: Laptop,
  },
  {
    id: 'portal',
    label: 'Celestial Portal',
    subtitle: '0ms native top-edge file drop & incoming card',
    icon: Sparkles,
  },
  {
    id: 'android',
    label: 'Mini-Gallery',
    subtitle: 'Android edge sheet with album chips & stack drag',
    icon: Smartphone,
  },
  {
    id: 'pairing',
    label: 'Pairing & QR',
    subtitle: 'BLE, NFC HCE, Tailscale mesh & browser Web Drop',
    icon: QrCode,
  },
]

export function FeatureShowcase({ version }: FeatureShowcaseProps) {
  const [activeTab, setActiveTab] = useState<StageTabId>('tray')
  const currentTab = STAGE_TABS.find((t) => t.id === activeTab) ?? STAGE_TABS[0]

  return (
    <div className="mx-auto w-full">
      {/* Raycast-style segmented mode bar */}
      <div className="mb-5 flex flex-col items-start justify-between gap-4 lg:flex-row lg:items-center">
        <div className="min-w-0">
          <p className="font-mono text-[11px] uppercase tracking-[0.14em] text-[#6d778a]">
            Interactive Preview
          </p>
          <p className="mt-0.5 truncate text-[14px] text-[#9aa4b5]">
            {currentTab.subtitle}
          </p>
        </div>

        <div
          role="tablist"
          aria-label="Vela product surfaces"
          className="inline-flex shrink-0 flex-wrap items-center gap-1 rounded-xl border border-white/[0.08] bg-[#14171e] p-1 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)] sm:flex-nowrap"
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
                    transition={{ type: 'spring', stiffness: 450, damping: 34 }}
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
                  {tab.label}
                </span>
              </button>
            )
          })}
        </div>
      </div>

      {/* Main Obsidian Hardware Frame — fixed height on desktop so switching tabs never shifts layout */}
      <div className="stage-grid-bg relative flex flex-col justify-center overflow-hidden rounded-[22px] border border-white/[0.09] p-4 shadow-[0_32px_90px_rgba(0,0,0,0.72),inset_0_1px_0_rgba(255,255,255,0.08)] sm:p-8 lg:min-h-[578px]">
        <AnimatePresence mode="wait">
          <motion.div
            key={activeTab}
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -8 }}
            transition={{ duration: 0.22, ease: [0.16, 1, 0.3, 1] }}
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
 * 1. PIXEL-FAITHFUL INTERACTIVE VELA v2.1 DESKTOP TRAY (Main + Settings + Ctrl+K)
 * ============================================================================ */

interface MockDevice {
  id: string
  name: string
  kind: 'phone' | 'laptop'
  status: 'LAN' | 'Offline'
  portal?: boolean
}

const PAIRED_DEVICES: MockDevice[] = [
  { id: 'pixel', name: 'Pixel 9 Pro', kind: 'phone', status: 'LAN', portal: true },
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
        checked
          ? 'bg-[#f5f7fa]'
          : 'border border-white/[0.08] bg-[#252b38]'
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
  const [view, setView] = useState<'main' | 'settings'>('main')
  const [actionsOpen, setActionsOpen] = useState(false)
  const [everyoneOn, setEveryoneOn] = useState(false)
  const [pairedNearby, setPairedNearby] = useState(false)
  const [copiedIp, setCopiedIp] = useState(false)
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

  const allPaired: MockDevice[] = pairedNearby
    ? [
        ...PAIRED_DEVICES,
        { id: 'galaxy', name: 'Galaxy S25', kind: 'phone', status: 'LAN' },
      ]
    : PAIRED_DEVICES

  const q = query.trim().toLowerCase()
  const filteredPaired = allPaired.filter((d) =>
    d.name.toLowerCase().includes(q),
  )
  const showNearby = !pairedNearby && ('galaxy s25'.includes(q) || q === '')
  const activeDevice =
    allPaired.find((d) => d.id === selectedId && d.status === 'LAN') ??
    allPaired[0]

  const triggerToast = (msg: string) => {
    setToast(msg)
    setActionsOpen(false)
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: Live Interactive Tray Window */}
      <div className="mx-auto w-full max-w-[392px] lg:col-span-6">
        <div className="obsidian-panel relative flex h-[512px] flex-col overflow-hidden rounded-2xl text-left">
          {view === 'main' ? (
            <>
              {/* Top Command / Drop Bar */}
              <div className="flex items-center gap-2.5 border-b border-white/[0.08] px-4 py-3">
                <VelaLogo className="h-[18px] w-[18px] shrink-0 text-[#f5f7fa]" />
                <input
                  type="text"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder="Drop files or search devices..."
                  className="w-full bg-transparent text-[13.5px] text-[#f5f7fa] placeholder-[#6f7a8c] outline-none"
                />
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    onClick={() => triggerToast('Web Drop QR ready on LAN :3112')}
                    title="Web Drop / QR"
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
                  <div className="space-y-1">
                    {filteredPaired.map((device) => {
                      const isOnline = device.status === 'LAN'
                      const isSelected = selectedId === device.id && isOnline
                      const Icon = device.kind === 'phone' ? Smartphone : Laptop
                      return (
                        <button
                          key={device.id}
                          type="button"
                          onClick={() => isOnline && setSelectedId(device.id)}
                          className={`flex w-full items-center justify-between rounded-[10px] px-2.5 py-2 text-left transition-colors ${
                            isSelected
                              ? 'bg-[#1e2330] text-[#f5f7fa]'
                              : isOnline
                                ? 'cursor-pointer text-[#d6dde8] hover:bg-white/[0.04]'
                                : 'cursor-default opacity-45'
                          }`}
                        >
                          <div className="flex items-center gap-2.5">
                            <Icon className="h-4 w-4 shrink-0 text-[#9aa4b5]" />
                            <div>
                              <div className="text-[13px] font-medium leading-tight">
                                {device.name}
                              </div>
                              {isOnline && (
                                <div className="mt-0.5 flex items-center gap-1.5 text-[11px] text-[#8b95a5]">
                                  <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
                                  <span>LAN</span>
                                </div>
                              )}
                            </div>
                          </div>

                          {isOnline ? (
                            device.portal && (
                              <span className="rounded-md border border-white/[0.08] bg-[#282f40] px-2 py-0.5 text-[11px] font-medium text-[#d6dde8]">
                                Portal
                              </span>
                            )
                          ) : (
                            <span className="text-[11.5px] text-[#6d778a]">
                              Offline
                            </span>
                          )}
                        </button>
                      )
                    })}
                  </div>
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
                          setPairedNearby(true)
                          setSelectedId('galaxy')
                          triggerToast('Paired Galaxy S25 over TLS 1.3')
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
                        triggerToast(`Sending files to ${activeDevice.name}…`)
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
                        triggerToast(`Clipboard beamed to ${activeDevice.name}`)
                      }
                      className="flex w-full cursor-pointer items-center justify-between rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Clipboard className="h-3.5 w-3.5 text-[#8b95a5]" />
                        Send Clipboard
                      </span>
                      <span className="flex items-center gap-1">
                        <kbd className="kbd-cap">Ctrl</kbd>
                        <kbd className="kbd-cap">⇧</kbd>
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
                    className="absolute right-3 bottom-12 z-20 w-52 rounded-xl border border-white/[0.12] bg-[#1a1e28] p-1.5 shadow-[0_18px_40px_rgba(0,0,0,0.75)]"
                  >
                    {[
                      'Set as Portal Target',
                      'Send Folder…',
                      'Web Drop / QR',
                      'Connect by IP / Tailscale',
                    ].map((action) => (
                      <button
                        key={action}
                        type="button"
                        onClick={() => triggerToast(action)}
                        className="flex w-full cursor-pointer items-center rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[#e5eaf2] transition-colors hover:bg-[#252c3c]"
                      >
                        {action}
                      </button>
                    ))}
                  </motion.div>
                )}
              </AnimatePresence>

              {/* Pinned Raycast Action Footer */}
              <div className="flex items-center justify-between border-t border-white/[0.08] bg-[#101319] px-3.5 py-2.5">
                <div className="flex items-center gap-2">
                  <span className="text-[11.5px] text-[#8b95a5]">
                    Everyone (10m)
                  </span>
                  <ToggleSwitch
                    checked={everyoneOn}
                    onChange={() => {
                      const next = !everyoneOn
                      setEveryoneOn(next)
                      triggerToast(
                        next
                          ? 'Guest mode active for 10 minutes'
                          : 'Guest mode disabled',
                      )
                    }}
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
                    className="inline-flex cursor-pointer items-center gap-1.5 text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
                  >
                    Actions
                    <kbd className="kbd-cap">Ctrl</kbd>
                    <kbd className="kbd-cap">K</kbd>
                  </button>
                </div>
              </div>
            </>
          ) : (
            /* SETTINGS VIEW */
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
                        Sync copied text &amp; images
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
                        onClick={() => {
                          setCopiedIp(true)
                          window.setTimeout(() => setCopiedIp(false), 1600)
                        }}
                        className="inline-flex cursor-pointer items-center gap-1.5 font-mono text-[#d6dde8] hover:text-white"
                      >
                        100.64.0.12
                        {copiedIp ? (
                          <Check className="h-3.5 w-3.5 text-[#34d399]" />
                        ) : (
                          <Copy className="h-3.5 w-3.5 text-[#6d778a]" />
                        )}
                      </button>
                    </div>
                    <div className="flex items-center justify-between px-3.5 py-2.5">
                      <span className="text-[#d6dde8]">Connect Manually</span>
                      <span className="inline-flex items-center gap-1 text-[#8b95a5]">
                        QR / IP <ChevronRight className="h-3.5 w-3.5" />
                      </span>
                    </div>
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

      {/* Right: Interactive Guide + Keyboard Shortcuts */}
      <div className="space-y-5 lg:col-span-6">
        <div>
          <span className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.08] bg-[#14171e] px-2.5 py-1 font-mono text-[11px] text-[#8b95a5]">
            <Search className="h-3 w-3" />
            Try clicking inside the tray
          </span>
          <h3 className="mt-3 text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa]">
            Zero bloat. Pure command-palette speed.
          </h3>
          <p className="mt-2 text-[14.5px] leading-relaxed text-[#8b95a5]">
            Type to filter paired devices, toggle{' '}
            <span className="text-[#d6dde8]">Everyone (10m)</span>, open{' '}
            <span className="text-[#d6dde8]">Actions</span>, or inspect{' '}
            <span className="text-[#d6dde8]">Settings</span>. When closed, the
            WebView tears down completely — leaving zero idle browser processes.
          </p>
        </div>

        <div className="obsidian-card divide-y divide-white/[0.06] rounded-xl text-[13px]">
          {[
            { label: 'Navigate devices & actions', keys: ['↑', '↓'] },
            { label: 'Send files / pair selected', keys: ['↵'] },
            { label: 'Push clipboard immediately', keys: ['Ctrl', '⇧', 'V'] },
            { label: 'Open contextual actions', keys: ['Ctrl', 'K'] },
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
 * 2. CELESTIAL DRAG-TO-PORTAL INTERACTIVE SIMULATION
 * ============================================================================ */

interface SamplePayload {
  id: string
  name: string
  size: string
  speed: string
  icon: LucideIcon
}

const SAMPLE_FILES: SamplePayload[] = [
  { id: 'clip', name: 'launch-reel-4k.mp4', size: '184.2 MB', speed: '1.18 Gbps', icon: FileArchive },
  { id: 'shot', name: 'ui-showcase.png', size: '6.4 MB', speed: '940 Mbps', icon: FileImage },
  { id: 'doc', name: 'architecture-spec.pdf', size: '12.1 MB', speed: '1.05 Gbps', icon: FileText },
]

function InteractivePortalStage() {
  const [phase, setPhase] = useState<'idle' | 'beaming' | 'landed'>('landed')
  const [activeFile, setActiveFile] = useState<SamplePayload>(SAMPLE_FILES[0])
  const [progress, setProgress] = useState(100)

  const triggerBeam = (file: SamplePayload) => {
    setActiveFile(file)
    setPhase('beaming')
    setProgress(18)
  }

  useEffect(() => {
    if (phase !== 'beaming') return
    const t1 = window.setTimeout(() => setProgress(64), 260)
    const t2 = window.setTimeout(() => setProgress(100), 620)
    const t3 = window.setTimeout(() => setPhase('landed'), 920)
    return () => {
      window.clearTimeout(t1)
      window.clearTimeout(t2)
      window.clearTimeout(t3)
    }
  }, [phase])

  return (
    <div className="space-y-6">
      {/* Simulated Top-Edge Monitor Frame */}
      <div className="relative flex min-h-[340px] flex-col items-center justify-between overflow-hidden rounded-2xl border border-white/[0.08] bg-[#0b0d12] px-4 pt-0 pb-6">
        {/* Top-Edge Celestial Portal Arc */}
        <div className="relative flex w-full flex-col items-center">
          <motion.div
            animate={{
              width: phase === 'beaming' ? 320 : 272,
              opacity: phase === 'beaming' ? 1 : 0.88,
            }}
            transition={{ type: 'spring', stiffness: 320, damping: 28 }}
            className="flex h-10 items-center justify-center rounded-b-2xl border-x border-b border-white/[0.14] bg-[#14171e] px-4 shadow-[0_12px_42px_rgba(147,197,253,0.22)]"
          >
            <div className="flex items-center gap-2 whitespace-nowrap text-[12px] font-medium text-[#f5f7fa]">
              <span
                className={`h-2 w-2 rounded-full ${
                  phase === 'beaming'
                    ? 'animate-ping bg-[#93c5fd]'
                    : 'bg-[#34d399]'
                }`}
              />
              <span>
                {phase === 'beaming'
                  ? 'Beaming to Pixel 9 Pro…'
                  : 'Celestial Portal · Top Edge Ready'}
              </span>
            </div>
          </motion.div>

          {/* Subtle luminous horizon line */}
          <div className="h-px w-64 bg-gradient-to-r from-transparent via-[#93c5fd]/60 to-transparent" />
        </div>

        {/* Incoming / Outgoing Floating Capsule Card */}
        <div className="my-6 w-full max-w-[380px]">
          <motion.div
            key={`${activeFile.id}-${phase}`}
            initial={{ opacity: 0, y: -14, scale: 0.96 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            transition={{ type: 'spring', stiffness: 380, damping: 30 }}
            className="obsidian-panel rounded-2xl p-4"
          >
            <div className="flex items-start justify-between gap-3">
              <div className="flex items-center gap-3">
                <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-[#1e2330] text-[#f5f7fa]">
                  <activeFile.icon className="h-5 w-5" />
                </div>
                <div>
                  <div className="text-[13.5px] font-semibold text-[#f5f7fa]">
                    {activeFile.name}
                  </div>
                  <div className="mt-0.5 flex items-center gap-1.5 font-mono text-[11px] text-[#8b95a5]">
                    <span>{activeFile.size}</span>
                    <span>·</span>
                    <span>
                      {phase === 'beaming'
                        ? activeFile.speed
                        : 'Saved to Vela/Videos'}
                    </span>
                  </div>
                </div>
              </div>

              <span className="rounded-md border border-white/[0.08] bg-[#1a1e28] px-2 py-0.5 font-mono text-[10.5px] text-[#34d399]">
                {phase === 'beaming' ? `${progress}%` : 'Done'}
              </span>
            </div>

            {/* Progress Track */}
            <div className="mt-3.5 h-1 overflow-hidden rounded-full bg-white/[0.06]">
              <motion.div
                animate={{ width: `${progress}%` }}
                transition={{ duration: 0.28, ease: 'easeOut' }}
                className="h-full rounded-full bg-[#f5f7fa]"
              />
            </div>

            {/* Action Row */}
            <div className="mt-3.5 flex items-center justify-between">
              <span className="text-[11.5px] text-[#6d778a]">
                Pixel 9 Pro → Studio Desktop
              </span>
              <div className="flex items-center gap-1.5">
                <span className="inline-flex items-center gap-1 rounded-lg border border-white/[0.08] bg-[#1a1e28] px-2.5 py-1 text-[11.5px] font-medium text-[#d6dde8]">
                  <FolderOpen className="h-3 w-3" />
                  Folder
                </span>
                <span className="inline-flex items-center gap-1 rounded-lg bg-[#f5f7fa] px-2.5 py-1 text-[11.5px] font-semibold text-[#0b0d12]">
                  Open
                </span>
              </div>
            </div>
          </motion.div>
        </div>

        {/* Click any sample payload to simulate dragging into the portal */}
        <div className="flex flex-wrap items-center justify-center gap-2">
          {SAMPLE_FILES.map((file) => {
            const Icon = file.icon
            const isSelected = activeFile.id === file.id
            return (
              <button
                key={file.id}
                type="button"
                onClick={() => triggerBeam(file)}
                className={`inline-flex cursor-pointer items-center gap-2 rounded-xl border px-3 py-1.5 text-[12px] font-medium transition-colors ${
                  isSelected
                    ? 'border-white/[0.18] bg-[#1e2330] text-[#f5f7fa]'
                    : 'border-white/[0.07] bg-[#14171e] text-[#8b95a5] hover:border-white/[0.14] hover:text-[#f5f7fa]'
                }`}
              >
                <Icon className="h-3.5 w-3.5" />
                <span>{file.name}</span>
                <ArrowUp className="h-3 w-3 text-[#6d778a]" />
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )
}

/* ============================================================================
 * 3. ANDROID v2.1 QUICK BEAM MINI-GALLERY OVERLAY
 * ============================================================================ */

interface GalleryThumb {
  id: string
  album: 'Camera' | 'Screenshots' | 'Videos'
  label: string
  duration?: string
  shade: string
}

const GALLERY_ITEMS: GalleryThumb[] = [
  { id: 'g1', album: 'Camera', label: 'IMG_4021', shade: 'from-[#283246] to-[#161b26]' },
  { id: 'g2', album: 'Videos', label: 'VID_0912', duration: '0:42', shade: 'from-[#202a3d] to-[#121722]' },
  { id: 'g3', album: 'Screenshots', label: 'Tray_v2.1', shade: 'from-[#252c3b] to-[#141822]' },
  { id: 'g4', album: 'Camera', label: 'IMG_3988', shade: 'from-[#2c3445] to-[#151923]' },
  { id: 'g5', album: 'Screenshots', label: 'Spec_04', shade: 'from-[#222938] to-[#131721]' },
  { id: 'g6', album: 'Videos', label: 'VID_0884', duration: '1:16', shade: 'from-[#273144] to-[#141822]' },
]

function InteractiveAndroidStage() {
  const [album, setAlbum] = useState<'All' | 'Camera' | 'Screenshots' | 'Videos'>('All')
  const [selected, setSelected] = useState<string[]>(['g1', 'g3'])
  const [sentNotice, setSentNotice] = useState(false)

  const visible =
    album === 'All'
      ? GALLERY_ITEMS
      : GALLERY_ITEMS.filter((item) => item.album === album)

  const toggleItem = (id: string) => {
    setSelected((prev) =>
      prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id],
    )
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: Android Phone Frame */}
      <div className="mx-auto w-full max-w-[330px] lg:col-span-5">
        <div className="obsidian-panel relative overflow-hidden rounded-[28px] p-3.5">
          {/* Status bar + top portal drop hint */}
          <div className="mb-3 flex items-center justify-between px-2 font-mono text-[10.5px] text-[#6d778a]">
            <span>08:06</span>
            <span className="h-3.5 w-16 rounded-full bg-[#0b0d12]" />
            <span>5G · 92%</span>
          </div>

          {/* Quick Beam Mini-Gallery Overlay Sheet */}
          <div className="rounded-2xl border border-white/[0.08] bg-[#101319] p-3">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <VelaLogo className="h-4 w-4 text-[#f5f7fa]" />
                <span className="text-[13px] font-semibold text-[#f5f7fa]">
                  Quick Beam
                </span>
              </div>
              <span className="rounded-md bg-[#1e2330] px-2 py-0.5 font-mono text-[10.5px] text-[#b4bece]">
                {selected.length} selected
              </span>
            </div>

            {/* Album Filter Chips */}
            <div className="mt-3 flex flex-wrap gap-1">
              {(['All', 'Camera', 'Videos', 'Screenshots'] as const).map((chip) => (
                <button
                  key={chip}
                  type="button"
                  onClick={() => setAlbum(chip)}
                  className={`cursor-pointer rounded-full px-2.5 py-1 text-[11px] font-medium transition-colors ${
                    album === chip
                      ? 'bg-[#f5f7fa] text-[#0b0d12]'
                      : 'bg-[#1a1e28] text-[#8b95a5] hover:text-[#f5f7fa]'
                  }`}
                >
                  {chip}
                </button>
              ))}
            </div>

            {/* Paginated Media Grid */}
            <div className="mt-3 grid grid-cols-3 gap-1.5">
              {visible.map((item) => {
                const idx = selected.indexOf(item.id)
                const isPicked = idx !== -1
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => toggleItem(item.id)}
                    className={`relative aspect-square cursor-pointer overflow-hidden rounded-xl border bg-gradient-to-br p-1.5 text-left transition-all ${item.shade} ${
                      isPicked
                        ? 'border-[#f5f7fa] ring-1 ring-[#f5f7fa]/40'
                        : 'border-white/[0.06] hover:border-white/[0.16]'
                    }`}
                  >
                    <Image className="h-4 w-4 text-white/30" />
                    <span className="absolute right-1.5 top-1.5 flex h-4 w-4 items-center justify-center rounded-full text-[10px] font-semibold">
                      {isPicked ? (
                        <span className="flex h-4 w-4 items-center justify-center rounded-full bg-[#f5f7fa] text-[#0b0d12]">
                          {idx + 1}
                        </span>
                      ) : (
                        <span className="h-3.5 w-3.5 rounded-full border border-white/25 bg-black/30" />
                      )}
                    </span>
                    <div className="absolute inset-x-1.5 bottom-1.5 flex items-center justify-between font-mono text-[9px] text-white/70">
                      <span className="truncate">{item.label}</span>
                      {item.duration && <span>{item.duration}</span>}
                    </div>
                  </button>
                )
              })}
            </div>

            {/* Bottom Sheet Controls */}
            <div className="mt-3 flex items-center gap-2">
              <button
                type="button"
                onClick={() => {
                  setSentNotice(true)
                  window.setTimeout(() => setSentNotice(false), 1800)
                }}
                disabled={selected.length === 0}
                className="flex-1 cursor-pointer rounded-xl bg-[#f5f7fa] py-2 text-[12px] font-semibold text-[#0b0d12] transition-colors hover:bg-white disabled:cursor-not-allowed disabled:opacity-40"
              >
                {sentNotice
                  ? 'Beamed to Studio Desktop'
                  : `Beam Stack (${selected.length})`}
              </button>
              <span className="rounded-xl border border-white/[0.08] bg-[#1a1e28] px-3 py-2 text-[11.5px] font-medium text-[#b4bece]">
                All Files
              </span>
            </div>
          </div>
        </div>
      </div>

      {/* Right: Explanation */}
      <div className="space-y-4 lg:col-span-7">
        <span className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.08] bg-[#14171e] px-2.5 py-1 font-mono text-[11px] text-[#8b95a5]">
          Android 13+ · 3.2 MB Signed R8 APK
        </span>
        <h3 className="text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa]">
          Works even when stock galleries block drag-and-drop.
        </h3>
        <p className="text-[14.5px] leading-relaxed text-[#8b95a5]">
          Pull the edge pill over any app to open Vela&apos;s built-in Mini-Gallery
          Overlay. Filter by album, paginate smoothly through older photos and
          videos, stack multiple items into a single drag gesture, or launch the
          system document picker for APKs and archives.
        </p>

        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          {[
            {
              title: 'Zero-Compose Idle Catcher',
              desc: '18dp native edge listener keeps background PSS around 29 MB.',
            },
            {
              title: 'Instant Cache Hygiene',
              desc: 'Temporary drop staging cleans up immediately after each transfer.',
            },
          ].map((card) => (
            <div key={card.title} className="obsidian-card rounded-xl p-4">
              <div className="text-[13px] font-semibold text-[#f5f7fa]">
                {card.title}
              </div>
              <p className="mt-1 text-[12.5px] leading-relaxed text-[#8b95a5]">
                {card.desc}
              </p>
            </div>
          ))}
        </div>
      </div>
    </div>
  )
}

/* ============================================================================
 * 4. OFFLINE PAIRING & WEB DROP QR
 * ============================================================================ */

function InteractivePairingStage() {
  const [mode, setMode] = useState<'qr' | 'nfc' | 'ble'>('qr')

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      <div className="space-y-2 lg:col-span-5">
        {[
          {
            id: 'qr' as const,
            icon: QrCode,
            title: 'Web Drop QR & Everyone (10m)',
            desc: 'Share with any phone or laptop browser on the same Wi-Fi — zero install required.',
          },
          {
            id: 'nfc' as const,
            icon: Nfc,
            title: 'Non-Root NFC HCE Tap-to-Pair',
            desc: 'Randomized Reader/HCE duty-cycle eliminates phone-to-phone NFC deadlock.',
          },
          {
            id: 'ble' as const,
            icon: Radio,
            title: 'BLE Proximity & Tailscale Mesh',
            desc: 'Instant local discovery plus encrypted remote transfer over Tailscale IP.',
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
                  : 'border-white/[0.06] bg-[#14171e]/70 hover:border-white/[0.1]'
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

      <div className="lg:col-span-7">
        <div className="obsidian-panel flex min-h-[290px] flex-col items-center justify-center rounded-2xl p-6 text-center">
          {mode === 'qr' && (
            <>
              {/* Clean crisp geometric QR matrix */}
              <div className="rounded-2xl bg-[#f5f7fa] p-3.5 shadow-[0_14px_34px_rgba(0,0,0,0.45)]">
                <svg
                  viewBox="0 0 21 21"
                  className="h-28 w-28 text-[#0b0d12]"
                  fill="currentColor"
                  aria-hidden="true"
                >
                  <path d="M0 0h7v7H0V0zm1 1v5h5V1H1zm1 1h3v3H2V2zm12-2h7v7h-7V0zm1 1v5h5V1h-5zm1 1h3v3h-3V2zM0 14h7v7H0v-7zm1 1v5h5v-5H1zm1 1h3v3H2v-3zm7-14h2v2H9V2zm3 1h1v3h-1V3zM9 6h3v1H9V6zm-1 3h2v2H8V9zm3 0h2v1h-2V9zm3 0h3v2h-3V9zm4 0h3v1h-3V9zM1 9h2v2H1V9zm3 1h3v2H4v-2zm5 2h2v3H9v-3zm3 1h2v2h-2v-2zm3-1h2v3h-2v-3zm3 2h3v2h-3v-2zm-9 3h3v2H9v-2zm4 1h2v2h-2v-2zm3-1h2v3h-2v-3zm3 2h2v2h-2v-2z" />
                </svg>
              </div>
              <div className="mt-4 text-[14px] font-semibold text-[#f5f7fa]">
                Scan to Drop Files from Any Browser
              </div>
              <div className="mt-1 rounded-lg border border-white/[0.08] bg-[#1a1e28] px-3 py-1 font-mono text-[11.5px] text-[#9aa4b5]">
                https://192.168.1.24:3112/drop
              </div>
            </>
          )}

          {mode === 'nfc' && (
            <div className="max-w-sm space-y-3">
              <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl border border-white/[0.1] bg-[#1e2330] text-[#f5f7fa]">
                <Nfc className="h-7 w-7" />
              </div>
              <div className="text-[15px] font-semibold text-[#f5f7fa]">
                Back-to-Back Tap Pairing
              </div>
              <p className="text-[13px] leading-relaxed text-[#8b95a5]">
                Alternating 650ms Reader / 900–1500ms HCE card-emulation windows
                let two Android phones exchange TLS fingerprints and LAN
                endpoints automatically without root.
              </p>
              <div className="inline-flex items-center gap-2 rounded-full border border-white/[0.08] bg-[#1a1e28] px-3 py-1 font-mono text-[11px] text-[#34d399]">
                <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
                AID F056454C4101 · Ready
              </div>
            </div>
          )}

          {mode === 'ble' && (
            <div className="w-full max-w-sm space-y-3 text-left">
              <div className="flex items-center justify-between">
                <span className="font-mono text-[11px] uppercase tracking-[0.08em] text-[#6d778a]">
                  Discovered Endpoints
                </span>
                <span className="font-mono text-[11px] text-[#34d399]">
                  TLS 1.3 Pinned
                </span>
              </div>
              <div className="obsidian-subsurface divide-y divide-white/[0.06] rounded-xl text-[12.5px]">
                <div className="flex items-center justify-between px-3.5 py-2.5">
                  <span className="text-[#f5f7fa]">LAN Direct</span>
                  <span className="font-mono text-[#8b95a5]">192.168.1.24:3112</span>
                </div>
                <div className="flex items-center justify-between px-3.5 py-2.5">
                  <span className="text-[#f5f7fa]">Tailscale Mesh</span>
                  <span className="font-mono text-[#8b95a5]">100.64.0.12:3112</span>
                </div>
                <div className="flex items-center justify-between px-3.5 py-2.5">
                  <span className="text-[#f5f7fa]">BLE Beacon</span>
                  <span className="font-mono text-[#34d399]">-52 dBm · Nearby</span>
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
