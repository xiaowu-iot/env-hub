<script setup lang="ts">
import { computed, onActivated, onMounted, reactive, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { alarmApi, alarmRuleApi } from '@/api/alarm'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useTable } from '@/composables/useTable'
import type { Id } from '@/types/common'
import type { Alarm, AlarmQuery, AlarmStats, AlarmStatus, AlarmType } from '@/types/alarm'
import { ALARM_LEVELS, ALARM_STATUSES, alarmTypeName, alarmValue, levelOf, statusOf } from '@/utils/alarm'
import { rangeShortcuts } from '@/utils/dates'
import { formatRelative, formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import SiteSelect from '@/components/ledger/SiteSelect.vue'
import DauSelect from '@/components/ledger/DauSelect.vue'
import AlarmDetailDrawer from '@/components/alarm/AlarmDetailDrawer.vue'

/**
 * 报警列表：顶部按级别、类型统计（点类型直接筛选），状态页签（未处理 / 已确认 / 已关闭 / 全部），
 * 筛选、批量确认、详情抽屉（时间线、确认 / 关闭备注）。30 秒自动刷新，页面不在前台时停。
 * 地址栏可带 `?status=&siteId=&type=`（首页、站点详情跳过来用）。
 */
const BUILTIN_TYPES: AlarmType[] = [
  'OVER_LIMIT',
  'OFFLINE',
  'FLAG_ABNORMAL',
  'CONSTANT',
  'JUMP',
  'KEY_EXPIRING',
  'FORWARD_DOWN',
  'MISSING',
]

const { t } = useI18n()
const route = useRoute()
const { can } = usePermission()

const status = ref<AlarmStatus | ''>('OPEN')
const range = ref<[Date, Date] | null>(null)
const typeOptions = shallowRef<{ type: string; name: string }[]>(
  BUILTIN_TYPES.map((type) => ({ type, name: alarmTypeName(type) })),
)
const stats = shallowRef<AlarmStats | null>(null)
const selected = shallowRef<Alarm[]>([])

const rangeQuery = () =>
  range.value ? { begin: range.value[0].toISOString(), end: range.value[1].toISOString() } : {}

const table = useTable(
  (q) => alarmApi.page({ ...q, status: status.value, ...rangeQuery() }),
  { type: '', level: '', siteId: '', dauId: '' } as AlarmQuery,
  { immediate: false },
)

async function loadStats() {
  try {
    stats.value = await alarmApi.stats(rangeQuery())
  } catch {
    // 统计失败不影响列表
  }
}

function search() {
  void table.search()
  void loadStats()
}

function reset() {
  range.value = null
  void table.reset()
  void loadStats()
}

function switchStatus(s: AlarmStatus | '') {
  status.value = s
  selected.value = []
  void table.search()
}

function filterType(type: string) {
  table.query.type = table.query.type === type ? '' : type
  void table.search()
}

const levelCount = (level: number) => stats.value?.byLevel.find((l) => l.level === level)?.count ?? 0
const typeTotal = computed(() => (stats.value?.byType ?? []).reduce((n, x) => n + x.count, 0))

// ---------------- 处置 ----------------
const detail = reactive({ visible: false, id: null as Id | null })

function open(row: Alarm) {
  detail.id = row.id
  detail.visible = true
}

async function promptRemark(title: string): Promise<string | null> {
  try {
    const { value } = await ElMessageBox.prompt(t('alarm.list.remarkPrompt'), title, {
      inputType: 'textarea',
      inputPlaceholder: t('alarm.detail.remarkPh'),
      confirmButtonText: t('common.action.confirm'),
      cancelButtonText: t('common.action.cancel'),
      inputValidator: (v: string) => (v ?? '').length <= 255 || t('alarm.list.remarkTooLong'),
    })
    return (value ?? '').trim()
  } catch {
    return null
  }
}

async function ack(row: Alarm) {
  const remark = await promptRemark(t('alarm.list.ackTitle'))
  if (remark == null) return
  try {
    await alarmApi.ack(row.id, remark)
    ElMessage.success(t('alarm.list.ackDone'))
    refresh()
  } catch {
    // 已提示
  }
}

async function close(row: Alarm) {
  const remark = await promptRemark(t('alarm.list.closeTitle'))
  if (remark == null) return
  try {
    await alarmApi.close(row.id, remark)
    ElMessage.success(t('alarm.list.closeDone'))
    refresh()
  } catch {
    // 已提示
  }
}

async function batchAck() {
  const rows = selected.value.filter((r) => r.status === 'OPEN')
  if (!rows.length) return
  const remark = await promptRemark(t('alarm.list.batchAckTitle', { n: rows.length }))
  if (remark == null) return
  try {
    const r = await alarmApi.batchAck(
      rows.map((x) => x.id),
      remark,
    )
    if (r && r.skipped > 0)
      ElMessage.warning(t('alarm.list.batchAckPartial', { n: r.acked, skipped: r.skipped }))
    else ElMessage.success(t('alarm.list.batchAckDone', { n: r?.acked ?? rows.length }))
    selected.value = []
    refresh()
  } catch {
    // 已提示
  }
}

function refresh() {
  void table.load()
  void loadStats()
}

useInterval(refresh, 30_000)

// ---------------- 地址栏参数 ----------------
function applyQuery() {
  const q = route.query
  if (typeof q.status === 'string') {
    status.value = (ALARM_STATUSES as string[]).includes(q.status) ? (q.status as AlarmStatus) : ''
  }
  if (typeof q.siteId === 'string') table.query.siteId = q.siteId
  if (typeof q.type === 'string') table.query.type = q.type
  search()
}

/** 同一个地址不重复套用（切回标签页时保留用户改过的筛选） */
let applied = ''
function syncQuery() {
  if (route.name !== 'alarms' || route.fullPath === applied) return
  applied = route.fullPath
  applyQuery()
}

onMounted(async () => {
  syncQuery()
  const defs = await alarmRuleApi.types(true).catch(() => [])
  if (defs.length) {
    const known = new Set(defs.map((d) => d.type))
    typeOptions.value = [
      ...defs.map((d) => ({ type: d.type, name: d.name })),
      ...BUILTIN_TYPES.filter((x) => !known.has(x)).map((type) => ({ type, name: alarmTypeName(type) })),
    ]
  }
})

onActivated(syncQuery)

const typeName = (type: string, name?: string | null) =>
  name || typeOptions.value.find((o) => o.type === type)?.name || alarmTypeName(type)
const selectable = (row: Alarm) => row.status === 'OPEN'
</script>

<template>
  <div class="eh-page">
    <div class="al-stats">
      <div class="eh-card al-levels">
        <div v-for="l in ALARM_LEVELS" :key="l" class="al-level">
          <el-tag :type="levelOf(l).type" effect="dark" size="small">{{ levelOf(l).label }}</el-tag>
          <b class="mono">{{ levelCount(l) }}</b>
        </div>
        <div class="muted al-hint">
          {{ range ? t('alarm.list.statsRange') : t('alarm.list.statsDefault') }}
        </div>
      </div>
      <div class="eh-card al-types">
        <span class="muted al-types__label">{{ t('alarm.list.byType', { n: typeTotal }) }}</span>
        <el-check-tag
          v-for="x in stats?.byType ?? []"
          :key="x.type"
          :checked="table.query.type === x.type"
          class="al-type"
          @change="filterType(x.type)"
        >
          {{ typeName(x.type, x.typeName) }}
          <b class="mono">{{ x.count }}</b>
        </el-check-tag>
        <span v-if="!(stats?.byType ?? []).length" class="muted">{{ t('common.message.noData') }}</span>
      </div>
    </div>

    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="search">
        <el-form-item>
          <el-select v-model="table.query.type" :placeholder="t('alarm.col.type')" clearable filterable>
            <el-option v-for="o in typeOptions" :key="o.type" :label="o.name" :value="o.type" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-select v-model="table.query.level" :placeholder="t('alarm.col.level')" clearable>
            <el-option v-for="l in ALARM_LEVELS" :key="l" :label="levelOf(l).label" :value="l" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <SiteSelect v-model="table.query.siteId" />
        </el-form-item>
        <el-form-item>
          <DauSelect v-model="table.query.dauId" />
        </el-form-item>
        <el-form-item>
          <el-date-picker
            v-model="range"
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
        <el-button @click="reset">{{ t('common.action.reset') }}</el-button>
      </el-form>
    </div>

    <div class="eh-card eh-table-card">
      <div class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-radio-group :model-value="status" @change="(v) => switchStatus(v as AlarmStatus | '')">
            <el-radio-button v-for="s in ALARM_STATUSES" :key="s" :value="s">
              {{ statusOf(s).label }}
            </el-radio-button>
            <el-radio-button value="">{{ t('common.label.all') }}</el-radio-button>
          </el-radio-group>
          <el-button
            v-if="can('alarm:handle')"
            type="primary"
            :disabled="!selected.some((r) => r.status === 'OPEN')"
            @click="batchAck"
          >
            {{ t('alarm.list.batchAck', { n: selected.filter((r) => r.status === 'OPEN').length }) }}
          </el-button>
        </div>
        <el-button @click="refresh">
          <el-icon><Refresh /></el-icon>
          {{ t('common.action.refresh') }}
        </el-button>
      </div>
      <el-table
        v-loading="table.loading && !table.rows.length"
        :data="table.rows"
        row-key="id"
        @selection-change="(rows: Alarm[]) => (selected = rows)"
        @row-dblclick="open"
      >
        <el-table-column v-if="can('alarm:handle')" type="selection" width="40" :selectable="selectable" />
        <el-table-column :label="t('alarm.col.level')" width="80">
          <template #default="{ row }">
            <el-tag :type="levelOf(row.level).type" effect="dark" size="small">
              {{ levelOf(row.level).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.type')" width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ typeName(row.type, row.typeName) }}</template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.site')" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.siteName ?? row.targetName ?? '—' }}</div>
            <div class="muted mono al-mn">{{ row.mn ?? '' }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.factor')" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">
            <template v-if="row.factorCode">
              <div>{{ row.factorName ?? row.factorCode }}</div>
              <div class="muted mono al-mn">{{ row.factorCode }}</div>
            </template>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.valueLimit')" width="140">
          <template #default="{ row }">
            <span class="mono text-danger">{{ alarmValue(row.value) }}</span>
            <span v-if="row.limitValue != null" class="muted mono">/ {{ alarmValue(row.limitValue) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.firstLast')" width="170">
          <template #default="{ row }">
            <div class="mono">{{ formatTime(row.firstAt, 'MM-DD HH:mm:ss') }}</div>
            <div class="muted al-mn">{{ formatRelative(row.lastAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.count')" width="70" align="right" prop="count" />
        <el-table-column :label="t('common.label.status')" width="130">
          <template #default="{ row }">
            <el-tag :type="statusOf(row.status).type" size="small">{{ statusOf(row.status).label }}</el-tag>
            <el-tooltip
              v-if="row.recoveredAt"
              :content="t('alarm.list.recoveredAt', { time: formatTime(row.recoveredAt) })"
              placement="top"
            >
              <el-tag type="success" size="small" effect="plain" class="al-rec">
                {{ t('alarm.list.recovered') }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column :label="t('alarm.col.handler')" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="muted">{{ row.closeBy ?? row.ackBy ?? '' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="open(row as Alarm)">
              {{ t('common.action.detail') }}
            </el-button>
            <template v-if="can('alarm:handle')">
              <el-button v-if="row.status === 'OPEN'" link type="primary" @click="ack(row as Alarm)">
                {{ t('alarm.list.ack') }}
              </el-button>
              <el-button v-if="row.status !== 'CLOSED'" link type="primary" @click="close(row as Alarm)">
                {{ t('alarm.list.close') }}
              </el-button>
            </template>
          </template>
        </el-table-column>
        <template #empty>
          <span class="muted">{{ t('alarm.list.empty') }}</span>
        </template>
      </el-table>
      <TablePager :table="table" />
    </div>

    <AlarmDetailDrawer v-model="detail.visible" :alarm-id="detail.id" @handled="refresh" />
  </div>
</template>

<style scoped lang="scss">
.al-stats {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--eh-page-padding);
}

.al-levels {
  display: flex;
  gap: 18px;
  align-items: center;
}

.al-level {
  display: flex;
  gap: 8px;
  align-items: center;

  b {
    font-size: 20px;
  }
}

.al-hint {
  font-size: 12px;
}

.al-types {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;

  &__label {
    font-size: 12.5px;
  }
}

.al-type b {
  margin-left: 4px;
}

.al-mn {
  font-size: 11.5px;
}

.al-rec {
  margin-left: 4px;
}

@media (max-width: 1100px) {
  .al-stats {
    grid-template-columns: 1fr;
  }
}
</style>
