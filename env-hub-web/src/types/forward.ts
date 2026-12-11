import type { Id, Instant } from './common'

/** RAW 原样透传（同一 MN / 密码 / 密钥，加密设备转原始密文）；REBUILD 按绑定换上级 MN、PW、ST 重新组包 */
export type ForwardMode = 'RAW' | 'REBUILD'

/** 目标版本：重组时按它组包；原样透传固定为 AUTO（跟随设备） */
export type ForwardVersion = '2017' | '2025' | 'AUTO'

/** OTHER：2021、3020 等其他数据 */
export type ForwardDataType = 'RTD' | 'MINUTE' | 'HOUR' | 'DAY' | 'OTHER'

export type ForwardLinkStatus = 'CONNECTED' | 'CONNECTING' | 'DOWN' | 'DISABLED'

/** PER_DEVICE 每台数采仪一条连接（多数上级一条连接只认一个 MN）；SHARED 所有数采仪共用一条 */
export type ForwardLinkMode = 'PER_DEVICE' | 'SHARED'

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
  /** 下面几项后端给了就显示 / 回填 */
  lastSuccessAt?: Instant | null
  /** 积压超上限丢弃的条数 */
  dropped?: number | null
  linkMode?: ForwardLinkMode | null
  ackTimeoutSec?: number | null
  resendCount?: number | null
  maxAttempts?: number | null
  backlogLimit?: number | null
  remark?: string | null
  /** 连接数：每台一条连接时是绑定的设备数，共用时是 1；任一断开即 DOWN */
  linksUp?: number | null
  linksTotal?: number | null
  bindingCount?: number | null
  createdAt?: Instant
  updatedAt?: Instant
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
  linkMode: ForwardLinkMode
  /** 等 9014 的超时（秒）和超时重发次数 */
  ackTimeoutSec: number
  resendCount: number
  /** 失败超过这个次数进死信 */
  maxAttempts: number
  /** 积压上限，超过时最旧的丢弃并计数 */
  backlogLimit: number
  remark: string
  /** 改了主机或端口时要为 true：清除绑定的上级密码、密钥并停用这些绑定（库里的秘密不能发给新地址） */
  clearSecrets?: boolean
  /** 原样透传（原来或改成）的上级平台改了主机或端口时要为 true：设备的访问密码会随原始报文发到新地址 */
  confirmRawRedirect?: boolean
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
  /** 只转这几类数据，空表示跟随上级平台的配置 */
  dataTypes?: ForwardDataType[] | null
  enabled: boolean
  /** 后端给了就显示「已设置」，没给按上级 MN 有无推断 */
  hasPassword?: boolean | null
  /** 上级密钥创建时间（1014 的 SKCreateTime 原样） */
  upstreamKeyCreatedAt?: string | null
  targetName?: string | null
  siteId?: Id | null
  /** 设备版本，后端给了就显示版本徽标 */
  version?: string | null
}

/** 上级密码、密钥只写：不传（null）不改，空串清除 */
export interface ForwardBindingForm {
  targetId: Id | ''
  dauId: Id | ''
  upstreamMn: string
  upstreamPassword?: string
  upstreamKey?: string
  upstreamSt: string
  factorFilter: string[]
  codeMap: Record<string, string>
  dataTypes: ForwardDataType[]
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
  upstreamMn: string | null
  targetName: string | null
  bindingId: Id | null
  siteName: string | null
  /** 最近一次发送用的 QN */
  qn: string | null
  dataType: ForwardDataType | null
  /** 补发（目标为 2025 时带 RF=1） */
  refill: boolean
  sentAt: Instant | null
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
  /** 在线连接数 / 连接总数 */
  linksUp?: number | null
  linksTotal?: number | null
}

/** 转发队列一条的详情：待发的数据段明文（访问密码打码）；deviceEncrypted 表示设备发来的是密文（原样透传时发送前重新加密） */
export interface ForwardOutboxDetail {
  item: ForwardOutbox
  frame: string | null
  deviceEncrypted: boolean
}
