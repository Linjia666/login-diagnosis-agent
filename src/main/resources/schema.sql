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