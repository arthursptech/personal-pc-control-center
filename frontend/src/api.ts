import { useEffect, useState } from 'react'
import type { HostStatus, Snapshot } from './types'

export class ApiError extends Error {
  constructor(readonly status: number) {
    super(status === 401 || status === 403
      ? 'The API rejected this key. Check your key and try again.'
      : `The API returned HTTP ${status}.`)
  }
}

export function isAuthError(error: unknown) {
  return error instanceof ApiError && (error.status === 401 || error.status === 403)
}

async function request(path: string, key: string, method: string, signal?: AbortSignal) {
  const response = await fetch(`/api/v1${path}`, {
    headers: { 'X-API-Key': key, Accept: 'application/json' },
    cache: 'no-store',
    method,
    signal,
  })
  if (!response.ok) throw new ApiError(response.status)
  return response
}

export async function get<T = unknown>(path: string, key: string, signal?: AbortSignal): Promise<T> {
  return (await request(path, key, 'GET', signal)).json()
}

export async function acknowledge(id: string | number, key: string) {
  await request(`/anomalies/${encodeURIComponent(id)}/ack`, key, 'PATCH')
}

export async function put(path: string, key: string, payload: unknown) {
  const response = await fetch(`/api/v1${path}`, {
    method: 'PUT', headers: { 'X-API-Key': key, 'Content-Type': 'application/json' }, body: JSON.stringify(payload),
  })
  if (!response.ok) throw new ApiError(response.status)
}

export function useRequest<T>(path: string | null, key: string) {
  const [result, setResult] = useState<{ path: string; key: string; attempt: number; data?: T; error?: Error } | null>(null)
  const [attempt, retry] = useState(0)

  useEffect(() => {
    if (!path) return
    const controller = new AbortController()
    get<T>(path, key, controller.signal)
      .then(data => {
        if (!controller.signal.aborted) setResult({ path, key, attempt, data })
      })
      .catch(error => {
        if (!controller.signal.aborted) setResult({ path, key, attempt, error })
      })
    return () => controller.abort()
  }, [path, key, attempt])

  const current = result?.path === path && result.key === key && result.attempt === attempt ? result : null
  return { data: current?.data, error: current?.error, loading: Boolean(path && !current), retry: () => retry(n => n + 1) }
}

function snapshotTime(host: HostStatus) {
  return Date.parse(host.lastSnapshot?.recordedAt ?? '')
}

function mergeHost(previous: HostStatus | null, incoming: HostStatus) {
  if (!previous) return incoming
  const lastSeen = Date.parse(previous.lastSeenAt ?? '')
  const incomingSeen = Date.parse(incoming.lastSeenAt ?? '')
  if (Number.isFinite(lastSeen) && incomingSeen < lastSeen) return previous
  return snapshotTime(incoming) < snapshotTime(previous) && incoming.lastSnapshot
    ? { ...incoming, lastSnapshot: previous.lastSnapshot }
    : incoming
}

export function useLiveHost(key: string, initialHost: HostStatus | null) {
  const [host, setHost] = useState(initialHost)
  const [connection, setConnection] = useState<'connecting' | 'live' | 'reconnecting'>('connecting')
  const [error, setError] = useState<Error | null>(null)
  const [history, setHistory] = useState<Snapshot[]>(() => initialHost?.lastSnapshot ? [initialHost.lastSnapshot] : [])

  useEffect(() => {
    let active = true
    let socket: WebSocket
    let reconnectId: number
    let handshakeId: number
    let attempts = 0
    let restRequest: AbortController

    function applyStatus(payload: HostStatus) {
      if (!payload || typeof payload.status !== 'string') return false
      setHost(previous => mergeHost(previous, payload))
      const snapshot = payload.lastSnapshot
      const time = snapshotTime(payload)
      if (snapshot && Number.isFinite(time)) {
        setHistory(previous => {
          const latest = Date.parse(previous.at(-1)?.recordedAt ?? '')
          if (time < latest) return previous
          if (time === latest) return [...previous.slice(0, -1), snapshot]
          return [...previous.slice(-59), snapshot]
        })
      }
      return true
    }

    function refresh() {
      restRequest?.abort()
      const controller = new AbortController()
      restRequest = controller
      get<HostStatus>('/host/status', key, controller.signal)
        .then(payload => {
          if (active && !controller.signal.aborted) {
            applyStatus(payload)
            setError(null)
          }
        })
        .catch(failure => {
          if (active && !controller.signal.aborted) setError(failure)
        })
    }

    function connect() {
      const url = new URL('/ws/live', window.location.href)
      url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
      socket = new WebSocket(url)
      handshakeId = window.setTimeout(() => socket.close(), 25000)
      socket.addEventListener('open', () => {
        if (active) socket.send(key)
      })
      socket.addEventListener('message', event => {
        if (!active) return
        let payload
        try {
          payload = JSON.parse(event.data)
        } catch {
          return
        }
        if (applyStatus(payload)) {
          window.clearTimeout(handshakeId)
          attempts = 0
          restRequest?.abort()
          setConnection('live')
          setError(null)
        }
      })
      socket.addEventListener('close', event => {
        window.clearTimeout(handshakeId)
        if (!active) return
        setConnection('reconnecting')
        refresh()
        if (event.code === 1008) return
        const delay = Math.min(1000 * 2 ** attempts, 15000)
        attempts += 1
        reconnectId = window.setTimeout(connect, delay)
      })
    }

    connect()
    return () => {
      active = false
      window.clearTimeout(reconnectId)
      window.clearTimeout(handshakeId)
      restRequest?.abort()
      socket?.close()
    }
  }, [key])

  return { host, connection, history, error }
}
