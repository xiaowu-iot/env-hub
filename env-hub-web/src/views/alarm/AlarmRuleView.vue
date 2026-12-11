<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { alarmRuleApi } from '@/api/alarm'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import { useAuthStore } from '@/stores/auth'
import { useOrgStore } from '@/stores/org'
import type {
  AlarmRule,
  AlarmRuleForm,
  RuleParamDef,
  RuleParamValue,
  RuleScope,
  RuleTypeDef,
} from '@/types/alarm'
import { ALARM_LEVELS, alarmTypeName, levelOf } from '@/utils/alarm'
import { isGlobalRule } from '@/utils/globalRule'
import TablePager from '@/components/common/TablePager.vue'
import MultiObjectSelect from '@/components/ledger/MultiObjectSelect.vue'
import RuleParamsForm from '@/components/alarm/RuleParamsForm.vue'

/**
 * 报警规则：类型、范围（全部 / 站点 / 数采仪）、级别、参数。参数表单按 `/alarm-rules/types` 的定义渲染，
 * 前端不写死规则类型；内置规则不能删除、不能改类型，可以停用和改参数。
 * 转发中断规则和顶级组织「全部」范围的规则对全平台生效，受组织范围限制的用户只能看（后端同样限制）。
 */
const SCOPES: RuleScope[] = ['ALL', 'SITE', 'DAU']

const { t } = useI18n()
const auth = useAuthStore()
const org = useOrgStore()
const { can, canGlobal } = usePermission()
const typeDefs = shallowRef<RuleTypeDef[]>([])
const table = useTable((q) => alarmRuleApi.page(q), { type: '', keyword: '' })

const dialog = useFormDialog<AlarmRuleForm>({
  name: '',
  type: '',
  scope: 'ALL',
  scopeIds: [],
  params: {},
  level: 2,
  enabled: true,
})
const editingBuiltin = ref(false)
/** 正在编辑的规则属于哪个组织；新建的规则属于当前用户的组织 */
const editingOwner = ref<string | null>(null)
const paramsRef = ref<InstanceType<typeof RuleParamsForm>>()
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('alarm.rule.nameRequired') }],
  type: [{ required: true, message: t('alarm.rule.typeRequired') }],
}))

const defOf = (type: string) => typeDefs.value.find((d) => d.type === type)
const typeName = (type: string) => defOf(type)?.name ?? alarmTypeName(type)
const formDefs = computed<RuleParamDef[]>(() => defOf(dialog.form.type)?.params ?? [])
/** 转发链路中断和设备无关，只能是全部范围 */
const scopeFixed = computed(() => dialog.form.type === 'FORWARD_DOWN')

/** 没有组织查看权限时拿不到组织树，判断不了，交给后端 */
const isTopOrg = (id: string) => can('org:view') && org.index.has(id) && org.index.get(id)?.parentId == null
const unrestricted = computed(() => canGlobal('alarm-rule:manage'))
/** 受限用户不能改的规则：全平台共用的 */
const locked = (row: AlarmRule) => !unrestricted.value && isGlobalRule(row, isTopOrg)
const formLocked = computed(
  () =>
    !unrestricted.value &&
    isGlobalRule(
      {
        type: dialog.form.type,
        scope: scopeFixed.value ? 'ALL' : dialog.form.scope,
        ownerOrgId: editingOwner.value,
      },
      isTopOrg,
    ),
)

function changeType(type: string) {
  dialog.form.type = type
  dialog.form.params = {}
}

function create() {
  editingBuiltin.value = false
  editingOwner.value = auth.user?.orgId ?? null
  dialog.open(null, { type: typeDefs.value[0]?.type ?? '' })
}

function edit(row: AlarmRule) {
  editingBuiltin.value = row.builtin
  editingOwner.value = row.ownerOrgId ?? null
  dialog.open(row.id, {
    name: row.name,
    type: row.type,
    scope: row.scope,
    scopeIds: row.scopeIds ?? [],
    params: { ...(row.params ?? {}) },
    level: row.level,
    enabled: row.enabled,
  })
}

async function save() {
  const miss = paramsRef.value?.missing()
  if (miss) {
    ElMessage.warning(t('common.message.required', { field: miss }))
    return
  }
  if (scopeFixed.value) dialog.form.scope = 'ALL'
  if (dialog.form.scope !== 'ALL' && !dialog.form.scopeIds.length) {
    ElMessage.warning(t('alarm.rule.scopeRequired'))
    return
  }
  const ok = await dialog.submit((f, id) => {
    const form: AlarmRuleForm = { ...f, scopeIds: f.scope === 'ALL' ? [] : f.scopeIds }
    return id ? alarmRuleApi.update(id, form) : alarmRuleApi.create(form)
  })
  if (ok) void table.load()
}

const toForm = (row: AlarmRule, enabled: boolean): AlarmRuleForm => ({
  name: row.name,
  type: row.type,
  scope: row.scope,
  scopeIds: row.scopeIds ?? [],
  params: row.params ?? {},
  level: row.level,
  enabled,
})

async function toggle(row: AlarmRule, enabled: boolean) {
  try {
    await alarmRuleApi.update(row.id, toForm(row, enabled))
    ElMessage.success(enabled ? t('alarm.rule.enabledMsg') : t('alarm.rule.disabledMsg'))
  } catch {
    // 已提示
  }
  void table.load()
}

async function remove(row: AlarmRule) {
  if (
    await confirmAction(
      t('alarm.rule.confirmRemove', { name: row.name }),
      () => alarmRuleApi.remove(row.id),
      {
        danger: true,
      },
    )
  )
    void table.load()
}

function scopeText(row: AlarmRule): string {
  if (row.scope === 'SITE') return t('alarm.rule.scopeSites', { n: row.scopeIds?.length ?? 0 })
  if (row.scope === 'DAU') return t('alarm.rule.scopeDaus', { n: row.scopeIds?.length ?? 0 })
  return t('alarm.rule.scope.ALL')
}

function formatParam(d: RuleParamDef, v: RuleParamValue): string {
  if (v == null || v === '') return '—'
  if (d.type === 'BOOL') return v ? t('common.state.yes') : t('common.state.no')
  if (d.type === 'PERIOD')
    return (Array.isArray(v) ? v : [String(v)])
      .map((p) => d.options?.find((o) => o.value === p)?.label ?? t(`monitor.period.${p}`))
      .join(t('alarm.rule.sep'))
  if (d.type === 'SELECT') return d.options?.find((o) => o.value === String(v))?.label ?? String(v)
  return String(v)
}

function paramsText(row: AlarmRule): string {
  const defs = defOf(row.type)?.params
  const params = row.params ?? {}
  if (!defs) {
    return Object.entries(params)
      .map(([k, v]) => `${k}=${Array.isArray(v) ? v.join(',') : String(v)}`)
      .join('; ')
  }
  return defs
    .filter((d) => d.key in params)
    .map((d) => `${d.label}: ${formatParam(d, params[d.key] ?? null)}`)
    .join(t('alarm.rule.paramSep'))
}

onMounted(async () => {
  void org.load()
  typeDefs.value = await alarmRuleApi.types().catch(() => [])
})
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
            style="width: 180px"
            @keyup.enter="table.search()"
            @clear="table.search()"
          />
          <el-select
            v-model="table.query.type"
            :placeholder="t('alarm.rule.allTypes')"
            clearable
            style="width: 180px"
            @change="table.search()"
          >
            <el-option v-for="d in typeDefs" :key="d.type" :label="d.name" :value="d.type" />
          </el-select>
          <el-button type="primary" :disabled="!typeDefs.length" @click="create">
            <el-icon><Plus /></el-icon>
            {{ t('alarm.rule.add') }}
          </el-button>
        </div>
        <span class="muted">{{ t('alarm.rule.intro') }}</span>
      </div>
      <el-alert
        v-if="!unrestricted"
        type="info"
        :closable="false"
        show-icon
        :title="t('alarm.rule.globalHint')"
        class="ar-global"
      />
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column :label="t('common.label.name')" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.name }}
            <el-tag v-if="row.builtin" size="small" type="info" class="ar-builtin">
              {{ t('alarm.rule.builtin') }}
            </el-tag>
            <el-tag v-if="isGlobalRule(row as AlarmRule, isTopOrg)" size="small" class="ar-builtin">
              {{ t('alarm.rule.global') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.type')" width="130">
          <template #default="{ row }">{{ typeName(row.type) }}</template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.level')" width="80">
          <template #default="{ row }">
            <el-tag :type="levelOf(row.level).type" effect="dark" size="small">
              {{ levelOf(row.level).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.rule.scopeLabel')" width="130">
          <template #default="{ row }">{{ scopeText(row as AlarmRule) }}</template>
        </el-table-column>
        <el-table-column :label="t('alarm.rule.params')" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="muted">{{ paramsText(row as AlarmRule) || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.enabled')" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="row.enabled"
              size="small"
              :disabled="locked(row as AlarmRule)"
              :title="locked(row as AlarmRule) ? t('common.message.superAdminOnly') : undefined"
              @change="(v: string | number | boolean) => toggle(row as AlarmRule, !!v)"
            />
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="edit(row as AlarmRule)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button
              v-if="!row.builtin && !locked(row as AlarmRule)"
              link
              type="danger"
              @click="remove(row as AlarmRule)"
            >
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('alarm.rule.edit') : t('alarm.rule.add')"
      width="640px"
      top="6vh"
    >
      <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="130px">
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('alarm.col.type')" prop="type">
          <el-select
            :model-value="dialog.form.type"
            :disabled="dialog.editing"
            style="width: 260px"
            @change="changeType"
          >
            <el-option v-for="d in typeDefs" :key="d.type" :label="d.name" :value="d.type" />
          </el-select>
          <div v-if="defOf(dialog.form.type)?.description" class="muted ar-hint">
            {{ defOf(dialog.form.type)?.description }}
          </div>
        </el-form-item>
        <el-form-item :label="t('alarm.col.level')">
          <el-radio-group v-model="dialog.form.level">
            <el-radio v-for="l in ALARM_LEVELS" :key="l" :value="l">{{ levelOf(l).label }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="t('alarm.rule.scopeLabel')">
          <span v-if="scopeFixed" class="muted">{{ t('alarm.rule.scopeFixed') }}</span>
          <el-radio-group v-else v-model="dialog.form.scope" @change="dialog.form.scopeIds = []">
            <el-radio v-for="s in SCOPES" :key="s" :value="s">{{ t(`alarm.rule.scope.${s}`) }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="!scopeFixed && dialog.form.scope !== 'ALL'" label=" ">
          <MultiObjectSelect
            v-model="dialog.form.scopeIds"
            :kind="dialog.form.scope === 'SITE' ? 'site' : 'dau'"
            style="width: 100%"
          />
        </el-form-item>
        <el-divider v-if="formDefs.length" content-position="left">{{ t('alarm.rule.params') }}</el-divider>
        <RuleParamsForm
          v-if="dialog.visible"
          :key="dialog.form.type"
          ref="paramsRef"
          v-model="dialog.form.params"
          :defs="formDefs"
        />
        <el-form-item :label="t('common.label.enabled')">
          <el-switch v-model="dialog.form.enabled" />
        </el-form-item>
        <div v-if="editingBuiltin" class="muted ar-hint">{{ t('alarm.rule.builtinHint') }}</div>
        <el-alert
          v-if="formLocked"
          type="warning"
          :closable="false"
          show-icon
          :title="t('alarm.rule.globalLocked')"
          class="ar-hint"
        />
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" :disabled="formLocked" @click="save">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.ar-builtin {
  margin-left: 6px;
}

.ar-global {
  margin-bottom: 10px;
}

.ar-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}
</style>
