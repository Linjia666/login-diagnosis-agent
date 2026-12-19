// 主工程（8081）接口封装：一律走 /agent-api 代理前缀
import { RESUME_TIMEOUT_MS, describeError, requestJson, requestRaw } from './http'
import type { AdminUnlockResponse, ProbeResult, TaskDetail, TaskSummary } from '../types'

// 任务列表：后端全量返回、按 id 倒序，无分页参数；前端只展示最近 50 条并注明总数
export function listTasks(): Promise<TaskSummary[]> {
  return requestJson<TaskSummary[]>('/agent-api/api/tasks')
}

export function getTask(id: number): Promise<TaskDetail> {
  return requestJson<TaskDetail>(`/agent-api/api/tasks/${id}`)
}

// 解锁：统一走主工程 /api/admin/unlock（经 /agent-api 代理），返回 {username, unlocked[, error]}
// 注意不要误调 auth 的 8082 /api/admin/unlock（字段是 success/username）
export function unlockAccount(username: string): Promise<AdminUnlockResponse> {
  return requestJson<AdminUnlockResponse>(
    `/agent-api/api/admin/unlock?username=${encodeURIComponent(username)}`,
    { method: 'POST' },
  )
}

// resume 可能要等模型数十秒，单独使用 180s 超时
export function resumeTask(id: number): Promise<TaskDetail> {
  return requestJson<TaskDetail>(
    `/agent-api/api/tasks/${id}/resume`,
    { method: 'POST' },
    RESUME_TIMEOUT_MS,
  )
}

// 探活：主工程有 /api/health，200 且正文 OK 才算存活
export async function probeAgentHealth(timeoutMs = 3000): Promise<ProbeResult> {
  try {
    const raw = await requestRaw('/agent-api/api/health', { method: 'GET' }, timeoutMs)
    if (raw.status === 200 && raw.text.trim() === 'OK') {
      return { alive: true, detail: 'HTTP 200 OK' }
    }
    if (raw.status >= 500) return { alive: false, detail: `HTTP ${raw.status}（服务不可用）` }
    return { alive: false, detail: `异常响应：HTTP ${raw.status} ${raw.text.slice(0, 80)}` }
  } catch (e) {
    return { alive: false, detail: describeError(e) }
  }
}
