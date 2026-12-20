package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.modelconfig.ModelConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

// 模型配置接口：列表/新增/编辑/删除/克隆/测试连接/设为当前/切换历史/回滚
// 权限：读（列表/历史）OBSERVER+；写操作与测试连接仅 ADMIN；操作人取当前控制台登录用户名并落审计
// 响应一律不回 api_key_cipher 或明文 key；失败统一 {success:false,message}，状态码按业务语义（400/404/409/503）
@RestController
@RequestMapping("/api/model-configs")
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigService modelConfigService;
    private final AuditService auditService;

    // 配置列表：key 只回掩码；当前生效带 active=true；只读允许 OBSERVER+
    @GetMapping
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> list() {
        return modelConfigService.list();
    }

    // 新增配置：key 必填，加密入库；新配置默认非 active；仅 ADMIN
    @PostMapping
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> detail = safeConfigDetail(body);
        return audited("MODEL_CONFIG_CREATE", null, detail,
                () -> modelConfigService.create(body),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("config_id", result.get("id"));
                    extra.put("version", result.get("version"));
                    extra.put("created_by", result.get("created_by"));
                    return extra;
                }, null);
    }

    // 编辑配置：字段可选，api_key 留空保持原 key，version 递增；仅 ADMIN
    @PutMapping("/{id}")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> detail = safeConfigDetail(body);
        return audited("MODEL_CONFIG_UPDATE", String.valueOf(id), detail,
                () -> modelConfigService.update(id, body),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("version", result.get("version"));
                    return extra;
                }, null);
    }

    // 删除配置：当前生效的配置返回 409；仅 ADMIN
    @DeleteMapping("/{id}")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> delete(@PathVariable long id) {
        return audited("MODEL_CONFIG_DELETE", String.valueOf(id), new LinkedHashMap<>(),
                () -> modelConfigService.delete(id), null, null);
    }

    // 克隆配置：后端原样复制密文，前端不接触明文；新配置 created_by 为当前登录用户；仅 ADMIN
    @PostMapping("/{id}/clone")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> cloneConfig(@PathVariable long id,
                                           @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("source_id", id);
        if (body != null && body.get("name") != null) {
            detail.put("requested_name", String.valueOf(body.get("name")).trim());
        }
        return audited("MODEL_CONFIG_CLONE", String.valueOf(id), detail,
                () -> modelConfigService.cloneConfig(id, body),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("new_config_id", result.get("id"));
                    extra.put("name", result.get("name"));
                    extra.put("created_by", result.get("created_by"));
                    return extra;
                }, null);
    }

    // 测试连接：发一次最小请求，返回 {success, latency_ms, message}；仅 ADMIN
    @PostMapping("/{id}/test")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> test(@PathVariable long id) {
        return audited("MODEL_CONFIG_TEST", String.valueOf(id), new LinkedHashMap<>(),
                () -> modelConfigService.test(id),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("success", result.get("success"));
                    extra.put("latency_ms", result.get("latency_ms"));
                    return extra;
                },
                result -> Boolean.TRUE.equals(result.get("success")));
    }

    // 设为当前：先测试连接，失败 409 不切换、不写历史；body.reason 选填写入切换历史与审计 detail；仅 ADMIN
    @PostMapping("/{id}/activate")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> activate(@PathVariable long id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reason", reasonOf(body));
        return audited("MODEL_CONFIG_ACTIVATE", String.valueOf(id), detail,
                () -> modelConfigService.activate(id, body),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("history_id", result.get("history_id"));
                    extra.put("previous_config_id", result.get("previous_config_id"));
                    extra.put("latency_ms", result.get("latency_ms"));
                    Object config = result.get("config");
                    if (config instanceof Map<?, ?> configMap) {
                        extra.put("to_config_id", configMap.get("id"));
                        extra.put("to_config_name", configMap.get("name"));
                        extra.put("version", configMap.get("version"));
                    }
                    return extra;
                }, null);
    }

    // 切换历史：倒序，含 from/to 配置名称与操作人/原因/时间；只读 OBSERVER+
    @GetMapping("/switch-history")
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> history() {
        return modelConfigService.history();
    }

    // 回滚到最近一次切换的上一配置（本质是再切换一次，同样写历史）；body.reason 选填写入历史与审计；仅 ADMIN
    @PostMapping("/rollback")
    @RequireRole(ConsoleRole.ADMIN)
    public Map<String, Object> rollback(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reason", reasonOf(body));
        return audited("MODEL_CONFIG_ROLLBACK", null, detail,
                () -> modelConfigService.rollback(body),
                result -> {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("history_id", result.get("history_id"));
                    extra.put("previous_config_id", result.get("previous_config_id"));
                    Object config = result.get("config");
                    if (config instanceof Map<?, ?> configMap) {
                        extra.put("to_config_id", configMap.get("id"));
                        extra.put("to_config_name", configMap.get("name"));
                    }
                    return extra;
                }, null);
    }

    // 统一审计包装：成功/失败都落审计；detail 由调用方保证不含 API Key/密文，这里只补充结果与异常类型
    private Map<String, Object> audited(String action, String targetId, Map<String, Object> baseDetail,
                                        Supplier<Map<String, Object>> operation,
                                        Function<Map<String, Object>, Map<String, Object>> extraOnSuccess,
                                        Predicate<Map<String, Object>> successPredicate) {
        try {
            Map<String, Object> result = operation.get();
            Map<String, Object> detail = new LinkedHashMap<>(baseDetail == null ? Map.of() : baseDetail);
            if (extraOnSuccess != null && result != null) {
                Map<String, Object> extra = extraOnSuccess.apply(result);
                if (extra != null) {
                    detail.putAll(extra);
                }
            }
            boolean ok = successPredicate == null || successPredicate.test(result);
            String finalTargetId = targetId;
            if (finalTargetId == null && result != null && result.get("id") != null) {
                finalTargetId = String.valueOf(result.get("id"));
            }
            auditService.recordCurrent(action, "MODEL_CONFIG", finalTargetId, detail, ok);
            return result;
        } catch (RuntimeException e) {
            Map<String, Object> detail = new LinkedHashMap<>(baseDetail == null ? Map.of() : baseDetail);
            detail.put("error", e.getClass().getSimpleName());
            if (e instanceof ModelConfigService.ModelConfigException mce) {
                detail.put("status", mce.status());
            }
            auditService.recordCurrent(action, "MODEL_CONFIG", targetId, detail, false);
            throw e;
        }
    }

    // 仅提取配置元信息里的安全字段，绝不把 api_key 放进审计
    private Map<String, Object> safeConfigDetail(Map<String, Object> body) {
        Map<String, Object> detail = new LinkedHashMap<>();
        if (body == null) {
            return detail;
        }
        for (String key : List.of("name", "provider", "model_name")) {
            if (body.get(key) != null) {
                detail.put(key, String.valueOf(body.get(key)).trim());
            }
        }
        return detail;
    }

    private String reasonOf(Map<String, Object> body) {
        if (body == null || body.get("reason") == null) {
            return null;
        }
        String value = String.valueOf(body.get("reason")).trim();
        return value.isEmpty() ? null : value;
    }

    // 业务异常转 JSON：{success:false,message} + 对应状态码
    @ExceptionHandler(ModelConfigService.ModelConfigException.class)
    public ResponseEntity<Map<String, Object>> handleBusiness(ModelConfigService.ModelConfigException e) {
        return error(e.status(), e.getMessage());
    }

    // 主密钥缺失/非法等运行环境问题：503 + 固定文案，不透传原始异常细节
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleState(IllegalStateException e) {
        return error(503, "模型配置服务暂不可用（请检查 MODEL_CONFIG_MASTER_KEY 主密钥配置或服务端日志）");
    }

    private ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message);
        return ResponseEntity.status(status).body(body);
    }
}
