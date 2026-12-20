package com.lin.logindiagnosis.task;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

// 4b 证据可信度标注：全部规则确定性写死在后端（前端只展示，不猜）
// 判定优先级：查询失败 → 证据不足 → 事实确认 → 交叉验证 → Agent 推断 → 保底证据不足
// 剧本步骤的关键事实复用 PlaybookEvidenceGuard.factSpecs（单一来源，与证据护栏同口径）
@Component
public class EvidenceCredibilityService {

    public static final String QUERY_FAILED = "QUERY_FAILED";
    public static final String INSUFFICIENT = "INSUFFICIENT";
    public static final String FACT_CONFIRMED = "FACT_CONFIRMED";
    public static final String CROSS_VERIFIED = "CROSS_VERIFIED";
    public static final String AGENT_INFERRED = "AGENT_INFERRED";

    // 工具失败时 Registry/工具返回的证据前缀（工具超时/异常/未知工具/参数错误/查询失败）
    private static final List<String> FAILURE_PREFIXES = List.of(
            "查询账号失败：", "查询登录记录失败：", "查询手册失败：",
            "工具执行超时：", "工具执行异常：", "工具执行被中断：",
            "未知工具：", "参数错误："
    );

    // 人工回执固定证据原文（InvestigationStepMapper.markWaitingHumanDone 写入）
    private static final String HUMAN_RECEIPT = "人工已在登录系统侧完成处理（回执）";

    // 交叉验证要求的 finding 引用 evidence 原文的最短连续片段长度（去空白后）
    private static final int MIN_CITATION_LENGTH = 6;

    private final PlaybookEvidenceGuard playbookEvidenceGuard;

    public EvidenceCredibilityService(PlaybookEvidenceGuard playbookEvidenceGuard) {
        this.playbookEvidenceGuard = playbookEvidenceGuard;
    }

    // 给每个步骤补齐 source（工具名+来源系统）与 credibility（编码+中文标签）字段；直接写入步骤 Map
    public void annotate(String planSource, List<Map<String, Object>> steps, List<Map<String, Object>> toolCalls) {
        if (steps == null || steps.isEmpty()) {
            return;
        }
        List<PlaybookEvidenceGuard.FactSpec> factSpecs = playbookEvidenceGuard.factSpecs(planSource);
        Set<Long> failedAuditStepIds = collectFailedAuditStepIds(toolCalls);

        for (Map<String, Object> step : steps) {
            String toolName = asString(step.get("tool_name"));
            String status = asString(step.get("status"));
            String evidence = asString(step.get("evidence"));
            String finding = asString(step.get("finding"));
            Long stepId = asLong(step.get("id"));

            step.put("source_tool", toolName);
            step.put("source_system", sourceSystem(toolName));
            step.put("source_label", sourceLabel(toolName));

            String credibility = judge(planSource, step, toolName, status, evidence, finding, stepId,
                    factSpecs, failedAuditStepIds, steps);
            step.put("credibility", credibility);
            step.put("credibility_label", credibilityLabel(credibility));
        }
    }

    // 按优先级判定单个步骤的可信度
    private String judge(String planSource, Map<String, Object> step, String toolName, String status,
                         String evidence, String finding, Long stepId,
                         List<PlaybookEvidenceGuard.FactSpec> factSpecs, Set<Long> failedAuditStepIds,
                         List<Map<String, Object>> allSteps) {
        boolean humanStep = "HUMAN".equals(toolName);
        // 1) 查询失败：非人工步，证据以失败文案开头，或该步在 tool_audit 的最新状态是 TIMEOUT/ERROR/UNKNOWN
        if (!humanStep && (isFailureEvidence(evidence)
                || (stepId != null && failedAuditStepIds.contains(stepId)))) {
            return QUERY_FAILED;
        }
        // 2) 证据不足：没有证据原文，或步骤尚未执行/等待人工/被跳过/被拒绝
        if (evidence == null || evidence.isBlank() || isNoEvidenceStatus(status)) {
            return INSUFFICIENT;
        }
        // 3) 事实确认：证据原文直接含关键事实（剧本关键事实 / 人工回执 / 通用工具事实锚点）
        if (matchesPlaybookFact(planSource, step, toolName, evidence, factSpecs)
                || (humanStep && "DONE".equals(status) && evidence.contains(HUMAN_RECEIPT))
                || (!humanStep && "DONE".equals(status) && matchesGenericAnchor(toolName, evidence))) {
            return FACT_CONFIRMED;
        }
        // 4) 交叉验证：DONE 且 finding 无否定表述并引用证据原文片段，且任务内另有不同工具的成功证据步（多步互证）
        if ("DONE".equals(status) && finding != null && !finding.isBlank()
                && !playbookEvidenceGuard.containsNegationCue(finding)
                && citesEvidenceText(finding, evidence)
                && hasOtherDoneToolEvidence(step, allSteps)) {
            return CROSS_VERIFIED;
        }
        // 5) Agent 推断：DONE 且有 finding，但未命中事实确认/交叉验证（模型概括、未引用原文或仅单步无互证）
        if ("DONE".equals(status) && finding != null && !finding.isBlank()) {
            return AGENT_INFERRED;
        }
        // 6) 保底：证据不足
        return INSUFFICIENT;
    }

    // 剧本步骤（PLAYBOOK:*，tool_name + expected 精确匹配）且 evidence 含该事实全部关键片段
    private boolean matchesPlaybookFact(String planSource, Map<String, Object> step, String toolName,
                                        String evidence, List<PlaybookEvidenceGuard.FactSpec> factSpecs) {
        if (factSpecs == null || factSpecs.isEmpty()) {
            return false;
        }
        String expected = asString(step.get("expected"));
        for (PlaybookEvidenceGuard.FactSpec spec : factSpecs) {
            if (Objects.equals(spec.toolName(), toolName)
                    && Objects.equals(spec.expected(), expected)
                    && containsAll(evidence, spec.evidenceSnippets())) {
                return true;
            }
        }
        return false;
    }

    // 非剧本/自由计划工具步的通用关键事实锚点（工具原文含完整事实字段）
    private boolean matchesGenericAnchor(String toolName, String evidence) {
        if ("queryAccount".equals(toolName)) {
            boolean fullAccount = evidence.contains("状态：")
                    && evidence.contains("密码是否过期：")
                    && evidence.contains("令牌是否过期：");
            return fullAccount || evidence.contains("未找到账号：");
        }
        if ("queryLoginRecords".equals(toolName)) {
            return evidence.contains("登录失败，原因码：")
                    || evidence.contains("暂无登录记录")
                    || evidence.contains("登录成功");
        }
        // askHandbook 是策略依据不是事实原文，不走事实确认（引用手册原文且有其它工具互证时落交叉验证）
        return false;
    }

    // finding 是否引用了 evidence 原文片段（去空白、忽略大小写后，长度≥6 的连续片段出现在 finding 中）
    private boolean citesEvidenceText(String finding, String evidence) {
        String foldedFinding = compactLower(finding);
        String foldedEvidence = compactLower(evidence);
        if (foldedFinding.isEmpty() || foldedEvidence.isEmpty()) {
            return false;
        }
        if (foldedEvidence.length() <= MIN_CITATION_LENGTH) {
            return foldedFinding.contains(foldedEvidence);
        }
        for (int i = 0; i + MIN_CITATION_LENGTH <= foldedEvidence.length(); i++) {
            String window = foldedEvidence.substring(i, i + MIN_CITATION_LENGTH);
            if (foldedFinding.contains(window)) {
                return true;
            }
        }
        return false;
    }

    // 任务内另有至少一条不同 tool_name（且非人工步）的 DONE 成功证据步 = 多步互证
    private boolean hasOtherDoneToolEvidence(Map<String, Object> self, List<Map<String, Object>> allSteps) {
        if (allSteps == null) {
            return false;
        }
        String selfTool = asString(self.get("tool_name"));
        for (Map<String, Object> other : allSteps) {
            if (other == self) {
                continue;
            }
            String otherTool = asString(other.get("tool_name"));
            if (otherTool == null || otherTool.isBlank() || "HUMAN".equals(otherTool)
                    || Objects.equals(otherTool, selfTool)) {
                continue;
            }
            String otherStatus = asString(other.get("status"));
            String otherEvidence = asString(other.get("evidence"));
            if ("DONE".equals(otherStatus) && otherEvidence != null && !otherEvidence.isBlank()
                    && !isFailureEvidence(otherEvidence)) {
                return true;
            }
        }
        return false;
    }

    // 从 tool_audit 列表收集最新状态为 TIMEOUT/ERROR/UNKNOWN 的 step_id（同一 step 取最后一条）
    private Set<Long> collectFailedAuditStepIds(List<Map<String, Object>> toolCalls) {
        Set<Long> failed = new HashSet<>();
        if (toolCalls == null) {
            return failed;
        }
        Map<Long, String> latestStatus = new java.util.LinkedHashMap<>();
        for (Map<String, Object> call : toolCalls) {
            Long stepId = asLong(call.get("step_id"));
            if (stepId == null) {
                continue;
            }
            latestStatus.put(stepId, asString(call.get("status")));
        }
        for (Map.Entry<Long, String> entry : latestStatus.entrySet()) {
            String status = entry.getValue();
            if ("TIMEOUT".equals(status) || "ERROR".equals(status) || "UNKNOWN".equals(status)) {
                failed.add(entry.getKey());
            }
        }
        return failed;
    }

    private boolean isFailureEvidence(String evidence) {
        if (evidence == null) {
            return false;
        }
        String trimmed = evidence.trim();
        for (String prefix : FAILURE_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private boolean isNoEvidenceStatus(String status) {
        return "PENDING".equals(status) || "WAITING_HUMAN".equals(status)
                || "SKIPPED".equals(status) || "DENIED".equals(status);
    }

    private String sourceSystem(String toolName) {
        if ("queryAccount".equals(toolName) || "queryLoginRecords".equals(toolName)) {
            return "auth";
        }
        if ("askHandbook".equals(toolName)) {
            return "handbook";
        }
        if ("HUMAN".equals(toolName)) {
            return "human";
        }
        return "unknown";
    }

    private String sourceLabel(String toolName) {
        String system = sourceSystem(toolName);
        String tool = (toolName == null || toolName.isBlank()) ? "—" : toolName;
        return switch (system) {
            case "auth" -> "auth · " + tool;
            case "handbook" -> "手册 · " + tool;
            case "human" -> "人工 · " + tool;
            default -> "未知 · " + tool;
        };
    }

    private String credibilityLabel(String credibility) {
        return switch (credibility) {
            case FACT_CONFIRMED -> "事实确认";
            case CROSS_VERIFIED -> "交叉验证";
            case AGENT_INFERRED -> "Agent 推断";
            case QUERY_FAILED -> "查询失败";
            default -> "证据不足";
        };
    }

    private boolean containsAll(String text, List<String> snippets) {
        if (text == null || snippets == null) {
            return false;
        }
        for (String snippet : snippets) {
            if (!text.contains(snippet)) {
                return false;
            }
        }
        return true;
    }

    // 去掉所有空白并转小写，用于引用片段比对
    private String compactLower(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", "").toLowerCase();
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
