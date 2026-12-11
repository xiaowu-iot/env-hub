<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { alarmApi } from '@/api/alarm'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { Alarm } from '@/types/alarm'
import { alarmTypeName, alarmValue, levelOf, statusOf } from '@/utils/alarm'
import { formatDuration, formatTime } from '@/utils/format'

/**
 * 报警详情抽屉：值、限值、次数、站点和数采仪，时间线（首次、最近、恢复、确认、关闭），
 * 有处置权限时填备注确认或关闭。处置成功后发出 `handled`，列表自己刷新。
 */
const props = defineProps<{ alarmId: Id | null }>()
const visible = defineModel<boolean>({ default: false })
const emit = defineEmits<{ handled: [alarm: Alarm] }>()
const { t } = useI18n()
const { can } = usePermission()

const alarm = shallowRef<Alarm | null>(null)
const loading = ref(false)
const remark = ref('')
const saving = ref<'ack' | 'close' | null>(null)

async function load() {
  const id = props.alarmId
  if (!id) return
  loading.value = true
  try {
    const a = await alarmApi.get(id)
    if (id === props.alarmId) alarm.value = a
  } catch {
    alarm.value = null
  } finally {
    loading.value = false
  }
}

watch(
  () => [visible.value, props.alarmId] as const,
  ([v]) => {
    if (!v) return
    alarm.value = null
    remark.value = ''
    void load()
  },
  { immediate: true },
)

interface Step {
  at: string
  title: string
  text?: string
  type: 'primary' | 'success' | 'warning' | 'danger' | 'info'
}

const steps = computed<Step[]>(() => {
  const a = alarm.value
  if (!a) return []
  const out: Step[] = [
    {
      at: a.firstAt,
      title: t('alarm.detail.firstAt'),
      text: t('alarm.detail.valueLine', { value: alarmValue(a.value), limit: alarmValue(a.limitValue) }),
      type: 'danger',
    },
  ]
  if (a.lastAt && a.lastAt !== a.firstAt)
    out.push({
      at: a.lastAt,
      title: t('alarm.detail.lastAt'),
      text: t('alarm.detail.countLine', { n: a.count }),
      type: 'warning',
    })
  if (a.recoveredAt) out.push({ at: a.recoveredAt, title: t('alarm.detail.recovered'), type: 'success' })
  const who = (by: string | null | undefined, note: string | null | undefined) =>
    [by, note].filter(Boolean).join(t('alarm.detail.byNoteSep')) || undefined
  if (a.ackAt)
    out.push({
      at: a.ackAt,
      title: t('alarm.detail.acked'),
      text: who(a.ackBy, a.ackRemark),
      type: 'primary',
    })
  if (a.closeAt)
    out.push({
      at: a.closeAt,
      title: t('alarm.detail.closed'),
      text: who(a.closeBy, a.closeRemark),
      type: 'info',
    })
  return out.sort((x, y) => Date.parse(x.at) - Date.parse(y.at))
})

const duration = computed(() => {
  const a = alarm.value
  if (!a) return null
  const end = a.recoveredAt ?? a.closeAt ?? new Date().toISOString()
  return (Date.parse(end) - Date.parse(a.firstAt)) / 1000
})

async function handle(kind: 'ack' | 'close') {
  const a = alarm.value
  if (!a) return
  saving.value = kind
  try {
    if (kind === 'ack') await alarmApi.ack(a.id, remark.value.trim())
    else await alarmApi.close(a.id, remark.value.trim())
    ElMessage.success(kind === 'ack' ? t('alarm.list.ackDone') : t('alarm.list.closeDone'))
    remark.value = ''
    await load()
    if (alarm.value) emit('handled', alarm.value)
  } catch {
    // 已提示
  } finally {
    saving.value = null
  }
}
</script>

<template>
  <el-drawer v-model="visible" :title="t('alarm.detail.title')" size="480px">
    <div v-loading="loading" class="ad">
      <template v-if="alarm">
        <div class="ad__head">
          <el-tag :type="levelOf(alarm.level).type" effect="dark" size="small">
            {{ levelOf(alarm.level).label }}
          </el-tag>
          <b>{{ alarmTypeName(alarm.type, alarm.typeName) }}</b>
          <el-tag :type="statusOf(alarm.status).type" size="small">{{ statusOf(alarm.status).label }}</el-tag>
          <el-tag v-if="alarm.recoveredAt" type="success" size="small" effect="plain">
            {{ t('alarm.list.recovered') }}
          </el-tag>
        </div>
        <el-descriptions :column="1" border size="small" class="ad__desc">
          <el-descriptions-item :label="t('alarm.col.site')">
            <router-link
              v-if="alarm.siteId && can('monitor:view')"
              :to="{ name: 'site-detail', query: { id: alarm.siteId } }"
            >
              {{ alarm.siteName ?? alarm.siteId }}
            </router-link>
            <span v-else>{{ alarm.siteName ?? alarm.targetName ?? '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="alarm.detail" :label="t('alarm.detail.detail')">
            {{ alarm.detail }}
          </el-descriptions-item>
          <el-descriptions-item label="MN">
            <span class="mono">{{ alarm.mn ?? '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item :label="t('alarm.col.factor')">
            <template v-if="alarm.factorCode">
              {{ alarm.factorName ?? alarm.factorCode }}
              <span class="muted mono">{{ alarm.factorCode }}</span>
            </template>
            <span v-else>—</span>
          </el-descriptions-item>
          <el-descriptions-item :label="t('alarm.col.value')">
            <b class="mono text-danger">{{ alarmValue(alarm.value) }}</b>
          </el-descriptions-item>
          <el-descriptions-item :label="t('alarm.col.limit')">
            <span class="mono">{{ alarmValue(alarm.limitValue) }}</span>
          </el-descriptions-item>
          <el-descriptions-item :label="t('alarm.col.count')">{{ alarm.count }}</el-descriptions-item>
          <el-descriptions-item :label="t('alarm.detail.duration')">
            {{ formatDuration(duration) }}
          </el-descriptions-item>
          <el-descriptions-item :label="t('alarm.detail.rule')">
            {{ alarm.ruleName ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item
            v-if="alarm.remark && !alarm.ackRemark && !alarm.closeRemark"
            :label="t('common.label.remark')"
          >
            {{ alarm.remark }}
          </el-descriptions-item>
        </el-descriptions>

        <h4 class="ad__sub">{{ t('alarm.detail.timeline') }}</h4>
        <el-timeline class="ad__tl">
          <el-timeline-item
            v-for="(s, i) in steps"
            :key="i"
            :timestamp="formatTime(s.at)"
            :type="s.type"
            placement="top"
          >
            <b>{{ s.title }}</b>
            <div v-if="s.text" class="muted">{{ s.text }}</div>
          </el-timeline-item>
        </el-timeline>

        <template v-if="can('alarm:handle') && alarm.status !== 'CLOSED'">
          <h4 class="ad__sub">{{ t('alarm.detail.handle') }}</h4>
          <el-input
            v-model="remark"
            type="textarea"
            :rows="3"
            maxlength="255"
            show-word-limit
            :placeholder="t('alarm.detail.remarkPh')"
          />
          <div class="ad__acts">
            <el-button
              v-if="alarm.status === 'OPEN'"
              type="primary"
              :loading="saving === 'ack'"
              :disabled="!!saving"
              @click="handle('ack')"
            >
              {{ t('alarm.list.ack') }}
            </el-button>
            <el-button :loading="saving === 'close'" :disabled="!!saving" @click="handle('close')">
              {{ t('alarm.list.close') }}
            </el-button>
          </div>
        </template>
      </template>
      <el-empty v-else-if="!loading" :description="t('common.message.noData')" :image-size="60" />
    </div>
  </el-drawer>
</template>

<style scoped>
.ad {
  min-height: 200px;
}

.ad__head {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 12px;
  font-size: 15px;
}

.ad__sub {
  margin: 18px 0 10px;
  font-size: 13.5px;
}

.ad__tl {
  padding-left: 2px;
}

.ad__acts {
  display: flex;
  gap: 8px;
  margin-top: 10px;
}
</style>
