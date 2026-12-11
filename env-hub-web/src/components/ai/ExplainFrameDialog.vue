<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import type { FrameExplanation } from '@/types/ai'
import FrameView from '@/components/hj212/FrameView.vue'
import LevelIcon from '@/components/common/LevelIcon.vue'
import MarkdownText from './MarkdownText.vue'

/**
 * 报文解读：规则和协议库逐条检查（版本位、长度、CRC、分隔符、DataTime、ST / CN、加密、版本差异），
 * 配了模型时再附一段讲解。密钥只用于解密，不进日志、不发给模型。
 */
const props = defineProps<{ frame: string; version?: string | null; secret?: string | null }>()
const visible = defineModel<boolean>({ required: true })
const { t } = useI18n()
const loading = ref(false)
const result = shallowRef<FrameExplanation | null>(null)

async function load() {
  loading.value = true
  result.value = null
  try {
    result.value = await aiApi.explainFrame(
      props.frame,
      props.version ?? undefined,
      props.secret ?? undefined,
    )
  } catch {
    // 已提示
  } finally {
    loading.value = false
  }
}

watch(visible, (v) => {
  if (v && props.frame) void load()
})
</script>

<template>
  <el-dialog v-model="visible" :title="t('ai.assist.explainTitle')" width="760px" append-to-body>
    <FrameView :frame="frame" />
    <div v-loading="loading" class="assist">
      <template v-if="result">
        <div class="assist__t">{{ t('ai.assist.checks') }}</div>
        <div v-for="(c, i) in result.checks" :key="i" class="check">
          <LevelIcon :level="c.level" />
          <span>{{ c.message }}</span>
        </div>
        <div v-if="!result.checks?.length" class="muted">{{ t('ai.assist.noChecks') }}</div>
        <div class="assist__t">{{ t('ai.assist.narrative') }}</div>
        <MarkdownText v-if="result.narrative" :text="result.narrative" />
        <div v-else class="muted">{{ t('ai.assist.noNarrative') }}</div>
      </template>
    </div>
    <template #footer>
      <el-button :loading="loading" @click="load">{{ t('ai.assist.again') }}</el-button>
      <el-button type="primary" @click="visible = false">{{ t('common.action.close') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.assist {
  min-height: 80px;
}

.assist__t {
  margin: 14px 0 6px;
  font-weight: 600;
}

.check {
  display: flex;
  gap: 8px;
  align-items: flex-start;
  padding: 3px 0;
  font-size: 13px;
  line-height: 1.6;
}

.check .el-icon {
  margin-top: 3px;
}
</style>
