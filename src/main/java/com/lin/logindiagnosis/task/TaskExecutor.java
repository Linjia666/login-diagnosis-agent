package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.agent.StepJudge;
import com.lin.logindiagnosis.agent.TaskVerifier;
import com.lin.logindiagnosis.model.StepJudgment;
import com.lin.logindiagnosis.model.VerificationResult;
import com.lin.logindiagnosis.runtime.ExecutionBudget;
import com.lin.logindiagnosis.runtime.GuardResult;
import com.lin.logindiagnosis.runtime.PolicyGuard;
import com.lin.logindiagnosis.runtime.TaskContract;
import com.lin.logindiagnosis.runtime.ToolCallContext;
import com.lin.logindiagnosis.runtime.ToolRegistry;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

// 任务执行器：按计划逐步执行排查任务，这就是整个闭环的循环本体
// 循环是纯代码（取步→过守卫→经 Registry 执行→存证→判断→决定继续/暂停/收尾），模型只在“步后判断”处介入一次
// 遇到人工步就停下等回执——Agent 只读，动手的事留给人，这条边界在这里落地
@Service
public class TaskExecutor {

    private final JdbcTemplate jdbcTemplate;
    private final TaskService taskService;
    private final ToolRegistry toolRegistry;
    private final PolicyGuard policyGuard;
    private final StepJudge stepJudge;
    private final TaskVerifier verifier;

    // 裁判和验收员都用注入的 ChatModel 现场组装；工具一律走 Registry，调用前先过 Guard
    public TaskExecutor(JdbcTemplate jdbcTemplate, TaskService taskService,
                        ToolRegistry toolRegistry, PolicyGuard policyGuard, ChatModel chatModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.taskService = taskService;
        this.toolRegistry = toolRegistry;
        this.policyGuard = policyGuard;
        this.stepJudge = AiServices.create(StepJudge.class, chatModel);
        this.verifier = AiServices.create(TaskVerifier.class, chatModel);
    }

    // 执行一个任务：一轮一步，每轮从库里取下一个 PENDING 步，直到取完、被裁判叫停、或撞上人工步
// 每轮现取而不是开局全载入：计划中途被插入/替换/重规划的步，下一轮就能被拾取（Agent Loop 的地基）
    public Map<String, Object> execute(long taskId) {
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT * FROM investigation_task WHERE id = ?", taskId);
        String target = (String) task.get("target_username");

        // 契约按开局时的计划快照立约（允许工具集以开局为准，执行期不扩）
        List<Map<String, Object>> planSnapshot = jdbcTemplate.queryForList(
                "SELECT * FROM investigation_step WHERE task_id = ? AND status = 'PENDING' ORDER BY seq", taskId);

        // 已完成步的判断摘要：给手册步当背景，让它查得更准
        StringBuilder digest = new StringBuilder();

        // 裁判叫停标记：一旦置位，后续工具步跳过，但人工步不跳——处理关口永远留给人
        boolean finishEarly = false;

        // 开跑先立约：契约从任务和计划生成，预算计数器就位，之后每步工具调用先过 Guard
        TaskContract contract = TaskContract.fromTask(task, planSnapshot);
        ExecutionBudget budget = new ExecutionBudget(contract);

        while (true) {
            // 取下一个待执行步：没有 PENDING 步了就收尾
            List<Map<String, Object>> next = jdbcTemplate.queryForList(
                    "SELECT * FROM investigation_step WHERE task_id = ? AND status = 'PENDING' ORDER BY seq LIMIT 1", taskId);
            if (next.isEmpty()) {
                break;
            }
            Map<String, Object> step = next.get(0);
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

            // 模型预算可能已在上一轮裁判后耗尽：先查，耗尽就停任务
            if (budget.modelCallsExhausted()) {
                taskService.updateStatus(taskId, "BUDGET_EXCEEDED");
                return taskService.getTaskDetail(taskId);
            }

            // 过守卫：未登记/越权 → 本步 DENIED 留痕、任务继续；预算耗尽 → 停整个任务
            GuardResult guard = policyGuard.check(contract, budget, toolName);
            if (!guard.allowed()) {
                if (guard.stopTask()) {
                    taskService.updateStatus(taskId, "BUDGET_EXCEEDED");
                    return taskService.getTaskDetail(taskId);
                }
                updateStep(stepId, "DENIED", null, "被 Policy Guard 拒绝：" + guard.reason());
                digest.append("第").append(step.get("seq")).append("步：工具调用被拒绝（").append(guard.reason()).append("）；");
                continue;
            }

            // 放行：记一笔工具预算，再经 Registry 真正调用
            budget.consumeToolCall();
            String evidence = toolRegistry.execute(toolName, new ToolCallContext(taskId, stepId, target, action, digest.toString()));

            // 步后判断：裁判也吃模型预算，记完账再调；模型看证据给判断和决策，证据与判断一起落库（证据链的一环）
            budget.consumeModelCall();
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

    // 恢复一个挂起的任务：人工回执 → 复查验证 → 出结论收尾（没解决就再挂起，循环回到人工关口）
    public Map<String, Object> resume(long taskId) {
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "SELECT * FROM investigation_task WHERE id = ?", taskId);
        // 只处理正在等人工的任务；其他状态原样返回，不乱动
        if (!"WAITING_HUMAN".equals(task.get("status"))) {
            return taskService.getTaskDetail(taskId);
        }
        String target = (String) task.get("target_username");
        String problem = (String) task.get("problem");

        // 1）人工步置 DONE：resume 这个调用本身就是回执
        jdbcTemplate.update(
                "UPDATE investigation_step SET status = 'DONE', evidence = '人工已在登录系统侧完成处理（回执）', finding = '人工处理已回执，进入复查' WHERE task_id = ? AND status = 'WAITING_HUMAN'",
                taskId);

        // 2）进入验收：重新查一次账号状态——这是新证据，不许拿旧证据充数；同样经 Registry 调用
        taskService.updateStatus(taskId, "VERIFYING");
        String freshEvidence = toolRegistry.execute("queryAccount", ToolCallContext.forTask(taskId, target));        // 3）验收判断：全过程的判断摘要 + 复查新证据，一起交给验收员
        VerificationResult result = verifier.verify(problem, buildDigest(taskId), freshEvidence);

        // 4）复查本身也是一步，追加进证据链，结论可回放
        appendStep(taskId, "复查验证", "queryAccount", "确认问题是否已解决",
                freshEvidence, result.isResolved() ? "复查通过：问题已解决" : "复查未通过：问题仍未解决", "DONE");

        if (result.isResolved()) {
            // 解决：结论和未完成事项落库，任务收官
            jdbcTemplate.update(
                    "UPDATE investigation_task SET conclusion = ?, open_items = ?, status = 'CONCLUDED' WHERE id = ?",
                    result.getConclusion(), result.getOpenItems(), taskId);
        } else {
            // 没解决：阶段结论照样落库，再追加一步人工步重新挂起——不许假装办完
            jdbcTemplate.update(
                    "UPDATE investigation_task SET conclusion = ?, open_items = ?, status = 'WAITING_HUMAN' WHERE id = ?",
                    result.getConclusion(), result.getOpenItems(), taskId);
            appendStep(taskId, "复查未通过，请再次人工处理", "HUMAN", "问题解决",
                    null, result.getOpenItems(), "WAITING_HUMAN");
        }
        return taskService.getTaskDetail(taskId);
    }

    // 汇总一个任务全部已完成步的判断，作为验收背景
    private String buildDigest(long taskId) {
        List<Map<String, Object>> steps = jdbcTemplate.queryForList(
                "SELECT seq, finding FROM investigation_step WHERE task_id = ? AND status = 'DONE' AND finding IS NOT NULL ORDER BY seq",
                taskId);
        StringBuilder digest = new StringBuilder();
        for (Map<String, Object> step : steps) {
            digest.append("第").append(step.get("seq")).append("步：").append(step.get("finding")).append("；");
        }
        return digest.toString();
    }

    // 追加一步到证据链末尾：序号取当前最大值 +1
    private void appendStep(long taskId, String action, String toolName, String expected,
                            String evidence, String finding, String status) {
        Integer maxSeq = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(seq), 0) FROM investigation_step WHERE task_id = ?", Integer.class, taskId);
        jdbcTemplate.update(
                "INSERT INTO investigation_step (task_id, seq, action, tool_name, expected, evidence, finding, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                taskId, maxSeq + 1, action, toolName, expected, evidence, finding, status);
    }

    // 更新一步的执行结果：状态、证据、判断一次写清
    private void updateStep(long stepId, String status, String evidence, String finding) {
        jdbcTemplate.update(
                "UPDATE investigation_step SET status = ?, evidence = ?, finding = ? WHERE id = ?",
                status, evidence, finding, stepId);
    }
}