package com.lin.logindiagnosis.service;

import com.lin.logindiagnosis.mapper.LoginEventMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

// 登录失败事件的接收与查询：落库后新事件（NEW）交给 LoginEventProcessor 异步做自动建单/忽略流转
@Service
@RequiredArgsConstructor
public class LoginEventService {

    private static final Logger log = LoggerFactory.getLogger(LoginEventService.class);

    private final LoginEventMapper loginEventMapper;
    private final LoginEventProcessor loginEventProcessor;

    // 事件状态合法值（页面筛选校验用、概览初始化顺序用）：与 LoginEventProcessor 落库的四种状态一致
    private static final List<String> STATUS_ORDER =
            List.of("RECEIVED", "TASK_CREATED", "IGNORED", "CREATE_FAILED");
    public static final Set<String> VALID_STATUSES = Set.copyOf(STATUS_ORDER);

    // 列表 limit 上限：避免一次拉全表，前端传超范围时夹紧到 1..200
    private static final int MAX_LIST_LIMIT = 200;

    // 接收结果：新事件 / 重复事件 / 冲突事件（同一 event_id 但内容不一致）
    public enum ReceiveResult {
        NEW, DUPLICATE, CONFLICT
    }

    /**
     * 接收一条登录失败事件。
     *
     * 去重口径：event_id 已存在时比较 username / failReason / traceId——
     *   三者全同 → DUPLICATE（幂等，不重复插入，返回 200）
     *   任一不同 → CONFLICT（不覆盖已有行，打警告，返回 409）
     *
     * 并发兜底：两个相同事件几乎同时到达时，唯一键会让后插入的一方抛 DuplicateKeyException，
     * 这里捕获后重新查一次，按重复事件处理（否则会 500）。
     */
    public ReceiveResult receive(String eventId, String username, String failReason,
                                String tokenId, String traceId, String occurredAt) {
        Map<String, Object> existing = loginEventMapper.selectByEventId(eventId);
        if (existing != null) {
            return judgeExisting(existing, username, failReason, traceId);
        }
        try {
            loginEventMapper.insertEvent(eventId, username, failReason, tokenId, traceId,
                    parseOccurredAt(occurredAt));
        } catch (DuplicateKeyException e) {
            // 插入瞬间被另一个请求抢先：重新查出来按已有事件判定
            Map<String, Object> raced = loginEventMapper.selectByEventId(eventId);
            if (raced != null) {
                return judgeExisting(raced, username, failReason, traceId);
            }
            throw e;
        }
        // 新事件落库成功后才触发自动处理（duplicate / conflict 不触发）；
        // 异步提交到线程池，接收接口立即返回 200——建单可能调 LLM，不能堵住等 2xx 的发送器。
        // 提交失败（如队列满）不影响接收结果，事件留在 RECEIVED 等 reprocess/启动扫描补处理
        try {
            loginEventProcessor.submitProcess(eventId);
        } catch (Exception e) {
            log.warn("事件异步处理提交失败 eventId={}：{}", eventId, e.getMessage());
        }
        return ReceiveResult.NEW;
    }

    // 按 eventId 查单条事件详情（含 is_merged / reprocess_allowed / 关联任务状态与结论；不存在返回 null）
    public Map<String, Object> findDetail(String eventId) {
        return loginEventMapper.selectEventDetail(eventId);
    }

    // 事件列表（页面用）：username/status 可空；limit 夹紧到 1..200；排序由 SQL 固定
    public List<Map<String, Object>> findEvents(String username, String status, int limit) {
        String normalizedUsername = (username == null || username.isBlank()) ? null : username.trim();
        String normalizedStatus = (status == null || status.isBlank()) ? null : status.trim();
        int safeLimit = Math.max(1, Math.min(limit, MAX_LIST_LIMIT));
        return loginEventMapper.selectEvents(normalizedUsername, normalizedStatus, safeLimit);
    }

    // 可靠性概览：各状态计数、最近一小时事件数、CREATE_FAILED 数；全部来自数据库 SQL 聚合，前端不估算
    public Map<String, Object> stats() {
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (String status : STATUS_ORDER) {
            byStatus.put(status, 0);
        }
        int total = 0;
        List<Map<String, Object>> rows = loginEventMapper.countByStatus();
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                Object statusObj = row.get("status");
                Object cntObj = row.get("cnt");
                if (statusObj == null || !(cntObj instanceof Number)) {
                    continue;
                }
                int cnt = ((Number) cntObj).intValue();
                byStatus.put(statusObj.toString(), cnt);
                total += cnt;
            }
        }
        Long lastHour = loginEventMapper.countLastHour();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("by_status", byStatus);
        result.put("last_hour", lastHour == null ? 0L : lastHour);
        result.put("create_failed", byStatus.getOrDefault("CREATE_FAILED", 0));
        return result;
    }

    // 人工重处理前置判定（与 reprocess_allowed 计算列同口径）：RECEIVED 未满 5 分钟且未挂任务时拒绝提前触发，
    // 避免绕过阈值建单；已挂任务 / IGNORED 等其余状态仍交给 processOne 幂等跳过（outcome=SKIPPED）
    public boolean isReprocessTooEarly(Map<String, Object> event) {
        if (event == null) {
            return false;
        }
        Object status = event.get("process_status");
        Object taskId = event.get("task_id");
        Object allowed = event.get("reprocess_allowed");
        return "RECEIVED".equals(status)
                && taskId == null
                && !Boolean.TRUE.equals(allowed);
    }

    // 已有事件与本次载荷比对：三者全同才算重复，否则算冲突
    private ReceiveResult judgeExisting(Map<String, Object> existing,
                                        String username, String failReason, String traceId) {
        boolean sameUsername = Objects.equals(asString(existing.get("username")), username);
        boolean sameFailReason = Objects.equals(asString(existing.get("fail_reason")), failReason);
        boolean sameTraceId = Objects.equals(asString(existing.get("trace_id")), traceId);
        if (sameUsername && sameFailReason && sameTraceId) {
            return ReceiveResult.DUPLICATE;
        }
        // 冲突不覆盖已有行：事件是事实，后到的不同载荷不应改写先到的事实
        log.warn("登录事件冲突 eventId={} 已有(username={}, failReason={}, traceId={}) 收到(username={}, failReason={}, traceId={})",
                existing.get("event_id"), existing.get("username"), existing.get("fail_reason"),
                existing.get("trace_id"), username, failReason, traceId);
        return ReceiveResult.CONFLICT;
    }

    // 数据库里取出的列值统一转字符串比较（NULL 与空串都按 null 处理）
    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    // occurredAt 用 ISO-8601 字符串传输；解析失败或无值时存 NULL，不让一条格式问题的事件被拒收
    private LocalDateTime parseOccurredAt(String occurredAt) {
        if (occurredAt == null || occurredAt.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(occurredAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception e) {
            log.warn("事件 occurredAt 无法解析，按 NULL 落库：{}", occurredAt);
            return null;
        }
    }
}
