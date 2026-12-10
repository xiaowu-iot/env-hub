<script setup lang="ts">
defineProps<{ size?: number }>()
</script>

<template>
  <svg :width="size ?? 26" :height="size ?? 26" viewBox="0 0 32 32" aria-hidden="true">
    <rect width="32" height="32" rx="7" fill="#0f9d76" />
    <path d="M9 23c0-7.5 5-12.5 14-13-0.6 8.8-5.6 13.6-13.1 13.6" fill="#fff" />
    <path
      d="M10 23c2.6-3.4 5.6-6 9-8"
      stroke="#0f9d76"
      stroke-width="1.4"
      fill="none"
      stroke-linecap="round"
    />
    <path
      d="M21.5 20.5a4 4 0 0 1 2.5 2.5M21 17.6a7 7 0 0 1 5.4 5.4"
      stroke="#fff"
      stroke-width="1.5"
      fill="none"
      stroke-linecap="round"
    />
  </svg>
</template>
