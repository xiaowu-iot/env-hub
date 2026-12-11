import { i18n, t } from '@/locales'
import type { AlarmStatus } from '@/types/alarm'

type Tag = 'primary' | 'success' | 'warning' | 'danger' | 'info'

/** 级别 1 提示、2 一般、3 严重 */
export const ALARM_LEVELS = [1, 2, 3] as const

const LEVEL_TAG: Record<number, Tag> = { 1: 'info', 2: 'warning', 3: 'danger' }

/** 级别的文案和标签色；超出 1~3 的按最近的一档显示 */
export function levelOf(level: number | null | undefined): { label: string; type: Tag } {
  const l = Math.min(3, Math.max(1, Math.round(Number(level) || 1)))
  return { label: t(`alarm.level.${l}`), type: LEVEL_TAG[l] ?? 'info' }
}

export const ALARM_STATUSES: AlarmStatus[] = ['OPEN', 'ACKED', 'CLOSED']

const STATUS_TAG: Record<AlarmStatus, Tag> = { OPEN: 'danger', ACKED: 'warning', CLOSED: 'info' }

export function statusOf(status: AlarmStatus | null | undefined): { label: string; type: Tag } {
  if (!status) return { label: '—', type: 'info' }
  return { label: t(`alarm.status.${status}`), type: STATUS_TAG[status] ?? 'info' }
}

/** 报警类型名：后端给了 typeName 用它，否则按内置类型翻译，都没有就显示编码 */
export function alarmTypeName(type: string | null | undefined, typeName?: string | null): string {
  if (typeName) return typeName
  if (!type) return '—'
  const key = `alarm.type.${type}`
  return i18n.global.te(key) ? t(key) : type
}

/** 值的显示：空值显示破折号 */
export function alarmValue(v: string | number | null | undefined): string {
  return v == null || v === '' ? '—' : String(v)
}
