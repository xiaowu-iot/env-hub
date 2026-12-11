import { onBeforeUnmount, onDeactivated, ref, shallowRef } from 'vue'
import { commandCenterApi } from '@/api/command'
import type { Id } from '@/types/common'
import type { CommandDetail } from '@/types/command'
import { isFinal } from './useCommandWatch'

/**
 * 跟踪一条命令的详情和时间线：每 2 秒查一次 `GET /commands/{id}`，到终态或超过上限时间停。
 * 组件卸载、keep-alive 隐藏时停；`resume()` 在重新显示时接着查。
 */
export function useCommandTrack(options: { interval?: number; maxMs?: number } = {}) {
  const interval = options.interval ?? 2000
  const maxMs = options.maxMs ?? 600_000
  const commandId = ref<Id | null>(null)
  const detail = shallowRef<CommandDetail | null>(null)
  const watching = ref(false)
  let timer: ReturnType<typeof setTimeout> | undefined
  let startedAt = 0
  let onDone: ((d: CommandDetail | null) => void) | undefined

  async function tick(): Promise<void> {
    const id = commandId.value
    if (!id) return
    try {
      const d = await commandCenterApi.get(id)
      if (commandId.value !== id) return
      detail.value = d
    } catch {
      // 查不到时继续等
    }
    if (commandId.value !== id || !watching.value) return
    if (isFinal(detail.value?.status) || Date.now() - startedAt > maxMs) {
      stop()
      onDone?.(detail.value)
      return
    }
    timer = setTimeout(() => void tick(), interval)
  }

  function start(id: Id, done?: (d: CommandDetail | null) => void): void {
    stop()
    commandId.value = id
    detail.value = null
    startedAt = Date.now()
    watching.value = true
    onDone = done
    void tick()
  }

  function resume(): void {
    if (!commandId.value || watching.value || isFinal(detail.value?.status)) return
    watching.value = true
    void tick()
  }

  function stop(): void {
    clearTimeout(timer)
    timer = undefined
    watching.value = false
  }

  function clear(): void {
    stop()
    commandId.value = null
    detail.value = null
  }

  onDeactivated(stop)
  onBeforeUnmount(stop)
  return { commandId, detail, watching, start, resume, stop, clear }
}
