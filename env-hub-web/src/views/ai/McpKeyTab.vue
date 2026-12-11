<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useList } from '@/composables/useTable'
import { confirmAction } from '@/composables/useConfirm'
import { useOrgStore } from '@/stores/org'
import { useAiStore } from '@/stores/ai'
import { useAuthStore } from '@/stores/auth'
import type { Id } from '@/types/common'
import type { McpKeyView } from '@/types/ai'
import { formatRelative, formatTime } from '@/utils/format'
import { backendUrl } from '@/utils/url'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'

/**
 * MCP 密钥：外部 Agent（Claude、Cursor 等）通过 MCP 调平台的查询工具。
 * 每把密钥绑定一个组织（数据范围）；写操作默认关，打开后同样要确认、有审计。完整密钥只在新建时显示一次。
 */
const { t } = useI18n()
const org = useOrgStore()
void org.load()
const ai = useAiStore()
const auth = useAuthStore()
void ai.loadStatus()
const list = useList(() => aiApi.mcpKeys())
const endpoint = `${window.location.origin}${backendUrl('/mcp')}`

const form = reactive({
  visible: false,
  saving: false,
  name: '',
  orgId: null as Id | null,
  allowWrite: false,
  expiresAt: null as Date | null,
})
const created = ref<string>()

/** 客户端配置示例（Claude Desktop、Cursor 等通用的 mcpServers 写法） */
const configExample = computed(() =>
  JSON.stringify(
    {
      mcpServers: {
        'env-hub': {
          type: 'http',
          url: endpoint,
          headers: { Authorization: `Bearer ${created.value ?? 'ehm_...'}` },
        },
      },
    },
    null,
    2,
  ),
)

function openCreate() {
  Object.assign(form, { visible: true, name: '', orgId: null, allowWrite: false, expiresAt: null })
}

async function create() {
  if (!form.orgId && !auth.user?.superAdmin) {
    ElMessage.warning(t('ai.mcp.scopeRequired'))
    return
  }
  if (!form.name.trim()) {
    ElMessage.warning(t('ai.mcp.nameRequired'))
    return
  }
  form.saving = true
  try {
    const r = await aiApi.createMcpKey({
      name: form.name.trim(),
      orgId: form.orgId || null,
      allowWrite: form.allowWrite,
      expiresAt: form.expiresAt,
    })
    created.value = r.key
    form.visible = false
    void list.load()
  } catch {
    // 已提示
  } finally {
    form.saving = false
  }
}

async function remove(row: McpKeyView) {
  if (
    await confirmAction(t('ai.mcp.confirmDelete', { name: row.name }), () => aiApi.removeMcpKey(row.id), {
      danger: true,
    })
  )
    void list.load()
}

function copy(text: string) {
  void navigator.clipboard?.writeText(text)
  ElMessage.success(t('common.message.copied'))
}

const orgText = (row: McpKeyView) => (row.orgId ? row.orgName || org.nameOf(row.orgId) : t('ai.mcp.allOrgs'))
const expired = (row: McpKeyView) => !!row.expiresAt && Date.parse(row.expiresAt) < Date.now()
</script>

<template>
  <div class="mcp">
    <el-alert
      v-if="ai.status?.enabled && !ai.status.mcpEnabled"
      type="warning"
      :closable="false"
      show-icon
      :title="t('ai.mcp.disabled')"
      class="mcp__alert"
    />
    <el-alert
      v-if="!auth.can('ai:use')"
      type="warning"
      :closable="false"
      show-icon
      :title="t('ai.mcp.noAiUse')"
      class="mcp__alert"
    />
    <div class="mcp__guide">
      <div class="mcp__row">
        <span class="mcp__label">{{ t('ai.mcp.endpoint') }}</span>
        <span class="mono">POST {{ endpoint }}</span>
        <el-button size="small" text @click="copy(endpoint)">
          <el-icon><CopyDocument /></el-icon>
        </el-button>
      </div>
      <div class="mcp__row">
        <span class="mcp__label">{{ t('ai.mcp.header') }}</span>
        <span class="mono">Authorization: Bearer ehm_…</span>
      </div>
      <div class="muted mcp__note">
        {{ t('ai.mcp.guide') }}
        <template v-if="ai.status?.mcpEnabled">
          {{ t('ai.mcp.toolsLine', { version: ai.status.mcpVersion, n: ai.status.tools.length }) }}
        </template>
      </div>
    </div>

    <div class="eh-toolbar">
      <div class="eh-toolbar__left">
        <el-button type="primary" @click="openCreate">
          <el-icon><Plus /></el-icon>
          {{ t('ai.mcp.create') }}
        </el-button>
        <el-button @click="list.load()">
          <el-icon><Refresh /></el-icon>
        </el-button>
      </div>
    </div>
    <el-table v-loading="list.loading" :data="list.rows" row-key="id">
      <el-table-column :label="t('common.label.name')" prop="name" min-width="140" />
      <el-table-column :label="t('ai.mcp.key')" width="150">
        <template #default="{ row }">
          <span class="mono">{{ row.prefix }}…</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.mcp.scope')" min-width="140">
        <template #default="{ row }">{{ orgText(row as McpKeyView) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.mcp.write')" width="110">
        <template #default="{ row }">
          <el-tag :type="row.allowWrite ? 'warning' : 'info'" size="small">
            {{ row.allowWrite ? t('ai.mcp.writeAllowed') : t('ai.mcp.readOnly') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.mcp.expires')" width="130">
        <template #default="{ row }">
          <span :class="{ 'text-danger': expired(row as McpKeyView) }">
            {{ row.expiresAt ? formatTime(row.expiresAt, 'YYYY-MM-DD') : t('ai.mcp.never') }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ai.mcp.lastUsed')" width="130">
        <template #default="{ row }">{{ formatRelative(row.lastUsedAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('ai.mcp.createdBy')" prop="createdBy" width="110" />
      <el-table-column :label="t('common.label.createdAt')" width="160">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.label.actions')" width="80" fixed="right">
        <template #default="{ row }">
          <el-button link type="danger" @click="remove(row as McpKeyView)">
            {{ t('common.action.delete') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('ai.mcp.empty') }}</span>
      </template>
    </el-table>

    <el-dialog v-model="form.visible" :title="t('ai.mcp.create')" width="540px">
      <el-form label-width="100px" @submit.prevent>
        <el-form-item :label="t('common.label.name')" required>
          <el-input v-model="form.name" maxlength="64" :placeholder="t('ai.mcp.namePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('ai.mcp.scope')">
          <OrgTreeSelect
            v-model="form.orgId"
            :placeholder="auth.user?.superAdmin ? t('ai.mcp.scopeAll') : t('ai.mcp.scopeRequired')"
          />
        </el-form-item>
        <el-form-item :label="t('ai.mcp.write')">
          <el-switch v-model="form.allowWrite" />
          <div class="muted mcp__note">{{ t('ai.mcp.writeHint') }}</div>
        </el-form-item>
        <el-form-item :label="t('ai.mcp.expiresAt')">
          <el-date-picker
            v-model="form.expiresAt"
            type="datetime"
            :placeholder="t('ai.mcp.expiresPlaceholder')"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="form.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="form.saving" @click="create">
          {{ t('ai.mcp.createButton') }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      :model-value="created != null"
      :title="t('ai.mcp.createdTitle')"
      width="600px"
      :close-on-click-modal="false"
      @close="created = undefined"
    >
      <el-alert type="warning" :closable="false" show-icon :title="t('ai.mcp.onceOnly')" />
      <div class="mcp__secret">
        <span class="mono">{{ created }}</span>
        <el-button size="small" @click="copy(created ?? '')">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.action.copy') }}
        </el-button>
      </div>
      <div class="muted mcp__note">{{ t('ai.mcp.configExample') }}</div>
      <pre class="code-block">{{ configExample }}</pre>
      <template #footer>
        <el-button type="primary" @click="created = undefined">{{ t('ai.mcp.saved') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.mcp__alert {
  margin-bottom: 10px;
}

.mcp__guide {
  padding: 10px 14px;
  margin-bottom: 12px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
}

.mcp__row {
  display: flex;
  gap: 10px;
  align-items: center;
  min-height: 28px;
  word-break: break-all;
}

.mcp__label {
  flex: none;
  width: 90px;
  color: var(--el-text-color-secondary);
}

.mcp__note {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.7;
}

.mcp__secret {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 12px;
  margin: 12px 0;
  word-break: break-all;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}
</style>
