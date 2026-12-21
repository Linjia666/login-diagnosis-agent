<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import GlobalStatusBar from './components/GlobalStatusBar.vue'
import { consoleState, hasRole, logoutConsole, roleLabel } from './auth/consoleSession'

// 应用外壳：登录页不显示顶栏/状态条；顶栏展示当前用户与角色，按角色隐藏无权导航（仅体验，后端 403 为准）
const route = useRoute()
const router = useRouter()

const isLoginPage = computed(() => route.meta.public === true)
const canSeeUsers = computed(() => hasRole('ADMIN'))
const canSeeAudit = computed(() => hasRole('OPERATOR'))

async function onLogout(): Promise<void> {
  try {
    await ElMessageBox.confirm('确认退出当前控制台登录？退出后当前会话立即失效。', '退出确认', {
      type: 'warning',
      confirmButtonText: '确认退出',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  await logoutConsole()
  ElMessage.success('已退出登录')
  await router.replace('/login')
}
</script>

<template>
  <div class="app-shell">
    <template v-if="!isLoginPage">
      <header class="app-header">
        <div class="brand">登录故障诊断 Agent · 前端控制台</div>
        <nav class="nav">
          <router-link to="/login-lab" class="nav-link">登录测试台</router-link>
          <router-link to="/tasks" class="nav-link">Agent 任务看板</router-link>
          <router-link to="/qa" class="nav-link">问答诊断</router-link>
          <router-link to="/events" class="nav-link">事件流</router-link>
          <router-link to="/metrics" class="nav-link">运行质量监控</router-link>
          <router-link to="/model-settings" class="nav-link">模型设置</router-link>
          <router-link v-if="canSeeUsers" to="/users" class="nav-link">用户管理</router-link>
          <router-link v-if="canSeeAudit" to="/audit" class="nav-link">审计日志</router-link>
        </nav>
        <div class="header-right">
          <span class="current-user">
            <span class="user-name mono">{{ consoleState.user?.username || '—' }}</span>
            <span class="role-chip">{{ roleLabel(consoleState.user?.role) }}</span>
          </span>
          <button type="button" class="logout-btn" @click="onLogout">退出</button>
        </div>
      </header>
      <GlobalStatusBar />
      <div class="perm-hint">
        权限说明：页面按当前角色隐藏/禁用无权操作，仅作体验优化；最终以服务端校验为准（越权请求会返回 403 并记入审计）。
      </div>
    </template>
    <main :class="isLoginPage ? 'login-main' : 'app-main'">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.app-header .nav {
  flex-wrap: wrap;
}

.header-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 12px;
  white-space: nowrap;
}

.current-user {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #e5e7eb;
}

.user-name {
  font-weight: 600;
  color: #ffffff;
}

.role-chip {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(37, 99, 235, 0.35);
  color: #dbeafe;
}

.logout-btn {
  border: 1px solid rgba(255, 255, 255, 0.35);
  background: transparent;
  color: #f9fafb;
  font-size: 13px;
  padding: 4px 12px;
  border-radius: 6px;
  cursor: pointer;
}

.logout-btn:hover {
  background: rgba(255, 255, 255, 0.12);
}

.perm-hint {
  padding: 6px 24px;
  background: #f8fafc;
  border-bottom: 1px solid #e5e7eb;
  color: #6b7280;
  font-size: 12px;
}

.login-main {
  flex: 1;
  padding: 0;
  min-width: 0;
}
</style>
