<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { aiApi } from '@/api/ai'
import { useInterval } from '@/composables/useInterval'
import { useAiStore } from '@/stores/ai'
import type { ConversationView } from '@/types/ai'
import { formatRelative } from '@/utils/format'
import AiChat from './AiChat.vue'
import AiStatusAlert from './AiStatusAlert.vue'

/**
 * 右下角的全局助手入口：AI 开着时显示（AI 助手页本身不显示），点开是一个抽屉，和助手页用同一个对话面板。
 * 关掉抽屉时中止正在进行的回答。待确认动作（含 MCP 客户端提出的）每分钟查一次个数，有就在入口和菜单上显示角标。
 */
const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const ai = useAiStore()
const chat = ref<InstanceType<typeof AiChat>>()
const history = shallowRef<ConversationView[]>([])
const historyVisible = ref(false)

onMounted(() => void ai.loadStatus())
useInterval(() => void ai.loadStatus().then(() => ai.refreshPending()), 60_000, { immediate: true })

const visible = computed(() => ai.enabled && route.name !== 'ai-assistant')

watch(
  () => ai.drawerOpen,
  (open) => {
    if (open) void ai.loadStatus(true)
    else chat.value?.stop()
  },
)

async function openHistory() {
  historyVisible.value = true
  history.value = (await aiApi.conversations({ page: 1, size: 30 }).catch(() => null))?.items ?? []
}

function pick(c: ConversationView) {
  historyVisible.value = false
  void chat.value?.load(c)
}

function openPage() {
  ai.drawerOpen = false
  void router.push('/ai-assistant')
}

function openActions() {
  ai.drawerOpen = false
  void router.push({ path: '/ai-assistant', query: { tab: 'actions' } })
}
</script>

<template>
  <template v-if="visible">
    <el-badge
      :value="ai.pendingActions"
      :hidden="!ai.pendingActions"
      :max="99"
      class="ai-fab"
      :title="ai.pendingActions ? t('ai.action.pendingCount', { n: ai.pendingActions }) : t('ai.chat.fab')"
      @click="ai.drawerOpen = true"
    >
      <el-icon :size="22"><MagicStick /></el-icon>
    </el-badge>
    <el-drawer v-model="ai.drawerOpen" size="500px" :with-header="false" class="ai-drawer">
      <div class="ai-drawer__wrap">
        <header class="ai-drawer__head">
          <el-icon :size="18" color="var(--el-color-primary)"><MagicStick /></el-icon>
          <span class="flex-1">{{ t('menu.aiAssistant') }}</span>
          <el-button
            v-if="ai.pendingActions"
            type="warning"
            plain
            size="small"
            :title="t('ai.action.pendingCount', { n: ai.pendingActions })"
            @click="openActions"
          >
            {{ t('ai.action.tab') }} {{ ai.pendingActions }}
          </el-button>
          <el-button text size="small" :title="t('ai.chat.history')" @click="openHistory">
            <el-icon><Clock /></el-icon>
          </el-button>
          <el-button text size="small" :title="t('ai.chat.newChat')" @click="chat?.newConversation()">
            <el-icon><Plus /></el-icon>
          </el-button>
          <el-button text size="small" :title="t('ai.chat.openPage')" @click="openPage">
            <el-icon><FullScreen /></el-icon>
          </el-button>
          <el-button text size="small" :title="t('common.action.close')" @click="ai.drawerOpen = false">
            <el-icon><Close /></el-icon>
          </el-button>
        </header>
        <AiStatusAlert need-model />
        <AiChat ref="chat" class="flex-1" />
      </div>

      <el-dialog v-model="historyVisible" :title="t('ai.chat.history')" width="440px" append-to-body>
        <el-empty v-if="!history.length" :description="t('ai.chat.noHistory')" :image-size="56" />
        <div v-for="c in history" :key="c.id" class="history" @click="pick(c)">
          <span class="ellipsis flex-1">{{ c.title || t('ai.chat.untitled') }}</span>
          <span class="muted">{{ formatRelative(c.lastActiveAt ?? c.createdAt) }}</span>
        </div>
      </el-dialog>
    </el-drawer>
  </template>
</template>

<style scoped lang="scss">
.ai-fab {
  position: fixed;
  right: 24px;
  bottom: 24px;
  z-index: 2000;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 46px;
  height: 46px;
  color: #fff;
  cursor: pointer;
  background: var(--el-color-primary);
  border-radius: 50%;
  box-shadow: 0 4px 14px rgb(0 0 0 / 18%);
  transition: transform 0.15s ease;

  &:hover {
    transform: scale(1.06);
  }
}

.ai-drawer__wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
  height: 100%;
}

.ai-drawer__head {
  display: flex;
  gap: 6px;
  align-items: center;
  padding-bottom: 8px;
  font-weight: 600;
  border-bottom: 1px solid var(--eh-border);

  .el-button {
    margin: 0;
  }
}

.history {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 8px 6px;
  cursor: pointer;
  border-radius: 4px;

  &:hover {
    background: var(--el-fill-color-light);
  }
}
</style>
