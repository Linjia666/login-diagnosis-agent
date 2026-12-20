package com.lin.logindiagnosis.console;

import java.time.LocalDateTime;

// 控制台登录态上下文：拦截器认证通过后放入 ThreadLocal，请求结束必须 clear，避免线程复用串人
public final class ConsoleContext {

    // 当前登录用户快照
    public record Principal(long id, String username, ConsoleRole role, String tokenHash, LocalDateTime expiresAt) {
    }

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private ConsoleContext() {
    }

    public static void set(Principal principal) {
        CURRENT.set(principal);
    }

    public static Principal current() {
        return CURRENT.get();
    }

    // 取当前操作人用户名；无登录态（如启动种子）用兜底值
    public static String usernameOr(String fallback) {
        Principal principal = CURRENT.get();
        return principal == null ? fallback : principal.username();
    }

    public static ConsoleRole roleOrNull() {
        Principal principal = CURRENT.get();
        return principal == null ? null : principal.role();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
