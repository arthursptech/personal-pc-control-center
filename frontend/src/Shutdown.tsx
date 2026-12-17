import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Power } from 'lucide-react'
import { get } from './api'
import { elapsed } from './format'

const modes = { NOW: 'Shut down now', TIMER: 'Shutdown timer', STEAM: 'After Steam downloads', APP: 'When an app closes' }
type Plan = { mode: keyof typeof modes; minutes: number; app: string | null }
type Status = { available: boolean; id: string | null; plan: Plan | null; phase: string; seconds: number | null }

function describe(plan: Plan) {
  if (plan.mode === 'TIMER') return `Shut down in ${plan.minutes} min`
  if (plan.mode === 'APP') return `Shut down when all instances of ${plan.app} close`
  if (plan.mode === 'STEAM') return 'Shut down after Steam downloads finish'
  return 'Shut down in 30 seconds'
}

export function Shutdown({ apiKey, live }: { apiKey: string; live: boolean }) {
  const [status, setStatus] = useState<Status>()
  const [expanded, setExpanded] = useState(false)
  const [mode, setMode] = useState<Plan['mode']>('TIMER')
  const [minutes, setMinutes] = useState('60')
  const [app, setApp] = useState('')
  const [secret, setSecret] = useState('')
  const [error, setError] = useState('')
  const [offline, setOffline] = useState(false)
  const [busy, setBusy] = useState(false)
  const cancel = useRef<{ id: string; key: string } | null>(null)
  const active = status?.id
  const open = expanded || !!active
  const quickCancel = !!active && cancel.current?.id === active

  useEffect(() => {
    if (busy) return
    const controller = new AbortController()
    let timer: number
    async function refresh() {
      try {
        const current = await get<Status>('/shutdown', apiKey, controller.signal)
        if (controller.signal.aborted) return
        if (current.id !== cancel.current?.id) cancel.current = null
        setStatus(current)
        setOffline(false)
      } catch { if (!controller.signal.aborted) setOffline(true) }
      if (!controller.signal.aborted) timer = window.setTimeout(refresh, active ? 1000 : open ? 3000 : 10000)
    }
    void refresh()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [apiKey, active, busy, open])

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (busy || !status) return
    const plan = { mode, minutes: mode === 'TIMER' ? Number(minutes) : 0, app: mode === 'APP' ? app.trim() : null }
    if (!active && !window.confirm(`${describe(plan)}?\n\nSave your work. The last 30 seconds are cancellable. You cannot wake this PC remotely.`)) return
    setBusy(true)
    setError('')
    const key = quickCancel ? cancel.current!.key : secret.trim()
    try {
      const response = await fetch(`/api/v1/shutdown${active ? `/${active}/cancel` : ''}`, {
        method:'POST', headers:{ 'X-API-Key':apiKey, 'X-Control-Key':key, 'Content-Type':'application/json' },
        body: active ? undefined : JSON.stringify(plan),
      })
      if (!response.ok) {
        setError(response.status === 403 ? 'Control key rejected.' : response.status === 409 ? 'Status changed. Check the current plan.' : 'Check the app name or timer and try again.')
        if (response.status === 403) cancel.current = null
        return
      }
      const current: Status = await response.json()
      cancel.current = current.id ? { id:current.id, key } : null
      setSecret('')
      setStatus(current)
      setOffline(false)
    } catch { setError('Request outcome unknown. Check the current status before retrying.') }
    finally { setBusy(false) }
  }

  if (!live && !active) return null
  return <section className="panel shutdown" aria-label="Remote shutdown">
    <button className="shutdown-toggle" aria-expanded={open} disabled={!!active} onClick={() => { setExpanded(!expanded); setSecret(''); setError('') }}>
      <Power size={16} /> Remote shutdown <span>{offline ? 'Connection lost' : !status?.available ? 'Unavailable' : active ? status.phase : open ? 'Close' : 'Set up'}</span>
    </button>
    {open && <form onSubmit={submit}>
      {status?.plan ? <div role="status"><strong>{status.plan.mode === 'APP' ? describe(status.plan) : status.plan.mode === 'NOW' ? 'Shutdown pending' : modes[status.plan.mode]}</strong>
        <p>{status.phase}{status.seconds != null && !offline && ` · ${elapsed(status.seconds)} remaining`}</p></div>
        : <>
          <label>Shutdown mode<select value={mode} onChange={e => setMode(e.target.value as Plan['mode'])}>
            {Object.entries(modes).map(([value,label]) => <option key={value} value={value}>{label}</option>)}
          </select></label>
          {mode === 'TIMER' && <label>Minutes (1–1440)<input type="number" min="1" max="1440" required value={minutes} onChange={e => setMinutes(e.target.value)} /></label>}
          {mode === 'APP' && <label>Running app executable<input required maxLength={115} placeholder="volleyball.exe" value={app} onChange={e => setApp(e.target.value)} /></label>}
          {mode === 'STEAM' && <p>Start the download first. Keep Steam open. Paused updates do not count as finished.</p>}
          <p>Confirm to arm. Cancel during the final 30 seconds or anytime before. Disconnecting the collector for 15 seconds disarms the plan.</p>
          {status?.phase && status.phase !== 'Idle' && <p role="status">{status.phase}</p>}
        </>}
      {!quickCancel && <label>Control key<input required type="password" autoComplete="off" value={secret} onChange={e => setSecret(e.target.value)} /></label>}
      {error && <p role="alert">{error}</p>}
      {offline && <p role="alert">Status unavailable. Cancellation is not confirmed.</p>}
      <button className={`button ${active ? 'save' : ''}`} disabled={busy || (!active && (offline || !status?.available))}>{active ? 'Cancel shutdown' : 'Review shutdown'}</button>
    </form>}
  </section>
}
