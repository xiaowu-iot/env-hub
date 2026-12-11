<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, shallowRef } from 'vue'
import type { FormRules } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import { roleApi, userApi } from '@/api/system'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useOrgStore } from '@/stores/org'
import { passwordMessageKey } from '@/utils/password'
import type { Id } from '@/types/common'
import type { RoleView, UserForm, UserQuery, UserView } from '@/types/system'
import { formatTime } from '@/utils/format'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'
import TablePager from '@/components/common/TablePager.vue'

const { t } = useI18n()

const org = useOrgStore()
const roles = shallowRef<RoleView[]>([])
const table = useTable((q) => userApi.page(q), {
  keyword: '',
  orgId: undefined,
  enabled: undefined,
} as UserQuery)
const dialog = useFormDialog<UserForm>({
  username: '',
  displayName: '',
  password: '',
  phone: '',
  email: '',
  orgId: '',
  roleIds: [],
  enabled: true,
  remark: '',
})
const rules = computed<FormRules>(() => ({
  username: [
    { required: true, message: t('system.user.usernameRequired') },
    { pattern: /^[A-Za-z0-9_.@-]+$/, message: t('system.user.usernamePattern') },
  ],
  displayName: [{ required: true, message: t('system.user.nameRequired') }],
  password: dialog.editing
    ? []
    : [
        { required: true, message: t('system.user.passwordRequired') },
        {
          validator: (_r, v: string, cb) => {
            const key = passwordMessageKey(v ?? '')
            return key ? cb(new Error(t(key))) : cb()
          },
        },
      ],
  email: [{ type: 'email', message: t('system.user.emailInvalid') }],
  orgId: [{ required: true, message: t('ledger.rule.orgRequired') }],
}))

const roleNames = (ids: Id[]) =>
  ids.map((id) => roles.value.find((r) => r.id === id)?.name ?? id).join(', ') || '—'

function edit(row: UserView) {
  dialog.open(row.id, {
    username: row.username,
    displayName: row.displayName,
    password: '',
    phone: row.phone ?? '',
    email: row.email ?? '',
    orgId: row.orgId,
    roleIds: row.roleIds,
    enabled: row.enabled,
    remark: row.remark ?? '',
  })
}

async function save() {
  if (await dialog.submit((f, id) => (id ? userApi.update(id, { ...f, password: '' }) : userApi.create(f))))
    void table.load()
}

async function resetPassword(row: UserView) {
  try {
    const { value } = await ElMessageBox.prompt(
      t('system.user.resetPrompt', { name: row.username }),
      t('system.user.resetPassword'),
      {
        inputType: 'password',
        inputValidator: (v: string) => {
          const key = passwordMessageKey(v ?? '')
          return key ? t(key) : true
        },
      },
    )
    await userApi.resetPassword(row.id, value)
    ElMessage.success(t('system.user.passwordReset'))
  } catch {
    // 取消
  }
}

async function toggle(row: UserView) {
  const message = row.enabled
    ? t('system.user.confirmDisable', { name: row.username })
    : t('system.user.confirmEnable', { name: row.username })
  if (await confirmAction(message, () => userApi.setEnabled(row.id, !row.enabled))) {
    void table.load()
  }
}

async function unlock(row: UserView) {
  if (
    await confirmAction(t('system.user.confirmUnlock', { name: row.username }), () => userApi.unlock(row.id))
  )
    void table.load()
}

async function remove(row: UserView) {
  if (
    await confirmAction(
      t('system.user.confirmRemove', { name: row.username }),
      () => userApi.remove(row.id),
      { danger: true },
    )
  )
    void table.load()
}

onMounted(async () => {
  roles.value = await roleApi.list().catch(() => [])
})
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="table.search()">
        <el-form-item>
          <el-input v-model="table.query.keyword" :placeholder="t('system.user.keyword')" clearable />
        </el-form-item>
        <el-form-item><OrgTreeSelect v-model="table.query.orgId" /></el-form-item>
        <el-form-item>
          <el-select v-model="table.query.enabled" :placeholder="t('common.label.status')" clearable>
            <el-option :label="t('common.state.enabled')" :value="true" />
            <el-option :label="t('common.state.disabled')" :value="false" />
          </el-select>
        </el-form-item>
        <el-button type="primary" native-type="submit">
          <el-icon><Search /></el-icon>
          {{ t('common.action.search') }}
        </el-button>
        <el-button @click="table.reset()">{{ t('common.action.reset') }}</el-button>
      </el-form>
    </div>
    <div class="eh-card eh-table-card">
      <div class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-button v-permission="'user:manage'" type="primary" @click="dialog.open()">
            <el-icon><Plus /></el-icon>
            {{ t('system.user.add') }}
          </el-button>
        </div>
      </div>
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column :label="t('system.field.username')" min-width="130">
          <template #default="{ row }">
            {{ row.username }}
            <el-tag v-if="row.superAdmin" size="small" type="danger" class="ml-6">
              {{ t('system.user.superShort') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="displayName" :label="t('system.profile.name')" width="110" />
        <el-table-column :label="t('common.label.org')" min-width="120">
          <template #default="{ row }">{{ org.nameOf(row.orgId) }}</template>
        </el-table-column>
        <el-table-column :label="t('system.profile.role')" min-width="140">
          <template #default="{ row }">{{ roleNames(row.roleIds) }}</template>
        </el-table-column>
        <el-table-column prop="phone" :label="t('system.user.phone')" width="130" />
        <el-table-column :label="t('common.label.status')" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.locked" type="danger" size="small">{{ t('system.user.locked') }}</el-tag>
            <el-tag v-else :type="row.enabled ? 'success' : 'info'" size="small">
              {{ row.enabled ? t('common.state.enabled') : t('common.state.disabled') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('system.user.lastLogin')" width="170">
          <template #default="{ row }">
            <div>{{ formatTime(row.lastLoginAt) }}</div>
            <div class="muted">{{ row.lastLoginIp }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="230" fixed="right">
          <template #default="{ row }">
            <template v-if="!row.superAdmin">
              <el-button v-permission="'user:manage'" link type="primary" @click="edit(row as UserView)">
                {{ t('common.action.edit') }}
              </el-button>
              <el-button
                v-permission="'user:manage'"
                link
                type="primary"
                @click="resetPassword(row as UserView)"
              >
                {{ t('system.user.resetPassword') }}
              </el-button>
              <el-button
                v-if="row.locked"
                v-permission="'user:manage'"
                link
                type="warning"
                @click="unlock(row as UserView)"
              >
                {{ t('system.user.unlock') }}
              </el-button>
              <el-button
                v-else
                v-permission="'user:manage'"
                link
                type="primary"
                @click="toggle(row as UserView)"
              >
                {{ row.enabled ? t('common.action.disable') : t('common.action.enable') }}
              </el-button>
              <el-button v-permission="'user:manage'" link type="danger" @click="remove(row as UserView)">
                {{ t('common.action.delete') }}
              </el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('system.user.edit') : t('system.user.add')"
      width="620px"
    >
      <el-form
        :ref="dialog.bindForm"
        :model="dialog.form"
        :rules="rules"
        label-width="130px"
        class="eh-grid-form"
      >
        <el-form-item :label="t('system.field.username')" prop="username">
          <el-input v-model="dialog.form.username" maxlength="64" :disabled="dialog.editing" />
        </el-form-item>
        <el-form-item :label="t('system.profile.name')" prop="displayName">
          <el-input v-model="dialog.form.displayName" maxlength="64" />
        </el-form-item>
        <el-form-item
          v-if="!dialog.editing"
          :label="t('system.user.initialPassword')"
          prop="password"
          class="full"
        >
          <el-input
            v-model="dialog.form.password"
            type="password"
            show-password
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item :label="t('system.user.phone')">
          <el-input v-model="dialog.form.phone" maxlength="32" />
        </el-form-item>
        <el-form-item :label="t('system.user.email')" prop="email">
          <el-input v-model="dialog.form.email" maxlength="128" />
        </el-form-item>
        <el-form-item :label="t('ledger.field.ownerOrg')" prop="orgId" class="full">
          <OrgTreeSelect v-model="dialog.form.orgId" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('system.profile.role')" class="full">
          <el-select v-model="dialog.form.roleIds" multiple style="width: 100%">
            <el-option v-for="r in roles" :key="r.id" :label="r.name" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('common.state.enabled')">
          <el-switch v-model="dialog.form.enabled" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')" class="full">
          <el-input v-model="dialog.form.remark" type="textarea" maxlength="255" />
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
