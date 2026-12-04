package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.SupervisorAgent;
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
        return supervisorAgent.chat(request.getQuestion());
    }

    // 请求体：只需要一个问题字段，分诊不需要用户操心该找哪个专家
    @Data
    public static class AskRequest {
        private String question;
    }
}