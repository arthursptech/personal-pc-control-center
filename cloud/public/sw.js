// Only the public app shell belongs in Cache Storage. Never intercept /snapshot.
const cacheName = 'pc-cloud-shell-v2'
const shell = ['/', '/app.js', '/charts.js', '/vault.js', '/style.css', '/manifest.webmanifest', '/cloud-180.png', '/cloud-192.png', '/cloud-512.png']
self.addEventListener('install', event => event.waitUntil(
  caches.open(cacheName).then(cache => cache.addAll(shell))
))
self.addEventListener('activate', event => event.waitUntil((async () => {
  for (const key of await caches.keys()) {
    if (key.startsWith('pc-cloud-shell-') && key !== cacheName) await caches.delete(key)
  }
  await self.clients.claim()
})()))
self.addEventListener('fetch', event => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'GET' || url.origin !== self.location.origin || !shell.includes(url.pathname)) return
  event.respondWith(fetch(event.request).catch(() => caches.match(url.pathname)))
})
