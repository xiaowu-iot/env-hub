<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FormRules } from 'element-plus'
import { siteApi } from '@/api/ledger'
import { useTable } from '@/composables/useTable'
import { useFormDialog } from '@/composables/useFormDialog'
import { confirmAction } from '@/composables/useConfirm'
import type { Site, SiteForm, SiteQuery, SiteType } from '@/types/ledger'
import { SITE_TYPE_ST, SITE_TYPES } from '@/utils/hj212'
import OrgTreeSelect from '@/components/common/OrgTreeSelect.vue'
import TablePager from '@/components/common/TablePager.vue'
import StSelect from '@/components/ledger/StSelect.vue'
import SiteFactorDialog from './components/SiteFactorDialog.vue'

/** 站点台账：排口 / 监测点，类型和系统编码联动，因子和限值单独配置 */
const { t, te } = useI18n()

const table = useTable((q) => siteApi.page(q), { keyword: '', siteType: '', orgId: '' } as SiteQuery)
const dialog = useFormDialog<SiteForm>({
  orgId: '',
  name: '',
  code: '',
  siteType: 'WASTEWATER',
  st: '32',
  lng: null,
  lat: null,
  address: '',
  contact: '',
  phone: '',
  permitNo: '',
  outletQr: '',
  remark: '',
})
/** 编辑时显示的脱敏电话 */
const maskedPhone = ref('')

const rules = computed<FormRules>(() => ({
  orgId: [{ required: true, message: t('ledger.rule.orgRequired') }],
  name: [{ required: true, message: t('ledger.site.nameRequired') }],
  siteType: [{ required: true, message: t('ledger.site.typeRequired') }],
  st: [{ required: true, message: t('ledger.site.stRequired') }],
}))

const stLabel = (st: string | null) => (st ? `${st} ${te(`hj212.st.${st}`) ? t(`hj212.st.${st}`) : ''}` : '—')

/** 类型变了，系统编码不在推荐里时换成该类型的缺省值 */
function onTypeChange(type: SiteType) {
  const recommended = SITE_TYPE_ST[type]
  if (recommended.length && !recommended.includes(dialog.form.st)) dialog.form.st = recommended[0] ?? ''
}

async function edit(row: Site) {
  maskedPhone.value = row.phoneMasked ?? ''
  const detail = await siteApi.get(row.id).catch(() => row)
  dialog.open(row.id, {
    orgId: detail.orgId,
    name: detail.name,
    code: detail.code ?? '',
    siteType: detail.siteType,
    st: detail.st ?? '',
    lng: detail.lng,
    lat: detail.lat,
    address: detail.address ?? '',
    contact: detail.contact ?? '',
    phone: '',
    permitNo: detail.permitNo ?? '',
    outletQr: detail.outletQr ?? '',
    remark: detail.remark ?? '',
  })
}

function create() {
  maskedPhone.value = ''
  dialog.open()
}

async function save() {
  const ok = await dialog.submit((f, id) =>
    id ? siteApi.update(id, { ...f, phone: f.phone?.trim() || null }) : siteApi.create(f),
  )
  if (ok) void table.load()
}

async function remove(row: Site) {
  if (
    await confirmAction(t('common.message.confirmDelete', { name: row.name }), () => siteApi.remove(row.id), {
      danger: true,
      success: t('common.message.deleted'),
    })
  )
    void table.load()
}

const factorSite = shallowRef<Site | null>(null)
const factorVisible = ref(false)
function openFactors(row: Site) {
  factorSite.value = row
  factorVisible.value = true
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <el-form class="eh-query" @submit.prevent="table.search()">
        <el-form-item>
          <el-input v-model="table.query.keyword" :placeholder="t('ledger.site.keyword')" clearable />
        </el-form-item>
        <el-form-item>
          <el-select v-model="table.query.siteType" :placeholder="t('ledger.site.type')" clearable>
            <el-option v-for="s in SITE_TYPES" :key="s" :label="t(`ledger.siteType.${s}`)" :value="s" />
          </el-select>
        </el-form-item>
        <el-form-item><OrgTreeSelect v-model="table.query.orgId" /></el-form-item>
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
          <el-button v-permission="'site:manage'" type="primary" @click="create">
            <el-icon><Plus /></el-icon>
            {{ t('ledger.site.add') }}
          </el-button>
        </div>
      </div>
      <el-table v-loading="table.loading" :data="table.rows" row-key="id">
        <el-table-column :label="t('ledger.site.name')" min-width="180">
          <template #default="{ row }">
            <div>{{ row.name }}</div>
            <div v-if="row.code" class="muted mono">{{ row.code }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.type')" width="110">
          <template #default="{ row }">
            {{ row.siteType ? t(`ledger.siteType.${row.siteType}`) : '' }}
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.st')" min-width="150">
          <template #default="{ row }">{{ stLabel(row.st) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.label.org')" min-width="120">
          <template #default="{ row }">{{ row.orgName ?? '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.address')" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.address || '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.contact')" width="140">
          <template #default="{ row }">
            <div>{{ row.contact || '—' }}</div>
            <div v-if="row.phoneMasked" class="muted mono">{{ row.phoneMasked }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.dauCount')" width="90" align="right">
          <template #default="{ row }">{{ row.dauCount }}</template>
        </el-table-column>
        <el-table-column :label="t('ledger.site.online')" width="90">
          <template #default="{ row }">
            <span :class="['status-dot', row.online ? 'online' : row.dauCount ? 'offline' : 'never']" />
            {{ row.online ? t('common.state.online') : t('common.state.offline') }}
          </template>
        </el-table-column>
        <el-table-column :label="t('common.label.actions')" width="230" fixed="right">
          <template #default="{ row }">
            <el-button v-permission="'site:manage'" link type="primary" @click="edit(row as Site)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button link type="primary" @click="openFactors(row as Site)">
              {{ t('ledger.site.factors') }}
            </el-button>
            <el-tooltip :disabled="!row.dauCount" :content="t('ledger.site.hasDau')" placement="top">
              <span class="ml-6">
                <el-button
                  v-permission="'site:manage'"
                  link
                  type="danger"
                  :disabled="row.dauCount > 0"
                  @click="remove(row as Site)"
                >
                  {{ t('common.action.delete') }}
                </el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
      </el-table>
      <TablePager :table="table" />
    </div>

    <el-dialog
      v-model="dialog.visible"
      :title="dialog.editing ? t('ledger.site.edit') : t('ledger.site.add')"
      width="720px"
    >
      <el-form
        :ref="dialog.bindForm"
        :model="dialog.form"
        :rules="rules"
        label-width="120px"
        class="eh-grid-form"
      >
        <el-form-item :label="t('ledger.site.name')" prop="name">
          <el-input v-model="dialog.form.name" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.code')">
          <el-input v-model="dialog.form.code" maxlength="32" />
        </el-form-item>
        <el-form-item :label="t('ledger.field.ownerOrg')" prop="orgId" class="full">
          <OrgTreeSelect v-model="dialog.form.orgId" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.type')" prop="siteType">
          <el-select v-model="dialog.form.siteType" @change="onTypeChange">
            <el-option v-for="s in SITE_TYPES" :key="s" :label="t(`ledger.siteType.${s}`)" :value="s" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('ledger.site.st')" prop="st">
          <StSelect v-model="dialog.form.st" :site-type="dialog.form.siteType" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.lng')">
          <el-input-number
            v-model="dialog.form.lng"
            :min="-180"
            :max="180"
            :precision="6"
            :step="0.0001"
            :value-on-clear="null"
            :controls="false"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('ledger.site.lat')">
          <el-input-number
            v-model="dialog.form.lat"
            :min="-90"
            :max="90"
            :precision="6"
            :step="0.0001"
            :value-on-clear="null"
            :controls="false"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="t('ledger.site.address')" class="full">
          <el-input v-model="dialog.form.address" maxlength="255" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.contact')">
          <el-input v-model="dialog.form.contact" maxlength="32" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.phone')">
          <el-input
            v-model="dialog.form.phone"
            maxlength="32"
            :placeholder="
              dialog.editing && maskedPhone ? t('ledger.site.phoneKeep', { phone: maskedPhone }) : ''
            "
          />
        </el-form-item>
        <el-form-item :label="t('ledger.site.permitNo')" class="full">
          <el-input v-model="dialog.form.permitNo" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('ledger.site.outletQr')" class="full">
          <el-input
            v-model="dialog.form.outletQr"
            maxlength="255"
            :placeholder="t('ledger.site.outletQrHint')"
          />
        </el-form-item>
        <el-form-item :label="t('common.label.remark')" class="full">
          <el-input v-model="dialog.form.remark" type="textarea" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('common.action.cancel') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" @click="save">
          {{ t('common.action.save') }}
        </el-button>
      </template>
    </el-dialog>

    <SiteFactorDialog v-model="factorVisible" :site="factorSite" />
  </div>
</template>
