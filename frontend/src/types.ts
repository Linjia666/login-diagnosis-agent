// 与后端接口字段一一对应的类型（snake_case，不擅自改名）
export type TaskStatus =
  | 'CREATED'
  | 'PLANNING'
  | 'INVESTIGATING'
  | 'WAITING_HUMAN'
  | 'VERIFYING'
  | 'CONCLUDED'
  | 'BUDGET_EXCEEDED'
  | string

export type StepStatus = 'PENDING' | 'DONE' | 'WAITING_HUMAN' | 'DENIED' | 'SKIPPED' | string

export interface TaskSummary {
  id: number
  user_id: string
  target_username: string
  problem: string
  status: TaskStatus
  conclusion: string | null
  open_items: string | null
  plan_source: string | null
  created_at: string
  updated_at: string
}

export interface TaskStep {
  id: number
  task_id: number
  seq: number
  action: string
  tool_name: string | null
  expected: string | null
  evidence: string | null
  finding: string | null
  status: StepStatus
  created_at: string
}

export interface ToolCall {
  id: number
  task_id: number
  step_id: number | null
  tool_name: string
  target: string | null
  status: string
  duration_ms: number | null
  output_size: number | null
  error: string | null
  created_at: string
}

export interface TaskDetail extends TaskSummary {
  steps: TaskStep[]
  tool_calls: ToolCall[]
}

export interface RegisterResponse {
  success: boolean
  message: string
}

export interface LoginResponse {
  success: boolean
  failReason: string | null
  traceId: string | null
  token: string | null
}

export interface MeResponse {
  success: boolean
  failReason: string | null
  username: string | null
  tokenExpiresAt: string | null
}

export interface ExpireTokenResponse {
  success: boolean
  message: string
}

export interface AdminUnlockResponse {
  username: string
  unlocked: boolean
  error?: string
}

export interface ProbeResult {
  alive: boolean
  detail: string
}
