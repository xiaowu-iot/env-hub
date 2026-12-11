<script setup lang="ts">
import { onBeforeUnmount, watch } from 'vue'
import L from 'leaflet'
import type { Id } from '@/types/common'
import type { SiteState } from '@/types/data'
import { SITE_STATE_COLOR } from '@/utils/data'
import { escapeHtml } from '@/utils/html'
import { useMapContext } from './context'

export interface SiteMarker {
  id: Id
  name: string
  lng: number | null
  lat: number | null
  state: SiteState
}

/**
 * 站点点位：按状态着色的圆点，超标的外面加一圈；悬停显示名称，点击抛出站点 ID。
 * 第一次有点位时自动缩放到全部站点，之后刷新数据不动视野。
 */
const props = withDefaults(
  defineProps<{ sites: SiteMarker[]; selectedId?: Id | null; stateLabel?: (s: SiteState) => string }>(),
  { selectedId: null, stateLabel: undefined },
)
const emit = defineEmits<{ select: [id: Id] }>()
const ctx = useMapContext()
const layer = L.layerGroup()
let fitted = false

function draw() {
  const c = ctx.value
  if (!c) return
  layer.clearLayers()
  if (!c.map.hasLayer(layer)) layer.addTo(c.map)
  const points: L.LatLng[] = []
  for (const s of props.sites) {
    if (s.lng == null || s.lat == null) continue
    const ll = c.toLatLng({ lng: s.lng, lat: s.lat })
    points.push(ll)
    const color = SITE_STATE_COLOR[s.state] ?? SITE_STATE_COLOR.OFFLINE
    const selected = s.id === props.selectedId
    if (s.state === 'OVER') {
      L.circleMarker(ll, {
        radius: 13,
        stroke: false,
        fillColor: color,
        fillOpacity: 0.18,
        interactive: false,
      }).addTo(layer)
    }
    const marker = L.circleMarker(ll, {
      radius: selected ? 9 : 7,
      color: selected ? '#1f2937' : '#fff',
      weight: 2,
      fillColor: color,
      fillOpacity: 1,
    })
    const label = props.stateLabel ? `${s.name} · ${props.stateLabel(s.state)}` : s.name
    // Leaflet 把字符串内容直接写进 innerHTML，站点名是用户填的，先转义
    marker.bindTooltip(escapeHtml(label), { direction: 'top', offset: [0, -6] })
    marker.on('click', () => emit('select', s.id))
    marker.addTo(layer)
  }
  if (!fitted && points.length) {
    fitted = true
    if (points.length === 1) c.map.setView(points[0]!, Math.max(c.map.getZoom(), 13))
    else c.map.fitBounds(L.latLngBounds(points), { padding: [36, 36], maxZoom: 15 })
  }
}

watch(() => [ctx.value, props.sites, props.selectedId], draw, { immediate: true })

onBeforeUnmount(() => layer.remove())
</script>

<template>
  <span v-show="false" />
</template>
