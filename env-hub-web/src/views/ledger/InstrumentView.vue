<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormItemRule, FormRules } from 'element-plus'
import { instrumentApi } from '@/api/ledger'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import { useFactorStore } from '@/stores/factor'
import type { Instrument, InstrumentForm, InstrumentQuery } from '@/types/ledger'
import { formatNumber, formatTime, toIso } from '@/utils/format'
import { checkInstrumentSn } from '@/utils/hj212'
import TablePager from '@/components/common/TablePager.vue'
import DauSelect from '@/components/ledger/DauSelect.vue'
import FactorSelect from '@/components/ledger/FactorSelect.vue'

/** 自动监测设备：3019 上传的设备唯一标识（表 6）、对应因子、量程（i13001 / i13002） */
const { t } = useI18n()
const factors = useFactorStore()
void factors.load('2025')

const table = useTable((q) => instrumentApi.page(q), { keyword: '', dauId: '' } as InstrumentQuery)
const dialog = useFormDialog<InstrumentForm>({
  dauId: '',
  sn: '',
  factorCode: '',
  vendor: '',
  model: '',
  rangeUpper: null,
  rangeLower: null,
  installedAt: null,
})

const snCheck = computed(() => checkInstrumentSn(dialog.form.sn))

const snRule: FormItemRule = {
  validator: (_rule, value: string, callback) => {
    if (!value) callback(new Error(t('ledger.instrument.snRequired')))
    else if (!checkInstrumentSn(value).valid) callback(new Error(t('ledger.instrument.snPattern')))
    else callback()
  },
  trigger: 'blur',
}

const rules = computed<FormRules>(() => ({
  dauId: [{ required: true, message: t('ledger.instrument.dauRequired') }],
  sn: [snRule],
  factorCode: [{ required: true, message: t('ledger.instrument.factorRequired') }],
  rangeLower: [
    {
      validator: (_r, value: number | null, cb) =>
        value != null && dialog.form.rangeUpper != null && value > dialog.form.rangeUpper
          ? cb(new Error(t('ledger.instrument.rangeOrder')))
          : cb(),
    },
  ],
}))

function edit(row: Instrument) {
  dialog.open(row.id, {
    dauId: row.dauId,
    sn: row.sn,
    factorCode: row.factorCode ?? '',
    vendor: row.vendor ?? '',
    model: row.model ?? '',
    rangeUpper: row.rangeUpper,
    rangeLower: row.rangeLower,
    installedAt: row.installedAt,
  })
}

async function save() {
  const ok = await dialog.submit((f, id) => {
    // 日期选择给的是本地零点，转成 UTC 的 ISO 时间给后端 Instant
    const body = { ...f, sn: f.sn.trim().toUpperCase(), installedAt: toIso(f.installedAt) ?? null }
    return id ? instrumentApi.update(id, body) : instrumentApi.create(body)
  })
  if (ok) void table.load()
}

async function remove(row: Instrument) {
  if (
    await confirmAction(
      t('common.message.confirmDelete', { name: row.sn }),
      () => instrumentApi.remove(row.id),
      {
        danger: true,
        success: t('common.message.deleted'),
      },
    )
  )
    void table.load()
}

const range = (row: Instrument) =>
  row.rangeLower == null && row.rangeUpper == null
    ? '—'
    : `${formatNumber(row.rangeLower, 4)} ~ ${formatNumber(row.rangeUpper, 4)}`
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="table.search()">
        <el-form-item>
          <el-input v-model="table.query.keyword" :placeholder="t('ledger.instrument.keyword')" clearable />
        </el-form-item>
        <el-form-item><DauSelect v-model="table.query.dauId" /></el-form-item>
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
          <el-button v-permission="'instrument:manage'" type="primary" @click="dialog.open()">
            <el-icon><Plus /></el-icon>
            {{ t('ledger.instrument.add') }}
          </el-button>
        </div>
      </div>
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column :label="t('ledger.instrument.sn')" min-width="220">
          <template #default="{ row }">
            <span class="mono">{{ row.sn }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.factor')" min-width="150">
          <template #default="{ row }">
            <span class="mono">{{ row.factorCode ?? '—' }}</span>
            <span class="ml-6">
              {{ (row.factorCode && factors.nameOf(row.factorCode)) || row.factorName || '' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.dau')" min-width="200">
          <template #default="{ row }">
            <div class="mono">{{ row.mn ?? row.dauId }}</div>
            <div v-if="row.siteName" class="muted">{{ row.siteName }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.vendor')" min-width="120">
          <template #default="{ row }">{{ row.vendor || '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.model')" min-width="110">
          <template #default="{ row }">{{ row.model || '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.range')" width="150">
          <template #default="{ row }">{{ range(row as Instrument) }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.instrument.installedAt')" width="120">
          <template #default="{ row }">{{ formatTime(row.installedAt, 'YYYY-MM-DD') }}</template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="130" fixed="right">
          <template #default="{ row }">
            <el-button
              v-permission="'instrument:manage'"
              link
              type="primary"
              @click="edit(row as Instrument)"
            >
              {{ t('common.action.edit') }}
            </el-button>
            <el-button
              v-permission="'instrument:manage'"
              link
              type="danger"
              @click="remove(row as Instrument)"
            >
              {{ t('common.action.delete') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('ledger.instrument.edit') : t('ledger.instrument.add')"
      width="680px"
    >
      <el-form
        :ref="dialog.bindForm"
        :model="dialog.form"
        :rules="rules"
        label-width="120px"
        class="eh-grid-form"
      >
        <el-form-item :label="t('ledger.instrument.dau')" prop="dauId" class="full">
          <DauSelect v-model="dialog.form.dauId" :clearable="false" style="width: 100%" />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.sn')" prop="sn" class="full">
          <el-input
            v-model="dialog.form.sn"
            maxlength="24"
            show-word-limit
            class="mono"
            @input="(v: string) => (dialog.form.sn = v.toUpperCase())"
          />
          <div v-if="dialog.form.sn" class="sn-parts">
            <span class="sn-seg sn-prefix" :title="t('ledger.instrument.snPrefix')">
              {{ snCheck.prefix.slice(0, 12) }}
            </span>
            <span class="sn-seg sn-check" :title="t('ledger.instrument.snCheckDigit')">
              {{ snCheck.prefix.slice(12, 13) }}
            </span>
            <span class="sn-seg sn-serial" :title="t('ledger.instrument.snSerial')">
              {{ snCheck.serial }}
            </span>
          </div>
          <div class="muted sn-hint">
            <template v-if="snCheck.valid && !snCheck.checkOk">
              <el-icon color="var(--el-color-warning)"><Warning /></el-icon>
              {{
                snCheck.expectedCheck == null
                  ? t('ledger.instrument.snNotEan')
                  : t('ledger.instrument.snCheckMismatch', { expected: snCheck.expectedCheck })
              }}
            </template>
            <template v-else>{{ t('ledger.instrument.snHint') }}</template>
          </div>
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.factor')" prop="factorCode" class="full">
          <FactorSelect v-model="dialog.form.factorCode" style="width: 100%" />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.vendor')">
          <el-input v-model="dialog.form.vendor" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.model')">
          <el-input v-model="dialog.form.model" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.rangeLower')" prop="rangeLower">
          <el-input-number
            v-model="dialog.form.rangeLower"
            :controls="false"
            :value-on-clear="null"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.rangeUpper')">
          <el-input-number
            v-model="dialog.form.rangeUpper"
            :controls="false"
            :value-on-clear="null"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('ledger.instrument.installedAt')">
          <el-date-picker
            v-model="dialog.form.installedAt"
            type="date"
            value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
            style="width: 100%"
          />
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

<style scoped lang="scss">
.sn-parts {
  display: flex;
  gap: 2px;
  margin-top: 6px;
  font-family: var(--eh-mono);
  font-size: 12.5px;
  line-height: 20px;
}

.sn-seg {
  padding: 0 4px;
  border-radius: 2px;
}

.sn-prefix {
  color: #1e40af;
  background: #dbeafe;
}

.sn-check {
  color: #9d174d;
  background: #fce7f3;
}

.sn-serial {
  color: #166534;
  background: #dcfce7;
}

.sn-hint {
  display: flex;
  gap: 4px;
  align-items: center;
  width: 100%;
  font-size: 12px;
  line-height: 1.6;
}
</style>
