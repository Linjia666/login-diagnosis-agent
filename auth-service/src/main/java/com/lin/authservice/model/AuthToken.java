package com.lin.authservice.model;

import lombok.Data;

import java.time.LocalDateTime;

// 令牌实体：一行 auth_token。有效期 2 小时（与手册第 2 章一致），签发时由 SQL 的 DATE_ADD 算出
@Data
public class AuthToken {
    private String id;
    private String username;
    private LocalDateTime issuedAt;
    private LocalDateTime expiresAt;
    private String issuedTraceId;
}