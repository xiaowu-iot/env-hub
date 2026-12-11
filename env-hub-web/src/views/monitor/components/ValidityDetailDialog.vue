<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { validityApi } from '@/api/data'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { ValidityDay, ValidityDetailRow, ValidityHour } from '@/types/data'
import { VALIDITY_COLOR } from '@/utils/data'
import FlagBadge from '@/components/data/FlagBadge.vue'

/**
 * 完整性日历里一个小时的明细：各因子的判定、原因、标记，修正过的列出原值和修正值（8.1.1 b）。
 * 用后端给的这一小时起始时刻查，不按浏览器时区换算。
 */
const props = defineProps<{
  siteId: Id | null
  siteName?: string | null
  day: ValidityDay | null
  hour: ValidityHour | null
  version?: string | null
}>()
const visible = defineModel<boolean>({ default: false })
const { t, te } = useI18n()
const factors = useFactorStore()

const rows = shallowRef<ValidityDetailRow[]>([])
const loading = ref(false)

async function load() {
  const id = props.siteId
  const at = props.hour?.at
  if (!id || !at) return
  loading.value = true
  rows.value = []
  try {
    const list = await validityApi.detail(id, at)
    if (id === props.siteId && at === props.hour?.at) rows.value = list ?? []
  } catch {
    rows.value = []
  } finally {
    loading.value = false
  }
}

watch(
  () => [visible.value, props.hour?.at] as const,
  ([v]) => {
    if (v) void load()
  },
  { immediate: true },
)

const title = computed(() =>
  props.day && props.hour
    ? t('monitor.validity.detailTitle', {
        site: props.siteName ?? '',
        time: `${props.day.date} ${String(props.hour.hour).padStart(2, '0')}:00`,
      })
    : '',
)
const multiDau = computed(() => new Set(rows.value.map((r) => r.dauId)).size > 1)
const statusText = (s: string | null) => {
  const key = `monitor.validity.status.${s ?? 'NONE'}`
  return te(key) ? t(key) : (s ?? '')
}
const statusColor = (s: string | null) =>
  VALIDITY_COLOR[(s ?? 'NONE') as keyof typeof VALIDITY_COLOR] ?? '#9ca3af'
const show = (v: string | number | null | undefined) => (v == null || v === '' ? '—' : String(v))
</script>

<template>
  <el-dialog v-model="visible" :title="title" width="820px">
    <div v-if="hour" class="vd-head">
      <span>
        <i class="vd-dot" :style="{ background: statusColor(hour.status) }" />
        {{ statusText(hour.status) }}
      </span>
      <span v-if="hour.corrected" class="muted">{{ t('monitor.validity.correctedHint') }}</span>
    </div>
    <el-table v-loading="loading" :data="rows" size="small" max-height="60vh">
      <el-table-column :label="t('monitor.validity.factor')" min-width="160">
        <template #default="{ row }">
          {{ row.factorName || factors.nameOf(row.factorCode) || row.factorCode }}
          <span class="muted mono vd-code">{{ row.factorCode }}</span>
        </template>
      </el-table-column>
      <el-table-column v-if="multiDau" label="MN" width="200">
        <template #default="{ row }">
          <span class="mono">{{ row.mn ?? row.dauId ?? '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.status')" width="90">
        <template #default="{ row }">
          <i class="vd-dot" :style="{ background: statusColor(row.status) }" />
          {{ statusText(row.status) }}
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.flag')" width="70">
        <template #default="{ row }">
          <FlagBadge v-if="row.flag" :flag="row.flag" :version="version" />
          <span v-else class="muted">—</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.original')" width="110" align="right">
        <template #default="{ row }">
          <span class="mono">{{ show(row.originalValue) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.correctedValue')" width="110" align="right">
        <template #default="{ row }">
          <span class="mono" :class="{ 'vd-fixed': row.correctedValue != null }">
            {{ show(row.correctedValue) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.reason')" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="muted">{{ row.reasonText ?? row.reason ?? '' }}</span>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('common.message.noData') }}</span>
      </template>
    </el-table>
  </el-dialog>
</template>

<style scoped>
.vd-head {
  display: flex;
  gap: 16px;
  align-items: center;
  margin-bottom: 10px;
}

.vd-dot {
  display: inline-block;
  width: 9px;
  height: 9px;
  margin-right: 4px;
  border-radius: 2px;
}

.vd-code {
  margin-left: 4px;
  font-size: 11.5px;
}

.vd-fixed {
  color: var(--el-color-primary);
}
</style>
