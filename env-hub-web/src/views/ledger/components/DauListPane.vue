<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dauApi } from '@/api/ledger'
import { useTable } from '@/composables/useTable'
import { confirmAction } from '@/composables/useConfirm'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { Dau, DauDrawerTab, DauQuery, DauStatus, ProtocolVersion } from '@/types/ledger'
import { formatRelative, formatTime } from '@/utils/format'
import TablePager from '@/components/common/TablePager.vue'
import SiteSelect from '@/components/ledger/SiteSelect.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import DauFormDialog from './DauFormDialog.vue'
import ChangePasswordDialog from './ChangePasswordDialog.vue'

/** 数采仪台账「全部」页签 */
const props = defineProps<{ selectedId?: Id | null }>()
const emit = defineEmits<{ open: [dau: Dau, tab: DauDrawerTab]; total: [n: number] }>()
const { t } = useI18n()
const { can } = usePermission()

const VERSIONS: ProtocolVersion[] = ['2025', '2017', '2005', 'AUTO']
const STATUSES: DauStatus[] = ['ACTIVE', 'PENDING_ACTIVATION', 'DISABLED']
/** 和密钥面板一致：提前 7 天算快到期 */
const REMIND_DAYS = 7

const table = useTable((q) => dauApi.page(q), {
  keyword: '',
  siteId: '',
  version: '',
  status: '',
  online: '',
} as DauQuery)
watch(
  () => table.total,
  (n) => emit('total', n),
)

const formRef = ref<InstanceType<typeof DauFormDialog>>()

const hasKey = (d: Dau) =>
  d.encryptMode !== 'NONE' || d.protocolVersion === '2025' || d.detectedVersion === '2025'

async function toggle(row: Dau) {
  const disabled = row.status === 'DISABLED'
  const message = disabled
    ? t('ledger.dau.confirmEnable', { mn: row.mn ?? '' })
    : t('ledger.dau.confirmDisable', { mn: row.mn ?? '' })
  if (
    await confirmAction(message, () => (disabled ? dauApi.enable(row.id) : dauApi.disable(row.id)), {
      danger: !disabled,
    })
  )
    void table.load()
}

async function remove(row: Dau) {
  if (
    await confirmAction(t('ledger.dau.confirmRemove', { mn: row.mn ?? '' }), () => dauApi.remove(row.id), {
      danger: true,
      success: t('common.message.deleted'),
    })
  )
    void table.load()
}

// 改访问密码（下发 1072）
const passwordVisible = ref(false)
const passwordDau = ref<Dau | null>(null)
function changePassword(row: Dau) {
  passwordDau.value = row
  passwordVisible.value = true
}

const rowClass = ({ row }: { row: Dau }) => (row.id === props.selectedId ? 'is-selected' : '')

defineExpose({ reload: () => table.load() })
</script>

<template>
  <div class="pane">
    <el-form class="eh-query" @submit.prevent="table.search()">
      <el-form-item>
        <el-input
          v-model="table.query.keyword"
          :placeholder="t('ledger.dau.keyword')"
          clearable
          style="width: 200px"
        >
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item><SiteSelect v-model="table.query.siteId" style="width: 180px" /></el-form-item>
      <el-form-item>
        <el-select
          v-model="table.query.version"
          :placeholder="t('ledger.dau.allVersions')"
          clearable
          style="width: 140px"
        >
          <el-option v-for="v in VERSIONS" :key="v" :label="t(`ledger.version.${v}`)" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-select
          v-model="table.query.status"
          :placeholder="t('common.label.status')"
          clearable
          style="width: 120px"
        >
          <el-option v-for="s in STATUSES" :key="s" :label="t(`ledger.dauStatus.${s}`)" :value="s" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-select
          v-model="table.query.online"
          :placeholder="t('ledger.dau.online')"
          clearable
          style="width: 110px"
        >
          <el-option :label="t('common.state.online')" :value="true" />
          <el-option :label="t('common.state.offline')" :value="false" />
        </el-select>
      </el-form-item>
      <el-button type="primary" native-type="submit">{{ t('common.action.search') }}</el-button>
      <el-button @click="table.reset()">{{ t('common.action.reset') }}</el-button>
      <div class="query-right">
        <el-button v-if="can('dau:manage')" type="primary" @click="formRef?.open()">
          <el-icon><Plus /></el-icon>
          {{ t('ledger.dau.add') }}
        </el-button>
      </div>
    </el-form>

    <el-table
      v-loading="table.loading"
      :data="table.rows"
      row-key="id"
      :row-class-name="rowClass"
      class="clickable"
      @row-click="(row: Dau) => emit('open', row, 'info')"
    >
      <el-table-column :label="t('ledger.dau.mn')" min-width="190">
        <template #default="{ row }">
          <span class="mono">{{ row.mn || t('ledger.dau.noMn') }}</span>
          <el-tag v-if="row.status === 'DISABLED'" size="small" type="info" class="ml-6">
            {{ t('ledger.dauStatus.DISABLED') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.site')" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ row.siteName ?? '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.versionShort')" width="72">
        <template #default="{ row }">
          <VersionTag :version="row.protocolVersion" :detected="row.detectedVersion" />
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.encrypt')" width="120">
        <template #default="{ row }">
          <span v-if="row.encryptMode === 'NONE'" class="muted">{{ t('ledger.encrypt.NONE') }}</span>
          <span v-else>
            <el-icon class="lock"><Lock /></el-icon>
            {{ row.encryptMode ? t(`ledger.encryptShort.${row.encryptMode}`) : '' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.online')" width="84">
        <template #default="{ row }">
          <el-tag size="small" :type="row.online ? 'success' : 'info'" effect="light">
            {{ row.online ? t('common.state.online') : t('common.state.offline') }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.keyExpiry')" width="160">
        <template #default="{ row }">
          <span v-if="row.keyDaysLeft == null" class="muted">—</span>
          <template v-else>
            <span
              :class="{
                'text-danger': row.keyDaysLeft < 0,
                'text-warning': row.keyDaysLeft >= 0 && (row.keyExpiring ?? row.keyDaysLeft <= REMIND_DAYS),
              }"
            >
              {{
                row.keyDaysLeft < 0
                  ? t('ledger.key.expiredDays', { n: -row.keyDaysLeft })
                  : t('ledger.key.daysLeft', { n: row.keyDaysLeft })
              }}
            </span>
            <span class="muted mono key-date">{{ formatTime(row.keyExpiresAt, 'YYYY-MM-DD') }}</span>
          </template>
        </template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.commType')" width="90">
        <template #default="{ row }">{{ row.commType || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('ledger.dau.lastSeen')" width="100">
        <template #default="{ row }">
          <span :title="formatTime(row.lastSeen)">{{ formatRelative(row.lastSeen) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.label.actions')" width="236" fixed="right">
        <template #default="{ row }">
          <div @click.stop>
            <el-button v-if="can('dau:manage')" link type="primary" @click="formRef?.open(row as Dau)">
              {{ t('common.action.edit') }}
            </el-button>
            <el-button v-if="hasKey(row as Dau)" link type="primary" @click="emit('open', row as Dau, 'key')">
              {{ t('ledger.dau.key') }}
            </el-button>
            <el-button v-if="can('raw:view')" link type="primary" @click="emit('open', row as Dau, 'frames')">
              {{ t('ledger.dau.frames') }}
            </el-button>
            <el-dropdown v-if="can('dau:manage')" trigger="click" class="more">
              <el-button link type="primary">
                {{ t('common.action.more') }}
                <el-icon class="el-icon--right"><ArrowDown /></el-icon>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item :disabled="!row.online" @click="changePassword(row as Dau)">
                    {{ t('ledger.password.action') }}
                  </el-dropdown-item>
                  <el-dropdown-item @click="toggle(row as Dau)">
                    {{ row.status === 'DISABLED' ? t('common.action.enable') : t('common.action.disable') }}
                  </el-dropdown-item>
                  <el-dropdown-item class="danger-item" @click="remove(row as Dau)">
                    {{ t('common.action.delete') }}
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </template>
      </el-table-column>
    </el-table>
    <TablePager :table="table" />

    <DauFormDialog ref="formRef" @saved="table.load()" />
    <ChangePasswordDialog v-model="passwordVisible" :dau="passwordDau" />
  </div>
</template>

<style scoped lang="scss">
.pane {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.eh-query {
  margin-bottom: 12px;
}

.query-right {
  margin-left: auto;
}

.lock {
  vertical-align: -2px;
  color: var(--el-color-success);
}

.key-date {
  margin-left: 6px;
  font-size: 11.5px;
}

.text-warning {
  font-weight: 600;
  color: var(--el-color-warning);
}

.more {
  margin-left: 12px;
  vertical-align: middle;
}

:global(.danger-item) {
  color: var(--el-color-danger) !important;
}

.clickable :deep(.el-table__row) {
  cursor: pointer;
}

.clickable :deep(.el-table__row.is-selected > td.el-table__cell) {
  background: var(--el-color-primary-light-9);
}
</style>
