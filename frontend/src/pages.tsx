import { ArrowLeft, ArrowUpRight, Cpu, Gamepad2, Gauge, Monitor, MemoryStick, Pin, WifiOff } from 'lucide-react'
import { Gaming, DriverChanges } from './Gaming'
import { Cover } from './Library'
import { ThermalSettings, Weekly } from './Insights'
import { Energy } from './Energy'
import { useId, useState } from 'react'
import { useLiveHost, useRequest } from './api'
import { AnomalyTable, DataTable, Empty, Metric, PageHeader, Panel, RequestState, Sparkline, Status, SyncedTimeline, Timeline, anomalyType, type Column } from './components'
import { clock, dash, dateTime, driverName, duration, field, hardware, label, measure, metrics, numeric, sessionMetrics, type BenchmarkMetric } from './format'
import type { Anomaly, Driver, DriverBenchmark, DriverVersion, Game, HostStatus, Id, ProcessSample, Session, SessionDetail, Snapshot } from './types'

const chartMetrics = [...metrics, ...hardware.slice(0, 3)]
const processColumns: Column<ProcessSample>[] = [
  { title: 'Process', cell: row => <b>{row.name || dash}</b> },
  { title: 'PID', cell: row => row.pid ?? dash },
  { title: 'CPU', sortValue: row => row.cpuPct, cell: row => measure(row.cpuPct, '%') },
  { title: 'RAM', sortValue: row => row.ramMb, cell: row => measure(row.ramMb, 'MB') },
  { title: 'GPU', sortValue: row => row.gpuPct, cell: row => measure(row.gpuPct, '%') },
  { title: 'VRAM', sortValue: row => row.vramMb, cell: row => measure(row.vramMb, 'MB') },
]

function TelemetryDetails({ snapshot }: { snapshot?: Snapshot | null }) {
  const shownKeys = new Set([...metrics, ...hardware].flatMap(item => item.keys))
  const extra = Object.entries(snapshot ?? {}).filter(([key, value]) => key.includes('_') && !shownKeys.has(key)
    && value != null && ['number', 'string', 'boolean'].includes(typeof value))
  if (!extra.length) return null
  return <details className="telemetry-details">
    <summary>Additional telemetry</summary>
    <dl className="readouts">{extra.map(([key, value]) => <div key={key}><dt>{label(key)}</dt><dd>{typeof value === 'boolean' ? (value ? 'Yes' : 'No') : String(value)}</dd></div>)}</dl>
  </details>
}

function OfflineBanner({ host, apiKey }: { host: HostStatus; apiKey: string }) {
  const sessions = useRequest<Session[]>('/sessions', apiKey)
  const latest = (sessions.data ?? []).filter(row => row.status === 'COMPLETED').reduce<Session | null>((current, row) =>
    !current || (Date.parse(row.endedAt ?? row.startedAt) || 0) > (Date.parse(current.endedAt ?? current.startedAt) || 0) ? row : current, null)
  return <section className="offline-banner" aria-label="Host offline">
    <WifiOff size={20} aria-hidden="true" />
    <div><h2>Host {host.status.toLowerCase()}</h2><p>Last active: {dateTime(host.lastSeenAt)} <span>·</span> Driver: {driverName(host.activeDriver)}{host.activeDriver?.adrenalinVer && host.activeDriver.driverBuild ? ` (${host.activeDriver.driverBuild})` : ''}</p>
      <RequestState request={sessions}>{latest ? <a className="pinned-report" href={`#/sessions/${encodeURIComponent(latest.id)}`}><Cover image={latest.coverImage} /><Pin size={15} /> Latest session report <b>{latest.gameTitle || 'Game session'}</b><ArrowUpRight size={14} /></a>
        : <p>No session reports yet.</p>}</RequestState>
    </div>
  </section>
}

export function LivePage({ live, apiKey }: { live: ReturnType<typeof useLiveHost>; apiKey: string }) {
  const { host, history, error } = live
  const snapshot = host?.lastSnapshot
  const status = host?.status?.toLowerCase() ?? ''
  const hostTones: Record<string, string> = { online: 'green', offline: 'red', stale: 'gold' }
  const ram = numeric(snapshot?.ram_used_mb)
  const ramTotal = numeric(snapshot?.ram_total_mb)
  const ramPct = ram !== null && ramTotal !== null && ramTotal > 0 ? ram / ramTotal * 100 : null
  const cards = [
    { title: 'CPU load', icon: Cpu, tone: 'violet', caption: 'AMD Ryzen 9 5900X', value: field(snapshot, metrics[3].keys), keys: metrics[3].keys },
    { title: 'GPU load', icon: Monitor, tone: 'blue', caption: 'AMD Radeon RX 9060 XT', value: field(snapshot, metrics[2].keys), keys: metrics[2].keys },
    { title: 'Memory', icon: MemoryStick, tone: 'gold', caption: ramTotal && ram !== null ? `${measure(ram / 1024)} of ${measure(ramTotal / 1024, 'GB')}` : 'System RAM', value: ramPct, keys: ['ram_used_mb'] },
    { title: 'Frame rate', icon: Gauge, tone: 'green', caption: snapshot?.game?.title || 'No active game', value: field(snapshot, metrics[0].keys), keys: metrics[0].keys },
  ]
  return <>
    {error && <div className="inline-alert" role="alert">{error.message} {snapshot && 'Showing the last received snapshot.'}</div>}
    {host && ['offline', 'stale'].includes(status) && <OfflineBanner host={host} apiKey={apiKey} />}
    <section className="host-banner" aria-label="Host overview">
      <Status tone={hostTones[status]}>{status ? label(status) : 'Unknown'}</Status>
      <span>Adrenalin <b title={host?.activeDriver?.driverBuild ?? ''}>{driverName(host?.activeDriver)}</b></span>
      <span>Last seen <b>{clock(host?.lastSeenAt)}</b></span>
    </section>
    {status === 'online' && <div className="metric-grid live-metrics">
      {cards.map(card => <Metric key={card.title} title={card.title} tone={card.tone} icon={card.icon} value={card.value} unit={card.title === 'Frame rate' ? 'FPS' : '%'} digits={0}>
        <Sparkline rows={history} keys={card.keys} />
        <p className="caption">{card.caption}</p>
      </Metric>)}
    </div>}
    <Energy apiKey={apiKey} snapshot={snapshot} online={status === 'online'} />
    {status !== 'online' && snapshot && <h2 className="last-reading">Last snapshot · {dateTime(snapshot.recordedAt)}</h2>}
    <div className="dashboard-grid">
      <Panel collapsible title="Performance" description="Last 60 readings">
        <Timeline rows={history} definitions={chartMetrics} name="Live performance" />
      </Panel>
      <Panel collapsible title="Hardware sensors" description={`Snapshot at ${clock(snapshot?.recordedAt)}`}>
        <dl className="readouts">{hardware.map(metric => <div key={metric.title}><dt>{metric.title}</dt><dd>{measure(field(snapshot, metric.keys), metric.unit)}</dd></div>)}</dl>
      </Panel>
    </div>
    <Panel collapsible title="Top processes">
      <DataTable caption="Top processes" columns={processColumns} rows={snapshot?.topProcesses?.slice(0, 5)} rowKey={row => row.pid} empty="No process samples available" />
    </Panel>
    <TelemetryDetails snapshot={snapshot} />
  </>
}

function Filter({ title, value, onChange, options, placeholder }: {
  title: string; value: string; onChange: (value: string) => void; options: { id: Id; title: string }[]; placeholder: string
}) {
  const id = useId()
  return <div className="filter"><label htmlFor={id}>{title}</label><select id={id} value={value} onChange={event => onChange(event.target.value)}>
    <option value="">{placeholder}</option>
    {options.map(option => <option key={option.id} value={option.id}>{option.title}</option>)}
  </select></div>
}

const sessionColumns: Column<Session>[] = [
  { title: 'Game', cell: row => <a className="table-link" href={`#/sessions/${encodeURIComponent(row.id)}`}><Cover image={row.coverImage} />{row.gameTitle || 'Untitled session'}<ArrowUpRight size={14} aria-hidden="true" /></a> },
  { title: 'Started', cell: row => dateTime(row.startedAt) },
  { title: 'Duration', cell: duration },
  { title: 'Driver', cell: row => <><b>{driverName(row)}</b>{row.adrenalinVer && row.driverBuild && <small className="secondary">{row.driverBuild}</small>}</> },
  { title: 'Avg FPS', cell: row => measure(row.avgFps) },
  { title: '1% low FPS', cell: row => measure(row.fps1PercentLow) },
]

const pageSize = 50

export function SessionsPage({ apiKey }: { apiKey: string }) {
  const [game, setGame] = useState('')
  const [driver, setDriver] = useState('')
  const [page, setPage] = useState(0)
  const params = new URLSearchParams({ page: String(page), size: String(pageSize) })
  if (game) params.set('gameId', game)
  if (driver) params.set('driverId', driver)
  const request = useRequest<Session[]>(`/sessions?${params}`, apiKey)
  const games = useRequest<Game[]>('/games', apiKey)
  const drivers = useRequest<DriverVersion[]>('/drivers', apiKey)
  const driverOptions = (drivers.data ?? []).map(row => ({
    id: row.id,
    title: row.adrenalinVer && row.driverBuild ? `${row.adrenalinVer} (${row.driverBuild})` : driverName(row),
  }))
  return <>
    <PageHeader title="Game sessions" />
    <Weekly apiKey={apiKey} game={game} driver={driver} />
    <Panel title="Session history" description={request.data ? `Page ${page + 1}` : undefined} action={<div className="filter-group">
      {!!games.data?.length && <Filter title="Game" value={game} onChange={value => { setGame(value); setPage(0) }} options={games.data} placeholder="All games" />}
      {!!driverOptions.length && <Filter title="Driver" value={driver} onChange={value => { setDriver(value); setPage(0) }} options={driverOptions} placeholder="All drivers" />}
    </div>}>
      {games.error && <RequestState request={games}>Game filters</RequestState>}
      {drivers.error && <RequestState request={drivers}>Driver filters</RequestState>}
      <RequestState request={request}>
        <DataTable caption="Sessions" columns={sessionColumns} rows={request.data} rowKey={row => row.id} empty="No sessions found" />
      </RequestState>
      {(page > 0 || request.data?.length === pageSize) && <div className="pager">
        <button type="button" className="button button-small" disabled={page === 0} onClick={() => setPage(p => p - 1)}>Previous page</button>
        <button type="button" className="button button-small" disabled={request.data?.length !== pageSize} onClick={() => setPage(p => p + 1)}>Next page</button>
      </div>}
    </Panel>
  </>
}

function Delta({ metric, current, previous }: { metric: BenchmarkMetric; current: Session; previous: Session | null }) {
  const value = numeric(current[metric.key])
  const baseline = numeric(previous?.[metric.key])
  if (value === null || baseline === null) return null
  const change = value - baseline
  const direction = Math.abs(change) < .05 ? 'neutral' : change * metric.better > 0 ? 'good' : 'bad'
  return <p className={`delta ${direction}`}>{change >= .05 && '+'}{measure(change, metric.unit)} vs. previous</p>
}

function SessionReport({ session, apiKey }: { session: SessionDetail; apiKey: string }) {
  const comparisonRows = [{ ...session, period: 'Current' }, ...(session.previous ? [{ ...session.previous, period: 'Previous' }] : [])]
  const comparisonColumns: Column<Session & { period: string }>[] = [
    { title: 'Session', cell: row => row.period === 'Previous' ? <a href={`#/sessions/${encodeURIComponent(row.id)}`}>{row.period}</a> : <b>{row.period}</b> },
    ...sessionColumns.slice(1, 4),
    ...sessionMetrics.map(metric => ({ title: metric.title, cell: (row: Session) => measure(row[metric.key], metric.unit) })),
  ]
  return <>
    <div className="session-header"><Cover image={session.coverImage} /><PageHeader title={session.gameTitle || 'Game session'} description={`${dateTime(session.startedAt)} · ${duration(session)} · Driver ${driverName(session)}`} /></div>
    <div className="metric-grid">{sessionMetrics.map(metric => <Metric key={metric.key} title={metric.title} unit={metric.unit} tone={metric.tone} value={session[metric.key]}>
      <Delta metric={metric} current={session} previous={session.previous} />
    </Metric>)}</div>
    <Gaming session={session} />
    <Energy apiKey={apiKey} sessionId={session.id} />
    <Panel collapsible title="Session timeline" description="Move the sample marker to compare FPS, P99 frame time, load and temperatures.">
      <SyncedTimeline worstAt={session.worstFrameAt} rows={session.timeline ?? []} />
    </Panel>
    <Panel collapsible title="Session anomalies"><AnomalyTable anomalies={session.anomalies} includeSession={false} apiKey={apiKey} /></Panel>
    <Panel collapsible title="Session comparison" description="Current measurements alongside the previous session baseline.">
      <DataTable caption="Current and previous session" rows={comparisonRows} columns={comparisonColumns} rowKey={row => row.period} />
      {!session.previous && <p className="panel-note">No previous session available.</p>}
    </Panel>
  </>
}

export function SessionPage({ id, apiKey }: { id: Id; apiKey: string }) {
  const request = useRequest<SessionDetail>(`/sessions/${encodeURIComponent(id)}`, apiKey)
  return <>
    <a className="back-link" href="#/sessions"><ArrowLeft size={16} /> All sessions</a>
    <RequestState request={request}>{request.data && <SessionReport session={request.data} apiKey={apiKey} />}</RequestState>
  </>
}

const driverColumns: Column<Driver & { detectedAt: string }>[] = [
  { title: 'Adrenalin', cell: row => <b>{row.adrenalinVer || dash}</b> },
  { title: 'Driver build', cell: row => row.driverBuild || dash },
  { title: 'Detected', cell: row => dateTime(row.detectedAt) },
]

const comparisonColumns: Column<DriverBenchmark>[] = [
  ...driverColumns,
  ...sessionMetrics.map(metric => ({ title: metric.title, cell: (row: DriverBenchmark) => measure(row[metric.key], metric.unit) })),
  { title: 'Sessions', cell: row => row.sessionCount ?? dash },
]

function DriverBars({ rows }: { rows: DriverBenchmark[] }) {
  const [latest, previous] = [...rows].filter(row => Number.isFinite(Date.parse(row.detectedAt))).sort((a, b) => Date.parse(b.detectedAt) - Date.parse(a.detectedAt))
  if (!previous) return <p className="panel-note">Two dated driver benchmarks are needed for a before/after comparison.</p>
  return <div className="driver-bars">
    <div className="bar-legend"><span><span className="status-dot before" />Before · {driverName(previous)}</span><span><span className="status-dot after" />After · {driverName(latest)}</span></div>
    <DriverChanges current={latest} previous={previous} />
    <div className="bar-grid">{sessionMetrics.map(metric => {
      const max = Math.max(1, numeric(previous[metric.key]) ?? 0, numeric(latest[metric.key]) ?? 0)
      return <div className="bar-metric" key={metric.key}>
        <h3>{metric.title}</h3>
        {([[previous, 'before'], [latest, 'after']] as const).map(([row, period]) => <div className="bar-series" key={period}>
          <span className="sr-only">{period}</span><div className="bar-track" aria-hidden="true"><span className={period} style={{ width: `${Math.max(0, numeric(row[metric.key]) ?? 0) / max * 100}%` }} /></div><b>{measure(row[metric.key], metric.unit)}</b>
        </div>)}
      </div>
    })}</div>
  </div>
}

export function DriversPage({ apiKey }: { apiKey: string }) {
  const [game, setGame] = useState('')
  const drivers = useRequest<DriverVersion[]>('/drivers', apiKey)
  const games = useRequest<Game[]>('/games', apiKey)
  const comparison = useRequest<DriverBenchmark[]>(game ? `/drivers/comparison?${new URLSearchParams({ gameId: game })}` : null, apiKey)
  return <>
    <PageHeader title="Driver performance" />
    <Panel title="Compare by game" description="Performance aggregates grouped by driver build." action={!!games.data?.length && <Filter title="Game" value={game} onChange={setGame} options={games.data} placeholder="Select a game" />}>
      <RequestState request={games}><RequestState request={comparison}>
        {game ? <>
          {!!comparison.data?.length && <DriverBars rows={comparison.data} />}
          <DataTable caption="Driver comparison" rows={comparison.data} columns={comparisonColumns} rowKey={row => row.driverId} empty="No driver benchmarks for this game" />
        </>
          : <Empty icon={Gamepad2} title={games.data?.length ? 'Choose a game to compare drivers' : 'No games available for comparison'} />}
      </RequestState></RequestState>
    </Panel>
    <Panel collapsible title="Driver history" description="Driver versions reported by your PC.">
      <RequestState request={drivers}>
        <DataTable caption="Driver history" rows={drivers.data} columns={driverColumns} rowKey={row => row.id} empty="No driver versions detected" />
      </RequestState>
    </Panel>
  </>
}

export function AnomaliesPage({ apiKey }: { apiKey: string }) {
  const [type, setType] = useState('')
  const request = useRequest<Anomaly[]>('/anomalies', apiKey)
  const anomalies = request.data ?? []
  const types = [...new Set(anomalies.map(anomalyType))].sort().map(id => ({ id, title: label(id.toLowerCase()) }))
  return <>
    <PageHeader title="Anomalies" />
    <ThermalSettings apiKey={apiKey} />
    <Panel title="Event log" action={types.length > 0 && <Filter title="Event type" value={type} onChange={setType} options={types} placeholder="All event types" />}>
      <RequestState request={request}><AnomalyTable anomalies={anomalies.filter(row => !type || anomalyType(row) === type)} apiKey={apiKey} /></RequestState>
    </Panel>
  </>
}

