<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted } from 'vue'
import type { FormRules } from 'element-plus'
import { orgApi } from '@/api/system'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useOrgStore } from '@/stores/org'
import type { Id } from '@/types/common'
import type { OrgForm, OrgNode } from '@/types/system'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'

const { t } = useI18n()

const org = useOrgStore()
const dialog = useFormDialog<OrgForm>({
  name: '',
  code: '',
  parentId: '',
  sort: 0,
  contact: '',
  phone: '',
  remark: '',
})
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('system.org.nameRequired') }],
  parentId: [{ required: true, message: t('system.org.parentRequired') }],
}))

function create(parentId: Id | '' = '') {
  dialog.open(null, { parentId })
}

function edit(row: OrgNode) {
  dialog.open(row.id, {
    name: row.name,
    code: row.code ?? '',
    parentId: row.parentId ?? '',
    sort: row.sort,
    contact: row.contact ?? '',
    phone: row.phone ?? '',
    remark: row.remark ?? '',
  })
}

async function save() {
  if (await dialog.submit((f, id) => (id ? orgApi.update(id, f) : orgApi.create(f)))) void org.reload()
}

async function remove(row: OrgNode) {
  if (
    await confirmAction(t('system.org.confirmRemove', { name: row.name }), () => orgApi.remove(row.id), {
      danger: true,
    })
  ) {
    void org.reload()
  }
}

onMounted(() => void org.reload())
</script>

<template>
  <div class="eh-page">
    <div class="eh-card eh-table-card">
      <div class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-button v-permission="'org:manage'" type="primary" @click="create()">
            <el-icon><Plus /></el-icon>
            {{ t('system.org.add') }}
          </el-button>
          <el-button @click="org.reload()">
            <el-icon><Refresh /></el-icon>
            {{ t('common.action.refresh') }}
          </el-button>
        </div>
        <span class="muted">{{ t('system.org.hint') }}</span>
      </div>
      <el-table :data="org.tree" row-key="id" default-expand-all :tree-props="{ children: 'children' }">
        <el-table-column prop="name" :label="t('common.label.name')" min-width="220" />
        <el-table-column prop="code" :label="t('system.org.code')" width="140" />
        <el-table-column prop="contact" :label="t('system.org.contact')" width="120" />
        <el-table-column prop="phone" :label="t('system.org.phone')" width="140" />
        <el-table-column prop="sort" :label="t('system.org.sort')" width="80" />
        <el-table-column
          prop="remark"
          :label="t('common.label.remark')"
          min-width="160"
          show-overflow-tooltip
        />
        <el-table-column :label="t('common.label.actions')" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-permission="'org:manage'" link type="primary" @click="create(row.id)">
              {{ t('system.org.addChild') }}
            </el-button>
            <el-button v-permission="'org:manage'" link type="primary" @click="edit(row as OrgNode)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button
              v-if="row.parentId"
              v-permission="'org:manage'"
              link
              type="danger"
              @click="remove(row as OrgNode)"
            >
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('system.org.edit') : t('system.org.add')"
      width="520px"
    >
      <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="140px">
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('system.org.parent')" prop="parentId">
          <OrgTreeSelect v-model="dialog.form.parentId" :clearable="false" />
          <div class="muted hint">{{ t('system.org.moveHint') }}</div>
        </el-form-item>
        <el-form-item :label="t('system.org.code')">
          <el-input v-model="dialog.form.code" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('system.org.sort')">
          <el-input-number v-model="dialog.form.sort" :min="0" :max="9999" />
        </el-form-item>
        <el-form-item :label="t('system.org.contact')">
          <el-input v-model="dialog.form.contact" maxlength="32" />
        </el-form-item>
        <el-form-item :label="t('system.org.phone')">
          <el-input v-model="dialog.form.phone" maxlength="32" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')">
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

<style scoped>
.hint {
  font-size: 12px;
}
</style>
