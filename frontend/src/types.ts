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
  // 任务绑定的模型配置：历史任务两列为空；配置已被删除时名称为空
  model_config_id?: number | null
  model_version?: number | null
  model_config_name?: string | null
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

// 模型配置（接口视图）：key 只回掩码，永不返回密文/明文
export interface ModelConfig {
  id: number
  name: string
  provider: string
  base_url: string
  model_name: string
  api_key_mask: string
  version: number
  active: boolean
  created_by: string
  created_at: string
  updated_at: string
}

// 新增/编辑载荷：编辑时 api_key 留空表示保持原 key
export interface ModelConfigPayload {
  name: string
  provider: string
  base_url: string
  model_name: string
  api_key?: string
}

export interface ModelTestResult {
  success: boolean
  latency_ms: number
  message: string
}

export interface ModelSwitchHistory {
  id: number
  from_config_id: number | null
  from_config_name: string | null
  to_config_id: number
  to_config_name: string | null
  operator: string
  reason: string | null
  created_at: string
}

export interface ModelActivateResult {
  success: boolean
  config: ModelConfig
  history_id: number
  previous_config_id: number | null
  latency_ms: number
}
