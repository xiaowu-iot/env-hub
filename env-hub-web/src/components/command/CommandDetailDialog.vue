<script setup lang="ts">
import { computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useCommandTrack } from '@/composables/useCommandTrack'
import type { Id } from '@/types/common'
import { formatTime } from '@/utils/format'
import CommandTimeline from './CommandTimeline.vue'

/** 命令详情：参数、时间线；命令没结束时继续轮询，关掉弹窗就停 */
const props = defineProps<{ commandId: Id | null }>()
const visible = defineModel<boolean>({ required: true })
const { t, te } = useI18n()
const track = useCommandTrack()

watch(
  () => [visible.value, props.commandId] as const,
  ([v, id]) => {
    if (v && id) track.start(id)
    else track.stop()
  },
  { immediate: true },
)

const d = computed(() => track.detail.value)
const params = computed(() => {
  const p = d.value?.params
  return p && typeof p === 'object' ? Object.entries(p) : []
})
const cnName = (cn: string) => (te(`hj212.cn.${cn}`) ? t(`hj212.cn.${cn}`) : (d.value?.cnName ?? ''))
</script>

<template>
  <el-dialog v-model="visible" :title="t('command.detail.title')" width="720px">
    <div v-if="d" class="cmd-detail">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item :label="t('ledger.command.cn')">
          <span class="mono">{{ d.cn }}</span>
          {{ cnName(d.cn) }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('command.record.device')">
          {{ d.siteName ?? '—' }}
          <span class="mono muted">{{ d.mn }}</span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('ledger.command.sentAt')">
          {{ formatTime(d.sentAt) }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('command.detail.finishedAt')">
          {{ formatTime(d.finishedAt) }}
        </el-descriptions-item>
        <el-descriptions-item label="QN">
          <span class="mono">{{ d.qn ?? '—' }}</span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('ledger.command.attempts')">{{ d.attempts }}</el-descriptions-item>
        <el-descriptions-item :label="t('command.record.params')" :span="2">
          <template v-if="params.length">
            <div v-for="[k, v] in params" :key="k" class="mono">{{ k }}={{ v }}</div>
          </template>
          <span v-else class="mono muted">{{ d.payload || '—' }}</span>
        </el-descriptions-item>
      </el-descriptions>
      <div class="section">{{ t('command.timeline.title') }}</div>
      <CommandTimeline :detail="d" :watching="track.watching.value" />
    </div>
    <div v-else v-loading="true" class="cmd-loading" />
  </el-dialog>
</template>

<style scoped>
.section {
  margin: 16px 0 10px;
  font-weight: 600;
}

.cmd-loading {
  height: 160px;
}
</style>
