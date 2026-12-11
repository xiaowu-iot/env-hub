import type { Id, Instant } from './common'

/** 站点类型（排口 / 监测点） */
export type SiteType = 'WASTEWATER' | 'WASTEGAS' | 'AIR' | 'WATER' | 'NOISE' | 'DUST' | 'OTHER'

/** 协议版本：AUTO 以首包识别结果为准 */
export type ProtocolVersion = 'AUTO' | '2005' | '2017' | '2025'

/** 加密要求：2025 默认 REQUIRED */
export type EncryptMode = 'NONE' | 'REQUIRED' | 'OPTIONAL'

export type DauStatus = 'PENDING_ACTIVATION' | 'ACTIVE' | 'DISABLED'

/** 限值类型：原始值 / 折算值 */
export type LimitType = 'RAW' | 'ZS'

export interface SiteQuery {
  keyword?: string
  siteType?: SiteType | ''
  orgId?: Id | ''
}

export interface Site {
  id: Id
  orgId: Id
  orgName: string | null
  name: string
  code: string | null
  siteType: SiteType
  st: string | null
  lng: number | null
  lat: number | null
  address: string | null
  contact: string | null
  /** 列表里只给脱敏后的电话 */
  phoneMasked: string | null
  permitNo: string | null
  outletQr: string | null
  remark: string | null
  dauCount: number
  online: boolean
}

export interface SiteForm {
  orgId: Id | ''
  name: string
  code: string
  siteType: SiteType
  st: string
  lng: number | null
  lat: number | null
  address: string
  contact: string
  /** 编辑时 null 表示不修改（列表只给脱敏电话，前端拿不到原值） */
  phone: string | null
  permitNo: string
  outletQr: string
  remark: string
}

export interface SiteFactor {
  factorCode: string
  factorName: string | null
  unit: string | null
  decimals: number | null
  upperLimit: number | null
  lowerLimit: number | null
  limitType: LimitType
  consecutiveN: number | null
  emission: boolean
  enabled: boolean
}

export interface DauQuery {
  keyword?: string
  siteId?: Id | ''
  version?: ProtocolVersion | ''
  status?: DauStatus | ''
  online?: boolean | ''
}

export interface Dau {
  id: Id
  siteId: Id | null
  siteName: string | null
  mn: string | null
  protocolVersion: ProtocolVersion
  detectedVersion: string | null
  st: string | null
  encryptMode: EncryptMode
  commType: string | null
  timeoutSec: number | null
  retries: number | null
  rtdInterval: number | null
  minInterval: number | null
  hwSn: string | null
  cpuid: string | null
  mac: string | null
  status: DauStatus
  online: boolean
  lastSeen: Instant | null
  remoteAddr: string | null
  keyFingerprint: string | null
  keyExpiresAt: Instant | null
  keyDaysLeft: number | null
  /** 进入到期提醒期（后端按 eh.hj212.key.remind-days 判断） */
  keyExpiring?: boolean
  /** 登记了访问密码（密码本身不返回） */
  hasPassword?: boolean
  autoCreated?: boolean
  activatedAt?: Instant | null
  remark?: string | null
  /** 报文里出现字典之外的因子时：KEEP 保留入库并提示 / DROP 丢弃 */
  unknownFactorPolicy?: UnknownFactorPolicy
  createdAt?: Instant | null
}

export type UnknownFactorPolicy = 'KEEP' | 'DROP'

export interface DauForm {
  siteId: Id | ''
  mn: string
  protocolVersion: ProtocolVersion
  st: string
  encryptMode: EncryptMode
  commType: string
  timeoutSec: number | null
  retries: number | null
  rtdInterval: number | null
  minInterval: number | null
  hwSn: string
  cpuid: string
  mac: string
  /** 只写：编辑时 null 表示不修改 */
  password: string | null
  /** 只写：只在新建时提交（编辑时为 null），之后走登记初始密钥接口 */
  initialKey: string | null
  remark: string
  unknownFactorPolicy: UnknownFactorPolicy
}

export type DauKeyKind = 'INITIAL' | 'CURRENT' | 'PREVIOUS'

/** 密钥信息：永远不含明文 */
export interface DauKey {
  kind: DauKeyKind
  fingerprint: string
  skCreateTime: string | null
  expiresAt: Instant | null
  retiredAt: Instant | null
}

/** 设备状态（eh_device_state） */
export interface DauState {
  online: boolean
  lastSeen: Instant | null
  remoteAddr?: string | null
  protocolVersion?: string | null
  encrypted?: boolean | null
  keyExpiresAt?: Instant | null
  keyDaysLeft?: number | null
  keyExpiring?: boolean
  bootTime?: Instant | null
  connections?: number | null
  connectedAt?: Instant | null
  lastRtdAt?: Instant | null
  lastMinuteAt?: Instant | null
  lastHourAt?: Instant | null
  lastDayAt?: Instant | null
  clockOffsetMs?: number | null
  /** 最近一次收到解不开的密文的时间（密钥不同步） */
  decryptFailedAt?: Instant | null
  /** 最近 10 分钟里有解不开的密文 */
  decryptFailed?: boolean
}

export type FrameDirection = 'UP' | 'DOWN'

/** 内存里最近的报文 */
export interface RecentFrame {
  time: Instant
  direction: FrameDirection
  /** 报文原文；加密的 2025 报文给的是解密后的明文 */
  frame: string
  crcOk: boolean
  decrypted: boolean
  /** 密文用登记的密钥解不开（密钥不同步）：frame 的 CP 里是十六进制密文 */
  decryptFailed?: boolean
  cn: string | null
  /** 连接是否已通过鉴权；false 时这条连接上的帧只作参考（灰显），不代表登记设备 */
  authenticated?: boolean
}

/** 待激活（2025 MN 为空、发了 1001） */
export interface Activation {
  id: Id
  hwSn: string | null
  cpuid: string | null
  mac: string | null
  remoteAddr: string | null
  connectionId: string | null
  firstSeen: Instant | null
  lastSeen: Instant | null
  frameCount: number
  /** 同一硬件序号出现在多条连接上 */
  conflict: boolean
  protocolVersion?: string | null
  online?: boolean
  status?: string | null
  /** 冲突时各连接的明细（后端给了就显示） */
  connections?: ActivationConnection[]
}

export interface ActivationConnection {
  remoteAddr: string | null
  connectionId: string | null
  lastSeen: Instant | null
}

export interface ActivationApprove {
  siteId: Id
  /** 空串表示由平台生成 */
  mn: string
  password: string
  encryptMode: EncryptMode
  initialKey: string
  reactivate: boolean
  checklist: string[]
}

export type PendingStatus = 'NEW' | 'IGNORED' | 'REGISTERED'

/** 未登记设备 */
export interface PendingDevice {
  id: Id
  mn: string | null
  remoteAddr: string | null
  firstSeen: Instant | null
  lastSeen: Instant | null
  frameCount: number
  lastFrame: string | null
  status: PendingStatus
  /** 接入时生效的未登记策略（AUTO_CREATE / PENDING / REJECT） */
  policy?: string | null
}

export interface PendingRegister {
  siteId: Id | ''
  password: string
  encryptMode: EncryptMode
  protocolVersion: ProtocolVersion
}

export interface InstrumentQuery {
  keyword?: string
  dauId?: Id | ''
  siteId?: Id | ''
}

export interface Instrument {
  id: Id
  dauId: Id
  /** 后端顺带返回的显示字段，没有时前端显示 ID */
  mn?: string | null
  siteName?: string | null
  sn: string
  factorCode: string | null
  factorName?: string | null
  vendor: string | null
  model: string | null
  rangeUpper: number | null
  rangeLower: number | null
  installedAt: Instant | null
}

export interface InstrumentForm {
  dauId: Id | ''
  sn: string
  factorCode: string
  vendor: string
  model: string
  rangeUpper: number | null
  rangeLower: number | null
  installedAt: string | null
}

export type FactorVersion = '2025' | '2017'

export interface FactorQuery {
  keyword?: string
  category?: string
  version?: FactorVersion
}

export interface Factor {
  code: string
  category: string
  nameZh: string
  nameEn: string | null
  unit: string | null
  couUnit: string | null
  dataType: string | null
  code2005: string | null
  builtin: boolean
  enabled: boolean
  version: FactorVersion
}

export interface FactorForm {
  code: string
  category: string
  nameZh: string
  nameEn: string
  unit: string
  couUnit: string
  dataType: string
  enabled: boolean
  version: FactorVersion
}

export type CommandStatus =
  'SENT' | 'ACCEPTED' | 'REJECTED' | 'RECEIVING' | 'SUCCESS' | 'FAILED' | 'NO_DATA' | 'TIMEOUT' | 'ERROR'

export type CommandSource = 'WEB' | 'API' | 'AI' | 'AUTO'

export interface CommandRecord {
  id: Id
  dauId: Id
  mn: string | null
  cn: string
  cnName: string | null
  qn: string | null
  status: CommandStatus
  qnRtn: string | number | null
  exeRtn: string | number | null
  attempts: number
  dataCount: number
  source: CommandSource
  operator: string | null
  sentAt: Instant | null
  acceptedAt?: Instant | null
  finishedAt: Instant | null
  error: string | null
  /** 下发参数（密码、密钥已打码） */
  payload?: string | null
}

/** 临时抓包 */
export interface RawCapture {
  id: Id
  dauId: Id
  mn: string | null
  startedAt: Instant
  endsAt: Instant
  maxFrames: number
  frameCount: number
  createdBy: string | null
  active: boolean
}

/** 返回命令编号的操作（换钥、激活） */
export interface CommandRef {
  commandId: Id
}

/** 数采仪抽屉的页签 */
export type DauDrawerTab = 'info' | 'key' | 'frames' | 'commands'
