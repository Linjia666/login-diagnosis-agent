<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { askHandbookQa, diagnoseQuestion, isTimeoutError, qaErrorText } from '../api/qa'
import type { DiagnosisResult, HandbookQaResponse } from '../types'
import RedactedText from '../components/RedactedText.vue'

// 问答诊断页：用户名 + 可选问题描述 → 拼 question 调 POST /api/diagnose（不改后端契约）
// 结果按 conclusion / evidence / suggestion 分区原样展示；加载/超时/错误/降级均如实呈现
// 手册问答走 GET /api/handbook/qa：回答 + 引用片段；检索不到引用就显示空，不编造

// 页面级会话 ID（后端 @MemoryId）：同一页面内保持稳定，重置后开新会话
function newSessionId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') return crypto.randomUUID()
  return `qa-${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
}

const sessionId = ref(newSessionId())

const username = ref('')
const problem = ref('')
const diagLoading = ref(false)
const diagError = ref<string | null>(null)
const diagTimeout = ref(false)
const diagResult = ref<DiagnosisResult | null>(null)
const diagQuestion = ref('')
const diagElapsedMs = ref<number | null>(null)

// 拼装后端实际接收的 question：用户名必含，问题描述可空
function composeQuestion(user: string, desc: string): string {
  const u = user.trim()
  const d = desc.trim()
  return d ? `用户 ${u} 登录失败，问题描述：${d}` : `用户 ${u} 登录失败，请诊断登录失败的原因`
}

async function runDiagnose(): Promise<void> {
  if (diagLoading.value) return
  const user = username.value.trim()
  if (!user) {
    ElMessage.error('请填写用户名')
    return
  }
  const question = composeQuestion(user, problem.value)
  diagLoading.value = true
  diagError.value = null
  diagTimeout.value = false
  diagResult.value = null
  diagElapsedMs.value = null
  diagQuestion.value = question
  const started = performance.now()
  try {
    diagResult.value = await diagnoseQuestion(sessionId.value, question)
  } catch (e) {
    diagTimeout.value = isTimeoutError(e)
    diagError.value = qaErrorText(e)
  } finally {
    diagElapsedMs.value = Math.round(performance.now() - started)
    diagLoading.value = false
  }
}

function resetSession(): void {
  if (diagLoading.value) return
  sessionId.value = newSessionId()
  diagResult.value = null
  diagError.value = null
  diagTimeout.value = false
  diagQuestion.value = ''
  diagElapsedMs.value = null
}

const hbQuestion = ref('')
const hbLoading = ref(false)
const hbError = ref<string | null>(null)
const hbTimeout = ref(false)
const hbResult = ref<HandbookQaResponse | null>(null)
const hbElapsedMs = ref<number | null>(null)

async function runHandbook(): Promise<void> {
  if (hbLoading.value) return
  const question = hbQuestion.value.trim()
  if (!question) {
    ElMessage.error('请填写手册问题')
    return
  }
  hbLoading.value = true
  hbError.value = null
  hbTimeout.value = false
  hbResult.value = null
  hbElapsedMs.value = null
  const started = performance.now()
  try {
    hbResult.value = await askHandbookQa(question)
  } catch (e) {
    hbTimeout.value = isTimeoutError(e)
    hbError.value = qaErrorText(e)
  } finally {
    hbElapsedMs.value = Math.round(performance.now() - started)
    hbLoading.value = false
  }
}
</script>

<template>
  <div class="qa-page">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="page-alert"
      title="问答诊断：输入用户名 + 可选问题描述，由前端拼装为 question 调用 POST /api/diagnose（不改后端契约）；页面只如实展示后端返回的 conclusion / evidence / suggestion，不补写、不编造。诊断可能耗时 30s+，120 秒超时后提示可重试。"
    />

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>登录故障问答诊断</strong>
          <span class="muted small">会话 sessionId：<span class="mono">{{ sessionId }}</span></span>
        </div>
      </template>

      <el-form label-width="96px" @submit.prevent>
        <el-form-item label="用户名" required>
          <el-input
            v-model="username"
            placeholder="被诊断的登录账号，例如 zhangsan"
            clearable
            :disabled="diagLoading"
          />
        </el-form-item>
        <el-form-item label="问题描述">
          <el-input
            v-model="problem"
            type="textarea"
            :rows="2"
            placeholder="选填：补充现象，例如“输入正确密码仍提示登录失败”"
            :disabled="diagLoading"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="diagLoading" :disabled="diagLoading" @click="runDiagnose">
            {{ diagLoading ? '诊断中（可能需 30s+，请稍候…）' : '开始诊断' }}
          </el-button>
          <el-button :disabled="diagLoading" @click="resetSession">重置会话</el-button>
          <span class="muted small form-hint">
            实际提交 question：<span class="mono">{{ composeQuestion(username, problem) }}</span>
          </span>
        </el-form-item>
      </el-form>

      <div
        v-if="diagLoading"
        v-loading="true"
        element-loading-text="诊断中：正在调用诊断 Agent 与工具，请稍候…"
        class="loading-box"
      ></div>
      <template v-else>
        <el-alert
          v-if="diagError"
          :type="diagTimeout ? 'warning' : 'error'"
          :closable="false"
          show-icon
          class="inline-alert"
          :title="diagTimeout ? `诊断超时：${diagError}` : `诊断请求失败：${diagError}`"
        />
        <div v-if="diagError" class="retry-row">
          <el-button size="small" @click="runDiagnose">重试</el-button>
          <span class="muted small">超时可重试；若为服务不可用，请确认主工程 8081 已启动。</span>
        </div>

        <template v-if="diagResult">
          <div class="result-meta muted small">
            最近一次诊断 · 接口：POST /api/diagnose · 耗时约 {{ diagElapsedMs ?? '—' }}ms · 提交问题：
            <span class="mono">{{ diagQuestion }}</span>
          </div>
          <section class="result-section">
            <div class="section-title">结论 <span class="mono muted small">conclusion</span></div>
            <div class="result-box">
              <p v-if="diagResult.conclusion" class="text-pre"><RedactedText :text="diagResult.conclusion" /></p>
              <p v-else class="muted">后端未返回 conclusion</p>
            </div>
          </section>
          <section class="result-section">
            <div class="section-title">
              证据
              <span class="mono muted small">evidence（等宽字体；敏感内容由后端按角色脱敏）</span>
            </div>
            <div class="result-box">
              <template v-if="diagResult.evidence && diagResult.evidence.length > 0">
                <pre v-for="(item, idx) in diagResult.evidence" :key="idx" class="mono evidence-item"><RedactedText :text="item" /></pre>
              </template>
              <p v-else class="muted">
                后端返回的证据列表为空{{ diagResult.evidence === null ? '（evidence=null）' : '' }}
              </p>
            </div>
          </section>
          <section class="result-section">
            <div class="section-title">建议 <span class="mono muted small">suggestion</span></div>
            <div class="result-box">
              <p v-if="diagResult.suggestion" class="text-pre"><RedactedText :text="diagResult.suggestion" /></p>
              <p v-else class="muted">后端未返回 suggestion</p>
            </div>
          </section>
          <div class="note muted small">
            降级如实展示：auth-service 不可用时，后端会把查询失败原因写进结论/证据返回，这里原样显示，不推断、不补齐。
          </div>
        </template>
      </template>
    </el-card>

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>运维手册问答（RAG）</strong>
          <span class="muted small">接口：GET /api/handbook/qa（回答 + 引用片段）</span>
        </div>
      </template>

      <el-form label-width="96px" @submit.prevent>
        <el-form-item label="手册问题">
          <el-input
            v-model="hbQuestion"
            placeholder="例如：账号被锁定后如何解锁？"
            clearable
            :disabled="hbLoading"
            @keyup.enter="runHandbook"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="hbLoading" :disabled="hbLoading" @click="runHandbook">
            {{ hbLoading ? '检索并生成回答中…' : '提问' }}
          </el-button>
          <span class="muted small form-hint">
            回答由手册 Agent 生成；引用片段来自向量检索 + 关键词检索两路结果（按章节 + 片段去重）
          </span>
        </el-form-item>
      </el-form>

      <div
        v-if="hbLoading"
        v-loading="true"
        element-loading-text="手册检索与生成中…"
        class="loading-box"
      ></div>
      <template v-else>
        <el-alert
          v-if="hbError"
          :type="hbTimeout ? 'warning' : 'error'"
          :closable="false"
          show-icon
          class="inline-alert"
          :title="hbTimeout ? `手册问答超时：${hbError}` : `手册问答失败：${hbError}`"
        />
        <div v-if="hbError" class="retry-row">
          <el-button size="small" @click="runHandbook">重试</el-button>
        </div>

        <template v-if="hbResult">
          <div class="result-meta muted small">
            问题：<span class="mono">{{ hbResult.question }}</span> · 耗时约 {{ hbElapsedMs ?? '—' }}ms
          </div>
          <section class="result-section">
            <div class="section-title">回答 <span class="mono muted small">answer</span></div>
            <div class="result-box">
              <p v-if="hbResult.answer" class="text-pre"><RedactedText :text="hbResult.answer" /></p>
              <p v-else class="muted">后端未返回回答文本</p>
            </div>
          </section>
          <section class="result-section">
            <div class="section-title">
              引用片段
              <span class="mono muted small">citations（{{ hbResult.citations ? hbResult.citations.length : 0 }} 条）</span>
            </div>
            <div v-if="hbResult.citations && hbResult.citations.length > 0" class="citation-list">
              <div v-for="(c, idx) in hbResult.citations" :key="idx" class="citation-item">
                <div class="citation-chapter">{{ c.chapter }}</div>
                <pre class="mono citation-snippet"><RedactedText :text="c.snippet" /></pre>
              </div>
            </div>
            <p v-else class="muted">本次检索没有命中手册片段（citations 为空数组），页面不编造引用。</p>
          </section>
        </template>
      </template>
    </el-card>
  </div>
</template>

<style scoped>
.qa-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.page-alert {
  margin-bottom: 2px;
}

.section-card {
  margin-bottom: 2px;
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

.form-hint {
  margin-left: 10px;
}

.loading-box {
  min-height: 120px;
}

.inline-alert {
  margin-bottom: 8px;
}

.retry-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}

.result-meta {
  margin-bottom: 10px;
  word-break: break-word;
}

.result-section {
  margin-top: 12px;
}

.section-title {
  font-weight: 600;
  color: #374151;
  margin-bottom: 6px;
}

.result-box {
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 13px;
}

.result-box p {
  margin: 0;
}

.evidence-item {
  margin: 0 0 6px;
  white-space: pre-wrap;
  word-break: break-word;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-radius: 4px;
  padding: 6px 8px;
}

.evidence-item:last-child {
  margin-bottom: 0;
}

.citation-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.citation-item {
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  overflow: hidden;
  background: #ffffff;
}

.citation-chapter {
  background: #f3f4f6;
  color: #374151;
  font-size: 12px;
  font-weight: 600;
  padding: 5px 10px;
  border-bottom: 1px solid #e5e7eb;
}

.citation-snippet {
  margin: 0;
  padding: 8px 10px;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12px;
  max-height: 220px;
  overflow: auto;
}

.note {
  margin-top: 10px;
}

.text-pre {
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
