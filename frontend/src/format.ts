import type { Benchmarks, Driver, Session } from './types'

export const dash = '—'

export function numeric(value: unknown) {
  if (typeof value !== 'number' && (typeof value !== 'string' || !value.trim())) return null
  const number = Number(value)
  return Number.isFinite(number) ? number : null
}

export function measure(value: unknown, unit = '', digits = 1) {
  const number = numeric(value)
  return number === null ? dash : `${number.toLocaleString(undefined, { maximumFractionDigits: digits })}${unit ? ` ${unit}` : ''}`
}

export function dateTime(value?: string | null) {
  const date = new Date(value ?? NaN)
  return Number.isNaN(date.getTime()) ? dash : date.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })
}

export function clock(value?: string | null) {
  const date = new Date(value ?? NaN)
  return Number.isNaN(date.getTime()) ? dash : date.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

export function elapsed(value: unknown) {
  const seconds = numeric(value)
  if (seconds === null || seconds < 0) return dash
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor(seconds / 60) % 60
  const remainder = Math.floor(seconds % 60)
  return hours ? `${hours}h ${minutes}m` : minutes ? `${minutes}m ${remainder}s` : `${remainder}s`
}

export function duration(session: Session) {
  if (session.durationSeconds != null) {
    return elapsed(session.durationSeconds)
  }
  return elapsed((Date.parse(session.endedAt ?? '') - Date.parse(session.startedAt)) / 1000)
}

export function driverName(driver?: Driver | null) {
  return driver?.adrenalinVer || driver?.driverBuild || dash
}

export function label(value: string) {
  return String(value)
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/_/g, ' ')
    .replace(/\b(cpu|gpu|ram|vram|fps|p99|os)\b/gi, word => word.toUpperCase())
    .replace(/^./, letter => letter.toUpperCase())
}

export function field(object: Record<string, unknown> | null | undefined, keys: string[]) {
  for (const key of keys) {
    if (object?.[key] != null) return object[key]
  }
}

export interface TelemetryMetric {
  title: string
  unit: string
  digits?: number
  tone?: string
  keys: string[]
}

export interface BenchmarkMetric {
  title: string
  unit: string
  key: keyof Benchmarks
  tone: string
  better: 1 | -1
}

export const metrics: TelemetryMetric[] = [
  { title: 'Frame rate', unit: 'FPS', digits: 0, tone: 'green', keys: ['current_fps', 'currentFps', 'fps'] },
  { title: 'Frame time · P99', unit: 'ms', tone: 'gold', keys: ['frametime_p99_ms', 'frametimeP99Ms', 'frameTimeP99Ms'] },
  { title: 'GPU load', unit: '%', digits: 0, tone: 'blue', keys: ['gpu_usage_pct', 'gpu_util_pct', 'gpu_utilization_pct', 'gpu_load_pct', 'gpu_pct', 'gpuUsagePct', 'gpuUtilPct', 'gpuUtilizationPct', 'gpuLoadPct', 'gpuPct'] },
  { title: 'CPU load', unit: '%', digits: 0, tone: 'violet', keys: ['cpu_usage_pct', 'cpu_util_pct', 'cpu_utilization_pct', 'cpu_load_pct', 'cpu_pct', 'cpuUsagePct', 'cpuUtilPct', 'cpuUtilizationPct', 'cpuLoadPct', 'cpuPct'] },
]

export const hardware: TelemetryMetric[] = [
  { title: 'GPU temperature', unit: '°C', tone: 'blue', keys: ['gpu_temp_edge_c', 'gpu_temp_c', 'gpuTempC'] },
  { title: 'GPU hotspot', unit: '°C', tone: 'red', keys: ['gpu_temp_hotspot_c', 'gpu_hotspot_temp_c', 'gpu_hotspot_c', 'gpu_junction_temp_c', 'gpuHotspotTempC', 'gpuHotspotC', 'gpuJunctionTempC'] },
  { title: 'CPU temperature', unit: '°C', tone: 'violet', keys: ['cpu_temp_tctl_c', 'cpu_temp_c', 'cpuTempC'] },
  { title: 'GPU board power', unit: 'W', keys: ['gpu_board_power_w', 'gpu_power_w', 'gpuPowerW'] },
  { title: 'GPU core clock', unit: 'MHz', keys: ['gpu_core_clock_mhz', 'gpuCoreClockMhz'] },
  { title: 'GPU memory clock', unit: 'MHz', keys: ['gpu_mem_clock_mhz', 'gpuMemClockMhz'] },
  { title: 'GPU fan', unit: 'RPM', keys: ['gpu_fan_rpm', 'gpuFanRpm'] },
  { title: 'CPU max core load', unit: '%', keys: ['cpu_max_core_util_pct', 'cpuMaxCoreUtilPct'] },
  { title: 'CPU boost clock', unit: 'MHz', keys: ['cpu_boost_clock_mhz', 'cpuBoostClockMhz'] },
  { title: 'CPU package power', unit: 'W', keys: ['cpu_package_power_w', 'cpuPackagePowerW'] },
  { title: 'RAM used', unit: 'MB', keys: ['ram_used_mb', 'ram_mb', 'ramUsedMb', 'ramMb'] },
  { title: 'RAM total', unit: 'MB', keys: ['ram_total_mb', 'ramTotalMb'] },
  { title: 'VRAM used', unit: 'MB', keys: ['vram_used_mb', 'gpu_vram_used_mb', 'vram_mb', 'vramUsedMb', 'gpuVramUsedMb', 'vramMb'] },
  { title: 'VRAM total', unit: 'MB', keys: ['gpu_vram_total_mb', 'gpuVramTotalMb'] },
]

export const sessionMetrics: BenchmarkMetric[] = [
  { title: 'Average FPS', key: 'avgFps', unit: 'FPS', tone: 'green', better: 1 },
  { title: '1% low FPS', key: 'fps1PercentLow', unit: 'FPS', tone: 'gold', better: 1 },
  { title: 'Peak GPU temperature', key: 'peakGpuTempC', unit: '°C', tone: 'blue', better: -1 },
  { title: 'Peak CPU temperature', key: 'peakCpuTempC', unit: '°C', tone: 'violet', better: -1 },
]
