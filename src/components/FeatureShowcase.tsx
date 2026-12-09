import { useEffect, useState } from 'react'
import type { LucideIcon } from 'lucide-react'
import {
  BatteryFull,
  ChevronDown,
  ChevronLeft,
  Clipboard,
  FileArchive,
  FileCode2,
  FileImage,
  History,
  Laptop,
  Send,
  ShieldCheck,
  Smartphone,
  Wifi,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'

interface FeatureShowcaseProps {
  screenshotSrc?: string
}

interface MetadataRow {
  label: string
  value: string
}

interface FeatureItem {
  id: string
  name: string
  meta: string
  icon: LucideIcon
  previewTitle: string
  previewSubtitle: string
  previewBadge: string
  accentGradient: string
  info: MetadataRow[]
}

interface ShowcaseFeature {
  id: string
  label: string
  icon: LucideIcon
  query: string
  sectionLabel: string
  filterLabel: string
  actionLabel: string
  items: FeatureItem[]
}

const FEATURES: ShowcaseFeature[] = [
  {
    id: 'instant-send',
    label: 'Instant Send',
    icon: Send,
    query: 'send design-pack',
    sectionLabel: 'Today',
    filterLabel: 'Files & Folders',
    actionLabel: 'Send Now',
    items: [
      {
        id: 'design-pack',
        name: 'design-pack.zip',
        meta: '42.8 MB',
        icon: FileArchive,
        previewTitle: 'design-pack.zip',
        previewSubtitle: 'Ready for direct LAN transfer',
        previewBadge: 'Direct P2P • 1.24 Gbps',
        accentGradient: 'from-blue-500/25 via-sky-500/10 to-transparent',
        info: [
          { label: 'Destination', value: 'MacBook Pro • LAN' },
          { label: 'Protocol', value: 'Direct P2P' },
          { label: 'Speed', value: '1.24 Gbps' },
          { label: 'Size', value: '42.8 MB' },
          { label: 'Status', value: 'Ready' },
        ],
      },
      {
        id: 'hero-preview',
        name: 'hero-preview.png',
        meta: '4.2 MB',
        icon: FileImage,
        previewTitle: 'hero-preview.png',
        previewSubtitle: 'Lossless image stream',
        previewBadge: '1920 × 1080 • PNG',
        accentGradient: 'from-sky-500/25 via-indigo-500/10 to-transparent',
        info: [
          { label: 'Destination', value: 'Pixel 9 Pro • Wi-Fi' },
          { label: 'Protocol', value: 'QUIC Stream' },
          { label: 'Dimensions', value: '1920 × 1080' },
          { label: 'Size', value: '4.2 MB' },
          { label: 'Status', value: 'Ready' },
        ],
      },
      {
        id: 'release-notes',
        name: 'release-notes.md',
        meta: '18 KB',
        icon: FileCode2,
        previewTitle: 'release-notes.md',
        previewSubtitle: 'Instant document drop',
        previewBadge: 'Markdown • UTF-8',
        accentGradient: 'from-cyan-500/20 via-blue-500/10 to-transparent',
        info: [
          { label: 'Destination', value: 'Studio PC • LAN' },
          { label: 'Protocol', value: 'Direct P2P' },
          { label: 'Type', value: 'Markdown' },
          { label: 'Size', value: '18 KB' },
          { label: 'Status', value: 'Ready' },
        ],
      },
    ],
  },
  {
    id: 'nearby-radar',
    label: 'Nearby Devices',
    icon: Wifi,
    query: 'nearby',
    sectionLabel: 'Local Network',
    filterLabel: 'All Devices',
    actionLabel: 'Connect Device',
    items: [
      {
        id: 'pixel-9',
        name: 'Pixel 9 Pro',
        meta: 'Android • 2 ms',
        icon: Smartphone,
        previewTitle: 'Pixel 9 Pro',
        previewSubtitle: 'Discovered automatically on local Wi-Fi',
        previewBadge: 'Paired • Wi-Fi 6E',
        accentGradient: 'from-blue-500/25 via-cyan-500/10 to-transparent',
        info: [
          { label: 'OS', value: 'Android 15' },
          { label: 'Network', value: 'Local Wi-Fi 6E' },
          { label: 'Latency', value: '2 ms' },
          { label: 'Trust Status', value: 'Verified Peer' },
        ],
      },
      {
        id: 'thinkpad-x1',
        name: 'ThinkPad X1',
        meta: 'Linux • 1 ms',
        icon: Laptop,
        previewTitle: 'ThinkPad X1',
        previewSubtitle: 'VelaDrop Daemon active',
        previewBadge: 'Online • Gigabit LAN',
        accentGradient: 'from-sky-500/20 via-blue-500/10 to-transparent',
        info: [
          { label: 'OS', value: 'Ubuntu 24.04' },
          { label: 'Network', value: 'Gigabit LAN' },
          { label: 'Latency', value: '1 ms' },
          { label: 'Trust Status', value: 'Verified Peer' },
        ],
      },
      {
        id: 'studio-pc',
        name: 'Studio PC',
        meta: 'Windows • 3 ms',
        icon: Laptop,
        previewTitle: 'Studio PC',
        previewSubtitle: 'Ready to receive files',
        previewBadge: 'Online • Windows 11',
        accentGradient: 'from-indigo-500/20 via-sky-500/10 to-transparent',
        info: [
          { label: 'OS', value: 'Windows 11' },
          { label: 'Network', value: 'Local Wi-Fi' },
          { label: 'Latency', value: '3 ms' },
          { label: 'Trust Status', value: 'PIN Verified' },
        ],
      },
    ],
  },
  {
    id: 'transfer-history',
    label: 'Transfer History',
    icon: History,
    query: 'history',
    sectionLabel: 'Today',
    filterLabel: 'Completed',
    actionLabel: 'Open File',
    items: [
      {
        id: 'veladrop-exe',
        name: 'veladrop-v1.0.exe',
        meta: '24.1 MB • Sent',
        icon: FileArchive,
        previewTitle: 'veladrop-v1.0.exe',
        previewSubtitle: 'Completed in 0.4s without cloud upload',
        previewBadge: 'Sent • 0.4s',
        accentGradient: 'from-blue-500/25 via-indigo-500/10 to-transparent',
        info: [
          { label: 'Peer', value: 'Studio PC' },
          { label: 'Direction', value: 'Outgoing' },
          { label: 'Duration', value: '0.4 sec' },
          { label: 'Size', value: '24.1 MB' },
        ],
      },
      {
        id: 'product-demo',
        name: 'product-demo.mp4',
        meta: '128 MB • Received',
        icon: FileImage,
        previewTitle: 'product-demo.mp4',
        previewSubtitle: 'Saved to ~/Downloads/VelaDrop',
        previewBadge: 'Received • 1.1s',
        accentGradient: 'from-sky-500/20 via-cyan-500/10 to-transparent',
        info: [
          { label: 'Peer', value: 'Pixel 9 Pro' },
          { label: 'Direction', value: 'Incoming' },
          { label: 'Duration', value: '1.1 sec' },
          { label: 'Size', value: '128 MB' },
        ],
      },
      {
        id: 'brand-assets',
        name: 'brand-assets.fig',
        meta: '14.6 MB • Sent',
        icon: FileCode2,
        previewTitle: 'brand-assets.fig',
        previewSubtitle: 'Verified SHA-256 checksum',
        previewBadge: 'Sent • 0.2s',
        accentGradient: 'from-teal-500/20 via-sky-500/10 to-transparent',
        info: [
          { label: 'Peer', value: 'ThinkPad X1' },
          { label: 'Direction', value: 'Outgoing' },
          { label: 'Duration', value: '0.2 sec' },
          { label: 'Size', value: '14.6 MB' },
        ],
      },
    ],
  },
  {
    id: 'encryption',
    label: 'E2E Encryption',
    icon: ShieldCheck,
    query: 'security',
    sectionLabel: 'Zero-Cloud',
    filterLabel: 'Active Guard',
    actionLabel: 'Verify Key',
    items: [
      {
        id: 'tls-aes',
        name: 'TLS 1.3 + AES-256-GCM',
        meta: 'Active Cipher',
        icon: ShieldCheck,
        previewTitle: 'End-to-End Encrypted',
        previewSubtitle: 'Every packet is encrypted before leaving your device',
        previewBadge: 'TLS 1.3 • AES-256-GCM',
        accentGradient: 'from-blue-500/25 via-sky-500/10 to-transparent',
        info: [
          { label: 'Cipher', value: 'AES-256-GCM' },
          { label: 'Relay', value: 'None (Direct LAN)' },
          { label: 'Key Exchange', value: 'X25519 Ephemeral' },
          { label: 'Audit', value: 'Verified' },
        ],
      },
      {
        id: 'local-discovery',
        name: 'Local-Only Discovery',
        meta: 'mDNS Private',
        icon: Wifi,
        previewTitle: 'Zero Cloud Footprint',
        previewSubtitle: 'Files never touch external servers or buckets',
        previewBadge: 'Private Subnet Only',
        accentGradient: 'from-sky-500/20 via-indigo-500/10 to-transparent',
        info: [
          { label: 'Discovery', value: 'mDNS Local' },
          { label: 'Relay', value: 'Disabled' },
          { label: 'Telemetry', value: 'Zero Logs' },
          { label: 'Audit', value: 'Passed' },
        ],
      },
      {
        id: 'pin-pair',
        name: 'PIN Pair Verification',
        meta: '6-Digit Match',
        icon: ShieldCheck,
        previewTitle: 'Device Fingerprinting',
        previewSubtitle: 'Confirm peer identity with one-tap PIN check',
        previewBadge: 'Trust on First Use',
        accentGradient: 'from-cyan-500/20 via-blue-500/10 to-transparent',
        info: [
          { label: 'Pairing', value: '6-Digit SAS' },
          { label: 'Storage', value: 'OS Keychain' },
          { label: 'Revocation', value: 'Instant' },
          { label: 'Audit', value: 'Active' },
        ],
      },
    ],
  },
  {
    id: 'clipboard-sync',
    label: 'Clipboard Sync',
    icon: Clipboard,
    query: 'clipboard',
    sectionLabel: 'Text & Links',
    filterLabel: 'All Snippets',
    actionLabel: 'Copy to Clipboard',
    items: [
      {
        id: 'room-link',
        name: 'veladrop.app/room/4821',
        meta: 'URL • Just now',
        icon: Clipboard,
        previewTitle: 'https://veladrop.app/room/4821',
        previewSubtitle: 'Shared instantly from Pixel 9 Pro',
        previewBadge: 'Synced • Link',
        accentGradient: 'from-blue-500/25 via-sky-500/10 to-transparent',
        info: [
          { label: 'Source', value: 'Pixel 9 Pro' },
          { label: 'Type', value: 'URL Link' },
          { label: 'Length', value: '30 chars' },
          { label: 'Synced', value: 'Just now' },
        ],
      },
      {
        id: 'env-snippet',
        name: 'API_ENDPOINT=https://local',
        meta: 'Env • 2m ago',
        icon: FileCode2,
        previewTitle: 'API_ENDPOINT=https://local:8443',
        previewSubtitle: 'Encrypted clipboard snippet',
        previewBadge: 'Synced • Plaintext',
        accentGradient: 'from-indigo-500/20 via-blue-500/10 to-transparent',
        info: [
          { label: 'Source', value: 'ThinkPad X1' },
          { label: 'Type', value: 'Code Snippet' },
          { label: 'Length', value: '31 chars' },
          { label: 'Synced', value: '2m ago' },
        ],
      },
      {
        id: 'meeting-notes',
        name: 'Meeting notes — Q4 launch',
        meta: 'Text • 8m ago',
        icon: Clipboard,
        previewTitle: 'Meeting notes — Q4 launch',
        previewSubtitle: 'Cross-device clipboard history',
        previewBadge: 'Synced • Text',
        accentGradient: 'from-teal-500/20 via-blue-500/10 to-transparent',
        info: [
          { label: 'Source', value: 'Studio PC' },
          { label: 'Type', value: 'Text' },
          { label: 'Length', value: '142 chars' },
          { label: 'Synced', value: '8m ago' },
        ],
      },
    ],
  },
]

export function FeatureShowcase({ screenshotSrc }: FeatureShowcaseProps) {
  const [activeFeatureIndex, setActiveFeatureIndex] = useState(0)
  const [activeItemIndex, setActiveItemIndex] = useState(0)
  const [isPaused, setIsPaused] = useState(false)
  const [typingState, setTypingState] = useState({
    featureId: FEATURES[0].id,
    count: FEATURES[0].query.length,
  })

  const activeFeature = FEATURES[activeFeatureIndex] ?? FEATURES[0]
  const activeItem =
    activeFeature.items[activeItemIndex] ?? activeFeature.items[0]
  const typedQuery =
    typingState.featureId === activeFeature.id
      ? activeFeature.query.slice(0, typingState.count)
      : ''

  useEffect(() => {
    if (isPaused || screenshotSrc) return

    const timer = window.setInterval(() => {
      setActiveFeatureIndex((prev) => (prev + 1) % FEATURES.length)
      setActiveItemIndex(0)
    }, 5500)

    return () => window.clearInterval(timer)
  }, [isPaused, screenshotSrc])

  useEffect(() => {
    if (screenshotSrc) return

    const featureId = activeFeature.id
    const totalLength = activeFeature.query.length
    let charIndex = 0

    const interval = window.setInterval(() => {
      charIndex += 1
      setTypingState({ featureId, count: charIndex })
      if (charIndex >= totalLength) {
        window.clearInterval(interval)
      }
    }, 55)

    return () => window.clearInterval(interval)
  }, [activeFeature.id, activeFeature.query.length, screenshotSrc])

  const handleSelectFeature = (index: number) => {
    setIsPaused(true)
    setActiveFeatureIndex(index)
    setActiveItemIndex(0)
  }

  const ActiveFeatureIcon = activeFeature.icon
  const ActiveItemIcon = activeItem.icon

  return (
    <div
      onMouseEnter={() => setIsPaused(true)}
      onMouseLeave={() => setIsPaused(false)}
      className="mx-auto max-w-5xl rounded-[24px] border border-white/[0.1] bg-[#070a12] p-1.5 shadow-[0_30px_100px_rgba(0,0,0,0.9),0_0_90px_-30px_rgba(59,130,246,0.28),inset_0_1px_0_rgba(255,255,255,0.1)]"
    >
      <div className="showcase-wallpaper relative overflow-hidden rounded-[18px] border border-white/[0.06]">
        {/* macOS-style desktop menu bar */}
        <div className="flex items-center justify-between border-b border-white/[0.05] bg-black/35 px-4 py-2 text-[11px] text-[#b4c0d4] backdrop-blur-md">
          <div className="flex items-center gap-4">
            <span className="inline-flex items-center gap-1.5 font-semibold text-white">
              <img
                src="/logo.png"
                alt=""
                className="h-4 w-4 rounded object-cover"
              />
              VelaDrop
            </span>
            <span className="hidden sm:inline">File</span>
            <span className="hidden sm:inline">Transfer</span>
            <span className="hidden sm:inline">Devices</span>
            <span className="hidden md:inline">View</span>
            <span className="hidden md:inline">Help</span>
          </div>
          <div className="flex items-center gap-3 font-mono text-[10px] text-[#94a3b8]">
            <span className="inline-flex items-center gap-1">
              <Wifi className="h-3 w-3 text-blue-400" />
              <span className="hidden sm:inline">3 Peers • LAN</span>
            </span>
            <BatteryFull className="hidden h-3.5 w-3.5 sm:inline" />
            <span>9:41 AM</span>
          </div>
        </div>

        {screenshotSrc ? (
          <div className="p-4 sm:p-8">
            <img
              src={screenshotSrc}
              alt="VelaDrop App Screenshot"
              className="mx-auto block h-auto w-full max-w-4xl rounded-xl border border-white/[0.1] shadow-2xl"
            />
          </div>
        ) : (
          <>
            {/* Floating Command / Preview Window */}
            <div className="px-3 pt-6 pb-5 sm:px-8 sm:pt-9 sm:pb-6">
              <div className="mx-auto max-w-[760px] overflow-hidden rounded-2xl border border-white/[0.13] bg-[#0f131c]/92 text-left shadow-[0_24px_70px_rgba(0,0,0,0.82),inset_0_1px_0_rgba(255,255,255,0.1)] backdrop-blur-2xl">
                {/* Command Search Bar */}
                <div className="flex items-center justify-between gap-3 border-b border-white/[0.08] px-4 py-3">
                  <div className="flex items-center gap-2.5 text-sm text-white">
                    <ChevronLeft className="h-4 w-4 text-[#7d8ba1]" />
                    <span className="font-mono text-[13px] tracking-tight text-white">
                      {typedQuery}
                      <span className="animate-cursor-blink ml-0.5 inline-block h-4 w-[1.5px] translate-y-[2px] bg-blue-400" />
                    </span>
                  </div>
                  <div className="inline-flex items-center gap-1.5 rounded-md border border-white/[0.08] bg-white/[0.04] px-2.5 py-1 text-[11px] text-[#94a3b8]">
                    <ActiveFeatureIcon className="h-3 w-3 text-blue-400" />
                    <span>{activeFeature.filterLabel}</span>
                    <ChevronDown className="h-3 w-3 opacity-60" />
                  </div>
                </div>

                {/* Split Panel: Left List + Right Detail */}
                <div className="grid min-h-[270px] grid-cols-1 md:grid-cols-[245px_1fr]">
                  {/* Left selectable items */}
                  <div className="border-b border-white/[0.07] p-2.5 md:border-r md:border-b-0">
                    <p className="px-2.5 py-1.5 text-[11px] font-medium text-[#7d8ba1]">
                      {activeFeature.sectionLabel}
                    </p>
                    <div className="mt-0.5 space-y-1">
                      {activeFeature.items.map((item, idx) => {
                        const ItemIcon = item.icon
                        const isSelected = idx === activeItemIndex
                        return (
                          <button
                            key={item.id}
                            type="button"
                            onClick={() => {
                              setIsPaused(true)
                              setActiveItemIndex(idx)
                            }}
                            className={`flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors cursor-pointer ${
                              isSelected
                                ? 'bg-blue-500/15 text-white shadow-[inset_0_1px_0_rgba(147,197,253,0.12)]'
                                : 'text-[#94a3b8] hover:bg-white/[0.04] hover:text-white'
                            }`}
                          >
                            <span className="flex min-w-0 items-center gap-2">
                              <ItemIcon
                                className={`h-3.5 w-3.5 shrink-0 ${
                                  isSelected
                                    ? 'text-blue-400'
                                    : 'text-[#7d8ba1]'
                                }`}
                              />
                              <span className="truncate font-medium">
                                {item.name}
                              </span>
                            </span>
                            <span className="shrink-0 font-mono text-[10px] text-[#6d7c94]">
                              {item.meta}
                            </span>
                          </button>
                        )
                      })}
                    </div>
                  </div>

                  {/* Right visual preview + metadata */}
                  <div className="p-4">
                    <AnimatePresence mode="wait">
                      <motion.div
                        key={`${activeFeature.id}-${activeItem.id}`}
                        initial={{ opacity: 0, y: 6 }}
                        animate={{ opacity: 1, y: 0 }}
                        exit={{ opacity: 0, y: -6 }}
                        transition={{ duration: 0.18, ease: 'easeOut' }}
                        className="flex h-full flex-col justify-between gap-4"
                      >
                        <div
                          className={`relative overflow-hidden rounded-xl border border-white/[0.08] bg-gradient-to-br ${activeItem.accentGradient} p-4`}
                        >
                          <div className="flex items-start justify-between gap-3">
                            <div className="flex items-center gap-3">
                              <div className="flex h-10 w-10 items-center justify-center rounded-xl border border-white/[0.12] bg-black/40 text-white shadow-inner">
                                <ActiveItemIcon className="h-5 w-5 text-blue-400" />
                              </div>
                              <div>
                                <p className="text-sm font-semibold text-white">
                                  {activeItem.previewTitle}
                                </p>
                                <p className="mt-0.5 text-xs text-[#94a3b8]">
                                  {activeItem.previewSubtitle}
                                </p>
                              </div>
                            </div>
                            <span className="hidden rounded-full border border-white/[0.1] bg-black/45 px-2.5 py-0.5 font-mono text-[10px] text-[#e8edf5] sm:inline-block">
                              {activeItem.previewBadge}
                            </span>
                          </div>
                        </div>

                        <div>
                          <p className="mb-1.5 text-[11px] font-medium text-[#7d8ba1]">
                            Information
                          </p>
                          <div className="divide-y divide-white/[0.06] border-t border-white/[0.06]">
                            {activeItem.info.map((row) => (
                              <div
                                key={row.label}
                                className="flex items-center justify-between py-1.5 text-xs"
                              >
                                <span className="text-[#7d8ba1]">
                                  {row.label}
                                </span>
                                <span className="font-medium text-[#e8edf5]">
                                  {row.value}
                                </span>
                              </div>
                            ))}
                          </div>
                        </div>
                      </motion.div>
                    </AnimatePresence>
                  </div>
                </div>

                {/* Bottom Window Footer Bar */}
                <div className="flex items-center justify-between border-t border-white/[0.08] bg-white/[0.02] px-3.5 py-2 text-[11px]">
                  <div className="inline-flex items-center gap-2 rounded-md border border-white/[0.08] bg-white/[0.04] px-2 py-1 text-[#e8edf5]">
                    <span className="flex h-4 w-4 items-center justify-center rounded bg-gradient-to-b from-sky-400 to-blue-600 text-white">
                      <ActiveFeatureIcon className="h-2.5 w-2.5" />
                    </span>
                    <span className="font-medium">{activeFeature.label}</span>
                  </div>

                  <div className="flex items-center gap-3 text-[#94a3b8]">
                    <span className="inline-flex items-center gap-1.5 font-medium text-white">
                      {activeFeature.actionLabel}
                      <kbd className="rounded border border-white/[0.12] bg-white/[0.07] px-1.5 py-0.5 font-mono text-[10px] text-[#e8edf5]">
                        ↵
                      </kbd>
                    </span>
                    <span className="hidden items-center gap-1 sm:inline-flex">
                      <span>Actions</span>
                      <kbd className="rounded border border-white/[0.1] bg-white/[0.05] px-1.5 py-0.5 font-mono text-[10px]">
                        ⌘K
                      </kbd>
                    </span>
                  </div>
                </div>
              </div>
            </div>

            {/* Bottom Floating Feature Dock + Active Tooltip */}
            <div className="relative z-20 flex flex-col items-center pb-6 sm:pb-7">
              <AnimatePresence mode="wait">
                <motion.div
                  key={activeFeature.id}
                  initial={{ opacity: 0, y: 4 }}
                  animate={{ opacity: 1, y: 0 }}
                  exit={{ opacity: 0, y: -4 }}
                  transition={{ duration: 0.16, ease: 'easeOut' }}
                  className="rounded-lg border border-white/[0.12] bg-[#0e131e]/95 px-3 py-1 text-xs font-medium text-white shadow-lg"
                >
                  {activeFeature.label}
                </motion.div>
              </AnimatePresence>

              <div
                role="tablist"
                aria-label="Fitur utama VelaDrop"
                className="mt-2.5 inline-flex items-center gap-1.5 rounded-2xl border border-white/[0.1] bg-[#0c101a]/90 p-1.5 shadow-[0_12px_36px_rgba(0,0,0,0.7),inset_0_1px_0_rgba(255,255,255,0.08)] backdrop-blur-xl"
              >
                {FEATURES.map((feature, idx) => {
                  const Icon = feature.icon
                  const isActive = idx === activeFeatureIndex
                  return (
                    <button
                      key={feature.id}
                      type="button"
                      role="tab"
                      aria-selected={isActive}
                      aria-label={feature.label}
                      onClick={() => handleSelectFeature(idx)}
                      className="relative flex h-11 w-11 items-center justify-center rounded-xl transition-colors cursor-pointer"
                    >
                      {isActive && (
                        <motion.span
                          layoutId="feature-dock-active"
                          transition={{
                            type: 'spring',
                            stiffness: 420,
                            damping: 30,
                          }}
                          className="absolute inset-0 rounded-xl border border-sky-300/45 bg-blue-500/20 shadow-[0_0_24px_rgba(59,130,246,0.45),inset_0_1px_0_rgba(186,230,253,0.5)]"
                        />
                      )}
                      <Icon
                        className={`relative z-10 h-5 w-5 transition-colors ${
                          isActive
                            ? 'text-white'
                            : 'text-[#8492a8] hover:text-white'
                        }`}
                      />
                    </button>
                  )
                })}
              </div>
            </div>
          </>
        )}
      </div>
    </div>
  )
}
