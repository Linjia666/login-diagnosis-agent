package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.task.TaskExecutor;
import com.lin.logindiagnosis.task.TaskService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// 排查任务入口：提单（创建任务+生成计划）、执行任务、查任务详情
// 与 /api/diagnose 的区别：那个是问一句答一句，这个是开一张工单、走完整闭环
@RestController
@RequestMapping("/api/tasks")
@RequiredArgsConstructor
public class InvestigationController {

    private final TaskService taskService;
    private final TaskExecutor taskExecutor;

    // 提单：创建任务并当场生成计划落库，返回任务详情（含全部步骤）
    @PostMapping
    public Map<String, Object> create(@RequestBody CreateTaskRequest request) {
        // 提单人身份：没传走默认用户，和其他入口保持一致
        String userId = (request.getUserId() == null || request.getUserId().isBlank())
                ? RequestContext.DEFAULT_USER_ID : request.getUserId();
        return taskService.createTaskWithPlan(userId, request.getTargetUsername(), request.getProblem());
    }

    // 执行：让任务按计划自己跑，跑到人工步会停下来挂起
    @PostMapping("/{id}/execute")
    public Map<String, Object> execute(@PathVariable long id) {
        return taskExecutor.execute(id);
    }

    // 查任务详情：任务走到哪一步、每步证据是什么，都从这里看
    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable long id) {
        return taskService.getTaskDetail(id);
    }

    // 提单请求体：排查对象和问题原文必填，提单人可选
    @Data
    public static class CreateTaskRequest {
        private String userId;
        private String targetUsername;
        private String problem;
    }

    // 恢复：人工在登录系统侧处理完后回执，触发复查验收和收尾
    @PostMapping("/{id}/resume")
    public Map<String, Object> resume(@PathVariable long id) {
        return taskExecutor.resume(id);
    }
}