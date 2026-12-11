import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { authApi } from '@/api/auth'
import { tokenHolder } from '@/api/token'
import type { CurrentUser } from '@/types/auth'

/** 登录态：当前用户和权限点。令牌本身由 tokenHolder 保管。 */
export const useAuthStore = defineStore('auth', () => {
  const user = ref<CurrentUser | null>(null)
  const permissionSet = computed(() => new Set(user.value?.permissions ?? []))

  const loggedIn = computed(() => user.value != null)

  /** 是否拥有权限点；超级管理员拥有全部。传数组表示满足任意一个 */
  function can(permission: string | readonly string[] | undefined): boolean {
    if (!permission) return true
    if (!user.value) return false
    if (user.value.superAdmin) return true
    const list = typeof permission === 'string' ? [permission] : permission
    return list.length === 0 || list.some((p) => permissionSet.value.has(p))
  }

  /**
   * 改全平台共用的配置（推送目标和订阅、转发上级平台和绑定、AI 模型）：除了权限点，还要不受数据范围限制，
   * 目前只有超级管理员。受组织范围限制的管理员只能看本组织相关的部分，后端对写操作一律 403。
   */
  function canGlobal(permission: string | readonly string[]): boolean {
    return user.value?.superAdmin === true && can(permission)
  }

  async function login(username: string, password: string): Promise<void> {
    const result = await authApi.login(username, password)
    tokenHolder.save(result.tokens)
    user.value = result.user
  }

  /** 页面刷新后恢复登录态；没有令牌或已失效返回 false */
  async function restore(): Promise<boolean> {
    if (user.value) return true
    if (!tokenHolder.current()) return false
    try {
      user.value = await authApi.me()
      return true
    } catch {
      return false
    }
  }

  async function logout(): Promise<void> {
    if (tokenHolder.current()) await authApi.logout().catch(() => undefined)
    reset()
  }

  function reset(): void {
    tokenHolder.clear()
    user.value = null
  }

  return { user, loggedIn, can, canGlobal, login, restore, logout, reset }
})
