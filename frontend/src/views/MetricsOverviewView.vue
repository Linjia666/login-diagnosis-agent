<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { getMetricsOverview } from '../api/metrics'
import { describeError } from '../api/http'
import type { MetricsOverview, MetricsRange, MetricItem } from '../types'
import { formatBackendTime, formatMetricNumber } from '../utils/format'
import MetricCard from '../components/MetricCard.vue'
import DistributionBars from '../components/DistributionBars.vue'
import TrendChart from '../components/TrendChart.vue'

// 五期运行质量监控页：OBSERVER+ 可看；所有数值来自后端 GET /api/metrics/overview 的 SQL 聚合，前端不推算
const range = ref<MetricsRange>('24h')
const data = ref<MetricsOverview | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)
let requestSeq = 0

async function fetchData(): Promise<void> {
  const requestId = ++requestSeq
  loading.value = true
  error.value = null
  try {
    const res = await getMetricsOverview(range.value)
    if (requestId !== requestSeq) return
    data.value = res
  } catch (e) {
    if (requestId !== requestSeq) return
    error.value = `加载运行质量指标失败：${describeError(e)}`
  } finally {
    if (requestId === requestSeq) loading.value = false
  }
}

onMounted(() => {
  void fetchData()
})

watch(range, () => {
  void fetchData()
})

const metricSections: { title: string; desc: string; keys: string[] }[] = [
  {
    title: '事件接入与自动建单',
    desc: '事件来自 login_event，按 received_at 过滤；建单率含防风暴合并事件，合并数单列',
    keys: ['events_total', 'auto_created_rate', 'merged_events'],
  },
  {
    title: '自动化与人工介入',
    desc: '自动任务口径 A：user_id=system 且 plan_source LIKE PLAYBOOK:%；人工介入靠 waiting_since 与 HUMAN 步共同追溯',
    keys: ['auto_completed_rate', 'human_intervention_rate'],
  },
  {
    title: '任务时效与失败',
    desc: '诊断时长仅统计 CONCLUDED 任务；updated_at 为最近更新时间代理（口径已注明）',
    keys: ['avg_diagnosis_duration', 'task_failure_rate', 'long_waiting_overdue'],
  },
  {
    title: '工具调用',
    desc: '每次经 ToolRegistry 的调用落 tool_audit；status 非 OK 即算失败',
    keys: ['tool_calls_total', 'tool_avg_calls_per_task', 'tool_failure_rate', 'tool_avg_duration'],
  },
  {
    title: '护栏与模型维度',
    desc: '护栏只统计上线后落 audit_log 的记录（历史不回填）；模型调用指标未落库，明确显示暂无数据',
    keys: ['guardrail_triggers', 'model_call_failure_rate', 'model_call_latency'],
  },
]

const failReasonMap: Record<string, string> = {
  ACCOUNT_LOCKED: 'ACCOUNT_LOCKED（账号锁定）',
  TOKEN_EXPIRED: 'TOKEN_EXPIRED（令牌过期）',
  PASSWORD_EXPIRED: 'PASSWORD_EXPIRED（密码过期）',
  PASSWORD_WRONG: 'PASSWORD_WRONG（密码错误）',
  USER_NOT_FOUND: 'USER_NOT_FOUND（用户不存在）',
  ACCOUNT_DISABLED: 'ACCOUNT_DISABLED（账号禁用）',
  ACCOUNT_EXPIRED: 'ACCOUNT_EXPIRED（账号过期）',
  TOKEN_INVALID: 'TOKEN_INVALID（令牌无效）',
}

const processStatusMap: Record<string, string> = {
  RECEIVED: 'RECEIVED（已接收）',
  TASK_CREATED: 'TASK_CREATED（已建单）',
  IGNORED: 'IGNORED（按规则忽略）',
  CREATE_FAILED: 'CREATE_FAILED（建单失败）',
}

const taskStatusMap: Record<string, string> = {
  CREATED: 'CREATED（已创建）',
  PLANNING: 'PLANNING（规划中）',
  INVESTIGATING: 'INVESTIGATING（排查中）',
  WAITING_HUMAN: 'WAITING_HUMAN（等待人工）',
  VERIFYING: 'VERIFYING（验收中）',
  CONCLUDED: 'CONCLUDED（已完结）',
  BUDGET_EXCEEDED: 'BUDGET_EXCEEDED（预算耗尽）',
}

function metricOf(key: string): MetricItem | undefined {
  return data.value?.metrics?.[key]
}

function modelRate(rate: number | null): string {
  if (rate === null || rate === undefined) return '—'
  return `${formatMetricNumber(rate)}%`
}
</script>

<template>
  <div class="metrics-page">
    <div class="page-head">
      <div>
        <h2 class="page-title">运行质量监控</h2>
        <div class="page-sub">
          所有指标均由后端数据库 SQL 聚合（GET /api/metrics/overview），前端不估算、不编造；分母为 0 或未落库统一显示“暂无数据”
        </div>
      </div>
      <div class="page-actions">
        <el-radio-group v-model="range" size="default" :disabled="loading">
          <el-radio-button value="24h">近 24 小时</el-radio-button>
          <el-radio-button value="7d">近 7 天</el-radio-button>
          <el-radio-button value="all">全部</el-radio-button>
        </el-radio-group>
        <el-button type="primary" :loading="loading" @click="fetchData">刷新数据</el-button>
      </div>
    </div>

    <div v-if="data" class="meta-bar">
      <span>数据更新时间：{{ formatBackendTime(data.generated_at) }}</span>
      <span class="meta-sep">|</span>
      <span>统计区间：{{ data.range_start ? formatBackendTime(data.range_start) : '全部历史' }} ~ {{ formatBackendTime(data.range_end) }}</span>
      <span class="meta-sep">|</span>
      <span>SLA 超时阈值：{{ data.sla_overdue_seconds }} 秒（{{ data.sla_overdue_minutes }} 分钟）</span>
    </div>

    <el-alert
      v-if="error"
      type="error"
      show-icon
      :closable="false"
      :title="error"
      class="metrics-alert"
    >
      <template #default>
        <el-button size="small" :loading="loading" @click="fetchData">重试</el-button>
      </template>
    </el-alert>

    <div v-if="!data && loading && !error" class="metrics-loading">正在从后端加载真实统计数据…</div>

    <template v-if="data">
      <!-- 指标卡片分组 -->
      <section v-for="section in metricSections" :key="section.title" class="metric-section">
        <div class="section-head">
          <div class="section-title">{{ section.title }}</div>
          <div class="section-desc">{{ section.desc }}</div>
        </div>
        <div class="metric-grid">
          <template v-for="key in section.keys" :key="key">
            <MetricCard v-if="metricOf(key)" :metric="metricOf(key) as MetricItem" />
          </template>
        </div>
      </section>

      <!-- 分布图（纯 CSS 条形） -->
      <section class="metric-section">
        <div class="section-head">
          <div class="section-title">分布视图</div>
          <div class="section-desc">条形宽度与占比均由后端返回的 percentage 决定；无样本时显示暂无数据</div>
        </div>
        <div class="dist-grid">
          <DistributionBars
            title="事件按 fail_reason 分布"
            subtitle="login_event · 区间 received_at"
            kind="key"
            :block="data.distributions.event_fail_reason"
            :label-map="failReasonMap"
          />
          <DistributionBars
            title="事件按 process_status 分布"
            subtitle="login_event · 区间 received_at"
            kind="key"
            :block="data.distributions.event_process_status"
            :label-map="processStatusMap"
          />
          <DistributionBars
            title="任务当前状态分布"
            subtitle="investigation_task · 区间 created_at"
            kind="key"
            :block="data.distributions.task_status"
            :label-map="taskStatusMap"
          />
          <DistributionBars
            title="按工具名分布"
            subtitle="tool_audit · 调用数 / 失败率 / 平均耗时"
            kind="tool"
            :block="data.distributions.tool_by_name"
          />
        </div>
      </section>

      <!-- 模型绑定维度（任务数与完成率，不是模型调用成功率） -->
      <section class="metric-section">
        <div class="section-head">
          <div class="section-title">模型绑定维度（任务数与完成率）</div>
          <div class="section-desc">
            按建单时绑定的 model_config_id / model_version 分组；模型调用失败率与延迟未落库，见上方卡片“暂无数据”
          </div>
        </div>
        <el-card class="model-card" shadow="never">
          <div v-if="data.distributions.model_by_binding.total <= 0 || data.distributions.model_by_binding.items.length === 0" class="table-empty">
            暂无数据
          </div>
          <table v-else class="model-table">
            <thead>
              <tr>
                <th>模型绑定</th>
                <th>任务数</th>
                <th>已完成（CONCLUDED）</th>
                <th>完成率</th>
                <th>任务占比</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in data.distributions.model_by_binding.items" :key="item.label">
                <td>{{ item.label }}</td>
                <td>{{ item.task_count }}</td>
                <td>{{ item.concluded_count }}</td>
                <td>{{ modelRate(item.completion_rate) }}</td>
                <td>
                  <div class="model-pct">
                    <div class="model-track">
                      <div class="model-fill" :style="{ width: (item.percentage ?? 0) + '%' }"></div>
                    </div>
                    <span>{{ modelRate(item.percentage) }}</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div v-if="data.distributions.model_by_binding.note" class="model-note">
            {{ data.distributions.model_by_binding.note }}
          </div>
          <div class="card-source">
            <span class="source-label">来源</span>
            <span v-for="table in data.distributions.model_by_binding.source_tables" :key="table" class="source-table mono">{{ table }}</span>
          </div>
        </el-card>
      </section>

      <!-- 趋势图 -->
      <section class="metric-section">
        <TrendChart :trend="data.trends" />
      </section>
    </template>
  </div>
</template>

<style scoped>
.metrics-page {
  padding: 20px 24px 40px;
  background: #f4f6fa;
  min-height: calc(100vh - 120px);
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.page-title {
  margin: 0;
  font-size: 20px;
  color: #111827;
}

.page-sub {
  margin-top: 4px;
  font-size: 12px;
  color: #6b7280;
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.meta-bar {
  margin-top: 12px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  font-size: 12px;
  color: #4b5563;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.meta-sep {
  color: #d1d5db;
}

.metrics-alert {
  margin-top: 12px;
}

.metrics-loading {
  margin-top: 24px;
  padding: 40px;
  text-align: center;
  color: #6b7280;
  background: #ffffff;
  border-radius: 10px;
  border: 1px solid #e5e7eb;
}

.metric-section {
  margin-top: 20px;
}

.section-head {
  margin-bottom: 10px;
}

.section-title {
  font-size: 15px;
  font-weight: 700;
  color: #1f2937;
}

.section-desc {
  margin-top: 2px;
  font-size: 12px;
  color: #6b7280;
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 12px;
}

.dist-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(340px, 1fr));
  gap: 12px;
}

.model-card {
  border-radius: 10px;
}

.model-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.model-table th,
.model-table td {
  text-align: left;
  padding: 8px 10px;
  border-bottom: 1px solid #f0f2f5;
}

.model-table th {
  color: #6b7280;
  font-weight: 600;
  font-size: 12px;
  background: #fafafa;
}

.model-table td {
  color: #1f2937;
  font-variant-numeric: tabular-nums;
}

.model-pct {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 150px;
}

.model-track {
  flex: 1;
  height: 8px;
  border-radius: 999px;
  background: #f3f4f6;
  overflow: hidden;
}

.model-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #34d399, #059669);
}

.model-note {
  margin-top: 8px;
  font-size: 11px;
  color: #9ca3af;
}

.table-empty {
  padding: 28px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 13px;
}

.card-source {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed #e5e7eb;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11px;
  color: #6b7280;
}

.source-label {
  color: #9ca3af;
}

.source-table {
  padding: 1px 6px;
  border-radius: 4px;
  background: #eef2ff;
  color: #3730a3;
  font-size: 11px;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
</style>
