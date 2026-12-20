<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { eventApiErrorText, getEventDetail, reprocessEvent } from '../api/events'
import { hasRole } from '../auth/consoleSession'
import type { EventDetail, ReprocessOutcome } from '../types'
import { formatBackendTime, taskStatusLabel } from '../utils/format'
import RedactedText from './RedactedText.vue'
import {
  eventStatusLabel,
  eventStatusTagClass,
  eventStatusTagType,
  reprocessBlockedReason,
  reprocessNoticeText,
  reprocessOutcomeMessageType,
  shortEventId,
} from '../utils/eventFormat'

// 事件详情抽屉：事件原文关键字段 → 处理结果 → 关联任务（可跳任务看板）→ 人工重处理
// 合并/可重处理标记全部来自后端计算列（is_merged / reprocess_allowed），前端只展示不推算
const props = defineProps<{
  modelValue: boolean
  eventId: string | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'reprocessed', payload: { outcome: ReprocessOutcome; detail: EventDetail }): void
}>()

const router = useRouter()

// 单事件重处理需 OPERATOR+：前端禁用仅提示，服务端 403 为准
const canOperate = computed(() => hasRole('OPERATOR'))

const detail = ref<EventDetail | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)
const actionError = ref<string | null>(null)
// 重处理结果提示：类型由 outcome 决定（CREATE_FAILED 用 warning，不能当成功）
const notice = ref<{ text: string; type: 'success' | 'warning' | 'info' } | null>(null)
const reprocessing = ref(false)

let requestSeq = 0
// 重处理请求序号：切事件/关抽屉时递增，过期响应不写回抽屉
let reprocessSeq = 0

async function fetchDetail(showLoading = true): Promise<void> {
  const eventId = props.eventId
  if (!props.modelValue || !eventId) return
  const seq = ++requestSeq
  if (showLoading) loading.value = true
  try {
    const data = await getEventDetail(eventId)
    // 只接受最新一次请求且仍打开同一事件的响应
    if (seq !== requestSeq || props.eventId !== eventId) return
    detail.value = data
    error.value = null
  } catch (e) {
    if (seq !== requestSeq || props.eventId !== eventId) return
    // 保留已有数据只提示刷新失败，避免抽屉白屏
    error.value = detail.value
      ? `刷新事件详情失败（保留上次数据）：${eventApiErrorText(e)}`
      : `加载事件详情失败：${eventApiErrorText(e)}`
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function close(): void {
  emit('update:modelValue', false)
}

function goTask(): void {
  const taskId = detail.value?.task_id
  if (taskId === null || taskId === undefined) return
  close()
  void router.push({ path: '/tasks', query: { focus: String(taskId) } })
}

async function onReprocess(): Promise<void> {
  const current = detail.value
  if (!current || reprocessing.value || !current.reprocess_allowed) return
  if (!canOperate.value) {
    actionError.value = '当前角色为只读观察员（OBSERVER），无权重新处理事件（需要 OPERATOR 及以上角色）'
    ElMessage.warning(actionError.value)
    return
  }
  const eventId = current.event_id
  try {
    await ElMessageBox.confirm(
      `确认重新处理事件「${shortEventId(eventId)}」？\n后端将复用现有事件处理规则重新处理这一条（可能创建排查任务）；已关联任务的事件会被幂等跳过、不产生副作用。`,
      '重新处理确认',
      { type: 'warning', confirmButtonText: '确认重新处理', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  // 二次确认期间抽屉可能已关闭或切到别的事件：不再发起请求
  if (!props.modelValue || props.eventId !== eventId || detail.value?.event_id !== eventId) return
  const seq = ++reprocessSeq
  reprocessing.value = true
  actionError.value = null
  notice.value = null
  try {
    const res = await reprocessEvent(eventId)
    emit('reprocessed', { outcome: res.outcome, detail: res.event })
    // 过期响应（期间关抽屉/切事件/再次重处理）只通知列表刷新，不改当前抽屉状态
    if (seq !== reprocessSeq || !props.modelValue || props.eventId !== eventId) return
    detail.value = res.event
    const type = reprocessOutcomeMessageType(res.outcome)
    const text = reprocessNoticeText(eventId, res.outcome)
    notice.value = { text, type }
    ElMessage({ type, message: text })
  } catch (e) {
    if (seq !== reprocessSeq || !props.modelValue || props.eventId !== eventId) return
    actionError.value = `重新处理失败：${eventApiErrorText(e)}`
    ElMessage.error(actionError.value)
  } finally {
    if (seq === reprocessSeq) reprocessing.value = false
  }
}

watch(
  () => [props.modelValue, props.eventId] as const,
  ([open, eventId]) => {
    // 每次切换/关闭都作废在途详情与重处理请求，并复位重处理中状态
    reprocessSeq += 1
    reprocessing.value = false
    if (!open) {
      requestSeq += 1
      return
    }
    if (!eventId) return
    detail.value = null
    error.value = null
    actionError.value = null
    notice.value = null
    void fetchDetail(true)
  },
  { immediate: true },
)

defineExpose({ reload: () => fetchDetail(false) })
</script>

<template>
  <el-drawer
    :model-value="props.modelValue"
    title="事件详情"
    size="600px"
    :close-on-click-modal="false"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="loading && !detail" v-loading="true" element-loading-text="加载事件详情中…" class="loading-box"></div>

    <div v-else-if="!detail" class="error-box">
      <el-alert type="error" :closable="false" show-icon :title="error || '事件加载失败'" />
      <el-button class="retry-btn" @click="fetchDetail(true)">重试加载</el-button>
    </div>

    <div v-else class="drawer-body">
      <el-alert
        v-if="error"
        type="warning"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="error"
      />

      <div class="detail-head">
        <span class="mono full-id">{{ detail.event_id }}</span>
        <el-tag :type="eventStatusTagType(detail.process_status)" :class="eventStatusTagClass(detail.process_status)">
          {{ eventStatusLabel(detail.process_status) }}
        </el-tag>
      </div>

      <el-alert
        v-if="detail.is_merged && detail.task_id != null"
        type="warning"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="`已合并至任务 #${detail.task_id}（防风暴合并：同账号同失败原因复用未完结任务；本事件不是建单事件）`"
      />
      <el-alert
        v-else-if="detail.task_id != null"
        type="info"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="`该事件为任务 #${detail.task_id} 的建单事件`"
      />

      <section class="drawer-section">
        <div class="section-title">事件原文关键字段</div>
        <div class="kv-grid">
          <span class="k">id</span><span class="v mono">{{ detail.id }}</span>
          <span class="k">event_id</span><span class="v mono wrap">{{ detail.event_id }}</span>
          <span class="k">username</span><span class="v mono"><RedactedText :text="detail.username" /></span>
          <span class="k">fail_reason</span><span class="v mono">{{ detail.fail_reason }}</span>
          <span class="k">token_id</span><span class="v mono wrap"><RedactedText :text="detail.token_id ?? '—'" /></span>
          <span class="k">trace_id</span><span class="v mono wrap">{{ detail.trace_id ?? '—' }}</span>
          <span class="k">occurred_at</span><span class="v mono">{{ formatBackendTime(detail.occurred_at) }}</span>
          <span class="k">received_at</span><span class="v mono">{{ formatBackendTime(detail.received_at) }}</span>
          <span class="k">task_id</span><span class="v mono">{{ detail.task_id ?? '—' }}</span>
        </div>
      </section>

      <section class="drawer-section">
        <div class="section-title">处理结果</div>
        <div class="kv-grid">
          <span class="k">process_status</span>
          <span class="v">
            <el-tag size="small" :type="eventStatusTagType(detail.process_status)" :class="eventStatusTagClass(detail.process_status)">
              {{ eventStatusLabel(detail.process_status) }}
            </el-tag>
            <span class="mono muted"> {{ detail.process_status }}</span>
          </span>
          <span class="k">processed_at</span><span class="v mono">{{ formatBackendTime(detail.processed_at) }}</span>
          <span class="k">is_merged</span>
          <span class="v">
            <span class="mono">{{ detail.is_merged }}</span>
            <span class="muted">（同 task_id 下非最小 id 事件，后端 SQL 判定）</span>
          </span>
          <span class="k">reprocess_allowed</span>
          <span class="v">
            <span class="mono">{{ detail.reprocess_allowed }}</span>
            <span class="muted">（未挂任务且 CREATE_FAILED 或 RECEIVED 满 5 分钟，后端 SQL 判定）</span>
          </span>
        </div>
        <div class="error-line">
          <span class="k">process_error</span>
          <pre v-if="detail.process_error" class="mono pre-box err-text"><RedactedText :text="detail.process_error" /></pre>
          <span v-else class="muted">—（无错误信息）</span>
        </div>
        <div class="note muted">
          事件表没有 retry_count / 重试历史字段，重处理结果以 process_status、processed_at、process_error 如实展示。
        </div>
      </section>

      <section class="drawer-section">
        <div class="section-title">关联任务</div>
        <template v-if="detail.task_id != null">
          <div class="kv-grid">
            <span class="k">task_id</span>
            <span class="v mono">#{{ detail.task_id }}</span>
            <span class="k">task_status</span>
            <span class="v">
              <template v-if="detail.task_status">
                {{ taskStatusLabel(detail.task_status) }}
                <span class="mono muted">（{{ detail.task_status }}）</span>
              </template>
              <span v-else class="muted">未取到任务状态（任务行可能不存在）</span>
            </span>
            <span class="k">task_conclusion</span>
            <span class="v">
              <template v-if="detail.task_conclusion">
                <span class="text-pre"><RedactedText :text="detail.task_conclusion" /></span>
              </template>
              <span v-else class="muted">暂无结论（任务尚未收尾或任务行不存在）</span>
            </span>
          </div>
          <el-button type="primary" size="small" class="task-btn" @click="goTask">
            查看任务详情 #{{ detail.task_id }}
          </el-button>
        </template>
        <div v-else class="muted">该事件未关联任务（尚未建单或按规则忽略）。</div>
      </section>

      <section class="drawer-section">
        <div class="section-title">人工重处理</div>
        <el-alert
          v-if="actionError"
          type="error"
          :closable="false"
          show-icon
          class="inline-alert"
          :title="actionError"
        />
        <el-alert
          v-if="notice"
          :type="notice.type"
          :closable="false"
          show-icon
          class="inline-alert"
          :title="notice.text"
        />
        <template v-if="detail.reprocess_allowed">
          <div class="reprocess-row">
            <el-button
              type="warning"
              :loading="reprocessing"
              :disabled="reprocessing || !canOperate"
              :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
              @click="onReprocess"
            >
              {{ reprocessing ? '重新处理中（可能涉及模型规划，请稍候…）' : '重新处理' }}
            </el-button>
            <span class="muted small">
              仅 CREATE_FAILED 或接收满 5 分钟的 RECEIVED 且未挂任务的事件可重处理；点击后有二次确认。
              <template v-if="!canOperate">当前角色只读，按钮已禁用（服务端 403 兜底）。</template>
            </span>
          </div>
        </template>
        <template v-else>
          <div class="reprocess-row">
            <el-button type="warning" disabled>重新处理</el-button>
            <span class="muted small">不可重处理：{{ reprocessBlockedReason(detail) }}</span>
          </div>
        </template>
      </section>
    </div>
  </el-drawer>
</template>

<style scoped>
.loading-box {
  min-height: 200px;
}

.error-box {
  padding: 8px 0;
}

.retry-btn {
  margin-top: 10px;
}

.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.inline-alert {
  margin-bottom: 8px;
}

.detail-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.full-id {
  font-size: 13px;
  word-break: break-all;
}

.drawer-section {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed #e5e7eb;
}

.section-title {
  font-weight: 600;
  color: #374151;
  margin-bottom: 8px;
}

.kv-grid {
  display: grid;
  grid-template-columns: 140px 1fr;
  gap: 6px 10px;
  font-size: 13px;
  align-items: start;
}

.k {
  color: #6b7280;
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
}

.v {
  min-width: 0;
  word-break: break-word;
}

.wrap {
  word-break: break-all;
}

.error-line {
  display: grid;
  grid-template-columns: 140px 1fr;
  gap: 10px;
  margin-top: 8px;
  font-size: 13px;
  align-items: start;
}

.pre-box {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 4px;
  padding: 6px 8px;
  max-height: 200px;
  overflow: auto;
  font-size: 12px;
}

.err-text {
  color: #b91c1c;
}

.note {
  margin-top: 8px;
  font-size: 12px;
}

.task-btn {
  margin-top: 10px;
}

.reprocess-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.small {
  font-size: 12px;
}

.muted {
  color: #6b7280;
}

.mono {
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
}

.text-pre {
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
