import { useId } from 'react'

interface VelaLogoProps {
  className?: string
  monochrome?: boolean
}

const RIGHT_WING_PATH =
  'M 86.4 31.0 C 81.4 40.4, 75.6 50.0, 69.2 56.6 C 63.6 61.6, 56.8 61.2, 51.4 54.4 C 56.8 43.4, 65.4 31.4, 79.0 31.0 Z'

const LEFT_WING_PATH =
  'M 13.6 31.0 C 27.6 30.8, 36.2 35.0, 44.2 48.2 C 49.6 57.0, 55.2 65.0, 65.8 63.4 C 67.6 63.1, 69.2 62.4, 70.6 61.4 C 65.0 70.6, 58.6 78.6, 49.8 78.8 C 41.6 79.0, 36.8 73.4, 31.2 63.4 C 25.0 52.2, 19.2 41.2, 13.6 31.0 Z'

export function VelaLogo({
  className = 'h-5 w-5',
  monochrome = false,
}: VelaLogoProps) {
  const uid = useId().replace(/:/g, '')
  const pearlId = `${uid}-pearl`
  const champagneId = `${uid}-champagne`

  return (
    <svg
      viewBox="10 25 80 58"
      fill="none"
      aria-hidden="true"
      className={className}
    >
      {!monochrome && (
        <defs>
          <linearGradient
            id={pearlId}
            x1="18"
            y1="30"
            x2="58"
            y2="78"
            gradientUnits="userSpaceOnUse"
          >
            <stop offset="0%" stopColor="#FFFFFF" />
            <stop offset="72%" stopColor="#F7F9FC" />
            <stop offset="100%" stopColor="#E9EDF4" />
          </linearGradient>
          <linearGradient
            id={champagneId}
            x1="85"
            y1="31"
            x2="54"
            y2="60"
            gradientUnits="userSpaceOnUse"
          >
            <stop offset="0%" stopColor="#CFC9BF" />
            <stop offset="52%" stopColor="#A69F95" />
            <stop offset="100%" stopColor="#7C766E" />
          </linearGradient>
        </defs>
      )}

      {/* Right recessed wing */}
      <path
        d={RIGHT_WING_PATH}
        fill={monochrome ? 'currentColor' : `url(#${champagneId})`}
        fillOpacity={monochrome ? 0.58 : 1}
      />

      {/* Left foreground wing */}
      <path
        d={LEFT_WING_PATH}
        fill={monochrome ? 'currentColor' : `url(#${pearlId})`}
      />
    </svg>
  )
}
