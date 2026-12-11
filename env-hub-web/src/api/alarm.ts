/** 报警、报警规则、通知（平台 alarm / notify 包） */
import type { Id, Page, PageParams } from '@/types/common'
import type {
  Alarm,
  AlarmBatchResult,
  AlarmLevelCount,
  AlarmQuery,
  AlarmRule,
  AlarmRuleForm,
  AlarmStats,
  NotifyChannelForm,
  NotifyChannelView,
  NotifyPolicyForm,
  NotifyPolicyView,
  NotifyRecord,
  NotifyRecordQuery,
  NotifyTestResult,
  RuleTypeDef,
} from '@/types/alarm'
import { http, type RequestOptions } from './http'
import { toPage } from './ledger'

type RawStats = Omit<AlarmStats, 'byLevel'> & {
  byLevel?: AlarmLevelCount[] | Record<string, number> | null
}

/** byLevel 数组或 {级别: 数量} 都接受，统一成按级别排序的数组 */
function normalizeStats(raw: RawStats | null | undefined): AlarmStats {
  const byLevel = raw?.byLevel
  const levels: AlarmLevelCount[] = Array.isArray(byLevel)
    ? byLevel
    : Object.entries(byLevel ?? {}).map(([level, count]) => ({ level: Number(level), count: Number(count) }))
  return {
    total: raw?.total,
    open: raw?.open,
    byType: raw?.byType ?? [],
    byLevel: levels.filter((l) => Number.isFinite(l.level)).sort((a, b) => a.level - b.level),
    bySite: raw?.bySite ?? [],
  }
}

export const alarmApi = {
  page: (q: AlarmQuery & PageParams, options?: RequestOptions) =>
    http.get<Page<Alarm>>('/alarms', q, options),
  get: (id: Id) => http.get<Alarm>(`/alarms/${id}`),
  ack: (id: Id, remark: string) => http.post(`/alarms/${id}/ack`, { remark }),
  close: (id: Id, remark: string) => http.post(`/alarms/${id}/close`, { remark }),
  batchAck: (ids: Id[], remark: string) =>
    http.post<AlarmBatchResult | null>('/alarms/batch-ack', { ids, remark }),
  stats: async (q: { begin?: string; end?: string }) =>
    normalizeStats(await http.get<RawStats>('/alarms/stats', q, { silent: true })),
}

export const alarmRuleApi = {
  types: (silent = false) => http.get<RuleTypeDef[]>('/alarm-rules/types', undefined, { silent }),
  page: async (q: { type?: string; keyword?: string; enabled?: boolean } & Required<PageParams>) =>
    toPage(await http.get<Page<AlarmRule> | AlarmRule[]>('/alarm-rules', q), q.page, q.size),
  create: (form: AlarmRuleForm) => http.post<Id>('/alarm-rules', form),
  update: (id: Id, form: AlarmRuleForm) => http.put(`/alarm-rules/${id}`, form),
  remove: (id: Id) => http.delete(`/alarm-rules/${id}`),
}

export const notifyApi = {
  channels: () => http.get<NotifyChannelView[]>('/notify/channels'),
  createChannel: (form: NotifyChannelForm) => http.post<Id>('/notify/channels', form),
  updateChannel: (id: Id, form: NotifyChannelForm) => http.put(`/notify/channels/${id}`, form),
  removeChannel: (id: Id) => http.delete(`/notify/channels/${id}`),
  testChannel: (id: Id) =>
    http.post<NotifyTestResult>(`/notify/channels/${id}/test`, undefined, { timeout: 60_000 }),
  policies: () => http.get<NotifyPolicyView[]>('/notify/policies'),
  createPolicy: (form: NotifyPolicyForm) => http.post<Id>('/notify/policies', form),
  updatePolicy: (id: Id, form: NotifyPolicyForm) => http.put(`/notify/policies/${id}`, form),
  removePolicy: (id: Id) => http.delete(`/notify/policies/${id}`),
  records: (q: NotifyRecordQuery & PageParams) => http.get<Page<NotifyRecord>>('/notify/records', q),
}
