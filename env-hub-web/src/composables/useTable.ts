import { onActivated, reactive, ref, shallowRef, toRaw, type Ref, type UnwrapRef } from 'vue'
import type { Page, PageParams } from '@/types/common'
import { deepClone } from '@/utils/clone'

export interface UseTableOptions {
  /** 创建时立即查询，默认 true */
  immediate?: boolean
  pageSize?: number
  /** keep-alive 页面重新激活时刷新，默认 false */
  refreshOnActivated?: boolean
}

/**
 * 通用分页查询：查询条件、分页、加载状态。
 *
 * ```ts
 * const table = useTable((q) => siteApi.page(q), { keyword: '', orgId: undefined })
 * ```
 * 返回响应式对象，模板里直接 `table.rows`、`table.loading`；`v-model` 绑 `table.query.xxx`，
 * 查询按钮调 `table.search()`，分页组件用 `<TablePager :table="table" />`。
 */
export function useTable<T, Q extends object>(
  fetcher: (query: Q & Required<PageParams>) => Promise<Page<T>>,
  initialQuery: Q,
  options: UseTableOptions = {},
) {
  const defaults = deepClone(initialQuery)
  const query = reactive(deepClone(defaults)) as UnwrapRef<Q>
  const rows = shallowRef<T[]>([]) as Ref<T[]>
  const total = ref(0)
  const page = ref(1)
  const size = ref(options.pageSize ?? 20)
  const loading = ref(false)
  // 只认最后一次请求的结果，快速翻页、连续点查询时不会被旧响应覆盖
  let seq = 0

  async function load(): Promise<void> {
    const current = ++seq
    loading.value = true
    try {
      const result = await fetcher({ ...(toRaw(query) as Q), page: page.value, size: size.value })
      if (current !== seq) return
      rows.value = result.items
      total.value = result.total
      // 删除最后一页的最后一条后自动回到上一页
      if (!result.items.length && page.value > 1 && result.total > 0) {
        page.value = Math.ceil(result.total / size.value)
        await load()
      }
    } catch {
      if (current === seq) rows.value = []
    } finally {
      if (current === seq) loading.value = false
    }
  }

  function search(): Promise<void> {
    page.value = 1
    return load()
  }

  function reset(): Promise<void> {
    Object.assign(query as object, deepClone(defaults))
    return search()
  }

  function onPageChange(p: number): void {
    page.value = p
    void load()
  }

  function onSizeChange(s: number): void {
    size.value = s
    page.value = 1
    void load()
  }

  if (options.immediate !== false) void load()
  if (options.refreshOnActivated) {
    let first = true
    onActivated(() => {
      if (first) first = false
      else void load()
    })
  }

  return reactive({
    query,
    rows,
    total,
    page,
    size,
    loading,
    load,
    search,
    reset,
    onPageChange,
    onSizeChange,
  })
}

/** 分页组件需要的部分 */
export interface TableState {
  total: number
  page: number
  size: number
  onPageChange(page: number): void
  onSizeChange(size: number): void
}

/** 不分页的列表（后端直接返回数组） */
export function useList<T>(fetcher: () => Promise<T[]>, options: { immediate?: boolean } = {}) {
  const rows = shallowRef<T[]>([]) as Ref<T[]>
  const loading = ref(false)

  async function load(): Promise<void> {
    loading.value = true
    try {
      rows.value = await fetcher()
    } catch {
      rows.value = []
    } finally {
      loading.value = false
    }
  }

  if (options.immediate !== false) void load()
  return reactive({ rows, loading, load })
}
