package com.lin.authservice.service;

import com.lin.authservice.mapper.AccountMapper;
import com.lin.authservice.mapper.LoginEventOutboxMapper;
import com.lin.authservice.mapper.TokenMapper;
import com.lin.authservice.model.Account;
import com.lin.authservice.model.AuthToken;
import com.lin.authservice.model.LoginOutcome;
import com.lin.authservice.model.MeOutcome;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

// 登录业务核心：注册、登录校验、失败计数与锁定、自动解锁、令牌签发与校验
// 每一次登录尝试（成败、含查无此人）都写入 auth_login_record 留痕——这是 Agent 排查的证据源
// 数据访问全部经 Mapper（SQL 在 resources/mapper/*.xml），裁决逻辑与迁移前逐字一致
// 本版新增：失败尝试在同一事务内往 login_event_outbox 落一条事件，由定时发送器异步投递
@Service
public class AuthService {

    private final AccountMapper accountMapper;
    private final TokenMapper tokenMapper;
    private final LoginEventOutboxMapper outboxMapper;
    // BCrypt：加盐哈希，同一密码每次编码结果不同，校验只能用 matches 比对，不能比字符串
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(AccountMapper accountMapper, TokenMapper tokenMapper,
                       LoginEventOutboxMapper outboxMapper) {
        this.accountMapper = accountMapper;
        this.tokenMapper = tokenMapper;
        this.outboxMapper = outboxMapper;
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

    // 登录：按"锁定 → 禁用 → 账号过期 → 密码过期 → 密码对错"的顺序裁决，每一步的结果都落一条登录记录
    // @Transactional：本次尝试的所有写入（锁定/计数/登录记录/发件箱事件）同生共死，
    // 不允许出现"记了记录漏了事件"的中间态
    @Transactional
    public LoginOutcome login(String username, String password, String ip) {
        String traceId = UUID.randomUUID().toString();

        // 账号视图：锁定是否仍有效、密码是否过期，都让数据库按 NOW() 算好，
        // resultMap 把它们以 boolean 落到实体上，代码里不再处理 1/0
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            // 查无此人：照样留痕——"账号不存在"本身就是一种排查结论
            recordAndEmit(username, false, "USER_NOT_FOUND", ip, traceId, null);
            return new LoginOutcome(false, "USER_NOT_FOUND", traceId, null);
        }
        String status = account.getStatus();
        boolean stillLocked = account.isStillLocked();
        boolean pwdExpired = account.isPwdExpired();
        int failedCount = account.getFailedCount();

        if ("LOCKED".equals(status)) {
            if (stillLocked) {
                recordAndEmit(username, false, "ACCOUNT_LOCKED", ip, traceId, null);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId, null);
            }
            // 锁定已到期：自动解锁，计数清零，然后按正常账号继续走
            accountMapper.unlock(username);
            status = "NORMAL";
            failedCount = 0;
        }

        // 第二关：账号是否被管理员禁用。命中即拒绝，不校验密码、不动 failed_count
        // ——禁用是管理员意志，不该因为对方猜密码而被推向 LOCKED
        if ("DISABLED".equals(status)) {
            recordAndEmit(username, false, "ACCOUNT_DISABLED", ip, traceId, null);
            return new LoginOutcome(false, "ACCOUNT_DISABLED", traceId, null);
        }

        // 第三关：账号是否已过期（account_expires_at 非空且早于当前时间）。
        // 同样不累加失败计数——过期是时间到期，不是用户输错了密码
        if (account.isAccountExpired()) {
            recordAndEmit(username, false, "ACCOUNT_EXPIRED", ip, traceId, null);
            return new LoginOutcome(false, "ACCOUNT_EXPIRED", traceId, null);
        }

        // 第四关：密码过期先于密码对错裁决：过期凭证不可用，对错都记 PASSWORD_EXPIRED，也不计失败次数
        if (pwdExpired) {
            recordAndEmit(username, false, "PASSWORD_EXPIRED", ip, traceId, null);
            return new LoginOutcome(false, "PASSWORD_EXPIRED", traceId, null);
        }

        if (!passwordEncoder.matches(password, account.getPasswordHash())) {
            int newCount = failedCount + 1;
            if (newCount >= 3) {
                // 第三次错密：当场锁定 30 分钟，这一次尝试记 ACCOUNT_LOCKED（项目既定口径）
                accountMapper.lock(username, newCount);
                recordAndEmit(username, false, "ACCOUNT_LOCKED", ip, traceId, null);
                return new LoginOutcome(false, "ACCOUNT_LOCKED", traceId, null);
            }
            accountMapper.updateFailedCount(username, newCount);
            recordAndEmit(username, false, "PASSWORD_WRONG", ip, traceId, null);
            return new LoginOutcome(false, "PASSWORD_WRONG", traceId, null);
        }

        // 密码正确：失败计数清零，签发令牌（2 小时），成功记录带上 token_id 串起证据链
        // 成功不产生事件（只有失败才需要 Agent 介入排查）
        if (failedCount > 0) {
            accountMapper.resetFailedCount(username);
        }
        String tokenId = UUID.randomUUID().toString();
        tokenMapper.insertToken(tokenId, username, traceId);
        recordAndEmit(username, true, null, ip, traceId, tokenId);
        return new LoginOutcome(true, null, traceId, tokenId);
    }

    // 令牌校验（/api/auth/me）：令牌是一等实体，过期要留痕——TOKEN_EXPIRED 记录是 Agent 的证据源
    // 成功校验不写记录（那不是一次登录尝试，写了会污染登录记录视图）
    // @Transactional：登录记录与事件同一事务
    @Transactional
    public MeOutcome me(String token, String ip) {
        String traceId = UUID.randomUUID().toString();
        if (token == null || token.isBlank()) {
            return new MeOutcome(false, "TOKEN_INVALID", null, null);
        }
        String tokenId = token.trim();
        AuthToken authToken = tokenMapper.selectById(tokenId);
        if (authToken == null) {
            // 无效令牌：留痕但无从归属到用户，username 记 unknown，token_id 记对方出示的串
            // TOKEN_INVALID 只留记录、不发事件：乱编令牌是最常见的扫描噪声，不该进 Agent 的排查队列
            recordAndEmit("unknown", false, "TOKEN_INVALID", ip, traceId,
                    tokenId.length() > 36 ? tokenId.substring(0, 36) : tokenId);
            return new MeOutcome(false, "TOKEN_INVALID", null, null);
        }
        if (authToken.getExpiresAt().isBefore(LocalDateTime.now())) {
            // 令牌过期：以真实用户名 + token_id 留痕并发事件，后续可据此建单
            recordAndEmit(authToken.getUsername(), false, "TOKEN_EXPIRED",
                    ip, traceId, authToken.getId());
            return new MeOutcome(false, "TOKEN_EXPIRED", authToken.getUsername(), authToken.getExpiresAt());
        }
        return new MeOutcome(true, null, authToken.getUsername(), authToken.getExpiresAt());
    }

    /**
     * 写一条登录记录，并在需要时同事务内发一条事件 —— 全项目唯一的记录写入入口。
     *
     * 收口在这里的原因：记录与事件必须成对出现，散落在各分支里早晚漏一条。
     * 发事件的规则：
     *   - success = true → 不发（成功登录不需要 Agent 排查）
     *   - failReason = TOKEN_INVALID → 不发（只留记录，防扫描噪声）
     *   - 其余失败 → 发一条 LOGIN_FAILED，tokenId 原样带上（/me 的 TOKEN_EXPIRED 才有值）
     *
     * @param tokenId 非空时用带 token 关联的插入语句（登录成功、/me 两条路径）
     */
    private void recordAndEmit(String username, boolean success, String failReason,
                               String ip, String traceId, String tokenId) {
        if (tokenId == null) {
            accountMapper.insertLoginRecord(username, success ? 1 : 0, failReason, ip, traceId);
        } else {
            accountMapper.insertLoginRecordWithToken(username, success ? 1 : 0, failReason, ip, traceId, tokenId);
        }
        if (!success && !"TOKEN_INVALID".equals(failReason)) {
            // occurred_at 由 SQL 用 NOW() 生成，与该条登录记录同一事务、同一时刻域（可能差 ≤1 秒）；
            // 精确关联以 trace_id 为准
            outboxMapper.insertPending(UUID.randomUUID().toString(), "LOGIN_FAILED",
                    username, failReason, tokenId, traceId);
        }
    }

    // 改密：旧密码对上才改（密码过期也允许改——这是过期后的自救通道）；改密不算登录尝试，不动失败计数与锁定状态
    public String changePassword(String username, String oldPassword, String newPassword) {
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            return "USER_NOT_FOUND";
        }
        if (!passwordEncoder.matches(oldPassword, account.getPasswordHash())) {
            return "PASSWORD_WRONG";
        }
        accountMapper.updatePassword(username, passwordEncoder.encode(newPassword));
        return null;
    }

}
