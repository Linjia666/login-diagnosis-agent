// ToolCallContext.java —— 一次调用的上下文，Handler 按需取用
package com.lin.logindiagnosis.runtime;

public record ToolCallContext(String targetUsername, String action, String digest) {

    // 只要目标账号的调用（如 resume 复查）用这个工厂
    public static ToolCallContext ofTarget(String targetUsername) {
        return new ToolCallContext(targetUsername, "", "");
    }
}