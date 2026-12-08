package com.lin.authservice.service;

import com.lin.authservice.mapper.AccountMapper;
import com.lin.authservice.model.Account;
import com.lin.authservice.model.LoginOutcome;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.UUID;

// 登录业务核心：注册、登录校验、失败计数与锁定、自动解锁
// 每一次登录尝试（成败、含查无此人）都写入 auth_login_record 留痕——这是 Agent 排查的证据源
// 数据访问全部经 AccountMapper（SQL 在 resources/mapper/AccountMapper.xml），裁决逻辑与迁移前逐字一致
@Service
public class AuthService {

    private final AccountMapper accountMapper;
    // BCrypt：加盐哈希，同一密码每次编码结果不同，校验只能用 matches 比对，不能比字符串
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(AccountMapper accountMapper) {
        this.accountMapper = accountMapper;
    }

    // 注册：用户名已存在返回 false；密码只存 BCrypt 哈希，有效期 90 天（与手册密码策略一致）
    public boolean register(String username, String password) {
        int count = accountMapper.countByUsername(username);
        if (count > 0) {
            return false;
        }
        accountMapper.insertAccount(username, passwordEncoder.encode(password));
        return true;
    }

    // 登录：按"锁定 → 密码过期 → 密码对错"的顺序裁决，每一步的结果都落一条登录记录
    public LoginOutcome login(String username, String password, String ip) {
        String traceId = UUID.randomUUID().toString();

        // 账号视图：锁定是否仍有效、密码是否过期，都让数据库按 NOW() 算好，
        // resultMap 把它们以 boolean 落到实体上，代码里不再处理 1/0
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            // 查无此人：照样留痕——"账号不存在"本身就是一种排查结论
            record(username, false, "USER_NOT_FOUND", ip, traceId);
            return new LoginOutcome(false, "USER_NOT_FOUND", traceId);
        }
        String status = account.getStatus();
        boolean stillLocked = account.isStillLocked();
        boolean pwdExpired = account.isPwdExpired();
        int failedCount = account.getFailedCount();

        if ("LOCKED".equals(status)) {
            if (stillLocked) {
                record(username, false, "ACCOUNT_LOCKED", ip, traceId);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId);
            }
            // 锁定已到期：自动解锁，计数清零，然后按正常账号继续走
            accountMapper.unlock(username);
            failedCount = 0;
        }

        // 密码过期先于密码对错裁决：过期凭证不可用，对错都记 PASSWORD_EXPIRED，也不计失败次数
        if (pwdExpired) {
            record(username, false, "PASSWORD_EXPIRED", ip, traceId);
            return new LoginOutcome(false, "PASSWORD_EXPIRED", traceId);
        }

        if (!passwordEncoder.matches(password, account.getPasswordHash())) {
            int newCount = failedCount + 1;
            if (newCount >= 3) {
                // 第三次错密：当场锁定 30 分钟，这一次尝试记 ACCOUNT_LOCKED（项目既定口径）
                accountMapper.lock(username, newCount);
                record(username, false, "ACCOUNT_LOCKED", ip, traceId);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId);
            }
            accountMapper.updateFailedCount(username, newCount);
            record(username, false, "PASSWORD_WRONG", ip, traceId);
            return new LoginOutcome(false, "PASSWORD_WRONG", traceId);
        }

        // 密码正确：失败计数清零，记成功
        if (failedCount > 0) {
            accountMapper.resetFailedCount(username);
        }
        record(username, true, null, ip, traceId);
        return new LoginOutcome(true, null, traceId);
    }

    // 写一条登录记录：尝试时间由数据库 DEFAULT 填，成败与原因码原样落库
    private void record(String username, boolean success, String failReason, String ip, String traceId) {
        accountMapper.insertLoginRecord(username, success ? 1 : 0, failReason, ip, traceId);
    }

}
