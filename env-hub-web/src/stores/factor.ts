import { defineStore } from 'pinia'
import { shallowRef } from 'vue'
import { factorApi } from '@/api/ledger'
import { currentLocale } from '@/locales'
import type { Factor, FactorVersion } from '@/types/ledger'

/**
 * 因子字典缓存：下拉框、报文解析里的因子名称从这里取。按版本各取一次，改了自定义因子后调 reload。
 */
export const useFactorStore = defineStore('factor', () => {
  const lists = shallowRef<Partial<Record<FactorVersion, Factor[]>>>({})
  const pending = new Map<FactorVersion, Promise<Factor[]>>()

  function load(version: FactorVersion = '2025', force = false): Promise<Factor[]> {
    const cached = lists.value[version]
    if (cached && !force) return Promise.resolve(cached)
    const running = pending.get(version)
    if (running) return running
    const p = factorApi
      .all(version)
      .then((items) => {
        lists.value = { ...lists.value, [version]: items }
        return items
      })
      .catch(() => [] as Factor[])
      .finally(() => pending.delete(version))
    pending.set(version, p)
    return p
  }

  function find(code: string, version: FactorVersion = '2025'): Factor | undefined {
    return (
      lists.value[version]?.find((f) => f.code === code) ??
      lists.value[version === '2025' ? '2017' : '2025']?.find((f) => f.code === code)
    )
  }

  /** 按当前语言取名称，英文名缺省时用中文名 */
  function displayName(f: Pick<Factor, 'nameZh' | 'nameEn'>): string {
    return currentLocale() === 'en-US' && f.nameEn ? f.nameEn : f.nameZh
  }

  function nameOf(code: string, version: FactorVersion = '2025'): string {
    const f = find(code, version)
    return f ? displayName(f) : ''
  }

  function reload(): void {
    for (const v of Object.keys(lists.value) as FactorVersion[]) void load(v, true)
  }

  return { lists, load, find, nameOf, displayName, reload }
})
