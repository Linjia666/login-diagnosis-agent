package com.lin.authservice.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 登录裁决结果：控制器据此组装响应。token 仅登录成功时非空
@Data
@AllArgsConstructor
@NoArgsConstructor
public class LoginOutcome {
    private boolean success;
    private String failReason;
    private String traceId;
    private String token;
}