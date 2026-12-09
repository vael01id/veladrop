import { useEffect, useState } from 'react'
import { Downloads } from './components/Downloads'
import { Footer } from './components/Footer'
import { Header } from './components/Header'
import { Information } from './components/Information'
import { Main } from './components/Main'
import {
  detectVisitorPlatform,
  FALLBACK_RELEASE,
  fetchLatestGitHubRelease,
  parseGitHubRelease,
  type ParsedRelease,
  type PlatformId,
} from './lib/githubRelease'

function App() {
  const [detectedPlatform] = useState<PlatformId>(() => detectVisitorPlatform())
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
    <div className="min-h-screen bg-[#0b0d12] text-[#f5f7fa] selection:bg-white/20 selection:text-white">
      <Header version={release.version} />
      <main>
        <Main release={release} detectedPlatform={detectedPlatform} />
        <Information />
        <Downloads
          release={release}
          initialPlatform={detectedPlatform}
          isLoading={isLoadingRelease}
        />
      </main>
      <Footer version={release.version} />
    </div>
  )
}

export default App
