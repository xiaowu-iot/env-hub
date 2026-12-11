<script setup lang="ts">
import { computed, ref } from 'vue'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useList } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useAiStore } from '@/stores/ai'
import type { ModelForm, ModelProvider, ModelView } from '@/types/ai'
import { formatTime } from '@/utils/format'
import AiStatusAlert from '@/components/ai/AiStatusAlert.vue'
import McpKeyTab from './McpKeyTab.vue'

/**
 * 模型设置：OpenAI 兼容接口（含 Ollama 和各家兼容端点）和 Claude，可以配多个、选一个默认。
 * key 加密存库、只写不读，列表只显示指纹；模型地址默认不允许本机和内网，要用本地模型需在配置里放行。
 * MCP 密钥放在第二个页签。
 */
const { t } = useI18n()
const ai = useAiStore()
const tab = ref<'models' | 'mcp'>('models')
const list = useList(() => aiApi.models())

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
/** 编辑时：原来的 key 指纹；勾了「清除」就把 key 置空 */
const editingFingerprint = ref<string | null>(null)
const clearKey = ref(false)
const testing = ref<string | null>(null)

function create() {
  editingFingerprint.value = null
  clearKey.value = false
  dialog.open()
}

function edit(row: ModelView) {
  editingFingerprint.value = row.apiKeyFingerprint
  clearKey.value = false
  dialog.open(row.id, {
    name: row.name,
    provider: row.provider,
    baseUrl: row.baseUrl ?? '',
    model: row.model,
    apiKey: null,
    temperature: row.temperature ?? 0.2,
    maxTokens: row.maxTokens ?? 4096,
    timeoutSec: row.timeoutSec ?? 60,
    enabled: row.enabled,
    remark: row.remark ?? '',
  })
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    // key 只写：没填不改（null），勾了清除传空串
    const apiKey = clearKey.value ? '' : f.apiKey ? f.apiKey : id ? null : ''
    const body = { ...f, apiKey, baseUrl: f.baseUrl.trim() }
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
    const success = r.success ?? r.ok ?? false
    if (success)
      ElMessage.success(t('ai.model.testOk', { ms: r.latencyMs ?? '—', reply: (r.reply ?? '').slice(0, 80) }))
    else ElMessage.error(t('ai.model.testFailed', { error: r.error ?? r.message ?? '' }))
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
        <el-tab-pane :label="t('ai.model.tab')" name="models">
          <div class="eh-toolbar">
            <div class="eh-toolbar__left">
              <el-button type="primary" @click="create">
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
            <el-table-column :label="t('common.label.actions')" width="300" fixed="right">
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
        <el-tab-pane :label="t('ai.mcp.tab')" name="mcp" lazy>
          <McpKeyTab />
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
            :disabled="clearKey"
            :placeholder="
              editingFingerprint
                ? t('ai.model.keyKeep', { fingerprint: editingFingerprint })
                : t('ai.model.keyOptional')
            "
          />
          <el-checkbox v-if="editingFingerprint" v-model="clearKey" class="form-note">
            {{ t('ai.model.keyClear') }}
          </el-checkbox>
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
          <el-input-number v-model="dialog.form.maxTokens" :min="64" :max="200000" :step="512" />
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
