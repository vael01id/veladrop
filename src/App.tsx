import { useEffect, useState } from 'react'
import { Downloads } from './components/Downloads'
import { Header } from './components/Header'
import { Information } from './components/Information'
import { Main } from './components/Main'
import {
  FALLBACK_RELEASE,
  fetchLatestGitHubRelease,
  parseGitHubRelease,
  type ParsedRelease,
} from './lib/githubRelease'

function App() {
  const [release, setRelease] = useState<ParsedRelease>(() =>
    parseGitHubRelease(FALLBACK_RELEASE, true),
  )
  const [isLoadingRelease, setIsLoadingRelease] = useState(true)

  useEffect(() => {
    const controller = new AbortController()

    fetchLatestGitHubRelease(controller.signal)
      .then((liveRelease) => {
        setRelease(liveRelease)
      })
      .catch(() => {
        // Keep fallback release if offline or GitHub API rate-limited
      })
      .finally(() => {
        if (!controller.signal.aborted) {
          setIsLoadingRelease(false)
        }
      })

    return () => controller.abort()
  }, [])

  return (
    <div className="min-h-screen bg-[#06080f] text-[#e8edf5] selection:bg-blue-500/30 selection:text-white">
      <Header />
      <main>
        <Main version={release.version} />
        <Information />
        <Downloads release={release} isLoading={isLoadingRelease} />
      </main>
    </div>
  )
}

export default App
