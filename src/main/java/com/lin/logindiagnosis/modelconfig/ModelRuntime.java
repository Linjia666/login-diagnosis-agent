package com.lin.logindiagnosis.modelconfig;

import com.lin.logindiagnosis.mapper.ModelConfigMapper;
import com.lin.logindiagnosis.observe.ModelLogListener;
import com.lin.logindiagnosis.observe.TracingChatModelListener;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 模型运行时：持有当前生效模型快照（volatile 安全发布）、按配置 id:version 缓存底层客户端
// 热切换：先构建新 Bundle → 事务提交后替换 volatile 引用；单次调用入口捕获当前引用，切换只影响下一次调用
// 任务绑定：建单时写入配置 id/version，执行/恢复时按绑定版本从缓存或库中解析，不受当前生效配置切换影响
// 安全：API Key 只在构建客户端时短暂以解密明文存在于局部变量，不落字段、不进日志、不进 toString
@Component
public class ModelRuntime {

    private static final Logger log = LoggerFactory.getLogger(ModelRuntime.class);

    // 模型配置一行（只读快照）；apiKeyCipher 仅服务端内部加解密使用
    public record ConfigRow(long id, String name, String provider, String baseUrl,
                            String modelName, String apiKeyCipher, int version,
                            boolean active, String createdBy) {

        public static ConfigRow from(Map<String, Object> row) {
            if (row == null) {
                throw new IllegalStateException("模型配置行为空");
            }
            return new ConfigRow(
                    asLong(row.get("id"), "id"),
                    asString(row.get("name"), "name"),
                    asString(row.get("provider"), "provider"),
                    asString(row.get("base_url"), "base_url"),
                    asString(row.get("model_name"), "model_name"),
                    asString(row.get("api_key_cipher"), "api_key_cipher"),
                    (int) asLong(row.get("version"), "version"),
                    asBoolean(row.get("active")),
                    row.get("created_by") == null ? "" : String.valueOf(row.get("created_by")));
        }

        private static long asLong(Object value, String field) {
            if (value instanceof Number number) {
                return number.longValue();
            }
            throw new IllegalStateException("模型配置字段 " + field + " 类型异常");
        }

        private static String asString(Object value, String field) {
            if (value == null) {
                throw new IllegalStateException("模型配置字段 " + field + " 为空");
            }
            return String.valueOf(value);
        }

        private static boolean asBoolean(Object value) {
            if (value instanceof Boolean bool) {
                return bool;
            }
            if (value instanceof Number number) {
                return number.intValue() != 0;
            }
            return value != null && Boolean.parseBoolean(String.valueOf(value));
        }
    }

    // 一套配置构建出的三个底层客户端：主对话、记忆提炼、流式
    static final class Bundle {
        private final long configId;
        private final int version;
        private final String name;
        private final String modelName;
        private final ChatModel chatModel;
        private final ChatModel extractorModel;
        private final StreamingChatModel streamingModel;

        Bundle(long configId, int version, String name, String modelName,
               ChatModel chatModel, ChatModel extractorModel, StreamingChatModel streamingModel) {
            this.configId = configId;
            this.version = version;
            this.name = name;
            this.modelName = modelName;
            this.chatModel = chatModel;
            this.extractorModel = extractorModel;
            this.streamingModel = streamingModel;
        }

        long configId() {
            return configId;
        }

        int version() {
            return version;
        }

        String name() {
            return name;
        }

        String modelName() {
            return modelName;
        }

        ChatModel chatModel() {
            return chatModel;
        }

        ChatModel extractorModel() {
            return extractorModel;
        }

        StreamingChatModel streamingModel() {
            return streamingModel;
        }
    }

    // 当前生效快照：volatile 引用一次性发布整套模型，读方总是看到完整的一套
    public record ActiveState(long configId, int version, String name, String modelName,
                              ChatModel chatModel, StreamingChatModel streamingModel, ChatModel extractorModel) {
    }

    // 测试连接结果：延迟毫秒与脱敏后的提示信息（不含 key）
    public record TestOutcome(boolean success, long latencyMs, String message) {
    }

    private final ModelConfigMapper configMapper;
    private final ApiKeyCrypto crypto;
    private final TracingChatModelListener tracingListener;
    private final ModelLogListener modelLogListener = new ModelLogListener();
    private final ConcurrentHashMap<String, Bundle> bundleCache = new ConcurrentHashMap<>();
    private volatile ActiveState active;

    public ModelRuntime(ModelConfigMapper configMapper, ApiKeyCrypto crypto,
                        TracingChatModelListener tracingListener) {
        this.configMapper = configMapper;
        this.crypto = crypto;
        this.tracingListener = tracingListener;
    }

    // 按配置行构建底层客户端：加解密只在本方法局部进行，明文不进字段与日志
    Bundle buildBundle(ConfigRow row) {
        String apiKey = crypto.decrypt(row.apiKeyCipher());
        ChatModel chatModel = OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(row.baseUrl())
                .modelName(row.modelName())
                .temperature(ModelOptions.CHAT_TEMPERATURE)
                .timeout(Duration.ofSeconds(ModelOptions.CHAT_TIMEOUT_SECONDS))
                .listeners(List.of(modelLogListener, tracingListener))
                .logRequests(false)
                .logResponses(false)
                .build();
        ChatModel extractorModel = OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(row.baseUrl())
                .modelName(row.modelName())
                .temperature(ModelOptions.EXTRACTOR_TEMPERATURE)
                .maxTokens(ModelOptions.EXTRACTOR_MAX_TOKENS)
                .timeout(Duration.ofSeconds(ModelOptions.EXTRACTOR_TIMEOUT_SECONDS))
                .responseFormat(ModelOptions.EXTRACTOR_RESPONSE_FORMAT)
                .build();
        StreamingChatModel streamingModel = OpenAiStreamingChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(row.baseUrl())
                .modelName(row.modelName())
                .temperature(ModelOptions.CHAT_TEMPERATURE)
                .timeout(Duration.ofSeconds(ModelOptions.STREAMING_TIMEOUT_SECONDS))
                .build();
        return new Bundle(row.id(), row.version(), row.name(), row.modelName(),
                chatModel, extractorModel, streamingModel);
    }

    // 激活快照：缓存 Bundle 并替换当前引用（调用方保证配置行已通过测试且数据库事务已提交）
    void activate(ConfigRow row, Bundle bundle) {
        bundleCache.put(cacheKey(row.id(), row.version()), bundle);
        this.active = new ActiveState(row.id(), row.version(), row.name(), row.modelName(),
                bundle.chatModel(), bundle.streamingModel(), bundle.extractorModel());
        log.info("模型运行时已切换到配置：configId={} version={} name={} model={}",
                row.id(), row.version(), row.name(), row.modelName());
    }

    // 当前生效快照：启动种子/加载完成后必定非空，为空属于启动顺序错误
    public ActiveState currentActive() {
        ActiveState state = active;
        if (state == null) {
            throw new IllegalStateException("模型运行时尚未初始化（缺少生效的模型配置）");
        }
        return state;
    }

    // 按任务绑定的配置 id/version 解析对话模型（执行/恢复/重规划统一入口）
    // 历史任务未记录绑定（两列为空）→ 回退当前生效配置；绑定配置被删 → 回退并打 WARN
    // 同 JVM 内配置被编辑后旧 Bundle 仍在缓存：绑定旧版本的任务继续用旧版本；进程重启后版本对不上按当前配置行执行并打 WARN
    public ChatModel chatModelForTask(Map<String, Object> task) {
        ActiveState current = this.active;
        long activeId = current == null ? -1L : current.configId();
        long taskId = task.get("id") instanceof Number number ? number.longValue() : -1L;
        Long boundId = toLong(task.get("model_config_id"));
        Integer boundVersion = toInt(task.get("model_version"));

        if (boundId == null) {
            ActiveState state = currentActive();
            log.info("任务模型绑定解析：taskId={} mode=active-fallback 原因=未记录绑定 configId={} version={} model={} 当前生效配置id={}",
                    taskId, state.configId(), state.version(), state.modelName(), activeId);
            return state.chatModel();
        }
        if (boundVersion != null) {
            Bundle cached = bundleCache.get(cacheKey(boundId, boundVersion));
            if (cached != null) {
                log.info("任务模型绑定解析：taskId={} mode=bound-cache configId={} version={} model={} 当前生效配置id={}",
                        taskId, cached.configId(), cached.version(), cached.modelName(), activeId);
                return cached.chatModel();
            }
        }
        Map<String, Object> rowMap = configMapper.selectById(boundId);
        if (rowMap == null) {
            ActiveState state = currentActive();
            log.warn("任务模型绑定解析：taskId={} 绑定的配置不存在 configId={}，回退当前生效配置 configId={} version={}",
                    taskId, boundId, state.configId(), state.version());
            return state.chatModel();
        }
        ConfigRow row = ConfigRow.from(rowMap);
        if (boundVersion != null && row.version() != boundVersion) {
            log.warn("任务模型绑定解析：taskId={} 绑定版本与配置当前版本不一致（可能进程重启后配置被编辑） configId={} boundVersion={} currentVersion={}，按当前配置行执行",
                    taskId, boundId, boundVersion, row.version());
        }
        Bundle bundle;
        try {
            bundle = bundleCache.computeIfAbsent(cacheKey(row.id(), row.version()), key -> buildBundle(row));
        } catch (RuntimeException e) {
            // 构建失败（如密文损坏）：不让任务直接炸，回退当前生效配置并留痕（不含 key）
            ActiveState state = currentActive();
            log.warn("任务模型绑定解析：taskId={} 绑定配置构建失败 configId={} version={} 原因={}，回退当前生效配置 configId={}",
                    taskId, row.id(), row.version(), e.getMessage(), state.configId());
            return state.chatModel();
        }
        log.info("任务模型绑定解析：taskId={} mode=bound-db configId={} version={} model={} 当前生效配置id={}",
                taskId, bundle.configId(), bundle.version(), bundle.modelName(), activeId);
        return bundle.chatModel();
    }

    // 测试连接：用该配置发一次最小请求（不重试、超时 20s），返回成功/失败与耗时；错误信息脱敏并截断
    TestOutcome testConnection(ConfigRow row) {
        long start = System.nanoTime();
        String apiKey;
        try {
            apiKey = crypto.decrypt(row.apiKeyCipher());
        } catch (RuntimeException e) {
            return new TestOutcome(false, elapsedMs(start), "测试失败：" + sanitize(e.getMessage(), null));
        }
        try {
            ChatModel probe = OpenAiChatModel.builder()
                    .apiKey(apiKey)
                    .baseUrl(row.baseUrl())
                    .modelName(row.modelName())
                    .temperature(0.0)
                    .maxTokens(ModelOptions.TEST_MAX_TOKENS)
                    .timeout(Duration.ofSeconds(ModelOptions.TEST_TIMEOUT_SECONDS))
                    .maxRetries(0)
                    .logRequests(false)
                    .logResponses(false)
                    .build();
            String reply = probe.chat(ModelOptions.TEST_PROMPT);
            long ms = elapsedMs(start);
            String text = reply == null ? "" : reply.trim();
            String snippet = text.length() > 60 ? text.substring(0, 60) + "…" : text;
            return new TestOutcome(true, ms,
                    "连接成功（模型返回：" + (snippet.isEmpty() ? "空响应" : snippet) + "）");
        } catch (Exception e) {
            long ms = elapsedMs(start);
            return new TestOutcome(false, ms, "连接失败：" + sanitize(describe(e), apiKey));
        }
    }

    private static String cacheKey(long configId, int version) {
        return configId + ":" + version;
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static Long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static Integer toInt(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    // 取异常链上第一条非空 message，拼成「类名: 描述」
    private static String describe(Throwable e) {
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < 10) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return current.getClass().getSimpleName() + ": " + message;
            }
            Throwable cause = current.getCause();
            current = (cause == current) ? null : cause;
        }
        return e.getClass().getSimpleName();
    }

    // 脱敏：替换明文 key、Bearer 片段，压缩空白并截断到 240 字符（先替换后截断，避免截出半截 key）
    static String sanitize(String text, String apiKey) {
        if (text == null) {
            return "";
        }
        String result = text;
        if (apiKey != null && !apiKey.isEmpty()) {
            result = result.replace(apiKey, "****");
        }
        result = result.replaceAll("(?i)Bearer\\s+\\S+", "Bearer ****");
        result = result.replaceAll("\\s+", " ").trim();
        return result.length() > 240 ? result.substring(0, 240) + "…" : result;
    }
}
