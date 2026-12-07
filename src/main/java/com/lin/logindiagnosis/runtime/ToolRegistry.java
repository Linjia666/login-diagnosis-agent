package com.lin.logindiagnosis.runtime;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// 工具注册表：Harness Runtime 的总入口
// Spring 把所有 ToolHandler 实现收集进来按名登记；执行器只认这里，不再直调任何工具
@Component
public class ToolRegistry {

    private final Map<String, ToolHandler> handlers = new HashMap<>();

    public ToolRegistry(List<ToolHandler> handlerList) {
        for (ToolHandler handler : handlerList) {
            String name = handler.definition().name();
            if (handlers.putIfAbsent(name, handler) != null) {
                throw new IllegalStateException("工具名重复登记：" + name);
            }
        }
    }

    // 执行一次工具调用；工具不存在时返回与原 switch 默认分支逐字一致的提示，不抛异常
    public String execute(String toolName, ToolCallContext ctx) {
        ToolHandler handler = handlers.get(toolName);
        if (handler == null) {
            return "未知工具：" + toolName + "（本步无证据）";
        }
        return handler.execute(ctx);
    }

    // 查登记信息（后面的 Policy Guard 和审计要用）
    public Optional<ToolDefinition> definitionOf(String toolName) {
        ToolHandler handler = handlers.get(toolName);
        return handler == null ? Optional.empty() : Optional.of(handler.definition());
    }
}