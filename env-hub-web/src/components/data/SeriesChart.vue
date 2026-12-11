<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import EChart from '@/components/chart/EChart.vue'
import { PALETTE, type ChartOption } from '@/components/chart/echarts'
import type { DataPeriod, SeriesPoint } from '@/types/data'
import { formatValue } from '@/utils/data'
import { escapeHtml, escapeParams } from '@/utils/html'

export interface ChartSeries {
  code: string
  name: string
  unit: string | null
  upperLimit: number | null
  lowerLimit: number | null
  points: SeriesPoint[]
}

/**
 * 监测数据曲线：多因子叠加（按单位分 Y 轴，最多 3 根），限值画成虚线 markLine；
 * N 标记且越过限值的点标红，非 N 标记的点画成空心灰点（不判超标）。
 * `compact` 是站点实时页的小图：不画坐标轴和图例。
 */
const props = withDefaults(
  defineProps<{
    series: ChartSeries[]
    period?: DataPeriod
    showLimit?: boolean
    markOver?: boolean
    compact?: boolean
    loading?: boolean
  }>(),
  { period: 'HOUR', showLimit: true, markOver: true, compact: false, loading: false },
)
const { t } = useI18n()

const OVER_COLOR = '#dc2626'
const FLAG_COLOR = '#909399'

const isOver = (s: ChartSeries, p: SeriesPoint) =>
  p.v != null &&
  (!p.flag || p.flag === 'N') &&
  ((s.upperLimit != null && p.v > s.upperLimit) || (s.lowerLimit != null && p.v < s.lowerLimit))

const timeFormat = computed(() =>
  props.period === 'DAY' ? 'YYYY-MM-DD' : props.period === 'RTD' ? 'MM-DD HH:mm:ss' : 'MM-DD HH:mm',
)

const units = computed(() => {
  const list: string[] = []
  for (const s of props.series) {
    const u = s.unit ?? ''
    if (!list.includes(u)) list.push(u)
  }
  return list.slice(0, 3)
})
const axisOf = (s: ChartSeries) => Math.max(0, units.value.indexOf(s.unit ?? ''))

const option = computed<ChartOption>(() => {
  const compact = props.compact
  const series = props.series.map((s, i) => {
    const color = PALETTE[i % PALETTE.length]
    const lines: Record<string, unknown>[] = []
    if (props.showLimit && !compact) {
      if (s.upperLimit != null) lines.push({ yAxis: s.upperLimit, name: t('monitor.chart.upper') })
      if (s.lowerLimit != null) lines.push({ yAxis: s.lowerLimit, name: t('monitor.chart.lower') })
    }
    const data = s.points.map((p) => {
      const flagged = !!p.flag && p.flag !== 'N'
      const over = props.markOver && isOver(s, p)
      const item: Record<string, unknown> = { value: [p.t, p.v], point: p }
      if (flagged) {
        item.symbol = 'emptyCircle'
        item.symbolSize = 7
        item.itemStyle = { color: FLAG_COLOR, borderColor: FLAG_COLOR }
      } else if (over) {
        item.symbolSize = 7
        item.itemStyle = { color: OVER_COLOR }
      }
      return item
    })
    const sparse = s.points.length <= 60
    return {
      name: s.name,
      type: 'line',
      yAxisIndex: axisOf(s),
      data,
      color,
      showSymbol: !compact,
      // 点多时普通点不画，只画超限点和非 N 标记点
      showAllSymbol: true,
      symbol: 'circle',
      symbolSize: sparse ? 4 : 0,
      connectNulls: false,
      lineStyle: { width: compact ? 1.4 : 1.8 },
      areaStyle: compact || props.series.length === 1 ? { opacity: 0.08 } : undefined,
      markLine: lines.length
        ? {
            symbol: 'none',
            silent: true,
            lineStyle: { color: OVER_COLOR, type: 'dashed', width: 1.4 },
            label: {
              position: 'insideEndTop',
              color: OVER_COLOR,
              formatter: (p: { name: string; value: number }) =>
                `${props.series.length > 1 ? `${s.name} ` : ''}${p.name} ${p.value}`,
            },
            data: lines,
          }
        : undefined,
    }
  })

  return {
    animation: false,
    tooltip: compact
      ? { show: false }
      : {
          trigger: 'axis',
          formatter: (params: unknown) => {
            const list = params as {
              marker: string
              seriesName: string
              seriesIndex: number
              data: { value: [string, number | null]; point: SeriesPoint }
            }[]
            if (!list.length) return ''
            const head = dayjs(list[0]!.data.value[0]).format(
              props.period === 'DAY' ? 'YYYY-MM-DD' : 'YYYY-MM-DD HH:mm:ss',
            )
            const lines = list.map((item) => {
              const s = props.series[item.seriesIndex]
              const p = item.data.point
              // 因子名、单位、标记来自后端（标记是设备原样上报的），拼进 HTML 前一律转义
              let line = `${item.marker}${escapeHtml(item.seriesName)}: <b>${escapeHtml(formatValue(p.v))}</b> ${escapeHtml(s?.unit)}`
              if (p.min != null && p.max != null)
                line += ` <span style="opacity:.7">(${escapeHtml(formatValue(p.min))} ~ ${escapeHtml(formatValue(p.max))})</span>`
              if (p.flag && p.flag !== 'N')
                line += ` · ${t('monitor.chart.flagged', escapeParams({ flag: p.flag }))}`
              else if (s && isOver(s, p))
                line += ` · <span style="color:${OVER_COLOR}">${t('monitor.value.over')}</span>`
              if (p.refill) line += ` · ${t('monitor.data.refill')}`
              return line
            })
            return [head, ...lines].join('<br/>')
          },
        },
    legend: compact
      ? { show: false }
      : { top: 0, left: 'center', itemWidth: 14, itemHeight: 8, textStyle: { fontSize: 12 } },
    grid: compact
      ? { left: 0, right: 0, top: 4, bottom: 0 }
      : { left: 8, right: units.value.length > 1 ? 8 : 24, top: 34, bottom: 8, containLabel: true },
    xAxis: {
      type: 'time',
      show: !compact,
      axisLabel: { fontSize: 11, formatter: (v: number) => dayjs(v).format(timeFormat.value) },
      splitLine: { show: false },
    },
    yAxis: (units.value.length ? units.value : ['']).map((u, i) => ({
      type: 'value',
      show: !compact,
      scale: compact,
      name: compact ? undefined : u,
      nameTextStyle: { fontSize: 11, align: i === 0 ? 'left' : 'right' },
      position: i === 0 ? 'left' : 'right',
      offset: i === 2 ? 56 : 0,
      axisLabel: { fontSize: 11 },
      splitLine: { show: i === 0, lineStyle: { opacity: 0.4 } },
    })),
    series,
  } as ChartOption
})
</script>

<template>
  <EChart :option="option" :loading="loading" :class="['series-chart', { compact }]" />
</template>

<style scoped>
.series-chart.compact {
  min-height: 0;
}
</style>
