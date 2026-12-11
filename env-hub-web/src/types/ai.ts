/** AI 模块（/api/v1/ai/**）：状态、模型、MCP 密钥、平台助手、报文解读、接入诊断、异常研判、运维值守 */
import type { Id, Instant } from './common'
import type { ParseSegment } from './tools'

// ---------------- 功能状态 ----------------

export interface AiStatus {
  /** 总开关 eh.ai.enabled */
  enabled: boolean
  /** 有可用的模型 */
  modelConfigured?: boolean
  /** 旧字段名，和 modelConfigured 同义 */
  chatReady?: boolean
  /** 默认模型：名称，或模型档案 */
  defaultModel?: string | { id?: Id; name?: string; model?: string } | null
}

// ---------------- 模型 ----------------

export type ModelProvider = 'OPENAI' | 'CLAUDE'

export interface ModelView {
  id: Id
  name: string
  provider: ModelProvider
  baseUrl: string | null
  model: string
  /** key 只写，接口只回指纹；没配 key 时为空 */
  apiKeyFingerprint: string | null
  temperature: number | null
  maxTokens: number | null
  timeoutSec: number | null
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
  /** null 不改，"" 清除，其他为新 key */
  apiKey: string | null
  temperature: number
  maxTokens: number
  timeoutSec: number
  enabled: boolean
  remark: string
}

/** 测试连接：发一句「你好」看能不能通 */
export interface ModelTestResult {
  success?: boolean
  ok?: boolean
  latencyMs?: number | null
  reply?: string | null
  error?: string | null
  message?: string | null
}

// ---------------- MCP 密钥 ----------------

export interface McpKeyView {
  id: Id
  name: string
  /** 密钥前几位（ehm_ 开头），只用来辨认 */
  prefix: string
  /** 数据范围：绑定的组织（含下级） */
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
  orgId: Id | null
  allowWrite: boolean
  expiresAt: Date | Instant | null
}

/** 新建结果：完整密钥只返回这一次 */
export interface McpKeyCreated extends Partial<McpKeyView> {
  key?: string
  secret?: string
  info?: McpKeyView
}

// ---------------- 平台助手 ----------------

export interface ConversationView {
  id: Id
  title: string | null
  messageCount?: number
  createdAt: Instant
  updatedAt?: Instant | null
  lastActiveAt?: Instant | null
}

export interface ToolCallView {
  id: string
  name: string
  arguments: unknown
}

export interface MessageView {
  id: Id
  role: string
  content: string | null
  toolCalls?: ToolCallView[] | null
  toolCallId?: string | null
  toolName?: string | null
  error?: boolean | null
  actionId?: Id | null
  createdAt: Instant
}

export type ActionStatus = 'PENDING' | 'EXECUTING' | 'SUCCEEDED' | 'FAILED' | 'REJECTED' | 'EXPIRED'

/** 待确认动作：助手的写操作（下发命令、确认 / 关闭报警）都先出卡片，人确认后才执行 */
export interface ActionView {
  id: Id
  tool: string
  title: string | null
  detail?: string | null
  payload?: Record<string, unknown> | null
  status: ActionStatus | string
  expiresAt?: Instant | null
  decidedBy?: string | null
  decidedAt?: Instant | null
  success?: boolean | null
  result?: unknown
  error?: string | null
  createdAt?: Instant
}

/**
 * 对话 SSE 事件，event 名即 type：text（文字片段）、tool_call、tool_result、confirm（待确认卡片）、done、error。
 * 每个事件的数据里都可能带 conversationId（新会话第一次出现时记下）。
 */
export type ChatEvent =
  | { type: 'text'; text: string }
  | { type: 'tool_call'; callId: string; tool: string; arguments: unknown }
  | {
      type: 'tool_result'
      callId: string
      tool?: string
      ok?: boolean
      outcome?: string
      summary?: string | null
      durationMs?: number | null
    }
  | { type: 'confirm'; action: ActionView }
  | { type: 'done'; title?: string | null }
  | { type: 'error'; code?: number; message: string }

// ---------------- 报文解读、接入诊断、异常研判 ----------------

export type AssistLevel = 'OK' | 'INFO' | 'WARN' | 'ERROR'

export interface FrameCheck {
  code: string
  level: AssistLevel | string
  message: string
}

export interface FrameExplanation {
  segments: ParseSegment[]
  checks: FrameCheck[]
  /** 模型讲解（Markdown）；没配模型或模型失败时为空 */
  narrative: string | null
}

/** 证据：文字，或带说明的对象 */
export type Evidence = string | Record<string, unknown>

export interface DiagnosisCause {
  code: string
  level: AssistLevel | string
  evidence: Evidence[]
  suggestion: string | null
  /** 原因的说明文字（后端有就显示，没有用 code 查文案） */
  title?: string | null
  message?: string | null
}

export interface DiagnosisResult {
  id?: Id
  verdict: string
  causes: DiagnosisCause[]
  facts: Record<string, unknown> | null
  narrative: string | null
}

export type AnomalyTendency = 'INSTRUMENT' | 'PROCESS' | 'UNCERTAIN'

export interface AnomalyResult {
  id?: Id
  tendency: AnomalyTendency | string
  reasons: Evidence[]
  evidence: Evidence[]
  narrative: string | null
}

export interface AnomalyRequest {
  siteId: Id
  factorCode: string
  begin: Instant
  end: Instant
}

// ---------------- 运维值守 ----------------

export type FindingStatus = 'OPEN' | 'CONFIRMED' | 'IGNORED'

export interface PatrolTarget {
  type: string
  id: Id | null
  name: string | null
}

export interface PatrolFinding {
  id: Id
  kind: string
  level: string
  title: string
  detail: string | null
  suggestion: string | null
  target: PatrolTarget | null
  status: FindingStatus
  handledBy: string | null
  handledAt: Instant | null
  remark?: string | null
}

export interface PatrolReport {
  id: Id
  startedAt: Instant
  finishedAt: Instant | null
  summary: string | null
  findings?: PatrolFinding[]
  narrative?: string | null
  /** 列表里可能直接给的计数（没有就按 findings 算） */
  findingCount?: number
  openCount?: number
}
