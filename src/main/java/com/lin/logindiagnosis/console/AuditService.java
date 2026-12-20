package com.lin.logindiagnosis.console;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.logindiagnosis.mapper.ConsoleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

// 控制台审计服务：控制台登录/会话、越权拒绝、解锁、任务与事件操作、模型配置写操作、用户管理操作统一落 audit_log；
// 审计写入失败只打警告，不影响业务结果
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    // detail 最长字符数：超长时包裹为合法 JSON（truncated/original_length/preview），不直接硬截断破坏 JSON
    private static final int MAX_DETAIL_LENGTH = 4000;

    private final ConsoleMapper consoleMapper;
    private final ObjectMapper objectMapper;

    public AuditService(ConsoleMapper consoleMapper, ObjectMapper objectMapper) {
        this.consoleMapper = consoleMapper;
        this.objectMapper = objectMapper;
    }

    // 以当前登录用户身份记录审计（拦截器已放入 ConsoleContext）
    public void recordCurrent(String action, String targetType, String targetId, Map<String, Object> detail, boolean success) {
        ConsoleContext.Principal principal = ConsoleContext.current();
        String operator = principal == null ? "anonymous" : principal.username();
        String role = principal == null || principal.role() == null ? null : principal.role().name();
        record(operator, role, action, targetType, targetId, detail, success);
    }

    // 显式指定操作人（登录失败/匿名场景使用）；detail 由调用方保证已脱敏（无密码/token/API Key）
    public void record(String operator, String role, String action, String targetType, String targetId,
                       Map<String, Object> detail, boolean success) {
        try {
            String detailText;
            if (detail == null || detail.isEmpty()) {
                detailText = "{}";
            } else {
                detailText = limitDetailJson(objectMapper.writeValueAsString(detail));
            }
            consoleMapper.insertAudit(
                    truncate(operator == null || operator.isBlank() ? "anonymous" : operator.trim(), 64),
                    role == null ? null : truncate(role, 16),
                    truncate(action, 64),
                    targetType == null ? null : truncate(targetType, 32),
                    targetId == null ? null : truncate(targetId, 100),
                    detailText,
                    success ? "SUCCESS" : "FAIL");
        } catch (Exception e) {
            log.warn("控制台审计写入失败 action={} operator={} 异常类型={}",
                    action, operator, e.getClass().getSimpleName());
        }
    }

    // 构造有序 detail map 的小工具，避免调用方重复 new LinkedHashMap
    public static Map<String, Object> detail(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    // detail 超长时返回合法 JSON 包装：{truncated:true, original_length:N, preview:"..."}，避免半截 JSON 落库
    private String limitDetailJson(String json) throws Exception {
        if (json == null || json.length() <= MAX_DETAIL_LENGTH) {
            return json;
        }
        int originalLength = json.length();
        String preview = json;
        while (true) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("truncated", true);
            wrapper.put("original_length", originalLength);
            wrapper.put("preview", preview);
            String wrapped = objectMapper.writeValueAsString(wrapper);
            if (wrapped.length() <= MAX_DETAIL_LENGTH || preview.isEmpty()) {
                return wrapped;
            }
            preview = preview.substring(0, preview.length() / 2);
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
