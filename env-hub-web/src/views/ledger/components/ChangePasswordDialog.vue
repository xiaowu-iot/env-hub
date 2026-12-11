<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormInstance, FormRules } from 'element-plus'
import { dauApi } from '@/api/ledger'
import { useCommandTrack } from '@/composables/useCommandTrack'
import type { Dau } from '@/types/ledger'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'
import CommandTimeline from '@/components/command/CommandTimeline.vue'

/**
 * 改访问密码：下发 1072，现场机回 9012 执行成功后平台才更新台账里的密码，失败不改。
 * 下发后在弹窗里跟踪命令结果。
 */
const props = defineProps<{ dau: Pick<Dau, 'id' | 'mn' | 'online'> | null }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ done: [success: boolean] }>()
const { t } = useI18n()
const track = useCommandTrack()

const formRef = ref<FormInstance>()
const form = reactive({ password: '', confirm: '' })
const sending = ref(false)

/** 访问密码：PW 字段最长 9 位；2025 的 NewPW 是 C6，版本上的细节由后端按目录校验 */
const PW_PATTERN = /^[0-9A-Za-z]{1,9}$/
const rules = computed<FormRules>(() => ({
  password: [
    { required: true, message: t('ledger.password.required') },
    { pattern: PW_PATTERN, message: t('ledger.password.pattern') },
  ],
  confirm: [
    { required: true, message: t('ledger.password.confirmRequired') },
    {
      validator: (_r, v: string, cb) =>
        v === form.password ? cb() : cb(new Error(t('ledger.password.mismatch'))),
    },
  ],
}))

watch(visible, (v) => {
  if (!v) {
    track.stop()
    return
  }
  form.password = ''
  form.confirm = ''
  track.clear()
  formRef.value?.clearValidate()
})

async function submit() {
  if (!props.dau) return
  if (formRef.value && !(await formRef.value.validate().catch(() => false))) return
  sending.value = true
  try {
    const id = await dauApi.changePassword(props.dau.id, form.password)
    if (id) track.start(id, (d) => emit('done', d?.status === 'SUCCESS'))
  } catch {
    // 已提示（不在线 409、没权限等）
  } finally {
    sending.value = false
  }
}

const status = computed(() => track.detail.value?.status ?? null)
</script>

<template>
  <el-dialog v-model="visible" :title="t('ledger.password.title')" width="560px">
    <el-alert type="info" :closable="false" show-icon :title="t('ledger.password.intro')" class="pw-alert" />
    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-width="auto"
      :disabled="!!track.commandId.value"
    >
      <el-form-item :label="t('ledger.dau.mn')">
        <span class="mono">{{ dau?.mn ?? '—' }}</span>
        <el-tag size="small" :type="dau?.online ? 'success' : 'info'" class="ml-6">
          {{ dau?.online ? t('common.state.online') : t('common.state.offline') }}
        </el-tag>
      </el-form-item>
      <el-form-item :label="t('ledger.password.new')" prop="password">
        <el-input v-model="form.password" type="password" show-password autocomplete="new-password" />
      </el-form-item>
      <el-form-item :label="t('ledger.password.confirm')" prop="confirm">
        <el-input v-model="form.confirm" type="password" show-password autocomplete="new-password" />
      </el-form-item>
    </el-form>
    <template v-if="track.commandId.value">
      <div class="pw-result">
        {{ t('ledger.key.commandLine', { id: track.commandId.value }) }}
        <CommandStatusTag :status="status" />
        <span v-if="status === 'SUCCESS'" class="pw-ok">{{ t('ledger.password.succeeded') }}</span>
        <span v-else-if="status && !track.watching.value" class="text-danger">
          {{ t('ledger.password.failed') }}
        </span>
      </div>
      <CommandTimeline :detail="track.detail.value" :watching="track.watching.value" />
    </template>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.action.close') }}</el-button>
      <el-button
        v-if="!track.commandId.value"
        type="primary"
        :loading="sending"
        :disabled="!dau?.online"
        @click="submit"
      >
        {{ t('ledger.password.submit') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pw-alert {
  margin-bottom: 14px;
}

.pw-result {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 4px 0 12px;
}

.pw-ok {
  color: var(--el-color-success);
}
</style>
