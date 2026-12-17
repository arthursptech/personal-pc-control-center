export interface Driver {
  adrenalinVer: string | null
  driverBuild: string | null
}

export interface ProcessSample {
  name: string
  pid: number
  cpuPct: number | null
  ramMb: number | null
  gpuPct: number | null
  vramMb: number | null
}

export interface Snapshot {
  recordedAt: string
  game?: { title: string } | null
  topProcesses?: ProcessSample[] | null
  [field: string]: unknown
}

export interface HostStatus {
  status: string
  lastSeenAt: string | null
  activeDriver: Driver | null
  lastSnapshot: Snapshot | null
  type?: string
}

export type Id = string | number

export interface Game {
  id: Id
  title: string
  coverImage?: string | null
  executableName: string
  ignoreTracking: boolean
}

export interface DriverVersion extends Driver {
  id: Id
  detectedAt: string
}

export interface Benchmarks {
  avgFps: number | null
  fps1PercentLow: number | null
  peakCpuTempC: number | null
  peakGpuTempC: number | null
}

export interface DriverBenchmark extends Driver, Benchmarks {
  driverId: Id
  detectedAt: string
  sessionCount: number
}

export interface Session extends Driver, Benchmarks {
  id: Id
  status: string
  gameId: Id
  coverImage?: string | null
  gameTitle: string
  startedAt: string
  endedAt: string | null
  durationSeconds: number | null
}

export type TimelineSample = Pick<Snapshot, 'recordedAt'> & Record<string, unknown>

export interface SessionDetail extends Session {
  fpsPerWatt: number | null
  fps01PercentLow: number | null
  gpuBoundPct: number | null
  cpuBoundPct: number | null
  frameCount: number | null
  stutterFrames: number | null
  worstFrameMs: number | null
  worstFrameAt: string | null
  records: Pick<Session, 'avgFps' | 'fps1PercentLow'> & { fpsPerWatt: number | null; sessions: number }
  timeline: TimelineSample[]
  anomalies: Anomaly[]
  previous: Session | null
}

export interface Anomaly {
  id: Id
  sessionId: Id | null
  type?: string
  anomalyType?: string
  severity: string
  gameTitle?: string
  message: string
  detectedAt: string
  acknowledged: boolean
  acknowledgedAt: string | null
}
