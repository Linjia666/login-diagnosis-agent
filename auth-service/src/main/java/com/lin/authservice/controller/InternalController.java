package com.lin.authservice.controller;

import com.lin.authservice.mapper.AccountMapper;
import com.lin.authservice.mapper.TokenMapper;
import com.lin.authservice.model.Account;
import com.lin.authservice.model.AuthToken;
import com.lin.authservice.model.LoginRecordView;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 内部查询接口：只给 Agent 侧（MCP Server / 本地工具）用，X-Internal-Key 不对一律 403
// 这是三期定下的唯一数据访问边界——外部系统永远不直连 auth_demo 库
@RestController
@RequestMapping("/internal")
public class InternalController {

    private final AccountMapper accountMapper;
    private final TokenMapper tokenMapper;

    // 内部密钥：本地演示默认值，正式环境用 INTERNAL_API_KEY 环境变量覆盖
    @Value("${internal.api-key:dev-internal-key}")
    private String internalApiKey;

    public InternalController(AccountMapper accountMapper, TokenMapper tokenMapper) {
        this.accountMapper = accountMapper;
        this.tokenMapper = tokenMapper;
    }

    // 账号视图：字段与主工程 FakeDataStore 的账号视图对齐（status/passwordExpired/tokenExpired）
    // tokenExpired 是推导值：该用户最新令牌存在且已过期才为 true；从没签发过令牌 = false（无令牌不等于令牌过期）
    // accountExpired 为本次新增字段：account_expires_at 非空且已到期为 true；
    // status 直接返回库里的真实值，禁用账号这里就是 DISABLED
    @GetMapping("/accounts/{username}")
    public ResponseEntity<Map<String, Object>> account(
            @PathVariable String username,
            @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        if (!internalApiKey.equals(key)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "FORBIDDEN"));
        }
        Account account = accountMapper.selectAccountView(username);
        if (account == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("found", false));
        }
        AuthToken latest = tokenMapper.selectLatestByUsername(username);
        boolean tokenExpired = latest != null && latest.getExpiresAt().isBefore(LocalDateTime.now());
        Map<String, Object> result = new HashMap<>();
        result.put("found", true);
        result.put("username", username);
        result.put("status", account.getStatus());
        result.put("passwordExpired", account.isPwdExpired());
        // 账号是否过期：与登录裁决共用 Account.isAccountExpired() 同一份判断，
        // account_expires_at 为 NULL 时恒为 false（表示永不过期）
        result.put("accountExpired", account.isAccountExpired());
        result.put("tokenExpired", tokenExpired);
        return ResponseEntity.ok(result);
    }

    // 最近登录记录：时间倒序，条数由 limit 控制（默认 10）
    @GetMapping("/accounts/{username}/login-records")
    public ResponseEntity<?> loginRecords(
            @PathVariable String username,
            @RequestParam(defaultValue = "10") int limit,
            @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        if (!internalApiKey.equals(key)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "FORBIDDEN"));
        }
        List<LoginRecordView> records = accountMapper.selectRecentRecords(username, limit);
        return ResponseEntity.ok(records);
    }
}