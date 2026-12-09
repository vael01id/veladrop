import { Sparkles } from 'lucide-react'

interface WelcomeHeaderProps {
  title: string
  description: string
}

export function WelcomeHeader({ title, description }: WelcomeHeaderProps) {
  return (
    <>
      <div className="mx-auto mb-4 flex h-12 w-12 items-center justify-center rounded-xl bg-indigo-500/15 text-indigo-400">
        <Sparkles className="h-6 w-6" />
      </div>
      <h1 className="text-2xl font-semibold tracking-tight">{title}</h1>
      <p className="mt-2 text-sm text-slate-400">{description}</p>
    </>
  )
}
