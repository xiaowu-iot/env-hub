import type { Id, Instant } from './common'

/** READ_ONLY：站点、数采仪、监测数据、报警；COMMAND：只读 + 下发命令 */
export type OpenScope = 'READ_ONLY' | 'COMMAND'

export interface OpenToken {
  id: Id
  name: string
  tokenPrefix: string
  /** 限定组织（含下级），空表示令牌创建者能看到的全部 */
  orgId: Id | null
  scope: OpenScope
  expiresAt: Instant | null
  ipWhitelist: string | null
  rateLimit: number
  enabled: boolean
  lastUsedAt: Instant | null
  lastUsedIp: string | null
  createdBy: string | null
  remark: string | null
  createdAt: Instant
}

export interface OpenTokenForm {
  name: string
  orgId: Id | null
  scope: OpenScope
  expiresAt: Instant | null
  ipWhitelist: string
  rateLimit: number
  enabled: boolean
  remark: string
}

export interface OpenTokenCreated {
  /** 明文，只返回这一次 */
  token: string
  info: OpenToken
}
