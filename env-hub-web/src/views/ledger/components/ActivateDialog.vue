<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormInstance, FormRules } from 'element-plus'
import { activationApi, dauApi } from '@/api/ledger'
import { ApiError } from '@/api/http'
import { useCommandWatch } from '@/composables/useCommandWatch'
import type { Activation, ActivationApprove, ActivationConnection, Dau, EncryptMode } from '@/types/ledger'
import { formatAddr, formatTime } from '@/utils/format'
import { KEY_PATTERN, randomMn } from '@/utils/hj212'
import SiteSelect from '@/components/ledger/SiteSelect.vue'
import CommandStatusTag from '@/components/ledger/CommandStatusTag.vue'

/**
 * 核对并激活（2025 联网激活，6.8、附录 F）：核对 1001 上报的硬件信息和远端地址，勾完附录 F 核对清单，
 * 选站点、分配 MN（留空由平台生成），对这条连接下发 1002。
 * 同一硬件序号在多条连接上时不让激活（可能有人冒用）；MN 已登记时要明确勾选「重新激活」。
 */
const props = defineProps<{ activation: Activation | null; all: Activation[] }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ done: [] }>()
const { t } = useI18n()

/** 附录 F 核对项：编号、文案键 */
const CHECKS = ['F.1', 'F.3/F.6', 'F.4/F.7', 'F.5', 'F.8', 'HW'] as const
const ENCRYPTS: EncryptMode[] = ['REQUIRED', 'OPTIONAL', 'NONE']
const checkKey = (c: string) => c.replace(/[./]/g, '')

const formRef = ref<FormInstance>()
const form = reactive({
  siteId: '' as string,
  mn: '',
  password: '',
  encryptMode: 'REQUIRED' as EncryptMode,
  initialKey: '',
  reactivate: false,
})
const checked = ref<string[]>([])
const submitting = ref(false)
const error = ref('')
const watcher = useCommandWatch({ maxMs: 300_000 })

/** 已登记的同 MN 数采仪 */
const registered = shallowRef<Dau | null>(null)
let lookupSeq = 0

watch(visible, (v) => {
  if (!v) return
  Object.assign(form, {
    siteId: '',
    mn: '',
    password: '',
    encryptMode: 'REQUIRED',
    initialKey: '',
    reactivate: false,
  })
  checked.value = []
  error.value = ''
  registered.value = null
  watcher.clear()
  formRef.value?.clearValidate()
})

/** 同一硬件序号（或 CPUID、MAC）出现在其他连接上 */
const conflicts = computed(() => {
  const a = props.activation
  if (!a) return []
  const same = (x: Activation) =>
    (a.hwSn && x.hwSn === a.hwSn) || (a.cpuid && x.cpuid === a.cpuid) || (a.mac && x.mac === a.mac)
  // 后端给了各连接明细就用明细，否则用列表里同硬件的几条记录
  const list: ActivationConnection[] = a.connections?.length
    ? a.connections
    : props.all
        .filter(same)
        .map((x) => ({ remoteAddr: x.remoteAddr, connectionId: x.connectionId, lastSeen: x.lastSeen }))
  return a.conflict || list.length > 1 ? (list.length ? list : [a]) : []
})

async function lookupMn(mn: string) {
  const seq = ++lookupSeq
  registered.value = null
  if (mn.length < 6) return
  try {
    const page = await dauApi.page({ keyword: mn, page: 1, size: 20 })
    if (seq === lookupSeq) registered.value = page.items.find((d) => d.mn === mn) ?? null
  } catch {
    // 查不到就以后端 409 为准
  }
}

let lookupTimer: ReturnType<typeof setTimeout> | undefined
watch(
  () => form.mn,
  (mn) => {
    form.reactivate = false
    clearTimeout(lookupTimer)
    lookupTimer = setTimeout(() => void lookupMn(mn.trim()), 400)
  },
)

const needKey = computed(() => form.encryptMode !== 'NONE')
const rules = computed<FormRules>(() => ({
  siteId: [{ required: true, message: t('ledger.dau.siteRequired') }],
  mn: [{ pattern: /^[0-9A-F]{24}$/, message: t('ledger.activation.mnPattern') }],
  password: [{ required: true, message: t('ledger.dau.passwordRequired') }],
  initialKey: needKey.value
    ? [
        { required: true, message: t('ledger.key.required') },
        { pattern: KEY_PATTERN, message: t('ledger.key.pattern') },
      ]
    : [],
}))

const allChecked = computed(() => checked.value.length === CHECKS.length)
const canSubmit = computed(
  () =>
    allChecked.value &&
    conflicts.value.length === 0 &&
    (!registered.value || form.reactivate) &&
    !submitting.value &&
    !watcher.commandId.value,
)

async function submit() {
  const a = props.activation
  if (!a || !formRef.value) return
  if (!(await formRef.value.validate().catch(() => false))) return
  submitting.value = true
  error.value = ''
  const body: ActivationApprove = {
    siteId: form.siteId,
    mn: form.mn.trim(),
    password: form.password,
    encryptMode: form.encryptMode,
    initialKey: needKey.value ? form.initialKey : '',
    reactivate: form.reactivate,
    checklist: [...checked.value],
  }
  try {
    const id = await activationApi.approve(a.id, body)
    if (id) watcher.start(id, () => emit('done'))
    else emit('done')
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : String(e)
    // MN 已登记（409）：后端也会拦，提示勾选重新激活
    if (e instanceof ApiError && e.status === 409 && form.mn) void lookupMn(form.mn.trim())
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="t('ledger.activation.title')" width="980px" top="5vh">
    <div v-if="activation" class="act-grid">
      <div>
        <div class="section-title">{{ t('ledger.activation.hwInfo') }}</div>
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item :label="t('ledger.dau.hwSn')">
            <span class="mono">{{ activation.hwSn || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="CPUID">
            <span class="mono">{{ activation.cpuid || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="MAC">
            <span class="mono">{{ activation.mac || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item :label="t('ledger.dau.remoteAddr')">
            <span class="mono">{{ formatAddr(activation.remoteAddr) }}</span>
          </el-descriptions-item>
          <el-descriptions-item :label="t('ledger.activation.firstSeen')">
            {{ formatTime(activation.firstSeen) }}
          </el-descriptions-item>
        </el-descriptions>

        <el-alert v-if="conflicts.length" type="error" :closable="false" show-icon class="block-alert">
          <template #title>{{ t('ledger.activation.conflictTitle') }}</template>
          <div>{{ t('ledger.activation.conflictText') }}</div>
          <ul class="conflict-list">
            <li v-for="(c, i) in conflicts" :key="i">
              <span class="mono">{{ formatAddr(c.remoteAddr) }}</span>
              <span v-if="c.connectionId" class="muted mono ml-6">#{{ c.connectionId }}</span>
              <span class="muted ml-6">{{ formatTime(c.lastSeen) }}</span>
            </li>
          </ul>
        </el-alert>

        <div class="section-title">{{ t('ledger.activation.assign') }}</div>
        <el-form ref="formRef" :model="form" :rules="rules" label-width="112px">
          <el-form-item :label="t('ledger.dau.site')" prop="siteId">
            <SiteSelect v-model="form.siteId" :clearable="false" style="width: 100%" />
          </el-form-item>
          <el-form-item :label="t('ledger.dau.mn')" prop="mn">
            <div class="mn-row">
              <el-input
                v-model="form.mn"
                maxlength="24"
                class="mono"
                :placeholder="t('ledger.activation.mnAuto')"
                @input="(v: string) => (form.mn = v.toUpperCase())"
              />
              <el-button @click="form.mn = randomMn()">{{ t('ledger.activation.generate') }}</el-button>
            </div>
            <div class="muted form-note">{{ t('ledger.activation.mnHint') }}</div>
          </el-form-item>
          <el-form-item v-if="registered">
            <el-alert type="warning" :closable="false" show-icon class="inline-alert">
              <template #title>
                {{ t('ledger.activation.mnRegistered', { site: registered.siteName ?? '—' }) }}
              </template>
              <el-checkbox v-model="form.reactivate">{{ t('ledger.activation.reactivate') }}</el-checkbox>
            </el-alert>
          </el-form-item>
          <el-form-item :label="t('ledger.dau.password')" prop="password">
            <el-input v-model="form.password" type="password" show-password autocomplete="new-password" />
          </el-form-item>
          <el-form-item :label="t('ledger.dau.encrypt')">
            <el-radio-group v-model="form.encryptMode" size="small">
              <el-radio-button v-for="e in ENCRYPTS" :key="e" :value="e">
                {{ t(`ledger.encrypt.${e}`) }}
              </el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="needKey" :label="t('ledger.key.initial')" prop="initialKey">
            <el-input
              v-model="form.initialKey"
              type="password"
              show-password
              maxlength="16"
              autocomplete="new-password"
              class="mono"
            />
            <div class="muted form-note">{{ t('ledger.activation.keyHint') }}</div>
          </el-form-item>
        </el-form>
      </div>

      <div>
        <div class="section-title">
          {{ t('ledger.activation.checklist') }}
          <span class="muted check-count">
            {{ t('ledger.activation.checked', { n: checked.length, total: CHECKS.length }) }}
          </span>
        </div>
        <el-checkbox-group v-model="checked" class="checklist">
          <el-checkbox v-for="c in CHECKS" :key="c" :value="c">
            <div class="check-title">{{ t(`ledger.activation.check.${checkKey(c)}.title`) }}</div>
            <div class="muted check-desc">{{ t(`ledger.activation.check.${checkKey(c)}.desc`) }}</div>
          </el-checkbox>
        </el-checkbox-group>
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          :title="t('ledger.activation.checkAll')"
          class="block-alert"
        />
        <div class="section-title">{{ t('ledger.activation.afterTitle') }}</div>
        <div class="muted after-note">{{ t('ledger.activation.afterSteps') }}</div>

        <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" class="block-alert" />
        <div v-if="watcher.commandId.value" class="result">
          <span>{{ t('ledger.activation.sent', { id: watcher.commandId.value }) }}</span>
          <CommandStatusTag :status="watcher.record.value?.status ?? 'SENT'" />
          <el-icon v-if="watcher.watching.value" class="is-loading"><Loading /></el-icon>
          <span v-if="watcher.record.value?.error" class="text-danger">{{ watcher.record.value.error }}</span>
        </div>
      </div>
    </div>
    <template #footer>
      <el-button @click="visible = false">
        {{ watcher.commandId.value ? t('common.action.close') : t('common.action.cancel') }}
      </el-button>
      <el-button type="primary" :disabled="!canSubmit" :loading="submitting" @click="submit">
        {{ t('ledger.activation.submit') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.act-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 24px;
}

.section-title {
  margin: 4px 0 10px;
  font-weight: 600;

  &:not(:first-child) {
    margin-top: 18px;
  }
}

.check-count {
  margin-left: 6px;
  font-size: 12px;
  font-weight: 400;
}

.checklist {
  display: flex;
  flex-direction: column;
  gap: 6px;

  :deep(.el-checkbox) {
    align-items: flex-start;
    height: auto;
    margin-right: 0;
    white-space: normal;
  }

  :deep(.el-checkbox__input) {
    margin-top: 3px;
  }
}

.check-title {
  line-height: 1.5;
}

.check-desc {
  font-size: 12px;
  line-height: 1.5;
}

.block-alert {
  margin-top: 12px;
}

.inline-alert {
  padding: 6px 10px;

  :deep(.el-alert__title) {
    font-size: 13px;
    line-height: 1.6;
  }

  :deep(.el-alert__icon.is-big) {
    font-size: 16px;
    width: 16px;
  }
}

.conflict-list {
  padding-left: 18px;
  margin: 6px 0 0;
}

.mn-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.form-note {
  font-size: 12px;
  line-height: 1.5;
}

.after-note {
  font-size: 12.5px;
  line-height: 1.7;
}

.result {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-top: 12px;
}
</style>
