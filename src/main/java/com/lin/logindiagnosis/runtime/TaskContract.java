package com.lin.logindiagnosis.runtime;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 任务契约：一个任务开跑前先立约——目标是谁、允许用哪些工具、预算多少、能不能用写操作工具
// 由任务 + 计划步生成，执行期只读；Policy Guard 和 ExecutionBudget 都按它办事
public record TaskContract(
        long taskId,
        String targetUsername,
        String problem,
        Set<String> allowedTools,  // 本任务允许调用的工具（= 计划里的工具步，HUMAN 不算工具）
        int maxToolCalls,          // 工具调用次数上限
        int maxModelCalls,         // 模型调用次数上限（裁判等）
        int maxDurationSeconds,    // 整个执行的最长秒数
        boolean allowWrites        // 是否允许 WRITE 级工具（诊断任务默认不允许）
) {
    // 默认预算：留足余量；验收预算耗尽时把 MAX_TOOL_CALLS 临时改成 2 即可
    public static final int DEFAULT_MAX_TOOL_CALLS = 20;
    public static final int DEFAULT_MAX_MODEL_CALLS = 40;
    public static final int DEFAULT_MAX_DURATION_SECONDS = 600;

    // 从任务行 + 计划步生成契约（execute 开头调用）
    public static TaskContract fromTask(Map<String, Object> task, List<Map<String, Object>> steps) {
        Set<String> allowed = new LinkedHashSet<>();
        for (Map<String, Object> step : steps) {
            String toolName = (String) step.get("tool_name");
            if (toolName != null && !"HUMAN".equals(toolName)) {
                allowed.add(toolName);
            }
        }
        return new TaskContract(
                ((Number) task.get("id")).longValue(),
                (String) task.get("target_username"),
                (String) task.get("problem"),
                allowed,
                DEFAULT_MAX_TOOL_CALLS, DEFAULT_MAX_MODEL_CALLS, DEFAULT_MAX_DURATION_SECONDS,
                false);
    }
}