import dayjs from 'dayjs'
import type { DataPeriod, SiteState, ValidityStatus } from '@/types/data'

/** 站点状态色：地图、卡片、图例统一用这几个 */
export const SITE_STATE_COLOR: Record<SiteState, string> = {
  OK: '#16a34a',
  OVER: '#dc2626',
  FLAG: '#f59e0b',
  OFFLINE: '#9ca3af',
}

export const SITE_STATES: SiteState[] = ['OK', 'OVER', 'FLAG', 'OFFLINE']

/** 完整性格子颜色 */
export const VALIDITY_COLOR: Record<ValidityStatus, string> = {
  VALID: '#4cb782',
  INVALID: '#f0a030',
  MISSING: '#e5484d',
  STOPPED: '#a3a7ae',
  PENDING: 'transparent',
}

export const VALIDITY_STATUSES: ValidityStatus[] = ['VALID', 'INVALID', 'MISSING', 'STOPPED', 'PENDING']

/** 曲线查询的时间跨度上限（天），和后端一致 */
export const PERIOD_MAX_DAYS: Record<DataPeriod, number> = {
  RTD: 7,
  MINUTE: 31,
  HOUR: 366,
  DAY: 5 * 366,
}

/** 切换周期时的默认时间段 */
export function defaultRange(period: DataPeriod): [Date, Date] {
  const now = dayjs()
  switch (period) {
    case 'RTD':
      return [now.subtract(1, 'hour').toDate(), now.toDate()]
    case 'MINUTE':
      return [now.startOf('day').toDate(), now.toDate()]
    case 'HOUR':
      return [now.subtract(24, 'hour').startOf('hour').toDate(), now.toDate()]
    default:
      return [now.subtract(30, 'day').startOf('day').toDate(), now.toDate()]
  }
}

/** 时间段是否超过该周期的上限 */
export function rangeTooLong(period: DataPeriod, range: [Date, Date] | null | undefined): boolean {
  if (!range) return false
  return dayjs(range[1]).diff(range[0], 'day', true) > PERIOD_MAX_DAYS[period]
}

/** 数据类型 `N5.2` → 小数位 2；`N4` → 0；识别不了返回 null */
export function decimalsOf(dataType: string | null | undefined): number | null {
  if (!dataType) return null
  const m = /^N\d+(?:\.(\d+))?$/i.exec(dataType.trim())
  if (!m) return null
  return m[1] ? Number(m[1]) : 0
}

/** 监测值显示：给了小数位按小数位，否则最多 4 位小数去掉末尾 0 */
export function formatValue(value: number | string | null | undefined, decimals?: number | null): string {
  if (value == null || value === '') return '—'
  const n = typeof value === 'number' ? value : Number(value)
  if (!Number.isFinite(n)) return String(value)
  if (decimals != null && decimals >= 0) return n.toFixed(Math.min(decimals, 8))
  return String(Number(n.toFixed(4)))
}

/** 数据标记按版本解释：2017、2005 用 2017 的表 8，其余用 2025 的表 10、表 11 */
export function flagTable(version: string | null | undefined): '2017' | '2025' {
  return version === '2017' || version === '2005' ? '2017' : '2025'
}

/** 标记的严重程度：决定徽标颜色 */
export function flagLevel(flag: string | null | undefined): 'ok' | 'warn' | 'bad' | 'info' {
  if (!flag || flag === 'N') return 'ok'
  if (['D', 'T', 'Td', 'Sr'].includes(flag)) return 'bad'
  if (['C', 'M'].includes(flag)) return 'warn'
  return 'info'
}

/** 小时格子 → ISO：date 是平台时区的 YYYY-MM-DD，浏览器按本地时区解释 */
export function hourIso(date: string, hour: number): string {
  return dayjs(`${date} ${String(hour).padStart(2, '0')}:00:00`).toISOString()
}

/** 百分比显示：后端给 0~1 的比例 */
export function formatRate(rate: number | null | undefined, digits = 1): string {
  if (rate == null || !Number.isFinite(rate)) return '—'
  return (rate * 100).toFixed(digits)
}
