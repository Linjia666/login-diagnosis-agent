package com.lin.logindiagnosis.console;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

// 控制台鉴权拦截器：/api/** 白名单外一律校验 Authorization: Bearer <token>，并按 @RequireRole 做角色校验
// 401 返回 CONSOLE_UNAUTHORIZED（前端只对该码自动登出跳登录）；403 明确文案并记 ACCESS_DENIED 审计
@Component
public class ConsoleAuthInterceptor implements AsyncHandlerInterceptor {

    private final ConsoleAuthService consoleAuthService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ConsoleAuthInterceptor(ConsoleAuthService consoleAuthService,
                                  AuditService auditService,
                                  ObjectMapper objectMapper) {
        this.consoleAuthService = consoleAuthService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 预检请求直接放行（同源代理不依赖 CORS，但避免浏览器预检被 401）
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String authorization = request.getHeader("Authorization");
        String token = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring("Bearer ".length()).trim();
        }
        ConsoleContext.Principal principal = consoleAuthService.authenticateToken(token);
        if (principal == null) {
            ConsoleContext.clear();
            writeJson(response, 401, unauthorizedBody());
            return false;
        }
        ConsoleContext.set(principal);
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            // 静态资源等非控制器处理器：已认证即放行
            return true;
        }
        RequireRole requireRole = handlerMethod.getMethodAnnotation(RequireRole.class);
        if (requireRole == null) {
            requireRole = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
        }
        if (requireRole == null) {
            // 未标注权限的 /api 接口一律拒绝，避免漏标裸奔
            deny(response, request, principal, null, "接口未配置访问角色，已拒绝访问");
            return false;
        }
        ConsoleRole required = requireRole.value();
        if (!principal.role().atLeast(required)) {
            deny(response, request, principal, required,
                    "当前角色（" + principal.role().name() + "）无权执行该操作，需要 " + required.name() + " 及以上角色");
            return false;
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        ConsoleContext.clear();
    }

    // 异步请求（如 SSE 问答流）启动后容器线程提前归还：必须立即清理 ThreadLocal，避免后续请求串用身份
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        ConsoleContext.clear();
    }

    // 403：记录越权审计并按统一 JSON 文案返回，同时清理上下文
    private void deny(HttpServletResponse response, HttpServletRequest request, ConsoleContext.Principal principal,
                      ConsoleRole required, String message) throws Exception {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("method", request.getMethod());
            detail.put("path", request.getRequestURI());
            detail.put("required_role", required == null ? "UNCONFIGURED" : required.name());
            detail.put("actual_role", principal.role().name());
            auditService.record(principal.username(), principal.role().name(), "ACCESS_DENIED",
                    "API", request.getMethod() + " " + request.getRequestURI(), detail, false);
        } finally {
            ConsoleContext.clear();
        }
        writeJson(response, 403, forbiddenBody(message));
    }

    private Map<String, Object> unauthorizedBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "CONSOLE_UNAUTHORIZED");
        body.put("message", "未登录或登录已过期");
        return body;
    }

    private Map<String, Object> forbiddenBody(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "FORBIDDEN");
        body.put("message", message);
        return body;
    }

    private void writeJson(HttpServletResponse response, int status, Map<String, Object> body) throws Exception {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
