package com.lin.logindiagnosis.console;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// 注册控制台鉴权拦截器：只拦截 /api/**，白名单仅放行登录、健康检查、事件投递/批量重处理（X-Internal-Key）与 auth 只读探活
@Configuration
public class ConsoleWebConfig implements WebMvcConfigurer {

    private final ConsoleAuthInterceptor consoleAuthInterceptor;

    public ConsoleWebConfig(ConsoleAuthInterceptor consoleAuthInterceptor) {
        this.consoleAuthInterceptor = consoleAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(consoleAuthInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/health",
                        "/api/console/login",
                        "/api/console/auth/probe",
                        "/api/events/login-failed",
                        "/api/events/reprocess"
                );
    }
}
