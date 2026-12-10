<script setup lang="ts">
import { watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { commandApi } from '@/api/ledger'
import { useTable } from '@/composables/useTable'
import type { Id } from '@/types/common'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'

/** 数采仪的命令记录（命令中心在 M2，这里先只读） */
const props = defineProps<{ dauId: Id }>()
const { t, te } = useI18n()

const table = useTable((q) => commandApi.page({ ...q, dauId: props.dauId }), {}, { pageSize: 20 })
watch(
  () => props.dauId,
  () => void table.search(),
)

const cnName = (cn: string, fallback: string | null) =>
  te(`hj212.cn.${cn}`) ? t(`hj212.cn.${cn}`) : (fallback ?? '')

defineExpose({ reload: () => table.load() })
</script>

<template>
  <div>
    <el-table v-loading="table.loading" :data="table.rows" row-key="id" size="small">
      <el-table-column :label="t('ledger.command.sentAt')" width="150">
        <template #default="{ row }">{{ formatTime(row.sentAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.command.cn')" min-width="160">
        <template #default="{ row }">
          <span class="mono">{{ row.cn }}</span>
          <span class="ml-6">{{ cnName(row.cn, row.cnName) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.status')" width="90">
        <template #default="{ row }">
          <el-tooltip :disabled="!row.error" :content="row.error ?? ''" placement="top">
            <span><CommandStatusTag :status="row.status" /></span>
          </el-tooltip>
        </template>
      </el-table-column>
      <el-table-column label="QnRtn / ExeRtn" width="110">
        <template #default="{ row }">
          <span class="mono">{{ row.qnRtn ?? '—' }} / {{ row.exeRtn ?? '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.command.attempts')" width="70" align="right" prop="attempts" />
      <el-table-column :label="t('ledger.command.dataCount')" width="70" align="right" prop="dataCount" />
      <el-table-column :label="t('ledger.command.sourceLabel')" width="90">
        <template #default="{ row }">
          {{
            te(`ledger.command.source.${row.source}`) ? t(`ledger.command.source.${row.source}`) : row.source
          }}
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.command.operator')" width="90">
        <template #default="{ row }">{{ row.operator ?? '—' }}</template>
      </el-table-column>
    </el-table>
    <TablePager :table="table" :sizes="[20, 50]" />
  </div>
</template>
