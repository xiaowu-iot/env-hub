<script setup lang="ts">
import { onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useOrgStore } from '@/stores/org'
import type { SiteScope, SiteScopeType } from '@/types/push'
import MultiObjectSelect from '@/components/ledger/MultiObjectSelect.vue'

/** 推送订阅的站点范围：全部 / 按组织（含下级）/ 指定站点；全部时可以连未登记设备一起推 */
const model = defineModel<SiteScope>({ required: true })
const { t } = useI18n()
const org = useOrgStore()
const TYPES: SiteScopeType[] = ['ALL', 'ORG', 'SITE']

function changeType(v: string | number | boolean | undefined) {
  model.value = { type: v as SiteScopeType, ids: [], includeUnregistered: false }
}

onMounted(() => void org.load())
</script>

<template>
  <div class="sse">
    <el-radio-group :model-value="model.type" @change="changeType">
      <el-radio v-for="s in TYPES" :key="s" :value="s">{{ t(`push.scope.${s}`) }}</el-radio>
    </el-radio-group>
    <el-tree-select
      v-if="model.type === 'ORG'"
      v-model="model.ids"
      :data="org.tree"
      :props="{ label: 'name', children: 'children' }"
      node-key="id"
      multiple
      check-strictly
      show-checkbox
      default-expand-all
      :placeholder="t('ledger.widget.selectOrg')"
      style="width: 100%"
    />
    <MultiObjectSelect
      v-else-if="model.type === 'SITE'"
      v-model="model.ids"
      kind="site"
      style="width: 100%"
    />
    <el-checkbox v-else v-model="model.includeUnregistered">
      {{ t('push.scope.includeUnregistered') }}
    </el-checkbox>
  </div>
</template>

<style scoped>
.sse {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-start;
  width: 100%;
}
</style>
