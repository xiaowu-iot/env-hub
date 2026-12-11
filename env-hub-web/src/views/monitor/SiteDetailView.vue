<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { dataApi } from '@/api/data'
import { dauApi, siteApi } from '@/api/ledger'
import { useInterval } from '@/composables/useInterval'
import { usePermission } from '@/composables/usePermission'
import { useFactorStore } from '@/stores/factor'
import type { Id } from '@/types/common'
import type { LatestSite } from '@/types/data'
import type { Dau, DauState, Site, SiteFactor } from '@/types/ledger'
import { SITE_STATE_COLOR } from '@/utils/data'
import { formatAddr, formatRelative, formatTime } from '@/utils/format'
import SiteSelect from '@/components/ledger/SiteSelect.vue'
import VersionTag from '@/components/ledger/VersionTag.vue'
import DauFramePanel from '@/views/ledger/components/DauFramePanel.vue'
import SiteRealtimeTab from './site/SiteRealtimeTab.vue'
import SiteCurveTab from './site/SiteCurveTab.vue'
import SiteTableTab from './site/SiteTableTab.vue'
import SiteFactorTab from './site/SiteFactorTab.vue'
import SiteCommandTab from './site/SiteCommandTab.vue'
import SiteInfoTab from './site/SiteInfoTab.vue'

/**
 * 站点详情：头部（站点、数采仪、版本、加密、在线、密钥到期），页签记在地址栏 `?tab=`。
 * 站点下有多台数采仪时头部可以切换，命令、现场机信息、报文监视跟着切换的那台走。
 * 最新值和设备状态 10 秒刷新一次（页面不在前台时停）。
 */
type Tab = 'rt' | 'curve' | 'table' | 'factor' | 'cmd' | 'info' | 'raw'
const TABS: Tab[] = ['rt', 'curve', 'table', 'factor', 'cmd', 'info', 'raw']

const { t, te } = useI18n()
const route = useRoute()
const router = useRouter()
const { can } = usePermission()
const factorStore = useFactorStore()

const siteId = computed<Id>(() => String(route.query.id ?? ''))
const tab = computed<Tab>({
  get: () => {
    const q = String(route.query.tab ?? '') as Tab
    return TABS.includes(q) ? q : 'rt'
  },
  set: (v) => void router.replace({ query: { ...route.query, tab: v === 'rt' ? undefined : v } }),
})

const site = shallowRef<Site | null>(null)
const daus = shallowRef<Dau[]>([])
const factors = shallowRef<SiteFactor[]>([])
const latest = shallowRef<LatestSite | null>(null)
const state = shallowRef<DauState | null>(null)
const dauId = ref<Id | null>(null)
const loading = ref(false)

const dau = computed(() => daus.value.find((d) => d.id === dauId.value) ?? null)
const version = computed(() =>
  dau.value
    ? dau.value.protocolVersion === 'AUTO'
      ? dau.value.detectedVersion
      : dau.value.protocolVersion
    : null,
)

async function loadSite(id: Id) {
  loading.value = true
  latest.value = null
  state.value = null
  try {
    const [s, page, fs] = await Promise.all([
      siteApi.get(id),
      dauApi.page({ siteId: id, page: 1, size: 50 }),
      siteApi.factors(id).catch(() => [] as SiteFactor[]),
    ])
    if (id !== siteId.value) return
    site.value = s
    daus.value = page.items
    factors.value = fs
    const keep = page.items.find((d) => d.id === dauId.value)
    dauId.value = keep?.id ?? page.items[0]?.id ?? null
  } catch {
    site.value = null
  } finally {
    loading.value = false
  }
  void refresh()
}

async function refresh() {
  const id = siteId.value
  if (!id) return
  const [list, st] = await Promise.all([
    dataApi.latest({ siteIds: [id] }, true).catch(() => null),
    dauId.value ? dauApi.state(dauId.value).catch(() => null) : Promise.resolve(null),
  ])
  if (id !== siteId.value) return
  if (list) latest.value = list.find((s) => s.siteId === id) ?? null
  state.value = st
}

watch(
  siteId,
  (id) => {
    if (id && route.name === 'site-detail') void loadSite(id)
  },
  { immediate: true },
)
watch(dauId, () => void refresh())
useInterval(() => void refresh(), 10_000)

onMounted(() => {
  void factorStore.load('2025')
  void factorStore.load('2017')
})

const online = computed(() => state.value?.online ?? dau.value?.online ?? latest.value?.online ?? false)
const keyDays = computed(() => state.value?.keyDaysLeft ?? dau.value?.keyDaysLeft ?? null)
const keyExpiresAt = computed(() => state.value?.keyExpiresAt ?? dau.value?.keyExpiresAt ?? null)
const keyExpiring = computed(
  () => state.value?.keyExpiring ?? dau.value?.keyExpiring ?? (keyDays.value ?? 99) <= 7,
)
const encrypted = computed(() => dau.value && dau.value.encryptMode !== 'NONE')
const stText = computed(() => {
  const st = dau.value?.st || site.value?.st
  return st ? `${st}${te(`hj212.st.${st}`) ? ` ${t(`hj212.st.${st}`)}` : ''}` : '—'
})

function switchSite(id: Id | '' | null | undefined) {
  if (id && id !== siteId.value)
    void router.push({ name: 'site-detail', query: { id, tab: route.query.tab } })
}

function goCommand() {
  void router.push({ name: 'commands', query: dauId.value ? { dauId: dauId.value } : {} })
}
</script>

<template>
  <div class="eh-page site">
    <div class="site__crumb">
      <router-link :to="{ name: 'realtime' }">{{ t('menu.realtime') }}</router-link>
      <span class="muted">/</span>
      <span class="muted">{{ t('menu.siteDetail') }}</span>
      <SiteSelect
        :model-value="siteId"
        :clearable="false"
        class="site__switch"
        size="small"
        @update:model-value="switchSite"
      />
    </div>

    <div v-loading="loading" class="eh-card site__head">
      <template v-if="site">
        <div class="site__title">
          <i
            class="dot"
            :style="{ background: SITE_STATE_COLOR[latest?.state ?? (online ? 'OK' : 'OFFLINE')] }"
          />
          <span class="site__name">{{ site.name }}</span>
          <VersionTag v-if="version" :version="version" />
          <el-icon v-if="encrypted" class="site__lock" :title="t('monitor.site.encrypted')"><Lock /></el-icon>
          <el-tag size="small" :type="online ? 'success' : 'info'">
            {{ online ? t('common.state.online') : t('common.state.offline') }}
          </el-tag>
          <el-tag v-if="site.orgName" size="small" type="info">{{ site.orgName }}</el-tag>
          <el-tag
            v-if="latest && latest.state !== 'OK' && latest.state !== 'OFFLINE'"
            size="small"
            :type="latest.state === 'OVER' ? 'danger' : 'warning'"
          >
            {{ t(`monitor.state.${latest.state}`) }}
          </el-tag>
          <div class="site__acts">
            <el-select
              v-if="daus.length > 1"
              v-model="dauId"
              size="small"
              style="width: 250px"
              :title="t('monitor.site.switchDau')"
            >
              <el-option v-for="d in daus" :key="d.id" :value="d.id" :label="d.mn ?? d.id" />
            </el-select>
            <el-button v-if="can(['command:view', 'command:send']) && dau" size="small" @click="goCommand">
              <el-icon><Promotion /></el-icon>
              {{ t('monitor.site.sendCommand') }}
            </el-button>
            <el-button v-if="can('raw:view') && dau" size="small" @click="tab = 'raw'">
              <el-icon><View /></el-icon>
              {{ t('monitor.site.tabs.raw') }}
            </el-button>
          </div>
        </div>
        <div class="site__items">
          <div class="it">
            <span class="k">{{ t('monitor.site.typeSt') }}</span>
            <span class="v">{{ t(`ledger.siteType.${site.siteType}`) }} · {{ stText }}</span>
          </div>
          <div class="it">
            <span class="k">{{ t('ledger.dau.mn') }}</span>
            <span class="v mono">{{ dau?.mn ?? t('monitor.site.noDau') }}</span>
          </div>
          <div class="it">
            <span class="k">{{ t('ledger.dau.version') }}</span>
            <span class="v">{{ version ? t(`hj212.version.${version}`) : '—' }}</span>
          </div>
          <div class="it">
            <span class="k">{{ t('ledger.dau.encrypt') }}</span>
            <span class="v">{{ dau ? t(`ledger.encrypt.${dau.encryptMode}`) : '—' }}</span>
          </div>
          <div class="it">
            <span class="k">{{ t('ledger.dau.online') }}</span>
            <span class="v">
              <template v-if="online">
                <span class="text-success">{{ t('common.state.online') }}</span>
                <span v-if="state?.connections" class="muted">
                  · {{ t('ledger.dau.connections', { n: state.connections }, state.connections) }}
                </span>
              </template>
              <span v-else class="text-danger">
                {{ t('common.state.offline') }}
                <template v-if="state?.lastSeen ?? dau?.lastSeen">
                  · {{ formatRelative(state?.lastSeen ?? dau?.lastSeen ?? null) }}
                </template>
              </span>
            </span>
          </div>
          <div class="it">
            <span class="k">{{ t('monitor.site.lastData') }}</span>
            <span class="v mono">{{ formatTime(latest?.lastDataAt) }}</span>
          </div>
          <div class="it">
            <span class="k">{{ t('ledger.dau.keyExpiry') }}</span>
            <span class="v">
              <template v-if="keyDays != null">
                <span :class="{ 'text-warning': keyExpiring }">
                  {{ formatTime(keyExpiresAt, 'YYYY-MM-DD') }}
                </span>
                <el-tag
                  size="small"
                  :type="keyDays < 0 ? 'danger' : keyExpiring ? 'warning' : 'success'"
                  class="ml-6"
                >
                  {{
                    keyDays < 0
                      ? t('ledger.key.expiredDays', { n: -keyDays })
                      : t('ledger.key.daysLeft', { n: keyDays })
                  }}
                </el-tag>
              </template>
              <span v-else class="muted">{{ t('monitor.site.keyNotApplicable') }}</span>
            </span>
          </div>
          <div v-if="state?.remoteAddr" class="it">
            <span class="k">{{ t('ledger.dau.remoteAddr') }}</span>
            <span class="v mono">{{ formatAddr(state.remoteAddr) }}</span>
          </div>
        </div>
      </template>
      <el-empty v-else-if="!loading" :description="t('monitor.site.notFound')" :image-size="80" />
    </div>

    <div v-if="site" class="eh-card site__body">
      <el-tabs v-model="tab">
        <el-tab-pane :label="t('monitor.site.tabs.rt')" name="rt">
          <SiteRealtimeTab
            v-if="tab === 'rt'"
            :site-id="site.id"
            :latest="latest"
            :dau="dau"
            :state="state"
            :version="version"
          />
        </el-tab-pane>
        <el-tab-pane :label="t('monitor.site.tabs.curve')" name="curve" lazy>
          <SiteCurveTab :site-id="site.id" :factors="factors" :latest="latest" :version="version" />
        </el-tab-pane>
        <el-tab-pane v-if="can('data:view')" :label="t('monitor.site.tabs.table')" name="table" lazy>
          <SiteTableTab
            :site-id="site.id"
            :factors="factors"
            :latest="latest"
            :dau-id="dauId"
            :version="version"
          />
        </el-tab-pane>
        <el-tab-pane :label="t('monitor.site.tabs.factor')" name="factor" lazy>
          <SiteFactorTab :site-id="site.id" :factors="factors" :version="version" />
        </el-tab-pane>
        <el-tab-pane
          v-if="can(['command:view', 'command:send'])"
          :label="t('monitor.site.tabs.cmd')"
          name="cmd"
          lazy
        >
          <SiteCommandTab :site-id="site.id" :dau-id="dauId" />
        </el-tab-pane>
        <el-tab-pane :label="t('monitor.site.tabs.info')" name="info" lazy>
          <SiteInfoTab v-if="dau" :dau-id="dau.id" :version="version" />
          <el-empty v-else :description="t('monitor.site.noDau')" :image-size="64" />
        </el-tab-pane>
        <el-tab-pane v-if="can('raw:view')" :label="t('monitor.site.tabs.raw')" name="raw" lazy>
          <DauFramePanel v-if="dau" :dau-id="dau.id" :active="tab === 'raw'" />
          <el-empty v-else :description="t('monitor.site.noDau')" :image-size="64" />
        </el-tab-pane>
      </el-tabs>
    </div>
  </div>
</template>

<style scoped lang="scss">
.site__crumb {
  display: flex;
  gap: 8px;
  align-items: center;
  font-size: 13px;
}

.site__switch {
  width: 260px;
  margin-left: auto;
}

.site__head {
  min-height: 90px;
}

.site__title {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.site__name {
  font-size: 17px;
  font-weight: 600;
}

.site__lock {
  color: var(--el-color-success);
}

.site__acts {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-left: auto;

  .el-icon {
    margin-right: 4px;
  }
}

.site__items {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 0;
  margin-top: 12px;

  .it {
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 0 22px 0 0;
    margin-right: 22px;
    border-right: 1px solid var(--eh-border);

    &:last-child {
      border-right: 0;
    }
  }

  .k {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }

  .v {
    font-size: 13.5px;
  }
}

.site__body {
  padding-top: 4px;
}

.text-success {
  color: var(--el-color-success);
}

.text-warning {
  font-weight: 600;
  color: var(--el-color-warning);
}

.dot {
  display: inline-block;
  width: 9px;
  height: 9px;
  border-radius: 50%;
}
</style>
