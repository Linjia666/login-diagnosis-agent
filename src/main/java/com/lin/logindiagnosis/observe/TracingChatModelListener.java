package com.lin.logindiagnosis.observe;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// 追踪监听器：和 ModelLogListener 同一挂点、两个出口——一个打控制台给人看，一个组 span 发 Langfuse
// 每次模型调用 = 一个 generation span：模型、Token、输入输出、结束原因都挂在它身上
// span 要跨 onRequest/onResponse 两个回调存活，靠回调上下文自带的 attributes 映射传递（框架给的载体，不是 ThreadLocal）
@Component
@RequiredArgsConstructor
public class TracingChatModelListener implements ChatModelListener {

    private static final String SPAN_KEY = "tracing.span";
    private static final String SCOPE_KEY = "tracing.scope";

    private final Tracer tracer;

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        try {
            String model = requestContext.chatRequest().parameters() == null
                    ? "unknown" : String.valueOf(requestContext.chatRequest().parameters().modelName());
            Span span = tracer.spanBuilder("chat " + model)
                    .setAttribute(AttributeKey.stringKey("gen_ai.operation.name"), "chat")
                    .setAttribute(AttributeKey.stringKey("gen_ai.system"), "zhipu")
                    .setAttribute(AttributeKey.stringKey("gen_ai.request.model"), model)
                    .setAttribute(AttributeKey.stringKey("langfuse.observation.type"), "generation")
                    .setAttribute(AttributeKey.stringKey("langfuse.observation.input"),
                            requestContext.chatRequest().messages().stream()
                                    .map(String::valueOf)
                                    .collect(Collectors.joining("\n")))
                    .startSpan();
            // 让它成为"当前 span"：同一上下文里随后建的 span 会自动挂成它的子节点
            Scope scope = span.makeCurrent();
            Map<Object, Object> attributes = requestContext.attributes();
            attributes.put(SPAN_KEY, span);
            attributes.put(SCOPE_KEY, scope);
        } catch (Exception e) {
            // 观测是配角：追踪自己出问题也绝不能影响模型调用本身
            System.out.println("追踪 onRequest 异常（不影响调用）：" + e.getMessage());
        }
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        Span span = (Span) responseContext.attributes().get(SPAN_KEY);
        Scope scope = (Scope) responseContext.attributes().get(SCOPE_KEY);
        if (span == null) {
            return;
        }
        try {
            ChatResponse response = responseContext.chatResponse();
            TokenUsage usage = response.metadata().tokenUsage();
            if (usage != null && usage.inputTokenCount() != null) {
                span.setAttribute(AttributeKey.longKey("gen_ai.usage.input_tokens"),
                        usage.inputTokenCount().longValue());
                span.setAttribute(AttributeKey.longKey("gen_ai.usage.output_tokens"),
                        usage.outputTokenCount().longValue());
            }
            if (response.metadata().finishReason() != null) {
                span.setAttribute(AttributeKey.stringArrayKey("gen_ai.response.finish_reasons"),
                        List.of(response.metadata().finishReason().name()));
            }
            span.setAttribute(AttributeKey.stringKey("langfuse.observation.output"),
                    describeOutput(response.aiMessage()));
        } catch (Exception e) {
            System.out.println("追踪 onResponse 异常（不影响调用）：" + e.getMessage());
        } finally {
            if (scope != null) {
                scope.close();
            }
            span.end();
        }
    }

    @Override
    public void onError(ChatModelErrorContext errorContext) {
        Span span = (Span) errorContext.attributes().get(SPAN_KEY);
        Scope scope = (Scope) errorContext.attributes().get(SCOPE_KEY);
        if (span == null) {
            return;
        }
        try {
            span.recordException(errorContext.error());
            span.setStatus(StatusCode.ERROR);
        } finally {
            if (scope != null) {
                scope.close();
            }
            span.end();
        }
    }

    // 输出内容：有正文记正文；工具调用轮次正文为空，就记调了哪些工具和参数
    private String describeOutput(AiMessage aiMessage) {
        if (aiMessage.hasToolExecutionRequests()) {
            return aiMessage.toolExecutionRequests().stream()
                    .map(request -> request.name() + "(" + request.arguments() + ")")
                    .collect(Collectors.joining(", "));
        }
        return aiMessage.text() == null ? "" : aiMessage.text();
    }
}