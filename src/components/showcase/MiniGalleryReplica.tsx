import { useEffect, useRef, useState } from 'react'
import {
  ArrowUp,
  Check,
  CheckCircle2,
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
  { id: 'm9', label: 'desk-dusk.jpg', scene: 'desk', mediaType: 'photo', album: 'camera' },
]

const FILTER_CHIPS: { id: FilterKind; label: string; count?: number }[] = [
  { id: 'all', label: 'All' },
  { id: 'photos', label: 'Photos' },
  { id: 'videos', label: 'Videos' },
  { id: 'camera', label: 'Camera', count: 7 },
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
  const [multiSelectMode, setMultiSelectMode] = useState<boolean>(false)
  const [selectedOrder, setSelectedOrder] = useState<string[]>([])
  const [focusedItemId, setFocusedItemId] = useState<string>(GALLERY_ITEMS[0].id)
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

  const selectedTarget =
    TARGET_DEVICES.find((d) => d.id === selectedTargetId) ?? TARGET_DEVICES[0]

  const visibleItems = GALLERY_ITEMS.filter((item) => {
    if (activeFilter === 'photos') return item.mediaType === 'photo'
    if (activeFilter === 'videos') return item.mediaType === 'video'
    if (activeFilter === 'camera') return item.album === 'camera'
    if (activeFilter === 'screenshots') return item.album === 'screenshots'
    return true
  })

  const activeFocusedId = visibleItems.some((item) => item.id === focusedItemId)
    ? focusedItemId
    : (visibleItems[0]?.id ?? null)

  const activeBatchCount =
    selectedOrder.length > 0 ? selectedOrder.length : activeFocusedId ? 1 : 0

  const subtitleText =
    selectedOrder.length > 0
      ? `${selectedOrder.length} selected · Drag up or tap Send`
      : multiSelectMode
        ? 'Tap items to select multiple'
        : 'Hold & drag up to portal'

  const ctaText =
    beamStatus === 'beaming'
      ? `Sending to ${selectedTarget.name}...`
      : beamStatus === 'sent'
        ? beamSummary
        : activeBatchCount > 1
          ? `Send ${activeBatchCount} to ${selectedTarget.name}`
          : `Send to ${selectedTarget.name}`

  const triggerBeam = (count: number) => {
    if (count <= 0 || beamStatus === 'beaming') return
    clearScheduled()
    const itemWord = count === 1 ? '1 item' : `${count} items`
    setBeamStatus('beaming')
    setBeamSummary(`Sent ${itemWord} to ${selectedTarget.name}`)

    scheduleTimer(() => {
      setBeamStatus('sent')
      setSelectedOrder([])
      setMultiSelectMode(false)
    }, 620)

    scheduleTimer(() => {
      setBeamStatus('idle')
    }, 2400)
  }

  const handleToggleSelectMode = () => {
    if (multiSelectMode) {
      setMultiSelectMode(false)
      setSelectedOrder([])
    } else {
      setMultiSelectMode(true)
    }
  }

  const handleTileTap = (item: GalleryMediaItem) => {
    if (multiSelectMode) {
      setSelectedOrder((prev) =>
        prev.includes(item.id) ? prev.filter((id) => id !== item.id) : [...prev, item.id],
      )
      return
    }
    if (activeFocusedId === item.id) {
      triggerBeam(1)
    } else {
      setFocusedItemId(item.id)
    }
  }

  const handleFilesTap = () => {
    setFilesNotice(true)
    scheduleTimer(() => setFilesNotice(false), 1800)
  }

  const handleSheetReset = () => {
    clearScheduled()
    setMultiSelectMode(false)
    setSelectedOrder([])
    setActiveFilter('all')
    setFocusedItemId(GALLERY_ITEMS[0].id)
    setBeamStatus('idle')
  }

  const portalActive = beamStatus === 'beaming'

  return (
    <div className="mx-auto flex w-full max-w-[368px] flex-col items-center">
      {/* Authentic Android QuickBeamSheetOverlayScreen viewport */}
      <div
        className="relative flex w-full flex-col justify-end overflow-hidden rounded-[30px] border border-[#e2f0ff]/[0.13] bg-[#05070d] shadow-[0_24px_64px_-14px_rgba(0,0,0,0.82)]"
        style={{
          backgroundImage:
            'radial-gradient(ellipse 84% 48% at 50% 0%, rgba(28, 44, 74, 0.52) 0%, rgba(8, 12, 22, 0.92) 55%, #05070d 100%)',
        }}
      >
        {/* Top Celestial Edge Portal Glow (ignites when beaming) */}
        <motion.div
          aria-hidden="true"
          animate={{
            opacity: portalActive ? 1 : 0.28,
            scaleX: portalActive ? 1.06 : 0.94,
          }}
          transition={{ duration: 0.35, ease: [0.22, 1, 0.36, 1] }}
          className="pointer-events-none absolute inset-x-0 top-0 h-[112px]"
          style={{
            background: portalActive
              ? 'radial-gradient(ellipse 72% 80% at 50% 0%, rgba(242, 250, 255, 0.72) 0%, rgba(186, 230, 253, 0.34) 36%, rgba(125, 211, 252, 0.12) 64%, transparent 100%)'
              : 'radial-gradient(ellipse 56% 52% at 50% 0%, rgba(186, 230, 253, 0.18) 0%, transparent 100%)',
          }}
        />

        {/* Android Status Bar + Top Scrim Area */}
        <div className="relative z-10 flex items-center justify-between px-5 pt-3 pb-2 text-[11px] font-medium text-[#d8e7fa]/80">
          <span className="tabular-nums">9:41</span>
          <div className="h-[14px] w-[14px] rounded-full bg-[#0b0f18] ring-1 ring-white/[0.08]" />
          <div className="flex items-center gap-1.5 text-[#d8e7fa]/75">
            <Wifi className="h-3 w-3" />
            <span className="inline-flex h-[9px] w-[16px] items-center rounded-[2.5px] border border-white/40 p-[1px]">
              <span className="h-full w-[78%] rounded-[1px] bg-[#f4f8ff]" />
            </span>
          </div>
        </div>

        {/* Celestial Whisper Pill during Beam Suction */}
        <div className="relative z-10 flex h-[38px] items-center justify-center px-4">
          <AnimatePresence mode="wait">
            {portalActive ? (
              <motion.div
                key="portal-beaming"
                initial={{ opacity: 0, y: -8, scale: 0.92 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: -6, scale: 0.94 }}
                transition={{ duration: 0.22 }}
                className="inline-flex items-center gap-2 rounded-full border border-[#e2f0ff]/35 bg-[#0e1525]/90 px-3.5 py-1 text-[11.5px] font-medium text-[#f2faff] shadow-[0_10px_28px_rgba(0,0,0,0.45),0_0_18px_rgba(186,230,253,0.28)]"
              >
                <span className="h-[6px] w-[6px] rounded-full bg-[#bae6fd] shadow-[0_0_8px_rgba(186,230,253,0.9)]" />
                <span>Beaming to {selectedTarget.name}</span>
              </motion.div>
            ) : filesNotice ? (
              <motion.div
                key="files-notice"
                initial={{ opacity: 0, y: -6 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, y: -4 }}
                className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.12] bg-[#14171e]/92 px-3 py-1 text-[11px] text-[#c7d0df]"
              >
                <Paperclip className="h-3 w-3 text-[#bae6fd]" />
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

        {/* Exact QuickBeamSheetOverlayScreen Bottom Sheet */}
        <div
          className="relative z-10 flex flex-col rounded-t-[28px] pt-[10px] pb-[14px]"
          style={{
            background:
              'radial-gradient(ellipse 62% 70% at 50% 0%, rgba(186, 230, 253, 0.12) 0%, rgba(226, 240, 255, 0.02) 52%, transparent 100%), linear-gradient(180deg, rgba(17, 25, 43, 0.96) 0%, rgba(8, 12, 21, 0.99) 100%)',
            boxShadow:
              '0 -12px 32px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(226, 240, 255, 0.30)',
          }}
        >
          {/* Specular side-rim overlay matching drawRoundRect top-fade stroke */}
          <div
            aria-hidden="true"
            className="pointer-events-none absolute inset-0 rounded-t-[28px] border-x border-t border-[#e2f0ff]/[0.16]"
          />

          {/* Ice-pearl grab handle (36dp x 4dp, Color(0x38E2F0FF)) */}
          <div className="mx-auto h-[4px] w-[36px] rounded-full bg-[#e2f0ff]/[0.22]" />

          {/* Header: Vela emblem + Quick Beam title + Select + Files + Close */}
          <div className="mt-[11px] flex items-center justify-between gap-1.5 px-[12px] sm:gap-2 sm:px-[16px]">
            <div className="flex min-w-0 flex-1 items-center gap-[7px] sm:gap-[9px]">
              <div className="flex h-[25px] w-[25px] shrink-0 items-center justify-center rounded-[7px] border border-white/[0.1] bg-[#14171e] sm:h-[28px] sm:w-[28px] sm:rounded-[8px]">
                <VelaLogo className="h-[15px] w-[15px] text-[#f5f7fa] sm:h-[17px] sm:w-[17px]" />
              </div>
              <div className="min-w-0 flex-1">
                <div className="truncate text-[13.5px] font-semibold leading-tight tracking-[-0.015em] text-[#f5f7fa] sm:text-[15px]">
                  Quick Beam
                </div>
                <div className="truncate text-[10px] leading-snug text-[#8b95a5] sm:text-[10.5px]">
                  {subtitleText}
                </div>
              </div>
            </div>

            <div className="flex shrink-0 items-center gap-[4px] sm:gap-[5px]">
              {/* Select / Cancel pill */}
              <button
                type="button"
                onClick={handleToggleSelectMode}
                aria-pressed={multiSelectMode}
                className={`inline-flex h-[27px] cursor-pointer items-center gap-[3.5px] rounded-full border px-[7.5px] text-[10.5px] font-medium transition-colors sm:h-[29px] sm:gap-[4px] sm:px-[9px] sm:text-[11px] ${
                  multiSelectMode
                    ? 'border-white/[0.16] bg-[#1e2330] text-[#f5f7fa]'
                    : 'border-white/[0.08] bg-[#14171e] text-[#8b95a5] hover:text-[#d6dde8]'
                }`}
              >
                <CheckCircle2
                  className={`h-[12px] w-[12px] shrink-0 sm:h-[12.5px] sm:w-[12.5px] ${
                    multiSelectMode ? 'text-[#bae6fd]' : 'text-[#8b95a5]'
                  }`}
                />
                <span>{multiSelectMode ? 'Cancel' : 'Select'}</span>
              </button>

              {/* QuietGlassButton "Files" */}
              <button
                type="button"
                onClick={handleFilesTap}
                className="inline-flex h-[27px] cursor-pointer items-center gap-[3.5px] rounded-[9px] border border-white/[0.08] bg-[#242a38] px-[7.5px] text-[10.5px] font-medium text-[#f5f7fa] transition-colors hover:bg-[#2c3344] sm:h-[29px] sm:gap-[4px] sm:rounded-[10px] sm:px-[9px] sm:text-[11px]"
              >
                <Paperclip className="h-[12px] w-[12px] shrink-0 text-[#bae6fd] sm:h-[12.5px] sm:w-[12.5px]" />
                <span>Files</span>
              </button>

              {/* Close circle button */}
              <button
                type="button"
                onClick={handleSheetReset}
                aria-label="Reset Quick Beam selection"
                className="inline-flex h-[27px] w-[27px] shrink-0 cursor-pointer items-center justify-center rounded-full border border-white/[0.08] bg-[#242a38] text-[#8b95a5] transition-colors hover:text-[#f5f7fa] sm:h-[29px] sm:w-[29px]"
              >
                <X className="h-[13.5px] w-[13.5px] sm:h-[14.5px] sm:w-[14.5px]" />
              </button>
            </div>
          </div>

          {/* Target Device Selector Chips */}
          <div className="no-scrollbar mt-[10px] flex items-center gap-[7px] overflow-x-auto px-[12px] sm:px-[16px]">
            {TARGET_DEVICES.map((dev) => {
              const isSelected = selectedTarget.id === dev.id
              return (
                <button
                  key={dev.id}
                  type="button"
                  onClick={() => setSelectedTargetId(dev.id)}
                  className={`inline-flex shrink-0 cursor-pointer items-center gap-[6px] rounded-[14px] border px-[10.5px] py-[6px] text-[11.5px] whitespace-nowrap transition-colors ${
                    isSelected
                      ? 'border-white/[0.16] bg-[#1e2330] font-semibold text-[#f5f7fa]'
                      : 'border-white/[0.08] bg-[#14171e] font-medium text-[#8b95a5] hover:text-[#d6dde8]'
                  }`}
                >
                  <DeviceGlyph
                    kind={dev.kind}
                    className={`h-[13.5px] w-[13.5px] shrink-0 ${
                      isSelected ? 'text-[#bae6fd]' : 'text-[#8b95a5]'
                    }`}
                  />
                  <span>{dev.name}</span>
                  <span
                    className={`h-[5.5px] w-[5.5px] shrink-0 rounded-full ${
                      dev.online ? 'bg-[#34d399]' : 'bg-[#8b95a5]/70'
                    }`}
                  />
                </button>
              )
            })}
          </div>

          {/* Album Filter Chips (QuickAlbumChip) */}
          <div className="no-scrollbar mt-[9px] flex items-center gap-[6px] overflow-x-auto px-[12px] sm:px-[16px]">
            {FILTER_CHIPS.map((chip) => {
              const isSelected = activeFilter === chip.id
              return (
                <button
                  key={chip.id}
                  type="button"
                  onClick={() => setActiveFilter(chip.id)}
                  className={`inline-flex h-[28px] shrink-0 cursor-pointer items-center gap-[5px] rounded-full border px-[10.5px] text-[11.5px] whitespace-nowrap transition-colors ${
                    isSelected
                      ? 'border-white/[0.16] bg-[#1e2330] font-semibold text-[#f5f7fa]'
                      : 'border-white/[0.08] bg-[#14171e] font-medium text-[#8b95a5] hover:text-[#d6dde8]'
                  }`}
                >
                  <span>{chip.label}</span>
                  {chip.count !== undefined && (
                    <span
                      className={`text-[10px] font-medium tabular-nums ${
                        isSelected ? 'text-[#bae6fd]' : 'text-[#555e70]'
                      }`}
                    >
                      {chip.count}
                    </span>
                  )}
                </button>
              )
            })}
          </div>

          {/* 3-Column Paginated Mini-Gallery Grid (QuickDragGalleryTile) */}
          <div className="thin-dark-scroll mt-[10px] max-h-[240px] overflow-y-auto px-[12px] py-[2px] sm:px-[16px]">
            <div className="grid grid-cols-3 gap-[8px]">
              {visibleItems.map((item) => {
                const selectionIndex = selectedOrder.indexOf(item.id) + 1
                const isSelected = selectionIndex > 0
                const isSingleFocused = !multiSelectMode && activeFocusedId === item.id

                const borderStyle = isSelected
                  ? '1.5px solid rgba(186, 230, 253, 0.8)'
                  : isSingleFocused
                    ? '1px solid rgba(186, 230, 253, 0.42)'
                    : '1px solid rgba(226, 240, 255, 0.13)'

                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => handleTileTap(item)}
                    aria-label={item.label}
                    aria-pressed={isSelected || isSingleFocused}
                    style={{ border: borderStyle }}
                    className={`relative aspect-square w-full cursor-pointer overflow-hidden rounded-[16px] bg-[#0a101d] transition-transform duration-150 ${
                      isSelected ? 'scale-[0.96]' : 'hover:scale-[0.985]'
                    }`}
                  >
                    <SceneArtwork scene={item.scene} className="h-full w-full" />

                    {/* Selected dark tint overlay */}
                    {isSelected && (
                      <div
                        aria-hidden="true"
                        className="pointer-events-none absolute inset-0 bg-[#05070d]/[0.16]"
                      />
                    )}

                    {/* Video duration micro-pill */}
                    {item.mediaType === 'video' && item.duration && (
                      <span className="pointer-events-none absolute bottom-[5px] left-[5px] inline-flex items-center gap-[2px] rounded-full border border-[#e2f0ff]/[0.18] bg-[#070b14]/[0.72] px-[5.5px] py-[1.5px] text-[9.5px] font-medium tabular-nums text-[#f2faff]">
                        <Play className="h-[8.5px] w-[8.5px] fill-current" />
                        {item.duration}
                      </span>
                    )}

                    {/* Multi-select numbered Lunar Pearl badge (or subtle selection ring) */}
                    {isSelected ? (
                      <span className="pointer-events-none absolute top-[6px] right-[6px] inline-flex h-[22px] w-[22px] items-center justify-center rounded-full bg-[#f2f7ff]/[0.92] text-[11px] font-bold text-[#0b1120] shadow-[0_2px_6px_rgba(0,0,0,0.45)]">
                        {selectionIndex}
                      </span>
                    ) : multiSelectMode ? (
                      <span
                        aria-hidden="true"
                        className="pointer-events-none absolute top-[6px] right-[6px] h-[22px] w-[22px] rounded-full border-[1.2px] border-[#e2f0ff]/[0.56] bg-[#070b14]/[0.44]"
                      />
                    ) : null}
                  </button>
                )
              })}
            </div>
          </div>

          {/* PearlPrimaryButton CTA (height 42dp, radius 10dp, #F5F7FA fill, #14171E ink) */}
          <div className="mt-[11px] px-[12px] sm:px-[16px]">
            <motion.button
              type="button"
              whileTap={{ scale: 0.985 }}
              onClick={() => triggerBeam(activeBatchCount)}
              className="inline-flex h-[42px] w-full cursor-pointer items-center justify-center gap-[6px] rounded-[10px] bg-[#f5f7fa] px-[14px] text-[12.5px] font-semibold text-[#14171e] transition-colors hover:bg-white"
            >
              {beamStatus === 'sent' ? (
                <Check className="h-[15px] w-[15px] shrink-0 text-[#059669]" />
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
