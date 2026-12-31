<template>
  <div class="rp-login-page">
    <div class="rp-login-card">
      <div class="rp-login-brand">RepoPilot</div>
      <div class="rp-login-sub">研发故障闭环平台 · 登录</div>
      <el-alert
        v-if="error"
        type="error"
        show-icon
        :closable="false"
        :title="error"
        style="margin-bottom: 12px"
      />
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名">
          <el-input
            v-model="username"
            autocomplete="username"
            placeholder="输入用户名"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="password"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="输入密码"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button type="primary" :loading="submitting" style="width: 100%" @click="submit">
          登录
        </el-button>
      </el-form>
      <div class="rp-login-hint">
        账号由管理员创建；首次部署可通过环境变量创建初始管理员（见 README）。
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '../api/auth'
import { setCurrentUser } from '../stores/auth'
import { errorText } from '../utils/format'

const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const submitting = ref(false)
const error = ref('')

async function submit(): Promise<void> {
  if (submitting.value) return
  if (!username.value.trim() || !password.value) {
    error.value = '请输入用户名和密码'
    return
  }
  submitting.value = true
  error.value = ''
  try {
    const user = await login(username.value.trim(), password.value)
    setCurrentUser(user)
    ElMessage.success(`欢迎，${user.username}`)
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
    const target = redirect.startsWith('/') && !redirect.startsWith('/login') ? redirect : '/'
    await router.replace(target)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.rp-login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--rp-bg);
  padding: 24px;
}
.rp-login-card {
  width: 100%;
  max-width: 380px;
  padding: 28px 28px 20px;
  background: var(--rp-surface);
  border: 1px solid var(--rp-border);
  border-radius: var(--rp-radius-sm);
}
.rp-login-brand {
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--rp-text);
}
.rp-login-sub {
  margin: 4px 0 20px;
  font-size: 12px;
  color: var(--rp-text-muted);
}
.rp-login-hint {
  margin-top: 14px;
  font-size: 11px;
  color: var(--rp-text-muted);
  line-height: 1.6;
}
</style>
