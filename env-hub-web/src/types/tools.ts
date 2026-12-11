/** 报文工具（/api/v1/tools/**）：解析、组包、CRC、SM4，全部由后端协议库计算 */

/** 校验结论级别 */
export type CheckLevel = 'OK' | 'INFO' | 'WARN' | 'ERROR'

/** 逐段解析的一段 */
export interface ParseSegment {
  name: string
  raw: string
  value?: string | null
  note?: string | null
  level?: CheckLevel | string | null
}

/** 字段明细：包头字段、CP 参数、因子字段 */
export interface ParseField {
  group: 'header' | 'cp' | 'factor' | string
  key: string
  value: string
  meaning?: string | null
}

/** 后端给的错误：文字，或带代码的对象 */
export type ToolError = string | { code?: string; message: string }

export interface ParseResult {
  ok: boolean
  /** 2005 / 2017 / 2025；认不出时为空 */
  version: string | null
  length: { declared: number | null; actual: number | null }
  crc: { declared: string | null; actual: string | null; ok: boolean }
  encrypted: boolean
  /** 填了密钥并解开时的明文（整条报文，或只是 CP 数据区） */
  decrypted?: string | null
  segments: ParseSegment[]
  fields: ParseField[]
  errors: ToolError[]
}

export type BuildVersion = '2005' | '2017' | '2025'

export interface FrameBuildRequest {
  version: BuildVersion
  st: string
  cn: string
  mn: string
  pw: string
  /** 整个 Flag 值（版本位 + A 位 + D 位） */
  flag?: number
  qn?: string
  /** CP 数据区的内容，不含两头的 && */
  cpText?: string
  /** 填了就按 2025 加密 CP */
  key?: string
}

export interface FrameBuildResult {
  frame: string
  length: number | string
  crc: string
  dataSegment: string
}

export interface CrcResult {
  crc: string
  length: number
}

export interface Sm4Result {
  result: string
}
