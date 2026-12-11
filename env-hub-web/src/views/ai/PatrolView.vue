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
import type { PatrolFinding, PatrolReport, PatrolTarget } from '@/types/ai'
import { formatTime } from '@/utils/format'
import LevelIcon from '@/components/common/LevelIcon.vue'
import MarkdownText from '@/components/ai/MarkdownText.vue'
import DauDrawer from '@/views/ledger/components/DauDrawer.vue'

/**
 * 运维值守：定时（默认每天 8:30）巡检在线率、离线设备、密钥到期、转发链路、缺数、未处理报警、待激活，
 * 每条发现给处置建议，等人确认或忽略。左边报告列表，右边报告详情；「立即巡检」后在跑完之前每 3 秒刷新一次。
 */
const { t, te } = useI18n()
const { can } = usePermission()
const router = useRouter()
const canHandle = computed(() => can(['patrol:handle', 'patrol:manage']))

const table = useTable((q) => aiApi.patrolReports(q), {}, { pageSize: 20 })
const current = shallowRef<PatrolReport | null>(null)
const detailLoading = ref(false)
const running = ref(false)
const busyFinding = ref<Id | null>(null)

async function open(id: Id, quiet = false) {
  detailLoading.value = !quiet
  try {
    current.value = await aiApi.patrolReport(id, quiet)
  } catch {
    if (!quiet) current.value = null
  } finally {
    detailLoading.value = false
  }
}

async function run() {
  running.value = true
  try {
    const r = await aiApi.runPatrol()
    ElMessage.success(t('ai.patrol.started'))
    await table.search()
    const id = r && typeof r === 'object' ? r.id : r
    if (id) await open(String(id))
    else if (table.rows[0]) await open(table.rows[0].id)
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
const openCount = (r: PatrolReport): number | null =>
  r.openCount ?? r.findings?.filter((f) => f.status === 'OPEN').length ?? null
const findingCount = (r: PatrolReport) => r.findingCount ?? r.findings?.length ?? null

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

/** 目标类型 → 跳转方式；数采仪直接在本页打开详情抽屉 */
function targetAction(target: PatrolTarget | null): (() => void) | null {
  if (!target) return null
  const type = target.type.toUpperCase()
  if (type === 'DAU' && target.id && can('dau:view'))
    return () => {
      dauId.value = target.id
      dauDrawer.value = true
    }
  if (type === 'SITE' && target.id)
    return () => void router.push({ name: 'site-detail', query: { id: target.id } })
  if (type === 'ALARM') return () => void router.push({ path: '/alarms', query: { status: 'OPEN' } })
  if (type.startsWith('FORWARD') || type === 'LINK') return () => void router.push('/forward')
  if (type.startsWith('PUSH')) return () => void router.push('/push')
  if (type === 'ACTIVATION') return () => void router.push({ path: '/daus', query: { tab: 'activation' } })
  if (type === 'PENDING_DEVICE' || type === 'UNKNOWN_DEVICE')
    return () => void router.push({ path: '/daus', query: { tab: 'unknown' } })
  return null
}
const targetType = (type: string) =>
  te(`ai.patrol.target.${type.toUpperCase()}`) ? t(`ai.patrol.target.${type.toUpperCase()}`) : type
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
          @row-click="(row: PatrolReport) => open(row.id)"
        >
          <el-table-column :label="t('ai.patrol.startedAt')" width="150">
            <template #default="{ row }">{{ formatTime(row.startedAt, 'MM-DD HH:mm') }}</template>
          </el-table-column>
          <el-table-column :label="t('ai.patrol.summary')" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.finishedAt">{{ row.summary || '—' }}</span>
              <span v-else class="muted">
                <el-icon class="is-loading"><Loading /></el-icon>
                {{ t('ai.patrol.running') }}
              </span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ai.patrol.open')" width="70" align="right">
            <template #default="{ row }">
              <b v-if="openCount(row as PatrolReport)" class="text-danger">
                {{ openCount(row as PatrolReport) }}
              </b>
              <span v-else class="muted">{{ openCount(row as PatrolReport) ?? '—' }}</span>
              <span v-if="findingCount(row as PatrolReport) != null" class="muted">
                /{{ findingCount(row as PatrolReport) }}
              </span>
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
          <p v-if="current.summary" class="patrol__summary">{{ current.summary }}</p>
          <div v-if="current.narrative" class="patrol__narrative">
            <div class="muted patrol__label">{{ t('ai.patrol.narrative') }}</div>
            <MarkdownText :text="current.narrative" />
          </div>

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
                    v-if="targetAction(f.target)"
                    type="primary"
                    underline="never"
                    @click="targetAction(f.target)?.()"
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

.patrol__summary {
  margin: 0 0 10px;
  font-size: 14px;
}

.patrol__narrative {
  padding: 10px 12px;
  margin-bottom: 10px;
  background: var(--el-fill-color-lighter);
  border-radius: 6px;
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
