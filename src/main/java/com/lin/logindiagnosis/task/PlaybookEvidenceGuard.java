package com.lin.logindiagnosis.task;

import com.lin.logindiagnosis.console.AuditService;
import com.lin.logindiagnosis.model.StepJudgment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// 剧本证据护栏：纯代码的确定性校验，不做语义猜测，只认证据原文里的关键事实
// 触发条件：任务计划来源为 PLAYBOOK:*，且步骤的 toolName + expected 与剧本原装步骤完全一致
// 行为：evidence 原文明确包含该步要核查的关键事实时，代码校验结果为准；
//      LLM finding 为空或与之矛盾（否定表述/相反表述/未逐项引用原文片段）时，覆盖为标准 finding 并打 WARN
// 边界：LLM_FREE、LLM 插入/替换步、工具失败/超时/暂无记录/未找到账号等一律 no-op，绝不把“证据缺失”误放成“事实成立”
@Component
public class PlaybookEvidenceGuard {

    private static final Logger log = LoggerFactory.getLogger(PlaybookEvidenceGuard.class);

    // 五期：护栏触发落 audit_log（GUARDRAIL_OVERRIDE），供运行质量监控页真实计数
    private final AuditService auditService;

    public PlaybookEvidenceGuard(AuditService auditService) {
        this.auditService = auditService;
    }

    // 常见否定表述：出现任一即视为与“已确认事实”矛盾
    private static final List<String> NEGATION_CUES = List.of(
            "未找到", "没找到", "没有找到", "未发现", "未出现", "没有出现",
            "不存在", "未在", "未见", "未包含", "不包含", "未能找到", "无法找到",
            "未查到", "没查到", "没有查到", "无记录", "无相关", "没有记录"
    );

    // 一条剧本步骤规则：关键事实描述 + 证据原文必须同时包含的片段 + finding 相反表述 + 标准 finding
    private record FactRule(String keyFact,
                            List<String> evidenceSnippets,
                            List<String> oppositeCues,
                            String canonicalFinding) {
    }

    // 4b 可信度标注复用视图：仅暴露可确定性核验的（工具、期望证据、关键事实原文片段），供 EvidenceCredibilityService 判定“事实确认”
    public record FactSpec(String toolName, String expected, List<String> evidenceSnippets) {
    }

    // 步骤规则 = 剧本原装步骤标识（工具 + 期望证据）+ 可确定性核验的事实
    private record StepRule(String toolName, String expected, FactRule fact) {
    }

    // 覆盖入口：直接修改 judgment 的 finding；返回 true 表示发生了覆盖
    public boolean enforce(String planSource, long taskId, int stepSeq, String toolName,
                           String expected, String evidence, StepJudgment judgment) {
        if (planSource == null || !planSource.startsWith("PLAYBOOK:")) {
            return false;
        }
        if (judgment == null || evidence == null || evidence.isBlank()) {
            return false;
        }
        String playbookId = planSource.substring("PLAYBOOK:".length());
        StepRule rule = findStepRule(playbookId, toolName, expected);
        if (rule == null) {
            return false;
        }
        FactRule fact = rule.fact();
        // 证据原文未明确包含关键事实：一律不确认、不覆盖（证据不足场景由 LLM/验收链路自行保守处理）
        if (!containsAll(evidence, fact.evidenceSnippets())) {
            return false;
        }
        String finding = judgment.getFinding();
        // 判为一致：非空、无否定表述、无相反表述，且逐项引用了证据原文片段（所有 evidenceSnippets 都出现）
        boolean consistent = finding != null && !finding.isBlank()
                && !containsAny(finding, NEGATION_CUES)
                && !containsAny(finding, fact.oppositeCues())
                && containsAll(finding, fact.evidenceSnippets());
        if (consistent) {
            return false;
        }
        // 矛盾/为空/未引用原文：以代码校验结果为准，覆盖 finding 并留痕 WARN（taskId/stepSeq/playbook/关键事实/原finding/标准finding）
        String canonical = fact.canonicalFinding();
        log.warn("证据护栏覆盖 finding：taskId={} stepSeq={} playbook={} 关键事实={} LLM原finding={} 标准finding={}",
                taskId, stepSeq, playbookId, fact.keyFact(), finding, canonical);
        // 五期护栏计数：只记确实发生覆盖的事件，operator=system（非控制台人工操作），detail 限制长度
        auditService.record("system", null, "GUARDRAIL_OVERRIDE", "TASK", String.valueOf(taskId),
                AuditService.detail("kind", "STEP_FINDING_OVERRIDE", "playbook", playbookId,
                        "step_seq", stepSeq, "key_fact", fact.keyFact(),
                        "llm_finding", truncate(finding, 300), "canonical_finding", truncate(canonical, 300)),
                true);
        judgment.setFinding(canonical);
        // 裁判若因误读该关键事实而想提前收尾，恢复为按计划继续（不让错误前提驱动 FINISH）
        if ("FINISH".equals(judgment.getDecision())) {
            judgment.setDecision("CONTINUE");
        }
        return true;
    }

    // 收尾前核对：该剧本要求的关键事实是否都被步骤证据原文确认
    // 返回未确认的关键事实清单；空清单 = 全部确认或非剧本任务（不会误放“证据不足”的任务成已定位根因）
    public List<String> findUnconfirmedFacts(String planSource, List<Map<String, Object>> steps) {
        List<String> missing = new ArrayList<>();
        if (planSource == null || !planSource.startsWith("PLAYBOOK:") || steps == null) {
            return missing;
        }
        String playbookId = planSource.substring("PLAYBOOK:".length());
        for (StepRule rule : rulesFor(playbookId)) {
            boolean confirmed = false;
            for (Map<String, Object> step : steps) {
                if (!"DONE".equals(step.get("status"))
                        || !Objects.equals(rule.toolName(), step.get("tool_name"))
                        || !Objects.equals(rule.expected(), step.get("expected"))) {
                    continue;
                }
                Object evidence = step.get("evidence");
                if (evidence instanceof String text && containsAll(text, rule.fact().evidenceSnippets())) {
                    confirmed = true;
                    break;
                }
            }
            if (!confirmed) {
                missing.add(rule.fact().keyFact());
            }
        }
        return missing;
    }

    // 4b 对外暴露：某 plan_source 对应的全部可确定性核验步骤规范；非 PLAYBOOK:* 返回空清单
    public List<FactSpec> factSpecs(String planSource) {
        if (planSource == null || !planSource.startsWith("PLAYBOOK:")) {
            return List.of();
        }
        String playbookId = planSource.substring("PLAYBOOK:".length());
        List<FactSpec> specs = new ArrayList<>();
        for (StepRule rule : rulesFor(playbookId)) {
            specs.add(new FactSpec(rule.toolName(), rule.expected(), rule.fact().evidenceSnippets()));
        }
        return specs;
    }

    // 4b 对外暴露：finding 是否含否定表述（可信度交叉验证要求 finding 无否定/相反表述）
    public boolean containsNegationCue(String text) {
        return text != null && containsAny(text, NEGATION_CUES);
    }

    // 按 (工具, 期望证据) 精确匹配剧本原装步骤；插入步/替换步因 expected 不同自然不命中
    private StepRule findStepRule(String playbookId, String toolName, String expected) {
        if (toolName == null || expected == null) {
            return null;
        }
        for (StepRule rule : rulesFor(playbookId)) {
            if (rule.toolName().equals(toolName) && rule.expected().equals(expected)) {
                return rule;
            }
        }
        return null;
    }

    // 各剧本的可确定性核验步骤（askHandbook 无确定性布尔事实，不列入）
    private List<StepRule> rulesFor(String playbookId) {
        return switch (playbookId) {
            case "ACCOUNT_LOCKED" -> List.of(
                    new StepRule("queryAccount", "账号状态为 LOCKED",
                            new FactRule("状态：LOCKED",
                                    List.of("状态：LOCKED"),
                                    List.of("未锁定", "非锁定", "状态正常", "状态：NORMAL", "状态为NORMAL", "状态为 NORMAL"),
                                    "证据原文显示账号状态为 LOCKED（原文：状态：LOCKED）")),
                    new StepRule("queryLoginRecords", "先出现 PASSWORD_WRONG、最终 ACCOUNT_LOCKED 的失败记录",
                            new FactRule("登录记录含 PASSWORD_WRONG 与 ACCOUNT_LOCKED 失败记录",
                                    List.of("登录失败，原因码：ACCOUNT_LOCKED", "登录失败，原因码：PASSWORD_WRONG"),
                                    List.of(),
                                    "登录记录中出现原因码 PASSWORD_WRONG 与 ACCOUNT_LOCKED 的失败记录（原文：登录失败，原因码：ACCOUNT_LOCKED；登录失败，原因码：PASSWORD_WRONG）"))
            );
            case "TOKEN_EXPIRED" -> List.of(
                    new StepRule("queryAccount", "账号状态 NORMAL、令牌是否过期为 true",
                            new FactRule("状态：NORMAL 且 令牌是否过期：true",
                                    List.of("状态：NORMAL", "令牌是否过期：true"),
                                    List.of("令牌未过期", "令牌没有过期", "令牌过期：false", "令牌是否过期：false", "令牌过期标记为false"),
                                    "证据原文显示状态：NORMAL、令牌是否过期：true")),
                    new StepRule("queryLoginRecords", "出现原因码 TOKEN_EXPIRED 的失败记录",
                            new FactRule("登录记录含原因码 TOKEN_EXPIRED 的失败记录",
                                    List.of("登录失败，原因码：TOKEN_EXPIRED"),
                                    List.of(),
                                    "登录记录中出现原因码 TOKEN_EXPIRED 的失败记录（原文：登录失败，原因码：TOKEN_EXPIRED）"))
            );
            case "PASSWORD_EXPIRED" -> List.of(
                    new StepRule("queryAccount", "账号状态 NORMAL、密码是否过期为 true",
                            new FactRule("状态：NORMAL 且 密码是否过期：true",
                                    List.of("状态：NORMAL", "密码是否过期：true"),
                                    List.of("密码未过期", "密码没有过期", "密码过期：false", "密码是否过期：false", "密码过期标记为false"),
                                    "证据原文显示状态：NORMAL、密码是否过期：true")),
                    new StepRule("queryLoginRecords", "出现原因码 PASSWORD_EXPIRED 的失败记录",
                            new FactRule("登录记录含原因码 PASSWORD_EXPIRED 的失败记录",
                                    List.of("登录失败，原因码：PASSWORD_EXPIRED"),
                                    List.of(),
                                    "登录记录中出现原因码 PASSWORD_EXPIRED 的失败记录（原文：登录失败，原因码：PASSWORD_EXPIRED）"))
            );
            default -> List.of();
        };
    }

    // 审计 detail 摘要用截断：避免超长 finding 撑爆详情
    private String truncate(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        return text.length() > maxLength ? text.substring(0, maxLength) + "…" : text;
    }

    private boolean containsAny(String text, List<String> cues) {
        for (String cue : cues) {
            if (text.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsAll(String text, List<String> snippets) {
        for (String snippet : snippets) {
            if (!text.contains(snippet)) {
                return false;
            }
        }
        return true;
    }
}
