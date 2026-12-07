package com.lin.logindiagnosis.runtime;

// 执行预算计数器：一次 execute() 一个实例，跑完即弃，只增不减
public class ExecutionBudget {

    private final TaskContract contract;
    private final long startedAtMillis = System.currentTimeMillis();
    private int toolCallsUsed;
    private int modelCallsUsed;

    public ExecutionBudget(TaskContract contract) {
        this.contract = contract;
    }

    // 记一次工具调用
    public void consumeToolCall() { toolCallsUsed++; }

    // 记一次模型调用（裁判）
    public void consumeModelCall() { modelCallsUsed++; }

    public boolean toolCallsExhausted() { return toolCallsUsed >= contract.maxToolCalls(); }

    public boolean modelCallsExhausted() { return modelCallsUsed >= contract.maxModelCalls(); }

    public boolean durationExceeded() {
        return System.currentTimeMillis() - startedAtMillis > contract.maxDurationSeconds() * 1000L;
    }
}