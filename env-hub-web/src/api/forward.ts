/** HJ 212 转发：上级平台、绑定、转发队列（互联模块 forward 包） */
import type { Id, Page, PageParams } from '@/types/common'
import type {
  ForwardBinding,
  ForwardBindingForm,
  ForwardOutbox,
  ForwardOutboxDetail,
  ForwardOutboxStatus,
  ForwardReplayForm,
  ForwardSummary,
  ForwardTarget,
  ForwardTargetForm,
  ForwardTestResult,
} from '@/types/forward'
import { http } from './http'

/** 列表接口给数组或分页都接受 */
const itemsOf = <T>(r: T[] | Page<T> | null | undefined): T[] => (Array.isArray(r) ? r : (r?.items ?? []))

export const forwardApi = {
  targets: (silent = false) => http.get<ForwardTarget[]>('/forward/targets', undefined, { silent }),
  createTarget: (form: ForwardTargetForm) => http.post<Id>('/forward/targets', form),
  updateTarget: (id: Id, form: ForwardTargetForm) => http.put(`/forward/targets/${id}`, form),
  removeTarget: (id: Id) => http.delete(`/forward/targets/${id}`),
  /** 连通测试：连上后发一帧心跳或示例数据等应答 */
  test: (id: Id) =>
    http.post<ForwardTestResult>(`/forward/targets/${id}/test`, undefined, { timeout: 60_000 }),
  /** 按时间段从库里补发（只有重组模式支持） */
  replay: (id: Id, form: ForwardReplayForm) =>
    http.post<{ queued: number }>(`/forward/targets/${id}/replay`, form, { timeout: 120_000 }),

  bindings: async (q: { targetId?: Id | ''; dauId?: Id | '' } = {}) =>
    itemsOf(
      await http.get<ForwardBinding[] | Page<ForwardBinding>>('/forward/bindings', {
        ...q,
        page: 1,
        size: 1000,
      }),
    ),
  binding: (id: Id) => http.get<ForwardBinding>(`/forward/bindings/${id}`),
  createBinding: (form: ForwardBindingForm) => http.post<Id>('/forward/bindings', form),
  updateBinding: (id: Id, form: ForwardBindingForm) => http.put(`/forward/bindings/${id}`, form),
  removeBinding: (id: Id) => http.delete(`/forward/bindings/${id}`),

  outbox: (q: { targetId?: Id | ''; dauId?: Id | ''; status?: ForwardOutboxStatus | '' } & PageParams) =>
    http.get<Page<ForwardOutbox>>('/forward/outbox', q),
  /** 一条的详情：待发的数据段明文（访问密码打码） */
  outboxDetail: (id: Id) => http.get<ForwardOutboxDetail>(`/forward/outbox/${id}`),
  retry: (id: Id) => http.post(`/forward/outbox/${id}/retry`),
  /** 队列按状态计数（状态页签上的数字），筛选条件同列表 */
  outboxCounts: (q: { targetId?: Id | ''; dauId?: Id | '' }) =>
    http.get<Partial<Record<ForwardOutboxStatus, number>>>('/forward/outbox/counts', q, { silent: true }),

  summary: () => http.get<ForwardSummary[]>('/forward/summary', undefined, { silent: true }),
}
