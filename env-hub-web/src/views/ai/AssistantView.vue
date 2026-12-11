<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { confirmAction } from '@/composables/useConfirm'
import { useAiStore } from '@/stores/ai'
import type { Id } from '@/types/common'
import type { ConversationView } from '@/types/ai'
import { formatRelative } from '@/utils/format'
import AiChat from '@/components/ai/AiChat.vue'
import AiStatusAlert from '@/components/ai/AiStatusAlert.vue'

/**
 * AI 助手：左边会话列表（新建、删除），右边对话。用自然语言查站点、数据、报警、设备状态；
 * 下发命令、确认 / 关闭报警会先出确认卡片。没开 AI 或没配模型时顶部给出引导。
 */
const { t } = useI18n()
const ai = useAiStore()
const chat = ref<InstanceType<typeof AiChat>>()
const conversations = shallowRef<ConversationView[]>([])
const loading = ref(false)
const activeId = ref<Id>()

async function loadConversations() {
  if (!ai.enabled) return
  loading.value = true
  try {
    conversations.value = (await aiApi.conversations({ page: 1, size: 50 })).items
  } catch {
    conversations.value = []
  } finally {
    loading.value = false
  }
}

function newConversation() {
  activeId.value = undefined
  chat.value?.newConversation()
}

function open(c: ConversationView) {
  if (activeId.value === c.id) return
  activeId.value = c.id
  void chat.value?.load(c)
}

async function remove(c: ConversationView) {
  const ok = await confirmAction(
    t('ai.chat.confirmDelete', { title: c.title || t('ai.chat.untitled') }),
    () => aiApi.removeConversation(c.id),
    { danger: true },
  )
  if (!ok) return
  if (activeId.value === c.id) newConversation()
  void loadConversations()
}

function onConversation(id: Id) {
  activeId.value = id
  void loadConversations()
}

onMounted(async () => {
  await ai.loadStatus(true)
  void loadConversations()
})
</script>

<template>
  <div class="eh-page assistant">
    <AiStatusAlert need-model />
    <div class="assistant__main">
      <aside class="eh-card assistant__list">
        <el-button type="primary" class="assistant__new" :disabled="!ai.enabled" @click="newConversation">
          <el-icon><Plus /></el-icon>
          {{ t('ai.chat.newChat') }}
        </el-button>
        <div v-loading="loading" class="assistant__items">
          <div
            v-for="c in conversations"
            :key="c.id"
            class="conv"
            :class="{ active: c.id === activeId }"
            @click="open(c)"
          >
            <div class="conv__title ellipsis">{{ c.title || t('ai.chat.untitled') }}</div>
            <div class="conv__meta muted">
              <span>{{ formatRelative(c.lastActiveAt ?? c.updatedAt ?? c.createdAt) }}</span>
              <el-button link type="danger" size="small" class="conv__del" @click.stop="remove(c)">
                <el-icon><Delete /></el-icon>
              </el-button>
            </div>
          </div>
          <div v-if="!loading && !conversations.length" class="muted assistant__empty">
            {{ t('ai.chat.noHistory') }}
          </div>
        </div>
      </aside>
      <section class="eh-card assistant__chat">
        <AiChat ref="chat" @conversation="onConversation" />
      </section>
    </div>
  </div>
</template>

<style scoped lang="scss">
.assistant {
  overflow: hidden;
}

.assistant__main {
  display: flex;
  flex: 1;
  gap: var(--eh-page-padding);
  min-height: 0;
}

.assistant__list {
  display: flex;
  flex: none;
  flex-direction: column;
  gap: 10px;
  width: 260px;
  min-height: 0;
}

.assistant__new {
  width: 100%;
}

.assistant__items {
  flex: 1;
  min-height: 80px;
  overflow-y: auto;
}

.assistant__empty {
  padding: 20px 0;
  font-size: 13px;
  text-align: center;
}

.assistant__chat {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.conv {
  padding: 8px 10px;
  margin-bottom: 4px;
  cursor: pointer;
  border-radius: 6px;

  &:hover {
    background: var(--el-fill-color-light);
  }

  &.active {
    background: var(--el-color-primary-light-9);
  }

  &__title {
    font-size: 13.5px;
  }

  &__meta {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;
  }

  &__del {
    visibility: hidden;
  }

  &:hover &__del {
    visibility: visible;
  }
}

@media (max-width: 800px) {
  .assistant__main {
    flex-direction: column;
  }

  .assistant__list {
    width: auto;
    max-height: 200px;
  }
}
</style>
