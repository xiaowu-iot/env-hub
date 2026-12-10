import { watch } from 'vue'
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { tokenHolder } from '@/api/token'
import { useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import { useTabsStore } from '@/stores/tabs'
import { i18n, t } from '@/locales'
import { appBase } from '@/utils/url'
import { hiddenRoutes, menuRoutes } from './menu'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: { title: 'menu.login', public: true, noTab: true },
  },
  {
    path: '/',
    component: () => import('@/layouts/AdminLayout.vue'),
    redirect: '/dashboard',
    children: [
      ...menuRoutes,
      ...hiddenRoutes,
      {
        path: '/profile',
        name: 'profile',
        component: () => import('@/views/system/ProfileView.vue'),
        meta: { title: 'menu.profile', hidden: true },
      },
      {
        path: '/forbidden',
        name: 'forbidden',
        component: () => import('@/views/error/ForbiddenView.vue'),
        meta: { title: 'menu.forbidden', hidden: true, noTab: true },
      },
      {
        path: '/:pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/error/NotFoundView.vue'),
        meta: { title: 'menu.notFound', hidden: true, noTab: true },
      },
    ],
  },
]

export const router = createRouter({
  history: createWebHistory(appBase()),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

/** `meta.title` 存的是文案键（menu.*），浏览器标题随当前语言翻译 */
function updateDocumentTitle(): void {
  const title = router.currentRoute.value.meta.title
  document.title = title ? `${t(title)} - env-hub` : 'env-hub'
}

router.beforeEach(async (to) => {
  document.title = to.meta.title ? `${t(to.meta.title)} - env-hub` : 'env-hub'
  if (to.meta.public) return true
  const auth = useAuthStore()
  if (!(await auth.restore())) {
    return { name: 'login', query: to.fullPath !== '/dashboard' ? { redirect: to.fullPath } : {} }
  }
  void useSettingsStore().load()
  if (!auth.can(to.meta.permission)) {
    // 首页没权限时去第一个有权限的页面，别直接给「无权访问」
    if (to.name === 'dashboard') {
      const first = menuRoutes.find((r) => auth.can(r.meta?.permission))
      return first ? first.path : { name: 'profile' }
    }
    return { name: 'forbidden' }
  }
  return true
})

// 切换语言后标题跟着变
watch(() => i18n.global.locale.value, updateDocumentTitle)

router.afterEach((to) => {
  if (!to.meta.public && !to.meta.noTab) useTabsStore().open(to)
})

// 刷新令牌也失效了：回登录页，登录后回到原来的页面
tokenHolder.onExpired(() => {
  useAuthStore().reset()
  const current = router.currentRoute.value
  if (!current.meta.public) {
    void router.replace({ name: 'login', query: { redirect: current.fullPath } })
  }
})
