<script setup lang="ts">
import { onMounted, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dauApi, siteApi } from '@/api/ledger'
import type { Id } from '@/types/common'

/**
 * 多选站点或数采仪（报警规则范围、推送订阅范围、补发设备）：先取前 200 个，输入关键字时远程查。
 * 已选但不在当前结果里的保留在选项里，名字不丢。
 */
const props = withDefaults(
  defineProps<{ kind: 'site' | 'dau'; placeholder?: string; disabled?: boolean }>(),
  {
    disabled: false,
  },
)
const model = defineModel<Id[]>({ default: () => [] })
const { t } = useI18n()

interface Opt {
  id: Id
  label: string
  extra: string | null
}
const options = shallowRef<Opt[]>([])
const known = new Map<Id, Opt>()
const loading = shallowRef(false)

async function search(keyword = '') {
  loading.value = true
  try {
    const list: Opt[] =
      props.kind === 'site'
        ? (await siteApi.page({ keyword, page: 1, size: 200 })).items.map((s) => ({
            id: s.id,
            label: s.name,
            extra: s.orgName ?? null,
          }))
        : (await dauApi.page({ keyword, page: 1, size: 200 })).items.map((d) => ({
            id: d.id,
            label: d.mn ?? d.id,
            extra: d.siteName ?? null,
          }))
    list.forEach((o) => known.set(o.id, o))
    const ids = new Set(list.map((o) => o.id))
    const kept = model.value.filter((id) => !ids.has(id)).map((id) => known.get(id))
    options.value = [...kept.filter((o): o is Opt => !!o), ...list]
  } catch {
    options.value = model.value.map((id) => known.get(id)).filter((o): o is Opt => !!o)
  } finally {
    loading.value = false
  }
}

onMounted(() => void search())
watch(
  () => props.kind,
  () => void search(),
)
</script>

<template>
  <el-select
    v-model="model"
    multiple
    filterable
    remote
    collapse-tags
    collapse-tags-tooltip
    :max-collapse-tags="4"
    :remote-method="search"
    :loading="loading"
    :disabled="disabled"
    :placeholder="
      placeholder ?? (kind === 'site' ? t('ledger.widget.selectSite') : t('ledger.widget.selectDau'))
    "
  >
    <el-option v-for="o in options" :key="o.id" :label="o.label" :value="o.id">
      <span :class="{ mono: kind === 'dau' }">{{ o.label }}</span>
      <span v-if="o.extra" class="muted option-extra">{{ o.extra }}</span>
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
