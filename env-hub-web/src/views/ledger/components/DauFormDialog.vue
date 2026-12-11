<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { dauApi } from '@/api/ledger'
import { useFormDialog } from '@/composables/useFormDialog'
import { usePermission } from '@/composables/usePermission'
import type { Dau, DauForm, EncryptMode, ProtocolVersion } from '@/types/ledger'
import { COMM_TYPES, KEY_PATTERN, MIN_INTERVALS, MN_PATTERN, randomKey } from '@/utils/hj212'
import SiteSelect from '@/components/ledger/SiteSelect.vue'
import StSelect from '@/components/ledger/StSelect.vue'

/** 数采仪新增 / 编辑。密码、初始密钥只写不读：编辑时留空表示不修改，初始密钥之后在密钥面板里改 */
const emit = defineEmits<{ saved: [] }>()
const { t } = useI18n()

const VERSIONS: ProtocolVersion[] = ['AUTO', '2025', '2017', '2005']
const ENCRYPTS: EncryptMode[] = ['REQUIRED', 'OPTIONAL', 'NONE']

const dialog = useFormDialog<DauForm>({
  siteId: '',
  mn: '',
  protocolVersion: '2025',
  st: '',
  encryptMode: 'REQUIRED',
  commType: '',
  timeoutSec: null,
  retries: null,
  rtdInterval: null,
  minInterval: null,
  hwSn: '',
  cpuid: '',
  mac: '',
  password: '',
  initialKey: '',
  remark: '',
  unknownFactorPolicy: 'KEEP',
})
const { can } = usePermission()
/** 编辑时显示「已登记密码，留空不修改」 */
const hasPassword = ref(false)

/** 2017、2005 没有数据段加密 */
const plainOnly = computed(
  () => dialog.form.protocolVersion === '2017' || dialog.form.protocolVersion === '2005',
)
/** 新建时带初始密钥要 dau:key 权限，没有就不显示，之后由有权限的人登记 */
const needKey = computed(
  () => !dialog.editing && !plainOnly.value && dialog.form.encryptMode !== 'NONE' && can('dau:key'),
)

const rules = computed<FormRules>(() => ({
  siteId: [{ required: true, message: t('ledger.dau.siteRequired') }],
  mn: [
    { required: true, message: t('ledger.dau.mnRequired') },
    { pattern: MN_PATTERN, message: t('ledger.dau.mnPattern') },
  ],
  password: dialog.editing ? [] : [{ required: true, message: t('ledger.dau.passwordRequired') }],
  initialKey: needKey.value
    ? [
        { required: dialog.form.encryptMode === 'REQUIRED', message: t('ledger.key.required') },
        { pattern: KEY_PATTERN, message: t('ledger.key.pattern') },
      ]
    : [],
}))

function onVersionChange(v: ProtocolVersion) {
  if (v === '2017' || v === '2005') dialog.form.encryptMode = 'NONE'
  else if (v === '2025' && dialog.form.encryptMode === 'NONE') dialog.form.encryptMode = 'REQUIRED'
}

/** 选了通信方式，超时和重发次数按表 1 填缺省值 */
function onCommChange(value: string) {
  const c = COMM_TYPES.find((x) => x.value === value)
  if (!c) return
  dialog.form.timeoutSec = c.timeout
  dialog.form.retries = c.retries
}

function open(dau?: Dau) {
  hasPassword.value = dau?.hasPassword ?? false
  if (!dau) {
    dialog.open()
    return
  }
  dialog.open(dau.id, {
    siteId: dau.siteId ?? '',
    mn: dau.mn ?? '',
    protocolVersion: dau.protocolVersion,
    st: dau.st ?? '',
    encryptMode: dau.encryptMode,
    commType: dau.commType ?? '',
    timeoutSec: dau.timeoutSec,
    retries: dau.retries,
    rtdInterval: dau.rtdInterval,
    minInterval: dau.minInterval,
    hwSn: dau.hwSn ?? '',
    cpuid: dau.cpuid ?? '',
    mac: dau.mac ?? '',
    password: '',
    initialKey: '',
    remark: dau.remark ?? '',
    unknownFactorPolicy: dau.unknownFactorPolicy ?? 'KEEP',
  })
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    const body: DauForm = {
      ...f,
      mn: f.mn.trim(),
      password: f.password || null,
      initialKey: needKey.value && f.initialKey ? f.initialKey : null,
    }
    return id ? dauApi.update(id, body) : dauApi.create(body)
  })
  if (ok) emit('saved')
}

defineExpose({ open })
</script>

<template>
  <el-dialog
    v-model="dialog.visible"
    :title="dialog.editing ? t('ledger.dau.edit') : t('ledger.dau.add')"
    width="760px"
    top="6vh"
  >
    <el-form
      :ref="dialog.bindForm"
      :model="dialog.form"
      :rules="rules"
      label-width="128px"
      class="eh-grid-form"
    >
      <el-form-item :label="t('ledger.dau.site')" prop="siteId" class="full">
        <SiteSelect v-model="dialog.form.siteId" :clearable="false" style="width: 100%" />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.mn')" prop="mn" class="full">
        <el-input v-model="dialog.form.mn" maxlength="24" show-word-limit class="mono" />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.version')">
        <el-select v-model="dialog.form.protocolVersion" @change="onVersionChange">
          <el-option v-for="v in VERSIONS" :key="v" :label="t(`ledger.version.${v}`)" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.st')">
        <StSelect v-model="dialog.form.st" :placeholder="t('ledger.dau.stInherit')" />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.encrypt')" class="full">
        <el-radio-group v-model="dialog.form.encryptMode" :disabled="plainOnly">
          <el-radio-button v-for="e in ENCRYPTS" :key="e" :value="e">
            {{ t(`ledger.encrypt.${e}`) }}
          </el-radio-button>
        </el-radio-group>
        <span v-if="plainOnly" class="muted form-hint">{{ t('ledger.dau.plainOnly') }}</span>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.password')" prop="password">
        <el-input
          v-model="dialog.form.password"
          type="password"
          show-password
          autocomplete="new-password"
          maxlength="32"
          :placeholder="
            dialog.editing ? (hasPassword ? t('ledger.dau.keepUnchanged') : t('ledger.dau.noPassword')) : ''
          "
        />
      </el-form-item>
      <el-form-item v-if="needKey" :label="t('ledger.key.initial')" prop="initialKey">
        <el-input
          v-model="dialog.form.initialKey"
          type="password"
          show-password
          autocomplete="new-password"
          maxlength="16"
          class="mono"
        >
          <template #append>
            <el-button @click="dialog.form.initialKey = randomKey()">{{ t('ledger.key.random') }}</el-button>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item v-if="needKey" class="full key-hint">
        <span class="muted">{{ t('ledger.key.initialHint') }}</span>
      </el-form-item>

      <el-divider content-position="left" class="full">{{ t('ledger.dau.commSection') }}</el-divider>
      <el-form-item :label="t('ledger.dau.commType')">
        <el-select
          v-model="dialog.form.commType"
          filterable
          allow-create
          clearable
          default-first-option
          @change="onCommChange"
        >
          <el-option v-for="c in COMM_TYPES" :key="c.value" :label="c.value" :value="c.value" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.timeout')">
        <el-input-number
          v-model="dialog.form.timeoutSec"
          :min="1"
          :max="600"
          :value-on-clear="null"
          controls-position="right"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.retries')">
        <el-input-number
          v-model="dialog.form.retries"
          :min="0"
          :max="10"
          :value-on-clear="null"
          controls-position="right"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.rtdInterval')">
        <el-input-number
          v-model="dialog.form.rtdInterval"
          :min="30"
          :max="3600"
          :value-on-clear="null"
          controls-position="right"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.minInterval')">
        <el-select v-model="dialog.form.minInterval" clearable>
          <el-option v-for="m in MIN_INTERVALS" :key="m" :label="String(m)" :value="m" />
        </el-select>
      </el-form-item>

      <el-divider content-position="left" class="full">{{ t('ledger.dau.hwSection') }}</el-divider>
      <el-form-item :label="t('ledger.dau.hwSn')">
        <el-input v-model="dialog.form.hwSn" maxlength="64" class="mono" />
      </el-form-item>
      <el-form-item label="CPUID">
        <el-input v-model="dialog.form.cpuid" maxlength="64" class="mono" />
      </el-form-item>
      <el-form-item label="MAC">
        <el-input v-model="dialog.form.mac" maxlength="32" class="mono" />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.unknownFactorPolicy')" class="full">
        <el-radio-group v-model="dialog.form.unknownFactorPolicy">
          <el-radio value="KEEP">{{ t('ledger.dau.unknownFactor.KEEP') }}</el-radio>
          <el-radio value="DROP">{{ t('ledger.dau.unknownFactor.DROP') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item :label="t('common.label.remark')" class="full">
        <el-input v-model="dialog.form.remark" type="textarea" maxlength="255" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button type="primary" :loading="dialog.saving" @click="save">
        {{ t('common.action.save') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.form-hint {
  margin-left: 10px;
  font-size: 12.5px;
}

.key-hint {
  margin-top: -12px;
  font-size: 12.5px;
}

.el-divider {
  margin: 6px 0 18px;
}
</style>
