<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'

/**
 * 还没实现的页面：按路由名显示页面名称和计划内容（文案在 placeholder.ts，键是路由名的驼峰形式）。
 */
const { t, te } = useI18n()
const route = useRoute()

const key = computed(() =>
  String(route.name ?? '').replace(/-([a-z0-9])/g, (_, c: string) => c.toUpperCase()),
)
const title = computed(() => (route.meta.title ? t(route.meta.title) : ''))
const plan = computed(() => (te(`placeholder.plan.${key.value}`) ? t(`placeholder.plan.${key.value}`) : ''))
</script>

<template>
  <div class="eh-page">
    <div class="eh-card placeholder">
      <el-result icon="info" :title="title" :sub-title="t('placeholder.underDevelopment')">
        <template #extra>
          <p v-if="plan" class="placeholder__plan">{{ plan }}</p>
        </template>
      </el-result>
    </div>
  </div>
</template>

<style scoped lang="scss">
.placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 360px;

  &__plan {
    max-width: 560px;
    margin: 0;
    line-height: 1.8;
    color: var(--el-text-color-secondary);
    text-align: left;
  }
}
</style>
