<script setup lang="ts">
import { onActivated, onBeforeUnmount, onMounted, provide, ref, shallowRef, watch } from 'vue'
import L from 'leaflet'
import { useSettingsStore } from '@/stores/settings'
import { createBaseLayers } from './tiles'
import { createMapContext, MAP_CONTEXT, type MapContext } from './context'

/**
 * 地图容器：按系统设置加载底图，向子组件提供地图上下文。
 * 卸载时销毁 Leaflet 实例；keep-alive 重新激活时重算尺寸（隐藏期间容器大小可能变了）。
 */
const props = withDefaults(defineProps<{ zoomControl?: boolean; dark?: boolean }>(), { zoomControl: true })
const emit = defineEmits<{ ready: [ctx: MapContext] }>()

const el = ref<HTMLDivElement>()
const ctx = shallowRef<MapContext | null>(null)
const settings = useSettingsStore()
let baseLayers: L.Layer[] = []
let resizeObserver: ResizeObserver | undefined

provide(MAP_CONTEXT, ctx)

onMounted(async () => {
  await settings.load()
  if (!el.value) return
  const config = settings.map
  const map = L.map(el.value!, {
    zoomControl: props.zoomControl,
    attributionControl: true,
    preferCanvas: true,
    worldCopyJump: true,
  })
  map.attributionControl.setPrefix(false)
  const context = createMapContext(map, config.coordinate)
  map.setView(context.toLatLng(config.center), config.zoom)
  ctx.value = context
  applyBaseLayers()
  resizeObserver = new ResizeObserver(() => map.invalidateSize({ debounceMoveend: true }))
  resizeObserver.observe(el.value!)
  emit('ready', context)
})

function applyBaseLayers() {
  const map = ctx.value?.map
  if (!map) return
  baseLayers.forEach((l) => l.remove())
  baseLayers = createBaseLayers(settings.map)
  baseLayers.forEach((l) => l.addTo(map))
}

// 系统设置里换了瓦片源：重建底图（坐标系变化需要刷新页面，提示在设置页）
watch(
  () => [settings.map.provider, settings.map.tileUrl, settings.map.tileKey],
  () => {
    if (ctx.value) applyBaseLayers()
  },
)

onActivated(() => ctx.value?.map.invalidateSize())

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  ctx.value?.map.remove()
  ctx.value = null
})

defineExpose({ context: ctx })
</script>

<template>
  <div class="base-map" :class="{ 'base-map--dark': dark }">
    <div ref="el" class="base-map__canvas" />
    <slot v-if="ctx" />
  </div>
</template>

<style scoped>
.base-map {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
}

.base-map__canvas {
  position: absolute;
  inset: 0;
  z-index: 0;
}

.base-map--dark :deep(.leaflet-tile-pane) {
  filter: brightness(0.72) invert(0.92) hue-rotate(180deg) saturate(0.6);
}
</style>
