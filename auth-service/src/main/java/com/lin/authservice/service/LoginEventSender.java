package com.lin.authservice.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.authservice.mapper.LoginEventOutboxMapper;
import com.lin.authservice.model.LoginEventOutbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 登录失败事件发送器：定时把 login_event_outbox 里的 PENDING 事件投递到 Agent 侧。
 *
 * 设计要点：
 * 1. 用 JDK 原生 java.net.http.HttpClient —— Java 17 自带，不需要额外配置 Bean，也不引新依赖；
 *    JSON 序列化用 classpath 上已有的 Jackson（spring-boot-starter-web 自带，同样不是新增依赖）。
 * 2. 发送器是独立定时线程，与登录事务完全解耦：Agent 挂了只会让事件停在 PENDING 并累加重试次数，
 *    绝不影响登录主流程。
 * 3. 重试次数与状态在 Java 里算好后整值写回（SQL 只做简单赋值）——不在 SQL 里
 *    retry_count = retry_count + 1 之后再引用它，MySQL 单表 UPDATE 从左到右求值，
 *    会把"第 9 次失败"读成"第 10 次"，导致提前 DEAD。
 */
@Component
public class LoginEventSender {

    private static final Logger log = LoggerFactory.getLogger(LoginEventSender.class);

    // 每轮最多取多少条：小批量，避免一次拉太多把 Agent 打爆
    private static final int BATCH_SIZE = 20;

    // 重试上限：达到这个次数就置 DEAD，不再无限重试
    private static final int MAX_RETRY = 10;

    // last_error 列宽 500，写入前截断，避免 MySQL 严格模式下报错
    private static final int ERROR_MAX_LENGTH = 500;

    // 非 2xx 时响应体只留前 200 字符：足够看出 Agent 给的错误原因，又不会把整段 HTML 塞进列里
    private static final int BODY_SNIPPET_MAX_LENGTH = 200;

    // 沿 cause 链最多找多少层：防止异常链成环或过深时原地打转
    private static final int CAUSE_CHAIN_DEPTH = 10;

    // Agent 侧事件接收地址：可用 agent.event-url 覆盖，默认本地 8081
    @Value("${agent.event-url:http://localhost:8081/api/events/login-failed}")
    private String eventUrl;

    // 内部鉴权密钥：与 Agent 侧 events.internal-key 同值，默认 dev-internal-key
    @Value("${internal.api-key:dev-internal-key}")
    private String internalKey;

    private final LoginEventOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    // 发送器自用的 HttpClient：连接超时 3 秒，请求超时 5 秒，避免一个坏请求拖住整轮
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public LoginEventSender(LoginEventOutboxMapper outboxMapper) {
        this.outboxMapper = outboxMapper;
    }

    /**
     * 每 5 秒跑一轮：取 PENDING 事件 → 逐条投递 → 按结果回写状态。
     * 整个方法体包在 try/catch 里：任何一轮异常都不许把定时任务本身搞死。
     */
    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void deliverPending() {
        try {
            List<LoginEventOutbox> pending = outboxMapper.selectPending(BATCH_SIZE);
            if (pending.isEmpty()) {
                return;
            }
            log.info("登录失败事件待投递 {} 条", pending.size());
            for (LoginEventOutbox event : pending) {
                deliverOne(event);
            }
        } catch (Exception e) {
            // 扫描/回写数据库本身失败（如数据库瞬断）：本轮放弃，下一轮再试
            log.warn("事件投递轮次异常：{}", describeException(e));
        }
    }

    // 投递单条事件：2xx 视为成功（含 Agent 回的 duplicate:true），其余一律按失败累加重试
    private void deliverOne(LoginEventOutbox event) {
        String body;
        try {
            body = toJson(event);
        } catch (Exception e) {
            // 序列化失败属于本地问题，也按失败计一次，避免死循环卡在这一条上
            markFailure(event, targetPrefix() + "序列化失败: " + describeException(e));
            return;
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(eventUrl))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Internal-Key", internalKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            if (code >= 200 && code < 300) {
                // 成功：2xx 都算投递完成（Agent 回 duplicate:true 说明它早就收过，同样不需要再发）
                outboxMapper.markDelivered(event.getId());
                log.info("事件投递成功 eventId={} status={}", event.getEventId(), code);
            } else {
                // Agent 真的回了错误码（不是网络层异常）：记状态码 + 响应体前 200 字符，
                // 例如 HTTP 403: {"error":"FORBIDDEN"}
                markFailure(event, targetPrefix() + "HTTP " + code + ": " + bodySnippet(response.body()));
            }
        } catch (Exception e) {
            // 对端没起、连接超时、DNS 失败等：只记下来，登录侧早已提交，不受影响。
            // 必须带目标地址与有内容的异常描述：ConnectException 的 message 常为 null，
            // 只写 "ConnectException: null" 事后无法判断是连不上、超时还是别的问题。
            markFailure(event, targetPrefix() + describeException(e));
        }
    }

    // last_error 的统一前缀：说明请求打到了哪个地址，换环境（8081/容器地址）时一眼能对上
    private String targetPrefix() {
        return "POST " + eventUrl + " -> ";
    }

    /**
     * 从异常链里挑出最有诊断价值的一条描述。
     *
     * 规则：沿 cause 链往下找第一个 message 非空的异常，用「类名: message」；
     * 整条链都没有 message 时退化成类名链（见 joinClassChain）。
     *
     * 为什么要退化而不是只写最底层类名：JDK 17 的 HttpClient 在目标端口没监听时抛的是
     * ConnectException(message=null) -> ConnectException(message=null) -> ClosedChannelException(message=null)，
     * 整条链一个 message 都没有。只写最底层类名会得到 "ClosedChannelException"——看不出是连接层面的问题；
     * 写成 "ConnectException <- ClosedChannelException" 才能一眼认出是"连不上对端"。
     */
    private String describeException(Throwable e) {
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < CAUSE_CHAIN_DEPTH) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return current.getClass().getSimpleName() + ": " + message.trim();
            }
            Throwable cause = current.getCause();
            // cause 指向自己时手动断开，避免 while 里原地死循环
            current = (cause == current) ? null : cause;
        }
        return joinClassChain(e);
    }

    // 整条链都没有 message 时的兜底：按外层到内层拼类名链，相邻重复的类名只留一个
    private String joinClassChain(Throwable e) {
        StringBuilder chain = new StringBuilder();
        String previous = null;
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < CAUSE_CHAIN_DEPTH) {
            String name = current.getClass().getSimpleName();
            if (!name.equals(previous)) {
                if (chain.length() > 0) {
                    chain.append(" <- ");
                }
                chain.append(name);
                previous = name;
            }
            Throwable cause = current.getCause();
            current = (cause == current) ? null : cause;
        }
        return chain.toString();
    }

    // 响应体只留前 200 字符；空 body 时给个显式标记，避免出现 "HTTP 500: " 后面什么都没有
    private String bodySnippet(String body) {
        if (body == null || body.isBlank()) {
            return "(空响应体)";
        }
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() > BODY_SNIPPET_MAX_LENGTH
                ? oneLine.substring(0, BODY_SNIPPET_MAX_LENGTH) + "..."
                : oneLine;
    }

    // 失败回写：重试次数 +1；达到上限直接置 DEAD，否则保持 PENDING 等下一轮
    private void markFailure(LoginEventOutbox event, String error) {
        int newRetryCount = event.getRetryCount() + 1;
        String newStatus = newRetryCount >= MAX_RETRY ? "DEAD" : "PENDING";
        String truncated = truncate(error);
        try {
            outboxMapper.markFailed(event.getId(), newRetryCount, newStatus, truncated);
            if ("DEAD".equals(newStatus)) {
                log.warn("事件投递失败达上限，置 DEAD eventId={} retry={} error={}",
                        event.getEventId(), newRetryCount, truncated);
            } else {
                log.info("事件投递失败，稍后重试 eventId={} retry={} error={}",
                        event.getEventId(), newRetryCount, truncated);
            }
        } catch (Exception e) {
            // 回写失败只能下一轮再看到（row 仍是 PENDING，会被重新扫到）
            log.warn("事件失败状态回写异常 eventId={}：{}", event.getEventId(), e.getMessage());
        }
    }

    // 事件 JSON：字段名按约定用 camelCase，occurredAt 用 ISO-8601 字符串
    private String toJson(LoginEventOutbox event) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", event.getEventId());
        payload.put("username", event.getUsername());
        payload.put("failReason", event.getFailReason());
        payload.put("tokenId", event.getTokenId());
        payload.put("traceId", event.getTraceId());
        payload.put("occurredAt", event.getOccurredAt() == null
                ? null
                : event.getOccurredAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        return objectMapper.writeValueAsString(payload);
    }

    // 截断到列宽，null 原样返回
    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() > ERROR_MAX_LENGTH ? text.substring(0, ERROR_MAX_LENGTH) : text;
    }
}
