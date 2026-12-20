package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.SupervisorAgent;
import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.console.SensitiveDataSanitizer;
import com.lin.logindiagnosis.context.RequestContext;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// 主管入口：用户只对这一个接口说话，分诊、派活、汇总都在里面发生
@RestController
@RequiredArgsConstructor
public class SupervisorController {

    private final SupervisorAgent supervisorAgent;
    private final SensitiveDataSanitizer sanitizer;

    @PostMapping("/api/ask")
    @RequireRole(ConsoleRole.OBSERVER)
    public String ask(@RequestBody AskRequest request) {
        // 先把身份放进请求上下文：主管在调用链深处调工具时，靠它知道这单是谁的
        // userId/sessionId 都可选，不传就走默认值，老请求行为不变
        RequestContext.set(request.getUserId(), request.getSessionId());
        try {
            // 主管自己的记忆 id：加 sup- 前缀，和诊断会话、子会话在同一张快照表里分轨存，互不串话
            // 不传 sessionId 就用 default，和诊断那边的默认会话行为对齐
            String sessionId = request.getSessionId();
            String memoryId = "sup-" + (sessionId == null || sessionId.isBlank() ? "default" : sessionId);
            // 4b 脱敏出口：主管回复文本按当前控制台角色过滤后返回
            String reply = supervisorAgent.chat(memoryId, request.getQuestion());
            return sanitizer.sanitizeText(reply, ConsoleContext.roleOrNull());
        } finally {
            // 无论成功失败都清理：线程会被复用，不清就会把这个用户的身份串给下一个人
            RequestContext.clear();
        }
    }

    // 请求体：问题必填；用户编号和会话编号可选（不传走默认）
    @Data
    public static class AskRequest {
        private String question;
        private String userId;
        private String sessionId;
    }
}