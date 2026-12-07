package com.lin.logindiagnosis.runtime;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

// 工具注册表：Harness Runtime 的总入口
// Spring 把所有 ToolHandler 实现收集进来按名登记；执行器只认这里，不再直调任何工具
// 每次调用都在工作线程上跑，并按工具定义里的超时秒数等待——超时/异常不抛给调用方，变成证据文本留痕
@Component
public class ToolRegistry {

    private final Map<String, ToolHandler> handlers = new HashMap<>();

    // 工具执行专用线程池：守护线程，某个工具卡死也不会拖住应用退出
    private final ExecutorService toolExecutor = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger();

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "tool-exec-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    public ToolRegistry(List<ToolHandler> handlerList) {
        for (ToolHandler handler : handlerList) {
            String name = handler.definition().name();
            if (handlers.putIfAbsent(name, handler) != null) {
                throw new IllegalStateException("工具名重复登记：" + name);
            }
        }
    }

    // 执行一次工具调用（带超时治理）；工具不存在时返回与原来一致的提示，不抛异常
    public String execute(String toolName, ToolCallContext ctx) {
        ToolHandler handler = handlers.get(toolName);
        if (handler == null) {
            return "未知工具：" + toolName + "（本步无证据）";
        }
        int timeoutSeconds = handler.definition().timeoutSeconds();
        Future<String> future = toolExecutor.submit(() -> handler.execute(ctx));
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // 超时：取消并留痕，调查继续——一个工具卡死不许拖垮整个任务
            future.cancel(true);
            return "工具执行超时：" + toolName + "（超过 " + timeoutSeconds + " 秒，本步无证据）";
        } catch (ExecutionException e) {
            // 工具内部抛错：同样变成证据留痕，而不是让整个 execute 崩掉（顺带把这条老毛病也治了）
            Throwable cause = e.getCause();
            return "工具执行异常：" + toolName + "（" + (cause == null ? "未知原因" : cause.getMessage()) + "，本步无证据）";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "工具执行被中断：" + toolName + "（本步无证据）";
        }
    }

    // 查登记信息（Policy Guard 和审计要用）
    public Optional<ToolDefinition> definitionOf(String toolName) {
        ToolHandler handler = handlers.get(toolName);
        return handler == null ? Optional.empty() : Optional.of(handler.definition());
    }
}