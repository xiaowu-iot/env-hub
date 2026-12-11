<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useTable } from '@/composables/useTable'
import type { ToolSource } from '@/types/ai'
import { rangeShortcuts } from '@/utils/dates'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'

/** 工具调用日志：平台助手、MCP、运维值守、辅助功能调了哪些工具，参数已打码 */
const { t, te } = useI18n()
const SOURCES: ToolSource[] = ['AGENT', 'MCP', 'PATROL', 'ASSIST']
const range = ref<[Date, Date] | null>(null)
const table = useTable(
  (q) =>
    aiApi.toolLogs({
      ...q,
      begin: range.value?.[0].toISOString(),
      end: range.value?.[1].toISOString(),
    }),
  { source: '' as ToolSource | '', tool: '' },
)
const sourceText = (s: string) => (te(`ai.log.source.${s}`) ? t(`ai.log.source.${s}`) : s)
const OUTCOME_TYPE: Record<string, 'success' | 'warning' | 'danger' | 'info'> = {
  DATA: 'success',
  ACTION: 'warning',
  CONFIRMED: 'success',
  REJECTED: 'info',
  ERROR: 'danger',
  FAILED: 'danger',
}
</script>

<template>
  <div>
    <div class="eh-query">
      <el-select
        v-model="table.query.source"
        :placeholder="t('ai.log.sourceLabel')"
        clearable
        style="width: 140px"
        @change="table.search()"
      >
        <el-option v-for="s in SOURCES" :key="s" :value="s" :label="sourceText(s)" />
      </el-select>
      <el-input
        v-model="table.query.tool"
        :placeholder="t('ai.log.tool')"
        clearable
        style="width: 200px"
        @change="table.search()"
      />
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
      <el-table-column :label="t('ai.log.sourceLabel')" width="100">
        <template #default="{ row }">{{ sourceText(row.source) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.user')" width="110">
        <template #default="{ row }">{{ row.username || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.tool')" width="180">
        <template #default="{ row }">
          <span class="mono">{{ row.tool }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.log.result')" width="100">
        <template #default="{ row }">
          <el-tag :type="OUTCOME_TYPE[row.outcome] ?? 'info'" size="small">{{ row.outcome }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.log.summary')" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.summary || '' }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.arguments')" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono">{{ row.arguments || '' }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.log.duration')" width="100" align="right">
        <template #default="{ row }">{{ row.durationMs }} ms</template>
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
