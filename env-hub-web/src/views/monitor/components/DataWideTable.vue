<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dataApi } from '@/api/data'
import { useTable } from '@/composables/useTable'
import type { Id, Page } from '@/types/common'
import type { DataPeriod, Revision, RtdRow, StatFactorValue, StatPeriod, StatRow } from '@/types/data'
import { formatValue } from '@/utils/data'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import FactorValue from '@/components/data/FactorValue.vue'
import FlagBadge from '@/components/data/FlagBadge.vue'
import type { FactorOption } from '../site/siteFactors'

/**
 * 一个站点的数据宽表：按数据时间一行、每个因子一列（实时取 Rtd，统计取 Avg），带标记、补采、补传；
 * 统计值被改过的显示修改次数，点开看修改历史。分页按时间点。站点详情「数据表」和历史数据页共用。
 */
const props = defineProps<{
  siteId: Id
  period: DataPeriod
  range: [Date, Date]
  factors: FactorOption[]
  version: string | null
  /** 只看带非 N 标记的行（当前页内过滤） */
  onlyAbnormal?: boolean
  /** 行里没带数采仪时，查修改历史用这台 */
  dauId?: Id | null
}>()
const { t } = useI18n()

type Row = (RtdRow | StatRow) & { kind: 'rtd' | 'stat' }

const table = useTable<Row, object>(
  async (q) => {
    const [begin, end] = props.range.map((d) => d.toISOString()) as [string, string]
    const base = { siteId: props.siteId, begin, end, page: q.page, size: q.size }
    if (props.period === 'RTD') {
      const page = await dataApi.rtd(base)
      return { ...page, items: page.items.map((r) => ({ ...r, kind: 'rtd' as const })) } as Page<Row>
    }
    const codes = props.factors.map((f) => f.code)
    const page = await dataApi.stat(props.period, { ...base, factorCodes: codes.length ? codes : undefined })
    return { ...page, items: page.items.map((r) => ({ ...r, kind: 'stat' as const })) } as Page<Row>
  },
  {},
  { immediate: false, pageSize: 50 },
)

watch(
  () =>
    `${props.siteId}|${props.period}|${props.range.map((d) => +d).join('-')}|${props.factors.map((f) => f.code).join(',')}`,
  () => void table.search(),
  { immediate: true },
)

/** 列：给了因子就按因子，否则按这一页数据里出现的 */
const columns = computed<FactorOption[]>(() => {
  if (props.factors.length) return props.factors
  const codes = new Set<string>()
  for (const r of table.rows)
    Object.keys(r.kind === 'rtd' ? (r as RtdRow).values : (r as StatRow).factors).forEach((c) => codes.add(c))
  return [...codes].map((code) => ({
    code,
    name: code,
    unit: null,
    upperLimit: null,
    lowerLimit: null,
    limitType: null,
    decimals: null,
  }))
})

const rtdCell = (r: Row, code: string) => (r as RtdRow).values?.[code] ?? null
const statCell = (r: Row, code: string): StatFactorValue | null => (r as StatRow).factors?.[code] ?? null

function cellFlag(r: Row, code: string): string | null {
  if (r.kind === 'rtd') {
    const v = rtdCell(r, code)?.Flag
    return v == null ? null : String(v)
  }
  return statCell(r, code)?.flag ?? null
}

function cellValue(r: Row, code: string): number | string | null {
  if (r.kind === 'rtd') {
    const v = rtdCell(r, code)?.Rtd
    return v == null ? null : v
  }
  return statCell(r, code)?.avg ?? null
}

function isOver(f: FactorOption, value: number | string | null, flag: string | null): boolean {
  if (value == null || (flag && flag !== 'N')) return false
  const n = Number(value)
  return (f.upperLimit != null && n > f.upperLimit) || (f.lowerLimit != null && n < f.lowerLimit)
}

const rows = computed(() =>
  props.onlyAbnormal
    ? table.rows.filter((r) =>
        columns.value.some((c) => {
          const f = cellFlag(r, c.code)
          return !!f && f !== 'N'
        }),
      )
    : table.rows,
)

const fetched = (r: Row) =>
  r.kind === 'stat' && Object.values((r as StatRow).factors ?? {}).some((v) => v.source === 'FETCH')
const refilled = (r: Row) =>
  r.kind === 'rtd' ? (r as RtdRow).refill : Object.values((r as StatRow).factors ?? {}).some((v) => v.refill)

// ---------------- 修改历史 ----------------
const revVisible = ref(false)
const revLoading = ref(false)
const revisions = shallowRef<Revision[]>([])
const revTitle = ref('')
const revCurrent = shallowRef<StatFactorValue | null>(null)

async function showRevisions(r: Row, f: FactorOption) {
  const v = statCell(r, f.code)
  const dauId = v?.dauId ?? (r as StatRow).dauId ?? props.dauId
  if (!v || !dauId || props.period === 'RTD') return
  revTitle.value = t('monitor.data.revisionTitle', {
    factor: f.name,
    time: formatTime(r.dataTime, props.period === 'DAY' ? 'YYYY-MM-DD' : 'YYYY-MM-DD HH:mm'),
  })
  revCurrent.value = v
  revisions.value = []
  revVisible.value = true
  revLoading.value = true
  try {
    revisions.value = await dataApi.revisions({
      dauId,
      factorCode: f.code,
      period: props.period as StatPeriod,
      dataTime: r.dataTime,
    })
  } catch {
    revisions.value = []
  } finally {
    revLoading.value = false
  }
}

const timePattern = computed(() =>
  props.period === 'DAY' ? 'YYYY-MM-DD' : props.period === 'RTD' ? 'YYYY-MM-DD HH:mm:ss' : 'YYYY-MM-DD HH:mm',
)
const sourceLabel = (s: string | null) =>
  s === 'FETCH' ? t('monitor.data.sourceFetch') : s ? t('monitor.data.sourceUpload') : '—'

defineExpose({ reload: () => table.load() })
</script>

<template>
  <div class="wide">
    <el-table v-loading="table.loading" :data="rows" size="small" border class="wide__table">
      <el-table-column :label="t('monitor.data.dataTime')" width="150" fixed="left">
        <template #default="{ row }">
          <span class="mono">{{ formatTime(row.dataTime, timePattern) }}</span>
        </template>
      </el-table-column>
      <el-table-column v-for="f in columns" :key="f.code" align="right" min-width="118">
        <template #header>
          <div class="wide__h">
            {{ f.name }}
            <span class="wide__field">{{ period === 'RTD' ? 'Rtd' : 'Avg' }}</span>
          </div>
          <div class="muted wide__unit">{{ f.unit ?? f.code }}</div>
        </template>
        <template #default="{ row }">
          <span class="wide__cell">
            <FactorValue
              :value="cellValue(row as Row, f.code)"
              :code="f.code"
              :decimals="f.decimals"
              :flag="cellFlag(row as Row, f.code)"
              :over="isOver(f, cellValue(row as Row, f.code), cellFlag(row as Row, f.code))"
              :version="version"
              :upper-limit="f.upperLimit"
              :lower-limit="f.lowerLimit"
              size="small"
              show-flag="never"
            />
            <FlagBadge
              v-if="cellFlag(row as Row, f.code) && cellFlag(row as Row, f.code) !== 'N'"
              :flag="cellFlag(row as Row, f.code)"
              :version="version"
            />
            <el-tooltip
              v-if="(statCell(row as Row, f.code)?.revisionCount ?? 0) > 0"
              :content="t('monitor.data.revisionTip')"
              placement="top"
            >
              <el-link
                type="warning"
                underline="never"
                class="wide__rev"
                @click="showRevisions(row as Row, f)"
              >
                ×{{ statCell(row as Row, f.code)?.revisionCount }}
              </el-link>
            </el-tooltip>
          </span>
        </template>
      </el-table-column>
      <el-table-column v-if="period !== 'RTD'" :label="t('monitor.data.source')" width="80">
        <template #default="{ row }">
          <el-tag v-if="fetched(row as Row)" size="small" type="primary">
            {{ t('monitor.data.sourceFetch') }}
          </el-tag>
          <span v-else class="muted">{{ t('monitor.data.sourceUpload') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.data.refill')" width="80">
        <template #default="{ row }">
          <el-tag v-if="refilled(row as Row)" size="small" type="warning">RF=1</el-tag>
          <span v-else class="muted">—</span>
        </template>
      </el-table-column>
      <el-table-column v-if="period === 'RTD'" :label="t('monitor.data.receivedAt')" width="140">
        <template #default="{ row }">
          <span class="mono muted">{{ formatTime(row.receivedAt, 'MM-DD HH:mm:ss') }}</span>
        </template>
      </el-table-column>
    </el-table>
    <TablePager :table="table" :sizes="[50, 100, 200]" />

    <el-dialog v-model="revVisible" :title="revTitle" width="680px">
      <div v-if="revCurrent" class="wide__current">
        {{ t('monitor.data.revisionCurrent') }}
        <b class="mono">{{ formatValue(revCurrent.avg) }}</b>
        <FlagBadge :flag="revCurrent.flag" :version="version" />
        <span class="muted">{{ sourceLabel(revCurrent.source) }}</span>
      </div>
      <el-table v-loading="revLoading" :data="revisions" size="small">
        <el-table-column :label="t('monitor.data.revisedAt')" width="160">
          <template #default="{ row }">
            <span class="mono">{{ formatTime(row.revisedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="Min / Avg / Max" min-width="180">
          <template #default="{ row }">
            <span class="mono">
              {{ formatValue(row.min) }} /
              <b>{{ formatValue(row.avg) }}</b>
              / {{ formatValue(row.max) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="Cou" width="90" align="right">
          <template #default="{ row }">
            <span class="mono">{{ formatValue(row.cou) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.data.flag')" width="70">
          <template #default="{ row }"><FlagBadge :flag="row.flag" :version="version" /></template>
        </el-table-column>
        <el-table-column :label="t('monitor.data.source')" width="110">
          <template #default="{ row }">
            {{ sourceLabel(row.source) }}
            <span v-if="row.commandId" class="muted mono">#{{ row.commandId }}</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="muted wide__note">{{ t('monitor.data.revisionNote') }}</div>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.wide__h {
  white-space: nowrap;
}

.wide__field {
  font-family: var(--eh-mono);
  font-size: 11px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.wide__unit {
  font-size: 11px;
  font-weight: 400;
}

.wide__cell {
  display: inline-flex;
  gap: 4px;
  align-items: center;
}

.wide__rev {
  font-size: 11.5px;
}

.wide__current {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 10px;
}

.wide__note {
  margin-top: 8px;
  font-size: 12px;
}
</style>
