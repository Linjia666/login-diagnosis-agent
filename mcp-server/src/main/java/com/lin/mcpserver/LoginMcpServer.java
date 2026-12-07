package com.lin.mcpserver;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

// 登录系统侧的 MCP Server：把账号与登录日志数据以 MCP 协议对外提供
// 它就是"外部登录系统"的替身——Agent 不再直连数据，而是按协议远程调工具
// ⚠️ stdio 模式下 stdout 是协议通道，本程序绝不能往 stdout 打印任何东西
public class LoginMcpServer {

    // ===== 模拟数据：与 Agent 工程里 FakeDataStore 的种子数据逐字一致（先照搬，行为不变） =====
    private record Account(String username, String status, boolean passwordExpired, boolean tokenExpired) {}
    private record LoginRecord(String loginTime, boolean success, String failReason) {}

    private static final Map<String, Account> ACCOUNTS = new HashMap<>();
    private static final Map<String, List<LoginRecord>> RECORDS = new HashMap<>();

    static {
        ACCOUNTS.put("zhangsan", new Account("zhangsan", "NORMAL", false, false));
        ACCOUNTS.put("lisi", new Account("lisi", "LOCKED", false, false));
        ACCOUNTS.put("wangwu", new Account("wangwu", "NORMAL", false, true));
        ACCOUNTS.put("zhaoliu", new Account("zhaoliu", "NORMAL", true, false));

        RECORDS.put("zhangsan", List.of(new LoginRecord("2026-12-03 20:15:00", true, null)));
        RECORDS.put("lisi", List.of(
                new LoginRecord("2026-12-03 21:02:00", false, "PASSWORD_WRONG"),
                new LoginRecord("2026-12-03 21:03:00", false, "PASSWORD_WRONG"),
                new LoginRecord("2026-12-03 21:05:00", false, "ACCOUNT_LOCKED")));
        RECORDS.put("wangwu", List.of(new LoginRecord("2026-12-03 21:10:00", false, "TOKEN_EXPIRED")));
        RECORDS.put("zhaoliu", List.of(new LoginRecord("2026-12-03 21:20:00", false, "PASSWORD_EXPIRED")));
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

        // 组装并启动 stdio Server：从标准输入读请求、往标准输出写响应
        McpServer.sync(new StdioServerTransportProvider())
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

    private static String queryAccount(String username) {
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        Account account = ACCOUNTS.get(username.trim());
        if (account == null) {
            return "未找到账号：" + username.trim();
        }
        return "账号 " + account.username()
                + "，状态：" + account.status()
                + "，密码是否过期：" + account.passwordExpired()
                + "，令牌是否过期：" + account.tokenExpired();
    }

    private static String queryLoginRecords(String username) {
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        List<LoginRecord> records = RECORDS.getOrDefault(username.trim(), new ArrayList<>());
        if (records.isEmpty()) {
            return "账号 " + username.trim() + " 暂无登录记录";
        }
        int total = records.size();
        int maxRecords = 10;
        List<LoginRecord> recent = records.subList(Math.max(0, total - maxRecords), total);
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(total).append(" 条登录记录");
        if (total > maxRecords) {
            sb.append("，仅显示最近 ").append(maxRecords).append(" 条");
        }
        sb.append("：\n");
        for (LoginRecord record : recent) {
            sb.append(record.loginTime());
            sb.append(record.success() ? " 登录成功" : " 登录失败，原因码：" + record.failReason());
            sb.append("\n");
        }
        return sb.toString();
    }
}