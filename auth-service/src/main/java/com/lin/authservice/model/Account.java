package com.lin.authservice.model;

import lombok.Data;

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
}
