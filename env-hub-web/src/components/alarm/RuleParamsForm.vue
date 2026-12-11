<script setup lang="ts">
import { watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { RuleParamDef, RuleParamValue } from '@/types/alarm'

/**
 * 按 `/alarm-rules/types` 给的参数定义渲染规则参数（和命令表单同一个思路，前端不写死任何规则类型）。
 * NUMBER 数字框、SELECT 下拉、BOOL 开关、PERIOD 数据周期单选（RTD / MINUTE / HOUR，选项以后端给的为准）。
 * 放在父级 el-form 里用，只渲染表单项；缺省值在定义变化时补齐，已有的值不覆盖。
 */
const props = defineProps<{ defs: RuleParamDef[] }>()
const model = defineModel<Record<string, RuleParamValue>>({ required: true })
const { t } = useI18n()

const PERIODS = ['RTD', 'MINUTE', 'HOUR']

function defaultOf(d: RuleParamDef): RuleParamValue {
  const v = d.defaultValue
  switch (d.type) {
    case 'NUMBER': {
      if (v == null || v === '') return null
      const n = Number(v)
      return Number.isFinite(n) ? n : null
    }
    case 'BOOL':
      return v === true || v === 'true'
    case 'PERIOD':
      if (v == null || v === '') return d.options?.[0]?.value ?? PERIODS[0]!
      return String(Array.isArray(v) ? v[0] : v)
    default:
      return v == null ? (d.options?.[0]?.value ?? '') : String(v)
  }
}

watch(
  () => props.defs,
  (defs) => {
    for (const d of defs) if (!(d.key in model.value)) model.value[d.key] = defaultOf(d)
  },
  { immediate: true },
)

const periodOptions = (d: RuleParamDef) =>
  d.options?.length ? d.options : PERIODS.map((p) => ({ value: p, label: t(`monitor.period.${p}`) }))

/** 必填参数里没填的，返回第一个的名称（父级提交前调用） */
function missing(): string | null {
  for (const d of props.defs) {
    const v = model.value[d.key]
    const empty = v == null || v === '' || (Array.isArray(v) && !v.length)
    if (d.required && empty) return d.label
  }
  return null
}

defineExpose({ missing })
</script>

<template>
  <el-form-item v-for="d in defs" :key="d.key" :label="d.label" :required="d.required">
    <el-input-number
      v-if="d.type === 'NUMBER'"
      :model-value="(model[d.key] as number | null) ?? undefined"
      :min="d.min ?? undefined"
      :max="d.max ?? undefined"
      :value-on-clear="null"
      controls-position="right"
      class="rp-input"
      @update:model-value="(v: number | null | undefined) => (model[d.key] = v ?? null)"
    />
    <el-switch
      v-else-if="d.type === 'BOOL'"
      :model-value="!!model[d.key]"
      @update:model-value="(v: string | number | boolean) => (model[d.key] = !!v)"
    />
    <el-radio-group
      v-else-if="d.type === 'PERIOD'"
      :model-value="(model[d.key] as string | null) ?? ''"
      @update:model-value="(v: string | number | boolean | undefined) => (model[d.key] = String(v ?? ''))"
    >
      <el-radio-button v-for="o in periodOptions(d)" :key="o.value" :value="o.value">
        {{ o.label }}
      </el-radio-button>
    </el-radio-group>
    <el-select
      v-else
      :model-value="(model[d.key] as string | null) ?? ''"
      class="rp-select"
      @update:model-value="(v: string) => (model[d.key] = v)"
    >
      <el-option v-for="o in d.options ?? []" :key="o.value" :value="o.value" :label="o.label" />
    </el-select>
    <div v-if="d.hint" class="muted rp-hint">{{ d.hint }}</div>
  </el-form-item>
</template>

<style scoped>
.rp-input {
  width: 200px;
}

.rp-select {
  width: 260px;
}

.rp-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}
</style>
