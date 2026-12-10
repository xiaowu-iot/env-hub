import { http } from './http'
import type { MonitorOverview, MonitorSample } from '@/types/platformMonitor'

/** 平台监控：运行概况和指标曲线（后端 /api/v1/ops） */
export const platformMonitorApi = {
  overview: () => http.get<MonitorOverview>('/ops/overview', undefined, { silent: true }),
  series: (minutes: number) => http.get<MonitorSample[]>('/ops/series', { minutes }, { silent: true }),
}
