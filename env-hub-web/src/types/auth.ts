import type { Id, Instant } from './common'

export interface TokenPair {
  accessToken: string
  accessTokenExpiresAt: Instant
  refreshToken: string
  refreshTokenExpiresAt: Instant
  tokenType: string
}

export interface CurrentUser {
  id: Id
  username: string
  displayName: string
  orgId: Id
  orgName: string | null
  superAdmin: boolean
  permissions: string[]
}

export interface LoginResult {
  tokens: TokenPair
  user: CurrentUser
}
