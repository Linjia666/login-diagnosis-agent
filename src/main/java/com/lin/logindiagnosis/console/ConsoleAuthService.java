package com.lin.logindiagnosis.console;

import com.lin.logindiagnosis.mapper.ConsoleMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

// 控制台认证服务：BCrypt 密码校验、不透明会话 token 生成/哈希/校验、登录/登出/me 与登录审计
// 口径：token 32 字节随机 URL-safe 串，DB 只存 SHA-256 哈希；会话固定 8 小时过期，逐请求查库（禁用/角色变更/启停立即生效）
@Service
public class ConsoleAuthService {

    // 会话有效期：固定 8 小时（不滑动续期）
    private static final long SESSION_HOURS = 8L;
    // 不透明 token 随机字节数
    private static final int TOKEN_BYTES = 32;
    // 统一登录失败文案：不区分用户不存在/密码错误/已禁用，防止账号枚举
    private static final String INVALID_CREDENTIALS_MESSAGE = "用户名或密码错误";

    private final ConsoleMapper consoleMapper;
    private final AuditService auditService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final SecureRandom secureRandom = new SecureRandom();

    public ConsoleAuthService(ConsoleMapper consoleMapper, AuditService auditService) {
        this.consoleMapper = consoleMapper;
        this.auditService = auditService;
    }

    // 控制台登录：成功返回 {token, expires_at, user:{id,username,role}}；失败统一 401 INVALID_CREDENTIALS
    public Map<String, Object> login(String rawUsername, String rawPassword) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        String password = rawPassword == null ? "" : rawPassword;
        if (username.isEmpty() || password.isEmpty()) {
            auditService.record(username.isEmpty() ? "anonymous" : username, null, "LOGIN_FAIL",
                    "CONSOLE_LOGIN", username, AuditService.detail("reason", "INVALID_REQUEST"), false);
            throw new ConsoleBizException(400, "INVALID_REQUEST", "用户名和密码不能为空");
        }
        String attempted = username.length() > 64 ? username.substring(0, 64) : username;
        Map<String, Object> user = consoleMapper.selectUserByUsername(username);
        if (user == null) {
            auditService.record(attempted, null, "LOGIN_FAIL", "CONSOLE_LOGIN", attempted,
                    AuditService.detail("reason", "USER_NOT_FOUND"), false);
            throw new ConsoleBizException(401, "INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
        }
        // 统一使用库内规范用户名：MySQL 排序规则大小写不敏感，避免登录响应/审计 operator 与会话 principal 大小写不一致
        String canonicalUsername = user.get("username") == null ? attempted : String.valueOf(user.get("username"));
        String actualRole = user.get("role") == null ? null : String.valueOf(user.get("role"));
        boolean enabled = asBoolean(user.get("enabled"));
        String passwordHash = user.get("password_hash") == null ? "" : String.valueOf(user.get("password_hash"));
        if (!enabled) {
            auditService.record(canonicalUsername, actualRole, "LOGIN_FAIL", "CONSOLE_LOGIN", canonicalUsername,
                    AuditService.detail("reason", "DISABLED"), false);
            throw new ConsoleBizException(401, "INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
        }
        if (passwordHash.isEmpty() || !passwordEncoder.matches(password, passwordHash)) {
            auditService.record(canonicalUsername, actualRole, "LOGIN_FAIL", "CONSOLE_LOGIN", canonicalUsername,
                    AuditService.detail("reason", "BAD_PASSWORD"), false);
            throw new ConsoleBizException(401, "INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
        }
        long userId = ((Number) user.get("id")).longValue();
        String token = generateToken();
        String tokenHash = hashToken(token);
        LocalDateTime expiresAt = LocalDateTime.now().plusHours(SESSION_HOURS);
        // 顺手清理过期会话（避免表膨胀），再写入本次会话
        consoleMapper.deleteExpiredSessions();
        consoleMapper.insertSession(tokenHash, userId, expiresAt);

        Map<String, Object> userView = new LinkedHashMap<>();
        userView.put("id", userId);
        userView.put("username", canonicalUsername);
        userView.put("role", actualRole);
        auditService.record(canonicalUsername, actualRole, "LOGIN_SUCCESS", "CONSOLE_USER", canonicalUsername,
                AuditService.detail("expires_at", expiresAt.toString()), true);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("expires_at", expiresAt);
        result.put("user", userView);
        return result;
    }

    // 登出：删除当前会话行，后续带同一 token 请求返回 401
    public Map<String, Object> logout(ConsoleContext.Principal principal) {
        consoleMapper.deleteSessionByTokenHash(principal.tokenHash());
        auditService.recordCurrent("LOGOUT", "CONSOLE_USER", principal.username(),
                AuditService.detail("user_id", principal.id()), true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        return result;
    }

    // 当前登录用户信息（不含 token / 哈希）
    public Map<String, Object> me(ConsoleContext.Principal principal) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", principal.id());
        result.put("username", principal.username());
        result.put("role", principal.role().name());
        result.put("expires_at", principal.expiresAt());
        return result;
    }

    // 校验原始 token：SHA-256 后查未过期且用户启用的会话行；不通过返回 null（无/过期/禁用）
    public ConsoleContext.Principal authenticateToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String tokenHash = hashToken(token.trim());
        Map<String, Object> row = consoleMapper.selectSessionWithUser(tokenHash);
        if (row == null) {
            return null;
        }
        ConsoleRole role = ConsoleRole.parse(row.get("role") == null ? null : String.valueOf(row.get("role")));
        if (role == null) {
            return null;
        }
        long userId = ((Number) row.get("user_id")).longValue();
        String username = String.valueOf(row.get("username"));
        // 过期时间必须来自会话行：类型异常时拒绝认证（fail-closed），不伪造新的过期时间
        if (!(row.get("expires_at") instanceof LocalDateTime time)) {
            return null;
        }
        return new ConsoleContext.Principal(userId, username, role, tokenHash, time);
    }

    // 生成不透明 token：32 字节 SecureRandom → URL-safe Base64（无填充）
    public String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // token 哈希：SHA-256 十六进制小写 64 位
    public static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    // BCrypt 加密（创建用户/重置密码/种子管理员共用）
    public String encodePassword(String rawPassword) {
        return passwordEncoder.encode(rawPassword);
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
