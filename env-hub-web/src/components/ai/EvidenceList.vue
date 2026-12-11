<script setup lang="ts">
import { prettyJson } from '@/utils/format'

/** 文字，或带 message / text 的对象 */
type Evidence = string | Record<string, unknown>

/** 证据 / 原因列表：文字直接显示，对象有 message / text 字段就取它，否则按 JSON 显示 */
defineProps<{ items: Evidence[] | null | undefined }>()

function textOf(e: Evidence): { text: string; mono: boolean } {
  if (typeof e === 'string') return { text: e, mono: false }
  const msg = e.message ?? e.text ?? e.description
  if (typeof msg === 'string') return { text: msg, mono: false }
  return { text: prettyJson(e), mono: true }
}
</script>

<template>
  <ul v-if="items?.length" class="evidence">
    <li v-for="(e, i) in items" :key="i">
      <pre v-if="textOf(e).mono" class="code-block">{{ textOf(e).text }}</pre>
      <span v-else>{{ textOf(e).text }}</span>
    </li>
  </ul>
</template>

<style scoped>
.evidence {
  padding-left: 18px;
  margin: 4px 0;
  font-size: 13px;
  line-height: 1.7;
}

.evidence .code-block {
  margin: 2px 0;
  font-size: 12px;
}
</style>
