<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'
import type { FactorVersion } from '@/types/ledger'
import { decimalsOf, formatValue } from '@/utils/data'
import FlagBadge from './FlagBadge.vue'

/**
 * 监测值：按因子缺省数据类型（如 N5.2）定小数位，超限标红并提示限值，带数据标记徽标。
 * 非 N 标记的值不判超限（由后端给 over），显示为灰色。
 */
const props = withDefaults(
  defineProps<{
    value: number | string | null | undefined
    code?: string | null
    flag?: string | null
    over?: boolean
    unit?: string | null
    /** 小数位；不给时按因子字典的数据类型 */
    decimals?: number | null
    version?: string | null
    upperLimit?: number | null
    lowerLimit?: number | null
    /** 标记徽标：always 总显示，abnormal 只在非 N 时显示，never 不显示 */
    showFlag?: 'always' | 'abnormal' | 'never'
    showUnit?: boolean
    size?: 'small' | 'default' | 'large'
  }>(),
  { showFlag: 'abnormal', showUnit: false, size: 'default' },
)
const { t } = useI18n()
const factors = useFactorStore()

const digits = computed(() => {
  if (props.decimals != null) return props.decimals
  if (!props.code) return null
  const v: FactorVersion = props.version === '2017' || props.version === '2005' ? '2017' : '2025'
  return decimalsOf(factors.find(props.code, v)?.dataType)
})
const text = computed(() => formatValue(props.value, digits.value))
const abnormal = computed(() => !!props.flag && props.flag !== 'N')
const flagShown = computed(
  () => !!props.flag && (props.showFlag === 'always' || (props.showFlag === 'abnormal' && abnormal.value)),
)

/** 超限时说明超的是哪条限值 */
const title = computed(() => {
  if (!props.over) return undefined
  const v = Number(props.value)
  if (props.upperLimit != null && v > props.upperLimit)
    return t('monitor.value.overUpper', { n: props.upperLimit })
  if (props.lowerLimit != null && v < props.lowerLimit)
    return t('monitor.value.underLower', { n: props.lowerLimit })
  return t('monitor.value.over')
})
</script>

<template>
  <span :class="['factor-value', `fv-${size}`, { over, abnormal: abnormal && !over }]" :title="title">
    <span class="fv-num">{{ text }}</span>
    <small v-if="showUnit && unit" class="fv-unit">{{ unit }}</small>
    <FlagBadge v-if="flagShown" :flag="flag" :version="version" class="fv-flag" />
  </span>
</template>

<style scoped>
.factor-value {
  display: inline-flex;
  gap: 3px;
  align-items: baseline;
  white-space: nowrap;
}

.fv-num {
  font-family: var(--eh-mono);
  font-variant-numeric: tabular-nums;
}

.fv-small .fv-num {
  font-size: 12.5px;
}

.fv-default .fv-num {
  font-size: 13.5px;
  font-weight: 600;
}

.fv-large .fv-num {
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
}

.fv-unit {
  font-size: 11.5px;
  color: var(--el-text-color-secondary);
}

.fv-flag {
  margin-left: 3px;
}

.over .fv-num {
  color: var(--el-color-danger);
}

.abnormal .fv-num {
  color: var(--el-text-color-secondary);
}
</style>
