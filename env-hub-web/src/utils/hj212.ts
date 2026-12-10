/**
 * HJ 212 前端小工具：报文拆段、长度和 CRC、编码表、台账字段校验。
 * 只做显示和输入检查，接入层的解析以后端协议库为准。
 */
import type { SiteType } from '@/types/ledger'

/** 表 7 系统编码（2025），91 是系统交互，不作为站点的系统编码 */
// prettier-ignore
export const ST_CODES = [
  '21', '22', '23', '24', '25', '26', '27', '28',
  '31', '32', '33', '34', '35', '36', '37', '38', '39', '41', '42', '43', '44', '45',
  '51', '52',
  '71', '72', '73', '74', '75', '76', '77', '78', '79',
]

/** 系统交互（应答类报文用） */
export const ST_INTERACTION = '91'

/** 每种站点类型推荐的系统编码，第一个是缺省值 */
export const SITE_TYPE_ST: Record<SiteType, string[]> = {
  WASTEWATER: ['32', '43', '33', '34'],
  WASTEGAS: ['31', '42', '27', '51'],
  AIR: ['22', '27'],
  WATER: ['21', '24', '26', '28'],
  NOISE: ['23', '36', '37'],
  DUST: ['39', '22'],
  OTHER: [],
}

export const SITE_TYPES: SiteType[] = ['WASTEWATER', 'WASTEGAS', 'AIR', 'WATER', 'NOISE', 'DUST', 'OTHER']

/** 表 1 通信类型和缺省超时（秒）、重发次数 */
export const COMM_TYPES: { value: string; timeout: number; retries: number }[] = [
  { value: 'GPRS', timeout: 10, retries: 3 },
  { value: 'CDMA', timeout: 10, retries: 3 },
  { value: 'ADSL', timeout: 5, retries: 3 },
  { value: 'WCDMA', timeout: 10, retries: 3 },
  { value: 'TD-SCDMA', timeout: 10, retries: 3 },
  { value: 'CDMA2000', timeout: 10, retries: 3 },
  { value: 'PLC', timeout: 10, retries: 3 },
  { value: 'TD-LTE', timeout: 10, retries: 3 },
  { value: 'FDD-LTE', timeout: 10, retries: 3 },
  { value: 'WiMAX', timeout: 10, retries: 3 },
  { value: 'NB-IoT', timeout: 30, retries: 5 },
]

/** 分钟数据间隔可选值（分钟，能整除 60） */
export const MIN_INTERVALS = [1, 2, 3, 4, 5, 6, 10, 12, 15, 20, 30]

/** 密钥：16 位 0~9、a~z、A~Z */
export const KEY_PATTERN = /^[0-9a-zA-Z]{16}$/

/** MN：数字和字母，最长 24 位（2017 / 2025 为 24 位，2005 为 14 位） */
export const MN_PATTERN = /^[0-9A-Za-z]{1,24}$/

const KEY_CHARS = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ'

function randomString(length: number, chars: string): string {
  const bytes = new Uint8Array(length)
  crypto.getRandomValues(bytes)
  return Array.from(bytes, (b) => chars[b % chars.length]).join('')
}

/** 随机 16 位初始密钥 */
export function randomKey(): string {
  return randomString(16, KEY_CHARS)
}

/** 随机 24 位入网编码（0~9、A~F） */
export function randomMn(): string {
  return randomString(24, '0123456789ABCDEF')
}

// ---------------- 报文 ----------------

export function utf8Length(text: string): number {
  return new TextEncoder().encode(text).length
}

/** HJ 212 CRC：对数据段逐字节计算，结果 4 位大写十六进制 */
export function crc212(data: string): string {
  let crc = 0xffff
  for (const b of new TextEncoder().encode(data)) {
    crc = (crc >> 8) ^ b
    for (let i = 0; i < 8; i++) {
      const lsb = crc & 1
      crc >>= 1
      if (lsb) crc ^= 0xa001
    }
  }
  return crc.toString(16).toUpperCase().padStart(4, '0')
}

/** Flag 里的版本位：0 = 2005、1 = 2017、2 = 2025 */
export type FrameVersion = '2005' | '2017' | '2025' | 'unknown'

export interface CpItem {
  key: string
  value: string
}

export interface ParsedFrame {
  raw: string
  /** 结构错误：不以 ## 开头、太短 */
  error?: 'noHeader' | 'tooShort'
  lenDecl: string
  lenActual: number
  lenOk: boolean
  /** 数据段：QN… 到 CP 结束 */
  data: string
  crc: string
  crcCalc: string
  crcOk: boolean
  tail: 'crlf' | 'lf' | 'none'
  /** CP 之前的字段，按出现顺序 */
  fields: [string, string][]
  header: Record<string, string>
  /** CP= 后面的原文（含 &&） */
  cp: string
  hasCp: boolean
  cpOk: boolean
  /** CP 数据区：按 ; 分组，组内按 , 分项 */
  cpGroups: CpItem[][]
  flag: number | null
  version: FrameVersion
  /** A 位：有没有分包 */
  split: boolean
  /** D 位：要不要应答 */
  ack: boolean
}

/** 密钥字段不显示原文（6.4.3 f：不以明文显示密钥）；新访问密码同样不显示 */
export const SECRET_FIELDS = new Set(['NewSK', 'NewPW'])

export function maskSecret(key: string, value: string): string {
  return SECRET_FIELDS.has(key) && value ? '*'.repeat(value.length) : value
}

/** 后端打过码的字段：访问密码 PW（没有密钥管理权限时）、新密钥 NewSK、新密码 NewPW，值全是星号 */
const MASKED_FIELD = /(?:^|[;&])(?:PW|NewPW|NewSK)=\*+(?=[;&]|$)/

/** 访问密码是不是被打了码（全是星号） */
export function isMaskedValue(value: string | undefined): boolean {
  return !!value && /^\*+$/.test(value)
}

/**
 * 报文里有没有后端打过码的字段。打码改了数据段，本地算出的长度和 CRC 对不上原报文，
 * 这时以接入层的校验结果为准
 */
export function hasMaskedSecret(frame: string): boolean {
  return MASKED_FIELD.test(frame)
}

function parseItems(text: string): [string, string][] {
  return text
    .split(';')
    .filter(Boolean)
    .map((kv) => {
      const i = kv.indexOf('=')
      return i < 0 ? [kv, ''] : [kv.slice(0, i), kv.slice(i + 1)]
    })
}

/** 拆一条报文。数据段解析不依赖长度声明，长度、CRC 不对也照样拆，方便排查 */
export function parseFrame(input: string): ParsedFrame {
  let text = input.replace(/\\r\\n/g, '\r\n').replace(/^\s+/, '')
  const tail: ParsedFrame['tail'] = /\r\n$/.test(text) ? 'crlf' : /\n$/.test(text) ? 'lf' : 'none'
  text = text.replace(/\s+$/, '')
  const empty: ParsedFrame = {
    raw: text,
    lenDecl: '',
    lenActual: 0,
    lenOk: false,
    data: '',
    crc: '',
    crcCalc: '',
    crcOk: false,
    tail,
    fields: [],
    header: {},
    cp: '',
    hasCp: false,
    cpOk: false,
    cpGroups: [],
    flag: null,
    version: 'unknown',
    split: false,
    ack: false,
  }
  if (!text.startsWith('##')) return { ...empty, error: 'noHeader' }
  if (text.length < 10) return { ...empty, error: 'tooShort' }

  const lenDecl = text.slice(2, 6)
  const rest = text.slice(6)
  const crc = rest.slice(-4)
  const data = rest.slice(0, -4)
  const lenActual = utf8Length(data)
  const crcCalc = crc212(data)

  const cpAt = data.indexOf('CP=')
  const head = cpAt >= 0 ? data.slice(0, cpAt) : data
  const cp = cpAt >= 0 ? data.slice(cpAt + 3) : ''
  const fields = parseItems(head)
  const header = Object.fromEntries(fields)

  const inner = cp.replace(/^&&/, '').replace(/&&$/, '')
  const cpGroups = inner
    .split(';')
    .filter(Boolean)
    .map((group) =>
      group
        .split(',')
        .filter(Boolean)
        .map((kv) => {
          const i = kv.indexOf('=')
          return i < 0 ? { key: kv, value: '' } : { key: kv.slice(0, i), value: kv.slice(i + 1) }
        }),
    )

  const flagText = header.Flag
  const flag = flagText != null && /^\d+$/.test(flagText) ? Number(flagText) : null
  const verBits = flag == null ? 0 : flag >> 2
  const version: FrameVersion =
    flag == null
      ? '2005'
      : verBits === 2
        ? '2025'
        : verBits === 1
          ? '2017'
          : verBits === 0
            ? '2005'
            : 'unknown'

  return {
    raw: text,
    lenDecl,
    lenActual,
    lenOk: Number.parseInt(lenDecl, 10) === lenActual,
    data,
    crc,
    crcCalc,
    crcOk: crcCalc === crc.toUpperCase(),
    tail,
    fields,
    header,
    cp,
    hasCp: cpAt >= 0,
    cpOk: /^&&[\s\S]*&&$/.test(cp),
    cpGroups,
    flag,
    version,
    split: flag != null && ((flag >> 1) & 1) === 1,
    ack: flag != null && (flag & 1) === 1,
  }
}

/** 组一条完整报文（mock、测试用） */
export function buildFrame(data: string): string {
  return `##${String(utf8Length(data)).padStart(4, '0')}${data}${crc212(data)}\r\n`
}

/** 2017 / 2025 时间格式 YYYYMMDDhhmmss[zzz] → 可读 */
export function formatHjTime(value: string): string {
  if (!/^\d{14,17}$/.test(value)) return value
  const ms = value.length > 14 ? `.${value.slice(14)}` : ''
  return `${value.slice(0, 4)}-${value.slice(4, 6)}-${value.slice(6, 8)} ${value.slice(8, 10)}:${value.slice(10, 12)}:${value.slice(12, 14)}${ms}`
}

// ---------------- 监测设备唯一标识（表 6） ----------------

export interface InstrumentSnCheck {
  /** 长度 24、字符为数字和大写字母 */
  valid: boolean
  /** 前 13 位：厂商识别代码 + 产品类别代码 + 校验位 */
  prefix: string
  /** 后 11 位：产品序列号 */
  serial: string
  /** 前 13 位是不是纯数字（EAN-13） */
  numeric: boolean
  /** EAN-13 应有的校验位；前 12 位不是数字时为 null */
  expectedCheck: number | null
  checkOk: boolean
}

/**
 * 表 6：厂商识别代码（7~10）+ 产品类别代码（2~5）+ 校验位（1）+ 产品序列号（11），共 24 位。
 * 前 13 位默认是 EAN-13 编码，校验位按 EAN-13 算；没有 EAN-13 编码的由上位机赋码，所以校验位不对只提示、不拦。
 * 字符集原文写 0~9、A~F，但原文示例的序列号里有 G，这里放宽到数字和大写字母。
 */
export function checkInstrumentSn(input: string): InstrumentSnCheck {
  const sn = input.trim()
  const prefix = sn.slice(0, 13)
  const serial = sn.slice(13)
  const valid = /^[0-9A-Z]{24}$/.test(sn)
  const numeric = /^\d{13}$/.test(prefix)
  let expectedCheck: number | null = null
  if (/^\d{12}/.test(prefix)) {
    let sum = 0
    for (let i = 0; i < 12; i++) sum += Number(prefix[i]) * (i % 2 === 0 ? 1 : 3)
    expectedCheck = (10 - (sum % 10)) % 10
  }
  return {
    valid,
    prefix,
    serial,
    numeric,
    expectedCheck,
    checkOk: numeric && expectedCheck === Number(prefix[12]),
  }
}
