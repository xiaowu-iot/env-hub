import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { aiApi } from '@/api/ai'
import type { AiStatus } from '@/types/ai'

/**
 * AI 功能状态（总开关、有没有可用模型）和全局助手抽屉的开关。
 * 状态登录后取一次，模型设置保存后强制刷新；各个 AI 入口按它决定显示还是隐藏。
 * 另外记着待确认动作的个数（助手、MCP 客户端提出的写操作），菜单和悬浮入口按它显示角标。
 */
export const useAiStore = defineStore('ai', () => {
  const status = ref<AiStatus | null>(null)
  const drawerOpen = ref(false)
  const pendingActions = ref(0)
  let loading: Promise<void> | null = null

  const enabled = computed(() => !!status.value?.enabled)
  /** 开着而且有生效的默认模型，对话才能用 */
  const ready = computed(() => enabled.value && !!status.value?.modelConfigured)
  const defaultModelName = computed(() => {
    const m = status.value?.defaultModel
    return m ? `${m.name} (${m.model})` : ''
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

  /** AI 没开时不查（接口会回 503） */
  async function refreshPending(): Promise<void> {
    if (!enabled.value) {
      pendingActions.value = 0
      return
    }
    pendingActions.value = await aiApi.pendingActionCount().catch(() => pendingActions.value)
  }

  return {
    status,
    drawerOpen,
    pendingActions,
    enabled,
    ready,
    defaultModelName,
    loadStatus,
    refreshPending,
  }
})
