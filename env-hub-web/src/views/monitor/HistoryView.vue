<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { dataApi } from '@/api/data'
import { siteApi } from '@/api/ledger'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { DataPeriod } from '@/types/data'
import type { Site, SiteFactor } from '@/types/ledger'
import { defaultRange, PERIOD_MAX_DAYS, rangeTooLong } from '@/utils/data'
import { rangeShortcuts } from '@/utils/dates'
import DataWideTable from './components/DataWideTable.vue'
import type { FactorOption } from './site/siteFactors'

/**
 * 历史数据：选多个站点、多个因子、周期和时间段查询；结果按站点分页签显示宽表，导出时一次导出全部选中站点。
 */
const { t } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const PERIODS: DataPeriod[] = ['RTD', 'MINUTE', 'HOUR', 'DAY']

// ---------------- 条件 ----------------
const siteOptions = shallowRef<Site[]>([])
const siteLoading = ref(false)
const siteIds = ref<Id[]>([])
const factorCodes = ref<string[]>([])
const period = ref<DataPeriod>('HOUR')
const range = ref<[Date, Date]>(defaultRange('HOUR'))
const siteFactors = shallowRef<Record<Id, SiteFactor[]>>({})

async function searchSites(keyword = '') {
  siteLoading.value = true
  try {
    const page = await siteApi.page({ keyword, page: 1, size: 200 })
    // 已选的站点留在选项里，不然标签会显示成 ID
    const picked = siteOptions.value.filter((s) => siteIds.value.includes(s.id))
    siteOptions.value = [...picked, ...page.items.filter((s) => !siteIds.value.includes(s.id))]
  } catch {
    // 保持原来的选项
  } finally {
    siteLoading.value = false
  }
}

watch(siteIds, async (ids) => {
  const missing = ids.filter((id) => !siteFactors.value[id])
  if (!missing.length) return
  const loaded = await Promise.all(missing.map((id) => siteApi.factors(id).catch(() => [] as SiteFactor[])))
  const next = { ...siteFactors.value }
  missing.forEach((id, i) => (next[id] = loaded[i] ?? []))
  siteFactors.value = next
})

watch(period, (p) => (range.value = defaultRange(p)))

onMounted(() => {
  void searchSites()
  void factorStore.load('2025')
  void factorStore.load('2017')
})

/** 因子选项：选中站点配置的因子的并集 */
const factorOptions = computed<FactorOption[]>(() => {
  const map = new Map<string, FactorOption>()
  for (const id of siteIds.value) {
    for (const f of siteFactors.value[id] ?? []) {
      if (!f.enabled || map.has(f.factorCode)) continue
      map.set(f.factorCode, {
        code: f.factorCode,
        name: factorStore.nameOf(f.factorCode) || f.factorName || f.factorCode,
        unit: f.unit,
        upperLimit: f.upperLimit,
        lowerLimit: f.lowerLimit,
        limitType: f.limitType,
        decimals: f.decimals,
      })
    }
  }
  return [...map.values()]
})

// ---------------- 结果 ----------------
interface Applied {
  sites: Site[]
  codes: string[]
  period: DataPeriod
  range: [Date, Date]
}
const applied = shallowRef<Applied | null>(null)
const activeSite = ref<Id>('')
const versions = shallowRef<Record<Id, string | null>>({})

async function query() {
  if (!siteIds.value.length) {
    ElMessage.warning(t('monitor.history.pickSites'))
    return
  }
  if (rangeTooLong(period.value, range.value)) {
    ElMessage.warning(t('monitor.curve.rangeTooLong', { n: PERIOD_MAX_DAYS[period.value] }))
    return
  }
  const sites = siteIds.value
    .map((id) => siteOptions.value.find((s) => s.id === id))
    .filter((s): s is Site => !!s)
  applied.value = { sites, codes: [...factorCodes.value], period: period.value, range: range.value }
  if (!sites.some((s) => s.id === activeSite.value)) activeSite.value = sites[0]?.id ?? ''
  const latest = await dataApi.latest({ siteIds: sites.map((s) => s.id) }, true).catch(() => [])
  versions.value = Object.fromEntries(latest.map((l) => [l.siteId, l.daus[0]?.version ?? null]))
}

/** 某个站点的列：选了因子就只显示选中的（且站点配置了的），没选就显示站点配置的全部 */
function columnsOf(siteId: Id): FactorOption[] {
  const a = applied.value
  if (!a) return []
  const configured = (siteFactors.value[siteId] ?? []).filter((f) => f.enabled).map((f) => f.factorCode)
  const codes = a.codes.length
    ? a.codes.filter((c) => !configured.length || configured.includes(c))
    : configured
  return codes.map(
    (code) =>
      factorOptions.value.find((o) => o.code === code) ?? {
        code,
        name: factorStore.nameOf(code) || code,
        unit: null,
        upperLimit: null,
        lowerLimit: null,
        limitType: null,
        decimals: null,
      },
  )
}

const exporting = ref(false)
async function exportData(format: 'csv' | 'xlsx') {
  const a = applied.value
  if (!a) {
    ElMessage.warning(t('monitor.history.queryFirst'))
    return
  }
  exporting.value = true
  try {
    await dataApi.export({
      period: a.period,
      siteIds: a.sites.map((s) => s.id),
      factorCodes: a.codes.length ? a.codes : undefined,
      begin: a.range[0].toISOString(),
      end: a.range[1].toISOString(),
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
  <div class="eh-page hist">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="query">
        <el-form-item>
          <el-select
            v-model="siteIds"
            multiple
            filterable
            remote
            collapse-tags
            collapse-tags-tooltip
            :max-collapse-tags="1"
            :remote-method="searchSites"
            :loading="siteLoading"
            :placeholder="t('monitor.history.sites')"
            style="width: 300px"
          >
            <el-option v-for="s in siteOptions" :key="s.id" :value="s.id" :label="s.name">
              <span>{{ s.name }}</span>
              <span v-if="s.orgName" class="muted hist__extra">{{ s.orgName }}</span>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-select
            v-model="factorCodes"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            :max-collapse-tags="1"
            :placeholder="t('monitor.history.allFactors')"
            :no-data-text="t('monitor.history.pickSitesFirst')"
            style="width: 260px"
          >
            <el-option v-for="o in factorOptions" :key="o.code" :value="o.code" :label="o.name">
              <span>{{ o.name }}</span>
              <span class="muted mono hist__extra">{{ o.code }}</span>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-radio-group v-model="period">
            <el-radio-button v-for="p in PERIODS" :key="p" :value="p">
              {{ t(`monitor.period.${p}`) }}
            </el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item>
          <el-date-picker
            v-model="range"
            type="datetimerange"
            :shortcuts="rangeShortcuts"
            :clearable="false"
            format="YYYY-MM-DD HH:mm"
            style="width: 340px"
          />
        </el-form-item>
        <el-button type="primary" native-type="submit">{{ t('common.action.search') }}</el-button>
        <el-dropdown v-if="can('data:export')" class="hist__export" @command="exportData">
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
      </el-form>
      <div class="muted hist__hint">
        {{ t('monitor.history.hint', { rtd: PERIOD_MAX_DAYS.RTD, minute: PERIOD_MAX_DAYS.MINUTE }) }}
      </div>
    </div>

    <div class="eh-card hist__result">
      <template v-if="applied && applied.sites.length">
        <el-tabs v-model="activeSite">
          <el-tab-pane v-for="s in applied.sites" :key="s.id" :name="s.id" :label="s.name" lazy>
            <DataWideTable
              :site-id="s.id"
              :period="applied.period"
              :range="applied.range"
              :factors="columnsOf(s.id)"
              :version="versions[s.id] ?? null"
            />
          </el-tab-pane>
        </el-tabs>
      </template>
      <el-empty v-else :description="t('monitor.history.empty')" />
    </div>
  </div>
</template>

<style scoped>
.hist__extra {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}

.hist__export {
  margin-left: auto;
}

.hist__export .el-icon {
  margin-right: 4px;
}

.hist__hint {
  margin-top: 8px;
  font-size: 12px;
}

.hist__result {
  flex: 1;
  padding-top: 4px;
}
</style>
