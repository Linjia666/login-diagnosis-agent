package com.lin.logindiagnosis.runtime;
// ToolHandler.java —— 一个工具一个实现：登记定义 + 真正干活

public interface ToolHandler {

    ToolDefinition definition();

    // 执行一次调用，返回证据文本（与原工具的返回口径一致）
    String execute(ToolCallContext ctx);
}