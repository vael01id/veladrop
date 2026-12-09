import { Downloads } from './components/Downloads'
import { Header } from './components/Header'
import { Information } from './components/Information'
import { Main } from './components/Main'

function App() {
  return (
    <div className="min-h-screen bg-zinc-950 text-zinc-100">
      <Header />
      <main>
        <Main />
        <Information />
        <Downloads />
      </main>
    </div>
  )
}

export default App
