// QueryAccountHandler.java
package com.lin.logindiagnosis.runtime;

import com.lin.logindiagnosis.tool.AccountTool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class QueryAccountHandler implements ToolHandler {

    private final AccountTool accountTool;

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition("queryAccount", "查询账号状态（是否锁定、密码/令牌是否过期）",
                "targetUsername", ToolDefinition.SideEffect.READ_ONLY, 10);
    }

    @Override
    public String execute(ToolCallContext ctx) {
        return accountTool.queryAccount(ctx.targetUsername());
    }
}