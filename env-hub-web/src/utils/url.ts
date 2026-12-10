/**
 * 应用根路径。
 *
 * 打包用相对 base（`./`），路由全部是一级路径（`/monitor`、`/alarms`……），
 * 所以当前地址去掉最后一段就是应用根：挂在 `/` 下得到 `/`，挂在 `/env/` 下得到 `/env/`。
 * 接口、媒体、WebSocket 地址都基于它拼，部署在反向代理的子路径下也不用改代码。
 */
export function appBase(): string {
  if (import.meta.env.DEV) return '/'
  const path = window.location.pathname
  return path.slice(0, path.lastIndexOf('/') + 1) || '/'
}

/** 后端相对路径（如 `/api/v1/...`、`/media/live/...`）转成带应用根的路径 */
export function backendUrl(path: string): string {
  if (/^(https?|wss?):\/\//.test(path)) return path
  return appBase() + path.replace(/^\/+/, '')
}

/** 后端相对路径转成 WebSocket 完整地址 */
export function wsUrl(path: string): string {
  if (/^wss?:\/\//.test(path)) return path
  if (/^https?:\/\//.test(path)) return path.replace(/^http/, 'ws')
  const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${window.location.host}${backendUrl(path)}`
}

/** 拼查询串，跳过空值；数组按 `a=1&a=2` 的形式（Spring 能直接绑定成 List） */
export function toQueryString(params: Record<string, unknown>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value == null || value === '') continue
    if (Array.isArray(value)) value.forEach((v) => search.append(key, String(v)))
    else search.append(key, String(value))
  }
  return search.toString()
}
