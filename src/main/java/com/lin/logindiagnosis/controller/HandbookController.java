package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.console.SensitiveDataSanitizer;
import com.lin.logindiagnosis.service.HandbookQaService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// 手册问答接口：回答“规定类”问题，答案来自运维手册的检索结果
// 4b：纯文本与引用片段统一按当前角色脱敏后返回
@RestController
@RequiredArgsConstructor
public class HandbookController {

    // 注入组装好的手册 Agent
    private final HandbookAgent handbookAgent;
    private final HandbookQaService handbookQaService;
    private final SensitiveDataSanitizer sanitizer;

    // 原问答接口保持纯文本返回不变（4b 起经过角色脱敏器）
    @GetMapping("/api/handbook/ask")
    @RequireRole(ConsoleRole.OBSERVER)
    public String ask(@RequestParam String question) {
        return sanitizer.sanitizeText(handbookAgent.ask(question), ConsoleContext.roleOrNull());
    }

    // 带引用片段的问答：{question, answer, citations:[{chapter, snippet}]}；问题为空（含缺参）返回 400
    @GetMapping("/api/handbook/qa")
    @RequireRole(ConsoleRole.OBSERVER)
    public ResponseEntity<Object> qa(@RequestParam(required = false, defaultValue = "") String question) {
        if (question.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_QUESTION"));
        }
        // 4b 脱敏出口：answer 与 citations[].snippet 递归按角色过滤
        SensitiveDataSanitizer.Context ctx = sanitizer.newContext(ConsoleContext.roleOrNull());
        Object clean = sanitizer.sanitizeWith(handbookQaService.ask(question.trim()), ctx);
        return ResponseEntity.ok(clean);
    }
}
