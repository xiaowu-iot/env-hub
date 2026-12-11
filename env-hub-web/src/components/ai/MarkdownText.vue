<script setup lang="ts">
import { computed } from 'vue'
import { renderMarkdown } from '@/utils/markdown'

const props = defineProps<{ text: string | null | undefined }>()
// renderMarkdown 先转义全部 HTML，再生成有限的几种标签，可以安全地 v-html
const html = computed(() => renderMarkdown(props.text))
</script>

<template>
  <!-- eslint-disable-next-line vue/no-v-html -->
  <div class="md" v-html="html" />
</template>

<style scoped lang="scss">
.md {
  font-size: 13.5px;
  line-height: 1.7;
  word-break: break-word;

  :deep(p) {
    margin: 0 0 6px;
  }

  :deep(h3),
  :deep(h4),
  :deep(h5) {
    margin: 10px 0 6px;
    font-size: 14px;
  }

  :deep(ul),
  :deep(ol) {
    padding-left: 20px;
    margin: 4px 0 8px;
  }

  :deep(code) {
    padding: 1px 4px;
    font-family: var(--eh-mono);
    font-size: 12.5px;
    background: var(--el-fill-color);
    border-radius: 3px;
  }

  :deep(pre) {
    padding: 8px 10px;
    overflow: auto;
    background: var(--el-fill-color-light);
    border-radius: 4px;

    code {
      padding: 0;
      background: none;
    }
  }

  :deep(table) {
    margin: 6px 0;
    border-collapse: collapse;

    th,
    td {
      padding: 4px 8px;
      border: 1px solid var(--eh-border);
    }
  }
}
</style>
