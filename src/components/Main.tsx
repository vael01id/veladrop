import type { MouseEvent } from 'react'
import { useRef } from 'react'
import { ArrowUpRight, Download } from 'lucide-react'
import { motion, useReducedMotion } from 'motion/react'
import {
  GITHUB_REPO_URL,
  type ParsedRelease,
  type PlatformId,
} from '../lib/githubRelease'
import { FeatureShowcase } from './FeatureShowcase'
import {
  SparkleRingCanvas,
  type EclipseMotionState,
} from './SparkleRingCanvas'

interface MainProps {
  release: ParsedRelease
  detectedPlatform: PlatformId
}

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const PLATFORM_CTA_LABEL: Record<PlatformId, string> = {
  windows: 'Download for Windows',
  linux: 'Download for Linux',
  mobile: 'Download for Android',
}

export function Main({ release, detectedPlatform }: MainProps) {
  const heroRef = useRef<HTMLDivElement>(null)
  const eclipseMotionRef = useRef<EclipseMotionState>({
    targetAngle: 0.72,
    pointerActive: false,
    hoverBoost: 0,
    centerYNorm: 0.48,
  })
  const prefersReducedMotion = useReducedMotion()

  const handleMouseMove = (event: MouseEvent<HTMLDivElement>) => {
    if (prefersReducedMotion) return
    const el = heroRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    const cx = rect.width * 0.5
    const cy = rect.height * (1 - eclipseMotionRef.current.centerYNorm)
    const dx = event.clientX - rect.left - cx
    const dy = cy - (event.clientY - rect.top)
    eclipseMotionRef.current.targetAngle = Math.atan2(dy, dx)
    eclipseMotionRef.current.pointerActive = true
  }

  const handleMouseLeave = () => {
    eclipseMotionRef.current.pointerActive = false
    eclipseMotionRef.current.hoverBoost = 0
  }

  const setCtaHover = (active: boolean) => {
    eclipseMotionRef.current.hoverBoost = active ? 1 : 0
  }

  const versionLabel = release.version.startsWith('v')
    ? release.version
    : `v${release.version}`

  return (
    <section id="main" className="relative overflow-x-clip bg-[#0b0d12]">
      <div
        ref={heroRef}
        onMouseMove={handleMouseMove}
        onMouseLeave={handleMouseLeave}
        className="relative flex min-h-[100svh] flex-col items-center justify-start overflow-hidden px-5 pt-[clamp(11rem,22svh,13.5rem)] pb-16 sm:px-6 min-[720px]:justify-center min-[720px]:pt-22 min-[720px]:pb-16 lg:min-h-[clamp(800px,98svh,940px)]"
      >
        {/* Single-Quad WebGL2 Fluted Optical Glass Celestial Ring */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 overflow-hidden select-none"
        >
          <SparkleRingCanvas motionRef={eclipseMotionRef} />
          <div className="absolute inset-x-0 bottom-0 h-20 bg-gradient-to-t from-[#0b0d12] via-[#0b0d12]/65 to-transparent sm:h-24" />
        </div>

        {/* Centered Hero Typography */}
        <div className="relative z-10 mx-auto w-full max-w-xl text-center">
          <div
            aria-hidden="true"
            className="pointer-events-none absolute -inset-x-10 -inset-y-8 -z-10 bg-[radial-gradient(closest-side,rgba(11,13,18,0.55),transparent)]"
          />
          <motion.h1
            initial={prefersReducedMotion ? false : { opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45, delay: 0.08, ease: EASE_OUT_EXPO }}
            className="bg-gradient-to-b from-white via-[#f5f7fa] to-[#c2cddf] bg-clip-text text-[clamp(1.85rem,4.3vw,3.35rem)] leading-[1.06] font-semibold tracking-[-0.035em] text-transparent"
          >
            Send files straight
            <br />
            between your screens.
          </motion.h1>

          <motion.p
            initial={prefersReducedMotion ? false : { opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45, delay: 0.16, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-4 max-w-[21.5rem] px-1 text-[14px] leading-relaxed text-[#8b95a5] sm:mt-5 sm:max-w-[26.5rem] sm:px-0 sm:text-[15.5px]"
          >
            Drop photos, folders, or clipboard items from your phone to your
            desk over Wi-Fi or Tailscale, with no accounts and no size limits.
          </motion.p>

          <motion.div
            initial={prefersReducedMotion ? false : { opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.42, delay: 0.22, ease: EASE_OUT_EXPO }}
            className="mx-auto mt-7 flex w-full max-w-[260px] flex-col items-stretch justify-center gap-2.5 sm:mt-7 sm:w-auto sm:max-w-none sm:flex-row sm:flex-wrap sm:items-center sm:gap-3"
          >
            <a
              href="#downloads"
              onMouseEnter={() => setCtaHover(true)}
              onMouseLeave={() => setCtaHover(false)}
              onFocus={() => setCtaHover(true)}
              onBlur={() => setCtaHover(false)}
              className="inline-flex items-center justify-center gap-2 rounded-xl bg-[#f5f7fa] px-5 py-2.5 text-[14px] font-semibold text-[#0b0d12] transition-colors hover:bg-white"
            >
              <Download className="h-4 w-4 shrink-0" />
              {PLATFORM_CTA_LABEL[detectedPlatform]}
            </a>

            <a
              href={GITHUB_REPO_URL}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center justify-center gap-1.5 rounded-xl border border-white/12 bg-white/[0.04] px-4 py-2.5 text-[14px] font-medium text-[#d6dde8] transition-colors hover:border-white/20 hover:bg-white/[0.08] hover:text-[#f5f7fa]"
            >
              View on GitHub
              <ArrowUpRight className="h-4 w-4 shrink-0 text-[#8b95a5]" />
            </a>
          </motion.div>

          <motion.p
            initial={prefersReducedMotion ? false : { opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ duration: 0.4, delay: 0.3 }}
            className="mt-5 text-[12px] leading-relaxed text-[#8b95a5]/85 sm:mt-6 sm:text-[12.5px]"
          >
            Free &amp; open source · Windows, Linux &amp; Android ·{' '}
            <span className="font-mono text-[11.5px] text-[#a6b0c0] sm:text-[12px]">
              {versionLabel}
            </span>
          </motion.p>
        </div>
      </div>

      {/* Interactive Product Stage */}
      <div className="relative z-10 mx-auto max-w-5xl px-4 pb-20 sm:px-6 sm:pb-24">
        <FeatureShowcase />
      </div>
    </section>
  )
}
