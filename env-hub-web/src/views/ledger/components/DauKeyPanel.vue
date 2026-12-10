<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { commandApi, dauApi } from '@/api/ledger'
import { useCommandWatch } from '@/composables/useCommandWatch'
import { usePermission } from '@/composables/usePermission'
import type { CommandRecord, Dau, DauKey } from '@/types/ledger'
import { formatHjTime, KEY_PATTERN } from '@/utils/hj212'
import { formatTime } from '@/utils/format'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'

/**
 * 密钥面板：只显示指纹和时间，不出现明文。换钥（平台主动下发 1014）、重置为初始密钥、登记初始密钥。
 */
const props = defineProps<{ dau: Dau }>()
const emit = defineEmits<{ changed: [] }>()
const { t } = useI18n()
const { can } = usePermission()

/** 有效期 90 天（6.4.3 c） */
const KEY_LIFE_DAYS = 90
/** 提前多少天算「即将到期」，和后端 eh.hj212.key.remind-days 缺省值一致 */
const REMIND_DAYS = 7

const keys = shallowRef<DauKey[]>([])
const history = shallowRef<CommandRecord[]>([])
const loading = ref(false)
const watcher = useCommandWatch()

const current = computed(() => keys.value.find((k) => k.kind === 'CURRENT'))
const previous = computed(() => keys.value.find((k) => k.kind === 'PREVIOUS'))
const initial = computed(() => keys.value.find((k) => k.kind === 'INITIAL'))
const version = computed(() =>
  props.dau.protocolVersion === 'AUTO' ? props.dau.detectedVersion : props.dau.protocolVersion,
)
const noCrypto = computed(
  () => (version.value === '2017' || version.value === '2005') && props.dau.encryptMode === 'NONE',
)

const daysLeft = computed(() => {
  if (props.dau.keyDaysLeft != null) return props.dau.keyDaysLeft
  const exp = current.value?.expiresAt
  return exp ? Math.floor((Date.parse(exp) - Date.now()) / 86_400_000) : null
})
const keyState = computed(() => {
  if (daysLeft.value == null) return 'inUse'
  if (daysLeft.value < 0) return 'expired'
  const expiring = props.dau.keyExpiring ?? daysLeft.value <= REMIND_DAYS
  return expiring ? 'expiring' : 'inUse'
})
const usedPercent = computed(() =>
  daysLeft.value == null
    ? 0
    : Math.min(100, Math.max(2, Math.round(100 - (daysLeft.value / KEY_LIFE_DAYS) * 100))),
)

async function load() {
  loading.value = true
  try {
    keys.value = await dauApi.keys(props.dau.id)
  } catch {
    keys.value = []
  } finally {
    loading.value = false
  }
  if (!can('command:view')) return
  try {
    const page = await commandApi.page({ dauId: props.dau.id, page: 1, size: 50 })
    history.value = page.items.filter((c) => c.cn === '1014')
  } catch {
    history.value = []
  }
}

watch(() => props.dau.id, load, { immediate: true })

function onCommandDone(r: CommandRecord | null) {
  if (r?.status === 'SUCCESS') ElMessage.success(t('ledger.key.commandSucceeded'))
  else if (r) ElMessage.warning(t('ledger.key.commandFailed'))
  void load()
  emit('changed')
}

async function rotate() {
  try {
    await ElMessageBox.confirm(t('ledger.key.rotateConfirm'), t('ledger.key.rotate'), { type: 'warning' })
  } catch {
    return
  }
  const id = await dauApi.rotateKey(props.dau.id).catch(() => null)
  if (id) watcher.start(id, onCommandDone)
  else void load()
}

async function reset() {
  try {
    await ElMessageBox.confirm(t('ledger.key.resetConfirm'), t('ledger.key.reset'), {
      type: 'warning',
      confirmButtonClass: 'el-button--danger',
    })
  } catch {
    return
  }
  try {
    const id = await dauApi.resetKey(props.dau.id)
    if (id) watcher.start(id, onCommandDone)
    else {
      watcher.clear()
      ElMessage.success(t('common.message.operationSucceeded'))
      void load()
      emit('changed')
    }
  } catch {
    // 请求层已提示
  }
}

async function editInitial() {
  let value: string
  try {
    const result = await ElMessageBox.prompt(t('ledger.key.initialPrompt'), t('ledger.key.setInitial'), {
      inputType: 'password',
      inputPattern: KEY_PATTERN,
      inputErrorMessage: t('ledger.key.pattern'),
    })
    value = result.value
  } catch {
    return
  }
  try {
    await dauApi.setInitialKey(props.dau.id, value)
    ElMessage.success(t('common.message.saved'))
    void load()
  } catch {
    // 请求层已提示
  }
}

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="key-panel">
    <el-alert v-if="noCrypto" type="info" :closable="false" show-icon :title="t('ledger.key.noCrypto')" />

    <div v-if="!noCrypto" class="key-box">
      <div class="key-box__head">
        <span class="muted">{{ t('ledger.key.currentFingerprint') }}</span>
        <el-tag
          v-if="current"
          size="small"
          :type="keyState === 'inUse' ? 'success' : keyState === 'expiring' ? 'warning' : 'danger'"
        >
          {{ t(`ledger.key.state.${keyState}`) }}
        </el-tag>
      </div>
      <template v-if="current">
        <div class="fingerprint">{{ current.fingerprint }}</div>
        <div class="kv">
          <span>{{ t('ledger.key.skCreateTime') }}</span>
          <span class="mono">{{ current.skCreateTime ? formatHjTime(current.skCreateTime) : '—' }}</span>
        </div>
        <div class="kv">
          <span>{{ t('ledger.key.expiresAt') }}</span>
          <span class="mono">
            {{ formatTime(current.expiresAt) }}
            <span v-if="daysLeft != null" :class="{ 'text-warning': keyState !== 'inUse' }">
              ({{
                daysLeft < 0
                  ? t('ledger.key.expiredDays', { n: -daysLeft })
                  : t('ledger.key.daysLeft', { n: daysLeft })
              }})
            </span>
          </span>
        </div>
        <el-progress
          :percentage="usedPercent"
          :show-text="false"
          :stroke-width="6"
          :status="keyState === 'inUse' ? 'success' : keyState === 'expiring' ? 'warning' : 'exception'"
          class="key-progress"
        />
        <div class="muted note">
          {{ t('ledger.key.lifeNote', { days: KEY_LIFE_DAYS, remind: REMIND_DAYS }) }}
        </div>
      </template>
      <div v-else class="muted no-key">{{ t('ledger.key.noCurrent') }}</div>
      <div v-if="can('dau:key')" class="key-actions">
        <el-tooltip :disabled="dau.online" :content="t('ledger.key.needOnline')" placement="top">
          <span>
            <el-button type="primary" :disabled="!dau.online || watcher.watching.value" @click="rotate">
              <el-icon><Refresh /></el-icon>
              {{ t('ledger.key.rotate') }}
            </el-button>
          </span>
        </el-tooltip>
        <el-button type="warning" plain :disabled="!initial || watcher.watching.value" @click="reset">
          {{ t('ledger.key.reset') }}
        </el-button>
      </div>
      <div v-if="watcher.commandId.value" class="command-line">
        <span class="muted">{{ t('ledger.key.commandLine', { id: watcher.commandId.value }) }}</span>
        <CommandStatusTag :status="watcher.record.value?.status ?? 'SENT'" />
        <el-icon v-if="watcher.watching.value" class="is-loading"><Loading /></el-icon>
      </div>
    </div>

    <el-descriptions v-if="!noCrypto" :column="1" border size="small" class="key-desc">
      <el-descriptions-item :label="t('ledger.key.previous')" label-class-name="key-desc__label">
        <template v-if="previous">
          <span class="mono">{{ previous.fingerprint }}</span>
          <span class="muted ml-6">
            {{
              previous.retiredAt
                ? t('ledger.key.retiredAt', { time: formatTime(previous.retiredAt, 'YYYY-MM-DD HH:mm') })
                : ''
            }}
          </span>
        </template>
        <span v-else class="muted">—</span>
      </el-descriptions-item>
      <el-descriptions-item :label="t('ledger.key.initial')">
        <span v-if="initial" class="mono">{{ initial.fingerprint }}</span>
        <span v-else class="muted">{{ t('ledger.key.initialMissing') }}</span>
        <el-button v-if="can('dau:key')" link type="primary" class="ml-6" @click="editInitial">
          {{ initial ? t('ledger.key.change') : t('ledger.key.setInitial') }}
        </el-button>
      </el-descriptions-item>
      <el-descriptions-item :label="t('ledger.key.storage')">
        {{ t('ledger.key.storageNote') }}
      </el-descriptions-item>
    </el-descriptions>

    <template v-if="!noCrypto">
      <div class="section-title">{{ t('ledger.key.history') }}</div>
      <el-timeline v-if="history.length">
        <el-timeline-item
          v-for="c in history"
          :key="c.id"
          :timestamp="formatTime(c.sentAt)"
          :type="c.status === 'SUCCESS' ? 'success' : c.status === 'SENT' ? 'primary' : 'danger'"
        >
          <span>{{ t(`ledger.command.source.${c.source}`) }}</span>
          <CommandStatusTag :status="c.status" class="ml-6" />
          <span v-if="c.exeRtn" class="muted mono ml-6">ExeRtn={{ c.exeRtn }}</span>
          <span v-if="c.operator" class="muted ml-6">{{ c.operator }}</span>
        </el-timeline-item>
      </el-timeline>
      <div v-else class="muted">{{ t('common.message.noData') }}</div>
    </template>
  </div>
</template>

<style scoped lang="scss">
.key-panel {
  min-height: 120px;
}

.key-box {
  padding: 14px 16px;
  margin-bottom: 12px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12.5px;
  }
}

.fingerprint {
  margin: 6px 0 10px;
  font-family: var(--eh-mono);
  font-size: 20px;
  font-weight: 600;
  letter-spacing: 2px;
}

.kv {
  display: flex;
  justify-content: space-between;
  padding: 4px 0;
  font-size: 13px;
}

.key-progress {
  margin: 8px 0 4px;
}

.note {
  font-size: 12px;
}

.no-key {
  padding: 10px 0;
}

.key-actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.command-line {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-top: 10px;
  font-size: 12.5px;
}

.key-desc {
  margin-bottom: 14px;

  :deep(.key-desc__label) {
    width: 110px;
  }
}

.section-title {
  margin: 4px 0 10px;
  font-weight: 600;
}

.text-warning {
  color: var(--el-color-warning);
}
</style>
