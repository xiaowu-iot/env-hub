<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import dayjs from 'dayjs'
import { backfillApi, validityApi } from '@/api/data'
import { useInterval } from '@/composables/useInterval'
import { useTable } from '@/composables/useTable'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type {
  BackfillQuery,
  BackfillStatus,
  BackfillTask,
  StatPeriod,
  ValidityDay,
  ValidityHour,
  ValidityRate,
  ValidityStatus,
  ValiditySummary,
} from '@/types/data'
import type { SiteType } from '@/types/ledger'
import { formatRate, VALIDITY_COLOR, VALIDITY_STATUSES } from '@/utils/data'
import { formatTime } from '@/utils/format'
import { SITE_TYPES } from '@/utils/hj212'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'
import TablePager from '@/components/common/TablePager.vue'
import ValidityCalendar from '@/components/data/ValidityCalendar.vue'
import ValidityDetailDialog from './components/ValidityDetailDialog.vue'
import ValidityRateDialog from './components/ValidityRateDialog.vue'

/**
 * 数据完整性：左边站点列表（本月有效率、缺数小时），右边选中站点的日 × 小时日历（各因子取最差）；
 * 缺数格子可点选 / 框选后一键补采（按数采仪串行下发 2061 / 2051，避开整点）；下面是补采任务。
 * 补采任务 10 秒刷新、日历 1 分钟刷新，页面不在前台时停。
 */
const { t, te } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const filter = reactive<{ month: string; siteType: SiteType | ''; orgId: Id | '' }>({
  month: dayjs().format('YYYY-MM'),
  siteType: '',
  orgId: '',
})
const summary = shallowRef<ValiditySummary[]>([])
const summaryLoading = ref(false)
const siteId = ref<Id | null>(null)
const days = shallowRef<ValidityDay[]>([])
const calLoading = ref(false)
const selected = ref<string[]>([])
const period = ref<StatPeriod>('HOUR')

async function loadSummary() {
  summaryLoading.value = true
  try {
    summary.value = await validityApi.summary({ ...filter })
    if (!summary.value.some((s) => s.siteId === siteId.value)) siteId.value = summary.value[0]?.siteId ?? null
  } catch {
    summary.value = []
  } finally {
    summaryLoading.value = false
  }
}

async function loadCalendar(quiet = false) {
  const id = siteId.value
  if (!id) {
    days.value = []
    return
  }
  if (!quiet) calLoading.value = true
  try {
    const month = await validityApi.month(id, filter.month)
    if (id === siteId.value) days.value = month.days
  } catch {
    if (!quiet) days.value = []
  } finally {
    calLoading.value = false
  }
}

watch(
  () => `${filter.month}|${filter.siteType}|${filter.orgId}`,
  () => void loadSummary(),
  { immediate: true },
)
/** 传输有效率、有效率（后端按标准算的，0~100） */
const siteRate = shallowRef<ValidityRate | null>(null)
const rateVisible = ref(false)
async function loadRate() {
  const id = siteId.value
  siteRate.value = null
  if (!id) return
  try {
    const r = await validityApi.rate(id, filter.month)
    if (id === siteId.value) siteRate.value = r
  } catch {
    // 后端还没有这个接口时不显示
  }
}

watch(
  () => `${siteId.value}|${filter.month}`,
  () => {
    selected.value = []
    void loadCalendar()
    void loadRate()
  },
)

// ---------------- 小时明细 ----------------
const detail = reactive({
  visible: false,
  day: null as ValidityDay | null,
  hour: null as ValidityHour | null,
})
function showDetail(day: ValidityDay, hour: ValidityHour) {
  detail.day = day
  detail.hour = hour
  detail.visible = true
}
onMounted(() => {
  void factorStore.load('2025')
  void factorStore.load('2017')
})

const site = computed(() => summary.value.find((s) => s.siteId === siteId.value) ?? null)

const counts = computed(() => {
  const out: Record<ValidityStatus, number> = {
    VALID: 0,
    CORRECTED: 0,
    INVALID: 0,
    MISSING: 0,
    STOPPED: 0,
    PENDING: 0,
    NONE: 0,
  }
  for (const d of days.value) for (const h of d.hours) out[h.status] = (out[h.status] ?? 0) + 1
  return out
})
/** 日历上的有效率：修正后仍有效的小时算有效，停运不算分母 */
const rate = computed(() => {
  const c = counts.value
  const valid = c.VALID + c.CORRECTED
  const base = valid + c.INVALID + c.MISSING
  return base ? (valid * 100) / base : null
})

// ---------------- 补采 ----------------
const submitting = ref(false)

function selectAllMissing() {
  selected.value = days.value.flatMap((d) =>
    d.hours.filter((h) => h.status === 'MISSING').map((h) => `${d.date}|${h.hour}`),
  )
}

async function backfill() {
  const id = siteId.value
  if (!id || !selected.value.length) return
  // 用后端给的小时时刻，不按浏览器时区换算（浏览器和平台可能不在一个时区）
  const atOf = new Map<string, string>(
    days.value.flatMap((d) => d.hours.map((h) => [`${d.date}|${h.hour}`, h.at])),
  )
  const hours = selected.value
    .map((k) => atOf.get(k))
    .filter((x): x is string => !!x)
    .sort()
  submitting.value = true
  try {
    const ids = await backfillApi.create({ siteId: id, period: period.value, hours })
    ElMessage.success(
      ids.length ? t('monitor.backfill.created', { n: ids.length }) : t('monitor.backfill.nothingCreated'),
    )
    selected.value = []
    void tasks.search()
  } catch {
    // 已提示
  } finally {
    submitting.value = false
  }
}

async function recalc() {
  const id = siteId.value
  if (!id) return
  const begin = dayjs(`${filter.month}-01`).startOf('month')
  const endOfMonth = begin.endOf('month')
  const end = endOfMonth.isAfter(dayjs()) ? dayjs() : endOfMonth
  if (
    await confirmAction(t('monitor.validity.recalcConfirm', { site: site.value?.siteName ?? '' }), () =>
      validityApi.recalc(id, begin.toISOString(), end.toISOString()),
    )
  ) {
    void loadCalendar()
    void loadSummary()
  }
}

// ---------------- 补采任务 ----------------
const STATUSES: BackfillStatus[] = [
  'QUEUED',
  'RUNNING',
  'SUCCESS',
  'NO_DATA',
  'FAILED',
  'TIMEOUT',
  'CANCELLED',
  'EXPIRED',
]
const onlyCurrent = ref(true)
const tasks = useTable(
  (q) => backfillApi.tasks({ ...q, siteId: onlyCurrent.value && siteId.value ? siteId.value : '' }),
  { status: '' } as BackfillQuery,
  { pageSize: 20 },
)
watch(
  () => `${onlyCurrent.value}|${siteId.value}`,
  () => void tasks.search(),
)
useInterval(() => {
  void tasks.load()
  void loadCalendar(true)
}, 15_000)

const STATUS_TYPE: Record<BackfillStatus, 'primary' | 'success' | 'warning' | 'danger' | 'info'> = {
  QUEUED: 'info',
  RUNNING: 'primary',
  SUCCESS: 'success',
  NO_DATA: 'warning',
  FAILED: 'danger',
  TIMEOUT: 'danger',
  CANCELLED: 'info',
  EXPIRED: 'warning',
}
const RETRYABLE: BackfillStatus[] = ['FAILED', 'TIMEOUT', 'NO_DATA', 'CANCELLED', 'EXPIRED']
const cancellable = (task: BackfillTask) => task.status === 'QUEUED' || task.status === 'RUNNING'
const retryable = (task: BackfillTask) => RETRYABLE.includes(task.status)
/** 说明列：后端写的原因代码（排队超时、命令超时）翻译成文字，命令返回的错误信息原样显示 */
const errorText = (error: string | null) =>
  error && te(`monitor.backfill.errorCode.${error}`)
    ? t(`monitor.backfill.errorCode.${error}`)
    : (error ?? '')

async function cancelTask(task: BackfillTask) {
  if (await confirmAction(t('monitor.backfill.cancelConfirm'), () => backfillApi.cancel(task.id)))
    void tasks.load()
}

async function retryTask(task: BackfillTask) {
  if (await confirmAction(t('monitor.backfill.retryConfirm'), () => backfillApi.retry(task.id)))
    void tasks.load()
}

const cnOf = (p: StatPeriod) => (p === 'MINUTE' ? '2051' : p === 'HOUR' ? '2061' : '2031')
const timeRange = (task: BackfillTask) => {
  const pattern = task.period === 'DAY' ? 'YYYY-MM-DD' : 'MM-DD HH:mm'
  return `${formatTime(task.beginTime, pattern)} ~ ${formatTime(task.endTime, pattern)}`
}
const siteTypes: SiteType[] = SITE_TYPES
</script>

<template>
  <div class="eh-page val">
    <div class="eh-card val__query">
      <el-form class="eh-query" @submit.prevent>
        <el-form-item>
          <el-date-picker
            v-model="filter.month"
            type="month"
            value-format="YYYY-MM"
            format="YYYY-MM"
            :clearable="false"
            style="width: 140px"
          />
        </el-form-item>
        <el-form-item>
          <el-select v-model="filter.siteType" :placeholder="t('monitor.filter.allSiteTypes')" clearable>
            <el-option v-for="s in siteTypes" :key="s" :value="s" :label="t(`ledger.siteType.${s}`)" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <OrgTreeSelect
            v-model="filter.orgId"
            :placeholder="t('monitor.filter.allOrgs')"
            style="width: 180px"
          />
        </el-form-item>
        <div class="val__legend">
          <span v-for="s in VALIDITY_STATUSES" :key="s">
            <i :class="['cell', `st-${s}`]" :style="{ background: VALIDITY_COLOR[s] }" />
            {{ t(`monitor.validity.status.${s}`) }}
          </span>
        </div>
      </el-form>
    </div>

    <div class="val__main">
      <div v-loading="summaryLoading" class="eh-card val__sites">
        <h3 class="eh-card__title">
          {{ t('monitor.validity.sites') }}
          <span class="muted val__sub">{{ summary.length }}</span>
        </h3>
        <div class="val__site-head muted">
          <span>{{ t('monitor.site.name') }}</span>
          <span>{{ t('monitor.validity.validRate') }}</span>
          <span>{{ t('monitor.validity.missing') }}</span>
        </div>
        <div class="val__site-list">
          <div
            v-for="s in summary"
            :key="s.siteId"
            :class="['val__site', { on: s.siteId === siteId }]"
            @click="siteId = s.siteId"
          >
            <span class="ellipsis" :title="s.siteName">{{ s.siteName }}</span>
            <span class="mono" :class="{ 'text-danger': (s.validRate ?? 100) < 90 }">
              {{ formatRate(s.validRate) }}%
            </span>
            <span class="mono" :class="{ 'text-danger': s.missingHours > 0 }">{{ s.missingHours }}</span>
          </div>
          <el-empty
            v-if="!summaryLoading && !summary.length"
            :image-size="60"
            :description="t('common.message.noData')"
          />
        </div>
      </div>

      <div v-loading="calLoading" class="eh-card val__cal">
        <h3 class="eh-card__title">
          <span>
            {{ site?.siteName ?? '—' }}
            <span class="muted val__sub">
              {{ t('monitor.validity.calendarTitle', { month: filter.month }) }}
            </span>
            <el-tag
              v-if="siteRate?.transmissionValidRate != null"
              size="small"
              effect="plain"
              class="val__rate"
              @click="rateVisible = true"
            >
              {{ t('monitor.validity.transmissionRate') }}
              <b class="mono">{{ formatRate(siteRate.transmissionValidRate) }}%</b>
            </el-tag>
          </span>
          <span v-if="can('backfill:manage') && siteId" class="val__acts">
            <span class="muted val__sub">{{ t('monitor.validity.selected', { n: selected.length }) }}</span>
            <el-select v-model="period" size="small" style="width: 130px">
              <el-option value="HOUR" :label="t('monitor.backfill.periodHour')" />
              <el-option value="MINUTE" :label="t('monitor.backfill.periodMinute')" />
            </el-select>
            <el-button
              size="small"
              type="primary"
              :disabled="!selected.length"
              :loading="submitting"
              @click="backfill"
            >
              <el-icon><Download /></el-icon>
              {{ t('monitor.backfill.submit') }}
            </el-button>
            <el-button size="small" @click="selectAllMissing">
              {{ t('monitor.validity.selectAllMissing') }}
            </el-button>
            <el-button v-if="selected.length" size="small" @click="selected = []">
              {{ t('ledger.frame.clear') }}
            </el-button>
            <el-button size="small" @click="recalc">
              <el-icon><Refresh /></el-icon>
              {{ t('monitor.validity.recalc') }}
            </el-button>
          </span>
        </h3>
        <ValidityCalendar
          v-model:selected="selected"
          :days="days"
          :selectable="can('backfill:manage')"
          @detail="showDetail"
        />
        <div class="val__stats">
          <div>
            <span>{{ t('monitor.validity.status.VALID') }}</span>
            <b class="ok">{{ counts.VALID + counts.CORRECTED }}</b>
            <em v-if="counts.CORRECTED" class="muted">
              {{ t('monitor.validity.includesCorrected', { n: counts.CORRECTED }) }}
            </em>
          </div>
          <div>
            <span>{{ t('monitor.validity.status.INVALID') }}</span>
            <b class="warn">{{ counts.INVALID }}</b>
          </div>
          <div>
            <span>{{ t('monitor.validity.status.MISSING') }}</span>
            <b class="text-danger">{{ counts.MISSING }}</b>
          </div>
          <div>
            <span>{{ t('monitor.validity.status.STOPPED') }}</span>
            <b>{{ counts.STOPPED }}</b>
          </div>
          <div>
            <span>{{ t('monitor.validity.rateExclStopped') }}</span>
            <b>{{ formatRate(rate) }}%</b>
          </div>
          <div class="val__rate-box" @click="siteRate && (rateVisible = true)">
            <span>
              {{ t('monitor.validity.transmissionRate') }}
              <el-link v-if="siteRate" type="primary" underline="never" class="val__rate-more">
                {{ t('monitor.validity.rateDetail') }}
              </el-link>
            </span>
            <b>
              {{
                siteRate?.transmissionValidRate != null
                  ? `${formatRate(siteRate.transmissionValidRate)}%`
                  : '—'
              }}
            </b>
            <em v-if="siteRate" class="muted">
              {{
                t('monitor.validity.rateBreakdown', {
                  tr: formatRate(siteRate.transmissionRate),
                  vr: formatRate(siteRate.validRate),
                })
              }}
            </em>
          </div>
        </div>
        <div class="muted val__note">{{ t('monitor.validity.note') }}</div>
      </div>
    </div>

    <div class="eh-card">
      <h3 class="eh-card__title">
        {{ t('monitor.backfill.title') }}
        <span class="val__acts">
          <el-checkbox v-model="onlyCurrent" size="small">
            {{ t('monitor.backfill.onlyCurrent') }}
          </el-checkbox>
          <el-select
            v-model="tasks.query.status"
            size="small"
            clearable
            :placeholder="t('common.label.status')"
            style="width: 120px"
            @change="tasks.search()"
          >
            <el-option v-for="s in STATUSES" :key="s" :value="s" :label="t(`monitor.backfill.status.${s}`)" />
          </el-select>
          <el-button size="small" @click="tasks.load()">
            <el-icon><Refresh /></el-icon>
          </el-button>
        </span>
      </h3>
      <el-table v-loading="tasks.loading && !tasks.rows.length" :data="tasks.rows" size="small" row-key="id">
        <el-table-column :label="t('monitor.backfill.siteDau')" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.siteName ?? '—' }}</div>
            <div class="muted mono val__mn">{{ row.mn ?? row.dauId }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.backfill.periodCol')" width="130">
          <template #default="{ row }">
            {{ row.period ? t(`monitor.period.${row.period}`) : '' }}
            <span class="mono muted">{{ cnOf(row.period) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.backfill.range')" min-width="190">
          <template #default="{ row }">
            <span class="mono">{{ timeRange(row as BackfillTask) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.status')" width="96">
          <template #default="{ row }">
            <el-tooltip :disabled="!row.error" :content="row.error ?? ''" placement="top">
              <el-tag size="small" :type="STATUS_TYPE[row.status as BackfillStatus] ?? 'info'">
                {{ t(`monitor.backfill.status.${row.status}`) }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.backfill.attempts')" width="80" align="right" prop="attempts" />
        <el-table-column :label="t('ledger.command.dataCount')" width="80" align="right" prop="dataCount" />
        <el-table-column :label="t('ledger.command.sourceLabel')" width="80">
          <template #default="{ row }">
            {{ row.source ? t(`monitor.backfill.source.${row.source}`) : '' }}
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.createdAt')" width="150">
          <template #default="{ row }">
            <span class="mono">{{ formatTime(row.createdAt, 'MM-DD HH:mm:ss') }}</span>
            <span v-if="row.createdBy" class="muted">· {{ row.createdBy }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('monitor.backfill.error')" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="muted">{{ errorText(row.error) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          v-if="can('backfill:manage')"
          :label="t('common.label.actions')"
          width="110"
          fixed="right"
        >
          <template #default="{ row }">
            <el-button
              v-if="cancellable(row as BackfillTask)"
              link
              type="primary"
              @click="cancelTask(row as BackfillTask)"
            >
              {{ t('common.action.cancel') }}
            </el-button>
            <el-button
              v-if="retryable(row as BackfillTask)"
              link
              type="primary"
              @click="retryTask(row as BackfillTask)"
            >
              {{ t('monitor.backfill.retry') }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="muted">{{ t('monitor.backfill.empty') }}</span>
        </template>
      </el-table>
      <TablePager :table="tasks" :sizes="[20, 50]" />
    </div>
    <ValidityRateDialog
      v-model="rateVisible"
      :rate="siteRate"
      :site-name="site?.siteName"
      :month="filter.month"
    />
    <ValidityDetailDialog
      v-model="detail.visible"
      :site-id="siteId"
      :site-name="site?.siteName"
      :day="detail.day"
      :hour="detail.hour"
    />
  </div>
</template>

<style scoped lang="scss">
.val__query {
  padding: 12px 16px;
}

.val__legend {
  display: flex;
  gap: 12px;
  margin-left: 8px;
  font-size: 12.5px;

  span {
    display: inline-flex;
    gap: 4px;
    align-items: center;
  }

  .cell {
    display: inline-block;
    width: 12px;
    height: 12px;
    border-radius: 2px;
  }

  .st-PENDING {
    border: 1px solid var(--el-border-color);
  }
}

.val__main {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: var(--eh-page-padding);
}

.val__sub {
  margin-left: 6px;
  font-size: 12.5px;
  font-weight: 400;
}

.val__site-head,
.val__site {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 60px 50px;
  gap: 6px;
  align-items: center;
  font-size: 13px;

  > :not(:first-child) {
    text-align: right;
  }
}

.val__site-head {
  padding: 0 8px 6px;
  font-size: 12px;
  border-bottom: 1px solid var(--eh-border);
}

.val__site-list {
  max-height: 560px;
  overflow: auto;
}

.val__site {
  padding: 7px 8px;
  cursor: pointer;
  border-radius: 4px;

  &:hover {
    background: var(--el-fill-color-light);
  }

  &.on {
    color: var(--el-color-primary);
    background: var(--el-color-primary-light-9);
  }
}

.val__acts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  font-weight: 400;

  .el-button + .el-button {
    margin-left: 0;
  }

  .el-icon {
    margin-right: 3px;
  }
}

.val__stats {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 8px;
  margin-top: 12px;

  > div {
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding: 8px 12px;
    font-size: 12px;
    background: var(--el-fill-color-light);
    border-radius: 4px;
  }

  b {
    font-family: var(--eh-mono);
    font-size: 17px;
  }

  .ok {
    color: var(--el-color-success);
  }

  .warn {
    color: var(--el-color-warning);
  }
}

.val__rate {
  margin-left: 8px;
  font-weight: 400;
  cursor: pointer;
}

.val__rate-box {
  cursor: pointer;
}

.val__rate-more {
  margin-left: 4px;
  font-size: 12px;
}

.val__stats em {
  font-size: 11.5px;
  font-style: normal;
}

.val__note {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.6;
}

.val__mn {
  font-size: 11.5px;
}

@media (max-width: 1100px) {
  .val__main {
    grid-template-columns: 1fr;
  }
}
</style>
