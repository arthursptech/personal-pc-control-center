import { useEffect, useState } from 'react'
import { SlidersHorizontal, Zap } from 'lucide-react'
import { get } from './api'
import { elapsed, measure, numeric } from './format'
import type { Id, Snapshot } from './types'

type Reading = { seconds: number; cpuWh: number; gpuWh: number }

type Day = Reading & { day: string }
const currency = new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' })
const defaultRate = 0.99588

function localDate(date: Date) {
  return [date.getFullYear(), date.getMonth() + 1, date.getDate()].map(n => String(n).padStart(2, '0')).join('-')
}

function tariff(input: string) {
  return /^\d{1,2}([.,]\d{1,5})?$/.test(input) ? Number(input.replace(',', '.')) : null
}

function setting(key: string, fallback: number, min: number, max: number) {
  const value = numeric(localStorage.getItem(key))
  return value !== null && value >= min && value <= max ? value : fallback
}

export function Energy({ apiKey, sessionId, snapshot, online }: {
  apiKey: string; sessionId?: Id; snapshot?: Snapshot | null; online?: boolean
}) {
  const [report, setReport] = useState<Reading>()
  const [days, setDays] = useState<Day[]>()
  const [rateText, setRateText] = useState(() => localStorage.getItem('tariffBRL') ?? String(defaultRate))
  const rate = tariff(rateText)
  const [error, setError] = useState(false)
  const [extra, setExtra] = useState(() => setting('otherWatts', 40, 0, 200))
  const [efficiency, setEfficiency] = useState(() => setting('psuEfficiency', 90, 60, 100))
  const session = sessionId != null

  useEffect(() => {
    const controller = new AbortController()
    let timer: number
    async function refresh() {
      try {
        if (sessionId != null) {
          const data = await get<Reading>(`/energy?sessionId=${encodeURIComponent(sessionId)}`, apiKey, controller.signal)
          if (!controller.signal.aborted) setReport(data)
        } else {
          const zone = encodeURIComponent(Intl.DateTimeFormat().resolvedOptions().timeZone)
          const data = await get<Day[]>(`/energy/daily?zone=${zone}`, apiKey, controller.signal)
          if (!controller.signal.aborted) setDays(data)
        }
        if (!controller.signal.aborted) setError(false)
      } catch {
        if (!controller.signal.aborted) setError(true)
      } finally {
        if (!controller.signal.aborted && sessionId == null) timer = window.setTimeout(refresh, 60000)
      }
    }
    void refresh()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [apiKey, sessionId, online])

  const now = new Date()
  const today = localDate(now)
  const monday = new Date(now)
  monday.setDate(now.getDate() - (now.getDay() + 6) % 7)
  const monthStart = today.slice(0, 8) + '01'
  const monthLength = new Date(now.getFullYear(), now.getMonth() + 1, 0).getDate()
  const reading = session ? report : days && (days.find(d => d.day === today) ?? { seconds: 0, cpuWh: 0, gpuWh: 0 })
  const energy = (r: Reading) => (r.cpuWh + r.gpuWh + r.seconds / 3600 * extra) * 100 / efficiency
  function cost(value: number | null) {
    if (error || rate === null || value === null) return '—'
    const reais = value * rate / 1000
    return reais > 0 && reais < .01 ? '< R$ 0,01' : currency.format(reais)
  }
  function total(start: string, end = today) {
    const rows = days?.filter(d => d.day >= start && d.day <= end && d.seconds > 0)
    return rows?.length ? rows.reduce((sum, d) => sum + energy(d), 0) : null
  }
  // Skip the first observed date (installation may have happened late in the day).
  const first = days?.find(d => d.seconds > 0)?.day
  const history = first ? Math.round((Date.parse(today) - Date.parse(first)) / 86400000) - 1 : 0
  const count = Math.min(7, history)
  const start = new Date(now)
  start.setDate(now.getDate() - count)
  const yesterday = new Date(now)
  yesterday.setDate(now.getDate() - 1)
  const past = count > 0 ? total(localDate(start), localDate(yesterday)) : null
  const cpu = numeric(snapshot?.cpu_package_power_w)
  const gpu = numeric(snapshot?.gpu_board_power_w)
  const watts = online && cpu !== null && gpu !== null && cpu >= 0 && gpu >= 0
    ? (cpu + gpu + extra) * 100 / efficiency : null
  const hours = (reading?.seconds ?? 0) / 3600
  const wh = reading && hours > 0 && !error ? energy(reading) : null
  const average = wh === null ? null : wh / hours
  const parts = reading && wh !== null && wh > 0 ? [
    ['CPU', reading.cpuWh], ['GPU', reading.gpuWh], ['Other + losses', wh - reading.cpuWh - reading.gpuWh],
  ] as const : []
  return <section className="energy panel" aria-label="Estimated PC energy">
    <header><h2><Zap size={16} /> {session ? 'Session energy' : 'Energy today'} <span>Estimated</span></h2></header>
    <div className="energy-body">
      <div className="energy-values">
        <div><span>{session ? 'Total' : 'Since midnight'}</span><strong>{wh === null ? '—' : wh > 0 && wh < 1 ? '<0.001' : (wh / 1000).toFixed(3)} <small>kWh</small></strong></div>
        {!session && <div><span>Power now</span><strong>{measure(watts, '', 0)} <small>W</small></strong></div>}
        <div><span>Average</span><strong>{measure(average, '', 0)} <small>W</small></strong></div>
      </div>
      <div className="energy-split">
        {parts.length > 0 && <><div className="energy-track" aria-hidden="true">{parts.map(([name, value]) => <i key={name} style={{ flex: value }} />)}</div>
          <div className="energy-legend">{parts.map(([name, value]) => <span key={name}>{name} {Math.round(value / wh! * 100)}%</span>)}</div></>}
        <p>{error ? 'Energy data unavailable' : !reading ? 'Loading energy…' : hours ? `${elapsed(Math.round(reading.seconds))} tracked` : 'No usable power samples for this period'}</p>
      </div>
    </div>
    <div className="pc-costs">
      <div><span>{session ? 'Session cost' : 'Today'}</span><strong>{cost(wh)}</strong></div>
      {!session && <>
        <div><span>This week</span><strong>{cost(total(localDate(monday)))}</strong></div>
        <div><span>This month</span><strong>{cost(total(monthStart))}</strong></div>
        <div><span>Projected month</span><strong>{cost(past === null ? null : past / count * monthLength)}</strong></div>
      </>}
    </div>
    <p className="rate-note">{rate !== null && `PC only · R$ ${rate.toFixed(5).replace('.', ',')}/kWh`}
      {!session && !error && days && rate !== null && (past === null ? ' · Projection needs a full day of tracking.' : ` · Projection based on ${count} prior ${count === 1 ? 'day' : 'days'}.`)}
    </p>
    <details><summary><SlidersHorizontal size={14} /> Estimate settings</summary>
      <p>CPU package + GPU board + other components, divided by power supply efficiency. Excludes the display, sleep and gaps in telemetry. For exact wall energy, use a plug-in meter. Settings apply to this browser.</p>
      <label>Other components <b>{extra} W</b><input type="range" min="0" max="200" step="5" value={extra} onChange={e => { setExtra(+e.target.value); localStorage.setItem('otherWatts', e.target.value) }} /></label>
      <label>Power supply efficiency <b>{efficiency}%</b><input type="range" min="60" max="100" value={efficiency} onChange={e => { setEfficiency(+e.target.value); localStorage.setItem('psuEfficiency', e.target.value) }} /></label>
      <label>Electricity rate (R$/kWh)<input className="tariff" type="text" inputMode="decimal" value={rateText} aria-invalid={rate === null}
        onChange={e => {
          const input = e.target.value
          setRateText(input)
          if (tariff(input) !== null) localStorage.setItem('tariffBRL', input)
        }} /></label>
      {rate === null && <p role="alert">Enter 0 to 99,99999 with up to five decimal places.</p>}
      <p>Default: R$ 0,99588/kWh including taxes. Changing the rate recalculates all estimates. Weekly totals start Monday. The projection scales up to seven previous calendar days to a full month; gaps can lower it.</p>
    </details>
  </section>
}
