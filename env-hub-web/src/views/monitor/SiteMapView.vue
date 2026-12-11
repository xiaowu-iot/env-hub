<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { dataApi } from '@/api/data'
import { useInterval } from '@/composables/useInterval'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { LatestSite, SiteState } from '@/types/data'
import { SITE_STATES, SITE_STATE_COLOR } from '@/utils/data'
import BaseMap from '@/components/map/BaseMap.vue'
import SiteMarkers from '@/components/map/SiteMarkers.vue'
import SiteLatestCard from '@/components/data/SiteLatestCard.vue'

/**
 * 站点地图：全屏地图，站点按状态着色；点站点在右侧显示最新数据卡片，卡片上进站点详情。
 * 底图按系统设置（高德 / 天地图 / OSM / 自定义）。30 秒刷新一次。
 */
const { t } = useI18n()
const router = useRouter()
const factors = useFactorStore()

const sites = shallowRef<LatestSite[]>([])
const keyword = ref('')
const stateFilter = ref<SiteState | ''>('')
const selectedId = ref<Id | null>(null)

async function load() {
  try {
    sites.value = await dataApi.latest({}, true)
  } catch {
    // 下次再试
  }
}
useInterval(() => void load(), 30_000, { immediate: true })
onMounted(() => {
  void factors.load('2025')
  void factors.load('2017')
})

const counts = computed(() => {
  const out: Record<SiteState, number> = { OK: 0, OVER: 0, FLAG: 0, OFFLINE: 0 }
  sites.value.forEach((s) => out[s.state]++)
  return out
})
const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return sites.value.filter(
    (s) =>
      (!stateFilter.value || s.state === stateFilter.value) &&
      (!kw ||
        s.siteName.toLowerCase().includes(kw) ||
        s.daus.some((d) => (d.mn ?? '').toLowerCase().includes(kw))),
  )
})
const markers = computed(() =>
  filtered.value.map((s) => ({ id: s.siteId, name: s.siteName, lng: s.lng, lat: s.lat, state: s.state })),
)
const noCoord = computed(() => filtered.value.filter((s) => s.lng == null || s.lat == null).length)
const selected = computed(() => sites.value.find((s) => s.siteId === selectedId.value) ?? null)
const stateLabel = (s: SiteState) => t(`monitor.state.${s}`)

function openDetail(id: Id) {
  void router.push({ name: 'site-detail', params: { id } })
}
</script>

<template>
  <div class="eh-page smap">
    <div class="smap__map eh-card">
      <BaseMap>
        <SiteMarkers
          :sites="markers"
          :selected-id="selectedId"
          :state-label="stateLabel"
          @select="(id) => (selectedId = id)"
        />
      </BaseMap>

      <div class="smap__panel">
        <el-input v-model="keyword" :placeholder="t('monitor.filter.keyword')" clearable size="small">
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
        </el-input>
        <div class="smap__states">
          <span :class="['smap__state', { on: !stateFilter }]" @click="stateFilter = ''">
            {{ t('common.label.all') }}
            <b>{{ sites.length }}</b>
          </span>
          <span
            v-for="s in SITE_STATES"
            :key="s"
            :class="['smap__state', { on: stateFilter === s }]"
            @click="stateFilter = stateFilter === s ? '' : s"
          >
            <i class="dot" :style="{ background: SITE_STATE_COLOR[s] }" />
            {{ stateLabel(s) }}
            <b>{{ counts[s] }}</b>
          </span>
        </div>
        <div v-if="noCoord" class="muted smap__nocoord">{{ t('monitor.map.noCoord', { n: noCoord }) }}</div>
      </div>

      <div v-if="selected" class="smap__card">
        <el-button class="smap__close" link @click="selectedId = null">
          <el-icon><Close /></el-icon>
        </el-button>
        <SiteLatestCard :site="selected" @open="openDetail(selected.siteId)" />
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.smap__map {
  position: relative;
  flex: 1;
  min-height: 480px;
  padding: 0;
  overflow: hidden;
}

.smap__panel {
  position: absolute;
  top: 12px;
  left: 56px;
  z-index: 500;
  width: 300px;
  padding: 10px;
  background: var(--el-bg-color-overlay);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
  box-shadow: 0 2px 10px rgb(0 0 0 / 8%);
}

.smap__states {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.smap__state {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  padding: 2px 8px;
  font-size: 12px;
  cursor: pointer;
  border: 1px solid var(--eh-border);
  border-radius: 12px;

  &.on {
    color: var(--el-color-primary);
    border-color: var(--el-color-primary-light-5);
    background: var(--el-color-primary-light-9);
  }
}

.smap__nocoord {
  margin-top: 6px;
  font-size: 12px;
}

.smap__card {
  position: absolute;
  top: 12px;
  right: 12px;
  z-index: 500;
  width: 340px;
  max-height: calc(100% - 24px);
  overflow: auto;
  box-shadow: 0 4px 16px rgb(0 0 0 / 12%);
  border-radius: 6px;
}

.smap__card :deep(.sc-head) {
  padding-right: 34px;
}

.smap__close {
  position: absolute;
  top: 8px;
  right: 8px;
  z-index: 1;
}

.dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
</style>
