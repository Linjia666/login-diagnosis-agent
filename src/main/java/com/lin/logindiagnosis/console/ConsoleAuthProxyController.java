package com.lin.logindiagnosis.console;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

// 登录测试台代理：控制台前端不再直连 auth-service，而是带控制台 Bearer token 走这里；
// 业务账号的 /me 令牌通过自定义头 X-LoginLab-Token 传递（避免与控制台 Authorization 冲突）；
// 业务登录/注册/改密/expire-token 属写操作，需 OPERATOR+；/me 只读需任意登录；/probe 仅只读探活（白名单）
@RestController
@RequestMapping("/api/console/auth")
public class ConsoleAuthProxyController {

    private static final Logger log = LoggerFactory.getLogger(ConsoleAuthProxyController.class);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final HttpClient httpClient;

    public ConsoleAuthProxyController(@Value("${auth.base-url:http://localhost:8082}") String baseUrl) {
        String value = baseUrl == null ? "" : baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        this.baseUrl = value;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    // 业务账号注册（写，OPERATOR+）
    @PostMapping("/register")
    @RequireRole(ConsoleRole.OPERATOR)
    public ResponseEntity<String> register(@RequestBody(required = false) String body) {
        return forwardPostJson("/api/auth/register", body);
    }

    // 登录测试台业务账号登录（写，OPERATOR+；与业务接口返回结构保持一致）
    @PostMapping("/login")
    @RequireRole(ConsoleRole.OPERATOR)
    public ResponseEntity<String> login(@RequestBody(required = false) String body) {
        return forwardPostJson("/api/auth/login", body);
    }

    // 业务账号改密（写，OPERATOR+）
    @PostMapping("/change-password")
    @RequireRole(ConsoleRole.OPERATOR)
    public ResponseEntity<String> changePassword(@RequestBody(required = false) String body) {
        return forwardPostJson("/api/auth/change-password", body);
    }

    // 令业务账号最新令牌过期（写，OPERATOR+）
    @PostMapping("/expire-token")
    @RequireRole(ConsoleRole.OPERATOR)
    public ResponseEntity<String> expireToken(@RequestParam(required = false) String username) {
        String encoded = URLEncoder.encode(username == null ? "" : username, StandardCharsets.UTF_8);
        return forwardPostEmpty("/api/admin/expire-token?username=" + encoded);
    }

    // 业务账号 /me 校验（读，任意已登录控制台用户）：业务 token 在 X-LoginLab-Token 头里，转发为 Authorization
    @GetMapping("/me")
    @RequireRole(ConsoleRole.OBSERVER)
    public ResponseEntity<String> me(@RequestHeader(value = "X-LoginLab-Token", required = false) String businessToken) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/auth/me"))
                    .timeout(HTTP_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
            if (businessToken != null && !businessToken.isBlank()) {
                builder.header("Authorization", "Bearer " + businessToken.trim());
            }
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return jsonResponse(response.statusCode(), response.body());
        } catch (Exception e) {
            return authUnavailable(e);
        }
    }

    // auth 只读探活（白名单，无控制台 token 也可访问；返回存活状态 JSON，不返回 401 以免被前端当作登录失效）
    @GetMapping("/probe")
    public ResponseEntity<Map<String, Object>> probe() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/auth/me"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            result.put("alive", status < 500);
            result.put("detail", status < 500
                    ? "HTTP " + status + "（无 token 探活预期）"
                    : "HTTP " + status + "（服务不可用）");
        } catch (Exception e) {
            result.put("alive", false);
            result.put("detail", "无法连接登录服务（auth-service 可能未启动）");
        }
        return ResponseEntity.ok(result);
    }

    private ResponseEntity<String> forwardPostJson(String path, String body) {
        try {
            String payload = body == null || body.isBlank() ? "{}" : body;
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(HTTP_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return jsonResponse(response.statusCode(), response.body());
        } catch (Exception e) {
            return authUnavailable(e);
        }
    }

    private ResponseEntity<String> forwardPostEmpty(String pathWithQuery) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + pathWithQuery))
                    .timeout(HTTP_TIMEOUT)
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return jsonResponse(response.statusCode(), response.body());
        } catch (Exception e) {
            return authUnavailable(e);
        }
    }

    private ResponseEntity<String> jsonResponse(int status, String body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body == null ? "{}" : body);
    }

    // auth 不可达：固定文案 502，不向调用方透传内部异常细节（日志只记异常类型，不打印异常消息避免带出敏感参数）
    private ResponseEntity<String> authUnavailable(Exception e) {
        log.warn("登录测试台代理访问 auth-service 失败：异常类型={}", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"AUTH_UNAVAILABLE\",\"message\":\"无法连接登录服务（请确认 auth-service 8082 已启动）\"}");
    }
}
