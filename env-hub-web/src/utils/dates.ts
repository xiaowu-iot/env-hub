import dayjs from 'dayjs'
import { t } from '@/locales'
import { lazyArray } from './lazy'

/** 日期范围选择器的快捷选项 */
export const rangeShortcuts = lazyArray(() => [
  { text: t('format.range.today'), value: () => [dayjs().startOf('day').toDate(), new Date()] },
  {
    text: t('format.range.yesterday'),
    value: () => [dayjs().subtract(1, 'day').startOf('day').toDate(), dayjs().startOf('day').toDate()],
  },
  { text: t('format.range.last1h'), value: () => [dayjs().subtract(1, 'hour').toDate(), new Date()] },
  { text: t('format.range.last24h'), value: () => [dayjs().subtract(24, 'hour').toDate(), new Date()] },
  {
    text: t('format.range.last7d'),
    value: () => [dayjs().subtract(7, 'day').startOf('day').toDate(), new Date()],
  },
  {
    text: t('format.range.last30d'),
    value: () => [dayjs().subtract(30, 'day').startOf('day').toDate(), new Date()],
  },
])

export function todayRange(): [Date, Date] {
  return [dayjs().startOf('day').toDate(), new Date()]
}

/** [开始, 结束] → { from, to } ISO 字符串 */
export function rangeParams(range: (Date | string)[] | null | undefined): { from?: string; to?: string } {
  if (!range || range.length !== 2) return {}
  return { from: dayjs(range[0]).toISOString(), to: dayjs(range[1]).toISOString() }
}
