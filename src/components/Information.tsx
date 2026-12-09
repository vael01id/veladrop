import { motion } from 'motion/react'

const EASE_OUT_EXPO = [0.16, 1, 0.3, 1] as const

const METRICS = [
  { value: '~3 MB', label: 'Download size' },
  { value: '~6 MB', label: 'Idle memory' },
  { value: 'Local LAN', label: 'Direct Wi-Fi or Tailscale' },
  { value: 'End-to-end', label: 'Private device encryption' },
] as const

const LEDGER_ROWS = [
  {
    title: 'Zero cloud relay',
    description:
      'Files travel directly between your devices over Wi-Fi or Tailscale with no accounts, no file size caps, and no external servers.',
    tag: 'Direct transfer',
  },
  {
    title: 'Built to stay out of the way',
    description:
      'Sits quietly in the background using minimal memory, then appears only when you drag a file or receive a drop.',
    tag: 'Quiet tray',
  },
  {
    title: 'Whole folders & large videos',
    description:
      'Drop nested project folders intact or send multi-gigabyte videos that automatically resume if your Wi-Fi blinks.',
    tag: 'Auto-resume',
  },
  {
    title: 'Drop from any browser',
    description:
      'Open a temporary QR code to send or receive files with an iPhone, Mac, or any device on the same network without installing an app.',
    tag: 'Browser drop',
  },
  {
    title: 'One clipboard across screens',
    description:
      'Copy text, links, or screenshots on one device and open or paste them on another in a single click.',
    tag: 'Shared clip',
  },
  {
    title: 'Open source on every desk',
    description:
      'Native apps for Windows 10/11, Android 13+, and Linux, released openly under GPL-3.0.',
    tag: 'GPL-3.0',
  },
] as const

export function Information() {
  return (
    <section
      id="details"
      className="scroll-mt-28 border-t border-white/[0.08] px-4 py-16 sm:px-6 sm:py-20 lg:py-24"
    >
      <div className="mx-auto max-w-5xl">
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
            Native apps for desktop and mobile that move files straight across
            your local network without accounts or background bloat.
          </p>
        </motion.div>

        {/* Calm 4-column metric strip (crisp 2x2 hairlines on mobile/tablet, 4-col on desktop) */}
        <motion.dl
          initial={{ opacity: 0, y: 10 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.25 }}
          transition={{ duration: 0.45, delay: 0.05, ease: EASE_OUT_EXPO }}
          className="mt-10 grid grid-cols-2 border-y border-white/[0.08] sm:mt-12 lg:grid-cols-4"
        >
          {METRICS.map((metric, idx) => {
            const borderClass =
              idx === 0
                ? 'border-b border-r border-white/[0.08] pr-3.5 sm:pr-5 lg:border-b-0 lg:pl-0 lg:pr-6'
                : idx === 1
                  ? 'border-b border-white/[0.08] pl-3.5 sm:pl-5 lg:border-b-0 lg:border-r lg:border-white/[0.08] lg:px-6'
                  : idx === 2
                    ? 'border-r border-white/[0.08] pr-3.5 sm:pr-5 lg:px-6'
                    : 'pl-3.5 sm:pl-5 lg:pl-6 lg:pr-0'

            return (
              <div
                key={metric.label}
                className={`flex min-w-0 flex-col-reverse py-5 sm:py-6 ${borderClass}`}
              >
                <dt className="mt-1.5 text-[12.5px] leading-snug text-[#8b95a5] sm:text-[13px]">
                  {metric.label}
                </dt>
                <dd className="text-[20px] font-semibold leading-tight tracking-[-0.03em] text-[#f5f7fa] sm:text-[23px] lg:text-[24px]">
                  {metric.value}
                </dd>
              </div>
            )
          })}
        </motion.dl>

        {/* Asymmetric editorial ledger */}
        <div className="mt-12 border-t border-white/[0.08] divide-y divide-white/[0.08] border-b sm:mt-14">
          {LEDGER_ROWS.map((row, idx) => (
            <motion.div
              key={row.title}
              initial={{ opacity: 0, y: 8 }}
              whileInView={{ opacity: 1, y: 0 }}
              viewport={{ once: true, amount: 0.25 }}
              transition={{
                duration: 0.4,
                delay: idx * 0.03,
                ease: EASE_OUT_EXPO,
              }}
              className="grid grid-cols-[minmax(0,1fr)_auto] items-baseline gap-x-4 gap-y-2 py-5 sm:py-6 md:grid-cols-12 md:gap-x-6 md:gap-y-0 lg:gap-x-8 lg:py-7"
            >
              <h3 className="col-start-1 row-start-1 text-[15px] font-medium tracking-[-0.015em] text-[#f5f7fa] md:col-span-4">
                {row.title}
              </h3>
              <p className="col-span-2 row-start-2 text-[14px] leading-[1.6] text-[#8b95a5] sm:text-[14.5px] md:col-span-5 md:col-start-5 md:row-start-1 lg:col-span-6 lg:col-start-5">
                {row.description}
              </p>
              <span className="col-start-2 row-start-1 shrink-0 font-mono text-[11px] text-[#5a6475] sm:text-[11.5px] md:col-span-3 md:col-start-10 md:text-right lg:col-span-2 lg:col-start-11">
                {row.tag}
              </span>
            </motion.div>
          ))}
        </div>
      </div>
    </section>
  )
}
