// 登录测试台接口封装：不再直连 auth-service，统一走主工程 /agent-api/api/console/auth/** 代理
// 控制台 token 由 http.ts 自动加在 Authorization 头；业务账号自己的 token 通过 X-LoginLab-Token 传递
import { ApiError, describeError, isGatewayUnavailable, requestJson, requestRaw } from './http'
import type { ExpireTokenResponse, LoginResponse, MeResponse, ProbeResult, RegisterResponse } from '../types'

const AUTH_PROXY_BASE = '/agent-api/api/console/auth'

// 注册：业务成败都返回 200，靠 success 区分；需控制台 OPERATOR+
export function register(username: string, password: string): Promise<RegisterResponse> {
  return requestJson<RegisterResponse>(`${AUTH_PROXY_BASE}/register`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

// 登录：错密码/锁定等业务失败同样是 200，靠 success / failReason 区分；需控制台 OPERATOR+
export function login(username: string, password: string): Promise<LoginResponse> {
  return requestJson<LoginResponse>(`${AUTH_PROXY_BASE}/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

// /me：令牌过期/无效时后端返回 401 + JSON（也是业务口径），不抛错，返回 HTTP 状态码 + 响应体
// 业务 token 放 X-LoginLab-Token（控制台 token 由 http.ts 放在 Authorization，避免两个体系混用）
export async function fetchMe(token: string): Promise<{ status: number; body: MeResponse }> {
  const raw = await requestRaw(`${AUTH_PROXY_BASE}/me`, {
    method: 'GET',
    headers: { 'X-LoginLab-Token': token },
  })
  if (isGatewayUnavailable(raw)) {
    throw new ApiError(
      'network',
      `服务无响应或未启动（HTTP ${raw.status}）：${AUTH_PROXY_BASE}/me`,
      raw.status,
      raw.text,
    )
  }
  if (raw.data === null || typeof raw.data !== 'object') {
    throw new ApiError('parse', `响应不是合法 JSON（HTTP ${raw.status}）`, raw.status, raw.text)
  }
  return { status: raw.status, body: raw.data as MeResponse }
}

// 令最新令牌过期：只改令牌过期标记，本身不产生事件；必须随后带该 token 调 /me 才触发 TOKEN_EXPIRED；需控制台 OPERATOR+
export function expireToken(username: string): Promise<ExpireTokenResponse> {
  return requestJson<ExpireTokenResponse>(
    `${AUTH_PROXY_BASE}/expire-token?username=${encodeURIComponent(username)}`,
    { method: 'POST' },
  )
}

// 探活：走主工程只读探活代理（白名单，无控制台 token 也可调用），主工程代理去访问 auth 的 /me 并返回存活状态 JSON
export async function probeAuthAlive(timeoutMs = 3000): Promise<ProbeResult> {
  try {
    return await requestJson<ProbeResult>(`${AUTH_PROXY_BASE}/probe`, { method: 'GET' }, timeoutMs)
  } catch (e) {
    return { alive: false, detail: describeError(e) }
  }
}
