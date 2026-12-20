package com.lin.logindiagnosis.console;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.logindiagnosis.mapper.ConsoleMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 审计日志查询：ADMIN 全量/任意操作人筛选；OPERATOR 只能看自己（传他人 operator 直接 403 并记越权）；OBSERVER 无权限
@RestController
@RequestMapping("/api/console")
public class AuditController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final DateTimeFormatter SPACE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ConsoleMapper consoleMapper;
    private final AuditService auditService;
    private final SensitiveDataSanitizer sanitizer;
    private final ObjectMapper objectMapper;

    public AuditController(ConsoleMapper consoleMapper, AuditService auditService,
                           SensitiveDataSanitizer sanitizer, ObjectMapper objectMapper) {
        this.consoleMapper = consoleMapper;
        this.auditService = auditService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/audit-logs")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> list(@RequestParam(required = false) String operator,
                                    @RequestParam(required = false) String action,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        ConsoleContext.Principal principal = ConsoleContext.current();
        if (principal == null) {
            throw new ConsoleBizException(401, "CONSOLE_UNAUTHORIZED", "未登录或登录已过期");
        }
        String normalizedOperator = operator == null || operator.isBlank() ? null : operator.trim();
        if (principal.role() != ConsoleRole.ADMIN) {
            // OPERATOR：只能看自己；尝试看别人按越权拒绝并记录审计
            if (normalizedOperator != null && !normalizedOperator.equals(principal.username())) {
                auditService.recordCurrent("ACCESS_DENIED", "API", "GET /api/console/audit-logs",
                        AuditService.detail("reason", "AUDIT_OPERATOR_SCOPE_VIOLATION", "requested_operator", normalizedOperator),
                        false);
                throw new ConsoleBizException(403, "FORBIDDEN", "OPERATOR 仅可查看自己的审计日志");
            }
            normalizedOperator = principal.username();
        }
        String normalizedAction = action == null || action.isBlank() ? null : action.trim();
        LocalDateTime fromTime = parseTime(from, false);
        LocalDateTime toTime = parseTime(to, true);
        if (fromTime != null && toTime != null && fromTime.isAfter(toTime)) {
            throw new ConsoleBizException(400, "INVALID_TIME_RANGE", "时间范围不合法：开始时间不能晚于结束时间");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        // 用 long 计算偏移，避免超大 page 整数溢出为负数导致 LIMIT 语法错误
        long offset = (long) (safePage - 1) * safeSize;
        long total = consoleMapper.countAudit(normalizedOperator, normalizedAction, fromTime, toTime);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", safePage);
        result.put("size", safeSize);
        // 4b 读侧兜底脱敏：detail 先按 JSON 递归按查看者角色过滤，非 JSON 文本走文本正则
        List<Map<String, Object>> rawItems = consoleMapper.selectAudit(normalizedOperator, normalizedAction, fromTime, toTime, offset, safeSize);
        List<Map<String, Object>> items = new ArrayList<>();
        if (rawItems != null) {
            for (Map<String, Object> row : rawItems) {
                Map<String, Object> copy = new LinkedHashMap<>(row);
                Object detail = copy.get("detail");
                if (detail instanceof String text) {
                    copy.put("detail", sanitizeDetail(text));
                }
                items.add(copy);
            }
        }
        result.put("items", items);
        return result;
    }

    // 审计 detail 脱敏：优先按 JSON 对象递归脱敏（字段名通道 + 文本通道），解析失败降级为纯文本正则
    private String sanitizeDetail(String detail) {
        SensitiveDataSanitizer.Context ctx = sanitizer.newContext(ConsoleContext.roleOrNull());
        try {
            Object tree = objectMapper.readValue(detail, Object.class);
            Object clean = sanitizer.sanitizeWith(tree, ctx);
            return clean == null ? detail : objectMapper.writeValueAsString(clean);
        } catch (Exception e) {
            return sanitizer.sanitizeTextWith(detail, ctx);
        }
    }

    // 时间解析：支持 yyyy-MM-dd（from 取 00:00:00 / to 取当天 23:59:59.999，覆盖 DATETIME(3) 毫秒）、
    // yyyy-MM-dd'T'HH:mm:ss、yyyy-MM-dd HH:mm:ss
    private LocalDateTime parseTime(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            if (value.length() == 10) {
                LocalDate date = LocalDate.parse(value);
                return endOfDay ? date.plusDays(1).atStartOfDay().minus(1, ChronoUnit.MILLIS) : date.atStartOfDay();
            }
            String normalized = value.contains("T") ? value : value.replace(' ', 'T');
            if (normalized.length() == 16) {
                normalized = normalized + (endOfDay ? ":59" : ":00");
            }
            return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(value, SPACE_FORMAT);
            } catch (DateTimeParseException ignored) {
                throw new ConsoleBizException(400, "INVALID_TIME_FORMAT", "时间格式不合法，请使用 yyyy-MM-dd 或 yyyy-MM-ddTHH:mm:ss");
            }
        }
    }
}
