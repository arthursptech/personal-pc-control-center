// Only ciphertext reaches D1. The two verifier hashes are not bearer tokens.
const maxSize = 128 * 1024
const headers = { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' }
const empty = status => new Response(null, { status, headers })

async function authorized(request, verifier) {
  const token = request.headers.get('Authorization')?.match(/^Bearer ([a-f0-9]{64})$/)?.[1]
  if (!token || !verifier) return false
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token))
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, '0')).join('') === verifier
}

export default {
  async fetch(request, env) {
    if (new URL(request.url).pathname !== '/snapshot') return empty(404)
    const write = request.method === 'PUT'
    if (!write && request.method !== 'GET') return empty(405)
    if (!await authorized(request, write ? env.WRITE_HASH : env.READ_HASH)) return empty(401)
    if (write) {
      const size = Number(request.headers.get('Content-Length'))
      if (!size || size < 29 || size > maxSize) return empty(413)
      const data = await request.arrayBuffer()
      if (data.byteLength !== size) return empty(400)
      await env.DB.prepare('INSERT OR REPLACE INTO snapshot(id, payload) VALUES (1, ?)').bind(data).run()
      return empty(204)
    }
    const data = await env.DB.prepare('SELECT payload FROM snapshot WHERE id=1').first('payload')
    return data ? new Response(new Uint8Array(data), {
      headers: { ...headers, 'Content-Type': 'application/octet-stream' }
    }) : empty(204)
  }
}
