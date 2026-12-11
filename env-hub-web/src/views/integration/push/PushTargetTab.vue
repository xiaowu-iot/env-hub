<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { pushApi } from '@/api/push'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type {
  KafkaConfig,
  MqttConfig,
  PushTargetConfig,
  PushTargetForm,
  PushTargetType,
  PushTargetView,
  PushTestResult,
  WebhookConfig,
} from '@/types/push'
import { deepClone } from '@/utils/clone'
import { formatNumber, formatRelative } from '@/utils/format'
import { breakerOf, TARGET_TYPE_NAMES, targetAddress } from '@/utils/push'
import KeyValueEditor from '@/components/common/KeyValueEditor.vue'

/**
 * 推送目标：新增 → 测试连通 → 保存；列表带运行状态（积压、熔断、成功 / 失败 / 死信、平均耗时、最近错误）。
 * 列表数据由父页面加载和定时刷新，这里改完发出 `changed`。
 */
defineProps<{ targets: PushTargetView[]; loading: boolean }>()
const emit = defineEmits<{ changed: []; stats: [id: Id] }>()

interface ConfigDrafts {
  webhook: WebhookConfig
  mqtt: MqttConfig
  kafka: KafkaConfig
}

const emptyDrafts = (): ConfigDrafts => ({
  webhook: {
    type: 'webhook',
    url: '',
    headers: {},
    secret: '',
    timeoutMs: 5000,
    batch: false,
    batchSize: 50,
  },
  mqtt: {
    type: 'mqtt',
    brokerUrl: 'tcp://',
    clientId: '',
    username: '',
    password: '',
    topicTemplate: 'eh/{mn}/{type}',
    qos: 1,
    retained: false,
    timeoutMs: 10000,
  },
  kafka: { type: 'kafka', bootstrapServers: '', topic: '', properties: {}, timeoutMs: 15000 },
})

const { t } = useI18n()
const { canGlobal } = usePermission()
const dialog = useFormDialog<Omit<PushTargetForm, 'config'>>({
  name: '',
  enabled: true,
  rateLimit: 0,
  maxAttempts: 10,
  remark: '',
})
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('push.target.nameRequired') }],
}))
const testing = ref(false)
const testResult = ref<PushTestResult>()
// 带 // 的地址不要写成模板里的静态属性：vue-tsc 生成代码时会把它当成注释开头
const HINTS = { webhook: 'https://example.com/env/push', mqtt: 'tcp://broker:1883' }
const topicHint = computed(() => t('push.target.topicHint', { a: '{mn}', b: '{type}', c: '{siteId}' }))

/**
 * 三种目标的配置各存一份草稿，切换类型时互不覆盖；保存、测试时取当前类型那份。
 * （不直接编辑联合类型的 config：模板里按类型绑定字段时类型收窄不可靠）
 */
const configType = ref<PushTargetType>('webhook')
const configs = reactive<ConfigDrafts>(emptyDrafts())
const currentConfig = (): PushTargetConfig => deepClone(configs[configType.value])

function changeType(value: string | number | boolean | undefined) {
  configType.value = value as PushTargetType
  testResult.value = undefined
}

function resetConfigs(config?: PushTargetConfig) {
  Object.assign(configs, emptyDrafts())
  if (config) {
    configType.value = config.type
    Object.assign(configs[config.type], deepClone(config))
  } else {
    configType.value = 'webhook'
  }
  testResult.value = undefined
}

function create() {
  dialog.open()
  resetConfigs()
}

function edit(row: PushTargetView) {
  dialog.open(row.id, {
    name: row.name,
    enabled: row.enabled,
    rateLimit: row.rateLimit,
    maxAttempts: row.maxAttempts,
    remark: row.remark ?? '',
  })
  resetConfigs(row.config)
}

async function test() {
  testing.value = true
  try {
    testResult.value = await pushApi.testConfig(currentConfig(), dialog.editingId ?? undefined)
  } catch {
    // 已提示
  } finally {
    testing.value = false
  }
}

const testingRow = ref<Id | null>(null)
async function testSaved(row: PushTargetView) {
  testingRow.value = row.id
  try {
    const r = await pushApi.testTarget(row.id)
    if (r.success) ElMessage.success(t('push.target.pingOk', { ms: r.latencyMs }))
    else ElMessage.error(t('push.target.pingFail', { detail: r.detail ?? '' }))
  } catch {
    // 已提示
  } finally {
    testingRow.value = null
  }
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    const form: PushTargetForm = { ...f, config: currentConfig() }
    return id ? pushApi.updateTarget(id, form) : pushApi.createTarget(form)
  })
  if (ok) emit('changed')
}

async function toggle(row: PushTargetView) {
  try {
    await pushApi.setTargetEnabled(row.id, !row.enabled)
  } catch {
    // 已提示
  }
  emit('changed')
}

async function remove(row: PushTargetView) {
  if (
    await confirmAction(
      t('push.target.confirmRemove', { name: row.name }),
      () => pushApi.removeTarget(row.id),
      { danger: true },
    )
  )
    emit('changed')
}

defineExpose({ create })
</script>

<template>
  <div>
    <div class="eh-toolbar">
      <div class="eh-toolbar__left">
        <el-button v-if="canGlobal('push:manage')" type="primary" @click="create">
          <el-icon><Plus /></el-icon>
          {{ t('push.target.add') }}
        </el-button>
        <el-button @click="emit('changed')">
          <el-icon><Refresh /></el-icon>
          {{ t('common.action.refresh') }}
        </el-button>
      </div>
      <span class="muted">{{ t('push.target.intro') }}</span>
    </div>
    <el-table v-loading="loading && !targets.length" :data="targets" row-key="id">
      <el-table-column prop="name" :label="t('common.label.name')" min-width="130" />
      <el-table-column :label="t('push.target.type')" width="120">
        <template #default="{ row }">
          {{ TARGET_TYPE_NAMES[row.type as PushTargetType] ?? row.type }}
        </template>
      </el-table-column>
      <el-table-column :label="t('push.target.address')" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono">{{ targetAddress(row.config) }}</span>
        </template>
      </el-table-column>
      <el-table-column
        :label="t('push.target.subscriptions')"
        width="80"
        align="right"
        prop="subscriptions"
      />
      <el-table-column :label="t('common.label.status')" width="100">
        <template #default="{ row }">
          <el-tag v-if="!row.enabled" type="info" size="small">{{ t('common.state.disabled') }}</el-tag>
          <el-tag v-else-if="row.runtime" :type="breakerOf(row.runtime.breaker).type" size="small">
            {{ breakerOf(row.runtime.breaker).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.target.backlog')" width="90" align="right">
        <template #default="{ row }">
          {{ row.runtime ? formatNumber(row.runtime.queued + row.runtime.outboxPending, 0) : '—' }}
        </template>
      </el-table-column>
      <el-table-column :label="t('push.target.counts')" width="170">
        <template #default="{ row }">
          <template v-if="row.runtime">
            <span>{{ formatNumber(row.runtime.success, 0) }}</span>
            /
            <span class="text-danger">{{ formatNumber(row.runtime.failure, 0) }}</span>
            /
            <span class="text-danger">{{ formatNumber(row.runtime.deadLetters, 0) }}</span>
          </template>
          <span v-else class="muted">—</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.target.avgLatency')" width="100" align="right">
        <template #default="{ row }">
          {{ row.runtime ? `${formatNumber(row.runtime.avgLatencyMs, 0)} ms` : '—' }}
        </template>
      </el-table-column>
      <el-table-column :label="t('push.target.lastError')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.runtime?.lastError" class="text-danger">
            {{ formatRelative(row.runtime.lastErrorAt) }} {{ row.runtime.lastError }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.actions')" width="270" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="emit('stats', row.id)">
            {{ t('push.target.stats') }}
          </el-button>
          <template v-if="canGlobal('push:manage')">
            <el-button
              link
              type="primary"
              :loading="testingRow === row.id"
              @click="testSaved(row as PushTargetView)"
            >
              {{ t('common.action.test') }}
            </el-button>
            <el-button link type="primary" @click="edit(row as PushTargetView)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button link type="primary" @click="toggle(row as PushTargetView)">
              {{ row.enabled ? t('common.action.disable') : t('common.action.enable') }}
            </el-button>
            <el-button link type="danger" @click="remove(row as PushTargetView)">
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('push.target.empty') }}</span>
      </template>
    </el-table>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('push.target.edit') : t('push.target.add')"
      width="660px"
      top="6vh"
    >
      <el-steps
        v-if="!dialog.editing"
        :active="testResult?.success ? 2 : 1"
        finish-status="success"
        simple
        class="pt-steps"
      >
        <el-step :title="t('push.target.step1')" />
        <el-step :title="t('push.target.step2')" />
        <el-step :title="t('push.target.step3')" />
      </el-steps>
      <el-alert
        v-if="dialog.editing"
        type="info"
        :closable="false"
        show-icon
        :title="t('push.target.secretKeepHint')"
      />
      <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="140px">
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('push.target.type')">
          <el-radio-group :model-value="configType" :disabled="dialog.editing" @change="changeType">
            <el-radio-button v-for="(n, k) in TARGET_TYPE_NAMES" :key="k" :value="k">{{ n }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <template v-if="configType === 'webhook'">
          <el-form-item :label="t('push.target.url')">
            <el-input v-model="configs.webhook.url" :placeholder="HINTS.webhook" />
          </el-form-item>
          <el-form-item :label="t('push.target.secret')">
            <el-input v-model="configs.webhook.secret" :placeholder="t('push.target.secretPh')" />
          </el-form-item>
          <el-form-item :label="t('push.target.headers')">
            <KeyValueEditor v-model="configs.webhook.headers" />
          </el-form-item>
          <el-form-item :label="t('push.target.batch')">
            <el-switch v-model="configs.webhook.batch" />
            <span v-if="configs.webhook.batch">
              <span class="muted ml-6">{{ t('push.target.batchMax') }}</span>
              <el-input-number
                v-model="configs.webhook.batchSize"
                :min="1"
                :max="1000"
                size="small"
                class="ml-6"
              />
              <span class="muted ml-6">{{ t('push.target.batchUnit') }}</span>
            </span>
          </el-form-item>
        </template>
        <template v-else-if="configType === 'mqtt'">
          <el-form-item :label="t('push.target.brokerUrl')">
            <el-input v-model="configs.mqtt.brokerUrl" :placeholder="HINTS.mqtt" />
          </el-form-item>
          <el-form-item :label="t('push.target.topicTemplate')">
            <el-input v-model="configs.mqtt.topicTemplate" />
            <div class="muted pt-hint">{{ topicHint }}</div>
          </el-form-item>
          <el-form-item :label="t('push.target.clientId')">
            <el-input v-model="configs.mqtt.clientId" :placeholder="t('push.target.clientIdPh')" />
          </el-form-item>
          <el-form-item :label="t('push.target.username')">
            <el-input v-model="configs.mqtt.username" />
          </el-form-item>
          <el-form-item :label="t('push.target.password')">
            <el-input
              v-model="configs.mqtt.password"
              type="password"
              show-password
              autocomplete="new-password"
            />
          </el-form-item>
          <el-form-item label="QoS">
            <el-radio-group v-model="configs.mqtt.qos">
              <el-radio :value="0">0</el-radio>
              <el-radio :value="1">1</el-radio>
              <el-radio :value="2">2</el-radio>
            </el-radio-group>
            <el-checkbox v-model="configs.mqtt.retained" class="ml-6">
              {{ t('push.target.retained') }}
            </el-checkbox>
          </el-form-item>
        </template>
        <template v-else>
          <el-form-item label="Bootstrap">
            <el-input v-model="configs.kafka.bootstrapServers" placeholder="host1:9092,host2:9092" />
          </el-form-item>
          <el-form-item :label="t('push.target.topic')">
            <el-input v-model="configs.kafka.topic" />
            <div class="muted pt-hint">{{ t('push.target.kafkaKeyHint') }}</div>
          </el-form-item>
          <el-form-item :label="t('push.target.producerProps')">
            <KeyValueEditor
              v-model="configs.kafka.properties"
              :key-placeholder="t('push.target.propKeyPh')"
            />
          </el-form-item>
        </template>
        <el-form-item :label="t('push.target.timeout')">
          <el-input-number v-model="configs[configType].timeoutMs" :min="500" :max="120000" :step="500" />
          <span class="muted ml-6">ms</span>
        </el-form-item>
        <el-form-item :label="t('push.target.rateLimit')">
          <el-input-number v-model="dialog.form.rateLimit" :min="0" :max="100000" />
          <span class="muted ml-6">{{ t('push.target.unlimited') }}</span>
        </el-form-item>
        <el-form-item :label="t('push.target.maxAttempts')">
          <el-input-number v-model="dialog.form.maxAttempts" :min="1" :max="100" />
          <span class="muted ml-6">{{ t('push.target.deadAfter') }}</span>
        </el-form-item>
        <el-form-item :label="t('common.label.enabled')">
          <el-switch v-model="dialog.form.enabled" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')">
          <el-input v-model="dialog.form.remark" maxlength="255" />
        </el-form-item>
        <el-form-item :label="t('push.target.connTest')">
          <el-button :loading="testing" @click="test">
            <el-icon><Connection /></el-icon>
            {{ t('push.target.sendTest') }}
          </el-button>
          <el-alert
            v-if="testResult"
            class="pt-result"
            :type="testResult.success ? 'success' : 'error'"
            :closable="false"
            show-icon
            :title="
              testResult.success
                ? t('push.target.pingOk', { ms: testResult.latencyMs })
                : t('push.target.testFail')
            "
            :description="testResult.detail ?? ''"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" @click="save">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.pt-steps {
  margin-bottom: 16px;
}

.pt-hint {
  width: 100%;
  font-size: 12px;
  line-height: 1.5;
}

.pt-result {
  margin-top: 8px;
}
</style>
