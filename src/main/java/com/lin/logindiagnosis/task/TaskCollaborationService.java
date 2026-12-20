package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.console.ConsoleBizException;
import com.lin.logindiagnosis.console.ConsoleContext;
import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.SensitiveDataSanitizer;
import com.lin.logindiagnosis.mapper.ConsoleMapper;
import com.lin.logindiagnosis.mapper.InvestigationTaskMapper;
import com.lin.logindiagnosis.mapper.TaskNoteMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// 4b 工单协作服务：认领/转派/备注/看板筛选/SLA 字段 + 证据可信度标注 + 响应脱敏 + SENSITIVE_VIEW 审计节流
// 所有写操作成功与业务失败均写审计；脱敏与可信度都在后端出口完成，前端只负责展示
@Service
public class TaskCollaborationService {

    // 列表筛选哨兵：assignee=unassigned（服务层解析，SQL 里按 IS NULL OR '' 匹配）
    private static final String ASSIGNEE_UNASSIGNED = "__UNASSIGNED__";
    // 备注长度上限（与 task_note.content VARCHAR(1000) 一致）
    private static final int MAX_NOTE_LENGTH = 1000;
    // SENSITIVE_VIEW 节流窗口：同一 (操作人, 任务) 10 分钟内最多记 1 条，避免详情 2 秒轮询刷爆审计
    private static final long SENSITIVE_VIEW_THROTTLE_MS = 10 * 60 * 1000L;

    private final InvestigationTaskMapper taskMapper;
    private final TaskNoteMapper taskNoteMapper;
    private final ConsoleMapper consoleMapper;
    private final TaskService taskService;
    private final EvidenceCredibilityService credibilityService;
    private final TaskSlaPolicy slaPolicy;
    private final SensitiveDataSanitizer sanitizer;
    private final AuditService auditService;

    // 节流状态：key = operator#taskId，value = 上次记审计的毫秒时间戳（单实例内存，重启归零）
    private final ConcurrentHashMap<String, Long> sensitiveViewSeen = new ConcurrentHashMap<>();

    public TaskCollaborationService(InvestigationTaskMapper taskMapper,
                                    TaskNoteMapper taskNoteMapper,
                                    ConsoleMapper consoleMapper,
                                    TaskService taskService,
                                    EvidenceCredibilityService credibilityService,
                                    TaskSlaPolicy slaPolicy,
                                    SensitiveDataSanitizer sanitizer,
                                    AuditService auditService) {
        this.taskMapper = taskMapper;
        this.taskNoteMapper = taskNoteMapper;
        this.consoleMapper = consoleMapper;
        this.taskService = taskService;
        this.credibilityService = credibilityService;
        this.slaPolicy = slaPolicy;
        this.sanitizer = sanitizer;
        this.auditService = auditService;
    }

    // 任务列表：userId/status 原筛选保留，新增 assignee（me/unassigned/具体用户名）与 only_waiting
    public List<Map<String, Object>> listTasks(String userId, String status, String assignee, boolean onlyWaiting) {
        ConsoleRole role = ConsoleContext.roleOrNull();
        String resolvedAssignee = resolveAssigneeFilter(assignee);
        List<Map<String, Object>> rows = taskMapper.listTasksFiltered(userId, status, resolvedAssignee, onlyWaiting);
        List<Map<String, Object>> result = new ArrayList<>(rows == null ? 0 : rows.size());
        if (rows == null) {
            return result;
        }
        for (Map<String, Object> row : rows) {
            // SLA 标签：后端按 waiting_seconds 与阈值算；非 WAITING_HUMAN（waiting_seconds 为空）为 null
            row.put("sla_level", slaPolicy.levelFor(asLong(row.get("waiting_seconds"))));
            SensitiveDataSanitizer.Context ctx = sanitizer.newContext(role);
            Object clean = sanitizer.sanitizeWith(row, ctx);
            if (clean instanceof Map<?, ?> cleanMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) cleanMap;
                result.add(typed);
            }
        }
        return result;
    }

    // 读取任务详情：可信度标注（脱敏前）→ 脱敏 + 每步 redacted 标记 → OPERATOR+ 命中敏感且过窗则记 SENSITIVE_VIEW
    public Map<String, Object> loadTaskDetail(long taskId, boolean auditSensitiveView) {
        if (taskMapper.selectById(taskId) == null) {
            throw new ConsoleBizException(404, "TASK_NOT_FOUND", "任务不存在：" + taskId);
        }
        Map<String, Object> raw = taskService.getTaskDetail(taskId);
        ConsoleRole role = ConsoleContext.roleOrNull();

        // 1) 可信度标注必须在脱敏前做（判定用的是证据原文）
        Object stepsObj = raw.get("steps");
        if (stepsObj instanceof List<?> rawSteps) {
            List<Map<String, Object>> stepMaps = new ArrayList<>(rawSteps.size());
            for (Object item : rawSteps) {
                if (item instanceof Map<?, ?> m) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> typed = (Map<String, Object>) m;
                    stepMaps.add(typed);
                }
            }
            Object toolCallsObj = raw.get("tool_calls");
            List<Map<String, Object>> toolCallMaps = new ArrayList<>();
            if (toolCallsObj instanceof List<?> rawCalls) {
                for (Object item : rawCalls) {
                    if (item instanceof Map<?, ?> m) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typed = (Map<String, Object>) m;
                        toolCallMaps.add(typed);
                    }
                }
            }
            credibilityService.annotate(asString(raw.get("plan_source")), stepMaps, toolCallMaps);
        }

        // 2) SLA 等级
        raw.put("sla_level", slaPolicy.levelFor(asLong(raw.get("waiting_seconds"))));

        // 3) 脱敏：steps 单独用子上下文，便于打出每步 redacted 标记；其余字段并入总上下文
        SensitiveDataSanitizer.Context totalCtx = sanitizer.newContext(role);
        Map<String, Object> cleanDetail = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if ("steps".equals(key) && value instanceof List<?> rawSteps) {
                List<Object> cleanSteps = new ArrayList<>(rawSteps.size());
                for (Object item : rawSteps) {
                    if (item instanceof Map<?, ?> stepMap) {
                        SensitiveDataSanitizer.Context stepCtx = sanitizer.newContext(role);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typedStep = (Map<String, Object>) stepMap;
                        Object cleanStep = sanitizer.sanitizeWith(typedStep, stepCtx);
                        if (cleanStep instanceof Map<?, ?> cleanStepMap) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> typedClean = (Map<String, Object>) cleanStepMap;
                            typedClean.put("redacted", stepCtx.isReplaced());
                            cleanSteps.add(typedClean);
                        }
                        totalCtx.merge(stepCtx);
                    } else {
                        cleanSteps.add(sanitizer.sanitizeWith(item, totalCtx));
                    }
                }
                cleanDetail.put(key, cleanSteps);
            } else {
                cleanDetail.put(key, sanitizer.sanitizeWith(value, totalCtx));
            }
        }

        // 4) 脱敏访问审计：仅 OPERATOR+ 查看含敏感字段的任务详情时记，10 分钟节流
        if (auditSensitiveView && role != null && role.atLeast(ConsoleRole.OPERATOR)
                && !totalCtx.hitTypes().isEmpty()) {
            auditSensitiveView(taskId, role, totalCtx.hitTypes());
        }
        return cleanDetail;
    }

    // 认领：无负责人 → 认领给自己；负责人是自己 → 幂等；负责人是他人 → OPERATOR 409，ADMIN 强制覆盖并审计注明
    public Map<String, Object> claim(long taskId) {
        ConsoleContext.Principal principal = requirePrincipal();
        ConsoleRole role = principal.role();
        String username = principal.username();
        Map<String, Object> task = taskMapper.selectById(taskId);
        if (task == null) {
            auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", username, "reason", "TASK_NOT_FOUND"), false);
            throw new ConsoleBizException(404, "TASK_NOT_FOUND", "任务不存在：" + taskId);
        }
        String previous = normalizeAssignee(task.get("assignee"));
        if (previous == null) {
            // 条件更新防并发抢单：0 行说明查询与更新之间被他人抢先认领
            int updated = taskMapper.claimIfUnassigned(taskId, username);
            if (updated == 0) {
                // 审查修复：只查一次并判空，避免两次 selectById 之间任务被删导致 NPE
                Map<String, Object> racedTask = taskMapper.selectById(taskId);
                String raced = racedTask == null ? null : normalizeAssignee(racedTask.get("assignee"));
                auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                        AuditService.detail("assignee", username, "previous_assignee", raced,
                                "reason", "ASSIGNEE_CONFLICT"), false);
                throw new ConsoleBizException(409, "ASSIGNEE_CONFLICT",
                        "任务已被 " + (raced == null ? "他人" : raced) + " 认领");
            }
            auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", username, "previous_assignee", null,
                            "forced", false, "idempotent", false), true);
        } else if (previous.equals(username)) {
            // 幂等：不重复写 assigned_at，只留一条成功审计
            auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", username, "previous_assignee", previous,
                            "forced", false, "idempotent", true), true);
        } else if (role == ConsoleRole.ADMIN) {
            taskMapper.updateAssignee(taskId, username);
            auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", username, "previous_assignee", previous,
                            "forced", true, "idempotent", false), true);
        } else {
            auditService.recordCurrent("CLAIM", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", username, "previous_assignee", previous,
                            "reason", "ASSIGNEE_CONFLICT"), false);
            throw new ConsoleBizException(409, "ASSIGNEE_CONFLICT",
                    "任务已被 " + previous + " 认领；OPERATOR 不可强制覆盖，ADMIN 可强制认领或走转派");
        }
        return loadTaskDetail(taskId, true);
    }

    // 转派：reason 必填；目标须为启用状态 OPERATOR/ADMIN 的 sys_user；写审计 ASSIGN（含理由与前后负责人）
    public Map<String, Object> assign(long taskId, String assignee, String reason) {
        ConsoleContext.Principal principal = requirePrincipal();
        String targetUsername = assignee == null ? "" : assignee.trim();
        String reasonText = reason == null ? "" : reason.trim();
        if (reasonText.isEmpty()) {
            auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", targetUsername, "reason", "REASON_REQUIRED"), false);
            throw new ConsoleBizException(400, "REASON_REQUIRED", "转派理由必填");
        }
        // 审查修复：后端补 200 字上限，与前端转派弹窗 maxlength=200 对齐，避免绕过前端写入超长理由
        if (reasonText.length() > 200) {
            auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", targetUsername, "reason", "REASON_TOO_LONG"), false);
            throw new ConsoleBizException(400, "REASON_TOO_LONG", "转派理由不能超过 200 字");
        }
        if (targetUsername.isEmpty()) {
            auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", null, "reason", "INVALID_ASSIGNEE"), false);
            throw new ConsoleBizException(400, "INVALID_ASSIGNEE", "目标负责人不能为空");
        }
        Map<String, Object> task = taskMapper.selectById(taskId);
        if (task == null) {
            auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", targetUsername, "reason", "TASK_NOT_FOUND"), false);
            throw new ConsoleBizException(404, "TASK_NOT_FOUND", "任务不存在：" + taskId);
        }
        Map<String, Object> targetUser = consoleMapper.selectUserByUsername(targetUsername);
        if (!isAssignable(targetUser)) {
            auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                    AuditService.detail("assignee", targetUsername, "reason", "INVALID_ASSIGNEE"), false);
            throw new ConsoleBizException(400, "INVALID_ASSIGNEE",
                    "目标用户须为启用状态的 OPERATOR 或 ADMIN：" + targetUsername);
        }
        String canonical = String.valueOf(targetUser.get("username"));
        String previous = normalizeAssignee(task.get("assignee"));
        taskMapper.updateAssignee(taskId, canonical);
        // 审计理由先按最严格口径脱敏再落库（避免理由里夹带密码/token/手机号等原文）
        String safeReason = sanitizer.sanitizeText(reasonText, ConsoleRole.OBSERVER);
        auditService.recordCurrent("ASSIGN", "TASK", String.valueOf(taskId),
                AuditService.detail("assignee", canonical, "previous_assignee", previous,
                        "reason", safeReason, "operator", principal.username()), true);
        return loadTaskDetail(taskId, true);
    }

    // 备注列表：按 id 升序；content 按查看者角色脱敏（OBSERVER 看掩码版，OPERATOR+ 原文）
    public List<Map<String, Object>> listNotes(long taskId) {
        if (taskMapper.selectById(taskId) == null) {
            throw new ConsoleBizException(404, "TASK_NOT_FOUND", "任务不存在：" + taskId);
        }
        ConsoleRole role = ConsoleContext.roleOrNull();
        List<Map<String, Object>> notes = taskNoteMapper.selectByTaskId(taskId);
        List<Map<String, Object>> result = new ArrayList<>();
        if (notes == null) {
            return result;
        }
        for (Map<String, Object> note : notes) {
            SensitiveDataSanitizer.Context ctx = sanitizer.newContext(role);
            Object clean = sanitizer.sanitizeWith(note, ctx);
            if (clean instanceof Map<?, ?> cleanMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) cleanMap;
                result.add(typed);
            }
        }
        return result;
    }

    // 添加备注：trim 后 1..1000 字；审计只记 note_id 与长度，不落正文
    public Map<String, Object> addNote(long taskId, String content) {
        ConsoleContext.Principal principal = requirePrincipal();
        String text = content == null ? "" : content.trim();
        if (text.isEmpty() || text.length() > MAX_NOTE_LENGTH) {
            auditService.recordCurrent("TASK_NOTE_ADD", "TASK", String.valueOf(taskId),
                    AuditService.detail("reason", "NOTE_INVALID", "content_length", text.length()), false);
            throw new ConsoleBizException(400, "NOTE_INVALID", "备注内容需为 1–1000 字");
        }
        if (taskMapper.selectById(taskId) == null) {
            auditService.recordCurrent("TASK_NOTE_ADD", "TASK", String.valueOf(taskId),
                    AuditService.detail("reason", "TASK_NOT_FOUND"), false);
            throw new ConsoleBizException(404, "TASK_NOT_FOUND", "任务不存在：" + taskId);
        }
        Map<String, Object> param = new HashMap<>();
        param.put("taskId", taskId);
        param.put("author", principal.username());
        param.put("content", text);
        taskNoteMapper.insertNote(param);
        long noteId = ((Number) param.get("id")).longValue();
        auditService.recordCurrent("TASK_NOTE_ADD", "TASK", String.valueOf(taskId),
                AuditService.detail("note_id", noteId, "author", principal.username(),
                        "content_length", text.length()), true);

        ConsoleRole role = principal.role();
        Map<String, Object> created = null;
        List<Map<String, Object>> notes = taskNoteMapper.selectByTaskId(taskId);
        if (notes != null) {
            for (Map<String, Object> note : notes) {
                if (note.get("id") instanceof Number n && n.longValue() == noteId) {
                    created = note;
                    break;
                }
            }
        }
        if (created == null) {
            created = new LinkedHashMap<>();
            created.put("id", noteId);
            created.put("task_id", taskId);
            created.put("author", principal.username());
            created.put("content", text);
            created.put("created_at", null);
        }
        SensitiveDataSanitizer.Context ctx = sanitizer.newContext(role);
        Object clean = sanitizer.sanitizeWith(created, ctx);
        if (clean instanceof Map<?, ?> cleanMap) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) cleanMap;
            return typed;
        }
        return created;
    }

    // 转派候选人列表：启用状态的 OPERATOR/ADMIN（仅 username/role）
    public List<Map<String, Object>> listAssignees() {
        List<Map<String, Object>> users = consoleMapper.selectAssignableUsers();
        return users == null ? new ArrayList<>() : users;
    }

    // 解析 assignee 筛选参数：me → 当前登录用户名；unassigned → 哨兵；其余按用户名精确匹配
    private String resolveAssigneeFilter(String assignee) {
        if (assignee == null || assignee.isBlank()) {
            return null;
        }
        String value = assignee.trim();
        if ("unassigned".equalsIgnoreCase(value)) {
            return ASSIGNEE_UNASSIGNED;
        }
        if ("me".equalsIgnoreCase(value)) {
            ConsoleContext.Principal principal = ConsoleContext.current();
            if (principal == null) {
                throw new ConsoleBizException(401, "CONSOLE_UNAUTHORIZED", "未登录或登录已过期");
            }
            return principal.username();
        }
        return value;
    }

    // SENSITIVE_VIEW 审计：同一 (操作人, 任务) 10 分钟节流；detail 只记命中类型，不记原文
    private void auditSensitiveView(long taskId, ConsoleRole role, Set<String> hitTypes) {
        String operator = ConsoleContext.usernameOr("anonymous");
        String key = operator + "#" + taskId;
        long now = System.currentTimeMillis();
        synchronized (sensitiveViewSeen) {
            Long last = sensitiveViewSeen.get(key);
            if (last != null && now - last < SENSITIVE_VIEW_THROTTLE_MS) {
                return;
            }
            sensitiveViewSeen.put(key, now);
        }
        auditService.recordCurrent("SENSITIVE_VIEW", "TASK", String.valueOf(taskId),
                AuditService.detail("role", role.name(), "hit_types", new ArrayList<>(hitTypes),
                        "source", "TASK_DETAIL"), true);
    }

    private ConsoleContext.Principal requirePrincipal() {
        ConsoleContext.Principal principal = ConsoleContext.current();
        if (principal == null) {
            throw new ConsoleBizException(401, "CONSOLE_UNAUTHORIZED", "未登录或登录已过期");
        }
        return principal;
    }

    // 目标用户可被转派：存在、启用、角色为 OPERATOR 或 ADMIN
    private boolean isAssignable(Map<String, Object> user) {
        if (user == null) {
            return false;
        }
        if (!asBoolean(user.get("enabled"))) {
            return false;
        }
        String role = asString(user.get("role"));
        return ConsoleRole.OPERATOR.name().equals(role) || ConsoleRole.ADMIN.name().equals(role);
    }

    private String normalizeAssignee(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private boolean asBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() != 0;
        }
        if (value == null) {
            return false;
        }
        String text = String.valueOf(value);
        return "1".equals(text) || "true".equalsIgnoreCase(text);
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private Long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return null;
    }
}
