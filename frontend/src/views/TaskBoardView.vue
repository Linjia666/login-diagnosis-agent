<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  assignTask,
  claimTask,
  listAssignees,
  listTasks,
} from '../api/agent'
import { describeError } from '../api/http'
import { consoleState, hasRole } from '../auth/consoleSession'
import type { AssignableUser, TaskSummary } from '../types'
import {
  formatBackendTime,
  formatWaitingDuration,
  isPlaybook,
  planSourceLabel,
  slaLevelLabel,
  slaLevelTagType,
  taskStatusLabel,
} from '../utils/format'
import TaskDetailPanel from '../components/TaskDetailPanel.vue'

const route = useRoute()
const router = useRouter()

const tasks = ref<TaskSummary[]>([])
const total = ref(0)
const listLoading = ref(true)
const listError = ref<string | null>(null)
const newTaskIds = ref<number[]>([])
const selectedId = ref<number | null>(null)

// 4b 筛选：负责人（全部/我的/未认领）与只看等待人工；切换筛选后重新拉取并重置 NEW 基线
const assigneeFilter = ref<'all' | 'me' | 'unassigned'>('all')
const onlyWaiting = ref(false)

// 4b 等待人工超时计数：单独用 only_waiting=true 查全量等待人工任务，按 sla_level=OVERDUE 计数（后端判定，前端只计数）
const waitingTotal = ref(0)
const overdueCount = ref(0)
let summaryInFlight = false

// 4b 权限：认领/转派需 OPERATOR+；ADMIN 可强制认领他人已认领的任务（后端 409/强制口径为准）
const canOperate = computed(() => hasRole('OPERATOR'))
const isAdmin = computed(() => consoleState.user?.role === 'ADMIN')
const currentUsername = computed(() => consoleState.user?.username ?? '')

// 4b 认领交互状态
const claimingId = ref<number | null>(null)

// 4b 转派弹窗状态
const assignDialogVisible = ref(false)
const assignTargetTask = ref<TaskSummary | null>(null)
const assignees = ref<AssignableUser[]>([])
const assigneesLoading = ref(false)
const assignSubmitting = ref(false)
const assignError = ref<string | null>(null)
const assignForm = reactive({ assignee: '', reason: '' })

// 列表轮询定时器：约 3 秒一次；只展示最近 50 条；页面卸载必须清理
let listTimer: number | undefined
let listInFlight = false
let refreshQueued = false
// 首次加载时的最大任务 id 作为基线，之后新出现的 id 高亮 NEW
let baselineMaxId: number | null = null

const visibleTasks = computed(() => tasks.value.slice(0, 50))

function parseFocusId(): number | null {
  const raw = route.query.focus
  const val = Array.isArray(raw) ? raw[0] : raw
  if (!val) return null
  const n = Number(val)
  return Number.isFinite(n) && n > 0 ? n : null
}

watch(
  () => route.query.focus,
  () => {
    const id = parseFocusId()
    if (id !== null && id !== selectedId.value) selectedId.value = id
  },
  { immediate: true },
)

// 切换筛选：重置 NEW 基线与高亮，立即按新条件刷新
watch([assigneeFilter, onlyWaiting], () => {
  baselineMaxId = null
  newTaskIds.value = []
  void fetchList(true)
})

function selectTask(id: number): void {
  selectedId.value = id
  if (parseFocusId() !== id) {
    void router.replace({ path: '/tasks', query: { ...route.query, focus: String(id) } })
  }
}

function statusTagType(status: string): 'success' | 'info' | 'warning' | 'danger' | 'primary' {
  switch (status) {
    case 'CONCLUDED':
      return 'success'
    case 'WAITING_HUMAN':
      return 'warning'
    case 'BUDGET_EXCEEDED':
      return 'danger'
    case 'INVESTIGATING':
      return 'primary'
    default:
      return 'info'
  }
}

function rowClassName({ row }: { row: TaskSummary }): string {
  const classes: string[] = []
  if (newTaskIds.value.includes(row.id)) classes.push('row-new')
  if (row.id === selectedId.value) classes.push('row-selected')
  if (row.status === 'WAITING_HUMAN' && row.sla_level === 'OVERDUE') classes.push('row-overdue')
  return classes.join(' ')
}

async function fetchList(showLoading = false): Promise<void> {
  if (listInFlight) {
    refreshQueued = true
    return
  }
  listInFlight = true
  if (showLoading) listLoading.value = true
  try {
    const list = await listTasks({
      assignee: assigneeFilter.value === 'all' ? undefined : assigneeFilter.value,
      onlyWaiting: onlyWaiting.value,
    })
    tasks.value = list
    total.value = list.length
    listError.value = null
    const maxId = list.reduce((m, t) => Math.max(m, t.id), 0)
    if (baselineMaxId === null) {
      baselineMaxId = maxId
    } else if (maxId > baselineMaxId) {
      const baseline = baselineMaxId
      const fresh = list.filter((t) => t.id > baseline)
      baselineMaxId = maxId
      for (const t of fresh) {
        if (!newTaskIds.value.includes(t.id)) newTaskIds.value.push(t.id)
      }
    }
  } catch (e) {
    // 保留已有列表数据，只显示刷新失败提示，不白屏
    listError.value = tasks.value.length > 0
      ? `刷新任务列表失败（保留上次数据）：${describeError(e)}`
      : `加载任务列表失败：${describeError(e)}`
  } finally {
    listInFlight = false
    listLoading.value = false
    if (refreshQueued) {
      refreshQueued = false
      void fetchList(false)
    }
  }
}

// 等待人工超时计数（来自 GET /api/tasks?only_waiting=true 全量真实计数，不受列表筛选影响）
async function fetchWaitingSummary(): Promise<void> {
  if (summaryInFlight) return
  summaryInFlight = true
  try {
    const waiting = await listTasks({ onlyWaiting: true })
    waitingTotal.value = waiting.length
    overdueCount.value = waiting.filter((t) => t.sla_level === 'OVERDUE').length
  } catch {
    // 概览失败保留上次计数，不打断列表
  } finally {
    summaryInFlight = false
  }
}

function showWaitingOnly(): void {
  assigneeFilter.value = 'all'
  onlyWaiting.value = true
}

// 认领按钮文案与可用性：无负责人=认领；已认领给自己=已认领（禁用）；他人认领=ADMIN 强制认领 / OPERATOR 禁用
function claimButtonText(row: TaskSummary): string {
  const assignee = (row.assignee ?? '').trim()
  if (!assignee) return '认领'
  if (assignee === currentUsername.value) return '已认领'
  return isAdmin.value ? '强制认领' : '已被认领'
}

function canClaim(row: TaskSummary): boolean {
  if (!canOperate.value || claimingId.value !== null) return false
  const assignee = (row.assignee ?? '').trim()
  if (!assignee) return true
  if (assignee === currentUsername.value) return false
  return isAdmin.value
}

async function onClaim(row: TaskSummary): Promise<void> {
  if (!canClaim(row)) return
  claimingId.value = row.id
  try {
    await claimTask(row.id)
    ElMessage.success(`已认领任务 #${row.id}`)
    await fetchList(false)
    void fetchWaitingSummary()
  } catch (e) {
    ElMessage.error(`认领失败：${describeError(e)}`)
  } finally {
    claimingId.value = null
  }
}

// 打开转派弹窗：预填当前负责人（可改选），清空理由与上次错误
async function openAssignDialog(row: TaskSummary): Promise<void> {
  assignTargetTask.value = row
  assignForm.assignee = (row.assignee ?? '').trim()
  assignForm.reason = ''
  assignError.value = null
  assignDialogVisible.value = true
  assigneesLoading.value = true
  try {
    assignees.value = await listAssignees()
  } catch (e) {
    assignees.value = []
    assignError.value = `加载候选人失败：${describeError(e)}`
  } finally {
    assigneesLoading.value = false
  }
}

async function submitAssign(): Promise<void> {
  if (!assignTargetTask.value) return
  const assignee = assignForm.assignee.trim()
  const reason = assignForm.reason.trim()
  // 前端先做必填校验（与后端 REASON_REQUIRED / INVALID_ASSIGNEE 一致，服务端仍是准绳）
  if (!assignee) {
    assignError.value = '请选择目标负责人'
    return
  }
  if (!reason) {
    assignError.value = '转派理由必填'
    return
  }
  assignError.value = null
  assignSubmitting.value = true
  try {
    await assignTask(assignTargetTask.value.id, assignee, reason)
    ElMessage.success(`任务 #${assignTargetTask.value.id} 已转派给 ${assignee}`)
    assignDialogVisible.value = false
    await fetchList(false)
    void fetchWaitingSummary()
  } catch (e) {
    assignError.value = `转派失败：${describeError(e)}`
  } finally {
    assignSubmitting.value = false
  }
}

onMounted(() => {
  void fetchList(true)
  void fetchWaitingSummary()
  listTimer = window.setInterval(() => {
    void fetchList()
    void fetchWaitingSummary()
  }, 3000)
})

onUnmounted(() => {
  if (listTimer !== undefined) {
    window.clearInterval(listTimer)
    listTimer = undefined
  }
})
</script>

<template>
  <div class="task-board">
    <el-row :gutter="16">
      <el-col :xs="24" :lg="12">
        <el-card shadow="never" class="list-card">
          <template #header>
            <div class="board-head">
              <strong>Agent 任务看板</strong>
              <el-button size="small" :loading="listLoading" @click="fetchList(true)">手动刷新</el-button>
            </div>
            <div class="board-sub muted">
              共 {{ total }} 条任务（按 id 倒序，后端全量返回、无分页参数；表格仅展示最近 50 条）；每 3 秒自动刷新。
            </div>
            <div class="filter-row">
              <el-radio-group v-model="assigneeFilter" size="small">
                <el-radio-button value="all">全部</el-radio-button>
                <el-radio-button value="me">我的</el-radio-button>
                <el-radio-button value="unassigned">未认领</el-radio-button>
              </el-radio-group>
              <el-checkbox v-model="onlyWaiting" size="small" class="waiting-check">
                只看等待人工（only_waiting=true）
              </el-checkbox>
            </div>
          </template>

          <!-- 4b 等待人工超时提醒：计数来自 only_waiting=true 全量列表的真实数据 -->
          <el-alert
            v-if="overdueCount > 0"
            type="error"
            :closable="false"
            show-icon
            class="sla-alert"
          >
            <template #title>
              <span class="sla-alert-title">
                等待人工超时 {{ overdueCount }} 条（已等待超过 2 小时），当前等待人工共 {{ waitingTotal }} 条
              </span>
              <el-button link type="danger" size="small" @click="showWaitingOnly">只看等待人工</el-button>
            </template>
          </el-alert>
          <el-alert
            v-else-if="waitingTotal > 0"
            type="warning"
            :closable="false"
            show-icon
            class="sla-alert"
            :title="`当前等待人工 ${waitingTotal} 条，暂无超时（超过 30 分钟为临近，超过 2 小时为超时）`"
          />

          <el-alert
            v-if="listError"
            :type="tasks.length > 0 ? 'warning' : 'error'"
            :closable="false"
            show-icon
            class="inline-alert"
            :title="listError"
          />
          <el-button v-if="listError && tasks.length === 0 && !listLoading" size="small" class="retry-btn" @click="fetchList(true)">
            重试加载
          </el-button>

          <div v-if="listLoading && tasks.length === 0" v-loading="true" element-loading-text="加载任务列表中…" class="loading-box"></div>

          <template v-else>
            <el-empty v-if="visibleTasks.length === 0 && !listError" description="暂无匹配任务" :image-size="70" />
            <el-table
              v-else
              :data="visibleTasks"
              row-key="id"
              :row-class-name="rowClassName"
              class="task-table"
              style="width: 100%"
              max-height="680"
              @row-click="(row: TaskSummary) => selectTask(row.id)"
            >
              <el-table-column label="ID" width="100">
                <template #default="{ row }">
                  <span class="mono">#{{ row.id }}</span>
                  <el-tag
                    v-if="newTaskIds.includes(row.id)"
                    type="danger"
                    size="small"
                    effect="dark"
                    class="new-tag"
                  >
                    NEW
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="target_username" label="target_username" min-width="100" show-overflow-tooltip />
              <el-table-column label="status" width="112">
                <template #default="{ row }">
                  <el-tag size="small" :type="statusTagType(row.status)">
                    {{ taskStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="负责人" min-width="112">
                <template #default="{ row }">
                  <template v-if="row.assignee">
                    <el-tag size="small" :type="row.assignee === currentUsername ? 'primary' : 'info'">
                      {{ row.assignee }}<span v-if="row.assignee === currentUsername">（我）</span>
                    </el-tag>
                  </template>
                  <el-tag v-else size="small" type="info" effect="plain">未认领</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="等待时长 / SLA" min-width="176">
                <template #default="{ row }">
                  <template v-if="row.status === 'WAITING_HUMAN'">
                    <div class="waiting-cell">
                      <span class="mono">已等待 {{ formatWaitingDuration(row.waiting_seconds) }}</span>
                      <el-tag size="small" :type="slaLevelTagType(row.sla_level)">
                        {{ slaLevelLabel(row.sla_level) }}
                      </el-tag>
                    </div>
                  </template>
                  <span v-else class="muted">—</span>
                </template>
              </el-table-column>
              <el-table-column label="plan_source" min-width="140">
                <template #default="{ row }">
                  <el-tag size="small" :type="isPlaybook(row.plan_source) ? 'success' : 'info'">
                    {{ planSourceLabel(row.plan_source) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="created_at（UTC 渲染，已知挂账）" min-width="170">
                <template #default="{ row }">
                  <span class="mono time-cell">{{ formatBackendTime(row.created_at) }}</span>
                </template>
              </el-table-column>
              <el-table-column v-if="canOperate" label="操作" width="136" fixed="right">
                <template #default="{ row }">
                  <div class="row-actions">
                    <el-button
                      link
                      size="small"
                      type="primary"
                      :loading="claimingId === row.id"
                      :disabled="!canClaim(row)"
                      @click.stop="onClaim(row)"
                    >
                      {{ claimButtonText(row) }}
                    </el-button>
                    <el-button link size="small" type="warning" @click.stop="openAssignDialog(row)">
                      转派
                    </el-button>
                  </div>
                </template>
              </el-table-column>
            </el-table>
            <div class="table-foot muted">
              提示：时间字段后端按 UTC 序列化（已知挂账），此处原样展示，未做时区换算。SLA 由后端按等待秒数计算（≥30 分钟临近、≥2 小时超时）。
            </div>
          </template>
        </el-card>
      </el-col>

      <el-col :xs="24" :lg="12">
        <TaskDetailPanel v-if="selectedId !== null" :task-id="selectedId" />
        <el-card v-else shadow="never" class="detail-placeholder">
          <el-empty description="点击左侧任意任务查看详情：状态流转、步骤证据链、备注与结论" :image-size="80" />
        </el-card>
      </el-col>
    </el-row>

    <!-- 4b 转派弹窗：候选人来自 GET /api/tasks/assignees（启用 OPERATOR/ADMIN），理由必填 -->
    <el-dialog v-model="assignDialogVisible" title="转派任务" width="460px" :close-on-click-modal="false">
      <div v-if="assignTargetTask" class="assign-target muted">
        任务 #{{ assignTargetTask.id }} · 目标用户 {{ assignTargetTask.target_username }} ·
        当前负责人 {{ assignTargetTask.assignee || '未认领' }}
      </div>
      <el-alert v-if="assignError" type="error" :closable="false" show-icon :title="assignError" class="assign-error" />
      <el-form label-width="84px" @submit.prevent>
        <el-form-item label="目标负责人" required>
          <el-select
            v-model="assignForm.assignee"
            placeholder="请选择 OPERATOR 或 ADMIN"
            filterable
            :loading="assigneesLoading"
            style="width: 100%"
          >
            <el-option
              v-for="u in assignees"
              :key="u.username"
              :label="`${u.username}（${u.role}）`"
              :value="u.username"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="转派理由" required>
          <el-input
            v-model="assignForm.reason"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="必填，写入 ASSIGN 审计（不得填写密码/token 等敏感信息）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="assignSubmitting" @click="assignDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="assignSubmitting" @click="submitAssign">确认转派</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.board-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.board-sub {
  margin-top: 6px;
  font-size: 12px;
}

.filter-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-top: 10px;
}

.waiting-check {
  margin-right: 0;
}

.sla-alert {
  margin-bottom: 10px;
}

.sla-alert-title {
  margin-right: 8px;
}

.inline-alert {
  margin-bottom: 10px;
}

.retry-btn {
  margin-bottom: 10px;
}

.loading-box {
  min-height: 200px;
}

.task-table :deep(.el-table__row) {
  cursor: pointer;
}

.task-table :deep(.row-new) {
  background: #fef2f2;
}

.task-table :deep(.row-new td) {
  background: #fef2f2 !important;
}

.task-table :deep(.row-overdue td) {
  background: #fff1f0 !important;
}

.task-table :deep(.row-selected td) {
  background: #eff6ff !important;
}

.new-tag {
  margin-left: 4px;
}

.waiting-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  font-size: 12px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 2px;
}

.time-cell {
  font-size: 12px;
}

.table-foot {
  margin-top: 8px;
  font-size: 12px;
}

.detail-placeholder {
  min-height: 260px;
}

.assign-target {
  margin-bottom: 10px;
  font-size: 12px;
}

.assign-error {
  margin-bottom: 10px;
}
</style>
