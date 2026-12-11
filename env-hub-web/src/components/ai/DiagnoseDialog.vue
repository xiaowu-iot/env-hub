<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { aiApi } from '@/api/ai'
import type { Id } from '@/types/common'
import type { DiagnosisResult } from '@/types/ai'
import JsonBlock from '@/components/common/JsonBlock.vue'
import LevelIcon from '@/components/common/LevelIcon.vue'
import EvidenceList from './EvidenceList.vue'
import NarrativeBlock from './NarrativeBlock.vue'

/**
 * 接入诊断：后端按设备状态、最近报文、上下线、命令、密钥事件、未登记 / 未鉴权帧给出结论和可能原因，
 * 每个原因带依据和处理建议（文字已按当前语言），最后是讲解（模型讲的或规则小结）。
 */
const props = defineProps<{ dauId: Id | null; title?: string | null }>()
const visible = defineModel<boolean>({ required: true })
const { t } = useI18n()
const loading = ref(false)
const result = shallowRef<DiagnosisResult | null>(null)

async function load() {
  if (!props.dauId) return
  loading.value = true
  result.value = null
  try {
    result.value = await aiApi.diagnose(props.dauId)
  } catch {
    // 已提示
  } finally {
    loading.value = false
  }
}

watch(visible, (v) => {
  if (v) void load()
})

const ALERT_TYPE: Record<string, 'success' | 'warning' | 'error'> = {
  OK: 'success',
  WARN: 'warning',
  ERROR: 'error',
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="title ? t('ai.assist.diagnoseTitleOf', { name: title }) : t('ai.assist.diagnoseTitle')"
    width="720px"
    append-to-body
  >
    <div v-loading="loading" class="assist">
      <template v-if="result">
        <el-alert
          :type="ALERT_TYPE[result.level] ?? 'info'"
          :closable="false"
          show-icon
          :title="result.verdict"
        />
        <div class="assist__t">{{ t('ai.assist.causes') }}</div>
        <div v-if="!result.causes?.length" class="muted">{{ t('ai.assist.noCauses') }}</div>
        <div v-for="(c, i) in result.causes" :key="i" class="cause">
          <div class="cause__head">
            <LevelIcon :level="c.level" :size="18" />
            <b>{{ c.title || c.code }}</b>
            <span class="muted mono">{{ c.code }}</span>
          </div>
          <div class="cause__body">
            <template v-if="c.evidence?.length">
              <div class="muted cause__label">{{ t('ai.assist.evidence') }}</div>
              <EvidenceList :items="c.evidence" />
            </template>
            <div v-if="c.suggestion" class="cause__suggestion">
              <el-icon><Opportunity /></el-icon>
              <span>{{ c.suggestion }}</span>
            </div>
          </div>
        </div>
        <NarrativeBlock :text="result.narrative" :by-model="result.narrativeByModel" />
        <el-collapse v-if="result.facts" class="assist__facts">
          <el-collapse-item :title="t('ai.assist.facts')">
            <JsonBlock :value="result.facts" max-height="240px" />
          </el-collapse-item>
        </el-collapse>
      </template>
    </div>
    <template #footer>
      <el-button :loading="loading" @click="load">{{ t('ai.assist.again') }}</el-button>
      <el-button type="primary" @click="visible = false">{{ t('common.action.close') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.assist {
  min-height: 120px;
}

.assist__t {
  margin: 14px 0 6px;
  font-weight: 600;
}

.assist__facts {
  margin-top: 12px;
}

.cause {
  padding: 8px 10px;
  margin-bottom: 8px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &__head {
    display: flex;
    gap: 8px;
    align-items: center;
  }

  &__body {
    padding-left: 26px;
    font-size: 13px;
  }

  &__label {
    margin-top: 4px;
    font-size: 12px;
  }

  &__suggestion {
    display: flex;
    gap: 6px;
    align-items: flex-start;
    margin-top: 4px;
    line-height: 1.6;
    color: var(--el-color-primary);

    .el-icon {
      margin-top: 3px;
    }
  }
}
</style>
