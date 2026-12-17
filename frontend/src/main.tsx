import { useEffect, useRef, useState, type FormEvent } from 'react'
import { createRoot } from 'react-dom/client'
import { PageHeader, StreamStatus } from './components'
import { Shutdown } from './Shutdown'
import { HealthPage } from './Health'
import { HeartPulse, Activity, AlertTriangle, ArrowRight, CircuitBoard, Clock3, Gamepad2, KeyRound, Layers3 } from 'lucide-react'
import { get, isAuthError, useLiveHost } from './api'
import { AnomaliesPage, DriversPage, LivePage, SessionPage, SessionsPage } from './pages'
import { GamesPage } from './Library'
import type { HostStatus } from './types'
import { deviceKey, forgetDevice, rememberDevice } from './device'
import './styles.css'

const storageKey = 'control-center-api-key'
const navigation = [
  { id: 'live', label: 'Live overview', short: 'Live', icon: Activity },
  { id: 'sessions', label: 'Game sessions', short: 'Sessions', icon: Clock3 },
  { id: 'drivers', label: 'Drivers', short: 'Drivers', icon: Layers3 },
  { id: 'anomalies', label: 'Anomalies', short: 'Alerts', icon: AlertTriangle },
  { id: 'health', label: 'Hardware health', short: 'Health', icon: HeartPulse },
  { id: 'games', label: 'Game library', short: 'Games', icon: Gamepad2 },
]

function readRoute() {
  const { hash, pathname } = window.location
  const [, segment, id] = (hash.startsWith('#/') ? hash.slice(1) : pathname).split('/')
  const page = segment === 'alerts' ? 'anomalies' : segment
  try {
    if (page === 'sessions' && id) return { page, id: decodeURIComponent(id) }
  } catch {
    return { page: 'sessions' }
  }
  return { page: navigation.some(item => item.id === page) ? page : 'live' }
}

function Brand() {
  return <div className="brand"><span className="brand-mark"><CircuitBoard size={21} aria-hidden="true" /></span><strong>Control Center</strong></div>
}

function Dashboard({ apiKey, host, remembered, onSignOut }: { apiKey: string; host: HostStatus; remembered: boolean; onSignOut: () => void }) {
  const [route, setRoute] = useState(readRoute)
  const live = useLiveHost(apiKey, host)
  useEffect(() => {
    const change = () => {
      setRoute(readRoute())
      window.scrollTo(0, 0)
    }
    window.addEventListener('hashchange', change)
    return () => window.removeEventListener('hashchange', change)
  }, [])

  let page
  switch (route.page) {
    case 'sessions':
      page = route.id ? <SessionPage key={route.id} id={route.id} apiKey={apiKey} /> : <SessionsPage apiKey={apiKey} />
      break
    case 'drivers': page = <DriversPage apiKey={apiKey} />; break
    case 'anomalies': page = <AnomaliesPage apiKey={apiKey} />; break
    case 'health': page = <HealthPage apiKey={apiKey} />; break
    case 'games': page = <GamesPage apiKey={apiKey} />; break
    default: page = <LivePage live={live} apiKey={apiKey} />
  }

  return <div className="app-shell">
    <a className="skip-link" href="#main-content" onClick={event => {
      event.preventDefault()
      document.getElementById('main-content')?.focus()
    }}>Skip to content</a>
    <aside className="sidebar">
      <Brand />
      <nav aria-label="Dashboard pages">{navigation.map(({ id, label, short, icon: Icon }) =>
        <a key={id} href={`#/${id}`} aria-current={route.page === id ? 'page' : undefined} aria-label={label}><Icon size={18} aria-hidden="true" /><span className="nav-full">{label}</span><span className="nav-short">{short}</span></a>)}
      </nav>
      <div className="sidebar-bottom"><button className="button key-button" type="button" onClick={onSignOut}><KeyRound size={16} /> {remembered ? 'Forget device' : 'Change API key'}</button></div>
    </aside>
    <main className="workspace" id="main-content" tabIndex={-1}>
      <div className="workspace-content">
        {route.page === 'live' && <PageHeader title="Overview"><StreamStatus connection={live.connection} /></PageHeader>}
        {isAuthError(live.error) && <div className="inline-alert" role="alert">Your key was rejected by the API. <button type="button" onClick={onSignOut}>Change API key</button></div>}
        <Shutdown apiKey={apiKey} live={route.page === 'live'} />
        {page}
      </div>
    </main>
  </div>
}

function App() {
  const [login, setLogin] = useState<{ apiKey: string; host: HostStatus; remembered: boolean } | null>(null)
  const [value, setValue] = useState('')
  const [busy, setBusy] = useState(true)
  const [remember, setRemember] = useState(false)
  const [saved, setSaved] = useState(false)
  const [error, setError] = useState('')
  const request = useRef<AbortController | null>(null)

  async function signIn(apiKey: string, mode: 'session' | 'remember' | 'restore') {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    setBusy(true)
    setError('')
    try {
      const host = await get<HostStatus>('/host/status', apiKey, controller.signal)
      if (controller.signal.aborted) return
      if (mode === 'remember') {
        try { await rememberDevice(apiKey) }
        catch { setError('Could not save sign-in. Uncheck Remember this device to connect for this session.'); return }
      }
      if (mode === 'session') {
        if (saved) await forgetDevice()
        sessionStorage.setItem(storageKey, apiKey)
      } else {
        sessionStorage.removeItem(storageKey)
      }
      setSaved(mode !== 'session')
      setLogin({ apiKey, host, remembered: mode !== 'session' })
      setValue('')
    } catch (failure) {
      if (controller.signal.aborted) return
      if (isAuthError(failure)) {
        sessionStorage.removeItem(storageKey)
        if (mode === 'restore') await clearSaved()
      }
      setError(failure instanceof TypeError ? 'Could not reach the API. Check your connection and try again.'
        : failure instanceof Error ? failure.message : 'Could not connect to the API.')
    } finally {
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  useEffect(() => {
    let active = true
    async function restore() {
      const stored = sessionStorage.getItem(storageKey)
      if (stored) return signIn(stored, 'session')
      const key = await deviceKey().catch(() => null)
      if (!active) return
      if (!key) { setBusy(false); return }
      setSaved(true)
      await signIn(key, 'restore')
    }
    void restore()
    return () => { active = false; request.current?.abort() }
  }, [])

  async function clearSaved() {
    try { await forgetDevice(); setSaved(false) }
    catch { setError('Could not forget this device. Clear dashboard site data in your browser.') }
  }

  async function signOut() {
    request.current?.abort()
    sessionStorage.removeItem(storageKey)
    setBusy(true)
    setLogin(null)
    setValue('')
    setRemember(false)
    setError('')
    if (saved) await clearSaved()
    setBusy(false)
  }

  if (login) return <Dashboard {...login} onSignOut={signOut} />
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!busy && value.trim()) void signIn(value.trim(), remember ? 'remember' : 'session')
  }

  return <main className="login">
    <div className="login-wrap">
      <Brand />
      <section className="login-panel">
        <h1>Connect to your PC</h1>
        <p>Enter your API key to open your personal telemetry dashboard.</p>
        <form onSubmit={submit} className="grid gap-3">
          <label htmlFor="api-key">API key</label>
          <input id="api-key" type="password" value={value} onChange={event => setValue(event.target.value)} required autoComplete="off" autoCapitalize="none" spellCheck={false} placeholder="Enter API key" />
          <label className="remember-device">
            <input type="checkbox" checked={remember} disabled={busy} onChange={event => setRemember(event.target.checked)} />
            Remember this device
          </label>
          {saved && !busy && <button type="button" className="button" onClick={signOut}>Forget device</button>}
          {error && <p className="login-error" role="alert">{error}</p>}
          <button className="button primary-button" type="submit" disabled={busy || !value.trim()}>{busy ? 'Connecting…' : 'Connect'} <ArrowRight size={17} /></button>
        </form>
        <p className="login-note">{remember ? 'Anyone using this browser can open your dashboard. The shutdown key is never saved.' : 'Your key stays in this tab’s session.'}</p>
      </section>
    </div>
  </main>
}

createRoot(document.getElementById('root')!).render(<App />)

if ('serviceWorker' in navigator && import.meta.env.PROD) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch(error => console.error('Service worker registration failed', error))
  })
}
