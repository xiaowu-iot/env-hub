<script setup lang="ts">
import { onMounted, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { dauApi } from '@/api/ledger'
import type { Id } from '@/types/common'
import type { Dau } from '@/types/ledger'

/** 数采仪下拉：按 MN / 站点名称远程查 */
withDefaults(defineProps<{ placeholder?: string; clearable?: boolean; disabled?: boolean }>(), {
  clearable: true,
})
const model = defineModel<Id | '' | null | undefined>()
const { t } = useI18n()
const options = shallowRef<Dau[]>([])
const loading = shallowRef(false)

async function search(keyword = '') {
  loading.value = true
  try {
    const page = await dauApi.page({ keyword, page: 1, size: 200 })
    options.value = page.items
  } catch {
    options.value = []
  } finally {
    loading.value = false
  }
}

const label = (d: Dau) => `${d.mn ?? '—'}${d.siteName ? ` · ${d.siteName}` : ''}`

onMounted(() => void search())
</script>

<template>
  <el-select
    v-model="model"
    filterable
    remote
    :remote-method="search"
    :loading="loading"
    :placeholder="placeholder ?? t('ledger.widget.selectDau')"
    :clearable="clearable"
    :disabled="disabled"
  >
    <el-option v-for="d in options" :key="d.id" :label="label(d)" :value="d.id">
      <span class="mono">{{ d.mn ?? '—' }}</span>
      <span v-if="d.siteName" class="muted option-extra">{{ d.siteName }}</span>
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
