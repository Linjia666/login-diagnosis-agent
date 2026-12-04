package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.model.DiagnosisResult;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 主管的“下属工具”：把两个专家 Agent 包装成 @Tool
// 这是多 Agent 协作最常用的模式——Agent 当工具用（Agent as Tool）：
// 对主管来说，喊一个专家干活和调一个普通函数工具没有区别
@Component
@RequiredArgsConstructor
public class AgentTools {

    private final DiagnosisAgent diagnosisAgent;
    private final HandbookAgent handbookAgent;

    // 诊断专家：主管把用户名给它，它返回拼好的诊断结论
    // 注意子会话用固定的 supervisor-sub：专家的记忆和用户直连诊断时互不干扰
    @Tool("诊断某个账号为什么登录失败：当用户问某人登录不了、登录失败原因时调用")
    public String diagnoseLogin(@P("要诊断的账号用户名，例如 lisi") String username) {
        DiagnosisResult result = diagnosisAgent.diagnose("supervisor-sub", "帮我看看" + username + "为什么登录失败");
        return "诊断结论：" + result.getConclusion()
                + "\n证据：" + result.getEvidence()
                + "\n处理建议：" + result.getSuggestion();
    }

    // 手册专家：主管把问题原样转给它，它只依据手册回答并标注章节
    @Tool("查询运维手册：当用户问规定、策略、流程、期限类问题时调用，例如密码多久过期、账号锁定多久、解锁流程是什么")
    public String askHandbook(@P("要查询的问题") String question) {
        return handbookAgent.ask(question);
    }
}