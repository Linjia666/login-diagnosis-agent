package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.task.TaskExecutor;
import com.lin.logindiagnosis.task.TaskService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

// 排查任务入口：提单（创建任务+生成计划）、执行任务、查任务详情
// 与 /api/diagnose 的区别：那个是问一句答一句，这个是开一张工单、走完整闭环
// 权限：查询只读 OBSERVER+；建单/执行/resume 为 OPERATOR+ 并记审计
@RestController
@RequestMapping("/api/tasks")
@RequiredArgsConstructor
public class InvestigationController {

    private final TaskService taskService;
    private final TaskExecutor taskExecutor;
    private final AuditService auditService;

    // 提单：创建任务并当场生成计划落库，返回任务详情（含全部步骤）；OPERATOR+
    @PostMapping
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> create(@RequestBody CreateTaskRequest request) {
        // 提单人身份：没传走默认用户，和其他入口保持一致
        String userId = (request.getUserId() == null || request.getUserId().isBlank())
                ? RequestContext.DEFAULT_USER_ID : request.getUserId();
        try {
            Map<String, Object> result = taskService.createTaskWithPlan(userId, request.getTargetUsername(), request.getProblem());
            String taskId = result == null || result.get("id") == null ? null : String.valueOf(result.get("id"));
            auditService.recordCurrent("TASK_CREATE", "TASK", taskId,
                    AuditService.detail("target_username", request.getTargetUsername(), "user_id", userId,
                            "plan_source", result == null ? null : result.get("plan_source")), true);
            return result;
        } catch (RuntimeException e) {
            auditService.recordCurrent("TASK_CREATE", "TASK", null,
                    AuditService.detail("target_username", request.getTargetUsername(), "user_id", userId,
                            "error", e.getClass().getSimpleName()), false);
            throw e;
        }
    }

    // 执行：让任务按计划自己跑，跑到人工步会停下来挂起；OPERATOR+
    @PostMapping("/{id}/execute")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> execute(@PathVariable long id) {
        try {
            Map<String, Object> result = taskExecutor.execute(id);
            auditService.recordCurrent("TASK_EXECUTE", "TASK", String.valueOf(id),
                    AuditService.detail("status", result == null ? null : result.get("status")), true);
            return result;
        } catch (RuntimeException e) {
            auditService.recordCurrent("TASK_EXECUTE", "TASK", String.valueOf(id),
                    AuditService.detail("error", e.getClass().getSimpleName()), false);
            throw e;
        }
    }

    // 查任务详情：任务走到哪一步、每步证据是什么，都从这里看；OBSERVER+
    @GetMapping("/{id}")
    @RequireRole(ConsoleRole.OBSERVER)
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

    // 恢复：人工在登录系统侧处理完后回执，触发复查验收和收尾；OPERATOR+
    @PostMapping("/{id}/resume")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> resume(@PathVariable long id) {
        try {
            Map<String, Object> result = taskExecutor.resume(id);
            auditService.recordCurrent("TASK_RESUME", "TASK", String.valueOf(id),
                    AuditService.detail("status", result == null ? null : result.get("status")), true);
            return result;
        } catch (RuntimeException e) {
            auditService.recordCurrent("TASK_RESUME", "TASK", String.valueOf(id),
                    AuditService.detail("error", e.getClass().getSimpleName()), false);
            throw e;
        }
    }

    // 列表：工作台按用户/状态翻任务，只回主表行；要看某单的证据链走详情接口；OBSERVER+
    @GetMapping
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> list(@RequestParam(required = false) String userId,
                                          @RequestParam(required = false) String status) {
        return taskService.listTasks(userId, status);
    }
}