import type { SettingItem } from '@/types/setting'
import { http } from './http'

export const settingApi = {
  list: () => http.get<SettingItem[]>('/settings'),
  publicSettings: () => http.get<Record<string, string>>('/settings/public'),
  /** 键值对，值为空字符串表示恢复默认 */
  update: (changes: Record<string, string>) => http.put('/settings', changes),
}
