/** AI 模块（/api/v1/ai/**）：状态、模型、日志、MCP 密钥、平台助手、报文解读、接入诊断、异常研判、运维值守 */
import type { Id, Instant } from './common'

/** 规则结论的级别：报文解读的检查、接入诊断的原因、巡检的发现都用它 */
export type AssistLevel = 'OK' | 'WARN' | 'ERROR'

// ---------------- 功能状态 ----------------

export type ModelProvider = 'OPENAI' | 'CLAUDE'

export interface AiToolInfo {
  name: string
  description: string
  readOnly: boolean
  permission: string | null
}

export interface AiStatus {
  /** 总开关 eh.ai.enabled */
  enabled: boolean
  /** 有生效的默认模型 */
  modelConfigured: boolean
  defaultModel: { id: Id; name: string; provider: ModelProvider; model: string } | null
  mcpEnabled: boolean
  mcpVersion: string
  /** 当前用户在平台助手里能用的工具 */
  tools: AiToolInfo[]
}

// ---------------- 模型 ----------------

export interface ModelView {
  id: Id
  name: string
  provider: ModelProvider
  baseUrl: string | null
  model: string
  /** key 只写不回显，这里只有指纹；没配 key 时为空 */
  apiKeyFingerprint: string | null
  temperature: number | null
  maxTokens: number
  timeoutSec: number
  enabled: boolean
  isDefault: boolean
  remark: string | null
  createdAt: Instant
  updatedAt: Instant
}

export interface ModelForm {
  name: string
  provider: ModelProvider
  baseUrl: string
  model: string
  /** 留空不改；换了接口地址或类型要重新填 */
  apiKey: string | null
  temperature: number
  maxTokens: number
  timeoutSec: number
  enabled: boolean
  remark: string
}

/** 测试连接：发一句「你好」，失败时 success=false、error 说明原因 */
export interface ModelTestResult {
  success: boolean
  latencyMs: number
  model: string | null
  reply: string | null
  error: string | null
}

// ---------------- 日志 ----------------

export type CallPurpose = 'AGENT' | 'EXPLAIN' | 'DIAGNOSE' | 'ANOMALY' | 'PATROL' | 'TEST'
export type ToolSource = 'AGENT' | 'MCP' | 'PATROL' | 'ASSIST'

export interface CallLogView {
  id: Id
  purpose: CallPurpose | string
  modelId: Id | null
  provider: string | null
  model: string | null
  userId: Id | null
  streamed: boolean
  success: boolean
  durationMs: number
  inputTokens: number
  outputTokens: number
  error: string | null
  occurredAt: Instant
}

export interface ToolLogView {
  id: Id
  source: ToolSource | string
  conversationId: Id | null
  userId: Id | null
  username: string | null
  tool: string
  /** 参数 JSON（已打码） */
  arguments: string | null
  outcome: string
  summary: string | null
  durationMs: number
  occurredAt: Instant
}

// ---------------- MCP 密钥 ----------------

export interface McpKeyView {
  id: Id
  name: string
  /** 密钥开头几位（ehm_ 开头），用来认出是哪一把 */
  prefix: string
  /** 数据范围：绑定的组织（含下级），空表示全部组织 */
  orgId: Id | null
  orgName: string | null
  allowWrite: boolean
  lastUsedAt: Instant | null
  expiresAt: Instant | null
  createdBy: string | null
  createdAt: Instant
}

export interface McpKeyForm {
  name: string
  /** 空表示全部组织（只有超级管理员能建） */
  orgId: Id | null
  allowWrite: boolean
  expiresAt: Date | Instant | null
}

/** 新建结果：key 是明文，只返回这一次 */
export interface McpKeyCreated {
  key: string
  info: McpKeyView
}

// ---------------- 平台助手 ----------------

export interface ConversationView {
  id: Id
  title: string | null
  messageCount: number
  inputTokens: number
  outputTokens: number
  lastActiveAt: Instant
  createdAt: Instant
}

export type ActionStatus = 'PENDING' | 'EXECUTING' | 'SUCCEEDED' | 'FAILED' | 'REJECTED' | 'EXPIRED'

/** 待确认动作：助手的写操作（下发命令、确认 / 关闭报警）都先出卡片，人确认后才执行 */
export interface ActionView {
  id: Id
  tool: string
  title: string | null
  detail: string | null
  payload: Record<string, unknown> | null
  /** 确认时允许修改的字段 */
  editableFields: string[]
  permission: string | null
  status: ActionStatus
  /** AGENT / MCP / PATROL / ASSIST */
  source: string
  userId: Id | null
  username: string | null
  conversationId: Id | null
  refKey: string | null
  expiresAt: Instant | null
  decidedBy: string | null
  decidedAt: Instant | null
  success: boolean | null
  /** 执行结果；拒绝时只有 message */
  result: { message?: string | null; data?: unknown } | null
  createdAt: Instant
}

export interface ToolCallView {
  id: string
  name: string
  arguments: unknown
}

export interface MessageView {
  id: Id
  seq: number
  role: 'USER' | 'ASSISTANT' | 'TOOL'
  content: string | null
  toolCalls: ToolCallView[] | null
  toolCallId: string | null
  toolName: string | null
  error: boolean
  actionId: Id | null
  /** 待确认动作的当前状态（还原确认卡片用） */
  action: ActionView | null
  createdAt: Instant
}

/** 一轮结束的原因 */
export type StopReason =
  'FINISHED' | 'STEP_LIMIT' | 'TOKEN_BUDGET' | 'TIMEOUT' | 'TRUNCATED' | 'REFUSED' | 'FAILED'

/**
 * 对话 SSE 事件，event 名即 type。顺序：start → (text | tool_call → tool_result [→ confirm])* → [error] → done，
 * done 总是最后一个。开流之前的错误照常返回 JSON。
 */
export type ChatEvent =
  | { type: 'start'; conversationId: Id; title: string | null }
  | { type: 'text'; step: number; text: string }
  | { type: 'tool_call'; step: number; callId: string; tool: string; arguments: unknown }
  | {
      type: 'tool_result'
      step: number
      callId: string
      tool: string
      outcome: 'DATA' | 'ACTION' | 'ERROR'
      summary: string | null
      actionId: Id | null
      durationMs: number
    }
  | { type: 'confirm'; step: number; callId: string; tool: string; action: ActionView }
  | { type: 'error'; code: number; message: string }
  | {
      type: 'done'
      conversationId: Id
      stop: StopReason | string
      /** 最终回答全文 */
      text: string | null
      steps: number
      inputTokens: number
      outputTokens: number
    }

// ---------------- 报文解读 ----------------

export interface ExplainSegment {
  name: string
  raw: string
  value: string | null
  note: string | null
  level: AssistLevel
}

export interface FrameCheck {
  /** 稳定代号，比如 CRC_OK、CRC_PW_MASKED */
  code: string
  level: AssistLevel
  /** 当前语言的说明 */
  message: string
}

export interface FrameExplanation {
  version: string | null
  cn: string | null
  encrypted: boolean
  decrypted: boolean
  level: AssistLevel
  segments: ExplainSegment[]
  checks: FrameCheck[]
  /** 讲解，总有值：模型讲的或规则拼的 */
  narrative: string
  narrativeByModel: boolean
}

// ---------------- 接入诊断 ----------------

export interface DiagnosisCause {
  code: string
  level: AssistLevel
  title: string
  /** 依据（时间、次数、状态），文字已按当前语言 */
  evidence: string[]
  suggestion: string | null
}

export interface DiagnosisResult {
  id: Id
  dauId: Id
  mn: string | null
  /** 一句话结论 */
  verdict: string
  level: AssistLevel
  causes: DiagnosisCause[]
  /** 诊断用到的事实（设备状态、最近报文摘要、上下线、命令、密钥……） */
  facts: Record<string, unknown> | null
  narrative: string
  narrativeByModel: boolean
  diagnosedAt: Instant
}

// ---------------- 数据异常研判 ----------------

export type AnomalyTendency = 'INSTRUMENT' | 'PROCESS' | 'UNCERTAIN'

export interface AnomalyRequest {
  siteId: Id
  factorCode: string
  begin: Instant
  end: Instant
  /** 不填按时间跨度自动选 */
  period?: string
}

export interface AnomalyReason {
  code: string
  /** 这条理由支持哪一边 */
  side: 'INSTRUMENT' | 'PROCESS' | 'NEUTRAL'
  message: string
}

export interface AnomalyEpisode {
  /** CONSTANT 恒值 / SPIKE 单点尖峰 / SHIFT 持续偏离 */
  kind: string
  from: Instant
  to: Instant
  points: number
  value: number | null
}

export interface AnomalyResult {
  id: Id
  siteId: Id
  siteName: string | null
  factorCode: string
  factorName: string | null
  unit: string | null
  period: string
  begin: Instant
  end: Instant
  tendency: AnomalyTendency
  verdict: string
  reasons: AnomalyReason[]
  evidence: string[]
  episodes: AnomalyEpisode[]
  stats: Record<string, unknown> | null
  narrative: string
  narrativeByModel: boolean
}

// ---------------- 运维值守 ----------------

export type FindingStatus = 'OPEN' | 'CONFIRMED' | 'IGNORED'

export interface PatrolTarget {
  /** DAU / ORG / FORWARD / PENDING */
  type: string
  id: Id | null
  name: string | null
}

export interface PatrolFinding {
  id: Id
  kind: string
  level: AssistLevel
  title: string
  detail: string | null
  suggestion: string | null
  target: PatrolTarget | null
  status: FindingStatus
  handledBy: string | null
  handledAt: Instant | null
  remark: string | null
}

/** 按查看人的数据范围汇总；onlineRate 是 0~100 */
export interface PatrolSummary {
  dauCount: number
  onlineCount: number
  onlineRate: number | null
  findingCount: number
  errorCount: number
  warnCount: number
  openCount: number
}

export interface PatrolReportItem {
  id: Id
  startedAt: Instant
  finishedAt: Instant | null
  /** AUTO 定时 / MANUAL 手动 */
  trigger: string
  triggeredBy: string | null
  /** 看得到的发现里最严重的级别 */
  level: AssistLevel
  summary: PatrolSummary
}

export interface PatrolReport extends PatrolReportItem {
  findings: PatrolFinding[]
  /** 讲解覆盖全平台，受限的用户看不到（为空） */
  narrative: string | null
  narrativeByModel: boolean
}
