<script setup lang="ts">
defineProps<{
  label: string
  value: string | number | null | undefined
  icon?: string
  color?: string
  sub?: string
}>()
</script>

<template>
  <div class="stat">
    <div
      class="stat__icon"
      :style="{
        color: color ?? 'var(--el-color-primary)',
        background: `color-mix(in srgb, ${color ?? 'var(--el-color-primary)'} 12%, transparent)`,
      }"
    >
      <el-icon :size="22"><component :is="icon ?? 'DataLine'" /></el-icon>
    </div>
    <div class="stat__body">
      <div class="stat__label">{{ label }}</div>
      <div class="stat__value">{{ value ?? '—' }}</div>
      <div v-if="sub" class="stat__sub">{{ sub }}</div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.stat {
  display: flex;
  gap: 14px;
  align-items: center;
  padding: 16px;
  background: var(--eh-panel-bg);
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &__icon {
    display: flex;
    flex: none;
    align-items: center;
    justify-content: center;
    width: 44px;
    height: 44px;
    border-radius: 8px;
  }

  &__label {
    font-size: 13px;
    color: var(--el-text-color-secondary);
  }

  &__value {
    margin-top: 2px;
    font-size: 24px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  &__sub {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }
}
</style>
