import type { LatestSite } from '@/types/data'
import type { SiteFactor } from '@/types/ledger'

/** 站点页签里用的因子：名称、单位、限值 */
export interface FactorOption {
  code: string
  name: string
  unit: string | null
  upperLimit: number | null
  lowerLimit: number | null
  limitType: string | null
  decimals: number | null
}

/**
 * 站点因子：以站点因子配置（启用的）为准；没有配置时用最新数据里出现的因子。
 * `nameOf` 用因子字典按当前语言取名称。
 */
export function siteFactorOptions(
  configured: SiteFactor[],
  latest: LatestSite | null,
  nameOf: (code: string) => string,
): FactorOption[] {
  const enabled = configured.filter((f) => f.enabled)
  if (enabled.length) {
    return enabled.map((f) => ({
      code: f.factorCode,
      name: nameOf(f.factorCode) || f.factorName || f.factorCode,
      unit: f.unit,
      upperLimit: f.upperLimit,
      lowerLimit: f.lowerLimit,
      limitType: f.limitType,
      decimals: f.decimals,
    }))
  }
  const seen = new Set<string>()
  return (latest?.factors ?? [])
    .filter((f) => !seen.has(f.factorCode) && seen.add(f.factorCode))
    .map((f) => ({
      code: f.factorCode,
      name: nameOf(f.factorCode) || f.name || f.factorCode,
      unit: f.unit,
      upperLimit: f.upperLimit,
      lowerLimit: f.lowerLimit,
      limitType: f.limitType,
      decimals: null,
    }))
}
