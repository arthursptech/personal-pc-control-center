// Convenience sign-in: this browser can unwrap the key without a user gesture.
// Keep the non-exportable wrapping key and ciphertext in one atomic record.
interface DeviceLogin {
  key: CryptoKey
  iv: Uint8Array<ArrayBuffer>
  ciphertext: ArrayBuffer
}

async function deviceStore(mode: IDBTransactionMode, action: (store: IDBObjectStore) => IDBRequest) {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const open = indexedDB.open('control-center-login', 1)
    open.onupgradeneeded = () => open.result.createObjectStore('device')
    open.onsuccess = () => resolve(open.result)
    open.onerror = () => reject(open.error)
  })
  try {
    return await new Promise<DeviceLogin | undefined>((resolve, reject) => {
      const tx = db.transaction('device', mode)
      const request = action(tx.objectStore('device'))
      tx.oncomplete = () => resolve(request.result)
      tx.onabort = () => reject(tx.error)
    })
  } finally {
    db.close()
  }
}

export async function rememberDevice(apiKey: string) {
  const iv = crypto.getRandomValues(new Uint8Array(12))
  const key = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt'])
  const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, new TextEncoder().encode(apiKey))
  await deviceStore('readwrite', store => store.put({ key, iv, ciphertext }, 'login'))
}

export async function deviceKey() {
  const record = await deviceStore('readonly', store => store.get('login'))
  if (!record) return null
  const clear = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: record.iv }, record.key, record.ciphertext)
  return new TextDecoder().decode(clear)
}

export async function forgetDevice() {
  await deviceStore('readwrite', store => store.delete('login'))
}
