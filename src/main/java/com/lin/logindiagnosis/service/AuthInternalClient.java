package com.lin.logindiagnosis.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// auth-service 内部接口客户端：账号、登录记录、管理员解锁统一经这里访问
// 数据访问边界：主工程不直连 auth_demo 库，只调 auth-service 的 HTTP 接口
// 复用现有配置 auth.base-url 与 events.internal-key（即 X-Internal-Key 的密钥），不新增配置项
@Service
public class AuthInternalClient {

    // 连接与单次请求超时都设 5 秒：auth 卡住时尽快返回失败证据，不把调用方拖死
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    // 内部登录记录接口按 id 倒序返回，固定取最近 100 条：本地计数/截取展示或双证据判定都用这一批
    private static final int LOGIN_RECORDS_FETCH_LIMIT = 100;
    // 错误响应体摘要上限，避免把超长 body 拼进工具输出
    private static final int ERROR_BODY_MAX_LENGTH = 200;

    private final HttpClient httpClient;
    private final String baseUrl;
    private final String internalApiKey;
    private final ObjectMapper objectMapper;

    public AuthInternalClient(@Value("${auth.base-url:http://localhost:8082}") String baseUrl,
                              @Value("${events.internal-key:dev-internal-key}") String internalApiKey,
                              ObjectMapper objectMapper) {
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.internalApiKey = internalApiKey;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(HTTP_TIMEOUT)
                .build();
    }

    // 查账号：404 返回 null（查无此人）；其他非 2xx / 超时 / 连接失败 / 解析失败抛 AuthClientException
    public Account findAccount(String username) throws AuthClientException {
        String name = normalizeUsername(username);
        HttpRequest request = requestBuilder(baseUrl + "/internal/accounts/" + encodePathSegment(name))
                .GET()
                .build();
        HttpResponse<String> response = send(request);
        int code = response.statusCode();
        if (code == 404) {
            return null;
        }
        ensureSuccess(code, response.body());
        JsonNode node = parseJson(response.body());
        if (node == null || !node.path("found").asBoolean(false)) {
            return null;
        }
        String resolvedUsername = node.hasNonNull("username") ? node.get("username").asText() : name;
        // accountExpired 不在主工程当前账号视图里，按口径不映射
        return new Account(
                resolvedUsername,
                node.path("status").asText(""),
                node.path("passwordExpired").asBoolean(false),
                node.path("tokenExpired").asBoolean(false));
    }

    // 查登录记录：固定 limit=100，返回按时间正序（旧→新）的列表；空数组返回空列表
    public List<LoginRecord> findLoginRecords(String username) throws AuthClientException {
        String name = normalizeUsername(username);
        HttpRequest request = requestBuilder(baseUrl + "/internal/accounts/" + encodePathSegment(name)
                + "/login-records?limit=" + LOGIN_RECORDS_FETCH_LIMIT)
                .GET()
                .build();
        HttpResponse<String> response = send(request);
        ensureSuccess(response.statusCode(), response.body());
        JsonNode array = parseJson(response.body());
        if (array == null || !array.isArray()) {
            throw new AuthClientException("登录服务响应格式异常（期望数组）");
        }
        // 接口按 id 倒序（最新在前）；反转成时间正序，供工具截取最近 10 条与剧本双证据复用
        List<LoginRecord> records = new ArrayList<>(array.size());
        for (int i = array.size() - 1; i >= 0; i--) {
            JsonNode item = array.get(i);
            String loginTime = formatLoginTime(item.path("loginTime").asText(""));
            boolean success = item.path("success").asBoolean(false);
            String failReason = item.hasNonNull("failReason") ? item.get("failReason").asText() : "";
            records.add(new LoginRecord(name, loginTime, success, failReason));
        }
        return Collections.unmodifiableList(records);
    }

    // 解锁转发：POST auth-service /api/admin/unlock?username=...，把 auth 的 success 映射为结果
    // 网络/HTTP/解析失败统一抛 AuthClientException，由调用方转成 unlocked=false + 错误信息
    public UnlockResult unlock(String username) throws AuthClientException {
        String name = normalizeUsername(username);
        String url = baseUrl + "/api/admin/unlock?username="
                + URLEncoder.encode(name, StandardCharsets.UTF_8);
        HttpRequest request = requestBuilder(url)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = send(request);
        ensureSuccess(response.statusCode(), response.body());
        JsonNode node = parseJson(response.body());
        boolean success = node != null && node.path("success").asBoolean(false);
        String message = node != null && node.hasNonNull("message") ? node.get("message").asText() : null;
        if (!success && (message == null || message.isBlank())) {
            message = "登录服务未返回解锁成功结果";
        }
        return new UnlockResult(success, message);
    }

    // 统一构造请求：超时、内部密钥与 JSON 响应头在一处设置，避免三个接口各写一遍
    private HttpRequest.Builder requestBuilder(String url) {
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(HTTP_TIMEOUT)
                .header("X-Internal-Key", internalApiKey)
                .header("Accept", "application/json");
    }

    // 发请求并统一归类网络层异常：超时 / 连接失败 / 中断
    private HttpResponse<String> send(HttpRequest request) throws AuthClientException {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            throw new AuthClientException("请求登录服务超时（" + describeException(e) + "）");
        } catch (IOException e) {
            throw new AuthClientException("无法连接登录服务（" + describeException(e) + "）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AuthClientException("请求被中断");
        }
    }

    // 非 2xx 归类：403 明确提示检查内部密钥，其余附带响应体摘要
    private void ensureSuccess(int code, String body) throws AuthClientException {
        if (code == 403) {
            throw new AuthClientException("登录服务拒绝访问（HTTP 403，请检查 INTERNAL_API_KEY）");
        }
        if (code < 200 || code >= 300) {
            throw new AuthClientException("登录服务返回 HTTP " + code + bodySuffix(body));
        }
    }

    // 解析 JSON：异常统一转成中文失败证据
    private JsonNode parseJson(String body) throws AuthClientException {
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            throw new AuthClientException("解析登录服务响应异常（" + describeException(e) + "）");
        }
    }

    // 客户端边界统一 trim 用户名，null 归一为空串（路径编码后由服务端按未找到处理）
    private String normalizeUsername(String username) {
        return username == null ? "" : username.trim();
    }

    // 登录时间 ISO 文本（2026-12-10T12:16:28）转旧输出格式（2026-12-10 12:16:28）
    private String formatLoginTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String normalized = raw.trim().replace('T', ' ');
        int dot = normalized.indexOf('.');
        if (dot > 0) {
            normalized = normalized.substring(0, dot);
        }
        if (normalized.length() == 16) {
            normalized = normalized + ":00";
        } else if (normalized.length() > 19) {
            normalized = normalized.substring(0, 19);
        }
        return normalized;
    }

    // 路径段编码：URLEncoder 后把表单风格的 + 还原成 %20
    private String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // 非 2xx 响应体摘要：压成单行并截断，空体不追加
    private String bodySuffix(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String snippet = body.trim().replaceAll("\\s+", " ");
        if (snippet.length() > ERROR_BODY_MAX_LENGTH) {
            snippet = snippet.substring(0, ERROR_BODY_MAX_LENGTH);
        }
        return "（" + snippet + "）";
    }

    // 异常描述：沿 cause 链找第一个 message 非空的一层；整条链都没 message 时退回类名链
    private String describeException(Throwable e) {
        StringBuilder chain = new StringBuilder();
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < 10) {
            String simpleName = current.getClass().getSimpleName();
            if (chain.length() > 0) {
                chain.append(" <- ");
            }
            chain.append(simpleName);
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return simpleName + ": " + message.trim();
            }
            Throwable cause = current.getCause();
            current = (cause == current) ? null : cause;
        }
        return chain.toString();
    }

    private String stripTrailingSlash(String url) {
        String value = url == null ? "" : url.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    // 解锁结果：success 对应主工程对外字段 unlocked；message 仅在失败时透出
    public record UnlockResult(boolean success, String message) {
    }

    // 客户端异常：消息即“查询账号失败：/查询登录记录失败：/解锁失败：”之后的明细
    public static class AuthClientException extends Exception {
        public AuthClientException(String message) {
            super(message);
        }
    }
}
