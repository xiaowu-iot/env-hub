<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { ElMessage } from 'element-plus'
import { forwardApi } from '@/api/forward'
import type { Id } from '@/types/common'
import type { ForwardBinding, ForwardDataType, ForwardTarget } from '@/types/forward'
import { rangeShortcuts } from '@/utils/dates'
import { dataTypeName } from '@/utils/forward'

/**
 * 按时间段补发：从本地库取这段时间的数据重新组包排进转发队列（只有重组模式支持），
 * 目标是 2025 时补发的数据带 RF=1。可以只补部分数采仪、部分数据类型。
 */
const props = defineProps<{ targets: ForwardTarget[]; bindings: ForwardBinding[] }>()
const emit = defineEmits<{ queued: [targetId: Id] }>()
const { t } = useI18n()

const visible = ref(false)
const saving = ref(false)
const form = reactive({
  targetId: '' as Id,
  dauIds: [] as Id[],
  dataTypes: [] as ForwardDataType[],
  range: null as [Date, Date] | null,
})

const rebuildTargets = computed(() => props.targets.filter((x) => x.mode === 'REBUILD'))
const target = computed(() => props.targets.find((x) => x.id === form.targetId) ?? null)
const daus = computed(() => props.bindings.filter((b) => b.targetId === form.targetId))
const types = computed<ForwardDataType[]>(() => target.value?.dataTypes ?? [])

function changeTarget(id: Id) {
  form.targetId = id
  form.dauIds = []
  form.dataTypes = [...types.value]
}

function open(targetId?: Id, range?: [Date, Date] | null) {
  const id =
    targetId && rebuildTargets.value.some((x) => x.id === targetId) ? targetId : rebuildTargets.value[0]?.id
  changeTarget(id ?? '')
  form.range = range ?? [dayjs().subtract(6, 'hour').startOf('hour').toDate(), new Date()]
  visible.value = true
}

async function submit() {
  if (!form.targetId) return
  if (!form.dataTypes.length) {
    ElMessage.warning(t('forward.replay.typesRequired'))
    return
  }
  if (!form.range) {
    ElMessage.warning(t('forward.replay.rangeRequired'))
    return
  }
  saving.value = true
  try {
    const r = await forwardApi.replay(form.targetId, {
      dauIds: form.dauIds.length ? form.dauIds : undefined,
      dataTypes: form.dataTypes,
      begin: form.range[0].toISOString(),
      end: form.range[1].toISOString(),
    })
    ElMessage.success(t('forward.replay.queued', { n: r?.queued ?? 0 }))
    visible.value = false
    emit('queued', form.targetId)
  } catch {
    // 已提示
  } finally {
    saving.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <el-dialog v-model="visible" :title="t('forward.replay.title')" width="600px">
    <el-alert type="warning" :closable="false" show-icon :title="t('forward.replay.note')" class="fr-note" />
    <el-form label-width="120px">
      <el-form-item :label="t('forward.binding.target')">
        <el-select :model-value="form.targetId" style="width: 100%" @change="changeTarget">
          <el-option v-for="x in rebuildTargets" :key="x.id" :label="x.name" :value="x.id" />
        </el-select>
        <div v-if="!rebuildTargets.length" class="muted fr-hint">{{ t('forward.replay.noRebuild') }}</div>
      </el-form-item>
      <el-form-item :label="t('forward.replay.range')">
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
      <el-form-item :label="t('forward.target.dataTypes')">
        <el-checkbox-group v-model="form.dataTypes">
          <el-checkbox v-for="d in types" :key="d" :value="d">{{ dataTypeName(d) }}</el-checkbox>
        </el-checkbox-group>
        <div class="muted fr-hint">{{ t('forward.replay.typesHint') }}</div>
      </el-form-item>
      <el-form-item :label="t('forward.replay.daus')">
        <el-select
          v-model="form.dauIds"
          multiple
          collapse-tags
          collapse-tags-tooltip
          filterable
          :placeholder="t('forward.replay.dausPh')"
          style="width: 100%"
        >
          <el-option v-for="b in daus" :key="b.dauId" :label="b.siteName ?? b.mn ?? b.dauId" :value="b.dauId">
            {{ b.siteName ?? '—' }}
            <span class="muted mono fr-extra">{{ b.mn }}</span>
          </el-option>
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button type="warning" :loading="saving" :disabled="!form.targetId" @click="submit">
        {{ t('forward.replay.submit') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.fr-note {
  margin-bottom: 14px;
}

.fr-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}

.fr-extra {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}
</style>
