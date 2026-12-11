import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { aiApi } from '@/api/ai'
import type { AiStatus } from '@/types/ai'

/**
 * AI 功能状态（总开关、有没有可用模型）和全局助手抽屉的开关。
 * 状态登录后取一次，模型设置保存后强制刷新；各个 AI 入口按它决定显示还是隐藏。
 */
export const useAiStore = defineStore('ai', () => {
  const status = ref<AiStatus | null>(null)
  const drawerOpen = ref(false)
  let loading: Promise<void> | null = null

  const enabled = computed(() => !!status.value?.enabled)
  /** 开着而且有可用模型，对话才能用 */
  const ready = computed(
    () => enabled.value && !!(status.value?.modelConfigured ?? status.value?.chatReady ?? false),
  )
  const defaultModelName = computed(() => {
    const m = status.value?.defaultModel
    if (!m) return ''
    return typeof m === 'string' ? m : (m.name ?? m.model ?? '')
  })

  function loadStatus(force = false): Promise<void> {
    if (status.value && !force) return Promise.resolve()
    loading ??= aiApi
      .status()
      .then((s) => {
        status.value = s
      })
      .catch(() => {
        status.value = null
      })
      .finally(() => {
        loading = null
      })
    return loading
  }

  return { status, drawerOpen, enabled, ready, defaultModelName, loadStatus }
})
