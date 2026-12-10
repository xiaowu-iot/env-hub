import { onBeforeUnmount, ref, shallowRef } from 'vue'
import { commandApi } from '@/api/ledger'
import type { Id } from '@/types/common'
import type { CommandRecord, CommandStatus } from '@/types/ledger'

/** 命令到了这些状态就不再变 */
export const FINAL_STATUSES: CommandStatus[] = [
  'SUCCESS',
  'FAILED',
  'NO_DATA',
  'TIMEOUT',
  'REJECTED',
  'ERROR',
]

export function isFinal(status: CommandStatus | undefined): boolean {
  return status != null && FINAL_STATUSES.includes(status)
}

/**
 * 跟踪一条命令的状态（换钥、激活下发后用）：每 2 秒查一次，到终态或超过上限时间停。
 * M1 没有 WebSocket，先轮询。
 */
export function useCommandWatch(options: { interval?: number; maxMs?: number } = {}) {
  const interval = options.interval ?? 2000
  const maxMs = options.maxMs ?? 180_000
  const commandId = ref<Id | null>(null)
  const record = shallowRef<CommandRecord | null>(null)
  const watching = ref(false)
  let timer: ReturnType<typeof setTimeout> | undefined
  let startedAt = 0
  let onDone: ((r: CommandRecord | null) => void) | undefined

  async function tick(): Promise<void> {
    const id = commandId.value
    if (!id) return
    try {
      record.value = await commandApi.get(id)
    } catch {
      // 查不到时继续等，接口恢复后再看
    }
    if (commandId.value !== id) return
    if (isFinal(record.value?.status) || Date.now() - startedAt > maxMs) {
      stop()
      onDone?.(record.value)
      return
    }
    timer = setTimeout(() => void tick(), interval)
  }

  function start(id: Id, done?: (r: CommandRecord | null) => void): void {
    stop()
    commandId.value = id
    record.value = null
    startedAt = Date.now()
    watching.value = true
    onDone = done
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
    record.value = null
  }

  onBeforeUnmount(stop)
  return { commandId, record, watching, start, stop, clear }
}
