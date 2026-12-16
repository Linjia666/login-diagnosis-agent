package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.service.LoginEventProcessor;
import com.lin.logindiagnosis.service.LoginEventService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

// 登录失败事件的接收与查询：auth-service 的定时发送器 POST 进来，Agent 侧只落库
// 本期不建单、不调模型、不动任何任务表 —— 只把事件变成可回溯的事实
@RestController
@RequestMapping("/api/events")
public class LoginEventController {

    private final LoginEventService loginEventService;
    private final LoginEventProcessor loginEventProcessor;

    // 内部鉴权密钥：与 auth-service 的 internal.api-key 同值，默认 dev-internal-key
    @Value("${events.internal-key:dev-internal-key}")
    private String internalKey;

    public LoginEventController(LoginEventService loginEventService,
                                LoginEventProcessor loginEventProcessor) {
        this.loginEventService = loginEventService;
        this.loginEventProcessor = loginEventProcessor;
    }

    // 接收事件：403 密钥不符；400 关键字段缺失；200 新事件或重复事件；409 同 ID 不同内容
    // 返回体按约定：{"received":true,"duplicate":false} / {"received":true,"duplicate":true} / {"error":"EVENT_CONFLICT"}
    @PostMapping("/login-failed")
    public ResponseEntity<Map<String, Object>> receiveLoginFailed(
            @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestBody(required = false) LoginFailedEventRequest request) {
        if (key == null || !internalKey.equals(key)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "FORBIDDEN"));
        }
        if (request == null
                || request.getEventId() == null || request.getEventId().isBlank()
                || request.getUsername() == null || request.getUsername().isBlank()
                || request.getFailReason() == null || request.getFailReason().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }

        LoginEventService.ReceiveResult result = loginEventService.receive(
                request.getEventId(), request.getUsername(), request.getFailReason(),
                request.getTokenId(), request.getTraceId(), request.getOccurredAt());

        if (result == LoginEventService.ReceiveResult.CONFLICT) {
            // 409：同一 event_id 却带着不同内容，说明上游出了问题，这里不覆盖、只报错
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "EVENT_CONFLICT"));
        }
        boolean duplicate = result == LoginEventService.ReceiveResult.DUPLICATE;
        return ResponseEntity.ok(Map.of("received", true, "duplicate", duplicate));
    }

    // 单条事件查询（验收只读）：不存在返回 404
    @GetMapping("/{eventId}")
    public ResponseEntity<Map<String, Object>> findByEventId(@PathVariable String eventId) {
        Map<String, Object> event = loginEventService.findByEventId(eventId);
        if (event == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "EVENT_NOT_FOUND"));
        }
        return ResponseEntity.ok(event);
    }

    // 某账号最近事件列表（验收只读）：收到时间倒序，默认 10 条
    @GetMapping
    public List<Map<String, Object>> findByUsername(@RequestParam String username,
                                                    @RequestParam(defaultValue = "10") int limit) {
        return loginEventService.findRecent(username, limit);
    }

    // 重处理未处理事件：扫描 RECEIVED / CREATE_FAILED 且未挂任务的事件重新套规则；同样校验 X-Internal-Key
    // 返回 {"total":n,"task_created":a,"ignored":b,"create_failed":c}，幂等（task_id 非空一律跳过）
    @PostMapping("/reprocess")
    public ResponseEntity<Map<String, Object>> reprocess(
            @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        if (key == null || !internalKey.equals(key)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "FORBIDDEN"));
        }
        return ResponseEntity.ok(loginEventProcessor.reprocessPending());
    }

    // 事件请求体：字段名与 auth-service 发送器一致（camelCase）
    @Data
    public static class LoginFailedEventRequest {
        private String eventId;      // 事件唯一 ID（UUID），去重依据
        private String username;     // 登录尝试的账号
        private String failReason;   // 失败原因码
        private String tokenId;      // /me 路径才有值
        private String traceId;      // 链路 ID
        private String occurredAt;   // ISO-8601 字符串，落库前解析为 LocalDateTime
    }
}
