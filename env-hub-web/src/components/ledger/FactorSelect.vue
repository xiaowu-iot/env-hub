<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'
import type { Factor, FactorVersion } from '@/types/ledger'

/** 因子下拉：从字典里按编码、名称过滤，只列启用的 */
const props = withDefaults(
  defineProps<{
    version?: FactorVersion
    placeholder?: string
    clearable?: boolean
    disabled?: boolean
    /** 已选过的编码，下拉里置灰 */
    exclude?: string[]
  }>(),
  { version: '2025', clearable: true },
)
const model = defineModel<string | null | undefined>()
const emit = defineEmits<{ pick: [factor: Factor] }>()
const { t } = useI18n()
const store = useFactorStore()
const keyword = ref('')

const all = computed(() => (store.lists[props.version] ?? []).filter((f) => f.enabled))
const options = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  const list = k
    ? all.value.filter(
        (f) =>
          f.code.toLowerCase().includes(k) ||
          f.nameZh.toLowerCase().includes(k) ||
          (f.nameEn ?? '').toLowerCase().includes(k),
      )
    : all.value
  return list.slice(0, 200)
})

function filter(value: string) {
  keyword.value = value
}

function onChange(code: string) {
  const f = all.value.find((x) => x.code === code)
  if (f) emit('pick', f)
}

onMounted(() => void store.load(props.version))
watch(
  () => props.version,
  (v) => void store.load(v),
)
</script>

<template>
  <el-select
    v-model="model"
    filterable
    :filter-method="filter"
    :placeholder="placeholder ?? t('ledger.widget.selectFactor')"
    :clearable="clearable"
    :disabled="disabled"
    @change="onChange"
    @visible-change="(v: boolean) => v && filter('')"
  >
    <el-option
      v-for="f in options"
      :key="f.code"
      :label="`${f.code} ${store.displayName(f)}`"
      :value="f.code"
      :disabled="exclude?.includes(f.code) && f.code !== model"
    >
      <span class="mono">{{ f.code }}</span>
      <span class="ml-6">{{ store.displayName(f) }}</span>
      <span v-if="f.unit" class="muted option-extra">{{ f.unit }}</span>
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
