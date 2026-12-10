/** 设置项（系统设置页） */
export interface SettingItem {
  key: string
  label: string
  value: string | null
  publicRead: boolean
}

/** 公共设置的键：地图瓦片源、默认中心等，任何登录用户可读 */
export type PublicSettingKey =
  | 'platform.name'
  | 'map.tile-provider'
  | 'map.tile-url'
  | 'map.tile-key'
  | 'map.coordinate'
  | 'map.center'
  | 'map.zoom'

export type TileProvider = 'amap' | 'tianditu' | 'osm' | 'custom'
