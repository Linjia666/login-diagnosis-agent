package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.memory.Service.DiagnosisPostProcessor;
import com.lin.logindiagnosis.model.DiagnoseRequest;
import com.lin.logindiagnosis.model.DiagnosisResult;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

// 正式的诊断接口：接收一句问题，返回 Agent 的诊断报告
// 提炼和通知已抽到 DiagnosisPostProcessor 共用，控制器只负责接请求、调诊断、交收尾
@RestController
@RequiredArgsConstructor
public class DiagnoseController {

    // 注入组装好的 Agent
    private final DiagnosisAgent diagnosisAgent;
    private final DiagnosisPostProcessor postProcessor;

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

        return result;
    }

    // 流式诊断接口：模型生成一段就往浏览器推一段，用户能看到“打字机”效果
    // produces 指定返回的是 SSE（服务器推送事件）格式，这是流式文本的标准协议
    @GetMapping(value = "/api/diagnose/stream", produces = "text/event-stream;charset=UTF-8")
    @RequireRole(ConsoleRole.OBSERVER)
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
}