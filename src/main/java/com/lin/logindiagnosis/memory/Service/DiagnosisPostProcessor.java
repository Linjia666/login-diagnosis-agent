package com.lin.logindiagnosis.memory.Service;

import com.lin.logindiagnosis.model.DiagnosisResult;
import com.lin.logindiagnosis.tool.EmailTool;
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

    private final MemoryExtractionService memoryExtractionService;
    private final AgentMemoryService agentMemoryService;
    private final EmailTool emailTool;
    private final EmailLogService emailLogService;

    // 防重窗口（分钟）：窗口内同一用户同一邮箱只发一封锁定通知，重复触发只记账不重发
    private static final int DEDUP_WINDOW_MINUTES = 30;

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

    // 通知编排：诊断结论涉及账号锁定时，从长期记忆取通知邮箱并发邮件
    // 取不到邮箱就跳过；发送前先查发送日志防重；发与不发、成与败都落一行 email_log
    // 发送失败只打日志，绝不让通知问题拖垮诊断主流程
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
            String subject = "账号锁定通知";
            // 防重：窗口内已成功发过就不再发，只记一行 SKIPPED_DUPLICATE 留痕
            if (emailLogService.hasSentRecently(userId, email, DEDUP_WINDOW_MINUTES)) {
                emailLogService.record(userId, email, subject, result.getConclusion(),
                        "SKIPPED_DUPLICATE", DEDUP_WINDOW_MINUTES + "分钟内已发送过锁定通知，跳过重复发送");
                System.out.println("通知防重：窗口内已发送过，跳过本次通知");
                return;
            }
            String sendResult = emailTool.sendNotificationEmail(email,
                    subject,
                    "诊断结论：" + result.getConclusion()
                            + "\n证据：" + result.getEvidence()
                            + "\n处理建议：" + result.getSuggestion());
            // EmailTool 不抛异常、成败都在返回串里：以"邮件已发送"开头才是真的发成功了
            String status = sendResult != null && sendResult.startsWith("邮件已发送") ? "SENT" : "FAILED";
            emailLogService.record(userId, email, subject, result.getConclusion(), status, sendResult);
            System.out.println("通知发送结果：" + sendResult);
        } catch (Exception e) {
            System.out.println("通知环节异常（不影响诊断）：" + e.getMessage());
        }
    }
}