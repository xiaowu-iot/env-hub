<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { alarmRuleApi, notifyApi } from '@/api/alarm'
import { useList, useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import { useOrgStore } from '@/stores/org'
import type { Id } from '@/types/common'
import type {
  ChannelConfig,
  NotifyChannelForm,
  NotifyChannelType,
  NotifyChannelView,
  NotifyPolicyForm,
  NotifyPolicyView,
  NotifyRecordQuery,
} from '@/types/alarm'
import { ALARM_LEVELS, alarmTypeName, levelOf } from '@/utils/alarm'
import { deepClone } from '@/utils/clone'
import { rangeShortcuts } from '@/utils/dates'
import { formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'

/**
 * 通知：渠道（钉钉、企业微信、飞书、邮件、Webhook，含测试发送）、策略（报警类型、级别、组织 → 渠道，
 * 免打扰、限频、模板）、发送记录。通知是发给人看的，和发给系统用的「数据推送」分开。
 */
const CHANNEL_TYPE_KEYS: NotifyChannelType[] = ['DINGTALK', 'WECOM', 'FEISHU', 'EMAIL', 'WEBHOOK']
const EMPTY_CONFIG: { [K in NotifyChannelType]: Extract<ChannelConfig, { type: K }> } = {
  DINGTALK: { type: 'DINGTALK', webhook: '', secret: '', atMobiles: [], atAll: false },
  WECOM: { type: 'WECOM', webhook: '', mentionedMobiles: [] },
  FEISHU: { type: 'FEISHU', webhook: '', secret: '' },
  EMAIL: { type: 'EMAIL', recipients: [] },
  WEBHOOK: { type: 'WEBHOOK', url: '', secret: '', headers: {} },
}
const BUILTIN_TYPES = [
  'OVER_LIMIT',
  'OFFLINE',
  'FLAG_ABNORMAL',
  'CONSTANT',
  'JUMP',
  'KEY_EXPIRING',
  'FORWARD_DOWN',
  'MISSING',
]
const PLACEHOLDERS =
  '{siteName} {mn} {factor} {type} {typeName} {level} {levelName} {value} {limit} {time} {endTime} {detail} {event} {status}'

const { t } = useI18n()
const { can } = usePermission()
const org = useOrgStore()
const channelTypeName = (k: NotifyChannelType | null | undefined) =>
  k ? t(`alarm.notify.channelType.${k}`) : '—'
const tab = ref('channels')
const alarmTypes = shallowRef<{ code: string; name: string }[]>(
  BUILTIN_TYPES.map((code) => ({ code, name: alarmTypeName(code) })),
)
const channels = useList(() => notifyApi.channels())
const policies = useList(() => notifyApi.policies())
const recordRange = ref<[Date, Date] | null>(null)
const records = useTable(
  (q) =>
    notifyApi.records({
      ...q,
      from: recordRange.value?.[0].toISOString(),
      to: recordRange.value?.[1].toISOString(),
    }),
  { status: '', channelId: '' } as NotifyRecordQuery,
  { immediate: false },
)
let recordsLoaded = false
function onTab(name: string | number) {
  if (name === 'records' && !recordsLoaded) {
    recordsLoaded = true
    void records.load()
  }
}

// ---------------- 渠道 ----------------
const channelDialog = useFormDialog<NotifyChannelForm>({
  name: '',
  config: { ...EMPTY_CONFIG.DINGTALK },
  enabled: true,
  remark: '',
})
const channelRules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('alarm.notify.nameRequired') }],
}))
/** 手机号、收件人在表单里用逗号分隔的文本编辑 */
const listText = (list: string[] | undefined) => (list ?? []).join(',')
const parseList = (text: string) => text.split(/[,，;；\s]+/).filter(Boolean) // i18n-ignore
const headersText = ref('')

function changeChannelType(type: NotifyChannelType) {
  channelDialog.form.config = deepClone(EMPTY_CONFIG[type])
}

function createChannel() {
  channelDialog.open()
  headersText.value = ''
}

function editChannel(row: NotifyChannelView) {
  channelDialog.open(row.id, {
    name: row.name,
    config: { ...EMPTY_CONFIG[row.config.type], ...row.config } as ChannelConfig,
    enabled: row.enabled,
    remark: row.remark ?? '',
  })
  headersText.value =
    row.config.type === 'WEBHOOK'
      ? Object.entries(row.config.headers ?? {})
          .map(([k, v]) => `${k}: ${v}`)
          .join('\n')
      : ''
}

async function saveChannel() {
  const c = channelDialog.form.config
  if (c.type === 'WEBHOOK') {
    c.headers = Object.fromEntries(
      headersText.value
        .split('\n')
        .map((l) => l.split(':'))
        .filter((p) => p.length >= 2 && p[0]!.trim())
        .map(([k, ...v]) => [k!.trim(), v.join(':').trim()]),
    )
  }
  if (
    await channelDialog.submit((f, id) => (id ? notifyApi.updateChannel(id, f) : notifyApi.createChannel(f)))
  )
    void channels.load()
}

const testing = ref<Id | null>(null)
async function testChannel(row: NotifyChannelView) {
  testing.value = row.id
  try {
    const r = await notifyApi.testChannel(row.id)
    if (r.success) ElMessage.success(t('alarm.notify.sendOk', { n: r.attempts }))
    else ElMessage.error(t('alarm.notify.sendFail', { error: r.error ?? '' }))
  } catch {
    // 已提示
  } finally {
    testing.value = null
  }
}

async function removeChannel(row: NotifyChannelView) {
  if (
    await confirmAction(
      t('alarm.notify.confirmDeleteChannel', { name: row.name }),
      () => notifyApi.removeChannel(row.id),
      { danger: true },
    )
  )
    void channels.load()
}

function channelTarget(c: ChannelConfig): string {
  switch (c.type) {
    case 'EMAIL':
      return listText(c.recipients)
    case 'WEBHOOK':
      return c.url
    default:
      return c.webhook
  }
}

// ---------------- 策略 ----------------
const policyDialog = useFormDialog<NotifyPolicyForm>({
  name: '',
  alarmTypes: [],
  minLevel: 1,
  orgIds: [],
  channelIds: [],
  quietStart: null,
  quietEnd: null,
  quietBypassLevel: 3,
  throttleMinutes: 10,
  titleTemplate: '',
  contentTemplate: '',
  notifyRecovered: true,
  notifyClosed: false,
  enabled: true,
  remark: '',
})
const policyRules = computed<FormRules>(() => ({
  name: [{ required: true, message: t('alarm.notify.nameRequired') }],
  channelIds: [{ type: 'array', required: true, min: 1, message: t('alarm.notify.channelMin') }],
}))
const channelName = (id: Id) => channels.rows.find((c) => c.id === id)?.name ?? id
const typeName = (code: string) => alarmTypes.value.find((a) => a.code === code)?.name ?? alarmTypeName(code)
const quiet = computed({
  get: () =>
    policyDialog.form.quietStart && policyDialog.form.quietEnd
      ? [policyDialog.form.quietStart, policyDialog.form.quietEnd]
      : null,
  set: (v: string[] | null) => {
    policyDialog.form.quietStart = v?.[0] ?? null
    policyDialog.form.quietEnd = v?.[1] ?? null
  },
})

function editPolicy(row: NotifyPolicyView) {
  policyDialog.open(row.id, {
    ...row,
    orgIds: row.orgIds ?? [],
    alarmTypes: row.alarmTypes ?? [],
    titleTemplate: row.titleTemplate ?? '',
    contentTemplate: row.contentTemplate ?? '',
    remark: row.remark ?? '',
  })
}

async function savePolicy() {
  if (await policyDialog.submit((f, id) => (id ? notifyApi.updatePolicy(id, f) : notifyApi.createPolicy(f))))
    void policies.load()
}

async function removePolicy(row: NotifyPolicyView) {
  if (
    await confirmAction(
      t('alarm.notify.confirmDeletePolicy', { name: row.name }),
      () => notifyApi.removePolicy(row.id),
      { danger: true },
    )
  )
    void policies.load()
}

/** 级别显示：后端最高可能给到 4（兼容旧数据），超过 3 的按 3 显示 */
const minLevelText = (level: number) => t('alarm.notify.levelAndAbove', { level: levelOf(level).label })

onMounted(async () => {
  void org.load()
  const defs = await alarmRuleApi.types(true).catch(() => [])
  if (defs.length) {
    const known = new Set(defs.map((d) => d.type))
    alarmTypes.value = [
      ...defs.map((d) => ({ code: d.type, name: d.name })),
      ...BUILTIN_TYPES.filter((x) => !known.has(x)).map((code) => ({ code, name: alarmTypeName(code) })),
    ]
  }
})
</script>

<template>
  <div class="eh-page">
    <el-tabs v-model="tab" class="eh-card" @tab-change="onTab">
      <el-tab-pane :label="t('alarm.notify.tabChannels')" name="channels">
        <div class="eh-toolbar">
          <div class="eh-toolbar__left">
            <el-button v-if="can('notify:manage')" type="primary" @click="createChannel">
              <el-icon><Plus /></el-icon>
              {{ t('alarm.notify.addChannel') }}
            </el-button>
          </div>
          <span class="muted">{{ t('alarm.notify.channelIntro') }}</span>
        </div>
        <el-table v-loading="channels.loading" :data="channels.rows" row-key="id">
          <el-table-column prop="name" :label="t('common.label.name')" min-width="140" />
          <el-table-column :label="t('common.label.type')" width="130">
            <template #default="{ row }">{{ channelTypeName(row.channelType) }}</template>
          </el-table-column>
          <el-table-column :label="t('alarm.notify.colTarget')" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="mono">{{ channelTarget(row.config) }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('common.label.org')" width="140">
            <template #default="{ row }">{{ org.nameOf(row.ownerOrgId) }}</template>
          </el-table-column>
          <el-table-column :label="t('common.label.enabled')" width="80">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                {{ row.enabled ? t('common.state.yes') : t('common.state.no') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            v-if="can('notify:manage')"
            :label="t('common.label.actions')"
            width="180"
            fixed="right"
          >
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :loading="testing === row.id"
                @click="testChannel(row as NotifyChannelView)"
              >
                {{ t('alarm.notify.testSend') }}
              </el-button>
              <el-button link type="primary" @click="editChannel(row as NotifyChannelView)">
                {{ t('common.action.edit') }}
              </el-button>
              <el-button link type="danger" @click="removeChannel(row as NotifyChannelView)">
                {{ t('common.action.delete') }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane :label="t('alarm.notify.tabPolicies')" name="policies">
        <div class="eh-toolbar">
          <div class="eh-toolbar__left">
            <el-button
              v-if="can('notify:manage')"
              type="primary"
              :disabled="!channels.rows.length"
              @click="policyDialog.open()"
            >
              <el-icon><Plus /></el-icon>
              {{ t('alarm.notify.addPolicy') }}
            </el-button>
            <span v-if="!channels.rows.length" class="muted">{{ t('alarm.notify.needChannel') }}</span>
          </div>
        </div>
        <el-table v-loading="policies.loading" :data="policies.rows" row-key="id">
          <el-table-column prop="name" :label="t('common.label.name')" min-width="140" />
          <el-table-column :label="t('alarm.notify.colAlarmTypes')" min-width="200">
            <template #default="{ row }">
              {{
                row.alarmTypes?.length
                  ? row.alarmTypes.map(typeName).join(t('alarm.notify.sep'))
                  : t('alarm.notify.all')
              }}
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.notify.colMinLevel')" width="110">
            <template #default="{ row }">{{ minLevelText(row.minLevel) }}</template>
          </el-table-column>
          <el-table-column :label="t('common.label.org')" min-width="120">
            <template #default="{ row }">
              {{
                row.orgIds?.length
                  ? row.orgIds.map(org.nameOf).join(t('alarm.notify.sep'))
                  : t('alarm.notify.ownOrg')
              }}
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.notify.colChannels')" min-width="140">
            <template #default="{ row }">
              {{ (row.channelIds ?? []).map(channelName).join(t('alarm.notify.sep')) }}
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.notify.colQuiet')" width="110">
            <template #default="{ row }">
              {{ row.quietStart ? `${row.quietStart}~${row.quietEnd}` : '—' }}
            </template>
          </el-table-column>
          <el-table-column :label="t('common.label.enabled')" width="80">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                {{ row.enabled ? t('common.state.yes') : t('common.state.no') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            v-if="can('notify:manage')"
            :label="t('common.label.actions')"
            width="120"
            fixed="right"
          >
            <template #default="{ row }">
              <el-button link type="primary" @click="editPolicy(row as NotifyPolicyView)">
                {{ t('common.action.edit') }}
              </el-button>
              <el-button link type="danger" @click="removePolicy(row as NotifyPolicyView)">
                {{ t('common.action.delete') }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane v-if="can('notify:view')" :label="t('alarm.notify.tabRecords')" name="records">
        <el-form class="eh-query" @submit.prevent="records.search()">
          <el-form-item>
            <el-select
              v-model="records.query.channelId"
              :placeholder="t('alarm.notify.colChannels')"
              clearable
              style="width: 180px"
            >
              <el-option v-for="c in channels.rows" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-select v-model="records.query.status" :placeholder="t('alarm.notify.resultPh')" clearable>
              <el-option :label="t('alarm.notify.success')" value="SUCCESS" />
              <el-option :label="t('alarm.notify.failed')" value="FAILED" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-date-picker
              v-model="recordRange"
              type="datetimerange"
              :shortcuts="rangeShortcuts"
              :start-placeholder="t('alarm.list.rangeStart')"
              :end-placeholder="t('alarm.list.rangeEnd')"
              format="YYYY-MM-DD HH:mm"
              style="width: 340px"
            />
          </el-form-item>
          <el-button type="primary" native-type="submit">
            <el-icon><Search /></el-icon>
            {{ t('common.action.search') }}
          </el-button>
        </el-form>
        <el-table v-loading="records.loading" :data="records.rows" row-key="id">
          <el-table-column :label="t('common.label.time')" width="160">
            <template #default="{ row }">
              <span class="mono">{{ formatTime(row.sentAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.notify.colChannels')" width="150" show-overflow-tooltip>
            <template #default="{ row }">
              {{ row.channelName ?? '—' }}
              <span class="muted">{{ channelTypeName(row.channelType) }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.col.site')" width="170" show-overflow-tooltip>
            <template #default="{ row }">
              <div>{{ row.siteName ?? '—' }}</div>
              <div class="muted mono nt-mn">{{ row.mn ?? '' }}</div>
            </template>
          </el-table-column>
          <el-table-column :label="t('alarm.col.type')" width="120">
            <template #default="{ row }">{{ row.alarmType ? typeName(row.alarmType) : '—' }}</template>
          </el-table-column>
          <el-table-column
            prop="title"
            :label="t('alarm.notify.colTitle')"
            min-width="160"
            show-overflow-tooltip
          />
          <el-table-column
            prop="content"
            :label="t('alarm.notify.colContent')"
            min-width="220"
            show-overflow-tooltip
          />
          <el-table-column :label="t('alarm.notify.colResult')" width="90">
            <template #default="{ row }">
              <el-tag :type="row.status === 'SUCCESS' ? 'success' : 'danger'" size="small">
                {{ row.status === 'SUCCESS' ? t('alarm.notify.success') : t('alarm.notify.failed') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="attempts" :label="t('alarm.notify.colAttempts')" width="80" align="right" />
          <el-table-column
            prop="error"
            :label="t('alarm.notify.colReason')"
            min-width="150"
            show-overflow-tooltip
          />
        </el-table>
        <TablePager :table="records" />
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="channelDialog.visible"
      :title="channelDialog.editing ? t('alarm.notify.editChannel') : t('alarm.notify.addChannel')"
      width="580px"
    >
      <el-form
        :ref="channelDialog.bindForm"
        :model="channelDialog.form"
        :rules="channelRules"
        label-width="110px"
      >
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="channelDialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('common.label.type')">
          <el-select
            :model-value="channelDialog.form.config.type"
            :disabled="channelDialog.editing"
            @change="changeChannelType"
          >
            <el-option v-for="k in CHANNEL_TYPE_KEYS" :key="k" :label="channelTypeName(k)" :value="k" />
          </el-select>
        </el-form-item>
        <template v-if="channelDialog.form.config.type === 'DINGTALK'">
          <el-form-item label="Webhook">
            <el-input
              v-model="channelDialog.form.config.webhook"
              :placeholder="t('alarm.notify.webhookPh')"
            />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.signSecret')">
            <el-input
              v-model="channelDialog.form.config.secret"
              :placeholder="t('alarm.notify.signSecretPh')"
            />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.atMobiles')">
            <el-input
              :model-value="listText(channelDialog.form.config.atMobiles)"
              :placeholder="t('alarm.notify.commaPh')"
              @update:model-value="
                (v: string) =>
                  channelDialog.form.config.type === 'DINGTALK' &&
                  (channelDialog.form.config.atMobiles = parseList(v))
              "
            />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.atAll')">
            <el-switch v-model="channelDialog.form.config.atAll" />
          </el-form-item>
        </template>
        <template v-else-if="channelDialog.form.config.type === 'WECOM'">
          <el-form-item label="Webhook">
            <el-input v-model="channelDialog.form.config.webhook" />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.atMobiles')">
            <el-input
              :model-value="listText(channelDialog.form.config.mentionedMobiles)"
              :placeholder="t('alarm.notify.wecomAtPh')"
              @update:model-value="
                (v: string) =>
                  channelDialog.form.config.type === 'WECOM' &&
                  (channelDialog.form.config.mentionedMobiles = parseList(v))
              "
            />
          </el-form-item>
        </template>
        <template v-else-if="channelDialog.form.config.type === 'FEISHU'">
          <el-form-item label="Webhook">
            <el-input v-model="channelDialog.form.config.webhook" />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.signKey')">
            <el-input v-model="channelDialog.form.config.secret" />
          </el-form-item>
        </template>
        <template v-else-if="channelDialog.form.config.type === 'EMAIL'">
          <el-form-item :label="t('alarm.notify.recipients')">
            <el-input
              :model-value="listText(channelDialog.form.config.recipients)"
              type="textarea"
              :placeholder="t('alarm.notify.recipientsPh')"
              @update:model-value="
                (v: string) =>
                  channelDialog.form.config.type === 'EMAIL' &&
                  (channelDialog.form.config.recipients = parseList(v))
              "
            />
          </el-form-item>
        </template>
        <template v-else-if="channelDialog.form.config.type === 'WEBHOOK'">
          <el-form-item :label="t('alarm.notify.url')">
            <el-input v-model="channelDialog.form.config.url" />
          </el-form-item>
          <el-form-item :label="t('alarm.notify.signKey')">
            <el-input v-model="channelDialog.form.config.secret" />
            <div class="muted hint">{{ t('alarm.notify.webhookSignHint') }}</div>
          </el-form-item>
          <el-form-item :label="t('alarm.notify.headers')">
            <el-input
              v-model="headersText"
              type="textarea"
              :rows="3"
              :placeholder="t('alarm.notify.headersPh')"
            />
          </el-form-item>
        </template>
        <div v-if="channelDialog.editing" class="muted hint mask-hint">{{ t('alarm.notify.maskHint') }}</div>
        <el-form-item :label="t('common.label.enabled')">
          <el-switch v-model="channelDialog.form.enabled" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')">
          <el-input v-model="channelDialog.form.remark" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="channelDialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="channelDialog.saving" @click="saveChannel">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="policyDialog.visible"
      :title="policyDialog.editing ? t('alarm.notify.editPolicy') : t('alarm.notify.addPolicy')"
      width="680px"
      top="6vh"
    >
      <el-form
        :ref="policyDialog.bindForm"
        :model="policyDialog.form"
        :rules="policyRules"
        label-width="130px"
      >
        <el-form-item :label="t('common.label.name')" prop="name">
          <el-input v-model="policyDialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.colAlarmTypes')">
          <el-select
            v-model="policyDialog.form.alarmTypes"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            :placeholder="t('alarm.notify.selectNonAll')"
            style="width: 100%"
          >
            <el-option v-for="a in alarmTypes" :key="a.code" :label="a.name" :value="a.code" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('alarm.notify.colMinLevel')">
          <el-select v-model="policyDialog.form.minLevel">
            <el-option v-for="l in ALARM_LEVELS" :key="l" :label="minLevelText(l)" :value="l" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('common.label.org')">
          <el-tree-select
            v-model="policyDialog.form.orgIds"
            :data="org.tree"
            :props="{ label: 'name', children: 'children' }"
            node-key="id"
            multiple
            check-strictly
            show-checkbox
            default-expand-all
            :placeholder="t('alarm.notify.orgPh')"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.sendChannels')" prop="channelIds">
          <el-select v-model="policyDialog.form.channelIds" multiple style="width: 100%">
            <el-option v-for="c in channels.rows" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('alarm.notify.quietPeriod')">
          <el-time-picker
            v-model="quiet"
            is-range
            format="HH:mm"
            value-format="HH:mm"
            :range-separator="t('alarm.notify.rangeTo')"
            :start-placeholder="t('alarm.list.rangeStart')"
            :end-placeholder="t('alarm.list.rangeEnd')"
          />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.quietBypass')">
          <el-select v-model="policyDialog.form.quietBypassLevel">
            <el-option :label="t('alarm.notify.noneSent')" :value="0" />
            <el-option v-for="l in ALARM_LEVELS" :key="l" :label="minLevelText(l)" :value="l" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('alarm.notify.throttle')">
          <el-input-number v-model="policyDialog.form.throttleMinutes" :min="0" :max="1440" />
          <span class="muted ml-6">{{ t('alarm.notify.throttleHint') }}</span>
        </el-form-item>
        <el-form-item :label="t('alarm.notify.notifyRecovered')">
          <el-switch v-model="policyDialog.form.notifyRecovered" />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.notifyClosed')">
          <el-switch v-model="policyDialog.form.notifyClosed" />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.titleTpl')">
          <el-input
            v-model="policyDialog.form.titleTemplate"
            maxlength="255"
            :placeholder="t('alarm.notify.tplPh')"
          />
        </el-form-item>
        <el-form-item :label="t('alarm.notify.contentTpl')">
          <el-input
            v-model="policyDialog.form.contentTemplate"
            type="textarea"
            :rows="3"
            maxlength="2000"
            :placeholder="t('alarm.notify.tplPh')"
          />
          <div class="muted mono hint">{{ t('alarm.notify.placeholders', { list: PLACEHOLDERS }) }}</div>
        </el-form-item>
        <el-form-item :label="t('common.label.enabled')">
          <el-switch v-model="policyDialog.form.enabled" />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')">
          <el-input v-model="policyDialog.form.remark" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="policyDialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="policyDialog.saving" @click="savePolicy">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.hint {
  width: 100%;
  font-size: 12px;
  line-height: 1.5;
}

.mask-hint {
  margin: -6px 0 12px 110px;
}

.nt-mn {
  font-size: 11.5px;
}
</style>
