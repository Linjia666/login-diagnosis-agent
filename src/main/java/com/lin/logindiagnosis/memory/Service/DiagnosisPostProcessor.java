package com.lin.logindiagnosis.memory.Service;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.model.DiagnosisResult;
import com.lin.logindiagnosis.tool.EmailTool;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

// 诊断后处理：不管诊断从哪个入口进来（直连接口还是主管转派），收尾动作都走这一份
// 收尾有两件：①把这轮对话提炼进长期记忆 ②结论涉及锁定就按记忆里的邮箱发通知
// 以前这两件事只写在 DiagnoseController 里，主管那条路不经过它就全漏了——抽出来共用才叫闭合
@Service
@RequiredArgsConstructor
public class DiagnosisPostProcessor {
    private final DiagnosisPostProcessor postProcessor;
    private final MemoryExtractionService memoryExtractionService;
    private final AgentMemoryService agentMemoryService;
    private final EmailTool emailTool;
    private final DiagnosisAgent diagnosisAgent;
    private final HandbookAgent handbookAgent;
    // 入口：给它用户、问题原文和诊断结果，两件收尾事都办了；任何一件失败都不影响诊断结果返回
    public void process(String userId, String question, DiagnosisResult result) {
        extract(userId, question, result);
        notifyIfNeeded(userId, result);
    }

    // 提炼：把这一轮对话沉淀进长期记忆，失败只打日志
    private void extract(String userId, String question, DiagnosisResult result) {
        try {
            memoryExtractionService.extractAndSave(userId,
                    "用户提问：" + question
                            + "\n诊断结论：" + result.getConclusion()
                            + "\n处理建议：" + result.getSuggestion());
        } catch (Exception e) {
            System.out.println("提炼环节异常（不影响诊断）：" + e.getMessage());
        }
    }
    @Tool("诊断某个账号为什么登录失败：当用户问某人登录不了、登录失败原因时调用")
    public String diagnoseLogin(@P("要诊断的账号用户名，例如 lisi") String username) {
        String question = "帮我看看" + username + "为什么登录失败";
        DiagnosisResult result = diagnosisAgent.diagnose("supervisor-sub", question);
        // 和直连诊断走同一套收尾：提炼 + 通知——主管这条路以前漏的正是这一步
        postProcessor.process("user_10001", question, result);
        return "诊断结论：" + result.getConclusion()
                + "\n证据：" + result.getEvidence()
                + "\n处理建议：" + result.getSuggestion();
    }

    // 通知编排：诊断结论涉及账号锁定时，从长期记忆取通知邮箱并发邮件
    // 取不到邮箱就跳过；发送失败只打日志，绝不让通知问题拖垮诊断主流程
    private void notifyIfNeeded(String userId, DiagnosisResult result) {
        try {
            if (result.getConclusion() == null || !result.getConclusion().contains("锁定")) {
                return;
            }
            // 按 key 精准查通知邮箱那一行：查不到就跳过通知
            List<Map<String, Object>> rows = agentMemoryService.findActive(
                    userId, "login_diagnosis_agent", "notify_email");
            if (rows.isEmpty()) {
                System.out.println("未找到通知邮箱记忆，跳过通知");
                return;
            }
            // Map 按列名取值：content_value 就是存的邮箱地址
            String email = String.valueOf(rows.get(0).get("content_value"));
            String sendResult = emailTool.sendNotificationEmail(email,
                    "账号锁定通知",
                    "诊断结论：" + result.getConclusion()
                            + "\n证据：" + result.getEvidence()
                            + "\n处理建议：" + result.getSuggestion());
            System.out.println("通知发送结果：" + sendResult);
        } catch (Exception e) {
            System.out.println("通知环节异常（不影响诊断）：" + e.getMessage());
        }
    }
}