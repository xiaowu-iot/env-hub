<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { forwardApi } from '@/api/forward'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useTable } from '@/composables/useTable'
import { confirmAction } from '@/composables/useConfirm'
import type { Id } from '@/types/common'
import type {
  ForwardBinding,
  ForwardOutbox,
  ForwardOutboxDetail,
  ForwardOutboxStatus,
  ForwardTarget,
} from '@/types/forward'
import {
  dataTypeName,
  LINK_COLOR,
  linkStatusOf,
  OUTBOX_STATUSES,
  outboxStatusOf,
  normalizeTargetForm,
  targetToForm,
} from '@/utils/forward'
import { formatNumber, formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import FrameView from '@/components/hj212/FrameView.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import DauSelect from '@/components/ledger/DauSelect.vue'
import ForwardTargetDialog from './forward/ForwardTargetDialog.vue'
import ForwardBindingDialog from './forward/ForwardBindingDialog.vue'
import ForwardReplayDialog from './forward/ForwardReplayDialog.vue'
import GlobalOnlyNotice from '@/components/common/GlobalOnlyNotice.vue'

/**
 * HJ 212 转发：上面是上级平台卡片（链路状态、积压、今日发送 / 失败、连通测试、补发、启停），
 * 中间是转发绑定（本平台数采仪 → 上级 MN / 密码 / 密钥），下面是转发队列（按状态筛选、重发）。
 * 平台卡片 10 秒刷新、队列 15 秒刷新，页面不在前台时停。
 */
const { t } = useI18n()
const { canGlobal } = usePermission()

const targets = shallowRef<ForwardTarget[]>([])
const targetsLoading = ref(true)
const bindings = shallowRef<ForwardBinding[]>([])
const bindingsLoading = ref(false)
const bindingFilter = ref<Id | ''>('')

const targetDialog = ref<InstanceType<typeof ForwardTargetDialog>>()
const bindingDialog = ref<InstanceType<typeof ForwardBindingDialog>>()
const replayDialog = ref<InstanceType<typeof ForwardReplayDialog>>()

async function loadTargets(quiet = false) {
  try {
    targets.value = await forwardApi.targets(quiet)
  } catch {
    if (!quiet) targets.value = []
  } finally {
    targetsLoading.value = false
  }
}

async function loadBindings() {
  bindingsLoading.value = true
  try {
    bindings.value = await forwardApi.bindings()
  } catch {
    bindings.value = []
  } finally {
    bindingsLoading.value = false
  }
}

const targetName = (id: Id) => targets.value.find((x) => x.id === id)?.name ?? id
const targetOf = (id: Id) => targets.value.find((x) => x.id === id) ?? null
const bindingCount = (x: ForwardTarget) =>
  x.bindingCount ?? bindings.value.filter((b) => b.targetId === x.id).length
const shownBindings = computed(() =>
  bindingFilter.value ? bindings.value.filter((b) => b.targetId === bindingFilter.value) : bindings.value,
)

// ---------------- 上级平台 ----------------
const testing = ref<Id | null>(null)

async function test(x: ForwardTarget) {
  testing.value = x.id
  try {
    const r = await forwardApi.test(x.id)
    if (r.ok)
      ElMessage.success(t('forward.target.testOk', { ms: r.latencyMs ?? '—', message: r.message ?? '' }))
    else ElMessage.error(t('forward.target.testFail', { message: r.message ?? '' }))
  } catch {
    // 已提示
  } finally {
    testing.value = null
  }
}

async function toggleTarget(x: ForwardTarget, enabled: boolean) {
  try {
    await forwardApi.updateTarget(x.id, normalizeTargetForm(targetToForm(x, enabled)))
    ElMessage.success(enabled ? t('forward.target.enabledMsg') : t('forward.target.disabledMsg'))
  } catch {
    // 已提示
  }
  void loadTargets()
}

async function removeTarget(x: ForwardTarget) {
  if (
    await confirmAction(
      t('forward.target.confirmRemove', { name: x.name }),
      () => forwardApi.removeTarget(x.id),
      {
        danger: true,
      },
    )
  ) {
    void loadTargets()
    void loadBindings()
  }
}

function statusLine(x: ForwardTarget): { text: string; danger: boolean } {
  switch (x.status) {
    case 'CONNECTED':
      return {
        text: x.lastConnectedAt
          ? t('forward.target.connectedSince', { time: formatTime(x.lastConnectedAt) })
          : t('forward.linkStatus.CONNECTED'),
        danger: false,
      }
    case 'DOWN':
      return { text: x.lastError || t('forward.target.downNoError'), danger: true }
    case 'CONNECTING':
      return { text: t('forward.target.connecting'), danger: false }
    default:
      return { text: t('forward.target.disabledLine'), danger: false }
  }
}

// ---------------- 绑定 ----------------
const toBindingForm = (b: ForwardBinding, enabled: boolean) => ({
  targetId: b.targetId,
  dauId: b.dauId,
  upstreamMn: b.upstreamMn ?? '',
  upstreamSt: b.upstreamSt ?? '',
  factorFilter: b.factorFilter ?? [],
  codeMap: b.codeMap ?? {},
  dataTypes: b.dataTypes ?? [],
  enabled,
})

async function toggleBinding(b: ForwardBinding, enabled: boolean) {
  try {
    await forwardApi.updateBinding(b.id, toBindingForm(b, enabled))
  } catch {
    // 已提示
  }
  void loadBindings()
}

async function removeBinding(b: ForwardBinding) {
  if (
    await confirmAction(
      t('forward.binding.confirmRemove', { site: b.siteName ?? b.mn ?? '', target: targetName(b.targetId) }),
      () => forwardApi.removeBinding(b.id),
      { danger: true },
    )
  )
    void loadBindings()
}

const passwordText = (b: ForwardBinding) => {
  if (targetOf(b.targetId)?.mode === 'RAW') return '—'
  return b.hasPassword === false ? t('forward.binding.notSet') : '******'
}

const factorText = (b: ForwardBinding) =>
  b.factorFilter?.length ? b.factorFilter.join(t('forward.sep')) : t('forward.binding.allFactors')

// ---------------- 队列 ----------------
const outboxStatus = ref<ForwardOutboxStatus | ''>('')
/** 各状态的条数（页签上的数字）：每次查列表时按同样的筛选条件一起刷新 */
const outboxCounts = shallowRef<Partial<Record<ForwardOutboxStatus, number>> | null>(null)
let countsSeq = 0

async function loadCounts(q: { targetId?: Id | ''; dauId?: Id | '' }) {
  const current = ++countsSeq
  const counts = await forwardApi.outboxCounts({ targetId: q.targetId, dauId: q.dauId }).catch(() => null)
  if (current === countsSeq) outboxCounts.value = counts
}

const outbox = useTable(
  (q) => {
    void loadCounts(q)
    return forwardApi.outbox({ ...q, status: outboxStatus.value })
  },
  {
    targetId: '' as Id | '',
    dauId: '' as Id | '',
  },
)

const outboxCountAll = computed(() => {
  const c = outboxCounts.value
  return c ? OUTBOX_STATUSES.reduce((sum, s) => sum + (c[s] ?? 0), 0) : null
})

function switchOutboxStatus(s: ForwardOutboxStatus | '') {
  outboxStatus.value = s
  void outbox.search()
}

function outboxNote(row: ForwardOutbox): string {
  if (row.status === 'ACKED')
    return row.ackedAt
      ? t('forward.outbox.ackedAt', { time: formatTime(row.ackedAt, 'HH:mm:ss') })
      : t('forward.outbox.acked')
  if (row.lastError) {
    return row.nextAt && row.status === 'FAILED'
      ? t('forward.outbox.errorNext', { error: row.lastError, time: formatTime(row.nextAt, 'HH:mm:ss') })
      : row.lastError
  }
  if (row.status === 'PENDING') {
    const x = targetOf(row.targetId)
    return x && x.status !== 'CONNECTED' ? t('forward.outbox.waitLink') : t('forward.outbox.queued')
  }
  if (row.status === 'SENT')
    return targetOf(row.targetId)?.waitAck ? t('forward.outbox.waitAck') : t('forward.outbox.noAck')
  return ''
}

async function retry(row: ForwardOutbox) {
  try {
    await forwardApi.retry(row.id)
    ElMessage.success(t('forward.outbox.retried'))
    void outbox.load()
  } catch {
    // 已提示
  }
}

const frame = shallowRef<ForwardOutboxDetail | null>(null)
const frameLoading = ref<Id | null>(null)

async function showFrame(row: ForwardOutbox) {
  frameLoading.value = row.id
  try {
    frame.value = await forwardApi.outboxDetail(row.id)
  } catch {
    // 已提示
  } finally {
    frameLoading.value = null
  }
}

function openReplay() {
  replayDialog.value?.open(outbox.query.targetId || undefined)
}

function onReplayQueued(id: Id) {
  outbox.query.targetId = id
  outboxStatus.value = 'PENDING'
  void outbox.search()
  void loadTargets(true)
}

useInterval(() => void loadTargets(true), 10_000)
useInterval(() => void outbox.load(), 15_000)

onMounted(() => {
  void loadTargets()
  void loadBindings()
})
</script>

<template>
  <div class="eh-page fw">
    <GlobalOnlyNotice permission="forward:manage" />
    <div v-loading="targetsLoading && !targets.length" class="fw-cards">
      <div
        v-for="x in targets"
        :key="x.id"
        class="eh-card fwc"
        :class="{ 'fwc--down': x.status === 'DOWN', 'fwc--off': !x.enabled }"
      >
        <div class="fwc__head">
          <i class="dot" :style="{ background: LINK_COLOR[x.status] ?? '#9ca3af' }" />
          <span class="fwc__name ellipsis" :title="x.name">{{ x.name }}</span>
          <el-tag :type="linkStatusOf(x.status).type" size="small">
            {{ linkStatusOf(x.status).label }}
            <template v-if="x.linksTotal && x.status !== 'DISABLED'">
              {{ x.linksUp ?? 0 }}/{{ x.linksTotal }}
            </template>
          </el-tag>
        </div>
        <div class="mono fwc__addr">{{ x.host }}:{{ x.port }}</div>
        <div
          class="fwc__line ellipsis"
          :class="statusLine(x).danger ? 'text-danger' : 'muted'"
          :title="statusLine(x).text"
        >
          {{ statusLine(x).text }}
        </div>
        <div class="fwc__tags">
          <el-tag size="small" :type="x.mode === 'RAW' ? 'info' : 'primary'" effect="plain">
            {{ t(`forward.mode.${x.mode}`) }}
          </el-tag>
          <el-tag size="small" type="info" effect="plain">
            {{
              x.mode === 'RAW'
                ? t('forward.target.versionFollow')
                : t('forward.target.versionTag', { v: x.targetVersion ?? '—' })
            }}
          </el-tag>
          <el-tag v-if="x.mode === 'REBUILD' && x.encrypt" size="small" type="success" effect="plain">
            <el-icon><Lock /></el-icon>
            {{ t('forward.target.sm4') }}
          </el-tag>
          <el-tag v-else size="small" type="info" effect="plain">{{ t('forward.target.plain') }}</el-tag>
        </div>
        <div class="fwc__tags">
          <el-tag v-for="d in x.dataTypes" :key="d" size="small" effect="plain">{{ dataTypeName(d) }}</el-tag>
          <span class="muted fwc__meta">
            <template v-if="x.waitAck">{{ t('forward.target.waitAckShort') }} ·</template>
            {{ t('forward.target.boundCount', { n: bindingCount(x) }) }}
          </span>
        </div>
        <div class="fwc__nums">
          <div>
            <span>{{ t('forward.target.backlog') }}</span>
            <b :class="{ 'text-danger': x.backlog > 100 }">{{ formatNumber(x.backlog, 0) }}</b>
          </div>
          <div>
            <span>{{ t('forward.target.sentToday') }}</span>
            <b>{{ formatNumber(x.sentToday, 0) }}</b>
            <em v-if="x.failedToday > 0" class="text-danger fwc__failed">
              {{ t('forward.target.failedShort', { n: formatNumber(x.failedToday, 0) }) }}
            </em>
          </div>
          <div>
            <span>{{ t('forward.target.lastSuccess') }}</span>
            <b class="fwc__time">{{ x.lastSuccessAt ? formatTime(x.lastSuccessAt, 'HH:mm:ss') : '—' }}</b>
          </div>
        </div>
        <div v-if="(x.dropped ?? 0) > 0" class="text-danger fwc__dropped">
          {{ t('forward.target.dropped', { n: formatNumber(x.dropped, 0) }) }}
        </div>
        <div v-if="canGlobal('forward:manage')" class="fwc__acts">
          <el-button size="small" :loading="testing === x.id" :disabled="!x.enabled" @click="test(x)">
            {{ t('forward.target.test') }}
          </el-button>
          <el-button size="small" @click="targetDialog?.open(x)">{{ t('common.action.edit') }}</el-button>
          <el-button
            v-if="x.mode === 'REBUILD'"
            size="small"
            :type="x.backlog > 100 ? 'warning' : undefined"
            plain
            @click="replayDialog?.open(x.id)"
          >
            {{ t('forward.target.replay') }}
          </el-button>
          <el-dropdown trigger="click" @command="() => removeTarget(x)">
            <el-button size="small" text>
              <el-icon><MoreFilled /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="remove">{{ t('common.action.delete') }}</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <span class="fwc__switch muted">
            {{ t('common.label.enabled') }}
            <el-switch
              :model-value="x.enabled"
              size="small"
              @change="(v: string | number | boolean) => toggleTarget(x, !!v)"
            />
          </span>
        </div>
      </div>
      <div v-if="canGlobal('forward:manage')" class="fw-add" @click="targetDialog?.open()">
        <el-icon><Plus /></el-icon>
        {{ t('forward.target.add') }}
      </div>
      <el-empty
        v-else-if="!targetsLoading && !targets.length"
        :description="t('forward.target.empty')"
        :image-size="60"
        class="fw-empty"
      />
    </div>

    <div class="eh-card">
      <h3 class="eh-card__title">
        {{ t('forward.binding.title') }}
        <span class="fw-tools">
          <el-select
            v-model="bindingFilter"
            :placeholder="t('forward.allTargets')"
            clearable
            size="small"
            style="width: 180px"
          >
            <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id" />
          </el-select>
          <el-button
            v-if="canGlobal('forward:manage')"
            type="primary"
            size="small"
            :disabled="!targets.length"
            @click="bindingDialog?.open(undefined, bindingFilter || undefined)"
          >
            <el-icon><Plus /></el-icon>
            {{ t('forward.binding.add') }}
          </el-button>
        </span>
      </h3>
      <el-table v-loading="bindingsLoading" :data="shownBindings" row-key="id" size="small">
        <el-table-column :label="t('forward.binding.target')" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.targetName ?? targetName(row.targetId) }}</template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.dau')" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <div>
              {{ row.siteName ?? '—' }}
              <VersionTag v-if="row.version" :version="row.version" />
            </div>
            <div class="muted mono fw-sub">{{ row.mn ?? row.dauId }}</div>
          </template>
        </el-table-column>
        <el-table-column width="36" align="center">
          <template #default>
            <span class="muted">→</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.upstreamMn')" min-width="200">
          <template #default="{ row }">
            <span v-if="row.upstreamMn" class="mono">{{ row.upstreamMn }}</span>
            <span v-else class="muted">{{ t('forward.binding.sameMn') }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.upstreamPw')" width="100">
          <template #default="{ row }">
            <span class="mono">{{ passwordText(row as ForwardBinding) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.fingerprint')" width="130">
          <template #default="{ row }">
            <span class="mono">{{ row.upstreamKeyFingerprint ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.upstreamSt')" width="70">
          <template #default="{ row }">
            <span class="mono">{{ row.upstreamSt || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.factorFilter')" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono fw-sub">{{ factorText(row as ForwardBinding) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.enabled')" width="80">
          <template #default="{ row }">
            <el-switch
              :model-value="row.enabled"
              size="small"
              :disabled="!canGlobal('forward:manage')"
              @change="(v: string | number | boolean) => toggleBinding(row as ForwardBinding, !!v)"
            />
          </template>
        </el-table-column>
        <el-table-column
          v-if="canGlobal('forward:manage')"
          :label="t('common.label.actions')"
          width="110"
          fixed="right"
        >
          <template #default="{ row }">
            <el-button link type="primary" @click="bindingDialog?.open(row as ForwardBinding)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button link type="danger" @click="removeBinding(row as ForwardBinding)">
              {{ t('forward.binding.unbind') }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="muted">{{ t('forward.binding.empty') }}</span>
        </template>
      </el-table>
    </div>

    <div class="eh-card">
      <h3 class="eh-card__title">
        <span>
          {{ t('forward.outbox.title') }}
          <span class="muted fw-note">{{ t('forward.outbox.note') }}</span>
        </span>
        <span class="fw-tools">
          <el-select
            v-model="outbox.query.targetId"
            :placeholder="t('forward.allTargets')"
            clearable
            size="small"
            style="width: 180px"
            @change="outbox.search()"
          >
            <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id" />
          </el-select>
          <DauSelect
            v-model="outbox.query.dauId"
            size="small"
            style="width: 200px"
            @change="outbox.search()"
          />
          <el-button
            v-if="canGlobal('forward:manage')"
            size="small"
            type="warning"
            plain
            :disabled="!targets.some((x) => x.mode === 'REBUILD')"
            @click="openReplay"
          >
            {{ t('forward.replay.title') }}
          </el-button>
          <el-button size="small" @click="outbox.load()">
            <el-icon><Refresh /></el-icon>
          </el-button>
        </span>
      </h3>
      <el-radio-group
        :model-value="outboxStatus"
        size="small"
        class="fw-seg"
        @change="(v) => switchOutboxStatus(v as ForwardOutboxStatus | '')"
      >
        <el-radio-button value="">
          {{ t('common.label.all') }}
          <span v-if="outboxCountAll != null" class="fw-count">{{ formatNumber(outboxCountAll, 0) }}</span>
        </el-radio-button>
        <el-radio-button v-for="s in OUTBOX_STATUSES" :key="s" :value="s">
          {{ outboxStatusOf(s).label }}
          <span
            v-if="outboxCounts && outboxCounts[s] != null"
            class="fw-count"
            :class="{ 'fw-count--warn': (s === 'FAILED' || s === 'DEAD') && outboxCounts[s]! > 0 }"
          >
            {{ formatNumber(outboxCounts[s], 0) }}
          </span>
        </el-radio-button>
      </el-radio-group>
      <span class="muted fw-total">
        {{ t('forward.outbox.total', { n: formatNumber(outbox.total, 0) }) }}
      </span>
      <el-table
        v-loading="outbox.loading && !outbox.rows.length"
        :data="outbox.rows"
        row-key="id"
        size="small"
      >
        <el-table-column :label="t('forward.binding.target')" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.targetName ?? targetName(row.targetId) }}</template>
        </el-table-column>
        <el-table-column :label="t('forward.outbox.device')" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.siteName ?? '—' }}</div>
            <div class="muted mono fw-sub">{{ row.mn ?? '' }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.binding.upstreamMn')" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.upstreamMn" class="mono fw-sub">{{ row.upstreamMn }}</span>
            <span v-else class="muted">{{ t('forward.binding.sameMn') }}</span>
          </template>
        </el-table-column>
        <el-table-column label="CN" width="78">
          <template #default="{ row }">
            <span class="mono">{{ row.cn }}</span>
            <el-tooltip v-if="row.refill" :content="t('forward.outbox.refillNote')" placement="top">
              <el-tag size="small" type="warning" effect="plain" class="fw-rf">RF</el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="DataTime" width="150">
          <template #default="{ row }">
            <span class="mono">{{ formatTime(row.dataTime, 'MM-DD HH:mm:ss') }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.status')" width="90">
          <template #default="{ row }">
            <el-tag :type="outboxStatusOf(row.status).type" size="small">
              {{ outboxStatusOf(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('forward.outbox.attempts')" width="80" align="right" prop="attempts" />
        <el-table-column :label="t('forward.outbox.remark')" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span :class="row.status === 'FAILED' || row.status === 'DEAD' ? 'text-danger' : 'muted'">
              {{ outboxNote(row as ForwardOutbox) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.createdAt')" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ formatTime(row.createdAt, 'MM-DD HH:mm:ss') }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :loading="frameLoading === row.id"
              @click="showFrame(row as ForwardOutbox)"
            >
              {{ t('forward.outbox.frame') }}
            </el-button>
            <el-button
              v-if="canGlobal('forward:manage') && (row.status === 'FAILED' || row.status === 'DEAD')"
              link
              type="primary"
              @click="retry(row as ForwardOutbox)"
            >
              {{ t('forward.outbox.retry') }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <span class="muted">{{ t('forward.outbox.empty') }}</span>
        </template>
      </el-table>
      <TablePager :table="outbox" />
    </div>

    <ForwardTargetDialog ref="targetDialog" @saved="loadTargets()" />
    <ForwardBindingDialog ref="bindingDialog" :targets="targets" @saved="loadBindings()" />
    <ForwardReplayDialog
      ref="replayDialog"
      :targets="targets"
      :bindings="bindings"
      @queued="onReplayQueued"
    />

    <el-dialog
      :model-value="!!frame"
      :title="t('forward.outbox.frameTitle')"
      width="760px"
      @close="frame = null"
    >
      <template v-if="frame">
        <div class="muted fw-frame-meta">
          {{ frame.item.targetName ?? targetName(frame.item.targetId) }} ·
          <span class="mono">{{ frame.item.upstreamMn ?? frame.item.mn }}</span>
          <template v-if="frame.item.qn">
            · QN
            <span class="mono">{{ frame.item.qn }}</span>
          </template>
        </div>
        <template v-if="frame.frame">
          <FrameView v-if="frame.frame.startsWith('##')" :frame="frame.frame" detail />
          <pre v-else class="mono fw-frame">{{ frame.frame }}</pre>
        </template>
        <el-empty v-else :description="t('common.message.noData')" :image-size="48" />
        <div class="muted fw-note">{{ t('forward.outbox.frameNote') }}</div>
        <div v-if="frame.deviceEncrypted" class="muted fw-note">
          {{ t('forward.outbox.deviceEncrypted') }}
        </div>
        <div v-if="frame.item.refill" class="muted fw-note">{{ t('forward.outbox.refillNote') }}</div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.fw-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: var(--eh-page-padding);
  flex: none;
  min-height: 80px;
}

.fwc {
  display: flex;
  flex-direction: column;
  min-width: 0;

  &--down {
    border-color: #f3b4b4;
  }

  &--off {
    opacity: 0.75;
  }

  &__head {
    display: flex;
    gap: 8px;
    align-items: center;
    font-size: 14.5px;
    font-weight: 600;
  }

  &__name {
    flex: 1;
    min-width: 0;
  }

  &__addr {
    margin: 6px 0 4px;
    font-size: 12.5px;
    color: var(--el-text-color-regular);
  }

  &__line {
    margin-bottom: 10px;
    font-size: 12px;
  }

  &__tags {
    display: flex;
    flex-wrap: wrap;
    gap: 5px;
    align-items: center;
    margin-bottom: 6px;

    .el-icon {
      margin-right: 2px;
    }
  }

  &__meta {
    margin-left: 4px;
    font-size: 12px;
  }

  &__nums {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 8px;
    margin: 6px 0 10px;

    > div {
      padding: 7px 10px;
      background: var(--el-fill-color-light);
      border-radius: 4px;
    }

    span {
      display: block;
      overflow: hidden;
      font-size: 12px;
      text-overflow: ellipsis;
      white-space: nowrap;
      color: var(--el-text-color-secondary);
    }

    b {
      display: block;
      margin-top: 2px;
      font-family: var(--eh-mono);
      font-size: 17px;
    }
  }

  &__acts {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    align-items: center;
    padding-top: 10px;
    margin-top: auto;
    border-top: 1px solid var(--eh-border);

    .el-button + .el-button {
      margin-left: 0;
    }
  }

  &__switch {
    display: flex;
    gap: 6px;
    align-items: center;
    margin-left: auto;
    font-size: 12px;
  }
}

.fw-add {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: center;
  justify-content: center;
  min-height: 200px;
  color: var(--el-text-color-secondary);
  cursor: pointer;
  border: 1px dashed var(--el-border-color);
  border-radius: 6px;

  .el-icon {
    font-size: 22px;
  }

  &:hover {
    color: var(--el-color-primary);
    border-color: var(--el-color-primary-light-5);
  }
}

.fw-empty {
  grid-column: 1 / -1;
}

.fw-tools {
  display: flex;
  gap: 8px;
  align-items: center;
  font-weight: 400;

  .el-button + .el-button {
    margin-left: 0;
  }
}

.fw-note {
  margin-left: 6px;
  font-size: 12.5px;
  font-weight: 400;
}

.fw-sub {
  font-size: 11.5px;
}

.fw-rf {
  margin-left: 4px;
}

.fw-frame-meta {
  margin-bottom: 8px;
  font-size: 12.5px;
}

.fw-frame {
  padding: 10px 12px;
  margin: 0 0 8px;
  font-size: 12.5px;
  line-height: 1.6;
  word-break: break-all;
  white-space: pre-wrap;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

.fwc__failed {
  display: block;
  font-size: 11.5px;
  font-style: normal;
}

.fwc__time {
  font-size: 14px !important;
}

.fwc__dropped {
  margin: -4px 0 8px;
  font-size: 12px;
}

.fw-seg {
  margin-bottom: 10px;
}

.fw-count {
  margin-left: 4px;
  font-variant-numeric: tabular-nums;
  opacity: 0.75;

  &--warn {
    color: var(--el-color-danger);
    opacity: 1;
  }
}

.is-active .fw-count--warn {
  color: inherit;
}

.fw-total {
  margin-left: 12px;
  font-size: 12.5px;
}

.dot {
  display: inline-block;
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
</style>
