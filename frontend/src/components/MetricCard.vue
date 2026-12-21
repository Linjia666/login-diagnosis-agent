<script setup lang="ts">
import { computed } from 'vue'
import type { MetricItem } from '../types'
import { formatMetricNumber } from '../utils/format'

// 五期指标卡片：只展示后端返回值；available=false 时显示“暂无数据”，绝不把 null 当 0 显示
const props = defineProps<{ metric: MetricItem }>()

const displayValue = computed<string | null>(() => {
  const m = props.metric
  if (!m.available || m.value === null || m.value === undefined) return null
  const text = formatMetricNumber(m.value)
  return m.unit === '%' ? `${text}%` : `${text} ${m.unit}`
})

const formulaText = computed(() => {
  const m = props.metric
  if (m.numerator === null && m.denominator === null) {
    return m.available ? '纯计数（无分母）' : '分子 — / 分母 —'
  }
  return `分子 ${m.numerator ?? '—'} / 分母 ${m.denominator ?? '—'}`
})

const unavailableHint = computed(() => {
  const m = props.metric
  if (m.available) return ''
  if (m.reason === 'NOT_STORED') return '未落库，暂无数据'
  return '暂无数据（分母为 0 或区间内无记录）'
})

// 后端给的 extra 关键备注（如中位数、样本基底、历史不回填提示），只做文本转述不计算
// 指标不可用（暂无数据）时不展示补充计数，避免空态把原始 0 当成有效数据展示
const extraLines = computed<string[]>(() => {
  const m = props.metric
  if (!m.available) return []
  const extra = m.extra || {}
  const lines: string[] = []
  if (extra.median_seconds !== null && extra.median_seconds !== undefined) {
    lines.push(`中位数 ${formatMetricNumber(Number(extra.median_seconds))} ${m.unit}`)
  }
  if (extra.auto_created_tasks !== null && extra.auto_created_tasks !== undefined) {
    lines.push(`实际新建任务 ${String(extra.auto_created_tasks)} 个`)
  }
  if (extra.auto_concluded_all !== null && extra.auto_concluded_all !== undefined) {
    lines.push(`自动任务完成合计 ${String(extra.auto_concluded_all)}（含人工后完成 ${String(extra.auto_concluded_with_human ?? 0)}）`)
  }
  if (extra.waiting_tasks !== null && extra.waiting_tasks !== undefined) {
    lines.push(`当前等待 ${String(extra.waiting_tasks)} 条`)
  }
  if (extra.overdue_seconds !== null && extra.overdue_seconds !== undefined) {
    lines.push(`超时阈值 ${String(extra.overdue_seconds)} 秒`)
  }
  if (extra.history_backfill === false) {
    lines.push('历史触发未回填，仅统计上线后')
  }
  return lines
})
</script>

<template>
  <el-card class="metric-card" :class="{ 'is-unavailable': !metric.available }" shadow="never">
    <div class="metric-head">
      <span class="metric-label">{{ metric.label }}</span>
      <el-tooltip placement="top" :show-after="150">
        <template #content>
          <div class="metric-tip">
            <div class="tip-line"><strong>口径：</strong>{{ metric.description }}</div>
            <div class="tip-line"><strong>{{ formulaText }}</strong></div>
            <div v-if="extraLines.length" class="tip-line">
              <strong>补充：</strong>{{ extraLines.join('；') }}
            </div>
            <div class="tip-line">
              <strong>数据类型：</strong>{{ metric.unit }}
            </div>
          </div>
        </template>
        <span class="info-dot" aria-label="查看口径说明">?</span>
      </el-tooltip>
    </div>

    <div v-if="displayValue !== null" class="metric-value">{{ displayValue }}</div>
    <div v-else class="metric-value no-data">暂无数据</div>
    <div v-if="!metric.available" class="metric-hint">{{ unavailableHint }}</div>

    <div class="metric-formula">{{ formulaText }}</div>
    <div v-for="line in extraLines" :key="line" class="metric-extra">{{ line }}</div>

    <div class="metric-source">
      <span class="source-label">来源</span>
      <span v-for="table in metric.source_tables" :key="table" class="source-table mono">{{ table }}</span>
      <span v-if="metric.source_tables.length === 0" class="source-table mono">无（未落库）</span>
    </div>
  </el-card>
</template>

<style scoped>
.metric-card {
  height: 100%;
  border-radius: 10px;
}

.metric-card.is-unavailable {
  background: #fafafa;
  border-style: dashed;
}

.metric-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.metric-label {
  font-size: 13px;
  color: #4b5563;
  font-weight: 600;
}

.info-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: #e5e7eb;
  color: #4b5563;
  font-size: 11px;
  cursor: help;
  flex: none;
}

.metric-value {
  font-size: 26px;
  font-weight: 700;
  color: #111827;
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
}

.metric-value.no-data {
  font-size: 18px;
  color: #9ca3af;
  font-weight: 600;
}

.metric-hint {
  margin-top: 2px;
  font-size: 12px;
  color: #9ca3af;
}

.metric-formula {
  margin-top: 8px;
  font-size: 12px;
  color: #6b7280;
  font-variant-numeric: tabular-nums;
}

.metric-extra {
  margin-top: 3px;
  font-size: 12px;
  color: #374151;
}

.metric-source {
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

.metric-tip {
  max-width: 360px;
  line-height: 1.6;
  font-size: 12px;
}

.tip-line + .tip-line {
  margin-top: 4px;
}
</style>
