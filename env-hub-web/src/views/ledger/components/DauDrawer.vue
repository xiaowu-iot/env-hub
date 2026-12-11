<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dauApi } from '@/api/ledger'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { Dau, DauDrawerTab, DauState } from '@/types/ledger'
import { formatAddr, formatRelative, formatTime } from '@/utils/format'
import VersionTag from '@/components/ledger/VersionTag.vue'
import DauKeyPanel from './DauKeyPanel.vue'
import DauFramePanel from './DauFramePanel.vue'
import DauCommandPanel from './DauCommandPanel.vue'
import DiagnoseDialog from '@/components/ai/DiagnoseDialog.vue'
import { useAiAvailable } from '@/composables/useAiAvailable'

/** 数采仪详情抽屉：基本信息、密钥、最近报文、命令记录 */
const props = defineProps<{ dauId: Id | null; tab?: DauDrawerTab }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ changed: [] }>()
const { t, te } = useI18n()
const { can } = usePermission()

const dau = shallowRef<Dau | null>(null)
const state = shallowRef<DauState | null>(null)
const active = ref<DauDrawerTab>('info')
const loading = ref(false)

async function load() {
  if (!props.dauId) return
  loading.value = !dau.value || dau.value.id !== props.dauId
  try {
    dau.value = await dauApi.get(props.dauId)
  } catch {
    dau.value = null
  } finally {
    loading.value = false
  }
  state.value = await dauApi.state(props.dauId).catch(() => null)
}

watch(
  () => [visible.value, props.dauId, props.tab] as const,
  ([v]) => {
    if (!v) return
    active.value = props.tab ?? 'info'
    void load()
  },
  { immediate: true },
)

const online = computed(() => state.value?.online ?? dau.value?.online ?? false)
const stLabel = (st: string | null | undefined) =>
  st ? `${st} ${te(`hj212.st.${st}`) ? t(`hj212.st.${st}`) : ''}` : t('ledger.dau.stInheritShort')

// 接入诊断：AI 开着且有 ai:use 时显示
const aiAvailable = useAiAvailable()
const diagnoseOpen = ref(false)

function onKeyChanged() {
  void load()
  emit('changed')
}
</script>

<template>
  <el-drawer v-model="visible" size="760px" :destroy-on-close="false" class="dau-drawer">
    <template #header>
      <div class="drawer-head">
        <el-icon><Cpu /></el-icon>
        <span class="mono">{{ dau?.mn || t('ledger.dau.noMn') }}</span>
        <VersionTag v-if="dau" :version="dau.protocolVersion" :detected="dau.detectedVersion" />
        <el-tag v-if="dau" size="small" :type="online ? 'success' : 'info'">
          {{ online ? t('common.state.online') : t('common.state.offline') }}
        </el-tag>
        <el-tag v-if="dau?.status && dau.status !== 'ACTIVE'" size="small" type="warning">
          {{ t(`ledger.dauStatus.${dau.status}`) }}
        </el-tag>
        <span class="muted site-name">{{ dau?.siteName }}</span>
        <el-button
          v-if="aiAvailable && dau"
          size="small"
          type="primary"
          plain
          class="diagnose-btn"
          @click="diagnoseOpen = true"
        >
          <el-icon><MagicStick /></el-icon>
          {{ t('ledger.dau.diagnose') }}
        </el-button>
      </div>
    </template>
    <div v-loading="loading" class="drawer-body">
      <el-tabs v-if="dau" v-model="active">
        <el-tab-pane :label="t('ledger.dau.tabInfo')" name="info">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item :label="t('ledger.dau.site')">
              {{ dau.siteName ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.mn')">
              <span class="mono">{{ dau.mn || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.version')">
              {{ t(`ledger.version.${dau.protocolVersion}`) }}
              <span v-if="dau.protocolVersion === 'AUTO' && dau.detectedVersion" class="muted">
                → {{ dau.detectedVersion }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.encrypt')">
              {{ t(`ledger.encrypt.${dau.encryptMode}`) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.st')">{{ stLabel(dau.st) }}</el-descriptions-item>
            <el-descriptions-item :label="t('common.label.status')">
              {{ t(`ledger.dauStatus.${dau.status}`) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.commType')">
              {{ dau.commType || '—' }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.timeoutRetries')">
              {{
                dau.timeoutSec == null && dau.retries == null
                  ? '—'
                  : `${dau.timeoutSec ?? '—'} / ${dau.retries ?? '—'}`
              }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.rtdInterval')">
              {{ dau.rtdInterval ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.minInterval')">
              {{ dau.minInterval ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.hwSn')">
              <span class="mono">{{ dau.hwSn || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="CPUID">
              <span class="mono">{{ dau.cpuid || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="MAC">
              <span class="mono">{{ dau.mac || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.key.fingerprint')">
              <span class="mono">{{ dau.keyFingerprint || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.activatedAt')">
              {{ formatTime(dau.activatedAt) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('common.label.createdAt')">
              {{ formatTime(dau.createdAt) }}
              <el-tag v-if="dau.autoCreated" size="small" type="info" class="ml-6">
                {{ t('ledger.dau.autoCreated') }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item v-if="dau.remark" :label="t('common.label.remark')" :span="2">
              {{ dau.remark }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="section-title">{{ t('ledger.dau.stateTitle') }}</div>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item :label="t('ledger.dau.online')">
              <span :class="['status-dot', online ? 'online' : 'offline']" />
              {{ online ? t('common.state.online') : t('common.state.offline') }}
              <span v-if="state?.connections && state.connections > 1" class="muted ml-6">
                {{ t('ledger.dau.connections', { n: state.connections }, state.connections) }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.lastSeen')">
              {{ formatTime(state?.lastSeen ?? dau.lastSeen) }}
              <span class="muted">{{ formatRelative(state?.lastSeen ?? dau.lastSeen) }}</span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.remoteAddr')">
              <span class="mono">{{ formatAddr(state?.remoteAddr ?? dau.remoteAddr) }}</span>
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.connectedAt')">
              {{ formatTime(state?.connectedAt) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.bootTime')">
              {{ formatTime(state?.bootTime) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.detectedVersion')">
              {{ state?.protocolVersion ?? dau.detectedVersion ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.encrypted')">
              {{
                state?.encrypted == null
                  ? '—'
                  : state.encrypted
                    ? t('common.state.yes')
                    : t('common.state.no')
              }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.lastRtd')">
              {{ formatTime(state?.lastRtdAt) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.lastMinute')">
              {{ formatTime(state?.lastMinuteAt) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.lastHour')">
              {{ formatTime(state?.lastHourAt) }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('ledger.dau.lastDay')">
              {{ formatTime(state?.lastDayAt) }}
            </el-descriptions-item>
          </el-descriptions>
        </el-tab-pane>
        <el-tab-pane :label="t('ledger.dau.tabKey')" name="key">
          <DauKeyPanel v-if="active === 'key'" :dau="dau" @changed="onKeyChanged" />
        </el-tab-pane>
        <el-tab-pane v-if="can('raw:view')" :label="t('ledger.dau.tabFrames')" name="frames" lazy>
          <DauFramePanel :dau-id="dau.id" :active="visible && active === 'frames'" />
        </el-tab-pane>
        <el-tab-pane v-if="can('command:view')" :label="t('ledger.dau.tabCommands')" name="commands" lazy>
          <DauCommandPanel :dau-id="dau.id" />
        </el-tab-pane>
      </el-tabs>
    </div>
    <DiagnoseDialog
      v-if="aiAvailable"
      v-model="diagnoseOpen"
      :dau-id="dau?.id ?? null"
      :title="dau ? dau.mn || dau.siteName : null"
    />
  </el-drawer>
</template>

<style scoped lang="scss">
.drawer-head {
  display: flex;
  gap: 8px;
  align-items: center;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.site-name {
  overflow: hidden;
  font-size: 13px;
  font-weight: 400;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.diagnose-btn {
  flex: none;
  margin-left: auto;
  font-weight: 400;
}

.drawer-body {
  min-height: 200px;
}

.section-title {
  margin: 16px 0 10px;
  font-weight: 600;
}
</style>
