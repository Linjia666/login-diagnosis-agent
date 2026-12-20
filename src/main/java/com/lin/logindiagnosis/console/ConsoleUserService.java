package com.lin.logindiagnosis.console;

import com.lin.logindiagnosis.mapper.ConsoleMapper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

// 控制台用户管理服务（仅 ADMIN 可调用）：列表/新建/改角色/禁用/启用/重置密码
// 保护规则：不能禁用自己、不能降级自己、不能禁用或降级最后一个启用中的 ADMIN
@Service
public class ConsoleUserService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]{3,32}$");
    private static final int PASSWORD_MIN_BYTES = 8;
    private static final int PASSWORD_MAX_BYTES = 72;

    private final ConsoleMapper consoleMapper;
    private final ConsoleAuthService consoleAuthService;
    private final AuditService auditService;

    public ConsoleUserService(ConsoleMapper consoleMapper,
                              ConsoleAuthService consoleAuthService,
                              AuditService auditService) {
        this.consoleMapper = consoleMapper;
        this.consoleAuthService = consoleAuthService;
        this.auditService = auditService;
    }

    // 列表：只返回公开字段（不含 password_hash）
    public List<Map<String, Object>> listUsers() {
        return consoleMapper.selectUsers();
    }

    // 新建用户：校验用户名/密码/角色，重复用户名 409
    public Map<String, Object> createUser(String rawUsername, String rawPassword, String rawRole) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        String target = username.isEmpty() ? "__blank__" : username;
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw fail("USER_CREATE", target, AuditService.detail("reason", "INVALID_USERNAME"),
                    400, "INVALID_USERNAME", "用户名需为 3-32 位字母、数字、下划线、点或横线");
        }
        ConsoleRole role = ConsoleRole.parse(rawRole);
        if (role == null) {
            throw fail("USER_CREATE", target, AuditService.detail("reason", "INVALID_ROLE"),
                    400, "INVALID_ROLE", "角色必须为 OBSERVER / OPERATOR / ADMIN");
        }
        validatePassword(rawPassword, "USER_CREATE", target);
        if (consoleMapper.selectUserByUsername(username) != null) {
            throw fail("USER_CREATE", target, AuditService.detail("reason", "USERNAME_TAKEN"),
                    409, "USERNAME_TAKEN", "用户名已存在");
        }
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("username", username);
        param.put("passwordHash", consoleAuthService.encodePassword(rawPassword));
        param.put("role", role.name());
        consoleMapper.insertUser(param);
        long id = ((Number) param.get("id")).longValue();
        auditService.recordCurrent("USER_CREATE", "CONSOLE_USER", String.valueOf(id),
                AuditService.detail("username", username, "role", role.name(), "enabled", true), true);
        return consoleMapper.selectUserViewById(id);
    }

    // 改角色：不能降级自己；不能把最后一个启用中的 ADMIN 降级
    public Map<String, Object> changeRole(long targetId, String rawRole) {
        Map<String, Object> target = consoleMapper.selectUserViewById(targetId);
        if (target == null) {
            throw fail("USER_ROLE_CHANGE", String.valueOf(targetId), AuditService.detail("reason", "USER_NOT_FOUND"),
                    404, "USER_NOT_FOUND", "控制台用户不存在");
        }
        String targetUsername = String.valueOf(target.get("username"));
        ConsoleRole newRole = ConsoleRole.parse(rawRole);
        if (newRole == null) {
            throw fail("USER_ROLE_CHANGE", String.valueOf(targetId), AuditService.detail("username", targetUsername, "reason", "INVALID_ROLE"),
                    400, "INVALID_ROLE", "角色必须为 OBSERVER / OPERATOR / ADMIN");
        }
        String oldRole = String.valueOf(target.get("role"));
        ConsoleContext.Principal actor = ConsoleContext.current();
        if (actor != null && actor.id() == targetId && !newRole.name().equals(oldRole)) {
            throw fail("USER_ROLE_CHANGE", String.valueOf(targetId),
                    AuditService.detail("username", targetUsername, "old_role", oldRole, "new_role", newRole.name(), "reason", "CANNOT_DEMOTE_SELF"),
                    409, "CANNOT_DEMOTE_SELF", "不能修改自己的角色（含降级自己）");
        }
        boolean targetEnabled = asBoolean(target.get("enabled"));
        if ("ADMIN".equals(oldRole) && targetEnabled && newRole != ConsoleRole.ADMIN
                && consoleMapper.countEnabledAdmins() <= 1) {
            throw fail("USER_ROLE_CHANGE", String.valueOf(targetId),
                    AuditService.detail("username", targetUsername, "old_role", oldRole, "new_role", newRole.name(), "reason", "LAST_ADMIN_PROTECTED"),
                    409, "LAST_ADMIN_PROTECTED", "不能降级最后一个启用中的 ADMIN");
        }
        if (!newRole.name().equals(oldRole)) {
            consoleMapper.updateUserRole(targetId, newRole.name());
        }
        auditService.recordCurrent("USER_ROLE_CHANGE", "CONSOLE_USER", String.valueOf(targetId),
                AuditService.detail("username", targetUsername, "old_role", oldRole, "new_role", newRole.name()), true);
        return consoleMapper.selectUserViewById(targetId);
    }

    // 禁用：不能禁用自己；不能禁用最后一个启用中的 ADMIN；禁用后删除其全部会话
    public Map<String, Object> disableUser(long targetId) {
        Map<String, Object> target = consoleMapper.selectUserViewById(targetId);
        if (target == null) {
            throw fail("USER_DISABLE", String.valueOf(targetId), AuditService.detail("reason", "USER_NOT_FOUND"),
                    404, "USER_NOT_FOUND", "控制台用户不存在");
        }
        String targetUsername = String.valueOf(target.get("username"));
        ConsoleContext.Principal actor = ConsoleContext.current();
        if (actor != null && actor.id() == targetId) {
            throw fail("USER_DISABLE", String.valueOf(targetId),
                    AuditService.detail("username", targetUsername, "reason", "CANNOT_DISABLE_SELF"),
                    409, "CANNOT_DISABLE_SELF", "不能禁用自己");
        }
        String targetRole = String.valueOf(target.get("role"));
        boolean targetEnabled = asBoolean(target.get("enabled"));
        if ("ADMIN".equals(targetRole) && targetEnabled && consoleMapper.countEnabledAdmins() <= 1) {
            throw fail("USER_DISABLE", String.valueOf(targetId),
                    AuditService.detail("username", targetUsername, "reason", "LAST_ADMIN_PROTECTED"),
                    409, "LAST_ADMIN_PROTECTED", "不能禁用最后一个启用中的 ADMIN");
        }
        consoleMapper.updateUserEnabled(targetId, false);
        // 禁用即踢下线：删除该用户全部会话，下一次请求立即 401
        consoleMapper.deleteSessionsByUserId(targetId);
        auditService.recordCurrent("USER_DISABLE", "CONSOLE_USER", String.valueOf(targetId),
                AuditService.detail("username", targetUsername), true);
        return consoleMapper.selectUserViewById(targetId);
    }

    // 启用：把 enabled 置回 1
    public Map<String, Object> enableUser(long targetId) {
        Map<String, Object> target = consoleMapper.selectUserViewById(targetId);
        if (target == null) {
            throw fail("USER_ENABLE", String.valueOf(targetId), AuditService.detail("reason", "USER_NOT_FOUND"),
                    404, "USER_NOT_FOUND", "控制台用户不存在");
        }
        consoleMapper.updateUserEnabled(targetId, true);
        auditService.recordCurrent("USER_ENABLE", "CONSOLE_USER", String.valueOf(targetId),
                AuditService.detail("username", String.valueOf(target.get("username"))), true);
        return consoleMapper.selectUserViewById(targetId);
    }

    // 重置密码：重设 BCrypt 哈希并删除该用户全部会话（强制重新登录）；不记录密码原文
    public Map<String, Object> resetPassword(long targetId, String rawPassword) {
        Map<String, Object> target = consoleMapper.selectUserViewById(targetId);
        if (target == null) {
            throw fail("USER_RESET_PASSWORD", String.valueOf(targetId), AuditService.detail("reason", "USER_NOT_FOUND"),
                    404, "USER_NOT_FOUND", "控制台用户不存在");
        }
        String targetUsername = String.valueOf(target.get("username"));
        validatePasswordForAction(rawPassword, "USER_RESET_PASSWORD", String.valueOf(targetId), targetUsername);
        consoleMapper.updateUserPassword(targetId, consoleAuthService.encodePassword(rawPassword));
        consoleMapper.deleteSessionsByUserId(targetId);
        auditService.recordCurrent("USER_RESET_PASSWORD", "CONSOLE_USER", String.valueOf(targetId),
                AuditService.detail("username", targetUsername), true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("id", targetId);
        return result;
    }

    private void validatePassword(String rawPassword, String action, String targetId) {
        if (rawPassword == null) {
            throw fail(action, targetId, AuditService.detail("reason", "INVALID_PASSWORD"),
                    400, "INVALID_PASSWORD", "密码长度需为 8-72 字节");
        }
        int byteLength = rawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (byteLength < PASSWORD_MIN_BYTES || byteLength > PASSWORD_MAX_BYTES) {
            throw fail(action, targetId, AuditService.detail("reason", "INVALID_PASSWORD"),
                    400, "INVALID_PASSWORD", "密码长度需为 8-72 字节");
        }
    }

    private void validatePasswordForAction(String rawPassword, String action, String targetId, String targetUsername) {
        if (rawPassword == null) {
            throw fail(action, targetId, AuditService.detail("username", targetUsername, "reason", "INVALID_PASSWORD"),
                    400, "INVALID_PASSWORD", "密码长度需为 8-72 字节");
        }
        int byteLength = rawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (byteLength < PASSWORD_MIN_BYTES || byteLength > PASSWORD_MAX_BYTES) {
            throw fail(action, targetId, AuditService.detail("username", targetUsername, "reason", "INVALID_PASSWORD"),
                    400, "INVALID_PASSWORD", "密码长度需为 8-72 字节");
        }
    }

    // 统一审计失败记录并返回业务异常，调用方直接 throw
    private ConsoleBizException fail(String action, String targetId, Map<String, Object> detail,
                                     int status, String code, String message) {
        auditService.recordCurrent(action, "CONSOLE_USER", targetId, detail, false);
        return new ConsoleBizException(status, code, message);
    }

    private boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return false;
    }
}
