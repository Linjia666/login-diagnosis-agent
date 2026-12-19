<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { listTasks } from '../api/agent'
import { describeError } from '../api/http'
import type { TaskSummary } from '../types'
import {
  formatBackendTime,
  isPlaybook,
  planSourceLabel,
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

// 列表轮询定时器：约 3 秒一次；只展示最近 50 条；页面卸载必须清理
let listTimer: number | undefined
let listInFlight = false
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
  return classes.join(' ')
}

async function fetchList(showLoading = false): Promise<void> {
  if (listInFlight) return
  listInFlight = true
  if (showLoading) listLoading.value = true
  try {
    const list = await listTasks()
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
  }
}

onMounted(() => {
  void fetchList(true)
  listTimer = window.setInterval(() => {
    void fetchList()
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
      <el-col :xs="24" :lg="10">
        <el-card shadow="never" class="list-card">
          <template #header>
            <div class="board-head">
              <strong>Agent 任务看板</strong>
              <el-button size="small" :loading="listLoading" @click="fetchList(true)">手动刷新</el-button>
            </div>
            <div class="board-sub muted">
              共 {{ total }} 条任务，仅展示最近 50 条（按 id 倒序，后端全量返回、无分页参数）；每 3 秒自动刷新。
            </div>
          </template>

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
            <el-empty v-if="visibleTasks.length === 0 && !listError" description="暂无任务" :image-size="70" />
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
              <el-table-column label="ID" width="112">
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
              <el-table-column prop="target_username" label="target_username" min-width="120" show-overflow-tooltip />
              <el-table-column label="plan_source" min-width="180">
                <template #default="{ row }">
                  <el-tag size="small" :type="isPlaybook(row.plan_source) ? 'success' : 'info'">
                    {{ planSourceLabel(row.plan_source) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="status" width="128">
                <template #default="{ row }">
                  <el-tag size="small" :type="statusTagType(row.status)">
                    {{ taskStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="created_at（UTC 渲染，已知挂账）" min-width="206">
                <template #default="{ row }">
                  <span class="mono time-cell">{{ formatBackendTime(row.created_at) }}</span>
                </template>
              </el-table-column>
            </el-table>
            <div class="table-foot muted">
              提示：时间字段后端按 UTC 序列化（已知挂账），此处原样展示，未做时区换算。
            </div>
          </template>
        </el-card>
      </el-col>

      <el-col :xs="24" :lg="14">
        <TaskDetailPanel v-if="selectedId !== null" :task-id="selectedId" />
        <el-card v-else shadow="never" class="detail-placeholder">
          <el-empty description="点击左侧任意任务查看详情：状态流转、步骤证据链与结论" :image-size="80" />
        </el-card>
      </el-col>
    </el-row>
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

.task-table :deep(.row-selected td) {
  background: #eff6ff !important;
}

.new-tag {
  margin-left: 4px;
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
</style>
