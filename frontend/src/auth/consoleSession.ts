// 控制台会话状态：token 在 sessionStorage（刷新保持、关标签失效），用户信息来自 /api/console/me；角色权限判断集中在这里
import { reactive } from 'vue'
import { consoleLogin, consoleLogout, fetchConsoleMe } from '../api/console'
import { getConsoleToken, setConsoleToken } from './tokenStore'
import type { ConsoleMe, ConsoleRole } from '../types'

export const ROLE_LABELS: Record<ConsoleRole, string> = {
  OBSERVER: '只读观察员',
  OPERATOR: '运维操作员',
  ADMIN: '管理员',
}

const ROLE_RANK: Record<ConsoleRole, number> = {
  OBSERVER: 1,
  OPERATOR: 2,
  ADMIN: 3,
}

export const consoleState = reactive<{
  token: string | null
  user: ConsoleMe | null
  restored: boolean
}>({
  token: getConsoleToken(),
  user: null,
  restored: false,
})

let restorePromise: Promise<boolean> | null = null

export function roleLabel(role: string | null | undefined): string {
  if (!role) return '—'
  const label = ROLE_LABELS[role as ConsoleRole]
  return label ? `${label}（${role}）` : role
}

export function isLoggedIn(): boolean {
  return !!consoleState.token && !!consoleState.user
}

// 当前用户是否达到指定最小角色（前端仅做隐藏/禁用体验，后端 403 是准绳）
export function hasRole(min: ConsoleRole): boolean {
  const role = consoleState.user?.role
  if (!role) return false
  return (ROLE_RANK[role] ?? 0) >= ROLE_RANK[min]
}

export async function loginConsole(username: string, password: string): Promise<ConsoleMe> {
  const res = await consoleLogin(username, password)
  setConsoleToken(res.token)
  consoleState.token = res.token
  consoleState.user = {
    id: res.user.id,
    username: res.user.username,
    role: res.user.role,
    expires_at: res.expires_at,
  }
  consoleState.restored = true
  return consoleState.user
}

// 登出：先调后端删除会话（失败也清理本地，避免卡在已失效页）
export async function logoutConsole(): Promise<void> {
  try {
    if (consoleState.token) await consoleLogout()
  } catch {
    // 网络失败/已过期：忽略，继续清理本地会话
  } finally {
    clearConsoleLocal()
  }
}

// 清理本地会话（401 自动登出、登出按钮、恢复失败共用）
export function clearConsoleLocal(): void {
  setConsoleToken(null)
  consoleState.token = null
  consoleState.user = null
  consoleState.restored = true
}

// 启动/刷新时用 sessionStorage 里的 token 调 /me 恢复登录态；失败则清 token
export function restoreConsoleSession(): Promise<boolean> {
  if (consoleState.restored) return Promise.resolve(isLoggedIn())
  if (restorePromise) return restorePromise
  restorePromise = (async () => {
    const token = getConsoleToken()
    if (!token) {
      consoleState.token = null
      consoleState.user = null
      consoleState.restored = true
      return false
    }
    try {
      const me = await fetchConsoleMe()
      consoleState.token = token
      consoleState.user = me
      consoleState.restored = true
      return true
    } catch {
      clearConsoleLocal()
      return false
    }
  })().finally(() => {
    restorePromise = null
  })
  return restorePromise
}
