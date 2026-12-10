<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { activationApi, pendingDeviceApi } from '@/api/ledger'
import { useList } from '@/composables/useTable'
import { useInterval } from '@/composables/useInterval'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { Activation, Dau, DauDrawerTab, PendingDevice } from '@/types/ledger'
import { formatAddr, formatTime } from '@/utils/format'
import { parseFrame } from '@/utils/hj212'
import FrameView from '@/components/hj212/FrameView.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import DauListPane from './components/DauListPane.vue'
import DauDrawer from './components/DauDrawer.vue'
import ActivateDialog from './components/ActivateDialog.vue'
import RegisterDialog from './components/RegisterDialog.vue'

/**
 * 数采仪台账：全部 / 待激活（2025 联网激活）/ 未登记。页签记在地址栏 `?tab=`，从首页「待激活」能直接跳过来。
 */
type Tab = 'all' | 'activation' | 'unknown'

const { t, te } = useI18n()
const { can } = usePermission()
const route = useRoute()
const router = useRouter()

const tab = computed<Tab>({
  get: () => {
    const q = String(route.query.tab ?? '')
    return q === 'activation' || q === 'unknown' ? q : 'all'
  },
  set: (v) => void router.replace({ query: { ...route.query, tab: v === 'all' ? undefined : v } }),
})

const canSeePending = computed(() => can(['dau:view', 'dau:activate']))
const activations = useList(() => activationApi.list(), { immediate: false })
const pending = useList(() => pendingDeviceApi.list(), { immediate: false })
const showIgnored = ref(false)

/** 待激活、未登记靠轮询刷新（M1 没有 WebSocket） */
useInterval(
  () => {
    if (!canSeePending.value) return
    void activations.load()
    void pending.load()
  },
  10_000,
  { immediate: true },
)

const total = ref<number | null>(null)
const newPending = computed(() => pending.rows.filter((p) => p.status === 'NEW'))
const pendingShown = computed(() => (showIgnored.value ? pending.rows : newPending.value))

// ---------------- 抽屉 ----------------
const listRef = ref<InstanceType<typeof DauListPane>>()
const drawerVisible = ref(false)
const drawerId = ref<Id | null>(null)
const drawerTab = ref<DauDrawerTab>('info')

function openDrawer(dau: Dau, which: DauDrawerTab) {
  drawerId.value = dau.id
  drawerTab.value = which
  drawerVisible.value = true
}

// ---------------- 待激活 ----------------
const activateVisible = ref(false)
const activating = shallowRef<Activation | null>(null)

function openActivate(a: Activation) {
  activating.value = a
  activateVisible.value = true
}

function onActivated() {
  void activations.load()
  listRef.value?.reload()
}

async function ignoreActivation(a: Activation) {
  if (
    await confirmAction(t('ledger.activation.confirmIgnore', { sn: a.hwSn ?? a.remoteAddr ?? '' }), () =>
      activationApi.ignore(a.id),
    )
  )
    void activations.load()
}

// ---------------- 未登记 ----------------
const registerVisible = ref(false)
const registering = shallowRef<PendingDevice | null>(null)
const frameVisible = ref(false)
const frameText = ref('')

function openRegister(p: PendingDevice) {
  registering.value = p
  registerVisible.value = true
}

function onRegistered() {
  void pending.load()
  listRef.value?.reload()
}

async function ignorePending(p: PendingDevice) {
  if (
    await confirmAction(t('ledger.pending.confirmIgnore', { mn: p.mn ?? '' }), () =>
      pendingDeviceApi.ignore(p.id),
    )
  )
    void pending.load()
}

function showFrame(p: PendingDevice) {
  frameText.value = p.lastFrame ?? ''
  frameVisible.value = true
}

/** 未登记设备的版本、ST、CN 从最近一帧里看 */
function frameInfo(p: PendingDevice) {
  if (!p.lastFrame) return null
  const f = parseFrame(p.lastFrame)
  return f.error
    ? null
    : { version: f.version === 'unknown' ? null : f.version, st: f.header.ST, cn: f.header.CN }
}

const stName = (st?: string) => (st && te(`hj212.st.${st}`) ? t(`hj212.st.${st}`) : '')
</script>

<template>
  <div class="eh-page">
    <div class="eh-card eh-table-card dau-card">
      <el-tabs v-model="tab" class="dau-tabs">
        <el-tab-pane name="all">
          <template #label>
            {{ t('ledger.dau.tabAll') }}
            <span v-if="total != null" class="muted tab-count">{{ total }}</span>
          </template>
        </el-tab-pane>
        <el-tab-pane v-if="canSeePending" name="activation">
          <template #label>
            {{ t('ledger.dau.tabActivation') }}
            <el-badge v-if="activations.rows.length" :value="activations.rows.length" class="tab-badge" />
          </template>
        </el-tab-pane>
        <el-tab-pane v-if="canSeePending" name="unknown">
          <template #label>
            {{ t('ledger.dau.tabUnknown') }}
            <el-badge v-if="newPending.length" :value="newPending.length" class="tab-badge" />
          </template>
        </el-tab-pane>
      </el-tabs>

      <DauListPane
        v-show="tab === 'all'"
        ref="listRef"
        :selected-id="drawerVisible ? drawerId : null"
        @open="openDrawer"
        @total="(n) => (total = n)"
      />

      <div v-if="tab === 'activation'" class="pane">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          class="pane-alert"
          :title="t('ledger.activation.intro')"
        />
        <el-table v-loading="activations.loading" :data="activations.rows" row-key="id">
          <el-table-column :label="t('ledger.dau.hwSn')" min-width="140">
            <template #default="{ row }">
              <b class="mono">{{ row.hwSn || '—' }}</b>
            </template>
          </el-table-column>
          <el-table-column label="CPUID" min-width="150">
            <template #default="{ row }">
              <span class="mono">{{ row.cpuid || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="MAC" width="150">
            <template #default="{ row }">
              <span class="mono">{{ row.mac || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.dau.remoteAddr')" min-width="170">
            <template #default="{ row }">
              <span class="mono">{{ formatAddr(row.remoteAddr) }}</span>
              <el-tooltip v-if="row.conflict" :content="t('ledger.activation.conflictShort')" placement="top">
                <el-tag size="small" type="danger" class="ml-6">{{ t('ledger.activation.conflict') }}</el-tag>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.dau.version')" width="70">
            <template #default="{ row }"><VersionTag :version="row.protocolVersion || '2025'" /></template>
          </el-table-column>
          <el-table-column :label="t('ledger.activation.firstSeen')" width="160">
            <template #default="{ row }">
              <span class="mono">{{ formatTime(row.firstSeen) }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.activation.lastSeen')" width="160">
            <template #default="{ row }">
              <span class="mono">{{ formatTime(row.lastSeen) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            :label="t('ledger.activation.frameCount')"
            width="80"
            align="right"
            prop="frameCount"
          />
          <el-table-column :label="t('common.label.actions')" width="170" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="can('dau:activate')"
                type="primary"
                size="small"
                @click="openActivate(row as Activation)"
              >
                {{ t('ledger.activation.verify') }}
              </el-button>
              <el-button
                v-if="can('dau:activate')"
                link
                type="primary"
                @click="ignoreActivation(row as Activation)"
              >
                {{ t('ledger.activation.ignore') }}
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <span class="muted">{{ t('ledger.activation.empty') }}</span>
          </template>
        </el-table>
      </div>

      <div v-if="tab === 'unknown'" class="pane">
        <div class="pane-bar">
          <span class="muted">{{ t('ledger.pending.intro') }}</span>
          <el-checkbox v-model="showIgnored" class="query-right">
            {{ t('ledger.pending.showAll') }}
          </el-checkbox>
        </div>
        <el-table v-loading="pending.loading" :data="pendingShown" row-key="id">
          <el-table-column :label="t('ledger.dau.mn')" min-width="210">
            <template #default="{ row }">
              <b class="mono">{{ row.mn || '—' }}</b>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.pending.detectedVersion')" width="90">
            <template #default="{ row }">
              <VersionTag :version="frameInfo(row as PendingDevice)?.version ?? null" />
            </template>
          </el-table-column>
          <el-table-column label="ST" min-width="150">
            <template #default="{ row }">
              <template v-if="frameInfo(row as PendingDevice)?.st">
                {{ frameInfo(row as PendingDevice)?.st }}
                <span class="muted st-name">{{ stName(frameInfo(row as PendingDevice)?.st) }}</span>
              </template>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.pending.lastCn')" width="80">
            <template #default="{ row }">
              <span class="mono">{{ frameInfo(row as PendingDevice)?.cn ?? '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.dau.remoteAddr')" min-width="160">
            <template #default="{ row }">
              <span class="mono">{{ formatAddr(row.remoteAddr) }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.activation.firstSeen')" width="120">
            <template #default="{ row }">
              <span class="mono">{{ formatTime(row.firstSeen, 'MM-DD HH:mm') }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('ledger.activation.lastSeen')" width="120">
            <template #default="{ row }">
              <span class="mono">{{ formatTime(row.lastSeen, 'MM-DD HH:mm') }}</span>
            </template>
          </el-table-column>
          <el-table-column
            :label="t('ledger.activation.frameCount')"
            width="80"
            align="right"
            prop="frameCount"
          />
          <el-table-column :label="t('ledger.pending.lastFrame')" width="90">
            <template #default="{ row }">
              <el-button v-if="row.lastFrame" link type="primary" @click="showFrame(row as PendingDevice)">
                {{ t('common.action.detail') }}
              </el-button>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('common.label.status')" width="90">
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="row.status === 'NEW' ? 'warning' : row.status === 'REGISTERED' ? 'success' : 'info'"
              >
                {{ row.status ? t(`ledger.pending.status.${row.status}`) : '' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column :label="t('common.label.actions')" width="170" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 'NEW' && can('dau:activate')">
                <el-button type="primary" size="small" @click="openRegister(row as PendingDevice)">
                  {{ t('ledger.pending.register') }}
                </el-button>
                <el-button link type="primary" @click="ignorePending(row as PendingDevice)">
                  {{ t('ledger.activation.ignore') }}
                </el-button>
              </template>
            </template>
          </el-table-column>
          <template #empty>
            <span class="muted">{{ t('ledger.pending.empty') }}</span>
          </template>
        </el-table>
      </div>
    </div>

    <DauDrawer v-model="drawerVisible" :dau-id="drawerId" :tab="drawerTab" @changed="listRef?.reload()" />
    <ActivateDialog
      v-model="activateVisible"
      :activation="activating"
      :all="activations.rows"
      @done="onActivated"
    />
    <RegisterDialog v-model="registerVisible" :device="registering" @done="onRegistered" />
    <el-dialog v-model="frameVisible" :title="t('ledger.pending.lastFrame')" width="860px">
      <FrameView :frame="frameText" detail stripped />
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.dau-card {
  padding-top: 4px;
}

.dau-tabs {
  :deep(.el-tabs__header) {
    margin-bottom: 12px;
  }

  :deep(.el-tabs__content) {
    display: none;
  }
}

.tab-count {
  margin-left: 4px;
  font-size: 12px;
}

.tab-badge {
  margin-left: 4px;

  :deep(.el-badge__content) {
    position: static;
    transform: none;
  }
}

.pane {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.pane-alert {
  margin-bottom: 12px;
}

.pane-bar {
  display: flex;
  align-items: center;
  margin-bottom: 12px;
  font-size: 13px;
}

.query-right {
  margin-left: auto;
}

.st-name {
  margin-left: 4px;
  font-size: 12px;
}
</style>
