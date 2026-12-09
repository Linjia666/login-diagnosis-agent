package com.lin.authservice.model;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

// /api/auth/me 的校验结果：成功时带回用户名与令牌到期时间
@Data
@AllArgsConstructor
public class MeOutcome {
    private boolean success;
    private String failReason;
    private String username;
    private LocalDateTime tokenExpiresAt;
}