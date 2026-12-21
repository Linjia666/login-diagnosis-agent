<script setup lang="ts">
import { computed } from 'vue'
import type { KeyCountDistribution, ToolDistribution } from '../types'
import { formatMetricNumber } from '../utils/format'

// 五期分布条：纯 CSS 横向条形图，不引入图表库；宽度比例与数值全部来自后端 percentage/count
interface BarRow {
  label: string
  count: number
  percentage: number | null
  detail: string
}

const props = defineProps<{
  title: string
  subtitle?: string
  kind: 'key' | 'tool'
  block: KeyCountDistribution | ToolDistribution
  labelMap?: Record<string, string>
}>()

const rows = computed<BarRow[]>(() => {
  const block = props.block
  if (block.total <= 0 || !block.items || block.items.length === 0) return []
  if (props.kind === 'tool') {
    const toolBlock = block as ToolDistribution
    return toolBlock.items.map((item) => {
      const failRate = item.failure_rate === null ? '—' : `${formatMetricNumber(item.failure_rate)}%`
      const avgMs = item.avg_duration_ms === null ? '—' : `${formatMetricNumber(item.avg_duration_ms)} ms`
      return {
        label: item.tool_name,
        count: item.calls,
        percentage: item.percentage,
        detail: `失败 ${item.failed}（${failRate}）· 均耗 ${avgMs}`,
      }
    })
  }
  const keyBlock = block as KeyCountDistribution
  return keyBlock.items.map((item) => ({
    label: props.labelMap?.[item.key] || item.key,
    count: item.count,
    percentage: item.percentage,
    detail: '',
  }))
})

const sources = computed(() => props.block.source_tables || [])
// 无样本时不显示“合计 0”，只显示破折号，避免空态假 0
const totalText = computed(() => (props.block.total > 0 ? `合计 ${props.block.total}` : '合计 —'))
</script>

<template>
  <el-card class="dist-card" shadow="never">
    <div class="dist-head">
      <div>
        <div class="dist-title">{{ title }}</div>
        <div v-if="subtitle" class="dist-subtitle">{{ subtitle }}</div>
      </div>
      <span class="dist-total">{{ totalText }}</span>
    </div>

    <div v-if="rows.length === 0" class="bars-empty">暂无数据</div>
    <div v-else class="bars">
      <div v-for="row in rows" :key="row.label" class="bar-row">
        <div class="bar-meta">
          <span class="bar-label mono">{{ row.label }}</span>
          <span class="bar-value">
            {{ row.count }} 条
            <span v-if="row.percentage !== null" class="bar-pct">（{{ formatMetricNumber(row.percentage) }}%）</span>
          </span>
        </div>
        <div class="bar-track">
          <div
            class="bar-fill"
            :style="{ width: (row.percentage === null ? 0 : Math.max(0, Math.min(100, row.percentage))) + '%' }"
          ></div>
        </div>
        <div v-if="row.detail" class="bar-detail">{{ row.detail }}</div>
      </div>
    </div>

    <div class="dist-source">
      <span class="source-label">来源</span>
      <span v-for="table in sources" :key="table" class="source-table mono">{{ table }}</span>
    </div>
  </el-card>
</template>

<style scoped>
.dist-card {
  height: 100%;
  border-radius: 10px;
}

.dist-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.dist-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2937;
}

.dist-subtitle {
  margin-top: 2px;
  font-size: 12px;
  color: #9ca3af;
}

.dist-total {
  font-size: 12px;
  color: #6b7280;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.bars {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.bar-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.bar-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: #374151;
}

.bar-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bar-value {
  color: #4b5563;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.bar-pct {
  color: #6b7280;
}

.bar-track {
  height: 8px;
  border-radius: 999px;
  background: #f3f4f6;
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #60a5fa, #2563eb);
  transition: width 0.35s ease;
}

.bar-detail {
  font-size: 11px;
  color: #6b7280;
}

.bars-empty {
  padding: 28px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 13px;
}

.dist-source {
  margin-top: 12px;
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
