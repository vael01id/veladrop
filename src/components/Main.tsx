import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { ArrowRight, ArrowUpRight, Download } from 'lucide-react'
import { motion, useMotionValue, useSpring, useTransform } from 'motion/react'
import {
  GITHUB_REPO_URL,
  type ParsedRelease,
  type PlatformId,
} from '../lib/githubRelease'
import { FeatureShowcase } from './FeatureShowcase'
import { SparkleRingCanvas } from './SparkleRingCanvas'

interface MainProps {
  release: ParsedRelease
  detectedPlatform: PlatformId
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const
const EASE_DAWN_SWEEP = [0.22, 1, 0.36, 1] as const

const PLATFORM_CTA_LABEL: Record<PlatformId, string> = {
  windows: 'Download for Windows',
  linux: 'Download for Linux',
  mobile: 'Download Android APK',
}

export function Main({ release, detectedPlatform }: MainProps) {
  const heroRef = useRef<HTMLDivElement>(null)

  const rawX = useMotionValue(0)
  const rawY = useMotionValue(0)
  const springX = useSpring(rawX, { stiffness: 110, damping: 24 })
  const springY = useSpring(rawY, { stiffness: 110, damping: 24 })

  const ringX = useTransform(springX, [-0.5, 0.5], [-12, 12])
  const ringY = useTransform(springY, [-0.5, 0.5], [-12, 12])
  const dustX = useTransform(springX, [-0.5, 0.5], [-22, 22])
  const dustY = useTransform(springY, [-0.5, 0.5], [-22, 22])

  const handleMouseMove = (event: MouseEvent<HTMLDivElement>) => {
    const el = heroRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    rawX.set((event.clientX - rect.left) / rect.width - 0.5)
    rawY.set((event.clientY - rect.top) / rect.height - 0.5)
  }

  const handleMouseLeave = () => {
    rawX.set(0)
    rawY.set(0)
  }

  const primaryAsset = release.platforms[detectedPlatform]?.[0]

  return (
    <section id="main" className="relative overflow-hidden bg-[#0b0d12]">
      {/* Full-viewport Hero framed by Vela's Celestial Horizon Ring */}
      <div
        ref={heroRef}
        onMouseMove={handleMouseMove}
        onMouseLeave={handleMouseLeave}
        className="relative flex min-h-[92vh] flex-col items-center justify-center overflow-hidden px-6 pt-28 pb-20"
      >
        {/* Celestial Horizon Ring + Starlight Condensation Canvas */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 flex items-center justify-center overflow-hidden select-none"
        >
          <motion.div
            style={{ x: ringX, y: ringY }}
            className="relative flex h-[640px] w-[640px] shrink-0 items-center justify-center sm:h-[940px] sm:w-[940px] lg:h-[1260px] lg:w-[1260px] xl:h-[1400px] xl:w-[1400px]"
          >
            <motion.div
              style={{ x: dustX, y: dustY }}
              className="pointer-events-none absolute inset-0"
            >
              <SparkleRingCanvas />
            </motion.div>

            <motion.div
              initial={{ opacity: 0, scale: 0.965 }}
              animate={{ opacity: 1, scale: 1 }}
              transition={{
                duration: 1.55,
                delay: 2.25,
                ease: EASE_DAWN_SWEEP,
              }}
              className="relative h-[73.3333%] w-[73.3333%]"
            >
              <div className="celestial-ring-aura animate-ring-breathe absolute inset-0 rounded-full" />
              <div className="celestial-ring absolute inset-0" />
              <div className="celestial-ring-sheen animate-ring-orbit absolute inset-0 opacity-80" />
              <div className="celestial-ring-sheen animate-ring-orbit-reverse absolute inset-0 opacity-35" />
            </motion.div>
          </motion.div>

          {/* Deep obsidian vignette framing */}
          <div className="absolute inset-0 bg-[radial-gradient(ellipse_90%_86%_at_50%_50%,transparent_54%,#0b0d12_100%)]" />
          <div className="absolute inset-x-0 bottom-0 h-44 bg-gradient-to-t from-[#0b0d12] via-[#0b0d12]/70 to-transparent" />
        </div>

        {/* Instant, crisp Raycast-style centered Hero typography */}
        <div className="relative z-10 mx-auto max-w-2xl text-center">
          <motion.a
            href={release.releaseUrl}
            target="_blank"
            rel="noreferrer"
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45, delay: 0.06, ease: EASE_OUT_EXPO }}
            className="inline-flex items-center gap-2 rounded-full border border-white/[0.1] bg-[#14171e]/85 px-3 py-1 text-[12px] font-medium text-[#b4bece] shadow-[inset_0_1px_0_rgba(255,255,255,0.06)] backdrop-blur-md transition-colors hover:border-white/[0.18] hover:text-white"
          >
            <span className="h-1.5 w-1.5 rounded-full bg-[#34d399]" />
            <span className="font-mono text-[#f5f7fa]">{release.version}</span>
            <span className="text-[#5a6475]">·</span>
            <span>Windows, Android 13+ &amp; Linux</span>
            <ArrowRight className="h-3 w-3 text-[#8b95a5]" />
          </motion.a>

          <motion.h1
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 0.14, ease: EASE_OUT_EXPO }}
            className="mt-6 bg-gradient-to-b from-[#ffffff] via-[#f5f7fa] to-[#b8c4d6] bg-clip-text text-4xl font-semibold tracking-[-0.04em] text-transparent sm:text-6xl lg:text-[68px] lg:leading-[1.04]"
          >
            Drop files into the sky.
            <br />
            Land on any screen.
          </motion.h1>

          <motion.p
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, delay: 0.22, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-5 max-w-xl text-[15px] leading-relaxed text-[#9aa4b5] sm:text-[17px]"
          >
            Local-first, zero-cloud P2P file and clipboard bridge. Native Rust
            on Windows &amp; Linux, Compose on Android — idle at 5 MB RAM.
          </motion.p>

          <motion.div
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.5, delay: 0.3, ease: EASE_OUT_EXPO }}
            className="mt-9 flex flex-wrap items-center justify-center gap-3"
          >
            <motion.a
              href={primaryAsset ? primaryAsset.downloadUrl : '#downloads'}
              download={primaryAsset?.fileName}
              whileHover={{ scale: 1.015 }}
              whileTap={{ scale: 0.985 }}
              className="inline-flex items-center gap-2 rounded-xl bg-[#f5f7fa] px-5 py-2.5 text-[14px] font-semibold text-[#0b0d12] shadow-[0_10px_32px_rgba(0,0,0,0.55),inset_0_1px_0_rgba(255,255,255,0.95)] transition-colors hover:bg-white"
            >
              <Download className="h-4 w-4" />
              {PLATFORM_CTA_LABEL[detectedPlatform]}
            </motion.a>

            <a
              href={GITHUB_REPO_URL}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1.5 rounded-xl border border-white/[0.1] bg-[#14171e]/85 px-4 py-2.5 text-[14px] font-medium text-[#d6dde8] shadow-[inset_0_1px_0_rgba(255,255,255,0.05)] backdrop-blur-md transition-colors hover:border-white/[0.18] hover:bg-[#1a1e28] hover:text-white"
            >
              View Source
              <ArrowUpRight className="h-4 w-4 text-[#8b95a5]" />
            </a>
          </motion.div>

          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ duration: 0.5, delay: 0.4 }}
            className="mt-5 flex flex-wrap items-center justify-center gap-x-4 gap-y-1 font-mono text-[11px] text-[#6d778a]"
          >
            <span>GPL-3.0 Open Source</span>
            <span>·</span>
            <span>Direct LAN &amp; Tailscale</span>
            <span>·</span>
            <span>No Account · No Telemetry</span>
          </motion.div>
        </div>
      </div>

      {/* Interactive Raycast-style Real Vela Product Stage */}
      <motion.div
        id="showcase"
        initial={{ opacity: 0, y: 24 }}
        whileInView={{ opacity: 1, y: 0 }}
        viewport={{ once: true, amount: 0.12 }}
        transition={{ duration: 0.65, ease: EASE_OUT_EXPO }}
        className="relative z-10 mx-auto max-w-5xl scroll-mt-28 px-4 pb-24 sm:px-6"
      >
        <FeatureShowcase version={release.version} />
      </motion.div>
    </section>
  )
}
