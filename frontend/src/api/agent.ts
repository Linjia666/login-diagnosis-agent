// 主工程（8081）接口封装：一律走 /agent-api 代理前缀
import { RESUME_TIMEOUT_MS, describeError, requestJson, requestRaw } from './http'
import type {
  AdminUnlockResponse,
  AssignableUser,
  ProbeResult,
  TaskDetail,
  TaskListParams,
  TaskNote,
  TaskSummary,
} from '../types'

// 任务列表：后端全量返回、按 id 倒序，无分页参数；前端只展示最近 50 条并注明总数
// 4b 新增筛选：assignee=me/unassigned/用户名、onlyWaiting=true；返回行含 assignee/waiting_seconds/sla_level
export function listTasks(params?: TaskListParams): Promise<TaskSummary[]> {
  const query = new URLSearchParams()
  if (params?.userId) query.set('userId', params.userId)
  if (params?.status) query.set('status', params.status)
  if (params?.assignee) query.set('assignee', params.assignee)
  if (params?.onlyWaiting) query.set('only_waiting', 'true')
  const qs = query.toString()
  return requestJson<TaskSummary[]>(`/agent-api/api/tasks${qs ? `?${qs}` : ''}`)
}

export function getTask(id: number): Promise<TaskDetail> {
  return requestJson<TaskDetail>(`/agent-api/api/tasks/${id}`)
}

// 4b 认领：OPERATOR+；无负责人认领给自己，他人已认领时 OPERATOR 409、ADMIN 强制覆盖
export function claimTask(id: number): Promise<TaskDetail> {
  return requestJson<TaskDetail>(`/agent-api/api/tasks/${id}/claim`, { method: 'POST' })
}

// 4b 转派：OPERATOR+；assignee 与 reason 均必填（reason 空由后端 400 拒绝）
export function assignTask(id: number, assignee: string, reason: string): Promise<TaskDetail> {
  return requestJson<TaskDetail>(`/agent-api/api/tasks/${id}/assign`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ assignee, reason }),
  })
}

// 4b 备注列表：OBSERVER+；按 id 升序，content 按当前角色脱敏
export function listTaskNotes(id: number): Promise<TaskNote[]> {
  return requestJson<TaskNote[]>(`/agent-api/api/tasks/${id}/notes`)
}

// 4b 添加备注：OPERATOR+；content 1..1000 字
export function addTaskNote(id: number, content: string): Promise<TaskNote> {
  return requestJson<TaskNote>(`/agent-api/api/tasks/${id}/notes`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ content }),
  })
}

// 4b 转派候选人：OPERATOR+；仅启用状态 OPERATOR/ADMIN 的 username/role
export function listAssignees(): Promise<AssignableUser[]> {
  return requestJson<AssignableUser[]>('/agent-api/api/tasks/assignees')
}

// 解锁：统一走主工程 /api/admin/unlock（经 /agent-api 代理），返回 {username, unlocked[, error]}
// 注意不要误调 auth 的 8082 /api/admin/unlock（字段是 success/username）；reason 选填写入控制台审计 detail
export function unlockAccount(username: string, reason?: string): Promise<AdminUnlockResponse> {
  const query = new URLSearchParams({ username })
  if (reason && reason.trim() !== '') query.set('reason', reason.trim())
  return requestJson<AdminUnlockResponse>(
    `/agent-api/api/admin/unlock?${query.toString()}`,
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
