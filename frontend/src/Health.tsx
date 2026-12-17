import { useEffect, useState } from 'react'
import { HardDrive, RefreshCw } from 'lucide-react'
import { useRequest } from './api'
import { PageHeader, Panel, RequestState, Timeline } from './components'
import { dateTime, measure } from './format'
import type { TimelineSample } from './types'

type Drive = {
  model: string; media: string; status: string; temperature: number | null; wear: number | null; hours: number | null
  smart?: string; remaining?: number; cycles?: number; unsafeShutdowns?: number; mediaErrors?: number
  writtenTb?: number; readTb?: number; uncorrectable?: number
}

function storageAmount(value?: number) {
  if (value == null) return '—'
  return value > 0 && value < 1 ? measure(value * 1000, 'GB', 2) : measure(value, 'TB', 2)
}

function DriveCard({ drive }: { drive: Drive }) {
  const values = [
    ['Temperature', measure(drive.temperature, '°C')], ['Power on', measure(drive.hours, 'h')],
    ['Power cycles', measure(drive.cycles)], ['Wear', measure(drive.wear, '%')],
    ['Endurance left', measure(drive.remaining, '%')], ['Unsafe shutdowns', measure(drive.unsafeShutdowns)],
    ['Host writes', storageAmount(drive.writtenTb)], ['Host reads', storageAmount(drive.readTb)],
    drive.smart === 'ATA' ? ['Offline uncorrectable', measure(drive.uncorrectable)] : ['Media errors', measure(drive.mediaErrors)],
  ]
  return <article>
    <h3><HardDrive size={17} />{drive.model}</h3>
    <p className={drive.status === 'Healthy' ? 'healthy' : ''}>{drive.media} · {drive.status} · {drive.smart ? `${drive.smart} SMART` : 'Windows'}</p>
    <dl>{values.map(([label,value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
  </article>
}
type Event = { at: string; id: number; provider: string; level: number }
type Health = {
  scan: { recordedAt?: string; report?: { drives: Drive[] | null; events: Event[] | null } }
  trends: TimelineSample[]
  throttling: { detectedAt: string; message: string; details: { baselineMhz: number; hotMhz: number } }[]
}
const sensors = [['CPU', 'cpu', 'violet'], ['GPU', 'gpu', 'blue'], ['Hotspot', 'hotspot', 'red']]
const ranges = [[24,'24h',10], [168,'7d',60], [720,'30d',360]] as const

function eventName(event: Event) {
  if (event.provider === 'Microsoft-Windows-WHEA-Logger') return event.level <= 2 ? 'Hardware error' : 'Hardware warning'
  if (event.id === 41) return 'Unexpected restart'
  if (event.id === 1001) return 'Windows crash (bug check)'
  return 'Display driver recovered'
}

export function HealthPage({ apiKey }: { apiKey: string }) {
  const [hours, setHours] = useState(24)
  const [average, setAverage] = useState(false)
  const request = useRequest<Health>(`/health/hardware?hours=${hours}`, apiKey)
  const { data } = request
  const scan = data?.scan
  const drives = scan?.report?.drives
  const events = scan?.report?.events
  const interval = ranges.find(([h]) => hours === h)![2]
  const definitions = sensors.map(([title, key, tone]) => ({title, tone, unit:'°C', keys:[key + (average ? 'Avg' : '')]}))
  useEffect(() => {
    const timer = window.setTimeout(request.retry, 300000)
    return () => clearTimeout(timer)
  }, [data, hours, request.error])
  return <>
    <PageHeader title="Hardware health" description={scan?.recordedAt ? `Last Windows scan · ${dateTime(scan.recordedAt)}` : 'Waiting for the Windows health scan'}>
      <button className="button" onClick={request.retry} disabled={request.loading}><RefreshCw size={14} /> Refresh</button>
    </PageHeader>
    <RequestState request={request}>{data && <>
      <Panel collapsible title="Storage" description="Lifetime counters · Endurance is an estimate, not a failure date. A dash means the counter is unavailable.">
        {Array.isArray(drives) && drives.length ? <div className="drive-list">{drives.map((drive, i) => <DriveCard key={i} drive={drive} />)}</div>
          : <p className="panel-note">No drive readings available. Requires collector 1.2 or later.</p>}
      </Panel>
      <Panel collapsible title="Temperature history" description={`${average ? 'Average' : 'Peak'} per ${interval} min · ${data.trends.length} recorded intervals`}>
        <div className="health-options timeline-controls tone-green">{ranges.map(([h,label]) => <button key={h} aria-pressed={hours === h} onClick={() => setHours(h)}>{label}</button>)}
          <button aria-pressed={!average} onClick={() => setAverage(false)}>Peak</button><button aria-pressed={average} onClick={() => setAverage(true)}>Average</button>
        </div>
        <Timeline name="Temperature history" rows={data.trends} definitions={definitions} intervalMinutes={interval} />
      </Panel>
      <Panel collapsible title="Possible thermal throttling" description="Selected period · Sustained heat and a clock drop of at least 15% under load. This is an estimate.">
        {data.throttling.length ? <ul className="health-events">{data.throttling.map((item,i) => <li key={i}><strong>{item.message}</strong><span>{dateTime(item.detectedAt)} · {measure(item.details.baselineMhz, '', 0)} → {measure(item.details.hotMhz, 'MHz', 0)}</span></li>)}</ul>
          : <p className="panel-note">No throttling alerts recorded in this period.</p>}
      </Panel>
      <Panel collapsible title="Windows system events" description="Last 30 days · Up to 80 events. An unexpected restart alone does not identify the cause.">
        {Array.isArray(events) && events.length ? <ul className="health-events">{events.map((item,i) => <li key={i}><strong>{eventName(item)}</strong><span>{dateTime(item.at)} · {item.provider} #{item.id}</span></li>)}</ul>
          : <p className="panel-note">{Array.isArray(events) ? 'No matching Windows events.' : 'Windows event log unavailable.'}</p>}
      </Panel>
    </>}</RequestState>
  </>
}
