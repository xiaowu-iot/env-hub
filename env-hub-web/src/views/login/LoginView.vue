<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useTabsStore } from '@/stores/tabs'
import { useAppStore } from '@/stores/app'
import AppLogo from '@/components/common/AppLogo.vue'

const { t } = useI18n()

const auth = useAuthStore()
const tabs = useTabsStore()
const app = useAppStore()
const route = useRoute()
const router = useRouter()

const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const error = ref('')
const rules = computed<FormRules>(() => ({
  username: [{ required: true, message: t('auth.usernameRequired'), trigger: 'blur' }],
  password: [{ required: true, message: t('auth.passwordRequired'), trigger: 'blur' }],
}))

async function submit() {
  if (!(await formRef.value?.validate().catch(() => false))) return
  loading.value = true
  error.value = ''
  try {
    const previous = auth.user?.username
    await auth.login(form.username.trim(), form.password)
    // 换了账号：上一个账号打开的标签页不一定有权限
    if (previous && previous !== auth.user?.username) tabs.reset()
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/dashboard'
    await router.replace(redirect.startsWith('/') && !redirect.startsWith('//') ? redirect : '/dashboard')
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : t('auth.loginFailed')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login">
    <LanguageSwitch class="login__lang" />
    <div class="login__aside">
      <div class="login__brand">
        <AppLogo :size="40" />
        <span>env-hub</span>
      </div>
      <h1>{{ t('auth.headline') }}</h1>
      <p>{{ t('auth.intro') }}</p>
      <ul>
        <li>{{ t('auth.point1') }}</li>
        <li>{{ t('auth.point2') }}</li>
        <li>{{ t('auth.point3') }}</li>
        <li>{{ t('auth.point4') }}</li>
      </ul>
    </div>
    <div class="login__main">
      <el-button text class="login__theme" @click="app.toggleTheme()">
        <el-icon :size="18">
          <Sunny v-if="app.theme === 'dark'" />
          <Moon v-else />
        </el-icon>
      </el-button>
      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        class="login__form"
        size="large"
        @submit.prevent="submit"
      >
        <h2>{{ t('auth.signIn') }}</h2>
        <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" class="login__error" />
        <el-form-item prop="username">
          <el-input
            v-model="form.username"
            :placeholder="t('auth.username')"
            autocomplete="username"
            autofocus
          >
            <template #prefix>
              <el-icon><User /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item prop="password">
          <el-input
            v-model="form.password"
            type="password"
            :placeholder="t('auth.password')"
            autocomplete="current-password"
            show-password
            @keyup.enter="submit"
          >
            <template #prefix>
              <el-icon><Lock /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-button type="primary" native-type="submit" :loading="loading" class="login__submit">
          {{ t('auth.signIn') }}
        </el-button>
        <p class="login__tip muted">{{ t('auth.lockTip') }}</p>
      </el-form>
    </div>
  </div>
</template>

<style scoped lang="scss">
.login {
  position: relative;
  display: flex;
  height: 100%;
  background: var(--eh-page-bg);

  &__lang {
    position: absolute;
    top: 16px;
    right: 20px;
    z-index: 1;
  }

  &__aside {
    display: flex;
    flex: 0 0 44%;
    flex-direction: column;
    justify-content: center;
    padding: 0 64px;
    color: #e6edf6;
    background: linear-gradient(160deg, #0f1a2b 0%, #12233d 100%);

    h1 {
      margin: 28px 0 12px;
      font-size: 30px;
      font-weight: 600;
    }

    p {
      margin: 0 0 28px;
      line-height: 1.7;
      color: rgba(230, 237, 246, 0.75);
    }

    ul {
      padding-left: 18px;
      margin: 0;
      line-height: 2.1;
      color: rgba(230, 237, 246, 0.85);
    }
  }

  &__brand {
    display: flex;
    gap: 12px;
    align-items: center;
    font-size: 22px;
    font-weight: 600;
  }

  &__main {
    position: relative;
    display: flex;
    flex: 1;
    align-items: center;
    justify-content: center;
  }

  &__theme {
    position: absolute;
    top: 16px;
    right: 16px;
  }

  &__form {
    width: 360px;
    padding: 36px 32px 24px;
    background: var(--eh-panel-bg);
    border: 1px solid var(--eh-border);
    border-radius: 8px;

    h2 {
      margin: 0 0 24px;
      font-size: 22px;
      font-weight: 600;
    }
  }

  &__error {
    margin-bottom: 16px;
  }

  &__submit {
    width: 100%;
    margin-top: 6px;
  }

  &__tip {
    margin: 14px 0 0;
    font-size: 12px;
    text-align: center;
  }
}

@media (max-width: 900px) {
  .login__aside {
    display: none;
  }
}
</style>
