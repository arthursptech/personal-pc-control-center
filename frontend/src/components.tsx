import { Activity, AlertTriangle, ArrowDown, ArrowUp, ArrowUpDown, Check, ChevronDown, Inbox, Radio, RotateCw, type LucideIcon } from 'lucide-react'
import { useId, useState, type PointerEvent, type ReactNode } from 'react'
import { acknowledge } from './api'
import { clock, dash, dateTime, field, hardware, label, measure, metrics, numeric, type TelemetryMetric } from './format'
import type { Anomaly, Id, TimelineSample } from './types'

export function PageHeader({ title, description, children }: {
  title: string; description?: string; children?: ReactNode
}) {
  return <header className="page-heading">
    <div><h1>{title}</h1>{description && <p className="page-description">{description}</p>}</div>
    {children}
  </header>
}

export function Panel({ title, description, action, children, collapsible }: {
  title: string; description?: string; action?: ReactNode; children: ReactNode; collapsible?: boolean
}) {
  const [collapsed, setCollapsed] = useState(false)
  const id = useId()
  return <section className={`panel${collapsed ? ' folded' : ''}`}>
    <header className="panel-heading">
      <div className={collapsible ? 'fold-heading' : undefined}>
        <h2>{collapsible ? <button aria-expanded={!collapsed} aria-controls={id} onClick={() => setCollapsed(!collapsed)}>
          {title}<ChevronDown size={18} aria-hidden="true" />
        </button> : title}</h2>
        {!collapsed && description && <p>{description}</p>}
      </div>
      {action}
    </header>
    {collapsible ? <div id={id} hidden={collapsed}>{children}</div> : children}
  </section>
}

export function Empty({ title, detail, icon: Icon = Inbox }: { title: string; detail?: string; icon?: LucideIcon }) {
  return <div className="empty"><Icon size={23} aria-hidden="true" /><strong>{title}</strong>{detail && <p>{detail}</p>}</div>
}

export function RequestState({ request, children }: {
  request: { loading: boolean; error?: Error; retry: () => void }; children: ReactNode
}) {
  if (request.loading) return <div className="state loading" role="status"><RotateCw size={17} aria-hidden="true" className="spin" /> Loading data…</div>
  if (request.error) return <div className="state error" role="alert"><AlertTriangle size={18} /><span>{request.error.message || 'Could not load data.'}</span><button type="button" className="button button-small" onClick={request.retry}>Retry</button></div>
  return children
}

export function Status({ children, tone = 'neutral', icon: Icon }: { children: ReactNode; tone?: string; icon?: LucideIcon }) {
  return <span className={`status tone-${tone}`}>{Icon ? <Icon size={13} aria-hidden="true" /> : <span className="status-dot" aria-hidden="true" />}{children}</span>
}

export function StreamStatus({ connection }: { connection: 'live' | 'connecting' | 'reconnecting' }) {
  return <Status tone={connection === 'live' ? 'green' : 'gold'} icon={Radio}>
    {({ live: 'Live stream', connecting: 'Connecting', reconnecting: 'Reconnecting' })[connection]}
  </Status>
}

export function Metric({ title, icon: Icon, value, unit, digits, tone = 'neutral', children }: {
  title: string; icon?: LucideIcon; value: unknown; unit: string; digits?: number; tone?: string; children?: ReactNode
}) {
  const formatted = measure(value, '', digits)
  return <article className={`metric tone-${tone}`}>
    <p className="metric-title">{Icon && <Icon size={16} aria-hidden="true" />}{title}</p>
    <p className="metric-value">{formatted}{formatted !== dash && unit && <span>{unit}</span>}</p>
    {children}
  </article>
}

export function Sparkline({ rows, keys }: { rows: TimelineSample[]; keys: string[] }) {
  const values = rows.map(row => numeric(field(row, keys)))
  const available = values.filter(value => value !== null)
  if (available.length < 2) return null
  const low = Math.min(...available)
  const span = Math.max(...available) - low || 1
  let penDown = false
  const trace = values.map((value, index) => {
    if (value === null) {
      penDown = false
      return ''
    }
    const point = `${penDown ? 'L' : 'M'} ${index / (values.length - 1) * 112} ${29 - ((value - low) / span) * 24}`
    penDown = true
    return point
  }).join(' ')
  return <svg className="sparkline" viewBox="0 0 112 32" aria-hidden="true"><path className="trace" d={trace} /></svg>
}

export interface Column<Row> {
  title: string
  sortValue?: (row: Row) => number | null
  cell: (row: Row) => ReactNode
}

export function DataTable<Row>({ columns, rows, empty, rowKey, caption }: {
  columns: Column<Row>[]; rows?: Row[] | null; empty?: string; rowKey: (row: Row) => Id; caption: string
}) {
  const [sort, setSort] = useState<{ title: string; ascending: boolean } | null>(null)
  if (!rows?.length) return <Empty title={empty ?? 'No records found'} />
  const value = columns.find(column => column.title === sort?.title)?.sortValue
  const ordered = value ? [...rows].sort((a, b) => {
    const left = numeric(value(a))
    const right = numeric(value(b))
    if (left === null) return right === null ? 0 : 1
    if (right === null) return -1
    return sort?.ascending ? left - right : right - left
  }) : rows
  return <div className="table-scroll" tabIndex={0} role="region" aria-label={caption}>
    <table>
      <caption className="sr-only">{caption}</caption>
      <thead><tr>{columns.map(({ title, sortValue }) => {
        const active = sort?.title === title
        const Arrow = !active ? ArrowUpDown : sort.ascending ? ArrowUp : ArrowDown
        return <th scope="col" key={title} aria-sort={active ? (sort.ascending ? 'ascending' : 'descending') : undefined}>
          {sortValue ? <button type="button" className="sort-column"
            onClick={() => setSort({ title, ascending: active && !sort.ascending })}>
            {title}<Arrow size={13} aria-hidden="true" />
          </button> : title}
        </th>
      })}</tr></thead>
      <tbody>{ordered.map(row => <tr key={rowKey(row)}>{columns.map(column => <td key={column.title}>{column.cell(row)}</td>)}</tr>)}</tbody>
    </table>
  </div>
}

export function Timeline({ rows, definitions, name, intervalMinutes }: { intervalMinutes?: number; rows: TimelineSample[]; definitions: TelemetryMetric[]; name: string }) {
  const [selected, setSelected] = useState<string | null>(null)
  const ordered = [...rows].sort((a, b) => Date.parse(a.recordedAt) - Date.parse(b.recordedAt))
  const available = definitions.filter(metric => ordered.some(row => numeric(field(row, metric.keys)) !== null))
  const metric = available.find(item => item.title === selected) ?? available[0]
  if (!metric) return <Empty title="No telemetry samples yet" detail="Measurements will appear here once the agent records them." icon={Activity} />

  const values = ordered.map(row => numeric(field(row, metric.keys)))
  const finite = values.filter(value => value !== null)
  const floor = finite.reduce((limit, value) => Math.min(limit, value), 0)
  const max = finite.reduce((limit, value) => Math.max(limit, value), 0)
  const ceiling = Math.max(floor + 1, metric.unit === '%' ? 100 : Math.ceil(max * 1.1))
  const timestamps = ordered.map(row => Date.parse(row.recordedAt))
  const first = timestamps[0]
  const last = timestamps.at(-1) ?? first
  const useTime = last > first && timestamps.every(Number.isFinite)
  const width = 720
  const height = 220
  const left = 62
  const right = 14
  const top = 18
  const bottom = 171
  const points = values.map((value, index) => {
    if (value === null) return null
    const fraction = useTime ? (timestamps[index] - first) / (last - first) : index / Math.max(values.length - 1, 1)
    return [left + fraction * (width - left - right), bottom - (value - floor) / (ceiling - floor) * (bottom - top)]
  })
  const segments: number[][][] = []
  let segment: number[][] = []
  const axis = (time: string) => intervalMinutes && intervalMinutes >= 60
    ? new Date(time).toLocaleDateString(undefined, { month:'short', day:'numeric' }) : clock(time)
  for (const [index, point] of [...points, null].entries()) {
    if (segment.length && intervalMinutes && timestamps[index] - timestamps[index - 1] > intervalMinutes * 60000) {
      segments.push(segment)
      segment = []
    }
    if (point) segment.push(point)
    else if (segment.length) {
      segments.push(segment)
      segment = []
    }
  }
  const series = segments.map(points => `M ${points.map(point => point.join(' ')).join(' L ')}`)
  const lastPoint = points.findLast(point => point !== null)!
  return <div className={`timeline tone-${metric.tone ?? 'gold'}`}>
    <div className="timeline-controls" aria-label="Chart metric">
      {available.map(item => <button type="button" key={item.title} aria-pressed={item === metric} onClick={() => setSelected(item.title)}>{item.title}</button>)}
    </div>
    <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={`${name}: ${metric.title}, ${finite.length} samples`}>
      {[0, 1, 2, 3, 4].map(index => {
        const y = top + index / 4 * (bottom - top)
        const value = ceiling - index / 4 * (ceiling - floor)
        return <g key={index}><line className="grid-line" x1={left} x2={width - right} y1={y} y2={y} /><text x={left - 8} y={y + 4} textAnchor="end">{measure(value, '', 1)}</text></g>
      })}
      {series.map((path, index) => {
        const points = segments[index]
        return points.length === 1
          ? <circle key={index} cx={points[0][0]} cy={points[0][1]} r="3" fill="currentColor" />
          : <path key={index} className="trace" d={path} />
      })}
      <circle className="trace-end" cx={lastPoint[0]} cy={lastPoint[1]} r="4" />
      <text x={left} y={height - 8}>{axis(ordered[0]?.recordedAt)}</text>
      {ordered.length > 1 && <text x={width - right} y={height - 8} textAnchor="end">{axis(ordered.at(-1)!.recordedAt)}</text>}
    </svg>
    <div className="timeline-footer"><span>Peak <b>{measure(max, metric.unit)}</b></span><span>Latest <b>{measure(values.findLast(value => value !== null), metric.unit)}</b></span></div>
  </div>
}

const syncedMetrics: TelemetryMetric[] = [metrics[0], metrics[1], metrics[2],
  { title: 'Busiest core', unit: '%', tone: 'violet', keys: ['cpuMaxCoreUtilPct'] }, hardware[2], hardware[0], hardware[1]]

export function SyncedTimeline({ rows, worstAt }: { rows: TimelineSample[]; worstAt: string | null }) {
  const [selection, select] = useState<number | null>(null)
  const samples = rows.map(row => ({ row, time: Date.parse(row.recordedAt) }))
    .filter(({ time }) => Number.isFinite(time))
    .sort((a, b) => a.time - b.time)
  const series = syncedMetrics.map(metric => ({ ...metric, values: samples.map(({ row }) => numeric(field(row, metric.keys))) }))
    .filter(metric => metric.values.some(value => value !== null))
  if (!series.length) return <Empty title="No timeline measurements available" icon={Activity} />
  const worst = worstAt ? samples.findIndex(sample => sample.row.recordedAt === worstAt) : -1
  const first = samples[0].time
  const last = samples[samples.length - 1].time
  const active = Math.min(selection ?? samples.length - 1, samples.length - 1)
  const width = 720
  const left = 62
  const plotWidth = width - left - 64
  const x = (time: number) => left + (last === first ? .5 : (time - first) / (last - first)) * plotWidth
  const charts = [
    { unit: 'FPS', height: 142, series: series.filter(metric => metric.unit === 'FPS') },
    { unit: 'ms', height: 142, series: series.filter(metric => metric.unit === 'ms') },
    { unit: '%', height: 142, series: series.filter(metric => metric.unit === '%') },
    { unit: '°C', height: 142, series: series.filter(metric => metric.unit === '°C') },
  ].filter(chart => chart.series.length)

  function pointAt(event: PointerEvent<SVGSVGElement>) {
    const box = event.currentTarget.getBoundingClientRect()
    const ratio = ((event.clientX - box.left) / box.width * width - left) / plotWidth
    const time = first + ratio * (last - first)
    let low = 0
    let high = samples.length - 1
    while (low < high) {
      const middle = Math.floor((low + high) / 2)
      if (samples[middle].time < time) low = middle + 1
      else high = middle
    }
    select(low > 0 && Math.abs(samples[low - 1].time - time) < Math.abs(samples[low].time - time) ? low - 1 : low)
  }

  return <div className="synced-timeline">
    {worst >= 0 && <button className="button" onClick={() => select(worst)}>Jump to slowest frame · {clock(samples[worst].row.recordedAt)}</button>}
    {charts.map(chart => {
      const peak = chart.series.reduce((limit, metric) => metric.values.reduce<number>((max, value) => Math.max(max, value ?? 0), limit), 0)
      const ceiling = chart.unit === '%' ? 100 : Math.max(10, Math.ceil(peak / 10) * 10)
      const y = (value: number) => chart.height - 17 - value / ceiling * (chart.height - 36)
      return <svg key={chart.unit} viewBox={`0 0 ${width} ${chart.height}`} role="img" aria-label={`${chart.unit} session chart`} onPointerDown={pointAt} onPointerMove={event => { if (event.pointerType === 'mouse') pointAt(event) }}>
        {[0, .5, 1].map(ratio => <g key={ratio}><line className="grid-line" x1={left} x2={left + plotWidth} y1={y(ceiling * ratio)} y2={y(ceiling * ratio)} /><text x={left - 8} y={y(ceiling * ratio) + 4} textAnchor="end">{ceiling * ratio}</text></g>)}
        <text x={left + plotWidth + 10} y={25}>{chart.unit}</text>
        <line className="chart-cursor" x1={x(samples[active].time)} x2={x(samples[active].time)} y1="16" y2={chart.height - 14} />
        {chart.series.map(metric => {
          let penDown = false
          const path = metric.values.map((value, index) => {
            if (value === null) {
              penDown = false
              return ''
            }
            if (index && samples[index].time - samples[index - 1].time > 2000) penDown = false
            const point = `${penDown ? 'L' : 'M'} ${x(samples[index].time)} ${y(value)}`
            penDown = true
            return point
          }).join(' ')
          return <g key={metric.title} className={`tone-${metric.tone}`} style={{ color: 'var(--tone)' }}>
            <path className="trace" d={path} />
            {metric.values[active] !== null && <circle cx={x(samples[active].time)} cy={y(metric.values[active])} r="4" fill="currentColor" />}
          </g>
        })}
      </svg>
    })}
    <label className="chart-scrubber"><span>Sample time <b>{clock(samples[active].row.recordedAt)}</b></span><input type="range" min="0" max={samples.length - 1} value={active} onChange={event => select(Number(event.target.value))} aria-valuetext={dateTime(samples[active].row.recordedAt)} disabled={samples.length < 2} /></label>
    <div className="chart-legend">{series.map(metric => <span className={`tone-${metric.tone}`} key={metric.title}><span className="status-dot" />{metric.title} <b>{measure(metric.values[active], metric.unit)}</b></span>)}</div>
  </div>
}

const anomalyTones: Record<string, string> = { THERMAL: 'gold', DRIVER_REGRESSION: 'red' }

export function anomalyType(row: Anomaly) {
  return row.type ?? row.anomalyType ?? 'UNKNOWN'
}

function AcknowledgeButton({ row, apiKey }: { row: Anomaly; apiKey: string }) {
  const [status, setStatus] = useState('idle')
  const [error, setError] = useState('')
  if (status === 'done' || row.acknowledged || row.acknowledgedAt) return <Status tone="green" icon={Check}>Acknowledged</Status>
  async function submit() {
    setStatus('pending')
    setError('')
    try {
      await acknowledge(row.id, apiKey)
      setStatus('done')
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Could not save acknowledgement.')
      setStatus('idle')
    }
  }
  return <><button type="button" className="button button-small" disabled={status === 'pending'} onClick={submit}>{status === 'pending' ? 'Saving…' : 'Acknowledge'}</button>{error && <small className="action-error" role="alert">{error}</small>}</>
}

export function AnomalyTable({ anomalies, includeSession = true, apiKey }: { anomalies?: Anomaly[]; includeSession?: boolean; apiKey: string }) {
  const columns: Column<Anomaly>[] = [
    { title: 'Type', cell: row => <Status tone={anomalyTones[anomalyType(row)] ?? 'violet'}>{label(anomalyType(row).toLowerCase())}</Status> },
    { title: 'Severity', cell: row => row.severity ? label(row.severity.toLowerCase()) : dash },
    { title: 'Details', cell: row => row.message || dash },
    { title: 'Detected', cell: row => dateTime(row.detectedAt) },
  ]
  if (includeSession) columns.push({ title: 'Session', cell: row => row.sessionId != null ? <a href={`#/sessions/${encodeURIComponent(row.sessionId)}`}>{row.gameTitle || 'View session'}</a> : row.gameTitle || dash })
  columns.push({ title: 'Status', cell: row => <AcknowledgeButton row={row} apiKey={apiKey} /> })
  return <DataTable caption="Anomalies" columns={columns} rows={anomalies} rowKey={row => row.id} empty="No anomalies found" />
}
