<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import { dataApi } from '@/api/data'
import { useTable } from '@/composables/useTable'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { SiteInfoType } from '@/types/data'
import { formatTime } from '@/utils/format'
import { rangeShortcuts } from '@/utils/dates'
import TablePager from '@/components/common/TablePager.vue'

/**
 * 站点详情「现场机信息」：3020 上传的日志、状态、参数（按 i 编码分类），信息名称由后端按数采仪版本解释。
 * 日志内容原样显示（// 之间的内容不改）。
 */
const props = defineProps<{ dauId: Id; version: string | null }>()
const { t } = useI18n()
const factorStore = useFactorStore()

const TYPES: SiteInfoType[] = ['PARAM', 'STATE', 'LOG']
const type = ref<SiteInfoType>('PARAM')
const range = ref<[Date, Date]>([dayjs().subtract(7, 'day').startOf('day').toDate(), new Date()])

const table = useTable(
  (q) =>
    dataApi.siteInfo({
      dauId: props.dauId,
      type: type.value,
      begin: range.value[0].toISOString(),
      end: range.value[1].toISOString(),
      page: q.page,
      size: q.size,
    }),
  {},
  { immediate: false, pageSize: 50 },
)
watch(
  () => `${props.dauId}|${type.value}|${range.value.map((d) => +d).join('-')}`,
  () => void table.search(),
  { immediate: true },
)

const polName = (code: string | null) =>
  code
    ? `${factorStore.nameOf(code, props.version === '2017' ? '2017' : '2025') || code}`
    : t('monitor.info.dauItself')
</script>

<template>
  <div>
    <div class="sinfo__bar">
      <el-radio-group v-model="type">
        <el-radio-button v-for="x in TYPES" :key="x" :value="x">
          {{ t(`monitor.info.type.${x}`) }}
        </el-radio-button>
      </el-radio-group>
      <el-date-picker
        v-model="range"
        type="datetimerange"
        :shortcuts="rangeShortcuts"
        :clearable="false"
        format="YYYY-MM-DD HH:mm"
        style="width: 340px"
      />
      <span class="muted sinfo__hint">{{ t('monitor.info.hint') }}</span>
    </div>
    <el-table v-loading="table.loading" :data="table.rows" size="small">
      <el-table-column :label="t('monitor.data.dataTime')" width="160">
        <template #default="{ row }">
          <span class="mono">{{ formatTime(row.dataTime) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('monitor.info.polId')" min-width="160">
        <template #default="{ row }">
          {{ polName(row.polId) }}
          <span v-if="row.polId" class="muted mono">{{ row.polId }}</span>
        </template>
      </el-table-column>
      <el-table-column label="InfoId" width="100">
        <template #default="{ row }">
          <span class="mono">{{ row.infoId }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.name')" min-width="160">
        <template #default="{ row }">{{ row.infoName ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('monitor.info.value')" min-width="200">
        <template #default="{ row }">
          <span class="mono">{{ row.value ?? '—' }}</span>
          <span v-if="row.unit" class="muted">{{ row.unit }}</span>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('monitor.info.empty') }}</span>
      </template>
    </el-table>
    <TablePager :table="table" :sizes="[50, 100]" />
  </div>
</template>

<style scoped>
.sinfo__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 12px;
  align-items: center;
  margin-bottom: 10px;
}

.sinfo__hint {
  font-size: 12px;
}
</style>
