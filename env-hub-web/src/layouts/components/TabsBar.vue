<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { useTabsStore } from '@/stores/tabs'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()

function close(name: string) {
  const next = tabs.close(name)
  if (name === route.name && next) void router.push(next.fullPath)
}

function onCommand(command: 'others' | 'all') {
  if (command === 'others') tabs.closeOthers(String(route.name))
  else {
    tabs.closeAll()
    void router.push('/dashboard')
  }
}
</script>

<template>
  <div class="tabs">
    <el-scrollbar class="tabs__scroll">
      <div class="tabs__list">
        <router-link
          v-for="tab in tabs.tabs"
          :key="tab.name"
          :to="tab.fullPath"
          class="tabs__item"
          :class="{ active: tab.name === route.name }"
        >
          {{ t(tab.title) }}
          <el-icon v-if="!tab.affix" class="tabs__close" @click.prevent.stop="close(tab.name)">
            <Close />
          </el-icon>
        </router-link>
      </div>
    </el-scrollbar>
    <el-dropdown trigger="click" @command="onCommand">
      <el-button text size="small" class="tabs__more">
        <el-icon><ArrowDown /></el-icon>
      </el-button>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item command="others">{{ t('layout.tabs.closeOthers') }}</el-dropdown-item>
          <el-dropdown-item command="all">{{ t('layout.tabs.closeAll') }}</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<style scoped lang="scss">
.tabs {
  display: flex;
  flex: none;
  align-items: center;
  height: var(--eh-tabs-height);
  padding: 0 8px;
  background: var(--eh-panel-bg);
  border-bottom: 1px solid var(--eh-border);

  &__scroll {
    flex: 1;
  }

  &__list {
    display: flex;
    gap: 4px;
    align-items: center;
    height: var(--eh-tabs-height);
    white-space: nowrap;
  }

  &__item {
    display: inline-flex;
    gap: 4px;
    align-items: center;
    height: 26px;
    padding: 0 10px;
    font-size: 12.5px;
    color: var(--el-text-color-regular);
    border: 1px solid var(--eh-border);
    border-radius: 4px;

    &:hover {
      color: var(--el-color-primary);
    }

    &.active {
      color: #fff;
      background: var(--el-color-primary);
      border-color: var(--el-color-primary);
    }
  }

  &__close {
    border-radius: 50%;

    &:hover {
      background: rgba(0, 0, 0, 0.15);
    }
  }
}
</style>
