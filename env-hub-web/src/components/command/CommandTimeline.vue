<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { CommandDetail, CommandEvent, CommandEventKind } from '@/types/command'
import { formatTime } from '@/utils/format'
import { isFinal } from '@/composables/useCommandWatch'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'

/**
 * 命令执行时间线：已发送 → 9011 请求应答 → 收到数据 → 9012 执行结果（或超时、出错）。
 * 后端给了 events 就按事件画；老记录没有事件时按记录里的时间和返回码拼出来。
 */
const props = defineProps<{ detail: CommandDetail | null; watching?: boolean }>()
const { t, te } = useI18n()

const events = computed<CommandEvent[]>(() => {
  const d = props.detail
  if (!d) return []
  if (d.events?.length) return [...d.events].sort((a, b) => Date.parse(a.at) - Date.parse(b.at))
  const list: CommandEvent[] = []
  if (d.sentAt) list.push({ at: d.sentAt, kind: 'SENT', summary: d.qn ? `QN=${d.qn}` : null })
  if (d.qnRtn != null)
    list.push({ at: d.acceptedAt ?? d.sentAt ?? '', kind: 'QN_RTN', summary: `QnRtn=${d.qnRtn}` })
  if (d.dataCount)
    list.push({
      at: d.finishedAt ?? '',
      kind: 'DATA',
      summary: t('command.timeline.dataCount', { n: d.dataCount }),
    })
  if (d.exeRtn != null) list.push({ at: d.finishedAt ?? '', kind: 'EXE_RTN', summary: `ExeRtn=${d.exeRtn}` })
  else if (d.status === 'TIMEOUT') list.push({ at: d.finishedAt ?? '', kind: 'TIMEOUT', summary: d.error })
  else if (d.status === 'ERROR' || d.status === 'FAILED')
    list.push({ at: d.finishedAt ?? '', kind: 'ERROR', summary: d.error })
  return list
})

const TYPE: Record<CommandEventKind, 'primary' | 'success' | 'warning' | 'danger' | 'info'> = {
  SENT: 'info',
  RESENT: 'warning',
  QN_RTN: 'primary',
  DATA: 'primary',
  EXE_RTN: 'success',
  TIMEOUT: 'danger',
  ERROR: 'danger',
}

function typeOf(e: CommandEvent) {
  if (e.kind === 'EXE_RTN' && props.detail && ['FAILED', 'NO_DATA'].includes(props.detail.status))
    return props.detail.status === 'NO_DATA' ? 'warning' : 'danger'
  if (e.kind === 'QN_RTN' && props.detail?.status === 'REJECTED') return 'danger'
  return TYPE[e.kind] ?? 'info'
}

const kindLabel = (k: CommandEventKind) =>
  te(`command.timeline.kind.${k}`) ? t(`command.timeline.kind.${k}`) : k
const running = computed(() => !!props.detail && !isFinal(props.detail.status))

/** 回传数据的字段（如 1011 的 SystemTime），最多列 8 个 */
function dataText(e: CommandEvent): string {
  if (e.kind !== 'DATA' || !e.data || typeof e.data !== 'object') return ''
  const entries = Object.entries(e.data as Record<string, unknown>)
  const shown = entries.slice(0, 8).map(([k, v]) => `${k}=${String(v)}`)
  return shown.join('; ') + (entries.length > 8 ? ' …' : '')
}
</script>

<template>
  <div class="cmd-tl">
    <div v-if="detail" class="tl-head">
      <span class="mono">{{ detail.cn }}</span>
      <span class="muted">#{{ detail.id }}</span>
      <CommandStatusTag :status="detail.status" />
      <el-icon v-if="running && watching" class="is-loading tl-spin"><Loading /></el-icon>
    </div>
    <el-timeline v-if="events.length" class="tl">
      <el-timeline-item
        v-for="(e, i) in events"
        :key="i"
        :type="typeOf(e)"
        :timestamp="formatTime(e.at, 'HH:mm:ss.SSS')"
        placement="top"
      >
        <div class="tl-kind">{{ kindLabel(e.kind) }}</div>
        <div v-if="e.text || e.summary" class="muted tl-summary">{{ e.text || e.summary }}</div>
        <div v-if="dataText(e)" class="mono tl-summary">{{ dataText(e) }}</div>
      </el-timeline-item>
      <el-timeline-item v-if="running" type="info" hollow>
        <span class="muted">{{ t('command.timeline.waiting') }}</span>
      </el-timeline-item>
    </el-timeline>
    <el-empty v-else :image-size="64" :description="t('command.timeline.empty')" />
    <div v-if="detail?.error && !running" class="tl-error">{{ detail.error }}</div>
    <div class="muted tl-note">{{ t('command.timeline.note') }}</div>
  </div>
</template>

<style scoped>
.tl-head {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 12px;
}

.tl-spin {
  color: var(--el-color-primary);
}

.tl {
  padding-left: 2px;
}

.tl-kind {
  font-weight: 600;
}

.tl-summary {
  margin-top: 2px;
  font-size: 12.5px;
  word-break: break-all;
}

.tl-error {
  margin-bottom: 8px;
  font-size: 12.5px;
  color: var(--el-color-danger);
}

.tl-note {
  padding-top: 10px;
  font-size: 12px;
  line-height: 1.6;
  border-top: 1px dashed var(--eh-border);
}
</style>
