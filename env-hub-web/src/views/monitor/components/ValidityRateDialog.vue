<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { ValidityRate, ValidityRateCounts } from '@/types/data'
import { formatRate } from '@/utils/data'

/**
 * 有效传输率明细：站点合计和各因子的应传、收到、有效（含修正）、无效、缺数、停运小时数，
 * 传输率、有效率、传输有效率，以及按 75% 规则的日数据有效率。
 */
const props = defineProps<{ rate: ValidityRate | null; siteName?: string | null; month: string }>()
const visible = defineModel<boolean>({ default: false })
const { t } = useI18n()

type Row = ValidityRateCounts & { factorCode: string; factorName: string | null; total?: boolean }

const rows = computed<Row[]>(() => {
  const r = props.rate
  if (!r) return []
  return [
    { ...r, factorCode: '', factorName: t('monitor.validity.rateTotal'), total: true },
    ...(r.details ?? []),
  ]
})
const pct = (v: number | null | undefined) => (v == null ? '—' : `${formatRate(v)}%`)
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="t('monitor.validity.rateTitle', { site: siteName ?? '', month })"
    width="980px"
  >
    <div v-if="rate" class="vr-head">
      <span>
        {{ t('monitor.validity.transmissionRate') }}
        <b class="mono">{{ pct(rate.transmissionValidRate) }}</b>
      </span>
      <span>
        {{ t('monitor.validity.dayValidRate') }}
        <b class="mono">{{ pct(rate.dayValidRate) }}</b>
        <span class="muted">({{ rate.validDays }} / {{ rate.expectedDays }})</span>
      </span>
    </div>
    <el-table
      :data="rows"
      size="small"
      border
      max-height="60vh"
      :row-class-name="({ row }) => (row.total ? 'vr-total' : '')"
    >
      <el-table-column :label="t('monitor.validity.factor')" min-width="150" fixed="left">
        <template #default="{ row }">
          {{ row.factorName ?? row.factorCode }}
          <span v-if="!row.total" class="muted mono vr-code">{{ row.factorCode }}</span>
        </template>
      </el-table-column>
      <el-table-column
        :label="t('monitor.validity.expected')"
        prop="expectedHours"
        width="70"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.received')"
        prop="receivedHours"
        width="70"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.status.VALID')"
        prop="validHours"
        width="70"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.status.CORRECTED')"
        prop="correctedHours"
        width="76"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.status.INVALID')"
        prop="invalidHours"
        width="70"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.status.MISSING')"
        prop="missingHours"
        width="70"
        align="right"
      />
      <el-table-column
        :label="t('monitor.validity.status.STOPPED')"
        prop="stoppedHours"
        width="70"
        align="right"
      />
      <el-table-column :label="t('monitor.validity.trRate')" width="86" align="right">
        <template #default="{ row }">{{ pct(row.transmissionRate) }}</template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.vRate')" width="86" align="right">
        <template #default="{ row }">{{ pct(row.validRate) }}</template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.transmissionRate')" width="100" align="right">
        <template #default="{ row }">
          <b>{{ pct(row.transmissionValidRate) }}</b>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.validity.validDays')" width="90" align="right">
        <template #default="{ row }">{{ row.validDays }} / {{ row.expectedDays }}</template>
      </el-table-column>
    </el-table>
    <div class="muted vr-note">{{ t('monitor.validity.rateNote') }}</div>
  </el-dialog>
</template>

<style scoped>
.vr-head {
  display: flex;
  gap: 24px;
  margin-bottom: 10px;
}

.vr-code {
  margin-left: 4px;
  font-size: 11.5px;
}

.vr-note {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.6;
}

:deep(.vr-total) {
  font-weight: 600;
  background: var(--el-fill-color-light);
}
</style>
