<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { pushApi } from '@/api/push'
import { ApiError } from '@/api/http'
import { useList } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import { useOrgStore } from '@/stores/org'
import type { Id } from '@/types/common'
import type {
  FieldMapping,
  FilterCondition,
  FilterOperator,
  Naming,
  PreviewResult,
  PushDataTypeInfo,
  PushFormat,
  PushTargetView,
  PushTemplate,
  SubscriptionForm,
  SubscriptionView,
  StatPeriodCode,
  TimeFormat,
} from '@/types/push'
import { allScope, scopeText } from '@/utils/push'
import JsonBlock from '@/components/common/JsonBlock.vue'
import FactorMultiSelect from '@/components/ledger/FactorMultiSelect.vue'
import SiteScopeEditor from './SiteScopeEditor.vue'
import PushReplayDialog from './PushReplayDialog.vue'

/**
 * 推送订阅：数据类型 × 站点范围 × 因子 × 过滤条件 → 推送目标，可选字段模板；
 * 编辑时用样例数据预览推出去的报文（标准报文和按模板渲染后的报文）。
 */
const props = defineProps<{ targets: PushTargetView[] }>()

const OPERATOR_DEFS: { value: FilterOperator; noValue?: boolean; list?: boolean }[] = [
  { value: 'EQ' },
  { value: 'NE' },
  { value: 'GT' },
  { value: 'GE' },
  { value: 'LT' },
  { value: 'LE' },
  { value: 'IN', list: true },
  { value: 'NOT_IN', list: true },
  { value: 'CONTAINS' },
  { value: 'EXISTS', noValue: true },
  { value: 'NOT_EXISTS', noValue: true },
]
const TIME_FORMAT_VALUES: TimeFormat[] = [
  'ISO_UTC',
  'ISO_OFFSET',
  'DATETIME',
  'EPOCH_MILLIS',
  'EPOCH_SECONDS',
]
const NAMING_VALUES: Naming[] = ['CAMEL', 'SNAKE', 'PASCAL']
const TIME_ZONES = ['Asia/Shanghai', 'Asia/Ho_Chi_Minh', 'Asia/Hong_Kong', 'Asia/Singapore', 'UTC']
/** 统计数据的周期，订阅了 data.stat 才有意义 */
const STAT_PERIODS: StatPeriodCode[] = ['MINUTE', 'HOUR', 'DAY']
/** 能按时段补推的数据类型 */
const REPLAYABLE = ['data.rtd', 'data.stat']
/** 每条消息都有的字段（data 下面的按数据类型的样例补充） */
const BASE_FIELDS = [
  'id',
  'type',
  'occurredAt',
  'device.mn',
  'device.dauId',
  'device.siteId',
  'device.siteName',
  'device.orgId',
]

const standardFormat = (): PushFormat => ({
  numberScale: null,
  timeFormat: 'ISO_UTC',
  timeZone: null,
  naming: 'CAMEL',
})
const isStandardFormat = (f?: PushFormat | null) =>
  !f ||
  (f.numberScale == null && (f.timeFormat ?? 'ISO_UTC') === 'ISO_UTC' && (f.naming ?? 'CAMEL') === 'CAMEL')

const { t } = useI18n()
const { canGlobal } = usePermission()
const org = useOrgStore()
const operators = computed(() => OPERATOR_DEFS.map((o) => ({ ...o, label: t(`push.sub.op.${o.value}`) })))
const timeFormats = computed(() =>
  TIME_FORMAT_VALUES.map((value) => ({ value, label: t(`push.sub.timeFmt.${value}`) })),
)
const namings = computed(() =>
  NAMING_VALUES.map((value) => ({ value, label: t(`push.sub.naming.${value}`) })),
)

const dataTypes = shallowRef<PushDataTypeInfo[]>([])
const targetFilter = ref<Id | ''>('')
const list = useList(() => pushApi.subscriptions(targetFilter.value || undefined), { immediate: false })
const dialog = useFormDialog<SubscriptionForm>({
  name: '',
  targetId: '',
  eventTypes: [],
  scope: allScope(),
  factorCodes: [],
  periods: [],
  filters: [],
  template: null,
  enabled: true,
  remark: '',
})
const rules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('push.sub.rules.name') }],
  targetId: [{ required: true, message: t('push.sub.rules.target') }],
  eventTypes: [{ type: 'array', required: true, min: 1, message: t('push.sub.rules.events') }],
}))

/** 过滤条件在表单里的形态：值统一用文本编辑，提交时按比较方式转换 */
interface FilterRow {
  field: string
  op: FilterOperator
  text: string
}
const filterRows = ref<FilterRow[]>([])
/** 推送报文：false 原样推标准报文（默认），true 自定义字段、格式 */
const customize = ref(false)
const useTemplate = ref(false)
interface MappingRow {
  mode: 'field' | 'const'
  source: string
  value: string
  target: string
  scale: number | undefined
}
const mappingRows = ref<MappingRow[]>([])
const format = ref<PushFormat>(standardFormat())
const previewType = ref('')
const preview = shallowRef<PreviewResult>()
const previewError = ref('')
const previewing = ref(false)

const eventLabel = (code: string) => dataTypes.value.find((e) => e.code === code)?.label ?? code
const targetName = (id: Id) => props.targets.find((x) => x.id === id)?.name ?? id

/** 字段路径建议：公共字段 + 所选数据类型样例里的 data.* + 预览出来的标准报文 */
const fieldOptions = computed(() => {
  const paths = new Set<string>(BASE_FIELDS)
  const walk = (obj: unknown, prefix: string) => {
    if (obj && typeof obj === 'object' && !Array.isArray(obj)) {
      for (const [k, v] of Object.entries(obj)) {
        const p = prefix ? `${prefix}.${k}` : k
        paths.add(p)
        walk(v, p)
      }
    }
  }
  for (const code of dialog.form.eventTypes)
    walk(dataTypes.value.find((e) => e.code === code)?.sampleData, 'data')
  if (preview.value) walk(preview.value.standard, '')
  return [...paths]
})

function toCondition(r: FilterRow): FilterCondition {
  const op = OPERATOR_DEFS.find((o) => o.value === r.op)
  if (op?.noValue) return { field: r.field.trim(), op: r.op }
  if (op?.list)
    return {
      field: r.field.trim(),
      op: r.op,
      value: r.text
        .split(/[,，]/) // i18n-ignore
        .map((s) => s.trim())
        .filter(Boolean),
    }
  const n = Number(r.text)
  return { field: r.field.trim(), op: r.op, value: r.text.trim() !== '' && Number.isFinite(n) ? n : r.text }
}

function fromCondition(c: FilterCondition): FilterRow {
  return {
    field: c.field,
    op: c.op,
    text: Array.isArray(c.value) ? c.value.join(',') : c.value == null ? '' : String(c.value),
  }
}

function toMapping(r: MappingRow): FieldMapping {
  const scale = r.scale ?? null
  return r.mode === 'const'
    ? { source: null, target: r.target.trim(), value: r.value, scale }
    : { source: r.source.trim(), target: r.target.trim() || null, scale }
}

function fromMapping(m: FieldMapping): MappingRow {
  const constant = !m.source && m.value != null
  return {
    mode: constant ? 'const' : 'field',
    source: m.source ?? '',
    value: constant ? String(m.value) : '',
    target: m.target ?? '',
    scale: m.scale ?? undefined,
  }
}

function collect(): Pick<SubscriptionForm, 'filters' | 'template'> {
  const filters = filterRows.value.filter((r) => r.field.trim()).map(toCondition)
  if (!customize.value) return { filters, template: null }
  const fields = useTemplate.value
    ? mappingRows.value.filter((r) => (r.mode === 'field' ? r.source.trim() : r.target.trim())).map(toMapping)
    : []
  const f = format.value
  const customFormat = !isStandardFormat(f)
  return {
    filters,
    template:
      fields.length || customFormat
        ? { fields, format: customFormat ? { ...f, timeZone: f.timeZone || null } : null }
        : null,
  }
}

function templateText(tpl: PushTemplate | null): string {
  if (!tpl) return t('push.sub.tplStandard')
  if (tpl.fields.length) return t('push.sub.tplFields', { n: tpl.fields.length })
  return isStandardFormat(tpl.format) ? t('push.sub.tplStandard') : t('push.sub.tplFormat')
}

function resetEditor(row?: SubscriptionView) {
  filterRows.value = (row?.filters ?? []).map(fromCondition)
  mappingRows.value = (row?.template?.fields ?? []).map(fromMapping)
  useTemplate.value = mappingRows.value.length > 0
  format.value = { ...standardFormat(), ...(row?.template?.format ?? {}) }
  customize.value = useTemplate.value || !isStandardFormat(row?.template?.format)
  previewType.value = row?.eventTypes[0] ?? dataTypes.value[0]?.code ?? ''
  preview.value = undefined
  previewError.value = ''
}

function create() {
  const first = dataTypes.value[0]?.code
  dialog.open(null, {
    targetId: targetFilter.value || props.targets[0]?.id || '',
    eventTypes: first ? [first] : [],
  })
  resetEditor()
}

function edit(row: SubscriptionView) {
  dialog.open(row.id, {
    name: row.name,
    targetId: row.targetId,
    eventTypes: [...row.eventTypes],
    scope: row.scope ?? allScope(),
    factorCodes: [...(row.factorCodes ?? [])],
    periods: [...(row.periods ?? [])],
    filters: row.filters,
    template: row.template,
    enabled: row.enabled,
    remark: row.remark ?? '',
  })
  resetEditor(row)
}

function toggleTemplate(on: boolean) {
  useTemplate.value = on
  if (on && !mappingRows.value.length) {
    mappingRows.value = [
      { mode: 'field', source: 'device.mn', value: '', target: 'mn', scale: undefined },
      { mode: 'field', source: 'device.siteName', value: '', target: 'site', scale: undefined },
      { mode: 'field', source: 'occurredAt', value: '', target: 'time', scale: undefined },
    ]
  }
}

function addMapping(mode: MappingRow['mode']) {
  mappingRows.value.push({ mode, source: '', value: '', target: '', scale: undefined })
}

async function runPreview() {
  if (!previewType.value) return
  previewing.value = true
  previewError.value = ''
  try {
    const { filters, template } = collect()
    preview.value = await pushApi.preview({
      eventType: previewType.value,
      factorCodes: dialog.form.factorCodes,
      filters,
      template,
    })
  } catch (e) {
    preview.value = undefined
    previewError.value = e instanceof ApiError ? e.message : String(e)
  } finally {
    previewing.value = false
  }
}

async function save() {
  if (dialog.form.scope.type !== 'ALL' && !dialog.form.scope.ids.length) {
    ElMessage.warning(t('push.sub.rules.scope'))
    return
  }
  const ok = await dialog.submit((f, id) => {
    const form = { ...f, ...collect() }
    return id ? pushApi.updateSubscription(id, form) : pushApi.createSubscription(form)
  })
  if (ok) void list.load()
}

async function toggle(row: SubscriptionView) {
  try {
    await pushApi.setSubscriptionEnabled(row.id, !row.enabled)
    ElMessage.success(row.enabled ? t('push.sub.disabledMsg') : t('push.sub.enabledMsg'))
  } catch {
    // 已提示
  }
  void list.load()
}

async function remove(row: SubscriptionView) {
  if (
    await confirmAction(
      t('push.sub.confirmRemove', { name: row.name }),
      () => pushApi.removeSubscription(row.id),
      { danger: true },
    )
  )
    void list.load()
}

onMounted(async () => {
  void org.load()
  void list.load()
  dataTypes.value = await pushApi.dataTypes().catch(() => [])
})

const statSelected = computed(() => dialog.form.eventTypes.includes('data.stat'))
const periodText = (row: SubscriptionView) =>
  row.periods?.length ? row.periods.map((p) => t(`monitor.period.${p}`)).join(t('push.sep')) : ''
const canReplay = (row: SubscriptionView) => row.eventTypes.some((e) => REPLAYABLE.includes(e))
const replayDialog = ref<InstanceType<typeof PushReplayDialog>>()

defineExpose({ reload: () => list.load() })
</script>

<template>
  <div>
    <div class="eh-toolbar">
      <div class="eh-toolbar__left">
        <el-select
          v-model="targetFilter"
          :placeholder="t('push.sub.allTargets')"
          clearable
          style="width: 200px"
          @change="list.load()"
        >
          <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id" />
        </el-select>
        <el-button v-if="canGlobal('push:manage')" type="primary" :disabled="!targets.length" @click="create">
          <el-icon><Plus /></el-icon>
          {{ t('push.sub.add') }}
        </el-button>
        <span v-if="!targets.length" class="muted">{{ t('push.sub.addTargetFirst') }}</span>
      </div>
    </div>
    <el-table v-loading="list.loading" :data="list.rows" row-key="id">
      <el-table-column prop="name" :label="t('common.label.name')" min-width="140" />
      <el-table-column :label="t('push.sub.target')" width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.targetName || targetName(row.targetId) }}</template>
      </el-table-column>
      <el-table-column :label="t('push.sub.dataTypes')" min-width="200">
        <template #default="{ row }">
          <el-tag v-for="e in row.eventTypes" :key="e" size="small" class="ps-tag">
            {{ eventLabel(e) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.sub.scope')" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ scopeText(row.scope, org.nameOf) }}</template>
      </el-table-column>
      <el-table-column :label="t('push.sub.factors')" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono ps-sub">
            {{ row.factorCodes?.length ? row.factorCodes.join(', ') : t('push.sub.all') }}
          </span>
          <div v-if="periodText(row as SubscriptionView)" class="muted ps-sub">
            {{ periodText(row as SubscriptionView) }}
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.sub.filter')" width="70" align="right">
        <template #default="{ row }">{{ row.filters?.length || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('push.sub.payload')" width="140">
        <template #default="{ row }">{{ templateText(row.template) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.label.enabled')" width="80">
        <template #default="{ row }">
          <el-switch
            :model-value="row.enabled"
            size="small"
            :disabled="!canGlobal('push:manage')"
            @change="toggle(row as SubscriptionView)"
          />
        </template>
      </el-table-column>
      <el-table-column
        v-if="canGlobal('push:manage')"
        :label="t('common.label.actions')"
        width="170"
        fixed="right"
      >
        <template #default="{ row }">
          <el-button
            v-if="canReplay(row as SubscriptionView)"
            link
            type="primary"
            @click="replayDialog?.open(row as SubscriptionView)"
          >
            {{ t('push.replay.action') }}
          </el-button>
          <el-button link type="primary" @click="edit(row as SubscriptionView)">
            {{ t('common.action.edit') }}
          </el-button>
          <el-button link type="danger" @click="remove(row as SubscriptionView)">
            {{ t('common.action.delete') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('push.sub.empty') }}</span>
      </template>
    </el-table>

    <PushReplayDialog ref="replayDialog" :data-types="dataTypes" />

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('push.sub.edit') : t('push.sub.add')"
      width="1080px"
      top="4vh"
    >
      <div class="ps">
        <el-form
          :ref="dialog.bindForm"
          :model="dialog.form"
          :rules="rules"
          label-width="120px"
          class="ps__form"
        >
          <el-form-item :label="t('common.label.name')" prop="name">
            <el-input v-model="dialog.form.name" maxlength="64" />
          </el-form-item>
          <el-form-item :label="t('push.sub.target')" prop="targetId">
            <el-select v-model="dialog.form.targetId" style="width: 100%">
              <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id" />
            </el-select>
          </el-form-item>
          <el-form-item :label="t('push.sub.dataTypes')" prop="eventTypes">
            <el-checkbox-group v-model="dialog.form.eventTypes" class="ps__events">
              <el-checkbox v-for="e in dataTypes" :key="e.code" :value="e.code">{{ e.label }}</el-checkbox>
            </el-checkbox-group>
          </el-form-item>
          <el-form-item v-if="statSelected" :label="t('push.sub.periods')">
            <el-checkbox-group v-model="dialog.form.periods">
              <el-checkbox v-for="p in STAT_PERIODS" :key="p" :value="p">
                {{ t(`monitor.period.${p}`) }}
              </el-checkbox>
            </el-checkbox-group>
            <div class="muted ps-hint">{{ t('push.sub.periodsHint') }}</div>
          </el-form-item>
          <el-form-item :label="t('push.sub.scope')">
            <SiteScopeEditor v-model="dialog.form.scope" />
          </el-form-item>
          <el-form-item :label="t('push.sub.factors')">
            <FactorMultiSelect
              v-model="dialog.form.factorCodes"
              :placeholder="t('push.sub.factorsPh')"
              style="width: 100%"
            />
            <div class="muted ps-hint">{{ t('push.sub.factorsHint') }}</div>
          </el-form-item>
          <el-form-item :label="t('push.sub.filters')">
            <div class="ps__rows">
              <div v-for="(r, i) in filterRows" :key="i" class="ps__row">
                <el-select
                  v-model="r.field"
                  filterable
                  allow-create
                  :placeholder="t('push.sub.field')"
                  style="width: 190px"
                >
                  <el-option v-for="p in fieldOptions" :key="p" :label="p" :value="p" />
                </el-select>
                <el-select v-model="r.op" style="width: 130px">
                  <el-option v-for="o in operators" :key="o.value" :label="o.label" :value="o.value" />
                </el-select>
                <el-input
                  v-if="!operators.find((o) => o.value === r.op)?.noValue"
                  v-model="r.text"
                  :placeholder="
                    operators.find((o) => o.value === r.op)?.list
                      ? t('push.sub.listHint')
                      : t('push.sub.value')
                  "
                />
                <el-button link type="danger" @click="filterRows.splice(i, 1)">
                  <el-icon><Delete /></el-icon>
                </el-button>
              </div>
              <el-button
                text
                type="primary"
                size="small"
                @click="filterRows.push({ field: '', op: 'EQ', text: '' })"
              >
                <el-icon><Plus /></el-icon>
                {{ t('push.sub.addCondition') }}
              </el-button>
            </div>
          </el-form-item>
          <el-form-item :label="t('push.sub.payloadLabel')">
            <div class="ps__rows">
              <el-radio-group v-model="customize">
                <el-radio :value="false">{{ t('push.sub.standardPayload') }}</el-radio>
                <el-radio :value="true">{{ t('push.sub.custom') }}</el-radio>
              </el-radio-group>
              <span class="muted ps-hint">
                {{ customize ? t('push.sub.customHint') : t('push.sub.standardHint') }}
              </span>
            </div>
          </el-form-item>
          <el-form-item v-if="customize" :label="t('push.sub.payloadFormat')">
            <div class="ps__format">
              <label>{{ t('push.sub.numScale') }}</label>
              <el-input-number
                v-model="format.numberScale"
                :min="0"
                :max="6"
                :value-on-clear="null"
                :placeholder="t('push.sub.noProcess')"
                controls-position="right"
              />
              <label>{{ t('push.sub.naming1') }}</label>
              <el-select v-model="format.naming">
                <el-option v-for="o in namings" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
              <label>{{ t('push.sub.timeFormat') }}</label>
              <el-select v-model="format.timeFormat">
                <el-option v-for="o in timeFormats" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
              <label>{{ t('push.sub.timeZone') }}</label>
              <el-select
                v-model="format.timeZone"
                filterable
                allow-create
                clearable
                :placeholder="t('push.sub.tzPh')"
                :disabled="format.timeFormat === 'ISO_UTC' || !!format.timeFormat?.startsWith('EPOCH')"
              >
                <el-option v-for="z in TIME_ZONES" :key="z" :label="z" :value="z" />
              </el-select>
              <span class="muted ps-hint">{{ t('push.sub.formatHint') }}</span>
            </div>
          </el-form-item>
          <el-form-item v-if="customize" :label="t('push.sub.mapping')">
            <div class="ps__rows">
              <el-switch
                :model-value="useTemplate"
                :active-text="t('push.sub.onlySelected')"
                :inactive-text="t('push.sub.keepAll')"
                @change="(v: string | number | boolean) => toggleTemplate(!!v)"
              />
              <template v-if="useTemplate">
                <div v-for="(m, i) in mappingRows" :key="i" class="ps__row">
                  <el-select v-model="m.mode" style="flex: none; width: 92px">
                    <el-option :label="t('push.sub.modeField')" value="field" />
                    <el-option :label="t('push.sub.modeConst')" value="const" />
                  </el-select>
                  <el-select
                    v-if="m.mode === 'field'"
                    v-model="m.source"
                    filterable
                    allow-create
                    :placeholder="t('push.sub.sourcePh')"
                    style="flex: none; width: 200px"
                  >
                    <el-option v-for="p in fieldOptions" :key="p" :label="p" :value="p" />
                  </el-select>
                  <el-input
                    v-else
                    v-model="m.value"
                    :placeholder="t('push.sub.constPh')"
                    style="flex: none; width: 200px"
                  />
                  <el-icon><Right /></el-icon>
                  <el-input
                    v-model="m.target"
                    :placeholder="m.mode === 'field' ? t('push.sub.targetPhField') : t('push.sub.targetPh')"
                  />
                  <el-input-number
                    v-if="m.mode === 'field'"
                    v-model="m.scale"
                    :min="0"
                    :max="8"
                    :placeholder="t('push.sub.decimals')"
                    controls-position="right"
                    style="flex: none; width: 108px"
                  />
                  <el-button link type="danger" @click="mappingRows.splice(i, 1)">
                    <el-icon><Delete /></el-icon>
                  </el-button>
                </div>
                <div>
                  <el-button text type="primary" size="small" @click="addMapping('field')">
                    <el-icon><Plus /></el-icon>
                    {{ t('push.sub.addField') }}
                  </el-button>
                  <el-button text type="primary" size="small" @click="addMapping('const')">
                    <el-icon><Plus /></el-icon>
                    {{ t('push.sub.addConst') }}
                  </el-button>
                </div>
                <div class="muted ps-hint">{{ t('push.sub.mappingHint') }}</div>
              </template>
            </div>
          </el-form-item>
          <el-form-item :label="t('common.label.enabled')">
            <el-switch v-model="dialog.form.enabled" />
          </el-form-item>
          <el-form-item :label="t('common.label.remark')">
            <el-input v-model="dialog.form.remark" maxlength="255" />
          </el-form-item>
        </el-form>
        <div class="ps__preview">
          <div class="ps__preview-bar">
            <b>{{ t('push.sub.preview') }}</b>
            <el-select v-model="previewType" size="small" style="width: 150px">
              <el-option
                v-for="code in dialog.form.eventTypes"
                :key="code"
                :label="eventLabel(code)"
                :value="code"
              />
            </el-select>
            <el-button
              size="small"
              type="primary"
              plain
              :loading="previewing"
              :disabled="!previewType"
              @click="runPreview"
            >
              {{ t('push.sub.previewRun') }}
            </el-button>
          </div>
          <el-alert v-if="previewError" :title="previewError" type="error" :closable="false" />
          <template v-else-if="preview">
            <el-alert
              :type="preview.matched ? 'success' : 'warning'"
              :closable="false"
              :title="preview.matched ? t('push.sub.matched') : t('push.sub.notMatched')"
            />
            <div class="ps__label">{{ t('push.sub.rendered') }}</div>
            <JsonBlock :value="preview.rendered" max-height="260px" />
            <div class="ps__label">{{ t('push.sub.standard') }}</div>
            <JsonBlock :value="preview.standard" max-height="220px" />
          </template>
          <el-empty v-else :description="t('push.sub.previewEmpty')" :image-size="60" />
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
.ps-tag {
  margin: 2px 4px 2px 0;
}

.ps-sub {
  font-size: 12px;
}

.ps-hint {
  width: 100%;
  font-size: 12px;
  line-height: 1.5;
}

.ps {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 400px;
  gap: 16px;

  &__events {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
  }

  &__rows {
    display: flex;
    flex-direction: column;
    gap: 6px;
    align-items: flex-start;
    width: 100%;
  }

  &__row {
    display: flex;
    gap: 6px;
    align-items: center;
    align-self: stretch;
  }

  &__format {
    display: grid;
    grid-template-columns: 84px 1fr 96px 1fr;
    gap: 8px 10px;
    align-items: center;
    width: 100%;

    > label {
      font-size: 13px;
      color: var(--el-text-color-regular);
      text-align: right;
    }

    .el-input-number {
      width: 100%;
    }

    .ps-hint {
      grid-column: 1 / -1;
    }
  }

  &__preview {
    padding: 12px;
    background: var(--el-fill-color-lighter);
    border-radius: 6px;
  }

  &__preview-bar {
    display: flex;
    gap: 8px;
    align-items: center;
    margin-bottom: 10px;
  }

  &__label {
    margin: 10px 0 4px;
    font-size: 12.5px;
    color: var(--el-text-color-secondary);
  }
}
</style>
