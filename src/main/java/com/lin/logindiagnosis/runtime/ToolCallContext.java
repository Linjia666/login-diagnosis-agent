package com.lin.logindiagnosis.runtime;

// 一次工具调用的上下文：执行器知道的都放这里——Handler 按需取用，Registry 靠 taskId/stepId 落审计
public record ToolCallContext(Long taskId, Long stepId, String targetUsername, String action, String digest) {

    // 不带任务信息的简易构造（兼容原有调用）
    public ToolCallContext(String targetUsername, String action, String digest) {
        this(null, null, targetUsername, action, digest);
    }

    // resume 复查用：有任务、没有步骤
    public static ToolCallContext forTask(long taskId, String targetUsername) {
        return new ToolCallContext(taskId, null, targetUsername, "", "");
    }
}