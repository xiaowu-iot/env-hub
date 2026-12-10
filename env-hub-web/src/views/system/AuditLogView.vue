<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { ref } from 'vue'
import { auditApi } from '@/api/system'
import { useTable } from '@/composables/useTable'
import type { AuditQuery } from '@/types/system'
import { rangeParams, rangeShortcuts } from '@/utils/dates'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'

const { t } = useI18n()

const range = ref<[Date, Date] | null>(null)
const table = useTable((q) => auditApi.auditLogs({ ...q, ...rangeParams(range.value) }), {
  username: '',
  module: '',
  success: undefined,
} as AuditQuery)

function reset() {
  range.value = null
  void table.reset()
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="table.search()">
        <el-form-item>
          <el-input v-model="table.query.username" :placeholder="t('system.field.username')" clearable />
        </el-form-item>
        <el-form-item>
          <el-input v-model="table.query.module" :placeholder="t('system.audit.moduleHint')" clearable />
        </el-form-item>
        <el-form-item>
          <el-select v-model="table.query.success" :placeholder="t('system.result.title')" clearable>
            <el-option :label="t('system.result.success')" :value="true" />
            <el-option :label="t('system.result.failed')" :value="false" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-date-picker
            v-model="range"
            type="datetimerange"
            :shortcuts="rangeShortcuts"
            :start-placeholder="t('system.audit.start')"
            :end-placeholder="t('system.audit.end')"
            style="width: 340px"
          />
        </el-form-item>
        <el-button type="primary" native-type="submit">
          <el-icon><Search /></el-icon>
          {{ t('common.action.search') }}
        </el-button>
        <el-button @click="reset">{{ t('common.action.reset') }}</el-button>
      </el-form>
    </div>
    <div class="eh-card eh-table-card">
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column :label="t('common.label.time')" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="username" :label="t('system.audit.user')" width="120" />
        <el-table-column prop="module" :label="t('system.audit.module')" width="100" />
        <el-table-column prop="action" :label="t('system.audit.action')" width="160" />
        <el-table-column
          prop="target"
          :label="t('system.audit.target')"
          min-width="180"
          show-overflow-tooltip
        />
        <el-table-column :label="t('system.result.title')" width="90">
          <template #default="{ row }">
            <el-tooltip v-if="!row.success" :content="row.error ?? ''" placement="top">
              <el-tag type="danger" size="small">{{ t('system.result.failed') }}</el-tag>
            </el-tooltip>
            <el-tag v-else type="success" size="small">{{ t('system.result.success') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('system.audit.duration')" width="90">
          <template #default="{ row }">{{ row.durationMs }} ms</template>
        </el-table-column>
        <el-table-column prop="ip" label="IP" width="140" />
      </el-table>
      <TablePager :table="table" />
    </div>
  </div>
</template>
