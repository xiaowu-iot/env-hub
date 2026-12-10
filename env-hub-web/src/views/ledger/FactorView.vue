<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { factorApi } from '@/api/ledger'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { useFactorStore } from '@/stores/factor'
import type { Factor, FactorForm, FactorQuery, FactorVersion } from '@/types/ledger'
import TablePager from '@/components/common/TablePager.vue'

/** 因子字典：附录 B 全表（内置只读，2025 / 2017 两版），可加自定义因子 */
const { t, te } = useI18n()
const store = useFactorStore()

/** 协议库的分类；详细设计里的 PROCESS_E / PROCESS_G / POWER 是同一类的别名，显示时一并认 */
const CATEGORIES = [
  'WATER',
  'GAS',
  'NOISE',
  'WASTEWATER_PROCESS',
  'WASTE_GAS_PROCESS',
  'SITE_INFO',
  'ELECTRICITY',
  'PRODUCTION',
  'OTHER',
]

const table = useTable(
  (q) => factorApi.page(q),
  { keyword: '', category: '', version: '2025' } as FactorQuery,
  {
    pageSize: 50,
  },
)

const dialog = useFormDialog<FactorForm>({
  code: '',
  category: 'OTHER',
  nameZh: '',
  nameEn: '',
  unit: '',
  couUnit: '',
  dataType: '',
  enabled: true,
  version: '2025',
})

const rules = computed<FormRules>(() => ({
  code: [
    { required: true, message: t('ledger.factor.codeRequired') },
    { pattern: /^[0-9A-Za-z]{1,16}$/, message: t('ledger.factor.codePattern') },
  ],
  nameZh: [{ required: true, message: t('ledger.factor.nameRequired') }],
  dataType: [{ pattern: /^(N\d+(\.\d+)?|C\d+)?$/, message: t('ledger.factor.dataTypePattern') }],
}))

const categoryLabel = (c: string) => (te(`ledger.factorCategory.${c}`) ? t(`ledger.factorCategory.${c}`) : c)

function switchVersion(v: FactorVersion) {
  table.query.version = v
  void table.search()
}

function create() {
  dialog.open(null, { version: table.query.version ?? '2025' })
}

function edit(row: Factor) {
  dialog.open(row.code, {
    code: row.code,
    category: row.category,
    nameZh: row.nameZh,
    nameEn: row.nameEn ?? '',
    unit: row.unit ?? '',
    couUnit: row.couUnit ?? '',
    dataType: row.dataType ?? '',
    enabled: row.enabled,
    version: row.version,
  })
}

async function save() {
  const ok = await dialog.submit((f, code) => (code ? factorApi.update(code, f) : factorApi.create(f)))
  if (ok) {
    void table.load()
    store.reload()
  }
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="table.search()">
        <el-form-item>
          <el-radio-group
            :model-value="table.query.version"
            @change="(v) => switchVersion(v as FactorVersion)"
          >
            <el-radio-button value="2025">HJ 212—2025</el-radio-button>
            <el-radio-button value="2017">HJ 212—2017</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item>
          <el-select v-model="table.query.category" :placeholder="t('ledger.factor.category')" clearable>
            <el-option v-for="c in CATEGORIES" :key="c" :label="categoryLabel(c)" :value="c" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-input v-model="table.query.keyword" :placeholder="t('ledger.factor.keyword')" clearable />
        </el-form-item>
        <el-button type="primary" native-type="submit">
          <el-icon><Search /></el-icon>
          {{ t('common.action.search') }}
        </el-button>
        <el-button @click="table.reset()">{{ t('common.action.reset') }}</el-button>
      </el-form>
    </div>
    <div class="eh-card eh-table-card">
      <div class="eh-toolbar">
        <div class="eh-toolbar__left">
          <el-button v-permission="'factor:manage'" type="primary" @click="create">
            <el-icon><Plus /></el-icon>
            {{ t('ledger.factor.add') }}
          </el-button>
          <span class="muted toolbar-note">{{ t('ledger.factor.builtinNote') }}</span>
        </div>
      </div>
      <el-table v-loading="table.loading" :data="table.rows" row-key="code">
        <el-table-column :label="t('ledger.factor.code')" width="110">
          <template #default="{ row }">
            <span class="mono">{{ row.code }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.name')" min-width="180">
          <template #default="{ row }">
            <div>{{ store.displayName(row as Factor) }}</div>
            <div v-if="row.nameEn && store.displayName(row as Factor) !== row.nameEn" class="muted">
              {{ row.nameEn }}
            </div>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.category')" width="140">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.unit')" width="100">
          <template #default="{ row }">{{ row.unit || '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.couUnit')" width="100">
          <template #default="{ row }">{{ row.couUnit || '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.dataType')" width="110">
          <template #default="{ row }">
            <span class="mono">{{ row.dataType || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.code2005')" width="100">
          <template #default="{ row }">
            <span class="mono">{{ row.code2005 || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.factor.source')" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.builtin ? 'info' : 'primary'">
              {{ row.builtin ? t('ledger.factor.builtin') : t('ledger.factor.custom') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.status')" width="80">
          <template #default="{ row }">
            <span :class="row.enabled ? '' : 'muted'">
              {{ row.enabled ? t('common.state.enabled') : t('common.state.disabled') }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="90" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="!row.builtin"
              v-permission="'factor:manage'"
              link
              type="primary"
              @click="edit(row as Factor)"
            >
              {{ t('common.action.edit') }}
            </el-button>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" :sizes="[50, 100, 200]" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('ledger.factor.edit') : t('ledger.factor.add')"
      width="640px"
    >
      <el-form
        :ref="dialog.bindForm"
        :model="dialog.form"
        :rules="rules"
        label-width="130px"
        class="eh-grid-form"
      >
        <el-form-item :label="t('ledger.factor.code')" prop="code">
          <el-input v-model="dialog.form.code" maxlength="16" class="mono" :disabled="dialog.editing" />
        </el-form-item>
        <el-form-item :label="t('ledger.factor.version')">
          <el-select v-model="dialog.form.version" :disabled="dialog.editing">
            <el-option value="2025" label="HJ 212—2025" />
            <el-option value="2017" label="HJ 212—2017" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('ledger.factor.nameZh')" prop="nameZh">
          <el-input v-model="dialog.form.nameZh" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('ledger.factor.nameEn')">
          <el-input v-model="dialog.form.nameEn" maxlength="128" />
        </el-form-item>
        <el-form-item :label="t('ledger.factor.category')">
          <el-select v-model="dialog.form.category">
            <el-option v-for="c in CATEGORIES" :key="c" :label="categoryLabel(c)" :value="c" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('ledger.factor.dataType')" prop="dataType">
          <el-input v-model="dialog.form.dataType" maxlength="16" class="mono" placeholder="N5.2" />
        </el-form-item>
        <el-form-item :label="t('ledger.factor.unit')">
          <el-input v-model="dialog.form.unit" maxlength="16" />
        </el-form-item>
        <el-form-item :label="t('ledger.factor.couUnit')">
          <el-input v-model="dialog.form.couUnit" maxlength="16" />
        </el-form-item>
        <el-form-item :label="t('common.state.enabled')">
          <el-switch v-model="dialog.form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" @click="save">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.toolbar-note {
  font-size: 12.5px;
}
</style>
