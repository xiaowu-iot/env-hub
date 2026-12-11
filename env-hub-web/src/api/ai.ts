/** AI 模块接口：状态、模型、日志、MCP 密钥、平台助手对话、报文解读、接入诊断、异常研判、运维值守 */
import type { Id, Page, PageParams } from '@/types/common'
import type {
  ActionStatus,
  ActionView,
  AiStatus,
  AnomalyRequest,
  AnomalyResult,
  CallLogView,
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
  PatrolReportItem,
  ToolLogView,
} from '@/types/ai'
import { postSse } from '@/utils/sse'
import { http } from './http'

/** 模型调用可能要几十秒 */
const MODEL_TIMEOUT = 180_000

const CHAT_EVENTS = new Set(['start', 'text', 'tool_call', 'tool_result', 'confirm', 'error', 'done'])

export const aiApi = {
  status: () => http.get<AiStatus>('/ai/status', undefined, { silent: true }),

  // ---------------- 模型 ----------------
  models: () => http.get<ModelView[]>('/ai/models'),
  model: (id: Id) => http.get<ModelView>(`/ai/models/${id}`),
  createModel: (form: ModelForm) => http.post<ModelView>('/ai/models', form),
  updateModel: (id: Id, form: ModelForm) => http.put<ModelView>(`/ai/models/${id}`, form),
  removeModel: (id: Id) => http.delete(`/ai/models/${id}`),
  testModel: (id: Id) =>
    http.post<ModelTestResult>(`/ai/models/${id}/test`, undefined, { timeout: MODEL_TIMEOUT }),
  setDefault: (id: Id) => http.post<ModelView>(`/ai/models/${id}/default`),

  // ---------------- 日志 ----------------
  callLogs: (q: { purpose?: string; success?: boolean; begin?: string; end?: string } & PageParams) =>
    http.get<Page<CallLogView>>('/ai/call-logs', q),
  toolLogs: (q: { source?: string; tool?: string; begin?: string; end?: string } & PageParams) =>
    http.get<Page<ToolLogView>>('/ai/tool-logs', q),

  // ---------------- MCP 密钥 ----------------
  mcpKeys: () => http.get<McpKeyView[]>('/ai/mcp-keys'),
  createMcpKey: (form: McpKeyForm) => http.post<McpKeyCreated>('/ai/mcp-keys', form),
  removeMcpKey: (id: Id) => http.delete(`/ai/mcp-keys/${id}`),

  // ---------------- 平台助手 ----------------
  /** 流式对话：SSE 的 event 名即事件类型，data 是事件 JSON */
  chat: (
    req: { conversationId?: Id; message: string },
    onEvent: (e: ChatEvent) => void,
    signal?: AbortSignal,
  ) =>
    postSse(
      '/ai/chat',
      req,
      (m) => {
        if (!CHAT_EVENTS.has(m.event)) return
        try {
          onEvent({ type: m.event, ...(JSON.parse(m.data) as object) } as ChatEvent)
        } catch {
          // 解析不了的事件忽略
        }
      },
      signal,
    ),
  conversations: (q: PageParams) => http.get<Page<ConversationView>>('/ai/conversations', q),
  messages: (id: Id) => http.get<MessageView[]>(`/ai/conversations/${id}`),
  removeConversation: (id: Id) => http.delete(`/ai/conversations/${id}`),
  actions: (q: { status?: ActionStatus; tool?: string } & PageParams) =>
    http.get<Page<ActionView>>('/ai/actions', q),
  action: (id: Id) => http.get<ActionView>(`/ai/actions/${id}`),
  /** 当前用户能处理的待确认动作有几个（菜单角标用，出错不弹提示） */
  pendingActionCount: () =>
    http
      .get<Page<ActionView>>('/ai/actions', { status: 'PENDING', page: 1, size: 1 }, { silent: true })
      .then((p) => p.total),
  /** overrides 只能改 editableFields 里的字段 */
  confirmAction: (id: Id, overrides?: Record<string, unknown>) =>
    http.post<ActionView>(`/ai/actions/${id}/confirm`, overrides ? { overrides } : undefined, {
      timeout: 60_000,
    }),
  rejectAction: (id: Id, reason?: string) =>
    http.post<ActionView>(`/ai/actions/${id}/reject`, reason ? { reason } : undefined),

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
  patrolReports: (q: PageParams) => http.get<Page<PatrolReportItem>>('/ai/patrol-reports', q),
  patrolReport: (id: Id) => http.get<PatrolReport>(`/ai/patrol-reports/${id}`),
  /** 立即巡检：跑完返回本次报告 */
  runPatrol: () => http.post<PatrolReport>('/ai/patrol-reports/run', undefined, { timeout: MODEL_TIMEOUT }),
  confirmFinding: (id: Id, remark?: string) =>
    http.post<PatrolFinding>(`/ai/patrol-findings/${id}/confirm`, { remark: remark || undefined }),
  ignoreFinding: (id: Id, remark?: string) =>
    http.post<PatrolFinding>(`/ai/patrol-findings/${id}/ignore`, { remark: remark || undefined }),
}
