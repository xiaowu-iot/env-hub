<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { aiDisabledMessage } from '@/api/http'
import { usePermission } from '@/composables/usePermission'
import { useAiStore } from '@/stores/ai'

/** AI 没开或没配模型时的提示条；needModel 时没有可用模型也提示，并引导去模型设置 */
const props = defineProps<{ needModel?: boolean }>()
const { t } = useI18n()
const { canGlobal } = usePermission()
const router = useRouter()
const ai = useAiStore()
onMounted(() => void ai.loadStatus())

const message = computed(() => {
  if (!ai.status) return null
  if (!ai.status.enabled) return aiDisabledMessage()
  if (props.needModel && !ai.ready)
    return canGlobal('ai:manage') ? t('ai.alert.noModel') : t('ai.alert.noModelAskAdmin')
  return null
})
const showLink = computed(() => !!ai.status?.enabled && canGlobal('ai:manage'))
</script>

<template>
  <el-alert v-if="message" type="warning" show-icon :closable="false" class="ai-alert">
    <template #title>
      {{ message }}
      <el-link
        v-if="showLink"
        type="primary"
        underline="never"
        class="ai-alert__link"
        @click="router.push('/ai-models')"
      >
        {{ t('ai.alert.goModels') }}
      </el-link>
    </template>
  </el-alert>
</template>

<style scoped>
.ai-alert__link {
  margin-left: 8px;
  vertical-align: baseline;
}
</style>
