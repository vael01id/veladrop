import { useId } from 'react'

export type ArtSceneId =
  | 'alpine'
  | 'tokyo'
  | 'brutalist'
  | 'coast'
  | 'botanical'
  | 'nebula'
  | 'trayshot'
  | 'specshot'
  | 'desk'

interface SceneArtworkProps {
  scene: ArtSceneId
  className?: string
}

export function SceneArtwork({ scene, className = 'h-full w-full' }: SceneArtworkProps) {
  const rawId = useId()
  const uid = rawId.replace(/:/g, '')

  switch (scene) {
    case 'alpine':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <linearGradient id={`${uid}-sky`} x1="0" y1="0" x2="0.2" y2="1">
              <stop offset="0%" stopColor="#0e172a" />
              <stop offset="48%" stopColor="#203254" />
              <stop offset="80%" stopColor="#526b92" />
              <stop offset="100%" stopColor="#8ba5c4" />
            </linearGradient>
            <radialGradient id={`${uid}-moon`} cx="0.72" cy="0.24" r="0.34">
              <stop offset="0%" stopColor="#eef6ff" stopOpacity="0.9" />
              <stop offset="35%" stopColor="#a7c4e8" stopOpacity="0.35" />
              <stop offset="100%" stopColor="#203254" stopOpacity="0" />
            </radialGradient>
            <linearGradient id={`${uid}-lake`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#273854" />
              <stop offset="100%" stopColor="#0d1320" />
            </linearGradient>
            <linearGradient id={`${uid}-mist`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#cbdcf0" stopOpacity="0" />
              <stop offset="55%" stopColor="#cbdcf0" stopOpacity="0.24" />
              <stop offset="100%" stopColor="#1b2840" stopOpacity="0" />
            </linearGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-sky)`} />
          <rect width="160" height="110" fill={`url(#${uid}-moon)`} />
          <circle cx="115" cy="36" r="6" fill="#f3f8ff" opacity="0.92" />
          <circle cx="30" cy="24" r="1" fill="#e2eeff" opacity="0.75" />
          <circle cx="58" cy="18" r="0.9" fill="#e2eeff" opacity="0.55" />
          <circle cx="88" cy="30" r="1.1" fill="#e2eeff" opacity="0.65" />
          {/* Distant ridge */}
          <path d="M0 98 L28 72 L52 84 L82 60 L114 78 L142 66 L160 80 L160 116 L0 116 Z" fill="#2c3e5e" opacity="0.72" />
          {/* Main alpine peaks */}
          <path d="M-4 118 L34 68 L58 84 L96 42 L134 86 L164 68 L164 118 Z" fill="#172236" />
          {/* Moonlight snow faces */}
          <path d="M96 42 L114 72 L102 68 L99 81 L88 64 Z" fill="#d8e7f8" opacity="0.78" />
          <path d="M34 68 L45 83 L36 81 L29 76 Z" fill="#c6dbf2" opacity="0.55" />
          <path d="M134 86 L164 68 L158 82 L145 88 Z" fill="#bfd4ec" opacity="0.4" />
          {/* Valley mist */}
          <rect x="0" y="92" width="160" height="28" fill={`url(#${uid}-mist)`} />
          {/* Alpine lake */}
          <rect x="0" y="114" width="160" height="46" fill={`url(#${uid}-lake)`} />
          <path d="M84 121 H126 M90 128 H120 M96 136 H116 M100 144 H112" stroke="#d5e6fa" strokeWidth="1.4" strokeLinecap="round" opacity="0.36" />
          <path d="M12 126 H44 M20 135 H50" stroke="#9db8d8" strokeWidth="1" strokeLinecap="round" opacity="0.22" />
        </svg>
      )

    case 'tokyo':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <linearGradient id={`${uid}-bg`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#090c16" />
              <stop offset="56%" stopColor="#161b2d" />
              <stop offset="100%" stopColor="#0c0f18" />
            </linearGradient>
            <radialGradient id={`${uid}-coral`} cx="0.5" cy="0.5" r="0.5">
              <stop offset="0%" stopColor="#fb7185" stopOpacity="0.9" />
              <stop offset="45%" stopColor="#f43f5e" stopOpacity="0.32" />
              <stop offset="100%" stopColor="#f43f5e" stopOpacity="0" />
            </radialGradient>
            <radialGradient id={`${uid}-cyan`} cx="0.5" cy="0.5" r="0.5">
              <stop offset="0%" stopColor="#67e8f9" stopOpacity="0.9" />
              <stop offset="45%" stopColor="#06b6d4" stopOpacity="0.3" />
              <stop offset="100%" stopColor="#06b6d4" stopOpacity="0" />
            </radialGradient>
            <radialGradient id={`${uid}-amber`} cx="0.5" cy="0.5" r="0.5">
              <stop offset="0%" stopColor="#fde68a" stopOpacity="0.88" />
              <stop offset="50%" stopColor="#f59e0b" stopOpacity="0.28" />
              <stop offset="100%" stopColor="#f59e0b" stopOpacity="0" />
            </radialGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-bg)`} />
          {/* Street canyon silhouettes */}
          <rect x="0" y="0" width="44" height="106" fill="#0d111d" />
          <rect x="114" y="0" width="46" height="106" fill="#0d111d" />
          <rect x="44" y="24" width="20" height="82" fill="#121728" />
          <rect x="96" y="18" width="18" height="88" fill="#121728" />
          {/* Neon signage blocks */}
          <rect x="26" y="26" width="12" height="34" rx="2" fill="#fb7185" opacity="0.88" />
          <rect x="120" y="20" width="11" height="40" rx="2" fill="#38bdf8" opacity="0.85" />
          <rect x="48" y="48" width="9" height="22" rx="1.5" fill="#fbbf24" opacity="0.8" />
          {/* Soft ambient halos */}
          <circle cx="34" cy="44" r="36" fill={`url(#${uid}-coral)`} />
          <circle cx="124" cy="42" r="38" fill={`url(#${uid}-cyan)`} />
          <circle cx="56" cy="64" r="24" fill={`url(#${uid}-amber)`} />
          {/* Wet street surface */}
          <rect x="0" y="102" width="160" height="58" fill="#0b0e17" />
          {/* Shimmering asphalt reflections */}
          <rect x="25" y="106" width="14" height="44" rx="7" fill={`url(#${uid}-coral)`} opacity="0.72" />
          <rect x="116" y="106" width="16" height="46" rx="8" fill={`url(#${uid}-cyan)`} opacity="0.72" />
          <rect x="52" y="108" width="12" height="32" rx="6" fill={`url(#${uid}-amber)`} opacity="0.6" />
          {/* Crisp specular ripples */}
          <g strokeLinecap="round" opacity="0.55">
            <line x1="22" y1="118" x2="46" y2="118" stroke="#fda4af" strokeWidth="1.5" />
            <line x1="18" y1="130" x2="42" y2="130" stroke="#fb7185" strokeWidth="1.2" />
            <line x1="112" y1="116" x2="140" y2="116" stroke="#a5f3fc" strokeWidth="1.5" />
            <line x1="116" y1="128" x2="138" y2="128" stroke="#38bdf8" strokeWidth="1.2" />
            <line x1="56" y1="122" x2="80" y2="122" stroke="#fde68a" strokeWidth="1.1" />
          </g>
          {/* Fine rain streaks */}
          <g stroke="#cbd5e1" strokeWidth="0.7" opacity="0.22">
            <line x1="22" y1="8" x2="16" y2="28" />
            <line x1="68" y1="14" x2="62" y2="34" />
            <line x1="94" y1="6" x2="88" y2="26" />
            <line x1="144" y1="18" x2="138" y2="38" />
            <line x1="80" y1="54" x2="74" y2="74" />
            <line x1="106" y1="68" x2="100" y2="88" />
          </g>
        </svg>
      )

    case 'brutalist':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <linearGradient id={`${uid}-wall`} x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stopColor="#353d4b" />
              <stop offset="55%" stopColor="#1e242f" />
              <stop offset="100%" stopColor="#12161e" />
            </linearGradient>
            <linearGradient id={`${uid}-beam`} x1="0.15" y1="0" x2="0.85" y2="1">
              <stop offset="0%" stopColor="#f4f1ea" stopOpacity="0.92" />
              <stop offset="48%" stopColor="#d7d2c8" stopOpacity="0.6" />
              <stop offset="100%" stopColor="#94a3b8" stopOpacity="0.06" />
            </linearGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-wall)`} />
          {/* Concrete panel seams */}
          <path d="M0 54 H160 M0 108 H160 M54 0 V160 M108 0 V160" stroke="#ffffff" strokeOpacity="0.05" strokeWidth="1" />
          {/* Diagonal sunlight shaft */}
          <polygon points="34,0 116,0 160,118 160,160 88,160" fill={`url(#${uid}-beam)`} />
          {/* Architectural shadow overhang */}
          <polygon points="0,0 56,0 30,86 0,98" fill="#10131a" opacity="0.85" />
          {/* Brutalist concrete steps */}
          <path d="M0 118 H56 V130 H82 V142 H112 V160 H0 Z" fill="#191e28" />
          <path d="M56 118 H84 L74 130 H56 Z" fill="#d9d5cc" opacity="0.45" />
          <path d="M82 130 H114 L104 142 H82 Z" fill="#d9d5cc" opacity="0.34" />
          <path d="M112 142 H144 L134 154 H112 Z" fill="#d9d5cc" opacity="0.24" />
        </svg>
      )

    case 'coast':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <linearGradient id={`${uid}-sky`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#1b2436" />
              <stop offset="38%" stopColor="#4c3d4a" />
              <stop offset="68%" stopColor="#b86b52" />
              <stop offset="92%" stopColor="#f2b880" />
              <stop offset="100%" stopColor="#fbd9a8" />
            </linearGradient>
            <radialGradient id={`${uid}-sun`} cx="0.62" cy="0.58" r="0.32">
              <stop offset="0%" stopColor="#fff3d6" stopOpacity="0.96" />
              <stop offset="35%" stopColor="#fbbf77" stopOpacity="0.55" />
              <stop offset="100%" stopColor="#b86b52" stopOpacity="0" />
            </radialGradient>
            <linearGradient id={`${uid}-sea`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#35394a" />
              <stop offset="45%" stopColor="#1c2231" />
              <stop offset="100%" stopColor="#0f141e" />
            </linearGradient>
          </defs>
          <rect width="160" height="102" fill={`url(#${uid}-sky)`} />
          <rect width="160" height="102" fill={`url(#${uid}-sun)`} />
          {/* Warm horizon sun */}
          <circle cx="99" cy="92" r="14" fill="#fff1d0" opacity="0.94" />
          {/* Ocean */}
          <rect x="0" y="96" width="160" height="64" fill={`url(#${uid}-sea)`} />
          {/* Shimmering golden water path */}
          <g strokeLinecap="round">
            <line x1="78" y1="102" x2="122" y2="102" stroke="#fde4b4" strokeWidth="2.4" opacity="0.8" />
            <line x1="84" y1="109" x2="118" y2="109" stroke="#f7be7d" strokeWidth="2" opacity="0.62" />
            <line x1="76" y1="117" x2="114" y2="117" stroke="#f0a868" strokeWidth="1.8" opacity="0.46" />
            <line x1="86" y1="126" x2="112" y2="126" stroke="#d98c5f" strokeWidth="1.4" opacity="0.34" />
            <line x1="90" y1="136" x2="108" y2="136" stroke="#c87c54" strokeWidth="1.2" opacity="0.25" />
          </g>
          {/* Coastal headland silhouette */}
          <path d="M0 78 C22 76, 40 86, 62 96 L0 96 Z" fill="#141822" />
          <path d="M0 96 C18 104, 34 114, 52 128 L0 144 Z" fill="#0d111a" opacity="0.9" />
        </svg>
      )

    case 'botanical':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <radialGradient id={`${uid}-studio`} cx="0.25" cy="0.2" r="0.85">
              <stop offset="0%" stopColor="#1c2c27" />
              <stop offset="55%" stopColor="#0f1716" />
              <stop offset="100%" stopColor="#090d0e" />
            </radialGradient>
            <linearGradient id={`${uid}-leaf1`} x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stopColor="#94b89c" />
              <stop offset="35%" stopColor="#3e6b52" />
              <stop offset="100%" stopColor="#142b21" />
            </linearGradient>
            <linearGradient id={`${uid}-leaf2`} x1="1" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#6f997b" />
              <stop offset="55%" stopColor="#264a38" />
              <stop offset="100%" stopColor="#0f2019" />
            </linearGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-studio)`} />
          {/* Background leaf */}
          <path d="M160 22 C110 28, 76 62, 62 124 C98 116, 138 88, 160 56 Z" fill={`url(#${uid}-leaf2)`} opacity="0.62" />
          {/* Foreground hero leaf */}
          <path d="M18 160 C22 96, 54 44, 118 22 C114 82, 84 130, 32 160 Z" fill={`url(#${uid}-leaf1)`} />
          {/* Delicate leaf spine and veins */}
          <path d="M26 154 C52 108, 80 68, 114 26" stroke="#a7f3d0" strokeWidth="1.6" strokeLinecap="round" fill="none" opacity="0.65" />
          <g stroke="#a7f3d0" strokeWidth="0.9" fill="none" opacity="0.35">
            <path d="M52 114 C46 98, 44 86, 48 74" />
            <path d="M68 90 C62 76, 62 66, 68 54" />
            <path d="M84 68 C80 56, 80 48, 86 40" />
            <path d="M56 110 C72 104, 82 96, 92 86" />
            <path d="M72 86 C86 80, 96 72, 104 60" />
          </g>
          {/* Specular water droplets */}
          <circle cx="64" cy="76" r="2.4" fill="#d1fae5" opacity="0.82" />
          <circle cx="88" cy="54" r="1.6" fill="#ecfdf5" opacity="0.72" />
          <circle cx="46" cy="118" r="2" fill="#a7f3d0" opacity="0.68" />
        </svg>
      )

    case 'nebula':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <linearGradient id={`${uid}-cosmos`} x1="0" y1="0" x2="0.8" y2="1">
              <stop offset="0%" stopColor="#090c17" />
              <stop offset="48%" stopColor="#141e36" />
              <stop offset="100%" stopColor="#0b101b" />
            </linearGradient>
            <radialGradient id={`${uid}-cloud1`} cx="0.38" cy="0.34" r="0.48">
              <stop offset="0%" stopColor="#93c5fd" stopOpacity="0.46" />
              <stop offset="50%" stopColor="#6366f1" stopOpacity="0.18" />
              <stop offset="100%" stopColor="#141e36" stopOpacity="0" />
            </radialGradient>
            <radialGradient id={`${uid}-cloud2`} cx="0.75" cy="0.54" r="0.42">
              <stop offset="0%" stopColor="#c4b5fd" stopOpacity="0.3" />
              <stop offset="55%" stopColor="#3b82f6" stopOpacity="0.12" />
              <stop offset="100%" stopColor="#0b101b" stopOpacity="0" />
            </radialGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-cosmos)`} />
          <rect width="160" height="160" fill={`url(#${uid}-cloud1)`} />
          <rect width="160" height="160" fill={`url(#${uid}-cloud2)`} />
          {/* Starfield */}
          <g fill="#f8fafc">
            <circle cx="24" cy="26" r="1.1" opacity="0.85" />
            <circle cx="48" cy="18" r="0.8" opacity="0.6" />
            <circle cx="72" cy="40" r="1.3" opacity="0.9" />
            <circle cx="104" cy="22" r="0.9" opacity="0.7" />
            <circle cx="136" cy="34" r="1.2" opacity="0.85" />
            <circle cx="122" cy="64" r="0.8" opacity="0.6" />
            <circle cx="38" cy="68" r="0.9" opacity="0.75" />
            <circle cx="88" cy="76" r="1" opacity="0.65" />
            <circle cx="144" cy="82" r="0.7" opacity="0.55" />
          </g>
          {/* Horizon glow */}
          <rect x="0" y="102" width="160" height="24" fill="#60a5fa" opacity="0.12" />
          {/* City skyline silhouette */}
          <path d="M0 160 V120 H14 V108 H26 V124 H38 V100 H50 V116 H64 V94 H76 V118 H90 V106 H104 V122 H118 V98 H132 V114 H146 V108 H160 V160 Z" fill="#090b12" />
          {/* Warm distant window flecks */}
          <g fill="#fde68a" opacity="0.65">
            <rect x="42" y="108" width="2" height="2" />
            <rect x="68" y="102" width="2" height="2" />
            <rect x="68" y="110" width="2" height="2" />
            <rect x="122" y="106" width="2" height="2" />
            <rect x="126" y="114" width="2" height="2" />
            <rect x="94" y="114" width="2" height="2" />
          </g>
        </svg>
      )

    case 'trayshot':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <rect width="160" height="160" fill="#0b0d12" />
          <rect x="18" y="18" width="124" height="124" rx="14" fill="#14171e" stroke="#ffffff" strokeOpacity="0.12" />
          <rect x="30" y="30" width="66" height="7" rx="3.5" fill="#2a3142" />
          <circle cx="126" cy="33.5" r="3.5" fill="#5a6475" />
          <line x1="18" y1="47" x2="142" y2="47" stroke="#ffffff" strokeOpacity="0.07" />
          {/* Active row */}
          <rect x="26" y="57" width="108" height="24" rx="7" fill="#1e2330" />
          <circle cx="38" cy="69" r="3.5" fill="#f5f7fa" />
          <rect x="48" y="64" width="46" height="5" rx="2.5" fill="#f5f7fa" />
          <rect x="48" y="72" width="24" height="3.5" rx="1.75" fill="#8b95a5" />
          <rect x="108" y="64" width="20" height="10" rx="4" fill="#2a3244" />
          {/* Secondary row */}
          <rect x="26" y="87" width="108" height="20" rx="6" fill="#181c26" />
          <circle cx="38" cy="97" r="3" fill="#5a6475" />
          <rect x="48" y="94.5" width="40" height="4.5" rx="2.25" fill="#6d778a" />
          {/* Footer with Pearl toggle */}
          <rect x="18" y="119" width="124" height="23" rx="0" fill="#101319" />
          <rect x="30" y="127" width="22" height="10" rx="5" fill="#f5f7fa" />
          <circle cx="47" cy="132" r="3.2" fill="#0b0d12" />
          <rect x="100" y="128" width="30" height="8" rx="3" fill="#212633" />
        </svg>
      )

    case 'specshot':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <rect width="160" height="160" fill="#0e1118" />
          {/* Sidebar */}
          <rect x="14" y="16" width="34" height="128" rx="9" fill="#14171e" stroke="#ffffff" strokeOpacity="0.08" />
          <rect x="22" y="28" width="18" height="4" rx="2" fill="#f5f7fa" opacity="0.8" />
          <rect x="22" y="40" width="14" height="3.5" rx="1.75" fill="#5a6475" />
          <rect x="22" y="50" width="18" height="3.5" rx="1.75" fill="#5a6475" />
          <rect x="22" y="60" width="12" height="3.5" rx="1.75" fill="#5a6475" />
          {/* Main canvas card */}
          <rect x="56" y="16" width="90" height="74" rx="10" fill="#1a1e28" stroke="#ffffff" strokeOpacity="0.09" />
          <rect x="66" y="28" width="44" height="6" rx="3" fill="#f5f7fa" />
          <rect x="66" y="40" width="66" height="4" rx="2" fill="#6d778a" />
          <rect x="66" y="50" width="52" height="4" rx="2" fill="#5a6475" />
          <rect x="66" y="66" width="28" height="12" rx="5" fill="#f5f7fa" />
          <rect x="98" y="66" width="28" height="12" rx="5" fill="#252c3b" />
          {/* Swatches row */}
          <rect x="56" y="98" width="26" height="46" rx="8" fill="#14171e" stroke="#ffffff" strokeOpacity="0.08" />
          <rect x="88" y="98" width="26" height="46" rx="8" fill="#1e2330" stroke="#ffffff" strokeOpacity="0.08" />
          <rect x="120" y="98" width="26" height="46" rx="8" fill="#f5f7fa" opacity="0.92" />
        </svg>
      )

    case 'desk':
      return (
        <svg viewBox="0 0 160 160" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
          <defs>
            <radialGradient id={`${uid}-lamp`} cx="0.68" cy="0.22" r="0.72">
              <stop offset="0%" stopColor="#fde68a" stopOpacity="0.52" />
              <stop offset="45%" stopColor="#d97706" stopOpacity="0.2" />
              <stop offset="100%" stopColor="#0c0f16" stopOpacity="0" />
            </radialGradient>
            <linearGradient id={`${uid}-wall`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#141822" />
              <stop offset="100%" stopColor="#0a0c12" />
            </linearGradient>
          </defs>
          <rect width="160" height="160" fill={`url(#${uid}-wall)`} />
          <rect width="160" height="160" fill={`url(#${uid}-lamp)`} />
          {/* Warm cone from desk lamp */}
          <polygon points="104,26 124,26 154,126 68,126" fill="#f59e0b" opacity="0.13" />
          <line x1="114" y1="0" x2="114" y2="22" stroke="#475569" strokeWidth="2" />
          <path d="M98 28 Q114 14 130 28 Z" fill="#1e2330" stroke="#ffffff" strokeOpacity="0.16" />
          {/* Monitor silhouette */}
          <rect x="20" y="64" width="76" height="48" rx="6" fill="#111621" stroke="#93c5fd" strokeOpacity="0.25" />
          <rect x="26" y="70" width="64" height="36" rx="3" fill="#1a2234" />
          <rect x="34" y="78" width="28" height="4" rx="2" fill="#93c5fd" opacity="0.65" />
          <rect x="34" y="86" width="44" height="3" rx="1.5" fill="#64748b" opacity="0.5" />
          <rect x="52" y="112" width="12" height="14" fill="#171b24" />
          {/* Desk surface */}
          <rect x="0" y="124" width="160" height="36" fill="#131720" />
          <line x1="0" y1="124" x2="160" y2="124" stroke="#f59e0b" strokeOpacity="0.24" strokeWidth="1" />
          {/* Minimal cup silhouette */}
          <rect x="114" y="109" width="14" height="15" rx="3" fill="#232836" />
        </svg>
      )
  }
}

export function CinemaReelThumb({ className = 'h-full w-full' }: { className?: string }) {
  const rawId = useId()
  const uid = rawId.replace(/:/g, '')

  return (
    <svg viewBox="0 0 160 104" preserveAspectRatio="xMidYMid slice" className={className} aria-hidden="true">
      <defs>
        <linearGradient id={`${uid}-sky`} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stopColor="#121a2d" />
          <stop offset="48%" stopColor="#2b3d5c" />
          <stop offset="82%" stopColor="#8d5f59" />
          <stop offset="100%" stopColor="#e5a976" />
        </linearGradient>
        <radialGradient id={`${uid}-flare`} cx="0.68" cy="0.52" r="0.36">
          <stop offset="0%" stopColor="#fff4dc" stopOpacity="0.95" />
          <stop offset="40%" stopColor="#f6b67d" stopOpacity="0.45" />
          <stop offset="100%" stopColor="#2b3d5c" stopOpacity="0" />
        </radialGradient>
      </defs>
      <rect width="160" height="104" fill={`url(#${uid}-sky)`} />
      <rect width="160" height="104" fill={`url(#${uid}-flare)`} />
      {/* Cinema horizon silhouette */}
      <path d="M0 72 L26 52 L54 64 L88 46 L120 62 L160 50 L160 104 L0 104 Z" fill="#121722" />
      <path d="M88 46 L102 60 L92 58 L84 62 Z" fill="#f3cfa6" opacity="0.42" />
      {/* Anamorphic light streak */}
      <line x1="20" y1="54" x2="148" y2="54" stroke="#e0f2fe" strokeWidth="1.2" opacity="0.34" />
      {/* Subtle dark letterbox bars for video reel feel */}
      <rect x="0" y="0" width="160" height="8" fill="#090b10" opacity="0.88" />
      <rect x="0" y="96" width="160" height="8" fill="#090b10" opacity="0.88" />
    </svg>
  )
}
