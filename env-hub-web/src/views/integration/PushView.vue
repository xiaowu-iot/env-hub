<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { pushApi } from '@/api/push'
import { useInterval } from '@/composables/useInterval'
import type { Id } from '@/types/common'
import type { PushTargetView } from '@/types/push'
import PushTargetTab from './push/PushTargetTab.vue'
import PushSubscriptionTab from './push/PushSubscriptionTab.vue'
import PushDeliveryTab from './push/PushDeliveryTab.vue'
import GlobalOnlyNotice from '@/components/common/GlobalOnlyNotice.vue'

/**
 * 数据推送：推送目标、订阅（含预览）、投递日志三个页签，页签记在地址栏 `?tab=`。
 * 目标列表（带运行状态）在这里加载，10 秒刷新，页面不在前台时停。
 */
type Tab = 'targets' | 'subscriptions' | 'deliveries'
const TABS: Tab[] = ['targets', 'subscriptions', 'deliveries']

const { t } = useI18n()
const route = useRoute()
const router = useRouter()

const tab = computed<Tab>({
  get: () => {
    const q = String(route.query.tab ?? '') as Tab
    return TABS.includes(q) ? q : 'targets'
  },
  set: (v) => void router.replace({ query: { ...route.query, tab: v === 'targets' ? undefined : v } }),
})

const targets = shallowRef<PushTargetView[]>([])
const loading = ref(true)
const deliveryTarget = ref<Id | ''>('')
const subTab = ref<InstanceType<typeof PushSubscriptionTab>>()

async function loadTargets(quiet = false) {
  try {
    targets.value = await pushApi.targets(quiet)
  } catch {
    if (!quiet) targets.value = []
  } finally {
    loading.value = false
  }
}

function onTargetsChanged() {
  void loadTargets()
  void subTab.value?.reload()
}

function showStats(id: Id) {
  deliveryTarget.value = id
  tab.value = 'deliveries'
}

useInterval(() => {
  if (tab.value === 'targets') void loadTargets(true)
}, 10_000)

onMounted(() => void loadTargets())
</script>

<template>
  <div class="eh-page">
    <GlobalOnlyNotice permission="push:manage" />
    <el-tabs v-model="tab" class="eh-card">
      <el-tab-pane :label="t('push.tabs.targets')" name="targets">
        <PushTargetTab :targets="targets" :loading="loading" @changed="onTargetsChanged" @stats="showStats" />
      </el-tab-pane>
      <el-tab-pane :label="t('push.tabs.subscriptions')" name="subscriptions" lazy>
        <PushSubscriptionTab ref="subTab" :targets="targets" />
      </el-tab-pane>
      <el-tab-pane :label="t('push.tabs.deliveries')" name="deliveries" lazy>
        <PushDeliveryTab
          v-model:target-id="deliveryTarget"
          :targets="targets"
          :active="tab === 'deliveries'"
        />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>
