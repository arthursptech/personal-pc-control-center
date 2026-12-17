// Local only. A protected record stores the wrapped snapshot key, never the
// wrapping key. Only a user-verified passkey with PRF support can derive it.
const random = size => crypto.getRandomValues(new Uint8Array(size))
const algorithm = 'AES-GCM'
const database = new Promise((resolve, reject) => {
  const open = indexedDB.open('pc-cloud', 1)
  open.onupgradeneeded = () => open.result.createObjectStore('local')
  open.onsuccess = () => resolve(open.result)
  open.onerror = () => reject(open.error)
})

async function transaction(mode, operation) {
  const db = await database
  return new Promise((resolve, reject) => {
    const tx = db.transaction('local', mode)
    const result = operation(tx.objectStore('local'))
    tx.oncomplete = () => resolve(result?.result)
    tx.onabort = () => reject(tx.error)
  })
}

export const load = name => transaction('readonly', store => store.get(name))
export const save = (name, value) => transaction('readwrite', store => store.put(value, name))
export const forget = () => transaction('readwrite', store => store.clear())

async function wrappingKey(record) {
  if (record.key) return record.key
  const credential = await navigator.credentials.get({ publicKey: {
    challenge: random(32), userVerification: 'required',
    allowCredentials: [{ type: 'public-key', id: record.id }],
    extensions: { prf: { eval: { first: record.salt } } }
  } })
  const output = credential.getClientExtensionResults().prf?.results?.first
  if (!output) throw Error('Passkey PRF unavailable')
  return crypto.subtle.importKey('raw', output, algorithm, false, ['encrypt', 'decrypt'])
}

export async function wrap(bytes, protect) {
  const record = { iv: random(12) }
  if (protect) {
    const credential = await navigator.credentials.create({ publicKey: {
      challenge: random(32), rp: { name: 'PC Control Center' },
      user: { id: random(32), name: 'PC snapshot', displayName: 'PC snapshot' },
      pubKeyCredParams: [{ type: 'public-key', alg: -7 }, { type: 'public-key', alg: -257 }],
      authenticatorSelection: { authenticatorAttachment: 'platform', residentKey: 'required', userVerification: 'required' },
      extensions: { prf: {} }
    } })
    if (!credential.getClientExtensionResults().prf?.enabled) throw Error('Passkey PRF unavailable')
    record.id = credential.rawId
    record.salt = random(32)
  } else {
    // Convenience mode: the browser can unwrap without a user gesture.
    record.key = await crypto.subtle.generateKey({ name: algorithm, length: 256 }, false, ['encrypt', 'decrypt'])
  }
  const key = await wrappingKey(record)
  record.wrapped = await crypto.subtle.encrypt({ name: algorithm, iv: record.iv }, key, bytes)
  return record
}

export async function unwrap(record) {
  const key = await wrappingKey(record)
  return new Uint8Array(await crypto.subtle.decrypt({ name: algorithm, iv: record.iv }, key, record.wrapped))
}
