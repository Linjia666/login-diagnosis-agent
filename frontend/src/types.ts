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

// 4b SLA 等级（后端 TaskSlaPolicy 计算）：正常/临近/超时；非 WAITING_HUMAN 为 null
export type SlaLevel = 'NORMAL' | 'NEAR' | 'OVERDUE' | string

// 4b 证据可信度（后端确定性判定，前端只展示）
export type CredibilityCode =
  | 'FACT_CONFIRMED'
  | 'CROSS_VERIFIED'
  | 'AGENT_INFERRED'
  | 'INSUFFICIENT'
  | 'QUERY_FAILED'
  | string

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
  // 4b 工单协作字段：负责人、最近认领/转派时间、等待起点与等待秒数（仅 WAITING_HUMAN 有值）
  assignee?: string | null
  assigned_at?: string | null
  waiting_since?: string | null
  waiting_seconds?: number | null
  sla_level?: SlaLevel | null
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
  // 4b 证据来源与可信度标注（后端给字段）
  source_tool?: string | null
  source_system?: string | null
  source_label?: string | null
  credibility?: CredibilityCode
  credibility_label?: string | null
  // 4b 该步文本是否经过后端脱敏替换（前端用于蒙版样式）
  redacted?: boolean
  created_at: string
}

// 4b 任务人工备注
export interface TaskNote {
  id: number
  task_id: number
  author: string
  content: string
  created_at: string
}

// 4b 转派候选人（启用状态 OPERATOR/ADMIN）
export interface AssignableUser {
  username: string
  role: string
}

// 4b 任务列表筛选参数：assignee=me/unassigned/用户名；onlyWaiting=只查等待人工
export interface TaskListParams {
  userId?: string
  status?: string
  assignee?: string
  onlyWaiting?: boolean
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
  // 来源事件：后端按 login_event.task_id 反查（id 升序）；is_merged=false 为建单事件、true 为合并事件
  source_events?: EventItem[]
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

// 登录失败事件状态（后端 process_status 固定四态）
export type EventStatus = 'RECEIVED' | 'TASK_CREATED' | 'IGNORED' | 'CREATE_FAILED'

// 单事件重处理返回 outcome（后端 LoginEventProcessor.ProcessOutcome）
export type ReprocessOutcome = 'TASK_CREATED' | 'IGNORED' | 'CREATE_FAILED' | 'SKIPPED'

// 事件行（接口返回 Map，字段与 login_event 列同名；is_merged / reprocess_allowed 为后端 SQL 计算列）
export interface EventItem {
  id: number
  event_id: string
  username: string
  fail_reason: string
  token_id: string | null
  trace_id: string | null
  occurred_at: string | null
  process_status: EventStatus
  process_error: string | null
  task_id: number | null
  received_at: string
  processed_at: string | null
  // 合并口径：同 task_id 的事件里 id 不是最小的那条（防风暴合并至已有任务）
  is_merged: boolean
  // 可重处理口径：未挂任务，且（CREATE_FAILED 或 RECEIVED 且接收已满 5 分钟）
  reprocess_allowed: boolean
}

export interface EventDetail extends EventItem {
  task_status: TaskStatus | null
  task_conclusion: string | null
}

export interface EventStats {
  total: number
  by_status: Record<string, number>
  last_hour: number
  create_failed: number
}

export interface ReprocessResult {
  event_id: string
  outcome: ReprocessOutcome
  event: EventDetail
}

// 诊断接口（POST /api/diagnose）响应：字段与后端 DiagnosisResult 一一对应，不增不减
export interface DiagnosisResult {
  conclusion: string | null
  evidence: string[] | null
  suggestion: string | null
}

// 手册问答（GET /api/handbook/qa）：引用片段来自后端两路检索器，检索不到为空数组
export interface HandbookCitation {
  chapter: string
  snippet: string
}

export interface HandbookQaResponse {
  question: string
  answer: string
  citations: HandbookCitation[]
}

// ===== 控制台登录与 RBAC（运维人员体系，与 auth_demo 业务账号无关） =====

export type ConsoleRole = 'OBSERVER' | 'OPERATOR' | 'ADMIN'

export interface ConsoleUser {
  id: number
  username: string
  role: ConsoleRole
  enabled: boolean
  created_at: string
}

export interface ConsoleMe {
  id: number
  username: string
  role: ConsoleRole
  expires_at: string
}

export interface ConsoleLoginResponse {
  token: string
  expires_at: string
  user: {
    id: number
    username: string
    role: ConsoleRole
  }
}

export interface AuditLogItem {
  id: number
  operator: string
  role: string | null
  action: string
  target_type: string | null
  target_id: string | null
  detail: string | null
  result: 'SUCCESS' | 'FAIL' | string
  created_at: string
}

export interface AuditLogPage {
  total: number
  page: number
  size: number
  items: AuditLogItem[]
}

// ===== 五期运行质量监控（GET /api/metrics/overview）：所有数值来自后端 SQL 聚合 =====

export type MetricsRange = '24h' | '7d' | 'all'

// 单个指标：value 为 null 且 available=false 时前端必须显示“暂无数据”，不得显示 0%
export interface MetricItem {
  key: string
  label: string
  value: number | null
  numerator: number | null
  denominator: number | null
  unit: string
  available: boolean
  reason: 'NO_DATA' | 'NOT_STORED' | null
  description: string
  source_tables: string[]
  extra?: Record<string, unknown>
}

export interface KeyCountItem {
  key: string
  count: number
  percentage: number | null
}

export interface KeyCountDistribution {
  total: number
  items: KeyCountItem[]
  source_tables: string[]
}

export interface ToolDistItem {
  tool_name: string
  calls: number
  failed: number
  failure_rate: number | null
  avg_duration_ms: number | null
  percentage: number | null
}

export interface ToolDistribution {
  total: number
  items: ToolDistItem[]
  source_tables: string[]
}

export interface ModelBindingItem {
  label: string
  model_config_id: number | null
  model_version: number | null
  model_config_name: string | null
  task_count: number
  concluded_count: number
  completion_rate: number | null
  percentage: number | null
}

export interface ModelBindingDistribution {
  total: number
  items: ModelBindingItem[]
  source_tables: string[]
  note?: string
}

export interface TrendDay {
  date: string
  events: number
  tasks_created: number
  tasks_concluded: number
}

export interface TrendBlock {
  available: boolean
  start_date: string
  end_date: string
  days: TrendDay[]
  // 后端按分桶明细累加的合计，前端不自行求和
  totals: {
    events: number
    tasks_created: number
    tasks_concluded: number
  }
  source_tables: string[]
  note?: string
}

export interface MetricsDistributions {
  event_fail_reason: KeyCountDistribution
  event_process_status: KeyCountDistribution
  task_status: KeyCountDistribution
  tool_by_name: ToolDistribution
  model_by_binding: ModelBindingDistribution
}

export interface MetricsOverview {
  range: MetricsRange
  range_start: string | null
  range_end: string
  generated_at: string
  sla_overdue_seconds: number
  sla_overdue_minutes: number
  metrics: Record<string, MetricItem>
  distributions: MetricsDistributions
  trends: TrendBlock
}
