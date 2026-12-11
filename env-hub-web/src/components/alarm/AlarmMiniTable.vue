<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { Alarm } from '@/types/alarm'
import { alarmTypeName, alarmValue, levelOf, statusOf } from '@/utils/alarm'
import { formatTime } from '@/utils/format'

/** 精简的报警表：首页最近报警、站点详情未处理报警共用，点一行看详情 */
withDefaults(defineProps<{ rows: Alarm[]; loading?: boolean; showSite?: boolean }>(), {
  loading: false,
  showSite: true,
})
const emit = defineEmits<{ detail: [alarm: Alarm] }>()
const { t } = useI18n()
</script>

<template>
  <el-table
    v-loading="loading && !rows.length"
    :data="rows"
    size="small"
    row-key="id"
    class="amt"
    @row-click="(row: Alarm) => emit('detail', row)"
  >
    <el-table-column :label="t('alarm.col.level')" width="76">
      <template #default="{ row }">
        <el-tag :type="levelOf(row.level).type" effect="dark" size="small">
          {{ levelOf(row.level).label }}
        </el-tag>
      </template>
    </el-table-column>
    <el-table-column :label="t('alarm.col.type')" width="120" show-overflow-tooltip>
      <template #default="{ row }">{{ alarmTypeName(row.type, row.typeName) }}</template>
    </el-table-column>
    <el-table-column v-if="showSite" :label="t('alarm.col.site')" min-width="150" show-overflow-tooltip>
      <template #default="{ row }">
        {{ row.siteName ?? row.targetName ?? '—' }}
        <span class="muted mono amt__mn">{{ row.mn ?? '' }}</span>
      </template>
    </el-table-column>
    <el-table-column :label="t('alarm.col.factorValue')" min-width="170" show-overflow-tooltip>
      <template #default="{ row }">
        <template v-if="row.factorCode">
          {{ row.factorName ?? row.factorCode }}
          <span class="mono text-danger">{{ alarmValue(row.value) }}</span>
          <span v-if="row.limitValue != null" class="muted mono">/ {{ alarmValue(row.limitValue) }}</span>
        </template>
        <span v-else class="muted">{{ alarmValue(row.value) }}</span>
      </template>
    </el-table-column>
    <el-table-column :label="t('alarm.col.firstAt')" width="150">
      <template #default="{ row }">
        <span class="mono">{{ formatTime(row.firstAt, 'MM-DD HH:mm:ss') }}</span>
      </template>
    </el-table-column>
    <el-table-column :label="t('alarm.col.count')" width="64" align="right" prop="count" />
    <el-table-column :label="t('common.label.status')" width="120">
      <template #default="{ row }">
        <el-tag :type="statusOf(row.status).type" size="small">{{ statusOf(row.status).label }}</el-tag>
        <el-tag v-if="row.recoveredAt" type="success" size="small" effect="plain" class="amt__rec">
          {{ t('alarm.list.recovered') }}
        </el-tag>
      </template>
    </el-table-column>
    <template #empty>
      <span class="muted">{{ t('alarm.list.empty') }}</span>
    </template>
  </el-table>
</template>

<style scoped>
.amt :deep(.el-table__row) {
  cursor: pointer;
}

.amt__mn {
  margin-left: 4px;
  font-size: 11.5px;
}

.amt__rec {
  margin-left: 4px;
}
</style>
