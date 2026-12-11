<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { dataApi } from '@/api/data'
import { dauApi } from '@/api/ledger'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { LatestFactor, LatestSite, SeriesPoint } from '@/types/data'
import type { Dau, DauState, RecentFrame } from '@/types/ledger'
import { formatAddr, formatTime } from '@/utils/format'
import FactorValue from '@/components/data/FactorValue.vue'
import FlagBadge from '@/components/data/FlagBadge.vue'
import SeriesChart from '@/components/data/SeriesChart.vue'
import FrameView from '@/components/hj212/FrameView.vue'
import SiteOpenAlarms from './SiteOpenAlarms.vue'

/**
 * 站点详情「实时」页签：各因子最新值（超限标红、标记、限值）和最近 1 小时实时曲线小图；
 * 最近一条实时报文（有报文查看权限时）；右边是设备影子（连接、开机、时钟偏差、间隔、最近数据时间）。
 * 最新值随详情页 10 秒刷新，小图每分钟刷新一次。
 */
const props = defineProps<{
  siteId: Id
  latest: LatestSite | null
  dau: Dau | null
  state: DauState | null
  version: string | null
}>()
const { t } = useI18n()
const { can } = usePermission()
const factorStore = useFactorStore()

const factors = computed(() => props.latest?.factors ?? [])
const sparks = shallowRef<Record<string, SeriesPoint[]>>({})
const lastFrame = shallowRef<RecentFrame | null>(null)

async function loadSparks() {
  const id = props.siteId
  const codes = [...new Set(factors.value.map((f) => f.factorCode))]
  if (!codes.length) return
  const end = dayjs()
  const begin = end.subtract(1, 'hour')
  const results = await Promise.all(
    codes.map((code) =>
      dataApi
        .series({
          siteId: id,
          factorCode: code,
          period: 'RTD',
          begin: begin.toISOString(),
          end: end.toISOString(),
        })
        .then((r) => [code, r.points] as const)
        .catch(() => [code, [] as SeriesPoint[]] as const),
    ),
  )
  if (id === props.siteId) sparks.value = Object.fromEntries(results)
}

async function loadFrame() {
  const id = props.dau?.id
  if (!id || !can('raw:view')) {
    lastFrame.value = null
    return
  }
  const frames = await dauApi.frames(id, 60).catch(() => [] as RecentFrame[])
  if (id !== props.dau?.id) return
  lastFrame.value = frames.find((f) => f.direction === 'UP' && f.cn === '2011') ?? null
}

useInterval(() => {
  void loadSparks()
  void loadFrame()
}, 60_000)
watch(
  // 拼成字符串比较：最新值每 10 秒刷新一次，因子没变时不重新拉曲线
  () => `${props.siteId}|${props.dau?.id ?? ''}|${factors.value.map((f) => f.factorCode).join(',')}`,
  () => {
    void loadSparks()
    void loadFrame()
  },
  { immediate: true },
)

const nameOf = (f: LatestFactor) => f.name || factorStore.nameOf(f.factorCode) || f.factorCode

function limitText(f: LatestFactor): string {
  if (f.upperLimit != null && f.lowerLimit != null)
    return t('monitor.value.limitRange', { lo: f.lowerLimit, up: f.upperLimit })
  if (f.upperLimit != null) return t('monitor.value.limitUpper', { n: f.upperLimit })
  if (f.lowerLimit != null) return t('monitor.value.limitLower', { n: f.lowerLimit })
  return t('monitor.value.noLimit')
}

const sparkSeries = (f: LatestFactor) => [
  {
    code: f.factorCode,
    name: nameOf(f),
    unit: f.unit,
    upperLimit: f.upperLimit,
    lowerLimit: f.lowerLimit,
    points: sparks.value[f.factorCode] ?? [],
  },
]

const clockOffset = computed(() => {
  const ms = props.state?.clockOffsetMs
  if (ms == null) return '—'
  const s = ms / 1000
  return t('monitor.shadow.seconds', { n: `${s > 0 ? '+' : ''}${s.toFixed(1)}` })
})
const intervals = computed(() => {
  const d = props.dau
  if (!d || (d.rtdInterval == null && d.minInterval == null)) return '—'
  return t('monitor.shadow.intervalValue', { rtd: d.rtdInterval ?? '—', min: d.minInterval ?? '—' })
})
const timeoutRetries = computed(() => {
  const d = props.dau
  if (!d || (d.timeoutSec == null && d.retries == null)) return '—'
  return t('monitor.shadow.timeoutValue', { timeout: d.timeoutSec ?? '—', retries: d.retries ?? '—' })
})
</script>

<template>
  <div class="srt">
    <div class="srt__main">
      <SiteOpenAlarms v-if="can('alarm:view')" :site-id="siteId" />
      <div v-if="factors.length" class="srt__tiles">
        <div
          v-for="f in factors"
          :key="`${f.dauId}-${f.factorCode}`"
          :class="['tile', { over: f.overLimit }]"
        >
          <div class="tile__h">
            <span class="ellipsis" :title="nameOf(f)">{{ nameOf(f) }}</span>
            <span class="tile__code">{{ f.factorCode }}</span>
            <FlagBadge
              :flag="f.flag"
              :version="version"
              :wide="!!f.flag && f.flag !== 'N'"
              class="tile__flag"
            />
          </div>
          <div class="tile__v">
            <FactorValue
              :value="f.value"
              :code="f.factorCode"
              :flag="f.flag"
              :over="f.overLimit"
              :version="version"
              :upper-limit="f.upperLimit"
              :lower-limit="f.lowerLimit"
              :unit="f.unit"
              show-unit
              show-flag="never"
              size="large"
            />
          </div>
          <div v-if="f.zsValue != null" class="muted tile__zs">
            {{ t('monitor.value.zs') }}
            <FactorValue :value="f.zsValue" :code="f.factorCode" size="small" show-flag="never" />
            <span v-if="f.limitType === 'ZS'" class="tile__zs-tag">{{ t('monitor.value.zsLimit') }}</span>
          </div>
          <div class="tile__lmt">
            <span>{{ limitText(f) }}</span>
            <span v-if="f.overLimit" class="text-danger">{{ t('monitor.value.over') }}</span>
          </div>
          <div class="tile__spark">
            <SeriesChart :series="sparkSeries(f)" period="RTD" compact />
          </div>
        </div>
      </div>
      <el-empty v-else :description="t('monitor.realtime.noFactors')" :image-size="64" />
      <div class="muted srt__note">
        {{ t('monitor.site.rtNote', { time: formatTime(latest?.lastDataAt) }) }}
      </div>

      <template v-if="lastFrame">
        <div class="srt__section">
          {{ t('monitor.site.lastFrame') }}
          <span class="muted srt__section-sub">
            {{ lastFrame.decrypted ? t('ledger.frame.decrypted') : formatTime(lastFrame.time) }}
          </span>
        </div>
        <FrameView
          :frame="lastFrame.frame"
          :decrypted="lastFrame.decrypted"
          :decrypt-failed="lastFrame.decryptFailed"
          :crc-ok="lastFrame.crcOk"
          stripped
        />
      </template>
    </div>

    <div class="srt__shadow">
      <div class="srt__shadow-t">{{ t('monitor.shadow.title') }}</div>
      <div class="kv">
        <span>{{ t('monitor.shadow.connection') }}</span>
        <span class="mono">
          {{ state?.online ? formatAddr(state.remoteAddr) : t('common.state.offline') }}
          <template v-if="state?.connections && state.connections > 1">×{{ state.connections }}</template>
        </span>
      </div>
      <div class="kv">
        <span>{{ t('ledger.dau.connectedAt') }}</span>
        <span class="mono">{{ formatTime(state?.connectedAt) }}</span>
      </div>
      <div class="kv">
        <span>{{ t('monitor.shadow.bootTime') }}</span>
        <span class="mono">{{ formatTime(state?.bootTime) }}</span>
      </div>
      <div class="kv">
        <span>{{ t('monitor.shadow.clockOffset') }}</span>
        <span>{{ clockOffset }}</span>
      </div>
      <div class="kv">
        <span>{{ t('monitor.shadow.intervals') }}</span>
        <span>{{ intervals }}</span>
      </div>
      <div class="kv">
        <span>{{ t('monitor.shadow.timeoutRetries') }}</span>
        <span>{{ timeoutRetries }}</span>
      </div>
      <div class="kv">
        <span>{{ t('ledger.dau.lastRtd') }}</span>
        <span class="mono">{{ formatTime(state?.lastRtdAt, 'MM-DD HH:mm:ss') }}</span>
      </div>
      <div class="kv">
        <span>{{ t('ledger.dau.lastMinute') }}</span>
        <span class="mono">{{ formatTime(state?.lastMinuteAt, 'MM-DD HH:mm') }}</span>
      </div>
      <div class="kv">
        <span>{{ t('ledger.dau.lastHour') }}</span>
        <span class="mono">{{ formatTime(state?.lastHourAt, 'MM-DD HH:mm') }}</span>
      </div>
      <div class="kv">
        <span>{{ t('ledger.dau.lastDay') }}</span>
        <span class="mono">{{ formatTime(state?.lastDayAt, 'YYYY-MM-DD') }}</span>
      </div>
      <div v-if="state?.decryptFailed" class="kv">
        <span>{{ t('monitor.shadow.decrypt') }}</span>
        <span class="text-danger">
          {{ t('monitor.shadow.decryptFailed', { time: formatTime(state.decryptFailedAt, 'HH:mm:ss') }) }}
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.srt {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 14px;
}

.srt__tiles {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 10px;
}

.tile {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px 6px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &.over {
    background: var(--el-color-danger-light-9);
    border-color: var(--el-color-danger-light-5);
  }
}

.tile__h {
  display: flex;
  gap: 6px;
  align-items: center;
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.tile__code {
  font-family: var(--eh-mono);
  font-size: 11px;
  color: var(--el-text-color-placeholder);
}

.tile__flag {
  margin-left: auto;
}

.tile__zs {
  display: flex;
  gap: 4px;
  align-items: baseline;
  font-size: 12px;
}

.tile__zs-tag {
  padding: 0 4px;
  font-size: 11px;
  background: var(--el-fill-color);
  border-radius: 3px;
}

.tile__lmt {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.tile__spark {
  height: 36px;
}

.srt__note {
  margin-top: 10px;
  font-size: 12.5px;
}

.srt__section {
  margin: 16px 0 8px;
  font-weight: 600;
}

.srt__section-sub {
  margin-left: 6px;
  font-size: 12.5px;
  font-weight: 400;
}

.srt__shadow {
  align-self: start;
  padding: 12px 14px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;
}

.srt__shadow-t {
  margin-bottom: 6px;
  font-weight: 600;
}

.kv {
  display: flex;
  gap: 8px;
  justify-content: space-between;
  padding: 7px 0;
  font-size: 13px;
  border-bottom: 1px dashed var(--el-border-color-extra-light);

  > span:first-child {
    flex: none;
    color: var(--el-text-color-secondary);
  }

  > span:last-child {
    text-align: right;
    word-break: break-all;
  }

  &:last-child {
    border-bottom: 0;
  }
}

@media (max-width: 1100px) {
  .srt {
    grid-template-columns: 1fr;
  }
}
</style>
