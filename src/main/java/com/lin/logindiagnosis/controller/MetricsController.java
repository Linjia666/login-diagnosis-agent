package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.service.MetricsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// 五期运行质量监控接口：所有指标来自后端 SQL 真实统计，前端不估算；OBSERVER+ 可看
// range=24h|7d|all，非法值由 MetricsService 抛 400 INVALID_RANGE（ConsoleExceptionAdvice 统一响应）
@RestController
@RequestMapping("/api/metrics")
@RequiredArgsConstructor
public class MetricsController {

    private final MetricsService metricsService;

    @GetMapping("/overview")
    @RequireRole(ConsoleRole.OBSERVER)
    public Map<String, Object> overview(@RequestParam(required = false, defaultValue = "24h") String range) {
        return metricsService.overview(range);
    }
}
