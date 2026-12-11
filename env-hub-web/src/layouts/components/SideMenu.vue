<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { useAiStore } from '@/stores/ai'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import { isGroup, menu, type MenuEntry } from '@/router/menu'

const { t } = useI18n()
const route = useRoute()
const app = useAppStore()
const auth = useAuthStore()
const settings = useSettingsStore()
const ai = useAiStore()
/** 菜单角标：AI 助手显示待确认动作个数 */
const badgeOf = (path: string) => (path === '/ai-assistant' ? ai.pendingActions : 0)

const allowed = (r: RouteRecordRaw) => !r.meta?.hidden && auth.can(r.meta?.permission)

/** 按权限过滤菜单：分组里一个都没有权限就整组隐藏 */
const visibleMenu = computed<MenuEntry[]>(() =>
  menu.flatMap<MenuEntry>((entry) => {
    if (!isGroup(entry)) return allowed(entry) ? [entry] : []
    const children = entry.children.filter(allowed)
    return children.length ? [{ ...entry, children }] : []
  }),
)
</script>

<template>
  <div class="side">
    <router-link to="/dashboard" class="side__brand">
      <img src="/favicon.svg" alt="" width="26" height="26" />
      <span v-show="!app.collapsed" class="ellipsis">{{ settings.platformName }}</span>
    </router-link>
    <el-scrollbar class="side__scroll">
      <el-menu
        :default-active="route.path"
        :collapse="app.collapsed"
        :collapse-transition="false"
        router
        unique-opened
        class="side__menu"
      >
        <template v-for="entry in visibleMenu" :key="isGroup(entry) ? entry.key : entry.path">
          <el-sub-menu v-if="isGroup(entry)" :index="entry.key">
            <template #title>
              <el-icon><component :is="entry.icon" /></el-icon>
              <span>{{ t(entry.title) }}</span>
            </template>
            <el-menu-item v-for="child in entry.children" :key="child.path" :index="child.path">
              {{ child.meta?.title ? t(child.meta.title) : '' }}
              <span v-if="badgeOf(child.path)" class="side__badge">{{ badgeOf(child.path) }}</span>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item v-else :index="entry.path">
            <el-icon><component :is="entry.meta?.icon" /></el-icon>
            <template #title>{{ entry.meta?.title ? t(entry.meta.title) : '' }}</template>
          </el-menu-item>
        </template>
      </el-menu>
    </el-scrollbar>
  </div>
</template>

<style scoped lang="scss">
.side {
  display: flex;
  flex-direction: column;
  height: 100%;

  &__brand {
    display: flex;
    flex: none;
    gap: 10px;
    align-items: center;
    height: var(--eh-header-height);
    padding: 0 19px;
    overflow: hidden;
    font-size: 16px;
    font-weight: 600;
    color: #fff;
    letter-spacing: 0.3px;
  }

  &__scroll {
    flex: 1;
  }

  &__menu {
    --el-menu-bg-color: var(--eh-sidebar-bg);
    --el-menu-text-color: var(--eh-sidebar-text);
    --el-menu-hover-bg-color: rgba(255, 255, 255, 0.06);
    --el-menu-active-color: #fff;
    --el-menu-item-height: 44px;
    --el-menu-sub-item-height: 40px;
    border-right: none;

    :deep(.el-menu-item.is-active) {
      background: var(--eh-sidebar-active);
    }

    :deep(.el-sub-menu .el-menu) {
      background: rgba(0, 0, 0, 0.18);
    }
  }

  &__badge {
    min-width: 18px;
    height: 18px;
    padding: 0 5px;
    margin-left: 8px;
    font-size: 12px;
    line-height: 18px;
    color: #fff;
    text-align: center;
    background: var(--el-color-danger);
    border-radius: 9px;
  }
}
</style>
