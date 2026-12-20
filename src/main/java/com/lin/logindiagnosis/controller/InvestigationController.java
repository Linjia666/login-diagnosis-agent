package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import com.lin.logindiagnosis.context.RequestContext;
import com.lin.logindiagnosis.task.TaskCollaborationService;
import com.lin.logindiagnosis.task.TaskExecutor;
import com.lin.logindiagnosis.task.TaskService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

// 排查任务入口：提单（创建任务+生成计划）、执行任务、查任务详情、4b 工单协作（认领/转派/备注/筛选）
// 与 /api/diagnose 的区别：那个是问一句答一句，这个是开一张工单、走完整闭环
// 权限：查询只读 OBSERVER+；建单/执行/resume/认领/转派/加备注 为 OPERATOR+ 并记审计
// 4b 起所有任务返回统一经 TaskCollaborationService 出口：可信度标注 + SLA 字段 + 角色脱敏 + SENSITIVE_VIEW 审计
@RestController
@RequestMapping("/api/tasks")
@RequiredArgsConstructor
public class InvestigationController {

    private final TaskService taskService;
    private final TaskExecutor taskExecutor;
    private final TaskCollaborationService taskCollaborationService;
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
            return presentResult(result);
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
            return presentResult(result);
        } catch (RuntimeException e) {
            auditService.recordCurrent("TASK_EXECUTE", "TASK", String.valueOf(id),
                    AuditService.detail("error", e.getClass().getSimpleName()), false);
            throw e;
        }
    }

    // 查任务详情：任务走到哪一步、每步证据是什么，都从这里看；OBSERVER+
    // 4b：后端统一脱敏（OBSERVER 看掩码版，OPERATOR+ 原文/secret 类仍打码）+ 可信度标注 + SLA；OPERATOR+ 命中敏感记 SENSITIVE_VIEW
    @GetMapping("/{id}")
    @RequireRole(ConsoleRole.OBSERVER)
    public Map<String, Object> detail(@PathVariable long id) {
        return taskCollaborationService.loadTaskDetail(id, true);
    }

    // 认领：OPERATOR+；无负责人认领给自己，负责人是自己幂等，负责人是他人时 OPERATOR 409 / ADMIN 强制覆盖（审计注明）
    @PostMapping("/{id}/claim")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> claim(@PathVariable long id) {
        return taskCollaborationService.claim(id);
    }

    // 转派：OPERATOR+；body {assignee, reason}，reason 必填，目标须为启用 OPERATOR/ADMIN；写 ASSIGN 审计
    @PostMapping("/{id}/assign")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> assign(@PathVariable long id, @RequestBody AssignTaskRequest request) {
        return taskCollaborationService.assign(id,
                request == null ? null : request.getAssignee(),
                request == null ? null : request.getReason());
    }

    // 备注列表：OBSERVER+；按 id 升序，content 按查看者角色脱敏
    @GetMapping("/{id}/notes")
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> listNotes(@PathVariable long id) {
        return taskCollaborationService.listNotes(id);
    }

    // 添加备注：OPERATOR+；content 1..1000 字；写 TASK_NOTE_ADD 审计（只记 note_id 与长度）
    @PostMapping("/{id}/notes")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> addNote(@PathVariable long id, @RequestBody AddNoteRequest request) {
        return taskCollaborationService.addNote(id, request == null ? null : request.getContent());
    }

    // 转派候选人：OPERATOR+；返回启用状态 OPERATOR/ADMIN 的 username/role（不查密码哈希），供转派弹窗下拉
    @GetMapping("/assignees")
    @RequireRole(ConsoleRole.OPERATOR)
    public List<Map<String, Object>> assignees() {
        return taskCollaborationService.listAssignees();
    }

    // 提单请求体：排查对象和问题原文必填，提单人可选
    @Data
    public static class CreateTaskRequest {
        private String userId;
        private String targetUsername;
        private String problem;
    }

    // 转派请求体：目标负责人与理由均必填（服务层校验 reason 非空、目标为启用 OPERATOR/ADMIN）
    @Data
    public static class AssignTaskRequest {
        private String assignee;
        private String reason;
    }

    // 备注请求体：正文 1..1000 字（服务层校验）
    @Data
    public static class AddNoteRequest {
        private String content;
    }

    // 恢复：人工在登录系统侧处理完后回执，触发复查验收和收尾；OPERATOR+
    @PostMapping("/{id}/resume")
    @RequireRole(ConsoleRole.OPERATOR)
    public Map<String, Object> resume(@PathVariable long id) {
        try {
            Map<String, Object> result = taskExecutor.resume(id);
            auditService.recordCurrent("TASK_RESUME", "TASK", String.valueOf(id),
                    AuditService.detail("status", result == null ? null : result.get("status")), true);
            return presentResult(result);
        } catch (RuntimeException e) {
            auditService.recordCurrent("TASK_RESUME", "TASK", String.valueOf(id),
                    AuditService.detail("error", e.getClass().getSimpleName()), false);
            throw e;
        }
    }

    // 列表：工作台按用户/状态/负责人/等待人工筛选，只回主表行（含 assignee/assigned_at/waiting_seconds/sla_level）；OBSERVER+
    @GetMapping
    @RequireRole(ConsoleRole.OBSERVER)
    public List<Map<String, Object>> list(@RequestParam(required = false) String userId,
                                          @RequestParam(required = false) String status,
                                          @RequestParam(required = false) String assignee,
                                          @RequestParam(name = "only_waiting", required = false, defaultValue = "false") boolean onlyWaiting) {
        return taskCollaborationService.listTasks(userId, status, assignee, onlyWaiting);
    }

    // 建单/执行/resume 的内部返回值与详情同构：统一转成协作服务产出的“脱敏 + 标注 + SLA”口径
    private Map<String, Object> presentResult(Map<String, Object> rawResult) {
        if (rawResult != null && rawResult.get("id") instanceof Number id) {
            return taskCollaborationService.loadTaskDetail(id.longValue(), true);
        }
        return rawResult;
    }
}
