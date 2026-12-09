package com.lin.authservice.model;

import lombok.Data;

import java.time.LocalDateTime;

// 账号视图：登录裁决需要的字段。stillLocked / pwdExpired 由 SQL 直接算出，
// 经 resultMap 的 boolean 映射落到字段上——不再在 Java 里做 1/0 归一化
@Data
public class Account {

    private String username;

    private String passwordHash;

    private String status;

    private int failedCount;

    // (locked_until IS NOT NULL AND locked_until > NOW()) AS still_locked
    private boolean stillLocked;

    // (password_expires_at < NOW()) AS pwd_expired
    private boolean pwdExpired;

    // 账号过期时间原值：NULL 表示永不过期。对应列 account_expires_at，
    // 这里保留原始时间不做 SQL 布尔转换，过期与否统一由 isAccountExpired() 判断
    private LocalDateTime accountExpiresAt;

    // 账号是否已过期：非空且早于当前时间。
    // 这是全项目唯一的判定实现，登录裁决与内部账号视图共用，避免两处口径漂移
    public boolean isAccountExpired() {
        return accountExpiresAt != null && accountExpiresAt.isBefore(LocalDateTime.now());
    }
}
