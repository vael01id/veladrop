import type { LucideIcon } from 'lucide-react'
import { Layers, ShieldCheck, Zap } from 'lucide-react'
import { motion } from 'motion/react'

interface InfoItem {
  icon: LucideIcon
  title: string
  description: string
}

const INFO_ITEMS: InfoItem[] = [
  {
    icon: Zap,
    title: 'Cepat & Ringan',
    description:
      'Dirancang untuk transfer file secara instan dengan latensi rendah dan penggunaan resource minimal.',
  },
  {
    icon: ShieldCheck,
    title: 'Aman & Privat',
    description:
      'Koneksi terenkripsi end-to-end menjaga data Anda tetap aman selama proses pengiriman.',
  },
  {
    icon: Layers,
    title: 'Lintas Platform',
    description:
      'Berjalan mulus di berbagai sistem operasi desktop maupun mobile tanpa perlu setup tambahan.',
  },
]

export function Information() {
  return (
    <section
      id="information"
      className="border-t border-white/[0.06] px-6 py-24"
    >
      <div className="mx-auto max-w-5xl">
        <motion.div
          initial={{ opacity: 0, y: 14 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.3 }}
          transition={{ duration: 0.5, ease: [0.16, 1, 0.3, 1] }}
          className="mx-auto max-w-2xl text-center"
        >
          <h2 className="text-2xl font-semibold tracking-[-0.025em] text-white sm:text-3xl">
            Information
          </h2>
          <p className="mt-2.5 text-sm text-[#9c9c9d] sm:text-base">
            Ringkasan keunggulan dan cara kerja VelaDrop.
          </p>
        </motion.div>

        <div className="mt-12 grid grid-cols-1 gap-6 md:grid-cols-3">
          {INFO_ITEMS.map((item, index) => {
            const Icon = item.icon
            return (
              <motion.div
                key={item.title}
                initial={{ opacity: 0, y: 16 }}
                whileInView={{ opacity: 1, y: 0 }}
                viewport={{ once: true, amount: 0.2 }}
                transition={{
                  duration: 0.45,
                  delay: index * 0.08,
                  ease: [0.16, 1, 0.3, 1],
                }}
                className="rounded-2xl border border-white/[0.08] bg-white/[0.025] p-6 shadow-[inset_0_1px_0_rgba(255,255,255,0.05)] transition-colors hover:border-white/[0.14] hover:bg-white/[0.04]"
              >
                <div className="mb-4 flex h-10 w-10 items-center justify-center rounded-lg border border-[#FF6363]/20 bg-[#FF6363]/10 text-[#FF6363]">
                  <Icon className="h-5 w-5" />
                </div>
                <h3 className="text-base font-semibold text-white">
                  {item.title}
                </h3>
                <p className="mt-2 text-sm leading-relaxed text-[#9c9c9d]">
                  {item.description}
                </p>
              </motion.div>
            )
          })}
        </div>
      </div>
    </section>
  )
}
