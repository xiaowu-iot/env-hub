<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { commandCenterApi } from '@/api/command'
import { useTable } from '@/composables/useTable'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { CommandDetail } from '@/types/command'
import TablePager from '@/components/common/TablePager.vue'
import CommandRecordTable from '@/components/command/CommandRecordTable.vue'
import CommandDetailDialog from '@/components/command/CommandDetailDialog.vue'

/** 站点详情「命令」：这个站点的命令记录，快捷发送跳命令中心并带上数采仪 */
const props = defineProps<{ siteId: Id; dauId: Id | null }>()
const { t } = useI18n()
const router = useRouter()
const { can } = usePermission()

const table = useTable((q) => commandCenterApi.page({ ...q, siteId: props.siteId }), {}, { pageSize: 20 })
watch(
  () => props.siteId,
  () => void table.search(),
)

const detailVisible = ref(false)
const detailId = ref<Id | null>(null)
function showDetail(row: CommandDetail) {
  detailId.value = row.id
  detailVisible.value = true
}

function goSend() {
  void router.push({ name: 'commands', query: props.dauId ? { dauId: props.dauId } : {} })
}
</script>

<template>
  <div>
    <div class="scmd__bar">
      <span class="scmd__title">{{ t('monitor.site.commandTitle') }}</span>
      <el-button size="small" @click="table.load()">
        <el-icon><Refresh /></el-icon>
      </el-button>
      <el-button v-if="can('command:send') && dauId" size="small" type="primary" @click="goSend">
        <el-icon><Promotion /></el-icon>
        {{ t('monitor.site.toCommandCenter') }}
      </el-button>
    </div>
    <CommandRecordTable :rows="table.rows" :loading="table.loading" :show-site="false" @detail="showDetail" />
    <TablePager :table="table" :sizes="[20, 50]" />
    <CommandDetailDialog v-model="detailVisible" :command-id="detailId" />
  </div>
</template>

<style scoped>
.scmd__bar {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 10px;
}

.scmd__bar .el-icon + span,
.scmd__bar .el-icon {
  margin-right: 2px;
}

.scmd__title {
  flex: 1;
  font-weight: 600;
}
</style>
