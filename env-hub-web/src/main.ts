import { createApp } from 'vue'
import { createPinia } from 'pinia'
import * as ElementPlusIcons from '@element-plus/icons-vue'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import 'leaflet/dist/leaflet.css'
import './styles/index.scss'
import App from './App.vue'
import { router } from './router'
import { i18n } from './locales'
import { permissionDirective } from './composables/usePermission'

const app = createApp(App)
app.use(createPinia())
app.use(i18n)
app.use(router)
// Element Plus 组件由 vite 插件按需引入；菜单按名字引用图标，这里全局注册图标
for (const [name, component] of Object.entries(ElementPlusIcons)) {
  app.component(name, component)
}
app.directive('permission', permissionDirective)
app.mount('#app')
