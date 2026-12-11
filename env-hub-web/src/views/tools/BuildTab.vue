<script setup lang="ts">
import { computed, reactive, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import dayjs from 'dayjs'
import { toolApi } from '@/api/tools'
import type { BuildVersion, FrameBuildResult } from '@/types/tools'
import { ST_CODES, ST_INTERACTION } from '@/utils/hj212'
import FrameView from '@/components/hj212/FrameView.vue'

/**
 * 组包页签：按版本填 QN、ST、CN、PW、MN、Flag 和 CP 数据区，后端组成完整报文（长度、CRC、包尾）；
 * 2025 填了密钥就加密 CP。组好的报文可以复制，或送去解析页签核对。
 */
const emit = defineEmits<{ parse: [frame: string, key: string] }>()
const { t, te, tm } = useI18n()

const VERSIONS: BuildVersion[] = ['2005', '2017', '2025']
/** Flag 高 6 位的版本号：2005 = 0、2017 = 1、2025 = 2 */
const VERSION_BITS: Record<BuildVersion, number> = { '2005': 0, '2017': 1, '2025': 2 }

const form = reactive({
  version: '2025' as BuildVersion,
  qn: dayjs().format('YYYYMMDDHHmmssSSS'),
  st: '32',
  cn: '1064',
  pw: '123456',
  mn: '010000A8900016F000169DC0',
  split: false,
  ack: true,
  cpText: 'MinInterval=10',
  key: '',
})
const flag = computed(() => (VERSION_BITS[form.version] << 2) | (form.split ? 2 : 0) | (form.ack ? 1 : 0))
const stOptions = [...ST_CODES, ST_INTERACTION]
const cnOptions = computed(() => Object.keys(tm('hj212.cn') as Record<string, unknown>).sort())
const stName = (st: string) => (te(`hj212.st.${st}`) ? t(`hj212.st.${st}`) : '')
const cnName = (cn: string) => (te(`hj212.cn.${cn}`) ? t(`hj212.cn.${cn}`) : '')

const loading = ref(false)
const result = shallowRef<FrameBuildResult | null>(null)

/** 用户把两头的 && 也填进来时去掉，接口只要数据区内容 */
const cpInner = (text: string) => text.trim().replace(/^&&/, '').replace(/&&$/, '')

async function build() {
  if (!form.st || !form.cn) {
    ElMessage.warning(t('tools.build.stCnRequired'))
    return
  }
  loading.value = true
  try {
    result.value = await toolApi.frame({
      version: form.version,
      st: form.st,
      cn: form.cn,
      mn: form.mn.trim(),
      pw: form.pw,
      flag: flag.value,
      qn: form.qn.trim() || undefined,
      cpText: cpInner(form.cpText),
      key: form.version === '2025' && form.key.trim() ? form.key.trim() : undefined,
    })
  } catch {
    result.value = null
  } finally {
    loading.value = false
  }
}

function now() {
  form.qn = dayjs().format('YYYYMMDDHHmmssSSS')
}

function copy(text: string) {
  void navigator.clipboard?.writeText(text)
  ElMessage.success(t('common.message.copied'))
}

const lengthText = computed(() => {
  const len = result.value?.length
  return len == null ? '—' : String(len).padStart(4, '0')
})
</script>

<template>
  <div class="build">
    <el-form label-width="80px" class="build__form" @submit.prevent>
      <el-form-item :label="t('tools.build.version')">
        <el-radio-group v-model="form.version">
          <el-radio-button v-for="v in VERSIONS" :key="v" :value="v">{{ v }}</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="QN">
        <div class="build__row">
          <el-input v-model="form.qn" class="mono-input" maxlength="20" clearable />
          <el-button @click="now">{{ t('tools.build.now') }}</el-button>
        </div>
      </el-form-item>
      <el-form-item label="ST">
        <el-select v-model="form.st" filterable allow-create default-first-option style="width: 100%">
          <el-option v-for="s in stOptions" :key="s" :value="s" :label="`${s} ${stName(s)}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="CN">
        <el-select v-model="form.cn" filterable allow-create default-first-option style="width: 100%">
          <el-option v-for="c in cnOptions" :key="c" :value="c" :label="`${c} ${cnName(c)}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="PW">
        <el-input v-model="form.pw" class="mono-input" maxlength="64" />
      </el-form-item>
      <el-form-item label="MN">
        <el-input
          v-model="form.mn"
          class="mono-input"
          maxlength="64"
          :placeholder="t('tools.build.mnEmpty')"
        />
      </el-form-item>
      <el-form-item label="Flag">
        <el-checkbox v-model="form.split">{{ t('tools.build.flagSplit') }}</el-checkbox>
        <el-checkbox v-model="form.ack">{{ t('tools.build.flagAck') }}</el-checkbox>
        <span class="mono build__flag">= {{ flag }}</span>
      </el-form-item>
      <el-form-item label="CP">
        <el-input
          v-model="form.cpText"
          type="textarea"
          :rows="3"
          class="mono-input"
          spellcheck="false"
          :placeholder="t('tools.build.cpPlaceholder')"
        />
      </el-form-item>
      <el-form-item v-if="form.version === '2025'" :label="t('tools.build.key')">
        <el-input
          v-model="form.key"
          class="mono-input"
          clearable
          maxlength="64"
          :placeholder="t('tools.build.keyPlaceholder')"
        />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="loading" @click="build">{{ t('tools.build.run') }}</el-button>
      </el-form-item>
    </el-form>

    <div class="build__out">
      <div class="section-t">{{ t('tools.build.result') }}</div>
      <template v-if="result">
        <el-alert
          v-for="(w, i) in result.warnings ?? []"
          :key="i"
          :title="w"
          type="warning"
          :closable="false"
          show-icon
          class="build__alert"
        />
        <FrameView
          :frame="result.frame"
          :decrypted="result.encrypted"
          :crc-ok="result.encrypted ? true : undefined"
        />
        <div class="build__ops">
          <el-button type="primary" @click="copy(result.frame)">
            <el-icon><CopyDocument /></el-icon>
            {{ t('common.action.copy') }}
          </el-button>
          <el-button v-if="result.frameHex" @click="copy(result.frameHex)">
            <el-icon><CopyDocument /></el-icon>
            {{ t('tools.build.copyHex') }}
          </el-button>
          <el-button @click="emit('parse', result.frame, result.encrypted ? form.key.trim() : '')">
            {{ t('tools.build.toParse') }}
          </el-button>
        </div>
        <div v-if="result.encrypted" class="muted build__note">{{ t('tools.build.encryptedNote') }}</div>
        <div class="kv">
          <span>{{ t('tools.build.length') }}</span>
          <span class="mono">{{ lengthText }}</span>
        </div>
        <div class="kv">
          <span>CRC</span>
          <span class="mono">{{ result.crc }}</span>
        </div>
        <div class="kv kv--block">
          <span>{{ t('tools.build.dataSegment') }}</span>
          <span class="mono">{{ result.dataSegment }}</span>
        </div>
        <div v-if="result.frameHex" class="kv kv--block">
          <span>{{ t('tools.build.frameHex') }}</span>
          <span class="mono">{{ result.frameHex }}</span>
        </div>
      </template>
      <el-empty v-else :description="t('tools.build.empty')" :image-size="72" />
    </div>
  </div>
</template>

<style scoped lang="scss">
.build {
  display: grid;
  grid-template-columns: 440px minmax(0, 1fr);
  gap: 24px;
  align-items: start;
}

.build__row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.build__flag {
  margin-left: 12px;
  font-weight: 600;
}

.build__alert {
  margin-bottom: 8px;
}

.build__note {
  margin-bottom: 6px;
  font-size: 12px;
}

.build__ops {
  display: flex;
  gap: 8px;
  margin: 10px 0;
}

.section-t {
  margin: 0 0 8px;
  font-weight: 600;
}

.kv {
  display: flex;
  gap: 12px;
  justify-content: space-between;
  padding: 6px 0;
  font-size: 13px;
  border-bottom: 1px dashed var(--eh-border);

  > span:first-child {
    flex: none;
    color: var(--el-text-color-secondary);
  }

  &--block .mono {
    word-break: break-all;
    text-align: right;
  }
}

.mono-input :deep(textarea),
.mono-input :deep(input) {
  font-family: var(--eh-mono);
  font-size: 12.5px;
}

@media (max-width: 1000px) {
  .build {
    grid-template-columns: 1fr;
  }
}
</style>
