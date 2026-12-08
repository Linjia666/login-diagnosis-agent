package com.lin.authservice.model;

import lombok.AllArgsConstructor;
import lombok.Data;

// 登录结果：成功与否、失败原因码（成功时为 null）、本次尝试的链路 ID
@Data
@AllArgsConstructor
public class LoginOutcome {
    private boolean success;
    private String failReason;
    private String traceId;
}