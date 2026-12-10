<template>
  <div class="eh-page">
    <el-result icon="error" :title="$t('error.forbidden.title')" :sub-title="$t('error.forbidden.subTitle')">
      <template #extra>
        <el-button type="primary" @click="$router.push('/dashboard')">{{ $t('error.backHome') }}</el-button>
      </template>
    </el-result>
  </div>
</template>
