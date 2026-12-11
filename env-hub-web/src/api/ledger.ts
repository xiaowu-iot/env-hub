import type { Id, Page, PageParams } from '@/types/common'
import type {
  Activation,
  ActivationApprove,
  CommandRecord,
  CommandRef,
  Dau,
  DauForm,
  DauKey,
  DauQuery,
  DauState,
  Factor,
  FactorForm,
  FactorQuery,
  Instrument,
  InstrumentForm,
  InstrumentQuery,
  PendingDevice,
  PendingRegister,
  RawCapture,
  RecentFrame,
  Site,
  SiteFactor,
  SiteForm,
  SiteQuery,
} from '@/types/ledger'
import { http } from './http'

/** 返回命令编号的接口：后端可能直接返回编号，也可能包一层 {commandId} */
type CommandResult = Id | number | CommandRef | null | undefined

export function commandIdOf(result: CommandResult): Id | null {
  if (result == null) return null
  if (typeof result === 'object') return result.commandId == null ? null : String(result.commandId)
  return String(result)
}

/** 列表接口可能分页也可能直接给数组：统一成分页结构，数组时在前端分页 */
export function toPage<T>(result: Page<T> | T[], page = 1, size = 20): Page<T> {
  if (!Array.isArray(result)) return result
  const from = (page - 1) * size
  return { items: result.slice(from, from + size), total: result.length, page, size }
}

export const siteApi = {
  page: (query: SiteQuery & PageParams) => http.get<Page<Site>>('/sites', query),
  get: (id: Id) => http.get<Site & { phone?: string | null }>(`/sites/${id}`),
  create: (form: SiteForm) => http.post<Id>('/sites', form),
  update: (id: Id, form: SiteForm) => http.put(`/sites/${id}`, form),
  remove: (id: Id) => http.delete(`/sites/${id}`),
  factors: (id: Id) => http.get<SiteFactor[]>(`/sites/${id}/factors`),
  saveFactors: (id: Id, factors: SiteFactor[]) => http.put(`/sites/${id}/factors`, factors),
}

export const dauApi = {
  page: (query: DauQuery & PageParams) => http.get<Page<Dau>>('/daus', query),
  get: (id: Id) => http.get<Dau>(`/daus/${id}`),
  create: (form: DauForm) => http.post<Id>('/daus', form),
  update: (id: Id, form: DauForm) => http.put(`/daus/${id}`, form),
  remove: (id: Id) => http.delete(`/daus/${id}`),
  disable: (id: Id) => http.post(`/daus/${id}/disable`),
  enable: (id: Id) => http.post(`/daus/${id}/enable`),
  state: (id: Id) => http.get<DauState>(`/daus/${id}/state`, undefined, { silent: true }),
  frames: (id: Id, limit = 200) => http.get<RecentFrame[]>(`/daus/${id}/frames`, { limit }, { silent: true }),
  keys: (id: Id) => http.get<DauKey[]>(`/daus/${id}/keys`),
  rotateKey: async (id: Id) => commandIdOf(await http.post<CommandResult>(`/daus/${id}/keys/rotate`)),
  resetKey: async (id: Id) => commandIdOf(await http.post<CommandResult>(`/daus/${id}/keys/reset`)),
  setInitialKey: (id: Id, key: string) => http.put(`/daus/${id}/keys/initial`, { key }),
  /** 改访问密码：下发 1072，9012 成功后才更新台账里的密码 */
  changePassword: async (id: Id, newPassword: string) =>
    commandIdOf(await http.post<CommandResult>(`/daus/${id}/password`, { newPassword })),
}

export const activationApi = {
  list: () => http.get<Activation[]>('/activations'),
  approve: async (id: Id, form: ActivationApprove) =>
    commandIdOf(await http.post<CommandResult>(`/activations/${id}/approve`, form, { silent: true })),
  ignore: (id: Id) => http.post(`/activations/${id}/ignore`),
}

export const pendingDeviceApi = {
  list: () => http.get<PendingDevice[]>('/pending-devices'),
  register: (id: Id, form: PendingRegister) => http.post<Id>(`/pending-devices/${id}/register`, form),
  ignore: (id: Id) => http.post(`/pending-devices/${id}/ignore`),
}

export const instrumentApi = {
  page: async (query: InstrumentQuery & Required<PageParams>) =>
    toPage(await http.get<Page<Instrument> | Instrument[]>('/instruments', query), query.page, query.size),
  create: (form: InstrumentForm) => http.post<Id>('/instruments', form),
  update: (id: Id, form: InstrumentForm) => http.put(`/instruments/${id}`, form),
  remove: (id: Id) => http.delete(`/instruments/${id}`),
}

export const factorApi = {
  page: async (query: FactorQuery & Required<PageParams>) =>
    toPage(await http.get<Page<Factor> | Factor[]>('/factors', query), query.page, query.size),
  /** 某一版的全部因子（下拉、名称翻译用） */
  all: async (version: string) => {
    const result = await http.get<Page<Factor> | Factor[]>('/factors', { version, page: 1, size: 2000 })
    return Array.isArray(result) ? result : result.items
  },
  create: (form: FactorForm) => http.post('/factors', form),
  update: (code: string, form: FactorForm) => http.put(`/factors/${encodeURIComponent(code)}`, form),
}

export const commandApi = {
  page: (query: { dauId?: Id } & PageParams) => http.get<Page<CommandRecord>>('/commands', query),
  get: (id: Id) => http.get<CommandRecord>(`/commands/${id}`, undefined, { silent: true }),
}

/** 临时抓包：报文存库，24 小时后清理 */
export const captureApi = {
  start: (dauId: Id, minutes = 10) => http.post<Id>('/raw-captures', { dauId, minutes }),
  list: (dauId: Id) => http.get<RawCapture[]>('/raw-captures', { dauId }, { silent: true }),
  frames: (id: Id) => http.get<RecentFrame[]>(`/raw-captures/${id}/frames`, undefined, { silent: true }),
}
