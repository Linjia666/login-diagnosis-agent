package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.agent.InvestigationPlanner;
import com.lin.logindiagnosis.agent.StepJudge;
import com.lin.logindiagnosis.agent.TaskVerifier;
import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.mapper.InvestigationStepMapper;
import com.lin.logindiagnosis.mapper.InvestigationTaskMapper;
import com.lin.logindiagnosis.model.InvestigationPlan;
import com.lin.logindiagnosis.model.PlannedStep;
import com.lin.logindiagnosis.model.StepJudgment;
import com.lin.logindiagnosis.model.VerificationResult;
import com.lin.logindiagnosis.modelconfig.ModelRuntime;
import com.lin.logindiagnosis.runtime.ExecutionBudget;
import com.lin.logindiagnosis.runtime.GuardResult;
import com.lin.logindiagnosis.runtime.PolicyGuard;
import com.lin.logindiagnosis.runtime.TaskContract;
import com.lin.logindiagnosis.runtime.ToolCallContext;
import com.lin.logindiagnosis.runtime.ToolDefinition;
import com.lin.logindiagnosis.runtime.ToolRegistry;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// 任务执行器：按计划逐步执行排查任务，这就是整个闭环的循环本体
// 循环是纯代码（取步→过守卫→经 Registry 执行→存证→判断→决定继续/暂停/收尾），模型只在“步后判断”处介入一次
// 遇到人工步就停下等回执——Agent 只读，动手的事留给人，这条边界在这里落地
@Service
public class TaskExecutor {

    private static final Logger log = LoggerFactory.getLogger(TaskExecutor.class);

    private final InvestigationTaskMapper taskMapper;
    private final InvestigationStepMapper stepMapper;
    private final TaskService taskService;
    private final ToolRegistry toolRegistry;
    private final PolicyGuard policyGuard;
    private final ModelRuntime modelRuntime;
    private final PlaybookEvidenceGuard evidenceGuard;
    // 五期：护栏拦截收尾时落 audit_log（GUARDRAIL_OVERRIDE）
    private final AuditService auditService;

    // 模型客户端不再直接注入固定 Bean：执行/恢复/收尾时按任务绑定的 model_config_id/model_version 从 ModelRuntime 取
    // 切换/回滚只影响之后新建任务；在途或等待人工的任务始终用建单时绑定的配置
    // LangChain4j 的 AiServices 代理内部缓存非线程安全（并发 CME），每次执行/验收/重规划仍各自新建代理
    public TaskExecutor(InvestigationTaskMapper taskMapper, InvestigationStepMapper stepMapper,
                        TaskService taskService,
                        ToolRegistry toolRegistry, PolicyGuard policyGuard, ModelRuntime modelRuntime,
                        PlaybookEvidenceGuard evidenceGuard, AuditService auditService) {
        this.taskMapper = taskMapper;
        this.stepMapper = stepMapper;
        this.taskService = taskService;
        this.toolRegistry = toolRegistry;
        this.policyGuard = policyGuard;
        this.modelRuntime = modelRuntime;
        this.evidenceGuard = evidenceGuard;
        this.auditService = auditService;
    }

    // 执行一个任务：一轮一步，每轮从库里取下一个 PENDING 步，直到取完、被裁判叫停、或撞上人工步
    // 每轮现取而不是开局全载入：计划中途被插入/替换/重规划的步，下一轮就能被拾取（Agent Loop 的地基）
    public Map<String, Object> execute(long taskId) {
        Map<String, Object> task = taskMapper.selectById(taskId);

        // 完结守卫：只有刚建好未执行的任务（INVESTIGATING）能进执行循环
        // 已完结/等人工/验收中的任务再调 execute 一律原样返回——不许空转一圈把状态覆写了（任务 22 的教训）
        if (!"INVESTIGATING".equals(task.get("status"))) {
            return taskService.getTaskDetail(taskId);
        }
        String target = (String) task.get("target_username");
        // 本次执行使用任务绑定的模型配置（不随当前生效配置切换变化）；历史任务未记录绑定则回退当前生效
        ChatModel chatModel = modelRuntime.chatModelForTask(task);
        // 本次执行独占的裁判代理（避免多任务并发共享 AiServices 代理触发 CME）
        StepJudge stepJudge = AiServices.create(StepJudge.class, chatModel);

        // 契约按开局时的计划快照立约（允许工具集以开局为准，执行期不扩）
        List<Map<String, Object>> planSnapshot = stepMapper.selectPendingByTaskId(taskId);

        // 已完成步的判断摘要：给手册步当背景，让它查得更准
        StringBuilder digest = new StringBuilder();

        // 裁判叫停标记：一旦置位，后续工具步跳过，但人工步不跳——处理关口永远留给人
        boolean finishEarly = false;
        // REPLAN 标记：一次执行最多整体重规划一次，防裁判反复推翻计划把预算烧干
        boolean replanUsed = false;
        // 开跑先立约：契约从任务和计划生成，预算计数器就位，之后每步工具调用先过 Guard
        TaskContract contract = TaskContract.fromTask(task, planSnapshot);
        ExecutionBudget budget = new ExecutionBudget(contract);

        while (true) {
            // 取下一个待执行步：没有 PENDING 步了就收尾
            List<Map<String, Object>> next = stepMapper.selectNextPending(taskId);
            if (next.isEmpty()) {
                // 收尾完整性守卫：没有人工关口的任务在这里补最后一道——三类证据缺哪类，先补再收尾
                // 裁判喊停但一步都没跳过时（多半是在最后一步喊的 FINISH）照样补：那种 FINISH 没砍掉任何步，不许连守卫一起吞掉
                // 只有 FINISH 真跳过步（如账号不存在，后续步已 SKIPPED）才放行，理由与人工关口前一致
                Integer skippedCount = stepMapper.countByTaskIdAndStatus(taskId, "SKIPPED");
                if (!finishEarly || skippedCount == null || skippedCount == 0) {
                    String missingTool = findMissingEvidenceToolAtClose(taskId);
                    if (missingTool != null) {
                        Integer maxSeq = stepMapper.maxSeq(taskId);
                        insertStepAt(taskId, maxSeq + 1, missingTool, target);
                        // 守卫补的是代码强制要求的证据：此时已无其他待办步，清掉收尾标记只放行这一步，不许它被 FINISH 的跳步逻辑吞掉（任务 33 的教训）
                        finishEarly = false;
                        digest.append("（完整性守卫：收尾前发现缺少 ").append(missingTool).append(" 证据，已补步）；");
                        continue;
                    }
                }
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

            // 完整性守卫（代码级）：人工步是处理关口，关口之前三类证据必须齐——缺哪类当场补哪类，不等裁判自觉
            // 裁判已叫停（finishEarly）时不补：排查对象都不存在了，补查只是白跑，还会破坏 FINISH 的收尾
            if (!finishEarly && "HUMAN".equals(toolName)) {
                int humanSeq = ((Number) step.get("seq")).intValue();
                String missingTool = findMissingEvidenceTool(taskId, humanSeq);
                if (missingTool != null) {
                    insertStepAt(taskId, humanSeq, missingTool, target);
                    digest.append("（完整性守卫：人工步前发现缺少 ").append(missingTool).append(" 证据，已补步）；");
                    continue;
                }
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

            // 给裁判的背景：剩余计划 + 可用工具清单——它做插入决策时要知道计划还剩什么、手里有什么工具
            List<Map<String, Object>> remainingSteps = stepMapper.selectRemainingSteps(taskId, stepId);
            StringBuilder remaining = new StringBuilder();
            for (Map<String, Object> r : remainingSteps) {
                remaining.append("第").append(r.get("seq")).append("步：").append(r.get("action"))
                        .append("（").append(r.get("tool_name")).append("）；");
            }
            if (remaining.isEmpty()) {
                remaining.append("（无剩余步）");
            }
            StringBuilder toolCatalog = new StringBuilder();
            for (ToolDefinition def : toolRegistry.definitions()) {
                toolCatalog.append(def.name()).append("：").append(def.description()).append("；");
            }

            // 步后判断：裁判也吃模型预算，记完账再调；判断与决策一起落库（证据链的一环）
            budget.consumeModelCall();
            StepJudgment judgment = stepJudge.judge(action, expected, evidence,
                    digest.toString(), remaining.toString(), toolCatalog.toString());
            // 证据护栏：剧本步骤的 evidence 明确含关键事实而裁判 finding 矛盾时，以代码校验为准并覆盖（落库与 digest 同源修正）
            evidenceGuard.enforce((String) task.get("plan_source"), taskId,
                    ((Number) step.get("seq")).intValue(), toolName, expected, evidence, judgment);
            updateStep(stepId, "DONE", evidence, judgment.getFinding());
            digest.append("第").append(step.get("seq")).append("步：").append(judgment.getFinding()).append("；");

            // 应用裁判的 Loop 决策：决策只是提议，采纳与落库由代码说了算
            if ("FINISH".equals(judgment.getDecision())) {
                // 提前收尾：只置标记，不当场扫尾——循环继续走，人工步仍会停，工具步会被跳过
                finishEarly = true;
            } else if ("INSERT_STEP".equals(judgment.getDecision())) {
                String newTool = judgment.getNewToolName();
                // 采纳条件（校验加固）：工具已登记、不是人工步、动作与期望都写全，缺一不可
                boolean payloadOk = newTool != null && !"HUMAN".equals(newTool)
                        && toolRegistry.definitionOf(newTool).isPresent()
                        && judgment.getNewAction() != null && !judgment.getNewAction().isBlank()
                        && judgment.getNewExpected() != null && !judgment.getNewExpected().isBlank();
                if (payloadOk) {
                    // 采纳：插入落库（下一轮循环会现取到它），理由记进摘要，验收时能看到计划被改过
                    insertStepAfter(taskId, ((Number) step.get("seq")).intValue(), judgment);
                    digest.append("（裁判在第").append(step.get("seq")).append("步后插入新步：")
                            .append(judgment.getNewAction()).append("，理由：").append(judgment.getReason()).append("）；");
                } else {
                    // 驳回：点名的工具未登记或载荷不全，决策作废，按计划继续
                    digest.append("（裁判提议插入工具 ").append(newTool).append("，未登记或不合规，已驳回）；");
                }
            } else if ("REPLACE_NEXT".equals(judgment.getDecision())) {
                String newTool = judgment.getNewToolName();
                boolean payloadOk = newTool != null && !"HUMAN".equals(newTool)
                        && toolRegistry.definitionOf(newTool).isPresent()
                        && judgment.getNewAction() != null && !judgment.getNewAction().isBlank()
                        && judgment.getNewExpected() != null && !judgment.getNewExpected().isBlank();
                if (payloadOk && replaceNextStep(taskId, ((Number) step.get("seq")).intValue(), judgment)) {
                    // 采纳：下一步已原地换掉，换了什么、为什么记进摘要
                    digest.append("（裁判在第").append(step.get("seq")).append("步后替换下一步为：")
                            .append(judgment.getNewAction()).append("，理由：").append(judgment.getReason()).append("）；");
                } else {
                    // 驳回：载荷不全，或下一步不存在/是人工步——人工步谁都不许换
                    digest.append("（裁判提议替换下一步（工具 ").append(newTool).append("），不合规或下一步不可替换，已驳回）；");
                }
            } else if ("REPLAN".equals(judgment.getDecision())) {
                if (replanUsed) {
                    // 一次执行只许一次整体重规划，第二次提议直接驳回
                    digest.append("（裁判再次提议 REPLAN，本次执行已用过一次，已驳回）；");
                } else if (budget.modelCallsExhausted()) {
                    digest.append("（裁判提议 REPLAN，但模型预算已耗尽，已驳回）；");
                } else {
                    // 采纳：先记名额和模型账，再整体重排剩余计划
                    replanUsed = true;
                    budget.consumeModelCall();
                    replanRemaining(taskId, (String) task.get("problem"), target, digest, chatModel);
                    digest.append("（裁判在第").append(step.get("seq")).append("步后触发 REPLAN，理由：")
                            .append(judgment.getReason()).append("）；");
                }
            }
        }

        // 计划步全部跑完（或被叫停）：当场收尾验收——无人工步可等的任务不许永停在 VERIFYING
        return closeOut(taskId, task, target, digest.toString(), chatModel);
    }

    // 恢复一个挂起的任务：人工回执 → 复查验证 → 出结论收尾（没解决就再挂起，循环回到人工关口）
    public Map<String, Object> resume(long taskId) {
        Map<String, Object> task = taskMapper.selectById(taskId);
        // 只处理正在等人工的任务；其他状态原样返回，不乱动
        if (!"WAITING_HUMAN".equals(task.get("status"))) {
            return taskService.getTaskDetail(taskId);
        }
        String target = (String) task.get("target_username");
        String problem = (String) task.get("problem");
        // 恢复执行同样按任务绑定的模型配置解析，不受当前生效配置切换影响
        ChatModel chatModel = modelRuntime.chatModelForTask(task);

        // 1）人工步置 DONE：resume 这个调用本身就是回执
        stepMapper.markWaitingHumanDone(taskId);

        // 2）进入验收：重新查一次账号状态——这是新证据，不许拿旧证据充数；同样经 Registry 调用
        taskService.updateStatus(taskId, "VERIFYING");
        String freshEvidence = toolRegistry.execute("queryAccount", ToolCallContext.forTask(taskId, target));
        // 3）验收判断：全过程的判断摘要 + 复查新证据，一起交给验收员（本次调用独享代理）
        TaskVerifier verifier = AiServices.create(TaskVerifier.class, chatModel);
        VerificationResult result = verifier.verify(problem, buildDigest(taskId), freshEvidence);
        result = guardVerificationResult(taskId, task, result);

        // 4）复查本身也是一步，追加进证据链，结论可回放
        appendStep(taskId, "复查验证", "queryAccount", "确认问题是否已解决",
                freshEvidence, result.isResolved() ? "复查通过：问题已解决" : "复查未通过：问题仍未解决", "DONE");

        if (result.isResolved()) {
            // 解决：结论和未完成事项落库，任务收官
            taskMapper.updateConclusion(result.getConclusion(), result.getOpenItems(), "CONCLUDED", taskId);
        } else {
            // 没解决：阶段结论照样落库，再追加一步人工步重新挂起——不许假装办完
            taskMapper.updateConclusion(result.getConclusion(), result.getOpenItems(), "WAITING_HUMAN", taskId);
            appendStep(taskId, "复查未通过，请再次人工处理", "HUMAN", "问题解决",
                    null, result.getOpenItems(), "WAITING_HUMAN");
        }
        return taskService.getTaskDetail(taskId);
    }

    // 汇总一个任务全部已完成步的判断，作为验收背景
    private String buildDigest(long taskId) {
        List<Map<String, Object>> steps = stepMapper.selectDoneFindings(taskId);
        StringBuilder digest = new StringBuilder();
        for (Map<String, Object> step : steps) {
            digest.append("第").append(step.get("seq")).append("步：").append(step.get("finding")).append("；");
        }
        return digest.toString();
    }

    // 追加一步到证据链末尾：序号取当前最大值 +1
    private void appendStep(long taskId, String action, String toolName, String expected,
                            String evidence, String finding, String status) {
        Integer maxSeq = stepMapper.maxSeq(taskId);
        stepMapper.insertStepFull(taskId, maxSeq + 1, action, toolName, expected, evidence, finding, status);
    }

    // 更新一步的执行结果：状态、证据、判断一次写清
    private void updateStep(long stepId, String status, String evidence, String finding) {
        stepMapper.updateStepResult(stepId, status, evidence, finding);
    }

    // 在当前步之后插入一步新排查：后续步序号先全体顺延一位，新步占当前序号 +1
    private void insertStepAfter(long taskId, int currentSeq, StepJudgment judgment) {
        stepMapper.shiftSeqAfter(taskId, currentSeq);
        stepMapper.insertPendingStep(taskId, currentSeq + 1,
                judgment.getNewAction(), judgment.getNewToolName(), judgment.getNewExpected());
    }

    // 完整性核对：三类必备证据（账号状态、登录记录、手册策略）里第一个缺失的工具名，齐了返回 null
    // 一类证据算"有"：要么已查完（DONE），要么排在人工步之前等着查（PENDING 且序号在人工步之前）
    private String findMissingEvidenceTool(long taskId, int humanSeq) {
        String[] requiredTools = {"queryAccount", "queryLoginRecords", "askHandbook"};
        for (String required : requiredTools) {
            Integer count = stepMapper.countEvidenceBefore(taskId, required, humanSeq);
            if (count == null || count == 0) {
                return required;
            }
        }
        return null;
    }

    // 在指定序号处插入一步补查：该序号及之后的步全体顺延一位，新步占这个序号
    // 动作描述带"完整性守卫补步"字样——证据链里一眼能看出这步是代码补的，不是计划原装的
    private void insertStepAt(long taskId, int seq, String toolName, String target) {
        stepMapper.shiftSeqAt(taskId, seq);
        String action;
        String expected;
        if ("queryAccount".equals(toolName)) {
            action = "查询 " + target + " 的账号状态（完整性守卫补步）";
            expected = "账号状态、密码与令牌是否过期";
        } else if ("queryLoginRecords".equals(toolName)) {
            action = "查询 " + target + " 的最近登录记录（完整性守卫补步）";
            expected = "登录成败记录与失败原因码";
        } else {
            action = "查询手册中的相关处理策略（完整性守卫补步）";
            expected = "手册给出对应策略与处理办法";
        }
        stepMapper.insertPendingStep(taskId, seq, action, toolName, expected);
    }

    // REPLACE_NEXT 落地：把紧接着的下一步原地换成裁判点名的步（序号、状态不变，只换内容）
    // 下一步不存在、或是人工步时不动手，返回 false 交调用方记驳回——人工步谁都不许换
    private boolean replaceNextStep(long taskId, int currentSeq, StepJudgment judgment) {
        List<Map<String, Object>> nextSteps = stepMapper.selectNextPendingAfter(taskId, currentSeq);
        if (nextSteps.isEmpty()) {
            return false;
        }
        Map<String, Object> nextStep = nextSteps.get(0);
        if ("HUMAN".equals(nextStep.get("tool_name"))) {
            return false;
        }
        stepMapper.updateStepContent(((Number) nextStep.get("id")).longValue(),
                judgment.getNewAction(), judgment.getNewToolName(), judgment.getNewExpected());
        return true;
    }

    // REPLAN 落地：剩余工具步整体作废（标 SKIPPED 留痕，人工步不动），按已查明的事实让计划员重新规划
    // 新步过滤三道：人工步不要（原人工步还在）、已查过的工具不重复排、未登记的工具丢弃
    // 落位：有人等着的人工步就插在它前面（顺延腾位），没有就接在最大序号之后
    private void replanRemaining(long taskId, String problem, String target, StringBuilder digest,
                                 ChatModel chatModel) {
        stepMapper.skipPendingNonHuman(taskId);

        // 把已查明的事实塞进问题里，计划员只规划没查过的后续步（本次重规划独享代理）
        InvestigationPlanner planner = AiServices.create(InvestigationPlanner.class, chatModel);
        InvestigationPlan newPlan = planner.plan(
                problem + "。已查明的事实：" + digest + "。只规划尚未查过的后续步骤，不要重复已完成的查询。",
                target);

        List<PlannedStep> fresh = new ArrayList<>();
        for (PlannedStep s : newPlan.getSteps()) {
            String tool = s.getToolName();
            if (tool == null || "HUMAN".equals(tool) || !toolRegistry.definitionOf(tool).isPresent()) {
                continue;
            }
            Integer done = stepMapper.countDoneByTool(taskId, tool);
            if (done != null && done > 0) {
                continue;
            }
            fresh.add(s);
        }
        if (fresh.isEmpty()) {
            digest.append("（REPLAN 后无新步可排，沿原路继续）；");
            return;
        }

        Integer humanSeq = stepMapper.minPendingHumanSeq(taskId);
        int insertSeq;
        if (humanSeq != null) {
            stepMapper.shiftSeqFrom(taskId, fresh.size(), humanSeq);
            insertSeq = humanSeq;
        } else {
            Integer maxSeq = stepMapper.maxSeq(taskId);
            insertSeq = maxSeq + 1;
        }
        for (PlannedStep s : fresh) {
            stepMapper.insertPendingStep(taskId, insertSeq++, s.getAction(), s.getToolName(), s.getExpected());
        }
        digest.append("（REPLAN 完成：新排 ").append(fresh.size()).append(" 步）；");
    }

    // 收尾验收结果护栏：剧本任务要求的关键事实未被证据确认时，不许判为“已定位根因/已解决”（防误放证据不足任务）
    private VerificationResult guardVerificationResult(long taskId, Map<String, Object> task,
                                                       VerificationResult result) {
        List<String> missing = evidenceGuard.findUnconfirmedFacts(
                (String) task.get("plan_source"), stepMapper.selectByTaskId(taskId));
        if (missing.isEmpty()) {
            return result;
        }
        log.warn("证据护栏拦截收尾：taskId={} playbook={} 未确认关键事实={} LLM结论={}",
                taskId, task.get("plan_source"), missing, result.getConclusion());
        // 五期护栏计数：拦截收尾同样落 GUARDRAIL_OVERRIDE（kind 区分），不存 LLM 结论原文全文，只存缺失事实
        auditService.record("system", null, "GUARDRAIL_OVERRIDE", "TASK", String.valueOf(taskId),
                AuditService.detail("kind", "CONCLUSION_BLOCK", "playbook", task.get("plan_source"),
                        "missing_facts", missing, "llm_resolved", result.isResolved()),
                true);
        return new VerificationResult(false,
                "证据不足：未确认剧本关键事实（" + String.join("；", missing) + "），根因证据未覆盖。",
                "补充核查未确认的剧本关键事实后再下结论");
    }

    // 收尾核对：三类必备证据里第一个还没查过的工具名，齐了返回 null
    // DENIED 也算"有"：被守卫拒过的步重试只会再被拒，避免在收尾处反复补同一步
    private String findMissingEvidenceToolAtClose(long taskId) {
        String[] requiredTools = {"queryAccount", "queryLoginRecords", "askHandbook"};
        for (String required : requiredTools) {
            Integer count = stepMapper.countDoneOrDeniedByTool(taskId, required);
            if (count == null || count == 0) {
                return required;
            }
        }
        return null;
    }
    // 收尾验收：没有人工步可等的任务在 execute 末尾当场验收，堵住"永停 VERIFYING、结论永空"的缺口
// 流程与 resume 的验收段同口径：复查取新证据（经 Registry，审计行 step_id 为空）→ 验收员判断 → 落结论
// 认可 → CONCLUDED；不认可 → 追加一条人工步转 WAITING_HUMAN，接回 resume 的现成闭环
    private Map<String, Object> closeOut(long taskId, Map<String, Object> task, String target,
                                         String digest, ChatModel chatModel) {
        taskService.updateStatus(taskId, "VERIFYING");
        String freshEvidence = toolRegistry.execute("queryAccount", ToolCallContext.forTask(taskId, target));
        // 摘要尾部注明无人工环节，触发验收员的诊断收尾口径（TaskVerifier 规则 4）
        TaskVerifier verifier = AiServices.create(TaskVerifier.class, chatModel);
        VerificationResult result = verifier.verify((String) task.get("problem"),
                digest + "（本任务无人工处理环节，按诊断收尾口径验收。）", freshEvidence);
        result = guardVerificationResult(taskId, task, result);
        appendStep(taskId, "复查验证", "queryAccount", "确认问题是否已解决",
                freshEvidence, result.isResolved() ? "收尾验收通过：根因已定位" : "收尾验收未通过：证据不足以定位根因", "DONE");
        if (result.isResolved()) {
            // 根因已定位：结论与建议动作落库，任务收官
            taskMapper.updateConclusion(result.getConclusion(), result.getOpenItems(), "CONCLUDED", taskId);
        } else {
            // 证据不足：不许假装办完——追加人工步挂起，转入现成的人工闭环
            taskMapper.updateConclusion(result.getConclusion(), result.getOpenItems(), "WAITING_HUMAN", taskId);
            appendStep(taskId, "收尾验收未通过，请人工介入核查", "HUMAN", "问题解决",
                    null, result.getOpenItems(), "WAITING_HUMAN");
        }
        return taskService.getTaskDetail(taskId);
    }

}
