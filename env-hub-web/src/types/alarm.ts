import type { Id, Instant } from './common'

// ---------------- 报警 ----------------

/** OPEN 未处理、ACKED 已确认、CLOSED 已关闭；恢复（数据回到正常、重新上线）只标 recoveredAt，不改状态 */
export type AlarmStatus = 'OPEN' | 'ACKED' | 'CLOSED'

/** 内置的报警类型；后端以后加的类型按字符串原样显示 typeName */
export type AlarmType =
  | 'OVER_LIMIT'
  | 'OFFLINE'
  | 'FLAG_ABNORMAL'
  | 'CONSTANT'
  | 'JUMP'
  | 'KEY_EXPIRING'
  | 'FORWARD_DOWN'
  | 'MISSING'

/** 级别 1 提示、2 一般、3 严重 */
export type AlarmLevel = 1 | 2 | 3

export interface Alarm {
  id: Id
  ruleId: Id | null
  ruleName: string | null
  type: string
  typeName: string | null
  level: number
  siteId: Id | null
  siteName: string | null
  dauId: Id | null
  mn: string | null
  factorCode: string | null
  factorName: string | null
  /** 最近一次的值（原样字符串或数字） */
  value: string | number | null
  limitValue: string | number | null
  firstAt: Instant
  lastAt: Instant
  count: number
  status: AlarmStatus
  recoveredAt: Instant | null
  ackBy: string | null
  ackAt: Instant | null
  closeBy: string | null
  closeAt: Instant | null
  /** 最近的处置备注（关闭备注优先） */
  remark: string | null
  ackRemark?: string | null
  closeRemark?: string | null
  /** 和设备无关的报警（转发链路中断）的对象名称 */
  targetName?: string | null
  /** 说明 */
  detail?: string | null
}

export interface AlarmBatchResult {
  acked: number
  skipped: number
}

export interface AlarmQuery {
  status?: AlarmStatus | ''
  type?: string
  level?: number | ''
  siteId?: Id | ''
  dauId?: Id | ''
  begin?: string
  end?: string
}

export interface AlarmTypeCount {
  type: string
  typeName?: string | null
  count: number
}

export interface AlarmLevelCount {
  level: number
  count: number
}

export interface AlarmSiteCount {
  siteId: Id
  siteName: string | null
  count: number
}

/** byLevel 可能是数组，也可能是 {1: n, 2: n, 3: n}，接口层统一成数组 */
export interface AlarmStats {
  /** 时段内产生的报警数、其中未处理的 */
  total?: number
  open?: number
  byType: AlarmTypeCount[]
  byLevel: AlarmLevelCount[]
  bySite: AlarmSiteCount[]
}

// ---------------- 报警规则 ----------------

export type RuleScope = 'ALL' | 'SITE' | 'DAU'

export type RuleParamType = 'NUMBER' | 'SELECT' | 'BOOL' | 'PERIOD'

export interface RuleParamOption {
  value: string
  label: string
}

/** 规则参数的表单定义（后端给，前端只渲染） */
export interface RuleParamDef {
  key: string
  label: string
  type: RuleParamType
  min?: number | null
  max?: number | null
  options?: RuleParamOption[] | null
  defaultValue?: string | number | boolean | string[] | null
  hint?: string | null
  required?: boolean
}

export interface RuleTypeDef {
  type: string
  name: string
  description?: string | null
  params: RuleParamDef[]
}

export type RuleParamValue = number | string | boolean | string[] | null

export interface AlarmRule {
  id: Id
  name: string
  type: string
  scope: RuleScope
  scopeIds: Id[]
  params: Record<string, RuleParamValue>
  level: number
  enabled: boolean
  builtin: boolean
  /** 规则属于哪个组织（建规则的人所在的组织） */
  ownerOrgId?: Id | null
  remark?: string | null
  createdAt?: Instant
  updatedAt?: Instant
}

export interface AlarmRuleForm {
  name: string
  type: string
  scope: RuleScope
  scopeIds: Id[]
  params: Record<string, RuleParamValue>
  level: number
  enabled: boolean
}

// ---------------- 通知 ----------------

export type NotifyChannelType = 'DINGTALK' | 'WECOM' | 'FEISHU' | 'EMAIL' | 'WEBHOOK'

export type ChannelConfig =
  | { type: 'DINGTALK'; webhook: string; secret: string; atMobiles: string[]; atAll: boolean }
  | { type: 'WECOM'; webhook: string; mentionedMobiles: string[] }
  | { type: 'FEISHU'; webhook: string; secret: string }
  | { type: 'EMAIL'; recipients: string[] }
  | { type: 'WEBHOOK'; url: string; secret: string; headers: Record<string, string> }

export interface NotifyChannelView {
  id: Id
  name: string
  channelType: NotifyChannelType
  /** 令牌、加签密钥已打码；修改时原样传回打码值表示不改 */
  config: ChannelConfig
  enabled: boolean
  ownerOrgId: Id
  remark: string | null
  createdAt: Instant
}

export interface NotifyChannelForm {
  name: string
  config: ChannelConfig
  enabled: boolean
  remark: string
}

export interface NotifyPolicyView {
  id: Id
  name: string
  /** 空表示全部类型 */
  alarmTypes: string[]
  minLevel: number
  /** 空表示策略所属组织 */
  orgIds: Id[]
  channelIds: Id[]
  quietStart: string | null
  quietEnd: string | null
  quietBypassLevel: number
  throttleMinutes: number
  titleTemplate: string | null
  contentTemplate: string | null
  /** 报警恢复（数据回到正常、重新上线）时也通知，默认开 */
  notifyRecovered: boolean
  notifyClosed: boolean
  enabled: boolean
  ownerOrgId: Id
  remark: string | null
  createdAt: Instant
}

export interface NotifyPolicyForm {
  name: string
  alarmTypes: string[]
  minLevel: number
  orgIds: Id[]
  channelIds: Id[]
  quietStart: string | null
  quietEnd: string | null
  quietBypassLevel: number
  throttleMinutes: number
  titleTemplate: string
  contentTemplate: string
  /** 报警恢复（数据回到正常、重新上线）时也通知，默认开 */
  notifyRecovered: boolean
  notifyClosed: boolean
  enabled: boolean
  remark: string
}

export type NotifyRecordStatus = 'SUCCESS' | 'FAILED'

export interface NotifyRecord {
  id: Id
  policyId: Id | null
  channelId: Id | null
  channelType: NotifyChannelType | null
  channelName: string | null
  alarmId: Id | null
  siteName: string | null
  mn: string | null
  alarmType: string | null
  title: string | null
  content: string | null
  status: NotifyRecordStatus
  attempts: number
  error: string | null
  sentAt: Instant
}

export interface NotifyRecordQuery {
  channelId?: Id | ''
  policyId?: Id | ''
  alarmId?: Id | ''
  status?: NotifyRecordStatus | ''
  from?: string
  to?: string
}

export interface NotifyTestResult {
  success: boolean
  attempts: number
  error: string | null
}
