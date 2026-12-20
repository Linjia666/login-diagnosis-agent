// 事件流展示工具：只做中文映射与文案，不改变后端判定口径
// 合并/可重处理标记（is_merged / reprocess_allowed）全部来自后端 SQL 计算列，前端不自行按时间推算
import type { EventItem, EventStatus, ReprocessOutcome } from '../types'

interface EventStatusMeta {
  value: EventStatus
  label: string
  tagType: 'warning' | 'success' | 'info' | 'danger'
}

// 四态唯一元数据表：中文标签、下拉选项、标签颜色全部从这里派生，避免多组分叉
export const EVENT_STATUS_META: readonly EventStatusMeta[] = [
  { value: 'RECEIVED', label: '已接收待处理', tagType: 'warning' },
  { value: 'TASK_CREATED', label: '已建单', tagType: 'success' },
  { value: 'IGNORED', label: '已忽略（业务）', tagType: 'info' },
  { value: 'CREATE_FAILED', label: '建单失败（系统）', tagType: 'danger' },
]

// 状态下拉选项 = 中文标签 + 原始状态码，供筛选下拉使用
export const EVENT_STATUS_OPTIONS = EVENT_STATUS_META.map((m) => ({
  value: m.value,
  label: `${m.label}（${m.value}）`,
}))

function findStatusMeta(status: string | null | undefined): EventStatusMeta | undefined {
  if (!status) return undefined
  return EVENT_STATUS_META.find((m) => m.value === status)
}

export function eventStatusLabel(status: string | null | undefined): string {
  return findStatusMeta(status)?.label ?? (status || '—')
}

// 颜色口径：业务忽略用灰色（info + 自定义灰底），系统失败用红色（danger），待处理用橙色，已建单用绿色
export function eventStatusTagType(status: string): 'warning' | 'success' | 'info' | 'danger' {
  return findStatusMeta(status)?.tagType ?? 'info'
}

export function eventStatusTagClass(status: string): string {
  if (status === 'IGNORED') return 'ev-tag ev-tag-ignored'
  if (status === 'CREATE_FAILED') return 'ev-tag ev-tag-failed'
  return 'ev-tag'
}

// event_id 列表短显：前 8 位 + …（完整 ID 在详情/悬浮提示中展示）
export function shortEventId(eventId: string | null | undefined): string {
  if (!eventId) return '—'
  return eventId.length > 8 ? `${eventId.slice(0, 8)}…` : eventId
}

// 不可重处理时的说明文案（仅解释；是否可重处理以 后端 reprocess_allowed 计算列为准）；可重处理返回 null
export function reprocessBlockedReason(
  event: Pick<EventItem, 'reprocess_allowed' | 'task_id' | 'process_status'>,
): string | null {
  if (event.reprocess_allowed) return null
  if (event.task_id !== null && event.task_id !== undefined) {
    return `已关联任务 #${event.task_id}，不可重新处理（幂等跳过）`
  }
  if (event.process_status === 'IGNORED') {
    return '业务规则已忽略，无需重新处理'
  }
  if (event.process_status === 'RECEIVED') {
    return '接收未满 5 分钟，暂不可重新处理（阈值由后端判定）'
  }
  return '当前状态不支持重新处理'
}

// 单事件重处理返回 outcome 的中文说明
export function reprocessOutcomeLabel(outcome: ReprocessOutcome): string {
  switch (outcome) {
    case 'TASK_CREATED':
      return '已建单（或复用未完结任务）'
    case 'IGNORED':
      return '按规则忽略（IGNORED）'
    case 'CREATE_FAILED':
      return '建单失败（CREATE_FAILED），请查看 process_error'
    case 'SKIPPED':
      return '已跳过（事件已挂任务或状态无需处理，幂等无副作用）'
    default:
      return String(outcome)
  }
}

// 重处理结果的提示级别：建单失败用警告（不能当成功），幂等跳过用信息，其余成功
export function reprocessOutcomeMessageType(outcome: string): 'success' | 'warning' | 'info' {
  if (outcome === 'CREATE_FAILED') return 'warning'
  if (outcome === 'SKIPPED') return 'info'
  return 'success'
}

// 重处理完成提示文案（列表页与抽屉共用，避免两处漂移）
export function reprocessNoticeText(eventId: string | null | undefined, outcome: ReprocessOutcome): string {
  return `事件 ${shortEventId(eventId)} 重新处理完成：outcome=${outcome}（${reprocessOutcomeLabel(outcome)}）`
}
