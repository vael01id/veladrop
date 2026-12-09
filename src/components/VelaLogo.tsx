interface VelaLogoProps {
  className?: string
}

export function VelaLogo({ className = 'h-5 w-5' }: VelaLogoProps) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      aria-hidden="true"
      className={className}
    >
      {/* Main tall geometric sail */}
      <path d="M12.5 3L5.2 16.8H12.5V3Z" fill="currentColor" />
      {/* Secondary jib sail */}
      <path
        d="M14.2 7.2L19.2 16.8H14.2V7.2Z"
        fill="currentColor"
        fillOpacity="0.68"
      />
      {/* Clean sleek hull */}
      <path
        d="M3.5 18.6H20.5L18.4 21H5.6L3.5 18.6Z"
        fill="currentColor"
        fillOpacity="0.92"
      />
    </svg>
  )
}
