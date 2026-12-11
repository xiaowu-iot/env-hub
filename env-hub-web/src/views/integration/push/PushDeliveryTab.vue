<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { ElMessage, ElMessageBox } from 'element-plus'
import { pushApi } from '@/api/push'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useTable } from '@/composables/useTable'
import type { Id } from '@/types/common'
import type {
  PushDataTypeInfo,
  PushMinuteStat,
  PushOutboxQuery,
  PushOutboxRow,
  PushOutboxStatus,
  PushTargetView,
} from '@/types/push'
import { rangeShortcuts } from '@/utils/dates'
import { formatNumber, formatTime } from '@/utils/format'
import { PUSH_OUTBOX_STATUSES, pushStatusOf } from '@/utils/push'
import EChart from '@/components/chart/EChart.vue'
import type { ChartOption } from '@/components/chart/echarts'
import JsonBlock from '@/components/common/JsonBlock.vue'
import TablePager from '@/components/common/TablePager.vue'

/**
 * 投递日志：按分钟的成功 / 失败 / 死信和平均耗时，投递记录（按目标、状态、数据类型、时间段筛选），
 * 单条重投、按时间段把失败和死信重新排队。页签在前台时 30 秒刷新。
 */
const props = defineProps<{ targets: PushTargetView[]; active: boolean }>()
const targetId = defineModel<Id | ''>('targetId', { default: '' })
const { t } = useI18n()
const { can } = usePermission()

const hours = ref(1)
const stats = shallowRef<PushMinuteStat[]>([])
const statsLoading = ref(false)
const dataTypes = shallowRef<PushDataTypeInfo[]>([])
const range = ref<[Date, Date] | null>(null)
const status = ref<PushOutboxStatus | ''>('')
const payload = shallowRef<PushOutboxRow | null>(null)

const outbox = useTable(
  (q) =>
    pushApi.outbox({
      ...q,
      targetId: targetId.value,
      status: status.value,
      from: range.value?.[0].toISOString(),
      to: range.value?.[1].toISOString(),
    }),
  { eventType: '' } as PushOutboxQuery,
  { immediate: false },
)

async function loadStats() {
  const id = targetId.value
  if (!id) {
    stats.value = []
    return
  }
  statsLoading.value = true
  try {
    const from = dayjs().subtract(hours.value, 'hour').toISOString()
    const s = await pushApi.stats(id, from, new Date().toISOString())
    if (id === targetId.value) stats.value = s ?? []
  } catch {
    stats.value = []
  } finally {
    statsLoading.value = false
  }
}

function reload() {
  void loadStats()
  void outbox.search()
}

function switchStatus(s: PushOutboxStatus | '') {
  status.value = s
  void outbox.search()
}

const option = computed<ChartOption>(() => ({
  animation: false,
  tooltip: { trigger: 'axis' },
  legend: {
    data: [
      t('push.delivery.success'),
      t('push.delivery.failure'),
      t('push.delivery.dead'),
      t('push.delivery.avgLatency'),
    ],
    top: 0,
  },
  grid: { left: 48, right: 56, top: 34, bottom: 28 },
  xAxis: { type: 'time' },
  yAxis: [
    { type: 'value', name: t('push.delivery.unitCount'), minInterval: 1 },
    { type: 'value', name: 'ms', splitLine: { show: false } },
  ],
  series: [
    {
      name: t('push.delivery.success'),
      type: 'bar',
      stack: 'n',
      data: stats.value.map((s) => [s.minute, s.success]),
      itemStyle: { color: '#16a34a' },
    },
    {
      name: t('push.delivery.failure'),
      type: 'bar',
      stack: 'n',
      data: stats.value.map((s) => [s.minute, s.failure]),
      itemStyle: { color: '#f59e0b' },
    },
    {
      name: t('push.delivery.dead'),
      type: 'bar',
      stack: 'n',
      data: stats.value.map((s) => [s.minute, s.dead]),
      itemStyle: { color: '#dc2626' },
    },
    {
      name: t('push.delivery.avgLatency'),
      type: 'line',
      yAxisIndex: 1,
      showSymbol: false,
      data: stats.value.map((s) => [s.minute, Math.round(s.avgLatencyMs)]),
    },
  ],
}))

const totals = computed(() =>
  stats.value.reduce(
    (acc, s) => ({
      success: acc.success + s.success,
      failure: acc.failure + s.failure,
      dead: acc.dead + s.dead,
      backlog: Math.max(acc.backlog, s.maxBacklog ?? 0),
    }),
    { success: 0, failure: 0, dead: 0, backlog: 0 },
  ),
)

async function retry(row: PushOutboxRow) {
  try {
    await pushApi.retry(row.id)
    ElMessage.success(t('push.delivery.requeued'))
    void outbox.load()
  } catch {
    // 已提示
  }
}

async function retryRange() {
  if (!range.value) {
    ElMessage.warning(t('push.delivery.pickRange'))
    return
  }
  try {
    await ElMessageBox.confirm(t('push.delivery.confirmRange'), t('common.message.pleaseConfirm'), {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    const r = await pushApi.retryRange(
      targetId.value || undefined,
      range.value[0].toISOString(),
      range.value[1].toISOString(),
    )
    ElMessage.success(t('push.delivery.requeuedCount', { n: r?.count ?? 0 }))
    void outbox.load()
  } catch {
    // 已提示
  }
}

const eventLabel = (code: string) => dataTypes.value.find((e) => e.code === code)?.label ?? code
const targetName = (id: Id) => props.targets.find((x) => x.id === id)?.name ?? id
const canRetry = (row: PushOutboxRow) => row.status === 'FAILED' || row.status === 'DEAD'

watch(targetId, reload)
watch(
  () => props.targets.length,
  (n) => {
    if (n && !targetId.value && props.targets[0]) targetId.value = props.targets[0].id
  },
  { immediate: true },
)

useInterval(() => {
  if (!props.active) return
  void loadStats()
  void outbox.load()
}, 30_000)

onMounted(async () => {
  reload()
  dataTypes.value = await pushApi.dataTypes().catch(() => [])
})
</script>

<template>
  <div>
    <div class="eh-query pd-query">
      <el-select v-model="targetId" :placeholder="t('push.delivery.target')" clearable style="width: 220px">
        <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id" />
      </el-select>
      <el-radio-group v-model="hours" @change="loadStats">
        <el-radio-button :value="1">{{ t('push.delivery.hour1') }}</el-radio-button>
        <el-radio-button :value="6">{{ t('push.delivery.hour6') }}</el-radio-button>
        <el-radio-button :value="24">{{ t('push.delivery.hour24') }}</el-radio-button>
        <el-radio-button :value="168">{{ t('push.delivery.day7') }}</el-radio-button>
      </el-radio-group>
      <el-button @click="reload">
        <el-icon><Refresh /></el-icon>
        {{ t('common.action.refresh') }}
      </el-button>
      <span v-if="targetId" class="muted">
        {{
          t('push.delivery.totals', {
            success: formatNumber(totals.success, 0),
            failure: formatNumber(totals.failure, 0),
            dead: formatNumber(totals.dead, 0),
            backlog: formatNumber(totals.backlog, 0),
          })
        }}
      </span>
    </div>
    <div class="pd-chart">
      <EChart v-if="targetId" :option="option" :loading="statsLoading" />
      <el-empty v-else :description="t('push.delivery.pickTarget')" :image-size="60" />
    </div>

    <div class="eh-toolbar pd-bar">
      <div class="eh-toolbar__left">
        <b>{{ t('push.delivery.records') }}</b>
        <el-radio-group
          :model-value="status"
          size="small"
          @change="(v) => switchStatus(v as PushOutboxStatus | '')"
        >
          <el-radio-button value="">{{ t('common.label.all') }}</el-radio-button>
          <el-radio-button v-for="s in PUSH_OUTBOX_STATUSES" :key="s" :value="s">
            {{ pushStatusOf(s).label }}
          </el-radio-button>
        </el-radio-group>
        <el-select
          v-model="outbox.query.eventType"
          :placeholder="t('push.sub.dataTypes')"
          clearable
          size="small"
          style="width: 150px"
          @change="outbox.search()"
        >
          <el-option v-for="e in dataTypes" :key="e.code" :label="e.label" :value="e.code" />
        </el-select>
        <el-date-picker
          v-model="range"
          type="datetimerange"
          size="small"
          :shortcuts="rangeShortcuts"
          :start-placeholder="t('alarm.list.rangeStart')"
          :end-placeholder="t('alarm.list.rangeEnd')"
          format="YYYY-MM-DD HH:mm"
          style="width: 330px"
          @change="outbox.search()"
        />
      </div>
      <el-button v-if="can('push:manage')" size="small" @click="retryRange">
        {{ t('push.delivery.retryRange') }}
      </el-button>
    </div>
    <el-table v-loading="outbox.loading && !outbox.rows.length" :data="outbox.rows" row-key="id" size="small">
      <el-table-column :label="t('push.sub.target')" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ targetName(row.targetId) }}</template>
      </el-table-column>
      <el-table-column :label="t('push.delivery.event')" width="120" show-overflow-tooltip>
        <template #default="{ row }">{{ eventLabel(row.eventType) }}</template>
      </el-table-column>
      <el-table-column :label="t('push.delivery.device')" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">
          <div>{{ row.siteName ?? '—' }}</div>
          <div class="muted mono pd-sub">{{ row.mn ?? '' }}</div>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.delivery.occurredAt')" width="150">
        <template #default="{ row }">
          <span class="mono">{{ formatTime(row.occurredAt, 'MM-DD HH:mm:ss') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.status')" width="90">
        <template #default="{ row }">
          <el-tag :type="pushStatusOf(row.status).type" size="small">
            {{ pushStatusOf(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="attempts" :label="t('push.delivery.attempts')" width="80" align="right" />
      <el-table-column :label="t('push.delivery.lastError')" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.lastError" class="text-danger">{{ row.lastError }}</span>
          <span v-else-if="row.nextAt && row.status !== 'SENT'" class="muted">
            {{ t('push.delivery.nextAt', { time: formatTime(row.nextAt, 'HH:mm:ss') }) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('push.delivery.updatedAt')" width="130">
        <template #default="{ row }">
          <span class="mono muted">{{ formatTime(row.updatedAt ?? row.createdAt, 'MM-DD HH:mm:ss') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.actions')" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="payload = row as PushOutboxRow">
            {{ t('push.delivery.payload') }}
          </el-button>
          <el-button
            v-if="can('push:manage') && canRetry(row as PushOutboxRow)"
            link
            type="primary"
            @click="retry(row as PushOutboxRow)"
          >
            {{ t('push.delivery.retry') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('push.delivery.empty') }}</span>
      </template>
    </el-table>
    <TablePager :table="outbox" />

    <el-dialog
      :model-value="!!payload"
      :title="t('push.delivery.payloadTitle')"
      width="640px"
      @close="payload = null"
    >
      <JsonBlock v-if="payload" :value="payload.payload" max-height="60vh" />
    </el-dialog>
  </div>
</template>

<style scoped>
.pd-query {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 10px;
}

.pd-chart {
  height: 260px;
  margin-bottom: 14px;
}

.pd-bar {
  flex-wrap: wrap;
  gap: 8px;
}

.pd-sub {
  font-size: 11.5px;
}
</style>
