<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useTable } from '@/composables/useTable'
import type { CallPurpose } from '@/types/ai'
import { rangeShortcuts } from '@/utils/dates'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'

/** 模型调用日志：每次调模型的用途、模型、成败、耗时、token 用量（不存提示词） */
const { t, te } = useI18n()
const PURPOSES: CallPurpose[] = ['AGENT', 'EXPLAIN', 'DIAGNOSE', 'ANOMALY', 'PATROL', 'TEST']
const range = ref<[Date, Date] | null>(null)
const table = useTable(
  (q) =>
    aiApi.callLogs({
      ...q,
      begin: range.value?.[0].toISOString(),
      end: range.value?.[1].toISOString(),
    }),
  { purpose: '' as CallPurpose | '', success: undefined as boolean | undefined },
)
const purposeText = (p: string) => (te(`ai.log.purpose.${p}`) ? t(`ai.log.purpose.${p}`) : p)
</script>

<template>
  <div>
    <div class="eh-query">
      <el-select
        v-model="table.query.purpose"
        :placeholder="t('ai.log.purposeLabel')"
        clearable
        style="width: 150px"
        @change="table.search()"
      >
        <el-option v-for="p in PURPOSES" :key="p" :value="p" :label="purposeText(p)" />
      </el-select>
      <el-select
        v-model="table.query.success"
        :placeholder="t('ai.log.result')"
        clearable
        style="width: 120px"
        @change="table.search()"
      >
        <el-option :value="true" :label="t('ai.log.success')" />
        <el-option :value="false" :label="t('ai.log.failure')" />
      </el-select>
      <el-date-picker
        v-model="range"
        type="datetimerange"
        :shortcuts="rangeShortcuts"
        format="YYYY-MM-DD HH:mm"
        style="width: 340px"
        @change="table.search()"
      />
      <el-button @click="table.load()">
        <el-icon><Refresh /></el-icon>
      </el-button>
    </div>
    <el-table v-loading="table.loading" :data="table.rows" row-key="id" class="log-table">
      <el-table-column :label="t('common.label.time')" width="170">
        <template #default="{ row }">{{ formatTime(row.occurredAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.purposeLabel')" width="110">
        <template #default="{ row }">{{ purposeText(row.purpose) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.model.model')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono">{{ row.model || '—' }}</span>
          <span v-if="row.provider" class="muted ml-6">{{ row.provider }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.log.result')" width="80">
        <template #default="{ row }">
          <el-tag :type="row.success ? 'success' : 'danger'" size="small">
            {{ row.success ? t('ai.log.success') : t('ai.log.failure') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.log.duration')" width="100" align="right">
        <template #default="{ row }">{{ row.durationMs }} ms</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.tokens')" width="130" align="right">
        <template #default="{ row }">{{ row.inputTokens }} / {{ row.outputTokens }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.error')" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">{{ row.error || '' }}</template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('common.message.noData') }}</span>
      </template>
    </el-table>
    <TablePager :table="table" />
  </div>
</template>

<style scoped>
.log-table {
  margin-top: 10px;
}
</style>
