import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { storage } from '@/utils/storage'

export interface TabItem {
  /** 路由名，也是 keep-alive 的缓存键 */
  name: string
  /** 标题的文案键，显示时用 t() 翻译，切换语言后跟着变 */
  title: string
  fullPath: string
  affix?: boolean
}

// v2：标题从中文文本改成文案键，旧缓存作废
const KEY = 'eh.tabs.v2'
const HOME: TabItem = { name: 'dashboard', title: 'menu.dashboard', fullPath: '/dashboard', affix: true }

/** 顶部标签页：打开过的页面，配合 keep-alive 保留页面状态。 */
export const useTabsStore = defineStore('tabs', () => {
  const tabs = ref<TabItem[]>(storage.get<TabItem[]>(KEY, [HOME]))
  if (!tabs.value.some((t) => t.name === HOME.name)) tabs.value.unshift(HOME)

  const cachedNames = computed(() => tabs.value.map((t) => t.name))

  function persist(): void {
    storage.set(KEY, tabs.value)
  }

  function open(route: RouteLocationNormalizedLoaded): void {
    const name = String(route.name ?? '')
    if (!name || route.meta.noTab) return
    const title = (route.meta.title as string | undefined) ?? name
    const existing = tabs.value.find((t) => t.name === name)
    if (existing) {
      existing.fullPath = route.fullPath
      existing.title = title
    } else {
      tabs.value.push({ name, title, fullPath: route.fullPath })
    }
    persist()
  }

  /** 关闭标签，返回应该跳转到的标签（关的是当前页时） */
  function close(name: string): TabItem | undefined {
    const index = tabs.value.findIndex((t) => t.name === name)
    if (index < 0 || tabs.value[index]?.affix) return undefined
    tabs.value.splice(index, 1)
    persist()
    return tabs.value[Math.min(index, tabs.value.length - 1)]
  }

  function closeOthers(name: string): void {
    tabs.value = tabs.value.filter((t) => t.affix || t.name === name)
    persist()
  }

  function closeAll(): void {
    tabs.value = tabs.value.filter((t) => t.affix)
    persist()
  }

  /** 退出登录、权限变化后清掉 */
  function reset(): void {
    tabs.value = [HOME]
    persist()
  }

  return { tabs, cachedNames, open, close, closeOthers, closeAll, reset }
})
