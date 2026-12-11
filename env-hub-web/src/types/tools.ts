/** 报文工具（/api/v1/tools/**）：解析、组包、CRC、SM4，全部由后端协议库计算 */

/** 校验结论级别 */
export type CheckLevel = 'OK' | 'WARN' | 'ERROR'

/** 逐段解析的一段 */
export interface ParseSegment {
  /** 段的代号：head、len、QN、ST、CN、PW、MN、Flag、PNUM、PNO、RF、CP、crc、tail */
  key: string
  /** 段名（按当前语言） */
  name: string
  raw: string
  value?: string | null
  note?: string | null
  level: CheckLevel
}

/** 字段明细：包头字段、CP 参数、因子字段 */
export interface ParseField {
  group: 'header' | 'cp' | 'factor' | string
  key: string
  value: string
  meaning?: string | null
}

export interface ParseResult {
  ok: boolean
  /** 2005 / 2017 / 2025；Flag 里是更新的版本号时为 unknown(n)；数据段拆不开时为空 */
  version: string | null
  /** declared 不是 4 位数字时为空；actual 是数据段的 UTF-8 字节数 */
  length: { declared: number | null; actual: number }
  /** 密文没给密钥时算不了，actual、ok 为空 */
  crc: { declared: string | null; actual: string | null; ok: boolean | null }
  encrypted: boolean
  /** 用密钥解开后的整帧明文（带包尾），没有解密为空 */
  decrypted: string | null
  segments: ParseSegment[]
  fields: ParseField[]
  /** 错误级的问题（文字已按当前语言） */
  errors: string[]
  /** 警告级的问题：宽进收下的不规范写法、缺包尾、需要密钥才能核对等 */
  warnings: string[]
}

export type BuildVersion = '2005' | '2017' | '2025'

export interface FrameBuildRequest {
  version: BuildVersion
  st: string
  cn: string
  mn: string
  pw: string
  /** 整个 Flag 值（版本位 + A 位 + D 位）；不填按版本要求应答（2017 为 5、2025 为 9） */
  flag?: number
  qn?: string
  /** CP 数据区的内容（带不带两头的 && 都行） */
  cpText?: string
  /** 填了就按 2025 加密 CP（只有 2025 能填） */
  key?: string
}

export interface FrameBuildResult {
  /** 整帧（带包尾）；加密时 CP 里的密文用十六进制显示，实际发出的字节见 frameHex */
  frame: string
  /** 数据段长度（UTF-8 字节，按明文） */
  length: number
  /** CRC（按明文） */
  crc: string
  /** 明文数据段 */
  dataSegment: string
  encrypted: boolean
  frameHex: string | null
  /** 提示：超过 1024 字节、CP 写法不规范等 */
  warnings: string[]
}

export interface CrcResult {
  crc: string
  length: number
}

export interface Sm4Result {
  /** 加密：密文十六进制（输入是整条报文时是 CP 换成密文的报文）；解密：明文文本（不是可读文本时为空） */
  result: string | null
  /** 解密得到的明文的十六进制，加密时为空 */
  hex: string | null
  /** 长度不是 16 的整数倍、解出来不是可读文本这类提示 */
  hint: string | null
}
