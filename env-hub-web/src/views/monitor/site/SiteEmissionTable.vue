<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { emissionApi } from '@/api/data'
import { useTable } from '@/composables/useTable'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { EmissionPeriod, EmissionRow } from '@/types/data'
import { formatValue } from '@/utils/data'
import { rangeShortcuts } from '@/utils/dates'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'

/**
 * 站点详情「数据表 → 排放量」：小时 / 日排放量，平台按附录 D 算的值和设备上报的 Cou 并列，
 * 两者差得多的标出来（悬停看偏差）；均值是时段均值（日为加权平均）。
 */
const props = defineProps<{ siteId: Id }>()
const { t } = useI18n()
const factorStore = useFactorStore()

const PERIODS: EmissionPeriod[] = ['HOUR', 'DAY']
const period = ref<EmissionPeriod>('HOUR')
const defaultRange = (p: EmissionPeriod): [Date, Date] =>
  p === 'HOUR'
    ? [dayjs().subtract(24, 'hour').startOf('hour').toDate(), new Date()]
    : [dayjs().subtract(30, 'day').startOf('day').toDate(), new Date()]
const range = ref<[Date, Date]>(defaultRange('HOUR'))

const table = useTable(
  (q) =>
    emissionApi.page({
      ...q,
      siteId: props.siteId,
      period: period.value,
      begin: range.value[0].toISOString(),
      end: range.value[1].toISOString(),
    }),
  {},
  { pageSize: 50 },
)

watch(period, (p) => {
  range.value = defaultRange(p)
})
watch(
  () => `${props.siteId}|${range.value[0].getTime()}|${range.value[1].getTime()}`,
  () => void table.search(),
)

/** 这一页出现过的因子，按编码排序 */
const codes = computed(() => {
  const set = new Set<string>()
  for (const r of table.rows) for (const c of Object.keys(r.factors ?? {})) set.add(c)
  return [...set].sort()
})

const unitOf = (code: string) => table.rows.find((r) => r.factors?.[code]?.unit)?.factors[code]?.unit ?? ''
const methodOf = (code: string) =>
  table.rows.find((r) => r.factors?.[code]?.method)?.factors[code]?.method ?? ''
/** 表格行在模板里是 Element Plus 的通用行类型，只取 factors */
type RowLike = Partial<Pick<EmissionRow, 'factors'>>
const cell = (row: RowLike, code: string) => row.factors?.[code]

/** 计算值和上报值的偏差（%），任一不是数字时为空 */
function deviation(row: RowLike, code: string): number | null {
  const f = cell(row, code)
  const calc = Number(f?.calcCou)
  const rep = Number(f?.reportedCou)
  if (
    f?.calcCou == null ||
    f?.reportedCou == null ||
    !Number.isFinite(calc) ||
    !Number.isFinite(rep) ||
    rep === 0
  )
    return null
  return ((calc - rep) / Math.abs(rep)) * 100
}
const DEVIATION_WARN = 5

const timePattern = computed(() => (period.value === 'DAY' ? 'YYYY-MM-DD' : 'MM-DD HH:mm'))
</script>

<template>
  <div>
    <div class="sem__bar">
      <el-radio-group v-model="period">
        <el-radio-button v-for="p in PERIODS" :key="p" :value="p">
          {{ t(`monitor.period.${p}`) }}
        </el-radio-button>
      </el-radio-group>
      <el-date-picker
        v-model="range"
        type="datetimerange"
        :shortcuts="rangeShortcuts"
        :clearable="false"
        format="YYYY-MM-DD HH:mm"
        style="width: 340px"
      />
    </div>
    <el-table v-loading="table.loading" :data="table.rows" size="small" border max-height="560px">
      <el-table-column :label="t('monitor.emission.time')" width="130" fixed="left">
        <template #default="{ row }">
          <span class="mono">{{ formatTime(row.dataTime, timePattern) }}</span>
        </template>
      </el-table-column>
      <el-table-column v-for="code in codes" :key="code" align="center">
        <template #header>
          <el-tooltip :disabled="!methodOf(code)" :content="methodOf(code)" placement="top">
            <span>
              {{ factorStore.nameOf(code) || code }}
              <span class="muted mono sem__code">{{ code }}</span>
              <span v-if="unitOf(code)" class="muted sem__unit">{{ unitOf(code) }}</span>
            </span>
          </el-tooltip>
        </template>
        <el-table-column :label="t('monitor.emission.calc')" min-width="96" align="right">
          <template #default="{ row }">
            <span class="mono">{{ formatValue(cell(row, code)?.calcCou) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.emission.reported')" min-width="96" align="right">
          <template #default="{ row }">
            <el-tooltip
              :disabled="deviation(row, code) == null"
              :content="t('monitor.emission.deviation', { n: (deviation(row, code) ?? 0).toFixed(1) })"
              placement="top"
            >
              <span
                class="mono"
                :class="{ 'text-danger': Math.abs(deviation(row, code) ?? 0) > DEVIATION_WARN }"
              >
                {{ formatValue(cell(row, code)?.reportedCou) }}
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.emission.avg')" min-width="90" align="right">
          <template #default="{ row }">
            <span class="mono muted">{{ formatValue(cell(row, code)?.avg) }}</span>
          </template>
        </el-table-column>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('monitor.emission.empty') }}</span>
      </template>
    </el-table>
    <TablePager :table="table" :sizes="[50, 100, 200]" />
    <div class="muted sem__note">{{ t('monitor.emission.note', { n: DEVIATION_WARN }) }}</div>
  </div>
</template>

<style scoped>
.sem__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 12px;
  align-items: center;
  margin-bottom: 10px;
}

.sem__code,
.sem__unit {
  margin-left: 4px;
  font-size: 11px;
  font-weight: 400;
}

.sem__note {
  margin-top: 8px;
  font-size: 12px;
}
</style>
