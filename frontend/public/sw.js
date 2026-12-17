const cacheName = 'control-center-shell-v1'

const staticFiles = ['/icon.svg', '/icon-192.png', '/icon-512.png', '/manifest.webmanifest']

async function storeShell(shell) {
  if (!shell.ok || !shell.headers.get('content-type')?.includes('text/html')) return
  const html = await shell.clone().text()
  const cache = await caches.open(cacheName)
  const cached = await cache.match('/')
  if (cached && await cached.text() === html) return
  const assets = Array.from(html.matchAll(/(?:href|src)="(\/assets\/[^"]+)"/g), match => match[1])
  await cache.addAll([...staticFiles, ...assets])
  await cache.put('/', shell)
}

self.addEventListener('install', event => event.waitUntil((async () => {
  const shell = await fetch('/', { cache: 'reload' })
  if (!shell.ok) throw new Error('Could not load the app shell')
  await storeShell(shell)
})()))
self.addEventListener('activate', event => event.waitUntil((async () => {
  for (const name of await caches.keys()) {
    if (name.startsWith('control-center-shell-') && name !== cacheName) await caches.delete(name)
  }
  await self.clients.claim()
})()))

self.addEventListener('fetch', event => {
  if (event.request.method !== 'GET') return
  const url = new URL(event.request.url)
  if (url.origin !== self.location.origin || /^\/(?:api|ws)(?:\/|$)/.test(url.pathname)) return
  if (event.request.mode === 'navigate') {
    const network = fetch(event.request)
    if (url.pathname === '/') event.waitUntil(network.then(response => storeShell(response.clone())).catch(() => {}))
    event.respondWith(network.catch(async () => {
      const cache = await caches.open(cacheName)
      return (await cache.match('/')) ?? Response.error()
    }))
  } else if (url.pathname.startsWith('/assets/') || staticFiles.includes(url.pathname)) {
    event.respondWith((async () => {
      const cache = await caches.open(cacheName)
      return (await cache.match(event.request)) ?? fetch(event.request)
    })())
  }
})
