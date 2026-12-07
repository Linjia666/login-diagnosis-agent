package com.lin.logindiagnosis.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

// 策略守卫：每次工具调用前必过的一道关
// 只裁决不执行：放行还是拒绝、要不要停任务、理由是什么——拒绝必须留痕，由执行器写进步骤
@Component
@RequiredArgsConstructor
public class PolicyGuard {

    private final ToolRegistry toolRegistry;

    public GuardResult check(TaskContract contract, ExecutionBudget budget, String toolName) {
        // 1）工具没在 Registry 登记：来路不明不许调（模型臆造的工具名、被塞进计划的脏步都挡在这里）
        Optional<ToolDefinition> definition = toolRegistry.definitionOf(toolName);
        if (definition.isEmpty()) {
            return GuardResult.denyStep("工具未在 Registry 登记：" + toolName);
        }
        // 2）写操作工具：契约没授权就不许调（诊断任务默认只读）
        if (definition.get().sideEffect() == ToolDefinition.SideEffect.WRITE && !contract.allowWrites()) {
            return GuardResult.denyStep("契约未授权写操作工具：" + toolName);
        }
        // 3）预算：工具次数或时长任一耗尽，整个任务停下，不硬跑
        if (budget.toolCallsExhausted()) {
            return GuardResult.denyStopTask("工具调用预算耗尽（上限 " + contract.maxToolCalls() + " 次）");
        }
        if (budget.durationExceeded()) {
            return GuardResult.denyStopTask("执行时长预算耗尽（上限 " + contract.maxDurationSeconds() + " 秒）");
        }
        return GuardResult.allow();
    }
}