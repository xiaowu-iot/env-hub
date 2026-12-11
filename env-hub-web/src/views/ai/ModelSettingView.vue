<script setup lang="ts">
import { computed, ref } from 'vue'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useList } from '@/composables/useTable'
import { usePermission } from '@/composables/usePermission'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useAiStore } from '@/stores/ai'
import type { ModelForm, ModelProvider, ModelView } from '@/types/ai'
import { formatTime } from '@/utils/format'
import AiStatusAlert from '@/components/ai/AiStatusAlert.vue'
import GlobalOnlyNotice from '@/components/common/GlobalOnlyNotice.vue'
import McpKeyTab from './McpKeyTab.vue'
import CallLogTab from './CallLogTab.vue'
import ToolLogTab from './ToolLogTab.vue'

/**
 * 模型设置：OpenAI 兼容接口（含 Ollama 和各家兼容端点）和 Claude，可以配多个、选一个默认。
 * key 加密存库、只写不读，列表只显示指纹；模型地址默认不允许本机和内网，要用本地模型需在配置里放行。
 * 另有 MCP 密钥、模型调用日志、工具调用日志三个页签。
 */
const { t } = useI18n()
const ai = useAiStore()
const { can, canGlobal } = usePermission()
/** 模型是全平台共用的：受组织范围限制的用户只能看，改、测试、设默认只给超级管理员（后端同样限制） */
const manageModels = computed(() => canGlobal('ai:manage'))
const showAi = computed(() => can('ai:manage'))
const showMcp = computed(() => can('mcp:manage'))
const tab = ref<'models' | 'mcp' | 'calls' | 'tools'>(can('ai:manage') ? 'models' : 'mcp')
const list = useList(() => aiApi.models(), { immediate: can('ai:manage') })

const BASE_URL_HINT: Record<ModelProvider, string> = {
  OPENAI: 'https://api.openai.com/v1',
  CLAUDE: 'https://api.anthropic.com',
}

const dialog = useFormDialog<ModelForm>({
  name: '',
  provider: 'OPENAI',
  baseUrl: '',
  model: '',
  apiKey: null,
  temperature: 0.2,
  maxTokens: 4096,
  timeoutSec: 60,
  enabled: true,
  remark: '',
})
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('ai.model.nameRequired') }],
  model: [{ required: true, message: t('ai.model.modelRequired') }],
}))
/** 编辑时原来的 key 指纹、接口地址和类型：换了地址或类型必须重新填 key（后端会拒绝沿用旧 key） */
const editingFingerprint = ref<string | null>(null)
const original = ref<{ baseUrl: string; provider: ModelProvider } | null>(null)
const keyAgain = computed(
  () =>
    !!editingFingerprint.value &&
    !!original.value &&
    !dialog.form.apiKey?.trim() &&
    (original.value.baseUrl !== dialog.form.baseUrl.trim() ||
      original.value.provider !== dialog.form.provider),
)
const testing = ref<string | null>(null)

function create() {
  editingFingerprint.value = null
  original.value = null
  dialog.open()
}

function edit(row: ModelView) {
  editingFingerprint.value = row.apiKeyFingerprint
  original.value = { baseUrl: row.baseUrl ?? '', provider: row.provider }
  dialog.open(row.id, {
    name: row.name,
    provider: row.provider,
    baseUrl: row.baseUrl ?? '',
    model: row.model,
    apiKey: null,
    temperature: row.temperature ?? 0.2,
    maxTokens: row.maxTokens,
    timeoutSec: row.timeoutSec,
    enabled: row.enabled,
    remark: row.remark ?? '',
  })
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    // key 只写：留空表示不改
    const body = { ...f, apiKey: f.apiKey?.trim() || null, baseUrl: f.baseUrl.trim() }
    return id ? aiApi.updateModel(id, body) : aiApi.createModel(body)
  })
  if (ok) {
    void list.load()
    void ai.loadStatus(true)
  }
}

async function test(row: ModelView) {
  testing.value = row.id
  try {
    const r = await aiApi.testModel(row.id)
    if (r.success)
      ElMessage.success(t('ai.model.testOk', { ms: r.latencyMs, reply: (r.reply ?? '').slice(0, 80) }))
    else ElMessage.error(t('ai.model.testFailed', { error: r.error ?? '' }))
  } catch {
    // 已提示
  } finally {
    testing.value = null
  }
}

async function setDefault(row: ModelView) {
  if (await confirmAction(t('ai.model.confirmDefault', { name: row.name }), () => aiApi.setDefault(row.id))) {
    void list.load()
    void ai.loadStatus(true)
  }
}

async function remove(row: ModelView) {
  if (
    await confirmAction(t('ai.model.confirmDelete', { name: row.name }), () => aiApi.removeModel(row.id), {
      danger: true,
    })
  ) {
    void list.load()
    void ai.loadStatus(true)
  }
}

const providerLabel = (p: string) => (p === 'CLAUDE' ? 'Claude' : t('ai.model.openai'))
</script>

<template>
  <div class="eh-page">
    <AiStatusAlert />
    <div class="eh-card eh-table-card">
      <el-tabs v-model="tab">
        <el-tab-pane v-if="showAi" :label="t('ai.model.tab')" name="models">
          <GlobalOnlyNotice permission="ai:manage" />
          <div class="eh-toolbar">
            <div class="eh-toolbar__left">
              <el-button v-if="manageModels" type="primary" @click="create">
                <el-icon><Plus /></el-icon>
                {{ t('ai.model.add') }}
              </el-button>
              <el-button @click="list.load()">
                <el-icon><Refresh /></el-icon>
              </el-button>
            </div>
            <span v-if="ai.status" class="muted">
              {{
                ai.enabled
                  ? ai.defaultModelName
                    ? t('ai.model.statusDefault', { name: ai.defaultModelName })
                    : t('ai.model.statusNoDefault')
                  : t('ai.model.statusOff')
              }}
            </span>
          </div>
          <el-table v-loading="list.loading" :data="list.rows" row-key="id">
            <el-table-column :label="t('common.label.name')" min-width="150">
              <template #default="{ row }">
                {{ row.name }}
                <el-tag v-if="row.isDefault" size="small" type="success" class="ml-6">
                  {{ t('ai.model.default') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('ai.model.provider')" width="130">
              <template #default="{ row }">{{ providerLabel(row.provider) }}</template>
            </el-table-column>
            <el-table-column
              :label="t('ai.model.model')"
              prop="model"
              min-width="160"
              show-overflow-tooltip
            />
            <el-table-column :label="t('ai.model.baseUrl')" min-width="200" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="mono">{{ row.baseUrl || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column :label="t('ai.model.keyFingerprint')" width="130">
              <template #default="{ row }">
                <span v-if="row.apiKeyFingerprint" class="mono">{{ row.apiKeyFingerprint }}</span>
                <span v-else class="muted">{{ t('ai.model.noKey') }}</span>
              </template>
            </el-table-column>
            <el-table-column :label="t('ai.model.params')" width="150">
              <template #default="{ row }">
                <span class="muted params">
                  T {{ row.temperature ?? '—' }} · {{ row.maxTokens ?? '—' }} · {{ row.timeoutSec ?? '—' }}s
                </span>
              </template>
            </el-table-column>
            <el-table-column :label="t('common.label.status')" width="90">
              <template #default="{ row }">
                <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                  {{ row.enabled ? t('common.state.enabled') : t('common.state.disabled') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('common.label.updatedAt')" width="160">
              <template #default="{ row }">{{ formatTime(row.updatedAt ?? row.createdAt) }}</template>
            </el-table-column>
            <el-table-column v-if="manageModels" :label="t('common.label.actions')" width="300" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" :loading="testing === row.id" @click="test(row as ModelView)">
                  {{ t('ai.model.test') }}
                </el-button>
                <el-button
                  link
                  type="primary"
                  :disabled="row.isDefault || !row.enabled"
                  @click="setDefault(row as ModelView)"
                >
                  {{ t('ai.model.setDefault') }}
                </el-button>
                <el-button link type="primary" @click="edit(row as ModelView)">
                  {{ t('common.action.edit') }}
                </el-button>
                <el-button link type="danger" @click="remove(row as ModelView)">
                  {{ t('common.action.delete') }}
                </el-button>
              </template>
            </el-table-column>
            <template #empty>
              <span class="muted">{{ t('ai.model.empty') }}</span>
            </template>
          </el-table>
        </el-tab-pane>
        <el-tab-pane v-if="showMcp" :label="t('ai.mcp.tab')" name="mcp" lazy>
          <McpKeyTab />
        </el-tab-pane>
        <el-tab-pane v-if="showAi" :label="t('ai.log.callsTab')" name="calls" lazy>
          <CallLogTab />
        </el-tab-pane>
        <el-tab-pane v-if="showAi" :label="t('ai.log.toolsTab')" name="tools" lazy>
          <ToolLogTab />
        </el-tab-pane>
      </el-tabs>
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('ai.model.edit') : t('ai.model.add')"
      width="620px"
    >
      <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="110px">
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" :placeholder="t('ai.model.namePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('ai.model.provider')">
          <el-radio-group v-model="dialog.form.provider">
            <el-radio value="OPENAI">{{ t('ai.model.openai') }}</el-radio>
            <el-radio value="CLAUDE">Claude</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('ai.model.baseUrl')">
          <el-input
            v-model="dialog.form.baseUrl"
            class="mono-input"
            :placeholder="BASE_URL_HINT[dialog.form.provider]"
          />
          <div class="muted form-note">{{ t('ai.model.baseUrlNote') }}</div>
        </el-form-item>
        <el-form-item label="API Key">
          <el-input
            v-model="dialog.form.apiKey"
            type="password"
            show-password
            autocomplete="new-password"
            :placeholder="
              editingFingerprint
                ? t('ai.model.keyKeep', { fingerprint: editingFingerprint })
                : t('ai.model.keyOptional')
            "
          />
          <div v-if="keyAgain" class="form-note text-danger">{{ t('ai.model.keyAgain') }}</div>
          <div v-else-if="editingFingerprint" class="muted form-note">{{ t('ai.model.keyNote') }}</div>
        </el-form-item>
        <el-form-item :label="t('ai.model.model')" prop="model">
          <el-input
            v-model="dialog.form.model"
            class="mono-input"
            :placeholder="t('ai.model.modelPlaceholder')"
          />
        </el-form-item>
        <el-form-item :label="t('ai.model.temperature')">
          <el-slider
            v-model="dialog.form.temperature"
            :min="0"
            :max="2"
            :step="0.1"
            show-input
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('ai.model.maxTokens')">
          <el-input-number v-model="dialog.form.maxTokens" :min="64" :max="128000" :step="512" />
        </el-form-item>
        <el-form-item :label="t('ai.model.timeoutSec')">
          <el-input-number v-model="dialog.form.timeoutSec" :min="5" :max="600" />
          <span class="muted ml-6">{{ t('ai.model.seconds') }}</span>
        </el-form-item>
        <el-form-item :label="t('common.label.enabled')">
          <el-switch v-model="dialog.form.enabled" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')">
          <el-input v-model="dialog.form.remark" maxlength="255" />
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
.form-note {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
}

.params {
  font-size: 12px;
}

.mono-input :deep(input) {
  font-family: var(--eh-mono);
  font-size: 12.5px;
}
</style>
