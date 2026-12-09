export type PlatformId = 'windows' | 'linux' | 'mobile'

export interface GitHubAsset {
  name: string
  size: number
  browser_download_url: string
  download_count?: number
}

export interface GitHubReleaseResponse {
  tag_name: string
  name: string
  html_url: string
  published_at: string
  assets: GitHubAsset[]
}

export interface DownloadOption {
  id: string
  title: string
  format: string
  arch: string
  description: string
  size: string
  fileName: string
  downloadUrl: string
  recommended?: boolean
  downloadCount?: number
}

export interface ParsedRelease {
  version: string
  releaseName: string
  releaseUrl: string
  publishedAt: string
  checksumUrl: string | null
  isFallback: boolean
  platforms: Record<PlatformId, DownloadOption[]>
}

export const GITHUB_REPO = 'vael01id/veladrop'
export const GITHUB_REPO_URL = `https://github.com/${GITHUB_REPO}`
const LATEST_RELEASE_API = `https://api.github.com/repos/${GITHUB_REPO}/releases/latest`
const CACHE_KEY = 'veladrop:latest-release:v2'
const CACHE_TTL_MS = 15 * 60 * 1000

interface CachedRelease {
  timestamp: number
  data: GitHubReleaseResponse
}

export function detectVisitorPlatform(): PlatformId {
  if (typeof navigator === 'undefined') return 'windows'
  const ua = navigator.userAgent.toLowerCase()
  if (ua.includes('android')) return 'mobile'
  if (ua.includes('linux') && !ua.includes('android')) return 'linux'
  return 'windows'
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '—'
  const mb = bytes / (1024 * 1024)
  if (mb >= 1) return `${mb.toFixed(1)} MB`
  const kb = bytes / 1024
  return `${Math.round(kb)} KB`
}

function detectArch(name: string): string {
  const lower = name.toLowerCase()
  if (lower.includes('aarch64') || lower.includes('arm64')) return 'ARM64'
  if (lower.includes('x86_64') || lower.includes('amd64') || lower.includes('x64')) {
    return 'x64'
  }
  if (lower.endsWith('.apk')) return 'Universal'
  return 'x64'
}

function classifyAsset(
  asset: GitHubAsset,
): { platform: PlatformId; option: DownloadOption } | null {
  const lower = asset.name.toLowerCase()
  const arch = detectArch(asset.name)
  const size = formatBytes(asset.size)

  if (lower === 'sha256sums.txt' || lower.endsWith('.txt') || lower.endsWith('.sig')) {
    return null
  }

  if (lower.endsWith('.exe')) {
    const isPortable = lower.includes('portable')
    return {
      platform: 'windows',
      option: {
        id: asset.name,
        title: isPortable ? 'Windows Portable' : 'Windows Installer',
        format: '.exe',
        arch,
        recommended: !isPortable,
        description: isPortable
          ? 'Single standalone binary. Run anywhere without installing.'
          : 'Recommended NSIS installer for Windows 10 & 11 with auto-start.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.msi') || (lower.endsWith('.zip') && lower.includes('win'))) {
    return {
      platform: 'windows',
      option: {
        id: asset.name,
        title: lower.endsWith('.msi') ? 'MSI Installer' : 'Windows Archive',
        format: lower.endsWith('.msi') ? '.msi' : '.zip',
        arch,
        description: 'Windows package directly from GitHub Releases.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.apk')) {
    return {
      platform: 'mobile',
      option: {
        id: asset.name,
        title: 'Android APK',
        format: '.apk',
        arch,
        recommended: true,
        description:
          'Signed release APK (v2 signature) for Android 13+ with Quick Beam Mini-Gallery, NFC HCE, and BLE.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.appimage')) {
    return {
      platform: 'linux',
      option: {
        id: asset.name,
        title: `AppImage (${arch})`,
        format: '.AppImage',
        arch,
        recommended: arch === 'x64',
        description:
          'Universal self-contained Linux binary for Wayland & X11 distros.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.deb')) {
    return {
      platform: 'linux',
      option: {
        id: asset.name,
        title: `Debian / Ubuntu (${arch})`,
        format: '.deb',
        arch,
        description: 'Native package for Ubuntu, Debian, Pop!_OS, and Mint.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.rpm')) {
    return {
      platform: 'linux',
      option: {
        id: asset.name,
        title: `Fedora / RHEL (${arch})`,
        format: '.rpm',
        arch,
        description: 'Native RPM package for Fedora, Nobara, and openSUSE.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.pkg.tar.zst')) {
    return {
      platform: 'linux',
      option: {
        id: asset.name,
        title: `Arch Linux (${arch})`,
        format: '.pkg.tar.zst',
        arch,
        description: 'Native pacman package for Arch, CachyOS, and EndeavourOS.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  if (lower.endsWith('.tar.gz') && lower.includes('linux')) {
    return {
      platform: 'linux',
      option: {
        id: asset.name,
        title: `Linux Tarball (${arch})`,
        format: '.tar.gz',
        arch,
        description: 'Portable archive for custom installs and scripts.',
        size,
        fileName: asset.name,
        downloadUrl: asset.browser_download_url,
        downloadCount: asset.download_count,
      },
    }
  }

  return null
}

function sortLinuxOptions(options: DownloadOption[]): DownloadOption[] {
  const rank = (opt: DownloadOption): number => {
    const archRank = opt.arch === 'x64' ? 0 : 1
    if (opt.format === '.AppImage') return archRank
    if (opt.format === '.deb') return 10 + archRank
    if (opt.format === '.rpm') return 20 + archRank
    if (opt.format === '.pkg.tar.zst') return 30 + archRank
    return 40 + archRank
  }
  return [...options].sort((a, b) => rank(a) - rank(b))
}

export function parseGitHubRelease(
  release: GitHubReleaseResponse,
  isFallback = false,
): ParsedRelease {
  const platforms: Record<PlatformId, DownloadOption[]> = {
    windows: [],
    linux: [],
    mobile: [],
  }

  let checksumUrl: string | null = null

  for (const asset of release.assets) {
    if (asset.name.toLowerCase() === 'sha256sums.txt') {
      checksumUrl = asset.browser_download_url
      continue
    }
    const classified = classifyAsset(asset)
    if (classified) {
      platforms[classified.platform].push(classified.option)
    }
  }

  platforms.windows.sort((a, b) => {
    if (a.recommended && !b.recommended) return -1
    if (!a.recommended && b.recommended) return 1
    return 0
  })
  platforms.linux = sortLinuxOptions(platforms.linux)

  return {
    version: release.tag_name,
    releaseName: release.name || release.tag_name,
    releaseUrl: release.html_url,
    publishedAt: release.published_at,
    checksumUrl,
    isFallback,
    platforms,
  }
}

export const FALLBACK_RELEASE: GitHubReleaseResponse = {
  tag_name: 'v2.1.1',
  name: 'Vela v2.1.1',
  html_url: `${GITHUB_REPO_URL}/releases/latest`,
  published_at: '2026-12-09T07:00:00Z',
  assets: [
    {
      name: 'SHA256SUMS.txt',
      size: 1252,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/SHA256SUMS.txt`,
    },
    {
      name: 'Vela-Setup-2.1.1.exe',
      size: 2715648,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/Vela-Setup-2.1.1.exe`,
    },
    {
      name: 'Vela-Portable-2.1.1.exe',
      size: 7770112,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/Vela-Portable-2.1.1.exe`,
    },
    {
      name: 'Vela-2.1.1-linux-x86_64.AppImage',
      size: 3684856,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/Vela-2.1.1-linux-x86_64.AppImage`,
    },
    {
      name: 'Vela-2.1.1-linux-aarch64.AppImage',
      size: 3635720,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/Vela-2.1.1-linux-aarch64.AppImage`,
    },
    {
      name: 'veladrop_2.1.1_amd64.deb',
      size: 2531368,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop_2.1.1_amd64.deb`,
    },
    {
      name: 'veladrop_2.1.1_arm64.deb',
      size: 2512772,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop_2.1.1_arm64.deb`,
    },
    {
      name: 'veladrop-2.1.1-1.x86_64.rpm',
      size: 2965378,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-2.1.1-1.x86_64.rpm`,
    },
    {
      name: 'veladrop-2.1.1-1.aarch64.rpm',
      size: 2929335,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-2.1.1-1.aarch64.rpm`,
    },
    {
      name: 'veladrop-bin-2.1.1-1-x86_64.pkg.tar.zst',
      size: 3018117,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-bin-2.1.1-1-x86_64.pkg.tar.zst`,
    },
    {
      name: 'veladrop-bin-2.1.1-1-aarch64.pkg.tar.zst',
      size: 3094148,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-bin-2.1.1-1-aarch64.pkg.tar.zst`,
    },
    {
      name: 'veladrop-2.1.1-linux-x86_64.tar.gz',
      size: 2969299,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-2.1.1-linux-x86_64.tar.gz`,
    },
    {
      name: 'veladrop-2.1.1-linux-aarch64.tar.gz',
      size: 2924461,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/veladrop-2.1.1-linux-aarch64.tar.gz`,
    },
    {
      name: 'Vela-2.1.1-android.apk',
      size: 3399293,
      browser_download_url: `${GITHUB_REPO_URL}/releases/latest/download/Vela-2.1.1-android.apk`,
    },
  ],
}

export async function fetchLatestGitHubRelease(
  signal?: AbortSignal,
): Promise<ParsedRelease> {
  try {
    const raw = window.sessionStorage.getItem(CACHE_KEY)
    if (raw) {
      const cached = JSON.parse(raw) as CachedRelease
      if (Date.now() - cached.timestamp < CACHE_TTL_MS && cached.data?.assets) {
        return parseGitHubRelease(cached.data, false)
      }
    }
  } catch {
    // Ignore sessionStorage errors
  }

  const response = await fetch(LATEST_RELEASE_API, {
    signal,
    headers: {
      Accept: 'application/vnd.github+json',
    },
  })

  if (!response.ok) {
    throw new Error(`GitHub API ${response.status}`)
  }

  const data = (await response.json()) as GitHubReleaseResponse

  try {
    const payload: CachedRelease = { timestamp: Date.now(), data }
    window.sessionStorage.setItem(CACHE_KEY, JSON.stringify(payload))
  } catch {
    // Ignore sessionStorage quota/privacy errors
  }

  return parseGitHubRelease(data, false)
}
