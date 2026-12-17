import { Panel } from './components'
import { measure } from './format'
import type { DriverBenchmark, SessionDetail } from './types'

export function Gaming({ session: s }: { session: SessionDetail }) {
  const { gpuBoundPct: gpu, cpuBoundPct: cpu, records } = s
  const limit = gpu == null || cpu == null ? 'Insufficient sensor data'
    : gpu >= 50 ? 'Likely GPU limited' : cpu >= 50 ? 'Likely CPU limited' : 'No dominant limit detected'
  return <Panel title="Gaming performance" description="Active gameplay after warmup · CPU package + GPU board power">
    <div className="gaming">
      <dl>
        <div><dt>Efficiency</dt><dd>{measure(s.fpsPerWatt, 'FPS/W', 2)}</dd></div>
        <div><dt>0.1% low</dt><dd>{measure(s.fps01PercentLow, 'FPS')}</dd></div>
        <div><dt>Stutter candidates</dt><dd>{s.frameCount ? `${measure(s.stutterFrames)} / ${measure(s.frameCount)}` : '—'}</dd></div>
        <div><dt>Slowest frame</dt><dd>{measure(s.worstFrameMs, 'ms')}</dd></div>
      </dl>
      <strong>{limit}</strong>
      {gpu != null && cpu != null && <>
        <div className="load-strip" aria-hidden="true"><i style={{width:`${cpu}%`}} /><i style={{width:`${gpu}%`}} /></div>
        <p><b>CPU pressure {measure(cpu, '%')}</b> · <b>GPU pressure {measure(gpu, '%')}</b> · Other {measure(Math.max(0, 100 - cpu - gpu), '%')}</p>
      </>}
      <details><summary>How to read these estimates</summary>
        <p>GPU pressure means at least 95% GPU use. CPU pressure means the busiest core reached 90% while GPU use stayed below 90%. The label requires at least half of measured gameplay samples. Frame caps, V-Sync and menus can affect the result.</p>
        <p>A candidate is a frame longer than 33.3 ms and twice its sample’s median frame time. Loading can cause these spikes. The timeline shows each sample’s 99th percentile, which can hide a single slow frame.</p>
      </details>
      {!!records?.sessions && <div className="records">
        <strong>Personal bests · {records.sessions} {records.sessions === 1 ? 'session' : 'sessions'} for this game</strong>
        <dl>{([['avgFps','Average FPS'],['fps1PercentLow','1% low FPS'],['fpsPerWatt','FPS/W']] as const).map(([key, label]) =>
          <div key={key}><dt>{label}</dt><dd>{measure(records[key], '', 2)} {records.sessions > 1 && records[key] != null && s[key] === records[key] && <small>This session</small>}</dd></div>)}</dl>
      </div>}
    </div>
  </Panel>
}

export function DriverChanges({ current, previous }: { current: DriverBenchmark; previous: DriverBenchmark }) {
  return <div className="driver-changes">
    {([['avgFps','Average FPS'],['fps1PercentLow','1% low']] as const).map(([key, label]) => {
      const before = previous[key], after = current[key]
      if (!before || after == null) return null
      const delta = (after - before) * 100 / before
      return <span key={key}>{label} <b className={`delta ${delta < 0 ? 'bad' : 'good'}`}>{delta > 0 ? '+' : ''}{measure(delta, '%')}{delta <= -10 && ' · Possible regression'}</b></span>
    })}
    <p>Session averages · {previous.sessionCount} before / {current.sessionCount} after. Compare similar settings and scenes.</p>
  </div>
}
