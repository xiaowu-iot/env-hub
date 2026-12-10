<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { SiteType } from '@/types/ledger'
import { SITE_TYPE_ST, ST_CODES } from '@/utils/hj212'

/** 系统编码下拉（表 7）：按站点类型把推荐的放在前面 */
const props = withDefaults(
  defineProps<{ siteType?: SiteType | ''; placeholder?: string; clearable?: boolean }>(),
  { clearable: true },
)
const model = defineModel<string | null | undefined>()
const { t } = useI18n()

const groups = computed(() => {
  const recommended = props.siteType ? SITE_TYPE_ST[props.siteType] : []
  const others = ST_CODES.filter((c) => !recommended.includes(c))
  return recommended.length
    ? [
        { label: t('ledger.site.stRecommended'), codes: recommended },
        { label: t('ledger.site.stOthers'), codes: others },
      ]
    : [{ label: '', codes: others }]
})
</script>

<template>
  <el-select
    v-model="model"
    filterable
    :clearable="clearable"
    :placeholder="placeholder ?? t('ledger.widget.selectSt')"
  >
    <template v-for="g in groups" :key="g.label">
      <el-option-group v-if="g.label" :label="g.label">
        <el-option v-for="c in g.codes" :key="c" :label="`${c} ${t(`hj212.st.${c}`)}`" :value="c" />
      </el-option-group>
      <template v-else>
        <el-option v-for="c in g.codes" :key="c" :label="`${c} ${t(`hj212.st.${c}`)}`" :value="c" />
      </template>
    </template>
  </el-select>
</template>
