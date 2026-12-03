package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.Account;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AccountTool {

    private final FakeDataStore fakeDataStore;

    // @Tool：把这个方法注册成大模型可以调用的工具，
// 括号里的描述是写给模型看的——它靠这段话决定什么时候调这个工具
    @Tool("查询指定账号的状态信息，包括账号状态（正常/锁定/禁用）、密码是否过期、令牌是否过期")
    public Account queryAccount(
// @P：给参数写说明，同样是写给模型看的
            @P("要查询的用户名，例如 lisi") String username) {
        return fakeDataStore.findByUsername(username);
    }
}