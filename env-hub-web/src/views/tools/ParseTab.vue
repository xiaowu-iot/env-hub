<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { toolApi } from '@/api/tools'
import type { ParseResult } from '@/types/tools'
import { buildFrame, parseFrame } from '@/utils/hj212'
import FrameView from '@/components/hj212/FrameView.vue'
import LevelIcon from '@/components/common/LevelIcon.vue'
import ExplainFrameDialog from '@/components/ai/ExplainFrameDialog.vue'
import { useAiAvailable } from '@/composables/useAiAvailable'

/**
 * 解析页签：粘贴一条报文（可以带字面的 \r\n），后端协议库给出长度、CRC、版本、逐段解析和字段明细；
 * 加密报文填上密钥可以顺带解密。命令名、包尾、应答位这些显示用的小结论在本地按报文原文补充。
 */
const { t, te } = useI18n()

/** 报文里的回车换行显示成字面的 \r\n，方便在输入框里看到包尾 */
const visible = (frame: string) => frame.replace(/\r\n/g, '\\r\\n')

const SAMPLE_1011 = buildFrame(
  'QN=20240601085857223;ST=32;CN=1011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&&&',
)
const samples = computed(() => [
  { label: t('tools.parse.sample1011'), frame: SAMPLE_1011 },
  {
    label: t('tools.parse.sample2011'),
    frame: buildFrame(
      'QN=20261210143000215;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&DataTime=20261210143000;w01018-Rtd=42.6,w01018-Flag=N;w21003-Rtd=3.12,w21003-Flag=N&&',
    ),
  },
  {
    label: t('tools.parse.sample2061'),
    frame: buildFrame(
      'QN=20261210140006118;ST=32;CN=2061;PW=123456;MN=33010600B1C2D3E4F5061728;Flag=5;CP=&&DataTime=20261210130000;w01018-Min=52.1,w01018-Avg=58.3,w01018-Max=63.0,w01018-Flag=N&&',
    ),
  },
  // 把 CRC 改掉，演示校验失败
  { label: t('tools.parse.sampleBadCrc'), frame: SAMPLE_1011.replace(/.{4}\r\n$/, '0000\r\n') },
])

const input = ref(visible(SAMPLE_1011))
const key = ref('')
const loading = ref(false)
const result = shallowRef<ParseResult | null>(null)
/** 实际发给后端的报文（字面 \r\n 已转成回车换行） */
const sent = ref('')

/** 字面的 \r\n 换成真的回车换行；去掉前后空白，原来有包尾的保留包尾 */
function normalize(text: string): string {
  const converted = text.replace(/\\r\\n/g, '\r\n').replace(/\\n/g, '\n')
  const body = converted.trim()
  return /\r\n\s*$/.test(converted) ? `${body}\r\n` : body
}

async function run(frame?: string, keyText?: string) {
  if (keyText != null) key.value = keyText
  if (frame != null) input.value = visible(frame)
  const text = normalize(input.value)
  if (!text) return
  loading.value = true
  try {
    result.value = await toolApi.parse(text, key.value.trim() || undefined)
    sent.value = text
  } catch {
    result.value = null
  } finally {
    loading.value = false
  }
}

function clear() {
  input.value = ''
  result.value = null
  sent.value = ''
}

// AI 解读：没开 AI 或没有 ai:use 时不显示按钮
const aiAvailable = useAiAvailable()
const explainOpen = ref(false)
const explainFrame = ref('')

function explain() {
  const text = normalize(input.value)
  if (!text) return
  explainFrame.value = text
  explainOpen.value = true
}

defineExpose({ run })

/** 用密钥解开时后端给整帧明文，逐段显示用它；否则用发出去的原文 */
const decryptedFrame = computed(() => result.value?.decrypted || null)
const shownFrame = computed(() => decryptedFrame.value ?? sent.value)
const local = computed(() => parseFrame(shownFrame.value))
/** 只给了数据段（不带 ## 包头）时本地拆不了，只显示后端的逐段表 */
const hasHeader = computed(() => shownFrame.value.trim().startsWith('##'))

const errors = computed(() => result.value?.errors ?? [])
const warnings = computed(() => result.value?.warnings ?? [])

interface Verdict {
  key: string
  label: string
  value: string
  level: string
}

const versionName = (v: string | null | undefined) =>
  v && te(`hj212.version.${v}`) ? t(`hj212.version.${v}`) : (v ?? t('hj212.version.unknown'))
const cnName = (cn: string) => (te(`hj212.cn.${cn}`) ? t(`hj212.cn.${cn}`) : t('hj212.detail.unknownCn'))

const verdicts = computed<Verdict[]>(() => {
  const r = result.value
  if (!r) return []
  const lp = local.value
  const declared = r.length?.declared ?? null
  const actual = r.length?.actual ?? null
  const lenOk = declared != null && declared === actual
  const list: Verdict[] = [
    {
      key: 'length',
      label: t('tools.parse.vLength'),
      value: t(lenOk ? 'tools.parse.vLengthOk' : 'tools.parse.vLengthBad', {
        declared: declared ?? '—',
        actual: actual ?? '—',
      }),
      level: lenOk ? 'OK' : 'ERROR',
    },
    {
      key: 'crc',
      label: 'CRC',
      value: t(
        r.crc?.ok == null
          ? 'tools.parse.vCrcUnknown'
          : r.crc.ok
            ? 'tools.parse.vCrcOk'
            : 'tools.parse.vCrcBad',
        {
          declared: r.crc?.declared ?? '—',
          actual: r.crc?.actual ?? '—',
        },
      ),
      level: r.crc?.ok == null ? 'WARN' : r.crc.ok ? 'OK' : 'ERROR',
    },
    {
      key: 'version',
      label: t('tools.parse.vVersion'),
      value: lp.header.Flag ? `${versionName(r.version)} (Flag=${lp.header.Flag})` : versionName(r.version),
      level: r.version && !r.version.startsWith('unknown') ? 'OK' : 'WARN',
    },
  ]
  const cn = lp.header.CN
  if (cn) {
    list.push({
      key: 'cn',
      label: t('tools.parse.vCn'),
      value: `${cn} ${cnName(cn)}`,
      level: te(`hj212.cn.${cn}`) ? 'OK' : 'WARN',
    })
  }
  if (lp.flag != null) {
    list.push({
      key: 'ack',
      label: t('tools.parse.vAck'),
      value: t(lp.ack ? 'tools.parse.vAckYes' : 'tools.parse.vAckNo'),
      level: 'INFO',
    })
  }
  if (r.encrypted) {
    list.push({
      key: 'encrypted',
      label: t('tools.parse.vEncrypted'),
      value: t(r.decrypted ? 'tools.parse.vDecrypted' : 'tools.parse.vNeedKey'),
      level: r.decrypted ? 'OK' : 'WARN',
    })
  }
  // 包尾看粘贴的原文（解密后的明文后端总是带包尾）
  const tail = parseFrame(sent.value).tail
  if (hasHeader.value)
    list.push({
      key: 'tail',
      label: t('tools.parse.vTail'),
      value: t(tail === 'crlf' ? 'tools.parse.vTailOk' : 'tools.parse.vTailMissing'),
      level: tail === 'crlf' ? 'OK' : 'WARN',
    })
  return list
})

const groupLabel = (g: string) => (te(`tools.parse.group.${g}`) ? t(`tools.parse.group.${g}`) : g)
const GROUP_TYPE: Record<string, 'primary' | 'success' | 'warning'> = {
  header: 'primary',
  cp: 'success',
  factor: 'warning',
}
</script>

<template>
  <div class="parse">
    <div class="parse__top">
      <div class="parse__input">
        <el-input
          v-model="input"
          type="textarea"
          :rows="4"
          spellcheck="false"
          class="mono-input"
          :placeholder="t('tools.parse.placeholder')"
        />
        <div class="parse__ops">
          <el-button type="primary" :loading="loading" @click="run()">{{ t('tools.parse.run') }}</el-button>
          <el-button @click="clear">{{ t('tools.parse.clear') }}</el-button>
          <el-button v-if="aiAvailable" :disabled="!input.trim()" @click="explain">
            <el-icon><MagicStick /></el-icon>
            {{ t('tools.parse.aiExplain') }}
          </el-button>
          <el-input
            v-model="key"
            class="parse__key mono-input"
            clearable
            maxlength="64"
            :placeholder="t('tools.parse.keyPlaceholder')"
          >
            <template #prepend>{{ t('tools.parse.key') }}</template>
          </el-input>
          <span class="muted parse__hint">{{ t('tools.parse.hint') }}</span>
        </div>
      </div>
      <div class="parse__samples">
        <div class="muted parse__samples-title">{{ t('tools.parse.samples') }}</div>
        <div v-for="s in samples" :key="s.label">
          <el-link type="primary" underline="never" @click="run(s.frame)">
            {{ s.label }}
          </el-link>
        </div>
      </div>
    </div>

    <div v-loading="loading">
      <template v-if="result">
        <el-alert
          v-for="(e, i) in errors"
          :key="i"
          :title="e"
          type="error"
          :closable="false"
          show-icon
          class="parse__alert"
        />
        <el-alert
          v-for="(w, i) in warnings"
          :key="`w${i}`"
          :title="w"
          type="warning"
          :closable="false"
          show-icon
          class="parse__alert"
        />
        <div class="section-t">{{ t('tools.parse.verdict') }}</div>
        <div class="verdicts">
          <div v-for="v in verdicts" :key="v.key" class="verdict">
            <LevelIcon :level="v.level" :size="20" />
            <div>
              <div class="verdict__k">{{ v.label }}</div>
              <div class="verdict__v">{{ v.value }}</div>
            </div>
          </div>
        </div>

        <div class="section-t">{{ t('tools.parse.segments') }}</div>
        <el-alert
          v-if="decryptedFrame"
          type="success"
          :closable="false"
          show-icon
          :title="t('tools.parse.decryptedNote')"
          class="parse__alert"
        />
        <FrameView
          v-if="hasHeader"
          :frame="shownFrame"
          :decrypted="!!decryptedFrame"
          :crc-ok="result.crc?.ok ?? undefined"
          :detail="!result.segments?.length"
        />
        <el-table v-if="result.segments?.length" :data="result.segments" size="small" class="parse__table">
          <el-table-column :label="t('hj212.detail.segment')" prop="name" width="150" />
          <el-table-column :label="t('hj212.detail.raw')" min-width="200">
            <template #default="{ row }">
              <span class="mono break">{{ row.raw }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="t('hj212.detail.meaning')" min-width="260">
            <template #default="{ row }">
              <div v-if="row.value != null && row.value !== row.raw">{{ row.value }}</div>
              <div v-if="row.note" class="muted">{{ row.note }}</div>
            </template>
          </el-table-column>
          <el-table-column :label="t('hj212.detail.check')" width="64" align="center">
            <template #default="{ row }">
              <LevelIcon v-if="row.level" :level="row.level" />
            </template>
          </el-table-column>
        </el-table>

        <template v-if="result.fields?.length">
          <div class="section-t">{{ t('tools.parse.fields') }}</div>
          <el-table :data="result.fields" size="small" class="parse__table">
            <el-table-column :label="t('tools.parse.group.title')" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="GROUP_TYPE[row.group] ?? 'info'">
                  {{ groupLabel(row.group) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="t('tools.parse.fieldKey')" width="170">
              <template #default="{ row }">
                <span class="mono">{{ row.key }}</span>
              </template>
            </el-table-column>
            <el-table-column :label="t('tools.parse.fieldValue')" min-width="160">
              <template #default="{ row }">
                <span class="mono break">{{ row.value }}</span>
              </template>
            </el-table-column>
            <el-table-column :label="t('hj212.detail.meaning')" min-width="220" prop="meaning" />
          </el-table>
        </template>
      </template>
      <el-empty v-else-if="!loading" :description="t('tools.parse.empty')" :image-size="72" />
    </div>
    <ExplainFrameDialog
      v-if="aiAvailable"
      v-model="explainOpen"
      :frame="explainFrame"
      :version="sent === explainFrame ? result?.version : null"
      :secret="key.trim() || null"
    />
  </div>
</template>

<style scoped lang="scss">
.parse__top {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 260px;
  gap: 16px;
  align-items: start;
}

.parse__ops {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-top: 10px;

  .el-button {
    margin: 0;
  }
}

.parse__key {
  width: 280px;
}

.parse__hint {
  font-size: 12.5px;
}

.parse__samples {
  padding: 10px 12px;
  line-height: 2;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--eh-border);
  border-radius: 6px;
}

.parse__samples-title {
  font-size: 12.5px;
}

.parse__alert {
  margin-top: 10px;
}

.parse__table {
  margin-top: 10px;
}

.section-t {
  margin: 16px 0 8px;
  font-weight: 600;
}

.verdicts {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.verdict {
  display: flex;
  gap: 10px;
  align-items: center;
  min-width: 180px;
  padding: 10px 14px;
  border: 1px solid var(--eh-border);
  border-radius: 6px;

  &__k {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }

  &__v {
    font-size: 13px;
    font-weight: 600;
  }
}

.break {
  word-break: break-all;
}

.mono-input :deep(textarea),
.mono-input :deep(input) {
  font-family: var(--eh-mono);
  font-size: 12.5px;
}

@media (max-width: 900px) {
  .parse__top {
    grid-template-columns: 1fr;
  }
}
</style>
