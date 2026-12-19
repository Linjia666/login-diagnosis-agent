// auth-service（8082）接口封装：一律走 /auth-api 代理前缀
import { ApiError, describeError, isGatewayUnavailable, requestJson, requestRaw } from './http'
import type { ExpireTokenResponse, LoginResponse, MeResponse, ProbeResult, RegisterResponse } from '../types'

// 注册：业务成败都返回 200，靠 success 区分
export function register(username: string, password: string): Promise<RegisterResponse> {
  return requestJson<RegisterResponse>('/auth-api/api/auth/register', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

// 登录：错密码/锁定等业务失败同样是 200，靠 success / failReason 区分
export function login(username: string, password: string): Promise<LoginResponse> {
  return requestJson<LoginResponse>('/auth-api/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

// /me：令牌过期/无效时后端返回 401 + JSON（也是业务口径），不抛错，返回 HTTP 状态码 + 响应体
export async function fetchMe(token: string): Promise<{ status: number; body: MeResponse }> {
  const raw = await requestRaw('/auth-api/api/auth/me', {
    method: 'GET',
    headers: { Authorization: `Bearer ${token}` },
  })
  if (isGatewayUnavailable(raw)) {
    throw new ApiError(
      'network',
      `服务无响应或未启动（HTTP ${raw.status}）：/auth-api/api/auth/me`,
      raw.status,
      raw.text,
    )
  }
  if (raw.data === null || typeof raw.data !== 'object') {
    throw new ApiError('parse', `响应不是合法 JSON（HTTP ${raw.status}）`, raw.status, raw.text)
  }
  return { status: raw.status, body: raw.data as MeResponse }
}

// 令最新令牌过期：只改令牌过期标记，本身不产生事件；必须随后带该 token 调 /me 才触发 TOKEN_EXPIRED
export function expireToken(username: string): Promise<ExpireTokenResponse> {
  return requestJson<ExpireTokenResponse>(
    `/auth-api/api/admin/expire-token?username=${encodeURIComponent(username)}`,
    { method: 'POST' },
  )
}

// 探活：auth 没有 health 接口，不带 token 调 /me，预期 401。
// 收到 401（或其他非 5xx 响应）即视为服务存活；网络错误/超时/代理 5xx 视为挂掉。
export async function probeAuthAlive(timeoutMs = 3000): Promise<ProbeResult> {
  try {
    const raw = await requestRaw('/auth-api/api/auth/me', { method: 'GET' }, timeoutMs)
    if (raw.status === 401) return { alive: true, detail: 'HTTP 401（无 token 探活预期）' }
    if (raw.status >= 500) return { alive: false, detail: `HTTP ${raw.status}（服务不可用）` }
    return { alive: true, detail: `HTTP ${raw.status}（服务可达）` }
  } catch (e) {
    return { alive: false, detail: describeError(e) }
  }
}
