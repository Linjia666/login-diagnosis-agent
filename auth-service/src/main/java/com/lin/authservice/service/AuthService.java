package com.lin.authservice.service;

import com.lin.authservice.model.LoginOutcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

// 登录业务核心：注册、登录校验、失败计数与锁定、自动解锁
// 每一次登录尝试（成败、含查无此人）都写入 auth_login_record 留痕——这是 Agent 排查的证据源
@Service
public class AuthService {

    private final JdbcTemplate jdbcTemplate;
    // BCrypt：加盐哈希，同一密码每次编码结果不同，校验只能用 matches 比对，不能比字符串
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // 注册：用户名已存在返回 false；密码只存 BCrypt 哈希，有效期 90 天（与手册密码策略一致）
    public boolean register(String username, String password) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM auth_account WHERE username = ?", Integer.class, username);
        if (count != null && count > 0) {
            return false;
        }
        jdbcTemplate.update(
                "INSERT INTO auth_account (username, password_hash, password_changed_at, password_expires_at) VALUES (?, ?, NOW(), DATE_ADD(NOW(), INTERVAL 90 DAY))",
                username, passwordEncoder.encode(password));
        return true;
    }

    // 登录：按"锁定 → 密码过期 → 密码对错"的顺序裁决，每一步的结果都落一条登录记录
    public LoginOutcome login(String username, String password, String ip) {
        String traceId = UUID.randomUUID().toString();

        // 账号视图：锁定是否仍有效、密码是否过期，都让数据库按 NOW() 算好，避免代码里处理时间类型
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT password_hash, status, failed_count, "
                        + "(locked_until IS NOT NULL AND locked_until > NOW()) AS still_locked, "
                        + "(password_expires_at < NOW()) AS pwd_expired "
                        + "FROM auth_account WHERE username = ?",
                username);
        if (rows.isEmpty()) {
            // 查无此人：照样留痕——"账号不存在"本身就是一种排查结论
            record(username, false, "USER_NOT_FOUND", ip, traceId);
            return new LoginOutcome(false, "USER_NOT_FOUND", traceId);
        }
        Map<String, Object> account = rows.get(0);
        String status = (String) account.get("status");
        boolean stillLocked = asBoolean(account.get("still_locked"));
        boolean pwdExpired = asBoolean(account.get("pwd_expired"));
        int failedCount = ((Number) account.get("failed_count")).intValue();

        if ("LOCKED".equals(status)) {
            if (stillLocked) {
                record(username, false, "ACCOUNT_LOCKED", ip, traceId);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId);
            }
            // 锁定已到期：自动解锁，计数清零，然后按正常账号继续走
            jdbcTemplate.update(
                    "UPDATE auth_account SET status = 'NORMAL', failed_count = 0, locked_until = NULL WHERE username = ?",
                    username);
            failedCount = 0;
        }

        // 密码过期先于密码对错裁决：过期凭证不可用，对错都记 PASSWORD_EXPIRED，也不计失败次数
        if (pwdExpired) {
            record(username, false, "PASSWORD_EXPIRED", ip, traceId);
            return new LoginOutcome(false, "PASSWORD_EXPIRED", traceId);
        }

        if (!passwordEncoder.matches(password, (String) account.get("password_hash"))) {
            int newCount = failedCount + 1;
            if (newCount >= 3) {
                // 第三次错密：当场锁定 30 分钟，这一次尝试记 ACCOUNT_LOCKED（项目既定口径）
                jdbcTemplate.update(
                        "UPDATE auth_account SET status = 'LOCKED', failed_count = ?, locked_until = DATE_ADD(NOW(), INTERVAL 30 MINUTE) WHERE username = ?",
                        newCount, username);
                record(username, false, "ACCOUNT_LOCKED", ip, traceId);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId);
            }
            jdbcTemplate.update(
                    "UPDATE auth_account SET failed_count = ? WHERE username = ?",
                    newCount, username);
            record(username, false, "PASSWORD_WRONG", ip, traceId);
            return new LoginOutcome(false, "PASSWORD_WRONG", traceId);
        }

        // 密码正确：失败计数清零，记成功
        if (failedCount > 0) {
            jdbcTemplate.update(
                    "UPDATE auth_account SET failed_count = 0 WHERE username = ?",
                    username);
        }
        record(username, true, null, ip, traceId);
        return new LoginOutcome(true, null, traceId);
    }

    // 写一条登录记录：尝试时间由数据库 DEFAULT 填，成败与原因码原样落库
    private void record(String username, boolean success, String failReason, String ip, String traceId) {
        jdbcTemplate.update(
                "INSERT INTO auth_login_record (username, success, fail_reason, ip, trace_id) VALUES (?, ?, ?, ?, ?)",
                username, success ? 1 : 0, failReason, ip, traceId);
    }
    // SQL 算出来的布尔经 JdbcTemplate 回来是数字 1/0 而不是 Boolean，统一在这里归一化
    private boolean asBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() != 0;
        }
        return false;
    }

}