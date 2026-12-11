<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { alarmApi } from '@/api/alarm'
import { useInterval } from '@/composables/useInterval'
import type { Id } from '@/types/common'
import type { Alarm } from '@/types/alarm'
import AlarmMiniTable from '@/components/alarm/AlarmMiniTable.vue'
import AlarmDetailDrawer from '@/components/alarm/AlarmDetailDrawer.vue'

/** 站点详情「实时」页签上面的未处理报警（最多 10 条），没有就不显示；30 秒刷新，页面不在前台时停 */
const props = defineProps<{ siteId: Id }>()
const { t } = useI18n()

const rows = shallowRef<Alarm[]>([])
const total = ref(0)
const loading = ref(false)

async function load() {
  const id = props.siteId
  loading.value = true
  try {
    const page = await alarmApi.page({ siteId: id, status: 'OPEN', page: 1, size: 10 }, { silent: true })
    if (id !== props.siteId) return
    rows.value = page.items
    total.value = page.total
  } catch {
    // 报警模块没启用时不显示
  } finally {
    loading.value = false
  }
}

watch(
  () => props.siteId,
  () => {
    rows.value = []
    total.value = 0
    void load()
  },
  { immediate: true },
)
useInterval(() => void load(), 30_000)

const detail = ref(false)
const detailId = ref<Id | null>(null)
function open(row: Alarm) {
  detailId.value = row.id
  detail.value = true
}
</script>

<template>
  <div v-if="total > 0" class="soa">
    <div class="soa__head">
      <el-icon class="text-danger"><WarningFilled /></el-icon>
      <b>{{ t('monitor.site.openAlarms', { n: total }) }}</b>
      <router-link :to="{ name: 'alarms', query: { status: 'OPEN', siteId } }" class="soa__more">
        {{ t('monitor.site.allAlarms') }} ›
      </router-link>
    </div>
    <AlarmMiniTable :rows="rows" :loading="loading" :show-site="false" @detail="open" />
    <AlarmDetailDrawer v-model="detail" :alarm-id="detailId" @handled="load()" />
  </div>
</template>

<style scoped>
.soa {
  padding: 10px 12px;
  margin-bottom: 14px;
  border: 1px solid var(--el-color-danger-light-7);
  border-radius: 6px;
}

.soa__head {
  display: flex;
  gap: 6px;
  align-items: center;
  margin-bottom: 6px;
}

.soa__more {
  margin-left: auto;
  font-size: 13px;
}
</style>
