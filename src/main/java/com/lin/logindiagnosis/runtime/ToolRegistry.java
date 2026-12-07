package com.lin.logindiagnosis.runtime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;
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
// 同时每次调用落一行 tool_audit 审计（工具、耗时、结局、出参大小），审计失败绝不影响调用本身
@Component
public class ToolRegistry {

    private final Map<String, ToolHandler> handlers = new HashMap<>();
    private final JdbcTemplate jdbcTemplate;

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

    public ToolRegistry(List<ToolHandler> handlerList, JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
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
            audit(ctx, toolName, "UNKNOWN", 0, null, null);
            return "未知工具：" + toolName + "（本步无证据）";
        }
        int timeoutSeconds = handler.definition().timeoutSeconds();
        long start = System.currentTimeMillis();
        Future<String> future = toolExecutor.submit(() -> handler.execute(ctx));
        try {
            String result = future.get(timeoutSeconds, TimeUnit.SECONDS);
            audit(ctx, toolName, "OK", System.currentTimeMillis() - start, result == null ? 0 : result.length(), null);
            return result;
        } catch (TimeoutException e) {
            // 超时：取消并留痕，调查继续——一个工具卡死不许拖垮整个任务
            future.cancel(true);
            audit(ctx, toolName, "TIMEOUT", System.currentTimeMillis() - start, null, "超过 " + timeoutSeconds + " 秒");
            return "工具执行超时：" + toolName + "（超过 " + timeoutSeconds + " 秒，本步无证据）";
        } catch (ExecutionException e) {
            // 工具内部抛错：同样变成证据留痕，而不是让整个 execute 崩掉
            Throwable cause = e.getCause();
            String msg = cause == null ? "未知原因" : cause.getMessage();
            audit(ctx, toolName, "ERROR", System.currentTimeMillis() - start, null, msg);
            return "工具执行异常：" + toolName + "（" + msg + "，本步无证据）";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            audit(ctx, toolName, "ERROR", System.currentTimeMillis() - start, null, "调用被中断");
            return "工具执行被中断：" + toolName + "（本步无证据）";
        }
    }

    // 查登记信息（Policy Guard 和审计要用）
    public Optional<ToolDefinition> definitionOf(String toolName) {
        ToolHandler handler = handlers.get(toolName);
        return handler == null ? Optional.empty() : Optional.of(handler.definition());
    }

    // 落一行审计：审计是旁路记录，写失败就吞掉，绝不反过来把诊断搞崩
    private void audit(ToolCallContext ctx, String toolName, String status, long durationMs, Integer outputSize, String error) {
        try {
            jdbcTemplate.update(
                    "INSERT INTO tool_audit (task_id, step_id, tool_name, target, status, duration_ms, output_size, error) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    ctx.taskId(), ctx.stepId(), toolName, ctx.targetUsername(), status, durationMs, outputSize,
                    error == null ? null : (error.length() > 255 ? error.substring(0, 255) : error));
        } catch (Exception ignored) {
            // 审计表缺失/写失败时静默
        }
    }
    // 全部已登记工具的定义（给裁判看工具清单用）
    public List<ToolDefinition> definitions() {
        List<ToolDefinition> all = new ArrayList<>();
        for (ToolHandler handler : handlers.values()) {
            all.add(handler.definition());
        }
        return all;
    }
}