import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import LoginLabView from '../views/LoginLabView.vue'
import TaskBoardView from '../views/TaskBoardView.vue'
import ModelSettingsView from '../views/ModelSettingsView.vue'
import QaDiagnoseView from '../views/QaDiagnoseView.vue'
import EventStreamView from '../views/EventStreamView.vue'
import ConsoleLoginView from '../views/ConsoleLoginView.vue'
import UserManagementView from '../views/UserManagementView.vue'
import AuditLogView from '../views/AuditLogView.vue'
import MetricsOverviewView from '../views/MetricsOverviewView.vue'
import { setConsoleUnauthorizedHandler } from '../api/http'
import {
  ROLE_LABELS,
  clearConsoleLocal,
  hasRole,
  isLoggedIn,
  restoreConsoleSession,
} from '../auth/consoleSession'
import type { ConsoleRole } from '../types'

// 页面：控制台登录、登录测试台、Agent 任务看板、问答诊断、事件流、模型设置、用户管理（ADMIN）、审计日志（OPERATOR+）
// 路由守卫：未登录一律跳 /login（带 redirect）；角色不足跳 /login-lab 并提示；后端 403 才是最终准绳
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/login-lab' },
    { path: '/login', name: 'login', component: ConsoleLoginView, meta: { public: true } },
    { path: '/login-lab', name: 'login-lab', component: LoginLabView, meta: { requiresAuth: true } },
    { path: '/tasks', name: 'tasks', component: TaskBoardView, meta: { requiresAuth: true } },
    { path: '/qa', name: 'qa', component: QaDiagnoseView, meta: { requiresAuth: true } },
    { path: '/events', name: 'events', component: EventStreamView, meta: { requiresAuth: true } },
    // 五期：运行质量监控页，OBSERVER+ 可看（最小角色显式标注）
    {
      path: '/metrics',
      name: 'metrics',
      component: MetricsOverviewView,
      meta: { requiresAuth: true, minRole: 'OBSERVER' as ConsoleRole },
    },
    { path: '/model-settings', name: 'model-settings', component: ModelSettingsView, meta: { requiresAuth: true } },
    {
      path: '/users',
      name: 'users',
      component: UserManagementView,
      meta: { requiresAuth: true, minRole: 'ADMIN' as ConsoleRole },
    },
    {
      path: '/audit',
      name: 'audit',
      component: AuditLogView,
      meta: { requiresAuth: true, minRole: 'OPERATOR' as ConsoleRole },
    },
  ],
})

// 401 会话失效统一处理：清理本地登录态并跳登录页（记录原始地址便于登录后返回）
// 并发请求可能同时触发 401，用 visible 标记避免重复提示与重复跳转
let redirectingToLogin = false
setConsoleUnauthorizedHandler(() => {
  clearConsoleLocal()
  const current = router.currentRoute.value
  if (redirectingToLogin || current.path === '/login') return
  redirectingToLogin = true
  ElMessage.warning('登录已失效，请重新登录')
  const redirect = current.fullPath && current.fullPath !== '/' ? current.fullPath : undefined
  void router
    .replace(redirect ? { path: '/login', query: { redirect } } : { path: '/login' })
    .finally(() => {
      redirectingToLogin = false
    })
})

router.beforeEach(async (to) => {
  // 刷新后先用 sessionStorage 里的 token 调 /api/console/me 恢复登录态（单飞，失败自动清理）
  await restoreConsoleSession()
  const loggedIn = isLoggedIn()

  if (to.meta.public) {
    // 已登录再访问登录页：直接回到目标页或测试台
    if (to.path === '/login' && loggedIn) {
      const raw = to.query.redirect
      // 只允许站内单斜杠路径，拒绝 //host 形式避免开放重定向
      const redirect =
        typeof raw === 'string' && raw.startsWith('/') && !raw.startsWith('//') && raw !== '/login'
          ? raw
          : '/login-lab'
      return redirect
    }
    return true
  }

  if (!loggedIn) {
    return {
      path: '/login',
      query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : {},
    }
  }

  const minRole = to.meta.minRole as ConsoleRole | undefined
  if (minRole && !hasRole(minRole)) {
    ElMessage.warning(`当前角色无权访问该页面（需要${ROLE_LABELS[minRole]}及以上角色）`)
    return { path: '/login-lab' }
  }
  return true
})

export default router
