<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted } from 'vue'
import { useOrgStore } from '@/stores/org'
import type { Id } from '@/types/common'

const { t } = useI18n()

withDefaults(
  defineProps<{ placeholder?: string; clearable?: boolean; disabled?: boolean; checkStrictly?: boolean }>(),
  {
    clearable: true,
    checkStrictly: true,
  },
)
const model = defineModel<Id | '' | undefined | null>()
const org = useOrgStore()
onMounted(() => void org.load())
</script>

<template>
  <el-tree-select
    v-model="model"
    :data="org.tree"
    :props="{ label: 'name', children: 'children' }"
    node-key="id"
    :check-strictly="checkStrictly"
    :placeholder="placeholder ?? t('ledger.widget.selectOrg')"
    :clearable="clearable"
    :disabled="disabled"
    default-expand-all
    filterable
    :render-after-expand="false"
  />
</template>
