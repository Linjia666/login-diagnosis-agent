// 统一 HTTP 封装：原生 fetch + AbortController 超时，不引入额外依赖
// 控制台登录后自动在所有请求上附带 Authorization: Bearer <console token>（从 sessionStorage 读取）；
// 收到 401 + CONSOLE_UNAUTHORIZED 时清除本地 token 并通知路由跳登录（登录失败 401 与业务 /me 401 不触发）
import { getConsoleToken, setConsoleToken } from '../auth/tokenStore'

export type ApiErrorKind = 'timeout' | 'network' | 'http' | 'parse'

export class ApiError extends Error {
  readonly kind: ApiErrorKind
  readonly status?: number
  readonly body?: string

  constructor(kind: ApiErrorKind, message: string, status?: number, body?: string) {
    super(message)
    this.name = 'ApiError'
    this.kind = kind
    this.status = status
    this.body = body
  }
}

export const DEFAULT_TIMEOUT_MS = 8000
// resume 可能要等模型数十秒，单独给长超时
export const RESUME_TIMEOUT_MS = 180000

export interface RawResponse {
  status: number
  ok: boolean
  text: string
  data: unknown
}

// 401 会话失效回调：由路由模块注册，避免 http 层直接依赖 router
let consoleUnauthorizedHandler: (() => void) | null = null

export function setConsoleUnauthorizedHandler(handler: (() => void) | null): void {
  consoleUnauthorizedHandler = handler
}

// 统一附加控制台 token：登录接口本身不带头；调用方已显式设置 Authorization 时尊重原值（如业务探测）
function withConsoleAuth(url: string, init: RequestInit): RequestInit {
  const token = getConsoleToken()
  if (!token || url.includes('/api/console/login')) return init
  const headers = new Headers(init.headers ?? {})
  if (!headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`)
  }
  return { ...init, headers }
}

// 后端统一错误体 {"error":"CODE","message":"中文说明"}：优先取 message 作为用户可读文案
function serverMessageOf(data: unknown): string | null {
  if (data && typeof data === 'object') {
    const obj = data as { message?: unknown }
    if (typeof obj.message === 'string' && obj.message.trim() !== '') return obj.message.trim()
  }
  return null
}

export async function requestRaw(
  url: string,
  init: RequestInit = {},
  timeoutMs: number = DEFAULT_TIMEOUT_MS,
): Promise<RawResponse> {
  const controller = new AbortController()
  const timer = window.setTimeout(() => controller.abort(), timeoutMs)
  const finalInit = withConsoleAuth(url, init)
  try {
    let response: Response
    try {
      response = await fetch(url, { ...finalInit, signal: controller.signal })
    } catch (e) {
      if (controller.signal.aborted || (e instanceof DOMException && e.name === 'AbortError')) {
        throw new ApiError('timeout', `请求超时（${Math.round(timeoutMs / 1000)} 秒）：${url} 无响应`)
      }
      throw new ApiError('network', `连不上服务：请确认后端已启动且网络可达（${url}）`)
    }
    let text = ''
    try {
      // 超时定时器覆盖到正文读取完成，避免响应头已到但正文卡住时无限等待
      text = await response.text()
    } catch (e) {
      if (controller.signal.aborted || (e instanceof DOMException && e.name === 'AbortError')) {
        throw new ApiError('timeout', `读取响应超时（${Math.round(timeoutMs / 1000)} 秒）：${url}`)
      }
      throw new ApiError('network', `读取响应失败：服务连接可能中断（${url}）`, response.status)
    }
    let data: unknown = null
    if (text.trim() !== '') {
      try {
        data = JSON.parse(text)
      } catch {
        // 非 JSON 正文保留在 text 中，由调用方决定怎么处理（例如 /api/health 返回纯文本 OK）
        data = null
      }
    }
    // 仅控制台会话失效（CONSOLE_UNAUTHORIZED）才自动登出并跳登录；登录失败 401 与业务 /me 401 不触发
    if (response.status === 401 && data && typeof data === 'object'
      && (data as { error?: unknown }).error === 'CONSOLE_UNAUTHORIZED') {
      setConsoleToken(null)
      consoleUnauthorizedHandler?.()
    }
    return { status: response.status, ok: response.ok, text, data }
  } finally {
    window.clearTimeout(timer)
  }
}

// Vite 代理在后端未启动时通常返回 5xx + 空正文/网关错误纯文本；把这种响应归类为“连不上服务”，
// 而不是业务失败，避免页面把“后端没起”误报成解析错误；后端自身带业务正文的 5xx 仍按 http 错误处理
export function isGatewayUnavailable(raw: RawResponse): boolean {
  if (raw.status < 500 || raw.data !== null) return false
  const body = raw.text.trim()
  return body === '' || raw.status === 502 || raw.status === 503 || raw.status === 504
}

export async function requestJson<T>(
  url: string,
  init: RequestInit = {},
  timeoutMs: number = DEFAULT_TIMEOUT_MS,
): Promise<T> {
  const raw = await requestRaw(url, init, timeoutMs)
  if (!raw.ok) {
    if (isGatewayUnavailable(raw)) {
      throw new ApiError(
        'network',
        `服务无响应或未启动（HTTP ${raw.status}，后端未启动或代理无法连接）：${url}`,
        raw.status,
        raw.text,
      )
    }
    const detail = serverMessageOf(raw.data)
      ?? (raw.data !== null ? JSON.stringify(raw.data) : raw.text.slice(0, 200))
    throw new ApiError('http', `请求失败（HTTP ${raw.status}）：${detail}`, raw.status, raw.text)
  }
  if (raw.data === null) {
    throw new ApiError('parse', `响应不是合法 JSON（HTTP ${raw.status}）：${url}`, raw.status, raw.text)
  }
  return raw.data as T
}

export function describeError(e: unknown): string {
  if (e instanceof Error) return e.message
  return String(e)
}
