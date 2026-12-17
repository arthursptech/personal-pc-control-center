import { useState, type FormEvent } from 'react'
import { BarChart3, Thermometer } from 'lucide-react'
import { put, useRequest } from './api'
import { Panel, RequestState } from './components'
import { elapsed, measure } from './format'

type Limits = { cpu: number; gpu: number; hotspot: number }
const fields = [['cpu', 'CPU package', 110], ['gpu', 'GPU edge', 110], ['hotspot', 'GPU hotspot', 120]] as const

function LimitsForm({ defaults, apiKey }: { defaults: Limits; apiKey: string }) {
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const values = new FormData(event.currentTarget)
    const limits = Object.fromEntries(fields.map(([name]) => [name, Number(values.get(name))]))
    setBusy(true)
    try {
      await put('/settings/thermal', apiKey, limits)
      setMessage('Saved. New readings use these limits.')
    } catch { setMessage('Unable to save. Check the limits and try again.') }
    finally { setBusy(false) }
  }
  return <form className="limits" onSubmit={save} onChange={() => setMessage('')}>
    {fields.map(([name, label, max]) => <label key={name}>{label} (°C)<input name={name} required type="number" min={40} max={max} defaultValue={defaults[name]} /></label>)}
    <button className="button save" disabled={busy}>Save limits</button>
    {message && <p role="status">{message}</p>}
  </form>
}

export function ThermalSettings({ apiKey }: { apiKey: string }) {
  const request = useRequest<Limits>('/settings/thermal', apiKey)
  return <Panel title="Temperature alerts" description="Notify above these temperatures. Repeat alerts are muted for 15 minutes." action={<Thermometer className="panel-icon" size={19} />}>
    <RequestState request={request}>{request.data && <LimitsForm apiKey={apiKey} defaults={request.data} />}</RequestState>
  </Panel>
}

type Week = { start: string; seconds: number; sessions: number; avgFps: number | null; fps1PercentLow: number | null }
const trends = [['seconds', 'Playtime'], ['avgFps', 'Avg FPS'], ['fps1PercentLow', '1% low']] as const
function weekLabel(start: string) {
  return new Date(`${start}T12:00:00`).toLocaleDateString(undefined, { month: 'short', day: 'numeric' })
}

export function Weekly({ apiKey, game, driver }: { apiKey: string; game: string; driver: string }) {
  const [metric, setMetric] = useState<typeof trends[number][0]>('seconds')
  const [selection, select] = useState<string>()
  const params = new URLSearchParams({ zone: Intl.DateTimeFormat().resolvedOptions().timeZone })
  if (game) params.set('gameId', game)
  if (driver) params.set('driverId', driver)
  const request = useRequest<Week[]>(`/stats/weekly?${params}`, apiKey)
  const rows = request.data ?? []
  const active = rows.find(w => w.start === selection) ?? rows.at(-1)
  const max = Math.max(1, ...rows.map(w => w[metric] ?? 0))
  return <Panel title="Weekly trends" description="Completed sessions · Monday starts · FPS weighted by playtime" action={<BarChart3 className="panel-icon" size={20} />}>
    <RequestState request={request}>{active && <div className="weeks">
      <div className="timeline-controls tone-green">{trends.map(([key,label]) => <button key={key} aria-pressed={metric === key} onClick={() => setMetric(key)}>{label}</button>)}</div>
      <div className="week-bars">{rows.map(row => <button key={row.start} aria-pressed={active === row} onClick={() => select(row.start)}>
        <b>{metric === 'seconds' ? elapsed(row.seconds).replace(/m \d+s$/, 'm') : measure(row[metric], '', 0)}</b>
        <span><i style={{height:`${(row[metric] ?? 0) / max * 100}%`}} /></span>
        {weekLabel(row.start)}
      </button>)}</div>
      <div className="week-summary"><b>From {weekLabel(active.start)}</b><span>{elapsed(active.seconds)} played</span><span>{active.sessions} {active.sessions === 1 ? 'session' : 'sessions'}</span><span>Avg {measure(active.avgFps, 'FPS')}</span><span>1% low {measure(active.fps1PercentLow, 'FPS')}</span></div>
    </div>}</RequestState>
  </Panel>
}
