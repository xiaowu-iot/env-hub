<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { siteApi } from '@/api/ledger'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Factor, FactorVersion, Site, SiteFactor } from '@/types/ledger'
import FactorSelect from '@/components/ledger/FactorSelect.vue'

/** 站点因子配置：从因子字典选因子，设单位、小数位、限值、连续 N 次超限才报警、是否算排放量 */
const props = defineProps<{ site: Site | null }>()
const visible = defineModel<boolean>({ required: true })

const { t } = useI18n()
const { can } = usePermission()
const factors = useFactorStore()
const editable = computed(() => can('site:manage'))

const rows = ref<SiteFactor[]>([])
const loading = ref(false)
const saving = ref(false)
const version = ref<FactorVersion>('2025')
const picking = ref<string | null>(null)

watch(visible, async (v) => {
  if (!v || !props.site) return
  rows.value = []
  picking.value = null
  loading.value = true
  try {
    rows.value = await siteApi.factors(props.site.id)
  } catch {
    rows.value = []
  } finally {
    loading.value = false
  }
})

/** 缺省数据类型 N5.2 → 2 位小数 */
function decimalsOf(dataType: string | null): number | null {
  const m = /^N\d+\.(\d+)$/.exec(dataType ?? '')
  if (m?.[1]) return Number(m[1])
  return /^N\d+$/.test(dataType ?? '') ? 0 : null
}

function add(f: Factor) {
  if (rows.value.some((r) => r.factorCode === f.code)) return
  rows.value.push({
    factorCode: f.code,
    factorName: factors.displayName(f),
    unit: f.unit && f.unit !== '—' ? f.unit : '',
    decimals: decimalsOf(f.dataType),
    upperLimit: null,
    lowerLimit: null,
    limitType: 'RAW',
    consecutiveN: 1,
    emission: false,
    enabled: true,
  })
  picking.value = null
}

function remove(index: number) {
  rows.value.splice(index, 1)
}

const invalidRow = computed(() =>
  rows.value.find((r) => r.upperLimit != null && r.lowerLimit != null && r.lowerLimit > r.upperLimit),
)

async function save() {
  if (!props.site) return
  if (invalidRow.value) {
    ElMessage.warning(t('ledger.siteFactor.limitOrder', { code: invalidRow.value.factorCode }))
    return
  }
  saving.value = true
  try {
    await siteApi.saveFactors(props.site.id, rows.value)
    ElMessage.success(t('common.message.saved'))
    visible.value = false
  } catch {
    // 请求层已提示
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="t('ledger.siteFactor.title', { name: site?.name ?? '' })"
    width="1080px"
    top="6vh"
  >
    <div v-if="editable" class="pick-bar">
      <el-radio-group v-model="version" size="small">
        <el-radio-button value="2025">2025</el-radio-button>
        <el-radio-button value="2017">2017</el-radio-button>
      </el-radio-group>
      <FactorSelect
        v-model="picking"
        :version="version"
        :exclude="rows.map((r) => r.factorCode)"
        :placeholder="t('ledger.siteFactor.pick')"
        style="width: 360px"
        @pick="add"
      />
      <span class="muted">{{ t('ledger.siteFactor.hint') }}</span>
    </div>
    <el-table v-loading="loading" :data="rows" row-key="factorCode" max-height="58vh" size="small">
      <el-table-column :label="t('ledger.factor.code')" width="96">
        <template #default="{ row }">
          <span class="mono">{{ row.factorCode }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.factor.name')" min-width="130">
        <template #default="{ row }">{{ factors.nameOf(row.factorCode) || row.factorName }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.factor.unit')" width="100">
        <template #default="{ row }">
          <el-input v-model="row.unit" size="small" :disabled="!editable" maxlength="16" />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.decimals')" width="96">
        <template #default="{ row }">
          <el-input-number
            v-model="row.decimals"
            size="small"
            :min="0"
            :max="6"
            :value-on-clear="null"
            controls-position="right"
            :disabled="!editable"
            style="width: 80px"
          />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.lowerLimit')" width="120">
        <template #default="{ row }">
          <el-input-number
            v-model="row.lowerLimit"
            size="small"
            :controls="false"
            :value-on-clear="null"
            :disabled="!editable"
            style="width: 104px"
          />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.upperLimit')" width="120">
        <template #default="{ row }">
          <el-input-number
            v-model="row.upperLimit"
            size="small"
            :controls="false"
            :value-on-clear="null"
            :disabled="!editable"
            style="width: 104px"
          />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.limitType')" width="110">
        <template #default="{ row }">
          <el-select v-model="row.limitType" size="small" :disabled="!editable">
            <el-option value="RAW" :label="t('ledger.limitType.RAW')" />
            <el-option value="ZS" :label="t('ledger.limitType.ZS')" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column width="104">
        <template #header>
          <el-tooltip :content="t('ledger.siteFactor.consecutiveHint')" placement="top">
            <span>{{ t('ledger.siteFactor.consecutiveN') }}</span>
          </el-tooltip>
        </template>
        <template #default="{ row }">
          <el-input-number
            v-model="row.consecutiveN"
            size="small"
            :min="1"
            :max="99"
            :value-on-clear="null"
            controls-position="right"
            :disabled="!editable"
            style="width: 86px"
          />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.siteFactor.emission')" width="86" align="center">
        <template #default="{ row }">
          <el-switch v-model="row.emission" size="small" :disabled="!editable" />
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.enabled')" width="70" align="center">
        <template #default="{ row }">
          <el-switch v-model="row.enabled" size="small" :disabled="!editable" />
        </template>
      </el-table-column>
      <el-table-column v-if="editable" width="60" align="center">
        <template #default="{ $index }">
          <el-button link type="danger" @click="remove($index)">
            <el-icon><Delete /></el-icon>
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <span class="muted">{{ t('ledger.siteFactor.empty') }}</span>
      </template>
    </el-table>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.action.cancel') }}</el-button>
      <el-button v-if="editable" type="primary" :loading="saving" @click="save">
        {{ t('common.action.save') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pick-bar {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 10px;
  font-size: 12.5px;
}
</style>
