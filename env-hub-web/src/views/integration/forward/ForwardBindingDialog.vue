<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { forwardApi } from '@/api/forward'
import { useFormDialog } from '@/composables/useFormDialog'
import type { Id } from '@/types/common'
import type { ForwardBinding, ForwardBindingForm, ForwardTarget } from '@/types/forward'
import { KEY_PATTERN, MN_PATTERN } from '@/utils/hj212'
import { dataTypeName } from '@/utils/forward'
import DauSelect from '@/components/ledger/DauSelect.vue'
import StSelect from '@/components/ledger/StSelect.vue'
import FactorMultiSelect from '@/components/ledger/FactorMultiSelect.vue'
import KeyValueEditor from '@/components/common/KeyValueEditor.vue'

/**
 * 转发绑定：本平台的数采仪 → 上级平台。重组模式填上级 MN、密码、密钥（只写，留空不改）、系统编码，
 * 可以只转部分因子，2005 设备可以配因子编码对照；原样透传只选设备。
 */
const props = defineProps<{ targets: ForwardTarget[] }>()
const emit = defineEmits<{ saved: [] }>()
const { t } = useI18n()

const dialog = useFormDialog<ForwardBindingForm>({
  targetId: '',
  dauId: '',
  upstreamMn: '',
  upstreamPassword: '',
  upstreamKey: '',
  upstreamSt: '',
  factorFilter: [],
  dataTypes: [],
  codeMap: {},
  enabled: true,
})
/** 正在编辑的绑定（显示密钥指纹用） */
const editing = shallowRef<ForwardBinding | null>(null)
const hasKey = computed(() => !!editing.value?.upstreamKeyFingerprint)
const hasPassword = computed(() => !!editing.value?.hasPassword)
/** 编辑时勾选「清除」：只写字段传空串表示清除，不传表示不改 */
const clearPassword = ref(false)
const clearKey = ref(false)

const target = computed(() => props.targets.find((x) => x.id === dialog.form.targetId) ?? null)
const rebuild = computed(() => target.value?.mode !== 'RAW')
const needKey = computed(
  () => rebuild.value && target.value?.targetVersion === '2025' && target.value.encrypt,
)

const rules = computed<FormRules>(() => ({
  targetId: [{ required: true, message: t('forward.binding.targetRequired') }],
  dauId: [{ required: true, message: t('forward.binding.dauRequired') }],
  upstreamMn: [
    {
      validator: (_r, v: string, cb) =>
        !v || MN_PATTERN.test(v) ? cb() : cb(new Error(t('forward.binding.mnInvalid'))),
      trigger: 'blur',
    },
  ],
  upstreamKey: [
    {
      validator: (_r, v: string | undefined, cb) =>
        !v || KEY_PATTERN.test(v) ? cb() : cb(new Error(t('forward.binding.keyInvalid'))),
      trigger: 'blur',
    },
  ],
}))

function open(binding?: ForwardBinding, targetId?: Id) {
  editing.value = binding ?? null
  clearPassword.value = false
  clearKey.value = false
  if (!binding) {
    dialog.open(null, { targetId: targetId ?? props.targets[0]?.id ?? '' })
    return
  }
  dialog.open(binding.id, {
    targetId: binding.targetId,
    dauId: binding.dauId,
    upstreamMn: binding.upstreamMn ?? '',
    upstreamPassword: '',
    upstreamKey: '',
    upstreamSt: binding.upstreamSt ?? '',
    factorFilter: [...(binding.factorFilter ?? [])],
    codeMap: { ...(binding.codeMap ?? {}) },
    dataTypes: [...(binding.dataTypes ?? [])],
    enabled: binding.enabled,
  })
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    const form: ForwardBindingForm = { ...f, upstreamMn: f.upstreamMn.trim() }
    // 密码、密钥只写：留空表示不改，不发这个字段
    if (clearPassword.value) form.upstreamPassword = ''
    else if (!form.upstreamPassword) delete form.upstreamPassword
    if (clearKey.value) form.upstreamKey = ''
    else if (!form.upstreamKey) delete form.upstreamKey
    if (!rebuild.value) {
      form.upstreamMn = ''
      form.upstreamSt = ''
      form.codeMap = {}
    }
    return id ? forwardApi.updateBinding(id, form) : forwardApi.createBinding(form)
  })
  if (ok) emit('saved')
}

defineExpose({ open })
</script>

<template>
  <el-dialog
    v-model="dialog.visible"
    :title="dialog.editing ? t('forward.binding.edit') : t('forward.binding.add')"
    width="640px"
    top="6vh"
  >
    <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="140px">
      <el-form-item :label="t('forward.binding.target')" prop="targetId">
        <el-select v-model="dialog.form.targetId" :disabled="dialog.editing" style="width: 100%">
          <el-option v-for="x in targets" :key="x.id" :label="x.name" :value="x.id">
            {{ x.name }}
            <span class="muted fb-extra">{{ t(`forward.mode.${x.mode}`) }}</span>
          </el-option>
        </el-select>
      </el-form-item>
      <el-form-item :label="t('forward.binding.dau')" prop="dauId">
        <DauSelect v-model="dialog.form.dauId" :disabled="dialog.editing" style="width: 100%" />
      </el-form-item>
      <template v-if="rebuild">
        <el-form-item :label="t('forward.binding.upstreamMn')" prop="upstreamMn">
          <el-input
            v-model="dialog.form.upstreamMn"
            maxlength="24"
            class="mono"
            :placeholder="t('forward.binding.upstreamMnPh')"
          />
        </el-form-item>
        <el-form-item :label="t('forward.binding.upstreamPw')">
          <el-input
            v-model="dialog.form.upstreamPassword"
            type="password"
            show-password
            autocomplete="new-password"
            maxlength="32"
            :disabled="clearPassword"
            :placeholder="
              dialog.editing && hasPassword ? t('forward.binding.keepPh') : t('forward.binding.upstreamPwPh')
            "
          />
          <el-checkbox v-if="dialog.editing && hasPassword" v-model="clearPassword" class="fb-clear">
            {{ t('forward.binding.clearPassword') }}
          </el-checkbox>
        </el-form-item>
        <el-form-item :label="t('forward.binding.upstreamKey')" prop="upstreamKey">
          <el-input
            v-model="dialog.form.upstreamKey"
            :disabled="clearKey"
            type="password"
            show-password
            autocomplete="new-password"
            maxlength="16"
            class="mono"
            :placeholder="
              dialog.editing && hasKey ? t('forward.binding.keepPh') : t('forward.binding.upstreamKeyPh')
            "
          />
          <div class="muted fb-hint">
            <template v-if="editing?.upstreamKeyFingerprint">
              {{ t('forward.binding.fingerprint') }}
              <span class="mono">{{ editing.upstreamKeyFingerprint }}</span>
              <template v-if="editing.upstreamKeyCreatedAt">
                ({{ t('forward.binding.keyCreatedAt', { time: editing.upstreamKeyCreatedAt }) }})
              </template>
              ·
            </template>
            {{ needKey ? t('forward.binding.keyNeeded') : t('forward.binding.keyOptional') }}
          </div>
          <el-checkbox v-if="dialog.editing && hasKey" v-model="clearKey" class="fb-clear">
            {{ t('forward.binding.clearKey') }}
          </el-checkbox>
        </el-form-item>
        <el-form-item :label="t('forward.binding.upstreamSt')">
          <StSelect v-model="dialog.form.upstreamSt" :placeholder="t('forward.binding.upstreamStPh')" />
        </el-form-item>
      </template>
      <el-form-item :label="t('forward.target.dataTypes')">
        <el-checkbox-group v-model="dialog.form.dataTypes">
          <el-checkbox v-for="d in target?.dataTypes ?? []" :key="d" :value="d">
            {{ dataTypeName(d) }}
          </el-checkbox>
        </el-checkbox-group>
        <div class="muted fb-hint">{{ t('forward.binding.dataTypesHint') }}</div>
      </el-form-item>
      <el-form-item :label="t('forward.binding.factorFilter')">
        <FactorMultiSelect
          v-model="dialog.form.factorFilter"
          :placeholder="t('forward.binding.factorFilterPh')"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item v-if="rebuild" :label="t('forward.binding.codeMap')">
        <KeyValueEditor
          v-model="dialog.form.codeMap"
          :key-placeholder="t('forward.binding.codeFrom')"
          :value-placeholder="t('forward.binding.codeTo')"
        />
        <div class="muted fb-hint">{{ t('forward.binding.codeMapHint') }}</div>
      </el-form-item>
      <el-form-item :label="t('common.label.enabled')">
        <el-switch v-model="dialog.form.enabled" />
      </el-form-item>
      <el-alert
        v-if="!rebuild"
        type="info"
        :closable="false"
        show-icon
        :title="t('forward.binding.rawNote')"
      />
    </el-form>
    <template #footer>
      <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button type="primary" :loading="dialog.saving" @click="save">
        {{ t('common.action.save') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.fb-extra {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}

.fb-clear {
  margin-top: 2px;
}

.fb-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}
</style>
