// 事件流接口封装：一律走 /agent-api 代理前缀（主工程 8081）
// 不调用需要 X-Internal-Key 的全局 /api/events/reprocess，人工重处理只走单事件接口
import { ApiError, describeError, requestJson } from './http'
import type { EventDetail, EventItem, EventStats, ReprocessResult } from '../types'

const BASE = '/agent-api/api/events'

// 单事件重处理可能触发建单与 LLM 规划，超时与 resume 同档放宽
export const REPROCESS_TIMEOUT_MS = 180000

export interface EventListParams {
  username?: string
  status?: string
  limit?: number
}

// 事件列表：username/status 可选，limit 由后端夹紧到 1..200；排序 received_at DESC, id DESC
export function listEvents(params: EventListParams = {}): Promise<EventItem[]> {
  const query = new URLSearchParams()
  if (params.username && params.username.trim() !== '') query.set('username', params.username.trim())
  if (params.status) query.set('status', params.status)
  if (params.limit) query.set('limit', String(params.limit))
  const qs = query.toString()
  return requestJson<EventItem[]>(`${BASE}${qs ? `?${qs}` : ''}`)
}

// 可靠性概览：全部计数来自后端 SQL 聚合（前端不估算）
export function getEventStats(): Promise<EventStats> {
  return requestJson<EventStats>(`${BASE}/stats`)
}

// 单条事件详情（含 is_merged / reprocess_allowed / task_status / task_conclusion）
export function getEventDetail(eventId: string): Promise<EventDetail> {
  return requestJson<EventDetail>(`${BASE}/${encodeURIComponent(eventId)}`)
}

// 单条事件人工重处理：复用后端 processOne；已挂任务/非待处理状态返回 outcome=SKIPPED（幂等）
export function reprocessEvent(eventId: string): Promise<ReprocessResult> {
  return requestJson<ReprocessResult>(
    `${BASE}/${encodeURIComponent(eventId)}/reprocess`,
    { method: 'POST' },
    REPROCESS_TIMEOUT_MS,
  )
}

const ERROR_CODE_TEXT: Record<string, string> = {
  EVENT_NOT_FOUND: '事件不存在',
  INVALID_STATUS: '状态筛选参数不合法',
  REPROCESS_TOO_EARLY: '事件接收未满 5 分钟，暂不可重新处理（阈值由后端判定）',
}

// 后端事件接口业务错误统一回 {"error":"CODE"}：转中文提示并保留 HTTP 状态，取不到就退回通用错误
export function eventApiErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.body) {
      try {
        const parsed = JSON.parse(e.body) as { error?: unknown }
        if (parsed && typeof parsed.error === 'string' && parsed.error.trim() !== '') {
          const code = parsed.error.trim()
          const friendly = ERROR_CODE_TEXT[code]
          return `${friendly ? `${friendly}（${code}）` : code} · HTTP ${e.status ?? '?'}`
        }
      } catch {
        // 非 JSON 正文：退回通用错误文案
      }
    }
    return e.message
  }
  return describeError(e)
}
