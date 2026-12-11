<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { aiApi } from '@/api/ai'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useTable } from '@/composables/useTable'
import type { Id } from '@/types/common'
import type { PatrolFinding, PatrolReport, PatrolReportItem, PatrolSummary } from '@/types/ai'
import { formatNumber, formatTime } from '@/utils/format'
import LevelIcon from '@/components/common/LevelIcon.vue'
import NarrativeBlock from '@/components/ai/NarrativeBlock.vue'
import DauDrawer from '@/views/ledger/components/DauDrawer.vue'

/**
 * 运维值守：定时（默认每天 8:30）巡检在线率、离线、密钥、时钟、缺数、转发链路和积压、未处理报警、待激活和未登记设备，
 * 每条发现给处置建议（文字后端已按当前语言给出），等人确认或忽略。左边报告列表，右边报告详情。
 * 「立即巡检」跑完直接返回报告；看到还没跑完的报告（定时巡检进行中）时每 3 秒刷新一次。
 */
const { t, te } = useI18n()
const { can } = usePermission()
const router = useRouter()
const canHandle = computed(() => can('patrol:manage'))

const table = useTable((q) => aiApi.patrolReports(q), {}, { pageSize: 20 })
const current = shallowRef<PatrolReport | null>(null)
const detailLoading = ref(false)
const running = ref(false)
const busyFinding = ref<Id | null>(null)

async function open(id: Id, quiet = false) {
  detailLoading.value = !quiet
  try {
    current.value = await aiApi.patrolReport(id)
  } catch {
    if (!quiet) current.value = null
  } finally {
    detailLoading.value = false
  }
}

async function run() {
  running.value = true
  try {
    current.value = await aiApi.runPatrol()
    ElMessage.success(t('ai.patrol.done'))
    void table.search()
  } catch {
    // 已提示
  } finally {
    running.value = false
  }
}

/** 报告还没跑完：每 3 秒刷新详情，跑完后顺便刷新列表 */
useInterval(() => {
  const r = current.value
  if (!r || r.finishedAt) return
  void open(r.id, true).then(() => {
    if (current.value?.finishedAt) void table.load()
  })
}, 3000)

onMounted(async () => {
  await table.load()
  if (!current.value && table.rows[0]) void open(table.rows[0].id)
})

const findings = computed(() => current.value?.findings ?? [])

/** 汇总一句话：在线 x / y（z%），发现 n 项、待处理 m 项 */
function summaryText(s: PatrolSummary | null | undefined): string {
  if (!s) return '—'
  return t('ai.patrol.summaryLine', {
    online: s.onlineCount,
    total: s.dauCount,
    rate: s.onlineRate == null ? '—' : formatNumber(s.onlineRate, 1),
    findings: s.findingCount,
  })
}

const levelText = (l: string) => (te(`ai.level.${l}`) ? t(`ai.level.${l}`) : l)
const kindText = (k: string) => (te(`ai.patrol.kind.${k}`) ? t(`ai.patrol.kind.${k}`) : k)
const STATUS_TYPE: Record<string, 'warning' | 'success' | 'info'> = {
  OPEN: 'warning',
  CONFIRMED: 'success',
  IGNORED: 'info',
}

async function handle(f: PatrolFinding, action: 'confirm' | 'ignore') {
  let remark = ''
  try {
    const r = await ElMessageBox.prompt(
      t(action === 'confirm' ? 'ai.patrol.confirmPrompt' : 'ai.patrol.ignorePrompt', { title: f.title }),
      t(action === 'confirm' ? 'ai.patrol.confirm' : 'ai.patrol.ignore'),
      {
        inputPlaceholder: t('ai.patrol.remarkPlaceholder'),
        confirmButtonText: t('common.action.confirm'),
        cancelButtonText: t('common.action.cancel'),
      },
    )
    remark = r.value ?? ''
  } catch {
    return
  }
  busyFinding.value = f.id
  try {
    if (action === 'confirm') await aiApi.confirmFinding(f.id, remark)
    else await aiApi.ignoreFinding(f.id, remark)
    ElMessage.success(t('common.message.operationSucceeded'))
    if (current.value) await open(current.value.id, true)
    void table.load()
  } catch {
    // 已提示
  } finally {
    busyFinding.value = null
  }
}

// ---------------- 目标链接 ----------------
const dauDrawer = ref(false)
const dauId = ref<Id | null>(null)

/**
 * 目标链接：DAU 在本页打开数采仪抽屉；FORWARD 去转发页；PENDING 去数采仪台账的待激活 / 未登记页签；
 * ORG 只有「未处理报警」能跳（去报警列表），其他按组织汇总的发现不跳。
 */
function targetAction(f: PatrolFinding): (() => void) | null {
  const target = f.target
  if (!target) return null
  switch (target.type) {
    case 'DAU':
      return target.id && can('dau:view')
        ? () => {
            dauId.value = target.id
            dauDrawer.value = true
          }
        : null
    case 'FORWARD':
      return can(['forward:view', 'forward:manage']) ? () => void router.push('/forward') : null
    case 'PENDING': {
      const tab = f.kind === 'PENDING_ACTIVATION' ? 'activation' : 'unknown'
      return () => void router.push({ path: '/daus', query: { tab } })
    }
    case 'ORG':
      return f.kind === 'OPEN_ALARMS' && can('alarm:view')
        ? () => void router.push({ path: '/alarms', query: { status: 'OPEN' } })
        : null
    default:
      return null
  }
}
const targetType = (type: string) => (te(`ai.patrol.target.${type}`) ? t(`ai.patrol.target.${type}`) : type)
</script>

<template>
  <div class="eh-page patrol">
    <div class="patrol__main">
      <div class="eh-card patrol__list">
        <div class="eh-toolbar">
          <div class="eh-toolbar__left">
            <el-button v-if="canHandle" type="primary" :loading="running" @click="run">
              <el-icon><VideoPlay /></el-icon>
              {{ t('ai.patrol.run') }}
            </el-button>
            <el-button @click="table.load()">
              <el-icon><Refresh /></el-icon>
            </el-button>
          </div>
        </div>
        <el-table
          v-loading="table.loading"
          :data="table.rows"
          row-key="id"
          highlight-current-row
          :current-row-key="current?.id"
          size="small"
          class="patrol__table"
          @row-click="(row: PatrolReportItem) => open(row.id)"
        >
          <el-table-column :label="t('ai.patrol.startedAt')" width="150">
            <template #default="{ row }">{{ formatTime(row.startedAt, 'MM-DD HH:mm') }}</template>
          </el-table-column>
          <el-table-column :label="t('ai.patrol.summary')" min-width="170" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.finishedAt" class="patrol__line">
                <LevelIcon :level="row.level" />
                {{ summaryText(row.summary) }}
              </span>
              <span v-else class="muted">
                <el-icon class="is-loading"><Loading /></el-icon>
                {{ t('ai.patrol.running') }}
              </span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ai.patrol.open')" width="70" align="right">
            <template #default="{ row }">
              <b v-if="row.summary?.openCount" class="text-danger">{{ row.summary.openCount }}</b>
              <span v-else class="muted">{{ row.summary?.openCount ?? '—' }}</span>
            </template>
          </el-table-column>
          <template #empty>
            <span class="muted">{{ t('ai.patrol.empty') }}</span>
          </template>
        </el-table>
        <div class="eh-pagination">
          <el-pagination
            size="small"
            layout="total, prev, pager, next"
            :total="table.total"
            :current-page="table.page"
            :page-size="table.size"
            @current-change="table.onPageChange"
          />
        </div>
      </div>

      <div v-loading="detailLoading" class="eh-card patrol__detail">
        <template v-if="current">
          <h3 class="eh-card__title">
            <span>
              {{ t('ai.patrol.reportTitle', { time: formatTime(current.startedAt) }) }}
              <el-tag v-if="!current.finishedAt" size="small" type="warning" class="ml-6">
                {{ t('ai.patrol.running') }}
              </el-tag>
            </span>
            <span class="muted patrol__finished">
              {{
                current.finishedAt ? t('ai.patrol.finishedAt', { time: formatTime(current.finishedAt) }) : ''
              }}
            </span>
          </h3>
          <div v-if="current.summary" class="patrol__stats">
            <span>
              {{
                t('ai.patrol.stat.online', {
                  online: current.summary.onlineCount,
                  total: current.summary.dauCount,
                })
              }}
            </span>
            <span>
              {{
                t('ai.patrol.stat.rate', {
                  rate:
                    current.summary.onlineRate == null ? '—' : formatNumber(current.summary.onlineRate, 1),
                })
              }}
            </span>
            <span :class="{ 'text-danger': current.summary.errorCount > 0 }">
              {{ t('ai.patrol.stat.error', { n: current.summary.errorCount }) }}
            </span>
            <span>{{ t('ai.patrol.stat.warn', { n: current.summary.warnCount }) }}</span>
            <span>{{ t('ai.patrol.stat.open', { n: current.summary.openCount }) }}</span>
            <span v-if="current.triggeredBy || current.trigger" class="muted">
              {{
                t(current.trigger === 'MANUAL' ? 'ai.patrol.manual' : 'ai.patrol.auto', {
                  user: current.triggeredBy ?? '',
                })
              }}
            </span>
          </div>
          <NarrativeBlock :text="current.narrative" :by-model="current.narrativeByModel" />

          <div class="patrol__label patrol__label--t">
            {{ t('ai.patrol.findings', { n: findings.length }) }}
          </div>
          <el-empty
            v-if="!findings.length"
            :description="current.finishedAt ? t('ai.patrol.noFindings') : t('ai.patrol.running')"
            :image-size="64"
          />
          <div v-for="f in findings" :key="f.id" class="finding" :class="{ handled: f.status !== 'OPEN' }">
            <div class="finding__head">
              <LevelIcon :level="f.level" :size="18" />
              <b class="flex-1">{{ f.title }}</b>
              <el-tag size="small" type="info">{{ kindText(f.kind) }}</el-tag>
              <el-tag size="small" :type="STATUS_TYPE[f.status] ?? 'info'">
                {{ t(`ai.patrol.status.${f.status in STATUS_TYPE ? f.status : 'OPEN'}`) }}
              </el-tag>
            </div>
            <div class="finding__body">
              <div class="muted finding__level">{{ levelText(f.level) }}</div>
              <div v-if="f.detail" class="finding__detail">{{ f.detail }}</div>
              <div v-if="f.suggestion" class="finding__suggestion">
                <el-icon><Opportunity /></el-icon>
                <span>{{ f.suggestion }}</span>
              </div>
              <div class="finding__foot">
                <span v-if="f.target" class="finding__target">
                  <span class="muted">
                    {{ t('ai.patrol.targetLabel', { type: targetType(f.target.type) }) }}
                  </span>
                  <el-link
                    v-if="targetAction(f)"
                    type="primary"
                    underline="never"
                    @click="targetAction(f)?.()"
                  >
                    {{ f.target.name || f.target.id }}
                  </el-link>
                  <span v-else>{{ f.target.name || f.target.id || '—' }}</span>
                </span>
                <span v-if="f.status !== 'OPEN' && f.handledBy" class="muted">
                  {{ t('ai.patrol.handledBy', { user: f.handledBy, time: formatTime(f.handledAt) }) }}
                  <template v-if="f.remark">· {{ f.remark }}</template>
                </span>
                <span class="flex-1" />
                <template v-if="f.status === 'OPEN' && canHandle">
                  <el-button size="small" :disabled="busyFinding === f.id" @click="handle(f, 'ignore')">
                    {{ t('ai.patrol.ignore') }}
                  </el-button>
                  <el-button
                    size="small"
                    type="primary"
                    :loading="busyFinding === f.id"
                    @click="handle(f, 'confirm')"
                  >
                    {{ t('ai.patrol.confirm') }}
                  </el-button>
                </template>
              </div>
            </div>
          </div>
        </template>
        <el-empty v-else :description="t('ai.patrol.pick')" :image-size="72" />
      </div>
    </div>
    <DauDrawer v-model="dauDrawer" :dau-id="dauId" />
  </div>
</template>

<style scoped lang="scss">
.patrol__main {
  display: flex;
  flex: 1;
  gap: var(--eh-page-padding);
  align-items: flex-start;
  min-height: 0;
}

.patrol__list {
  flex: none;
  width: 440px;
}

.patrol__table :deep(.el-table__row) {
  cursor: pointer;
}

.patrol__detail {
  flex: 1;
  min-width: 0;
  min-height: 300px;
}

.patrol__finished {
  font-size: 12px;
  font-weight: 400;
}

.patrol__stats {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 18px;
  font-size: 13.5px;
}

.patrol__line {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}

.patrol__label {
  margin-bottom: 4px;
  font-size: 12px;

  &--t {
    margin: 14px 0 8px;
    font-size: 14px;
    font-weight: 600;
  }
}

.finding {
  padding: 10px 12px;
  margin-bottom: 8px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &.handled {
    background: var(--el-fill-color-lighter);
  }

  &__head {
    display: flex;
    gap: 8px;
    align-items: center;
  }

  &__body {
    padding-left: 26px;
    margin-top: 4px;
    font-size: 13px;
    line-height: 1.7;
  }

  &__level {
    font-size: 12px;
  }

  &__detail {
    white-space: pre-wrap;
  }

  &__suggestion {
    display: flex;
    gap: 6px;
    align-items: flex-start;
    margin-top: 4px;
    color: var(--el-color-primary);

    .el-icon {
      margin-top: 4px;
    }
  }

  &__foot {
    display: flex;
    flex-wrap: wrap;
    gap: 8px 12px;
    align-items: center;
    margin-top: 6px;
    font-size: 12.5px;

    .el-button {
      margin: 0;
    }
  }
}

@media (max-width: 1100px) {
  .patrol__main {
    flex-direction: column;
    align-items: stretch;
  }

  .patrol__list {
    width: auto;
  }
}
</style>
