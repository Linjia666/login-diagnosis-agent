package com.lin.logindiagnosis.context;

// 请求上下文：把“当前请求是谁发的”沿调用链往下传
// 为什么需要它：主管调工具发生在模型调用链深处，没有参数通道把 userId 递进去，
// 用 ThreadLocal 存当前线程的身份，链路上任何一层都能取到
// 注意：请求处理完必须 clear()——线程是复用的，不清会把上一个用户的身份串给下一个人
public class RequestContext {

    // 没传身份时的默认用户：和改造前的写死值保持一致，老请求行为不变
    public static final String DEFAULT_USER_ID = "user_10001";

    private static final ThreadLocal<String> USER_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> SESSION_ID = new ThreadLocal<>();

    // 写入当前请求的身份（Controller 入口调用）
    public static void set(String userId, String sessionId) {
        USER_ID.set(userId);
        SESSION_ID.set(sessionId);
    }

    // 取当前用户：没设置过就回默认用户
    public static String userId() {
        String userId = USER_ID.get();
        return (userId == null || userId.isBlank()) ? DEFAULT_USER_ID : userId;
    }

    // 取当前会话：没设置过返回 null，调用方自己决定兜底
    public static String sessionId() {
        return SESSION_ID.get();
    }

    // 清理：请求结束时调用，防止线程复用导致身份串人
    public static void clear() {
        USER_ID.remove();
        SESSION_ID.remove();
    }
}