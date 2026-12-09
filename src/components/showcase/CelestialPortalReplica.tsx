import { useCallback, useEffect, useRef, useState } from 'react'
import { Check, Copy, FolderOpen, RotateCcw, Send, X } from 'lucide-react'
import {
  PortalShaderCanvas,
  type GenieCardPayload,
} from '../PortalShaderCanvas'
import { SceneArtwork } from '../ShowcaseArt'

const SQUIRCLE_RING_PATH =
  'M 23 1.4 L 31.2 1.4 A 13.4 13.4 0 0 1 44.6 14.8 L 44.6 31.2 A 13.4 13.4 0 0 1 31.2 44.6 L 14.8 44.6 A 13.4 13.4 0 0 1 1.4 31.2 L 1.4 14.8 A 13.4 13.4 0 0 1 14.8 1.4 Z'

const ISLAND_TOP_PX = 86

function SquircleProgressRing({ pct }: { pct: number }) {
  const clamped = Math.max(4, Math.min(100, pct))
  return (
    <svg
      className="island-squircle-ring"
      viewBox="0 0 46 46"
      aria-hidden="true"
    >
      <path d={SQUIRCLE_RING_PATH} className="island-ring-track" />
      <path
        d={SQUIRCLE_RING_PATH}
        pathLength={100}
        className="island-ring-arc"
        strokeDasharray="100"
        strokeDashoffset={100 - clamped}
      />
    </svg>
  )
}

function traceRoundedRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number,
) {
  const rr = Math.min(r, w * 0.5, h * 0.5)
  ctx.beginPath()
  ctx.moveTo(x + rr, y)
  ctx.lineTo(x + w - rr, y)
  ctx.quadraticCurveTo(x + w, y, x + w, y + rr)
  ctx.lineTo(x + w, y + h - rr)
  ctx.quadraticCurveTo(x + w, y + h, x + w - rr, y + h)
  ctx.lineTo(x + rr, y + h)
  ctx.quadraticCurveTo(x, y + h, x, y + h - rr)
  ctx.lineTo(x, y + rr)
  ctx.quadraticCurveTo(x, y, x + rr, y)
  ctx.closePath()
}

function drawTruncatedText(
  ctx: CanvasRenderingContext2D,
  text: string,
  x: number,
  y: number,
  maxWidth: number,
) {
  if (ctx.measureText(text).width <= maxWidth) {
    ctx.fillText(text, x, y)
    return
  }
  let cut = text
  while (cut.length > 1 && ctx.measureText(`${cut}...`).width > maxWidth) {
    cut = cut.slice(0, -1)
  }
  ctx.fillText(`${cut}...`, x, y)
}

function paintAlpineSquircle(
  ctx: CanvasRenderingContext2D,
  tx: number,
  ty: number,
  size: number,
) {
  const sky = ctx.createLinearGradient(tx, ty, tx + size * 0.2, ty + size)
  sky.addColorStop(0, '#0e172a')
  sky.addColorStop(0.5, '#203254')
  sky.addColorStop(0.85, '#526b92')
  sky.addColorStop(1, '#8ba5c4')
  ctx.fillStyle = sky
  ctx.fillRect(tx, ty, size, size)

  const moon = ctx.createRadialGradient(
    tx + size * 0.72,
    ty + size * 0.24,
    0.5,
    tx + size * 0.72,
    ty + size * 0.24,
    size * 0.36,
  )
  moon.addColorStop(0, 'rgba(238, 246, 255, 0.92)')
  moon.addColorStop(0.4, 'rgba(167, 196, 232, 0.32)')
  moon.addColorStop(1, 'rgba(32, 50, 84, 0)')
  ctx.fillStyle = moon
  ctx.fillRect(tx, ty, size, size)

  // Mountain ridge silhouette
  ctx.beginPath()
  ctx.moveTo(tx, ty + size * 0.74)
  ctx.lineTo(tx + size * 0.24, ty + size * 0.44)
  ctx.lineTo(tx + size * 0.4, ty + size * 0.56)
  ctx.lineTo(tx + size * 0.62, ty + size * 0.28)
  ctx.lineTo(tx + size * 0.85, ty + size * 0.56)
  ctx.lineTo(tx + size, ty + size * 0.46)
  ctx.lineTo(tx + size, ty + size)
  ctx.lineTo(tx, ty + size)
  ctx.closePath()
  ctx.fillStyle = '#172236'
  ctx.fill()

  // Moonlight snow face
  ctx.beginPath()
  ctx.moveTo(tx + size * 0.62, ty + size * 0.28)
  ctx.lineTo(tx + size * 0.72, ty + size * 0.46)
  ctx.lineTo(tx + size * 0.63, ty + size * 0.48)
  ctx.lineTo(tx + size * 0.56, ty + size * 0.42)
  ctx.closePath()
  ctx.fillStyle = 'rgba(216, 231, 248, 0.78)'
  ctx.fill()

  // Lake reflection band
  ctx.fillStyle = '#0f1727'
  ctx.fillRect(tx, ty + size * 0.74, size, size * 0.26)
}

interface IslandCanvasSpec {
  variant: 'incoming-single' | 'outgoing-batch'
  widthPx: number
  heightPx: number
  borderRadiusPx: number
  title: string
  meta?: string
  ringPct?: number
  filamentPct?: number
  showOpenPill?: boolean
  showSkip?: boolean
  extraCircles?: number
  sentCheck?: boolean
}

// 1:1 port of Vela OverlayView renderIslandCardToCanvas for WebGL2 Genie In/Out pass
function renderIslandCardToCanvas(spec: IslandCanvasSpec): HTMLCanvasElement {
  const scale = 2
  const w = Math.max(120, Math.round(spec.widthPx))
  const h = Math.max(40, Math.round(spec.heightPx))
  const r = Math.min(spec.borderRadiusPx, h * 0.5)
  const canvas = document.createElement('canvas')
  canvas.width = w * scale
  canvas.height = h * scale
  const ctx = canvas.getContext('2d')
  if (!ctx) return canvas

  ctx.scale(scale, scale)

  ctx.save()
  traceRoundedRect(ctx, 0.5, 0.5, w - 1, h - 1, r)
  ctx.clip()

  // Smoked Obsidian Glass base fill
  const bgGrad = ctx.createLinearGradient(0, 0, 0, h)
  bgGrad.addColorStop(0, 'rgba(16, 22, 36, 0.92)')
  bgGrad.addColorStop(1, 'rgba(11, 15, 24, 0.88)')
  ctx.fillStyle = bgGrad
  ctx.fillRect(0, 0, w, h)

  // Subtle top-center inner radial bloom catching dome light
  const bloomGrad = ctx.createRadialGradient(w * 0.5, 0, 4, w * 0.5, 0, w * 0.44)
  bloomGrad.addColorStop(0, 'rgba(215, 236, 255, 0.20)')
  bloomGrad.addColorStop(0.55, 'rgba(195, 226, 255, 0.05)')
  bloomGrad.addColorStop(1, 'rgba(195, 226, 255, 0)')
  ctx.fillStyle = bloomGrad
  ctx.fillRect(0, 0, w, h)

  const inkPrimary = '#f4f8ff'
  const inkMuted = '#9cb0ca'
  const btnBg = 'rgba(255, 255, 255, 0.09)'
  const btnBorder = 'rgba(226, 240, 255, 0.15)'
  const btnInk = '#dce7f7'
  const isOutgoing = spec.variant === 'outgoing-batch'

  let rightCursor = w - 12
  const drawCircleBtn = (
    cx: number,
    cy: number,
    radius: number,
    kind: 'x' | 'dot',
  ) => {
    ctx.beginPath()
    ctx.arc(cx, cy, radius, 0, Math.PI * 2)
    ctx.fillStyle = btnBg
    ctx.fill()
    ctx.strokeStyle = btnBorder
    ctx.lineWidth = 1
    ctx.stroke()

    ctx.strokeStyle = btnInk
    ctx.lineWidth = 1.4
    ctx.lineCap = 'round'
    if (kind === 'x') {
      const d = radius * 0.34
      ctx.beginPath()
      ctx.moveTo(cx - d, cy - d)
      ctx.lineTo(cx + d, cy + d)
      ctx.moveTo(cx + d, cy - d)
      ctx.lineTo(cx - d, cy + d)
      ctx.stroke()
    } else {
      ctx.fillStyle = btnInk
      ctx.beginPath()
      ctx.arc(cx, cy, 2.2, 0, Math.PI * 2)
      ctx.fill()
    }
  }

  if (spec.showSkip) {
    drawCircleBtn(rightCursor - 13, h * 0.5, 13, 'x')
    rightCursor -= 32
  }

  if (spec.extraCircles && spec.extraCircles > 0) {
    for (let i = 0; i < spec.extraCircles; i += 1) {
      drawCircleBtn(rightCursor - 14, h * 0.5, 14, 'dot')
      rightCursor -= 33
    }
  }

  if (spec.showOpenPill) {
    const openW = 54
    const openH = 28
    const ox = rightCursor - openW
    const oy = (h - openH) * 0.5
    traceRoundedRect(ctx, ox, oy, openW, openH, 14)
    ctx.fillStyle = 'rgba(242, 247, 255, 0.92)'
    ctx.fill()
    ctx.fillStyle = '#0b1120'
    ctx.font =
      '620 11.5px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif'
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillText('Open', ox + openW * 0.5, oy + openH * 0.5 + 0.5)
    ctx.textAlign = 'left'
    rightCursor = ox - 8
  }

  let textStartX = 14
  if (isOutgoing) {
    if (spec.sentCheck) {
      const cx = 23
      const cy = h * 0.5
      const checkGlow = ctx.createRadialGradient(cx, cy, 4, cx, cy, 14)
      checkGlow.addColorStop(0, 'rgba(245, 247, 250, 0.32)')
      checkGlow.addColorStop(1, 'rgba(245, 247, 250, 0)')
      ctx.fillStyle = checkGlow
      ctx.beginPath()
      ctx.arc(cx, cy, 14, 0, Math.PI * 2)
      ctx.fill()

      ctx.fillStyle = 'rgba(242, 247, 255, 0.92)'
      ctx.beginPath()
      ctx.arc(cx, cy, 10, 0, Math.PI * 2)
      ctx.fill()

      ctx.strokeStyle = '#0b1120'
      ctx.lineWidth = 2.0
      ctx.lineCap = 'round'
      ctx.lineJoin = 'round'
      ctx.beginPath()
      ctx.moveTo(cx - 4.2, cy + 0.3)
      ctx.lineTo(cx - 1.2, cy + 3.4)
      ctx.lineTo(cx + 4.5, cy - 3.0)
      ctx.stroke()
      textStartX = 42
    } else {
      const ox = 18
      const oy = h * 0.5
      const orbGlow = ctx.createRadialGradient(ox, oy, 1, ox, oy, 11)
      orbGlow.addColorStop(0, 'rgba(245, 247, 250, 0.96)')
      orbGlow.addColorStop(0.42, 'rgba(226, 232, 240, 0.52)')
      orbGlow.addColorStop(1, 'rgba(203, 213, 225, 0)')
      ctx.fillStyle = orbGlow
      ctx.beginPath()
      ctx.arc(ox, oy, 11, 0, Math.PI * 2)
      ctx.fill()

      ctx.fillStyle = '#f4faff'
      ctx.beginPath()
      ctx.arc(ox, oy, 4, 0, Math.PI * 2)
      ctx.fill()
      textStartX = 31
    }
  } else {
    // 40x40 Squircle thumbnail + optional 46x46 progress ring
    const ringX = 12
    const ringY = (h - 46) * 0.5
    if (spec.ringPct !== undefined) {
      traceRoundedRect(ctx, ringX + 1.2, ringY + 1.2, 43.6, 43.6, 13.4)
      ctx.strokeStyle = 'rgba(226, 240, 255, 0.16)'
      ctx.lineWidth = 2.2
      ctx.stroke()

      const ringGrad = ctx.createLinearGradient(
        ringX,
        ringY,
        ringX + 46,
        ringY + 46,
      )
      ringGrad.addColorStop(0, 'rgba(245, 247, 250, 0.9)')
      ringGrad.addColorStop(0.55, '#E2E8F0')
      ringGrad.addColorStop(1, '#CBD5E1')
      const perim = 152
      const frac = Math.max(0.05, Math.min(1, spec.ringPct / 100))
      ctx.save()
      traceRoundedRect(ctx, ringX + 1.2, ringY + 1.2, 43.6, 43.6, 13.4)
      ctx.strokeStyle = ringGrad
      ctx.lineWidth = 2.3
      ctx.lineCap = 'round'
      ctx.setLineDash([perim * frac, perim])
      ctx.stroke()
      ctx.restore()
    }

    const tx = 15
    const ty = (h - 40) * 0.5
    ctx.save()
    traceRoundedRect(ctx, tx, ty, 40, 40, 12)
    ctx.clip()
    paintAlpineSquircle(ctx, tx, ty, 40)
    ctx.restore()

    traceRoundedRect(ctx, tx + 0.5, ty + 0.5, 39, 39, 12)
    ctx.strokeStyle = 'rgba(226, 240, 255, 0.16)'
    ctx.lineWidth = 1
    ctx.stroke()
    textStartX = 68
  }

  const maxTextW = Math.max(48, rightCursor - textStartX - 6)
  ctx.textAlign = 'left'
  if (spec.meta) {
    ctx.font = `${isOutgoing ? '600 12.5px' : '600 13.5px'} "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif`
    ctx.fillStyle = inkPrimary
    ctx.textBaseline = 'alphabetic'
    drawTruncatedText(ctx, spec.title, textStartX, h * 0.5 - 2.5, maxTextW)

    ctx.font = `${isOutgoing ? '500 11px' : '500 11.5px'} "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif`
    ctx.fillStyle = inkMuted
    drawTruncatedText(ctx, spec.meta, textStartX, h * 0.5 + 13.5, maxTextW)
  } else {
    ctx.font =
      '560 12px "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif'
    ctx.fillStyle = inkPrimary
    ctx.textBaseline = 'middle'
    drawTruncatedText(ctx, spec.title, textStartX, h * 0.5 + 0.5, maxTextW)
  }

  if (spec.filamentPct !== undefined) {
    const fillW = Math.max(
      8,
      (w * Math.max(4, Math.min(100, spec.filamentPct))) / 100,
    )
    ctx.fillStyle = 'rgba(226, 240, 255, 0.10)'
    ctx.fillRect(0, h - 2.2, w, 2.2)
    const filGrad = ctx.createLinearGradient(0, 0, fillW, 0)
    filGrad.addColorStop(0, 'rgba(245, 247, 250, 0.85)')
    filGrad.addColorStop(0.6, '#e2e8f0')
    filGrad.addColorStop(1, '#cbd5e1')
    ctx.fillStyle = filGrad
    ctx.fillRect(0, h - 2.2, fillW, 2.2)
  }

  ctx.restore()

  // Crisp 1px top-center ice-pearl specular rim
  const rimGrad = ctx.createRadialGradient(w * 0.5, 0, 8, w * 0.5, 0, w * 0.62)
  rimGrad.addColorStop(0, 'rgba(236, 246, 255, 0.84)')
  rimGrad.addColorStop(0.5, 'rgba(196, 226, 255, 0.34)')
  rimGrad.addColorStop(1, 'rgba(175, 205, 240, 0.16)')
  traceRoundedRect(ctx, 0.75, 0.75, w - 1.5, h - 1.5, r)
  ctx.strokeStyle = rimGrad
  ctx.lineWidth = 1.2
  ctx.stroke()

  return canvas
}

type DemoFlow =
  | 'idle'
  | 'incoming-portal'
  | 'incoming-emerge'
  | 'incoming-receiving'
  | 'incoming-complete'
  | 'incoming-swallow'
  | 'outgoing-sending'
  | 'outgoing-complete'
  | 'outgoing-beat1'
  | 'outgoing-swallow'

export function CelestialPortalReplica() {
  const stageRef = useRef<HTMLDivElement | null>(null)
  const incomingRef = useRef<HTMLDivElement | null>(null)
  const outgoingRef = useRef<HTMLDivElement | null>(null)
  const genieSeqRef = useRef(1)
  const timersRef = useRef<number[]>([])
  const intervalRef = useRef<number | null>(null)

  const [portalMode, setPortalMode] = useState<'idle' | 'portal' | 'capsule'>(
    'capsule',
  )
  const [pointerX, setPointerX] = useState(0.5)
  const [pull, setPull] = useState(0.18)
  const [ingestPulse, setIngestPulse] = useState(0)
  const [genieCard, setGenieCard] = useState<GenieCardPayload | null>(null)

  const [flow, setFlow] = useState<DemoFlow>('incoming-portal')
  const [incomingPct, setIncomingPct] = useState(18)
  const [outgoingPct, setOutgoingPct] = useState(22)
  const [copiedIncoming, setCopiedIncoming] = useState(false)
  const [cardHovered, setCardHovered] = useState(false)
  const [statusNote, setStatusNote] = useState('Incoming drop from Pixel 9 Pro')

  const clearMotionTimers = useCallback(() => {
    for (const id of timersRef.current) {
      window.clearTimeout(id)
    }
    timersRef.current = []
    if (intervalRef.current !== null) {
      window.clearInterval(intervalRef.current)
      intervalRef.current = null
    }
  }, [])

  const schedule = useCallback((fn: () => void, ms: number) => {
    const id = window.setTimeout(fn, ms)
    timersRef.current.push(id)
    return id
  }, [])

  const getStageDimensions = useCallback(() => {
    const el = stageRef.current
    return {
      vw: el?.clientWidth || 920,
      vh: el?.clientHeight || 440,
    }
  }, [])

  const startIncomingReplay = useCallback(() => {
    clearMotionTimers()
    setCopiedIncoming(false)
    setCardHovered(false)
    setIncomingPct(18)
    setStatusNote('Incoming drop from Pixel 9 Pro')

    const { vw } = getStageDimensions()
    const cardW = Math.min(344, vw - 24)
    const cardH = 66

    // Beat 1: Portal opens cleanly at top bezel
    setPortalMode('capsule')
    setPointerX(0.5)
    setPull(0.42)
    setFlow('incoming-portal')
    setGenieCard(null)

    schedule(() => {
      // Beat 2: Real WebGL2 Cosine S-Curve Genie emergence out of concave arch lip
      const canvas = renderIslandCardToCanvas({
        variant: 'incoming-single',
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        title: 'alpine-twilight.jpg',
        meta: 'Receiving · 18%',
        ringPct: 18,
        filamentPct: 18,
        showSkip: true,
      })
      const id = ++genieSeqRef.current
      setFlow('incoming-emerge')
      setIngestPulse((n) => n + 1)
      setGenieCard({
        id,
        canvas,
        direction: 'out',
        kind: 'incoming',
        startX: vw * 0.5,
        startY: ISLAND_TOP_PX + cardH * 0.5,
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        durationMs: 520,
        onComplete: () => {
          setGenieCard(null)
          setFlow('incoming-receiving')
          setPull(0.2)

          // Beat 3: Smooth live progress fill along squircle ring + 2px starlight filament
          let pct = 18
          intervalRef.current = window.setInterval(() => {
            pct = Math.min(100, pct + 14)
            setIncomingPct(pct)
            if (pct >= 100) {
              if (intervalRef.current !== null) {
                window.clearInterval(intervalRef.current)
                intervalRef.current = null
              }
              setFlow('incoming-complete')
              setPull(0.14)
              setStatusNote('Saved alpine-twilight.jpg (6.4 MB)')
            }
          }, 125)
        },
      })
    }, 240)
  }, [clearMotionTimers, getStageDimensions, schedule])

  const triggerIncomingSwallow = useCallback(
    (note: string) => {
      clearMotionTimers()
      setStatusNote(note)

      const { vw } = getStageDimensions()
      const rect = incomingRef.current?.getBoundingClientRect()
      const stageRect = stageRef.current?.getBoundingClientRect()
      const cardW = rect?.width || Math.min(344, vw - 24)
      const cardH = rect?.height || 66
      const startX =
        rect && stageRect
          ? rect.left - stageRect.left + rect.width * 0.5
          : vw * 0.5
      const startY =
        rect && stageRect
          ? rect.top - stageRect.top + rect.height * 0.5
          : ISLAND_TOP_PX + cardH * 0.5

      const isReceiving = flow === 'incoming-receiving'
      const canvas = renderIslandCardToCanvas({
        variant: 'incoming-single',
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        title: 'alpine-twilight.jpg',
        meta: isReceiving ? `Receiving · ${incomingPct}%` : '6.4 MB',
        ringPct: isReceiving ? incomingPct : undefined,
        filamentPct: isReceiving ? incomingPct : undefined,
        showOpenPill: !isReceiving,
        showSkip: isReceiving,
        extraCircles: isReceiving ? 0 : 2,
      })

      const id = ++genieSeqRef.current
      setPortalMode('capsule')
      setPull(0.76)
      setFlow('incoming-swallow')
      schedule(() => setIngestPulse((n) => n + 1), 150)

      setGenieCard({
        id,
        canvas,
        direction: 'in',
        kind: 'incoming',
        startX,
        startY,
        widthPx: cardW,
        heightPx: cardH,
        borderRadiusPx: 22,
        durationMs: 640,
        onComplete: () => {
          setGenieCard(null)
          setFlow('idle')
          setPull(0.14)
          setPortalMode('portal')
        },
      })
    },
    [clearMotionTimers, flow, getStageDimensions, incomingPct, schedule],
  )

  const startOutgoingReplay = useCallback(() => {
    clearMotionTimers()
    setGenieCard(null)
    setOutgoingPct(22)
    setPortalMode('idle')
    setPull(0.12)
    setFlow('outgoing-sending')
    setStatusNote('Sending studio-reel.mov to Pixel 9 Pro')

    let pct = 22
    intervalRef.current = window.setInterval(() => {
      pct = Math.min(100, pct + 13)
      setOutgoingPct(pct)
      if (pct >= 100) {
        if (intervalRef.current !== null) {
          window.clearInterval(intervalRef.current)
          intervalRef.current = null
        }
        setFlow('outgoing-complete')
        setStatusNote('Sent studio-reel.mov to Pixel 9 Pro')

        // Vela Calm 3-Beat Outgoing Completion Portal Swallow
        schedule(() => {
          setPortalMode('portal')
          setPull(0.54)
          setFlow('outgoing-beat1')

          schedule(() => {
            const { vw } = getStageDimensions()
            const rect = outgoingRef.current?.getBoundingClientRect()
            const stageRect = stageRef.current?.getBoundingClientRect()
            const pillW = rect?.width || Math.min(284, vw - 24)
            const pillH = rect?.height || 52
            const startX =
              rect && stageRect
                ? rect.left - stageRect.left + rect.width * 0.5
                : vw * 0.5
            const startY =
              rect && stageRect
                ? rect.top - stageRect.top + rect.height * 0.5
                : ISLAND_TOP_PX + pillH * 0.5

            const canvas = renderIslandCardToCanvas({
              variant: 'outgoing-batch',
              widthPx: pillW,
              heightPx: pillH,
              borderRadiusPx: 26,
              title: 'Sent file',
              meta: 'studio-reel.mov',
              filamentPct: 100,
              sentCheck: true,
            })

            const id = ++genieSeqRef.current
            setPull(0.86)
            setFlow('outgoing-swallow')
            schedule(() => setIngestPulse((n) => n + 1), 150)

            setGenieCard({
              id,
              canvas,
              direction: 'in',
              kind: 'incoming',
              startX,
              startY,
              widthPx: pillW,
              heightPx: pillH,
              borderRadiusPx: 26,
              durationMs: 680,
              onComplete: () => {
                setGenieCard(null)
                setFlow('idle')
                setPull(0.14)
                setStatusNote('Swallowed cleanly into Celestial Portal')
              },
            })
          }, 260)
        }, 860)
      }
    }, 125)
  }, [clearMotionTimers, getStageDimensions, schedule])

  // Auto-play one clean incoming sequence when opening this tab
  useEffect(() => {
    const reduced =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

    if (reduced) {
      const t = window.setTimeout(() => {
        setPortalMode('capsule')
        setIncomingPct(100)
        setFlow('incoming-complete')
      }, 0)
      return () => window.clearTimeout(t)
    }

    const intro = window.setTimeout(() => {
      startIncomingReplay()
    }, 240)

    return () => {
      window.clearTimeout(intro)
      clearMotionTimers()
    }
    // Run once on tab mount; buttons trigger replays directly
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (flow === 'incoming-emerge' || flow === 'incoming-swallow' || flow === 'outgoing-swallow') {
      return
    }
    const rect = e.currentTarget.getBoundingClientRect()
    const nx = Math.max(0.08, Math.min(0.92, (e.clientX - rect.left) / rect.width))
    const ny = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height))
    setPointerX(nx)
    setPull(Math.max(0.14, Math.min(0.86, 1.0 - ny * 1.15)))
  }

  const handlePointerLeave = () => {
    if (flow === 'incoming-emerge' || flow === 'incoming-swallow' || flow === 'outgoing-swallow') {
      return
    }
    setPointerX(0.5)
    setPull(0.16)
  }

  const showIncomingDom =
    flow === 'incoming-receiving' || flow === 'incoming-complete'
  const showOutgoingDom =
    flow === 'outgoing-sending' ||
    flow === 'outgoing-complete' ||
    flow === 'outgoing-beat1'

  return (
    <div className="flex w-full flex-col">
      {/* Shared SVG gradient for real SquircleProgressRing */}
      <svg
        width="0"
        height="0"
        aria-hidden="true"
        className="pointer-events-none absolute"
      >
        <defs>
          <linearGradient
            id="vela-island-ring-grad"
            x1="0%"
            y1="0%"
            x2="100%"
            y2="100%"
          >
            <stop offset="0%" stopColor="#F5F7FA" stopOpacity="0.88" />
            <stop offset="55%" stopColor="#E2E8F0" />
            <stop offset="100%" stopColor="#CBD5E1" />
          </linearGradient>
        </defs>
      </svg>

      {/* Authentic Windows Vela Overlay Desktop Monitor Stage */}
      <div
        ref={stageRef}
        onPointerMove={handlePointerMove}
        onPointerLeave={handlePointerLeave}
        className="vela-replica overlay-root h-[340px] overflow-hidden rounded-2xl border border-white/[0.1] shadow-[0_24px_64px_rgba(0,0,0,0.68),inset_0_1px_0_rgba(255,255,255,0.08)] sm:h-[420px] lg:h-[440px]"
      >
        {/* Real Vela WebGL2 Celestial Portal Dome + Cosine S-Curve Genie Funnel */}
        <PortalShaderCanvas
          mode={portalMode}
          pointerX={pointerX}
          pull={pull}
          ingestPulse={ingestPulse}
          genieCard={genieCard}
          className="absolute inset-0 z-20"
        />

        {/* 1:1 REAL Vela Celestial Liquid Island Single-File Capsule (.hmos-incoming-card) */}
        {showIncomingDom && (
          <div
            ref={incomingRef}
            onMouseEnter={() => setCardHovered(true)}
            onMouseLeave={() => setCardHovered(false)}
            className="hmos-incoming-card island-capsule island-single-capsule celestial-island"
          >
            <div className="island-thumb-ring-wrap">
              {flow === 'incoming-receiving' && (
                <SquircleProgressRing pct={incomingPct} />
              )}
              <div className="island-squircle-thumb">
                <SceneArtwork scene="alpine" className="h-full w-full" />
              </div>
            </div>

            <div className="island-copy">
              <div className="island-title">alpine-twilight.jpg</div>
              <div
                className={`island-meta ${copiedIncoming ? 'is-copied' : ''}`}
              >
                {flow === 'incoming-receiving'
                  ? `Receiving · ${incomingPct}%`
                  : copiedIncoming
                    ? 'Copied · Ctrl+V'
                    : '6.4 MB'}
              </div>
            </div>

            <div className="island-inline-actions">
              {flow === 'incoming-complete' ? (
                <>
                  <button
                    type="button"
                    className="island-pearl-btn"
                    onClick={() =>
                      triggerIncomingSwallow('Opened alpine-twilight.jpg')
                    }
                  >
                    <span>Open</span>
                  </button>

                  <button
                    type="button"
                    className={`island-circle-btn is-mobile-optional ${copiedIncoming ? 'is-copied' : ''}`}
                    title={copiedIncoming ? 'Copied' : 'Copy File'}
                    onClick={() => {
                      setCopiedIncoming(true)
                      setStatusNote('Copied alpine-twilight.jpg to clipboard')
                    }}
                  >
                    {copiedIncoming ? (
                      <Check size={14} strokeWidth={2.5} />
                    ) : (
                      <Copy size={13} />
                    )}
                  </button>

                  <button
                    type="button"
                    className="island-circle-btn"
                    title="Show in Folder"
                    onClick={() =>
                      triggerIncomingSwallow('Revealed in Vela/Photos')
                    }
                  >
                    <FolderOpen size={13} />
                  </button>

                  <button
                    type="button"
                    className="island-circle-btn"
                    title="Dismiss"
                    onClick={() =>
                      triggerIncomingSwallow('Dismissed into Celestial Portal')
                    }
                  >
                    <X size={13} />
                  </button>
                </>
              ) : (
                <button
                  type="button"
                  className="island-circle-btn"
                  title="Cancel transfer"
                  onClick={() => triggerIncomingSwallow('Transfer cancelled')}
                >
                  <X size={13} />
                </button>
              )}
            </div>

            {flow === 'incoming-receiving' && (
              <div className="island-filament-track" aria-hidden="true">
                <div
                  className="island-filament-fill"
                  style={{ width: `${Math.max(4, incomingPct)}%` }}
                />
              </div>
            )}

            {flow === 'incoming-complete' && (
              <div
                className="hmos-autohide-line"
                style={{
                  animationPlayState: cardHovered ? 'paused' : 'running',
                }}
              />
            )}
          </div>
        )}

        {/* 1:1 REAL Vela Outgoing Dynamic Island Pill (.island-outgoing-pill) */}
        {showOutgoingDom && (
          <div
            ref={outgoingRef}
            className={`island-outgoing-pill celestial-island ${
              flow === 'outgoing-complete' || flow === 'outgoing-beat1'
                ? 'is-below-portal'
                : ''
            }`}
          >
            {flow === 'outgoing-sending' ? (
              <span className="island-pulse-orb" aria-hidden="true" />
            ) : (
              <span className="island-sent-check" aria-hidden="true">
                <Check size={12} strokeWidth={2.6} />
              </span>
            )}

            <div className="island-copy">
              <div className="island-outgoing-title">
                {flow === 'outgoing-sending'
                  ? `Sending · ${outgoingPct}%`
                  : 'Sent file'}
              </div>
              <div className="island-outgoing-meta">
                <span className="island-outgoing-file">studio-reel.mov</span>
                {flow === 'outgoing-sending' && (
                  <span className="island-outgoing-speed">· 84.2 MB/s</span>
                )}
              </div>
            </div>

            {flow === 'outgoing-sending' && (
              <button
                type="button"
                className="island-circle-btn is-skip"
                title="Cancel transfer"
                onClick={() => {
                  clearMotionTimers()
                  setFlow('idle')
                  setPortalMode('portal')
                  setStatusNote('Outgoing transfer cancelled')
                }}
              >
                <X size={12} />
              </button>
            )}

            <div className="island-filament-track" aria-hidden="true">
              <div
                className="island-filament-fill"
                style={{
                  width: `${
                    flow === 'outgoing-sending' ? Math.max(4, outgoingPct) : 100
                  }%`,
                }}
              />
            </div>
          </div>
        )}
      </div>

      {/* Quiet Stage Footer Controls OUTSIDE the Monitor Frame */}
      <div className="mt-3.5 flex flex-wrap items-center justify-between gap-2.5 px-0.5">
        <span className="inline-flex min-w-0 items-center gap-2 text-[12px] text-[#8b95a5] sm:text-[12.5px]">
          <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[#f5f7fa]" />
          <span className="truncate">{statusNote}</span>
        </span>

        <div className="flex shrink-0 items-center gap-2">
          <button
            type="button"
            onClick={startIncomingReplay}
            className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.1] bg-[#14171e] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:bg-[#1e2330] hover:text-white"
          >
            <RotateCcw className="h-3.5 w-3.5 text-[#8b95a5]" />
            Replay Incoming
          </button>
          <button
            type="button"
            onClick={startOutgoingReplay}
            className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-white/[0.1] bg-[#14171e] px-3 py-1.5 text-[12px] font-medium text-[#d6dde8] transition-colors hover:border-white/[0.18] hover:bg-[#1e2330] hover:text-white"
          >
            <Send className="h-3.5 w-3.5 text-[#8b95a5]" />
            Send Outgoing
          </button>
        </div>
      </div>
    </div>
  )
}
