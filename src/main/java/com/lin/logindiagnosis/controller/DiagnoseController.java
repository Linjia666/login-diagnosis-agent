package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.console.SensitiveDataSanitizer;
import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.memory.Service.DiagnosisPostProcessor;
import com.lin.logindiagnosis.model.DiagnoseRequest;
import com.lin.logindiagnosis.model.DiagnosisResult;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

// 正式的诊断接口：接收一句问题，返回 Agent 的诊断报告
// 提炼和通知已抽到 DiagnosisPostProcessor 共用，控制器只负责接请求、调诊断、交收尾
// 4b：返回前统一脱敏（OBSERVER 掩码手机/邮箱/IP；secret 类任何角色打码），后处理仍消费原文结果
@RestController
@RequiredArgsConstructor
public class DiagnoseController {

    // 流式脱敏安全说明：代码审查发现“尾部缓冲 + 任意切点”会让 Bearer/键值等敏感串被切点截断而漏脱敏
    // 修复为整段累积，onCompleteResponse 时一次性统一脱敏发送（仍走 text/event-stream，安全性优先于打字机效果）

    // 注入组装好的 Agent
    private final DiagnosisAgent diagnosisAgent;
    private final DiagnosisPostProcessor postProcessor;
    private final SensitiveDataSanitizer sanitizer;

    // @PostMapping：只接收 POST 请求；@RequestBody：把请求里的 JSON 转成 DiagnoseRequest 对象
    @PostMapping("/api/diagnose")
    @RequireRole(ConsoleRole.OBSERVER)
    public DiagnosisResult diagnose(@RequestBody DiagnoseRequest request) {
        // 把会话编号和问题一起交给 Agent：编号决定用哪份记忆，问题是这轮要答的内容
        DiagnosisResult result = diagnosisAgent.diagnose(request.getSessionId(), request.getQuestion());
        // 身份从请求里取：没传就用默认用户，老客户端行为不变；记忆和通知都按这个身份走
        String userId = (request.getUserId() == null || request.getUserId().isBlank())
                ? RequestContext.DEFAULT_USER_ID : request.getUserId();
        // 收尾（提炼 + 通知）交给共享的后处理服务，和主管入口走同一套；每次诊断只收尾一次
        postProcessor.process(userId, request.getQuestion(), result);

        // 4b 脱敏出口：仅影响响应，不回写 postProcessor 使用的结果对象
        return sanitizeResult(result, ConsoleContext.roleOrNull());
    }

    // 流式诊断接口：SSE 响应，模型全部生成完后统一脱敏发送，保证任何角色都看不到密码/token 原文
    // 审查修复：不做分片切点脱敏（敏感串可能跨分片被截断而漏网），改为整段缓冲后一次脱敏
    @GetMapping(value = "/api/diagnose/stream", produces = "text/event-stream;charset=UTF-8")
    @RequireRole(ConsoleRole.OBSERVER)
    public SseEmitter diagnoseStream(@RequestParam String sessionId, @RequestParam String question) {
        // 角色在请求线程捕获：SSE 回调可能在别的线程触发，不能依赖 ThreadLocal
        ConsoleRole role = ConsoleContext.roleOrNull();
        SseEmitter emitter = new SseEmitter(120_000L);
        StringBuilder rawBuffer = new StringBuilder();
        diagnosisAgent.diagnoseStream(sessionId, question)
                // 生成期间只累积原文，不向外发送，避免半截敏感串被截断后原样外泄
                .onPartialResponse(rawBuffer::append)
                // 全部生成完：整段统一脱敏后一次性发送并关闭连接
                .onCompleteResponse(response -> {
                    try {
                        String clean = sanitizer.sanitizeText(rawBuffer.toString(), role);
                        rawBuffer.setLength(0);
                        if (!clean.isEmpty()) {
                            emitter.send(clean);
                        }
                        emitter.complete();
                    } catch (IOException e) {
                        emitter.completeWithError(e);
                    }
                })
                // 出错时把异常交出去，别让连接悬着
                .onError(emitter::completeWithError)
                // 启动流式调用——忘了这句，什么都不会发生
                .start();

        return emitter;
    }

    // 诊断结果脱敏：conclusion / evidence[] / suggestion 逐字段按当前角色文本脱敏
    private DiagnosisResult sanitizeResult(DiagnosisResult raw, ConsoleRole role) {
        if (raw == null) {
            return null;
        }
        SensitiveDataSanitizer.Context ctx = sanitizer.newContext(role);
        String conclusion = sanitizer.sanitizeTextWith(raw.getConclusion(), ctx);
        String suggestion = sanitizer.sanitizeTextWith(raw.getSuggestion(), ctx);
        List<String> evidence = null;
        if (raw.getEvidence() != null) {
            evidence = new ArrayList<>(raw.getEvidence().size());
            for (String item : raw.getEvidence()) {
                evidence.add(sanitizer.sanitizeTextWith(item, ctx));
            }
        }
        return new DiagnosisResult(conclusion, evidence, suggestion);
    }
}
