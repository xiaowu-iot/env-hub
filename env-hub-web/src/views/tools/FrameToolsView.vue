<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import ParseTab from './ParseTab.vue'
import BuildTab from './BuildTab.vue'
import CrcTab from './CrcTab.vue'
import Sm4Tab from './Sm4Tab.vue'

/**
 * 报文工具：解析（逐段表格 + 校验结论，可填密钥解密）、组包、CRC / 长度、SM4 四个页签。
 * 计算全部由后端协议库完成，页面只负责输入和展示；组好的报文可以一键送去解析。
 */
type Tab = 'parse' | 'build' | 'crc' | 'sm4'

const { t } = useI18n()
const tab = ref<Tab>('parse')
const parseTab = ref<InstanceType<typeof ParseTab>>()

async function sendToParse(frame: string, key: string) {
  tab.value = 'parse'
  await nextTick()
  parseTab.value?.run(frame, key)
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-tabs v-model="tab">
        <el-tab-pane :label="t('tools.tab.parse')" name="parse">
          <ParseTab ref="parseTab" />
        </el-tab-pane>
        <el-tab-pane :label="t('tools.tab.build')" name="build" lazy>
          <BuildTab @parse="sendToParse" />
        </el-tab-pane>
        <el-tab-pane :label="t('tools.tab.crc')" name="crc" lazy>
          <CrcTab />
        </el-tab-pane>
        <el-tab-pane :label="t('tools.tab.sm4')" name="sm4" lazy>
          <Sm4Tab />
        </el-tab-pane>
      </el-tabs>
    </div>
  </div>
</template>
