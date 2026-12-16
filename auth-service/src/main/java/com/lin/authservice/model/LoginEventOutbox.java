package com.lin.authservice.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 登录失败事件发件箱的一行。
 *
 * 用途：登录失败时与 auth_login_record 在同一事务内落一条 PENDING 记录，
 * 由 LoginEventSender 定时扫描并投递到 Agent 侧；投递失败只增加 retry_count，
 * 不影响登录主流程。
 */
@Data
public class LoginEventOutbox {

    // 自增主键：发送器按 id 升序取待投递记录，保证先发生先投递
    private Long id;

    // 事件唯一 ID（UUID）：Agent 侧据此去重，重复投递不会产生第二条事件
    private String eventId;

    // 事件类型：本期只有 LOGIN_FAILED（保留字段以便后续扩事件类型）
    private String eventType;

    // 触发事件的账号
    private String username;

    // 失败原因码：PASSWORD_WRONG / ACCOUNT_LOCKED / PASSWORD_EXPIRED / USER_NOT_FOUND /
    // ACCOUNT_DISABLED / ACCOUNT_EXPIRED / TOKEN_EXPIRED（TOKEN_INVALID 不发事件）
    private String failReason;

    // /me 路径才有值：被校验的那个令牌 ID
    private String tokenId;

    // 链路 ID：与 auth_login_record.trace_id 一致，用于把事件和登录记录对起来
    private String traceId;

    // 事件发生时间：与对应登录记录的 login_time 同一事务内由 NOW() 生成（可能差 ≤1 秒）
    private LocalDateTime occurredAt;

    // PENDING 待投递 / DELIVERED 已投递 / DEAD 超过重试上限不再投递
    private String status;

    // 已失败次数：由发送器在 Java 里算好后整值写回，达到上限置 DEAD
    private int retryCount;

    // 最近一次失败原因（截断到 500 字符）
    private String lastError;

    private LocalDateTime createdAt;

    // 投递成功时间
    private LocalDateTime deliveredAt;
}
