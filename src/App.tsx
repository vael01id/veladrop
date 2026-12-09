import { Downloads } from './components/Downloads'
import { Header } from './components/Header'
import { Information } from './components/Information'
import { Main } from './components/Main'

function App() {
  return (
    <div className="min-h-screen bg-[#07080a] text-[#e6e6e6] selection:bg-[#FF6363]/30 selection:text-white">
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
