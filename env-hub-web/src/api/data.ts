import type { Id, Page, PageParams } from '@/types/common'
import type {
  BackfillQuery,
  BackfillRequest,
  BackfillTask,
  DashboardOverview,
  EmissionPeriod,
  EmissionRow,
  DataRangeQuery,
  ExportQuery,
  LatestQuery,
  LatestSite,
  OtherDataRow,
  Revision,
  RtdRow,
  SeriesQuery,
  SeriesResult,
  SiteInfoRow,
  SiteInfoType,
  StatPeriod,
  StatQuery,
  StatRow,
  ValidityMonth,
  ValidityRate,
  ValidityDetailRow,
  ValiditySummary,
} from '@/types/data'
import type { SiteType } from '@/types/ledger'
import { downloadFile, http } from './http'
import { toPage } from './ledger'

/** 监测数据：最新值、曲线、明细、导出、其他数据、现场机信息 */
export const dataApi = {
  latest: (query: LatestQuery = {}, silent = false) =>
    http.get<LatestSite[]>('/data/latest', query, { silent }),
  series: (query: SeriesQuery) => http.get<SeriesResult>('/data/series', query, { silent: true }),
  rtd: (query: DataRangeQuery & PageParams) => http.get<Page<RtdRow>>('/data/rtd', query),
  stat: (period: StatPeriod, query: StatQuery & PageParams) =>
    http.get<Page<StatRow>>(`/data/${period.toLowerCase()}`, query),
  revisions: (query: { dauId: Id; factorCode: string; period: StatPeriod; dataTime: string }) =>
    http.get<Revision[]>('/data/revisions', query),
  export: (query: ExportQuery) => downloadFile('/data/export', query, `data.${query.format}`),
  other: (cn: string, query: DataRangeQuery & PageParams) =>
    http.get<Page<OtherDataRow>>(`/data/other/${cn}`, query),
  siteInfo: async (
    query: { dauId: Id; type: SiteInfoType; begin?: string; end?: string } & Required<PageParams>,
  ) => toPage(await http.get<Page<SiteInfoRow> | SiteInfoRow[]>('/site-info', query), query.page, query.size),
}

export const dashboardApi = {
  overview: () => http.get<DashboardOverview>('/dashboard/overview', undefined, { silent: true }),
}

export const validityApi = {
  summary: (query: { month: string; siteType?: SiteType | ''; orgId?: Id | '' }) =>
    http.get<ValiditySummary[]>('/validity/summary', query),
  month: async (siteId: Id, month: string) => {
    const m = await http.get<ValidityMonth>('/validity', { siteId, month })
    for (const d of m.days) for (const h of d.hours) h.status = h.status ?? 'NONE'
    return m
  },
  recalc: (siteId: Id, begin: string, end: string) => http.post('/validity/recalc', { siteId, begin, end }),
  /** 一个小时里各因子的判定；hour 是日历里这一小时的起始时刻（后端给的 at） */
  detail: (siteId: Id, hour: string) => http.get<ValidityDetailRow[]>('/validity/detail', { siteId, hour }),
  rate: (siteId: Id, month: string) =>
    http.get<ValidityRate>('/validity/rate', { siteId, month }, { silent: true }),
}

export const backfillApi = {
  create: (form: BackfillRequest) => http.post<Id[]>('/backfill', form),
  tasks: (query: BackfillQuery & PageParams) => http.get<Page<BackfillTask>>('/backfill/tasks', query),
  cancel: (id: Id) => http.post(`/backfill/tasks/${id}/cancel`),
  retry: (id: Id) => http.post(`/backfill/tasks/${id}/retry`),
}

export const emissionApi = {
  page: async (
    query: { siteId: Id; period: EmissionPeriod; begin: string; end: string } & Required<PageParams>,
  ) => toPage(await http.get<Page<EmissionRow> | EmissionRow[]>('/emission', query), query.page, query.size),
}
