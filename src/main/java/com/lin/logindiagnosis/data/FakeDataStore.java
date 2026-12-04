package com.lin.logindiagnosis.data;

import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class FakeDataStore {

    private final Map<String, Account> accounts = new HashMap<>();
    private final Map<String, List<LoginRecord>> loginRecords = new HashMap<>();

    public FakeDataStore() {
        accounts.put("zhangsan", new Account("zhangsan", "NORMAL", false, false));
        accounts.put("lisi", new Account("lisi", "LOCKED", false, false));
        accounts.put("wangwu", new Account("wangwu", "NORMAL", false, true));

        loginRecords.put("zhangsan", List.of(
                new LoginRecord("zhangsan", "2026-12-03 20:15:00", true, null)
        ));
        loginRecords.put("lisi", List.of(
                new LoginRecord("lisi", "2026-12-03 21:02:00", false, "PASSWORD_WRONG"),
                new LoginRecord("lisi", "2026-12-03 21:03:00", false, "PASSWORD_WRONG"),
                new LoginRecord("lisi", "2026-12-03 21:05:00", false, "ACCOUNT_LOCKED")
        ));
        loginRecords.put("wangwu", List.of(
                new LoginRecord("wangwu", "2026-12-03 21:10:00", false, "TOKEN_EXPIRED")
        ));
        // 场景四：密码过期——状态正常、令牌正常，只有密码过期标记为 true
        accounts.put("zhaoliu", new Account("zhaoliu", "NORMAL", true, false));
        // zhaoliu 的日志：失败原因码 PASSWORD_EXPIRED，和账号里的过期标记互相印证
        loginRecords.put("zhaoliu", List.of(
                new LoginRecord("zhaoliu", "2026-12-03 21:20:00", false, "PASSWORD_EXPIRED")
        ));
    }

    public Account findByUsername(String username) {
        return accounts.get(username);
    }

    public List<LoginRecord> findLoginRecords(String username) {
        return loginRecords.getOrDefault(username, new ArrayList<>());
    }
    // 管理员解锁：模拟运维在登录系统侧的操作——注意这不是 Agent 的能力
// Agent 全程只读；状态变更发生在登录系统里，Agent 只能在复查时看到新状态
    public boolean unlockAccount(String username) {
        Account account = findByUsername(username);
        if (account == null) {
            return false;
        }
        account.setStatus("NORMAL");
        return true;
    }
}