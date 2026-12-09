import { useEffect, useRef, useState, type FormEvent } from 'react'
import {
  ArrowLeft,
  Check,
  Copy,
  Link2,
  Plus,
  RotateCcw,
  Trash2,
  X,
} from 'lucide-react'
import { AnimatePresence, motion } from 'motion/react'
import { VelaLogo } from '../VelaLogo'

interface SharedBrowserFile {
  id: string
  name: string
  size: string
}

const SAMPLE_SHARE_POOL: SharedBrowserFile[] = [
  { id: 'f1', name: 'studio-reel.mov', size: '48.2 MB' },
  { id: 'f2', name: 'release-notes.pdf', size: '1.4 MB' },
  { id: 'f3', name: 'ui-assets.zip', size: '18.6 MB' },
]

// Exact deterministic 21x21 QR matrix from PopoverView.tsx buildMockPreviewQrSvg()
const QR_MATRIX_ROWS = [
  '111111101010101111111',
  '100000100101001000001',
  '101110101100101011101',
  '101110100011001011101',
  '101110101010101011101',
  '100000100100101000001',
  '111111101010101111111',
  '000000001101000000000',
  '101101110010110110101',
  '010010001101001001010',
  '110101101011010110011',
  '001010010100101001100',
  '101110101101011010110',
  '000000001010100101001',
  '111111100101101011010',
  '100000101010010100101',
  '101110101101101110110',
  '101110100010010001001',
  '101110101110101101101',
  '100000100101010010010',
  '111111101011001101011',
]

const QR_SVG_PATH = (() => {
  const parts: string[] = []
  for (let r = 0; r < QR_MATRIX_ROWS.length; r += 1) {
    const row = QR_MATRIX_ROWS[r]
    for (let c = 0; c < row.length; c += 1) {
      if (row[c] === '1') {
        parts.push(`M${c + 2},${r + 2}h1v1h-1z`)
      }
    }
  }
  return parts.join('')
})()

function formatTimer(seconds: number): string {
  const safe = Math.max(0, seconds)
  const m = Math.floor(safe / 60)
  const s = safe % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

export function PairingQrReplica() {
  const [webDropActive, setWebDropActive] = useState(true)
  const [remainingSec, setRemainingSec] = useState(14 * 60 + 42)
  const [copiedUrl, setCopiedUrl] = useState(false)
  const [sharedFiles, setSharedFiles] = useState<SharedBrowserFile[]>([
    SAMPLE_SHARE_POOL[0],
  ])
  const [manualIp, setManualIp] = useState('100.64.0.12')
  const [manualBusy, setManualBusy] = useState(false)
  const [manualStatus, setManualStatus] = useState<string>('')

  const [pairStatus, setPairStatus] = useState<'pending' | 'accepted' | 'declined'>('pending')
  const [pairPeerName, setPairPeerName] = useState('Pixel 9 Pro')
  const [pairRoute, setPairRoute] = useState<'LAN' | 'Tailscale'>('LAN')
  const [pairCode, setPairCode] = useState('482 910')

  const webDropUrl = 'https://192.168.1.24:3112/drop'
  const webDropPin = '482910'
  const timersRef = useRef<number[]>([])

  useEffect(() => {
    const timers = timersRef.current
    return () => {
      for (const id of timers) window.clearTimeout(id)
    }
  }, [])

  const scheduleTimer = (fn: () => void, ms: number) => {
    const id = window.setTimeout(fn, ms)
    timersRef.current.push(id)
  }

  useEffect(() => {
    if (!webDropActive) return
    const interval = window.setInterval(() => {
      setRemainingSec((prev) => (prev <= 1 ? 15 * 60 : prev - 1))
    }, 1000)
    return () => window.clearInterval(interval)
  }, [webDropActive])

  const handleToggleWebDrop = () => {
    setWebDropActive((prev) => {
      const next = !prev
      if (next) setRemainingSec(15 * 60)
      return next
    })
  }

  const handleCopyUrl = () => {
    navigator.clipboard?.writeText(`${webDropUrl}?pin=${webDropPin}`).catch(() => {})
    setCopiedUrl(true)
    scheduleTimer(() => setCopiedUrl(false), 1800)
  }

  const handleAddSharedFile = () => {
    setSharedFiles((prev) => {
      const nextCandidate = SAMPLE_SHARE_POOL.find(
        (candidate) => !prev.some((item) => item.id === candidate.id),
      )
      if (nextCandidate) return [...prev, nextCandidate]
      return [
        ...prev,
        {
          id: `f-${Date.now()}`,
          name: `clip-export-${prev.length + 1}.mp4`,
          size: '24.5 MB',
        },
      ]
    })
  }

  const handleRemoveSharedFile = (id: string) => {
    setSharedFiles((prev) => prev.filter((item) => item.id !== id))
  }

  const handleManualConnect = (event: FormEvent) => {
    event.preventDefault()
    const targetIp = manualIp.trim()
    if (!targetIp || manualBusy) {
      setManualStatus('Enter a local or Tailscale IP address.')
      return
    }
    setManualBusy(true)
    setManualStatus(`Sending pair request to ${targetIp}...`)
    scheduleTimer(() => {
      setManualBusy(false)
      const isTailscale = targetIp.startsWith('100.')
      setPairPeerName(isTailscale ? 'Pixel 9 Pro' : 'Galaxy S25')
      setPairRoute(isTailscale ? 'Tailscale' : 'LAN')
      setPairCode(isTailscale ? '739 204' : '482 910')
      setPairStatus('pending')
      setManualStatus(`Pair request sent to ${targetIp}. Approve on device.`)
    }, 480)
  }

  const handleResetPairCard = () => {
    setPairStatus('pending')
    setPairPeerName('Pixel 9 Pro')
    setPairRoute('LAN')
    setPairCode('482 910')
  }

  return (
    <div className="mx-auto flex w-full max-w-[820px] flex-col items-center justify-center gap-5 lg:flex-row lg:items-stretch lg:gap-6">
      {/* LEFT / PRIMARY: 1:1 Replica of Real PopoverView.tsx view === 'connect' */}
      <div className="flex w-full max-w-[396px] flex-col overflow-hidden rounded-[14px] border border-white/[0.09] bg-[#14171e] text-[#f5f7fa] shadow-[0_24px_60px_-14px_rgba(0,0,0,0.72)]">
        {/* Exact .tray-header.tray-sub-header (height 48px) */}
        <header className="flex h-[48px] min-h-[48px] items-center justify-between border-b border-[#232836] bg-[#14171e] pr-[12px] pl-[14px]">
          <button
            type="button"
            onClick={() => setManualStatus('')}
            className="inline-flex cursor-pointer items-center gap-[8px] rounded-[7px] py-[4px] pr-[6px] pl-[2px] text-[14px] font-semibold tracking-[-0.015em] text-[#f5f7fa] transition-colors hover:bg-[#1e2330]"
          >
            <ArrowLeft className="h-[16px] w-[16px]" strokeWidth={1.85} />
            <span>Connect &amp; Web Drop</span>
          </button>
          <button
            type="button"
            onClick={() => setManualStatus('')}
            className="inline-flex cursor-pointer items-center"
            aria-label="Back shortcut"
          >
            <kbd className="inline-flex h-[20px] min-w-[20px] items-center justify-center rounded-[5px] border border-white/[0.1] bg-[#1b202b] px-[5px] font-sans text-[10.5px] font-medium leading-none text-[#8b95a5]">
              Esc
            </kbd>
          </button>
        </header>

        {/* Exact .tray-body.tray-settings-body */}
        <div className="flex flex-1 flex-col px-[14px] py-[12px]">
          <div className="px-[2px] pt-[2px] pb-[7px] text-[10.5px] font-semibold uppercase tracking-[0.065em] text-[#6e788a]">
            WEB DROP (OFFLINE BROWSER)
          </div>

          {/* Exact .tray-group-card */}
          <div className="flex flex-col overflow-hidden rounded-[10px] border border-[#232836] bg-[#1a1e28]">
            {/* Exact .tray-group-row */}
            <div className="flex min-h-[40px] items-center justify-between gap-[12px] px-[13px] py-[8px]">
              <div className="flex min-w-0 flex-1 flex-col gap-[2px]">
                <div className="text-[13px] font-medium tracking-[-0.01em] text-[#f5f7fa] tabular-nums">
                  {webDropActive
                    ? `Session Active · ${formatTimer(remainingSec)}`
                    : 'Web Drop / QR'}
                </div>
                <div className="text-[11.5px] leading-[1.25] text-[#8b95a5]">
                  Scan from any phone browser on the same Wi-Fi
                </div>
              </div>

              {/* Exact .tray-switch.tray-switch-md (34x19px monochrome toggle) */}
              <button
                type="button"
                role="switch"
                aria-checked={webDropActive}
                aria-label="Toggle Web Drop session"
                onClick={handleToggleWebDrop}
                className={`relative h-[19px] w-[34px] shrink-0 cursor-pointer rounded-full transition-colors duration-150 ${
                  webDropActive ? 'bg-[#f5f7fa]' : 'bg-[#2b3140]'
                }`}
              >
                <span
                  className={`absolute top-[2px] left-[2px] h-[15px] w-[15px] rounded-full transition-transform duration-150 ${
                    webDropActive
                      ? 'translate-x-[15px] bg-[#14171e]'
                      : 'translate-x-0 bg-[#8b95a5]'
                  }`}
                />
              </button>
            </div>

            {webDropActive && (
              <>
                {/* Exact .tray-webdrop-body */}
                <div className="flex items-center gap-[10px] border-t border-[#232836] px-[11px] py-[11px] sm:gap-[13px] sm:px-[13px] sm:py-[12px]">
                  {/* Exact .tray-qr-frame (96x96px crisp SVG) */}
                  <div className="flex h-[78px] w-[78px] shrink-0 items-center justify-center rounded-[10px] bg-[#f5f7fa] p-[5px] sm:h-[96px] sm:w-[96px]">
                    <svg
                      viewBox="0 0 25 25"
                      shapeRendering="crispEdges"
                      className="block h-full w-full"
                      role="img"
                      aria-label="Browser Drop QR code"
                    >
                      <rect width="25" height="25" fill="#F5F7FA" />
                      <path fill="#14171E" d={QR_SVG_PATH} />
                    </svg>
                  </div>

                  {/* Exact .tray-webdrop-meta */}
                  <div className="flex min-w-0 flex-1 flex-col gap-[7px]">
                    <div className="flex items-baseline justify-between gap-[8px]">
                      <span className="text-[11.5px] text-[#8b95a5]">PIN</span>
                      <span className="font-mono text-[13.5px] font-semibold tracking-[0.14em] text-[#f5f7fa] sm:text-[15px]">
                        {webDropPin}
                      </span>
                    </div>

                    <div className="flex items-center gap-[6px] rounded-[7px] border border-[#232836] bg-[#12151c] py-[4px] pr-[6px] pl-[8px]">
                      <span
                        title={webDropUrl}
                        className="min-w-0 flex-1 truncate font-mono text-[10.5px] text-[#8b95a5] sm:text-[11px]"
                      >
                        {webDropUrl}
                      </span>
                      <button
                        type="button"
                        onClick={handleCopyUrl}
                        title="Copy Web Drop URL"
                        aria-label="Copy Web Drop URL"
                        className={`inline-flex h-[24px] w-[24px] shrink-0 cursor-pointer items-center justify-center rounded-[6px] transition-colors hover:bg-[#1e2330] ${
                          copiedUrl
                            ? 'bg-[#232936] text-[#f5f7fa]'
                            : 'text-[#9aa5b6] hover:text-[#f5f7fa]'
                        }`}
                      >
                        {copiedUrl ? <Check size={13} /> : <Copy size={13} />}
                      </button>
                    </div>

                    <button
                      type="button"
                      onClick={handleAddSharedFile}
                      className="inline-flex h-[28px] w-full cursor-pointer items-center justify-center gap-[5px] rounded-[6px] border border-white/[0.08] bg-[#242a38] px-[8px] text-[11px] font-medium whitespace-nowrap text-[#c7d0df] transition-colors hover:bg-[#2c3344] hover:text-[#f5f7fa] sm:px-[10px] sm:text-[12px]"
                    >
                      <Plus size={12} className="shrink-0" />
                      <span>Share File to Browser</span>
                    </button>
                  </div>
                </div>

                {/* Exact .tray-webdrop-files */}
                {sharedFiles.length > 0 && (
                  <div className="flex flex-col gap-[4px] border-t border-[#232836] px-[13px] pt-[6px] pb-[8px]">
                    {sharedFiles.slice(0, 3).map((file) => (
                      <div
                        key={file.id}
                        className="flex items-center gap-[8px] text-[12px]"
                      >
                        <span
                          title={file.name}
                          className="min-w-0 flex-1 truncate text-[#f5f7fa]"
                        >
                          {file.name}
                        </span>
                        <span className="shrink-0 text-[11px] tabular-nums text-[#8b95a5]">
                          {file.size}
                        </span>
                        <button
                          type="button"
                          onClick={() => handleRemoveSharedFile(file.id)}
                          title="Remove shared file"
                          aria-label={`Remove ${file.name}`}
                          className="inline-flex h-[24px] w-[24px] shrink-0 cursor-pointer items-center justify-center rounded-[6px] text-[#9aa5b6] transition-colors hover:bg-[#1e2330] hover:text-[#f5f7fa]"
                        >
                          <Trash2 size={12} />
                        </button>
                      </div>
                    ))}
                  </div>
                )}
              </>
            )}
          </div>

          {/* Exact PAIR VIA IP / TAILSCALE section */}
          <div className="px-[2px] pt-[14px] pb-[7px] text-[10.5px] font-semibold uppercase tracking-[0.065em] text-[#6e788a]">
            PAIR VIA IP / TAILSCALE
          </div>

          <div className="flex flex-col overflow-hidden rounded-[10px] border border-[#232836] bg-[#1a1e28]">
            <form
              onSubmit={handleManualConnect}
              className="flex items-center gap-[8px] px-[12px] py-[10px]"
            >
              <input
                type="text"
                value={manualIp}
                onChange={(e) => setManualIp(e.target.value)}
                placeholder="100.x.y.z or 192.168.x.x"
                spellCheck={false}
                aria-label="Peer IP or Tailscale address"
                className="h-[30px] min-w-0 flex-1 rounded-[7px] border border-[#232836] bg-[#12151c] px-[10px] font-mono text-[12px] text-[#f5f7fa] placeholder:text-[#555e70] focus:border-[#8b95a5] focus:outline-none"
              />
              <button
                type="submit"
                className={`inline-flex h-[26px] shrink-0 cursor-pointer items-center justify-center rounded-[6px] bg-[#f5f7fa] px-[11px] text-[12px] font-semibold text-[#14171e] transition-opacity hover:opacity-90 ${
                  !manualIp.trim() || manualBusy ? 'opacity-50' : ''
                }`}
              >
                {manualBusy ? 'Connecting...' : 'Connect'}
              </button>
            </form>
            {manualStatus && (
              <div className="px-[12px] pb-[10px] text-[11.5px] text-[#8b95a5]">
                {manualStatus}
              </div>
            )}
          </div>
        </div>

        {/* Exact .tray-footer (height 42px) */}
        <footer className="flex h-[42px] min-h-[42px] items-center justify-between gap-[8px] border-t border-[#232836] bg-[#101319] px-[14px]">
          <div className="inline-flex items-center gap-[7px] text-[12px] font-medium text-[#8b95a5]">
            <VelaLogo className="h-[14px] w-[14px] text-[#f5f7fa]" />
            <span>Vela 2.1</span>
          </div>
          <button
            type="button"
            onClick={handleResetPairCard}
            className="inline-flex cursor-pointer items-center gap-[6px] rounded-[6px] px-[4px] py-[3px] text-[12px] font-medium text-[#8b95a5] transition-colors hover:bg-[#1e2330] hover:text-[#f5f7fa]"
          >
            <span>Back</span>
            <kbd className="inline-flex h-[20px] min-w-[20px] items-center justify-center rounded-[5px] border border-white/[0.1] bg-[#1b202b] px-[5px] font-sans text-[10.5px] font-medium leading-none text-[#8b95a5]">
              Esc
            </kbd>
          </button>
        </footer>
      </div>

      {/* RIGHT / COMPANION: 1:1 Replica of Floating Incoming Pair Approval Island (OverlayView.tsx) */}
      <div
        className="relative flex w-full max-w-[396px] flex-col items-center justify-center overflow-hidden rounded-[14px] border border-white/[0.08] px-4 py-12 lg:max-w-[388px] lg:py-10"
        style={{
          background:
            'radial-gradient(ellipse 76% 88% at 50% 0%, #141f35 0%, #090d16 56%, #05080f 100%)',
        }}
      >
        {/* Authentic Celestial Dome top-edge aura peeking above the lowered pair island */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-x-0 top-0 h-[120px]"
          style={{
            background:
              'radial-gradient(ellipse 58% 72% at 50% 0%, rgba(232, 245, 255, 0.34) 0%, rgba(165, 206, 255, 0.14) 44%, transparent 100%)',
          }}
        />
        <div
          aria-hidden="true"
          className="pointer-events-none absolute top-0 left-1/2 h-[2px] w-[180px] -translate-x-1/2 rounded-full"
          style={{
            background:
              'linear-gradient(90deg, transparent 0%, rgba(236, 246, 255, 0.85) 50%, transparent 100%)',
          }}
        />

        {/* Exact .hmos-pair-card.celestial-island (width 316px, radius 22px, padding 13px 15px 12px) */}
        <AnimatePresence mode="wait">
          <motion.div
            key={`${pairStatus}-${pairPeerName}-${pairCode}`}
            initial={{ opacity: 0, y: -12, scale: 0.96 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, y: -8, scale: 0.96 }}
            transition={{ duration: 0.28, ease: [0.22, 1, 0.36, 1] }}
            className="relative z-10 w-full max-w-[316px] overflow-hidden rounded-[22px] px-[15px] pt-[13px] pb-[12px] text-[#f4f8ff]"
            style={{
              background:
                'radial-gradient(68% 54% at 50% 0%, rgba(215, 236, 255, 0.16) 0%, rgba(195, 226, 255, 0.04) 55%, transparent 100%), linear-gradient(180deg, rgba(16, 22, 36, 0.86) 0%, rgba(11, 15, 24, 0.82) 100%)',
              boxShadow:
                '0 20px 52px rgba(0, 0, 0, 0.52), 0 4px 16px rgba(0, 0, 0, 0.30)',
              backdropFilter: 'blur(28px) saturate(1.45)',
            }}
          >
            {/* Exact .celestial-island::before 1px top-center specular rim */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-0 rounded-[22px] p-[1px]"
              style={{
                background:
                  'radial-gradient(76% 120% at 50% 0%, rgba(236, 246, 255, 0.78) 0%, rgba(196, 226, 255, 0.30) 50%, rgba(175, 205, 240, 0.14) 100%)',
                WebkitMask:
                  'linear-gradient(#fff 0 0) content-box, linear-gradient(#fff 0 0)',
                WebkitMaskComposite: 'xor',
                maskComposite: 'exclude',
              }}
            />

            {pairStatus === 'pending' && (
              <>
                <div className="relative z-10 flex items-center gap-[11px]">
                  <div className="flex h-[36px] w-[36px] shrink-0 items-center justify-center rounded-[12px] border border-[#e2f0ff]/[0.12] bg-white/[0.08] text-[#f4f8ff]">
                    <Link2 size={15} />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="truncate text-[13.5px] font-semibold text-[#f4f8ff]">
                      {pairPeerName} wants to pair
                    </div>
                    <div className="mt-[2px] text-[11.5px] tracking-[0.02em] tabular-nums text-[#9cb0ca]">
                      {pairRoute} · {pairCode}
                    </div>
                  </div>
                </div>

                <div className="relative z-10 mt-[11px] flex items-center gap-[8px] border-t border-[#e2f0ff]/[0.10] pt-[10px]">
                  <button
                    type="button"
                    onClick={() => setPairStatus('accepted')}
                    className="inline-flex h-[28px] shrink-0 cursor-pointer items-center justify-center gap-[4px] rounded-full bg-[#f2f7ff]/[0.92] px-[12px] text-[12px] font-semibold tracking-[-0.01em] text-[#0b1120] shadow-[0_2px_10px_rgba(0,0,0,0.22)] transition-all hover:-translate-y-[0.5px] hover:bg-white"
                  >
                    <Check size={13} />
                    <span>Accept</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setPairStatus('declined')}
                    className="inline-flex h-[28px] shrink-0 cursor-pointer items-center justify-center gap-[4px] rounded-full border border-[#e2f0ff]/[0.12] bg-white/[0.08] px-[11px] text-[12px] font-medium text-[#dce7f7] transition-colors hover:bg-white/[0.15]"
                  >
                    <X size={13} />
                    <span>Decline</span>
                  </button>
                </div>
              </>
            )}

            {pairStatus === 'accepted' && (
              <>
                <div className="relative z-10 flex items-center gap-[11px]">
                  <div className="flex h-[36px] w-[36px] shrink-0 items-center justify-center rounded-[12px] border border-white/[0.14] bg-[#232936] text-[#f5f7fa]">
                    <Check size={16} />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="truncate text-[13.5px] font-semibold text-[#f4f8ff]">
                      {pairPeerName} paired
                    </div>
                    <div className="mt-[2px] text-[11.5px] tracking-[0.02em] text-[#9cb0ca]">
                      Ready on {pairRoute} · Trusted device
                    </div>
                  </div>
                </div>

                <div className="relative z-10 mt-[11px] flex items-center justify-between gap-[8px] border-t border-[#e2f0ff]/[0.10] pt-[10px]">
                  <span className="inline-flex items-center gap-1.5 text-[11.5px] text-[#d6dde8]">
                    <span className="h-[5.5px] w-[5.5px] rounded-full bg-[#f5f7fa]" />
                    Connected
                  </span>
                  <button
                    type="button"
                    onClick={handleResetPairCard}
                    className="inline-flex h-[28px] shrink-0 cursor-pointer items-center justify-center gap-[5px] rounded-full border border-[#e2f0ff]/[0.12] bg-white/[0.08] px-[11px] text-[12px] font-medium text-[#dce7f7] transition-colors hover:bg-white/[0.15]"
                  >
                    <RotateCcw size={12} />
                    <span>Reset</span>
                  </button>
                </div>
              </>
            )}

            {pairStatus === 'declined' && (
              <>
                <div className="relative z-10 flex items-center gap-[11px]">
                  <div className="flex h-[36px] w-[36px] shrink-0 items-center justify-center rounded-[12px] border border-[#e2f0ff]/[0.12] bg-white/[0.06] text-[#9cb0ca]">
                    <X size={15} />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="truncate text-[13.5px] font-semibold text-[#f4f8ff]">
                      Pair request declined
                    </div>
                    <div className="mt-[2px] text-[11.5px] text-[#9cb0ca]">
                      {pairPeerName} · Dismissed
                    </div>
                  </div>
                </div>

                <div className="relative z-10 mt-[11px] flex items-center justify-end gap-[8px] border-t border-[#e2f0ff]/[0.10] pt-[10px]">
                  <button
                    type="button"
                    onClick={handleResetPairCard}
                    className="inline-flex h-[28px] shrink-0 cursor-pointer items-center justify-center gap-[5px] rounded-full border border-[#e2f0ff]/[0.12] bg-white/[0.08] px-[11px] text-[12px] font-medium text-[#dce7f7] transition-colors hover:bg-white/[0.15]"
                  >
                    <RotateCcw size={12} />
                    <span>Reset</span>
                  </button>
                </div>
              </>
            )}
          </motion.div>
        </AnimatePresence>

        {/* Subtle quiet caption inside dark desktop frame */}
        <p className="relative z-10 mt-6 text-center text-[11.5px] text-[#6d778a]">
          One-tap pairing prompt on desktop
        </p>
      </div>
    </div>
  )
}
