<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { dashboardApi } from '@/api/data'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { CommandDetail } from '@/types/command'
import type { DashboardOverview, SiteState } from '@/types/data'
import EChart from '@/components/chart/EChart.vue'
import type { ChartOption } from '@/components/chart/echarts'
import StatCard from '@/components/common/StatCard.vue'
import BaseMap from '@/components/map/BaseMap.vue'
import SiteMarkers from '@/components/map/SiteMarkers.vue'
import CommandRecordTable from '@/components/command/CommandRecordTable.vue'
import CommandDetailDialog from '@/components/command/CommandDetailDialog.vue'
import { formatRate, SITE_STATE_COLOR, SITE_STATES } from '@/utils/data'

/**
 * 首页概览：在线率、今日数据到达率、密钥将到期、待激活 / 未登记；站点地图（按状态着色，点站点进详情）、
 * 今日逐小时到达率、最近命令。每 30 秒刷新，页面不在前台时停。报警、转发两块在 M3 加。
 */
const { t } = useI18n()
const router = useRouter()
const { can } = usePermission()

const data = shallowRef<DashboardOverview | null>(null)
const loading = ref(true)

async function load() {
  try {
    data.value = await dashboardApi.overview()
  } catch {
    // 接口出错时保留上一次的数据
  } finally {
    loading.value = false
  }
}
useInterval(() => void load(), 30_000, { immediate: true })

const d = computed(() => data.value)
const stateFilter = ref<SiteState | ''>('')
const stateCount = computed(() => {
  const out: Record<SiteState, number> = { OK: 0, OVER: 0, FLAG: 0, OFFLINE: 0 }
  d.value?.sites.forEach((s) => out[s.state]++)
  return out
})
const shownSites = computed(() =>
  (d.value?.sites ?? []).filter((s) => !stateFilter.value || s.state === stateFilter.value),
)
const stateLabel = (s: SiteState) => t(`monitor.state.${s}`)

const pct = (rate: number | null | undefined) => {
  const v = formatRate(rate)
  return v === '—' ? v : `${v}%`
}

const barColor = (rate: number | null) =>
  rate == null ? '#cbd5e1' : rate >= 0.95 ? '#4cb782' : rate >= 0.85 ? '#f0a030' : '#e5484d'

const arrivalOption = computed<ChartOption>(() => {
  const hours = d.value?.arrivalByHour ?? []
  return {
    animation: false,
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params: unknown) => {
        const p = (params as { dataIndex: number }[])[0]
        const h = p ? hours[p.dataIndex] : undefined
        return h
          ? t('dashboard.arrivalTip', { hour: String(h.hour).padStart(2, '0'), rate: pct(h.rate) })
          : ''
      },
    },
    grid: { left: 4, right: 8, top: 10, bottom: 4, containLabel: true },
    xAxis: {
      type: 'category',
      data: hours.map((h) => String(h.hour).padStart(2, '0')),
      axisLabel: { fontSize: 10.5 },
      axisTick: { show: false },
    },
    yAxis: { type: 'value', min: 0, max: 100, axisLabel: { fontSize: 10.5, formatter: '{value}%' } },
    series: [
      {
        type: 'bar',
        barMaxWidth: 16,
        data: hours.map((h) => ({
          value: h.rate == null ? null : Math.round(h.rate * 1000) / 10,
          itemStyle: { color: barColor(h.rate), borderRadius: [2, 2, 0, 0] },
        })),
      },
    ],
  } as ChartOption
})

function openSite(id: Id) {
  void router.push({ name: 'site-detail', params: { id } })
}

const detailVisible = ref(false)
const detailId = ref<Id | null>(null)
function showCommand(row: CommandDetail) {
  detailId.value = row.id
  detailVisible.value = true
}
</script>

<template>
  <div class="eh-page dash">
    <div class="dash__stats">
      <StatCard
        :label="t('dashboard.onlineRate')"
        :value="d ? pct(d.onlineRate) : undefined"
        :sub="d ? t('dashboard.onlineSub', { online: d.onlineCount, total: d.dauCount }) : undefined"
        icon="Connection"
        color="#16a34a"
      />
      <StatCard
        :label="t('dashboard.arrivalRate')"
        :value="d ? pct(d.todayArrivalRate) : undefined"
        :sub="t('dashboard.arrivalSub')"
        icon="Odometer"
        color="#2563eb"
      />
      <StatCard
        :label="t('dashboard.sites')"
        :value="d?.siteCount"
        :sub="d ? t('dashboard.sitesSub', { n: d.dauCount }) : undefined"
        icon="Location"
        color="#0891b2"
      />
      <router-link :to="{ name: 'daus' }" class="dash__link">
        <StatCard
          :label="t('dashboard.keyExpiring')"
          :value="d?.keyExpiringCount"
          :sub="t('dashboard.keyExpiringSub')"
          icon="Key"
          :color="(d?.keyExpiringCount ?? 0) > 0 ? '#ea580c' : '#64748b'"
        />
      </router-link>
      <router-link
        v-if="d && d.pendingActivationCount != null"
        :to="{ name: 'daus', query: { tab: 'activation' } }"
        class="dash__link"
      >
        <StatCard
          :label="t('dashboard.pendingActivation')"
          :value="d.pendingActivationCount"
          :sub="t('dashboard.pendingActivationSub')"
          icon="Cpu"
          color="#7c3aed"
        />
      </router-link>
      <router-link
        v-if="d && d.unregisteredCount != null"
        :to="{ name: 'daus', query: { tab: 'unknown' } }"
        class="dash__link"
      >
        <StatCard
          :label="t('dashboard.unregistered')"
          :value="d.unregisteredCount"
          :sub="t('dashboard.unregisteredSub')"
          icon="QuestionFilled"
          color="#64748b"
        />
      </router-link>
    </div>

    <div class="dash__row">
      <div class="eh-card dash__map-card">
        <h3 class="eh-card__title">
          {{ t('dashboard.siteMap') }}
          <span class="dash__map-tools">
            <el-radio-group v-model="stateFilter" size="small">
              <el-radio-button value="">
                {{ t('common.label.all') }}
                <span class="muted">{{ d?.sites.length ?? 0 }}</span>
              </el-radio-button>
              <el-radio-button v-for="s in SITE_STATES" :key="s" :value="s">
                {{ stateLabel(s) }}
                <span class="muted">{{ stateCount[s] }}</span>
              </el-radio-button>
            </el-radio-group>
            <router-link v-if="can('monitor:view')" :to="{ name: 'site-map' }" class="dash__more">
              {{ t('dashboard.fullMap') }} ›
            </router-link>
          </span>
        </h3>
        <div class="dash__map">
          <BaseMap>
            <SiteMarkers :sites="shownSites" :state-label="stateLabel" @select="openSite" />
          </BaseMap>
          <div class="map-legend">
            <span v-for="s in SITE_STATES" :key="s">
              <i class="dot" :style="{ background: SITE_STATE_COLOR[s] }" />
              {{ stateLabel(s) }}
            </span>
          </div>
        </div>
      </div>
      <div class="eh-card dash__arrival">
        <h3 class="eh-card__title">
          {{ t('dashboard.arrivalByHour') }}
          <span class="muted dash__hint">{{ t('dashboard.arrivalHint') }}</span>
        </h3>
        <div class="dash__chart">
          <EChart :option="arrivalOption" :loading="loading" />
        </div>
        <div class="muted dash__legend">
          <span>
            <i class="dot" style="background: #4cb782" />
            ≥ 95%
          </span>
          <span>
            <i class="dot" style="background: #f0a030" />
            85% ~ 95%
          </span>
          <span>
            <i class="dot" style="background: #e5484d" />
            &lt; 85%
          </span>
        </div>
      </div>
    </div>

    <div class="eh-card">
      <h3 class="eh-card__title">
        {{ t('dashboard.recentCommands') }}
        <router-link
          v-if="can(['command:view', 'command:send'])"
          :to="{ name: 'commands' }"
          class="dash__more"
        >
          {{ t('dashboard.commandCenter') }} ›
        </router-link>
      </h3>
      <CommandRecordTable
        :rows="(d?.recentCommands ?? []) as CommandDetail[]"
        :loading="loading"
        @detail="showCommand"
      />
    </div>

    <CommandDetailDialog v-model="detailVisible" :command-id="detailId" />
  </div>
</template>

<style scoped lang="scss">
.dash__stats {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: var(--eh-page-padding);
}

.dash__link {
  color: inherit;

  :deep(.stat) {
    height: 100%;
    transition: border-color 0.15s;
  }

  &:hover :deep(.stat) {
    border-color: var(--el-color-primary-light-5);
  }
}

.dash__row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 380px;
  gap: var(--eh-page-padding);
}

.dash__map-tools {
  display: flex;
  gap: 12px;
  align-items: center;
  font-weight: 400;
}

.dash__more {
  font-size: 13px;
  font-weight: 400;
}

.dash__map {
  position: relative;
  height: 440px;
  overflow: hidden;
  border: 1px solid var(--eh-border);
  border-radius: 4px;
}

.dash__arrival {
  display: flex;
  flex-direction: column;
}

.dash__chart {
  flex: 1;
  min-height: 260px;
}

.dash__hint {
  font-size: 12px;
  font-weight: 400;
}

.dash__legend {
  display: flex;
  gap: 14px;
  margin-top: 8px;
  font-size: 12px;
}

.map-legend {
  position: absolute;
  bottom: 10px;
  left: 10px;
  z-index: 500;
  display: flex;
  gap: 12px;
  padding: 4px 10px;
  font-size: 12px;
  background: var(--el-bg-color-overlay);
  border: 1px solid var(--eh-border);
  border-radius: 4px;
}

.dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 4px;
  border-radius: 50%;
}

@media (max-width: 1100px) {
  .dash__row {
    grid-template-columns: 1fr;
  }
}
</style>
