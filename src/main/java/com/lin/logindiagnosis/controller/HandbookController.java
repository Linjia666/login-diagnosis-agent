package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.HandbookAgent;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// 手册问答接口：回答“规定类”问题，答案来自运维手册的检索结果
@RestController
@RequiredArgsConstructor
public class HandbookController {

    // 注入组装好的手册 Agent
    private final HandbookAgent handbookAgent;

    @GetMapping("/api/handbook/ask")
    public String ask(@RequestParam String question) {
        return handbookAgent.ask(question);
    }
}