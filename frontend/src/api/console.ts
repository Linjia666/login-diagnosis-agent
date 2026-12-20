// 控制台接口封装：登录/登出/me、用户管理、审计查询，一律走 /agent-api 代理（主工程 8081）
import { ApiError, describeError, requestJson } from './http'
import type {
  AuditLogPage,
  ConsoleLoginResponse,
  ConsoleMe,
  ConsoleRole,
  ConsoleUser,
} from '../types'

const BASE = '/agent-api/api/console'

export function consoleLogin(username: string, password: string): Promise<ConsoleLoginResponse> {
  return requestJson<ConsoleLoginResponse>(`${BASE}/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

export function consoleLogout(): Promise<{ success: boolean }> {
  return requestJson<{ success: boolean }>(`${BASE}/logout`, { method: 'POST' })
}

export function fetchConsoleMe(): Promise<ConsoleMe> {
  return requestJson<ConsoleMe>(`${BASE}/me`)
}

// ===== 用户管理（仅 ADMIN 后端放行） =====

export function listConsoleUsers(): Promise<ConsoleUser[]> {
  return requestJson<ConsoleUser[]>(`${BASE}/users`)
}

export function createConsoleUser(payload: {
  username: string
  password: string
  role: ConsoleRole
}): Promise<ConsoleUser> {
  return requestJson<ConsoleUser>(`${BASE}/users`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  })
}

export function changeConsoleUserRole(id: number, role: ConsoleRole): Promise<ConsoleUser> {
  return requestJson<ConsoleUser>(`${BASE}/users/${id}/role`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ role }),
  })
}

export function disableConsoleUser(id: number): Promise<ConsoleUser> {
  return requestJson<ConsoleUser>(`${BASE}/users/${id}/disable`, { method: 'POST' })
}

export function enableConsoleUser(id: number): Promise<ConsoleUser> {
  return requestJson<ConsoleUser>(`${BASE}/users/${id}/enable`, { method: 'POST' })
}

export function resetConsoleUserPassword(id: number, password: string): Promise<{ success: boolean; id: number }> {
  return requestJson<{ success: boolean; id: number }>(`${BASE}/users/${id}/reset-password`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ password }),
  })
}

// ===== 审计日志（ADMIN 可全量；OPERATOR 只能看自己，后端强制） =====

export interface AuditQueryParams {
  operator?: string
  action?: string
  from?: string
  to?: string
  page?: number
  size?: number
}

export function listAuditLogs(params: AuditQueryParams = {}): Promise<AuditLogPage> {
  const query = new URLSearchParams()
  if (params.operator && params.operator.trim() !== '') query.set('operator', params.operator.trim())
  if (params.action) query.set('action', params.action)
  if (params.from) query.set('from', params.from)
  if (params.to) query.set('to', params.to)
  query.set('page', String(params.page ?? 1))
  query.set('size', String(params.size ?? 20))
  return requestJson<AuditLogPage>(`${BASE}/audit-logs?${query.toString()}`)
}

// 控制台错误文案：优先取后端 message 字段，避免把整段 JSON 甩给用户
export function consoleErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.body) {
      try {
        const parsed = JSON.parse(e.body) as { message?: unknown; error?: unknown }
        if (parsed && typeof parsed.message === 'string' && parsed.message.trim() !== '') {
          return parsed.message.trim()
        }
        if (parsed && typeof parsed.error === 'string' && parsed.error.trim() !== '') {
          return parsed.error.trim()
        }
      } catch {
        // 非 JSON 正文：退回通用错误文案
      }
    }
    return e.message
  }
  return describeError(e)
}
