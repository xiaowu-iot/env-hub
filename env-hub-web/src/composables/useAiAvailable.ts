import { computed } from 'vue'
import { useAiStore } from '@/stores/ai'
import { usePermission } from './usePermission'

/**
 * 页面里的 AI 入口（报文解读、接入诊断、异常研判）显示与否：AI 总开关开着、当前用户有 ai:use。
 * 没配模型也显示：这些功能先用规则算结论，模型只负责讲解。
 */
export function useAiAvailable() {
  const ai = useAiStore()
  const { can } = usePermission()
  if (can('ai:use')) void ai.loadStatus()
  return computed(() => ai.enabled && can('ai:use'))
}
