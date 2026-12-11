/**
 * 拼 HTML 字符串时用的转义。ECharts tooltip 的 formatter、Leaflet 的 tooltip / popup 都会把字符串当 HTML 写进页面，
 * 设备上报的标记、站点名、因子名这些后端字符串放进去之前必须先转义，否则就是存储型 XSS。
 * 能用文本节点、模板插值（{{ }}）的地方不需要它，Vue 会自己转义。
 */
const ENTITIES: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
}

/** 转义成可以放进 HTML 文本和带引号属性值里的字符串；null / undefined 返回空串。 */
export function escapeHtml(value: unknown): string {
  if (value == null) return ''
  return String(value).replace(/[&<>"']/g, (c) => ENTITIES[c] ?? c)
}

/** 把参数逐个转义，给 i18n 的 t(key, params) 用：文案本身是可信的，参数来自后端。 */
export function escapeParams(params: Record<string, unknown>): Record<string, string> {
  const out: Record<string, string> = {}
  for (const [k, v] of Object.entries(params)) out[k] = escapeHtml(v)
  return out
}
