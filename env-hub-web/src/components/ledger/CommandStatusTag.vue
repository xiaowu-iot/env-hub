<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { CommandStatus } from '@/types/ledger'

const props = defineProps<{ status?: CommandStatus | null }>()
const { t, te } = useI18n()

const TYPES: Record<CommandStatus, 'primary' | 'success' | 'warning' | 'danger' | 'info'> = {
  SENT: 'info',
  ACCEPTED: 'primary',
  RECEIVING: 'primary',
  SUCCESS: 'success',
  NO_DATA: 'warning',
  REJECTED: 'danger',
  FAILED: 'danger',
  TIMEOUT: 'danger',
  ERROR: 'danger',
}

const label = computed(() =>
  props.status && te(`ledger.command.status.${props.status}`)
    ? t(`ledger.command.status.${props.status}`)
    : (props.status ?? '—'),
)
</script>

<template>
  <el-tag v-if="status" :type="TYPES[status] ?? 'info'" size="small" disable-transitions>{{ label }}</el-tag>
  <span v-else class="muted">—</span>
</template>
