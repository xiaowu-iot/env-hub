<template>
  <div class="eh-page">
    <el-result icon="warning" :title="$t('error.notFound.title')" :sub-title="$t('error.notFound.subTitle')">
      <template #extra>
        <el-button type="primary" @click="$router.push('/dashboard')">{{ $t('error.backHome') }}</el-button>
      </template>
    </el-result>
  </div>
</template>
