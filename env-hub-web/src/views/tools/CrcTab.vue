<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { toolApi } from '@/api/tools'
import type { CrcResult } from '@/types/tools'
import FrameView from '@/components/hj212/FrameView.vue'

/** CRC / 长度页签：输入数据段（QN 到 CP 结束），后端算 UTF-8 字节长度和 CRC16，并拼出完整报文 */
const { t } = useI18n()
const text = ref('QN=20240601085857223;ST=32;CN=1011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&&&')
const loading = ref(false)
const result = shallowRef<CrcResult | null>(null)
/** 算的是哪段文字（输入框改了以后结果不跟着变） */
const computedFor = ref('')

async function run() {
  const data = text.value.replace(/[\r\n]+$/, '')
  if (!data) return
  loading.value = true
  try {
    result.value = await toolApi.crc(data)
    computedFor.value = data
  } catch {
    result.value = null
  } finally {
    loading.value = false
  }
}

const lengthText = computed(() => (result.value ? String(result.value.length).padStart(4, '0') : '—'))
const fullFrame = computed(() =>
  result.value ? `##${lengthText.value}${computedFor.value}${result.value.crc}\r\n` : '',
)
</script>

<template>
  <div class="crc">
    <div class="muted crc__note">{{ t('tools.crc.inputNote') }}</div>
    <el-input v-model="text" type="textarea" :rows="3" spellcheck="false" class="mono-input" />
    <el-button type="primary" :loading="loading" class="crc__run" @click="run">
      {{ t('tools.crc.run') }}
    </el-button>
    <template v-if="result">
      <div class="crc__cards">
        <div class="crc__card">
          <div class="muted">{{ t('tools.crc.length') }}</div>
          <div class="mono crc__big">{{ lengthText }}</div>
        </div>
        <div class="crc__card">
          <div class="muted">{{ t('tools.crc.crc') }}</div>
          <div class="mono crc__big">{{ result.crc }}</div>
        </div>
        <div class="crc__card">
          <div class="muted">{{ t('tools.crc.utf8Title') }}</div>
          <div class="crc__tip">{{ t('tools.crc.utf8Tip') }}</div>
        </div>
      </div>
      <div class="section-t">{{ t('tools.crc.frame') }}</div>
      <FrameView :frame="fullFrame" />
    </template>
  </div>
</template>

<style scoped lang="scss">
.crc {
  max-width: 960px;
}

.crc__note {
  margin-bottom: 8px;
  font-size: 13px;
}

.crc__run {
  margin-top: 10px;
}

.crc__cards {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 14px;
}

.crc__card {
  padding: 12px 14px;
  font-size: 12.5px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
}

.crc__big {
  margin-top: 4px;
  font-size: 22px;
  font-weight: 600;
}

.crc__tip {
  margin-top: 6px;
  font-size: 13px;
  line-height: 1.6;
}

.section-t {
  margin: 16px 0 8px;
  font-weight: 600;
}

.mono-input :deep(textarea) {
  font-family: var(--eh-mono);
  font-size: 12.5px;
}

@media (max-width: 800px) {
  .crc__cards {
    grid-template-columns: 1fr;
  }
}
</style>
