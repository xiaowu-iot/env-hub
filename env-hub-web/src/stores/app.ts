import { defineStore } from 'pinia'
import { ref, watch } from 'vue'
import { storage } from '@/utils/storage'

export type Theme = 'light' | 'dark'

/** 界面偏好：主题、侧边栏折叠。 */
export const useAppStore = defineStore('app', () => {
  const theme = ref<Theme>(document.documentElement.classList.contains('dark') ? 'dark' : 'light')
  const collapsed = ref(storage.get('eh.sidebar-collapsed', false))

  watch(theme, (t) => {
    document.documentElement.classList.toggle('dark', t === 'dark')
    storage.set('eh.theme', t)
  })
  watch(collapsed, (c) => storage.set('eh.sidebar-collapsed', c))

  function toggleTheme(): void {
    theme.value = theme.value === 'dark' ? 'light' : 'dark'
  }

  return { theme, collapsed, toggleTheme }
})
