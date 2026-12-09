import { useState } from 'react'
import { Card } from './components/Card'
import { CounterButton } from './components/CounterButton'
import { WelcomeHeader } from './components/WelcomeHeader'

function App() {
  const [count, setCount] = useState(0)

  return (
    <div className="min-h-screen bg-slate-950 text-slate-100 flex items-center justify-center p-6">
      <Card>
        <WelcomeHeader
          title="Veladrop Web"
          description="React + Vite + Tailwind CSS + Motion + Lucide Icons ready."
        />
        <CounterButton
          count={count}
          onIncrement={() => setCount((c) => c + 1)}
        />
      </Card>
    </div>
  )
}

export default App
