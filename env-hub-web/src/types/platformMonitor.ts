import type { Instant } from './common'

export type LinkState = 'UP' | 'DEGRADED' | 'DOWN' | 'STOPPED'

export interface LinkStatus {
  /** push / forward */
  category: string
  id: string
  name: string | null
  state: LinkState
  detail: string | null
  since: Instant | null
}

export interface MonitorNode {
  nodeId: number
  roles: string[]
  hostName: string
  pid: number
  version: string
  javaVersion: string
  startedAt: Instant
  uptimeSeconds: number
  current: boolean
}

export interface MonitorOverview {
  node: MonitorNode
  jvm: {
    heapUsed: number
    heapCommitted: number
    heapMax: number
    nonHeapUsed: number
    threads: number
    peakThreads: number
    daemonThreads: number
    gcCount: number
    gcTimeMs: number
    classesLoaded: number
  }
  host: {
    cores: number
    processCpu: number
    systemCpu: number
    loadAverage: number
    memoryTotal: number
    memoryFree: number
    diskTotal: number
    diskFree: number
    dataDir: string
  }
  traffic: {
    connections: number
    sessions: Record<string, number>
    rejectedConnections: number
    messagesIn: number
    messagesOut: number
    bytesIn: number
    bytesOut: number
    decodeFailures: number
    pushBacklog: number
    pushSuccess: number
    pushFailure: number
    busQueued: number
    busDropped: number
    dbActive: number
    dbIdle: number
    dbMax: number
    /** 接入层已换上、还没写进库的新密钥台数（持续大于 0 要查数据库） */
    pendingKeyWrites: number
    /** 接入层已换上、还没写进库的新访问密码台数 */
    pendingPasswordWrites: number
    /** 这两类写库累计失败次数（含重试） */
    accessWriteFailures: number
  }
  links: LinkStatus[]
  nodes: MonitorNode[]
  at: Instant
}

/** 一个采样点，速率都是每秒 */
export interface MonitorSample {
  t: Instant
  cpuProcess: number
  cpuSystem: number
  heapUsed: number
  heapMax: number
  threads: number
  connections: number
  sessions: number
  messagesIn: number
  messagesOut: number
  bytesIn: number
  bytesOut: number
  pushed: number
  pushFailed: number
}
