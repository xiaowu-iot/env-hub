import 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 菜单和标签页标题的文案键（`menu.*`），渲染时用 t() 翻译 */
    title?: string
    /** 菜单图标（Element Plus 图标组件名） */
    icon?: string
    /** 需要的权限点，数组表示满足任意一个 */
    permission?: string | string[]
    /** 不需要登录 */
    public?: boolean
    /** 不在菜单里显示 */
    hidden?: boolean
    /** 不进标签页（全屏页面） */
    noTab?: boolean
  }
}
