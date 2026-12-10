<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { ElMessageBox } from 'element-plus'
import { openTokenApi } from '@/api/openToken'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useOrgStore } from '@/stores/org'
import type { OpenToken, OpenTokenCreated, OpenTokenForm } from '@/types/openToken'
import { formatRelative, formatTime } from '@/utils/format'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'
import TablePager from '@/components/common/TablePager.vue'

/** 开放接口令牌：第三方系统用它调 /open/v1/...（站点、数采仪、监测数据、报警、命令），按组织限定可见站点 */
const { t } = useI18n()
const org = useOrgStore()
void org.load()
const table = useTable((q) => openTokenApi.page(q), { keyword: '' })
const dialog = useFormDialog<OpenTokenForm>({
  name: '',
  orgId: null,
  scope: 'READ_ONLY',
  expiresAt: null,
  ipWhitelist: '',
  rateLimit: 20,
  enabled: true,
  remark: '',
})
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('integration.token.ruleName') }],
}))
const created = ref<OpenTokenCreated>()

function edit(row: OpenToken) {
  dialog.open(row.id, { ...row, ipWhitelist: row.ipWhitelist ?? '', remark: row.remark ?? '' })
}

async function save() {
  const ok = await dialog.submit(async (f, id) => {
    if (id) await openTokenApi.update(id, f)
    else created.value = await openTokenApi.create(f)
  }, '')
  if (ok) void table.load()
}

async function regenerate(row: OpenToken) {
  try {
    await ElMessageBox.confirm(
      t('integration.token.confirmRegen', { name: row.name }),
      t('integration.token.confirmTitle'),
      { type: 'warning' },
    )
  } catch {
    return
  }
  created.value = await openTokenApi.regenerate(row.id)
  void table.load()
}

async function remove(row: OpenToken) {
  if (
    await confirmAction(
      t('integration.token.confirmRemove', { name: row.name }),
      () => openTokenApi.remove(row.id),
      { danger: true },
    )
  )
    void table.load()
}

function copy(text: string) {
  void navigator.clipboard?.writeText(text)
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card eh-table-card">
      <div class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-input
            v-model="table.query.keyword"
            :placeholder="t('common.label.name')"
            clearable
            style="width: 200px"
            @keyup.enter="table.search()"
          />
          <el-button type="primary" @click="dialog.open()">
            <el-icon><Plus /></el-icon>
            {{ t('integration.token.create') }}
          </el-button>
        </div>
        <span class="muted">{{ t('integration.token.intro') }}</span>
      </div>
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column prop="name" :label="t('common.label.name')" min-width="140" />
        <el-table-column :label="t('integration.token.token')" width="140">
          <template #default="{ row }">
            <span class="mono">{{ row.tokenPrefix }}…</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('integration.token.scope')" width="130">
          <template #default="{ row }">
            <el-tag :type="row.scope === 'COMMAND' ? 'warning' : 'info'" size="small">
              {{
                row.scope === 'COMMAND'
                  ? t('integration.token.readOnlyCommand')
                  : t('integration.token.readOnly')
              }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('integration.token.org')" min-width="120">
          <template #default="{ row }">
            {{ row.orgId ? org.nameOf(row.orgId) : t('integration.token.creatorScope') }}
          </template>
        </el-table-column>
        <el-table-column :label="t('integration.token.rateLimit')" width="100">
          <template #default="{ row }">{{ t('integration.token.perSecond', { n: row.rateLimit }) }}</template>
        </el-table-column>
        <el-table-column :label="t('integration.token.expires')" width="120">
          <template #default="{ row }">
            {{ row.expiresAt ? formatTime(row.expiresAt, 'YYYY-MM-DD') : t('integration.token.forever') }}
          </template>
        </el-table-column>
        <el-table-column :label="t('integration.token.lastUsed')" width="160">
          <template #default="{ row }">
            {{ formatRelative(row.lastUsedAt) }}
            <div class="muted">{{ row.lastUsedIp }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.status')" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
              {{ row.enabled ? t('common.state.enabled') : t('common.state.disabled') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="220" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="edit(row as OpenToken)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button link type="warning" @click="regenerate(row as OpenToken)">
              {{ t('integration.token.regenerate') }}
            </el-button>
            <el-button link type="danger" @click="remove(row as OpenToken)">
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('integration.token.edit') : t('integration.token.create')"
      width="560px"
    >
      <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="120px">
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input
            v-model="dialog.form.name"
            maxlength="64"
            :placeholder="t('integration.token.namePlaceholder')"
          />
        </el-form-item>
        <el-form-item :label="t('integration.token.scope')">
          <el-radio-group v-model="dialog.form.scope">
            <el-radio value="READ_ONLY">{{ t('integration.token.readOnly') }}</el-radio>
            <el-radio value="COMMAND">{{ t('integration.token.readOnlyCommandLong') }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('integration.token.org')">
          <OrgTreeSelect v-model="dialog.form.orgId" :placeholder="t('integration.token.orgPlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('integration.token.expiresAt')">
          <el-date-picker
            v-model="dialog.form.expiresAt"
            type="datetime"
            :placeholder="t('integration.token.expiresPlaceholder')"
          />
        </el-form-item>
        <el-form-item :label="t('integration.token.ipWhitelist')">
          <el-input
            v-model="dialog.form.ipWhitelist"
            type="textarea"
            :placeholder="t('integration.token.ipPlaceholder')"
          />
        </el-form-item>
        <el-form-item :label="t('integration.token.rateLimit')">
          <el-input-number v-model="dialog.form.rateLimit" :min="1" :max="100000" />
          <span class="muted ml-6">{{ t('integration.token.perSecondUnit') }}</span>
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

    <el-dialog
      :model-value="!!created"
      :title="t('integration.token.generated')"
      width="560px"
      :close-on-click-modal="false"
      @close="created = undefined"
    >
      <el-alert type="warning" :closable="false" show-icon :title="t('integration.token.onceOnly')" />
      <div class="token">
        <span class="mono">{{ created?.token }}</span>
        <el-button size="small" @click="copy(created?.token ?? '')">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.action.copy') }}
        </el-button>
      </div>
      <template #footer>
        <el-button type="primary" @click="created = undefined">{{ t('integration.token.saved') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.token {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 12px;
  margin-top: 12px;
  word-break: break-all;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}
</style>
