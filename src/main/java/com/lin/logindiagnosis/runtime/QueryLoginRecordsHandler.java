// QueryLoginRecordsHandler.java
package com.lin.logindiagnosis.runtime;

import com.lin.logindiagnosis.tool.LoginLogTool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class QueryLoginRecordsHandler implements ToolHandler {

    private final LoginLogTool loginLogTool;

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition("queryLoginRecords", "查询最近的登录记录（失败原因码、时间）",
                "targetUsername", ToolDefinition.SideEffect.READ_ONLY, 10);
    }

    @Override
    public String execute(ToolCallContext ctx) {
        return loginLogTool.queryLoginRecords(ctx.targetUsername());
    }
}