<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { addTaskNote, getTask, listTaskNotes, resumeTask, unlockAccount } from '../api/agent'
import { describeError } from '../api/http'
import { hasRole } from '../auth/consoleSession'
import type { TaskDetail, TaskNote, TaskStep } from '../types'
import {
  CREDIBILITY_RULES,
  TASK_FLOW_CHAIN,
  credibilityLabel,
  credibilityTagType,
  formatBackendTime,
  formatWaitingDuration,
  isPlaybook,
  isTerminalStatus,
  planSourceLabel,
  slaLevelLabel,
  slaLevelTagType,
  taskStatusLabel,
} from '../utils/format'
import {
  eventStatusLabel,
  eventStatusTagClass,
  eventStatusTagType,
  shortEventId,
} from '../utils/eventFormat'
import RedactedText from './RedactedText.vue'

const props = defineProps<{ taskId: number }>()
const router = useRouter()

const detail = ref<TaskDetail | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)
const resumeLoading = ref(false)
const unlockError = ref<string | null>(null)
const resumeNotice = ref<string | null>(null)
const expandedSteps = ref<Record<number, boolean>>({})
// 解锁并继续（unlock + resume）需 OPERATOR+：前端禁用仅提示，服务端 403 为准
const canOperate = computed(() => hasRole('OPERATOR'))
// 解锁原因选填，写入主工程 /api/admin/unlock 的审计 detail
const unlockReason = ref('')

// 4b 备注区状态：列表按 id 升序，OBSERVER 只读（无输入框），OPERATOR+ 可添加
const notes = ref<TaskNote[]>([])
const notesLoading = ref(false)
const notesError = ref<string | null>(null)
const noteDraft = ref('')
const noteSubmitting = ref(false)
let notesRequestSeq = 0

async function fetchNotes(taskId: number): Promise<void> {
  const requestId = ++notesRequestSeq
  notesLoading.value = true
  try {
    const list = await listTaskNotes(taskId)
    if (!mounted || requestId !== notesRequestSeq || props.taskId !== taskId) return
    notes.value = list
    notesError.value = null
  } catch (e) {
    if (!mounted || requestId !== notesRequestSeq || props.taskId !== taskId) return
    notesError.value = `加载备注失败：${describeError(e)}`
  } finally {
    if (requestId === notesRequestSeq) notesLoading.value = false
  }
}

// 添加备注：前端只做 1..1000 字必填校验，服务端仍是准绳（400 NOTE_INVALID / 403）
async function submitNote(): Promise<void> {
  if (noteSubmitting.value || !canOperate.value) return
  const text = noteDraft.value.trim()
  if (!text) {
    notesError.value = '备注内容不能为空'
    return
  }
  if (text.length > 1000) {
    notesError.value = '备注内容不能超过 1000 字'
    return
  }
  const taskId = props.taskId
  noteSubmitting.value = true
  try {
    await addTaskNote(taskId, text)
    if (!mounted || props.taskId !== taskId) return
    noteDraft.value = ''
    notesError.value = null
    ElMessage.success('备注已添加')
    await fetchNotes(taskId)
  } catch (e) {
    if (!mounted || props.taskId !== taskId) return
    notesError.value = `添加备注失败：${describeError(e)}`
  } finally {
    noteSubmitting.value = false
  }
}

// 详情轮询定时器：约 2 秒一次；任务到 CONCLUDED/BUDGET_EXCEEDED 后停止；组件卸载必须清零
let detailTimer: number | undefined
let pollGeneration = 0
let requestSeq = 0
let latestRequestId = 0
let inFlightRequestId = 0
let mounted = true

function stopPolling(): void {
  if (detailTimer !== undefined) {
    window.clearInterval(detailTimer)
    detailTimer = undefined
  }
}

// 主状态链 CREATED→PLANNING→INVESTIGATING→WAITING_HUMAN→VERIFYING→CONCLUDED；
// BUDGET_EXCEEDED 不在主链上，单独用警告标签显示，不硬塞进流转条
const flowSteps = TASK_FLOW_CHAIN.map((code) => ({ code, label: taskStatusLabel(code) }))
const currentFlowIndex = computed(() => {
  if (!detail.value) return -1
  return (TASK_FLOW_CHAIN as readonly string[]).indexOf(detail.value.status)
})

// 来源事件：后端按 login_event.task_id 反查（id 升序）；is_merged=false 为建单事件、true 为防风暴合并事件
const sourceEvents = computed(() => detail.value?.source_events ?? [])

function goEvent(eventId: string): void {
  void router.push({ path: '/events', query: { focus: eventId } })
}

interface StepDisplay {
  icon: string
  label: string
  cls: string
}

// "执行中"只能前端推断：后端步骤状态只有 PENDING/DONE/WAITING_HUMAN/DENIED/SKIPPED，
// 没有 RUNNING 状态。推断口径：任务 status=INVESTIGATING 时，按 seq 最小的 PENDING 步骤显示为当前执行中（◐），
// 其余 PENDING 显示待执行（○）。
const firstPendingSeq = computed<number | null>(() => {
  if (!detail.value || detail.value.status !== 'INVESTIGATING') return null
  const pending = detail.value.steps
    .filter((s) => s.status === 'PENDING')
    .map((s) => s.seq)
    .sort((a, b) => a - b)
  return pending.length > 0 ? pending[0] : null
})

function stepDisplay(step: TaskStep): StepDisplay {
  switch (step.status) {
    case 'DONE':
      return { icon: '✓', label: '已完成', cls: 'st-done' }
    case 'WAITING_HUMAN':
      return { icon: '⏸', label: '等待人工', cls: 'st-human' }
    case 'DENIED':
      return { icon: '✕', label: '被拒绝', cls: 'st-denied' }
    case 'SKIPPED':
      return { icon: '⊘', label: '已跳过', cls: 'st-skipped' }
    case 'PENDING':
      if (firstPendingSeq.value === step.seq) {
        return { icon: '◐', label: '当前执行中（前端推断）', cls: 'st-running' }
      }
      return { icon: '○', label: '待执行', cls: 'st-pending' }
    default:
      return { icon: '?', label: step.status, cls: 'st-unknown' }
  }
}

function toggleStep(id: number): void {
  expandedSteps.value = { ...expandedSteps.value, [id]: !expandedSteps.value[id] }
}

async function fetchDetail(showLoading = false, force = false): Promise<void> {
  // 同一任务轮询避免并发堆积；切单/初始化用 force 绕过旧任务仍在途的阻塞
  if (!force && inFlightRequestId !== 0) return
  const requestId = ++requestSeq
  latestRequestId = requestId
  inFlightRequestId = requestId
  const taskId = props.taskId
  if (showLoading && !detail.value) loading.value = true
  try {
    const data = await getTask(taskId)
    // 只接受“最新一次请求且仍挂载、仍看同一任务”的响应，避免切单后旧响应覆盖新任务
    if (!mounted || requestId !== latestRequestId || taskId !== props.taskId) return
    detail.value = data
    error.value = null
    if (isTerminalStatus(data.status)) stopPolling()
  } catch (e) {
    if (!mounted || requestId !== latestRequestId || taskId !== props.taskId) return
    // 保留已有数据只提示刷新失败，避免白屏
    error.value = detail.value
      ? `刷新任务详情失败：${describeError(e)}`
      : `加载任务详情失败：${describeError(e)}`
  } finally {
    if (requestId === inFlightRequestId) inFlightRequestId = 0
    if (mounted && requestId === latestRequestId) loading.value = false
  }
}

function startPolling(): void {
  stopPolling()
  const generation = pollGeneration
  detailTimer = window.setInterval(() => {
    if (!mounted || generation !== pollGeneration) return
    void fetchDetail()
  }, 2000)
}

async function init(): Promise<void> {
  const generation = ++pollGeneration
  stopPolling()
  // 使旧任务的在途响应失效，避免切单时旧数据覆盖新任务或旧终态停掉新任务轮询
  latestRequestId = ++requestSeq
  inFlightRequestId = 0
  detail.value = null
  error.value = null
  unlockError.value = null
  resumeNotice.value = null
  expandedSteps.value = {}
  notes.value = []
  notesError.value = null
  noteDraft.value = ''
  notesRequestSeq += 1
  loading.value = true
  await fetchDetail(true, true)
  if (!mounted || generation !== pollGeneration) return
  // 首次加载失败时继续轮询重试；若已拿到终态则 fetchDetail 内已停掉，不再重启
  const loaded = detail.value as TaskDetail | null
  if (!loaded || !isTerminalStatus(loaded.status)) startPolling()
  // 备注独立拉取：不阻塞详情展示，也不随 2 秒详情轮询放大请求
  // 审查修复：即使首次详情加载失败也拉备注，避免恢复后仍误显示“暂无备注”
  void fetchNotes(props.taskId)
}

async function unlockAndResume(): Promise<void> {
  const current = detail.value
  if (!current || resumeLoading.value) return
  if (!canOperate.value) {
    unlockError.value = '当前角色为只读观察员（OBSERVER），无权解锁或继续任务（需要 OPERATOR 及以上角色）'
    return
  }
  const taskId = current.id
  const username = (current.target_username ?? '').trim()
  unlockError.value = null
  resumeNotice.value = null
  if (!username) {
    unlockError.value = '任务缺少 target_username，无法解锁'
    return
  }
  resumeLoading.value = true
  try {
    // 第一步：解锁必须走主工程 /api/admin/unlock（经 /agent-api 代理，字段 unlocked）；reason 选填写入审计
    let unlockOk = false
    let unlockFailReason = ''
    try {
      const reason = unlockReason.value.trim()
      const unlockRes = await unlockAccount(username, reason || undefined)
      if (!mounted || props.taskId !== taskId) return
      unlockOk = unlockRes.unlocked
      unlockFailReason = unlockRes.error || '主工程返回 unlocked=false'
    } catch (e) {
      if (!mounted || props.taskId !== taskId) return
      unlockError.value = `解锁请求失败：${describeError(e)}`
      return
    }
    if (!unlockOk) {
      // unlocked=false 或带 error：停下并显示错误，绝不继续 resume 假装成功
      unlockError.value = `解锁失败，未调用 resume：${unlockFailReason}`
      return
    }
    // 第二步：只有 unlocked=true 才调用 resume；resume 可能要等模型数十秒，期间轮询继续刷新详情
    try {
      const updated = await resumeTask(taskId)
      if (!mounted || props.taskId !== taskId) return
      // 作废在途轮询结果，避免旧的 WAITING_HUMAN 覆盖 resume 返回的新状态
      latestRequestId = ++requestSeq
      inFlightRequestId = 0
      detail.value = updated
      error.value = null
      if (isTerminalStatus(updated.status)) {
        stopPolling()
        resumeNotice.value = `任务已收尾：${taskStatusLabel(updated.status)}`
      } else {
        resumeNotice.value = `已解锁并继续，当前状态：${taskStatusLabel(updated.status)}`
      }
    } catch (e) {
      if (!mounted || props.taskId !== taskId) return
      unlockError.value = `已解锁，但继续执行（resume）失败：${describeError(e)}`
    }
  } finally {
    resumeLoading.value = false
  }
}

watch(
  () => props.taskId,
  () => {
    if (mounted) void init()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  mounted = false
  pollGeneration += 1
  stopPolling()
})
</script>

<template>
  <el-card class="task-detail-card" shadow="never">
    <template #header>
      <div class="detail-head">
        <strong>任务详情 #{{ props.taskId }}</strong>
        <span v-if="detail" class="muted">每 2 秒自动刷新（终态停止）</span>
      </div>
    </template>

    <div v-if="loading && !detail" v-loading="true" element-loading-text="加载任务详情中…" class="loading-box"></div>

    <template v-else-if="detail">
      <el-alert
        v-if="error"
        type="warning"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="error"
      />

      <div class="detail-meta">
        <div class="meta-row">
          <span class="meta-label">目标用户</span>
          <span class="meta-value">{{ detail.target_username }}</span>
        </div>
        <div class="meta-row">
          <span class="meta-label">任务状态</span>
          <el-tag type="warning">{{ taskStatusLabel(detail.status) }}（{{ detail.status }}）</el-tag>
        </div>
        <div class="meta-row">
          <span class="meta-label">负责人</span>
          <span class="meta-value">
            <template v-if="detail.assignee">
              <el-tag size="small" type="primary">{{ detail.assignee }}</el-tag>
              <span v-if="detail.assigned_at" class="muted small assigned-at">
                认领/转派时间：{{ formatBackendTime(detail.assigned_at) }}
              </span>
            </template>
            <span v-else class="muted">未认领</span>
          </span>
        </div>
        <div class="meta-row">
          <span class="meta-label">等待时长 / SLA</span>
          <span class="meta-value">
            <template v-if="detail.status === 'WAITING_HUMAN'">
              <span class="mono">已等待 {{ formatWaitingDuration(detail.waiting_seconds) }}</span>
              <el-tag size="small" :type="slaLevelTagType(detail.sla_level)" class="sla-tag">
                {{ slaLevelLabel(detail.sla_level) }}
              </el-tag>
              <span v-if="detail.waiting_since" class="muted small">
                waiting_since：{{ formatBackendTime(detail.waiting_since) }}
              </span>
            </template>
            <span v-else class="muted">—（仅 WAITING_HUMAN 计算等待时长与 SLA）</span>
          </span>
        </div>
        <div class="meta-row">
          <span class="meta-label">计划来源</span>
          <el-tag :type="isPlaybook(detail.plan_source) ? 'success' : 'info'">
            {{ planSourceLabel(detail.plan_source) }}
          </el-tag>
        </div>
        <div class="meta-row">
          <span class="meta-label">模型绑定</span>
          <span class="meta-value">
            <template v-if="detail.model_config_id !== null && detail.model_config_id !== undefined">
              <span class="mono">{{ detail.model_config_name || '配置#' + detail.model_config_id }}</span>
              <span class="muted">
                （config_id={{ detail.model_config_id }} · v{{ detail.model_version ?? '未记录' }}）
              </span>
            </template>
            <span v-else class="muted">未记录（历史任务）</span>
          </span>
        </div>
        <div class="meta-row">
          <span class="meta-label">来源事件</span>
          <span class="meta-value">
            <template v-if="sourceEvents.length > 0">
              <div v-for="ev in sourceEvents" :key="ev.event_id" class="source-event-item">
                <el-tag size="small" :type="ev.is_merged ? 'warning' : 'success'">
                  {{ ev.is_merged ? '合并事件' : '建单事件' }}
                </el-tag>
                <a
                  class="event-link mono"
                  href="#"
                  :title="`查看事件详情 ${ev.event_id}`"
                  @click.prevent="goEvent(ev.event_id)"
                >{{ shortEventId(ev.event_id) }}</a>
                <span class="mono small">{{ ev.fail_reason }}</span>
                <el-tag
                  size="small"
                  :type="eventStatusTagType(ev.process_status)"
                  :class="eventStatusTagClass(ev.process_status)"
                >
                  {{ eventStatusLabel(ev.process_status) }}
                </el-tag>
                <span class="muted small">{{ formatBackendTime(ev.received_at) }}</span>
              </div>
              <div class="muted small source-note">
                后端按 login_event.task_id 反查（id 升序）：首条为建单事件，其余为防风暴合并事件；点击事件 ID 跳事件流详情。
              </div>
            </template>
            <span v-else class="muted">无（手动建单或历史任务无来源事件）</span>
          </span>
        </div>
        <div class="meta-row">
          <span class="meta-label">提单人</span>
          <span class="meta-value">{{ detail.user_id }}</span>
        </div>
        <div class="meta-row">
          <span class="meta-label">问题</span>
          <span class="meta-value text-pre"><RedactedText :text="detail.problem" /></span>
        </div>
        <div class="meta-row">
          <span class="meta-label">创建 / 更新</span>
          <span class="meta-value">
            {{ formatBackendTime(detail.created_at) }} / {{ formatBackendTime(detail.updated_at) }}
            <span class="muted">（后端时间，UTC 渲染，已知挂账）</span>
          </span>
        </div>
      </div>

      <div v-if="detail.status === 'WAITING_HUMAN'" class="human-action">
        <div class="human-text">
          <strong>任务在等待人工处理</strong>
          <div class="muted">
            点击按钮将先调主工程 /api/admin/unlock 解锁 {{ detail.target_username }}，只有 unlocked=true 才会调用
            resume；模型处理期间按钮禁用并持续轮询详情。
          </div>
          <div class="muted">
            解锁并继续需 OPERATOR 及以上角色；当前角色无权限时按钮禁用（服务端仍会返回 403 兜底）。
          </div>
          <el-input
            v-model="unlockReason"
            size="small"
            maxlength="200"
            clearable
            class="unlock-reason"
            placeholder="解锁原因（选填，写入审计 detail）"
            :disabled="!canOperate || resumeLoading"
          />
        </div>
        <el-button
          type="warning"
          :loading="resumeLoading"
          :disabled="resumeLoading || !canOperate"
          :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
          @click="unlockAndResume"
        >
          {{ resumeLoading ? '解锁并继续中（模型处理中，请稍候…）' : '解锁并继续' }}
        </el-button>
      </div>
      <el-alert
        v-if="unlockError"
        type="error"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="unlockError"
      />
      <el-alert
        v-if="resumeNotice"
        type="success"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="resumeNotice"
      />

      <!-- 状态流转条 -->
      <section class="detail-section">
        <div class="section-title">状态流转</div>
        <div class="flow-bar">
          <template v-for="(s, idx) in flowSteps" :key="s.code">
            <div
              class="flow-node"
              :class="{ active: idx === currentFlowIndex, passed: currentFlowIndex > idx }"
            >
              <span class="flow-dot">{{ idx + 1 }}</span>
              <span class="flow-text">
                <span class="flow-label">{{ s.label }}</span>
                <span class="flow-code mono">{{ s.code }}</span>
              </span>
            </div>
            <div
              v-if="idx < flowSteps.length - 1"
              class="flow-line"
              :class="{ passed: currentFlowIndex > idx }"
            ></div>
          </template>
        </div>
        <div v-if="detail.status === 'BUDGET_EXCEEDED'" class="budget-line">
          <el-tag type="warning" effect="dark">BUDGET_EXCEEDED · 预算超限（不在主状态链上）</el-tag>
        </div>
        <div
          v-else-if="currentFlowIndex === -1"
          class="budget-line"
        >
          <el-tag type="info">当前状态 {{ detail.status }} 不在主状态链上</el-tag>
        </div>
      </section>

      <!-- 结论区 -->
      <section class="detail-section">
        <div class="section-title">结论区</div>
        <div class="conclusion-box">
          <div class="conclusion-label">conclusion</div>
          <p v-if="detail.conclusion" class="text-pre"><RedactedText :text="detail.conclusion" /></p>
          <p v-else class="muted">暂无结论（任务尚未收尾）</p>
          <div class="conclusion-label">open_items</div>
          <p v-if="detail.open_items" class="text-pre"><RedactedText :text="detail.open_items" /></p>
          <p v-else class="muted">暂无未完成事项字段</p>
        </div>
      </section>

      <!-- 4b 协作备注区：OBSERVER 只读，OPERATOR+ 可添加；内容按查看者角色已脱敏 -->
      <section class="detail-section">
        <div class="section-title">
          协作备注（{{ notes.length }} 条）
          <el-button link type="primary" size="small" :loading="notesLoading" @click="fetchNotes(props.taskId)">
            刷新备注
          </el-button>
        </div>
        <el-alert
          v-if="notesError"
          type="error"
          :closable="false"
          show-icon
          class="inline-alert"
          :title="notesError"
        />
        <div v-if="notesLoading && notes.length === 0" class="muted small">备注加载中…</div>
        <el-empty v-else-if="notes.length === 0" description="暂无备注" :image-size="50" />
        <div v-else class="note-list">
          <div v-for="note in notes" :key="note.id" class="note-item">
            <div class="note-head">
              <span class="mono note-author">{{ note.author }}</span>
              <span class="muted small">#{{ note.id }} · {{ formatBackendTime(note.created_at) }}</span>
            </div>
            <div class="note-content text-pre"><RedactedText :text="note.content" /></div>
          </div>
        </div>
        <div v-if="canOperate" class="note-form">
          <el-input
            v-model="noteDraft"
            type="textarea"
            :rows="2"
            maxlength="1000"
            show-word-limit
            placeholder="填写协作备注（1–1000 字，按 Enter 换行）"
            :disabled="noteSubmitting"
          />
          <el-button type="primary" size="small" :loading="noteSubmitting" class="note-submit" @click="submitNote">
            添加备注
          </el-button>
        </div>
        <div v-else class="muted small note-readonly">
          只读观察员（OBSERVER）仅可查看备注；添加备注需 OPERATOR 及以上角色（服务端 403 兜底）。
        </div>
      </section>

      <!-- 步骤清单 -->
      <section class="detail-section">
        <div class="section-title">
          步骤清单（{{ detail.steps.length }} 步）
          <span class="legend">
            ○ 待执行 · ◐ 当前执行中（前端推断）· ✓ 完成 · ⏸ 等待人工 · ✕ 被拒绝 · ⊘ 已跳过
          </span>
        </div>
        <div class="legend-note muted">
          后端步骤状态只有 PENDING/DONE/WAITING_HUMAN/DENIED/SKIPPED，没有 RUNNING；任务为 INVESTIGATING
          时，第一个 PENDING 步骤按“当前执行中”展示，属于前端推断。
        </div>
        <el-empty v-if="detail.steps.length === 0" description="暂无步骤" :image-size="60" />
        <div v-for="step in detail.steps" :key="step.id" class="step-item">
          <div class="step-head">
            <span class="step-icon" :class="stepDisplay(step).cls">{{ stepDisplay(step).icon }}</span>
            <span class="step-seq mono">#{{ step.seq }}</span>
            <el-tag size="small" :class="'step-tag ' + stepDisplay(step).cls">
              {{ stepDisplay(step).label }}
            </el-tag>
            <span class="step-raw mono muted">{{ step.status }}</span>
            <span class="step-tool mono">{{ step.tool_name || '—' }}</span>
          </div>
          <!-- 4b 证据可信度与来源：后端给字段，前端只展示；tooltip 展示确定性判定规则 -->
          <div class="step-cred">
            <el-tooltip
              :content="CREDIBILITY_RULES[step.credibility ?? ''] || '后端未给出该步骤的判定规则说明'"
              placement="top"
            >
              <el-tag size="small" :type="credibilityTagType(step.credibility)" effect="plain">
                {{ credibilityLabel(step.credibility, step.credibility_label) }}
              </el-tag>
            </el-tooltip>
            <span class="source-label muted small">来源：{{ step.source_label || '未知' }}</span>
            <el-tag v-if="step.redacted" size="small" type="danger" effect="plain">已脱敏</el-tag>
          </div>
          <div class="step-action text-pre"><RedactedText :text="step.action" /></div>
          <div v-if="step.expected" class="step-expected">
            <span class="io-label">expected</span>
            <span class="text-pre"><RedactedText :text="step.expected" /></span>
          </div>
          <div class="step-io">
            <div class="io-item">
              <span class="io-label">evidence</span>
              <template v-if="step.evidence">
                <div
                  v-if="expandedSteps[step.id]"
                  class="io-text text-pre mono"
                  :class="{ 'redacted-block': step.redacted }"
                ><RedactedText :text="step.evidence" /></div>
                <div
                  v-else
                  class="io-preview text-pre mono"
                  :class="{ 'redacted-block': step.redacted }"
                  @click="toggleStep(step.id)"
                ><RedactedText :text="step.evidence" /></div>
              </template>
              <span v-else class="muted">—</span>
            </div>
            <div class="io-item">
              <span class="io-label">finding</span>
              <template v-if="step.finding">
                <div
                  v-if="expandedSteps[step.id]"
                  class="io-text text-pre"
                  :class="{ 'redacted-block': step.redacted }"
                ><RedactedText :text="step.finding" /></div>
                <div
                  v-else
                  class="io-preview text-pre"
                  :class="{ 'redacted-block': step.redacted }"
                  @click="toggleStep(step.id)"
                ><RedactedText :text="step.finding" /></div>
              </template>
              <span v-else class="muted">—</span>
            </div>
            <el-button link type="primary" size="small" @click="toggleStep(step.id)">
              {{ expandedSteps[step.id] ? '收起 evidence / finding' : '展开 evidence / finding' }}
            </el-button>
          </div>
        </div>
      </section>

      <!-- 工具调用审计：有则折叠展示原文要点 -->
      <section v-if="detail.tool_calls && detail.tool_calls.length > 0" class="detail-section">
        <details class="tool-calls">
          <summary>工具调用审计 tool_calls（{{ detail.tool_calls.length }} 条，点击展开原文）</summary>
          <div v-for="call in detail.tool_calls" :key="call.id" class="tool-call-item">
            <div class="tool-call-head">
              <span class="mono">{{ call.tool_name }}</span>
              <el-tag size="small" :type="call.status === 'OK' ? 'success' : 'danger'">{{ call.status }}</el-tag>
              <span class="muted">target: {{ call.target ?? '—' }}</span>
              <span class="muted">duration_ms: {{ call.duration_ms ?? '—' }}</span>
              <span class="muted">output_size: {{ call.output_size ?? '—' }}</span>
              <span class="muted">step_id: {{ call.step_id ?? '—' }}</span>
            </div>
            <div class="tool-call-time muted">created_at: {{ formatBackendTime(call.created_at) }}（后端时间，UTC 渲染，已知挂账）</div>
            <div class="tool-call-error">
              <span class="io-label">error</span>
              <span v-if="call.error" class="text-pre mono"><RedactedText :text="call.error" /></span>
              <span v-else class="muted">—</span>
            </div>
          </div>
        </details>
      </section>
    </template>

    <div v-else class="error-box">
      <el-alert type="error" :closable="false" show-icon :title="error || '任务加载失败'" />
      <el-button class="retry-btn" @click="init">重试加载</el-button>
    </div>
  </el-card>
</template>

<style scoped>
.detail-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.loading-box {
  min-height: 180px;
}

.inline-alert {
  margin-bottom: 10px;
}

.detail-meta {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
}

.meta-row {
  display: flex;
  gap: 10px;
  font-size: 13px;
}

.meta-label {
  flex: 0 0 86px;
  color: #6b7280;
}

.meta-value {
  flex: 1;
  min-width: 0;
}

.source-event-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}

.source-note {
  margin-top: 2px;
}

.event-link {
  color: #2563eb;
  text-decoration: none;
}

.event-link:hover {
  text-decoration: underline;
}

.small {
  font-size: 12px;
}

.human-action {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px;
  border: 1px solid #f59e0b;
  background: #fffbeb;
  border-radius: 8px;
  margin-bottom: 12px;
}

.human-text {
  flex: 1;
  min-width: 240px;
  font-size: 13px;
}

.unlock-reason {
  margin-top: 6px;
  max-width: 320px;
}

.detail-section {
  margin-top: 16px;
}

.section-title {
  font-weight: 600;
  margin-bottom: 8px;
  color: #374151;
}

.legend {
  font-weight: 400;
  font-size: 12px;
  color: #6b7280;
  margin-left: 8px;
}

.legend-note {
  font-size: 12px;
  margin-bottom: 8px;
}

.flow-bar {
  display: flex;
  align-items: center;
  overflow-x: auto;
  padding: 6px 0 10px;
}

.flow-node {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 0 0 auto;
  opacity: 0.55;
}

.flow-node.passed {
  opacity: 0.9;
}

.flow-node.active {
  opacity: 1;
}

.flow-dot {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 1px solid #9ca3af;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: #6b7280;
  background: #fff;
}

.flow-node.passed .flow-dot {
  border-color: #16a34a;
  color: #16a34a;
}

.flow-node.active .flow-dot {
  border-color: #2563eb;
  background: #2563eb;
  color: #fff;
  font-weight: 700;
}

.flow-text {
  display: flex;
  flex-direction: column;
  font-size: 12px;
  line-height: 1.3;
}

.flow-label {
  font-weight: 600;
}

.flow-code {
  font-size: 10px;
  color: #6b7280;
}

.flow-line {
  flex: 1 0 20px;
  height: 2px;
  background: #e5e7eb;
  margin: 0 6px;
}

.flow-line.passed {
  background: #16a34a;
}

.budget-line {
  margin-top: 6px;
}

.conclusion-box {
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 10px 12px;
}

.conclusion-label {
  font-size: 12px;
  color: #6b7280;
  margin-top: 6px;
  font-family: Consolas, Menlo, monospace;
}

.conclusion-box p {
  margin: 4px 0 0;
}

.step-item {
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 10px 12px;
  margin-bottom: 10px;
  background: #fff;
}

.step-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.step-icon {
  font-size: 16px;
  font-weight: 700;
  width: 20px;
  text-align: center;
}

.st-done {
  color: #16a34a;
}

.st-human {
  color: #d97706;
}

.st-running {
  color: #2563eb;
}

.st-pending {
  color: #9ca3af;
}

.st-denied {
  color: #dc2626;
}

.st-skipped {
  color: #6b7280;
}

.st-unknown {
  color: #7c3aed;
}

.step-tag.st-denied {
  border-color: #fca5a5;
  background: #fef2f2;
}

.step-tag.st-skipped {
  border-color: #d1d5db;
  background: #f3f4f6;
}

.step-tool {
  font-size: 12px;
  background: #f3f4f6;
  padding: 1px 6px;
  border-radius: 4px;
}

.step-raw {
  font-size: 11px;
}

.step-action {
  margin-top: 6px;
  font-weight: 600;
}

.step-expected {
  display: flex;
  gap: 8px;
  margin-top: 6px;
  font-size: 13px;
}

.step-io {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed #e5e7eb;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.io-item {
  display: flex;
  gap: 8px;
  font-size: 12px;
  min-width: 0;
}

.io-label {
  flex: 0 0 70px;
  color: #6b7280;
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
}

.io-item > .text-pre,
.io-item > .io-preview,
.io-item > .io-text {
  flex: 1;
  min-width: 0;
}

.io-preview {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  color: #374151;
  cursor: pointer;
}

.io-text {
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 4px;
  padding: 6px 8px;
  max-height: 240px;
  overflow: auto;
}

.tool-calls summary {
  cursor: pointer;
  font-weight: 600;
  color: #374151;
}

.tool-call-item {
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 8px 10px;
  margin-top: 8px;
  font-size: 12px;
}

.tool-call-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.tool-call-time {
  margin-top: 4px;
  font-size: 11px;
}

.tool-call-error {
  display: flex;
  gap: 8px;
  margin-top: 4px;
}

.error-box {
  padding: 8px 0;
}

.retry-btn {
  margin-top: 10px;
}

/* ===== 4b 协作 / 可信度 / 脱敏样式 ===== */
.assigned-at {
  margin-left: 6px;
}

.sla-tag {
  margin: 0 6px;
}

.step-cred {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin: 4px 0 2px 26px;
}

.source-label {
  font-size: 12px;
}

.redacted-block {
  background: #fff5f5;
  border-left: 3px solid #f87171;
  padding-left: 6px;
  border-radius: 3px;
}

.note-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 10px;
}

.note-item {
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 8px 10px;
  background: #fafafa;
}

.note-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 4px;
}

.note-author {
  font-weight: 600;
  font-size: 12px;
}

.note-content {
  font-size: 13px;
  line-height: 1.5;
}

.note-form {
  display: flex;
  align-items: flex-end;
  gap: 8px;
}

.note-submit {
  flex: 0 0 auto;
}

.note-readonly {
  margin-top: 4px;
}
</style>
