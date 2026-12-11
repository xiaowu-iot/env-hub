<script setup lang="ts">
import { computed } from 'vue'

/** 校验 / 诊断结论的图标：OK 绿勾、WARN 黄叹号、ERROR 红叉、INFO 蓝圈；也接受布尔值 */
const props = defineProps<{ level: string | boolean | null | undefined; size?: number }>()

const kind = computed(() => {
  const l = props.level
  if (l === true) return 'OK'
  if (l === false) return 'ERROR'
  const s = String(l ?? '').toUpperCase()
  if (s === 'OK' || s === 'PASS' || s === 'SUCCESS') return 'OK'
  if (s === 'WARN' || s === 'WARNING') return 'WARN'
  if (s === 'ERROR' || s === 'FAIL' || s === 'CRITICAL') return 'ERROR'
  return 'INFO'
})
</script>

<template>
  <el-icon v-if="kind === 'OK'" :size="size" color="var(--el-color-success)"><CircleCheckFilled /></el-icon>
  <el-icon v-else-if="kind === 'WARN'" :size="size" color="var(--el-color-warning)">
    <WarningFilled />
  </el-icon>
  <el-icon v-else-if="kind === 'ERROR'" :size="size" color="var(--el-color-danger)">
    <CircleCloseFilled />
  </el-icon>
  <el-icon v-else :size="size" color="var(--el-color-info)"><InfoFilled /></el-icon>
</template>
