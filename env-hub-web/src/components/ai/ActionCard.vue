<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import type { ActionView } from '@/types/ai'
import { formatTime } from '@/utils/format'
import JsonBlock from '@/components/common/JsonBlock.vue'

/**
 * 待确认卡片：助手想做的写操作（下发命令、确认 / 关闭报警）只生成卡片，人看清楚参数后点确认才执行。
 */
const props = defineProps<{ action: ActionView }>()
const emit = defineEmits<{ updated: [action: ActionView] }>()
const { t, te } = useI18n()
const busy = ref(false)

const STATUS_TYPES: Record<string, 'warning' | 'success' | 'danger' | 'info' | 'primary'> = {
  PENDING: 'warning',
  EXECUTING: 'primary',
  SUCCEEDED: 'success',
  FAILED: 'danger',
  REJECTED: 'info',
  EXPIRED: 'info',
}
const status = computed(() => String(props.action.status ?? '').toUpperCase())
const statusText = computed(() =>
  te(`ai.action.status.${status.value}`) ? t(`ai.action.status.${status.value}`) : status.value,
)

async function confirm() {
  busy.value = true
  try {
    const result = await aiApi.confirmAction(props.action.id)
    const failed = result?.success === false || String(result?.status).toUpperCase() === 'FAILED'
    ElMessage[failed ? 'error' : 'success'](t(failed ? 'ai.action.failed' : 'ai.action.done'))
    emit('updated', result ?? { ...props.action, status: 'SUCCEEDED' })
  } catch {
    // 已提示
  } finally {
    busy.value = false
  }
}

async function reject() {
  busy.value = true
  try {
    const result = await aiApi.rejectAction(props.action.id)
    emit('updated', result ?? { ...props.action, status: 'REJECTED' })
  } catch {
    // 已提示
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="action" :class="status.toLowerCase()">
    <div class="action__head">
      <el-icon><Warning /></el-icon>
      <b class="flex-1">{{ action.title || action.tool }}</b>
      <el-tag :type="STATUS_TYPES[status] ?? 'info'" size="small">{{ statusText }}</el-tag>
    </div>
    <div v-if="action.detail" class="action__detail">{{ action.detail }}</div>
    <el-collapse v-if="action.payload" class="action__payload">
      <el-collapse-item :title="t('ai.action.payload')">
        <JsonBlock :value="action.payload" max-height="180px" />
      </el-collapse-item>
    </el-collapse>
    <div v-if="status === 'PENDING'" class="action__ops">
      <span class="muted">
        {{
          action.expiresAt ? t('ai.action.validUntil', { time: formatTime(action.expiresAt, 'HH:mm') }) : ''
        }}
      </span>
      <el-button size="small" :disabled="busy" @click="reject">{{ t('ai.action.reject') }}</el-button>
      <el-button size="small" type="primary" :loading="busy" @click="confirm">
        {{ t('ai.action.confirm') }}
      </el-button>
    </div>
    <template v-else>
      <div v-if="action.error" class="action__error">{{ action.error }}</div>
      <div v-if="action.result != null" class="action__result">
        <JsonBlock :value="action.result" max-height="140px" />
      </div>
      <div v-if="action.decidedBy" class="muted action__by">
        {{ t('ai.action.decidedBy', { user: action.decidedBy, time: formatTime(action.decidedAt) }) }}
      </div>
    </template>
  </div>
</template>

<style scoped lang="scss">
.action {
  padding: 10px 12px;
  margin: 6px 0;
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: 6px;

  &.succeeded {
    background: var(--el-color-success-light-9);
    border-color: var(--el-color-success-light-5);
  }

  &.failed {
    background: var(--el-color-danger-light-9);
    border-color: var(--el-color-danger-light-5);
  }

  &.rejected,
  &.expired {
    background: var(--el-fill-color-light);
    border-color: var(--eh-border);
  }

  &__head {
    display: flex;
    gap: 6px;
    align-items: center;
  }

  &__detail {
    margin-top: 6px;
    font-size: 13px;
    white-space: pre-wrap;
  }

  &__payload {
    margin-top: 6px;
    --el-collapse-header-height: 30px;
    --el-collapse-header-bg-color: transparent;
    --el-collapse-content-bg-color: transparent;
  }

  &__ops {
    display: flex;
    gap: 6px;
    align-items: center;
    justify-content: flex-end;
    margin-top: 8px;

    .muted {
      margin-right: auto;
      font-size: 12px;
    }
  }

  &__error {
    margin-top: 6px;
    font-size: 13px;
    color: var(--el-color-danger);
  }

  &__result {
    margin-top: 6px;
  }

  &__by {
    margin-top: 6px;
    font-size: 12px;
  }
}
</style>
