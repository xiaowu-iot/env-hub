<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { flagLevel, flagTable } from '@/utils/data'

/**
 * 数据标记徽标。标记含义按版本解释：2017（及 2005）用表 8，2025 用表 10（设备）和表 11（工况）；
 * 同一个字母两版含义不同（B：2017 是通讯异常，2025 是闷炉），所以要带上版本。
 * `wide` 时字母后面跟名称，否则名称放在悬停提示里。
 */
const props = defineProps<{ flag?: string | null; version?: string | null; wide?: boolean }>()
const { t, te } = useI18n()

const label = computed(() => {
  const f = props.flag
  if (!f) return ''
  const key = `hj212.flag${flagTable(props.version)}.${f}`
  if (te(key)) return t(key)
  return te(`hj212.dataFlag.${f}`) ? t(`hj212.dataFlag.${f}`) : t('hj212.flagUnknown')
})
const level = computed(() => flagLevel(props.flag))
const text = computed(() => (props.wide ? `${props.flag} ${label.value}` : (props.flag ?? '')))
</script>

<template>
  <span v-if="flag" :class="['flag-badge', `flag-${level}`, { wide }]" :title="`${flag} ${label}`">
    {{ text }}
  </span>
</template>

<style scoped>
.flag-badge {
  display: inline-block;
  min-width: 18px;
  padding: 0 4px;
  font-family: var(--eh-mono);
  font-size: 11px;
  font-weight: 600;
  line-height: 17px;
  text-align: center;
  white-space: nowrap;
  vertical-align: 1px;
  border: 1px solid transparent;
  border-radius: 3px;
}

.flag-badge.wide {
  font-family: inherit;
}

.flag-ok {
  color: var(--el-color-success);
  background: var(--el-color-success-light-9);
  border-color: var(--el-color-success-light-7);
}

.flag-warn {
  color: var(--el-color-warning-dark-2);
  background: var(--el-color-warning-light-9);
  border-color: var(--el-color-warning-light-7);
}

.flag-bad {
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  border-color: var(--el-color-danger-light-7);
}

.flag-info {
  color: var(--el-text-color-regular);
  background: var(--el-fill-color);
  border-color: var(--el-border-color-lighter);
}
</style>
