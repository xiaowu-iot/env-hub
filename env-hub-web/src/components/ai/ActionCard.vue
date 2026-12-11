<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import type { ActionView } from '@/types/ai'
import { formatTime } from '@/utils/format'
import JsonBlock from '@/components/common/JsonBlock.vue'

/**
 * 待确认卡片：助手想做的写操作（下发命令、确认 / 关闭报警）只生成卡片，人看清楚参数后点确认才执行。
 * editableFields 里的字段确认前可以改（比如命令参数、备注），只把改过的作为 overrides 发给后端。
 */
const props = defineProps<{ action: ActionView }>()
const emit = defineEmits<{ updated: [action: ActionView] }>()
const { t, te } = useI18n()
const busy = ref(false)
const reason = ref('')

const STATUS_TYPES: Record<string, 'warning' | 'success' | 'danger' | 'info' | 'primary'> = {
  PENDING: 'warning',
  EXECUTING: 'primary',
  SUCCEEDED: 'success',
  FAILED: 'danger',
  REJECTED: 'info',
  EXPIRED: 'info',
}
const status = computed(() => props.action.status)
const statusText = computed(() =>
  te(`ai.action.status.${status.value}`) ? t(`ai.action.status.${status.value}`) : status.value,
)

const payload = computed(() => props.action.payload ?? {})
const editable = computed(() => props.action.editableFields ?? [])
/** 可改字段：对象按 JSON 文本编辑，其余按文字编辑，布尔用开关 */
const toText = (v: unknown) => (v == null ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v))
const overrides = reactive<Record<string, string | boolean>>(
  Object.fromEntries(
    (props.action.editableFields ?? []).map((f) => {
      const v = (props.action.payload ?? {})[f]
      return [f, typeof v === 'boolean' ? v : toText(v)]
    }),
  ),
)
const isBool = (f: string) => typeof payload.value[f] === 'boolean'

/** 改过的字段按原来的类型转回去 */
function changedOverrides(): Record<string, unknown> | undefined {
  const out: Record<string, unknown> = {}
  for (const f of editable.value) {
    const original = payload.value[f]
    const v = overrides[f] ?? ''
    if (typeof v === 'boolean') {
      if (v !== original) out[f] = v
      continue
    }
    if (v === toText(original)) continue
    if (typeof original === 'number' && v.trim() !== '' && Number.isFinite(Number(v))) out[f] = Number(v)
    else if (original != null && typeof original === 'object') {
      try {
        out[f] = JSON.parse(v)
      } catch {
        out[f] = v
      }
    } else out[f] = v
  }
  return Object.keys(out).length ? out : undefined
}

const fieldLabel = (f: string) => (te(`ai.action.field.${f}`) ? t(`ai.action.field.${f}`) : f)

async function confirm() {
  busy.value = true
  try {
    const result = await aiApi.confirmAction(props.action.id, changedOverrides())
    const failed = result.status === 'FAILED' || result.success === false
    ElMessage[failed ? 'error' : 'success'](
      result.result?.message || t(failed ? 'ai.action.failed' : 'ai.action.done'),
    )
    emit('updated', result)
  } catch {
    // 已提示
  } finally {
    busy.value = false
  }
}

async function reject() {
  busy.value = true
  try {
    emit('updated', await aiApi.rejectAction(props.action.id, reason.value.trim() || undefined))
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
    <template v-if="status === 'PENDING'">
      <el-form v-if="editable.length" label-width="110px" size="small" class="action__edit" @submit.prevent>
        <el-form-item v-for="f in editable" :key="f" :label="fieldLabel(f)">
          <el-switch
            v-if="isBool(f)"
            :model-value="overrides[f] === true"
            @update:model-value="(v: string | number | boolean) => (overrides[f] = !!v)"
          />
          <el-input
            v-else
            :model-value="String(overrides[f])"
            @update:model-value="(v: string) => (overrides[f] = v)"
          />
        </el-form-item>
      </el-form>
      <el-input
        v-model="reason"
        size="small"
        maxlength="255"
        :placeholder="t('ai.action.reasonPlaceholder')"
        class="action__reason"
      />
      <div class="action__ops">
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
    </template>
    <template v-else>
      <div v-if="action.result?.message" class="action__message">{{ action.result.message }}</div>
      <div v-if="action.result?.data != null" class="action__result">
        <JsonBlock :value="action.result.data" max-height="140px" />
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

    .action__message {
      color: var(--el-color-danger);
    }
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

  &__edit {
    margin-top: 8px;
  }

  &__reason {
    margin-top: 6px;
  }

  &__message {
    margin-top: 6px;
    font-size: 13px;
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
