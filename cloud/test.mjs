// Local Workers + D1 integration; no account or production credentials needed.
import { strict as assert } from 'node:assert'
import { createHash, randomBytes } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { Miniflare, convertV4MiniflareOptions } from 'miniflare'

const hash = value => createHash('sha256').update(value).digest('hex')
const read = randomBytes(32).toString('hex')
const write = randomBytes(32).toString('hex')
const mf = new Miniflare(await convertV4MiniflareOptions({
  modules:true, scriptPath:'worker.js', compatibilityDate:'2026-06-01', d1Databases:['DB'],
  bindings:{READ_HASH:hash(read), WRITE_HASH:hash(write)}
}))
const send = (token, body) => mf.dispatchFetch('http://localhost/snapshot', {
  method:body ? 'PUT' : 'GET', body, headers:{Authorization:`Bearer ${token}`}
})
try {
  const db = await mf.getD1Database('DB')
  await db.prepare(readFileSync('schema.sql','utf8')).run()
  assert.equal((await send('invalid')).status,401)
  assert.equal((await send(read)).status,204)
  assert.equal((await send(write)).status,401)
  assert.equal((await send(read,randomBytes(40))).status,401)
  assert.equal((await send(write,randomBytes(131073))).status,413)
  for (const length of [100,8192]) {
    const payload = randomBytes(length)
    assert.equal((await send(write,payload)).status,204)
    const response = await send(read)
    assert.equal(response.headers.get('Cache-Control'),'no-store')
    assert.deepEqual(Buffer.from(await response.arrayBuffer()),payload)
  }
  assert.equal(await db.prepare('SELECT count(*) AS n FROM snapshot').first('n'),1)
  console.log('Passed: read/write separation, size limits, ciphertext round trip and replacement')
} finally { await mf.dispose() }
