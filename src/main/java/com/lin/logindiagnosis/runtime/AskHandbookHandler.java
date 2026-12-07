package com.lin.logindiagnosis.runtime;

import com.lin.logindiagnosis.agent.HandbookAgent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
// AskHandbookHandler.java

@Component
@RequiredArgsConstructor
public class AskHandbookHandler implements ToolHandler {

    private final HandbookAgent handbookAgent;

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition("askHandbook", "查询运维手册的策略规定（锁定时长、解锁流程、有效期）",
                "targetUsername", ToolDefinition.SideEffect.READ_ONLY, 120);
    }

    @Override
    public String execute(ToolCallContext ctx) {
        // 手册步的问题 = 步骤动作 + 已收集证据摘要，让检索带着上下文去查（与原 dispatch 逐字一致）
        return handbookAgent.ask(ctx.action() + "（正在排查账号 " + ctx.targetUsername()
                + " 的登录失败，已确认的事实：" + ctx.digest() + "）");
    }
}