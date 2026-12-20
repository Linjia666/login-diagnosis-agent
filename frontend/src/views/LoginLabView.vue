<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { expireToken, fetchMe, login, register } from '../api/auth'
import { listTasks, unlockAccount } from '../api/agent'
import { describeError } from '../api/http'
import { hasRole } from '../auth/consoleSession'
import type { MeResponse, TaskSummary } from '../types'
import { formatBackendTime, isPlaybook, maskToken, planSourceLabel, taskStatusLabel } from '../utils/format'

// 固定“错误密码”仅用于一键模拟故障，不是任何真实凭据
const WRONG_PASSWORD = 'fe_wrong_password'

// 权限口径：控制台 OBSERVER 只读（可查 /me 与看任务），登录测试台的写操作（注册/登录/expire-token/解锁）需 OPERATOR+
// 前端禁用仅作体验提示，最终以服务端 403 为准
const canOperate = computed(() => hasRole('OPERATOR'))

const router = useRouter()

const username = ref('')
const password = ref('')
// 解锁原因选填，随 /api/admin/unlock 的 reason 参数提交并写入审计 detail
const unlockReason = ref('')

// token 只存在内存 ref 里：不写 localStorage / sessionStorage，也不 console.log
const token = ref<string | null>(null)
const tokenOwner = ref<string | null>(null)

const loading = ref<string | null>(null)
const wrongClickCount = ref(0)

interface ResultBlock {
  key: number
  title: string
  status: 'ok' | 'fail' | 'error' | 'info'
  rows: Array<{ label: string; value: string }>
  raw: string
}

const results = ref<ResultBlock[]>([])
let resultSeq = 0

// 展示 raw 时递归把 token / authorization 字段替换成掩码，完整 token 绝不出现在页面
function maskTokenDeep(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(maskTokenDeep)
  if (value && typeof value === 'object') {
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if ((k === 'token' || k === 'authorization') && typeof v === 'string') {
        out[k] = maskToken(v)
      } else {
        out[k] = maskTokenDeep(v)
      }
    }
    return out
  }
  return value
}

function addResult(
  title: string,
  status: ResultBlock['status'],
  rows: Array<{ label: string; value: string }>,
  rawObj: unknown,
): void {
  const block: ResultBlock = {
    key: ++resultSeq,
    title,
    status,
    rows,
    raw: JSON.stringify(maskTokenDeep(rawObj), null, 2) ?? '',
  }
  results.value.unshift(block)
  if (results.value.length > 8) results.value.length = 8
}

// 异常文案里若意外回显当前 token，同样替换成掩码后再展示
function redactToken(msg: string): string {
  const current = token.value
  return current ? msg.split(current).join(maskToken(current)) : msg
}

function addError(title: string, e: unknown): void {
  const msg = redactToken(describeError(e))
  addResult(title, 'error', [{ label: '错误', value: msg }], { error: msg })
  ElMessage.error(`${title}失败：${msg}`)
}

// /me 响应的展示行：正常校验与“令牌置过期并触发”两处共用
function meRows(status: number, body: MeResponse): Array<{ label: string; value: string }> {
  return [
    { label: 'HTTP 状态码', value: String(status) },
    { label: 'success', value: String(body.success) },
    { label: 'failReason', value: body.failReason ?? '—' },
    { label: 'username', value: body.username ?? '—' },
    { label: 'tokenExpiresAt', value: body.tokenExpiresAt ?? '—' },
  ]
}

function requireUsername(): string | null {
  const name = username.value.trim()
  if (!name) {
    ElMessage.warning('请先填写用户名')
    return null
  }
  return name
}

async function onRegister(): Promise<void> {
  const name = username.value.trim()
  if (!name || !password.value) {
    ElMessage.warning('注册需要填写用户名和密码')
    return
  }
  loading.value = 'register'
  try {
    const res = await register(name, password.value)
    addResult(
      '注册 /api/auth/register',
      res.success ? 'ok' : 'fail',
      [
        { label: 'success', value: String(res.success) },
        { label: 'message', value: res.message ?? '—' },
      ],
      res,
    )
    if (res.success) ElMessage.success(res.message || '注册成功')
    else ElMessage.warning(res.message || '注册失败')
  } catch (e) {
    addError('注册', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

async function onLogin(): Promise<void> {
  const name = username.value.trim()
  if (!name || !password.value) {
    ElMessage.warning('登录需要填写用户名和密码')
    return
  }
  loading.value = 'login'
  try {
    const res = await login(name, password.value)
    if (res.success && res.token) {
      // token 仅保存在内存 ref，不落任何浏览器存储
      token.value = res.token
      tokenOwner.value = name
      wrongClickCount.value = 0
    }
    addResult(
      '登录 /api/auth/login',
      res.success ? 'ok' : 'fail',
      [
        { label: 'success', value: String(res.success) },
        { label: 'failReason', value: res.failReason ?? '—' },
        { label: 'traceId', value: res.traceId ?? '—' },
        { label: 'token（掩码）', value: maskToken(res.token) },
      ],
      res,
    )
    if (res.success) ElMessage.success('登录成功，token 已保存在内存（不落 localStorage）')
    else ElMessage.warning(`登录失败：${res.failReason ?? '未知原因'}`)
  } catch (e) {
    addError('登录', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

async function onMe(): Promise<void> {
  const current = token.value
  if (!current) {
    ElMessage.warning('当前没有 token，请先用正确密码登录')
    return
  }
  loading.value = 'me'
  try {
    const { status, body } = await fetchMe(current)
    const ok = status === 200 && body.success
    addResult('/api/auth/me', ok ? 'ok' : 'fail', meRows(status, body), body)
    if (ok) ElMessage.success('/me 校验成功')
    else ElMessage.warning(`/me 返回 HTTP ${status}：${body.failReason ?? '校验失败'}`)
  } catch (e) {
    addError('/me 校验', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

// 一键模拟故障：错密码登录一次（用当前用户名 + 固定错密码，连点 3 次第 3 次应 ACCOUNT_LOCKED）
async function onWrongPasswordOnce(): Promise<void> {
  const name = requireUsername()
  if (!name) return
  loading.value = 'wrong'
  try {
    const res = await login(name, WRONG_PASSWORD)
    // 请求成功返回（无论 PASSWORD_WRONG/ACCOUNT_LOCKED）才计一次，网络异常不误增
    wrongClickCount.value += 1
    addResult(
      `错密码登录一次（第 ${wrongClickCount.value} 次点击）`,
      res.success ? 'ok' : 'fail',
      [
        { label: 'success', value: String(res.success) },
        { label: 'failReason', value: res.failReason ?? '—' },
        { label: 'traceId', value: res.traceId ?? '—' },
        { label: '提示', value: '前两次预期 PASSWORD_WRONG，第 3 次预期 ACCOUNT_LOCKED' },
      ],
      res,
    )
    if (res.failReason === 'ACCOUNT_LOCKED') {
      ElMessage.warning('第 3 次错密触发 ACCOUNT_LOCKED，稍等几秒看任务出现')
    } else {
      ElMessage.warning(`错密返回：${res.failReason ?? '未知'}`)
    }
  } catch (e) {
    addError('错密码登录', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

// 一键模拟故障：令牌置过期并触发——先调 auth expire-token，成功后再带当前 token 调 /me，两个响应都展示
async function onExpireAndTrigger(): Promise<void> {
  const currentToken = token.value
  const owner = tokenOwner.value || username.value.trim()
  if (!currentToken) {
    ElMessage.warning('当前没有 token，请先用正确密码登录')
    return
  }
  if (!owner) {
    ElMessage.warning('缺少用户名，无法调用 expire-token')
    return
  }
  loading.value = 'expire'
  try {
    const expireRes = await expireToken(owner)
    addResult(
      '令牌置过期 /api/admin/expire-token',
      expireRes.success ? 'ok' : 'fail',
      [
        { label: 'success', value: String(expireRes.success) },
        { label: 'message', value: expireRes.message ?? '—' },
      ],
      expireRes,
    )
    if (!expireRes.success) {
      ElMessage.warning(`令牌未置过期：${expireRes.message ?? 'expire-token 失败'}，不继续调用 /me`)
      return
    }
    const { status, body } = await fetchMe(currentToken)
    const ok = status === 200 && body.success
    addResult('带当前 token 调 /me（触发 TOKEN_EXPIRED 事件）', ok ? 'ok' : 'fail', meRows(status, body), body)
    if (status === 401 && body.failReason === 'TOKEN_EXPIRED') {
      ElMessage.warning('/me 返回 401 TOKEN_EXPIRED，稍等几秒看自动建单')
    } else {
      ElMessage.info(`/me 返回 HTTP ${status}，failReason=${body.failReason ?? '—'}`)
    }
  } catch (e) {
    addError('令牌置过期并触发', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

// 一键模拟故障：解锁账号——统一调主工程 /api/admin/unlock（经 /agent-api 代理）
async function onUnlock(): Promise<void> {
  const name = requireUsername()
  if (!name) return
  loading.value = 'unlock'
  try {
    const reason = unlockReason.value.trim()
    const res = await unlockAccount(name, reason || undefined)
    addResult(
      '解锁账号 /api/admin/unlock（主工程转发 auth）',
      res.unlocked ? 'ok' : 'fail',
      [
        { label: 'username', value: res.username ?? '—' },
        { label: 'unlocked', value: String(res.unlocked) },
        { label: 'reason（选填）', value: reason || '—' },
        { label: 'error', value: res.error ?? '—' },
      ],
      res,
    )
    if (res.unlocked) ElMessage.success(`账号 ${res.username} 已解锁`)
    else ElMessage.error(`解锁失败：${res.error ?? 'unlocked=false'}`)
  } catch (e) {
    addError('解锁账号', e)
  } finally {
    loading.value = null
    void refreshMyTasks()
  }
}

async function onCopyToken(): Promise<void> {
  if (!token.value) {
    ElMessage.warning('当前没有 token 可复制')
    return
  }
  try {
    await navigator.clipboard.writeText(token.value)
    ElMessage.success('token 已复制到剪贴板')
  } catch {
    ElMessage.error('复制失败：浏览器不允许访问剪贴板')
  }
}

// 我的任务小面板：每 3 秒刷新任务列表，新任务出现时通知 + 高亮（页面卸载清定时器）
const tasks = ref<TaskSummary[]>([])
const taskError = ref<string | null>(null)
const newTaskIds = ref<number[]>([])
const knownMaxId = ref<number | null>(null)
let taskTimer: number | undefined
let taskInFlight = false

const myTasks = computed(() => {
  const name = username.value.trim()
  // 当前输入用户名的任务 + 本次会话新出现的任务（即使输错/改了用户名也能看到新任务）
  return tasks.value
    .filter((t) => (name !== '' && t.target_username === name) || newTaskIds.value.includes(t.id))
    .slice(0, 5)
})

async function refreshMyTasks(): Promise<void> {
  if (taskInFlight) return
  taskInFlight = true
  try {
    const list = await listTasks()
    tasks.value = list
    taskError.value = null
    const maxId = list.reduce((m, t) => Math.max(m, t.id), 0)
    if (knownMaxId.value === null) {
      // 首次加载只记录基线，不把历史任务当成新任务提示
      knownMaxId.value = maxId
      return
    }
    if (maxId > knownMaxId.value) {
      const baseline = knownMaxId.value
      const fresh = list.filter((t) => t.id > baseline)
      knownMaxId.value = maxId
      for (const t of fresh) {
        if (!newTaskIds.value.includes(t.id)) newTaskIds.value.push(t.id)
        ElNotification({
          title: '新任务已生成',
          message: `#${t.id} ${t.target_username} · ${planSourceLabel(t.plan_source)} · ${taskStatusLabel(t.status)}`,
          type: 'success',
          duration: 6000,
        })
      }
    }
  } catch (e) {
    taskError.value = describeError(e)
  } finally {
    taskInFlight = false
  }
}

function goTask(id: number): void {
  void router.push({ path: '/tasks', query: { focus: String(id) } })
}

// 切换用户名时重置错密点击计数，避免“第 N 次点击”与当前账号实际失败次数错位
watch(username, () => {
  wrongClickCount.value = 0
})

onMounted(() => {
  void refreshMyTasks()
  taskTimer = window.setInterval(() => {
    void refreshMyTasks()
  }, 3000)
})

onUnmounted(() => {
  if (taskTimer !== undefined) {
    window.clearInterval(taskTimer)
    taskTimer = undefined
  }
})
</script>

<template>
  <div class="login-lab">
    <el-alert
      class="section-card"
      type="info"
      :closable="false"
      show-icon
      title="token 只保存在当前页面内存（不写 localStorage / sessionStorage，也不打印到 console）；页面仅显示前 4 后 4 掩码。"
    />
    <el-alert
      v-if="!canOperate"
      class="section-card"
      type="warning"
      :closable="false"
      show-icon
      title="当前角色为只读观察员（OBSERVER）：写操作按钮（注册 / 登录 / 错密码模拟 / 令牌置过期 / 解锁）已禁用，仅可查看 /me 与任务列表；即使绕过前端禁用，服务端也会返回 403。"
    />
    <el-alert
      class="section-card"
      type="info"
      :closable="false"
      show-icon
      title="本页 token 是被诊断业务账号（auth-service）的登录令牌，与顶部控制台登录会话（运维人员）是两套独立体系；所有请求仍会自动携带控制台登录 token 供后端鉴权与审计。"
    />

    <el-row :gutter="16">
      <el-col :xs="24" :lg="11">
        <el-card class="section-card" shadow="never">
          <template #header>
            <strong>登录测试台 · 操作面板</strong>
          </template>

          <el-form label-width="72px" @submit.prevent>
            <el-form-item label="用户名">
              <el-input v-model="username" placeholder="例如 fe_probe" clearable />
            </el-form-item>
            <el-form-item label="密码">
              <el-input v-model="password" type="password" show-password placeholder="注册 / 登录用密码" />
            </el-form-item>
            <el-form-item label="解锁原因">
              <el-input
                v-model="unlockReason"
                maxlength="200"
                clearable
                placeholder="解锁原因（选填，写入审计 detail）"
                :disabled="!canOperate"
              />
            </el-form-item>
          </el-form>

          <div class="op-group">
            <div class="op-title">基础操作</div>
            <div class="toolbar">
              <el-button
                type="primary"
                :loading="loading === 'register'"
                :disabled="!canOperate || (!!loading && loading !== 'register')"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click="onRegister"
              >
                注册
              </el-button>
              <el-button
                type="primary"
                plain
                :loading="loading === 'login'"
                :disabled="!canOperate || (!!loading && loading !== 'login')"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click="onLogin"
              >
                登录
              </el-button>
              <el-button
                :loading="loading === 'me'"
                :disabled="!!loading && loading !== 'me'"
                @click="onMe"
              >
                查 /me
              </el-button>
            </div>
          </div>

          <div class="op-group">
            <div class="op-title">一键模拟故障</div>
            <div class="toolbar">
              <el-button
                type="warning"
                plain
                :loading="loading === 'wrong'"
                :disabled="!canOperate || (!!loading && loading !== 'wrong')"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click="onWrongPasswordOnce"
              >
                错密码登录一次（已点 {{ wrongClickCount }} 次）
              </el-button>
              <el-button
                type="warning"
                plain
                :loading="loading === 'expire'"
                :disabled="!canOperate || (!!loading && loading !== 'expire')"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click="onExpireAndTrigger"
              >
                令牌置过期并触发
              </el-button>
              <el-button
                type="danger"
                plain
                :loading="loading === 'unlock'"
                :disabled="!canOperate || (!!loading && loading !== 'unlock')"
                :title="canOperate ? '' : '需要运维操作员（OPERATOR）及以上角色'"
                @click="onUnlock"
              >
                解锁账号
              </el-button>
            </div>
            <div class="hint muted">
              错密码连点 3 次：前两次 PASSWORD_WRONG，第 3 次 ACCOUNT_LOCKED；令牌置过期先调
              auth expire-token，成功后再带当前 token 调 /me 触发事件；解锁走主工程 /api/admin/unlock（可填可选原因写入审计）。
            </div>
          </div>

          <div class="token-box">
            <div class="op-title">当前 token（仅内存）</div>
            <div v-if="token" class="token-row">
              <span class="mono">{{ maskToken(token) }}</span>
              <span class="muted">归属用户：{{ tokenOwner || '—' }}</span>
              <el-button size="small" @click="onCopyToken">复制 token</el-button>
            </div>
            <div v-else class="muted">暂无 token（请用正确密码登录）</div>
          </div>
        </el-card>
      </el-col>

      <el-col :xs="24" :lg="13">
        <el-card class="section-card" shadow="never">
          <template #header>
            <div class="card-head">
              <strong>我的任务（最近 5 条）</strong>
              <span class="muted">每 3 秒自动刷新，新任务会有通知与 NEW 标记</span>
            </div>
          </template>
          <el-alert v-if="taskError" type="error" :closable="false" class="inline-alert" :title="`任务列表刷新失败：${taskError}`" />
          <el-empty v-if="myTasks.length === 0" description="当前用户名下暂无任务（在左侧操作后自动出现）" :image-size="60" />
          <div v-for="t in myTasks" :key="t.id" class="mini-task" :class="{ 'is-new': newTaskIds.includes(t.id) }">
            <div class="mini-task-head">
              <span class="mono">#{{ t.id }}</span>
              <el-tag v-if="newTaskIds.includes(t.id)" type="danger" size="small" effect="dark">NEW</el-tag>
              <el-tag size="small" :type="isPlaybook(t.plan_source) ? 'success' : 'info'">
                {{ planSourceLabel(t.plan_source) }}
              </el-tag>
              <el-tag size="small" type="warning">{{ taskStatusLabel(t.status) }}</el-tag>
              <el-button link type="primary" size="small" @click="goTask(t.id)">看详情</el-button>
            </div>
            <div class="mini-task-sub muted">
              {{ t.target_username }} · {{ formatBackendTime(t.created_at) }}
              <span class="muted">（后端时间，UTC 渲染，已知挂账）</span>
            </div>
          </div>
        </el-card>

        <el-card class="section-card" shadow="never">
          <template #header>
            <div class="card-head">
              <strong>最近操作响应（最多 8 条）</strong>
              <span class="muted">token 字段已掩码；同时展示成功 / 业务失败 / 连不上</span>
            </div>
          </template>
          <el-empty v-if="results.length === 0" description="还没有操作记录" :image-size="60" />
          <div v-for="r in results" :key="r.key" class="result-block" :class="'result-' + r.status">
            <div class="result-title">
              <el-tag
                size="small"
                :type="r.status === 'ok' ? 'success' : r.status === 'fail' ? 'warning' : r.status === 'error' ? 'danger' : 'info'"
              >
                {{ r.status === 'ok' ? '成功' : r.status === 'fail' ? '业务失败' : r.status === 'error' ? '请求异常' : '信息' }}
              </el-tag>
              <span>{{ r.title }}</span>
            </div>
            <div class="result-rows">
              <div v-for="row in r.rows" :key="row.label" class="result-row">
                <span class="result-label">{{ row.label }}</span>
                <span class="result-value text-pre">{{ row.value }}</span>
              </div>
            </div>
            <details class="raw-details">
              <summary>原始响应</summary>
              <pre class="raw-json text-pre mono">{{ r.raw }}</pre>
            </details>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.op-group {
  margin-top: 14px;
}

.op-title {
  font-weight: 600;
  margin-bottom: 8px;
  color: #374151;
}

.hint {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.6;
}

.token-box {
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px dashed #e5e7eb;
}

.token-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.inline-alert {
  margin-bottom: 10px;
}

.mini-task {
  padding: 8px 10px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  margin-bottom: 8px;
}

.mini-task.is-new {
  border-color: #f56c6c;
  background: #fef2f2;
}

.mini-task-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.mini-task-sub {
  margin-top: 4px;
  font-size: 12px;
}

.result-block {
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 10px;
  margin-bottom: 10px;
  border-left-width: 4px;
}

.result-block.result-ok {
  border-left-color: #16a34a;
}

.result-block.result-fail {
  border-left-color: #d97706;
}

.result-block.result-error {
  border-left-color: #dc2626;
  background: #fef2f2;
}

.result-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  margin-bottom: 6px;
}

.result-rows {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.result-row {
  display: flex;
  gap: 8px;
  font-size: 13px;
}

.result-label {
  flex: 0 0 92px;
  color: #6b7280;
}

.result-value {
  flex: 1;
  min-width: 0;
}

.raw-details {
  margin-top: 8px;
}

.raw-details summary {
  cursor: pointer;
  color: #4b5563;
  font-size: 12px;
}

.raw-json {
  margin: 6px 0 0;
  padding: 8px;
  background: #f3f4f6;
  border-radius: 4px;
  font-size: 12px;
  max-height: 200px;
  overflow: auto;
}
</style>
