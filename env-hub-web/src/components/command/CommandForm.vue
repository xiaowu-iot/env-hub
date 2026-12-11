<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import type { FormInstance, FormItemRule } from 'element-plus'
import type { CommandDef, CommandField } from '@/types/command'

/**
 * 按命令目录的表单定义渲染参数表单：字段类型、必填、范围、格式、选项、缺省值都来自后端，
 * 这里不写死任何命令。时间字段提交 ISO-8601，由后端按版本转成报文里的格式。
 * 调 `collect()` 校验并取参数，校验不过返回 null。
 */
const props = defineProps<{ command: CommandDef; disabled?: boolean }>()
const { t } = useI18n()

type FieldValue = string | number | Date | null | undefined
// 按控件类型分开存，模板里的 v-model 类型才对得上；校验用合起来的 model
const texts = reactive<Record<string, string>>({})
const nums = reactive<Record<string, number | undefined>>({})
const dates = reactive<Record<string, Date | null>>({})
const model = computed<Record<string, FieldValue>>(() => ({ ...texts, ...nums, ...dates }))
const formRef = ref<FormInstance>()

function initDate(d: string | null | undefined): Date | null {
  if (!d) return null
  if (d.toUpperCase() === 'NOW') return new Date()
  const parsed = dayjs(d)
  return parsed.isValid() ? parsed.toDate() : null
}

function initNumber(d: string | null | undefined): number | undefined {
  if (d == null || d === '') return undefined
  const n = Number(d)
  return Number.isFinite(n) ? n : undefined
}

function reset(c: CommandDef) {
  for (const store of [texts, nums, dates]) for (const k of Object.keys(store)) delete store[k]
  for (const f of c.fields) {
    if (f.type === 'DATETIME') dates[f.key] = initDate(f.defaultValue)
    else if (f.type === 'NUMBER') nums[f.key] = initNumber(f.defaultValue)
    else texts[f.key] = f.defaultValue ?? ''
  }
}

watch(
  () => props.command,
  (c) => {
    reset(c)
    formRef.value?.clearValidate()
  },
  { immediate: true },
)

function rulesOf(f: CommandField): FormItemRule[] {
  const rules: FormItemRule[] = []
  if (f.required) {
    rules.push({
      required: true,
      message: t('command.form.required', { field: f.label }),
      trigger: f.type === 'TEXT' || f.type === 'PASSWORD' ? 'blur' : 'change',
    })
  }
  if (f.pattern && (f.type === 'TEXT' || f.type === 'PASSWORD')) {
    let re: RegExp | null = null
    try {
      re = new RegExp(`^(?:${f.pattern})$`)
    } catch {
      re = null
    }
    if (re) {
      const pattern = re
      rules.push({
        validator: (_r, v: unknown, cb) =>
          v == null || v === '' || pattern.test(String(v))
            ? cb()
            : cb(new Error(f.hint || t('command.form.pattern', { field: f.label }))),
        trigger: 'blur',
      })
    }
  }
  return rules
}

const rules = computed(() => Object.fromEntries(props.command.fields.map((f) => [f.key, rulesOf(f)])))

function toParam(f: CommandField, v: FieldValue): string | null {
  if (v == null || v === '') return null
  if (f.type === 'DATETIME') return dayjs(v).toISOString()
  return String(v)
}

async function collect(): Promise<Record<string, string> | null> {
  if (formRef.value && !(await formRef.value.validate().catch(() => false))) return null
  const out: Record<string, string> = {}
  for (const f of props.command.fields) {
    const p = toParam(f, model.value[f.key])
    if (p != null) out[f.key] = p
  }
  return out
}

defineExpose({ collect })
</script>

<template>
  <el-form
    ref="formRef"
    :model="model"
    :rules="rules"
    :disabled="disabled"
    label-width="auto"
    class="command-form"
    @submit.prevent
  >
    <el-form-item v-for="f in command.fields" :key="f.key" :label="f.label" :prop="f.key">
      <el-input-number
        v-if="f.type === 'NUMBER'"
        v-model="nums[f.key]"
        :min="f.min ?? undefined"
        :max="f.max ?? undefined"
        controls-position="right"
        class="cf-input"
      />
      <el-date-picker
        v-else-if="f.type === 'DATETIME'"
        v-model="dates[f.key]"
        type="datetime"
        format="YYYY-MM-DD HH:mm:ss"
        class="cf-input"
      />
      <el-select
        v-else-if="f.type === 'SELECT' || f.type === 'POLID' || f.type === 'INFOID'"
        v-model="texts[f.key]"
        :filterable="f.type !== 'SELECT'"
        :clearable="!f.required"
        :placeholder="f.type === 'POLID' && !f.required ? t('command.form.dauItself') : undefined"
        class="cf-select"
      >
        <el-option v-for="o in f.options ?? []" :key="o.value" :value="o.value" :label="o.label">
          <span>{{ o.label }}</span>
          <span v-if="o.label !== o.value" class="muted mono cf-code">{{ o.value }}</span>
        </el-option>
      </el-select>
      <el-input
        v-else
        v-model="texts[f.key]"
        :type="f.type === 'PASSWORD' ? 'password' : 'text'"
        :show-password="f.type === 'PASSWORD'"
        autocomplete="off"
        class="cf-input"
      />
      <div v-if="f.hint" class="muted cf-hint">{{ f.hint }}</div>
    </el-form-item>
    <el-form-item v-if="!command.fields.length" :label="t('command.form.params')">
      <span class="muted">{{ t('command.form.noParams') }}</span>
    </el-form-item>
    <!-- 调用方追加的表单项（超时、发送按钮），和参数共用标签宽度 -->
    <slot />
  </el-form>
</template>

<style scoped>
.cf-input {
  width: 240px;
}

.cf-select {
  width: 300px;
}

.cf-hint {
  width: 100%;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
}

.cf-code {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}
</style>
