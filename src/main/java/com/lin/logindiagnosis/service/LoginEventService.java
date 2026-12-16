package com.lin.logindiagnosis.service;

import com.lin.logindiagnosis.mapper.LoginEventMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// 登录失败事件的接收与查询：落库后新事件（NEW）交给 LoginEventProcessor 异步做自动建单/忽略流转
@Service
@RequiredArgsConstructor
public class LoginEventService {

    private static final Logger log = LoggerFactory.getLogger(LoginEventService.class);

    private final LoginEventMapper loginEventMapper;
    private final LoginEventProcessor loginEventProcessor;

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

    // 按 eventId 查单条事件（不存在返回 null）
    public Map<String, Object> findByEventId(String eventId) {
        return loginEventMapper.selectByEventId(eventId);
    }

    // 某账号最近事件：收到时间倒序
    public List<Map<String, Object>> findRecent(String username, int limit) {
        return loginEventMapper.selectByUsername(username, limit);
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
