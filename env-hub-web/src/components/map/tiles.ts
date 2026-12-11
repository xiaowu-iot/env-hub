import L from 'leaflet'
import type { MapConfig } from '@/stores/settings'

/**
 * 按系统设置创建底图图层。
 * - 高德：免 key，GCJ-02；
 * - 天地图：要在系统设置里填 key，WGS84（CGCS2000，差异可忽略），底图 + 注记两层；
 * - OSM：WGS84；
 * - 自定义：地址模板里的 `{key}` 换成设置的 key，坐标系按设置。
 */
export function createBaseLayers(config: MapConfig): L.Layer[] {
  const common: L.TileLayerOptions = { maxZoom: 18, minZoom: 3 }
  switch (config.provider) {
    case 'tianditu': {
      const url = (layer: string) =>
        `https://t{s}.tianditu.gov.cn/${layer}_w/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=${layer}` +
        `&STYLE=default&TILEMATRIXSET=w&FORMAT=tiles&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk=${encodeURIComponent(config.tileKey)}`
      const opts = { ...common, subdomains: '01234567', attribution: '天地图' } // i18n-ignore
      return [L.tileLayer(url('vec'), opts), L.tileLayer(url('cva'), opts)]
    }
    case 'osm':
      return [
        L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
          ...common,
          maxZoom: 19,
          attribution: '&copy; OpenStreetMap contributors',
        }),
      ]
    case 'custom':
      if (config.tileUrl) {
        return [L.tileLayer(config.tileUrl.replaceAll('{key}', encodeURIComponent(config.tileKey)), common)]
      }
      return amap(common)
    default:
      return amap(common)
  }
}

function amap(common: L.TileLayerOptions): L.Layer[] {
  return [
    L.tileLayer(
      'https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}',
      { ...common, subdomains: '1234', attribution: '高德地图' }, // i18n-ignore
    ),
  ]
}
