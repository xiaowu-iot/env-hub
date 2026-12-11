<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { currentLocale } from '@/locales'
import { appBase, backendUrl } from '@/utils/url'

/**
 * 开放接口文档：读后端接口文档里 `open` 分组（没有这个分组就从全量文档里挑 /open/ 开头的接口），
 * 按标签列出方法、路径、说明和参数；后端文档读不到时显示内置的接口清单。
 * 上面是调用方式（地址前缀、令牌请求头、两级权限）和 Swagger UI 链接。
 */
const { t } = useI18n()

interface Param {
  name: string
  in: string
  required: boolean
  type: string
  description: string
}

interface Operation {
  method: string
  path: string
  summary: string
  description: string
  tag: string
  params: Param[]
  body: string | null
  command: boolean
}

interface OpenApiDoc {
  paths?: Record<string, Record<string, RawOperation>>
  components?: { schemas?: Record<string, unknown> }
}

interface RawOperation {
  tags?: string[]
  summary?: string
  description?: string
  parameters?: RawParam[]
  requestBody?: { content?: Record<string, { schema?: RawSchema }> }
}

interface RawParam {
  name: string
  in: string
  required?: boolean
  description?: string
  schema?: RawSchema
}

interface RawSchema {
  type?: string
  format?: string
  $ref?: string
  items?: RawSchema
  enum?: unknown[]
}

const METHODS = ['get', 'post', 'put', 'delete', 'patch']

const loading = ref(true)
const operations = shallowRef<Operation[]>([])
const fromBackend = ref(false)
const keyword = ref('')

const baseUrl = computed(() => `${window.location.origin}${appBase()}open/v1`)
const swaggerUrl = backendUrl('swagger-ui.html')
const docUrl = ref(backendUrl('v3/api-docs/open'))

function schemaText(s: RawSchema | undefined): string {
  if (!s) return ''
  if (s.$ref) return s.$ref.split('/').pop() ?? ''
  if (s.type === 'array') return `${schemaText(s.items)}[]`
  if (s.enum?.length) return s.enum.join(' / ')
  return s.format ? `${s.type ?? ''}(${s.format})` : (s.type ?? '')
}

function parse(doc: OpenApiDoc, onlyOpen: boolean): Operation[] {
  const out: Operation[] = []
  for (const [path, item] of Object.entries(doc.paths ?? {})) {
    if (onlyOpen && !path.startsWith('/open/')) continue
    for (const m of METHODS) {
      const op = item[m]
      if (!op) continue
      const body = op.requestBody?.content ? Object.values(op.requestBody.content)[0]?.schema : undefined
      out.push({
        method: m.toUpperCase(),
        path,
        summary: op.summary ?? '',
        description: op.description ?? '',
        tag: op.tags?.[0] ?? '',
        params: (op.parameters ?? []).map((p) => ({
          name: p.name,
          in: p.in,
          required: !!p.required,
          type: schemaText(p.schema),
          description: p.description ?? '',
        })),
        body: body ? schemaText(body) : null,
        command: path.includes('/commands') && m !== 'get',
      })
    }
  }
  return out.sort(
    (a, b) => a.path.localeCompare(b.path) || METHODS.indexOf(a.method) - METHODS.indexOf(b.method),
  )
}

async function fetchDoc(url: string): Promise<OpenApiDoc | null> {
  try {
    const resp = await fetch(url, {
      headers: { Accept: 'application/json', 'Accept-Language': currentLocale() },
    })
    if (!resp.ok) return null
    const doc = (await resp.json()) as OpenApiDoc
    return doc && typeof doc === 'object' && doc.paths ? doc : null
  } catch {
    return null
  }
}

/** 后端文档读不到时的内置清单 */
function builtin(): Operation[] {
  const p = (name: string, type: string, required = false, inn = 'query'): Param => ({
    name,
    in: inn,
    required,
    type,
    description: t(`integration.doc.param.${name}`),
  })
  const op = (
    method: string,
    path: string,
    key: string,
    params: Param[] = [],
    body: string | null = null,
  ) => ({
    method,
    path,
    summary: t(`integration.doc.op.${key}`),
    description: '',
    tag: '',
    params,
    body,
    command: path.includes('/commands') && method !== 'GET',
  })
  const page = [p('page', 'integer'), p('size', 'integer')]
  return [
    op('GET', '/open/v1/sites', 'sites', page),
    op('GET', '/open/v1/daus', 'daus', [p('siteId', 'integer'), ...page]),
    op('GET', '/open/v1/data/latest', 'latest', [p('siteIds', 'integer[]')]),
    op('GET', '/open/v1/data/{period}', 'data', [
      p('period', 'rtd / minute / hour / day', true, 'path'),
      p('siteId', 'integer', true),
      p('factorCodes', 'string[]'),
      p('begin', 'string(date-time)', true),
      p('end', 'string(date-time)', true),
      ...page,
    ]),
    op('GET', '/open/v1/alarms', 'alarms', [
      p('status', 'OPEN / ACKED / CLOSED'),
      p('begin', 'string(date-time)'),
      p('end', 'string(date-time)'),
      ...page,
    ]),
    op('GET', '/open/v1/validity', 'validity', [p('siteId', 'integer', true), p('month', 'yyyy-MM', true)]),
    op('POST', '/open/v1/commands', 'sendCommand', [], '{ mn | dauId, cn, params }'),
    op('GET', '/open/v1/commands/{id}', 'command', [p('id', 'integer', true, 'path')]),
  ]
}

async function load() {
  loading.value = true
  let doc = await fetchDoc(docUrl.value)
  let onlyOpen = false
  if (!doc) {
    doc = await fetchDoc(backendUrl('v3/api-docs'))
    if (doc) docUrl.value = backendUrl('v3/api-docs')
    onlyOpen = true
  }
  const ops = doc ? parse(doc, onlyOpen) : []
  fromBackend.value = ops.length > 0
  operations.value = ops.length ? ops : builtin()
  loading.value = false
}

const groups = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  const list = k
    ? operations.value.filter((o) => o.path.toLowerCase().includes(k) || o.summary.toLowerCase().includes(k))
    : operations.value
  const map = new Map<string, Operation[]>()
  for (const o of list) {
    const key = o.tag || t('integration.doc.untagged')
    map.set(key, [...(map.get(key) ?? []), o])
  }
  return [...map].map(([tag, ops]) => ({ tag, ops }))
})

const METHOD_TAG: Record<string, 'success' | 'primary' | 'warning' | 'danger' | 'info'> = {
  GET: 'success',
  POST: 'primary',
  PUT: 'warning',
  DELETE: 'danger',
}

const curlExample = computed(
  () => `curl -H "Authorization: Bearer eho_xxxxxxxx" "${baseUrl.value}/sites?page=1&size=20"`,
)

function copy(text: string) {
  void navigator.clipboard?.writeText(text)
  ElMessage.success(t('common.message.copied'))
}

onMounted(() => void load())
</script>

<template>
  <div class="doc">
    <div class="doc__intro">
      <el-descriptions :column="1" border size="small">
        <el-descriptions-item :label="t('integration.doc.baseUrl')">
          <span class="mono">{{ baseUrl }}</span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('integration.doc.auth')">
          <span class="mono">Authorization: Bearer eho_…</span>
          <span class="muted">{{ t('integration.doc.authAlt') }}</span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('integration.doc.scopes')">
          {{ t('integration.doc.scopesText') }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('integration.doc.example')">
          <span class="mono doc__curl">{{ curlExample }}</span>
          <el-button link type="primary" @click="copy(curlExample)">{{ t('common.action.copy') }}</el-button>
        </el-descriptions-item>
      </el-descriptions>
      <div class="doc__links">
        <a :href="swaggerUrl" target="_blank" rel="noopener">
          <el-button>
            <el-icon><Document /></el-icon>
            Swagger UI
          </el-button>
        </a>
        <a v-if="fromBackend" :href="docUrl" target="_blank" rel="noopener">
          <el-button>OpenAPI JSON</el-button>
        </a>
        <span class="muted doc__hint">{{ t('integration.doc.swaggerHint') }}</span>
      </div>
    </div>

    <div class="eh-toolbar">
      <div class="eh-toolbar__left">
        <el-input
          v-model="keyword"
          :placeholder="t('integration.doc.searchPh')"
          clearable
          style="width: 260px"
        />
      </div>
      <span class="muted">
        {{ fromBackend ? t('integration.doc.fromBackend') : t('integration.doc.builtin') }}
      </span>
    </div>

    <div v-loading="loading" class="doc__list">
      <template v-for="g in groups" :key="g.tag">
        <h4 class="doc__tag">{{ g.tag }}</h4>
        <el-collapse>
          <el-collapse-item v-for="o in g.ops" :key="o.method + o.path" :name="o.method + o.path">
            <template #title>
              <span class="doc__op">
                <el-tag :type="METHOD_TAG[o.method] ?? 'info'" size="small" effect="dark" class="doc__method">
                  {{ o.method }}
                </el-tag>
                <span class="mono">{{ o.path }}</span>
                <span class="muted doc__summary">{{ o.summary }}</span>
                <el-tag v-if="o.command" type="warning" size="small" effect="plain">
                  {{ t('integration.doc.commandOnly') }}
                </el-tag>
              </span>
            </template>
            <p v-if="o.description" class="doc__desc">{{ o.description }}</p>
            <el-table v-if="o.params.length" :data="o.params" size="small" border>
              <el-table-column :label="t('integration.doc.paramName')" width="150">
                <template #default="{ row }">
                  <span class="mono">{{ row.name }}</span>
                  <span v-if="row.required" class="text-danger">*</span>
                </template>
              </el-table-column>
              <el-table-column :label="t('integration.doc.paramIn')" width="80" prop="in" />
              <el-table-column :label="t('integration.doc.paramType')" width="200">
                <template #default="{ row }">
                  <span class="mono">{{ row.type }}</span>
                </template>
              </el-table-column>
              <el-table-column :label="t('integration.doc.paramDesc')" min-width="200" prop="description" />
            </el-table>
            <div v-if="o.body" class="doc__body">
              {{ t('integration.doc.body') }}
              <span class="mono">{{ o.body }}</span>
            </div>
            <div v-if="!o.params.length && !o.body" class="muted">{{ t('integration.doc.noParams') }}</div>
          </el-collapse-item>
        </el-collapse>
      </template>
      <el-empty
        v-if="!loading && !groups.length"
        :description="t('common.message.noData')"
        :image-size="60"
      />
    </div>
  </div>
</template>

<style scoped lang="scss">
.doc__intro {
  margin-bottom: 14px;
}

.doc__links {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-top: 10px;

  .el-icon {
    margin-right: 4px;
  }
}

.doc__hint {
  font-size: 12px;
}

.doc__curl {
  margin-right: 8px;
  font-size: 12px;
  word-break: break-all;
}

.doc__tag {
  margin: 16px 0 6px;
  font-size: 13.5px;
}

.doc__op {
  display: flex;
  gap: 8px;
  align-items: center;
  min-width: 0;
}

.doc__method {
  min-width: 56px;
  text-align: center;
}

.doc__summary {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc__desc {
  margin: 0 0 8px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.doc__body {
  margin-top: 8px;
}
</style>
