<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { aiApi } from '@/api/ai'
import type { Id } from '@/types/common'
import type { AnomalyResult } from '@/types/ai'
import { rangeShortcuts } from '@/utils/dates'
import EvidenceList from './EvidenceList.vue'
import NarrativeBlock from './NarrativeBlock.vue'
import { formatTime } from '@/utils/format'

/**
 * 数据异常研判：选一个因子和时间段，后端看恒值、突变、标记、和同站其他因子的相关性、校准 / 维护记录，
 * 判断更像仪器问题还是真实排放（工况）变化，列出理由、依据和异常段，最后是讲解（模型讲的或规则小结）。
 */
const props = defineProps<{
  siteId: Id
  factors: { code: string; name: string }[]
  /** 打开时默认选中的因子和时间段 */
  factorCode?: string | null
  range?: [Date, Date] | null
}>()
const visible = defineModel<boolean>({ required: true })
const { t, te } = useI18n()

const code = ref('')
const span = ref<[Date, Date] | null>(null)
const loading = ref(false)
const result = shallowRef<AnomalyResult | null>(null)

watch(visible, (v) => {
  if (!v) return
  code.value = props.factorCode || props.factors[0]?.code || ''
  span.value = props.range ? [props.range[0], props.range[1]] : null
  result.value = null
})

async function run() {
  if (!code.value || !span.value) {
    ElMessage.warning(t('ai.assist.anomalyPick'))
    return
  }
  loading.value = true
  result.value = null
  try {
    result.value = await aiApi.anomaly({
      siteId: props.siteId,
      factorCode: code.value,
      begin: span.value[0].toISOString(),
      end: span.value[1].toISOString(),
    })
  } catch {
    // 已提示
  } finally {
    loading.value = false
  }
}

const TENDENCY_TYPE: Record<string, 'danger' | 'warning' | 'info'> = {
  INSTRUMENT: 'danger',
  PROCESS: 'warning',
  UNCERTAIN: 'info',
}
const tendencyText = (v: string) => (te(`ai.tendency.${v}`) ? t(`ai.tendency.${v}`) : v)
const SIDE_TYPE: Record<string, 'danger' | 'warning' | 'info'> = {
  INSTRUMENT: 'danger',
  PROCESS: 'warning',
  NEUTRAL: 'info',
}
const sideText = (v: string) => (te(`ai.side.${v}`) ? t(`ai.side.${v}`) : v)
const episodeText = (v: string) => (te(`ai.episode.${v}`) ? t(`ai.episode.${v}`) : v)
</script>

<template>
  <el-dialog v-model="visible" :title="t('ai.assist.anomalyTitle')" width="720px" append-to-body>
    <div class="bar">
      <el-select v-model="code" filterable :placeholder="t('ai.assist.factor')" style="width: 220px">
        <el-option v-for="f in factors" :key="f.code" :value="f.code" :label="f.name">
          <span>{{ f.name }}</span>
          <span class="muted mono bar__code">{{ f.code }}</span>
        </el-option>
      </el-select>
      <el-date-picker
        v-model="span"
        type="datetimerange"
        :shortcuts="rangeShortcuts"
        :clearable="false"
        format="YYYY-MM-DD HH:mm"
        style="width: 340px"
      />
      <el-button type="primary" :loading="loading" @click="run">{{ t('ai.assist.anomalyRun') }}</el-button>
    </div>
    <div v-loading="loading" class="assist">
      <template v-if="result">
        <div class="tendency">
          <span class="muted">{{ t('ai.assist.tendency') }}</span>
          <el-tag :type="TENDENCY_TYPE[result.tendency] ?? 'info'" effect="dark">
            {{ tendencyText(result.tendency) }}
          </el-tag>
          <span class="tendency__verdict">{{ result.verdict }}</span>
        </div>
        <div class="assist__t">{{ t('ai.assist.reasons') }}</div>
        <div v-for="(r, i) in result.reasons" :key="i" class="reason">
          <el-tag size="small" :type="SIDE_TYPE[r.side] ?? 'info'">{{ sideText(r.side) }}</el-tag>
          <span>{{ r.message }}</span>
        </div>
        <div v-if="!result.reasons?.length" class="muted">—</div>
        <div class="assist__t">{{ t('ai.assist.evidence') }}</div>
        <EvidenceList :items="result.evidence" />
        <div v-if="!result.evidence?.length" class="muted">—</div>
        <template v-if="result.episodes?.length">
          <div class="assist__t">{{ t('ai.assist.episodes') }}</div>
          <el-table :data="result.episodes" size="small">
            <el-table-column :label="t('common.label.type')" width="110">
              <template #default="{ row }">{{ episodeText(row.kind) }}</template>
            </el-table-column>
            <el-table-column :label="t('common.label.time')" min-width="240">
              <template #default="{ row }">
                {{ formatTime(row.from, 'MM-DD HH:mm') }} ~ {{ formatTime(row.to, 'MM-DD HH:mm') }}
              </template>
            </el-table-column>
            <el-table-column :label="t('ai.assist.points')" width="80" align="right" prop="points" />
            <el-table-column :label="t('ai.assist.value')" width="120" align="right">
              <template #default="{ row }">
                {{ row.value ?? '—' }}
                <span v-if="result.unit" class="muted">{{ result.unit }}</span>
              </template>
            </el-table-column>
          </el-table>
        </template>
        <NarrativeBlock :text="result.narrative" :by-model="result.narrativeByModel" />
      </template>
      <div v-else-if="!loading" class="muted assist__hint">{{ t('ai.assist.anomalyHint') }}</div>
    </div>
  </el-dialog>
</template>

<style scoped>
.bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.bar__code {
  float: right;
  margin-left: 12px;
  font-size: 12px;
}

.assist {
  min-height: 100px;
  margin-top: 12px;
}

.assist__t {
  margin: 14px 0 6px;
  font-weight: 600;
}

.assist__hint {
  padding: 24px 0;
  font-size: 13px;
  text-align: center;
}

.tendency__verdict {
  font-weight: 600;
}

.reason {
  display: flex;
  gap: 8px;
  align-items: flex-start;
  padding: 3px 0;
  font-size: 13px;
  line-height: 1.6;
}

.tendency {
  display: flex;
  gap: 10px;
  align-items: center;
}
</style>
