package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.console.SensitiveDataSanitizer;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 登录失败事件的接收与查询：auth-service 的定时发送器 POST 进来落库，落库后由 LoginEventProcessor 异步自动处理；
// 本控制器只做接收/查询/人工重处理入口，不改事件处理规则、去重与防风暴逻辑（均在 LoginEventProcessor / Mapper SQL）
@RestController
@RequestMapping("/api/events")
public class LoginEventController {

    private final LoginEventService loginEventService;
    private final LoginEventProcessor loginEventProcessor;
    private final AuditService auditService;
    private final SensitiveDataSanitizer sanitizer;

    // 内部鉴权密钥：与 auth-service 的 internal.api-key 同值，默认 dev-internal-key
    @Value("${events.internal-key:dev-internal-key}")
    private String internalKey;

    public LoginEventController(LoginEventService loginEventService,
                                LoginEventProcessor loginEventProcessor,
                                AuditService auditService,
                                SensitiveDataSanitizer sanitizer) {
        this.loginEventService = loginEventService;
        this.loginEventProcessor = loginEventProcessor;
        this.auditService = auditService;
        this.sanitizer = sanitizer;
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

    // 单条事件详情（页面用）：基础字段 + is_merged / reprocess_allowed + 关联任务状态/结论；不存在返回 404；OBSERVER+
    @GetMapping("/{eventId}")
    @RequireRole(ConsoleRole.OBSERVER)
    public ResponseEntity<Map<String, Object>> findByEventId(@PathVariable String eventId) {
        Map<String, Object> event = loginEventService.findDetail(eventId);
        if (event == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "EVENT_NOT_FOUND"));
        }
        // 4b 脱敏出口：事件详情整对象按当前角色过滤（token_id 等 token 类字段任何角色回 [已脱敏]）
        @SuppressWarnings("unchecked")
        Map<String, Object> clean = (Map<String, Object>) sanitize(event);
        return ResponseEntity.ok(clean);
    }

    // 事件列表（页面用）：username/status 可选，limit 默认 10、服务端夹紧 1..200；
    // status 传四状态之外的值返回 400 {"error":"INVALID_STATUS"}；排序为 received_at DESC, id DESC；OBSERVER+
    @GetMapping
    @RequireRole(ConsoleRole.OBSERVER)
    public ResponseEntity<Object> list(@RequestParam(required = false) String username,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "10") int limit) {
        if (status != null && !status.isBlank()
                && !LoginEventService.VALID_STATUSES.contains(status.trim())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_STATUS"));
        }
        return ResponseEntity.ok(sanitize(loginEventService.findEvents(username, status, limit)));
    }

    // 可靠性概览（页面用）：各状态计数、最近一小时事件数、CREATE_FAILED 数，全部由数据库 SQL 聚合；OBSERVER+
    @GetMapping("/stats")
    @RequireRole(ConsoleRole.OBSERVER)
    public Map<String, Object> stats() {
        return loginEventService.stats();
    }

    // 单条事件人工重处理（页面用）：不改规则，直接复用 LoginEventProcessor.processOne；
    // 已挂任务/非待处理状态返回 outcome=SKIPPED（幂等无副作用）；事件不存在返回 404；
    // RECEIVED 未满 5 分钟（与 reprocess_allowed 计算列同口径）提前拒绝 409 {"error":"REPROCESS_TOO_EARLY"}，避免绕过阈值提前建单；OPERATOR+
    @PostMapping("/{eventId}/reprocess")
    @RequireRole(ConsoleRole.OPERATOR)
    public ResponseEntity<Map<String, Object>> reprocessOne(@PathVariable String eventId) {
        Map<String, Object> before = loginEventService.findDetail(eventId);
        if (before == null) {
            auditService.recordCurrent("EVENT_REPROCESS", "EVENT", eventId,
                    AuditService.detail("reason", "EVENT_NOT_FOUND"), false);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "EVENT_NOT_FOUND"));
        }
        if (loginEventService.isReprocessTooEarly(before)) {
            auditService.recordCurrent("EVENT_REPROCESS", "EVENT", eventId,
                    AuditService.detail("reason", "REPROCESS_TOO_EARLY", "username", before.get("username"),
                            "process_status", before.get("process_status")), false);
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "REPROCESS_TOO_EARLY"));
        }
        try {
            LoginEventProcessor.ProcessOutcome outcome = loginEventProcessor.processOne(eventId);
            Map<String, Object> after = loginEventService.findDetail(eventId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("event_id", eventId);
            body.put("outcome", outcome.name());
            body.put("event", after != null ? after : before);
            Map<String, Object> target = after != null ? after : before;
            auditService.recordCurrent("EVENT_REPROCESS", "EVENT", eventId,
                    AuditService.detail("username", target.get("username"), "fail_reason", target.get("fail_reason"),
                            "outcome", outcome.name(), "process_status", target.get("process_status"),
                            "task_id", target.get("task_id")), true);
            // 4b 脱敏出口：重处理响应内的 event 同样按当前角色过滤
            @SuppressWarnings("unchecked")
            Map<String, Object> cleanBody = (Map<String, Object>) sanitize(body);
            return ResponseEntity.ok(cleanBody);
        } catch (RuntimeException e) {
            auditService.recordCurrent("EVENT_REPROCESS", "EVENT", eventId,
                    AuditService.detail("username", before.get("username"), "error", e.getClass().getSimpleName()), false);
            throw e;
        }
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

    // 4b 统一脱敏出口：按当前控制台角色过滤（事件详情/列表/重处理响应共用）
    private Object sanitize(Object value) {
        SensitiveDataSanitizer.Context ctx = sanitizer.newContext(ConsoleContext.roleOrNull());
        return sanitizer.sanitizeWith(value, ctx);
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
