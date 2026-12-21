<script setup lang="ts">
import { computed } from 'vue'
import type { TrendBlock } from '../types'

// 五期趋势图：手写 SVG 折线（不引图表库），数据点全部来自后端按天聚合；无数据时显示暂无数据不画假坐标轴
const props = defineProps<{ trend: TrendBlock }>()

const W = 760
const H = 250
const PAD = { left: 42, right: 16, top: 16, bottom: 34 }

const series = [
  { key: 'events' as const, label: '事件数', color: '#2563eb' },
  { key: 'tasks_created' as const, label: '建单数', color: '#d97706' },
  { key: 'tasks_concluded' as const, label: '完成数', color: '#059669' },
]

const hasData = computed(() => props.trend.available && props.trend.days.length > 0)
const days = computed(() => props.trend.days)
const innerW = W - PAD.left - PAD.right
const innerH = H - PAD.top - PAD.bottom

const maxValue = computed(() => {
  let max = 0
  for (const d of days.value) {
    max = Math.max(max, d.events, d.tasks_created, d.tasks_concluded)
  }
  return Math.max(1, max)
})

// 合计由后端 trends.totals 下发，前端只展示不自行求和
const totals = computed(() => props.trend.totals || { events: 0, tasks_created: 0, tasks_concluded: 0 })

function xAt(index: number): number {
  const n = days.value.length
  if (n <= 1) return PAD.left + innerW / 2
  return PAD.left + (innerW * index) / (n - 1)
}

function yAt(value: number): number {
  return PAD.top + innerH * (1 - value / maxValue.value)
}

const lines = computed(() =>
  series.map((s) => ({
    ...s,
    points: days.value.map((d, i) => `${xAt(i)},${yAt(d[s.key])}`).join(' '),
    dots: days.value.map((d, i) => ({
      x: xAt(i),
      y: yAt(d[s.key]),
      v: d[s.key],
      title: `${d.date} ${s.label} ${d[s.key]}`,
    })),
  })),
)

const yTicks = computed(() => {
  const max = maxValue.value
  const ticks = [0, Math.round(max / 2), max]
  // 最大值为 1 时中点四舍五入会重复，去重
  return Array.from(new Set(ticks))
})

const xLabels = computed(() => {
  const n = days.value.length
  if (n === 0) return []
  const step = Math.max(1, Math.ceil((n - 1) / 7))
  // 候选刻度：0, step, 2*step ...；若最后一个候选离末日太近会叠字，则用末日替换它
  const indexes: number[] = []
  for (let i = 0; i < n - 1; i += step) {
    indexes.push(i)
  }
  if (indexes.length === 0) {
    indexes.push(n - 1)
  } else {
    const lastIdx = indexes[indexes.length - 1]
    if (lastIdx !== n - 1) {
      if (n - 1 - lastIdx < Math.max(1, Math.floor(step / 2))) {
        indexes[indexes.length - 1] = n - 1
      } else {
        indexes.push(n - 1)
      }
    }
  }
  return indexes.map((i) => ({
    x: xAt(i),
    label: days.value[i].date.slice(5),
    anchor: i === 0 ? 'start' : i === n - 1 && n > 1 ? 'end' : 'middle',
  }))
})

const noteText = computed(() => props.trend.note || '')
const sources = computed(() => props.trend.source_tables || [])
</script>

<template>
  <el-card class="trend-card" shadow="never">
    <div class="trend-head">
      <div>
        <div class="trend-title">趋势：按天事件数 / 建单数 / 完成数</div>
        <div class="trend-range">{{ trend.start_date }} ~ {{ trend.end_date }}</div>
      </div>
      <div class="trend-legend">
        <span v-for="s in series" :key="s.key" class="legend-item">
          <span class="legend-dot" :style="{ background: s.color }"></span>{{ s.label }}
        </span>
      </div>
    </div>

    <div v-if="!hasData" class="trend-empty">暂无数据</div>
    <template v-else>
      <div class="trend-totals">
        合计（后端按分桶累加）：事件 {{ totals.events }} · 建单 {{ totals.tasks_created }} · 完成 {{ totals.tasks_concluded }}
      </div>
      <svg class="trend-svg" :viewBox="`0 0 ${W} ${H}`" role="img" aria-label="按天事件数、建单数、完成数趋势图">
        <!-- 横向网格与 Y 轴刻度（全部来自真实最大值，不虚构） -->
        <g v-for="tick in yTicks" :key="tick">
          <line
            :x1="PAD.left"
            :x2="W - PAD.right"
            :y1="yAt(tick)"
            :y2="yAt(tick)"
            stroke="#e5e7eb"
            stroke-width="1"
            stroke-dasharray="3 3"
          />
          <text :x="PAD.left - 6" :y="yAt(tick) + 4" text-anchor="end" class="axis-text">{{ tick }}</text>
        </g>
        <!-- X 轴日期刻度 -->
        <text
          v-for="item in xLabels"
          :key="item.label + item.x"
          :x="item.x"
          :y="H - 10"
          :text-anchor="item.anchor"
          class="axis-text"
        >
          {{ item.label }}
        </text>
        <!-- 三条折线 -->
        <g v-for="line in lines" :key="line.key">
          <polyline
            :points="line.points"
            fill="none"
            :stroke="line.color"
            stroke-width="2"
            stroke-linejoin="round"
            stroke-linecap="round"
          />
          <circle
            v-for="dot in line.dots"
            :key="line.key + '-' + dot.x"
            :cx="dot.x"
            :cy="dot.y"
            r="3"
            :fill="line.color"
          >
            <title>{{ dot.title }}</title>
          </circle>
        </g>
      </svg>
      <div class="trend-note">{{ noteText }}</div>
    </template>

    <div class="trend-source">
      <span class="source-label">来源</span>
      <span v-for="table in sources" :key="table" class="source-table mono">{{ table }}</span>
    </div>
  </el-card>
</template>

<style scoped>
.trend-card {
  border-radius: 10px;
}

.trend-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.trend-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2937;
}

.trend-range {
  margin-top: 2px;
  font-size: 12px;
  color: #9ca3af;
}

.trend-legend {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
  color: #4b5563;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}

.trend-totals {
  margin-top: 8px;
  font-size: 12px;
  color: #4b5563;
}

.trend-svg {
  width: 100%;
  height: auto;
  margin-top: 6px;
  display: block;
}

.axis-text {
  font-size: 11px;
  fill: #6b7280;
}

.trend-note {
  margin-top: 4px;
  font-size: 11px;
  color: #9ca3af;
}

.trend-empty {
  padding: 40px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 13px;
}

.trend-source {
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
</style>
