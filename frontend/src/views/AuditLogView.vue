<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { consoleErrorText, listAuditLogs } from '../api/console'
import { consoleState } from '../auth/consoleSession'
import type { AuditLogItem, AuditLogPage } from '../types'
import { formatBackendTime } from '../utils/format'
import RedactedText from '../components/RedactedText.vue'

// 审计日志页（OPERATOR+ 可访问）：ADMIN 可查全量；OPERATOR 仅能查看自己的日志（后端强制，越权查他人返回 403 并记审计）
const ACTION_OPTIONS = [
  'LOGIN_SUCCESS',
  'LOGIN_FAIL',
  'LOGOUT',
  'UNLOCK',
  'TASK_CREATE',
  'TASK_EXECUTE',
  'TASK_RESUME',
  // 4b 工单协作与脱敏访问审计动作
  'CLAIM',
  'ASSIGN',
  'TASK_NOTE_ADD',
  'SENSITIVE_VIEW',
  // 五期护栏触发落库审计动作（operator=system）
  'GUARDRAIL_OVERRIDE',
  'EVENT_REPROCESS',
  'MODEL_CONFIG_CREATE',
  'MODEL_CONFIG_UPDATE',
  'MODEL_CONFIG_DELETE',
  'MODEL_CONFIG_CLONE',
  'MODEL_CONFIG_TEST',
  'MODEL_CONFIG_ACTIVATE',
  'MODEL_CONFIG_ROLLBACK',
  'USER_CREATE',
  'USER_ROLE_CHANGE',
  'USER_DISABLE',
  'USER_ENABLE',
  'USER_RESET_PASSWORD',
  'ACCESS_DENIED',
]

const isAdmin = computed(() => consoleState.user?.role === 'ADMIN')

const operator = ref(isAdmin.value ? '' : consoleState.user?.username ?? '')
const action = ref('')
const dateRange = ref<[string, string] | null>(null)
const page = ref(1)
const size = ref(20)

const data = ref<AuditLogPage | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)

const items = computed<AuditLogItem[]>(() => data.value?.items ?? [])
const total = computed(() => data.value?.total ?? 0)

async function load(showLoading = false): Promise<void> {
  if (showLoading) loading.value = true
  try {
    const [from, to] = dateRange.value ?? []
    const res = await listAuditLogs({
      operator: isAdmin.value ? operator.value : undefined,
      action: action.value || undefined,
      from: from || undefined,
      to: to || undefined,
      page: page.value,
      size: size.value,
    })
    data.value = res
    error.value = null
  } catch (e) {
    error.value = consoleErrorText(e)
    if (loading.value) ElMessage.error(`加载审计日志失败：${error.value}`)
  } finally {
    loading.value = false
  }
}

function applyFilter(): void {
  page.value = 1
  void load(true)
}

function resetFilter(): void {
  operator.value = isAdmin.value ? '' : consoleState.user?.username ?? ''
  action.value = ''
  dateRange.value = null
  page.value = 1
  void load(true)
}

function onPageChange(next: number): void {
  page.value = next
  void load(true)
}

function onSizeChange(next: number): void {
  size.value = next
  page.value = 1
  void load(true)
}

// detail 字段后端存 JSON 文本（或普通文本）：能解析则美化缩进展示，否则原样展示
function prettyDetail(raw: string | null | undefined): string {
  if (!raw) return '—'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

function resultTagType(result: string): 'success' | 'danger' {
  return result === 'SUCCESS' ? 'success' : 'danger'
}

onMounted(() => {
  void load(true)
})
</script>

<template>
  <div class="audit-page">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="section-card"
      title="审计日志：记录登录/登出、越权拒绝、解锁、建单、resume、单事件重处理、模型配置写操作、用户管理操作等；ADMIN 可查看全量，OPERATOR 只能查看自己的记录（后端强制，越权查询会被拒绝并计入审计）。"
    />
    <el-alert
      v-if="!isAdmin"
      type="warning"
      :closable="false"
      show-icon
      class="section-card"
      title="当前角色为 OPERATOR：操作人筛选已锁定为你自己；按其他操作人查询会被后端拒绝（403）。"
    />

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>审计查询（共 {{ total }} 条）</strong>
          <span class="muted small">按时间倒序（created_at DESC, id DESC）分页</span>
        </div>
      </template>

      <div class="filter-bar">
        <el-input
          v-model="operator"
          placeholder="操作人用户名（留空不限）"
          clearable
          class="filter-input"
          :disabled="!isAdmin"
          @keyup.enter="applyFilter"
        />
        <el-select
          v-model="action"
          placeholder="动作（可输入筛选）"
          clearable
          filterable
          allow-create
          default-first-option
          class="filter-select"
        >
          <el-option v-for="a in ACTION_OPTIONS" :key="a" :label="a" :value="a" />
        </el-select>
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          class="filter-date"
        />
        <el-button type="primary" :loading="loading" @click="applyFilter">查询</el-button>
        <el-button :disabled="loading" @click="resetFilter">重置</el-button>
      </div>

      <el-alert v-if="error" type="error" :closable="false" show-icon class="inline-alert" :title="`加载审计日志失败：${error}`" />

      <div v-if="loading && items.length === 0" v-loading="true" element-loading-text="加载审计日志中…" class="loading-box"></div>
      <template v-else>
        <el-empty v-if="items.length === 0 && !error" description="暂无审计日志" :image-size="70" />
        <el-table v-else :data="items" row-key="id" style="width: 100%">
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="detail-box">
                <div class="detail-title">detail（脱敏后的操作详情）</div>
                <pre class="detail-pre mono"><RedactedText :text="prettyDetail(row.detail)" /></pre>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="时间" min-width="180">
            <template #default="{ row }">
              <span class="mono small">{{ formatBackendTime(row.created_at) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作人" min-width="120">
            <template #default="{ row }"><span class="mono">{{ row.operator }}</span></template>
          </el-table-column>
          <el-table-column label="角色" width="110">
            <template #default="{ row }"><span class="mono small">{{ row.role || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="动作" min-width="180">
            <template #default="{ row }"><span class="mono">{{ row.action }}</span></template>
          </el-table-column>
          <el-table-column label="目标" min-width="180">
            <template #default="{ row }">
              <span class="muted small">{{ row.target_type || '—' }}</span>
              <span v-if="row.target_id" class="mono small"> · {{ row.target_id }}</span>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="resultTagType(row.result)">{{ row.result }}</el-tag>
            </template>
          </el-table-column>
        </el-table>

        <div class="pager-row">
          <el-pagination
            :current-page="page"
            :page-size="size"
            :page-sizes="[10, 20, 50, 100]"
            :total="total"
            layout="total, sizes, prev, pager, next"
            background
            @current-change="onPageChange"
            @size-change="onSizeChange"
          />
        </div>
        <div class="table-foot muted small">点击每行左侧箭头可展开查看 detail 原文；时间字段为后端返回的数据库时间展示。</div>
      </template>
    </el-card>
  </div>
</template>

<style scoped>
.card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.filter-input {
  width: 200px;
}

.filter-select {
  width: 230px;
}

.filter-date {
  width: 280px;
}

.inline-alert {
  margin-bottom: 10px;
}

.loading-box {
  min-height: 160px;
}

.detail-box {
  padding: 4px 12px 8px 48px;
}

.detail-title {
  font-size: 12px;
  color: #6b7280;
  margin-bottom: 6px;
}

.detail-pre {
  margin: 0;
  padding: 8px 10px;
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 320px;
  overflow: auto;
}

.pager-row {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.table-foot {
  margin-top: 8px;
}

.small {
  font-size: 12px;
}
</style>
