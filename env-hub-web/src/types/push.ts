import type { Id, Instant } from './common'

// ======================= 推送目标 =======================

export interface WebhookConfig {
  type: 'webhook'
  url: string
  headers: Record<string, string>
  secret: string | null
  timeoutMs: number | null
  batch: boolean
  batchSize: number | null
}

export interface MqttConfig {
  type: 'mqtt'
  brokerUrl: string
  clientId: string | null
  username: string | null
  password: string | null
  topicTemplate: string | null
  qos: number
  retained: boolean
  timeoutMs: number | null
}

export interface KafkaConfig {
  type: 'kafka'
  bootstrapServers: string
  topic: string
  properties: Record<string, string>
  timeoutMs: number | null
}

/** 秘密字段（签名密钥、口令、含 password / secret 的 Kafka 参数）接口返回打码值，原样传回表示不改 */
export type PushTargetConfig = WebhookConfig | MqttConfig | KafkaConfig
export type PushTargetType = PushTargetConfig['type']

export type BreakerState = 'CLOSED' | 'OPEN' | 'HALF_OPEN'

/** 投递器的运行状态（内存里的，重启清零） */
export interface PushRuntime {
  targetId: Id
  running: boolean
  queued: number
  outboxPending: number
  deadLetters: number
  breaker: BreakerState
  consecutiveFailures: number
  breakerOpenUntil: Instant | null
  success: number
  failure: number
  dead: number
  spilled: number
  avgLatencyMs: number
  lastError: string | null
  lastErrorAt: Instant | null
}

export interface PushTargetView {
  id: Id
  name: string
  type: PushTargetType
  config: PushTargetConfig
  enabled: boolean
  rateLimit: number
  maxAttempts: number
  remark: string | null
  subscriptions: number
  createdAt: Instant
  updatedAt: Instant
  runtime: PushRuntime | null
}

export interface PushTargetForm {
  name: string
  config: PushTargetConfig
  enabled: boolean
  rateLimit: number
  maxAttempts: number
  remark: string
}

export interface PushTestResult {
  success: boolean
  latencyMs: number
  detail: string | null
  messageId: string | null
}

// ======================= 订阅 =======================

/** 可订阅的数据类型；sampleData 是样例消息的 data 部分，过滤条件和字段模板的下拉建议从它来 */
export interface PushDataTypeInfo {
  code: string
  label: string
  sampleData?: Record<string, unknown> | null
}

export type SiteScopeType = 'ALL' | 'ORG' | 'SITE'

/** 站点范围：ORG 按组织（含下级），SITE 指定站点；includeUnregistered 是否也推未登记设备的数据 */
export interface SiteScope {
  type: SiteScopeType
  ids: Id[]
  includeUnregistered: boolean
}

export type FilterOperator =
  'EQ' | 'NE' | 'GT' | 'GE' | 'LT' | 'LE' | 'IN' | 'NOT_IN' | 'CONTAINS' | 'EXISTS' | 'NOT_EXISTS'

export interface FilterCondition {
  field: string
  op: FilterOperator
  value?: unknown
}

/** 字段映射：source 和 value 二选一，value 是固定值 */
export interface FieldMapping {
  source: string | null
  target: string | null
  value?: string | number | boolean | null
  scale?: number | null
}

export type TimeFormat = 'ISO_UTC' | 'ISO_OFFSET' | 'DATETIME' | 'EPOCH_MILLIS' | 'EPOCH_SECONDS'
export type Naming = 'CAMEL' | 'SNAKE' | 'PASCAL'

/** 报文格式，每项为空都和标准报文一致 */
export interface PushFormat {
  numberScale: number | null
  timeFormat: TimeFormat | null
  timeZone: string | null
  naming: Naming | null
}

export interface PushTemplate {
  fields: FieldMapping[]
  format?: PushFormat | null
}

/** 统计数据的周期（订阅 data.stat 时可以只要其中几种） */
export type StatPeriodCode = 'MINUTE' | 'HOUR' | 'DAY'

export interface SubscriptionView {
  id: Id
  name: string
  targetId: Id
  targetName: string | null
  eventTypes: string[]
  scope: SiteScope
  /** 只推这些因子（数据类消息），空表示全部 */
  factorCodes: string[] | null
  /** 统计数据只推这些周期，空表示全部 */
  periods: StatPeriodCode[] | null
  filters: FilterCondition[]
  template: PushTemplate | null
  enabled: boolean
  remark: string | null
  createdAt: Instant
  updatedAt: Instant
}

export interface SubscriptionForm {
  name: string
  targetId: Id | ''
  eventTypes: string[]
  scope: SiteScope
  factorCodes: string[]
  periods: StatPeriodCode[]
  filters: FilterCondition[]
  template: PushTemplate | null
  enabled: boolean
  remark: string
}

export interface PreviewResult {
  matched: boolean
  standard: Record<string, unknown>
  rendered: Record<string, unknown>
}

/** 按时段补推：从库里重放实时 / 统计数据给一个订阅；dataTypes 只能是 data.rtd / data.stat，空为订阅里有的都补 */
export interface ReplayRequest {
  subscriptionId: Id
  dataTypes?: string[]
  begin: string
  end: string
}

/** truncated：超过单次上限，后面的没补 */
export interface ReplayResult {
  queued: number
  truncated: boolean
}

// ======================= 投递 =======================

export interface PushMinuteStat {
  minute: Instant
  success: number
  failure: number
  dead: number
  spilled: number
  avgLatencyMs: number
  maxBacklog: number
}

/** 一个目标（或全部目标）的合计和分钟明细 */
export interface PushStats {
  targetId: Id | null
  from: Instant
  to: Instant
  success: number
  failure: number
  dead: number
  spilled: number
  avgLatencyMs: number
  minutes: PushMinuteStat[]
}

/** 最近失败明细（内存里的，新的在前） */
export interface PushFailure {
  time: Instant
  subject: string
  message: string
}

/** 投递日志只有投递不出去落库的：PENDING 待重发、DEAD 死信 */
export type PushOutboxStatus = 'PENDING' | 'DEAD'

export interface PushOutboxRow {
  id: Id
  targetId: Id
  subscriptionId: Id | null
  eventType: string
  mn: string | null
  siteId: Id | null
  occurredAt: Instant
  status: PushOutboxStatus
  attempts: number
  nextAttemptAt: Instant | null
  lastError: string | null
  payload: string
  createdAt: Instant
  updatedAt: Instant
}

export interface PushOutboxQuery {
  targetId?: Id | ''
  status?: PushOutboxStatus | ''
  from?: string
  to?: string
}
