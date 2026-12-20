<script setup lang="ts">
import { onMounted, onUnmounted, reactive } from 'vue'
import { probeAgentHealth } from '../api/agent'
import { probeAuthAlive } from '../api/auth'

type ProbeState = 'checking' | 'up' | 'down'

const agent = reactive<{ state: ProbeState; detail: string }>({ state: 'checking', detail: '检测中…' })
const auth = reactive<{ state: ProbeState; detail: string }>({ state: 'checking', detail: '检测中…' })

let timer: number | undefined
let inFlight = false

async function refresh(): Promise<void> {
  if (inFlight) return
  inFlight = true
  try {
    // 两个探活并行：主工程 /api/health；auth 经主工程 /api/console/auth/probe 转发 auth 的 /api/auth/me（401 即存活）
    const [agentRes, authRes] = await Promise.all([probeAgentHealth(), probeAuthAlive()])
    agent.state = agentRes.alive ? 'up' : 'down'
    agent.detail = agentRes.detail
    auth.state = authRes.alive ? 'up' : 'down'
    auth.detail = authRes.detail
  } finally {
    inFlight = false
  }
}

function stateText(state: ProbeState): string {
  if (state === 'up') return '存活'
  if (state === 'down') return '不可用'
  return '检测中'
}

onMounted(() => {
  void refresh()
  timer = window.setInterval(() => {
    void refresh()
  }, 5000)
})

onUnmounted(() => {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
})
</script>

<template>
  <div class="status-bar">
    <span class="status-item" :class="agent.state" :title="agent.detail">
      <span class="status-dot"></span>
      <span>主工程 8081（Agent）</span>
      <span class="status-text">{{ stateText(agent.state) }}</span>
      <span class="status-detail">{{ agent.detail }}</span>
    </span>
    <span class="status-item" :class="auth.state" :title="auth.detail">
      <span class="status-dot"></span>
      <span>登录服务 8082（auth）</span>
      <span class="status-text">{{ stateText(auth.state) }}</span>
      <span class="status-detail">{{ auth.detail }}</span>
    </span>
    <span class="status-note">每 5 秒自动探活 · 主工程 /api/health，登录服务经主工程 /api/console/auth/probe 转发 auth /api/auth/me（401 即存活）</span>
  </div>
</template>
