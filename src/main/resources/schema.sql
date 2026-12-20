-- 对话记忆快照表：每次保存新增一个版本，永不覆盖；取最新版本即当前记忆
CREATE TABLE IF NOT EXISTS chat_memory_snapshot (
                                                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                                    memory_id VARCHAR(100) NOT NULL COMMENT '会话id',
    version INT NOT NULL COMMENT '版本号，从1开始递增',
    messages MEDIUMTEXT COMMENT '这一版的消息列表JSON',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '这一版的保存时间',
    UNIQUE KEY uk_memory_version (memory_id, version)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 结构化长期记忆表：一条 = 一个事实或偏好，同 key 新版本替代旧版本（旧行标 SUPERSEDED 不删）
CREATE TABLE IF NOT EXISTS agent_memory (
                                            id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                            memory_id VARCHAR(50) NOT NULL COMMENT '记忆业务id，如 mem_10001',
    tenant_id VARCHAR(50) NOT NULL DEFAULT 'default' COMMENT '租户id',
    user_id VARCHAR(50) NOT NULL COMMENT '这条记忆属于哪个用户',
    agent_id VARCHAR(50) NOT NULL COMMENT '哪个Agent写的',
    memory_type VARCHAR(30) NOT NULL COMMENT 'preference偏好 / fact事实 / episode经历',
    content_key VARCHAR(100) NOT NULL COMMENT '记忆的键',
    content_value TEXT COMMENT '记忆的值',
    description VARCHAR(500) COMMENT '人话描述',
    scope VARCHAR(20) NOT NULL DEFAULT 'user' COMMENT '作用域',
    source_type VARCHAR(30) COMMENT 'user_explicit / inferred / tool',
    task_id VARCHAR(50) COMMENT '产生这条记忆的任务id',
    confidence DECIMAL(3,2) DEFAULT 1.00 COMMENT '可信度 0-1',
    importance DECIMAL(3,2) DEFAULT 0.50 COMMENT '重要性 0-1',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / SUPERSEDED / EXPIRED',
    version INT NOT NULL DEFAULT 1 COMMENT '同一key的第几版',
    valid_from DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    expires_at DATETIME(3) NULL COMMENT '过期时间，NULL表示不过期',
    sensitivity VARCHAR(20) NOT NULL DEFAULT 'NORMAL' COMMENT '敏感级别',
    access_policy VARCHAR(30) NOT NULL DEFAULT 'OWNER_ONLY' COMMENT '访问策略',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_lookup (tenant_id, user_id, agent_id, content_key, status)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 排查任务主表：一条 = 一个排查任务，status 是状态机的当前状态，结论和未完成事项在收尾时回填
CREATE TABLE IF NOT EXISTS investigation_task (
                                                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                                  user_id VARCHAR(50) NOT NULL COMMENT '发起排查的用户id',
    target_username VARCHAR(100) NOT NULL COMMENT '被排查的登录账号',
    problem VARCHAR(500) COMMENT '用户描述的问题',
    status VARCHAR(30) NOT NULL COMMENT 'CREATED/PLANNING/INVESTIGATING/WAITING_HUMAN/VERIFYING/CONCLUDED',
    conclusion TEXT COMMENT '核查后的最终结论',
    open_items TEXT COMMENT '未完成事项，无则填无',
    plan_source VARCHAR(64) COMMENT '计划来源：PLAYBOOK:剧本编号=剧本计划，LLM_FREE=模型自由计划',
    -- 4b 工单协作三列：负责人/最近认领转派时间/进入 WAITING_HUMAN 时间（离开清空）
    assignee VARCHAR(64) NULL COMMENT '认领/转派的操作员（sys_user.username）',
    assigned_at DATETIME(3) NULL COMMENT '最近一次认领/转派时间',
    waiting_since DATETIME(3) NULL COMMENT '进入 WAITING_HUMAN 的时间，离开清空',
    model_config_id BIGINT NULL COMMENT '建单时绑定的模型配置 id（历史任务为空）',
    model_version INT NULL COMMENT '建单时绑定的模型配置版本（历史任务为空）',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_task_assignee (assignee)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 排查步骤表：任务的证据链，一条 = 计划中的一步，evidence/finding 在执行后回填
CREATE TABLE IF NOT EXISTS investigation_step (
                                                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                                  task_id BIGINT NOT NULL COMMENT '所属任务id',
                                                  seq INT NOT NULL COMMENT '第几步，从1开始',
                                                  action VARCHAR(500) COMMENT '这一步要做什么',
    tool_name VARCHAR(50) COMMENT '用哪个工具：queryAccount/queryLoginRecords/askHandbook/HUMAN',
    expected VARCHAR(500) COMMENT '预期看到什么',
    evidence TEXT COMMENT '实际取到的证据',
    finding TEXT COMMENT '本步的判断结论',
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/DONE/SKIPPED/WAITING_HUMAN',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_task_seq (task_id, seq)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;





-- 邮件发送日志表：通知邮件每发一封（或跳过一次）落一行，既是审计记录，也是防重复发送的依据
CREATE TABLE IF NOT EXISTS email_log (
                                         id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                         user_id VARCHAR(50) NOT NULL COMMENT '触发通知的用户id',
    recipient VARCHAR(200) NOT NULL COMMENT '收件人邮箱',
    subject VARCHAR(200) COMMENT '邮件标题',
    conclusion_excerpt VARCHAR(500) COMMENT '触发通知的诊断结论摘要，便于事后对账',
    status VARCHAR(30) NOT NULL COMMENT 'SENT已发送 / FAILED发送失败 / SKIPPED_DUPLICATE防重跳过',
    detail VARCHAR(500) COMMENT '发送结果原文或跳过原因',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_dedup (user_id, recipient, status, created_at)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE IF NOT EXISTS tool_audit (
                                          id          BIGINT PRIMARY KEY AUTO_INCREMENT,
                                          task_id     BIGINT       COMMENT '所属任务',
                                          step_id     BIGINT       COMMENT '所属步骤；resume 复查这类非步骤调用为空',
                                          tool_name   VARCHAR(64)  NOT NULL COMMENT '工具名',
    target      VARCHAR(64)  COMMENT '入参摘要：目标账号（不存全文）',
    status      VARCHAR(16)  NOT NULL COMMENT 'OK / TIMEOUT / ERROR / UNKNOWN',
    duration_ms BIGINT       COMMENT '耗时毫秒',
    output_size INT          COMMENT '出参长度（字符数）；全文在步骤证据里，这里只记大小',
    error       VARCHAR(255) COMMENT 'ERROR 时的异常信息',
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    ) COMMENT '工具调用审计：经 Registry 的每次调用落一行';

-- 登录失败事件接收表：auth-service 的 outbox 投递过来，Agent 侧先只落库（process_status 停在 RECEIVED）
-- event_id 唯一：同一事件重复投递只会命中已有行，靠它做幂等去重
CREATE TABLE IF NOT EXISTS login_event (
                                           id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                           event_id VARCHAR(36) NOT NULL COMMENT '事件唯一 ID，与 auth 侧 outbox 一致，用于去重',
    username VARCHAR(64) NOT NULL COMMENT '登录尝试的账号',
    fail_reason VARCHAR(32) NOT NULL COMMENT '失败原因码',
    token_id VARCHAR(36) NULL COMMENT '/me 路径携带的被校验令牌 ID',
    trace_id VARCHAR(36) NULL COMMENT '链路 ID，可与 auth_login_record 对应',
    occurred_at DATETIME NULL COMMENT '事件在 auth 侧的发生时间',
    process_status VARCHAR(16) NOT NULL DEFAULT 'RECEIVED' COMMENT 'RECEIVED 已接收（本期到此为止）',
    process_error VARCHAR(500) NULL COMMENT '后续处理失败时的错误信息',
    task_id BIGINT NULL COMMENT '后续建单时关联的任务 ID，本期恒为 NULL',
    received_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Agent 收到事件的时间',
    processed_at DATETIME NULL COMMENT '后续处理完成时间，本期恒为 NULL',
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_user_time (username, received_at)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='登录失败事件接收表';

-- 对话模型配置表：api_key 只存密文（AES-GCM，主密钥在环境变量 MODEL_CONFIG_MASTER_KEY），接口永不返回密文与明文
CREATE TABLE IF NOT EXISTS model_config (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL COMMENT '配置名称',
    provider VARCHAR(30) NOT NULL COMMENT '供应商标识：zhipu/deepseek/qwen/openai/ollama',
    base_url VARCHAR(255) NOT NULL COMMENT 'OpenAI 兼容接口基础地址',
    model_name VARCHAR(100) NOT NULL COMMENT '模型名',
    api_key_cipher TEXT NOT NULL COMMENT 'API Key 密文：v1:Base64(IV||密文)',
    version INT NOT NULL DEFAULT 1 COMMENT '配置版本，每次编辑递增（切换不改版本）',
    active TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否当前生效配置',
    created_by VARCHAR(50) NOT NULL COMMENT '创建人（本地演示固定 local-admin）',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_active (active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='对话模型配置表';

-- 模型切换历史表：每次设为当前（含回滚）落一行，供追溯与回滚
CREATE TABLE IF NOT EXISTS model_switch_history (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    from_config_id BIGINT NULL COMMENT '切换前配置 id（首次切换可能为空）',
    to_config_id BIGINT NOT NULL COMMENT '切换后配置 id',
    operator VARCHAR(50) NOT NULL COMMENT '操作人（本地演示固定 local-admin）',
    reason VARCHAR(500) NULL COMMENT '切换/回滚原因',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模型切换历史表';

-- 存量库兼容：investigation_task 补 model_config_id / model_version 两列（幂等，不删表不改旧列）
SET @col_model_config = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND COLUMN_NAME = 'model_config_id');
SET @ddl_model_config = IF(@col_model_config = 0,
    'ALTER TABLE investigation_task ADD COLUMN model_config_id BIGINT NULL COMMENT ''建单时绑定的模型配置 id（历史任务为空）''',
    'SELECT 1');
PREPARE stmt_model_config FROM @ddl_model_config;
EXECUTE stmt_model_config;
DEALLOCATE PREPARE stmt_model_config;

SET @col_model_version = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND COLUMN_NAME = 'model_version');
SET @ddl_model_version = IF(@col_model_version = 0,
    'ALTER TABLE investigation_task ADD COLUMN model_version INT NULL COMMENT ''建单时绑定的模型配置版本（历史任务为空）''',
    'SELECT 1');
PREPARE stmt_model_version FROM @ddl_model_version;
EXECUTE stmt_model_version;
DEALLOCATE PREPARE stmt_model_version;

-- 存量库兼容（4b）：investigation_task 幂等补 assignee / assigned_at / waiting_since 三列与 assignee 索引
SET @col_assignee = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND COLUMN_NAME = 'assignee');
SET @ddl_assignee = IF(@col_assignee = 0,
    'ALTER TABLE investigation_task ADD COLUMN assignee VARCHAR(64) NULL COMMENT ''认领/转派的操作员（sys_user.username）''',
    'SELECT 1');
PREPARE stmt_assignee FROM @ddl_assignee;
EXECUTE stmt_assignee;
DEALLOCATE PREPARE stmt_assignee;

SET @col_assigned_at = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND COLUMN_NAME = 'assigned_at');
SET @ddl_assigned_at = IF(@col_assigned_at = 0,
    'ALTER TABLE investigation_task ADD COLUMN assigned_at DATETIME(3) NULL COMMENT ''最近一次认领/转派时间''',
    'SELECT 1');
PREPARE stmt_assigned_at FROM @ddl_assigned_at;
EXECUTE stmt_assigned_at;
DEALLOCATE PREPARE stmt_assigned_at;

SET @col_waiting_since = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND COLUMN_NAME = 'waiting_since');
SET @ddl_waiting_since = IF(@col_waiting_since = 0,
    'ALTER TABLE investigation_task ADD COLUMN waiting_since DATETIME(3) NULL COMMENT ''进入 WAITING_HUMAN 的时间，离开清空''',
    'SELECT 1');
PREPARE stmt_waiting_since FROM @ddl_waiting_since;
EXECUTE stmt_waiting_since;
DEALLOCATE PREPARE stmt_waiting_since;

SET @idx_task_assignee = (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'investigation_task' AND INDEX_NAME = 'idx_task_assignee');
SET @ddl_task_assignee_idx = IF(@idx_task_assignee = 0,
    'ALTER TABLE investigation_task ADD KEY idx_task_assignee (assignee)',
    'SELECT 1');
PREPARE stmt_task_assignee_idx FROM @ddl_task_assignee_idx;
EXECUTE stmt_task_assignee_idx;
DEALLOCATE PREPARE stmt_task_assignee_idx;

-- 控制台用户表（运维人员，与 auth_demo 的业务账号完全分离）：密码只存 BCrypt 哈希
CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL COMMENT '控制台登录用户名',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希，绝不回传前端',
    role VARCHAR(16) NOT NULL COMMENT '角色：OBSERVER / OPERATOR / ADMIN',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '1 启用 / 0 禁用',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_sys_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='控制台用户表';

-- 控制台会话表：只存 token 的 SHA-256 哈希，明文 token 仅在登录响应返回一次
CREATE TABLE IF NOT EXISTS sys_session (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(64) NOT NULL COMMENT 'SHA-256(token) 十六进制',
    user_id BIGINT NOT NULL COMMENT '关联 sys_user.id',
    expires_at DATETIME(3) NOT NULL COMMENT '过期时间（登录时间 + 8 小时）',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_session_token_hash (token_hash),
    KEY idx_session_user (user_id),
    KEY idx_session_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='控制台会话表';

-- 控制台审计日志表：记录关键操作、越权拒绝与结果；detail 已脱敏，不含密码/token/API Key
CREATE TABLE IF NOT EXISTS audit_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    operator VARCHAR(64) NOT NULL COMMENT '操作人用户名（匿名/失败登录为尝试的用户名或 anonymous）',
    role VARCHAR(16) NULL COMMENT '操作时的角色',
    action VARCHAR(64) NOT NULL COMMENT '动作码，如 LOGIN_SUCCESS / UNLOCK / MODEL_CONFIG_ACTIVATE / ACCESS_DENIED',
    target_type VARCHAR(32) NULL COMMENT '目标类型，如 TASK / EVENT / MODEL_CONFIG / AUTH_ACCOUNT / API',
    target_id VARCHAR(100) NULL COMMENT '目标标识（任务号、事件号、配置 id、用户名、请求路径等）',
    detail TEXT NULL COMMENT '脱敏详情（JSON 文本）',
    result VARCHAR(16) NOT NULL COMMENT 'SUCCESS / FAIL',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_audit_created (created_at),
    KEY idx_audit_operator (operator),
    KEY idx_audit_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='控制台审计日志表';

-- 4b 任务人工备注表：一条 = 某任务上的一条协作备注，只追加不修改；author 为控制台用户名
CREATE TABLE IF NOT EXISTS task_note (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id BIGINT NOT NULL COMMENT '所属任务 id',
    author VARCHAR(64) NOT NULL COMMENT '备注作者（sys_user.username）',
    content VARCHAR(1000) NOT NULL COMMENT '备注正文（1..1000 字）',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_task_note_task (task_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务人工备注表';

-- 存量 WAITING_HUMAN 任务回填 waiting_since（口径：以 updated_at 作为进入等待时刻的代理）：
-- 只补 NULL 行，幂等；显式把 updated_at 赋回自身，避免 ON UPDATE 自动刷新改写历史更新时间
UPDATE investigation_task
SET waiting_since = updated_at,
    updated_at = updated_at
WHERE status = 'WAITING_HUMAN' AND waiting_since IS NULL;
