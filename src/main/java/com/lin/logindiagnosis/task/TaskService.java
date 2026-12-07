package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.agent.InvestigationPlanner;
import com.lin.logindiagnosis.model.InvestigationPlan;
import com.lin.logindiagnosis.model.PlannedStep;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import com.lin.logindiagnosis.playbook.PlaybookMatch;
import com.lin.logindiagnosis.playbook.PlaybookSelector;
import java.util.Optional;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 排查任务服务：负责任务的创建和计划落库（执行循环在下一步）
// 设计原则：流程归代码、判断归模型——建任务、存步骤、推进状态是确定流程，代码写死；
// 只有计划内容是判断，交给模型生成
@Service
public class TaskService {
    private final JdbcTemplate jdbcTemplate;
    private final InvestigationPlanner planner;
    private final PlaybookSelector playbookSelector;


    public TaskService(JdbcTemplate jdbcTemplate, ChatModel chatModel, PlaybookSelector playbookSelector) {
        this.jdbcTemplate = jdbcTemplate;
        this.planner = AiServices.create(InvestigationPlanner.class, chatModel);
        this.playbookSelector = playbookSelector;
    }


    // 创建任务并生成计划：建任务行 → 让模型定计划 → 计划逐步落库 → 状态推进到 INVESTIGATING
    public Map<String, Object> createTaskWithPlan(String userId, String targetUsername, String problem) {
        // 1）先落任务行，拿到自增任务号
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO investigation_task (user_id, target_username, problem, status) VALUES (?, ?, ?, 'CREATED')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, userId);
            ps.setString(2, targetUsername);
            ps.setString(3, problem);
            return ps;
        }, keyHolder);
        long taskId = keyHolder.getKey().longValue();

        // 2）状态推进到 PLANNING，先选剧本：证据初筛命中就用剧本计划（零模型调用），
// 没命中才回退到计划员自由计划；计划来源随手落库，事后可追溯
        updateStatus(taskId, "PLANNING");
        Optional<PlaybookMatch> match = playbookSelector.select(targetUsername);
        InvestigationPlan plan;
        String planSource;
        if (match.isPresent()) {
            plan = match.get().plan();
            planSource = "PLAYBOOK:" + match.get().playbookId();
        } else {
            plan = planner.plan(problem, targetUsername);
            planSource = "LLM_FREE";
        }
        jdbcTemplate.update("UPDATE investigation_task SET plan_source = ? WHERE id = ?", planSource, taskId);

        // 3）计划逐步落库：序号从 1 开始，全部 PENDING 等执行
        int seq = 1;
        for (PlannedStep step : plan.getSteps()) {
            jdbcTemplate.update(
                    "INSERT INTO investigation_step (task_id, seq, action, tool_name, expected, status) VALUES (?, ?, ?, ?, ?, 'PENDING')",
                    taskId, seq++, step.getAction(), step.getToolName(), step.getExpected());
        }

        // 4）计划就绪，状态推进到 INVESTIGATING（执行循环下一步来接）
        updateStatus(taskId, "INVESTIGATING");
        return getTaskDetail(taskId);
    }

    // 查任务详情：主表一行 + 步骤全部行，拼成一个结构返回
    public Map<String, Object> getTaskDetail(long taskId) {
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT * FROM investigation_task WHERE id = ?", taskId);
        List<Map<String, Object>> steps = jdbcTemplate.queryForList(
                "SELECT * FROM investigation_step WHERE task_id = ? ORDER BY seq", taskId);
        Map<String, Object> detail = new LinkedHashMap<>(task);
        detail.put("steps", steps);
        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT * FROM tool_audit WHERE task_id = ? ORDER BY id", taskId);
        detail.put("tool_calls", audits);
        return detail;
    }

    // 更新任务状态：状态机每推进一步都走这里，状态变更只有一个入口
    public void updateStatus(long taskId, String status) {
        jdbcTemplate.update("UPDATE investigation_task SET status = ? WHERE id = ?", status, taskId);
    }
    // 查任务列表：工作台视图，只要主表行、不要步骤明细（明细走详情接口）
    // 用户和状态都是可选过滤：传了才拼进 WHERE，都不传就是查全部
    // 按 id 倒序——最新提的单排最前面，符合工作台翻单的习惯
    public List<Map<String, Object>> listTasks(String userId, String status) {
        StringBuilder sql = new StringBuilder("SELECT * FROM investigation_task WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (userId != null && !userId.isBlank()) {
            sql.append(" AND user_id = ?");
            params.add(userId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY id DESC");
        return jdbcTemplate.queryForList(sql.toString(), params.toArray());
    }
}