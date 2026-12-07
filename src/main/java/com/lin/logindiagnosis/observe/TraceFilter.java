package com.lin.logindiagnosis.observe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;

// 请求级追踪过滤器：每个 HTTP 请求开一个 root span，请求期间产生的所有模型 span 自动挂在它下面
// 效果：在 Langfuse 里从"一次调用一条 trace"变成"一次请求一棵树"
// 顺带把请求体里的 userId/sessionId 挖出来打成标签，之后能按用户/会话筛 trace
@Component
@RequiredArgsConstructor
public class TraceFilter extends OncePerRequestFilter {

    private final Tracer tracer;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Span rootSpan = tracer.spanBuilder(request.getMethod() + " " + request.getRequestURI())
                .setAttribute(AttributeKey.stringKey("http.request.method"), request.getMethod())
                .setAttribute(AttributeKey.stringKey("url.path"), request.getRequestURI())
                .startSpan();
        // 缓存包装器：原始请求流只能读一次，包一层后控制器照常读、过滤器最后还能再读一遍
        ContentCachingRequestWrapper wrapped = new ContentCachingRequestWrapper(request);
        try (Scope scope = rootSpan.makeCurrent()) {
            filterChain.doFilter(wrapped, response);
        } finally {
            tagFromBody(rootSpan, wrapped);
            rootSpan.end();
        }
    }

    // 从 JSON 请求体里挖身份字段打标签；没有或解析失败都静默跳过——标签是锦上添花，不能拖垮主流程
    private void tagFromBody(Span span, ContentCachingRequestWrapper request) {
        try {
            byte[] body = request.getContentAsByteArray();
            if (body.length == 0) {
                return;
            }
            JsonNode json = objectMapper.readTree(body);
            if (json.hasNonNull("userId")) {
                span.setAttribute(AttributeKey.stringKey("langfuse.user.id"), json.get("userId").asText());

            }
            if (json.hasNonNull("sessionId")) {
                span.setAttribute(AttributeKey.stringKey("langfuse.session.id"), json.get("sessionId").asText());
            }
            if (json.hasNonNull("question")) {
                span.setAttribute(AttributeKey.stringKey("langfuse.observation.input"), json.get("question").asText());            }
        } catch (Exception ignored) {
            // 挖不到就算了
        }
    }
}