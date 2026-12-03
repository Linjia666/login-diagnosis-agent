package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.model.DiagnoseRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import com.lin.logindiagnosis.model.DiagnosisResult;

// 正式的诊断接口：接收一句问题，返回 Agent 的诊断报告
@RestController
@RequiredArgsConstructor
public class DiagnoseController {

    // 注入组装好的 Agent
    private final DiagnosisAgent diagnosisAgent;

    // @PostMapping：只接收 POST 请求；@RequestBody：把请求里的 JSON 转成 DiagnoseRequest 对象
    @PostMapping("/api/diagnose")
    public DiagnosisResult diagnose(@RequestBody DiagnoseRequest request) {
        // 把会话编号和问题一起交给 Agent：编号决定用哪份记忆，问题是这轮要答的内容
        return diagnosisAgent.diagnose(request.getSessionId(), request.getQuestion());
    }


}