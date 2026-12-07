package com.lin.logindiagnosis.runtime;

// ToolDefinition.java —— 工具的登记信息，Runtime 认识工具靠它
public record ToolDefinition(
        String name,           // 工具名，与计划里的 tool_name 对应
        String description,    // 工具是干什么的
        String targetParam,    // 入参说明（当前所有工具都只吃目标账号）
        SideEffect sideEffect, // 副作用级别
        int timeoutSeconds     // 默认超时秒数（第③步超时治理启用，先登记）
) {
    // 副作用级别：只读工具随便调，会改数据的工具以后要过更严的 Guard
    public enum SideEffect { READ_ONLY, WRITE }
}