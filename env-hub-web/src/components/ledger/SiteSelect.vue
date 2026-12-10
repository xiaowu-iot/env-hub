<script setup lang="ts">
import { onMounted, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { siteApi } from '@/api/ledger'
import type { Id } from '@/types/common'
import type { Site } from '@/types/ledger'

/** 站点下拉：先取前 200 个，输入关键字时远程查 */
withDefaults(defineProps<{ placeholder?: string; clearable?: boolean; disabled?: boolean }>(), {
  clearable: true,
})
const model = defineModel<Id | '' | null | undefined>()
const { t } = useI18n()
const options = shallowRef<Site[]>([])
const loading = shallowRef(false)

async function search(keyword = '') {
  loading.value = true
  try {
    const page = await siteApi.page({ keyword, page: 1, size: 200 })
    options.value = page.items
  } catch {
    options.value = []
  } finally {
    loading.value = false
  }
}

onMounted(() => void search())
</script>

<template>
  <el-select
    v-model="model"
    filterable
    remote
    :remote-method="search"
    :loading="loading"
    :placeholder="placeholder ?? t('ledger.widget.selectSite')"
    :clearable="clearable"
    :disabled="disabled"
  >
    <el-option v-for="s in options" :key="s.id" :label="s.name" :value="s.id">
      <span>{{ s.name }}</span>
      <span v-if="s.orgName" class="muted option-extra">{{ s.orgName }}</span>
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
