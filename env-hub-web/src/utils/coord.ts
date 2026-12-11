/**
 * 坐标转换：站点经纬度按 WGS84 保存；高德底图用 GCJ-02；百度用 BD-09；中国境外不偏移；
 * GCJ-02 → WGS84 迭代反算，误差 0.5 米内。
 */
import type { CoordinateSystem, GeoPoint } from '@/types/common'

const A = 6378245.0
const EE = 0.00669342162296594323
const X_PI = (Math.PI * 3000.0) / 180.0

export function outOfChina(p: GeoPoint): boolean {
  return p.lng < 72.004 || p.lng > 137.8347 || p.lat < 0.8293 || p.lat > 55.8271
}

function transformLat(x: number, y: number): number {
  let r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x))
  r += ((20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0) / 3.0
  r += ((20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin((y / 3.0) * Math.PI)) * 2.0) / 3.0
  r += ((160.0 * Math.sin((y / 12.0) * Math.PI) + 320 * Math.sin((y * Math.PI) / 30.0)) * 2.0) / 3.0
  return r
}

function transformLng(x: number, y: number): number {
  let r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x))
  r += ((20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0) / 3.0
  r += ((20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin((x / 3.0) * Math.PI)) * 2.0) / 3.0
  r += ((150.0 * Math.sin((x / 12.0) * Math.PI) + 300.0 * Math.sin((x / 30.0) * Math.PI)) * 2.0) / 3.0
  return r
}

export function wgs84ToGcj02(p: GeoPoint): GeoPoint {
  if (outOfChina(p)) return p
  let dLat = transformLat(p.lng - 105.0, p.lat - 35.0)
  let dLng = transformLng(p.lng - 105.0, p.lat - 35.0)
  const radLat = (p.lat / 180.0) * Math.PI
  const magic = 1 - EE * Math.sin(radLat) * Math.sin(radLat)
  const sqrtMagic = Math.sqrt(magic)
  dLat = (dLat * 180.0) / (((A * (1 - EE)) / (magic * sqrtMagic)) * Math.PI)
  dLng = (dLng * 180.0) / ((A / sqrtMagic) * Math.cos(radLat) * Math.PI)
  return { lng: p.lng + dLng, lat: p.lat + dLat }
}

export function gcj02ToWgs84(p: GeoPoint): GeoPoint {
  if (outOfChina(p)) return p
  let lng = p.lng
  let lat = p.lat
  for (let i = 0; i < 10; i++) {
    const g = wgs84ToGcj02({ lng, lat })
    const dx = g.lng - p.lng
    const dy = g.lat - p.lat
    lng -= dx
    lat -= dy
    if (Math.abs(dx) < 1e-8 && Math.abs(dy) < 1e-8) break
  }
  return { lng, lat }
}

export function gcj02ToBd09(p: GeoPoint): GeoPoint {
  const { lng: x, lat: y } = p
  const z = Math.sqrt(x * x + y * y) + 0.00002 * Math.sin(y * X_PI)
  const theta = Math.atan2(y, x) + 0.000003 * Math.cos(x * X_PI)
  return { lng: z * Math.cos(theta) + 0.0065, lat: z * Math.sin(theta) + 0.006 }
}

export function bd09ToGcj02(p: GeoPoint): GeoPoint {
  const x = p.lng - 0.0065
  const y = p.lat - 0.006
  const z = Math.sqrt(x * x + y * y) - 0.00002 * Math.sin(y * X_PI)
  const theta = Math.atan2(y, x) - 0.000003 * Math.cos(x * X_PI)
  return { lng: z * Math.cos(theta), lat: z * Math.sin(theta) }
}

/** 任意两个坐标系之间转换：先统一到 GCJ-02 再转目标 */
export function convertCoord(p: GeoPoint, from: CoordinateSystem, to: CoordinateSystem): GeoPoint {
  if (from === to) return p
  const gcj = from === 'WGS84' ? wgs84ToGcj02(p) : from === 'BD09' ? bd09ToGcj02(p) : p
  return to === 'WGS84' ? gcj02ToWgs84(gcj) : to === 'BD09' ? gcj02ToBd09(gcj) : gcj
}
