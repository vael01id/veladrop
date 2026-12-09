import { Plus } from 'lucide-react'
import { motion } from 'motion/react'

interface CounterButtonProps {
  count: number
  onIncrement: () => void
}

export function CounterButton({ count, onIncrement }: CounterButtonProps) {
  return (
    <motion.button
      type="button"
      whileHover={{ scale: 1.03 }}
      whileTap={{ scale: 0.97 }}
      onClick={onIncrement}
      className="mt-6 inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white shadow-sm hover:bg-indigo-400 focus:outline-none focus:ring-2 focus:ring-indigo-400 focus:ring-offset-2 focus:ring-offset-slate-900 cursor-pointer"
    >
      <Plus className="h-4 w-4" />
      Count is {count}
    </motion.button>
  )
}
