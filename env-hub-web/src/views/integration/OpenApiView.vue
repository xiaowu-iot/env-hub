<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { usePermission } from '@/composables/usePermission'
import OpenTokenTab from './openapi/OpenTokenTab.vue'
import OpenApiDocTab from './openapi/OpenApiDocTab.vue'

/** 开放接口：令牌（要 openapi:manage）和接口文档两个页签 */
const { t } = useI18n()
const { can } = usePermission()
const canManage = can('openapi:manage')
const tab = ref(canManage ? 'tokens' : 'docs')
</script>

<template>
  <div class="eh-page">
    <el-tabs v-model="tab" class="eh-card">
      <el-tab-pane v-if="canManage" :label="t('integration.tabs.tokens')" name="tokens">
        <OpenTokenTab />
      </el-tab-pane>
      <el-tab-pane :label="t('integration.tabs.docs')" name="docs" lazy>
        <OpenApiDocTab />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>
