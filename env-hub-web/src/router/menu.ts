import type { RouteRecordRaw, RouteRecordSingleView } from 'vue-router'

/** 菜单分组：只做导航结构，页面本身都是一级路由（见 utils/url.ts 的说明） */
export interface MenuGroup {
  key: string
  /** 文案键，渲染时用 t() 翻译 */
  title: string
  icon: string
  children: RouteRecordRaw[]
}

export type MenuEntry = RouteRecordRaw | MenuGroup

export function isGroup(entry: MenuEntry): entry is MenuGroup {
  return 'children' in entry && !('component' in entry) && 'key' in entry
}

/** 路由名 `alarm-rules` 转成菜单文案键 `menu.alarmRules`（文案在各语言的 menu.ts） */
const camel = (key: string) => key.replace(/-([a-z0-9])/g, (_, c: string) => c.toUpperCase())

const page = (
  path: string,
  name: string,
  component: RouteRecordSingleView['component'],
  permission?: string | string[],
  icon?: string,
): RouteRecordSingleView => ({
  path,
  name,
  component,
  meta: { title: `menu.${camel(name)}`, permission, icon },
})

/** 还没实现的页面：占位页，显示页面名称和计划内容 */
const placeholder = () => import('@/views/common/PlaceholderView.vue')

/** 后台菜单（顺序即菜单顺序），对应详细设计的页面清单 */
export const menu: MenuEntry[] = [
  page(
    '/dashboard',
    'dashboard',
    () => import('@/views/dashboard/DashboardView.vue'),
    'dashboard:view',
    'HomeFilled',
  ),
  {
    key: 'monitor',
    title: 'menu.group.monitor',
    icon: 'DataLine',
    children: [
      page('/site-map', 'site-map', () => import('@/views/monitor/SiteMapView.vue'), 'monitor:view'),
      page('/realtime', 'realtime', () => import('@/views/monitor/RealtimeView.vue'), 'monitor:view'),
      page('/history', 'history', () => import('@/views/monitor/HistoryView.vue'), 'data:view'),
      page('/validity', 'validity', () => import('@/views/monitor/ValidityView.vue'), 'validity:view'),
    ],
  },
  {
    key: 'alarm',
    title: 'menu.group.alarm',
    icon: 'Bell',
    children: [
      page('/alarms', 'alarms', () => import('@/views/alarm/AlarmListView.vue'), 'alarm:view'),
      page(
        '/alarm-rules',
        'alarm-rules',
        () => import('@/views/alarm/AlarmRuleView.vue'),
        'alarm-rule:manage',
      ),
    ],
  },
  {
    key: 'ledger',
    title: 'menu.group.ledger',
    icon: 'Files',
    children: [
      page('/sites', 'sites', () => import('@/views/ledger/SiteView.vue'), 'site:view'),
      page('/daus', 'daus', () => import('@/views/ledger/DauView.vue'), ['dau:view', 'dau:activate']),
      page(
        '/instruments',
        'instruments',
        () => import('@/views/ledger/InstrumentView.vue'),
        'instrument:view',
      ),
      page('/factors', 'factors', () => import('@/views/ledger/FactorView.vue'), 'factor:view'),
    ],
  },
  {
    key: 'command',
    title: 'menu.group.command',
    icon: 'Promotion',
    children: [
      page('/commands', 'commands', () => import('@/views/command/CommandCenterView.vue'), [
        'command:view',
        'command:send',
      ]),
      page('/frame-tools', 'frame-tools', () => import('@/views/tools/FrameToolsView.vue'), 'tool:use'),
    ],
  },
  {
    key: 'integration',
    title: 'menu.group.integration',
    icon: 'Connection',
    children: [
      page('/forward', 'forward', () => import('@/views/integration/ForwardView.vue'), [
        'forward:view',
        'forward:manage',
      ]),
      page('/push', 'push', () => import('@/views/integration/PushView.vue'), ['push:view', 'push:manage']),
      page('/open-api', 'open-api', () => import('@/views/integration/OpenApiView.vue'), [
        'openapi:view',
        'openapi:manage',
      ]),
    ],
  },
  {
    key: 'ai',
    title: 'menu.group.ai',
    icon: 'MagicStick',
    children: [
      page('/ai-assistant', 'ai-assistant', () => import('@/views/ai/AssistantView.vue'), 'ai:use'),
      page('/ai-patrol', 'ai-patrol', placeholder, 'patrol:view'),
      page('/ai-models', 'ai-models', () => import('@/views/ai/ModelSettingView.vue'), 'ai:manage'),
    ],
  },
  {
    key: 'system',
    title: 'menu.group.system',
    icon: 'Setting',
    children: [
      page('/orgs', 'orgs', () => import('@/views/system/OrgView.vue'), 'org:view'),
      page('/users', 'users', () => import('@/views/system/UserView.vue'), 'user:view'),
      page('/roles', 'roles', () => import('@/views/system/RoleView.vue'), ['role:manage', 'user:view']),
      page('/notify', 'notify', () => import('@/views/system/NotifyView.vue'), [
        'notify:view',
        'notify:manage',
      ]),
      page('/settings', 'settings', () => import('@/views/system/SettingView.vue'), 'setting:manage'),
      page(
        '/platform-monitor',
        'platform-monitor',
        () => import('@/views/ops/PlatformMonitorView.vue'),
        'ops:view',
      ),
      page('/audit-logs', 'audit-logs', () => import('@/views/system/AuditLogView.vue'), 'audit:view'),
      page('/login-logs', 'login-logs', () => import('@/views/system/LoginLogView.vue'), 'audit:view'),
    ],
  },
]

/** 不在菜单里、从别的页面进入的路由 */
export const hiddenRoutes: RouteRecordRaw[] = [
  {
    // 只用一级路径（打包后资源走相对路径，二级路径刷新会找不到资源），站点 ID 放查询参数
    path: '/site-detail',
    name: 'site-detail',
    component: () => import('@/views/monitor/SiteDetailView.vue'),
    meta: { title: 'menu.siteDetail', permission: 'monitor:view', hidden: true },
  },
  // 开放接口页原来的地址（令牌页并进开放接口页之前），书签还能用
  { path: '/open-tokens', redirect: '/open-api' },
]

/** 展平成路由表 */
export const menuRoutes: RouteRecordRaw[] = menu.flatMap((e) => (isGroup(e) ? e.children : [e]))
