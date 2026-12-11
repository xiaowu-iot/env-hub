<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { forwardApi } from '@/api/forward'
import { useFormDialog } from '@/composables/useFormDialog'
import type { ForwardTarget, ForwardTargetForm } from '@/types/forward'
import {
  DATA_TYPE_CN,
  dataTypeName,
  defaultHeartbeat,
  defaultTargetForm,
  FORWARD_DATA_TYPES,
  normalizeTargetForm,
  targetToForm,
} from '@/utils/forward'

/**
 * 上级平台表单：地址、模式（原样透传 / 重组）、目标版本、加密、转发数据类型、等应答、心跳；
 * 「高级」里是连接方式、应答超时和重发、死信次数、积压上限。
 * 原样透传时版本跟随设备、不另外加密，这两项不显示。调 `open(target?)` 打开，保存成功发出 `saved`。
 */
const emit = defineEmits<{ saved: [] }>()
const { t } = useI18n()

const dialog = useFormDialog<ForwardTargetForm>(defaultTargetForm())
const advanced = ref<string[]>([])

const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('forward.target.nameRequired') }],
  host: [{ required: true, message: t('forward.target.hostRequired') }],
  port: [{ required: true, message: t('forward.target.portRequired') }],
  dataTypes: [{ type: 'array', required: true, min: 1, message: t('forward.target.dataTypesRequired') }],
}))

/**
 * 编辑时原来的地址、模式和绑定数（后端同样检查）：
 * - 改了主机或端口，绑定的上级密码、密钥要清除后重填；
 * - 原样透传的报文里带着设备自己的访问密码，改地址要明确确认新地址可信。
 */
const original = ref<{ host: string; port: number; bound: number; mode: ForwardTarget['mode'] } | null>(null)
const clearSecrets = ref(false)
const confirmRaw = ref(false)
const addressChanged = computed(
  () =>
    !!original.value &&
    (dialog.form.host.trim().toLowerCase() !== original.value.host.toLowerCase() ||
      dialog.form.port !== original.value.port),
)
const moved = computed(() => addressChanged.value && (original.value?.bound ?? 0) > 0)
const rawRedirect = computed(
  () => addressChanged.value && (original.value?.mode === 'RAW' || dialog.form.mode === 'RAW'),
)

/** 新建时换目标版本，心跳还是上一个版本的缺省值就跟着换（2017 为 0） */
watch(
  () => dialog.form.targetVersion,
  (version, previous) => {
    if (!dialog.editing && dialog.form.heartbeatSec === defaultHeartbeat(previous))
      dialog.form.heartbeatSec = defaultHeartbeat(version)
  },
)

function open(target?: ForwardTarget) {
  advanced.value = []
  clearSecrets.value = false
  confirmRaw.value = false
  original.value = target
    ? { host: target.host, port: target.port, bound: target.bindingCount ?? 0, mode: target.mode }
    : null
  if (!target) dialog.open()
  else dialog.open(target.id, targetToForm(target))
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    // 原样透传转发的是设备原始报文（加密设备转原始密文），版本跟随设备、不再按目标加密
    const form = {
      ...normalizeTargetForm(f),
      clearSecrets: moved.value && clearSecrets.value,
      confirmRawRedirect: rawRedirect.value && confirmRaw.value,
    }
    return id ? forwardApi.updateTarget(id, form) : forwardApi.createTarget(form)
  })
  if (ok) emit('saved')
}

defineExpose({ open })
</script>

<template>
  <el-dialog
    v-model="dialog.visible"
    :title="dialog.editing ? t('forward.target.edit') : t('forward.target.add')"
    width="620px"
    top="6vh"
  >
    <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="130px">
      <el-form-item :label="t('common.label.name')" prop="name">
        <el-input v-model="dialog.form.name" maxlength="64" :placeholder="t('forward.target.namePh')" />
      </el-form-item>
      <el-form-item :label="t('forward.target.address')" required>
        <div class="ft-addr">
          <el-form-item prop="host" class="ft-addr__host">
            <el-input v-model="dialog.form.host" :placeholder="t('forward.target.hostPh')" />
          </el-form-item>
          <span class="muted">:</span>
          <el-form-item prop="port">
            <el-input-number v-model="dialog.form.port" :min="1" :max="65535" controls-position="right" />
          </el-form-item>
        </div>
      </el-form-item>
      <el-form-item v-if="moved" label=" ">
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          :title="t('forward.target.secretAgain', { n: original?.bound ?? 0 })"
        />
        <el-checkbox v-model="clearSecrets">{{ t('forward.target.clearSecrets') }}</el-checkbox>
      </el-form-item>
      <el-form-item v-if="rawRedirect" label=" ">
        <el-alert type="warning" :closable="false" show-icon :title="t('forward.target.rawRedirect')" />
        <el-checkbox v-model="confirmRaw">{{ t('forward.target.confirmRawRedirect') }}</el-checkbox>
      </el-form-item>
      <el-form-item :label="t('forward.target.mode')">
        <el-radio-group v-model="dialog.form.mode">
          <el-radio-button value="REBUILD">{{ t('forward.mode.REBUILD') }}</el-radio-button>
          <el-radio-button value="RAW">{{ t('forward.mode.RAW') }}</el-radio-button>
        </el-radio-group>
        <div class="muted ft-hint">
          {{ dialog.form.mode === 'RAW' ? t('forward.target.rawHint') : t('forward.target.rebuildHint') }}
        </div>
      </el-form-item>
      <template v-if="dialog.form.mode === 'REBUILD'">
        <el-form-item :label="t('forward.target.version')">
          <el-radio-group v-model="dialog.form.targetVersion">
            <el-radio value="2025">HJ 212—2025</el-radio>
            <el-radio value="2017">HJ 212—2017</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('forward.target.encrypt')">
          <el-switch v-model="dialog.form.encrypt" :disabled="dialog.form.targetVersion !== '2025'" />
          <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.encryptHint') }}</span>
        </el-form-item>
      </template>
      <el-form-item :label="t('forward.target.dataTypes')" prop="dataTypes">
        <el-checkbox-group v-model="dialog.form.dataTypes">
          <el-checkbox v-for="d in FORWARD_DATA_TYPES" :key="d" :value="d">
            {{ dataTypeName(d) }}
            <span v-if="DATA_TYPE_CN[d]" class="muted mono">{{ DATA_TYPE_CN[d] }}</span>
          </el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item :label="t('forward.target.waitAck')">
        <el-switch v-model="dialog.form.waitAck" />
        <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.waitAckHint') }}</span>
      </el-form-item>
      <el-form-item :label="t('forward.target.heartbeat')">
        <el-input-number v-model="dialog.form.heartbeatSec" :min="0" :max="3600" controls-position="right" />
        <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.heartbeatHint') }}</span>
      </el-form-item>
      <el-form-item :label="t('common.label.enabled')">
        <el-switch v-model="dialog.form.enabled" />
      </el-form-item>
      <el-form-item :label="t('common.label.remark')">
        <el-input v-model="dialog.form.remark" maxlength="255" />
      </el-form-item>
      <el-collapse v-model="advanced" class="ft-adv">
        <el-collapse-item :title="t('forward.target.advanced')" name="adv">
          <el-form-item :label="t('forward.target.linkMode')">
            <el-radio-group v-model="dialog.form.linkMode">
              <el-radio value="PER_DEVICE">{{ t('forward.linkMode.PER_DEVICE') }}</el-radio>
              <el-radio value="SHARED">{{ t('forward.linkMode.SHARED') }}</el-radio>
            </el-radio-group>
            <div class="muted ft-hint">{{ t('forward.target.linkModeHint') }}</div>
          </el-form-item>
          <el-form-item v-if="dialog.form.waitAck" :label="t('forward.target.ackTimeout')">
            <el-input-number
              v-model="dialog.form.ackTimeoutSec"
              :min="1"
              :max="120"
              controls-position="right"
            />
            <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.resendCount') }}</span>
            <el-input-number
              v-model="dialog.form.resendCount"
              :min="0"
              :max="10"
              controls-position="right"
              class="ml-6"
            />
          </el-form-item>
          <el-form-item :label="t('forward.target.maxAttempts')">
            <el-input-number
              v-model="dialog.form.maxAttempts"
              :min="1"
              :max="1000"
              controls-position="right"
            />
            <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.maxAttemptsHint') }}</span>
          </el-form-item>
          <el-form-item :label="t('forward.target.backlogLimit')">
            <el-input-number
              v-model="dialog.form.backlogLimit"
              :min="100"
              :max="10000000"
              :step="1000"
              controls-position="right"
            />
            <span class="muted ml-6 ft-hint-inline">{{ t('forward.target.backlogLimitHint') }}</span>
          </el-form-item>
        </el-collapse-item>
      </el-collapse>
    </el-form>
    <template #footer>
      <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button
        type="primary"
        :loading="dialog.saving"
        :disabled="(moved && !clearSecrets) || (rawRedirect && !confirmRaw)"
        @click="save"
      >
        {{ t('common.action.save') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.ft-addr {
  display: flex;
  gap: 6px;
  align-items: center;
  width: 100%;
}

.ft-addr__host {
  flex: 1;
}

.ft-addr :deep(.el-form-item) {
  margin-bottom: 0;
}

.ft-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}

.ft-hint-inline {
  font-size: 12px;
}

.ft-adv {
  margin-top: 4px;
  border-top: none;
}
</style>
