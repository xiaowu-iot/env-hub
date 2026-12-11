import { t } from '@/locales'
import type { ForwardDataType, ForwardLinkStatus, ForwardOutboxStatus } from '@/types/forward'

type Tag = 'primary' | 'success' | 'warning' | 'danger' | 'info'

export const FORWARD_DATA_TYPES: ForwardDataType[] = ['RTD', 'MINUTE', 'HOUR', 'DAY', 'OTHER']

/** 数据类型对应的 CN，表格里一并显示 */
export const DATA_TYPE_CN: Record<ForwardDataType, string> = {
  RTD: '2011',
  MINUTE: '2051',
  HOUR: '2061',
  DAY: '2031',
  OTHER: '',
}

const LINK_TAG: Record<ForwardLinkStatus, Tag> = {
  CONNECTED: 'success',
  CONNECTING: 'warning',
  DOWN: 'danger',
  DISABLED: 'info',
}

export function linkStatusOf(s: ForwardLinkStatus | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`forward.linkStatus.${s}`), type: LINK_TAG[s] ?? 'info' }
}

export const LINK_COLOR: Record<ForwardLinkStatus, string> = {
  CONNECTED: '#16a34a',
  CONNECTING: '#f59e0b',
  DOWN: '#dc2626',
  DISABLED: '#9ca3af',
}

export const OUTBOX_STATUSES: ForwardOutboxStatus[] = ['PENDING', 'FAILED', 'DEAD', 'SENT', 'ACKED']

const OUTBOX_TAG: Record<ForwardOutboxStatus, Tag> = {
  PENDING: 'warning',
  SENT: 'primary',
  ACKED: 'success',
  FAILED: 'danger',
  DEAD: 'danger',
}

export function outboxStatusOf(s: ForwardOutboxStatus | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`forward.outboxStatus.${s}`), type: OUTBOX_TAG[s] ?? 'info' }
}

export const dataTypeName = (d: ForwardDataType | string | null | undefined) =>
  d ? t(`forward.dataType.${d}`) : '—'
