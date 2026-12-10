<script setup lang="ts">
import type { TableState } from '@/composables/useTable'

defineProps<{ table: TableState; sizes?: number[] }>()
</script>

<template>
  <div class="eh-pagination">
    <el-pagination
      background
      layout="total, sizes, prev, pager, next, jumper"
      :total="table.total"
      :current-page="table.page"
      :page-size="table.size"
      :page-sizes="sizes ?? [20, 50, 100, 200]"
      @current-change="table.onPageChange"
      @size-change="table.onSizeChange"
    />
  </div>
</template>
