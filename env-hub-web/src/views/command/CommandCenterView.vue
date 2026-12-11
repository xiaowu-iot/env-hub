<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { commandCenterApi } from '@/api/command'
import { dauApi } from '@/api/ledger'
import { useCommandTrack } from '@/composables/useCommandTrack'
import { useTable } from '@/composables/useTable'
import { usePermission } from '@/composables/usePermission'
import type { Id } from '@/types/common'
import type { CommandCatalog, CommandDef, CommandDetail, CommandGroup, CommandQuery } from '@/types/command'
import type { CommandSource, CommandStatus, Dau } from '@/types/ledger'
import TablePager from '@/components/common/TablePager.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import CommandForm from '@/components/command/CommandForm.vue'
import CommandTimeline from '@/components/command/CommandTimeline.vue'
import CommandRecordTable from '@/components/command/CommandRecordTable.vue'
import CommandDetailDialog from '@/components/command/CommandDetailDialog.vue'
import DauDrawer from '@/views/ledger/components/DauDrawer.vue'
import ChangePasswordDialog from '@/views/ledger/components/ChangePasswordDialog.vue'

/**
 * 命令中心：选数采仪 → 按它的协议版本列出命令（不可用的灰显并说明原因）→ 按目录渲染表单 → 发送；
 * 右边时间线每 2 秒查一次命令详情，结束后停；下面是命令记录。
 * 激活（1002）、换钥（1014）、改密码（1072）走专用流程，这里只给说明和入口。数采仪可以从地址栏 `?dauId=` 带过来。
 */
const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { can } = usePermission()
const track = useCommandTrack()

// ---------------- 数采仪列表 ----------------
const keyword = ref('')
const daus = shallowRef<Dau[]>([])
const dauLoading = ref(false)
const dauId = ref<Id | null>(null)

async function loadDaus() {
  dauLoading.value = true
  try {
    const page = await dauApi.page({ keyword: keyword.value, status: 'ACTIVE', page: 1, size: 200 })
    daus.value = page.items
    if (!dauId.value && page.items[0]) dauId.value = page.items[0].id
  } catch {
    daus.value = []
  } finally {
    dauLoading.value = false
  }
}

const dau = shallowRef<Dau | null>(null)
watch(
  () => route.query.dauId,
  (q) => {
    if (route.name !== 'commands') return
    if (q) dauId.value = String(q)
  },
  { immediate: true },
)
void loadDaus()

// ---------------- 命令目录 ----------------
const catalog = shallowRef<CommandCatalog | null>(null)
const catalogLoading = ref(false)
const cn = ref<string | null>(null)

async function loadCatalog(id: Id) {
  catalogLoading.value = true
  try {
    const [c, d] = await Promise.all([commandCenterApi.catalog(id), dauApi.get(id).catch(() => null)])
    if (id !== dauId.value) return
    catalog.value = c
    dau.value = d ?? daus.value.find((x) => x.id === id) ?? null
    const keep = c.commands.find((x) => x.cn === cn.value && x.available)
    cn.value = keep?.cn ?? c.commands.find((x) => x.available && !x.dedicated)?.cn ?? null
  } catch {
    catalog.value = null
  } finally {
    catalogLoading.value = false
  }
}

watch(
  dauId,
  (id) => {
    catalog.value = null
    track.clear()
    if (id) {
      void loadCatalog(id)
      if (route.name === 'commands' && route.query.dauId !== id)
        void router.replace({ query: { ...route.query, dauId: id } })
    }
  },
  { immediate: true },
)

const GROUPS: CommandGroup[] = ['INIT', 'PARAM', 'DATA', 'CONTROL']
const grouped = computed(() =>
  GROUPS.map((g) => ({
    group: g,
    list: (catalog.value?.commands ?? []).filter((c) => c.group === g),
  })).filter((x) => x.list.length),
)
const availableCount = computed(() => catalog.value?.commands.filter((c) => c.available).length ?? 0)
const command = computed<CommandDef | null>(
  () => catalog.value?.commands.find((c) => c.cn === cn.value) ?? null,
)
const online = computed(() => catalog.value?.online ?? dau.value?.online ?? false)
const version = computed(() => catalog.value?.version ?? dau.value?.detectedVersion ?? null)

function pick(c: CommandDef) {
  if (!c.available) return
  cn.value = c.cn
}

// ---------------- 发送 ----------------
const formRef = ref<InstanceType<typeof CommandForm>>()
const timeoutSec = ref<number | undefined>(undefined)
const sending = ref(false)

async function send() {
  const c = command.value
  const id = dauId.value
  if (!c || !id || c.dedicated) return
  const params = await formRef.value?.collect()
  if (params == null) return
  sending.value = true
  try {
    const commandId = await commandCenterApi.send({
      dauId: id,
      cn: c.cn,
      params,
      timeoutSec: timeoutSec.value ?? null,
    })
    if (commandId) {
      ElMessage.success(t('command.center.sent', { id: commandId }))
      track.start(commandId, () => void records.load())
      void records.load()
    }
  } catch {
    // 已提示（不在线 409、校验不过 400）
  } finally {
    sending.value = false
  }
}

// 专用流程入口
const keyDrawer = ref(false)
const passwordVisible = ref(false)
function openDedicated(c: CommandDef) {
  if (c.cn === '1014') keyDrawer.value = true
  else if (c.cn === '1072') passwordVisible.value = true
  else if (c.cn === '1002') void router.push({ name: 'daus', query: { tab: 'activation' } })
}
const dedicatedAction = (c: CommandDef) =>
  c.cn === '1014'
    ? can(['dau:key', 'dau:view'])
      ? t('command.center.openKey')
      : ''
    : c.cn === '1072'
      ? can('dau:manage')
        ? t('ledger.password.action')
        : ''
      : c.cn === '1002'
        ? can('dau:activate')
          ? t('command.center.openActivation')
          : ''
        : ''

// ---------------- 命令记录 ----------------
const STATUSES: CommandStatus[] = [
  'SENT',
  'ACCEPTED',
  'RECEIVING',
  'SUCCESS',
  'FAILED',
  'NO_DATA',
  'REJECTED',
  'TIMEOUT',
  'ERROR',
]
const SOURCES: CommandSource[] = ['WEB', 'API', 'AI', 'AUTO']
const onlyCurrent = ref(true)
const records = useTable(
  (q) => commandCenterApi.page({ ...q, dauId: onlyCurrent.value && dauId.value ? dauId.value : '' }),
  { status: '', source: '', cn: '' } as CommandQuery,
  { pageSize: 20, immediate: false },
)
watch(
  () => `${onlyCurrent.value}|${dauId.value}`,
  () => void records.search(),
  { immediate: true },
)

const detailVisible = ref(false)
const detailId = ref<Id | null>(null)
function showDetail(row: CommandDetail) {
  detailId.value = row.id
  detailVisible.value = true
}

const dauLabel = (d: Dau) => (d.mn ? `${d.mn.slice(0, 10)}…${d.mn.slice(-4)}` : t('ledger.dau.noMn'))
</script>

<template>
  <div class="eh-page cmd">
    <div class="cmd__layout">
      <div class="eh-card cmd__devs">
        <h3 class="eh-card__title">
          {{ t('command.center.pickDau') }}
          <span class="muted cmd__sub">{{ daus.length }}</span>
        </h3>
        <el-input
          v-model="keyword"
          size="small"
          clearable
          :placeholder="t('ledger.dau.keyword')"
          @keyup.enter="loadDaus"
          @clear="loadDaus"
        >
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
        </el-input>
        <div v-loading="dauLoading" class="cmd__dev-list">
          <div
            v-for="d in daus"
            :key="d.id"
            :class="['cmd__dev', { on: d.id === dauId }]"
            @click="dauId = d.id"
          >
            <span :class="['status-dot', d.online ? 'online' : 'offline']" />
            <div class="cmd__dev-name">
              <div class="ellipsis">{{ d.siteName ?? '—' }}</div>
              <div class="muted mono cmd__dev-mn">{{ dauLabel(d) }}</div>
            </div>
            <VersionTag :version="d.protocolVersion" :detected="d.detectedVersion" />
          </div>
          <el-empty
            v-if="!dauLoading && !daus.length"
            :image-size="60"
            :description="t('common.message.noData')"
          />
        </div>
      </div>

      <div v-loading="catalogLoading" class="eh-card cmd__main">
        <template v-if="catalog && dau">
          <h3 class="eh-card__title">
            <span class="cmd__head">
              {{ dau.siteName ?? dau.mn }}
              <VersionTag :version="version" />
              <el-icon v-if="dau.encryptMode !== 'NONE'" class="cmd__lock"><Lock /></el-icon>
              <el-tag size="small" :type="online ? 'success' : 'info'">
                {{ online ? t('common.state.online') : t('common.state.offline') }}
              </el-tag>
            </span>
            <span class="muted cmd__sub">
              {{ t('command.center.available', { n: availableCount, version: version ?? '—' }) }}
            </span>
          </h3>
          <div v-for="g in grouped" :key="g.group" class="cmd__group">
            <div class="cmd__group-t">{{ t(`command.group.${g.group}`) }}</div>
            <div class="cmd__btns">
              <el-tooltip
                v-for="c in g.list"
                :key="c.cn"
                :disabled="c.available"
                :content="c.unavailableReason ?? t('command.center.unavailable')"
                placement="top"
              >
                <div
                  :class="['cmd__btn', { on: c.cn === cn, off: !c.available, dedicated: c.dedicated }]"
                  :title="c.available ? `${c.cn} ${c.name}` : undefined"
                  @click="pick(c)"
                >
                  <span class="mono cmd__cn">{{ c.cn }}</span>
                  <span class="ellipsis">{{ c.name }}</span>
                  <el-icon v-if="c.dedicated" class="cmd__ded"><Link /></el-icon>
                </div>
              </el-tooltip>
            </div>
          </div>

          <div v-if="command" class="cmd__form">
            <div class="cmd__form-t">
              <span class="mono cmd__cn-big">{{ command.cn }}</span>
              {{ command.name }}
              <el-tag size="small" type="info">{{ t(`command.group.${command.group}`) }}</el-tag>
            </div>
            <template v-if="command.dedicated">
              <el-alert
                type="warning"
                :closable="false"
                show-icon
                :title="command.dedicatedHint ?? t('command.center.dedicated')"
                class="cmd__ded-alert"
              />
              <el-button v-if="dedicatedAction(command)" type="primary" @click="openDedicated(command)">
                {{ dedicatedAction(command) }}
              </el-button>
            </template>
            <template v-else>
              <CommandForm ref="formRef" :command="command" :disabled="!can('command:send')">
                <el-form-item :label="t('command.center.timeout')">
                  <el-input-number
                    v-model="timeoutSec"
                    :min="1"
                    :max="600"
                    controls-position="right"
                    :placeholder="t('command.center.timeoutDefault')"
                    style="width: 160px"
                  />
                  <span class="muted cmd__hint">
                    {{
                      t('command.center.timeoutHint', {
                        timeout: dau.timeoutSec ?? '—',
                        retries: dau.retries ?? '—',
                      })
                    }}
                  </span>
                </el-form-item>
                <el-form-item v-if="command.note" label=" ">
                  <span class="muted cmd__hint">{{ command.note }}</span>
                </el-form-item>
                <el-form-item label=" ">
                  <el-button
                    v-if="can('command:send')"
                    type="primary"
                    :loading="sending"
                    :disabled="!online"
                    @click="send"
                  >
                    <el-icon><Promotion /></el-icon>
                    {{ t('common.action.send') }}
                  </el-button>
                  <span v-if="!online" class="text-danger cmd__hint">{{ t('command.center.offline') }}</span>
                  <span v-else-if="!can('command:send')" class="muted cmd__hint">
                    {{ t('command.center.noSend') }}
                  </span>
                </el-form-item>
                <el-form-item label=" ">
                  <span class="muted cmd__hint">{{ t('command.center.plainNote') }}</span>
                </el-form-item>
              </CommandForm>
            </template>
          </div>
        </template>
        <el-empty v-else-if="!catalogLoading" :description="t('command.center.pickDauFirst')" />
      </div>

      <div class="eh-card cmd__tl">
        <h3 class="eh-card__title">{{ t('command.timeline.title') }}</h3>
        <CommandTimeline
          v-if="track.commandId.value"
          :detail="track.detail.value"
          :watching="track.watching.value"
        />
        <el-empty v-else :image-size="64" :description="t('command.timeline.idle')" />
      </div>
    </div>

    <div class="eh-card">
      <h3 class="eh-card__title">
        {{ t('command.record.title') }}
        <span class="cmd__filters">
          <el-checkbox v-model="onlyCurrent" size="small">{{ t('command.record.onlyCurrent') }}</el-checkbox>
          <el-input
            v-model="records.query.cn"
            size="small"
            clearable
            placeholder="CN"
            style="width: 90px"
            @change="records.search()"
          />
          <el-select
            v-model="records.query.status"
            size="small"
            clearable
            :placeholder="t('common.label.status')"
            style="width: 120px"
            @change="records.search()"
          >
            <el-option v-for="s in STATUSES" :key="s" :value="s" :label="t(`ledger.command.status.${s}`)" />
          </el-select>
          <el-select
            v-model="records.query.source"
            size="small"
            clearable
            :placeholder="t('ledger.command.sourceLabel')"
            style="width: 120px"
            @change="records.search()"
          >
            <el-option v-for="s in SOURCES" :key="s" :value="s" :label="t(`ledger.command.source.${s}`)" />
          </el-select>
          <el-button size="small" @click="records.load()">
            <el-icon><Refresh /></el-icon>
          </el-button>
        </span>
      </h3>
      <CommandRecordTable :rows="records.rows" :loading="records.loading" @detail="showDetail" />
      <TablePager :table="records" :sizes="[20, 50, 100]" />
    </div>

    <CommandDetailDialog v-model="detailVisible" :command-id="detailId" />
    <DauDrawer v-model="keyDrawer" :dau-id="dauId" tab="key" @changed="dauId && loadCatalog(dauId)" />
    <ChangePasswordDialog v-model="passwordVisible" :dau="dau" @done="records.load()" />
  </div>
</template>

<style scoped lang="scss">
.cmd__layout {
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr) 320px;
  gap: var(--eh-page-padding);
  align-items: start;
}

.cmd__sub {
  font-size: 12.5px;
  font-weight: 400;
}

.cmd__devs {
  padding: 12px 10px;
}

.cmd__dev-list {
  max-height: 640px;
  margin-top: 8px;
  overflow: auto;
}

.cmd__dev {
  display: flex;
  gap: 6px;
  align-items: center;
  padding: 7px 8px;
  cursor: pointer;
  border: 1px solid transparent;
  border-radius: 4px;

  &:hover {
    background: var(--el-fill-color-light);
  }

  &.on {
    background: var(--el-color-primary-light-9);
    border-color: var(--el-color-primary-light-7);
  }

  .status-dot {
    flex: none;
    margin-right: 0;
  }
}

.cmd__dev-name {
  flex: 1;
  min-width: 0;
  font-size: 13px;
}

.cmd__dev-mn {
  font-size: 11px;
}

.cmd__head {
  display: inline-flex;
  gap: 8px;
  align-items: center;
}

.cmd__lock {
  color: var(--el-color-success);
}

.cmd__group {
  margin-bottom: 10px;
}

.cmd__group-t {
  margin-bottom: 6px;
  font-size: 12.5px;
  color: var(--el-text-color-secondary);
}

.cmd__btns {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
  gap: 6px;
}

.cmd__btn {
  display: flex;
  gap: 6px;
  align-items: center;
  min-width: 0;
  padding: 6px 9px;
  font-size: 13px;
  cursor: pointer;
  border: 1px solid var(--eh-border);
  border-radius: 4px;

  &:hover {
    border-color: var(--el-color-primary-light-5);
  }

  &.on {
    color: var(--el-color-primary);
    background: var(--el-color-primary-light-9);
    border-color: var(--el-color-primary);
  }

  &.off {
    color: var(--el-text-color-placeholder);
    cursor: not-allowed;
    background: var(--el-fill-color-lighter);
    border-style: dashed;
  }
}

.cmd__cn {
  flex: none;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.cmd__btn.on .cmd__cn {
  color: var(--el-color-primary);
}

.cmd__ded {
  flex: none;
  margin-left: auto;
  color: var(--el-color-warning);
}

.cmd__form {
  padding-top: 14px;
  margin: 14px -16px 0;
  padding-right: 16px;
  padding-left: 16px;
  border-top: 1px solid var(--eh-border);
}

.cmd__form-t {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 12px;
  font-weight: 600;
}

.cmd__cn-big {
  font-size: 14px;
  color: var(--el-color-primary);
}

.cmd__ded-alert {
  margin-bottom: 12px;
}

.cmd__form :deep(.el-button .el-icon) {
  margin-right: 4px;
}

.cmd__hint {
  margin-left: 10px;
  font-size: 12px;
  line-height: 1.6;
}

.cmd__filters {
  display: flex;
  gap: 8px;
  align-items: center;
  font-weight: 400;
}

@media (max-width: 1280px) {
  .cmd__layout {
    grid-template-columns: 230px minmax(0, 1fr);
  }

  .cmd__tl {
    grid-column: 1 / -1;
  }
}
</style>
