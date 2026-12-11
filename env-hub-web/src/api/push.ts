/** 数据推送：目标、订阅、投递记录、统计（互联模块 push 包，接口照 vehicle-hub 的推送中心） */
import type { Id, Page, PageParams } from '@/types/common'
import type {
  FilterCondition,
  PreviewResult,
  PushDataTypeInfo,
  PushMinuteStat,
  PushOutboxQuery,
  PushOutboxRow,
  PushTargetConfig,
  PushTargetForm,
  PushTargetView,
  PushTemplate,
  PushTestResult,
  SubscriptionForm,
  SubscriptionView,
} from '@/types/push'
import { http } from './http'

/** 启用 / 停用：POST /{id}/enable|disable */
const toggle =
  <T>(base: string) =>
  (id: Id, enabled: boolean) =>
    http.post<T>(`${base}/${id}/${enabled ? 'enable' : 'disable'}`)

export const pushApi = {
  targets: (silent = false) => http.get<PushTargetView[]>('/push/targets', undefined, { silent }),
  createTarget: (form: PushTargetForm) => http.post<PushTargetView>('/push/targets', form),
  updateTarget: (id: Id, form: PushTargetForm) => http.put<PushTargetView>(`/push/targets/${id}`, form),
  removeTarget: (id: Id) => http.delete(`/push/targets/${id}`),
  setTargetEnabled: toggle<PushTargetView>('/push/targets'),
  /** 测试未保存的配置；baseId 为已有目标时，打码的秘密字段用库里的值 */
  testConfig: (config: PushTargetConfig, baseId?: Id) =>
    http.post<PushTestResult>('/push/targets/test', config, { params: { baseId }, timeout: 60_000 }),
  testTarget: (id: Id) =>
    http.post<PushTestResult>(`/push/targets/${id}/test`, undefined, { timeout: 60_000 }),

  dataTypes: () => http.get<PushDataTypeInfo[]>('/push/data-types'),
  subscriptions: (targetId?: Id) => http.get<SubscriptionView[]>('/push/subscriptions', { targetId }),
  createSubscription: (form: SubscriptionForm) => http.post<SubscriptionView>('/push/subscriptions', form),
  updateSubscription: (id: Id, form: SubscriptionForm) =>
    http.put<SubscriptionView>(`/push/subscriptions/${id}`, form),
  removeSubscription: (id: Id) => http.delete(`/push/subscriptions/${id}`),
  setSubscriptionEnabled: toggle<SubscriptionView>('/push/subscriptions'),
  /** 用样例数据走一遍过滤和模板，返回标准报文和实际推出去的报文 */
  preview: (req: {
    eventType: string
    factorCodes: string[]
    filters: FilterCondition[]
    template: PushTemplate | null
  }) => http.post<PreviewResult>('/push/subscriptions/preview', req, { silent: true }),

  outbox: (q: PushOutboxQuery & PageParams) => http.get<Page<PushOutboxRow>>('/push/outbox', q),
  retry: (id: Id) => http.post(`/push/outbox/${id}/retry`),
  /** 把时间段内的失败和死信重新排队 */
  retryRange: (targetId: Id | undefined, from: string, to: string) =>
    http.post<{ count: number }>('/push/outbox/retry', { targetId, from, to }),
  stats: (targetId: Id, from?: string, to?: string) =>
    http.get<PushMinuteStat[]>('/push/stats', { targetId, from, to }, { silent: true }),
}
