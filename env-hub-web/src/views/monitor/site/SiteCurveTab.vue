<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { dataApi } from '@/api/data'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { DataPeriod, LatestSite, SeriesPoint } from '@/types/data'
import type { SiteFactor } from '@/types/ledger'
import { defaultRange, formatValue, PERIOD_MAX_DAYS, rangeTooLong } from '@/utils/data'
import { rangeShortcuts } from '@/utils/dates'
import SeriesChart, { type ChartSeries } from '@/components/data/SeriesChart.vue'
import { siteFactorOptions } from './siteFactors'
import AnomalyDialog from '@/components/ai/AnomalyDialog.vue'
import { useAiAvailable } from '@/composables/useAiAvailable'

/**
 * 历史曲线：实时 / 分钟 / 小时 / 日切换，可多选因子叠加；限值虚线、超限点标红、非 N 标记空心点；
 * 折算开关切到折算值（ZsRtd / ZsAvg）。点数多时后端按时间桶降采样，这里给出提示。
 */
const props = defineProps<{
  siteId: Id
  factors: SiteFactor[]
  latest: LatestSite | null
  version: string | null
}>()
const { t } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const PERIODS: DataPeriod[] = ['RTD', 'MINUTE', 'HOUR', 'DAY']
const options = computed(() => siteFactorOptions(props.factors, props.latest, (c) => factorStore.nameOf(c)))

const period = ref<DataPeriod>('HOUR')
const range = ref<[Date, Date]>(defaultRange('HOUR'))
const codes = ref<string[]>([])
const showLimit = ref(true)
const markOver = ref(true)
const zs = ref(false)
const loading = ref(false)
const series = shallowRef<ChartSeries[]>([])
const downsampled = ref(false)
let seq = 0

watch(
  options,
  (list) => {
    const valid = codes.value.filter((c) => list.some((o) => o.code === c))
    codes.value = valid.length ? valid : list.slice(0, 1).map((o) => o.code)
  },
  { immediate: true },
)

watch(period, (p) => {
  range.value = defaultRange(p)
})

async function load() {
  if (!codes.value.length || !range.value) {
    series.value = []
    return
  }
  if (rangeTooLong(period.value, range.value)) {
    ElMessage.warning(t('monitor.curve.rangeTooLong', { n: PERIOD_MAX_DAYS[period.value] }))
    return
  }
  const current = ++seq
  loading.value = true
  const [begin, end] = range.value.map((d) => d.toISOString()) as [string, string]
  // 曲线接口不自动弹错（多个因子并发查，会一次弹好几条）；被后端拒绝时（比如时间跨度超限）只提示第一条
  let failure: string | null = null
  try {
    const results = await Promise.all(
      codes.value.map((code) =>
        dataApi
          .series({ siteId: props.siteId, factorCode: code, period: period.value, begin, end, zs: zs.value })
          .catch((e: unknown) => {
            failure ??= e instanceof Error ? e.message : String(e)
            return null
          }),
      ),
    )
    if (current !== seq) return
    if (failure) ElMessage.warning(failure)
    downsampled.value = results.some((r) => r?.downsampled)
    series.value = codes.value.map((code, i) => {
      const r = results[i]
      const o = options.value.find((x) => x.code === code)
      return {
        code,
        name: o?.name ?? code,
        unit: r?.unit ?? o?.unit ?? null,
        upperLimit: r ? r.upperLimit : (o?.upperLimit ?? null),
        lowerLimit: r ? r.lowerLimit : (o?.lowerLimit ?? null),
        points: r?.points ?? [],
      }
    })
  } finally {
    if (current === seq) loading.value = false
  }
}

watch(
  () =>
    `${props.siteId}|${period.value}|${codes.value.join(',')}|${zs.value}|${range.value?.map((d) => +d).join('-')}`,
  () => void load(),
  { immediate: true },
)

/** 每个因子的小结：N 标记的均值、最大、最小，超限点数，非 N 点数，总点数 */
interface Stat {
  code: string
  name: string
  unit: string | null
  avg: number | null
  max: number | null
  min: number | null
  over: number
  flagged: number
  count: number
}
const stats = computed<Stat[]>(() =>
  series.value.map((s) => {
    const normal = s.points.filter(
      (p): p is SeriesPoint & { v: number } => p.v != null && (!p.flag || p.flag === 'N'),
    )
    const vals = normal.map((p) => p.v)
    const over = normal.filter(
      (p) => (s.upperLimit != null && p.v > s.upperLimit) || (s.lowerLimit != null && p.v < s.lowerLimit),
    ).length
    return {
      code: s.code,
      name: s.name,
      unit: s.unit,
      avg: vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : null,
      max: vals.length ? Math.max(...vals) : null,
      min: vals.length ? Math.min(...vals) : null,
      over,
      flagged: s.points.filter((p) => p.flag && p.flag !== 'N').length,
      count: s.points.length,
    }
  }),
)

// 异常研判：默认选当前曲线的第一个因子和时间段
const aiAvailable = useAiAvailable()
const anomalyOpen = ref(false)

const exporting = ref(false)
async function exportData(format: 'csv' | 'xlsx') {
  if (!range.value) return
  exporting.value = true
  try {
    await dataApi.export({
      period: period.value,
      siteIds: [props.siteId],
      factorCodes: codes.value,
      begin: range.value[0].toISOString(),
      end: range.value[1].toISOString(),
      format,
    })
  } catch {
    // 已提示
  } finally {
    exporting.value = false
  }
}
</script>

<template>
  <div class="curve">
    <div class="curve__bar">
      <el-select
        v-model="codes"
        multiple
        collapse-tags
        collapse-tags-tooltip
        :max-collapse-tags="1"
        :placeholder="t('monitor.curve.pickFactors')"
        style="width: 280px"
      >
        <el-option v-for="o in options" :key="o.code" :value="o.code" :label="o.name">
          <span>{{ o.name }}</span>
          <span class="muted mono curve__code">{{ o.code }}</span>
        </el-option>
      </el-select>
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
      <el-checkbox v-model="showLimit">{{ t('monitor.curve.showLimit') }}</el-checkbox>
      <el-checkbox v-model="markOver">{{ t('monitor.curve.markOver') }}</el-checkbox>
      <el-checkbox v-model="zs">{{ t('monitor.curve.zs') }}</el-checkbox>
      <el-dropdown v-if="can('data:export')" class="curve__export" @command="exportData">
        <el-button :loading="exporting">
          <el-icon><Download /></el-icon>
          {{ t('common.action.export') }}
        </el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="xlsx">Excel (.xlsx)</el-dropdown-item>
            <el-dropdown-item command="csv">CSV</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <el-button
        v-if="aiAvailable && can('data:view')"
        :disabled="!options.length"
        @click="anomalyOpen = true"
      >
        <el-icon><MagicStick /></el-icon>
        {{ t('monitor.data.anomaly') }}
      </el-button>
    </div>
    <el-alert
      v-if="downsampled"
      type="info"
      show-icon
      :closable="false"
      :title="t('monitor.curve.downsampled')"
      class="curve__alert"
    />
    <div class="curve__legend muted">
      <span>
        <i class="lg lg-limit" />
        {{ t('monitor.curve.legendLimit') }}
      </span>
      <span>
        <i class="lg lg-over" />
        {{ t('monitor.curve.legendOver') }}
      </span>
      <span>
        <i class="lg lg-flag" />
        {{ t('monitor.curve.legendFlag') }}
      </span>
      <span>{{ t(period === 'RTD' ? 'monitor.curve.valueRtd' : 'monitor.curve.valueAvg') }}</span>
    </div>
    <div class="curve__chart">
      <SeriesChart
        :series="series"
        :period="period"
        :show-limit="showLimit"
        :mark-over="markOver"
        :loading="loading"
      />
      <el-empty
        v-if="!loading && !codes.length"
        :description="t('monitor.curve.pickFactors')"
        class="curve__empty"
      />
    </div>
    <el-table v-if="stats.length" :data="stats" size="small" class="curve__stats">
      <el-table-column :label="t('monitor.data.factor')" min-width="160">
        <template #default="{ row }">
          {{ row.name }}
          <span class="muted mono">{{ row.code }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.curve.avg')" align="right" min-width="110">
        <template #default="{ row }">
          <span class="mono">{{ formatValue(row.avg, 2) }}</span>
          <span class="muted ml-6">{{ row.unit ?? '' }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.curve.max')" align="right" min-width="90">
        <template #default="{ row }">
          <span class="mono">{{ formatValue(row.max) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.curve.min')" align="right" min-width="90">
        <template #default="{ row }">
          <span class="mono">{{ formatValue(row.min) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.curve.overCount')" align="right" width="100">
        <template #default="{ row }">
          <b :class="{ 'text-danger': row.over > 0 }">{{ row.over }}</b>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.curve.flagCount')" align="right" width="110" prop="flagged" />
      <el-table-column :label="t('monitor.curve.count')" align="right" width="90" prop="count" />
    </el-table>
    <AnomalyDialog
      v-if="aiAvailable"
      v-model="anomalyOpen"
      :site-id="siteId"
      :factors="options"
      :factor-code="codes[0]"
      :range="range"
    />
  </div>
</template>

<style scoped lang="scss">
.curve__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 12px;
  align-items: center;
  margin-bottom: 10px;

  .el-icon {
    margin-right: 4px;
  }
}

.curve__code {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}

.curve__export {
  margin-left: auto;
}

.curve__alert {
  margin-bottom: 8px;
}

.curve__legend {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 6px;
  font-size: 12px;

  span {
    display: inline-flex;
    gap: 5px;
    align-items: center;
  }
}

.lg {
  display: inline-block;
}

.lg-limit {
  width: 18px;
  border-top: 2px dashed #dc2626;
}

.lg-over {
  width: 9px;
  height: 9px;
  background: #dc2626;
  border-radius: 50%;
}

.lg-flag {
  width: 9px;
  height: 9px;
  border: 2px solid #909399;
  border-radius: 50%;
}

.curve__chart {
  position: relative;
  height: 340px;
}

.curve__empty {
  position: absolute;
  inset: 0;
}

.curve__stats {
  margin-top: 10px;
}
</style>
