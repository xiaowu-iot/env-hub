<script setup lang="ts">
import { onActivated, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useAppStore } from '@/stores/app'
import { echarts, PALETTE, type ChartOption, type ECharts } from './echarts'

/**
 * ECharts 容器：跟随容器尺寸自适应、跟随明暗主题，卸载时销毁实例。
 * 通过 `chart` 暴露实例，用于联动（比如历史曲线高亮当前点）。
 */
const props = defineProps<{ option: ChartOption; loading?: boolean; transparent?: boolean }>()
const emit = defineEmits<{ click: [params: unknown]; ready: [chart: ECharts] }>()

const el = ref<HTMLDivElement>()
const chart = shallowRef<ECharts>()
const app = useAppStore()
let observer: ResizeObserver | undefined

function themeOptions() {
  return {
    color: PALETTE,
    backgroundColor: props.transparent || app.theme === 'dark' ? 'transparent' : undefined,
  }
}

function init() {
  chart.value?.dispose()
  const instance = echarts.init(el.value!, app.theme === 'dark' ? 'dark' : undefined, { renderer: 'canvas' })
  instance.setOption({ ...themeOptions(), ...props.option })
  instance.on('click', (p) => emit('click', p))
  chart.value = instance
  emit('ready', instance)
}

onMounted(() => {
  init()
  observer = new ResizeObserver(() => chart.value?.resize())
  observer.observe(el.value!)
})

watch(
  () => props.option,
  (option) => chart.value?.setOption({ ...themeOptions(), ...option }, { notMerge: true }),
  { deep: false },
)
watch(() => app.theme, init)
watch(
  () => props.loading,
  (l) => (l ? chart.value?.showLoading({ text: '' }) : chart.value?.hideLoading()),
)
onActivated(() => chart.value?.resize())
onBeforeUnmount(() => {
  observer?.disconnect()
  chart.value?.dispose()
})

defineExpose({ chart })
</script>

<template>
  <div ref="el" class="echart" />
</template>

<style scoped>
.echart {
  width: 100%;
  height: 100%;
  min-height: 160px;
}
</style>
