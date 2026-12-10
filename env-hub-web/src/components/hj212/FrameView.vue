<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'
import {
  formatHjTime,
  hasMaskedSecret,
  isMaskedValue,
  maskSecret,
  parseFrame,
  type CpItem,
} from '@/utils/hj212'

/**
 * 报文逐段显示：包头、长度、QN / ST / CN / PW / MN / Flag、CP 各字段、CRC、包尾分色；
 * `detail` 时下面再列逐段解释和校验结果（报文监视、报文工具共用）。
 *
 * 2025 加密报文后端给的是解密后的明文，链路上的长度和 CRC 按密文算，这时本地不再核对长度和 CRC，
 * 以后端给的 `crcOk` 为准。
 */
const props = defineProps<{
  frame: string
  /** 后端已解密（链路上是密文） */
  decrypted?: boolean
  /** 后端解不开的密文（密钥不同步）：CP 里是十六进制密文，不逐字段解析 */
  decryptFailed?: boolean
  /** 后端的 CRC 校验结果 */
  crcOk?: boolean
  /** 显示逐段解释表 */
  detail?: boolean
  /** 报文来自接入层：拆包时已去掉包尾，没有包尾不算错 */
  stripped?: boolean
}>()

const { t, te } = useI18n()
const factors = useFactorStore()
onMounted(() => void factors.load('2025'))
const p = computed(() => parseFrame(props.frame))

const HEADER_CLASS: Record<string, string> = {
  QN: 'qn',
  ST: 'st',
  CN: 'cn',
  PW: 'pw',
  MN: 'mn',
  Flag: 'flag',
  PNUM: 'pkt',
  PNO: 'pkt',
  RF: 'pkt',
}

const FACTOR_FIELD = /^([a-zA-Z][0-9a-zA-Z]{5}|L[0-9A-Za-z]{1,3})-([A-Za-z]+)$/
const TIME_KEYS = new Set(['DataTime', 'BeginTime', 'EndTime', 'SystemTime', 'RestartTime', 'SKCreateTime'])

// 后端打过码（访问密码、新密钥、新密码）：数据段和链路上的不一样，本地算的长度和 CRC 不作数
const masked = computed(() => hasMaskedSecret(props.frame))

// 解密过的、解不开的密文、打过码的：本地算不了 CRC，以接入层的结果为准
const crcPassed = computed(() =>
  props.decrypted || props.decryptFailed || masked.value ? props.crcOk !== false : p.value.crcOk,
)

function segName(key: string): string {
  return te(`hj212.seg.${key}`) ? t(`hj212.seg.${key}`) : key
}

function headerMeaning(key: string, value: string): string {
  switch (key) {
    case 'QN':
      return formatHjTime(value)
    case 'ST':
      return te(`hj212.st.${value}`) ? t(`hj212.st.${value}`) : t('hj212.detail.unknownSt')
    case 'CN':
      return te(`hj212.cn.${value}`) ? t(`hj212.cn.${value}`) : t('hj212.detail.unknownCn')
    case 'PW':
      return isMaskedValue(value) ? t('hj212.detail.pwMasked') : t('hj212.detail.pw')
    case 'MN':
      return value.length === 0 ? t('hj212.detail.mnEmpty') : t('hj212.detail.mnLength', { n: value.length })
    case 'PNUM':
      return t('hj212.detail.pnum', { n: value })
    case 'PNO':
      return t('hj212.detail.pno', { n: value })
    case 'RF':
      return value === '1' ? t('hj212.detail.rf') : ''
    default:
      return ''
  }
}

function headerTitle(key: string, value: string): string {
  return `${segName(key)} ${headerMeaning(key, value)}`.trim()
}

function headerOk(key: string, value: string): boolean | null {
  switch (key) {
    case 'QN':
      return /^\d{17}$/.test(value)
    case 'ST':
      return te(`hj212.st.${value}`)
    case 'CN':
      return te(`hj212.cn.${value}`)
    case 'MN':
      return value.length === 0 || value.length === 24 || value.length === 14
    default:
      return null
  }
}

function itemMeaning(item: CpItem): string {
  const m = FACTOR_FIELD.exec(item.key)
  if (m && m[1] && m[2]) {
    const name = factors.nameOf(m[1]) || m[1]
    const field = te(`hj212.field.${m[2]}`) ? t(`hj212.field.${m[2]}`) : m[2]
    const flag =
      m[2] === 'Flag' && te(`hj212.dataFlag.${item.value}`) ? ` ${t(`hj212.dataFlag.${item.value}`)}` : ''
    return `${name} · ${field}${flag}`
  }
  const param = te(`hj212.param.${item.key}`) ? t(`hj212.param.${item.key}`) : ''
  return TIME_KEYS.has(item.key) ? `${param} ${formatHjTime(item.value)}`.trim() : param
}

const flagBits = computed(() => (p.value.flag == null ? '' : p.value.flag.toString(2).padStart(8, '0')))
const cpItems = computed(() => p.value.cpGroups.flat())
const tailText = computed(() => (p.value.tail === 'crlf' ? '\\r\\n' : p.value.tail === 'lf' ? '\\n' : ''))

interface Segment {
  text: string
  cls?: string
  title?: string
}

/** 一行内的分色片段：逐个 span 拼起来，中间不能有模板空白 */
const inline = computed<Segment[]>(() => {
  const f = p.value
  const out: Segment[] = [
    { text: '##', cls: 'seg seg-head', title: segName('head') },
    { text: f.lenDecl, cls: 'seg seg-len', title: segName('len') },
  ]
  for (const [k, v] of f.fields) {
    out.push({ text: `${k}=${v}`, cls: `seg seg-${HEADER_CLASS[k] ?? 'other'}`, title: headerTitle(k, v) })
    out.push({ text: ';' })
  }
  if (f.hasCp && f.cpOk) {
    out.push({ text: 'CP=&&', cls: 'seg seg-cp', title: segName('CP') })
    f.cpGroups.forEach((group, gi) => {
      group.forEach((item, ii) => {
        out.push({ text: item.key, cls: 'seg-cpk', title: itemMeaning(item) })
        out.push({ text: '=' })
        out.push({ text: maskSecret(item.key, item.value), cls: 'seg-cpv' })
        if (ii < group.length - 1) out.push({ text: ',' })
      })
      if (gi < f.cpGroups.length - 1) out.push({ text: ';' })
    })
    out.push({ text: '&&', cls: 'seg seg-cp' })
  } else if (f.hasCp) {
    out.push({ text: `CP=${f.cp}`, cls: 'seg seg-cp', title: segName('CP') })
  }
  out.push({ text: f.crc, cls: `seg seg-crc${crcPassed.value ? '' : ' bad'}`, title: segName('crc') })
  if (tailText.value) out.push({ text: tailText.value, cls: 'seg seg-tail', title: segName('tail') })
  return out
})
</script>

<template>
  <div class="frame-view">
    <el-alert
      v-if="decryptFailed"
      type="warning"
      :closable="false"
      show-icon
      :title="t('hj212.detail.decryptFailed')"
      class="frame-warn"
    />
    <div v-if="p.error" class="frame-line">
      <span>{{ p.raw }}</span>
      <div class="frame-error">{{ t(`hj212.detail.${p.error}`) }}</div>
    </div>
    <div v-else class="frame-line">
      <span v-for="(s, i) in inline" :key="i" :class="s.cls" :title="s.title">{{ s.text }}</span>
    </div>

    <table v-if="detail && !p.error && !decryptFailed" class="frame-detail">
      <thead>
        <tr>
          <th style="width: 130px">{{ t('hj212.detail.segment') }}</th>
          <th style="width: 210px">{{ t('hj212.detail.raw') }}</th>
          <th>{{ t('hj212.detail.meaning') }}</th>
          <th style="width: 52px">{{ t('hj212.detail.check') }}</th>
        </tr>
      </thead>
      <tbody>
        <tr>
          <td>{{ segName('head') }}</td>
          <td class="mono">##</td>
          <td>{{ t('hj212.detail.headFixed') }}</td>
          <td class="ok">
            <el-icon color="var(--el-color-success)"><CircleCheck /></el-icon>
          </td>
        </tr>
        <tr>
          <td>{{ segName('len') }}</td>
          <td class="mono">{{ p.lenDecl }}</td>
          <td>
            <template v-if="decrypted">{{ t('hj212.detail.encryptedLen') }}</template>
            <template v-else-if="masked">{{ t('hj212.detail.maskedLen') }}</template>
            <template v-else>
              {{ t('hj212.detail.length', { decl: Number.parseInt(p.lenDecl, 10), actual: p.lenActual }) }}
            </template>
          </td>
          <td class="ok">
            <span v-if="decrypted || masked" class="muted">—</span>
            <el-icon v-else-if="p.lenOk" color="var(--el-color-success)"><CircleCheck /></el-icon>
            <el-icon v-else color="var(--el-color-danger)"><CircleClose /></el-icon>
          </td>
        </tr>
        <tr v-for="([k, v], i) in p.fields" :key="`d${i}`">
          <td>{{ segName(k) }}</td>
          <td class="mono">{{ v }}</td>
          <td>
            <template v-if="k === 'Flag' && flagBits">
              <span class="bits">
                <b v-for="(bit, bi) in flagBits.slice(0, 6)" :key="bi">{{ bit }}</b>
                <b class="bit-a">{{ flagBits[6] }}</b>
                <b class="bit-d">{{ flagBits[7] }}</b>
              </span>
              <div class="flag-lines">
                <div>
                  {{ t('hj212.detail.flagVersion', { bits: flagBits.slice(0, 6) }) }}
                  <b>{{ t(`hj212.version.${p.version}`) }}</b>
                </div>
                <div>{{ p.split ? t('hj212.detail.flagSplit') : t('hj212.detail.flagNoSplit') }}</div>
                <div>{{ p.ack ? t('hj212.detail.flagAck') : t('hj212.detail.flagNoAck') }}</div>
              </div>
            </template>
            <template v-else>{{ headerMeaning(k, v) }}</template>
          </td>
          <td class="ok">
            <template v-if="k === 'Flag'">
              <el-icon v-if="p.version !== 'unknown'" color="var(--el-color-success)">
                <CircleCheck />
              </el-icon>
              <el-icon v-else color="var(--el-color-danger)"><CircleClose /></el-icon>
            </template>
            <template v-else-if="headerOk(k, v) !== null">
              <el-icon v-if="headerOk(k, v)" color="var(--el-color-success)"><CircleCheck /></el-icon>
              <el-icon v-else color="var(--el-color-warning)"><Warning /></el-icon>
            </template>
          </td>
        </tr>
        <tr v-if="p.hasCp">
          <td>{{ segName('CP') }}</td>
          <td colspan="2">
            <table v-if="cpItems.length" class="cp-table">
              <tbody>
                <tr v-for="(item, i) in cpItems" :key="`c${i}`">
                  <td class="mono">{{ item.key }}</td>
                  <td class="mono">{{ maskSecret(item.key, item.value) }}</td>
                  <td>{{ itemMeaning(item) }}</td>
                </tr>
              </tbody>
            </table>
            <span v-else class="muted">{{ t('hj212.detail.cpEmpty') }}</span>
          </td>
          <td class="ok">
            <el-icon v-if="p.cpOk" color="var(--el-color-success)"><CircleCheck /></el-icon>
            <el-icon v-else color="var(--el-color-danger)"><CircleClose /></el-icon>
          </td>
        </tr>
        <tr>
          <td>{{ segName('crc') }}</td>
          <td class="mono">{{ p.crc }}</td>
          <td>
            <template v-if="decrypted">{{ t('hj212.detail.encryptedCrc') }}</template>
            <template v-else-if="masked">{{ t('hj212.detail.maskedCrc') }}</template>
            <template v-else>{{ t('hj212.detail.crc', { crc: p.crcCalc }) }}</template>
          </td>
          <td class="ok">
            <el-icon v-if="crcPassed" color="var(--el-color-success)"><CircleCheck /></el-icon>
            <el-icon v-else color="var(--el-color-danger)"><CircleClose /></el-icon>
          </td>
        </tr>
        <tr>
          <td>{{ segName('tail') }}</td>
          <td class="mono">{{ tailText || '—' }}</td>
          <td>
            {{
              p.tail === 'crlf'
                ? t('hj212.detail.tailOk')
                : stripped && p.tail === 'none'
                  ? t('hj212.detail.tailStripped')
                  : t('hj212.detail.tailBad')
            }}
          </td>
          <td class="ok">
            <el-icon v-if="p.tail === 'crlf'" color="var(--el-color-success)"><CircleCheck /></el-icon>
            <span v-else-if="stripped && p.tail === 'none'" class="muted">—</span>
            <el-icon v-else color="var(--el-color-warning)"><Warning /></el-icon>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped lang="scss">
.frame-warn {
  margin-bottom: 8px;
}

.frame-line {
  padding: 8px 10px;
  font-family: var(--eh-mono);
  font-size: 12.5px;
  line-height: 1.8;
  word-break: break-all;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--eh-border);
  border-radius: 4px;
}

.frame-error {
  margin-top: 4px;
  color: var(--el-color-danger);
  font-family: inherit;
}

.seg {
  padding: 0 1px;
  border-radius: 2px;
}

.seg-head {
  color: #3730a3;
  background: #e0e7ff;
}
.seg-len {
  color: #78350f;
  background: #fde68a;
}
.seg-qn {
  color: #1e40af;
  background: #dbeafe;
}
.seg-st {
  color: #155e75;
  background: #cffafe;
}
.seg-cn {
  color: #6b21a8;
  background: #f3e8ff;
}
.seg-pw {
  color: #374151;
  background: #e5e7eb;
}
.seg-mn {
  color: #9a3412;
  background: #ffedd5;
}
.seg-flag {
  color: #115e59;
  background: #ccfbf1;
}
.seg-pkt,
.seg-other {
  color: #3f6212;
  background: #ecfccb;
}
.seg-cp {
  color: #166534;
  background: #dcfce7;
}
.seg-cpk {
  color: #166534;
  font-weight: 600;
}
.seg-cpv {
  color: var(--el-text-color-primary);
}
.seg-crc {
  color: #9d174d;
  background: #fce7f3;

  &.bad {
    color: #fff;
    background: var(--el-color-danger);
  }
}
.seg-tail {
  color: #374151;
  background: #e5e7eb;
}

html.dark .seg:not(.bad) {
  filter: brightness(0.85) saturate(0.9);
}

.frame-detail {
  width: 100%;
  margin-top: 10px;
  border-collapse: collapse;
  font-size: 13px;

  th,
  td {
    padding: 6px 8px;
    text-align: left;
    vertical-align: top;
    border: 1px solid var(--eh-border);
  }

  th {
    font-weight: 600;
    background: var(--el-fill-color-light);
  }

  td.mono {
    word-break: break-all;
  }

  td.ok {
    text-align: center;
  }
}

.cp-table {
  width: 100%;
  border-collapse: collapse;

  td {
    padding: 3px 6px;
    border: none;
    border-bottom: 1px dashed var(--eh-border);
  }
}

.bits {
  display: inline-flex;
  gap: 2px;

  b {
    display: inline-block;
    width: 18px;
    font-family: var(--eh-mono);
    font-weight: 600;
    text-align: center;
    background: var(--el-fill-color);
    border-radius: 2px;
  }

  .bit-a {
    color: #fff;
    background: #d97706;
  }

  .bit-d {
    color: #fff;
    background: #2563eb;
  }
}

.flag-lines {
  margin-top: 4px;
  line-height: 1.7;
}
</style>
