import type { CurrentUser, LoginResult } from '@/types/auth'
import { http } from './http'

export const authApi = {
  login: (username: string, password: string) =>
    http.post<LoginResult>('/auth/login', { username, password }, { silent: true }),
  logout: () => http.post('/auth/logout', undefined, { silent: true }),
  me: () => http.get<CurrentUser>('/auth/me'),
  changePassword: (oldPassword: string, newPassword: string) =>
    http.put('/auth/password', { oldPassword, newPassword }),
}
