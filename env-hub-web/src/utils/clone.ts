import { toRaw } from 'vue'

/**
 * 深拷贝普通数据（对象、数组、日期、基本类型），每一层都先 toRaw。
 *
 * 不能直接用 structuredClone：toRaw 只解开最外层，表格行这类响应式对象里嵌套的数组、对象
 * 仍然是 Proxy，structuredClone 会抛 DataCloneError。表单数据都是 JSON 形态，不需要处理 Map、Set、类实例。
 */
export function deepClone<T>(value: T): T {
  const raw = toRaw(value)
  if (raw === null || typeof raw !== 'object') return raw
  if (raw instanceof Date) return new Date(raw.getTime()) as T
  if (Array.isArray(raw)) return raw.map((v) => deepClone(v)) as T
  const out: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(raw)) out[k] = deepClone(v)
  return out as T
}
