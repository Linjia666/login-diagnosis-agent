package com.lin.authservice.controller;

import com.lin.authservice.model.*;
import com.lin.authservice.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

// 登录业务接口：注册、登录与令牌校验。注册/登录的业务成败都返回 200 用 success 区分；
// /me 是令牌校验，失败属于鉴权失败，返回 401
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

    // 登录：把来源 IP 一并交给业务层留痕；成功时响应带 token
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        LoginOutcome outcome = authService.login(
                request.getUsername(), request.getPassword(), httpRequest.getRemoteAddr());
        Map<String, Object> result = new HashMap<>();
        result.put("success", outcome.isSuccess());
        result.put("failReason", outcome.getFailReason());
        result.put("traceId", outcome.getTraceId());
        result.put("token", outcome.getToken());
        return result;
    }

    // 令牌校验：请求头 Authorization: Bearer <token>；成功 200，过期/无效 401
    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest httpRequest) {
        String token = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring("Bearer ".length());
        }
        MeOutcome outcome = authService.me(token, httpRequest.getRemoteAddr());
        Map<String, Object> result = new HashMap<>();
        result.put("success", outcome.isSuccess());
        result.put("failReason", outcome.getFailReason());
        result.put("username", outcome.getUsername());
        result.put("tokenExpiresAt", outcome.getTokenExpiresAt());
        return outcome.isSuccess()
                ? ResponseEntity.ok(result)
                : ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(result);
    }
    // 改密：业务失败也返回 200 用 success 区分（与注册/登录同口径）；failReason 为空表示成功
    @PostMapping("/change-password")
    public Map<String, Object> changePassword(@RequestBody ChangePasswordRequest request) {
        Map<String, Object> result = new HashMap<>();
        if (request.getUsername() == null || request.getUsername().isBlank()
                || request.getOldPassword() == null || request.getNewPassword() == null
                || request.getNewPassword().isBlank()) {
            result.put("success", false);
            result.put("failReason", "INVALID_REQUEST");
            return result;
        }
        String failReason = authService.changePassword(
                request.getUsername(), request.getOldPassword(), request.getNewPassword());
        result.put("success", failReason == null);
        result.put("failReason", failReason);
        return result;
    }

}