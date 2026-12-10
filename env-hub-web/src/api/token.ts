import axios from 'axios'
import type { ApiResult } from '@/types/common'
import type { TokenPair } from '@/types/auth'
import { storage } from '@/utils/storage'
import { backendUrl } from '@/utils/url'

const KEY = 'eh.tokens'

type Listener = () => void

/**
 * 令牌保管：存 localStorage（多个标签页共用一份登录），负责刷新。
 *
 * - 并发请求同时遇到 401 时只刷新一次，其余等同一个 Promise；
 * - 别的标签页刷新后会写回 localStorage，这里每次读最新值，避免拿旧刷新令牌去刷（后端会当成盗用）。
 */
class TokenHolder {
  private refreshing: Promise<boolean> | null = null
  private expiredListeners: Listener[] = []

  current(): TokenPair | null {
    return storage.get<TokenPair | null>(KEY, null)
  }

  accessToken(): string | null {
    return this.current()?.accessToken ?? null
  }

  save(tokens: TokenPair): void {
    storage.set(KEY, tokens)
  }

  clear(): void {
    storage.remove(KEY)
  }

  /** 刷新令牌；成功返回 true。刷新接口直接用 axios，不走业务拦截器，避免递归 */
  refresh(): Promise<boolean> {
    if (this.refreshing) return this.refreshing
    const before = this.current()
    if (!before) return Promise.resolve(false)
    this.refreshing = (async () => {
      try {
        // 另一个标签页刚刷过：直接用它的结果
        const latest = this.current()
        if (latest && latest.accessToken !== before.accessToken) return true
        const resp = await axios.post<ApiResult<TokenPair>>(
          backendUrl('/api/v1/auth/refresh'),
          { refreshToken: before.refreshToken },
          { timeout: 15_000 },
        )
        if (resp.data.code !== 0 || !resp.data.data) return false
        this.save(resp.data.data)
        return true
      } catch {
        return false
      } finally {
        this.refreshing = null
      }
    })()
    return this.refreshing
  }

  /** 刷新失败（刷新令牌过期或被吊销）：通知登录态清理并跳登录页 */
  expired(): void {
    this.clear()
    this.expiredListeners.forEach((fn) => fn())
  }

  onExpired(fn: Listener): void {
    this.expiredListeners.push(fn)
  }
}

export const tokenHolder = new TokenHolder()
