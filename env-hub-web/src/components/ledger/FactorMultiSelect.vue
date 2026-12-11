<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'

/**
 * 多选因子编码（转发因子过滤、推送订阅因子）：2025 和 2017 字典合在一起按编码、名称过滤，
 * 字典里没有的编码也可以直接输入。
 */
withDefaults(defineProps<{ placeholder?: string; disabled?: boolean }>(), { disabled: false })
const model = defineModel<string[]>({ default: () => [] })
const { t } = useI18n()
const store = useFactorStore()
const keyword = ref('')

const all = computed(() => {
  const seen = new Map<string, string>()
  for (const v of ['2025', '2017'] as const)
    for (const f of store.lists[v] ?? [])
      if (f.enabled && !seen.has(f.code)) seen.set(f.code, store.displayName(f))
  return [...seen].map(([code, name]) => ({ code, name }))
})

const options = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  const list = k
    ? all.value.filter((f) => f.code.toLowerCase().includes(k) || f.name.toLowerCase().includes(k))
    : all.value
  return list.slice(0, 200)
})

onMounted(() => {
  void store.load('2025')
  void store.load('2017')
})
</script>

<template>
  <el-select
    v-model="model"
    multiple
    filterable
    allow-create
    default-first-option
    collapse-tags
    collapse-tags-tooltip
    :max-collapse-tags="6"
    :filter-method="(v: string) => (keyword = v)"
    :disabled="disabled"
    :placeholder="placeholder ?? t('ledger.widget.selectFactor')"
  >
    <el-option v-for="f in options" :key="f.code" :label="f.code" :value="f.code">
      <span class="mono">{{ f.code }}</span>
      <span class="muted option-extra">{{ f.name }}</span>
    </el-option>
  </el-select>
</template>

<style scoped>
.option-extra {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}
</style>
