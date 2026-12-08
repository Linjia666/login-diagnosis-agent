package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.agent.InvestigationPlanner;
import com.lin.logindiagnosis.mapper.InvestigationStepMapper;
import com.lin.logindiagnosis.mapper.InvestigationTaskMapper;
import com.lin.logindiagnosis.mapper.ToolAuditMapper;
import com.lin.logindiagnosis.model.InvestigationPlan;
import com.lin.logindiagnosis.model.PlannedStep;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.stereotype.Service;
import com.lin.logindiagnosis.playbook.PlaybookMatch;
import com.lin.logindiagnosis.playbook.PlaybookSelector;
import java.util.HashMap;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 排查任务服务：负责任务的创建和计划落库（执行循环在下一步）
// 设计原则：流程归代码、判断归模型——建任务、存步骤、推进状态是确定流程，代码写死；
// 只有计划内容是判断，交给模型生成
// 数据访问经三个 Mapper（SQL 全在 resources/mapper 下），流程与迁移前逐字一致
@Service
public class TaskService {
    private final InvestigationTaskMapper taskMapper;
    private final InvestigationStepMapper stepMapper;
    private final ToolAuditMapper toolAuditMapper;
    private final InvestigationPlanner planner;
    private final PlaybookSelector playbookSelector;


    public TaskService(InvestigationTaskMapper taskMapper, InvestigationStepMapper stepMapper,
                       ToolAuditMapper toolAuditMapper, ChatModel chatModel, PlaybookSelector playbookSelector) {
        this.taskMapper = taskMapper;
        this.stepMapper = stepMapper;
        this.toolAuditMapper = toolAuditMapper;
        this.planner = AiServices.create(InvestigationPlanner.class, chatModel);
        this.playbookSelector = playbookSelector;
    }


    // 创建任务并生成计划：建任务行 → 让模型定计划 → 计划逐步落库 → 状态推进到 INVESTIGATING
    public Map<String, Object> createTaskWithPlan(String userId, String targetUsername, String problem) {
        // 1）先落任务行，拿到自增任务号（主键由 useGeneratedKeys 回填到入参 Map）
        Map<String, Object> taskParam = new HashMap<>();
        taskParam.put("userId", userId);
        taskParam.put("targetUsername", targetUsername);
        taskParam.put("problem", problem);
        taskMapper.insertTask(taskParam);
        long taskId = ((Number) taskParam.get("id")).longValue();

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
        taskMapper.updatePlanSource(planSource, taskId);

        // 3）计划逐步落库：序号从 1 开始，全部 PENDING 等执行
        int seq = 1;
        for (PlannedStep step : plan.getSteps()) {
            stepMapper.insertPendingStep(taskId, seq++, step.getAction(), step.getToolName(), step.getExpected());
        }

        // 4）计划就绪，状态推进到 INVESTIGATING（执行循环下一步来接）
        updateStatus(taskId, "INVESTIGATING");
        return getTaskDetail(taskId);
    }

    // 查任务详情：主表一行 + 步骤全部行，拼成一个结构返回
    public Map<String, Object> getTaskDetail(long taskId) {
        Map<String, Object> task = taskMapper.selectById(taskId);
        List<Map<String, Object>> steps = stepMapper.selectByTaskId(taskId);
        Map<String, Object> detail = new LinkedHashMap<>(task);
        detail.put("steps", steps);
        List<Map<String, Object>> audits = toolAuditMapper.selectByTaskId(taskId);
        detail.put("tool_calls", audits);
        return detail;
    }

    // 更新任务状态：状态机每推进一步都走这里，状态变更只有一个入口
    public void updateStatus(long taskId, String status) {
        taskMapper.updateStatus(status, taskId);
    }
    // 查任务列表：工作台视图，只要主表行、不要步骤明细（明细走详情接口）
    // 用户和状态都是可选过滤：传了才拼进 WHERE，都不传就是查全部
    // 按 id 倒序——最新提的单排最前面，符合工作台翻单的习惯
    public List<Map<String, Object>> listTasks(String userId, String status) {
        return taskMapper.listTasks(userId, status);
    }
}
