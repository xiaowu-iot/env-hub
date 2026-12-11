import type { Id, Instant } from './common'

/** RAW 原样透传（同一 MN / 密码 / 密钥，加密设备转原始密文）；REBUILD 按绑定换上级 MN、PW、ST 重新组包 */
export type ForwardMode = 'RAW' | 'REBUILD'

/** 目标版本：重组时按它组包；原样透传跟随设备 */
export type ForwardVersion = '2017' | '2025'

/** OTHER：2021、3020 等其他数据 */
export type ForwardDataType = 'RTD' | 'MINUTE' | 'HOUR' | 'DAY' | 'OTHER'

export type ForwardLinkStatus = 'CONNECTED' | 'CONNECTING' | 'DOWN' | 'DISABLED'

export interface ForwardTarget {
  id: Id
  name: string
  host: string
  port: number
  mode: ForwardMode
  targetVersion: ForwardVersion | null
  encrypt: boolean
  dataTypes: ForwardDataType[]
  /** 按 Flag 的 D 位要求上级回 9014，收到才算成功 */
  waitAck: boolean
  heartbeatSec: number | null
  enabled: boolean
  status: ForwardLinkStatus
  lastConnectedAt: Instant | null
  lastError: string | null
  backlog: number
  sentToday: number
  failedToday: number
  remark?: string | null
}

export interface ForwardTargetForm {
  name: string
  host: string
  port: number
  mode: ForwardMode
  targetVersion: ForwardVersion
  encrypt: boolean
  dataTypes: ForwardDataType[]
  waitAck: boolean
  heartbeatSec: number
  enabled: boolean
}

export interface ForwardTestResult {
  ok: boolean
  latencyMs: number | null
  message: string | null
}

export interface ForwardReplayForm {
  /** 不填为这个目标绑定的全部数采仪 */
  dauIds?: Id[]
  dataTypes: ForwardDataType[]
  begin: string
  end: string
}

export interface ForwardBinding {
  id: Id
  targetId: Id
  dauId: Id
  mn: string | null
  siteName: string | null
  /** 空表示沿用设备自己的 MN（原样透传） */
  upstreamMn: string | null
  upstreamKeyFingerprint: string | null
  upstreamSt: string | null
  /** 空表示全部因子 */
  factorFilter: string[]
  /** 2005 设备转发时的因子编码对照：旧编码 → 新编码 */
  codeMap: Record<string, string>
  enabled: boolean
  /** 后端给了就显示「已设置」，没给按上级 MN 有无推断 */
  hasPassword?: boolean | null
  /** 设备版本，后端给了就显示版本徽标 */
  version?: string | null
}

/** 上级密码、密钥只写：留空表示不改 */
export interface ForwardBindingForm {
  targetId: Id | ''
  dauId: Id | ''
  upstreamMn: string
  upstreamPassword?: string
  upstreamKey?: string
  upstreamSt: string
  factorFilter: string[]
  codeMap: Record<string, string>
  enabled: boolean
}

export type ForwardOutboxStatus = 'PENDING' | 'SENT' | 'ACKED' | 'FAILED' | 'DEAD'

export interface ForwardOutbox {
  id: Id
  targetId: Id
  dauId: Id | null
  mn: string | null
  cn: string
  dataTime: Instant | null
  status: ForwardOutboxStatus
  attempts: number
  nextAt: Instant | null
  lastError: string | null
  ackedAt: Instant | null
  createdAt: Instant
  /** 待发报文（明文），后端给了才有「报文」按钮 */
  frame?: string | null
}

export interface ForwardSummary {
  targetId: Id
  name: string
  status: ForwardLinkStatus
  backlog: number
  lastError: string | null
  /** 地址和模式，后端给了首页就显示 */
  host?: string | null
  port?: number | null
  mode?: ForwardMode | null
}
