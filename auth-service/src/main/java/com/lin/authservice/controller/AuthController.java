package com.lin.authservice.controller;

import com.lin.authservice.model.LoginOutcome;
import com.lin.authservice.model.LoginRequest;
import com.lin.authservice.model.RegisterRequest;
import com.lin.authservice.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

// 登录业务接口：注册与登录。演示约定——业务成败都返回 200，用 success 字段区分，方便观察与联调
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    // 注册：用户名重复时 success=false
    @PostMapping("/register")
    public Map<String, Object> register(@RequestBody RegisterRequest request) {
        Map<String, Object> result = new HashMap<>();
        if (request.getUsername() == null || request.getUsername().isBlank()
                || request.getPassword() == null || request.getPassword().isBlank()) {
            result.put("success", false);
            result.put("message", "用户名和密码不能为空");
            return result;
        }
        boolean created = authService.register(request.getUsername(), request.getPassword());
        result.put("success", created);
        result.put("message", created ? "注册成功" : "用户名已存在");
        return result;
    }

    // 登录：把来源 IP 一并交给业务层留痕
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        LoginOutcome outcome = authService.login(
                request.getUsername(), request.getPassword(), httpRequest.getRemoteAddr());
        Map<String, Object> result = new HashMap<>();
        result.put("success", outcome.isSuccess());
        result.put("failReason", outcome.getFailReason());
        result.put("traceId", outcome.getTraceId());
        return result;
    }
}