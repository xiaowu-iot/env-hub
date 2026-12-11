<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { dataApi } from '@/api/data'
import { useInterval } from '@/composables/useInterval'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { LatestFactor, LatestQuery, LatestSite, SiteState } from '@/types/data'
import type { SiteType } from '@/types/ledger'
import { SITE_STATES, SITE_STATE_COLOR } from '@/utils/data'
import { formatTime } from '@/utils/format'
import { SITE_TYPES } from '@/utils/hj212'
import { storage } from '@/utils/storage'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import FactorValue from '@/components/data/FactorValue.vue'
import FlagBadge from '@/components/data/FlagBadge.vue'
import SiteLatestCard from '@/components/data/SiteLatestCard.vue'

/**
 * 实时数据：每站点最新一条（没有实时数据时用最近分钟均值），卡片 / 表格两种视图。
 * 超限标红并显示限值，非 N 标记带徽标且不判超标。10 秒轮询，页面不在前台时停。
 */
type View = 'card' | 'table'
const VIEW_KEY = 'eh.realtime.view'

const { t } = useI18n()
const router = useRouter()
const factors = useFactorStore()

const query = reactive<LatestQuery>({ siteType: '', orgId: '', keyword: '' })
const view = ref<View>(storage.get<View>(VIEW_KEY, 'card'))
watch(view, (v) => storage.set(VIEW_KEY, v))
const stateFilter = ref<SiteState | 'ONLINE' | ''>('')

const sites = shallowRef<LatestSite[]>([])
const loading = ref(true)
const refreshedAt = ref<Date | null>(null)
let seq = 0

async function load() {
  const current = ++seq
  try {
    const list = await dataApi.latest({ ...query }, true)
    if (current !== seq) return
    sites.value = list
    refreshedAt.value = new Date()
  } catch {
    // 轮询出错不弹窗，下次再试
  } finally {
    if (current === seq) loading.value = false
  }
}

const poll = useInterval(() => void load(), 10_000, { immediate: true })
function search() {
  loading.value = true
  poll.start()
}

onMounted(() => {
  void factors.load('2025')
  void factors.load('2017')
})

const counts = computed(() => {
  const out: Record<SiteState | 'ONLINE', number> = { OK: 0, OVER: 0, FLAG: 0, OFFLINE: 0, ONLINE: 0 }
  for (const s of sites.value) {
    out[s.state]++
    if (s.online) out.ONLINE++
  }
  return out
})
const shown = computed(() =>
  sites.value.filter((s) =>
    !stateFilter.value ? true : stateFilter.value === 'ONLINE' ? s.online : s.state === stateFilter.value,
  ),
)

const FLAGS = ['N', 'C', 'M', 'D', 'T', 'F']

function open(id: Id) {
  void router.push({ name: 'site-detail', params: { id } })
}

const versionOf = (s: LatestSite, f: LatestFactor) =>
  s.daus.find((d) => d.dauId === f.dauId)?.version ?? s.daus[0]?.version ?? null
const nameOf = (f: LatestFactor) => f.name || factors.nameOf(f.factorCode) || f.factorCode
const siteTypes: SiteType[] = SITE_TYPES
</script>

<template>
  <div class="eh-page rt">
    <div class="eh-card rt__query">
      <el-form class="eh-query" @submit.prevent="search">
        <el-form-item>
          <el-select v-model="query.siteType" :placeholder="t('monitor.filter.allSiteTypes')" clearable>
            <el-option v-for="s in siteTypes" :key="s" :value="s" :label="t(`ledger.siteType.${s}`)" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <OrgTreeSelect
            v-model="query.orgId"
            :placeholder="t('monitor.filter.allOrgs')"
            style="width: 180px"
          />
        </el-form-item>
        <el-form-item>
          <el-input
            v-model="query.keyword"
            :placeholder="t('monitor.filter.keyword')"
            clearable
            style="width: 200px"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-button type="primary" native-type="submit">{{ t('common.action.search') }}</el-button>
        <el-radio-group v-model="stateFilter" class="rt__states">
          <el-radio-button value="">
            {{ t('common.label.all') }}
            <span class="muted">{{ sites.length }}</span>
          </el-radio-button>
          <el-radio-button value="ONLINE">
            {{ t('common.state.online') }}
            <span class="muted">{{ counts.ONLINE }}</span>
          </el-radio-button>
          <el-radio-button v-for="s in SITE_STATES.filter((x) => x !== 'OK')" :key="s" :value="s">
            {{ t(`monitor.state.${s}`) }}
            <span class="muted">{{ counts[s] }}</span>
          </el-radio-button>
        </el-radio-group>
        <div class="rt__right">
          <el-radio-group v-model="view">
            <el-radio-button value="card">
              <el-icon><Grid /></el-icon>
              {{ t('monitor.realtime.cardView') }}
            </el-radio-button>
            <el-radio-button value="table">
              <el-icon><List /></el-icon>
              {{ t('monitor.realtime.tableView') }}
            </el-radio-button>
          </el-radio-group>
        </div>
      </el-form>
    </div>

    <div class="rt__legend">
      <span>{{ t('monitor.realtime.flagLegend') }}</span>
      <span v-for="f in FLAGS" :key="f" class="rt__flag"><FlagBadge :flag="f" version="2025" wide /></span>
      <span class="muted">{{ t('monitor.realtime.flagNote') }}</span>
      <span class="muted rt__refresh">
        <el-icon><Refresh /></el-icon>
        {{ t('monitor.realtime.polling', { time: refreshedAt ? formatTime(refreshedAt, 'HH:mm:ss') : '—' }) }}
      </span>
    </div>

    <div v-if="view === 'card'" v-loading="loading && !sites.length" class="rt__grid">
      <SiteLatestCard v-for="s in shown" :key="s.siteId" :site="s" :max-factors="6" @open="open(s.siteId)" />
      <el-empty
        v-if="!loading && !shown.length"
        :description="t('common.message.noData')"
        class="rt__empty"
      />
    </div>

    <div v-else class="eh-card eh-table-card">
      <el-table
        v-loading="loading && !sites.length"
        :data="shown"
        row-key="siteId"
        class="clickable"
        @row-click="(row: LatestSite) => open(row.siteId)"
      >
        <el-table-column :label="t('common.label.status')" width="96">
          <template #default="{ row }">
            <span class="rt__state">
              <i class="dot" :style="{ background: SITE_STATE_COLOR[row.state as SiteState] }" />
              {{ t(`monitor.state.${row.state}`) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.site.name')" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <b>{{ row.siteName }}</b>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.type')" width="100">
          <template #default="{ row }">{{ t(`ledger.siteType.${row.siteType}`) }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.dau.mn')" width="220">
          <template #default="{ row }">
            <span class="mono">{{ row.daus[0]?.mn ?? '—' }}</span>
            <span v-if="row.daus.length > 1" class="muted">+{{ row.daus.length - 1 }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.dau.versionShort')" width="90">
          <template #default="{ row }">
            <VersionTag :version="row.daus[0]?.version" />
            <el-icon v-if="row.daus.some((d: { encrypted: boolean }) => d.encrypted)" class="rt__lock">
              <Lock />
            </el-icon>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.realtime.dataTimeShort')" width="150">
          <template #default="{ row }">
            <span :class="['mono', { 'text-danger': !row.online }]">{{ formatTime(row.lastDataAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.realtime.mainFactors')" min-width="380">
          <template #default="{ row }">
            <div class="rt__factors">
              <span
                v-for="f in (row as LatestSite).factors.slice(0, 6)"
                :key="f.factorCode"
                class="rt__factor"
              >
                <span class="muted">{{ nameOf(f) }}</span>
                <FactorValue
                  :value="f.value"
                  :code="f.factorCode"
                  :flag="f.flag"
                  :over="f.overLimit"
                  :version="versionOf(row as LatestSite, f)"
                  :upper-limit="f.upperLimit"
                  :lower-limit="f.lowerLimit"
                  size="small"
                />
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="70" fixed="right">
          <template #default>
            <el-button link type="primary">{{ t('common.action.detail') }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<style scoped lang="scss">
.rt__query {
  padding: 12px 16px;
}

.rt__states {
  margin-left: 4px;
}

.rt__right {
  margin-left: auto;
}

.rt__legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 10px;
  align-items: center;
  padding: 7px 12px;
  font-size: 12.5px;
  background: var(--el-color-info-light-9);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
}

.rt__refresh {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  margin-left: auto;
}

.rt__grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: var(--eh-page-padding);
  min-height: 120px;
}

.rt__empty {
  grid-column: 1 / -1;
}

.rt__state {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}

.rt__lock {
  margin-left: 4px;
  vertical-align: -2px;
  color: var(--el-color-success);
}

.rt__factors {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
}

.rt__factor {
  display: inline-flex;
  gap: 4px;
  align-items: baseline;
  font-size: 12.5px;
  white-space: nowrap;
}

.dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.clickable :deep(.el-table__row) {
  cursor: pointer;
}
</style>
