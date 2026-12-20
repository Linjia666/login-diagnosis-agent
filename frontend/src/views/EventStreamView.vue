<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import EventDetailDrawer from '../components/EventDetailDrawer.vue'
import RedactedText from '../components/RedactedText.vue'
import {
  eventApiErrorText,
  getEventStats,
  listEvents,
  reprocessEvent,
} from '../api/events'
import type { EventDetail, EventItem, EventStats, ReprocessOutcome } from '../types'
import { hasRole } from '../auth/consoleSession'
import { formatBackendTime } from '../utils/format'
import {
  EVENT_STATUS_META,
  EVENT_STATUS_OPTIONS,
  eventStatusLabel,
  eventStatusTagClass,
  eventStatusTagType,
  reprocessBlockedReason,
  reprocessNoticeText,
  reprocessOutcomeMessageType,
  shortEventId,
} from '../utils/eventFormat'

// 事件流页：可靠性概览（后端 SQL 统计）+ 事件列表（搜索/状态筛选/自动刷新）+ 详情抽屉 + 人工重处理
// 不改事件处理规则与防风暴逻辑；合并/可重处理标记全部使用后端计算列（is_merged / reprocess_allowed）
const route = useRoute()
const router = useRouter()
// 单事件重处理需 OPERATOR+（批量 reprocess 走内部密钥通道不经前端）；前端禁用仅提示，服务端 403 为准
const canOperate = computed(() => hasRole('OPERATOR'))

const EVENT_LIST_LIMIT = 100
const AUTO_REFRESH_MS = 5000

const usernameInput = ref('')
const statusFilter = ref('')
const autoRefresh = ref(true)
const events = ref<EventItem[]>([])
const stats = ref<EventStats | null>(null)
const listLoading = ref(true)
const refreshing = ref(false)
const listError = ref<string | null>(null)
const statsError = ref<string | null>(null)
const actionError = ref<string | null>(null)
// 操作结果提示条：类型由 outcome 决定（CREATE_FAILED 用 warning，不能当成功）
const actionNotice = ref<{ text: string; type: 'success' | 'warning' | 'info' } | null>(null)
const reprocessingId = ref<string | null>(null)

const drawerVisible = ref(false)
const activeEventId = ref<string | null>(null)
const drawerRef = ref<InstanceType<typeof EventDetailDrawer> | null>(null)

let autoTimer: number | undefined
let inflight: Promise<void> | null = null
let queued: Promise<void> | null = null
let queuedShowLoading = false

const statCards = computed(() => {
  const s = stats.value
  const by = s?.by_status ?? {}
  const createFailed = by['CREATE_FAILED'] ?? 0
  return [
    { key: 'total', label: '总事件数', value: s?.total ?? 0, danger: false },
    // 状态卡片标签与列表共用 EVENT_STATUS_META，避免两处中文名分叉
    ...EVENT_STATUS_META.map((meta) => ({
      key: meta.value,
      label: meta.label,
      value: by[meta.value] ?? 0,
      danger: meta.value === 'CREATE_FAILED' && createFailed > 0,
    })),
    { key: 'last_hour', label: '最近一小时事件数', value: s?.last_hour ?? 0, danger: false },
  ]
})

function queryParams(): { username: string; status?: string; limit: number } {
  return {
    username: usernameInput.value,
    status: statusFilter.value || undefined,
    limit: EVENT_LIST_LIMIT,
  }
}

// 拉取列表 + 概览；若已有刷新在途，则等它结束后再刷一次（不丢弃搜索/筛选/重处理后的刷新请求）
function fetchAll(showLoading = false): Promise<void> {
  if (inflight) {
    queuedShowLoading = queuedShowLoading || showLoading
    if (!queued) {
      queued = inflight.catch(() => undefined).then(() => {
        queued = null
        const nextLoading = queuedShowLoading
        queuedShowLoading = false
        return fetchAll(nextLoading)
      })
    }
    return queued
  }
  const task = doFetchAll(showLoading)
  inflight = task
  return task.finally(() => {
    if (inflight === task) inflight = null
  })
}

async function doFetchAll(showLoading: boolean): Promise<void> {
  refreshing.value = true
  if (showLoading) listLoading.value = true
  try {
    // 列表与统计分别容错：任一失败都保留已有数据并只提示该项错误，不白屏
    const [listRes, statsRes] = await Promise.allSettled([
      listEvents(queryParams()),
      getEventStats(),
    ])
    if (listRes.status === 'fulfilled') {
      events.value = listRes.value
      listError.value = null
    } else {
      const msg = eventApiErrorText(listRes.reason)
      listError.value = events.value.length > 0
        ? `刷新事件列表失败（保留上次数据）：${msg}`
        : `加载事件列表失败：${msg}`
    }
    if (statsRes.status === 'fulfilled') {
      stats.value = statsRes.value
      statsError.value = null
    } else {
      const msg = eventApiErrorText(statsRes.reason)
      statsError.value = stats.value
        ? `刷新可靠性概览失败（保留上次数据）：${msg}`
        : `加载可靠性概览失败：${msg}`
    }
  } finally {
    refreshing.value = false
    listLoading.value = false
  }
}

function manualRefresh(): void {
  actionError.value = null
  void fetchAll(true)
  if (drawerVisible.value) void drawerRef.value?.reload()
}

function applySearch(): void {
  actionError.value = null
  void fetchAll(true)
}

function onStatusChange(): void {
  actionError.value = null
  void fetchAll(true)
}

function parseFocus(): string | null {
  const raw = route.query.focus
  const val = Array.isArray(raw) ? raw[0] : raw
  return val && val.trim() !== '' ? val.trim() : null
}

function openDetail(eventId: string): void {
  actionError.value = null
  activeEventId.value = eventId
  drawerVisible.value = true
  if (parseFocus() !== eventId) {
    void router.replace({ path: '/events', query: { ...route.query, focus: eventId } })
  }
}

function onDrawerVisible(value: boolean): void {
  drawerVisible.value = value
  if (!value) {
    activeEventId.value = null
    if (parseFocus() !== null) {
      const nextQuery = { ...route.query }
      delete nextQuery.focus
      void router.replace({ path: '/events', query: nextQuery })
    }
  }
}

function goTask(taskId: number): void {
  void router.push({ path: '/tasks', query: { focus: String(taskId) } })
}

async function onReprocess(row: EventItem): Promise<void> {
  if (!row.reprocess_allowed || reprocessingId.value !== null) return
  if (!canOperate.value) {
    actionError.value = '当前角色为只读观察员（OBSERVER），无权重新处理事件（需要 OPERATOR 及以上角色）'
    ElMessage.warning(actionError.value)
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认重新处理事件「${shortEventId(row.event_id)}」（${row.username} / ${row.fail_reason}，当前 ${eventStatusLabel(row.process_status)}）？\n后端将复用现有事件处理规则重新处理这一条；已关联任务的事件会被幂等跳过。`,
      '重新处理确认',
      { type: 'warning', confirmButtonText: '确认重新处理', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  reprocessingId.value = row.event_id
  actionError.value = null
  actionNotice.value = null
  try {
    const res = await reprocessEvent(row.event_id)
    const type = reprocessOutcomeMessageType(res.outcome)
    actionNotice.value = { text: reprocessNoticeText(res.event_id, res.outcome), type }
    ElMessage({ type, message: reprocessNoticeText(res.event_id, res.outcome) })
    await fetchAll()
    if (drawerVisible.value && activeEventId.value === res.event_id) {
      await drawerRef.value?.reload()
    }
  } catch (e) {
    actionError.value = `重新处理失败：${eventApiErrorText(e)}`
    ElMessage.error(actionError.value)
  } finally {
    reprocessingId.value = null
  }
}

// 抽屉内完成重处理（含自己的二次确认）：刷新列表/概览，并同步结果提示
function onDrawerReprocessed(payload: { outcome: ReprocessOutcome; detail: EventDetail }): void {
  actionNotice.value = {
    text: reprocessNoticeText(payload.detail.event_id, payload.outcome),
    type: reprocessOutcomeMessageType(payload.outcome),
  }
  void fetchAll()
}

function startAuto(): void {
  stopAuto()
  autoTimer = window.setInterval(() => {
    if (autoRefresh.value) void fetchAll()
  }, AUTO_REFRESH_MS)
}

function stopAuto(): void {
  if (autoTimer !== undefined) {
    window.clearInterval(autoTimer)
    autoTimer = undefined
  }
}

watch(autoRefresh, (on) => {
  if (on) startAuto()
  else stopAuto()
})

watch(
  () => route.query.focus,
  () => {
    const id = parseFocus()
    if (id && id !== activeEventId.value) {
      activeEventId.value = id
      drawerVisible.value = true
    }
  },
  { immediate: true },
)

onMounted(() => {
  void fetchAll(true)
  startAuto()
})

onUnmounted(() => {
  stopAuto()
})
</script>

<template>
  <div class="events-page">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="page-alert"
      title="事件流：数据来自 GET /api/events（支持 username / status / limit，limit 上限 200）与 GET /api/events/stats（数据库 SQL 聚合）。合并口径：同 task_id 且非最小 id 事件显示“已合并至任务 #X”；可重处理口径：未挂任务且 CREATE_FAILED 或 RECEIVED 满 5 分钟（均由后端计算列判定，前端不自行推算）。"
    />

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>可靠性概览</strong>
          <div class="head-tools">
            <span class="muted small">数据来源：GET /api/events/stats（后端 SQL 聚合，前端不估算；为全表口径，不随用户名/状态筛选变化）</span>
            <el-switch
              v-model="autoRefresh"
              active-text="自动刷新"
              inactive-text="已暂停"
              size="small"
            />
            <el-button size="small" :loading="refreshing" @click="manualRefresh">手动刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="statsError"
        type="warning"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="statsError"
      />
      <div class="stats-grid">
        <div
          v-for="card in statCards"
          :key="card.key"
          class="stat-card"
          :class="{ 'stat-danger': card.danger }"
          :data-stat="card.key"
        >
          <div class="stat-value">{{ card.value }}</div>
          <div class="stat-label">{{ card.label }}</div>
          <div class="stat-code mono">{{ card.key }}</div>
        </div>
      </div>
    </el-card>

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>登录失败事件（当前返回 {{ events.length }} 条）</strong>
          <span class="muted small">
            每 {{ AUTO_REFRESH_MS / 1000 }} 秒自动刷新（可开关） · 单次最多 {{ EVENT_LIST_LIMIT }} 条（后端上限 200，无 offset 分页）
          </span>
        </div>
      </template>

      <div class="filter-bar">
        <el-input
          v-model="usernameInput"
          placeholder="按用户名精确搜索（留空查全部）"
          clearable
          class="filter-input"
          @keyup.enter="applySearch"
        />
        <el-button type="primary" :loading="refreshing" @click="applySearch">搜索 / 应用筛选</el-button>
        <el-select v-model="statusFilter" placeholder="全部状态" clearable class="filter-select" @change="onStatusChange">
          <el-option label="全部状态" value="" />
          <el-option
            v-for="opt in EVENT_STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </div>

      <el-alert
        v-if="listError"
        :type="events.length > 0 ? 'warning' : 'error'"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="listError"
      />
      <el-alert
        v-if="actionError"
        type="error"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="actionError"
      />
      <el-alert
        v-if="actionNotice"
        :type="actionNotice.type"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="actionNotice.text"
      />

      <div
        v-if="listLoading && events.length === 0"
        v-loading="true"
        element-loading-text="加载事件列表中…"
        class="loading-box"
      ></div>
      <template v-else>
        <el-empty v-if="events.length === 0 && !listError" description="暂无事件（可调整用户名或状态筛选）" :image-size="70" />
        <el-table
          v-else
          :data="events"
          row-key="event_id"
          class="event-table"
          style="width: 100%"
          max-height="640"
          @row-click="(row: EventItem) => openDetail(row.event_id)"
        >
          <el-table-column label="事件 ID" width="118">
            <template #default="{ row }">
              <span class="mono" :title="row.event_id">{{ shortEventId(row.event_id) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="用户名" min-width="110" show-overflow-tooltip>
            <template #default="{ row }">
              <RedactedText :text="row.username" />
            </template>
          </el-table-column>
          <el-table-column label="原因码" width="150">
            <template #default="{ row }">
              <span class="mono fail-reason">{{ row.fail_reason }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="150">
            <template #default="{ row }">
              <el-tag size="small" :type="eventStatusTagType(row.process_status)" :class="eventStatusTagClass(row.process_status)">
                {{ eventStatusLabel(row.process_status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="关联任务" min-width="160">
            <template #default="{ row }">
              <template v-if="row.task_id !== null && row.task_id !== undefined">
                <a class="task-link" href="#" @click.prevent.stop="goTask(row.task_id)">
                  {{ row.is_merged ? `已合并至任务 #${row.task_id}` : `任务 #${row.task_id}` }}
                </a>
              </template>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="接收时间" min-width="160">
            <template #default="{ row }">
              <span class="mono time-cell">{{ formatBackendTime(row.received_at) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="处理信息" min-width="190">
            <template #default="{ row }">
              <template v-if="row.processed_at">
                <span class="mono time-cell">{{ formatBackendTime(row.processed_at) }}</span>
              </template>
              <span v-else class="muted">未处理</span>
              <div v-if="row.process_error" class="process-error mono">
                <RedactedText :text="row.process_error" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click.stop="openDetail(row.event_id)">详情</el-button>
              <el-button
                v-if="row.reprocess_allowed"
                link
                type="warning"
                size="small"
                :loading="reprocessingId === row.event_id"
                :disabled="reprocessingId !== null || !canOperate"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click.stop="onReprocess(row)"
              >
                重新处理
              </el-button>
              <span
                v-else
                class="muted small reprocess-disabled"
                :title="reprocessBlockedReason(row) ?? ''"
              >不可重处理</span>
            </template>
          </el-table-column>
        </el-table>
        <div class="table-foot muted small">
          时间字段为接口原样返回的数据库本地时间（事件接口按 LocalDateTime 输出，与任务详情的 UTC 挂账口径不同）；点击任意行打开事件详情（含关联任务与重处理）。
          重新处理需 OPERATOR 及以上角色；只读观察员（OBSERVER）按钮已禁用，仅作体验提示，服务端 403 才是最终依据。
        </div>
      </template>
    </el-card>

    <EventDetailDrawer
      ref="drawerRef"
      :model-value="drawerVisible"
      :event-id="activeEventId"
      @update:model-value="onDrawerVisible"
      @reprocessed="onDrawerReprocessed"
    />
  </div>
</template>

<style scoped>
.events-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.head-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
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

.inline-alert {
  margin-bottom: 10px;
}

.stats-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 10px;
}

.stat-card {
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  background: #f9fafb;
  padding: 10px 12px;
}

.stat-card.stat-danger {
  border-color: #fca5a5;
  background: #fef2f2;
}

.stat-card.stat-danger .stat-value {
  color: #dc2626;
}

.stat-value {
  font-size: 22px;
  font-weight: 700;
  color: #111827;
  line-height: 1.2;
}

.stat-label {
  font-size: 12px;
  color: #374151;
  margin-top: 2px;
}

.stat-code {
  color: #9ca3af;
  margin-top: 2px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.filter-input {
  width: 260px;
}

.filter-select {
  width: 220px;
}

.loading-box {
  min-height: 160px;
}

.event-table :deep(.el-table__row) {
  cursor: pointer;
}

.fail-reason {
  font-weight: 600;
}

.task-link {
  color: #2563eb;
  text-decoration: none;
  font-size: 13px;
}

.task-link:hover {
  text-decoration: underline;
}

.time-cell {
  font-size: 12px;
}

.process-error {
  color: #b91c1c;
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 240px;
}

.reprocess-disabled {
  margin-left: 8px;
}

.table-foot {
  margin-top: 8px;
}
</style>
