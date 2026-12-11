<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import { useAiStore } from '@/stores/ai'
import type { Id } from '@/types/common'
import type { ActionView, ChatEvent, ConversationView, MessageView } from '@/types/ai'
import JsonBlock from '@/components/common/JsonBlock.vue'
import ActionCard from './ActionCard.vue'
import MarkdownText from './MarkdownText.vue'

/**
 * 对话面板（AI 助手页和右下角悬浮入口共用）：流式显示回答；工具调用折叠展示，可以展开看参数和结果；
 * 写操作显示成待确认卡片。离开页面（组件卸载、keep-alive 隐藏）或新开对话时中止正在进行的请求。
 */
interface ToolStep {
  callId: string
  tool: string
  arguments: unknown
  done: boolean
  ok?: boolean
  summary?: string | null
  durationMs?: number | null
}

interface ChatItem {
  role: 'user' | 'assistant'
  text: string
  tools: ToolStep[]
  actions: ActionView[]
  error?: string
  streaming?: boolean
}

const emit = defineEmits<{
  /** 会话有了 ID 或标题（新会话第一次回答、标题生成后），列表可以刷新 */
  conversation: [id: Id, title: string | null]
}>()

const { t } = useI18n()
const ai = useAiStore()
const SUGGESTIONS = ['online', 'openAlarms', 'keyExpiring', 'offline', 'history'] as const

const items = ref<ChatItem[]>([])
const input = ref('')
const conversationId = ref<Id>()
const busy = ref(false)
const loadingHistory = ref(false)
const scroller = ref<HTMLDivElement>()
let abort: AbortController | null = null

const ready = computed(() => ai.ready)

function scrollDown() {
  void nextTick(() => scroller.value?.scrollTo({ top: scroller.value.scrollHeight }))
}

/** 一轮没有正常结束的原因，文案在 ai.chat.stop.<原因> */
const STOP_REASONS = ['STEP_LIMIT', 'TOKEN_BUDGET', 'TIMEOUT', 'TRUNCATED', 'REFUSED', 'FAILED']

function onEvent(item: ChatItem, e: ChatEvent, signal: AbortSignal) {
  switch (e.type) {
    case 'start': {
      if (signal.aborted) break
      const first = conversationId.value !== e.conversationId
      conversationId.value = e.conversationId
      if (first) emit('conversation', e.conversationId, e.title)
      break
    }
    case 'text':
      item.text += e.text
      break
    case 'tool_call':
      item.tools.push({ callId: e.callId, tool: e.tool, arguments: e.arguments, done: false })
      break
    case 'tool_result': {
      const result = { done: true, ok: e.outcome !== 'ERROR', summary: e.summary, durationMs: e.durationMs }
      const step = item.tools.find((s) => s.callId === e.callId)
      if (step) Object.assign(step, result)
      else item.tools.push({ callId: e.callId, tool: e.tool, arguments: null, ...result })
      break
    }
    case 'confirm':
      if (!item.actions.some((a) => a.id === e.action.id)) item.actions.push(e.action)
      void ai.refreshPending()
      break
    case 'error':
      item.error = e.message || t('ai.chat.failed')
      break
    case 'done':
      // 流式片段可能不全，以 done 里的全文为准
      if (e.text) item.text = e.text
      if (e.stop !== 'FINISHED' && !item.error)
        item.error = STOP_REASONS.includes(e.stop) ? t(`ai.chat.stop.${e.stop}`) : e.stop
      if (!signal.aborted) emit('conversation', e.conversationId, null)
      break
  }
  scrollDown()
}

async function send(text = input.value) {
  const message = text.trim()
  if (!message || busy.value || !ready.value) return
  input.value = ''
  items.value.push({ role: 'user', text: message, tools: [], actions: [] })
  items.value.push({ role: 'assistant', text: '', tools: [], actions: [], streaming: true })
  // 推进数组后再取出，拿到的是响应式代理，流式更新才能刷新界面
  const item = items.value[items.value.length - 1]!
  scrollDown()
  busy.value = true
  const controller = new AbortController()
  abort = controller
  try {
    await aiApi.chat(
      { conversationId: conversationId.value, message },
      (e) => onEvent(item, e, controller.signal),
      controller.signal,
    )
  } catch (e) {
    item.error = (e as Error).name === 'AbortError' ? t('ai.chat.stopped') : (e as Error).message
  } finally {
    item.streaming = false
    // 工具没回结果就结束了：不再转圈
    item.tools.forEach((s) => (s.done = true))
    if (abort === controller) {
      busy.value = false
      abort = null
    }
  }
}

function stop() {
  abort?.abort()
  abort = null
  busy.value = false
}

function newConversation() {
  stop()
  items.value = []
  conversationId.value = undefined
  input.value = ''
}

/** 把存档的消息还原成界面上的对话：工具结果挂到上一条助手消息下，确认卡片用消息里带的当前状态 */
async function load(c: ConversationView) {
  stop()
  loadingHistory.value = true
  items.value = []
  conversationId.value = c.id
  try {
    const messages: MessageView[] = await aiApi.messages(c.id)
    const restored: ChatItem[] = []
    let current: ChatItem | null = null
    for (const m of messages) {
      if (m.role === 'USER') {
        current = null
        restored.push({ role: 'user', text: m.content ?? '', tools: [], actions: [] })
      } else if (m.role === 'ASSISTANT') {
        if (!current) {
          current = { role: 'assistant', text: '', tools: [], actions: [] }
          restored.push(current)
        }
        if (m.content) current.text += (current.text ? '\n\n' : '') + m.content
        m.toolCalls?.forEach((call) =>
          current!.tools.push({ callId: call.id, tool: call.name, arguments: call.arguments, done: true }),
        )
      } else if (current) {
        const step = current.tools.find((s) => s.callId === m.toolCallId)
        if (step) Object.assign(step, { ok: !m.error, summary: m.content?.slice(0, 300) ?? null })
        if (m.action && !current.actions.some((a) => a.id === m.action!.id)) current.actions.push(m.action)
      }
    }
    if (conversationId.value !== c.id) return
    items.value = restored
    scrollDown()
  } catch {
    // 已提示
  } finally {
    loadingHistory.value = false
  }
}

function replaceAction(item: ChatItem, updated: ActionView) {
  const i = item.actions.findIndex((a) => a.id === updated.id)
  if (i >= 0) item.actions[i] = updated
  void ai.refreshPending()
}

function onKeydown(evt: Event | KeyboardEvent) {
  const e = evt as KeyboardEvent
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    void send()
  }
}

onDeactivated(stop)
onBeforeUnmount(stop)

defineExpose({ newConversation, load, stop, conversationId })
</script>

<template>
  <div class="chat">
    <div ref="scroller" v-loading="loadingHistory" class="chat__body">
      <div v-if="!items.length && !loadingHistory" class="chat__welcome">
        <p>{{ t('ai.chat.welcome') }}</p>
        <el-button
          v-for="k in SUGGESTIONS"
          :key="k"
          size="small"
          round
          :disabled="!ready"
          @click="send(t(`ai.chat.suggestion.${k}`))"
        >
          {{ t(`ai.chat.suggestion.${k}`) }}
        </el-button>
        <p class="chat__hint">{{ t('ai.chat.writeHint') }}</p>
      </div>
      <div v-for="(item, i) in items" :key="i" class="msg" :class="item.role">
        <div v-if="item.role === 'user'" class="msg__bubble">{{ item.text }}</div>
        <template v-else>
          <el-collapse v-if="item.tools.length" class="msg__tools">
            <el-collapse-item :title="t('ai.chat.toolCalls', { n: item.tools.length })">
              <div v-for="(step, si) in item.tools" :key="`${step.callId}-${si}`" class="tool">
                <div class="tool__head">
                  <el-icon v-if="!step.done" class="is-loading"><Loading /></el-icon>
                  <el-icon v-else-if="step.ok === false" color="var(--el-color-danger)">
                    <CircleClose />
                  </el-icon>
                  <el-icon v-else color="var(--el-color-success)"><CircleCheck /></el-icon>
                  <span class="mono">{{ step.tool }}</span>
                  <span v-if="step.durationMs != null" class="muted">{{ step.durationMs }} ms</span>
                </div>
                <JsonBlock v-if="step.arguments != null" :value="step.arguments" max-height="100px" />
                <div v-if="step.summary" class="tool__summary muted">{{ step.summary }}</div>
              </div>
            </el-collapse-item>
          </el-collapse>
          <MarkdownText v-if="item.text" :text="item.text" />
          <div v-else-if="item.streaming" class="muted">
            <el-icon class="is-loading"><Loading /></el-icon>
            {{ t('ai.chat.thinking') }}
          </div>
          <ActionCard
            v-for="a in item.actions"
            :key="a.id"
            :action="a"
            @updated="(u: ActionView) => replaceAction(item, u)"
          />
          <el-alert
            v-if="item.error"
            :title="item.error"
            type="warning"
            :closable="false"
            class="msg__error"
          />
        </template>
      </div>
    </div>
    <footer class="chat__input">
      <el-input
        v-model="input"
        type="textarea"
        :autosize="{ minRows: 2, maxRows: 6 }"
        maxlength="4000"
        :disabled="!ready"
        :placeholder="t('ai.chat.placeholder')"
        @keydown="onKeydown"
      />
      <el-button v-if="busy" type="danger" plain @click="stop">
        <el-icon><VideoPause /></el-icon>
        {{ t('ai.chat.stopButton') }}
      </el-button>
      <el-button v-else type="primary" :disabled="!input.trim() || !ready" @click="send()">
        <el-icon><Promotion /></el-icon>
        {{ t('common.action.send') }}
      </el-button>
    </footer>
  </div>
</template>

<style scoped lang="scss">
.chat {
  display: flex;
  flex-direction: column;
  gap: 8px;
  height: 100%;
  min-height: 0;

  &__body {
    flex: 1;
    min-height: 0;
    padding-right: 4px;
    overflow-y: auto;
  }

  &__welcome {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    padding: 20px 4px;
    color: var(--el-text-color-secondary);

    p {
      width: 100%;
      margin: 0 0 8px;
      font-size: 13px;
    }

    .chat__hint {
      margin-top: 8px;
      font-size: 12px;
      line-height: 1.7;
    }

    .el-button {
      margin: 0;
    }
  }

  &__input {
    display: flex;
    gap: 8px;
    align-items: flex-end;
  }
}

.msg {
  margin: 10px 0;

  &.user {
    display: flex;
    justify-content: flex-end;
  }

  &__bubble {
    max-width: 85%;
    padding: 8px 12px;
    font-size: 13.5px;
    color: #fff;
    white-space: pre-wrap;
    background: var(--el-color-primary);
    border-radius: 10px 10px 2px 10px;
  }

  &__tools {
    margin-bottom: 6px;
    --el-collapse-header-height: 30px;
    --el-collapse-header-font-size: 12.5px;
  }

  &__error {
    margin-top: 6px;
  }
}

.tool {
  padding: 6px 0;
  border-bottom: 1px dashed var(--eh-border);

  &__head {
    display: flex;
    gap: 6px;
    align-items: center;
    margin-bottom: 4px;
    font-size: 12.5px;
  }

  &__summary {
    margin-top: 4px;
    font-size: 12px;
    white-space: pre-wrap;
  }
}
</style>
