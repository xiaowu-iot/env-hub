import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { settingApi } from '@/api/setting'
import type { CoordinateSystem, GeoPoint } from '@/types/common'
import type { TileProvider } from '@/types/setting'

export interface MapConfig {
  provider: TileProvider
  tileUrl: string
  tileKey: string
  /** 瓦片的坐标系：后端数据是 WGS84，按它在前端转换 */
  coordinate: CoordinateSystem
  center: GeoPoint
  zoom: number
}

/** 前端公共设置（地图、平台名称），登录后加载一次，设置页保存后刷新。 */
export const useSettingsStore = defineStore('settings', () => {
  const raw = ref<Record<string, string>>({})
  const loaded = ref(false)

  const platformName = computed(() => raw.value['platform.name'] || 'env-hub')

  const map = computed<MapConfig>(() => {
    const provider = (raw.value['map.tile-provider'] || 'amap') as TileProvider
    const [lng, lat] = (raw.value['map.center'] || '116.397,39.909').split(',').map(Number)
    return {
      provider,
      tileUrl: raw.value['map.tile-url'] || '',
      tileKey: raw.value['map.tile-key'] || '',
      coordinate: tileCoordinate(provider, raw.value['map.coordinate']),
      center: { lng: lng ?? 116.397, lat: lat ?? 39.909 },
      zoom: Number(raw.value['map.zoom'] || 11),
    }
  })

  async function load(force = false): Promise<void> {
    if (loaded.value && !force) return
    try {
      raw.value = await settingApi.publicSettings()
      loaded.value = true
    } catch {
      // 读不到用默认值，地图照样能用
    }
  }

  return { raw, loaded, platformName, map, load }
})

/** 高德用 GCJ-02，天地图、OSM 用 WGS84；自定义瓦片按设置项 */
function tileCoordinate(provider: TileProvider, configured?: string): CoordinateSystem {
  switch (provider) {
    case 'amap':
      return 'GCJ02'
    case 'tianditu':
    case 'osm':
      return 'WGS84'
    default:
      return (configured as CoordinateSystem) || 'WGS84'
  }
}
