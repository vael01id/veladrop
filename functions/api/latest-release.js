const UPSTREAM_URL = 'https://api.github.com/repos/vael01id/veladrop/releases/latest'
const CACHE_CONTROL = 'public, max-age=180, s-maxage=300, stale-while-revalidate=3600'

export async function onRequestGet(context) {
  const cache = caches.default
  const cacheKey = new Request(new URL('/api/latest-release', context.request.url).toString(), {
    method: 'GET',
  })

  const cached = await cache.match(cacheKey)
  if (cached) {
    return cached
  }

  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': 'usevela-pages',
  }
  if (context.env && context.env.GITHUB_TOKEN) {
    headers.Authorization = `Bearer ${context.env.GITHUB_TOKEN}`
  }

  let upstream
  try {
    upstream = await fetch(UPSTREAM_URL, { headers })
  } catch {
    return new Response(JSON.stringify({ error: 'Upstream fetch failed' }), {
      status: 502,
      headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' },
    })
  }

  if (!upstream.ok) {
    return new Response(JSON.stringify({ error: `GitHub API ${upstream.status}` }), {
      status: 502,
      headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' },
    })
  }

  const raw = await upstream.json()
  const slim = {
    tag_name: raw.tag_name,
    name: raw.name || raw.tag_name,
    html_url: raw.html_url,
    published_at: raw.published_at || '',
    assets: Array.isArray(raw.assets)
      ? raw.assets.map((asset) => ({
          name: asset.name,
          size: asset.size,
          browser_download_url: asset.browser_download_url,
        }))
      : [],
  }

  const response = new Response(JSON.stringify(slim), {
    status: 200,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': CACHE_CONTROL,
    },
  })

  context.waitUntil(cache.put(cacheKey, response.clone()))
  return response
}
