<script setup lang="ts">
import { defineComponent, markRaw, type Component as VueComponent } from 'vue'
import { useAppStore } from '@/stores/app'
import { useTabsStore } from '@/stores/tabs'
import { useAuthStore } from '@/stores/auth'
import AiFloatEntry from '@/components/ai/AiFloatEntry.vue'
import SideMenu from './components/SideMenu.vue'
import TopBar from './components/TopBar.vue'
import TabsBar from './components/TabsBar.vue'

const app = useAppStore()
const tabs = useTabsStore()
const auth = useAuthStore()

/**
 * keep-alive 按组件名缓存，而 `<script setup>` 组件名是文件名、和路由名对不上。
 * 给每个路由包一层以路由名命名的壳，关标签（从 cachedNames 里去掉）即销毁页面、释放地图和图表。
 */
const wrappers = new Map<string, VueComponent>()
function wrapperOf(name: string): VueComponent {
  let wrapper = wrappers.get(name)
  if (!wrapper) {
    wrapper = markRaw(
      defineComponent({
        name,
        setup:
          (_, { slots }) =>
          () =>
            slots.default?.(),
      }),
    )
    wrappers.set(name, wrapper)
  }
  return wrapper
}
</script>

<template>
  <div class="layout" :class="{ collapsed: app.collapsed }">
    <aside class="layout__aside">
      <SideMenu />
    </aside>
    <section class="layout__main">
      <TopBar />
      <TabsBar />
      <main class="layout__content">
        <router-view v-slot="{ Component, route }">
          <keep-alive :include="tabs.cachedNames">
            <component :is="wrapperOf(String(route.name))" :key="String(route.name)">
              <component :is="Component" />
            </component>
          </keep-alive>
        </router-view>
      </main>
    </section>
    <AiFloatEntry v-if="auth.can('ai:use')" />
  </div>
</template>

<style scoped lang="scss">
.layout {
  display: flex;
  height: 100%;
  overflow: hidden;

  &__aside {
    flex: none;
    width: var(--eh-sidebar-width);
    background: var(--eh-sidebar-bg);
    transition: width 0.2s ease;
  }

  &.collapsed &__aside {
    width: var(--eh-sidebar-collapsed);
  }

  &__main {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
  }

  &__content {
    position: relative;
    flex: 1;
    min-height: 0;
    overflow: hidden;
  }
}
</style>
