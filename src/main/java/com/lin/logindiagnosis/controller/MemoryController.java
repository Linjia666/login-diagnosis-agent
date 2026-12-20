package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.memory.Service.AgentMemoryService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

// 长期记忆的接口：写记忆、查当前值、查版本历史
@RestController
@RequestMapping("/api/memory")
@RequiredArgsConstructor
public class MemoryController {

    private final AgentMemoryService memoryService;

    // 写一条记忆（同一个 key 重复写会自动升版本，旧行变 SUPERSEDED）
    @PostMapping
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> save(@RequestBody SaveRequest request) {
        String memoryId = memoryService.save(
                request.getUserId(), request.getAgentId(), request.getType(),
                request.getKey(), request.getValue(), request.getDescription(),
                request.getSourceType());
        return Map.of("memoryId", memoryId);
    }

    // 查某个 key 当前生效的值
    @GetMapping
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> findActive(@RequestParam String userId,
                                                @RequestParam String agentId,
                                                @RequestParam String key) {
        return memoryService.findActive(userId, agentId, key);
    }

    // 查某个 key 的版本历史
    @GetMapping("/history")
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> history(@RequestParam String userId,
                                             @RequestParam String agentId,
                                             @RequestParam String key) {
        return memoryService.history(userId, agentId, key);
    }

    // 写记忆的请求体
    @Data
    public static class SaveRequest {
        private String userId;        // 记忆属于哪个用户
        private String agentId;       // 哪个 Agent 写的
        private String type;          // 类型：preference / fact / episode
        private String key;           // 键，如 default_currency
        private String value;         // 值，如 CNY
        private String description;   // 人话描述
        private String sourceType;    // 来源：user_explicit / inferred
    }
}