// 展示层格式化工具：不做任何业务判断，只把后端字段转成可读文案

// 后端任务/步骤时间字段按 Timestamp 序列化为 UTC（已知挂账，比本地时间差 8 小时）：
// 这里不做时区换算、不冒充本地时间，只把 ISO 字符串中的 T 换成空格原样展示
export function formatBackendTime(value: string | null | undefined): string {
  if (!value) return '—'
  return value.replace('T', ' ')
}

// 监控指标数字展示：最多保留 2 位小数并去掉尾随 0（只做展示格式化，不做业务计算）
export function formatMetricNumber(v: number): string {
  if (!Number.isFinite(v)) return '—'
  const fixed = v.toFixed(2)
  return fixed.replace(/\.00$/, '').replace(/(\.\d)0$/, '$1')
}

// token 只在页面显示掩码（前 4 后 4），完整值只保留在内存变量里
export function maskToken(token: string | null | undefined): string {
  if (!token) return '—'
  if (token.length <= 8) return '*'.repeat(token.length)
  return `${token.slice(0, 4)}****${token.slice(-4)}`
}

export function isPlaybook(planSource: string | null | undefined): boolean {
  return !!planSource && planSource.startsWith('PLAYBOOK:')
}

export function planSourceLabel(planSource: string | null | undefined): string {
  if (!planSource) return '未生成'
  if (planSource === 'LLM_FREE') return 'LLM_FREE（自由计划）'
  if (planSource.startsWith('PLAYBOOK:')) {
    return `剧本 ${planSource.slice('PLAYBOOK:'.length)}`
  }
  return planSource
}

export const TASK_STATUS_LABELS: Record<string, string> = {
  CREATED: '已创建',
  PLANNING: '规划中',
  INVESTIGATING: '排查中',
  WAITING_HUMAN: '等待人工',
  VERIFYING: '复查中',
  CONCLUDED: '已收尾',
  BUDGET_EXCEEDED: '预算超限',
}

export function taskStatusLabel(status: string): string {
  return TASK_STATUS_LABELS[status] ?? status
}

// 终止态：任务收尾后详情不再轮询（BUDGET_EXCEEDED 不在主链上，但同样已结束）
export function isTerminalStatus(status: string): boolean {
  return status === 'CONCLUDED' || status === 'BUDGET_EXCEEDED'
}

// 主状态链：BUDGET_EXCEEDED 不在链上，单独以警告标签展示
export const TASK_FLOW_CHAIN = [
  'CREATED',
  'PLANNING',
  'INVESTIGATING',
  'WAITING_HUMAN',
  'VERIFYING',
  'CONCLUDED',
] as const

// ===== 4b 协作看板：SLA / 等待时长 / 可信度展示映射（只做展示映射，判定全在后端） =====

export const SLA_LEVEL_LABELS: Record<string, string> = {
  NORMAL: '正常',
  NEAR: '临近',
  OVERDUE: '超时',
}

export function slaLevelLabel(level: string | null | undefined): string {
  if (!level) return '—'
  return SLA_LEVEL_LABELS[level] ?? level
}

export function slaLevelTagType(level: string | null | undefined): 'success' | 'warning' | 'danger' | 'info' {
  switch (level) {
    case 'NORMAL':
      return 'success'
    case 'NEAR':
      return 'warning'
    case 'OVERDUE':
      return 'danger'
    default:
      return 'info'
  }
}

// 等待时长：后端给秒数，这里只转成“X 分钟”（不足 1 分钟显示“不足 1 分钟”）
export function formatWaitingDuration(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds)) return '—'
  const safe = Math.max(0, Math.floor(seconds))
  if (safe < 60) return '不足 1 分钟'
  return `${Math.floor(safe / 60)} 分钟`
}

export const CREDIBILITY_LABELS: Record<string, string> = {
  FACT_CONFIRMED: '事实确认',
  CROSS_VERIFIED: '交叉验证',
  AGENT_INFERRED: 'Agent 推断',
  INSUFFICIENT: '证据不足',
  QUERY_FAILED: '查询失败',
}

// 可信度判定规则说明（与后端 EvidenceCredibilityService 规则表一致，仅用于 tooltip 解释）
export const CREDIBILITY_RULES: Record<string, string> = {
  FACT_CONFIRMED: '工具原文含关键事实：剧本事实片段、账号完整状态字段、登录原因码原文或人工回执原文',
  CROSS_VERIFIED: 'finding 引用证据原文片段，且任务内另有不同工具的成功证据步互相印证（无否定表述）',
  AGENT_INFERRED: '步骤已完成且有 finding，但未直接确认关键事实、也无原文引用互证（模型概括）',
  INSUFFICIENT: '无证据原文，或步骤未执行/等待人工/已跳过/被拒绝',
  QUERY_FAILED: '工具返回失败文案，或 tool_audit 最新状态为 TIMEOUT/ERROR/UNKNOWN',
}

export function credibilityLabel(code: string | null | undefined, fallback?: string | null): string {
  if (fallback) return fallback
  if (!code) return '证据不足'
  return CREDIBILITY_LABELS[code] ?? code
}

export function credibilityTagType(code: string | null | undefined): 'success' | 'primary' | 'warning' | 'danger' | 'info' {
  switch (code) {
    case 'FACT_CONFIRMED':
      return 'success'
    case 'CROSS_VERIFIED':
      return 'primary'
    case 'AGENT_INFERRED':
      return 'warning'
    case 'QUERY_FAILED':
      return 'danger'
    default:
      return 'info'
  }
}
