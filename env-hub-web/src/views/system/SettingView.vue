<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { settingApi } from '@/api/setting'
import { usePermission } from '@/composables/usePermission'
import { useSettingsStore } from '@/stores/settings'
import type { SettingItem } from '@/types/setting'
import GlobalOnlyNotice from '@/components/common/GlobalOnlyNotice.vue'

const { t } = useI18n()

/**
 * 系统设置。常用项（地图、未登记设备策略）给专门的控件，其余按后端返回的列表通用展示，
 * 后端新增设置项不用改页面也能改。
 */
const settings = useSettingsStore()
/** 系统设置是全平台共用的：受组织范围限制的用户只能看，后端同样限制 */
const { canGlobal } = usePermission()
const editable = computed(() => canGlobal('setting:manage'))
const items = ref<SettingItem[]>([])
const draft = reactive<Record<string, string>>({})
const loading = ref(false)
const saving = ref(false)

const KNOWN = new Set([
  'platform.name',
  'map.tile-provider',
  'map.tile-url',
  'map.tile-key',
  'map.coordinate',
  'map.center',
  'map.zoom',
  'hj212.unknown-device',
])
const others = computed(() => items.value.filter((i) => !KNOWN.has(i.key)))

async function load() {
  loading.value = true
  try {
    items.value = await settingApi.list()
    items.value.forEach((i) => (draft[i.key] = i.value ?? ''))
  } finally {
    loading.value = false
  }
}

async function save() {
  const changes: Record<string, string> = {}
  for (const i of items.value) {
    if ((i.value ?? '') !== draft[i.key]) changes[i.key] = draft[i.key] ?? ''
  }
  if (!Object.keys(changes).length) {
    ElMessage.info(t('system.setting.noChanges'))
    return
  }
  const coordinateChanged = 'map.coordinate' in changes || 'map.tile-provider' in changes
  saving.value = true
  try {
    await settingApi.update(changes)
    ElMessage.success(coordinateChanged ? t('system.setting.savedRefresh') : t('common.message.saved'))
    await Promise.all([load(), settings.load(true)])
  } finally {
    saving.value = false
  }
}

function restore(key: string) {
  draft[key] = ''
}

onMounted(load)
</script>

<template>
  <div v-loading="loading" class="eh-page">
    <GlobalOnlyNotice permission="setting:manage" />
    <div class="eh-card">
      <h3 class="eh-card__title">{{ t('system.setting.basic') }}</h3>
      <el-form label-width="210px" style="max-width: 820px" :disabled="!editable">
        <el-form-item :label="t('system.setting.platformName')">
          <el-input v-model="draft['platform.name']" maxlength="64" />
        </el-form-item>
        <el-form-item :label="t('system.setting.registrationPolicy')">
          <el-radio-group v-model="draft['hj212.unknown-device']">
            <el-radio value="">{{ t('system.setting.policyConfig') }}</el-radio>
            <el-radio value="AUTO_CREATE">{{ t('system.setting.policyAuto') }}</el-radio>
            <el-radio value="PENDING">{{ t('system.setting.policyReview') }}</el-radio>
            <el-radio value="REJECT">{{ t('system.setting.policyReject') }}</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
    </div>
    <div class="eh-card">
      <h3 class="eh-card__title">{{ t('system.setting.map') }}</h3>
      <el-form label-width="210px" style="max-width: 820px" :disabled="!editable">
        <el-form-item :label="t('system.setting.tileProvider')">
          <el-radio-group v-model="draft['map.tile-provider']">
            <el-radio value="amap">{{ t('system.setting.amap') }}</el-radio>
            <el-radio value="tianditu">{{ t('system.setting.tianditu') }}</el-radio>
            <el-radio value="osm">OpenStreetMap</el-radio>
            <el-radio value="custom">{{ t('system.setting.custom') }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item
          v-if="draft['map.tile-provider'] === 'tianditu' || draft['map.tile-provider'] === 'custom'"
          :label="t('system.setting.tileKey')"
        >
          <el-input
            v-model="draft['map.tile-key']"
            maxlength="128"
            :placeholder="t('system.setting.tileKeyHint')"
          />
        </el-form-item>
        <template v-if="draft['map.tile-provider'] === 'custom'">
          <el-form-item :label="t('system.setting.tileUrl')">
            <el-input
              v-model="draft['map.tile-url']"
              maxlength="512"
              :placeholder="t('system.setting.tileUrlHint')"
            />
          </el-form-item>
          <el-form-item :label="t('system.setting.tileCoordinate')">
            <el-select v-model="draft['map.coordinate']">
              <el-option label="WGS84" value="WGS84" />
              <el-option :label="t('system.setting.gcj02')" value="GCJ02" />
              <el-option :label="t('system.setting.bd09')" value="BD09" />
            </el-select>
          </el-form-item>
        </template>
        <el-form-item :label="t('system.setting.center')">
          <el-input v-model="draft['map.center']" maxlength="40" placeholder="116.397,39.909" />
        </el-form-item>
        <el-form-item :label="t('system.setting.zoom')">
          <el-input v-model="draft['map.zoom']" maxlength="2" style="width: 120px" />
        </el-form-item>
      </el-form>
    </div>
    <div v-if="others.length" class="eh-card">
      <h3 class="eh-card__title">{{ t('system.setting.other') }}</h3>
      <el-form label-width="210px" style="max-width: 820px" :disabled="!editable">
        <el-form-item v-for="i in others" :key="i.key" :label="i.label">
          <el-input v-model="draft[i.key]" maxlength="512">
            <template #append>
              <el-button @click="restore(i.key)">{{ t('system.setting.restore') }}</el-button>
            </template>
          </el-input>
          <div class="muted mono">{{ i.key }}</div>
        </el-form-item>
      </el-form>
    </div>
    <div v-if="editable">
      <el-button type="primary" :loading="saving" @click="save">{{ t('system.setting.save') }}</el-button>
    </div>
  </div>
</template>
