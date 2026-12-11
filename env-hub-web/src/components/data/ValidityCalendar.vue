<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFactorStore } from '@/stores/factor'
import type { ValidityDay, ValidityHour } from '@/types/data'
import { VALIDITY_COLOR } from '@/utils/data'

/**
 * 数据完整性日历：一行一天、一列一小时。缺数格子可以点选，也可以按住鼠标拖一个矩形框选
 * （从已选的格子开始拖就是取消选择）。选中的键是 `日期|小时`。
 */
const props = withDefaults(defineProps<{ days: ValidityDay[]; selectable?: boolean }>(), {
  selectable: false,
})
const selected = defineModel<string[]>('selected', { default: () => [] })
const { t } = useI18n()
const factors = useFactorStore()

const HOURS = Array.from({ length: 24 }, (_, h) => h)
const keyOf = (date: string, hour: number) => `${date}|${hour}`
const selectedSet = computed(() => new Set(selected.value))

const hourOf = (day: ValidityDay, h: number): ValidityHour | undefined => day.hours.find((x) => x.hour === h)

const canPick = (day: ValidityDay, h: number) => props.selectable && hourOf(day, h)?.status === 'MISSING'

// ---------------- 框选 ----------------
const dragStart = ref<{ row: number; col: number; remove: boolean } | null>(null)
const dragEnd = ref<{ row: number; col: number } | null>(null)

const inDrag = (row: number, col: number) => {
  const s = dragStart.value
  const e = dragEnd.value
  if (!s || !e) return false
  return (
    row >= Math.min(s.row, e.row) &&
    row <= Math.max(s.row, e.row) &&
    col >= Math.min(s.col, e.col) &&
    col <= Math.max(s.col, e.col)
  )
}

function onDown(row: number, col: number, ev: MouseEvent) {
  if (!props.selectable || ev.button !== 0) return
  const day = props.days[row]
  const remove = !!day && selectedSet.value.has(keyOf(day.date, col))
  dragStart.value = { row, col, remove }
  dragEnd.value = { row, col }
  window.addEventListener('mouseup', onUp, { once: true })
}

function onEnter(row: number, col: number) {
  if (dragStart.value) dragEnd.value = { row, col }
}

function onUp() {
  const s = dragStart.value
  if (s && dragEnd.value) {
    const next = new Set(selected.value)
    props.days.forEach((day, row) => {
      HOURS.forEach((h) => {
        if (!inDrag(row, h) || !canPick(day, h)) return
        const k = keyOf(day.date, h)
        if (s.remove) next.delete(k)
        else next.add(k)
      })
    })
    selected.value = [...next]
  }
  dragStart.value = null
  dragEnd.value = null
}

onBeforeUnmount(() => window.removeEventListener('mouseup', onUp))

const names = (codes: string[]) => codes.map((c) => factors.nameOf(c) || c).join(', ')

function title(day: ValidityDay, h: number): string {
  const x = hourOf(day, h)
  const head = `${day.date} ${String(h).padStart(2, '0')}:00 ${t(`monitor.validity.status.${x?.status ?? 'PENDING'}`)}`
  if (!x) return head
  const parts = [head]
  if (x.missingFactors?.length)
    parts.push(t('monitor.validity.missingFactors', { list: names(x.missingFactors) }))
  if (x.invalidFactors?.length)
    parts.push(t('monitor.validity.invalidFactors', { list: names(x.invalidFactors) }))
  if (canPick(day, h)) parts.push(t('monitor.validity.pickHint'))
  return parts.join('\n')
}

const cellStyle = (day: ValidityDay, h: number) => {
  const st = hourOf(day, h)?.status ?? 'PENDING'
  return { background: VALIDITY_COLOR[st] }
}
</script>

<template>
  <div class="vcal" :class="{ selectable }">
    <div class="vcal-row vcal-head">
      <div class="vcal-label" />
      <div v-for="h in HOURS" :key="h" class="vcal-h">{{ String(h).padStart(2, '0') }}</div>
    </div>
    <div v-for="(day, row) in days" :key="day.date" class="vcal-row">
      <div class="vcal-label mono">{{ day.date.slice(5) }}</div>
      <div
        v-for="h in HOURS"
        :key="h"
        :class="[
          'vcal-cell',
          `st-${hourOf(day, h)?.status ?? 'PENDING'}`,
          {
            pick: canPick(day, h),
            sel: selectedSet.has(`${day.date}|${h}`),
            drag: dragStart && inDrag(row, h) && canPick(day, h),
          },
        ]"
        :style="cellStyle(day, h)"
        :title="title(day, h)"
        @mousedown.prevent="onDown(row, h, $event)"
        @mouseenter="onEnter(row, h)"
      >
        <el-icon v-if="selectedSet.has(`${day.date}|${h}`)"><Check /></el-icon>
      </div>
    </div>
    <div v-if="!days.length" class="muted vcal-empty">{{ t('common.message.noData') }}</div>
  </div>
</template>

<style scoped lang="scss">
.vcal {
  user-select: none;
}

.vcal-row {
  display: grid;
  grid-template-columns: 52px repeat(24, minmax(0, 1fr));
  gap: 3px;
  margin-bottom: 3px;
}

.vcal-head {
  margin-bottom: 4px;
}

.vcal-h {
  font-family: var(--eh-mono);
  font-size: 10.5px;
  color: var(--el-text-color-secondary);
  text-align: center;
}

.vcal-label {
  display: flex;
  align-items: center;
  font-size: 11.5px;
  color: var(--el-text-color-secondary);
}

.vcal-cell {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 22px;
  font-size: 12px;
  color: #fff;
  border-radius: 3px;
}

.vcal-cell.st-PENDING {
  border: 1px solid var(--el-border-color-lighter);
}

.selectable .vcal-cell.pick {
  cursor: pointer;
}

.vcal-cell.pick:hover,
.vcal-cell.drag {
  outline: 2px solid var(--el-color-primary-light-5);
}

.vcal-cell.sel {
  outline: 2px solid var(--el-text-color-primary);
  outline-offset: -1px;
}

.vcal-empty {
  padding: 24px 0;
  text-align: center;
}
</style>
