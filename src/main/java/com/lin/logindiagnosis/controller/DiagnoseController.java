package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.memory.Service.AgentMemoryService;
import com.lin.logindiagnosis.model.DiagnoseRequest;
import com.lin.logindiagnosis.tool.EmailTool;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import com.lin.logindiagnosis.model.DiagnosisResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.List;
import java.util.Map;
import java.io.IOException;
import com.lin.logindiagnosis.memory.Service.MemoryExtractionService;

// 正式的诊断接口：接收一句问题，返回 Agent 的诊断报告
@RestController
@RequiredArgsConstructor
public class DiagnoseController {

    private final AgentMemoryService agentMemoryService;
    private final EmailTool emailTool;
    // 注入组装好的 Agent
    private final DiagnosisAgent diagnosisAgent;

    private final MemoryExtractionService memoryExtractionService;

    // @PostMapping：只接收 POST 请求；@RequestBody：把请求里的 JSON 转成 DiagnoseRequest 对象
    @PostMapping("/api/diagnose")
    public DiagnosisResult diagnose(@RequestBody DiagnoseRequest request) {
        // 把会话编号和问题一起交给 Agent：编号决定用哪份记忆，问题是这轮要答的内容
        DiagnosisResult result = diagnosisAgent.diagnose(request.getSessionId(), request.getQuestion());

        // 诊断完成后顺带做一次记忆提炼：把这一轮对话里值得长期保存的内容沉淀下来
        // 注意：提炼失败不应该影响诊断结果的返回，所以用 try 包住，出错只打日志
        try {
            memoryExtractionService.extractAndSave("user_10001",
                    "用户提问：" + request.getQuestion()
                            + "\n诊断结论：" + result.getConclusion()
                            + "\n处理建议：" + result.getSuggestion());
        } catch (Exception e) {
            // 临时把完整堆栈打出来定位问题，查清后改回简洁日志
            e.printStackTrace();
        }
        notifyIfNeeded(result);

        return result;
    }
    // 流式诊断接口：模型生成一段就往浏览器推一段，用户能看到“打字机”效果
    // produces 指定返回的是 SSE（服务器推送事件）格式，这是流式文本的标准协议
    @GetMapping(value = "/api/diagnose/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter diagnoseStream(@RequestParam String sessionId, @RequestParam String question) {
        // SseEmitter 是 Spring 提供的“保持连接、多次推送”的工具，120 秒超时
        SseEmitter emitter = new SseEmitter(120_000L);
        diagnosisAgent.diagnoseStream(sessionId, question)
                // 每生成一小段文本就立刻通过 emitter 推给浏览器
                .onPartialResponse(partial -> {
                    try {
                        emitter.send(partial);
                    } catch (IOException e) {
                        emitter.completeWithError(e);
                    }
                })
                // 全部生成完，关闭连接
                .onCompleteResponse(response -> emitter.complete())
                // 出错时把异常交出去，别让连接悬着
                .onError(emitter::completeWithError)
                // 启动流式调用——忘了这句，什么都不会发生
                .start();

        return emitter;
    }
    // 通知编排：诊断结论涉及账号锁定时，从长期记忆取通知邮箱并发邮件
// 取不到邮箱就跳过；发送失败只打日志，绝不让通知问题拖垮诊断主流程
    private void notifyIfNeeded(DiagnosisResult result) {
        try {
            if (result.getConclusion() == null ||!result.getConclusion().contains("锁定")) {
                return;
            }
            // 按 key 精准查通知邮箱那一行：查不到就跳过通知
            List<Map<String, Object>> rows = agentMemoryService.findActive(
                    "user_10001", "login_diagnosis_agent", "notify_email");
            if (rows.isEmpty()) {
                System.out.println("未找到通知邮箱记忆，跳过通知");
                return;
            }
// Map 按列名取值：content_value 就是存的邮箱地址
            String email = String.valueOf(rows.get(0).get("content_value"));
            if (email == null) {
                System.out.println("未找到通知邮箱记忆，跳过通知");
                return;
            }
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