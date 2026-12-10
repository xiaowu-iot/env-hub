<script setup lang="ts">
import { computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { pendingDeviceApi } from '@/api/ledger'
import { useFormDialog } from '@/composables/useFormDialog'
import type { EncryptMode, PendingDevice, PendingRegister, ProtocolVersion } from '@/types/ledger'
import { isMaskedValue, parseFrame } from '@/utils/hj212'
import SiteSelect from '@/components/ledger/SiteSelect.vue'

/** 未登记设备一键登记：版本、密码按最近一帧预填 */
const props = defineProps<{ device: PendingDevice | null }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ done: [] }>()
const { t } = useI18n()

const VERSIONS: ProtocolVersion[] = ['AUTO', '2025', '2017', '2005']
/** 未登记登记不接受「必须加密」：还没有初始密钥，登记后在台账里改 */
const ENCRYPTS: EncryptMode[] = ['OPTIONAL', 'NONE']

const dialog = useFormDialog<PendingRegister>({
  siteId: '',
  password: '',
  encryptMode: 'NONE',
  protocolVersion: 'AUTO',
})

const plainOnly = computed(
  () => dialog.form.protocolVersion === '2017' || dialog.form.protocolVersion === '2005',
)

const rules = computed<FormRules>(() => ({
  siteId: [{ required: true, message: t('ledger.dau.siteRequired') }],
  password: [{ required: true, message: t('ledger.dau.passwordRequired') }],
}))

watch(visible, (v) => {
  if (!v || !props.device) return
  const p = props.device.lastFrame ? parseFrame(props.device.lastFrame) : null
  const version: ProtocolVersion = p && p.version !== 'unknown' && !p.error ? p.version : 'AUTO'
  dialog.open(props.device.id, {
    siteId: '',
    // 报文里的 PW 就是现场机的访问密码，预填省得再去现场问；没有密钥管理权限时后端给的是星号，不预填
    password: p?.header.PW && !isMaskedValue(p.header.PW) ? p.header.PW : '',
    protocolVersion: version,
    // 能看懂明文说明没加密；2025 设备登记后建议在台账里改成必须加密并录初始密钥
    encryptMode: version === '2025' ? 'OPTIONAL' : 'NONE',
  })
})

function onVersionChange(v: ProtocolVersion) {
  if (v === '2017' || v === '2005') dialog.form.encryptMode = 'NONE'
}

async function save() {
  const ok = await dialog.submit(
    (f, id) => pendingDeviceApi.register(id ?? '', f),
    t('ledger.pending.registered'),
  )
  if (ok) {
    visible.value = false
    emit('done')
  }
}

// useFormDialog 自己管 visible：和外部 v-model 同步
watch(
  () => dialog.visible,
  (v) => {
    if (!v) visible.value = false
  },
)
</script>

<template>
  <el-dialog v-model="dialog.visible" :title="t('ledger.pending.registerTitle')" width="560px">
    <el-form :ref="dialog.bindForm" :model="dialog.form" :rules="rules" label-width="112px">
      <el-form-item :label="t('ledger.dau.mn')">
        <span class="mono">{{ device?.mn || '—' }}</span>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.site')" prop="siteId">
        <SiteSelect v-model="dialog.form.siteId" :clearable="false" style="width: 100%" />
      </el-form-item>
      <el-form-item :label="t('ledger.dau.version')">
        <el-select v-model="dialog.form.protocolVersion" @change="onVersionChange">
          <el-option v-for="v in VERSIONS" :key="v" :label="t(`ledger.version.${v}`)" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.password')" prop="password">
        <el-input v-model="dialog.form.password" type="password" show-password autocomplete="new-password" />
        <div class="muted form-note">{{ t('ledger.pending.passwordHint') }}</div>
      </el-form-item>
      <el-form-item :label="t('ledger.dau.encrypt')">
        <el-radio-group v-model="dialog.form.encryptMode" :disabled="plainOnly" size="small">
          <el-radio-button v-for="e in ENCRYPTS" :key="e" :value="e">
            {{ t(`ledger.encrypt.${e}`) }}
          </el-radio-button>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button type="primary" :loading="dialog.saving" @click="save">
        {{ t('ledger.pending.register') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.form-note {
  font-size: 12px;
  line-height: 1.5;
}
</style>
