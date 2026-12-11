<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'
import type { LatestFactor, LatestSite } from '@/types/data'
import { SITE_STATE_COLOR } from '@/utils/data'
import { formatRelative, formatTime } from '@/utils/format'
import VersionTag from '@/components/ledger/VersionTag.vue'
import FactorValue from './FactorValue.vue'

/**
 * 站点最新数据卡片：名称、版本、加密、类型、MN；各因子最新值（超限标红并显示限值、带标记徽标）；
 * 底部数据时间或离线时长。实时数据页的卡片视图、站点地图的弹出卡片共用。
 */
const props = withDefaults(defineProps<{ site: LatestSite; maxFactors?: number; clickable?: boolean }>(), {
  maxFactors: 0,
  clickable: true,
})
const emit = defineEmits<{ open: [] }>()
const { t } = useI18n()
const factors = useFactorStore()

const dau = computed(() => props.site.daus[0] ?? null)
const versionOf = (f: LatestFactor) =>
  props.site.daus.find((d) => d.dauId === f.dauId)?.version ?? dau.value?.version ?? null
const shown = computed(() =>
  props.maxFactors > 0 ? props.site.factors.slice(0, props.maxFactors) : props.site.factors,
)
const nameOf = (f: LatestFactor) => f.name || factors.nameOf(f.factorCode) || f.factorCode
const encrypted = computed(() => props.site.daus.some((d) => d.encrypted))

/** 超限时显示被越过的那条限值 */
function limitOf(f: LatestFactor): number | null {
  if (!f.overLimit || f.value == null) return null
  const v = Number(f.value)
  if (f.upperLimit != null && v > f.upperLimit) return f.upperLimit
  if (f.lowerLimit != null && v < f.lowerLimit) return f.lowerLimit
  return f.upperLimit ?? f.lowerLimit
}
</script>

<template>
  <div :class="['site-card', `st-${site.state}`, { clickable }]" @click="clickable && emit('open')">
    <div class="sc-head">
      <div class="sc-name">
        <i class="dot" :style="{ background: SITE_STATE_COLOR[site.state] }" />
        <span class="sc-title ellipsis" :title="site.siteName">{{ site.siteName }}</span>
        <VersionTag v-if="dau?.version" :version="dau.version" />
        <el-icon v-if="encrypted" class="sc-lock" :title="t('monitor.site.encrypted')"><Lock /></el-icon>
      </div>
      <div class="sc-meta">
        <el-tag size="small" type="info" disable-transitions>
          {{ t(`ledger.siteType.${site.siteType}`) }}
        </el-tag>
        <span class="mono muted sc-mn ellipsis">{{ dau?.mn ?? '—' }}</span>
        <span v-if="site.daus.length > 1" class="muted sc-more">+{{ site.daus.length - 1 }}</span>
      </div>
    </div>
    <div class="sc-body">
      <div v-for="f in shown" :key="`${f.dauId}-${f.factorCode}`" :class="['sc-row', { over: f.overLimit }]">
        <span class="sc-fn ellipsis" :title="`${nameOf(f)} ${f.factorCode}`">
          {{ nameOf(f) }}
          <span class="sc-code">{{ f.factorCode }}</span>
        </span>
        <span v-if="limitOf(f) != null" class="sc-lim">
          {{ t('monitor.value.limitShort', { n: limitOf(f) }) }}
        </span>
        <FactorValue
          :value="f.value"
          :code="f.factorCode"
          :flag="f.flag"
          :over="f.overLimit"
          :version="versionOf(f)"
          :upper-limit="f.upperLimit"
          :lower-limit="f.lowerLimit"
          show-flag="always"
        />
        <span class="sc-unit">{{ f.unit ?? '' }}</span>
      </div>
      <div v-if="!shown.length" class="muted sc-empty">{{ t('monitor.realtime.noFactors') }}</div>
    </div>
    <div class="sc-foot">
      <span v-if="site.online" class="muted">
        {{ t('monitor.realtime.dataTime', { time: formatTime(site.lastDataAt, 'MM-DD HH:mm:ss') }) }}
      </span>
      <span v-else>
        <span class="text-danger">
          {{ t('monitor.realtime.offlineFor', { ago: formatRelative(site.lastDataAt) }) }}
        </span>
      </span>
      <span v-if="clickable" class="sc-link">{{ t('common.action.detail') }} ›</span>
    </div>
  </div>
</template>

<style scoped lang="scss">
.site-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  background: var(--eh-panel-bg);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
  transition:
    border-color 0.15s,
    box-shadow 0.15s;

  &.clickable {
    cursor: pointer;
  }

  &.clickable:hover {
    border-color: var(--el-color-primary-light-5);
    box-shadow: 0 2px 8px rgb(0 0 0 / 6%);
  }

  &.st-OVER {
    border-color: var(--el-color-danger-light-5);
  }

  &.st-OFFLINE {
    .sc-body {
      opacity: 0.6;
    }
  }
}

.sc-head {
  padding: 10px 12px 8px;
  border-bottom: 1px solid var(--eh-border);
}

.sc-name {
  display: flex;
  gap: 6px;
  align-items: center;
  min-width: 0;
}

.sc-title {
  flex: 1;
  min-width: 0;
  font-weight: 600;
}

.sc-lock {
  color: var(--el-color-success);
}

.sc-meta {
  display: flex;
  gap: 6px;
  align-items: center;
  margin-top: 6px;
}

.sc-mn {
  min-width: 0;
  font-size: 11px;
}

.sc-more {
  font-size: 11px;
}

.sc-body {
  flex: 1;
  padding: 4px 12px;
}

.sc-row {
  display: flex;
  gap: 6px;
  align-items: center;
  padding: 5px 0;
  font-size: 13px;
  border-bottom: 1px dashed var(--el-border-color-extra-light);

  &:last-child {
    border-bottom: 0;
  }

  &.over {
    background: linear-gradient(90deg, transparent, var(--el-color-danger-light-9));
  }
}

.sc-fn {
  flex: 1;
  min-width: 0;
  color: var(--el-text-color-regular);
}

.sc-code {
  margin-left: 4px;
  font-family: var(--eh-mono);
  font-size: 10.5px;
  color: var(--el-text-color-placeholder);
}

.sc-lim {
  font-size: 11px;
  color: var(--el-color-danger);
}

.sc-unit {
  width: 46px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.sc-empty {
  padding: 12px 0;
  font-size: 12.5px;
}

.sc-foot {
  display: flex;
  justify-content: space-between;
  padding: 7px 12px;
  font-size: 12px;
  border-top: 1px solid var(--eh-border);
}

.sc-link {
  color: var(--el-color-primary);
}

.dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
</style>
