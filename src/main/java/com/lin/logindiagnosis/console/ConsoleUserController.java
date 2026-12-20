package com.lin.logindiagnosis.console;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

// 控制台用户管理接口：仅 ADMIN 可用；列表不回 password_hash，改角色/禁用/重置密码均受保护规则约束
@RestController
@RequestMapping("/api/console/users")
@RequireRole(ConsoleRole.ADMIN)
public class ConsoleUserController {

    private final ConsoleUserService consoleUserService;

    public ConsoleUserController(ConsoleUserService consoleUserService) {
        this.consoleUserService = consoleUserService;
    }

    // 用户列表（不含 password_hash）
    @GetMapping
    public List<Map<String, Object>> list() {
        return consoleUserService.listUsers();
    }

    // 新建用户：{username,password,role}
    @PostMapping
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        String username = body == null || body.get("username") == null ? null : String.valueOf(body.get("username"));
        String password = body == null || body.get("password") == null ? null : String.valueOf(body.get("password"));
        String role = body == null || body.get("role") == null ? null : String.valueOf(body.get("role"));
        return consoleUserService.createUser(username, password, role);
    }

    // 改角色：{role}
    @PutMapping("/{id}/role")
    public Map<String, Object> changeRole(@PathVariable long id,
                                          @RequestBody(required = false) Map<String, Object> body) {
        String role = body == null || body.get("role") == null ? null : String.valueOf(body.get("role"));
        return consoleUserService.changeRole(id, role);
    }

    // 禁用（同时删除该用户全部会话）
    @PostMapping("/{id}/disable")
    public Map<String, Object> disable(@PathVariable long id) {
        return consoleUserService.disableUser(id);
    }

    // 启用
    @PostMapping("/{id}/enable")
    public Map<String, Object> enable(@PathVariable long id) {
        return consoleUserService.enableUser(id);
    }

    // 重置密码：{password}，同时删除该用户全部会话
    @PostMapping("/{id}/reset-password")
    public Map<String, Object> resetPassword(@PathVariable long id,
                                             @RequestBody(required = false) Map<String, Object> body) {
        String password = body == null || body.get("password") == null ? null : String.valueOf(body.get("password"));
        return consoleUserService.resetPassword(id, password);
    }
}
