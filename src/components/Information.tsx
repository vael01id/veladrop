import { useState } from 'react'
import { Lock } from 'lucide-react'
import { motion } from 'motion/react'

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const FOLDER_STACK = [
  {
    name: 'Images',
    count: '24',
    restX: -56,
    restY: 16,
    restRot: -10,
    fanX: -82,
    fanY: 6,
    fanRot: -14,
    z: 10,
  },
  {
    name: 'Videos',
    count: '8',
    restX: -19,
    restY: 6,
    restRot: -3.5,
    fanX: -28,
    fanY: -6,
    fanRot: -4.5,
    z: 20,
  },
  {
    name: 'Documents',
    count: '14',
    restX: 19,
    restY: 6,
    restRot: 3.5,
    fanX: 28,
    fanY: -6,
    fanRot: 4.5,
    z: 30,
  },
  {
    name: 'Archives',
    count: '5',
    restX: 56,
    restY: 16,
    restRot: 10,
    fanX: 82,
    fanY: 6,
    fanRot: 14,
    z: 40,
  },
] as const

const KEY_SHORTCUTS = [
  {
    id: 'paste',
    keys: ['Ctrl', '⇧', 'V'],
    feedback: 'Copied · Ready to paste',
  },
  {
    id: 'actions',
    keys: ['Ctrl', 'K'],
    feedback: 'Actions · Quick commands',
  },
  {
    id: 'send',
    keys: ['↵'],
    feedback: 'Sent · Direct to screen',
  },
  {
    id: 'esc',
    keys: ['Esc'],
    feedback: 'Dismissed · Back to focus',
  },
] as const

const FOOTPRINT_STATS = [
  { number: '~2.6', unit: 'MB', label: 'Windows installer' },
  { number: '~6', unit: 'MB', label: 'Idle memory' },
  { number: '~3.2', unit: 'MB', label: 'Android APK' },
] as const

function PeerPathVisual() {
  return (
    <div className="relative flex h-full w-full flex-col items-center justify-center px-4 sm:px-6">
      {/* Subtle monochrome top pill */}
      <div className="mb-5 inline-flex items-center gap-1.5 rounded-full border border-white/[0.10] bg-[#14171e] px-3 py-1 text-[11px] font-medium text-[#d6dde8] shadow-[inset_0_1px_0_rgba(255,255,255,0.06)]">
        <Lock className="h-3 w-3 text-[#f5f7fa]" />
        <span>Direct</span>
        <span className="text-[#5a6475]">·</span>
        <span className="text-[#8b95a5]">Wi-Fi or Tailscale</span>
      </div>

      {/* Phone <-> Desktop single-hop diagram */}
      <div className="flex w-full max-w-[336px] items-center justify-between gap-3">
        {/* Minimalist Phone Silhouette */}
        <div className="flex shrink-0 flex-col items-center gap-2">
          <div className="relative flex h-[54px] w-[34px] flex-col items-center justify-between rounded-[9px] border border-white/[0.16] bg-gradient-to-b from-[#1c212d] to-[#12161f] p-[4px] shadow-[0_8px_20px_rgba(0,0,0,0.5),inset_0_1px_0_rgba(255,255,255,0.1)]">
            <span className="h-[2.5px] w-[10px] rounded-full bg-white/[0.22]" />
            <div className="h-[24px] w-full rounded-[4px] border border-white/[0.07] bg-[#0d1017]" />
            <span className="h-[2px] w-[12px] rounded-full bg-white/[0.28]" />
          </div>
          <span className="font-mono text-[10.5px] text-[#8b95a5]">Phone</span>
        </div>

        {/* Encrypted Direct Transfer Wire with Lunar Pulse */}
        <div className="relative flex flex-1 items-center pb-5">
          <div className="h-[1px] w-full bg-gradient-to-r from-white/[0.18] via-white/[0.10] to-white/[0.18]" />
          <span className="absolute left-0 h-[5px] w-[5px] rounded-full bg-[#f5f7fa]/85" />
          <span className="absolute right-0 h-[5px] w-[5px] rounded-full bg-[#f5f7fa]/85" />

          {/* Smooth animated lunar-white transfer pulse */}
          <div className="pointer-events-none absolute inset-x-1 top-1/2 h-[14px] -translate-y-1/2 overflow-hidden">
            <motion.div
              animate={{ x: ['-20%', '115%'] }}
              transition={{
                duration: 2.3,
                repeat: Infinity,
                repeatDelay: 0.45,
                ease: [0.4, 0, 0.2, 1],
              }}
              className="flex h-full w-[62%] items-center"
            >
              <div className="h-[2px] w-full rounded-full bg-gradient-to-r from-transparent via-[#e8dfd2]/70 to-[#f5f7fa]" />
              <span className="-ml-1 h-[6px] w-[6px] shrink-0 rounded-full bg-[#fffaf2] shadow-[0_0_12px_rgba(255,250,242,0.85)]" />
            </motion.div>
          </div>
        </div>

        {/* Minimalist Desktop Silhouette */}
        <div className="flex shrink-0 flex-col items-center gap-2">
          <div className="flex flex-col items-center">
            <div className="flex h-[44px] w-[62px] items-center justify-center rounded-[8px] border border-white/[0.16] bg-gradient-to-b from-[#1c212d] to-[#12161f] p-[4px] shadow-[0_8px_20px_rgba(0,0,0,0.5),inset_0_1px_0_rgba(255,255,255,0.1)]">
              <div className="h-full w-full rounded-[4px] border border-white/[0.07] bg-[#0d1017]" />
            </div>
            <div className="h-[5px] w-[14px] bg-white/[0.16]" />
            <div className="h-[2px] w-[28px] rounded-full bg-white/[0.22]" />
          </div>
          <span className="font-mono text-[10.5px] text-[#8b95a5]">Desktop</span>
        </div>
      </div>

      <span className="mt-1 font-mono text-[10px] tracking-[0.04em] text-[#828da0]">
        Zero cloud relay · Zero size limits
      </span>
    </div>
  )
}

function FolderFanVisual({ fanned }: { fanned: boolean }) {
  return (
    <div className="relative flex h-full w-full items-center justify-center overflow-hidden px-3">
      <div className="relative h-[116px] w-[260px]">
        {FOLDER_STACK.map((folder) => (
          <motion.div
            key={folder.name}
            animate={{
              x: fanned ? folder.fanX : folder.restX,
              y: fanned ? folder.fanY : folder.restY,
              rotate: fanned ? folder.fanRot : folder.restRot,
            }}
            transition={{ type: 'spring', stiffness: 320, damping: 28 }}
            style={{ zIndex: folder.z }}
            className="absolute top-[18px] left-1/2 -ml-[48px] w-[96px]"
          >
            {/* Sculpted folder top tab */}
            <div className="h-[9px] w-[38px] rounded-t-[6px] border-x border-t border-white/[0.12] bg-[#1e2431]" />
            {/* Folder obsidian glass body */}
            <div className="-mt-[1px] flex h-[74px] flex-col justify-between rounded-tr-[11px] rounded-b-[11px] border border-white/[0.12] bg-gradient-to-b from-[#1c212e] to-[#131720] p-2.5 shadow-[0_14px_28px_rgba(0,0,0,0.58),inset_0_1px_0_rgba(255,255,255,0.10)]">
              <div className="flex items-center justify-between">
                <span className="h-[3px] w-[22px] rounded-full bg-white/[0.16]" />
                <span className="font-mono text-[10px] tabular-nums text-[#8b95a5]">
                  {folder.count}
                </span>
              </div>
              <div>
                <div className="text-[11.5px] font-medium tracking-[-0.01em] text-[#f5f7fa]">
                  {folder.name}
                </div>
                <div className="mt-0.5 font-mono text-[9.5px] text-[#828da0]">
                  Vela/{folder.name}
                </div>
              </div>
            </div>
          </motion.div>
        ))}
      </div>
    </div>
  )
}

function ClipboardKeyboardVisual() {
  const [activeShortcut, setActiveShortcut] = useState<string>('paste')
  const current =
    KEY_SHORTCUTS.find((item) => item.id === activeShortcut) ?? KEY_SHORTCUTS[0]

  return (
    <div className="relative flex h-full w-full flex-col items-center justify-center gap-4 px-4">
      {/* Minimal monochrome clipboard handoff pill */}
      <div className="inline-flex items-center gap-2 rounded-full border border-white/[0.10] bg-[#14171e] px-3.5 py-1.5 text-[11.5px] font-medium text-[#d6dde8] shadow-[inset_0_1px_0_rgba(255,255,255,0.07),0_8px_24px_rgba(0,0,0,0.45)]">
        <span className="h-[5.5px] w-[5.5px] rounded-full bg-[#f5f7fa]" />
        <span>{current.feedback}</span>
      </div>

      {/* Tactile Raycast-style miniature glass keycap clusters */}
      <div className="flex flex-wrap items-center justify-center gap-2.5">
        {KEY_SHORTCUTS.map((group) => {
          const isActive = group.id === activeShortcut
          return (
            <motion.button
              key={group.id}
              type="button"
              whileTap={{ y: 2 }}
              onClick={() => setActiveShortcut(group.id)}
              className={`inline-flex cursor-pointer items-center gap-1 rounded-xl border p-1.5 transition-colors ${
                isActive
                  ? 'border-white/[0.16] bg-[#181d28]'
                  : 'border-white/[0.06] bg-[#11141c] hover:border-white/[0.12]'
              }`}
            >
              {group.keys.map((keyLabel) => (
                <kbd
                  key={`${group.id}-${keyLabel}`}
                  className={`inline-flex h-[28px] min-w-[28px] items-center justify-center rounded-[7px] border px-2 font-mono text-[11px] font-medium leading-none shadow-[inset_0_1px_0_rgba(255,255,255,0.12),0_2px_0_#0b0d12] transition-colors ${
                    isActive
                      ? 'border-white/[0.20] bg-gradient-to-b from-[#293040] to-[#1c212d] text-[#f5f7fa]'
                      : 'border-white/[0.11] bg-gradient-to-b from-[#212633] to-[#171b24] text-[#b4bece]'
                  }`}
                >
                  {keyLabel}
                </kbd>
              ))}
            </motion.button>
          )
        })}
      </div>
    </div>
  )
}

function FootprintStatVisual() {
  return (
    <div className="relative flex h-full w-full flex-col items-center justify-center px-4 sm:px-6">
      <dl className="grid w-full grid-cols-3 divide-x divide-white/[0.08]">
        {FOOTPRINT_STATS.map((stat) => (
          <div
            key={stat.label}
            className="flex min-w-0 flex-col-reverse items-center px-2 text-center"
          >
            <dt className="mt-1.5 text-[11px] leading-snug text-[#8b95a5] sm:text-[11.5px]">
              {stat.label}
            </dt>
            <dd className="flex items-baseline justify-center gap-0.5 font-semibold tracking-[-0.03em] tabular-nums text-[#f5f7fa]">
              <span className="text-[clamp(1.25rem,3.4vw,1.85rem)] leading-none">
                {stat.number}
              </span>
              <span className="font-mono text-[11px] font-normal text-[#8b95a5] sm:text-[12px]">
                {stat.unit}
              </span>
            </dd>
          </div>
        ))}
      </dl>

      <div className="mt-5 h-[1px] w-full max-w-[260px] bg-gradient-to-r from-transparent via-white/[0.16] to-transparent" />
      <p className="mt-2.5 font-mono text-[10.5px] text-[#828da0]">
        Native per OS · Open source GPL-3.0
      </p>
    </div>
  )
}

export function Information() {
  const [foldersFanned, setFoldersFanned] = useState(false)

  return (
    <section
      id="details"
      className="relative scroll-mt-28 overflow-hidden border-t border-white/[0.07] px-4 py-16 sm:px-6 sm:py-22 lg:py-28"
    >
      {/* Subtle ambient twilight atmospheric glow connecting to Option D Hero */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 top-0 h-[320px]"
        style={{
          background:
            'radial-gradient(ellipse 64% 52% at 50% 0%, rgba(94, 113, 143, 0.12) 0%, rgba(243, 234, 220, 0.04) 36%, transparent 76%)',
        }}
      />

      <div className="relative z-10 mx-auto max-w-5xl">
        <motion.div
          initial={{ opacity: 0, y: 10 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.3 }}
          transition={{ duration: 0.45, ease: EASE_OUT_EXPO }}
          className="max-w-2xl"
        >
          <h2 className="text-2xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-3xl">
            Fast by nature, private by default.
          </h2>
          <p className="mt-3 text-[14.5px] leading-relaxed text-[#8b95a5] sm:text-[15px]">
            Every part of Vela is shaped around local speed, clean organization,
            and a footprint you barely notice.
          </p>
        </motion.div>

        {/* 2x2 Architectural Monochrome Vignette Grid */}
        <div className="mt-10 grid grid-cols-1 gap-4 sm:mt-12 md:grid-cols-2 lg:gap-5">
          {/* Card 1: Direct Peer-to-Peer Path */}
          <motion.article
            initial={{ opacity: 0, y: 12 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, ease: EASE_OUT_EXPO }}
            className="group relative flex flex-col overflow-hidden rounded-[22px] border border-white/[0.08] bg-gradient-to-b from-[#14171e] to-[#101319] p-4 shadow-[inset_0_1px_0_rgba(255,255,255,0.07),0_20px_48px_-24px_rgba(0,0,0,0.75)] transition-colors duration-300 hover:border-white/[0.14] sm:p-5"
          >
            <div className="h-[184px] overflow-hidden rounded-2xl border border-white/[0.06] bg-[#0b0d12] sm:h-[196px]">
              <PeerPathVisual />
            </div>
            <div className="px-1 pt-5 pb-1">
              <h3 className="text-[16px] font-semibold tracking-[-0.02em] text-[#f5f7fa]">
                Direct peer-to-peer path
              </h3>
              <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5]">
                Files travel straight between your devices over Wi-Fi or
                Tailscale with private end-to-end encryption and no servers in
                the middle.
              </p>
            </div>
          </motion.article>

          {/* Card 2: Smart Auto-Sorted Folders */}
          <motion.article
            initial={{ opacity: 0, y: 12 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.05, ease: EASE_OUT_EXPO }}
            onMouseEnter={() => setFoldersFanned(true)}
            onMouseLeave={() => setFoldersFanned(false)}
            className="group relative flex flex-col overflow-hidden rounded-[22px] border border-white/[0.08] bg-gradient-to-b from-[#14171e] to-[#101319] p-4 shadow-[inset_0_1px_0_rgba(255,255,255,0.07),0_20px_48px_-24px_rgba(0,0,0,0.75)] transition-colors duration-300 hover:border-white/[0.14] sm:p-5"
          >
            <button
              type="button"
              aria-pressed={foldersFanned}
              aria-label="Toggle folder fan preview"
              onClick={() => setFoldersFanned((prev) => !prev)}
              onFocus={() => setFoldersFanned(true)}
              onBlur={() => setFoldersFanned(false)}
              className="h-[184px] w-full cursor-pointer overflow-hidden rounded-2xl border border-white/[0.06] bg-[#0b0d12] text-left focus:outline-none focus-visible:border-white/[0.22] sm:h-[196px]"
            >
              <FolderFanVisual fanned={foldersFanned} />
            </button>
            <div className="px-1 pt-5 pb-1">
              <h3 className="text-[16px] font-semibold tracking-[-0.02em] text-[#f5f7fa]">
                Smart auto-sorted folders
              </h3>
              <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5]">
                Incoming drops land cleanly in Images, Videos, Documents, and
                Archives, while full project folders keep their exact structure.
              </p>
            </div>
          </motion.article>

          {/* Card 3: Instant Clipboard & Keyboard Speed */}
          <motion.article
            initial={{ opacity: 0, y: 12 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.08, ease: EASE_OUT_EXPO }}
            className="group relative flex flex-col overflow-hidden rounded-[22px] border border-white/[0.08] bg-gradient-to-b from-[#14171e] to-[#101319] p-4 shadow-[inset_0_1px_0_rgba(255,255,255,0.07),0_20px_48px_-24px_rgba(0,0,0,0.75)] transition-colors duration-300 hover:border-white/[0.14] sm:p-5"
          >
            <div className="h-[184px] overflow-hidden rounded-2xl border border-white/[0.06] bg-[#0b0d12] sm:h-[196px]">
              <ClipboardKeyboardVisual />
            </div>
            <div className="px-1 pt-5 pb-1">
              <h3 className="text-[16px] font-semibold tracking-[-0.02em] text-[#f5f7fa]">
                Instant clipboard &amp; keyboard speed
              </h3>
              <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5]">
                Copy text, links, or screenshots on one screen and paste them on
                another in a single keystroke or click, without breaking focus.
              </p>
            </div>
          </motion.article>

          {/* Card 4: Featherweight Footprint */}
          <motion.article
            initial={{ opacity: 0, y: 12 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.11, ease: EASE_OUT_EXPO }}
            className="group relative flex flex-col overflow-hidden rounded-[22px] border border-white/[0.08] bg-gradient-to-b from-[#14171e] to-[#101319] p-4 shadow-[inset_0_1px_0_rgba(255,255,255,0.07),0_20px_48px_-24px_rgba(0,0,0,0.75)] transition-colors duration-300 hover:border-white/[0.14] sm:p-5"
          >
            <div className="h-[184px] overflow-hidden rounded-2xl border border-white/[0.06] bg-[#0b0d12] sm:h-[196px]">
              <FootprintStatVisual />
            </div>
            <div className="px-1 pt-5 pb-1">
              <h3 className="text-[16px] font-semibold tracking-[-0.02em] text-[#f5f7fa]">
                Featherweight footprint
              </h3>
              <p className="mt-1.5 text-[13.5px] leading-relaxed text-[#8b95a5]">
                Native apps for Windows 10/11, Android 8.0+, and Linux stay
                quietly in the background and appear only when a drop begins.
              </p>
            </div>
          </motion.article>
        </div>
      </div>
    </section>
  )
}
