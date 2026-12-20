package com.lin.logindiagnosis.console;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// 控制台登录/登出/当前用户接口；除 login 外均已被控制台鉴权拦截器保护
@RestController
@RequestMapping("/api/console")
public class ConsoleAuthController {

    private final ConsoleAuthService consoleAuthService;

    public ConsoleAuthController(ConsoleAuthService consoleAuthService) {
        this.consoleAuthService = consoleAuthService;
    }

    // 登录：{username,password} → {token, expires_at, user:{id,username,role}}；凭据错误统一 401 INVALID_CREDENTIALS
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody(required = false) Map<String, Object> body) {
        String username = body == null || body.get("username") == null ? null : String.valueOf(body.get("username"));
        String password = body == null || body.get("password") == null ? null : String.valueOf(body.get("password"));
        return consoleAuthService.login(username, password);
    }

    // 注销：删除当前会话，后续同一 token 请求 401
    @PostMapping("/logout")
    @RequireRole(ConsoleRole.OBSERVER)
    public Map<String, Object> logout() {
        return consoleAuthService.logout(requirePrincipal());
    }

    // 当前登录用户与角色（不含 token）
    @GetMapping("/me")
    @RequireRole(ConsoleRole.OBSERVER)
    public Map<String, Object> me() {
        return consoleAuthService.me(requirePrincipal());
    }

    private ConsoleContext.Principal requirePrincipal() {
        ConsoleContext.Principal principal = ConsoleContext.current();
        if (principal == null) {
            // 正常不会发生（拦截器已校验）；兜底按未登录处理
            throw new ConsoleBizException(401, "CONSOLE_UNAUTHORIZED", "未登录或登录已过期");
        }
        return principal;
    }
}
