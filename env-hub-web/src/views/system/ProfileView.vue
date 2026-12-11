<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, reactive, ref } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { authApi } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { passwordMessageKey } from '@/utils/password'

const { t } = useI18n()

const auth = useAuthStore()
const formRef = ref<FormInstance>()
const saving = ref(false)
const form = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const rules = computed<FormRules>(() => ({
  oldPassword: [{ required: true, message: t('system.profile.oldPasswordRequired') }],
  newPassword: [
    { required: true, message: t('system.profile.newPasswordRequired') },
    {
      validator: (_r, v: string, cb) => {
        const key = passwordMessageKey(v ?? '')
        return key ? cb(new Error(t(key))) : cb()
      },
    },
  ],
  confirm: [
    {
      validator: (_r, v: string, cb) =>
        v === form.newPassword ? cb() : cb(new Error(t('system.profile.passwordMismatch'))),
    },
  ],
}))

async function submit() {
  if (!(await formRef.value?.validate().catch(() => false))) return
  saving.value = true
  try {
    await authApi.changePassword(form.oldPassword, form.newPassword)
    ElMessage.success(t('system.profile.passwordChanged'))
    formRef.value?.resetFields()
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="eh-page">
    <div class="eh-card">
      <h3 class="eh-card__title">{{ t('system.profile.account') }}</h3>
      <el-descriptions :column="2" border>
        <el-descriptions-item :label="t('system.field.username')">
          {{ auth.user?.username }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('system.profile.name')">
          {{ auth.user?.displayName }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('common.label.org')">{{ auth.user?.orgName }}</el-descriptions-item>
        <el-descriptions-item :label="t('system.profile.role')">
          {{ auth.user?.superAdmin ? t('system.profile.superAdmin') : t('system.profile.regularUser') }}
        </el-descriptions-item>
        <el-descriptions-item :label="t('system.profile.permissions')" :span="2">
          <el-tag v-for="p in auth.user?.permissions" :key="p" size="small" class="perm">{{ p }}</el-tag>
        </el-descriptions-item>
      </el-descriptions>
    </div>
    <div class="eh-card">
      <h3 class="eh-card__title">{{ t('system.profile.changePassword') }}</h3>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="160px" style="max-width: 520px">
        <el-form-item :label="t('system.profile.oldPassword')" prop="oldPassword">
          <el-input
            v-model="form.oldPassword"
            type="password"
            show-password
            autocomplete="current-password"
          />
        </el-form-item>
        <el-form-item :label="t('system.profile.newPassword')" prop="newPassword">
          <el-input v-model="form.newPassword" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item :label="t('system.profile.confirmPassword')" prop="confirm">
          <el-input v-model="form.confirm" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="submit">
            {{ t('common.action.save') }}
          </el-button>
        </el-form-item>
      </el-form>
    </div>
  </div>
</template>

<style scoped>
.perm {
  margin: 2px 4px 2px 0;
}
</style>
