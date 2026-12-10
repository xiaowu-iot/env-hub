<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed } from 'vue'
import { prettyJson } from '@/utils/format'

const { t } = useI18n()

const props = defineProps<{ value: unknown; maxHeight?: string }>()
const text = computed(() => prettyJson(props.value))
</script>

<template>
  <pre class="code-block" :style="{ maxHeight: maxHeight ?? '360px' }">{{
    text || t('ledger.widget.empty')
  }}</pre>
</template>
