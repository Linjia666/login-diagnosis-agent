// 展示层格式化工具：不做任何业务判断，只把后端字段转成可读文案

// 后端任务/步骤时间字段按 Timestamp 序列化为 UTC（已知挂账，比本地时间差 8 小时）：
// 这里不做时区换算、不冒充本地时间，只把 ISO 字符串中的 T 换成空格原样展示
export function formatBackendTime(value: string | null | undefined): string {
  if (!value) return '—'
  return value.replace('T', ' ')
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
