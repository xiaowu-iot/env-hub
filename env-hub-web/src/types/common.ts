/**
 * 通用类型。后端 ID 是雪花 long：超过 2^53 时输出成字符串，小的仍是数字；
 * 前端在解析响应时统一转成字符串（见 utils/json.ts），所以类型上一律是 string。
 */
export type Id = string

/** ISO-8601 时间字符串（UTC，后端 Instant） */
export type Instant = string

export interface ApiResult<T> {
  code: number
  message: string
  data?: T
}

export interface Page<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export interface PageParams {
  page?: number
  size?: number
}

/** 查询参数：值为空的字段不会发给后端 */
export type QueryParams = Record<string, string | number | boolean | string[] | number[] | null | undefined>

/** 坐标系，和后端 CoordinateSystem 一致 */
export type CoordinateSystem = 'WGS84' | 'GCJ02' | 'BD09'

export interface GeoPoint {
  lng: number
  lat: number
}

/** 导入结果 */
export interface ImportResult {
  total: number
  created: number
  updated: number
  failed: number
  errors: { line: number; message: string }[]
}

/** 下拉选项 */
export interface Option<V = string | number> {
  label: string
  value: V
  type?: 'primary' | 'success' | 'warning' | 'danger' | 'info'
}
