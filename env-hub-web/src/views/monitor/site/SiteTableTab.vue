<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { dataApi } from '@/api/data'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { DataPeriod, LatestSite } from '@/types/data'
import type { SiteFactor } from '@/types/ledger'
import { defaultRange, PERIOD_MAX_DAYS, rangeTooLong } from '@/utils/data'
import { rangeShortcuts } from '@/utils/dates'
import DataWideTable from '../components/DataWideTable.vue'
import { siteFactorOptions } from './siteFactors'
import SiteEmissionTable from './SiteEmissionTable.vue'
import AnomalyDialog from '@/components/ai/AnomalyDialog.vue'
import { useAiAvailable } from '@/composables/useAiAvailable'

/** 站点详情「数据表」：监测数据（实时 / 分钟 / 小时 / 日宽表、只看非 N 标记、导出）和排放量两个子页 */
const props = defineProps<{
  siteId: Id
  factors: SiteFactor[]
  latest: LatestSite | null
  dauId: Id | null
  version: string | null
}>()
const { t } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const mode = ref<'data' | 'emission'>('data')
const PERIODS: DataPeriod[] = ['RTD', 'MINUTE', 'HOUR', 'DAY']
const period = ref<DataPeriod>('HOUR')
const range = ref<[Date, Date]>(defaultRange('HOUR'))
/** 实际查询用的周期和时间段：两个一起换，选的时间段超过上限时不查 */
const applied = ref<{ period: DataPeriod; range: [Date, Date] }>({ period: 'HOUR', range: range.value })
const onlyAbnormal = ref(false)
const options = computed(() => siteFactorOptions(props.factors, props.latest, (c) => factorStore.nameOf(c)))

watch(period, (p) => (range.value = defaultRange(p)))
watch(range, (r) => {
  if (rangeTooLong(period.value, r)) {
    ElMessage.warning(t('monitor.curve.rangeTooLong', { n: PERIOD_MAX_DAYS[period.value] }))
    return
  }
  applied.value = { period: period.value, range: r }
})

// 异常研判：选因子和时间段，默认当前查询的时间段
const aiAvailable = useAiAvailable()
const anomalyOpen = ref(false)

const exporting = ref(false)
async function exportData(format: 'csv' | 'xlsx') {
  exporting.value = true
  try {
    await dataApi.export({
      period: applied.value.period,
      siteIds: [props.siteId],
      factorCodes: options.value.map((o) => o.code),
      begin: applied.value.range[0].toISOString(),
      end: applied.value.range[1].toISOString(),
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
  <div>
    <el-radio-group v-model="mode" size="small" class="stab__mode">
      <el-radio-button value="data">{{ t('monitor.emission.modeData') }}</el-radio-button>
      <el-radio-button value="emission">{{ t('monitor.emission.modeEmission') }}</el-radio-button>
    </el-radio-group>
    <template v-if="mode === 'data'">
      <div class="stab__bar">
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
        <el-checkbox v-model="onlyAbnormal">{{ t('monitor.data.onlyAbnormal') }}</el-checkbox>
        <el-dropdown v-if="can('data:export')" class="stab__export" @command="exportData">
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
        <el-button v-if="aiAvailable" :disabled="!options.length" @click="anomalyOpen = true">
          <el-icon><MagicStick /></el-icon>
          {{ t('monitor.data.anomaly') }}
        </el-button>
      </div>
      <DataWideTable
        :site-id="siteId"
        :period="applied.period"
        :range="applied.range"
        :factors="options"
        :version="version"
        :only-abnormal="onlyAbnormal"
        :dau-id="dauId"
      />
      <div class="muted stab__note">{{ t('monitor.data.tableNote') }}</div>
    </template>
    <SiteEmissionTable v-else :site-id="siteId" />
    <AnomalyDialog
      v-if="aiAvailable"
      v-model="anomalyOpen"
      :site-id="siteId"
      :factors="options"
      :range="applied.range"
    />
  </div>
</template>

<style scoped>
.stab__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 12px;
  align-items: center;
  margin-bottom: 10px;
}

.stab__bar .el-icon {
  margin-right: 4px;
}

.stab__export {
  margin-left: auto;
}

.stab__mode {
  margin-bottom: 10px;
}

.stab__note {
  margin-top: 8px;
  font-size: 12px;
}
</style>
