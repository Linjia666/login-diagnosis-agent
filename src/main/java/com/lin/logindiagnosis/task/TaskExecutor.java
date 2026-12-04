package com.lin.logindiagnosis.task;
import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.agent.StepJudge;
import com.lin.logindiagnosis.model.StepJudgment;
import com.lin.logindiagnosis.tool.AccountTool;
import com.lin.logindiagnosis.tool.LoginLogTool;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

// 任务执行器：按计划逐步执行排查任务，这就是整个闭环的循环本体
// 循环是纯代码（取步→执行→存证→判断→决定继续/暂停/收尾），模型只在“步后判断”处介入一次
// 遇到人工步就停下等回执——Agent 只读，动手的事留给人，这条边界在这里落地
@Service

public class TaskExecutor {


    private final JdbcTemplate jdbcTemplate;
    private final TaskService taskService;
    private final AccountTool accountTool;
    private final LoginLogTool loginLogTool;
    private final HandbookAgent handbookAgent;
    private final StepJudge stepJudge;

    // 裁判和计划员一样，用注入的 ChatModel 现场组装
    public TaskExecutor(JdbcTemplate jdbcTemplate, TaskService taskService,
                        AccountTool accountTool, LoginLogTool loginLogTool,
                        HandbookAgent handbookAgent, ChatModel chatModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.taskService = taskService;
        this.accountTool = accountTool;
        this.loginLogTool = loginLogTool;
        this.handbookAgent = handbookAgent;
        this.stepJudge = AiServices.create(StepJudge.class, chatModel);
    }

    // 执行一个任务：从第一个 PENDING 步开始，一步步往下跑，直到跑完、被裁判叫停、或撞上人工步
    public Map<String, Object> execute(long taskId) {
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT * FROM investigation_task WHERE id = ?", taskId);
        String target = (String) task.get("target_username");
        List<Map<String, Object>> steps = jdbcTemplate.queryForList(
                "SELECT * FROM investigation_step WHERE task_id = ? AND status = 'PENDING' ORDER BY seq", taskId);

        // 已完成步的判断摘要：给手册步当背景，让它查得更准
        StringBuilder digest = new StringBuilder();

        // 裁判叫停标记：一旦置位，后续工具步跳过，但人工步不跳——处理关口永远留给人
        boolean finishEarly = false;

        for (Map<String, Object> step : steps) {
            long stepId = ((Number) step.get("id")).longValue();
            String toolName = (String) step.get("tool_name");
            String action = (String) step.get("action");
            String expected = (String) step.get("expected");

            // 已叫停且是工具步：跳过，证据链在此收束
            if (finishEarly && !"HUMAN".equals(toolName)) {
                updateStep(stepId, "SKIPPED", null, "前序证据已使后续工具步失去意义，跳过");
                continue;
            }

            // 人工步：Agent 到此为止——步骤和任务一起挂起，等人工执行完再恢复
            if ("HUMAN".equals(toolName)) {
                updateStep(stepId, "WAITING_HUMAN", null, "等待人工在登录系统侧执行：" + action);
                taskService.updateStatus(taskId, "WAITING_HUMAN");
                return taskService.getTaskDetail(taskId);
            }

            // 工具步：按 tool_name 分发到现有的工具/专家，拿到原始证据
            String evidence = dispatch(toolName, target, action, digest.toString());

            // 步后判断：模型看证据给判断和决策，证据与判断一起落库（证据链的一环）
            StepJudgment judgment = stepJudge.judge(action, expected, evidence);
            updateStep(stepId, "DONE", evidence, judgment.getFinding());
            digest.append("第").append(step.get("seq")).append("步：").append(judgment.getFinding()).append("；");

            // 裁判叫停：只置标记，不当场扫尾——循环继续走，人工步仍会停，工具步会被跳过
            if ("FINISH_EARLY".equals(judgment.getNextAction())) {
                finishEarly = true;
            }

        }

        // 计划步全部跑完（或被叫停）：进入验收状态，结论和复查在下一步做
        taskService.updateStatus(taskId, "VERIFYING");
        return taskService.getTaskDetail(taskId);
    }

    // 工具分发：计划里的 tool_name 字符串 → 真实的工具调用，都复用现有的硬化工具
    private String dispatch(String toolName, String target, String action, String digest) {
        return switch (toolName) {
            case "queryAccount" -> accountTool.queryAccount(target);
            case "queryLoginRecords" -> loginLogTool.queryLoginRecords(target);
            // 手册步的问题 = 步骤动作 + 已收集的证据摘要，让检索带着上下文去查
            case "askHandbook" -> handbookAgent.ask(action + "（正在排查账号 " + target
                    + " 的登录失败，已确认的事实：" + digest + "）");
            default -> "未知工具：" + toolName + "（本步无证据）";
        };
    }

    // 更新一步的执行结果：状态、证据、判断一次写清
    private void updateStep(long stepId, String status, String evidence, String finding) {
        jdbcTemplate.update(
                "UPDATE investigation_step SET status = ?, evidence = ?, finding = ? WHERE id = ?",
                status, evidence, finding, stepId);
    }
}
