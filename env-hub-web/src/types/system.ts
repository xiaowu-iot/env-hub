import type { Id, Instant } from './common'

export interface OrgNode {
  id: Id
  name: string
  code: string | null
  parentId: Id | null
  sort: number
  contact: string | null
  phone: string | null
  remark: string | null
  children: OrgNode[]
}

export interface OrgForm {
  name: string
  code: string
  parentId: Id | ''
  sort: number
  contact: string
  phone: string
  remark: string
}

export interface UserView {
  id: Id
  username: string
  displayName: string
  phone: string | null
  email: string | null
  orgId: Id
  roleIds: Id[]
  superAdmin: boolean
  enabled: boolean
  locked: boolean
  lastLoginAt: Instant | null
  lastLoginIp: string | null
  createdAt: Instant
  remark: string | null
}

export interface UserForm {
  username: string
  displayName: string
  password: string
  phone: string
  email: string
  orgId: Id | ''
  roleIds: Id[]
  enabled: boolean
  remark: string
}

export interface UserQuery {
  keyword?: string
  orgId?: Id
  enabled?: boolean
}

export interface RoleView {
  id: Id
  code: string
  name: string
  builtin: boolean
  permissions: string[]
  remark: string | null
}

export interface RoleForm {
  code: string
  name: string
  permissions: string[]
  remark: string
}

export interface PermissionView {
  code: string
  name: string
  module: string
}

export interface AuditLog {
  id: Id
  userId: Id | null
  username: string | null
  module: string
  action: string
  target: string | null
  success: boolean
  error: string | null
  durationMs: number
  ip: string | null
  userAgent: string | null
  createdAt: Instant
}

export interface LoginLog {
  id: Id
  userId: Id | null
  username: string
  success: boolean
  reason: string | null
  ip: string | null
  userAgent: string | null
  createdAt: Instant
}

export interface AuditQuery {
  username?: string
  module?: string
  success?: boolean
  from?: string
  to?: string
}
