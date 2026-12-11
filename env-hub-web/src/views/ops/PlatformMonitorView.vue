<script setup lang="ts">
import { computed, onActivated, onDeactivated, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { platformMonitorApi } from '@/api/platformMonitor'
import { ApiError } from '@/api/http'
import type { LinkState, MonitorOverview, MonitorSample } from '@/types/platformMonitor'
import EChart from '@/components/chart/EChart.vue'
import type { ChartOption } from '@/components/chart/echarts'
import StatCard from '@/components/common/StatCard.vue'
import { formatBytes, formatDuration, formatNumber, formatTime } from '@/utils/format'
import { escapeHtml } from '@/utils/html'

/**
 * 平台监控：本节点的 CPU、内存、线程，数采仪连接和会话，推送积压，三方通信链路状态，以及最近一段时间的
 * 运行曲线。每 10 秒刷新一次（和后端采样周期一致），页面不在前台时暂停。
 */
const { t } = useI18n()
const overview = shallowRef<MonitorOverview>()
const samples = shallowRef<MonitorSample[]>([])
const error = ref('')
const range = ref(60)
const RANGES = [15, 60, 360, 1440]
let timer: ReturnType<typeof setInterval> | undefined

async function refresh() {
  try {
    const [o, s] = await Promise.all([platformMonitorApi.overview(), platformMonitorApi.series(range.value)])
    overview.value = o
    samples.value = s
    error.value = ''
  } catch (e) {
    error.value = t('platformMonitor.loadFailed', { message: e instanceof ApiError ? e.message : String(e) })
  }
}

function start() {
  stop()
  void refresh()
  timer = setInterval(refresh, 10_000)
}

function stop() {
  if (timer) clearInterval(timer)
  timer = undefined
}

onMounted(start)
onActivated(start)
onDeactivated(stop)
onUnmounted(stop)

const percent = (v: number | undefined) =>
  v == null || v < 0 ? t('platformMonitor.host.unavailable') : `${(v * 100).toFixed(1)}%`
const ratio = (used: number, total: number) =>
  total > 0 ? Math.min(100, Math.round((used / total) * 100)) : 0
const barColor = (p: number) => (p >= 90 ? '#dc2626' : p >= 75 ? '#f59e0b' : '#16a34a')

const o = computed(() => overview.value)
const totalSessions = computed(() =>
  Object.values(o.value?.traffic.sessions ?? {}).reduce((a, b) => a + b, 0),
)
const sessionsByVersion = computed(() =>
  Object.entries(o.value?.traffic.sessions ?? {})
    .map(([k, v]) => `${k} ${v}`)
    .join(' · '),
)

const STATE_TYPE: Record<LinkState, 'success' | 'warning' | 'danger' | 'info'> = {
  UP: 'success',
  DEGRADED: 'warning',
  DOWN: 'danger',
  STOPPED: 'info',
}
const linkSummary = computed(() => {
  const links = o.value?.links ?? []
  return t('platformMonitor.links.summary', {
    up: links.filter((l) => l.state === 'UP').length,
    bad: links.filter((l) => l.state === 'DOWN' || l.state === 'DEGRADED').length,
    stopped: links.filter((l) => l.state === 'STOPPED').length,
  })
})
const categoryLabel = (c: string) => {
  const key = `platformMonitor.category.${c}`
  const text = t(key)
  return text === key ? c : text
}

// ---------------- 曲线 ----------------

const xs = computed(() =>
  samples.value.map((s) => formatTime(s.t, range.value > 360 ? 'MM-DD HH:mm' : 'HH:mm:ss')),
)

function lineChart(
  series: { name: string; data: number[]; area?: boolean; yAxisIndex?: number }[],
  axis: ((v: number) => string)[],
): ChartOption {
  return {
    tooltip: {
      trigger: 'axis',
      valueFormatter: undefined,
      formatter: (params: unknown) => {
        const list = params as {
          axisValue: string
          marker: string
          seriesName: string
          value: number
          seriesIndex: number
        }[]
        if (!list.length) return ''
        const lines = list.map((p) => {
          const fmt = axis[series[p.seriesIndex]?.yAxisIndex ?? 0] ?? String
          return `${p.marker}${escapeHtml(p.seriesName)}: ${escapeHtml(fmt(p.value))}`
        })
        return [escapeHtml(list[0]!.axisValue), ...lines].join('<br/>')
      },
    },
    legend: { top: 0, right: 0, itemWidth: 14, itemHeight: 8, textStyle: { fontSize: 12 } },
    grid: { left: 8, right: axis.length > 1 ? 8 : 16, top: 30, bottom: 4, containLabel: true },
    xAxis: { type: 'category', data: xs.value, boundaryGap: false, axisLabel: { fontSize: 11 } },
    yAxis: axis.map((fmt) => ({
      type: 'value',
      min: 0,
      axisLabel: { fontSize: 11, formatter: (v: number) => fmt(v) },
      splitLine: { lineStyle: { opacity: 0.4 } },
    })),
    series: series.map((s) => ({
      name: s.name,
      type: 'line',
      data: s.data,
      yAxisIndex: s.yAxisIndex ?? 0,
      showSymbol: false,
      smooth: true,
      lineStyle: { width: 1.6 },
      areaStyle: s.area ? { opacity: 0.12 } : undefined,
    })),
  } as ChartOption
}

const pct = (v: number) => `${Math.round(v)}%`
const count = (v: number) => formatNumber(v, v < 10 ? 1 : 0)
const bytesPerSec = (v: number) => `${formatBytes(v)}/s`

const cpuMemoryOption = computed(() =>
  lineChart(
    [
      {
        name: t('platformMonitor.chart.cpuProcess'),
        data: samples.value.map((s) => Math.max(0, s.cpuProcess) * 100),
        area: true,
      },
      {
        name: t('platformMonitor.chart.cpuSystem'),
        data: samples.value.map((s) => Math.max(0, s.cpuSystem) * 100),
      },
      { name: t('platformMonitor.chart.heap'), data: samples.value.map((s) => s.heapUsed), yAxisIndex: 1 },
    ],
    [pct, (v) => formatBytes(v)],
  ),
)
const connectionsOption = computed(() =>
  lineChart(
    [
      {
        name: t('platformMonitor.stat.connections'),
        data: samples.value.map((s) => s.connections),
        area: true,
      },
      { name: t('platformMonitor.stat.sessions'), data: samples.value.map((s) => s.sessions) },
    ],
    [count],
  ),
)
const messagesOption = computed(() =>
  lineChart(
    [
      { name: t('platformMonitor.chart.in'), data: samples.value.map((s) => s.messagesIn), area: true },
      { name: t('platformMonitor.chart.out'), data: samples.value.map((s) => s.messagesOut) },
    ],
    [count],
  ),
)
const trafficOption = computed(() =>
  lineChart(
    [
      { name: t('platformMonitor.chart.in'), data: samples.value.map((s) => s.bytesIn), area: true },
      { name: t('platformMonitor.chart.out'), data: samples.value.map((s) => s.bytesOut) },
    ],
    [bytesPerSec],
  ),
)
const pushOption = computed(() =>
  lineChart(
    [
      { name: t('platformMonitor.chart.success'), data: samples.value.map((s) => s.pushed), area: true },
      { name: t('platformMonitor.chart.failed'), data: samples.value.map((s) => s.pushFailed) },
    ],
    [count],
  ),
)
const charts = computed(() => [
  { key: 'cpu', title: t('platformMonitor.chart.cpuMemory'), option: cpuMemoryOption.value },
  { key: 'conn', title: t('platformMonitor.chart.connections'), option: connectionsOption.value },
  { key: 'msg', title: t('platformMonitor.chart.messages'), option: messagesOption.value },
  { key: 'traffic', title: t('platformMonitor.chart.traffic'), option: trafficOption.value },
  { key: 'push', title: t('platformMonitor.chart.push'), option: pushOption.value },
])
</script>

<template>
  <div class="eh-page pm">
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <div class="pm__stats">
      <StatCard
        :label="t('platformMonitor.stat.cpu')"
        :value="o ? percent(o.host.processCpu) : undefined"
        :sub="o ? percent(o.host.systemCpu) : undefined"
        icon="Cpu"
        color="#2563eb"
      />
      <StatCard
        :label="t('platformMonitor.stat.heap')"
        :value="o ? formatBytes(o.jvm.heapUsed) : undefined"
        :sub="o ? `/ ${formatBytes(o.jvm.heapMax)}` : undefined"
        icon="Coin"
        color="#7c3aed"
      />
      <StatCard
        :label="t('platformMonitor.stat.threads')"
        :value="o?.jvm.threads"
        icon="Operation"
        color="#0891b2"
      />
      <StatCard
        :label="t('platformMonitor.stat.connections')"
        :value="o?.traffic.connections"
        icon="Connection"
        color="#16a34a"
      />
      <StatCard
        :label="t('platformMonitor.stat.sessions')"
        :value="o ? totalSessions : undefined"
        :sub="sessionsByVersion"
        icon="Monitor"
        color="#65a30d"
      />
      <StatCard
        :label="t('platformMonitor.stat.pushBacklog')"
        :value="o?.traffic.pushBacklog"
        icon="Promotion"
        :color="(o?.traffic.pushBacklog ?? 0) > 0 ? '#f59e0b' : '#64748b'"
      />
      <StatCard
        :label="t('platformMonitor.stat.uptime')"
        :value="o ? formatDuration(o.node.uptimeSeconds) : undefined"
        icon="Timer"
        color="#475569"
      />
    </div>

    <div class="pm__row">
      <div class="eh-card">
        <h3 class="eh-card__title">
          {{ t('platformMonitor.node.title') }}
          <span class="muted pm__hint">
            {{ t('platformMonitor.node.count', { n: o?.nodes.length ?? 0 }) }}
          </span>
        </h3>
        <template v-if="o">
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.nodeId') }}</span>
            <b>
              #{{ o.node.nodeId }}
              <el-tag size="small" type="success" class="pm__tag">
                {{ t('platformMonitor.node.current') }}
              </el-tag>
            </b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.roles') }}</span>
            <b class="pm__tags">
              <el-tag v-for="r in o.node.roles" :key="r" size="small" class="pm__tag">
                {{ t(`platformMonitor.role.${r}`) }}
              </el-tag>
            </b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.host') }}</span>
            <b class="ellipsis" :title="o.node.hostName">{{ o.node.hostName }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.version') }}</span>
            <b>{{ o.node.version }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.java') }}</span>
            <b>{{ o.node.javaVersion }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.pid') }}</span>
            <b>{{ o.node.pid }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.node.startedAt') }}</span>
            <b>{{ formatTime(o.node.startedAt) }}</b>
          </div>
        </template>
      </div>

      <div class="eh-card">
        <h3 class="eh-card__title">{{ t('platformMonitor.host.title') }}</h3>
        <template v-if="o">
          <div class="pm__kv">
            <span>{{ t('platformMonitor.host.cores') }}</span>
            <b>{{ o.host.cores }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.host.load') }}</span>
            <b>
              {{
                o.host.loadAverage < 0 ? t('platformMonitor.host.unavailable') : o.host.loadAverage.toFixed(2)
              }}
            </b>
          </div>
          <div v-if="o.host.memoryTotal > 0" class="pm__meter">
            <div class="pm__kv">
              <span>{{ t('platformMonitor.host.memory') }}</span>
              <b>
                {{ formatBytes(o.host.memoryTotal - o.host.memoryFree) }} /
                {{ formatBytes(o.host.memoryTotal) }}
              </b>
            </div>
            <el-progress
              :percentage="ratio(o.host.memoryTotal - o.host.memoryFree, o.host.memoryTotal)"
              :color="barColor(ratio(o.host.memoryTotal - o.host.memoryFree, o.host.memoryTotal))"
              :stroke-width="8"
            />
          </div>
          <div class="pm__meter">
            <div class="pm__kv">
              <span>{{ t('platformMonitor.host.disk') }}</span>
              <b>
                {{ formatBytes(o.host.diskTotal - o.host.diskFree) }} / {{ formatBytes(o.host.diskTotal) }}
              </b>
            </div>
            <el-progress
              :percentage="ratio(o.host.diskTotal - o.host.diskFree, o.host.diskTotal)"
              :color="barColor(ratio(o.host.diskTotal - o.host.diskFree, o.host.diskTotal))"
              :stroke-width="8"
            />
          </div>
          <div class="muted pm__hint ellipsis" :title="o.host.dataDir">
            {{ t('platformMonitor.host.dataDirValue', { dir: o.host.dataDir }) }}
          </div>
        </template>
      </div>

      <div class="eh-card">
        <h3 class="eh-card__title">{{ t('platformMonitor.jvm.title') }}</h3>
        <template v-if="o">
          <div class="pm__meter">
            <div class="pm__kv">
              <span>{{ t('platformMonitor.jvm.heap') }}</span>
              <b>{{ formatBytes(o.jvm.heapUsed) }} / {{ formatBytes(o.jvm.heapMax) }}</b>
            </div>
            <el-progress
              :percentage="ratio(o.jvm.heapUsed, o.jvm.heapMax)"
              :color="barColor(ratio(o.jvm.heapUsed, o.jvm.heapMax))"
              :stroke-width="8"
            />
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.jvm.nonHeap') }}</span>
            <b>{{ formatBytes(o.jvm.nonHeapUsed) }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.jvm.threads') }}</span>
            <b>
              {{
                t('platformMonitor.jvm.threadsValue', {
                  n: o.jvm.threads,
                  peak: o.jvm.peakThreads,
                  daemon: o.jvm.daemonThreads,
                })
              }}
            </b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.jvm.gc') }}</span>
            <b>{{ o.jvm.gcCount }} / {{ formatDuration(o.jvm.gcTimeMs / 1000) }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.jvm.classes') }}</span>
            <b>{{ o.jvm.classesLoaded }}</b>
          </div>
        </template>
      </div>
    </div>

    <div class="pm__row pm__row--links">
      <div class="eh-card">
        <h3 class="eh-card__title">
          {{ t('platformMonitor.links.title') }}
          <span v-if="o?.links.length" class="muted pm__hint">{{ linkSummary }}</span>
        </h3>
        <el-table v-if="o?.links.length" :data="o.links" size="small" max-height="300">
          <el-table-column :label="t('platformMonitor.links.category')" width="140">
            <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
          </el-table-column>
          <el-table-column prop="name" :label="t('platformMonitor.links.name')" min-width="140" />
          <el-table-column :label="t('platformMonitor.links.state')" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="STATE_TYPE[row.state as LinkState]" effect="light">
                {{ t(`platformMonitor.state.${row.state}`) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="detail"
            :label="t('platformMonitor.links.detail')"
            min-width="260"
            show-overflow-tooltip
          />
          <el-table-column :label="t('platformMonitor.links.since')" width="170">
            <template #default="{ row }">{{ row.since ? formatTime(row.since) : '—' }}</template>
          </el-table-column>
        </el-table>
        <el-empty v-else :image-size="56" :description="t('platformMonitor.links.empty')" />
      </div>

      <div class="eh-card">
        <h3 class="eh-card__title">{{ t('platformMonitor.counters.title') }}</h3>
        <template v-if="o">
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.messagesIn') }}</span>
            <b>{{ o.traffic.messagesIn }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.messagesOut') }}</span>
            <b>{{ o.traffic.messagesOut }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.bytesIn') }}</span>
            <b>{{ formatBytes(o.traffic.bytesIn) }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.bytesOut') }}</span>
            <b>{{ formatBytes(o.traffic.bytesOut) }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.pushSuccess') }}</span>
            <b>{{ o.traffic.pushSuccess }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.pushFailure') }}</span>
            <b :class="{ 'is-bad': o.traffic.pushFailure > 0 }">{{ o.traffic.pushFailure }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.decodeFailures') }}</span>
            <b :class="{ 'is-bad': o.traffic.decodeFailures > 0 }">{{ o.traffic.decodeFailures }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.rejected') }}</span>
            <b>{{ o.traffic.rejectedConnections }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.busQueued') }}</span>
            <b>{{ o.traffic.busQueued }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.busDropped') }}</span>
            <b :class="{ 'is-bad': o.traffic.busDropped > 0 }">{{ o.traffic.busDropped }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.db') }}</span>
            <b>{{ o.traffic.dbActive }} / {{ o.traffic.dbIdle }} / {{ o.traffic.dbMax }}</b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.pendingWrites') }}</span>
            <b
              :class="{
                'is-bad': (o.traffic.pendingKeyWrites ?? 0) + (o.traffic.pendingPasswordWrites ?? 0) > 0,
              }"
            >
              {{ o.traffic.pendingKeyWrites ?? 0 }} / {{ o.traffic.pendingPasswordWrites ?? 0 }}
            </b>
          </div>
          <div class="pm__kv">
            <span>{{ t('platformMonitor.counters.accessWriteFailures') }}</span>
            <b :class="{ 'is-bad': (o.traffic.accessWriteFailures ?? 0) > 0 }">
              {{ o.traffic.accessWriteFailures ?? 0 }}
            </b>
          </div>
        </template>
      </div>
    </div>

    <div class="pm__charts-bar">
      <span class="muted">{{ t('platformMonitor.chart.range') }}</span>
      <el-radio-group v-model="range" size="small" @change="refresh">
        <el-radio-button v-for="r in RANGES" :key="r" :value="r">
          {{
            r < 60
              ? t('platformMonitor.chart.minutes', { n: r })
              : t('platformMonitor.chart.hours', { n: r / 60 })
          }}
        </el-radio-button>
      </el-radio-group>
      <div class="flex-1" />
      <span v-if="o" class="muted pm__hint">
        {{ t('platformMonitor.autoRefresh') }} ·
        {{ t('platformMonitor.updatedAt', { time: formatTime(o.at, 'HH:mm:ss') }) }}
      </span>
    </div>
    <div class="pm__charts">
      <div v-for="c in charts" :key="c.key" class="eh-card pm__chart">
        <h3 class="eh-card__title">{{ c.title }}</h3>
        <EChart v-if="samples.length" :option="c.option" />
        <el-empty v-else :image-size="48" :description="t('platformMonitor.chart.collecting')" />
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.pm {
  gap: 12px;

  &__stats {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
    gap: 12px;
  }

  // 宽屏三列、窄屏自动换行，每块至少 320px，不出现横向滚动
  &__row {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
    gap: 12px;

    &--links {
      grid-template-columns: minmax(0, 2fr) minmax(300px, 1fr);
    }
  }

  &__kv {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    padding: 5px 0;
    font-size: 13px;
    border-bottom: 1px dashed var(--eh-border);

    span {
      color: var(--el-text-color-secondary);
    }

    b {
      min-width: 0;
      font-weight: 600;
      font-variant-numeric: tabular-nums;
      text-align: right;
      overflow-wrap: anywhere;

      &.is-bad {
        color: var(--el-color-danger);
      }
    }
  }

  &__meter {
    padding-bottom: 4px;

    .pm__kv {
      border-bottom: none;
    }
  }

  &__tag {
    margin: 0 0 2px 4px;
  }

  &__tags {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
  }

  &__hint {
    font-size: 12px;
    font-weight: normal;
  }

  &__foot {
    margin-top: 8px;
    line-height: 1.5;
  }

  &__charts-bar {
    display: flex;
    gap: 10px;
    align-items: center;
  }

  &__charts {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
    gap: 12px;
  }

  &__chart {
    display: flex;
    flex-direction: column;
    height: 260px;

    > :last-child {
      flex: 1;
      min-height: 0;
    }
  }
}
@media (max-width: 1100px) {
  .pm__row--links {
    grid-template-columns: 1fr;
  }
}
</style>
