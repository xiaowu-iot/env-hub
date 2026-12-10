import { defineStore } from 'pinia'
import { computed, shallowRef } from 'vue'
import { t } from '@/locales'
import { orgApi } from '@/api/system'
import type { Id } from '@/types/common'
import type { OrgNode } from '@/types/system'
import { useAuthStore } from './auth'

/** 组织树缓存：下拉框、站点树、表格里的组织名都从这里取，增删改组织后调 reload。 */
export const useOrgStore = defineStore('org', () => {
  const tree = shallowRef<OrgNode[]>([])
  let pending: Promise<void> | null = null

  /** id → 节点 */
  const index = computed(() => {
    const map = new Map<Id, OrgNode>()
    const walk = (nodes: OrgNode[]) =>
      nodes.forEach((n) => {
        map.set(n.id, n)
        walk(n.children ?? [])
      })
    walk(tree.value)
    return map
  })

  function nameOf(id: Id | null | undefined): string {
    return id == null ? '—' : (index.value.get(String(id))?.name ?? '—')
  }

  /** 节点及全部下级的 ID（按组织过滤站点树用） */
  function subtreeIds(id: Id): Set<Id> {
    const out = new Set<Id>()
    const walk = (n: OrgNode | undefined) => {
      if (!n) return
      out.add(n.id)
      n.children?.forEach(walk)
    }
    walk(index.value.get(id))
    return out
  }

  function load(force = false): Promise<void> {
    if (!force && tree.value.length) return Promise.resolve()
    if (pending) return pending
    // 没有组织查看权限时用当前用户的组织兜底，下拉框至少能选自己的组织
    const auth = useAuthStore()
    if (!auth.can('org:view')) {
      const u = auth.user
      tree.value = u
        ? [
            {
              id: u.orgId,
              name: u.orgName ?? t('layout.ownOrg'),
              code: null,
              parentId: null,
              sort: 0,
              contact: null,
              phone: null,
              remark: null,
              children: [],
            },
          ]
        : []
      return Promise.resolve()
    }
    pending = orgApi
      .tree()
      .then((t) => {
        tree.value = t
      })
      .catch(() => undefined)
      .finally(() => {
        pending = null
      })
    return pending
  }

  return { tree, index, nameOf, subtreeIds, load, reload: () => load(true) }
})
