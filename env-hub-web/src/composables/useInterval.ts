import { onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'

/**
 * 定时执行，组件卸载或 keep-alive 隐藏时自动停，重新激活时恢复。
 */
export function useInterval(fn: () => void, ms: number, options: { immediate?: boolean } = {}) {
  let timer: ReturnType<typeof setInterval> | undefined
  const running = ref(false)

  function start(): void {
    stop()
    if (options.immediate) fn()
    timer = setInterval(fn, ms)
    running.value = true
  }

  function stop(): void {
    clearInterval(timer)
    timer = undefined
    running.value = false
  }

  onMounted(start)
  onActivated(() => {
    if (!running.value) start()
  })
  onDeactivated(stop)
  onBeforeUnmount(stop)
  return { start, stop, running }
}

/** 每秒更新的「当前时间」，倒计时显示用 */
export function useNow(ms = 1000) {
  const now = ref(Date.now())
  useInterval(() => (now.value = Date.now()), ms)
  return now
}
