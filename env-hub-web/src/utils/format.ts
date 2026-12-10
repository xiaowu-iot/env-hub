import { currentLocale, t } from '@/locales'
import dayjs from 'dayjs'

/** 时间显示：今天只显示时分秒，其他显示完整日期 */
export function formatTime(
  value: string | number | Date | null | undefined,
  pattern = 'YYYY-MM-DD HH:mm:ss',
): string {
  if (value == null || value === '') return '—'
  const d = dayjs(value)
  return d.isValid() ? d.format(pattern) : '—'
}

export function formatRelative(value: string | null | undefined): string {
  if (!value) return '—'
  const seconds = Math.round((Date.now() - Date.parse(value)) / 1000)
  if (seconds < 0) return formatTime(value)
  if (seconds < 60) return t('format.secondsAgo', { n: seconds })
  if (seconds < 3600) return t('format.minutesAgo', { n: Math.floor(seconds / 60) })
  if (seconds < 86400) return t('format.hoursAgo', { n: Math.floor(seconds / 3600) })
  return formatTime(value, 'MM-DD HH:mm')
}

/** 时长：秒 → 「1 小时 5 分」 */
export function formatDuration(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds)) return '—'
  const s = Math.max(0, Math.round(seconds))
  const d = Math.floor(s / 86400)
  const h = Math.floor((s % 86400) / 3600)
  const m = Math.floor((s % 3600) / 60)
  const parts: string[] = []
  if (d) parts.push(t('format.days', { n: d }))
  if (h) parts.push(t('format.hours', { n: h }))
  if (m) parts.push(t('format.minutes', { n: m }))
  if (!parts.length) parts.push(t('format.seconds', { n: s % 60 }))
  return parts.join(' ')
}

/** 倒计时：秒 → mm:ss / hh:mm:ss */
export function formatCountdown(seconds: number): string {
  const s = Math.max(0, Math.floor(seconds))
  const h = Math.floor(s / 3600)
  const mm = String(Math.floor((s % 3600) / 60)).padStart(2, '0')
  const ss = String(s % 60).padStart(2, '0')
  return h ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

export function formatNumber(value: number | null | undefined, digits = 1): string {
  if (value == null || !Number.isFinite(value)) return '—'
  return value.toLocaleString(currentLocale(), { maximumFractionDigits: digits })
}

export function formatBytes(bytes: number | null | undefined): string {
  if (bytes == null) return '—'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let v = bytes
  let i = 0
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024
    i++
  }
  return `${v.toFixed(i === 0 ? 0 : 1)} ${units[i]}`
}

export function formatSpeed(speed: number | null | undefined): string {
  return speed == null ? '—' : `${speed.toFixed(1)} km/h`
}

/** 消息 ID → 0x0200 */
export function hex4(value: number | null | undefined): string {
  return value == null ? '—' : `0x${value.toString(16).toUpperCase().padStart(4, '0')}`
}

/** 十六进制报文按字节加空格 */
export function spacedHex(hex: string): string {
  return hex
    .replace(/\s+/g, '')
    .replace(/(..)(?!$)/g, '$1 ')
    .toUpperCase()
}

/** JSON 美化，解析失败原样返回 */
export function prettyJson(value: unknown): string {
  if (value == null) return ''
  if (typeof value === 'string') {
    try {
      return JSON.stringify(JSON.parse(value), null, 2)
    } catch {
      return value
    }
  }
  return JSON.stringify(value, null, 2)
}

/** 日期范围 → ISO 字符串，给后端 Instant 参数用 */
export function toIso(value: Date | string | number | null | undefined): string | undefined {
  if (value == null || value === '') return undefined
  return dayjs(value).toISOString()
}

/** 远端地址：Java 的 InetSocketAddress 转字符串会带前导斜杠（/1.2.3.4:5678），显示时去掉 */
export function formatAddr(value: string | null | undefined): string {
  return value ? value.replace(/^[^/]*\//, '') || value : '—'
}
