import type { InjectionKey, ShallowRef } from 'vue'
import { inject } from 'vue'
import L from 'leaflet'
import type { CoordinateSystem, GeoPoint } from '@/types/common'
import { convertCoord } from '@/utils/coord'

/**
 * 地图上下文：Leaflet 实例和坐标换算。
 *
 * 后端坐标统一是 WGS84，底图可能是 GCJ-02（高德）。所有往地图上画的点都经 `toLatLng`，
 * 从地图上取的点（点选位置）经 `fromLatLng` 还原成 WGS84 再交给后端。
 */
export interface MapContext {
  map: L.Map
  coordinate: CoordinateSystem
  toLatLng(p: GeoPoint): L.LatLng
  fromLatLng(ll: L.LatLngLiteral): GeoPoint
}

export const MAP_CONTEXT: InjectionKey<ShallowRef<MapContext | null>> = Symbol('eh-map')

export function createMapContext(map: L.Map, coordinate: CoordinateSystem): MapContext {
  return {
    map,
    coordinate,
    toLatLng(p) {
      const c = convertCoord(p, 'WGS84', coordinate)
      return L.latLng(c.lat, c.lng)
    },
    fromLatLng(ll) {
      return convertCoord({ lng: ll.lng, lat: ll.lat }, coordinate, 'WGS84')
    },
  }
}

/** 子组件取地图上下文（地图还没建好时为 null） */
export function useMapContext(): ShallowRef<MapContext | null> {
  const ctx = inject(MAP_CONTEXT)
  if (!ctx) throw new Error('useMapContext must be used inside <BaseMap>')
  return ctx
}
