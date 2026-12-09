import { Downloads } from './components/Downloads'
import { Header } from './components/Header'
import { Information } from './components/Information'
import { Main } from './components/Main'

function App() {
  return (
    <div className="min-h-screen bg-[#06080f] text-[#e8edf5] selection:bg-blue-500/30 selection:text-white">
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
