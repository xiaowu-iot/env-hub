<script setup lang="ts">
import { computed, onMounted, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { roleApi } from '@/api/system'
import { useList } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import type { PermissionView, RoleForm, RoleView } from '@/types/system'
import GlobalOnlyNotice from '@/components/common/GlobalOnlyNotice.vue'

const { t, te } = useI18n()
/** 角色是全平台共用的：受组织范围限制的管理员（包括拿到内置「管理员」角色的）只能看，后端同样限制 */
const { canGlobal } = usePermission()
const manage = computed(() => canGlobal('role:manage'))
/** 权限点、模块名按编码取翻译，没有翻译的（后端新增的）回退到后端给的名称 */
const permissionLabel = (p: PermissionView) =>
  te(`system.permission.${p.code}`) ? t(`system.permission.${p.code}`) : p.name
const moduleName = (m: string) => (te(`system.role.module.${m}`) ? t(`system.role.module.${m}`) : m)

const list = useList(() => roleApi.list())
const permissions = shallowRef<PermissionView[]>([])
const dialog = useFormDialog<RoleForm>({ code: '', name: '', permissions: [], remark: '' })
const rules = computed<FormRules>(() => ({
  code: [
    { required: true, message: t('system.role.codeRequired') },
    { pattern: /^[a-z0-9_-]+$/, message: t('system.role.codePattern') },
  ],
  name: [{ required: true, message: t('system.role.nameRequired') }],
}))

/** 权限点按模块分组展示 */
const groups = computed(() => {
  const map = new Map<string, PermissionView[]>()
  for (const p of permissions.value) {
    const arr = map.get(p.module)
    if (arr) arr.push(p)
    else map.set(p.module, [p])
  }
  return [...map.entries()].map(([module, items]) => ({
    module,
    name: moduleName(module),
    items,
  }))
})

const permissionName = (code: string) => {
  const p = permissions.value.find((x) => x.code === code)
  return p ? permissionLabel(p) : code
}

function toggleGroup(items: PermissionView[], checked: boolean) {
  const codes = items.map((p) => p.code)
  const set = new Set(dialog.form.permissions)
  codes.forEach((c) => (checked ? set.add(c) : set.delete(c)))
  dialog.form.permissions = [...set]
}

function groupState(items: PermissionView[]) {
  const n = items.filter((p) => dialog.form.permissions.includes(p.code)).length
  return { all: n === items.length, some: n > 0 && n < items.length }
}

function edit(row: RoleView) {
  dialog.open(row.id, {
    code: row.code,
    name: row.name,
    permissions: row.permissions,
    remark: row.remark ?? '',
  })
}

async function save() {
  if (await dialog.submit((f, id) => (id ? roleApi.update(id, f) : roleApi.create(f)))) void list.load()
}

async function remove(row: RoleView) {
  if (
    await confirmAction(t('system.role.confirmRemove', { name: row.name }), () => roleApi.remove(row.id), {
      danger: true,
    })
  )
    void list.load()
}

onMounted(async () => {
  permissions.value = await roleApi.permissions().catch(() => [])
})
</script>

<template>
  <div class="eh-page">
    <GlobalOnlyNotice permission="role:manage" />
    <div class="eh-card eh-table-card">
      <div v-if="manage" class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-button type="primary" @click="dialog.open()">
            <el-icon><Plus /></el-icon>
            {{ t('system.role.add') }}
          </el-button>
        </div>
      </div>
      <el-table v-loading="list.loading" :data="list.rows" row-key="id">
        <el-table-column :label="t('common.label.name')" width="160">
          <template #default="{ row }">
            {{ row.name }}
            <el-tag v-if="row.builtin" size="small" class="ml-6">{{ t('system.role.builtin') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="code" :label="t('system.org.code')" width="140" />
        <el-table-column :label="t('system.profile.permissions')">
          <template #default="{ row }">
            <el-tag v-for="p in row.permissions.slice(0, 12)" :key="p" size="small" type="info" class="perm">
              {{ permissionName(p) }}
            </el-tag>
            <span v-if="row.permissions.length > 12" class="muted">
              {{ t('system.role.total', { n: row.permissions.length }) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column v-if="manage" :label="t('common.label.actions')" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="edit(row as RoleView)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button v-if="!row.builtin" link type="danger" @click="remove(row as RoleView)">
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('system.role.edit') : t('system.role.add')"
      width="760px"
      top="6vh"
    >
      <el-form
        :ref="dialog.bindForm"
        :model="dialog.form"
        :rules="rules"
        label-width="90px"
        class="eh-grid-form"
      >
        <el-form-item :label="t('system.org.code')" prop="code">
          <el-input v-model="dialog.form.code" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')" class="full">
          <el-input v-model="dialog.form.remark" maxlength="255" />
        </el-form-item>
      </el-form>
      <div class="matrix">
        <div v-for="g in groups" :key="g.module" class="matrix__group">
          <el-checkbox
            :model-value="groupState(g.items).all"
            :indeterminate="groupState(g.items).some"
            class="matrix__title"
            @change="(v: string | number | boolean) => toggleGroup(g.items, !!v)"
          >
            {{ g.name }}
          </el-checkbox>
          <el-checkbox-group v-model="dialog.form.permissions" class="matrix__items">
            <el-checkbox v-for="p in g.items" :key="p.code" :value="p.code">
              {{ permissionLabel(p) }}
              <span class="muted mono">{{ p.code }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </div>
      </div>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" @click="save">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.perm {
  margin: 2px 4px 2px 0;
}

.matrix {
  max-height: 52vh;
  overflow: auto;

  &__group {
    padding: 10px 12px;
    margin-bottom: 8px;
    background: var(--el-fill-color-lighter);
    border-radius: 4px;
  }

  &__title {
    font-weight: 600;
  }

  &__items {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 0 12px;
    padding-left: 24px;
  }
}
</style>
