import type { ReactNode } from 'react'
import { motion } from 'motion/react'

interface CardProps {
  children: ReactNode
}

export function Card({ children }: CardProps) {
  return (
    <motion.main
      initial={{ opacity: 0, y: 16 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.4, ease: 'easeOut' }}
      className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900/70 p-8 text-center shadow-xl"
    >
      {children}
    </motion.main>
  )
}
