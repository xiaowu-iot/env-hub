/** AI 模块接口：状态、模型、MCP 密钥、平台助手对话、报文解读、接入诊断、异常研判、运维值守 */
import type { Id, Page, PageParams } from '@/types/common'
import type {
  ActionStatus,
  ActionView,
  AiStatus,
  AnomalyRequest,
  AnomalyResult,
  ChatEvent,
  ConversationView,
  DiagnosisResult,
  FrameExplanation,
  McpKeyCreated,
  McpKeyForm,
  McpKeyView,
  MessageView,
  ModelForm,
  ModelTestResult,
  ModelView,
  PatrolFinding,
  PatrolReport,
} from '@/types/ai'
import { postSse, type SseMessage } from '@/utils/sse'
import { http } from './http'

/** 模型调用可能要几十秒 */
const MODEL_TIMEOUT = 180_000

/** 数组或分页都接受，统一成数组 */
function listOf<T>(data: T[] | Page<T> | null | undefined): T[] {
  if (!data) return []
  return Array.isArray(data) ? data : (data.items ?? [])
}

/** 数组或分页都接受，统一成分页 */
function pageOf<T>(data: T[] | Page<T> | null | undefined, q: PageParams): Page<T> {
  if (Array.isArray(data)) return { items: data, total: data.length, page: q.page ?? 1, size: data.length }
  return data ?? { items: [], total: 0, page: 1, size: q.size ?? 20 }
}

type Raw = Record<string, unknown>
const str = (v: unknown): string => (v == null ? '' : String(v))

/**
 * SSE 事件转成前端事件。事件名按接口约定（text、tool_call、tool_result、confirm、done、error），
 * 也认 delta / final / start 这几个同义名；数据不是 JSON 的文字片段按纯文本处理。
 */
function toChatEvents(m: SseMessage): { events: ChatEvent[]; conversationId?: Id } {
  let d: Raw
  try {
    const parsed: unknown = JSON.parse(m.data)
    d = parsed && typeof parsed === 'object' ? (parsed as Raw) : { text: str(parsed) }
  } catch {
    d = { text: m.data }
  }
  const conversationId = d.conversationId != null ? str(d.conversationId) : undefined
  const events: ChatEvent[] = []
  switch (m.event) {
    case 'text':
    case 'delta':
    case 'message':
      events.push({ type: 'text', text: str(d.text ?? d.content ?? d.delta) })
      break
    case 'tool_call':
      events.push({
        type: 'tool_call',
        callId: str(d.callId ?? d.id),
        tool: str(d.tool ?? d.name),
        arguments: d.arguments ?? d.args ?? null,
      })
      break
    case 'tool_result': {
      const outcome = d.outcome == null ? undefined : str(d.outcome)
      events.push({
        type: 'tool_result',
        callId: str(d.callId ?? d.id),
        tool: d.tool == null ? undefined : str(d.tool),
        ok: typeof d.ok === 'boolean' ? d.ok : outcome ? outcome !== 'ERROR' : true,
        outcome,
        summary: d.summary == null ? null : str(d.summary),
        durationMs: typeof d.durationMs === 'number' ? d.durationMs : null,
      })
      if (d.action && typeof d.action === 'object') {
        events.push({ type: 'confirm', action: d.action as ActionView })
      }
      break
    }
    case 'confirm':
      events.push({ type: 'confirm', action: (d.action ?? d) as ActionView })
      break
    case 'done':
    case 'final':
      events.push({ type: 'done', title: d.title == null ? null : str(d.title) })
      break
    case 'error':
      events.push({ type: 'error', code: Number(d.code) || undefined, message: str(d.message ?? d.error) })
      break
    default:
      break
  }
  return { events, conversationId }
}

export const aiApi = {
  status: () => http.get<AiStatus>('/ai/status', undefined, { silent: true }),

  // ---------------- 模型 ----------------
  models: async () => listOf(await http.get<ModelView[] | Page<ModelView>>('/ai/models')),
  createModel: (form: ModelForm) => http.post<ModelView>('/ai/models', form),
  updateModel: (id: Id, form: ModelForm) => http.put<ModelView>(`/ai/models/${id}`, form),
  removeModel: (id: Id) => http.delete(`/ai/models/${id}`),
  testModel: (id: Id) =>
    http.post<ModelTestResult>(`/ai/models/${id}/test`, undefined, { timeout: MODEL_TIMEOUT }),
  setDefault: (id: Id) => http.post(`/ai/models/${id}/default`),

  // ---------------- MCP 密钥 ----------------
  mcpKeys: async () => listOf(await http.get<McpKeyView[] | Page<McpKeyView>>('/ai/mcp-keys')),
  createMcpKey: (form: McpKeyForm) => http.post<McpKeyCreated>('/ai/mcp-keys', form),
  removeMcpKey: (id: Id) => http.delete(`/ai/mcp-keys/${id}`),

  // ---------------- 平台助手 ----------------
  /** 流式对话；onConversation 收到会话 ID（新会话第一次出现时） */
  chat: (
    req: { conversationId?: Id; message: string },
    onEvent: (e: ChatEvent) => void,
    onConversation: (id: Id) => void,
    signal?: AbortSignal,
  ) =>
    postSse(
      '/ai/chat',
      req,
      (m) => {
        const { events, conversationId } = toChatEvents(m)
        if (conversationId) onConversation(conversationId)
        events.forEach(onEvent)
      },
      signal,
    ),
  conversations: async (q: PageParams) =>
    pageOf(await http.get<ConversationView[] | Page<ConversationView>>('/ai/conversations', q), q),
  /** 会话的消息列表（也接受 {messages: [...]} 的形式） */
  messages: async (id: Id) => {
    const data = await http.get<MessageView[] | { messages?: MessageView[] }>(`/ai/conversations/${id}`)
    return Array.isArray(data) ? data : (data?.messages ?? [])
  },
  removeConversation: (id: Id) => http.delete(`/ai/conversations/${id}`),
  actions: async (q: { status?: ActionStatus } & PageParams) =>
    pageOf(await http.get<ActionView[] | Page<ActionView>>('/ai/actions', q), q),
  confirmAction: (id: Id) =>
    http.post<ActionView>(`/ai/actions/${id}/confirm`, undefined, { timeout: 60_000 }),
  rejectAction: (id: Id) => http.post<ActionView>(`/ai/actions/${id}/reject`),

  // ---------------- 辅助 ----------------
  /** 报文解读：key 只用于解密，不进日志、不发给模型 */
  explainFrame: (frame: string, version?: string, key?: string) =>
    http.post<FrameExplanation>(
      '/ai/explain-frame',
      { frame, version: version || undefined, key: key || undefined },
      { timeout: MODEL_TIMEOUT },
    ),
  diagnose: (dauId: Id) =>
    http.post<DiagnosisResult>(`/ai/diagnose/${dauId}`, undefined, { timeout: MODEL_TIMEOUT }),
  anomaly: (req: AnomalyRequest) => http.post<AnomalyResult>('/ai/anomaly', req, { timeout: MODEL_TIMEOUT }),

  // ---------------- 运维值守 ----------------
  patrolReports: async (q: PageParams) =>
    pageOf(await http.get<PatrolReport[] | Page<PatrolReport>>('/ai/patrol-reports', q), q),
  patrolReport: (id: Id, silent = false) =>
    http.get<PatrolReport>(`/ai/patrol-reports/${id}`, undefined, { silent }),
  runPatrol: () =>
    http.post<PatrolReport | Id | null>('/ai/patrol-reports/run', undefined, { timeout: MODEL_TIMEOUT }),
  confirmFinding: (id: Id, remark?: string) =>
    http.post<PatrolFinding | null>(`/ai/patrol-findings/${id}/confirm`, { remark: remark || undefined }),
  ignoreFinding: (id: Id, remark?: string) =>
    http.post<PatrolFinding | null>(`/ai/patrol-findings/${id}/ignore`, { remark: remark || undefined }),
}
