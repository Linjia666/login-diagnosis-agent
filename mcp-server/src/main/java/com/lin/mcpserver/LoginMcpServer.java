package com.lin.mcpserver;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

// 登录系统侧的 MCP Server：把账号与登录日志数据以 MCP 协议对外提供
// 数据来源：HTTP 调 auth-service 的内部只读接口（/internal/accounts/...），不再读内嵌种子数据
// 配置走环境变量：AUTH_BASE_URL（默认 http://localhost:8082）、INTERNAL_API_KEY（默认 dev-internal-key）
// ⚠️ stdio 模式下 stdout 是协议通道，本程序绝不能往 stdout 打印任何东西（日志/异常只走 stderr）
public class LoginMcpServer {

    // 连接与单次请求超时都设 5 秒：auth 卡住时工具尽快返回错误证据，不把 Agent 拖死
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    // 登录记录内部接口不返回总数：多取一些回来本地计数；超过 100 条时总数记取回数（已知口径）
    private static final int RECORDS_FETCH_LIMIT = 100;
    // 展示仍按原格式最多列最近 10 条
    private static final int RECORDS_DISPLAY_LIMIT = 10;
    // 错误响应体摘要上限，避免把超长 body 拼进工具输出
    private static final int ERROR_BODY_MAX_LENGTH = 200;

    private static final String AUTH_BASE_URL;
    private static final String INTERNAL_API_KEY;
    private static final HttpClient HTTP;
    private static final ObjectMapper JSON = new ObjectMapper();

    static {
        AUTH_BASE_URL = stripTrailingSlash(envOrDefault("AUTH_BASE_URL", "http://localhost:8082"));
        INTERNAL_API_KEY = envOrDefault("INTERNAL_API_KEY", "dev-internal-key");
        HTTP = HttpClient.newBuilder()
                .connectTimeout(HTTP_TIMEOUT)
                .build();
    }

    public static void main(String[] args) throws Exception {
        // 工具入参契约：一个 object，含一个必填字符串 username——这是写给客户端（模型）看的
        McpSchema.JsonSchema usernameSchema = new McpSchema.JsonSchema(
                "object",
                Map.of("username", Map.of("type", "string", "description", "要查询的用户名，例如 lisi")),
                List.of("username"), false, null, null);

        // 工具一：查账号状态（描述和返回文本与原 AccountTool 对齐）
        var accountTool = new McpServerFeatures.SyncToolSpecification(
                new McpSchema.Tool("queryAccount",
                        "查询指定账号的状态信息，包括账号状态（正常/锁定/禁用）、密码是否过期、令牌是否过期。诊断某人的登录问题时必须先调用本工具核对账号状态",
                        usernameSchema),
                (exchange, params) -> new McpSchema.CallToolResult(
                        List.of(new McpSchema.TextContent(queryAccount(textParam(params)))), false));

        // 工具二：查登录日志（与原 LoginLogTool 对齐：截断最近 10 条、空结果明说）
        var logTool = new McpServerFeatures.SyncToolSpecification(
                new McpSchema.Tool("queryLoginRecords",
                        "查询指定账号的登录日志记录，包括每次登录的时间、成功或失败、失败原因码。诊断登录问题时调用本工具，与账号状态交叉验证失败原因",
                        usernameSchema),
                (exchange, params) -> new McpSchema.CallToolResult(
                        List.of(new McpSchema.TextContent(queryLoginRecords(textParam(params)))), false));

        // stdio 传输的 JSON 序列化器：SDK 固定用 UTF-8 字节写 stdout，但 Windows 上 LangChain4j 客户端
        // 用 JVM 默认字符集（GBK）读子进程输出，中文会变成乱码。开启非 ASCII 转义后，工具文本里的中文
        // 以 Unicode 转义序列（U+XXXX）形式传输（纯 ASCII），客户端按任意字符集都能还原成正确中文，协议仍是标准 JSON
        ObjectMapper mcpMapper = new ObjectMapper();
        mcpMapper.getFactory().configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, true);

        // 组装并启动 stdio Server：从标准输入读请求、往标准输出写响应
        McpServer.sync(new StdioServerTransportProvider(mcpMapper))
                .serverInfo("login-mcp-server", "1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(List.of(accountTool, logTool))
                .build();

        // 主线程挂住：Server 靠自己的 IO 线程干活，main 一退出进程就没了
        new CountDownLatch(1).await();
    }

    // 从工具入参里取 username（客户端传来的 JSON 对象到这儿是 Map）
    private static String textParam(Map<String, Object> params) {
        Object value = params == null ? null : params.get("username");
        return value == null ? null : value.toString();
    }

    // 查账号：调 auth 内部账号接口，返回文本与旧种子实现逐字一致
    // 找到：「账号 <username>，状态：<status>，密码是否过期：<boolean>，令牌是否过期：<boolean>」
    // 未找到（内部接口 404）：「未找到账号：<trim>」；失败：返回错误证据文本，不抛异常、不编造数据
    private static String queryAccount(String username) {
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        String name = username.trim();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(AUTH_BASE_URL + "/internal/accounts/" + encodePathSegment(name)))
                    .timeout(HTTP_TIMEOUT)
                    .header("X-Internal-Key", INTERNAL_API_KEY)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            // 内部接口查无此人返回 404 + {"found":false}，对应旧实现的「未找到账号」
            if (code == 404) {
                return "未找到账号：" + name;
            }
            if (code == 403) {
                return "查询账号失败：登录服务拒绝访问（HTTP 403，请检查 INTERNAL_API_KEY）";
            }
            if (code < 200 || code >= 300) {
                return "查询账号失败：登录服务返回 HTTP " + code + bodySuffix(response.body());
            }
            JsonNode node = JSON.readTree(response.body());
            if (node == null || !node.path("found").asBoolean(false)) {
                return "未找到账号：" + name;
            }
            String resolvedUsername = node.hasNonNull("username") ? node.get("username").asText() : name;
            // accountExpired 是内部接口新增字段，本片按口径不输出
            return "账号 " + resolvedUsername
                    + "，状态：" + node.path("status").asText("")
                    + "，密码是否过期：" + node.path("passwordExpired").asBoolean(false)
                    + "，令牌是否过期：" + node.path("tokenExpired").asBoolean(false);
        } catch (HttpTimeoutException e) {
            logToStderr("queryAccount 调用超时 username=" + name + " -> " + describe(e));
            return "查询账号失败：请求登录服务超时（" + describe(e) + "）";
        } catch (IOException e) {
            logToStderr("queryAccount 调用失败 username=" + name + " -> " + describe(e));
            return "查询账号失败：无法连接登录服务（" + describe(e) + "）";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logToStderr("queryAccount 调用被中断 username=" + name);
            return "查询账号失败：请求被中断";
        } catch (Exception e) {
            logToStderr("queryAccount 处理异常 username=" + name + " -> " + describe(e));
            return "查询账号失败：解析登录服务响应异常（" + describe(e) + "）";
        }
    }

    // 查登录记录：调 auth 内部登录记录接口，输出格式与旧种子实现逐字一致
    // 空：「账号 <trim> 暂无登录记录」；非空：首行「共 N 条登录记录[，仅显示最近 10 条]：」，逐行「<yyyy-MM-dd HH:mm:ss> 登录成功/登录失败，原因码：X」
    private static String queryLoginRecords(String username) {
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        String name = username.trim();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(AUTH_BASE_URL + "/internal/accounts/" + encodePathSegment(name)
                            + "/login-records?limit=" + RECORDS_FETCH_LIMIT))
                    .timeout(HTTP_TIMEOUT)
                    .header("X-Internal-Key", INTERNAL_API_KEY)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            if (code == 403) {
                return "查询登录记录失败：登录服务拒绝访问（HTTP 403，请检查 INTERNAL_API_KEY）";
            }
            if (code < 200 || code >= 300) {
                return "查询登录记录失败：登录服务返回 HTTP " + code + bodySuffix(response.body());
            }
            JsonNode array = JSON.readTree(response.body());
            if (array == null || !array.isArray()) {
                return "查询登录记录失败：登录服务响应格式异常（期望数组）";
            }
            // 内部接口不返回总数：按取回条数计数；超过 100 条时 total 就是取回数（已知口径）
            int total = array.size();
            if (total == 0) {
                return "账号 " + name + " 暂无登录记录";
            }
            // 内部接口按 id 倒序（最新在前）；旧实现按时间正序展示最近若干条，这里反转回正序保持输出一致
            int displayCount = Math.min(total, RECORDS_DISPLAY_LIMIT);
            List<JsonNode> recent = new ArrayList<>(displayCount);
            for (int i = displayCount - 1; i >= 0; i--) {
                recent.add(array.get(i));
            }
            StringBuilder sb = new StringBuilder();
            sb.append("共 ").append(total).append(" 条登录记录");
            if (total > RECORDS_DISPLAY_LIMIT) {
                sb.append("，仅显示最近 ").append(RECORDS_DISPLAY_LIMIT).append(" 条");
            }
            sb.append("：\n");
            for (JsonNode record : recent) {
                String loginTime = formatLoginTime(record.path("loginTime").asText(""));
                boolean success = record.path("success").asBoolean(false);
                String failReason = record.hasNonNull("failReason") ? record.get("failReason").asText() : "";
                sb.append(loginTime);
                sb.append(success ? " 登录成功" : " 登录失败，原因码：" + failReason);
                sb.append("\n");
            }
            return sb.toString();
        } catch (HttpTimeoutException e) {
            logToStderr("queryLoginRecords 调用超时 username=" + name + " -> " + describe(e));
            return "查询登录记录失败：请求登录服务超时（" + describe(e) + "）";
        } catch (IOException e) {
            logToStderr("queryLoginRecords 调用失败 username=" + name + " -> " + describe(e));
            return "查询登录记录失败：无法连接登录服务（" + describe(e) + "）";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logToStderr("queryLoginRecords 调用被中断 username=" + name);
            return "查询登录记录失败：请求被中断";
        } catch (Exception e) {
            logToStderr("queryLoginRecords 处理异常 username=" + name + " -> " + describe(e));
            return "查询登录记录失败：解析登录服务响应异常（" + describe(e) + "）";
        }
    }

    // 账号接口返回的 loginTime 是 LocalDateTime 的 ISO 文本（如 2026-12-10T12:16:28），
    // 旧输出是「yyyy-MM-dd HH:mm:ss」：把 T 换成空格并去掉毫秒/时区尾巴，保证文本格式逐字一致
    private static String formatLoginTime(String raw) {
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

    // 路径段编码：用 URLEncoder 后把表单风格的 + 还原成 %20
    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // 非 2xx 响应体摘要：压成单行并截断，空体不追加
    private static String bodySuffix(String body) {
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
    // （JDK HttpClient 连接失败时异常链常常没有 message，避免只记出类名毫无信息量）
    private static String describe(Throwable e) {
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

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? defaultValue : value.trim();
    }

    private static String stripTrailingSlash(String url) {
        String value = url;
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    // 只往 stderr 打日志，stdout 是 MCP 协议通道绝不碰
    private static void logToStderr(String message) {
        System.err.println("[login-mcp-server] " + message);
    }
}
