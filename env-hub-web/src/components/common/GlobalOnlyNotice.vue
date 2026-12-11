<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { usePermission } from '@/composables/usePermission'

/**
 * 全平台共用的配置（系统设置、角色、AI 模型、推送、转发等）：有权限点但受组织范围限制的用户只能看，
 * 页面顶部给一句提示。超级管理员和没有这个权限点的用户都不显示。
 */
const props = defineProps<{ permission: string | string[]; text?: string }>()
const { t } = useI18n()
const { can, canGlobal } = usePermission()
const visible = computed(() => can(props.permission) && !canGlobal(props.permission))
</script>

<template>
  <el-alert
    v-if="visible"
    type="info"
    :closable="false"
    show-icon
    :title="text || t('common.message.globalReadOnly')"
    class="global-only"
  />
</template>

<style scoped>
.global-only {
  flex: none;
}
</style>
