<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { toolApi } from '@/api/tools'
import { utf8Length } from '@/utils/hj212'

/**
 * SM4 页签：ECB、不自动填充，长度不对时后端给提示；输入带 CP=&&…&& 的整条报文时只处理 CP。
 * 密钥（16 个字符或 32 位十六进制）只用于这一次计算，不保存、不记日志。
 */
const { t } = useI18n()
const key = ref('0000000000000000')
const direction = ref<'encrypt' | 'decrypt'>('encrypt')
/** 加密时明文按十六进制理解（核对标准里的测试向量用） */
const hexInput = ref(false)
const input = ref('')
const output = ref('')
const outputHex = ref('')
const hint = ref('')
const loading = ref(false)

/** 输入长度提示：加密看明文的字节数，解密看十六进制密文的字节数；整条报文（带 CP=&&）由后端只处理 CP，不提示 */
const lengthHint = computed(() => {
  const text = input.value
  if (!text || text.includes('CP=&&')) return ''
  if (direction.value === 'encrypt' && !hexInput.value) {
    const n = utf8Length(text)
    return t(n % 16 === 0 ? 'tools.sm4.plainBytes' : 'tools.sm4.plainBytesBad', { n })
  }
  const hex = text.replace(/0x|[\s,{}]/gi, '')
  const n = hex.length / 2
  return t(hex.length % 32 === 0 ? 'tools.sm4.cipherBytes' : 'tools.sm4.cipherBytesBad', { n })
})

async function run() {
  if (!key.value.trim()) {
    ElMessage.warning(t('tools.sm4.keyRequired'))
    return
  }
  if (!input.value) return
  loading.value = true
  try {
    const r =
      direction.value === 'encrypt'
        ? await toolApi.sm4Encrypt(key.value.trim(), input.value, hexInput.value)
        : await toolApi.sm4Decrypt(key.value.trim(), input.value)
    output.value = r.result ?? ''
    outputHex.value = r.hex ?? ''
    hint.value = r.hint ?? ''
  } catch {
    output.value = ''
    outputHex.value = ''
    hint.value = ''
  } finally {
    loading.value = false
  }
}

function swap() {
  if (!output.value) return
  input.value = output.value
  output.value = ''
  outputHex.value = ''
  hint.value = ''
  hexInput.value = false
  direction.value = direction.value === 'encrypt' ? 'decrypt' : 'encrypt'
}

function copy() {
  void navigator.clipboard?.writeText(output.value)
  ElMessage.success(t('common.message.copied'))
}
</script>

<template>
  <div class="sm4">
    <el-form label-width="80px" @submit.prevent>
      <el-form-item :label="t('tools.sm4.key')">
        <el-input v-model="key" class="mono-input" maxlength="64" clearable />
        <div class="muted sm4__note">{{ t('tools.sm4.keyNote') }}</div>
      </el-form-item>
      <el-form-item :label="t('tools.sm4.direction')">
        <el-radio-group v-model="direction">
          <el-radio-button value="encrypt">{{ t('tools.sm4.encrypt') }}</el-radio-button>
          <el-radio-button value="decrypt">{{ t('tools.sm4.decrypt') }}</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item :label="t('tools.sm4.input')">
        <el-input
          v-model="input"
          type="textarea"
          :rows="5"
          spellcheck="false"
          class="mono-input"
          :placeholder="
            t(direction === 'encrypt' ? 'tools.sm4.plainPlaceholder' : 'tools.sm4.cipherPlaceholder')
          "
        />
        <div v-if="lengthHint" class="muted sm4__note">{{ lengthHint }}</div>
        <el-checkbox v-if="direction === 'encrypt'" v-model="hexInput" class="sm4__note">
          {{ t('tools.sm4.hexInput') }}
        </el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="loading" @click="run">{{ t('tools.sm4.run') }}</el-button>
      </el-form-item>
    </el-form>

    <div>
      <div class="section-t">{{ t('tools.sm4.output') }}</div>
      <el-alert v-if="hint" type="warning" :closable="false" show-icon :title="hint" class="sm4__hint" />
      <pre class="code-block sm4__out">{{ output || t('tools.sm4.outputEmpty') }}</pre>
      <template v-if="outputHex">
        <div class="section-t sm4__hex-t">{{ t('tools.sm4.plainHex') }}</div>
        <pre class="code-block">{{ outputHex }}</pre>
      </template>
      <div v-if="output" class="sm4__ops">
        <el-button @click="copy">
          <el-icon><CopyDocument /></el-icon>
          {{ t('common.action.copy') }}
        </el-button>
        <el-button @click="swap">{{ t('tools.sm4.swap') }}</el-button>
      </div>
      <el-alert type="info" :closable="false" show-icon :title="t('tools.sm4.cpOnly')" class="sm4__alert" />
    </div>
  </div>
</template>

<style scoped lang="scss">
.sm4 {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 24px;
  max-width: 1100px;
}

.sm4__note {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
}

.sm4__hint {
  margin-bottom: 8px;
}

.sm4__hex-t {
  margin-top: 12px;
}

.sm4__out {
  min-height: 110px;
}

.sm4__ops {
  display: flex;
  gap: 8px;
  margin-top: 10px;
}

.sm4__alert {
  margin-top: 12px;
}

.section-t {
  margin: 0 0 8px;
  font-weight: 600;
}

.mono-input :deep(textarea),
.mono-input :deep(input) {
  font-family: var(--eh-mono);
  font-size: 12.5px;
}

@media (max-width: 900px) {
  .sm4 {
    grid-template-columns: 1fr;
  }
}
</style>
