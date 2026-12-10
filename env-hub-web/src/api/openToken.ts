/** 开放接口令牌（互联模块 openapi 包） */
import type { Id, Page, PageParams } from '@/types/common'
import type { OpenToken, OpenTokenCreated, OpenTokenForm } from '@/types/openToken'
import { http } from './http'

export const openTokenApi = {
  page: (q: { keyword?: string } & PageParams) => http.get<Page<OpenToken>>('/open-tokens', q),
  create: (form: OpenTokenForm) => http.post<OpenTokenCreated>('/open-tokens', form),
  update: (id: Id, form: OpenTokenForm) => http.put(`/open-tokens/${id}`, form),
  remove: (id: Id) => http.delete(`/open-tokens/${id}`),
  /** 重新生成，旧令牌立即失效 */
  regenerate: (id: Id) => http.post<OpenTokenCreated>(`/open-tokens/${id}/regenerate`),
}
