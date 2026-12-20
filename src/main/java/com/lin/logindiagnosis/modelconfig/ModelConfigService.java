package com.lin.logindiagnosis.modelconfig;

import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.mapper.ModelConfigMapper;
import com.lin.logindiagnosis.mapper.ModelSwitchHistoryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 模型配置服务：列表/新增/编辑/删除/克隆/测试连接/设为当前/历史/回滚
// 权限口径：控制台 RBAC 在接口层校验；created_by 与切换历史 operator 记录当前登录用户名（无登录态的启动种子仍用 local-admin，历史数据保留）
// 切换口径：测试连接通过 → 构建新 Bundle → 事务内改 active 与写 history → 提交后切换运行时 volatile 引用
// 安全：接口视图只含掩码，任何响应/日志都不带密文与明文 key
@Service
public class ModelConfigService {

    private static final Logger log = LoggerFactory.getLogger(ModelConfigService.class);

    // 仅用于启动种子（无控制台登录态）；历史数据中的 local-admin 保留不改
    public static final String LEGACY_OPERATOR = "local-admin";

    // 取当前登录操作人：经控制台发起的操作必须是真实控制台用户名；启动阶段无登录态才回退 local-admin
    private String currentOperator() {
        return ConsoleContext.usernameOr(LEGACY_OPERATOR);
    }

    private static final int MAX_REASON_LENGTH = 500;

    // 业务异常：携带 HTTP 状态码，由 Controller 统一转成 {success:false,message}
    public static class ModelConfigException extends RuntimeException {
        private final int status;

        public ModelConfigException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final ModelConfigMapper configMapper;
    private final ModelSwitchHistoryMapper historyMapper;
    private final ApiKeyCrypto crypto;
    private final ModelRuntime runtime;
    private final TransactionTemplate transactionTemplate;
    // 单机锁：切换/回滚/编辑/删除串行化，保证“改 active + 写 history + 换引用”不交叉
    private final Object switchLock = new Object();

    public ModelConfigService(ModelConfigMapper configMapper,
                              ModelSwitchHistoryMapper historyMapper,
                              ApiKeyCrypto crypto,
                              ModelRuntime runtime,
                              PlatformTransactionManager transactionManager) {
        this.configMapper = configMapper;
        this.historyMapper = historyMapper;
        this.crypto = crypto;
        this.runtime = runtime;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // 列表：全部配置，key 只回掩码
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : configMapper.selectAll()) {
            result.add(view(row));
        }
        return result;
    }

    // 新增：key 必填，加密后入库；新配置默认非 active、version=1
    public Map<String, Object> create(Map<String, Object> body) {
        String name = requiredText(body, "name", "配置名称", 100);
        String provider = requiredText(body, "provider", "供应商", 30);
        String baseUrl = normalizeBaseUrl(requiredText(body, "base_url", "Base URL", 255));
        String modelName = requiredText(body, "model_name", "模型名", 100);
        String apiKey = requiredText(body, "api_key", "API Key", 4096);

        Map<String, Object> param = new HashMap<>();
        param.put("name", name);
        param.put("provider", provider);
        param.put("baseUrl", baseUrl);
        param.put("modelName", modelName);
        param.put("apiKeyCipher", crypto.encrypt(apiKey));
        param.put("createdBy", currentOperator());
        configMapper.insertConfig(param);
        long id = ((Number) param.get("id")).longValue();
        log.info("模型配置新增：id={} name={} provider={} model={} operator={}", id, name, provider, modelName, currentOperator());
        return view(requireRow(id));
    }

    // 编辑：各字段可选（未传保持原值），api_key 留空/缺省保持原 key；version 递增 1
    // 若编辑的是当前生效配置，提交后同步热加载新版本（切换历史只记“设为当前/回滚”，编辑不写 history）
    public Map<String, Object> update(long id, Map<String, Object> body) {
        synchronized (switchLock) {
            Map<String, Object> existing = requireRow(id);
            String name = updateText(body, "name", "配置名称", 100, String.valueOf(existing.get("name")));
            String provider = updateText(body, "provider", "供应商", 30, String.valueOf(existing.get("provider")));
            String baseUrl = normalizeBaseUrl(updateText(body, "base_url", "Base URL", 255,
                    String.valueOf(existing.get("base_url"))));
            String modelName = updateText(body, "model_name", "模型名", 100,
                    String.valueOf(existing.get("model_name")));

            String apiKey = body.get("api_key") == null ? null : String.valueOf(body.get("api_key")).trim();
            if (apiKey != null && apiKey.length() > 4096) {
                throw new ModelConfigException(400, "API Key 长度不能超过 4096");
            }
            String cipher = (apiKey == null || apiKey.isEmpty())
                    ? String.valueOf(existing.get("api_key_cipher"))
                    : crypto.encrypt(apiKey);

            // 编辑当前生效配置：先按新版本构建客户端（校验解密与参数），构建成功后再落库，避免库与运行时版本分裂
            boolean wasActive = asBoolean(existing.get("active"));
            ModelRuntime.ConfigRow activeRowToBuild = null;
            ModelRuntime.Bundle activeBundle = null;
            if (wasActive) {
                int existingVersion = existing.get("version") instanceof Number number ? number.intValue() : 1;
                activeRowToBuild = new ModelRuntime.ConfigRow(id, name, provider, baseUrl, modelName,
                        cipher, existingVersion + 1, true, String.valueOf(existing.get("created_by")));
                activeBundle = runtime.buildBundle(activeRowToBuild);
            }

            Map<String, Object> param = new HashMap<>();
            param.put("id", id);
            param.put("name", name);
            param.put("provider", provider);
            param.put("baseUrl", baseUrl);
            param.put("modelName", modelName);
            param.put("apiKeyCipher", cipher);
            int affected = configMapper.updateConfig(param);
            if (affected == 0) {
                throw new ModelConfigException(404, "模型配置不存在：#" + id);
            }
            Map<String, Object> updated = requireRow(id);
            log.info("模型配置编辑：id={} name={} provider={} model={} version={} keyChanged={}",
                    id, name, provider, modelName, updated.get("version"), apiKey != null && !apiKey.isEmpty());

            if (wasActive) {
                runtime.activate(activeRowToBuild, activeBundle);
                log.info("当前生效配置被编辑，已热加载新版本：configId={} version={}",
                        activeRowToBuild.id(), activeRowToBuild.version());
            }
            return view(updated);
        }
    }

    // 删除：当前生效的配置禁止删除
    public Map<String, Object> delete(long id) {
        synchronized (switchLock) {
            Map<String, Object> row = requireRow(id);
            if (asBoolean(row.get("active"))) {
                throw new ModelConfigException(409, "当前生效配置不允许删除，请先切换到其他配置");
            }
            configMapper.deleteById(id);
            log.info("模型配置删除：id={} name={}", id, row.get("name"));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("id", id);
            return result;
        }
    }

    // 克隆：后端原样复制密文与地址/模型名，前端不接触明文；新记录 version=1、active=false
    public Map<String, Object> cloneConfig(long id, Map<String, Object> body) {
        Map<String, Object> source = requireRow(id);
        String requestedName = body == null || body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
        String newName;
        if (requestedName.isEmpty()) {
            newName = String.valueOf(source.get("name")) + "-副本";
        } else {
            newName = requestedName;
        }
        if (newName.length() > 100) {
            throw new ModelConfigException(400, "配置名称长度不能超过 100");
        }
        Map<String, Object> param = new HashMap<>();
        param.put("name", newName);
        param.put("provider", source.get("provider"));
        param.put("baseUrl", source.get("base_url"));
        param.put("modelName", source.get("model_name"));
        param.put("apiKeyCipher", source.get("api_key_cipher"));
        param.put("createdBy", currentOperator());
        configMapper.insertConfig(param);
        long newId = ((Number) param.get("id")).longValue();
        log.info("模型配置克隆：sourceId={} newId={} name={} operator={}", id, newId, newName, currentOperator());
        return view(requireRow(newId));
    }

    // 测试连接：对指定配置发一次最小请求，返回成功/失败与延迟（HTTP 200，结果看 success 字段）
    public Map<String, Object> test(long id) {
        Map<String, Object> row = requireRow(id);
        ModelRuntime.ConfigRow configRow = ModelRuntime.ConfigRow.from(row);
        ModelRuntime.TestOutcome outcome = runtime.testConnection(configRow);
        log.info("模型配置测试连接：id={} success={} latencyMs={}", id, outcome.success(), outcome.latencyMs());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", outcome.success());
        result.put("latency_ms", outcome.latencyMs());
        result.put("message", outcome.message());
        return result;
    }

    // 设为当前：先测试连接，通过后事务内切 active + 写 history，提交后换运行时引用；测试不过 409 不落库
    public Map<String, Object> activate(long id, Map<String, Object> body) {
        synchronized (switchLock) {
            Map<String, Object> targetRow = requireRow(id);
            if (asBoolean(targetRow.get("active"))) {
                throw new ModelConfigException(409, "该配置已是当前生效配置");
            }
            ModelRuntime.ConfigRow target = ModelRuntime.ConfigRow.from(targetRow);
            String reason = body == null ? null : normalizeReason(body.get("reason") == null ? null : String.valueOf(body.get("reason")));
            return switchTo(target, reason, "设为当前");
        }
    }

    // 回滚：取最近一条切换历史的 from_config_id，走与切换相同的测试+切换+写历史流程
    public Map<String, Object> rollback(Map<String, Object> body) {
        synchronized (switchLock) {
            Map<String, Object> latest = historyMapper.selectLatest();
            if (latest == null) {
                throw new ModelConfigException(409, "暂无可回滚的切换历史");
            }
            Object rawFrom = latest.get("from_config_id");
            Long fromId = rawFrom instanceof Number number ? number.longValue() : null;
            if (fromId == null) {
                throw new ModelConfigException(409, "最近一次切换没有上一配置可回滚");
            }
            Map<String, Object> targetRow = configMapper.selectById(fromId);
            if (targetRow == null) {
                throw new ModelConfigException(409, "上一配置已不存在（配置#" + fromId + "），无法回滚");
            }
            Map<String, Object> activeRow = configMapper.selectActive();
            Long activeId = activeRow != null && activeRow.get("id") instanceof Number number ? number.longValue() : null;
            if (activeId != null && activeId.equals(fromId)) {
                throw new ModelConfigException(409, "上一配置已是当前生效配置，无需回滚");
            }
            ModelRuntime.ConfigRow target = ModelRuntime.ConfigRow.from(targetRow);
            String requested = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
            String reason = normalizeReason(requested);
            return switchTo(target, reason == null || reason.isBlank() ? "回滚" : reason, "回滚");
        }
    }

    // 全部切换历史（倒序，含 from/to 配置名称）
    public List<Map<String, Object>> history() {
        return historyMapper.selectHistory();
    }

    // 实际切换：测试连接 → 构建 Bundle → 事务改 active 两行 + 写 history → 提交后切换运行时
    // 调用方必须持有 switchLock
    private Map<String, Object> switchTo(ModelRuntime.ConfigRow target, String reason, String actionLabel) {
        ModelRuntime.TestOutcome test = runtime.testConnection(target);
        if (!test.success()) {
            throw new ModelConfigException(409, actionLabel + "失败：测试连接未通过（" + test.message() + "）");
        }
        ModelRuntime.Bundle bundle;
        try {
            bundle = runtime.buildBundle(target);
        } catch (RuntimeException e) {
            // 不向接口透传原始异常文案，避免密文/内部细节外泄
            log.warn("模型配置{}构建客户端失败：configId={} version={} 异常类型={}",
                    actionLabel, target.id(), target.version(), e.getClass().getSimpleName());
            throw new ModelConfigException(409, actionLabel + "失败：构建模型客户端失败（主密钥或密文异常，详见服务端日志）");
        }
        Map<String, Object> activeRow = configMapper.selectActive();
        Long fromId = activeRow != null && activeRow.get("id") instanceof Number number ? number.longValue() : null;
        if (fromId != null && fromId == target.id()) {
            throw new ModelConfigException(409, "该配置已是当前生效配置");
        }

        String actor = currentOperator();
        Map<String, Object> historyParam = new HashMap<>();
        historyParam.put("fromConfigId", fromId);
        historyParam.put("toConfigId", target.id());
        historyParam.put("operator", actor);
        historyParam.put("reason", reason);
        transactionTemplate.executeWithoutResult(status -> {
            configMapper.clearActive();
            configMapper.setActive(target.id());
            historyMapper.insertHistory(historyParam);
        });
        long historyId = ((Number) historyParam.get("id")).longValue();

        // 事务提交成功后再替换 volatile 引用：失败回滚时运行时保持旧配置
        runtime.activate(target, bundle);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("config", view(requireRow(target.id())));
        result.put("previous_config_id", fromId);
        result.put("history_id", historyId);
        result.put("latency_ms", test.latencyMs());
        log.info("模型配置{}成功：fromConfigId={} toConfigId={} historyId={} operator={} latencyMs={}",
                actionLabel, fromId, target.id(), historyId, actor, test.latencyMs());
        return result;
    }

    // 接口视图：只含掩码，绝不带 api_key_cipher / 明文
    private Map<String, Object> view(Map<String, Object> row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.get("id"));
        view.put("name", row.get("name"));
        view.put("provider", row.get("provider"));
        view.put("base_url", row.get("base_url"));
        view.put("model_name", row.get("model_name"));
        Object cipher = row.get("api_key_cipher");
        view.put("api_key_mask", cipher == null ? "****" : crypto.maskOfCipher(String.valueOf(cipher)));
        view.put("version", row.get("version"));
        view.put("active", asBoolean(row.get("active")));
        view.put("created_by", row.get("created_by"));
        view.put("created_at", row.get("created_at"));
        view.put("updated_at", row.get("updated_at"));
        return view;
    }

    private Map<String, Object> requireRow(long id) {
        Map<String, Object> row = configMapper.selectById(id);
        if (row == null) {
            throw new ModelConfigException(404, "模型配置不存在：#" + id);
        }
        return row;
    }

    // 必填文本：缺省/空白报 400，超长报 400
    private String requiredText(Map<String, Object> body, String key, String label, int maxLength) {
        Object raw = body == null ? null : body.get(key);
        String value = raw == null ? "" : String.valueOf(raw).trim();
        if (value.isEmpty()) {
            throw new ModelConfigException(400, label + "（" + key + "）不能为空");
        }
        if (value.length() > maxLength) {
            throw new ModelConfigException(400, label + "长度不能超过 " + maxLength);
        }
        return value;
    }

    // 编辑可选文本：字段缺省或为 null 保持原值；显式传空串按必填校验报错
    private String updateText(Map<String, Object> body, String key, String label, int maxLength, String existing) {
        if (body == null || !body.containsKey(key) || body.get(key) == null) {
            return existing;
        }
        return requiredText(body, key, label, maxLength);
    }

    // base_url 规范：必须 http(s) 开头，去掉末尾多余的斜杠
    private String normalizeBaseUrl(String raw) {
        String value = raw.trim();
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            throw new ModelConfigException(400, "Base URL 需以 http:// 或 https:// 开头");
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || value.length() > 255) {
            throw new ModelConfigException(400, "Base URL 长度不合法（不能超过 255）");
        }
        return value;
    }

    // 切换/回滚原因：去掉首尾空白，超长截断到列宽
    private String normalizeReason(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        return value.length() > MAX_REASON_LENGTH ? value.substring(0, MAX_REASON_LENGTH) : value;
    }

    private boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }
}
