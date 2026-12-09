import { useEffect, useState } from 'react'
import {
  ArrowLeft,
  Check,
  ChevronRight,
  Clipboard,
  Copy,
  CornerDownLeft,
  Folder,
  FolderOpen,
  History,
  Image as ImageIcon,
  Laptop,
  Link2,
  QrCode,
  RefreshCw,
  Settings,
  Smartphone,
  Target,
  Unlink,
  Upload,
  X,
} from 'lucide-react'

type TrayView = 'main' | 'settings' | 'activity'
type AppearancePref = 'auto' | 'dark' | 'light'

interface TrayDevice {
  id: string
  name: string
  kind: 'phone' | 'laptop'
  online: boolean
  route: 'LAN' | 'Tailscale'
}

const INITIAL_PAIRED: TrayDevice[] = [
  { id: 'pixel', name: 'Pixel 9 Pro', kind: 'phone', online: true, route: 'LAN' },
  {
    id: 'workstation',
    name: 'Linux Workstation',
    kind: 'laptop',
    online: false,
    route: 'LAN',
  },
]

const NEARBY_GALAXY: TrayDevice = {
  id: 'galaxy',
  name: 'Galaxy S25',
  kind: 'phone',
  online: true,
  route: 'LAN',
}

interface ActivityEntry {
  id: string
  kind: 'image' | 'clipboard'
  title: string
  peerName: string
  meta: string
}

const DEMO_ACTIVITY: ActivityEntry[] = [
  {
    id: 'act-1',
    kind: 'image',
    title: 'alpine-twilight.jpg',
    peerName: 'Pixel 9 Pro',
    meta: '6.4 MB · 2m ago',
  },
  {
    id: 'act-2',
    kind: 'clipboard',
    title: 'https://github.com/vael01id/veladrop',
    peerName: 'Pixel 9 Pro',
    meta: '36 B · 7m ago',
  },
]

function copyTextSafe(value: string) {
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    void navigator.clipboard.writeText(value).catch(() => {
      // Ignore restricted clipboard environments
    })
  }
}

function formatCountdown(totalSeconds: number): string {
  const m = Math.floor(totalSeconds / 60)
  const s = totalSeconds % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

function VelaSailMark({ size = 20 }: { size?: number }) {
  return (
    <svg
      viewBox="0 0 100 100"
      width={size}
      height={size}
      className="tray-sail-svg"
      aria-hidden="true"
    >
      <path
        fill="currentColor"
        opacity="0.72"
        d="M 52.8,29.5 C 49.6,41.6 42.6,52.8 31.2,61.0 Q 21.8,62.4 13.8,66.8 C 20.6,56.2 37.2,42.8 52.8,29.5 Z"
      />
      <path
        fill="currentColor"
        d="M 58.6,17.2 C 72.4,25.0 81.8,41.2 79.2,57.8 Q 78.4,61.8 76.8,64.4 Q 59.2,58.8 39.8,60.6 C 51.4,51.4 59.0,36.6 58.6,17.2 Z"
      />
      <path
        fill="currentColor"
        opacity="0.88"
        d="M 9.6,76.8 Q 50.0,53.2 90.4,76.8 Q 50.0,61.4 9.6,76.8 Z"
      />
    </svg>
  )
}

function MonochromeSwitch({
  checked,
  size = 'md',
  label,
  onToggle,
}: {
  checked: boolean
  size?: 'sm' | 'md'
  label: string
  onToggle: () => void
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      className={`tray-switch tray-switch-${size} ${checked ? 'is-on' : ''}`}
      onClick={(e) => {
        e.stopPropagation()
        onToggle()
      }}
    >
      <span className="tray-switch-knob" />
    </button>
  )
}

export function DesktopTrayReplica() {
  const [view, setView] = useState<TrayView>('main')
  const [searchQuery, setSearchQuery] = useState('')
  const [pairedDevices, setPairedDevices] =
    useState<TrayDevice[]>(INITIAL_PAIRED)
  const [selectedId, setSelectedId] = useState('pixel')
  const [portalTargetId, setPortalTargetId] = useState('pixel')
  const [actionsOpen, setActionsOpen] = useState(false)
  const [actionIdx, setActionIdx] = useState(0)
  const [guestRemaining, setGuestRemaining] = useState(0)
  const [notice, setNotice] = useState<string | null>(null)
  const [copiedIp, setCopiedIp] = useState(false)
  const [copiedHistoryId, setCopiedHistoryId] = useState<string | null>(null)

  // Real Settings state matching v2.1.1 Settings view
  const [autoClipboard, setAutoClipboard] = useState(true)
  const [autoOpenFolder, setAutoOpenFolder] = useState(false)
  const [sortByCategory, setSortByCategory] = useState(true)
  const [bleProximity, setBleProximity] = useState(true)
  const [startOnLogin, setStartOnLogin] = useState(false)
  const [appearance, setAppearance] = useState<AppearancePref>('dark')

  const guestActive = guestRemaining > 0
  const resolvedTheme = appearance === 'light' ? 'light' : 'dark'

  useEffect(() => {
    if (!notice) return
    const t = window.setTimeout(() => setNotice(null), 2200)
    return () => window.clearTimeout(t)
  }, [notice])

  useEffect(() => {
    if (!guestActive) return
    const id = window.setInterval(() => {
      setGuestRemaining((prev) => (prev > 1 ? prev - 1 : 0))
    }, 1000)
    return () => window.clearInterval(id)
  }, [guestActive])

  const flashNotice = (msg: string) => {
    setNotice(msg)
    setActionsOpen(false)
  }

  const galaxyPaired = pairedDevices.some((d) => d.id === 'galaxy')
  const q = searchQuery.trim().toLowerCase()

  const pairedOnline = pairedDevices.filter(
    (d) => d.online && (!q || d.name.toLowerCase().includes(q)),
  )
  const pairedOffline = pairedDevices.filter(
    (d) => !d.online && (!q || d.name.toLowerCase().includes(q)),
  )
  const showNearbyGalaxy =
    !galaxyPaired && (!q || NEARBY_GALAXY.name.toLowerCase().includes(q))

  const activeTarget =
    pairedDevices.find((d) => d.id === selectedId && d.online) ??
    pairedDevices.find((d) => d.online) ??
    pairedDevices[0]

  const handlePairGalaxy = () => {
    if (!galaxyPaired) {
      setPairedDevices((prev) => [prev[0], NEARBY_GALAXY, ...prev.slice(1)])
    }
    setSelectedId('galaxy')
    flashNotice('Paired with Galaxy S25')
  }

  const handleUnpairDevice = (dev: TrayDevice) => {
    if (dev.id === 'galaxy') {
      setPairedDevices((prev) => prev.filter((d) => d.id !== 'galaxy'))
      if (selectedId === 'galaxy') setSelectedId('pixel')
      if (portalTargetId === 'galaxy') setPortalTargetId('pixel')
      flashNotice('Unpaired Galaxy S25')
      return
    }
    flashNotice(`Unpair ${dev.name} requested`)
  }

  const actionMenuItems = [
    ...(activeTarget && activeTarget.id !== portalTargetId
      ? [
          {
            id: 'set-portal',
            label: 'Set as Portal Target',
            icon: <Target size={14} />,
            dividerBefore: false,
            badge: undefined as string | undefined,
            onSelect: () => {
              setPortalTargetId(activeTarget.id)
              flashNotice(`${activeTarget.name} set as Portal target`)
            },
          },
        ]
      : []),
    {
      id: 'send-folder',
      label: 'Send Folder...',
      icon: <FolderOpen size={14} />,
      dividerBefore: false,
      badge: undefined as string | undefined,
      onSelect: () => flashNotice(`Choose folder for ${activeTarget.name}`),
    },
    {
      id: 'send-clipboard',
      label: 'Send Clipboard',
      icon: <Clipboard size={14} />,
      dividerBefore: false,
      badge: undefined as string | undefined,
      onSelect: () => flashNotice(`Sent clipboard to ${activeTarget.name}`),
    },
    {
      id: 'web-drop',
      label: 'Web Drop / QR',
      icon: <QrCode size={14} />,
      dividerBefore: true,
      badge: undefined as string | undefined,
      onSelect: () => flashNotice('Web Drop QR ready on 192.168.1.24'),
    },
    {
      id: 'connect-manual',
      label: 'Connect Manually',
      icon: <Link2 size={14} />,
      dividerBefore: false,
      badge: undefined as string | undefined,
      onSelect: () => flashNotice('Open Pairing & QR tab to connect by IP'),
    },
    {
      id: 'recent-activity',
      label: 'Recent Activity',
      icon: <History size={14} />,
      dividerBefore: false,
      badge: String(DEMO_ACTIVITY.length),
      onSelect: () => {
        setActionsOpen(false)
        setView('activity')
      },
    },
    {
      id: 'refresh-devices',
      label: 'Refresh Devices',
      icon: <RefreshCw size={14} />,
      dividerBefore: false,
      badge: undefined as string | undefined,
      onSelect: () => flashNotice('Scanning local network...'),
    },
    {
      id: 'unpair-device',
      label: `Unpair ${activeTarget.name}`,
      icon: <Unlink size={14} />,
      dividerBefore: true,
      badge: undefined as string | undefined,
      onSelect: () => handleUnpairDevice(activeTarget),
    },
  ]

  const handleCopyTailscale = () => {
    copyTextSafe('100.64.0.12')
    setCopiedIp(true)
    flashNotice('Copied 100.64.0.12')
    window.setTimeout(() => setCopiedIp(false), 1600)
  }

  return (
    <div className="grid grid-cols-1 items-center gap-6 lg:grid-cols-12">
      {/* Left: 1:1 Authentic Vela v2.1 Desktop Tray Replica */}
      <div className="vela-replica mx-auto w-full max-w-[396px] lg:col-span-6">
        <div
          data-theme={resolvedTheme}
          className="tray-shell"
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              if (actionsOpen) setActionsOpen(false)
              else if (view !== 'main') setView('main')
            } else if (
              (e.ctrlKey || e.metaKey) &&
              e.key.toLowerCase() === 'k' &&
              view === 'main'
            ) {
              e.preventDefault()
              setActionsOpen((prev) => !prev)
            }
          }}
        >
          {/* ==================== VIEW 1: MAIN TRAY ==================== */}
          {view === 'main' && (
            <>
              <header className="tray-header">
                <span className="tray-brand-icon" aria-hidden="true">
                  <VelaSailMark size={20} />
                </span>
                <input
                  type="text"
                  className="tray-search-input"
                  placeholder="Drop files or search devices..."
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  spellCheck={false}
                  aria-label="Drop files or search devices"
                />
                {searchQuery && (
                  <button
                    type="button"
                    className="tray-icon-btn"
                    title="Clear search"
                    onClick={() => setSearchQuery('')}
                  >
                    <X size={14} />
                  </button>
                )}
                <div className="tray-header-icons">
                  <button
                    type="button"
                    className="tray-icon-btn"
                    title="Web Drop / QR"
                    onClick={() =>
                      flashNotice('Web Drop QR ready on 192.168.1.24')
                    }
                  >
                    <QrCode size={16} />
                  </button>
                  <button
                    type="button"
                    className="tray-icon-btn"
                    title="Settings"
                    onClick={() => {
                      setActionsOpen(false)
                      setView('settings')
                    }}
                  >
                    <Settings size={16} />
                  </button>
                </div>
              </header>

              <main className="tray-body">
                {/* DEVICES SECTION */}
                <section className="tray-section">
                  <div className="tray-section-title">DEVICES</div>
                  {pairedOnline.length === 0 && pairedOffline.length === 0 ? (
                    <div className="tray-empty-row">
                      No matching paired devices
                    </div>
                  ) : (
                    <div className="tray-list">
                      {pairedOnline.map((dev) => {
                        const isSelected = dev.id === activeTarget.id
                        const isPortal = dev.id === portalTargetId
                        return (
                          <button
                            key={dev.id}
                            type="button"
                            className={`tray-row tray-device-row ${
                              isSelected ? 'is-selected' : ''
                            }`}
                            onClick={() => setSelectedId(dev.id)}
                          >
                            <span className="tray-row-icon">
                              {dev.kind === 'phone' ? (
                                <Smartphone size={17} strokeWidth={1.7} />
                              ) : (
                                <Laptop size={17} strokeWidth={1.7} />
                              )}
                            </span>
                            <div className="tray-row-copy">
                              <div className="tray-row-name">{dev.name}</div>
                              <div className="tray-row-meta">
                                <span className="tray-online-dot" />
                                <span>{dev.route}</span>
                              </div>
                            </div>
                            {isPortal && (
                              <span className="tray-portal-badge">Portal</span>
                            )}
                          </button>
                        )
                      })}

                      {pairedOffline.map((dev) => (
                        <button
                          key={dev.id}
                          type="button"
                          className="tray-row tray-device-row is-offline"
                          onClick={() =>
                            flashNotice(`${dev.name} is currently offline`)
                          }
                        >
                          <span className="tray-row-icon">
                            <Laptop size={17} strokeWidth={1.7} />
                          </span>
                          <div className="tray-row-copy">
                            <div className="tray-row-name">{dev.name}</div>
                          </div>
                          <span className="tray-offline-label">Offline</span>
                        </button>
                      ))}
                    </div>
                  )}
                </section>

                {/* NEARBY SECTION */}
                {showNearbyGalaxy && (
                  <section className="tray-section">
                    <div className="tray-section-title">NEARBY</div>
                    <div className="tray-list">
                      <div className="tray-row tray-device-row">
                        <span className="tray-row-icon">
                          <Smartphone size={17} strokeWidth={1.7} />
                        </span>
                        <div className="tray-row-copy">
                          <div className="tray-row-name">
                            {NEARBY_GALAXY.name}
                          </div>
                          <div className="tray-row-meta">
                            <span>Nearby</span>
                          </div>
                        </div>
                        <div className="tray-nearby-actions">
                          <button
                            type="button"
                            className="tray-pill-btn"
                            onClick={handlePairGalaxy}
                          >
                            Pair
                          </button>
                        </div>
                      </div>
                    </div>
                  </section>
                )}

                {/* QUICK ACTIONS SECTION */}
                <section className="tray-section">
                  <div className="tray-section-title">QUICK ACTIONS</div>
                  <div className="tray-list">
                    <button
                      type="button"
                      className="tray-row tray-quick-row"
                      onClick={() =>
                        flashNotice(`Choose files to send to ${activeTarget.name}`)
                      }
                    >
                      <span className="tray-row-icon">
                        <Upload size={15} strokeWidth={1.75} />
                      </span>
                      <span className="tray-quick-label">
                        Choose Files to Send
                      </span>
                      <span className="tray-quick-right">
                        <span className="tray-quick-target">
                          {activeTarget.name}
                        </span>
                      </span>
                    </button>

                    <button
                      type="button"
                      className="tray-row tray-quick-row"
                      onClick={() =>
                        flashNotice(`Sent clipboard to ${activeTarget.name}`)
                      }
                    >
                      <span className="tray-row-icon">
                        <Clipboard size={15} strokeWidth={1.75} />
                      </span>
                      <span className="tray-quick-label">Send Clipboard</span>
                      <span className="tray-quick-right">
                        <span className="tray-keycaps">
                          <kbd>Ctrl</kbd>
                          <kbd aria-label="Shift">⇧</kbd>
                          <kbd>V</kbd>
                        </span>
                      </span>
                    </button>

                    <button
                      type="button"
                      className="tray-row tray-quick-row"
                      onClick={() => flashNotice('Opened Vela Downloads folder')}
                    >
                      <span className="tray-row-icon">
                        <Folder size={15} strokeWidth={1.75} />
                      </span>
                      <span className="tray-quick-label">Open Downloads</span>
                      <span className="tray-quick-right">
                        <span className="tray-keycaps">
                          <kbd>Ctrl</kbd>
                          <kbd>D</kbd>
                        </span>
                      </span>
                    </button>
                  </div>
                </section>
              </main>

              {notice && <div className="tray-toast">{notice}</div>}

              {/* Contextual Actions [Ctrl K] Popover (1:1 v210-pc-actions-dark.png) */}
              {actionsOpen && (
                <>
                  <div
                    className="tray-menu-backdrop"
                    onClick={() => setActionsOpen(false)}
                  />
                  <div
                    className="tray-actions-menu"
                    role="menu"
                    aria-label="Actions"
                  >
                    {actionMenuItems.map((item, i) => (
                      <div key={item.id}>
                        {item.dividerBefore && (
                          <div className="tray-menu-divider" />
                        )}
                        <button
                          type="button"
                          role="menuitem"
                          className={`tray-menu-item ${
                            i === actionIdx ? 'is-selected' : ''
                          }`}
                          onMouseEnter={() => setActionIdx(i)}
                          onClick={item.onSelect}
                        >
                          <span className="tray-menu-icon">{item.icon}</span>
                          <span className="tray-menu-label">{item.label}</span>
                          {item.badge && (
                            <span className="tray-menu-badge">
                              {item.badge}
                            </span>
                          )}
                        </button>
                      </div>
                    ))}
                  </div>
                </>
              )}

              {/* Pinned Main Footer */}
              <footer className="tray-footer">
                <div className="tray-footer-left">
                  <span className="tray-footer-guest-label">
                    {guestActive
                      ? `Everyone · ${formatCountdown(guestRemaining)}`
                      : 'Everyone (10m)'}
                  </span>
                  <MonochromeSwitch
                    size="sm"
                    checked={guestActive}
                    label="Everyone for 10 minutes"
                    onToggle={() => {
                      if (guestActive) {
                        setGuestRemaining(0)
                        flashNotice('Guest mode turned off')
                      } else {
                        setGuestRemaining(600)
                        flashNotice('Visible to everyone for 10 minutes')
                      }
                    }}
                  />
                </div>

                <div className="tray-footer-right">
                  <button
                    type="button"
                    className="tray-footer-cmd"
                    onClick={() =>
                      flashNotice(`Ready to send to ${activeTarget.name}`)
                    }
                  >
                    <span className="tray-footer-cmd-primary">Send</span>
                    <kbd className="tray-kbd-sm">
                      <CornerDownLeft size={10} strokeWidth={2.2} />
                    </kbd>
                  </button>
                  <span className="tray-footer-sep" />
                  <button
                    type="button"
                    className={`tray-footer-cmd ${actionsOpen ? 'is-open' : ''}`}
                    onClick={() => {
                      setActionsOpen((prev) => {
                        if (!prev) setActionIdx(0)
                        return !prev
                      })
                    }}
                  >
                    <span>Actions</span>
                    <span className="tray-keycaps">
                      <kbd>Ctrl</kbd>
                      <kbd>K</kbd>
                    </span>
                  </button>
                </div>
              </footer>
            </>
          )}

          {/* ==================== VIEW 2: SETTINGS ==================== */}
          {view === 'settings' && (
            <>
              <header className="tray-header tray-sub-header">
                <button
                  type="button"
                  className="tray-back-btn"
                  onClick={() => setView('main')}
                >
                  <ArrowLeft size={16} strokeWidth={1.85} />
                  <span>Settings</span>
                </button>
                <button
                  type="button"
                  className="tray-esc-btn"
                  onClick={() => setView('main')}
                >
                  <kbd>Esc</kbd>
                </button>
              </header>

              <main className="tray-body tray-settings-body">
                <div className="tray-group-card">
                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">Auto Clipboard</div>
                      <div className="tray-group-sub">
                        Sync copied text &amp; images
                      </div>
                    </div>
                    <MonochromeSwitch
                      checked={autoClipboard}
                      label="Auto Clipboard"
                      onToggle={() => setAutoClipboard((v) => !v)}
                    />
                  </div>

                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">Auto-Open Folder</div>
                    </div>
                    <MonochromeSwitch
                      checked={autoOpenFolder}
                      label="Auto-Open Folder"
                      onToggle={() => setAutoOpenFolder((v) => !v)}
                    />
                  </div>

                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">Sort by Category</div>
                    </div>
                    <MonochromeSwitch
                      checked={sortByCategory}
                      label="Sort by Category"
                      onToggle={() => setSortByCategory((v) => !v)}
                    />
                  </div>

                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">BLE Proximity</div>
                    </div>
                    <MonochromeSwitch
                      checked={bleProximity}
                      label="BLE Proximity"
                      onToggle={() => setBleProximity((v) => !v)}
                    />
                  </div>

                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">Start on Login</div>
                    </div>
                    <MonochromeSwitch
                      checked={startOnLogin}
                      label="Start on Login"
                      onToggle={() => setStartOnLogin((v) => !v)}
                    />
                  </div>

                  <div className="tray-group-row">
                    <div className="tray-group-copy">
                      <div className="tray-group-label">Appearance</div>
                    </div>
                    <div
                      className="tray-segmented"
                      role="radiogroup"
                      aria-label="Appearance"
                    >
                      {(['auto', 'dark', 'light'] as const).map((opt) => (
                        <button
                          key={opt}
                          type="button"
                          role="radio"
                          aria-checked={appearance === opt}
                          className={`tray-seg-btn ${
                            appearance === opt ? 'is-active' : ''
                          }`}
                          onClick={() => setAppearance(opt)}
                        >
                          {opt === 'auto'
                            ? 'Auto'
                            : opt === 'dark'
                              ? 'Dark'
                              : 'Light'}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>

                <div className="tray-section-title tray-settings-sec-title">
                  THIS DEVICE
                </div>
                <div className="tray-group-card">
                  <div className="tray-group-row">
                    <span className="tray-group-label">Device</span>
                    <span className="tray-group-val">Studio Desktop</span>
                  </div>

                  <div className="tray-group-row">
                    <span className="tray-group-label">Tailscale</span>
                    <div className="tray-ip-wrap">
                      <span className="tray-mono tray-ip-val">100.64.0.12</span>
                      <button
                        type="button"
                        className={`tray-icon-btn tray-icon-xs ${
                          copiedIp ? 'is-copied' : ''
                        }`}
                        title="Copy Tailscale IP"
                        onClick={handleCopyTailscale}
                      >
                        {copiedIp ? <Check size={13} /> : <Copy size={13} />}
                      </button>
                    </div>
                  </div>

                  <button
                    type="button"
                    className="tray-group-row is-clickable"
                    onClick={() =>
                      flashNotice('Open Pairing & QR tab to connect manually')
                    }
                  >
                    <span className="tray-group-label">Connect Manually</span>
                    <span className="tray-group-link">
                      <span>QR / IP</span>
                      <ChevronRight size={14} />
                    </span>
                  </button>
                </div>
              </main>

              {notice && <div className="tray-toast">{notice}</div>}

              <footer className="tray-footer">
                <div className="tray-footer-brand">
                  <VelaSailMark size={14} />
                  <span>Vela 2.1</span>
                </div>
                <button
                  type="button"
                  className="tray-footer-cmd"
                  onClick={() => setView('main')}
                >
                  <span>Back</span>
                  <kbd className="tray-kbd-sm">Esc</kbd>
                </button>
              </footer>
            </>
          )}

          {/* ==================== VIEW 3: RECENT ACTIVITY ==================== */}
          {view === 'activity' && (
            <>
              <header className="tray-header tray-sub-header">
                <button
                  type="button"
                  className="tray-back-btn"
                  onClick={() => setView('main')}
                >
                  <ArrowLeft size={16} strokeWidth={1.85} />
                  <span>Recent Activity</span>
                </button>
                <button
                  type="button"
                  className="tray-esc-btn"
                  onClick={() => setView('main')}
                >
                  <kbd>Esc</kbd>
                </button>
              </header>

              <main className="tray-body tray-settings-body">
                <div className="tray-group-card">
                  {DEMO_ACTIVITY.map((item) => {
                    const isCopied = copiedHistoryId === item.id
                    return (
                      <div key={item.id} className="tray-hist-row">
                        <div className="tray-hist-glyph">
                          {item.kind === 'clipboard' ? (
                            <Clipboard size={15} />
                          ) : (
                            <ImageIcon size={15} />
                          )}
                        </div>
                        <div className="tray-hist-copy">
                          <div className="tray-hist-title">{item.title}</div>
                          <div
                            className={`tray-hist-meta ${
                              isCopied ? 'is-copied' : ''
                            }`}
                          >
                            {isCopied
                              ? 'Copied · Ctrl+V'
                              : `${item.peerName} · ${item.meta}`}
                          </div>
                        </div>
                        <div className="tray-hist-actions">
                          {item.kind === 'image' && (
                            <button
                              type="button"
                              className="tray-pill-btn"
                              onClick={() =>
                                flashNotice(`Opened ${item.title}`)
                              }
                            >
                              Open
                            </button>
                          )}
                          <button
                            type="button"
                            className={`tray-icon-btn tray-icon-xs ${
                              isCopied ? 'is-copied' : ''
                            }`}
                            title="Copy"
                            onClick={() => {
                              copyTextSafe(item.title)
                              setCopiedHistoryId(item.id)
                              window.setTimeout(() => {
                                setCopiedHistoryId((prev) =>
                                  prev === item.id ? null : prev,
                                )
                              }, 1500)
                            }}
                          >
                            {isCopied ? <Check size={13} /> : <Copy size={13} />}
                          </button>
                        </div>
                      </div>
                    )
                  })}
                </div>
              </main>

              {notice && <div className="tray-toast">{notice}</div>}

              <footer className="tray-footer">
                <div className="tray-footer-brand">
                  <VelaSailMark size={14} />
                  <span>Vela 2.1</span>
                </div>
                <button
                  type="button"
                  className="tray-footer-cmd"
                  onClick={() => setView('main')}
                >
                  <span>Back</span>
                  <kbd className="tray-kbd-sm">Esc</kbd>
                </button>
              </footer>
            </>
          )}
        </div>
      </div>

      {/* Right: Calm Editorial Guide + Keyboard Shortcuts */}
      <div className="space-y-5 lg:col-span-6">
        <div>
          <h3 className="text-xl font-semibold tracking-[-0.03em] text-[#f5f7fa] sm:text-2xl">
            Fast from the keyboard. Quiet in the tray.
          </h3>
          <p className="mt-2.5 text-[14px] leading-relaxed text-[#8b95a5] sm:text-[14.5px]">
            Filter paired devices, add a nearby phone, open{' '}
            <span className="text-[#d6dde8]">Actions</span>, switch{' '}
            <span className="text-[#d6dde8]">Appearance</span> between Dark and
            Light in Settings, or turn on{' '}
            <span className="text-[#d6dde8]">Everyone (10m)</span> when a friend
            needs to send files.
          </p>
        </div>

        <div className="obsidian-card divide-y divide-white/[0.06] rounded-xl text-[12.5px] sm:text-[13px]">
          {[
            { label: 'Move between devices and actions', keys: ['↑', '↓'] },
            { label: 'Send files or pair selected device', keys: ['↵'] },
            { label: 'Share clipboard immediately', keys: ['Ctrl', '⇧', 'V'] },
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
