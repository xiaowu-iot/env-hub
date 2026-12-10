import type { Directive } from 'vue'
import { useAuthStore } from '@/stores/auth'

/** 组合式用法：`const { can } = usePermission()`，模板里 `v-if="can('device:manage')"` */
export function usePermission() {
  const auth = useAuthStore()
  return { can: (p: string | readonly string[]) => auth.can(p) }
}

/**
 * 指令用法：`v-permission="'dau:manage'"` 或 `v-permission="['a', 'b']"`（任意一个）。
 * 没权限直接移除元素；权限在会话内不变，不需要响应式。
 */
export const permissionDirective: Directive<HTMLElement, string | string[]> = {
  mounted(el, binding) {
    if (!useAuthStore().can(binding.value)) el.remove()
  },
}
