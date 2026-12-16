-- 账号表：登录服务的核心数据，只有 auth 服务自己能写
CREATE TABLE IF NOT EXISTS auth_account (
                                            username VARCHAR(64) PRIMARY KEY COMMENT '用户名',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希，不存明文',
    status VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT '账号状态：NORMAL / LOCKED / DISABLED（禁用由管理员置位，登录直接拒绝）',
    locked_until DATETIME NULL COMMENT '锁定到期时间（30 分钟自动解锁）',
    failed_count INT NOT NULL DEFAULT 0 COMMENT '连续密码错误次数',
    password_changed_at DATETIME NOT NULL COMMENT '最近改密时间',
    password_expires_at DATETIME NOT NULL COMMENT '密码过期时间（改密 +90 天）',
    account_expires_at DATETIME NULL COMMENT '账号过期时间（NULL 表示永不过期；非空且早于 NOW() 即禁止登录）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间'
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账号表';

-- 已有库升级语句（CREATE TABLE IF NOT EXISTS 不会给旧表补列，老库需手工执行一次）：
-- ALTER TABLE auth_account ADD COLUMN account_expires_at DATETIME NULL
--   COMMENT '账号过期时间（NULL 表示永不过期）' AFTER password_expires_at;

-- 登录记录表：每一次登录尝试一行，成败都记——这是 Agent 排查时查的"痕迹"
CREATE TABLE IF NOT EXISTS auth_login_record (
                                                 id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                                 username VARCHAR(64) NOT NULL COMMENT '尝试登录的用户名（不存在的用户也记）',
    login_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '尝试时间',
    success TINYINT(1) NOT NULL COMMENT '是否成功：1 成功 0 失败',
    fail_reason VARCHAR(32) NULL COMMENT '失败原因码：PASSWORD_WRONG / ACCOUNT_LOCKED / PASSWORD_EXPIRED / USER_NOT_FOUND / TOKEN_EXPIRED / TOKEN_INVALID / ACCOUNT_DISABLED / ACCOUNT_EXPIRED',
    ip VARCHAR(45) NULL COMMENT '来源 IP',
    trace_id VARCHAR(36) NOT NULL COMMENT '本次尝试的链路 ID（UUID）',
    token_id VARCHAR(36) NULL COMMENT '关联令牌 ID（/me 校验失败时记录被校验的令牌）',
    INDEX idx_record_user_time (username, login_time)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='登录记录表';

-- 令牌表：登录成功签发，2 小时有效；/me 校验、内部视图推导 tokenExpired 都查这张表
CREATE TABLE IF NOT EXISTS auth_token (
id VARCHAR(36) PRIMARY KEY COMMENT '令牌 ID（UUID）',
username VARCHAR(64) NOT NULL COMMENT '所属账号',
issued_at DATETIME NOT NULL COMMENT '签发时间',
expires_at DATETIME NOT NULL COMMENT '过期时间（签发 +2 小时）',
issued_trace_id VARCHAR(36) NULL COMMENT '签发那次登录的 trace_id'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='令牌表';

-- 登录失败事件发件箱：与 auth_login_record 在同一事务内写入，由定时发送器异步投递到 Agent。
-- 事务发件箱模式的意义：登录主流程只依赖本地事务，网络故障/对端宕机不影响登录，失败靠重试兜底
CREATE TABLE IF NOT EXISTS login_event_outbox (
                                                   id BIGINT PRIMARY KEY AUTO_INCREMENT,
                                                   event_id VARCHAR(36) NOT NULL COMMENT '事件唯一 ID（UUID），消费端据此去重',
    event_type VARCHAR(32) NOT NULL DEFAULT 'LOGIN_FAILED' COMMENT '事件类型，本期只有 LOGIN_FAILED',
    username VARCHAR(64) NOT NULL COMMENT '登录尝试的账号',
    fail_reason VARCHAR(32) NOT NULL COMMENT '失败原因码',
    token_id VARCHAR(36) NULL COMMENT '/me 路径携带的被校验令牌 ID',
    trace_id VARCHAR(36) NOT NULL COMMENT '链路 ID，与 auth_login_record 对应',
    occurred_at DATETIME NOT NULL COMMENT '事件发生时间（与该条登录记录同一时刻）',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待投递 / DELIVERED 已投递 / DEAD 超过重试上限',
    retry_count INT NOT NULL DEFAULT 0 COMMENT '已失败重试次数',
    last_error VARCHAR(500) NULL COMMENT '最近一次失败原因（截断 500）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at DATETIME NULL COMMENT '投递成功时间',
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_status_id (status, id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='登录失败事件发件箱（事务内写入，异步投递）';