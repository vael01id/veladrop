import { useEffect, useRef, useState } from 'react'
import {
  ArrowUp,
  Check,
  Clipboard,
  Laptop,
  Monitor,
  Paperclip,
  Play,
  Smartphone,
  Wifi,
  X,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import { SceneArtwork, type ArtSceneId } from '../ShowcaseArt'
import { VelaLogo } from '../VelaLogo'

type FilterKind = 'all' | 'photos' | 'videos' | 'camera' | 'screenshots'

interface TargetDevice {
  id: string
  name: string
  kind: 'desktop' | 'laptop' | 'phone'
  online: boolean
}

interface GalleryMediaItem {
  id: string
  label: string
  scene: ArtSceneId
  mediaType: 'photo' | 'video'
  album: 'camera' | 'screenshots'
  duration?: string
}

const TARGET_DEVICES: TargetDevice[] = [
  { id: 'studio-desktop', name: 'Studio Desktop', kind: 'desktop', online: true },
  { id: 'linux-workstation', name: 'Linux Workstation', kind: 'laptop', online: true },
  { id: 'galaxy-s25', name: 'Galaxy S25', kind: 'phone', online: false },
]

const GALLERY_ITEMS: GalleryMediaItem[] = [
  { id: 'm1', label: 'alpine-dusk.jpg', scene: 'alpine', mediaType: 'photo', album: 'camera' },
  { id: 'm2', label: 'tokyo-rain.mov', scene: 'tokyo', mediaType: 'video', album: 'camera', duration: '0:14' },
  { id: 'm3', label: 'concrete-sun.jpg', scene: 'brutalist', mediaType: 'photo', album: 'camera' },
  { id: 'm4', label: 'golden-coast.mov', scene: 'coast', mediaType: 'video', album: 'camera', duration: '0:42' },
  { id: 'm5', label: 'studio-leaf.jpg', scene: 'botanical', mediaType: 'photo', album: 'camera' },
  { id: 'm6', label: 'night-skyline.mov', scene: 'nebula', mediaType: 'video', album: 'camera', duration: '0:26' },
  { id: 'm7', label: 'tray-capture.png', scene: 'trayshot', mediaType: 'photo', album: 'screenshots' },
  { id: 'm8', label: 'layout-spec.png', scene: 'specshot', mediaType: 'photo', album: 'screenshots' },
]

const FILTER_CHIPS: { id: FilterKind; label: string; count?: number }[] = [
  { id: 'all', label: 'All' },
  { id: 'photos', label: 'Photos' },
  { id: 'videos', label: 'Videos' },
  { id: 'camera', label: 'Camera', count: 6 },
  { id: 'screenshots', label: 'Screenshots', count: 2 },
]

function DeviceGlyph({ kind, className }: { kind: TargetDevice['kind']; className?: string }) {
  if (kind === 'laptop') return <Laptop className={className} />
  if (kind === 'phone') return <Smartphone className={className} />
  return <Monitor className={className} />
}

export function MiniGalleryReplica() {
  const [selectedTargetId, setSelectedTargetId] = useState<string>(TARGET_DEVICES[0].id)
  const [activeFilter, setActiveFilter] = useState<FilterKind>('all')
  const [selectedOrder, setSelectedOrder] = useState<string[]>([GALLERY_ITEMS[0].id])
  const [beamStatus, setBeamStatus] = useState<'idle' | 'beaming' | 'sent'>('idle')
  const [beamSummary, setBeamSummary] = useState<string>('')
  const [filesNotice, setFilesNotice] = useState<boolean>(false)

  const timersRef = useRef<number[]>([])

  useEffect(() => {
    const timers = timersRef.current
    return () => {
      for (const t of timers) window.clearTimeout(t)
    }
  }, [])

  const scheduleTimer = (fn: () => void, ms: number) => {
    const id = window.setTimeout(fn, ms)
    timersRef.current.push(id)
  }

  const clearScheduled = () => {
    for (const t of timersRef.current) window.clearTimeout(t)
    timersRef.current = []
  }

  const orderedDevices = [...TARGET_DEVICES].sort(
    (a, b) => Number(b.online) - Number(a.online),
  )

  const selectedTarget =
    orderedDevices.find((d) => d.id === selectedTargetId) ?? orderedDevices[0]

  const visibleItems = GALLERY_ITEMS.filter((item) => {
    if (activeFilter === 'photos') return item.mediaType === 'photo'
    if (activeFilter === 'videos') return item.mediaType === 'video'
    if (activeFilter === 'camera') return item.album === 'camera'
    if (activeFilter === 'screenshots') return item.album === 'screenshots'
    return true
  })

  const selectedCount = selectedOrder.length

  const ctaText =
    beamStatus === 'beaming'
      ? `Sending to ${selectedTarget.name}...`
      : beamStatus === 'sent'
        ? beamSummary
        : selectedCount > 1
          ? `Send ${selectedCount} to ${selectedTarget.name}`
          : selectedCount === 1
            ? `Send to ${selectedTarget.name}`
            : `Select items for ${selectedTarget.name}`

  const triggerBeam = (label: string, clearSelection: boolean) => {
    if (beamStatus === 'beaming') return
    clearScheduled()
    setBeamStatus('beaming')
    setBeamSummary(label)

    scheduleTimer(() => {
      setBeamStatus('sent')
      if (clearSelection) {
        setSelectedOrder([])
      }
    }, 600)

    scheduleTimer(() => {
      setBeamStatus('idle')
    }, 2200)
  }

  const handleSendSelected = () => {
    if (selectedCount <= 0) return
    const itemWord = selectedCount === 1 ? '1 item' : `${selectedCount} items`
    triggerBeam(`Sent ${itemWord} to ${selectedTarget.name}`, true)
  }

  const handleSendClipboard = () => {
    triggerBeam(`Sent clipboard to ${selectedTarget.name}`, false)
  }

  const handleTileTap = (item: GalleryMediaItem) => {
    setSelectedOrder((prev) =>
      prev.includes(item.id) ? prev.filter((id) => id !== item.id) : [...prev, item.id],
    )
  }

  const handleFilesTap = () => {
    setFilesNotice(true)
    scheduleTimer(() => setFilesNotice(false), 1800)
  }

  const handleSheetReset = () => {
    clearScheduled()
    setSelectedOrder([])
    setActiveFilter('all')
    setBeamStatus('idle')
  }

  const portalActive = beamStatus === 'beaming'

  return (
    <div className="mx-auto flex w-full max-w-[368px] flex-col items-center">
      {/* Streamlined Android QuickBeamSheetOverlayScreen viewport */}
      <div className="relative flex w-full flex-col justify-end overflow-hidden rounded-[30px] border border-white/[0.11] bg-[#0b0d12] shadow-[0_24px_64px_-14px_rgba(0,0,0,0.82)]">
        {/* Restrained Lunar Top-Edge Portal Glow (ignites when beaming) */}
        <motion.div
          aria-hidden="true"
          animate={{
            opacity: portalActive ? 1 : 0.22,
            scaleX: portalActive ? 1.05 : 0.94,
          }}
          transition={{ duration: 0.34, ease: [0.22, 1, 0.36, 1] }}
          className="pointer-events-none absolute inset-x-0 top-0 h-[104px]"
          style={{
            background: portalActive
              ? 'radial-gradient(ellipse 68% 78% at 50% 0%, rgba(245, 247, 250, 0.52) 0%, rgba(203, 213, 225, 0.2) 40%, transparent 100%)'
              : 'radial-gradient(ellipse 52% 48% at 50% 0%, rgba(245, 247, 250, 0.14) 0%, transparent 100%)',
          }}
        />

        {/* Android Status Bar + Top Scrim Area */}
        <div className="relative z-10 flex items-center justify-between px-5 pt-3 pb-2 text-[11px] font-medium text-[#d6dde8]/80">
          <span className="tabular-nums">9:41</span>
          <div className="h-[14px] w-[14px] rounded-full bg-[#101319] ring-1 ring-white/[0.08]" />
          <div className="flex items-center gap-1.5 text-[#d6dde8]/75">
            <Wifi className="h-3 w-3" />
            <span className="inline-flex h-[9px] w-[16px] items-center rounded-[2.5px] border border-white/40 p-[1px]">
              <span className="h-full w-[78%] rounded-[1px] bg-[#f5f7fa]" />
            </span>
          </div>
        </div>

        {/* Lunar Whisper Pill during Beam */}
        <div className="relative z-10 flex h-[36px] items-center justify-center px-4">
          <AnimatePresence mode="wait">
            {portalActive ? (
              <motion.div
                key="portal-beaming"
                initial={{ opacity: 0, y: -8, scale: 0.92 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: -6, scale: 0.94 }}
                transition={{ duration: 0.2 }}
                className="inline-flex items-center gap-2 rounded-full border border-white/[0.16] bg-[#14171e]/95 px-3.5 py-1 text-[11.5px] font-medium text-[#f5f7fa] shadow-[0_10px_28px_rgba(0,0,0,0.45)]"
              >
                <span className="h-[5.5px] w-[5.5px] rounded-full bg-[#f5f7fa]" />
                <span>Beaming to {selectedTarget.name}</span>
              </motion.div>
            ) : filesNotice ? (
              <motion.div
                key="files-notice"
                initial={{ opacity: 0, y: -6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -4 }}
                className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.12] bg-[#14171e] px-3 py-1 text-[11px] text-[#d6dde8]"
              >
                <Paperclip className="h-3 w-3 text-[#d6dde8]" />
                <span>System document picker opens on Android</span>
              </motion.div>
            ) : (
              <motion.div
                key="portal-idle"
                initial={{ opacity: 0 }}
                animate={{ opacity: 0.72 }}
                exit={{ opacity: 0 }}
                className="text-[10.5px] tracking-[0.02em] text-[#8b95a5]"
              >
                Quick Beam · {selectedTarget.name}
              </motion.div>
            )}
          </AnimatePresence>
        </div>

        {/* Clean Solid Cool Slate-Obsidian Bottom Sheet (#14171E, zero blue wash) */}
        <div className="relative z-10 flex flex-col rounded-t-[26px] border-x border-t border-white/[0.10] bg-[#14171e] pt-[10px] pb-[14px] shadow-[0_-12px_32px_rgba(0,0,0,0.55)]">
          {/* Grab handle */}
          <div className="mx-auto h-[4px] w-[36px] rounded-full bg-white/[0.18]" />

          {/* Streamlined Header: Vela mark + Quick Beam | Clear (when selected) + Files + Close */}
          <div className="mt-[10px] flex items-center justify-between gap-2 px-[12px] sm:px-[16px]">
            <div className="flex min-w-0 items-center gap-[8px]">
              <div className="flex h-[26px] w-[26px] shrink-0 items-center justify-center rounded-[8px] border border-white/[0.10] bg-[#1a1e28]">
                <VelaLogo className="h-[15px] w-[15px] text-[#f5f7fa]" />
              </div>
              <span className="truncate text-[15px] font-semibold tracking-[-0.015em] text-[#f5f7fa]">
                Quick Beam
              </span>
            </div>

            <div className="flex shrink-0 items-center gap-[5px]">
              {selectedCount > 0 && (
                <button
                  type="button"
                  onClick={() => setSelectedOrder([])}
                  className="inline-flex h-[28px] cursor-pointer items-center rounded-[9px] border border-white/[0.10] bg-[#1e2330] px-[9px] text-[11px] font-medium text-[#d6dde8] transition-colors hover:bg-[#252b38] hover:text-[#f5f7fa]"
                >
                  Clear ({selectedCount})
                </button>
              )}

              <button
                type="button"
                onClick={handleFilesTap}
                className="inline-flex h-[28px] cursor-pointer items-center gap-[4px] rounded-[9px] border border-white/[0.10] bg-[#232936] px-[9px] text-[11px] font-medium text-[#f5f7fa] transition-colors hover:bg-[#2c3344]"
              >
                <Paperclip className="h-[12px] w-[12px] shrink-0 text-[#d6dde8]" />
                <span>Files</span>
              </button>

              <button
                type="button"
                onClick={handleSheetReset}
                aria-label="Reset Quick Beam selection"
                className="inline-flex h-[28px] w-[28px] shrink-0 cursor-pointer items-center justify-center rounded-full border border-white/[0.10] bg-[#232936] text-[#8b95a5] transition-colors hover:text-[#f5f7fa]"
              >
                <X className="h-[14px] w-[14px]" />
              </button>
            </div>
          </div>

          {/* Target Device Selector Chips (online first, pure white online dot) */}
          <div className="no-scrollbar mt-[10px] flex items-center gap-[7px] overflow-x-auto px-[12px] sm:px-[16px]">
            {orderedDevices.map((dev) => {
              const isSelected = selectedTarget.id === dev.id
              return (
                <button
                  key={dev.id}
                  type="button"
                  onClick={() => setSelectedTargetId(dev.id)}
                  className={`inline-flex shrink-0 cursor-pointer items-center gap-[6px] rounded-[12px] border px-[10.5px] py-[6px] text-[11.5px] whitespace-nowrap transition-colors ${
                    isSelected
                      ? 'border-white/[0.16] bg-[#1e2330] font-semibold text-[#f5f7fa]'
                      : 'border-white/[0.08] bg-[#1a1e28] font-medium text-[#8b95a5] hover:text-[#d6dde8]'
                  }`}
                >
                  <DeviceGlyph
                    kind={dev.kind}
                    className={`h-[13.5px] w-[13.5px] shrink-0 ${
                      isSelected ? 'text-[#f5f7fa]' : 'text-[#8b95a5]'
                    }`}
                  />
                  <span>{dev.name}</span>
                  <span
                    className={`h-[5.5px] w-[5.5px] shrink-0 rounded-full ${
                      dev.online ? 'bg-[#f5f7fa]' : 'bg-white/[0.22]'
                    }`}
                  />
                </button>
              )
            })}
          </div>

          {/* Compact 1-Line Clipboard Strip (outside media grid) */}
          <div className="mt-[9px] px-[12px] sm:px-[16px]">
            <div className="flex items-center justify-between gap-[8px] rounded-[10px] border border-white/[0.08] bg-[#1a1e28] py-[6px] pr-[6px] pl-[10px]">
              <div className="flex min-w-0 flex-1 items-center gap-[7px]">
                <Clipboard className="h-[13px] w-[13px] shrink-0 text-[#d6dde8]" />
                <span className="truncate font-mono text-[11px] text-[#8b95a5]">
                  https://vela.app/releases/v2.1.1
                </span>
              </div>
              <button
                type="button"
                onClick={handleSendClipboard}
                className="inline-flex h-[24px] shrink-0 cursor-pointer items-center rounded-[7px] border border-white/[0.12] bg-[#232936] px-[9px] text-[11px] font-medium text-[#f5f7fa] transition-colors hover:bg-[#2c3344]"
              >
                Send
              </button>
            </div>
          </div>

          {/* Album Filter Chips */}
          <div className="no-scrollbar mt-[9px] flex items-center gap-[6px] overflow-x-auto px-[12px] sm:px-[16px]">
            {FILTER_CHIPS.map((chip) => {
              const isSelected = activeFilter === chip.id
              return (
                <button
                  key={chip.id}
                  type="button"
                  onClick={() => setActiveFilter(chip.id)}
                  className={`inline-flex h-[27px] shrink-0 cursor-pointer items-center gap-[5px] rounded-full border px-[10px] text-[11.5px] whitespace-nowrap transition-colors ${
                    isSelected
                      ? 'border-white/[0.16] bg-[#1e2330] font-semibold text-[#f5f7fa]'
                      : 'border-white/[0.08] bg-[#1a1e28] font-medium text-[#8b95a5] hover:text-[#d6dde8]'
                  }`}
                >
                  <span>{chip.label}</span>
                  {chip.count !== undefined && (
                    <span
                      className={`text-[10px] font-medium tabular-nums ${
                        isSelected ? 'text-[#d6dde8]' : 'text-[#555e70]'
                      }`}
                    >
                      {chip.count}
                    </span>
                  )}
                </button>
              )
            })}
          </div>

          {/* Dense Modern 4-Column Gallery Grid (instant tap-to-select) */}
          <div className="thin-dark-scroll mt-[9px] max-h-[214px] overflow-y-auto px-[12px] py-[2px] sm:px-[16px]">
            <div className="grid grid-cols-4 gap-[4px]">
              {visibleItems.map((item) => {
                const selectionIndex = selectedOrder.indexOf(item.id) + 1
                const isSelected = selectionIndex > 0

                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => handleTileTap(item)}
                    aria-label={item.label}
                    aria-pressed={isSelected}
                    className={`relative aspect-square w-full cursor-pointer overflow-hidden rounded-[10px] bg-[#0b0d12] transition-transform duration-150 ${
                      isSelected
                        ? 'scale-[0.95] ring-[1.5px] ring-[#f5f7fa]/85'
                        : 'ring-1 ring-white/[0.08] hover:ring-white/[0.20]'
                    }`}
                  >
                    <SceneArtwork scene={item.scene} className="h-full w-full" />

                    {isSelected && (
                      <div
                        aria-hidden="true"
                        className="pointer-events-none absolute inset-0 bg-[#0b0d12]/[0.20]"
                      />
                    )}

                    {item.mediaType === 'video' && item.duration && (
                      <span className="pointer-events-none absolute bottom-[4px] left-[4px] inline-flex items-center gap-[2px] rounded-full border border-white/[0.14] bg-[#0b0d12]/[0.78] px-[4.5px] py-[1px] text-[8.5px] font-medium tabular-nums text-[#f5f7fa]">
                        <Play className="h-[7.5px] w-[7.5px] fill-current" />
                        {item.duration}
                      </span>
                    )}

                    {isSelected && (
                      <span className="pointer-events-none absolute top-[4px] right-[4px] inline-flex h-[19px] w-[19px] items-center justify-center rounded-full bg-[#f5f7fa] text-[10px] font-bold text-[#14171e] shadow-[0_2px_6px_rgba(0,0,0,0.45)]">
                        {selectionIndex}
                      </span>
                    )}
                  </button>
                )
              })}
            </div>
          </div>

          {/* Monochrome Primary CTA */}
          <div className="mt-[10px] px-[12px] sm:px-[16px]">
            <motion.button
              type="button"
              whileTap={{ scale: 0.985 }}
              onClick={handleSendSelected}
              className={`inline-flex h-[40px] w-full cursor-pointer items-center justify-center gap-[6px] rounded-[10px] px-[14px] text-[12.5px] font-semibold transition-colors ${
                selectedCount > 0 || beamStatus !== 'idle'
                  ? 'bg-[#f5f7fa] text-[#14171e] hover:bg-white'
                  : 'border border-white/[0.10] bg-[#1e2330] text-[#8b95a5]'
              }`}
            >
              {beamStatus === 'sent' ? (
                <Check className="h-[15px] w-[15px] shrink-0 text-[#14171e]" />
              ) : (
                <ArrowUp className="h-[15px] w-[15px] shrink-0" />
              )}
              <span className="truncate">{ctaText}</span>
            </motion.button>
          </div>
        </div>
      </div>
    </div>
  )
}
