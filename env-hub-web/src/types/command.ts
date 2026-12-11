import type { Id, Instant } from './common'
import type { CommandRecord, CommandSource, CommandStatus } from './ledger'

/** 命令分组：初始化 / 参数 / 数据 / 控制 */
export type CommandGroup = 'INIT' | 'PARAM' | 'DATA' | 'CONTROL'

export type CommandFieldType = 'NUMBER' | 'TEXT' | 'DATETIME' | 'SELECT' | 'POLID' | 'INFOID' | 'PASSWORD'

export interface CommandFieldOption {
  value: string
  label: string
}

/** 命令表单的一个字段（后端定义，前端只渲染） */
export interface CommandField {
  key: string
  label: string
  type: CommandFieldType
  required: boolean
  min?: number | null
  max?: number | null
  pattern?: string | null
  options?: CommandFieldOption[] | null
  defaultValue?: string | null
  hint?: string | null
}

export interface CommandDef {
  cn: string
  name: string
  group: CommandGroup
  available: boolean
  unavailableReason?: string | null
  /** 要走专用流程的命令（激活、换钥、改密码），不在这里发 */
  dedicated: boolean
  dedicatedHint?: string | null
  fields: CommandField[]
  note?: string | null
}

export interface CommandCatalog {
  version: string | null
  online: boolean
  commands: CommandDef[]
}

export interface CommandSendForm {
  dauId: Id
  cn: string
  params: Record<string, string>
  timeoutSec?: number | null
}

export type CommandEventKind = 'SENT' | 'RESENT' | 'QN_RTN' | 'DATA' | 'EXE_RTN' | 'TIMEOUT' | 'ERROR'

export interface CommandEvent {
  at: Instant
  kind: CommandEventKind
  summary: string | null
  /** 按请求语言生成的说明，有就优先显示 */
  text?: string | null
  data?: unknown
}

/** 命令详情：记录 + 参数 + 站点 + 时间线 */
export interface CommandDetail extends CommandRecord {
  params?: Record<string, unknown> | null
  siteId?: Id | null
  siteName?: string | null
  events?: CommandEvent[]
}

export interface CommandQuery {
  dauId?: Id | ''
  siteId?: Id | ''
  cn?: string
  status?: CommandStatus | ''
  source?: CommandSource | ''
  begin?: string
  end?: string
}
