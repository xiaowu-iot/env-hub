import type { Id, Page, PageParams } from '@/types/common'
import type {
  AuditLog,
  AuditQuery,
  LoginLog,
  OrgForm,
  OrgNode,
  PermissionView,
  RoleForm,
  RoleView,
  UserForm,
  UserQuery,
  UserView,
} from '@/types/system'
import { http } from './http'

export const orgApi = {
  tree: () => http.get<OrgNode[]>('/orgs/tree'),
  create: (form: OrgForm) => http.post<Id>('/orgs', form),
  update: (id: Id, form: OrgForm) => http.put(`/orgs/${id}`, form),
  remove: (id: Id) => http.delete(`/orgs/${id}`),
}

export const userApi = {
  page: (query: UserQuery & PageParams) => http.get<Page<UserView>>('/users', query),
  get: (id: Id) => http.get<UserView>(`/users/${id}`),
  create: (form: UserForm) => http.post<Id>('/users', form),
  update: (id: Id, form: UserForm) => http.put(`/users/${id}`, form),
  resetPassword: (id: Id, password: string) => http.put(`/users/${id}/password`, { password }),
  setEnabled: (id: Id, enabled: boolean) => http.put(`/users/${id}/enabled`, { enabled }),
  unlock: (id: Id) => http.post(`/users/${id}/unlock`),
  remove: (id: Id) => http.delete(`/users/${id}`),
}

export const roleApi = {
  list: () => http.get<RoleView[]>('/roles'),
  permissions: () => http.get<PermissionView[]>('/permissions'),
  create: (form: RoleForm) => http.post<Id>('/roles', form),
  update: (id: Id, form: RoleForm) => http.put(`/roles/${id}`, form),
  remove: (id: Id) => http.delete(`/roles/${id}`),
}

export const auditApi = {
  auditLogs: (query: AuditQuery & PageParams) => http.get<Page<AuditLog>>('/audit-logs', query),
  loginLogs: (query: AuditQuery & PageParams) => http.get<Page<LoginLog>>('/login-logs', query),
}
