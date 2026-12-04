package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.memory.Service.DiagnosisPostProcessor;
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
    private final DiagnosisPostProcessor postProcessor;

    // 诊断专家：主管把用户名给它，它返回拼好的诊断结论
    // 身份从请求上下文取（Controller 入口放进去的）：记忆和通知都按这个用户走，不再写死
    // 子会话由外部会话派生（会话号 + "-sub"）：不同用户的子诊断记忆互不干扰，没传会话号才回退到共享的 supervisor-sub
    // 诊断完要走和直连诊断同一套收尾（提炼 + 通知），否则两个入口行为不一致
    @Tool("诊断某个账号为什么登录失败：当用户问某人登录不了、登录失败原因时调用")
    public String diagnoseLogin(@P("要诊断的账号用户名，例如 lisi") String username) {
        String question = "帮我看看" + username + "为什么登录失败";
        // 当前请求的用户编号（没设置过就回默认用户）
        String userId = RequestContext.userId();
        // 子会话编号：有外部会话号就派生，没有就用共享兜底
        String sessionId = RequestContext.sessionId();
        String subSession = (sessionId == null || sessionId.isBlank())
                ? "supervisor-sub" : sessionId + "-sub";
        DiagnosisResult result = diagnosisAgent.diagnose(subSession, question);
        // 收尾：提炼进长期记忆 + 结论涉及锁定就发通知邮件（和 /api/diagnose 共用同一份后处理）
        postProcessor.process(userId, question, result);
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