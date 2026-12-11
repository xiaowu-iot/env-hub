import type { Id, Instant } from './common'
import type { CommandRecord, LimitType, SiteType } from './ledger'
import type { Alarm } from './alarm'

/** 站点综合状态：正常 / 超标 / 标记异常 / 离线（地图着色、卡片边框） */
export type SiteState = 'OK' | 'OVER' | 'FLAG' | 'OFFLINE'

/** 数据周期 */
export type DataPeriod = 'RTD' | 'MINUTE' | 'HOUR' | 'DAY'

/** 统计数据周期（宽表接口路径用小写） */
export type StatPeriod = 'MINUTE' | 'HOUR' | 'DAY'

export interface LatestQuery {
  siteIds?: Id[]
  siteType?: SiteType | ''
  orgId?: Id | ''
  keyword?: string
}

export interface LatestDau {
  dauId: Id
  mn: string | null
  version: string | null
  encrypted: boolean
  online: boolean
}

export interface LatestFactor {
  factorCode: string
  name: string | null
  unit: string | null
  value: string | null
  zsValue: string | null
  flag: string | null
  overLimit: boolean
  upperLimit: number | null
  lowerLimit: number | null
  limitType: LimitType | null
  dataTime: Instant | null
  dauId: Id | null
}

/** 每站点最新一条数据 */
export interface LatestSite {
  siteId: Id
  siteName: string
  siteType: SiteType
  orgName: string | null
  lng: number | null
  lat: number | null
  online: boolean
  state: SiteState
  lastDataAt: Instant | null
  daus: LatestDau[]
  factors: LatestFactor[]
}

export interface SeriesQuery {
  siteId: Id
  factorCode: string
  period: DataPeriod
  begin: string
  end: string
  zs?: boolean
}

export interface SeriesPoint {
  t: Instant
  v: number | null
  min?: number | null
  max?: number | null
  flag?: string | null
  refill?: boolean
}

export interface SeriesResult {
  unit: string | null
  upperLimit: number | null
  lowerLimit: number | null
  points: SeriesPoint[]
  downsampled?: boolean
}

export interface DataRangeQuery {
  siteId?: Id
  dauId?: Id
  begin: string
  end: string
}

/** 实时数据表一行：values 是 {因子: {字段: 值}}，字段如 Rtd、Flag、ZsRtd */
export interface RtdRow {
  dataTime: Instant
  receivedAt: Instant | null
  dauId: Id
  mn: string | null
  refill: boolean
  values: Record<string, Record<string, string | number | null>>
}

/** 统计数据来源：上传 / 补采提取 */
export type StatSource = 'UPLOAD' | 'FETCH' | string

export interface StatFactorValue {
  min: number | null
  avg: number | null
  max: number | null
  cou: number | null
  zsMin: number | null
  zsAvg: number | null
  zsMax: number | null
  flag: string | null
  eflag: string | null
  refill: boolean
  source: StatSource | null
  revisionCount: number
  /** 站点下有多台数采仪时，这个值来自哪台（后端给了就用，查修改历史要用） */
  dauId?: Id | null
}

/** 分钟 / 小时 / 日宽表：按 data_time 一行 */
export interface StatRow {
  dataTime: Instant
  /** 后端给了就用：这一行来自哪台数采仪 */
  dauId?: Id | null
  receivedAt?: Instant | null
  factors: Record<string, StatFactorValue>
}

export interface StatQuery extends DataRangeQuery {
  factorCodes?: string[]
}

/** 统计值的一次修改（旧值） */
export interface Revision {
  min: number | null
  avg: number | null
  max: number | null
  cou: number | null
  flag: string | null
  source: StatSource | null
  commandId: Id | null
  revisedAt: Instant
}

export interface ExportQuery {
  period: DataPeriod
  siteIds: Id[]
  factorCodes?: string[]
  begin: string
  end: string
  format: 'csv' | 'xlsx'
}

/** 其他数据（运行状态、运行时间、工况等），values 原样 */
export interface OtherDataRow {
  dataTime: Instant
  receivedAt: Instant | null
  values: Record<string, unknown>
}

/** 现场机信息类型（3020 / i 编码分类） */
export type SiteInfoType = 'LOG' | 'STATE' | 'PARAM'

export interface SiteInfoRow {
  dataTime: Instant
  polId: string | null
  infoId: string
  infoName: string | null
  value: string | null
  unit: string | null
}

// ---------------- 首页 ----------------

export interface ArrivalHour {
  hour: number
  rate: number | null
}

export interface OverviewSite {
  id: Id
  name: string
  lng: number | null
  lat: number | null
  state: SiteState
}

export interface DashboardOverview {
  siteCount: number
  dauCount: number
  onlineCount: number
  onlineRate: number | null
  todayArrivalRate: number | null
  arrivalByHour: ArrivalHour[]
  keyExpiringCount: number
  /** 受限用户（只看部分组织）为 null */
  pendingActivationCount: number | null
  unregisteredCount: number | null
  sites: OverviewSite[]
  recentCommands: CommandRecord[]
  /** 未处理（OPEN）的报警数；没有 alarm:view 权限或没有报警模块时为空，下同 */
  openAlarmCount?: number | null
  /** 未处理的报警按级别：{"1": n, "2": n, "3": n} */
  alarmByLevel?: Record<string, number> | null
  /** 最近 10 条报警（字段同报警列表） */
  recentAlarms?: Alarm[] | null
}

// ---------------- 数据完整性、补采 ----------------

/**
 * NONE：已经过去但不用判定的小时（登记之前、停用、没配置因子），后端给 null，接口层转成 NONE。
 * CORRECTED：负值、零值、超量程按 8.1.1 b）修正过（修正后仍有效）。
 */
export type ValidityStatus = 'VALID' | 'CORRECTED' | 'INVALID' | 'MISSING' | 'STOPPED' | 'PENDING' | 'NONE'

export interface ValiditySummary {
  siteId: Id
  siteName: string
  validRate: number | null
  missingHours: number
  invalidHours: number
  stoppedHours: number
  /** 修正过的小时（已含在有效小时里） */
  correctedHours?: number
  validHours?: number
}

export interface ValidityHour {
  hour: number
  /** 这一小时开始的时刻（平台时区换算好的），补采用它 */
  at: Instant
  status: ValidityStatus
  missingFactors: string[]
  invalidFactors: string[]
  /** 这一小时有因子按 8.1.1 修正过（状态可能仍是 VALID） */
  corrected?: boolean
  correctedFactors?: string[]
}

/** 一个小时里各因子的判定（点日历格子看） */
export interface ValidityDetailRow {
  dauId: Id | null
  mn?: string | null
  factorCode: string
  factorName: string | null
  /** 同日历状态；后端给空时按「不判定」显示 */
  status: ValidityStatus | null
  /** 原因代码，显示用 reasonText */
  reason: string | null
  reasonText?: string | null
  originalValue: string | number | null
  correctedValue: string | number | null
  flag: string | null
}

/** 有效传输率的几项计数 */
export interface ValidityRateCounts {
  /** 传输率 = 收到的 / 应传的 */
  transmissionRate: number | null
  /** 有效率 = 有效的（含修正）/ 收到的 */
  validRate: number | null
  /** 传输有效率 = 有效的 / 应传的（页面上显示这个） */
  transmissionValidRate: number | null
  expectedHours: number
  receivedHours: number
  validHours: number
  correctedHours: number
  invalidHours: number
  missingHours: number
  stoppedHours: number
  expectedDays: number
  validDays: number
}

/** 站点一个月的有效传输率（比例都是 0~100，分母为 0 时为空），details 是各因子的同样几项 */
export interface ValidityRate extends ValidityRateCounts {
  siteId?: Id
  month?: string
  /** 日数据有效率 = 有效日数据组 / 应有日数据组 */
  dayValidRate: number | null
  details: (ValidityRateCounts & { factorCode: string; factorName: string | null })[]
}

export interface ValidityDay {
  /** YYYY-MM-DD（平台时区） */
  date: string
  hours: ValidityHour[]
  /** 日数据有效性（75% 规则）：VALID / INVALID / STOPPED / PENDING，没判定为空 */
  status?: 'VALID' | 'INVALID' | 'STOPPED' | 'PENDING' | null
}

export interface ValidityMonth {
  days: ValidityDay[]
}

/** EXPIRED：排队太久（数采仪一直离线或停用）没发出去，可以重试 */
export type BackfillStatus =
  'QUEUED' | 'RUNNING' | 'SUCCESS' | 'NO_DATA' | 'FAILED' | 'TIMEOUT' | 'CANCELLED' | 'EXPIRED'

export interface BackfillTask {
  id: Id
  dauId: Id
  siteId: Id | null
  /** 后端给了就显示 */
  siteName?: string | null
  mn?: string | null
  period: StatPeriod
  beginTime: Instant
  endTime: Instant
  status: BackfillStatus
  commandId: Id | null
  attempts: number
  dataCount: number
  source: 'MANUAL' | 'AUTO'
  createdBy: string | null
  createdAt: Instant
  startedAt: Instant | null
  finishedAt: Instant | null
  error: string | null
}

export interface BackfillQuery {
  siteId?: Id | ''
  dauId?: Id | ''
  status?: BackfillStatus | ''
}

export interface BackfillRequest {
  siteId?: Id
  dauId?: Id
  period: StatPeriod
  hours?: string[]
  ranges?: { begin: string; end: string }[]
}

// ---------------- 排放量（附录 D） ----------------

export type EmissionPeriod = 'HOUR' | 'DAY'

/** 一个因子的排放量：平台按附录 D 算的和设备上报的 Cou 并列，便于核对 */
export interface EmissionFactor {
  calcCou: number | string | null
  reportedCou: number | string | null
  unit: string | null
  /** 时段均值（日为加权平均） */
  avg: number | string | null
  /** D.5 / D.6 / D.7 废水，GAS 废气，FLOW 流量 */
  method: string | null
  /** 有效性：小时同完整性状态，日为 VALID / INVALID / STOPPED */
  status: string | null
  /** 参与计算的水量 / 气量 m³ 及来源（COU 流量累计值 / AVG 平均流量 × 1 小时） */
  volume: number | string | null
  volumeSource: string | null
  /** 设备上报的日均值（只有日） */
  reportedAvg: number | string | null
  /** 参与日计算的小时数（只有日） */
  hours: number | null
  /** 日计算用的是有效小时；false 为当天没有有效小时、用全部数据算的（只有日） */
  fromValidData: boolean | null
  dauId: Id | null
}

export interface EmissionRow {
  dataTime: Instant
  factors: Record<string, EmissionFactor>
}
