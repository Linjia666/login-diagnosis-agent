package com.lin.authservice.controller;

import com.lin.authservice.mapper.AccountMapper;
import com.lin.authservice.mapper.TokenMapper;
import com.lin.authservice.model.Account;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

// 管理员操作：解锁、禁用/启用、令令牌过期。演示系统约定不做管理员鉴权（与主工程现有 AdminController 口径一致）
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AccountMapper accountMapper;
    private final TokenMapper tokenMapper;

    public AdminController(AccountMapper accountMapper, TokenMapper tokenMapper) {
        this.accountMapper = accountMapper;
        this.tokenMapper = tokenMapper;
    }

    // 解锁：状态回 NORMAL、失败计数清零、locked_until 清空（复用自动解锁同一条 SQL）
    @PostMapping("/unlock")
    public Map<String, Object> unlock(@RequestParam String username) {
        Map<String, Object> result = new HashMap<>();
        if (accountMapper.countByUsername(username) == 0) {
            result.put("success", false);
            result.put("message", "账号不存在");
            return result;
        }
        accountMapper.unlock(username);
        result.put("success", true);
        result.put("username", username);
        return result;
    }

    // 禁用：把 status 置为 DISABLED，失败计数与锁定时间都不动。
    // 成败一律按 Java 层读到的 status 判断，不用 UPDATE 影响行数推断（值不变时影响行数是 0）
    @PostMapping("/disable")
    public Map<String, Object> disable(@RequestParam String username) {
        Map<String, Object> result = new HashMap<>();
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            result.put("success", false);
            result.put("message", "账号不存在");
            return result;
        }
        String status = account.getStatus();
        // 锁定中的账号不允许被禁用覆盖：否则"30 分钟自动解锁"会把禁用悄悄冲掉
        if ("LOCKED".equals(status)) {
            result.put("success", false);
            result.put("message", "账号处于锁定状态（LOCKED），不可禁用，请先解锁");
            return result;
        }
        // 已是禁用状态：幂等成功，不重复写库
        if ("DISABLED".equals(status)) {
            result.put("success", true);
            result.put("username", username);
            result.put("message", "账号已处于禁用状态");
            return result;
        }
        accountMapper.disable(username);
        result.put("success", true);
        result.put("username", username);
        result.put("message", "账号已禁用");
        return result;
    }

    // 启用：只把 DISABLED 还原为 NORMAL，locked_until / failed_count 等字段保持原值不动
    @PostMapping("/enable")
    public Map<String, Object> enable(@RequestParam String username) {
        Map<String, Object> result = new HashMap<>();
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            result.put("success", false);
            result.put("message", "账号不存在");
            return result;
        }
        String status = account.getStatus();
        if (!"DISABLED".equals(status)) {
            result.put("success", false);
            result.put("message", "账号当前不是禁用状态（" + status + "），无需启用");
            return result;
        }
        accountMapper.enable(username);
        result.put("success", true);
        result.put("username", username);
        result.put("message", "账号已启用，状态恢复 NORMAL");
        return result;
    }

    // 令最新令牌过期：演示 TOKEN_EXPIRED 场景用，不用等 2 小时也不用手改数据库
    @PostMapping("/expire-token")
    public Map<String, Object> expireToken(@RequestParam String username) {
        int updated = tokenMapper.expireLatestByUsername(username);
        Map<String, Object> result = new HashMap<>();
        result.put("success", updated > 0);
        result.put("message", updated > 0 ? "最新令牌已置过期" : "该用户没有令牌");
        return result;
    }
}