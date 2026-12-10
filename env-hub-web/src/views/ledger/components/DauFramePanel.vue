<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dauApi } from '@/api/ledger'
import { useInterval } from '@/composables/useInterval'
import type { Id } from '@/types/common'
import type { FrameDirection, RecentFrame } from '@/types/ledger'
import { formatTime } from '@/utils/format'
import FrameView from '@/components/hj212/FrameView.vue'

/**
 * 最近报文：接入层内存里每台数采仪最近 N 帧（上下行），点开逐段解析。M1 没有 WebSocket，3 秒轮询一次。
 */
const props = defineProps<{ dauId: Id; active?: boolean }>()
const { t, te } = useI18n()

const LIMIT = 200
const frames = shallowRef<RecentFrame[]>([])
const loading = ref(false)
const live = ref(true)
const cn = ref('')
const direction = ref<FrameDirection | ''>('')
/** 清空：只是界面上不显示这个时间之前的 */
const clearedAt = ref(0)

async function load() {
  if (!props.dauId) return
  loading.value = frames.value.length === 0
  try {
    frames.value = await dauApi.frames(props.dauId, LIMIT)
  } catch {
    // 接入层没开或设备没报文时为空
  } finally {
    loading.value = false
  }
}

useInterval(() => {
  if (live.value && props.active !== false) void load()
}, 3000)

watch(
  () => props.dauId,
  () => {
    frames.value = []
    clearedAt.value = 0
    void load()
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
const rowKey = (f: RecentFrame) => `${f.time}|${f.direction}|${f.frame.length}|${f.frame.slice(-8)}`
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
        style="width: 150px"
      >
        <el-option v-for="c in cnOptions" :key="c" :label="`${c} ${cnName(c)}`" :value="c" />
      </el-select>
      <el-select
        v-model="direction"
        size="small"
        clearable
        :placeholder="t('ledger.frame.allDirection')"
        style="width: 110px"
      >
        <el-option value="UP" :label="t('ledger.frame.up')" />
        <el-option value="DOWN" :label="t('ledger.frame.down')" />
      </el-select>
      <span class="muted frame-note">{{ t('ledger.frame.note', { n: LIMIT }) }}</span>
    </div>
    <el-table v-loading="loading" :data="shown" :row-key="rowKey" size="small">
      <el-table-column type="expand" width="28">
        <template #default="{ row }">
          <div class="frame-expand">
            <el-alert
              v-if="row.decrypted"
              type="success"
              :closable="false"
              show-icon
              :title="t('ledger.frame.decrypted')"
              class="frame-alert"
            />
            <FrameView :frame="row.frame" :decrypted="row.decrypted" :crc-ok="row.crcOk" detail />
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
      <el-table-column label="CN" width="150">
        <template #default="{ row }">
          <span class="mono">{{ row.cn ?? '—' }}</span>
          <span class="muted cn-name">{{ cnName(row.cn) }}</span>
          <el-icon v-if="row.decrypted" class="ml-6" :title="t('ledger.frame.decrypted')"><Lock /></el-icon>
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
      <template #empty>
        <span class="muted">{{ t('ledger.frame.empty') }}</span>
      </template>
    </el-table>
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
</style>
