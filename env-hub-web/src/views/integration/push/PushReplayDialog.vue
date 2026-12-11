<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { ElMessage } from 'element-plus'
import { pushApi } from '@/api/push'
import type { PushDataTypeInfo, SubscriptionView } from '@/types/push'
import { rangeShortcuts } from '@/utils/dates'

/**
 * 按时段补推：从库里读这段时间的实时 / 统计数据，按订阅的范围、周期、因子、过滤条件和模板重新推一遍。
 * 只能补 data.rtd、data.stat；超过单次上限时后端只补前面一部分（truncated），提示缩小时间段再补。
 */
const props = defineProps<{ dataTypes: PushDataTypeInfo[] }>()
const { t } = useI18n()
const REPLAYABLE = ['data.rtd', 'data.stat']

const visible = ref(false)
const saving = ref(false)
const sub = ref<SubscriptionView | null>(null)
const form = reactive({ dataTypes: [] as string[], range: null as [Date, Date] | null })

const types = computed(() => (sub.value?.eventTypes ?? []).filter((e) => REPLAYABLE.includes(e)))
const label = (code: string) => props.dataTypes.find((d) => d.code === code)?.label ?? code

function open(row: SubscriptionView) {
  sub.value = row
  form.dataTypes = [...types.value]
  form.range = [dayjs().subtract(6, 'hour').startOf('hour').toDate(), new Date()]
  visible.value = true
}

async function submit() {
  if (!sub.value) return
  if (!form.range) {
    ElMessage.warning(t('push.replay.rangeRequired'))
    return
  }
  saving.value = true
  try {
    const r = await pushApi.replay({
      subscriptionId: sub.value.id,
      dataTypes: form.dataTypes.length ? form.dataTypes : undefined,
      begin: form.range[0].toISOString(),
      end: form.range[1].toISOString(),
    })
    if (r?.truncated) ElMessage.warning(t('push.replay.truncated', { n: r.queued }))
    else ElMessage.success(t('push.replay.queued', { n: r?.queued ?? 0 }))
    visible.value = false
  } catch {
    // 已提示
  } finally {
    saving.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <el-dialog v-model="visible" :title="t('push.replay.title', { name: sub?.name ?? '' })" width="560px">
    <el-alert type="info" :closable="false" show-icon :title="t('push.replay.note')" class="pr-note" />
    <el-form label-width="110px">
      <el-form-item :label="t('push.replay.range')">
        <el-date-picker
          v-model="form.range"
          type="datetimerange"
          :shortcuts="rangeShortcuts"
          format="YYYY-MM-DD HH:mm"
          :start-placeholder="t('alarm.list.rangeStart')"
          :end-placeholder="t('alarm.list.rangeEnd')"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item :label="t('push.sub.dataTypes')">
        <el-checkbox-group v-model="form.dataTypes">
          <el-checkbox v-for="d in types" :key="d" :value="d">{{ label(d) }}</el-checkbox>
        </el-checkbox-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button type="warning" :loading="saving" @click="submit">{{ t('push.replay.submit') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pr-note {
  margin-bottom: 14px;
}
</style>
