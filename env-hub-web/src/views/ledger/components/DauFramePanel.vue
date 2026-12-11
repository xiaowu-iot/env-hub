<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { ApiError } from '@/api/http'
import { captureApi, dauApi } from '@/api/ledger'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { FrameDirection, RawCapture, RecentFrame } from '@/types/ledger'
import { formatTime } from '@/utils/format'
import FrameView from '@/components/hj212/FrameView.vue'
import ExplainFrameDialog from '@/components/ai/ExplainFrameDialog.vue'
import { useAiAvailable } from '@/composables/useAiAvailable'

/**
 * 最近报文：接入层内存里每台数采仪最近 N 帧（上下行），点开逐段解析。M1 没有 WebSocket，3 秒轮询一次。
 * 也可以切到临时抓包：报文存库 24 小时，抓包进行中同样轮询。
 */
const props = defineProps<{ dauId: Id; active?: boolean }>()
const { t, te } = useI18n()
const { can } = usePermission()

const LIMIT = 200
const frames = shallowRef<RecentFrame[]>([])
const loading = ref(false)
const live = ref(true)
const cn = ref('')
const direction = ref<FrameDirection | ''>('')
/** 清空：只是界面上不显示这个时间之前的 */
const clearedAt = ref(0)
/** 报文来源：'' 是内存里的最近报文，否则是抓包 ID */
const LIVE = 'live'
const source = ref<Id>(LIVE)
const fromCapture = computed(() => source.value !== LIVE)
const captures = shallowRef<RawCapture[]>([])
const capturing = ref(false)
const currentCapture = computed(() => captures.value.find((c) => c.id === source.value))

async function loadCaptures() {
  if (!can('raw:view')) return
  captures.value = await captureApi.list(props.dauId).catch(() => [])
}

async function startCapture() {
  capturing.value = true
  try {
    const id = await captureApi.start(props.dauId)
    ElMessage.success(t('ledger.frame.captureStarted'))
    await loadCaptures()
    source.value = String(id)
  } catch (e) {
    // 请求层已提示；已有进行中的任务（409）时切过去看那个任务
    if (e instanceof ApiError && e.status === 409) {
      await loadCaptures()
      const running = captures.value.find((c) => c.active)
      if (running) source.value = String(running.id)
    }
  } finally {
    capturing.value = false
  }
}

/** 抓包现在也是新的在前；按时间再排一次，兼容旧的正序 */
const newestFirst = (list: RecentFrame[]) => [...list].sort((a, b) => Date.parse(b.time) - Date.parse(a.time))

async function load() {
  if (!props.dauId) return
  loading.value = frames.value.length === 0
  try {
    frames.value = fromCapture.value
      ? newestFirst(await captureApi.frames(source.value))
      : await dauApi.frames(props.dauId, LIMIT)
  } catch {
    // 接入层没开或设备没报文时为空
  } finally {
    loading.value = false
  }
}

useInterval(() => {
  if (!live.value || props.active === false) return
  // 抓包结束后内容不再变，不用一直刷
  if (fromCapture.value && currentCapture.value && !currentCapture.value.active) return
  void load()
  if (fromCapture.value) void loadCaptures()
}, 3000)

watch(source, () => {
  frames.value = []
  clearedAt.value = 0
  void load()
})

watch(
  () => props.dauId,
  () => {
    frames.value = []
    clearedAt.value = 0
    source.value = LIVE
    void load()
    void loadCaptures()
  },
  { immediate: true },
)

const cnOptions = computed(() =>
  [...new Set(frames.value.map((f) => f.cn).filter(Boolean) as string[])].sort(),
)
const shown = computed(() =>
  frames.value.filter(
    (f) =>
      (!cn.value || f.cn === cn.value) &&
      (!direction.value || f.direction === direction.value) &&
      (!clearedAt.value || Date.parse(f.time) > clearedAt.value),
  ),
)

const cnName = (code: string | null) => (code && te(`hj212.cn.${code}`) ? t(`hj212.cn.${code}`) : '')
/** 未通过鉴权的连接上的帧：灰显，只作参考 */
const unauthCount = computed(() => shown.value.filter((f) => f.authenticated === false).length)
const rowClass = ({ row }: { row: RecentFrame }) => (row.authenticated === false ? 'frame-unauth' : '')
const rowKey = (f: RecentFrame) => `${f.time}|${f.direction}|${f.frame.length}|${f.frame.slice(-8)}`

// 每帧的「解读」：AI 开着且有 ai:use 时显示
const aiAvailable = useAiAvailable()
const explainOpen = ref(false)
const explainFrame = ref('')
function explain(f: RecentFrame) {
  // 接入层拆包时去掉了包尾，补回来，免得解读把「缺包尾」当成问题
  explainFrame.value = /\r?\n$/.test(f.frame) ? f.frame : `${f.frame}\r\n`
  explainOpen.value = true
}
</script>

<template>
  <div class="frame-panel">
    <div class="frame-bar">
      <el-switch v-model="live" size="small" :active-text="t('ledger.frame.live')" />
      <el-button size="small" @click="clearedAt = Date.now()">{{ t('ledger.frame.clear') }}</el-button>
      <el-select
        v-model="cn"
        size="small"
        clearable
        :placeholder="t('ledger.frame.allCn')"
        style="width: 130px"
      >
        <el-option v-for="c in cnOptions" :key="c" :label="`${c} ${cnName(c)}`" :value="c" />
      </el-select>
      <el-select
        v-model="direction"
        size="small"
        clearable
        :placeholder="t('ledger.frame.allDirection')"
        style="width: 100px"
      >
        <el-option value="UP" :label="t('ledger.frame.up')" />
        <el-option value="DOWN" :label="t('ledger.frame.down')" />
      </el-select>
      <el-select
        v-model="source"
        size="small"
        style="width: 210px"
        @visible-change="(v: boolean) => v && loadCaptures()"
      >
        <el-option :value="LIVE" :label="t('ledger.frame.sourceLive')" />
        <el-option
          v-for="c in captures"
          :key="c.id"
          :value="c.id"
          :label="
            t('ledger.frame.sourceCapture', { time: formatTime(c.startedAt, 'MM-DD HH:mm'), n: c.frameCount })
          "
        />
      </el-select>
      <el-button
        v-if="can('raw:capture')"
        size="small"
        type="primary"
        plain
        :loading="capturing"
        @click="startCapture"
      >
        <el-icon><VideoPlay /></el-icon>
        {{ t('ledger.frame.capture') }}
      </el-button>
    </div>
    <div class="muted frame-note">
      <template v-if="!fromCapture">{{ t('ledger.frame.note', { n: LIMIT }) }}</template>
      <template v-else-if="currentCapture">
        {{
          t(currentCapture.active ? 'ledger.frame.captureActive' : 'ledger.frame.captureDone', {
            end: formatTime(currentCapture.endsAt, 'HH:mm:ss'),
            n: currentCapture.frameCount,
            max: currentCapture.maxFrames,
          })
        }}
      </template>
    </div>
    <el-alert
      v-if="unauthCount"
      type="warning"
      :closable="false"
      show-icon
      :title="t('ledger.frame.unauthNote', { n: unauthCount })"
      class="frame-alert"
    />
    <el-table v-loading="loading" :data="shown" :row-key="rowKey" :row-class-name="rowClass" size="small">
      <el-table-column type="expand" width="28">
        <template #default="{ row }">
          <div class="frame-expand">
            <el-alert
              v-if="row.authenticated === false"
              type="warning"
              :closable="false"
              show-icon
              :title="t('ledger.frame.unauth')"
              class="frame-alert"
            />
            <el-alert
              v-if="row.decrypted"
              type="success"
              :closable="false"
              show-icon
              :title="t('ledger.frame.decrypted')"
              class="frame-alert"
            />
            <FrameView
              :frame="row.frame"
              :decrypted="row.decrypted"
              :decrypt-failed="row.decryptFailed"
              :crc-ok="row.crcOk"
              detail
              stripped
            />
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.time')" width="104">
        <template #default="{ row }">
          <span class="mono">{{ formatTime(row.time, 'HH:mm:ss.SSS') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.frame.direction')" width="70">
        <template #default="{ row }">
          <span :class="['dir', row.direction === 'UP' ? 'dir-up' : 'dir-down']">
            {{ row.direction === 'UP' ? t('ledger.frame.upShort') : t('ledger.frame.downShort') }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="CN" width="190">
        <template #default="{ row }">
          <span class="mono">{{ row.cn ?? '—' }}</span>
          <span class="muted cn-name">{{ cnName(row.cn) }}</span>
          <el-icon v-if="row.decrypted" class="ml-6" :title="t('ledger.frame.decrypted')"><Lock /></el-icon>
          <el-icon
            v-if="row.decryptFailed"
            class="ml-6"
            color="var(--el-color-warning)"
            :title="t('hj212.detail.decryptFailed')"
          >
            <Warning />
          </el-icon>
          <el-tag
            v-if="row.authenticated === false"
            size="small"
            type="info"
            class="ml-6"
            :title="t('ledger.frame.unauth')"
          >
            {{ t('ledger.frame.unauthShort') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="CRC" width="52" align="center">
        <template #default="{ row }">
          <el-icon v-if="row.crcOk" color="var(--el-color-success)"><CircleCheck /></el-icon>
          <el-icon v-else color="var(--el-color-danger)"><CircleClose /></el-icon>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.frame.frame')" min-width="200">
        <template #default="{ row }">
          <span class="mono ellipsis frame-text">{{ row.frame }}</span>
        </template>
      </el-table-column>
      <el-table-column v-if="aiAvailable" width="64" align="center">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            size="small"
            :disabled="row.decryptFailed"
            @click.stop="explain(row as RecentFrame)"
          >
            {{ t('ledger.frame.explain') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('ledger.frame.empty') }}</span>
      </template>
    </el-table>
    <ExplainFrameDialog v-if="aiAvailable" v-model="explainOpen" :frame="explainFrame" />
  </div>
</template>

<style scoped lang="scss">
.frame-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-bottom: 10px;
}

.frame-note {
  margin: -4px 0 8px;
  font-size: 12px;
}

.frame-expand {
  padding: 4px 12px 8px 40px;
}

.frame-alert {
  margin-bottom: 8px;
}

.frame-text {
  display: block;
}

.cn-name {
  margin-left: 4px;
  font-size: 12px;
}

.dir {
  font-size: 12px;
  font-weight: 600;
}

.dir-up {
  color: var(--el-color-primary);
}

.dir-down {
  color: var(--el-color-success);
}

:deep(.frame-unauth > td.el-table__cell) {
  color: var(--el-text-color-placeholder);
  background: var(--el-fill-color-lighter);
}
</style>
