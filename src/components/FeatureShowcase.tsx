import { useCallback, useEffect, useRef, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  ArrowLeft,
  ArrowUp,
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
  PortalShaderCanvas,
  type GenieCardPayload,
} from './PortalShaderCanvas'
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

function drawRoundedRectPath(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number,
) {
  const radius = Math.min(r, w / 2, h / 2)
  ctx.beginPath()
  ctx.moveTo(x + radius, y)
  ctx.lineTo(x + w - radius, y)
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius)
  ctx.lineTo(x + w, y + h - radius)
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h)
  ctx.lineTo(x + radius, y + h)
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius)
  ctx.lineTo(x, y + radius)
  ctx.quadraticCurveTo(x, y, x + radius, y)
  ctx.closePath()
}

function paintCinemaThumbOnCanvas(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  radius: number,
) {
  ctx.save()
  drawRoundedRectPath(ctx, x, y, w, h, radius)
  ctx.clip()

  const sky = ctx.createLinearGradient(x, y, x + w, y + h)
  sky.addColorStop(0, '#121a2d')
  sky.addColorStop(0.48, '#2b3d5c')
  sky.addColorStop(0.82, '#8d5f59')
  sky.addColorStop(1, '#e5a976')
  ctx.fillStyle = sky
  ctx.fillRect(x, y, w, h)

  const flare = ctx.createRadialGradient(
    x + w * 0.68,
    y + h * 0.52,
    1,
    x + w * 0.68,
    y + h * 0.52,
    w * 0.42,
  )
  flare.addColorStop(0, 'rgba(255, 244, 220, 0.95)')
  flare.addColorStop(0.42, 'rgba(246, 182, 125, 0.45)')
  flare.addColorStop(1, 'rgba(43, 61, 92, 0)')
  ctx.fillStyle = flare
  ctx.fillRect(x, y, w, h)

  // Cinema ridge silhouette
  ctx.beginPath()
  ctx.moveTo(x, y + h * 0.72)
  ctx.lineTo(x + w * 0.18, y + h * 0.52)
  ctx.lineTo(x + w * 0.35, y + h * 0.64)
  ctx.lineTo(x + w * 0.56, y + h * 0.46)
  ctx.lineTo(x + w * 0.76, y + h * 0.62)
  ctx.lineTo(x + w, y + h * 0.5)
  ctx.lineTo(x + w, y + h)
  ctx.lineTo(x, y + h)
  ctx.closePath()
  ctx.fillStyle = '#121722'
  ctx.fill()

  // Subtle letterbox bars
  ctx.fillStyle = 'rgba(9, 11, 16, 0.84)'
  ctx.fillRect(x, y, w, h * 0.08)
  ctx.fillRect(x, y + h * 0.92, w, h * 0.08)

  // Center play circle
  const cx = x + w * 0.5
  const cy = y + h * 0.5
  ctx.beginPath()
  ctx.arc(cx, cy, Math.max(7, h * 0.19), 0, Math.PI * 2)
  ctx.fillStyle = 'rgba(11, 13, 18, 0.74)'
  ctx.fill()
  ctx.beginPath()
  ctx.moveTo(cx - 2.5, cy - 4)
  ctx.lineTo(cx + 4.5, cy)
  ctx.lineTo(cx - 2.5, cy + 4)
  ctx.closePath()
  ctx.fillStyle = '#f5f7fa'
  ctx.fill()

  // Duration pill
  const pillW = 28
  const pillH = 13
  drawRoundedRectPath(ctx, x + w - pillW - 4, y + h - pillH - 4, pillW, pillH, 3.5)
  ctx.fillStyle = 'rgba(11, 13, 18, 0.84)'
  ctx.fill()
  ctx.fillStyle = '#f5f7fa'
  ctx.font = '500 8.5px ui-monospace, SFMono-Regular, Menlo, monospace'
  ctx.textBaseline = 'middle'
  ctx.fillText('0:18', x + w - pillW + 0.5, y + h - pillH / 2 - 3.5)

  ctx.restore()

  drawRoundedRectPath(ctx, x + 0.5, y + 0.5, w - 1, h - 1, radius)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.lineWidth = 1
  ctx.stroke()
}

function paintDropCardCanvas(widthPx: number, heightPx: number): HTMLCanvasElement {
  const dpr = 2
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(widthPx * dpr))
  canvas.height = Math.max(1, Math.round(heightPx * dpr))
  const ctx = canvas.getContext('2d')
  if (!ctx) return canvas

  ctx.scale(dpr, dpr)

  drawRoundedRectPath(ctx, 0.5, 0.5, widthPx - 1, heightPx - 1, 14)
  ctx.fillStyle = '#14171e'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = 1
  ctx.stroke()

  // Top subtle specular line
  ctx.fillStyle = 'rgba(255, 255, 255, 0.09)'
  ctx.fillRect(14, 1, widthPx - 28, 1)

  const pad = 10
  const thumbH = heightPx - pad * 2
  const thumbW = Math.round(thumbH * 1.42)
  paintCinemaThumbOnCanvas(ctx, pad, pad, thumbW, thumbH, 8)

  const textX = pad + thumbW + 11
  ctx.textBaseline = 'top'
  ctx.fillStyle = '#f5f7fa'
  ctx.font = '600 13px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'
  ctx.fillText('studio-reel.mov', textX, pad + 3)

  ctx.fillStyle = '#8b95a5'
  ctx.font = '500 11px ui-monospace, SFMono-Regular, Menlo, monospace'
  ctx.fillText('48.2 MB · 0:18', textX, pad + 22)

  return canvas
}

function paintIncomingCardCanvas(widthPx: number, heightPx: number): HTMLCanvasElement {
  const dpr = 2
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(widthPx * dpr))
  canvas.height = Math.max(1, Math.round(heightPx * dpr))
  const ctx = canvas.getContext('2d')
  if (!ctx) return canvas

  ctx.scale(dpr, dpr)
  const compact = widthPx < 330

  drawRoundedRectPath(ctx, 0.5, 0.5, widthPx - 1, heightPx - 1, 16)
  ctx.fillStyle = '#14171e'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.lineWidth = 1
  ctx.stroke()

  // Top hairline sheen
  ctx.fillStyle = 'rgba(255, 255, 255, 0.1)'
  ctx.fillRect(18, 1, widthPx - 36, 1)

  const pad = compact ? 13 : 16
  const thumbW = compact ? 70 : 86
  const thumbH = compact ? 48 : 58
  paintCinemaThumbOnCanvas(ctx, pad, pad, thumbW, thumbH, 10)

  const textX = pad + thumbW + (compact ? 11 : 14)
  ctx.textBaseline = 'top'
  ctx.fillStyle = '#f5f7fa'
  ctx.font = `600 ${compact ? 13 : 14}px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif`
  ctx.fillText('studio-reel.mov', textX, pad + 1)

  ctx.fillStyle = '#8b95a5'
  ctx.font = `400 ${compact ? 11 : 12}px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif`
  ctx.fillText('48.2 MB · From Pixel 9 Pro', textX, pad + (compact ? 19 : 21))

  ctx.beginPath()
  ctx.arc(textX + 4, pad + (compact ? 40 : 45), 3, 0, Math.PI * 2)
  ctx.fillStyle = '#34d399'
  ctx.fill()
  ctx.fillStyle = '#34d399'
  ctx.font = '500 11px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'
  ctx.fillText('Saved to Vela/Videos', textX + 12, pad + (compact ? 35 : 40))

  // Hairline divider
  const dividerY = heightPx - (compact ? 48 : 52)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.08)'
  ctx.fillRect(pad, dividerY, widthPx - pad * 2, 1)

  // Bottom status + Folder + Open buttons
  const rowY = dividerY + (compact ? 11 : 12)
  ctx.fillStyle = '#8b95a5'
  ctx.font = '400 11.5px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'
  ctx.textBaseline = 'middle'
  ctx.fillText(
    compact ? 'Studio Desktop' : 'Ready on Studio Desktop',
    pad,
    rowY + 14,
  )

  const openW = compact ? 52 : 58
  const folderW = compact ? 64 : 74
  const btnH = 28
  const openX = widthPx - pad - openW
  const folderX = openX - 8 - folderW

  drawRoundedRectPath(ctx, folderX, rowY, folderW, btnH, 8)
  ctx.fillStyle = '#1a1e28'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.1)'
  ctx.stroke()
  ctx.fillStyle = '#d6dde8'
  ctx.font = '500 12px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'
  ctx.textAlign = 'center'
  ctx.fillText('Folder', folderX + folderW / 2, rowY + btnH / 2 + 0.5)

  drawRoundedRectPath(ctx, openX, rowY, openW, btnH, 8)
  ctx.fillStyle = '#f5f7fa'
  ctx.fill()
  ctx.fillStyle = '#0b0d12'
  ctx.font = '600 12px Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'
  ctx.fillText('Open', openX + openW / 2, rowY + btnH / 2 + 0.5)

  return canvas
}

export function FeatureShowcase({
  version = '2.1.1',
}: FeatureShowcaseProps = {}) {
  const [activeTab, setActiveTab] = useState<StageTabId>('tray')
  const currentTab = STAGE_TABS.find((t) => t.id === activeTab) ?? STAGE_TABS[0]

  return (
    <div id="showcase" className="mx-auto w-full scroll-mt-28">
      {/* Quiet intro + 2x2 mobile / single-row desktop tab bar */}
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

      {/* Zero-shift locked desktop stage container */}
      <div className="stage-grid-bg relative flex flex-col justify-center overflow-hidden rounded-[22px] border border-white/[0.09] p-3 shadow-[0_32px_90px_rgba(0,0,0,0.72),inset_0_1px_0_rgba(255,255,255,0.08)] sm:p-6 lg:min-h-[578px] lg:p-8">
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

  const everyoneOn = everyoneRemaining > 0

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 2200)
    return () => window.clearTimeout(timer)
  }, [toast])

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
          className="obsidian-panel relative flex h-[488px] flex-col overflow-hidden rounded-2xl text-left sm:h-[512px]"
        >
          {view === 'main' ? (
            <>
              {/* Top Search and Drop Bar */}
              <div className="flex items-center gap-2 border-b border-white/[0.08] px-3.5 py-3 sm:gap-2.5 sm:px-4">
                <VelaLogo className="h-[18px] w-[18px] shrink-0 text-[#f5f7fa]" />
                <input
                  type="text"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder="Drop files or search devices..."
                  className="min-w-0 flex-1 bg-transparent text-[13px] text-[#f5f7fa] placeholder-[#6f7a8c] outline-none sm:text-[13.5px]"
                />
                {query && (
                  <button
                    type="button"
                    onClick={() => setQuery('')}
                    aria-label="Clear search"
                    className="shrink-0 cursor-pointer rounded-md p-1 text-[#6d778a] transition-colors hover:bg-white/[0.06] hover:text-[#f5f7fa]"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
                <div className="flex shrink-0 items-center gap-0.5 sm:gap-1">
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
              <div className="thin-dark-scroll flex-1 space-y-4 overflow-y-auto px-2.5 py-3 sm:px-3 sm:py-3.5">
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
                              className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-[10px] px-2.5 py-2 text-left opacity-45 transition-opacity hover:opacity-60"
                            >
                              <div className="flex min-w-0 items-center gap-2.5">
                                <Icon className="h-4 w-4 shrink-0 text-[#8b95a5]" />
                                <div className="truncate text-[13px] font-medium leading-tight text-[#d6dde8]">
                                  {device.name}
                                </div>
                              </div>
                              <span className="shrink-0 text-[11.5px] text-[#8b95a5]">
                                Offline
                              </span>
                            </button>
                          )
                        }

                        return (
                          <div
                            key={device.id}
                            className={`flex w-full items-center justify-between gap-2 rounded-[10px] px-2.5 py-2 transition-colors ${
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
                    <div className="flex items-center justify-between gap-2 rounded-[10px] px-2.5 py-2 transition-colors hover:bg-white/[0.03]">
                      <div className="flex min-w-0 items-center gap-2.5">
                        <Smartphone className="h-4 w-4 shrink-0 text-[#8b95a5]" />
                        <div className="min-w-0">
                          <div className="truncate text-[13px] font-medium leading-tight text-[#f5f7fa]">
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
                        className="shrink-0 cursor-pointer rounded-lg border border-white/[0.1] bg-[#242a38] px-3 py-1 text-[12px] font-medium text-[#f5f7fa] transition-colors hover:bg-[#2d3547]"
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
                      className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex min-w-0 items-center gap-2.5">
                        <Upload className="h-3.5 w-3.5 shrink-0 text-[#8b95a5]" />
                        <span className="truncate">Choose Files to Send</span>
                      </span>
                      <span className="shrink-0 text-[11.5px] text-[#6d778a]">
                        {activeDevice.name}
                      </span>
                    </button>

                    <button
                      type="button"
                      onClick={() =>
                        triggerToast(`Shared clipboard with ${activeDevice.name}`)
                      }
                      className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Clipboard className="h-3.5 w-3.5 shrink-0 text-[#8b95a5]" />
                        Send Clipboard
                      </span>
                      <span className="hidden items-center gap-1 sm:inline-flex">
                        <kbd className="kbd-cap">Ctrl</kbd>
                        <kbd className="kbd-cap">Shift</kbd>
                        <kbd className="kbd-cap">V</kbd>
                      </span>
                    </button>

                    <button
                      type="button"
                      onClick={() => triggerToast('Opened Vela Downloads folder')}
                      className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-[9px] px-2.5 py-2 text-[13px] text-[#e5eaf2] transition-colors hover:bg-white/[0.05]"
                    >
                      <span className="flex items-center gap-2.5">
                        <Folder className="h-3.5 w-3.5 shrink-0 text-[#8b95a5]" />
                        Open Downloads
                      </span>
                      <span className="hidden items-center gap-1 sm:inline-flex">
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
                    className="absolute right-3 bottom-12 z-20 w-52 rounded-xl border border-white/[0.12] bg-[#1a1e28] p-1.5 shadow-[0_18px_40px_rgba(0,0,0,0.75)] sm:w-56"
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
              <div className="flex items-center justify-between gap-2 border-t border-white/[0.08] bg-[#101319] px-3 py-2.5 sm:px-3.5">
                <div className="flex min-w-0 items-center gap-2">
                  <span className="inline-flex items-center gap-1.5 truncate text-[11.5px] text-[#8b95a5]">
                    {everyoneOn && (
                      <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[#34d399]" />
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

                <div className="flex shrink-0 items-center gap-2 text-[11.5px] sm:gap-2.5">
                  <button
                    type="button"
                    onClick={() =>
                      triggerToast(`Ready to send to ${activeDevice.name}`)
                    }
                    className="inline-flex cursor-pointer items-center gap-1.5 font-medium text-[#f5f7fa]"
                  >
                    Send <kbd className="kbd-cap hidden sm:inline-flex">↵</kbd>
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
                    <span className="hidden items-center gap-1 sm:inline-flex">
                      <kbd className="kbd-cap">Ctrl</kbd>
                      <kbd className="kbd-cap">K</kbd>
                    </span>
                  </button>
                </div>
              </div>
            </>
          ) : (
            /* IN-WINDOW SETTINGS VIEW */
            <>
              <div className="flex items-center justify-between border-b border-white/[0.08] px-3.5 py-3 sm:px-4">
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
                  className="hidden cursor-pointer sm:inline-flex"
                  aria-label="Back to main tray"
                >
                  <kbd className="kbd-cap">Esc</kbd>
                </button>
              </div>

              <div className="thin-dark-scroll flex-1 space-y-3.5 overflow-y-auto px-3 py-3 sm:px-3.5 sm:py-3.5">
                <div className="obsidian-subsurface divide-y divide-white/[0.06] rounded-xl">
                  <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                    <div className="min-w-0">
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
                  <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Auto-Open Folder
                    </span>
                    <ToggleSwitch
                      checked={autoOpen}
                      onChange={() => setAutoOpen((v) => !v)}
                      label="Auto-Open Folder"
                    />
                  </div>
                  <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Sort by Category
                    </span>
                    <ToggleSwitch
                      checked={sortCategory}
                      onChange={() => setSortCategory((v) => !v)}
                      label="Sort by Category"
                    />
                  </div>
                  <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      BLE Proximity
                    </span>
                    <ToggleSwitch
                      checked={bleProximity}
                      onChange={() => setBleProximity((v) => !v)}
                      label="BLE Proximity"
                    />
                  </div>
                  <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                    <span className="text-[13px] font-medium text-[#f5f7fa]">
                      Appearance
                    </span>
                    <div className="inline-flex shrink-0 rounded-lg border border-white/[0.08] bg-[#14171e] p-0.5 text-[11px]">
                      {(['Auto', 'Dark', 'Light'] as const).map((mode) => (
                        <button
                          key={mode}
                          type="button"
                          onClick={() => setAppearance(mode)}
                          className={`cursor-pointer rounded-md px-1.5 py-0.5 font-medium transition-colors sm:px-2 ${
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
                    <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
                      <span className="text-[#d6dde8]">Device</span>
                      <span className="text-[#8b95a5]">Studio Desktop</span>
                    </div>
                    <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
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
                    <div className="flex items-center justify-between gap-2 px-3 py-2.5 sm:px-3.5">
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
                      className="flex w-full cursor-pointer items-center justify-between gap-2 px-3 py-2.5 text-left transition-colors hover:bg-white/[0.03] sm:px-3.5"
                    >
                      <span className="text-[#d6dde8]">Connect Manually</span>
                      <span className="inline-flex items-center gap-1 text-[#8b95a5]">
                        QR / IP <ChevronRight className="h-3.5 w-3.5" />
                      </span>
                    </button>
                  </div>
                </div>
              </div>

              <div className="flex items-center justify-between border-t border-white/[0.08] bg-[#101319] px-3 py-2.5 text-[11.5px] text-[#6d778a] sm:px-3.5">
                <span className="inline-flex items-center gap-1.5">
                  <VelaLogo className="h-3.5 w-3.5 text-[#8b95a5]" />
                  Vela {version.replace(/^v/, '')}
                </span>
                <button
                  type="button"
                  onClick={() => setView('main')}
                  className="inline-flex cursor-pointer items-center gap-1.5 text-[#8b95a5] hover:text-[#f5f7fa]"
                >
                  Back <kbd className="kbd-cap hidden sm:inline-flex">Esc</kbd>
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
          <h3 className="text-xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-2xl">
            Fast from the keyboard. Quiet in the tray.
          </h3>
          <p className="mt-2.5 text-[14px] leading-relaxed text-[#8b95a5] sm:text-[14.5px]">
            Search paired devices, add a nearby phone in one click, open{' '}
            <span className="text-[#d6dde8]">Actions</span>, or enable{' '}
            <span className="text-[#d6dde8]">Everyone (10m)</span> when a friend
            needs to send something. Close the panel and Vela fades right back
            into the background.
          </p>
        </div>

        <div className="obsidian-card divide-y divide-white/[0.06] rounded-xl text-[12.5px] sm:text-[13px]">
          {[
            { label: 'Move between devices and actions', keys: ['↑', '↓'] },
            { label: 'Send files or pair selected device', keys: ['↵'] },
            { label: 'Share clipboard immediately', keys: ['Ctrl', 'Shift', 'V'] },
            { label: 'Open device actions menu', keys: ['Ctrl', 'K'] },
            { label: 'Open Downloads folder', keys: ['Ctrl', 'D'] },
          ].map((row) => (
            <div
              key={row.label}
              className="flex items-center justify-between gap-2 px-3.5 py-2.5 sm:px-4"
            >
              <span className="text-[#9aa4b5]">{row.label}</span>
              <span className="flex shrink-0 items-center gap-1">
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
 * 2. CELESTIAL PORTAL WITH REAL WEBGL2 SHADER + COSINE S-CURVE GENIE PASS
 * ============================================================================ */

type PortalStagePhase = 'idle' | 'suction' | 'emerging' | 'received'

interface DragState {
  pointerId: number
  startClientX: number
  startClientY: number
  dx: number
  dy: number
  overPortal: boolean
}

function InteractivePortalStage() {
  const stageRef = useRef<HTMLDivElement | null>(null)
  const genieSeqRef = useRef(1)
  const timersRef = useRef<number[]>([])

  const [portalMode, setPortalMode] = useState<'portal' | 'capsule'>('portal')
  const [pointerX, setPointerX] = useState(0.5)
  const [pull, setPull] = useState(0.18)
  const [ingestPulse, setIngestPulse] = useState(0)
  const [phase, setPhase] = useState<PortalStagePhase>('idle')
  const [genieCard, setGenieCard] = useState<GenieCardPayload | null>(null)
  const [cardFeedback, setCardFeedback] = useState<string | null>(null)
  const [drag, setDrag] = useState<DragState | null>(null)
  const [stageBox, setStageBox] = useState({ width: 920, height: 440 })

  const clearScheduled = useCallback(() => {
    for (const id of timersRef.current) {
      window.clearTimeout(id)
    }
    timersRef.current = []
  }, [])

  useEffect(() => {
    const el = stageRef.current
    if (!el) return
    const syncSize = () => {
      setStageBox({
        width: el.clientWidth || 920,
        height: el.clientHeight || 440,
      })
    }
    syncSize()
    const observer = new ResizeObserver(syncSize)
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  const isCompactStage = stageBox.width < 420
  const receivedWidth = Math.max(256, Math.min(392, stageBox.width - 24))
  const receivedHeight = isCompactStage ? 142 : 154
  const receivedTop = isCompactStage
    ? Math.max(76, Math.round(stageBox.height * 0.23))
    : Math.max(106, Math.round(stageBox.height * 0.27))

  const launchTransfer = useCallback(
    (originX?: number, originY?: number) => {
      clearScheduled()
      setCardFeedback(null)

      const el = stageRef.current
      const vw = el?.clientWidth || stageBox.width || 920
      const vh = el?.clientHeight || stageBox.height || 440
      const compact = vw < 420

      const dropW = compact ? 226 : 254
      const dropH = compact ? 58 : 64
      const startX = originX ?? vw * 0.5
      const startY = originY ?? vh * 0.72

      const recW = Math.max(256, Math.min(392, vw - 24))
      const recH = compact ? 142 : 154
      const recTop = compact
        ? Math.max(76, Math.round(vh * 0.23))
        : Math.max(106, Math.round(vh * 0.27))

      const dropCanvas = paintDropCardCanvas(dropW, dropH)
      const incomingCanvas = paintIncomingCardCanvas(recW, recH)
      const inId = ++genieSeqRef.current

      setPortalMode('portal')
      setPointerX(Math.max(0.12, Math.min(0.88, startX / Math.max(1, vw))))
      setPull(0.92)
      setPhase('suction')

      // Trigger champagne-lilac iridescence + silk rim glint as card enters portal lip
      const pulseTimer = window.setTimeout(() => {
        setIngestPulse((n) => n + 1)
      }, 210)
      timersRef.current.push(pulseTimer)

      setGenieCard({
        id: inId,
        canvas: dropCanvas,
        direction: 'in',
        kind: 'drop',
        startX,
        startY,
        widthPx: dropW,
        heightPx: dropH,
        borderRadiusPx: 14,
        durationMs: 640,
        onComplete: () => {
          const emergeDelay = window.setTimeout(() => {
            const outId = ++genieSeqRef.current
            setPortalMode('capsule')
            setPointerX(0.5)
            setPull(0.36)
            setPhase('emerging')
            setIngestPulse((n) => n + 1)

            setGenieCard({
              id: outId,
              canvas: incomingCanvas,
              direction: 'out',
              kind: 'incoming',
              startX: vw * 0.5,
              startY: recTop + recH / 2,
              widthPx: recW,
              heightPx: recH,
              borderRadiusPx: 16,
              durationMs: 580,
              onComplete: () => {
                setGenieCard(null)
                setPhase('received')
                setPull(0.16)
              },
            })
          }, 80)
          timersRef.current.push(emergeDelay)
        },
      })
    },
    [clearScheduled, stageBox.height, stageBox.width],
  )

  // Auto-play one gentle choreography cycle when entering the tab
  useEffect(() => {
    const reduced =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

    if (reduced) {
      const t = window.setTimeout(() => {
        setPortalMode('capsule')
        setPhase('received')
      }, 0)
      return () => window.clearTimeout(t)
    }

    const introTimer = window.setTimeout(() => {
      launchTransfer()
    }, 320)

    return () => {
      window.clearTimeout(introTimer)
      clearScheduled()
    }
    // Run once on tab mount; replay and drag invoke launchTransfer directly
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const handleStagePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (phase === 'suction' || phase === 'emerging' || drag) return
    const rect = e.currentTarget.getBoundingClientRect()
    const nx = Math.max(0.08, Math.min(0.92, (e.clientX - rect.left) / rect.width))
    const ny = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height))
    const proximityPull = Math.max(0.14, Math.min(0.86, 1.0 - ny * 1.15))
    setPointerX(nx)
    setPull(proximityPull)
  }

  const handleStagePointerLeave = () => {
    if (phase === 'suction' || phase === 'emerging' || drag) return
    setPointerX(0.5)
    setPull(0.16)
  }

  const handleChipPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (phase === 'suction' || phase === 'emerging') return
    e.currentTarget.setPointerCapture(e.pointerId)
    setPortalMode('portal')
    setDrag({
      pointerId: e.pointerId,
      startClientX: e.clientX,
      startClientY: e.clientY,
      dx: 0,
      dy: 0,
      overPortal: false,
    })
  }

  const handleChipPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!drag || drag.pointerId !== e.pointerId) return
    const rect = stageRef.current?.getBoundingClientRect()
    const dx = e.clientX - drag.startClientX
    const dy = e.clientY - drag.startClientY
    let overPortal = dy < -56

    if (rect) {
      const nx = Math.max(0.08, Math.min(0.92, (e.clientX - rect.left) / rect.width))
      const relY = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height))
      const dragPull = Math.max(0.24, Math.min(1, 1.18 - relY * 1.35))
      setPointerX(nx)
      setPull(dragPull)
      overPortal = relY < 0.56 || dy < -56
    }

    setDrag({ ...drag, dx, dy, overPortal })
  }

  const handleChipPointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!drag || drag.pointerId !== e.pointerId) return
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId)
    }

    const rect = stageRef.current?.getBoundingClientRect()
    const wasOverPortal = drag.overPortal
    setDrag(null)

    if (wasOverPortal && rect) {
      const releaseX = Math.max(
        48,
        Math.min(rect.width - 48, e.clientX - rect.left),
      )
      const releaseY = Math.max(
        84,
        Math.min(rect.height - 48, e.clientY - rect.top),
      )
      launchTransfer(releaseX, releaseY)
    } else {
      setPointerX(0.5)
      setPull(0.16)
      if (phase === 'received') {
        setPortalMode('capsule')
      }
    }
  }

  return (
    <div className="flex w-full flex-col">
      {/* Atmospheric Desktop Screen Viewport with Real WebGL2 PortalShaderCanvas */}
      <div
        ref={stageRef}
        onPointerMove={handleStagePointerMove}
        onPointerLeave={handleStagePointerLeave}
        className="relative h-[340px] w-full overflow-hidden rounded-2xl border border-white/[0.1] bg-[#0b0e15] shadow-[0_24px_64px_rgba(0,0,0,0.68),inset_0_1px_0_rgba(255,255,255,0.08)] sm:h-[420px] lg:h-[440px]"
      >
        {/* Atmospheric dark studio wallpaper backdrop */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0"
        >
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_78%_54%_at_50%_0%,rgba(147,197,253,0.12),rgba(20,25,38,0.28)_48%,#0b0e15_86%)]" />
          <div className="absolute inset-x-0 bottom-0 h-48 bg-[radial-gradient(ellipse_90%_80%_at_50%_100%,rgba(59,130,246,0.11),transparent_72%)]" />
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
          <div className="hidden md:block">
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

        {/* Neutral Minimal Top Corner Labels (leaves center flush for WebGL2 Portal) */}
        <div className="pointer-events-none relative z-10 flex items-center justify-between px-3.5 pt-2.5 text-[11px] text-[#8b95a5] sm:px-4">
          <span className="inline-flex items-center gap-1.5 font-medium text-[#b4bece]">
            <VelaLogo className="h-3.5 w-3.5 text-[#f5f7fa]" />
            <span className="hidden sm:inline">Studio Desktop</span>
          </span>
          <span className="inline-flex items-center gap-1.5 font-mono text-[10.5px] text-[#8b95a5]">
            <Wifi className="h-3 w-3 text-[#34d399]" />
            <span>09:42</span>
          </span>
        </div>

        {/* Real Vela WebGL2 Concave Twilight Arch + Ice-Pearl Dome + Cosine S-Curve Genie Pass */}
        <PortalShaderCanvas
          mode={portalMode}
          pointerX={pointerX}
          pull={pull}
          ingestPulse={ingestPulse}
          genieCard={genieCard}
          className="absolute inset-0 z-20"
        />

        {/* Settled Interactive Smoked Obsidian Receiving Card (exact pixel handoff from Genie 'out') */}
        {phase === 'received' && !drag && (
          <div
            style={{
              top: receivedTop,
              width: receivedWidth,
              height: receivedHeight,
            }}
            className="absolute left-1/2 z-30 flex -translate-x-1/2 flex-col justify-between rounded-2xl border border-white/[0.14] bg-[#14171e]/95 p-3.5 shadow-[0_28px_72px_rgba(0,0,0,0.78),inset_0_1px_0_rgba(255,255,255,0.1)] backdrop-blur-xl sm:p-4"
          >
            <div className="flex items-center gap-3 sm:gap-3.5">
              {/* Rich miniature video thumbnail */}
              <div className="relative h-[48px] w-[70px] shrink-0 overflow-hidden rounded-[10px] border border-white/[0.14] sm:h-[58px] sm:w-[86px]">
                <CinemaReelThumb />
                <span className="absolute inset-0 flex items-center justify-center bg-black/15">
                  <span className="flex h-6 w-6 items-center justify-center rounded-full bg-[#0b0d12]/75 text-[#f5f7fa]">
                    <Play className="ml-0.5 h-3 w-3 fill-current" />
                  </span>
                </span>
                <span className="absolute right-1 bottom-1 rounded bg-[#0b0d12]/85 px-1 py-0.5 font-mono text-[8.5px] text-[#f5f7fa]">
                  0:18
                </span>
              </div>

              <div className="min-w-0 flex-1 text-left">
                <div className="truncate text-[13px] font-semibold text-[#f5f7fa] sm:text-[14px]">
                  studio-reel.mov
                </div>
                <div className="mt-0.5 truncate text-[11px] text-[#8b95a5] sm:text-[12px]">
                  48.2 MB · From Pixel 9 Pro
                </div>
                <div className="mt-1 inline-flex items-center gap-1.5 text-[11px] font-medium text-[#34d399]">
                  <Check className="h-3 w-3 shrink-0" />
                  <span className="truncate">Saved to Vela/Videos</span>
                </div>
              </div>
            </div>

            <div className="flex items-center justify-between gap-2 border-t border-white/[0.08] pt-2.5 sm:pt-3">
              <span className="min-w-0 truncate text-[11px] text-[#8b95a5] sm:text-[11.5px]">
                {cardFeedback ? (
                  <span className="inline-flex items-center gap-1 text-[#34d399]">
                    <Check className="h-3 w-3 shrink-0" />
                    <span className="truncate">{cardFeedback}</span>
                  </span>
                ) : isCompactStage ? (
                  'Studio Desktop'
                ) : (
                  'Ready on Studio Desktop'
                )}
              </span>

              <div className="flex shrink-0 items-center gap-1.5 sm:gap-2">
                <motion.button
                  type="button"
                  whileTap={{ scale: 0.96 }}
                  onClick={() => setCardFeedback('Opened Vela/Videos')}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-white/[0.1] bg-[#1a1e28] px-2.5 py-1 text-[11.5px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:bg-[#1e2330] hover:text-white sm:px-3 sm:py-1.5 sm:text-[12px]"
                >
                  <FolderOpen className="h-3.5 w-3.5 text-[#8b95a5]" />
                  Folder
                </motion.button>
                <motion.button
                  type="button"
                  whileTap={{ scale: 0.96 }}
                  onClick={() => setCardFeedback('Opened studio-reel.mov')}
                  className="inline-flex cursor-pointer items-center rounded-lg bg-[#f5f7fa] px-3 py-1 text-[11.5px] font-semibold text-[#0b0d12] transition-colors hover:bg-white sm:px-3.5 sm:py-1.5 sm:text-[12px]"
                >
                  Open
                </motion.button>
              </div>
            </div>
          </div>
        )}

        {/* Draggable Sample File Chip (pull upward into the WebGL2 top portal!) */}
        {(phase === 'idle' || phase === 'received') && (
          <div className="pointer-events-none absolute inset-x-0 bottom-4 z-30 flex justify-center px-3 sm:bottom-5">
            <div
              role="button"
              tabIndex={0}
              aria-label="Drag studio-reel.mov upward into Celestial Portal or press Enter to send"
              onPointerDown={handleChipPointerDown}
              onPointerMove={handleChipPointerMove}
              onPointerUp={handleChipPointerUp}
              onPointerCancel={handleChipPointerUp}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault()
                  launchTransfer()
                }
              }}
              style={
                drag
                  ? {
                      transform: `translate3d(${drag.dx}px, ${drag.dy}px, 0) scale(${drag.overPortal ? 0.96 : 1.02})`,
                    }
                  : undefined
              }
              className={`pointer-events-auto flex touch-none select-none items-center gap-2.5 rounded-xl border px-3 py-2 shadow-[0_14px_34px_rgba(0,0,0,0.62)] backdrop-blur-xl transition-colors ${
                drag
                  ? drag.overPortal
                    ? 'cursor-grabbing border-[#bfdbfe]/65 bg-[#1a2234]/95'
                    : 'cursor-grabbing border-white/[0.22] bg-[#14171e]/95'
                  : 'cursor-grab border-white/[0.12] bg-[#14171e]/92 hover:border-white/[0.22] hover:bg-[#1a1e28]/95'
              }`}
            >
              <div className="relative h-7 w-10 shrink-0 overflow-hidden rounded-md border border-white/[0.12]">
                <CinemaReelThumb />
              </div>
              <div className="text-left">
                <div className="text-[12px] font-medium text-[#f5f7fa]">
                  {drag?.overPortal
                    ? 'Release to drop into Portal'
                    : 'Drag up to send: studio-reel.mov'}
                </div>
                <div className="font-mono text-[10.5px] text-[#8b95a5]">
                  48.2 MB · Pixel 9 Pro
                </div>
              </div>
              <ArrowUp
                className={`h-3.5 w-3.5 shrink-0 transition-transform ${
                  drag?.overPortal
                    ? '-translate-y-0.5 text-[#bfdbfe]'
                    : 'text-[#8b95a5]'
                }`}
              />
            </div>
          </div>
        )}
      </div>

      {/* Quiet bottom stage controls */}
      <div className="mt-3.5 flex flex-wrap items-center justify-between gap-3 px-0.5">
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[12px] sm:text-[12.5px]">
          {[
            { id: 'suction' as const, label: '1. Pull into portal' },
            { id: 'emerging' as const, label: '2. Emerge on screen' },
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
          onClick={() => launchTransfer()}
          className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.1] bg-[#14171e] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:bg-[#1e2330] hover:text-white"
        >
          <RotateCcw className="h-3.5 w-3.5 text-[#8b95a5]" />
          Send sample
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
        <div className="relative overflow-hidden rounded-[28px] border border-white/[0.1] bg-[#0c0f16] p-2 shadow-[0_24px_64px_rgba(0,0,0,0.72)] sm:rounded-[30px] sm:p-2.5">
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
              <div className="h-1.5 w-28 rounded-full bg-white/12 sm:w-32" />
            </div>
            <div className="h-5 w-5 rounded-full bg-white/10" />
          </div>

          {/* Obsidian Quick Beam Bottom Sheet */}
          <div className="rounded-[20px] border border-white/[0.09] bg-[#14171e] p-2.5 shadow-[inset_0_1px_0_rgba(255,255,255,0.07)] sm:rounded-[22px] sm:p-3">
            {/* Drag handle */}
            <div className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-white/20" />

            {/* Sheet Header + Target Chip + Select Toggle */}
            <div className="flex items-center justify-between gap-2">
              <div className="flex min-w-0 items-center gap-2">
                <VelaLogo className="h-4 w-4 shrink-0 text-[#f5f7fa]" />
                <span className="inline-flex min-w-0 items-center gap-1.5 rounded-full border border-white/[0.08] bg-[#1a1e28] px-2 py-0.5 text-[10.5px] font-medium text-[#d6dde8] sm:px-2.5 sm:text-[11px]">
                  <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[#34d399]" />
                  <span className="truncate">Studio Desktop</span>
                </span>
              </div>

              <button
                type="button"
                onClick={handleToggleSelectMode}
                className={`shrink-0 cursor-pointer rounded-full px-2.5 py-1 text-[10.5px] font-medium transition-colors sm:text-[11px] ${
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
                    className={`shrink-0 cursor-pointer whitespace-nowrap rounded-full px-2 py-1 text-[10.5px] font-medium transition-colors sm:px-2.5 sm:text-[11px] ${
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
            <div className="thin-dark-scroll mt-2.5 grid h-[228px] grid-cols-3 content-start gap-1.5 overflow-y-auto pr-0.5 sm:h-[242px]">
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
                className={`flex min-w-0 flex-1 cursor-pointer items-center justify-center gap-1.5 rounded-xl px-2.5 py-2.5 text-[11.5px] font-semibold transition-colors sm:text-[12px] ${
                  sentMessage
                    ? 'border border-[#34d399]/35 bg-[#34d399]/15 text-[#34d399]'
                    : selectMode && selectedIds.length > 0
                      ? 'bg-[#f5f7fa] text-[#0b0d12] hover:bg-white'
                      : 'border border-white/[0.1] bg-[#1a1e28] text-[#d6dde8] hover:bg-[#1e2330]'
                }`}
              >
                {sentMessage ? (
                  <>
                    <Check className="h-3.5 w-3.5 shrink-0" />
                    <span className="truncate">{sentMessage}</span>
                  </>
                ) : !selectMode ? (
                  <span className="truncate">Tap any tile to send now</span>
                ) : selectedIds.length > 0 ? (
                  <span className="truncate">
                    Send {selectedIds.length} to Studio Desktop
                  </span>
                ) : (
                  <span className="truncate">Tap photos to select</span>
                )}
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Right: Natural End-User Explanation */}
      <div className="space-y-5 lg:col-span-6">
        <div>
          <h3 className="text-xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-2xl">
            Pick photos from any app. Send in one gesture.
          </h3>
          <p className="mt-2.5 text-[14px] leading-relaxed text-[#8b95a5] sm:text-[14.5px]">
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
            className={`cursor-pointer rounded-lg px-2 py-1.5 text-[11.5px] font-medium transition-colors sm:px-2.5 sm:text-[12px] ${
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
            className={`cursor-pointer rounded-lg px-2 py-1.5 text-[11.5px] font-medium transition-colors sm:px-2.5 sm:text-[12px] ${
              !isBrowserDrop
                ? 'bg-[#1e2330] text-[#f5f7fa] shadow-[inset_0_1px_0_rgba(255,255,255,0.08)]'
                : 'text-[#8b95a5] hover:text-[#d6dde8]'
            }`}
          >
            Direct Device Pairing
          </button>
        </div>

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
                className={`flex w-full cursor-pointer items-start gap-3 rounded-xl border p-3 text-left transition-colors sm:p-3.5 ${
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
                <div className="min-w-0">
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
        <div className="obsidian-panel flex min-h-[320px] flex-col items-center justify-center rounded-2xl p-4 text-center sm:min-h-[364px] sm:p-6">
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
                <div className="rounded-2xl bg-[#f5f7fa] p-3 shadow-[0_16px_40px_rgba(0,0,0,0.48)] sm:p-3.5">
                  <svg
                    viewBox="0 0 25 25"
                    className="h-28 w-28 text-[#0b0d12] sm:h-32 sm:w-32"
                    fill="currentColor"
                    aria-hidden="true"
                  >
                    <path d="M0 0h7v7H0V0zm1 1v5h5V1H1zm1 1h3v3H2V2zm16-2h7v7h-7V0zm1 1v5h5V1h-5zm1 1h3v3h-3V2zM0 18h7v7H0v-7zm1 1v5h5v-5H1zm1 1h3v3H2v-3z" />
                    <path d="M9 1h2v2H9V1zm3 0h1v3h-1V1zm2 1h2v2h-2V2zM9 5h3v1H9V5zm5 0h2v2h-2V5zM1 9h2v2H1V9zm3 0h3v1H4V9zm5-1h2v3H9V8zm3 1h3v2h-3V9zm4-1h2v2h-2V8zm3 1h3v2h-3V9zm4 0h1v3h-1V9zM1 12h3v2H1v-2zm4 1h2v2H5v-2zm3-1h2v3H8v-3zm3 1h2v2h-2v-2zm3-1h3v2h-3v-2zm4 1h2v3h-2v-3zm3-1h3v2h-3v-2zM1 15h2v2H1v-2zm4 1h2v1H5v-1zm4-1h2v2H9v-2zm3 1h3v2h-3v-2zm4-1h2v2h-2v-2zm4 1h3v2h-3v-2zM9 19h2v2H9v-2zm3 0h2v3h-2v-3zm3 1h2v2h-2v-2zm3-1h3v2h-3v-2zm4 1h2v3h-2v-3zM9 22h3v2H9v-2zm5 1h2v2h-2v-2zm3-1h2v3h-2v-3zm3 1h2v2h-2v-2z" />
                  </svg>
                </div>

                <div className="mt-4 text-[14.5px] font-semibold text-[#f5f7fa]">
                  Scan from any browser
                </div>
                <p className="mt-1 text-[12.5px] text-[#8b95a5]">
                  Works on iPhone, Mac, Windows, or Linux with nothing to install.
                </p>

                <div className="mt-4 flex w-full flex-col gap-2 sm:flex-row sm:items-center sm:justify-center">
                  <button
                    type="button"
                    onClick={() => handleCopy('pin', '482 910')}
                    className="inline-flex shrink-0 cursor-pointer items-center justify-center gap-2 rounded-xl border border-white/[0.09] bg-[#1a1e28] px-3 py-2 text-[12px] transition-colors hover:border-white/[0.18]"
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
                    className="inline-flex min-w-0 max-w-full cursor-pointer items-center justify-center gap-2 rounded-xl border border-white/[0.09] bg-[#1a1e28] px-3 py-2 font-mono text-[11px] text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:text-white sm:text-[11.5px]"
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
                <div className="relative flex h-36 w-full items-center justify-center">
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
                    className={`inline-flex cursor-pointer items-center gap-1.5 rounded-xl px-4 py-2 text-[12px] font-semibold transition-colors sm:text-[12.5px] ${
                      tapPaired
                        ? 'border border-[#34d399]/35 bg-[#34d399]/15 text-[#34d399]'
                        : 'bg-[#f5f7fa] text-[#0b0d12] hover:bg-white'
                    }`}
                  >
                    {tapPaired ? (
                      <>
                        <Check className="h-3.5 w-3.5 shrink-0" />
                        <span>Paired Pixel 9 Pro &amp; Galaxy S25</span>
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
                    className={`flex items-center justify-between gap-2 px-3 py-3 transition-colors sm:px-3.5 ${
                      activeRoute === 'wifi' ? 'bg-[#1e2330]/90' : ''
                    }`}
                  >
                    <div className="flex min-w-0 items-center gap-2.5">
                      <Wifi
                        className={`h-4 w-4 shrink-0 ${
                          activeRoute === 'wifi'
                            ? 'text-[#34d399]'
                            : 'text-[#6d778a]'
                        }`}
                      />
                      <div className="min-w-0">
                        <div className="font-medium text-[#f5f7fa]">
                          Home Wi-Fi
                        </div>
                        <div className="truncate text-[11px] text-[#8b95a5]">
                          Direct local connection
                        </div>
                      </div>
                    </div>
                    <span className="shrink-0 font-mono text-[12px] text-[#d6dde8]">
                      192.168.1.24
                    </span>
                  </div>

                  <div
                    className={`flex items-center justify-between gap-2 px-3 py-3 transition-colors sm:px-3.5 ${
                      activeRoute === 'tailscale' ? 'bg-[#1e2330]/90' : ''
                    }`}
                  >
                    <div className="flex min-w-0 items-center gap-2.5">
                      <Globe
                        className={`h-4 w-4 shrink-0 ${
                          activeRoute === 'tailscale'
                            ? 'text-[#34d399]'
                            : 'text-[#6d778a]'
                        }`}
                      />
                      <div className="min-w-0">
                        <div className="font-medium text-[#f5f7fa]">
                          Tailscale
                        </div>
                        <div className="truncate text-[11px] text-[#8b95a5]">
                          Encrypted remote route
                        </div>
                      </div>
                    </div>
                    <span className="shrink-0 font-mono text-[12px] text-[#d6dde8]">
                      100.64.0.12
                    </span>
                  </div>
                </div>

                <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-white/[0.07] bg-[#101319] px-3.5 py-2.5 text-[12px]">
                  <span className="inline-flex items-center gap-2 text-[#d6dde8]">
                    <span className="h-2 w-2 shrink-0 rounded-full bg-[#34d399]" />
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
