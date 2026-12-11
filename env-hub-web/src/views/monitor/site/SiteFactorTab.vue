<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { instrumentApi } from '@/api/ledger'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { Instrument, SiteFactor } from '@/types/ledger'
import { formatTime } from '@/utils/format'

/** 站点详情「设备与因子」：站点因子与限值、监测设备（只读），修改到台账 */
const props = defineProps<{ siteId: Id; factors: SiteFactor[]; version: string | null }>()
const { t } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const instruments = shallowRef<Instrument[]>([])
const loading = shallowRef(false)

async function load() {
  if (!can('instrument:view')) return
  loading.value = true
  try {
    const page = await instrumentApi.page({ siteId: props.siteId, keyword: '', page: 1, size: 200 })
    instruments.value = page.items
  } catch {
    instruments.value = []
  } finally {
    loading.value = false
  }
}
watch(() => props.siteId, load, { immediate: true })

const nameOf = (code: string | null, fallback?: string | null) =>
  (code && factorStore.nameOf(code)) || fallback || code || '—'
const instrumentOf = computed(() => {
  const map = new Map<string, Instrument>()
  instruments.value.forEach((i) => i.factorCode && map.set(i.factorCode, i))
  return map
})
const range = (i: Instrument) =>
  i.rangeLower == null && i.rangeUpper == null ? '—' : `${i.rangeLower ?? '—'} ~ ${i.rangeUpper ?? '—'}`
</script>

<template>
  <div>
    <div class="sf__title">
      {{ t('monitor.site.factorTitle') }}
      <router-link v-if="can('site:view')" :to="{ name: 'sites' }" class="sf__link">
        {{ t('monitor.site.editInLedger') }} ›
      </router-link>
    </div>
    <el-table :data="factors" size="small">
      <el-table-column :label="t('monitor.data.factor')" min-width="140">
        <template #default="{ row }">{{ nameOf(row.factorCode, row.factorName) }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.factor.code')" width="90">
        <template #default="{ row }">
          <span class="mono">{{ row.factorCode }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.factor.unit')" width="90">
        <template #default="{ row }">{{ row.unit ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.decimals')" width="70" align="right">
        <template #default="{ row }">{{ row.decimals ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.upperLimit')" width="80" align="right">
        <template #default="{ row }">{{ row.upperLimit ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.lowerLimit')" width="80" align="right">
        <template #default="{ row }">{{ row.lowerLimit ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.limitType')" width="90">
        <template #default="{ row }">
          {{ row.limitType ? t(`ledger.limitType.${row.limitType}`) : '—' }}
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.consecutiveN')" width="90" align="right">
        <template #default="{ row }">{{ row.consecutiveN ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.emission')" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.emission" size="small" type="success">{{ t('common.state.yes') }}</el-tag>
          <span v-else class="muted">{{ t('common.state.no') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.enabled')" width="70">
        <template #default="{ row }">
          <span :class="row.enabled ? '' : 'muted'">
            {{ row.enabled ? t('common.state.yes') : t('common.state.no') }}
          </span>
        </template>
      </el-table-column>
      <el-table-column v-if="can('instrument:view')" :label="t('monitor.site.instrumentSn')" min-width="210">
        <template #default="{ row }">
          <span class="mono">{{ instrumentOf.get(row.factorCode)?.sn ?? '—' }}</span>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('ledger.siteFactor.empty') }}</span>
      </template>
    </el-table>

    <template v-if="can('instrument:view')">
      <div class="sf__title sf__gap">
        {{ t('menu.instruments') }}
        <router-link :to="{ name: 'instruments' }" class="sf__link">
          {{ t('monitor.site.editInLedger') }} ›
        </router-link>
      </div>
      <el-table v-loading="loading" :data="instruments" size="small">
        <el-table-column :label="t('ledger.instrument.sn')" min-width="210">
          <template #default="{ row }">
            <span class="mono">{{ row.sn }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.factor')" min-width="140">
          <template #default="{ row }">
            {{ nameOf(row.factorCode, row.factorName) }}
            <span class="muted mono">{{ row.factorCode ?? '' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.dau')" min-width="200">
          <template #default="{ row }">
            <span class="mono">{{ row.mn ?? row.dauId }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.vendor')" min-width="110">
          <template #default="{ row }">{{ row.vendor ?? '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.model')" min-width="110">
          <template #default="{ row }">{{ row.model ?? '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.range')" width="120">
          <template #default="{ row }">{{ range(row as Instrument) }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.installedAt')" width="110">
          <template #default="{ row }">{{ formatTime(row.installedAt, 'YYYY-MM-DD') }}</template>
        </el-table-column>
        <template #empty>
          <span class="muted">{{ t('monitor.site.noInstruments') }}</span>
        </template>
      </el-table>
    </template>
  </div>
</template>

<style scoped>
.sf__title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
  font-weight: 600;
}

.sf__gap {
  margin-top: 18px;
}

.sf__link {
  font-size: 13px;
  font-weight: 400;
}
</style>
