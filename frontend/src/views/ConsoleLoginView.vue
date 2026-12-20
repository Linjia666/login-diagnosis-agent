<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { loginConsole, ROLE_LABELS } from '../auth/consoleSession'
import { consoleErrorText } from '../api/console'

// 控制台登录页：运维人员账号（sys_user），与登录测试台里被诊断的业务账号（auth-service）完全独立
// 登录成功拿不透明会话 token，存 sessionStorage（刷新保持、关标签失效），不存 localStorage
const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const submitting = ref(false)
const errorText = ref<string | null>(null)

function redirectTarget(): string {
  const raw = route.query.redirect
  const val = Array.isArray(raw) ? raw[0] : raw
  // 只允许站内单斜杠路径，拒绝 //host 形式避免开放重定向
  if (typeof val === 'string' && val.startsWith('/') && !val.startsWith('//') && val !== '/login') return val
  return '/login-lab'
}

async function onSubmit(): Promise<void> {
  const name = username.value.trim()
  if (!name || !password.value) {
    errorText.value = '请填写用户名和密码'
    return
  }
  submitting.value = true
  errorText.value = null
  try {
    const me = await loginConsole(name, password.value)
    ElMessage.success(`欢迎，${me.username}（${ROLE_LABELS[me.role]}）`)
    password.value = ''
    await router.replace(redirectTarget())
  } catch (e) {
    // 后端对“用户不存在 / 密码错误 / 账号禁用”统一返回“用户名或密码错误”，前端原样展示
    errorText.value = consoleErrorText(e)
    password.value = ''
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  // 进入登录页时不保留上次输入的用户名；密码框自动聚焦由浏览器处理
  password.value = ''
})
</script>

<template>
  <div class="login-page">
    <el-card class="login-card" shadow="never">
      <template #header>
        <div class="login-head">
          <strong>登录故障诊断 Agent · 控制台登录</strong>
          <span class="muted small">运维人员账号（与控制台外的业务账号体系独立）</span>
        </div>
      </template>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        class="login-alert"
        :title="errorText"
      />

      <el-form label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="用户名">
          <el-input
            v-model="username"
            placeholder="请输入控制台用户名"
            autocomplete="username"
            clearable
            @keyup.enter="onSubmit"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="password"
            type="password"
            show-password
            placeholder="请输入密码"
            autocomplete="current-password"
            @keyup.enter="onSubmit"
          />
        </el-form-item>
        <el-button
          type="primary"
          class="login-btn"
          :loading="submitting"
          :disabled="submitting"
          @click="onSubmit"
        >
          {{ submitting ? '登录中…' : '登录' }}
        </el-button>
      </el-form>

      <div class="login-foot muted small">
        登录成功后会话有效期 8 小时，token 仅保存在当前标签页的 sessionStorage（关闭标签即失效）；被禁用、重置密码或修改角色后下次请求立即生效。
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: #f4f6fa;
}

.login-card {
  width: 420px;
  max-width: 100%;
}

.login-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.login-alert {
  margin-bottom: 12px;
}

.login-btn {
  width: 100%;
  margin-top: 4px;
}

.login-foot {
  margin-top: 14px;
  line-height: 1.6;
}

.small {
  font-size: 12px;
}
</style>
