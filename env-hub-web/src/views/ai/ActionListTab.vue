<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useInterval } from '@/composables/useInterval'
import { useTable } from '@/composables/useTable'
import { useAiStore } from '@/stores/ai'
import type { ActionStatus, ActionView } from '@/types/ai'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import ActionCard from '@/components/ai/ActionCard.vue'

/**
 * 待确认动作：助手和 MCP 客户端提出的写操作（下发命令、确认 / 关闭报警）都先存成动作，人看清参数后确认才执行。
 * 对话里的动作在对话里就能处理；MCP 客户端生成的只能在这里处理。发起人本人或有 ai:manage 的人能看到和处理。
 */
const { t, te } = useI18n()
const ai = useAiStore()
const STATUSES: ActionStatus[] = ['PENDING', 'EXECUTING', 'SUCCEEDED', 'FAILED', 'REJECTED', 'EXPIRED']
const STATUS_TYPES: Record<ActionStatus, 'warning' | 'success' | 'danger' | 'info' | 'primary'> = {
  PENDING: 'warning',
  EXECUTING: 'primary',
  SUCCEEDED: 'success',
  FAILED: 'danger',
  REJECTED: 'info',
  EXPIRED: 'info',
}

const table = useTable((q) => aiApi.actions({ ...q, status: q.status || undefined }), {
  status: 'PENDING' as ActionStatus | '',
})
const statusText = (s: string) => (te(`ai.action.status.${s}`) ? t(`ai.action.status.${s}`) : s)
const sourceText = (s: string) => (te(`ai.log.source.${s}`) ? t(`ai.log.source.${s}`) : s)

const detail = shallowRef<ActionView | null>(null)
const detailVisible = ref(false)

async function open(row: ActionView) {
  detail.value = row
  detailVisible.value = true
  // 列表可能是旧的：打开时取一次最新状态
  const fresh = await aiApi.action(row.id).catch(() => null)
  if (fresh && detail.value?.id === fresh.id) detail.value = fresh
}

function onUpdated(updated: ActionView) {
  detail.value = updated
  void table.load()
  void ai.refreshPending()
}

function reload() {
  void table.load()
  void ai.refreshPending()
}

// 别处（对话、其他人）也可能处理了：页面在前台时定时刷新
useInterval(reload, 30_000)

defineExpose({ reload })
</script>

<template>
  <div class="actions">
    <div class="eh-query">
      <el-select
        v-model="table.query.status"
        :placeholder="t('ai.action.allStatuses')"
        clearable
        style="width: 140px"
        @change="table.search()"
      >
        <el-option v-for="s in STATUSES" :key="s" :value="s" :label="statusText(s)" />
      </el-select>
      <el-button @click="reload">
        <el-icon><Refresh /></el-icon>
      </el-button>
      <span class="muted actions__intro">{{ t('ai.action.intro') }}</span>
    </div>
    <el-table v-loading="table.loading" :data="table.rows" row-key="id" class="actions__table">
      <el-table-column :label="t('ai.action.createdAt')" width="160">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.log.sourceLabel')" width="100">
        <template #default="{ row }">{{ sourceText(row.source) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.action.requester')" width="120" show-overflow-tooltip>
        <template #default="{ row }">{{ row.username || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.action.content')" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.title || row.tool }}
          <span class="muted mono actions__tool">{{ row.tool }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.status')" width="100">
        <template #default="{ row }">
          <el-tag :type="STATUS_TYPES[row.status as ActionStatus] ?? 'info'" size="small">
            {{ statusText(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.action.handled')" width="190" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.decidedBy" class="muted">
            {{ row.decidedBy }} · {{ formatTime(row.decidedAt) }}
          </span>
          <!-- 没人处理就失败的（比如进程重启时正在执行，标成「执行中断」）显示原因 -->
          <span v-else-if="row.status === 'FAILED' && row.result?.message" class="text-danger">
            {{ row.result.message }}
          </span>
          <span v-else-if="row.status === 'PENDING' && row.expiresAt" class="muted">
            {{ t('ai.action.expiresAt', { time: formatTime(row.expiresAt, 'MM-DD HH:mm') }) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.actions')" width="90" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="open(row as ActionView)">
            {{ row.status === 'PENDING' ? t('ai.action.handle') : t('ai.action.view') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('ai.action.empty') }}</span>
      </template>
    </el-table>
    <TablePager :table="table" />

    <el-drawer v-model="detailVisible" :title="t('ai.action.detailTitle')" size="520px">
      <template v-if="detail">
        <el-descriptions :column="1" size="small" border class="actions__meta">
          <el-descriptions-item :label="t('ai.log.sourceLabel')">
            {{ sourceText(detail.source) }}
          </el-descriptions-item>
          <el-descriptions-item :label="t('ai.action.requester')">
            {{ detail.username || '—' }}
          </el-descriptions-item>
          <el-descriptions-item :label="t('ai.action.createdAt')">
            {{ formatTime(detail.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item :label="t('ai.log.tool')">
            <span class="mono">{{ detail.tool }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.permission" :label="t('ai.action.permission')">
            <span class="mono">{{ detail.permission }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <ActionCard :key="`${detail.id}-${detail.status}`" :action="detail" @updated="onUpdated" />
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.actions__intro {
  margin-left: auto;
  font-size: 12.5px;
}

.actions__tool {
  margin-left: 6px;
  font-size: 12px;
}

.actions__meta {
  margin-bottom: 8px;
}
</style>
