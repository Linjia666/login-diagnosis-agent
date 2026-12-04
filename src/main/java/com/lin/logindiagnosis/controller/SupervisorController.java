package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.SupervisorAgent;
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

    @PostMapping("/api/ask")
    public String ask(@RequestBody AskRequest request) {
        // 先把身份放进请求上下文：主管在调用链深处调工具时，靠它知道这单是谁的
        // userId/sessionId 都可选，不传就走默认值，老请求行为不变
        RequestContext.set(request.getUserId(), request.getSessionId());
        try {
            return supervisorAgent.chat(request.getQuestion());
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