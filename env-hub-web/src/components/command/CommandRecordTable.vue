<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { CommandDetail } from '@/types/command'
import { formatTime } from '@/utils/format'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'

/** 命令记录表：命令中心和站点详情的「命令」页签共用 */
withDefaults(defineProps<{ rows: CommandDetail[]; loading?: boolean; showSite?: boolean }>(), {
  loading: false,
  showSite: true,
})
const emit = defineEmits<{ detail: [row: CommandDetail] }>()
const { t, te } = useI18n()

const cnName = (cn: string, fallback: string | null) =>
  te(`hj212.cn.${cn}`) ? t(`hj212.cn.${cn}`) : (fallback ?? '')

/** 参数摘要：有 params 用 params（密码已由后端打码），否则用 payload 原文 */
function paramsText(row: CommandDetail): string {
  if (row.params && typeof row.params === 'object') {
    const parts = Object.entries(row.params).map(([k, v]) => `${k}=${String(v)}`)
    if (parts.length) return parts.join('; ')
  }
  return row.payload || '—'
}

const sourceLabel = (s: string) => (te(`ledger.command.source.${s}`) ? t(`ledger.command.source.${s}`) : s)
</script>

<template>
  <el-table v-loading="loading" :data="rows" row-key="id" size="small">
    <el-table-column :label="t('ledger.command.sentAt')" width="150">
      <template #default="{ row }">
        <span class="mono">{{ formatTime(row.sentAt) }}</span>
      </template>
    </el-table-column>
    <el-table-column
      v-if="showSite"
      :label="t('command.record.device')"
      min-width="170"
      show-overflow-tooltip
    >
      <template #default="{ row }">
        <div>{{ row.siteName ?? '—' }}</div>
        <div class="muted mono mn">{{ row.mn ?? '—' }}</div>
      </template>
    </el-table-column>
    <el-table-column :label="t('ledger.command.cn')" min-width="170">
      <template #default="{ row }">
        <span class="mono">{{ row.cn }}</span>
        <span class="ml-6">{{ cnName(row.cn, row.cnName) }}</span>
      </template>
    </el-table-column>
    <el-table-column :label="t('command.record.params')" min-width="180" show-overflow-tooltip>
      <template #default="{ row }">
        <span class="mono muted">{{ paramsText(row as CommandDetail) }}</span>
      </template>
    </el-table-column>
    <el-table-column :label="t('common.label.status')" width="96">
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
    <el-table-column :label="t('ledger.command.dataCount')" width="80" align="right" prop="dataCount" />
    <el-table-column :label="t('ledger.command.sourceLabel')" width="90">
      <template #default="{ row }">{{ sourceLabel(row.source) }}</template>
    </el-table-column>
    <el-table-column :label="t('ledger.command.operator')" width="100" show-overflow-tooltip>
      <template #default="{ row }">{{ row.operator ?? '—' }}</template>
    </el-table-column>
    <el-table-column :label="t('common.label.actions')" width="70" fixed="right">
      <template #default="{ row }">
        <el-button link type="primary" @click="emit('detail', row as CommandDetail)">
          {{ t('common.action.detail') }}
        </el-button>
      </template>
    </el-table-column>
  </el-table>
</template>

<style scoped>
.mn {
  font-size: 11.5px;
}
</style>
