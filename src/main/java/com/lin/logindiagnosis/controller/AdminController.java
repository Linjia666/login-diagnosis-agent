package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.service.AuthInternalClient;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

// 模拟的“登录系统管理后台”：注意——这不是 Agent 的接口，是另一个系统的接口
// 运维人员就是在这里动手解锁账号的；Agent 全程只读，只能事后复查到状态变化
// 现实中这两套系统分开部署，这里放在一个应用里只是为了演示闭环
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AuthInternalClient authInternalClient;
    private final AuditService auditService;

    // 管理员解锁：转发 auth-service 的 /api/admin/unlock，把 auth 的 success 映射为对外字段 unlocked
    // 对外保持 username + unlocked 字段不变；失败时附带 error 错误信息，绝不假装解锁成功
    // 权限：OPERATOR+；可选 reason 写入审计 detail（4a 选填，4b 协作强制）
    @PostMapping("/unlock")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> unlock(@RequestParam String username,
                                      @RequestParam(required = false) String reason) {
        // 与客户端边界一致：回显和转发都用 trim 后的用户名
        String name = username == null ? "" : username.trim();
        String reasonText = reason == null ? null : reason.trim();
        if (reasonText != null && reasonText.isEmpty()) {
            reasonText = null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("username", name);
        try {
            AuthInternalClient.UnlockResult unlockResult = authInternalClient.unlock(name);
            result.put("unlocked", unlockResult.success());
            if (!unlockResult.success()) {
                result.put("error", unlockResult.message());
            }
        } catch (AuthInternalClient.AuthClientException | RuntimeException e) {
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            result.put("unlocked", false);
            result.put("error", "解锁失败：" + detail);
        }
        boolean unlocked = Boolean.TRUE.equals(result.get("unlocked"));
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("username", name);
        auditDetail.put("reason", reasonText);
        auditDetail.put("unlocked", unlocked);
        if (result.get("error") != null) {
            auditDetail.put("error", result.get("error"));
        }
        auditService.recordCurrent("UNLOCK", "AUTH_ACCOUNT", name, auditDetail, unlocked);
        return result;
    }
}
