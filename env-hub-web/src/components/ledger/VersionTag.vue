<script setup lang="ts">
import { computed } from 'vue'

/** 协议版本徽标：2025 蓝、2017 灰、2005 浅灰；AUTO 时显示识别出来的版本 */
const props = defineProps<{ version?: string | null; detected?: string | null }>()

const shown = computed(() => {
  const v = props.version === 'AUTO' || !props.version ? props.detected : props.version
  return v || null
})
</script>

<template>
  <span v-if="shown" :class="['ver-tag', `ver-${shown}`]">{{ shown }}</span>
  <span v-else-if="version === 'AUTO'" class="ver-tag ver-auto">AUTO</span>
  <span v-else class="muted">—</span>
</template>

<style scoped>
.ver-tag {
  display: inline-block;
  padding: 0 5px;
  font-family: var(--eh-mono);
  font-size: 11.5px;
  font-weight: 600;
  line-height: 18px;
  color: #fff;
  background: #94a3b8;
  border-radius: 3px;
}

.ver-2025 {
  background: #1f6feb;
}

.ver-2017 {
  background: #64748b;
}

.ver-auto {
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color);
}
</style>
