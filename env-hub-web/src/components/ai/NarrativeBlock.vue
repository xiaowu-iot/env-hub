<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import MarkdownText from './MarkdownText.vue'

/** 讲解：配了模型时是模型讲的（「AI 讲解」），否则是规则拼的一段话（「规则小结」） */
defineProps<{ text: string | null | undefined; byModel?: boolean }>()
const { t } = useI18n()
</script>

<template>
  <div v-if="text" class="narrative">
    <div class="narrative__t">
      <el-icon v-if="byModel" color="var(--el-color-primary)"><MagicStick /></el-icon>
      {{ byModel ? t('ai.assist.byModel') : t('ai.assist.byRule') }}
    </div>
    <MarkdownText :text="text" />
  </div>
</template>

<style scoped>
.narrative {
  padding: 10px 12px;
  margin-top: 14px;
  background: var(--el-fill-color-lighter);
  border-radius: 6px;
}

.narrative__t {
  display: flex;
  gap: 4px;
  align-items: center;
  margin-bottom: 4px;
  font-weight: 600;
}
</style>
