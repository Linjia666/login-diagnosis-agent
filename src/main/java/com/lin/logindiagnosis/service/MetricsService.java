package com.lin.logindiagnosis.service;

import com.lin.logindiagnosis.console.ConsoleBizException;
import com.lin.logindiagnosis.mapper.MetricsMapper;
import com.lin.logindiagnosis.task.TaskSlaPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 五期运行质量监控：所有指标均来自 MetricsMapper 的数据库 SQL 聚合（前端不估算、不编造）
// 空数据规则：分母为 0 / 区间无样本 → available=false + reason=NO_DATA（value=null，前端显示“暂无数据”）；
// 模型调用失败率/延迟未落库 → available=false + reason=NOT_STORED（不拿工具数据冒充模型数据）
@Service
public class MetricsService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String NO_DATA = "NO_DATA";
    private static final String NOT_STORED = "NOT_STORED";

    private final MetricsMapper metricsMapper;
    private final TaskSlaPolicy taskSlaPolicy;

    public MetricsService(MetricsMapper metricsMapper, TaskSlaPolicy taskSlaPolicy) {
        this.metricsMapper = metricsMapper;
        this.taskSlaPolicy = taskSlaPolicy;
    }

    // 监控总览：GET /api/metrics/overview?range=24h|7d|all
    // 只读事务：十余条聚合 SQL 在同一事务快照内读取，避免查询期间新写入导致分子分母不一致
    @Transactional(readOnly = true)
    public Map<String, Object> overview(String rangeParam) {
        String range = rangeParam == null ? "" : rangeParam.trim();
        if (!"24h".equals(range) && !"7d".equals(range) && !"all".equals(range)) {
            throw new ConsoleBizException(400, "INVALID_RANGE", "range 仅支持 24h、7d、all");
        }
        // 截断到秒：范围边界与 generated_at 保持整齐精度，不输出纳秒小数
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime start;
        if ("24h".equals(range)) {
            start = now.minusHours(24);
        } else if ("7d".equals(range)) {
            start = now.minusDays(7);
        } else {
            start = null;
        }

        // 1) 事件
        Map<String, Object> eventSummary = safeMap(metricsMapper.selectEventSummary(start));
        long totalEvents = longVal(eventSummary.get("total_events"));
        long taskCreatedEvents = longVal(eventSummary.get("task_created_events"));
        long expectedEvents = longVal(eventSummary.get("expected_events"));
        long mergedEvents = longVal(eventSummary.get("merged_events"));
        long autoCreatedTasks = longVal(eventSummary.get("auto_created_tasks"));
        List<Map<String, Object>> failReasonRows = safeList(metricsMapper.countEventsByFailReason(start));
        List<Map<String, Object>> processStatusRows = safeList(metricsMapper.countEventsByProcessStatus(start));

        // 2) 任务
        long overdueSeconds = taskSlaPolicy.overdueSeconds();
        Map<String, Object> taskSummary = safeMap(metricsMapper.selectTaskSummary(start, overdueSeconds));
        long totalTasks = longVal(taskSummary.get("total_tasks"));
        long concludedTasks = longVal(taskSummary.get("concluded_tasks"));
        long budgetFailed = longVal(taskSummary.get("budget_failed_tasks"));
        long waitingTasks = longVal(taskSummary.get("waiting_tasks"));
        long longWaitingOverdue = longVal(taskSummary.get("long_waiting_overdue"));
        Map<String, Object> autoSummary = safeMap(metricsMapper.selectAutoCompletion(start));
        long autoTaskTotal = longVal(autoSummary.get("auto_task_total"));
        long autoCompleted = longVal(autoSummary.get("auto_completed"));
        long autoConcludedAll = longVal(autoSummary.get("auto_concluded_all"));
        long autoConcludedWithHuman = longVal(autoSummary.get("auto_concluded_with_human"));
        Map<String, Object> humanSummary = safeMap(metricsMapper.selectHumanIntervention(start));
        long humanIntervened = longVal(humanSummary.get("human_intervened"));
        long humanDen = longVal(humanSummary.get("total_tasks"));
        List<Map<String, Object>> statusRows = safeList(metricsMapper.countTasksByStatus(start));

        // 3) 诊断时长（仅 CONCLUDED，updated_at - created_at 秒）
        Map<String, Object> durationSummary = safeMap(metricsMapper.selectConcludedDurationSummary(start));
        long concludedCount = longVal(durationSummary.get("concluded_count"));
        long durationSumSeconds = longVal(durationSummary.get("duration_sum_seconds"));
        Map<String, Object> medianRow = safeMap(metricsMapper.selectConcludedDurationMedian(start));
        Double medianSeconds = doubleObj(medianRow.get("median_seconds"));

        // 4) 工具调用
        Map<String, Object> toolSummary = safeMap(metricsMapper.selectToolSummary(start));
        long toolCalls = longVal(toolSummary.get("tool_calls"));
        long tasksWithTools = longVal(toolSummary.get("tasks_with_tools"));
        long toolFailed = longVal(toolSummary.get("tool_failed"));
        long durationSumMs = longVal(toolSummary.get("duration_sum_ms"));
        long durationSamples = longVal(toolSummary.get("duration_samples"));
        List<Map<String, Object>> toolRows = safeList(metricsMapper.selectToolStatsByName(start));

        // 5) 护栏触发次数（五期落库，历史不回填）
        long guardrailCount = longVal(metricsMapper.countGuardrailOverrides(start));

        Map<String, Object> metrics = new LinkedHashMap<>();

        metrics.put("events_total", countMetric("events_total", "区间事件总数",
                totalEvents, null, "条",
                "区间内 login_event 记录数，按 received_at 过滤；无记录时显示暂无数据",
                List.of("login_event"), null));

        metrics.put("auto_created_rate", rateMetric("auto_created_rate", "自动建单率",
                taskCreatedEvents, expectedEvents, "%",
                "TASK_CREATED 事件 / 应建单原因事件（ACCOUNT_LOCKED、TOKEN_EXPIRED、PASSWORD_EXPIRED）；防风暴合并事件仍记 TASK_CREATED，故另单列合并数",
                List.of("login_event"), null));

        Map<String, Object> mergedExtra = new LinkedHashMap<>();
        mergedExtra.put("auto_created_tasks", autoCreatedTasks);
        metrics.put("merged_events", sampleCountMetric("merged_events", "防风暴合并事件数",
                mergedEvents, taskCreatedEvents, "条",
                "is_merged 口径：同 task_id 的多个事件中 id 非最小的那条；分母为 TASK_CREATED 事件数（样本基底）",
                List.of("login_event"), mergedExtra));

        Map<String, Object> autoExtra = new LinkedHashMap<>();
        autoExtra.put("auto_task_total", autoTaskTotal);
        autoExtra.put("auto_concluded_all", autoConcludedAll);
        autoExtra.put("auto_concluded_with_human", autoConcludedWithHuman);
        metrics.put("auto_completed_rate", rateMetric("auto_completed_rate", "自动完成率",
                autoCompleted, autoTaskTotal, "%",
                "自动任务（口径 A：user_id='system' 且 plan_source LIKE 'PLAYBOOK:%'）中 status=CONCLUDED 且不存在任何 HUMAN 步的占比；LLM_FREE 与历史未绑定计划不计入",
                List.of("investigation_task", "investigation_step"), autoExtra));

        metrics.put("human_intervention_rate", rateMetric("human_intervention_rate", "人工介入率",
                humanIntervened, humanDen, "%",
                "曾进入人工环节的任务 / 任务总数：waiting_since 非空（当前挂起）或存在 HUMAN 步且状态为 DONE/WAITING_HUMAN/DENIED（waiting_since 离开即清空，历史任务靠 HUMAN 步追溯）；HUMAN 步仅 PENDING/SKIPPED 不计",
                List.of("investigation_task", "investigation_step"), null));

        Map<String, Object> durationExtra = new LinkedHashMap<>();
        durationExtra.put("median_seconds", round(medianSeconds, 2));
        durationExtra.put("updated_at_proxy", true);
        // 注意：不要写成 double / Double 混用的三元表达式，否则空库（concludedCount=0）会触发自动拆箱 NPE
        Double avgDurationSeconds = null;
        if (concludedCount > 0) {
            avgDurationSeconds = durationSumSeconds > 0
                    ? Math.round(durationSumSeconds * 100.0 / concludedCount) / 100.0
                    : 0.0;
        }
        metrics.put("avg_diagnosis_duration", avgMetric("avg_diagnosis_duration", "平均诊断时长",
                avgDurationSeconds,
                durationSumSeconds, concludedCount, "秒",
                "CONCLUDED 任务 updated_at - created_at 的均值（分子为总秒数，分母为任务数）；局限：updated_at 是最近行更新时间代理（转派/认领等也会刷新），无独立 concluded_at；时间列差值不受时区显示影响",
                List.of("investigation_task"), durationExtra));

        metrics.put("task_failure_rate", rateMetric("task_failure_rate", "任务失败率",
                budgetFailed, totalTasks, "%",
                "status=BUDGET_EXCEEDED 的任务数 / 区间任务总数（created_at 过滤）",
                List.of("investigation_task"), null));

        Map<String, Object> waitingExtra = new LinkedHashMap<>();
        waitingExtra.put("waiting_tasks", waitingTasks);
        waitingExtra.put("overdue_seconds", overdueSeconds);
        waitingExtra.put("note", "当前快照：区间内创建的任务中，查询时刻仍处于 WAITING_HUMAN 且等待时长超过 SLA 超时阈值");
        metrics.put("long_waiting_overdue", sampleCountMetric("long_waiting_overdue", "长期等待超时数",
                longWaitingOverdue, totalTasks, "条",
                "区间任务（created_at 过滤）中当前仍 WAITING_HUMAN 且 TIMESTAMPDIFF(SECOND, waiting_since, NOW()) > " + overdueSeconds + " 秒的任务数（当前快照，更早创建的任务不计入本区间）；分母为区间任务总数（样本基底）",
                List.of("investigation_task"), waitingExtra));

        metrics.put("tool_calls_total", countMetric("tool_calls_total", "工具调用总次数",
                toolCalls, null, "次",
                "区间内 tool_audit 调用记录数，按 created_at 过滤",
                List.of("tool_audit"), null));

        metrics.put("tool_avg_calls_per_task", avgMetric("tool_avg_calls_per_task", "平均每任务工具次数",
                tasksWithTools > 0 ? Math.round(toolCalls * 100.0 / tasksWithTools) / 100.0 : null,
                toolCalls, tasksWithTools, "次/任务",
                "分子为工具调用总数，分母为有工具调用记录的 distinct task_id 数（task_id 为空的调用只计入分子）",
                List.of("tool_audit"), null));

        metrics.put("tool_failure_rate", rateMetric("tool_failure_rate", "工具调用失败率",
                toolFailed, toolCalls, "%",
                "status <> 'OK' 的调用数（TIMEOUT/ERROR/UNKNOWN 均算失败）/ 工具调用总数",
                List.of("tool_audit"), null));

        metrics.put("tool_avg_duration", avgMetric("tool_avg_duration", "工具平均耗时",
                durationSamples > 0 ? Math.round(durationSumMs * 10.0 / durationSamples) / 10.0 : null,
                durationSumMs, durationSamples, "毫秒",
                "分子为 duration_ms 总和，分母为非空 duration_ms 样本数",
                List.of("tool_audit"), null));

        // 护栏触发次数：按 audit_log.created_at 过滤（真实触发时间）；分母 totalTasks 只作样本基底。
        // 注意：旧任务在区间内被人工恢复执行也可能触发护栏，所以“区间内无新建任务但确有触发”时必须正常显示次数，不能判成暂无数据
        Map<String, Object> guardrailExtra = new LinkedHashMap<>();
        guardrailExtra.put("history_backfill", false);
        guardrailExtra.put("note", "历史护栏触发未落库未回填，仅统计本版本上线后的 audit_log 记录（STEP_FINDING_OVERRIDE + CONCLUSION_BLOCK）；分母为区间任务总数（仅作样本基底，不代表触发上限）");
        boolean guardrailAvailable = guardrailCount > 0 || totalTasks > 0;
        metrics.put("guardrail_triggers", metric("guardrail_triggers", "护栏触发次数",
                guardrailAvailable ? (double) guardrailCount : null,
                guardrailCount, totalTasks, "次", guardrailAvailable, guardrailAvailable ? null : NO_DATA,
                "audit_log 中 action=GUARDRAIL_OVERRIDE 的记录数（按 created_at 过滤，含步骤 finding 覆盖与收尾拦截两类）；分母为区间任务总数（样本基底，旧任务区间内触发时分子可大于分母）；历史不回填",
                List.of("audit_log", "investigation_task"), guardrailExtra));

        // 模型调用维度：未落库，只按事实标注 NOT_STORED，不估算也不拿工具数据冒充
        metrics.put("model_call_failure_rate", notStoredMetric("model_call_failure_rate", "模型调用失败率", "%",
                "模型每次调用的成功/失败结果未落库（仅 Langfuse 外部观测），暂无数据"));
        metrics.put("model_call_latency", notStoredMetric("model_call_latency", "模型调用平均延迟", "毫秒",
                "模型每次调用的耗时未落库（仅 Langfuse 外部观测），暂无数据"));

        Map<String, Object> distributions = new LinkedHashMap<>();
        distributions.put("event_fail_reason", keyCountDistribution(failReasonRows, totalEvents,
                List.of("login_event")));
        distributions.put("event_process_status", keyCountDistribution(processStatusRows, totalEvents,
                List.of("login_event")));
        distributions.put("task_status", keyCountDistribution(statusRows, totalTasks,
                List.of("investigation_task")));
        distributions.put("tool_by_name", toolDistribution(toolRows, toolCalls));
        distributions.put("model_by_binding", modelBindingDistribution(
                safeList(metricsMapper.selectModelBindingStats(start)), totalTasks));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("range", range);
        result.put("range_start", start == null ? null : start.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        result.put("range_end", now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        result.put("generated_at", now.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        result.put("sla_overdue_seconds", overdueSeconds);
        result.put("sla_overdue_minutes", overdueSeconds / 60);
        result.put("metrics", metrics);
        result.put("distributions", distributions);
        result.put("trends", buildTrends(range, start, now.toLocalDate()));
        return result;
    }

    // 趋势：按天事件数 / 建单数 / 完成数；24h 从范围起始日、7d 近 7 个自然日、all 近 30 个自然日
    private Map<String, Object> buildTrends(String range, LocalDateTime rangeStart, LocalDate today) {
        LocalDate startDate;
        if ("all".equals(range)) {
            startDate = today.minusDays(29);
        } else if ("7d".equals(range)) {
            startDate = today.minusDays(6);
        } else {
            startDate = rangeStart.toLocalDate();
        }
        LocalDateTime trendStart = startDate.atStartOfDay();
        Map<String, Long> eventsByDay = toDayCountMap(metricsMapper.trendEvents(trendStart));
        Map<String, Long> createdByDay = toDayCountMap(metricsMapper.trendTasksCreated(trendStart));
        Map<String, Long> concludedByDay = toDayCountMap(metricsMapper.trendTasksConcluded(trendStart));

        List<Map<String, Object>> days = new ArrayList<>();
        boolean anyData = false;
        long totalEvents = 0;
        long totalCreated = 0;
        long totalConcluded = 0;
        for (LocalDate d = startDate; !d.isAfter(today); d = d.plusDays(1)) {
            String key = d.format(DATE_FMT);
            long events = eventsByDay.getOrDefault(key, 0L);
            long created = createdByDay.getOrDefault(key, 0L);
            long concluded = concludedByDay.getOrDefault(key, 0L);
            if (events > 0 || created > 0 || concluded > 0) {
                anyData = true;
            }
            // 合计由后端按分桶明细累加下发，前端只负责展示不自行求和
            totalEvents += events;
            totalCreated += created;
            totalConcluded += concluded;
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", key);
            point.put("events", events);
            point.put("tasks_created", created);
            point.put("tasks_concluded", concluded);
            days.add(point);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("events", totalEvents);
        totals.put("tasks_created", totalCreated);
        totals.put("tasks_concluded", totalConcluded);
        Map<String, Object> trends = new LinkedHashMap<>();
        trends.put("available", anyData);
        trends.put("start_date", startDate.format(DATE_FMT));
        trends.put("end_date", today.format(DATE_FMT));
        trends.put("days", days);
        trends.put("totals", totals);
        trends.put("source_tables", List.of("login_event", "investigation_task"));
        trends.put("note", "按自然日分桶：24h 从范围起始日零点到今日；7d 近 7 个自然日；all 近 30 个自然日。自然日分桶合计与滚动窗口（24h/7d）指标口径略有差异；完成数按 updated_at 日期（结论时间代理口径）");
        return trends;
    }

    private Map<String, Long> toDayCountMap(List<Map<String, Object>> rows) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object day = row.get("day");
            if (day != null) {
                map.put(String.valueOf(day), longVal(row.get("cnt")));
            }
        }
        return map;
    }

    // 事件/任务状态分布（key + count + percentage）；total=0 时 items 为空，前端显示暂无数据
    private Map<String, Object> keyCountDistribution(List<Map<String, Object>> rows, long total,
                                                     List<String> sources) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (total > 0) {
            for (Map<String, Object> row : rows) {
                long count = longVal(row.get("cnt"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", row.get("k"));
                item.put("count", count);
                item.put("percentage", pct(count, total));
                items.add(item);
            }
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("total", total);
        block.put("items", items);
        block.put("source_tables", sources);
        return block;
    }

    // 按工具名分布：调用数、失败数、失败率、平均耗时、调用占比
    private Map<String, Object> toolDistribution(List<Map<String, Object>> rows, long totalCalls) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (totalCalls > 0) {
            for (Map<String, Object> row : rows) {
                long calls = longVal(row.get("calls"));
                long failed = longVal(row.get("failed"));
                long sumMs = longVal(row.get("duration_sum_ms"));
                long samples = longVal(row.get("duration_samples"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("tool_name", row.get("tool_name"));
                item.put("calls", calls);
                item.put("failed", failed);
                item.put("failure_rate", calls > 0 ? pct(failed, calls) : null);
                item.put("avg_duration_ms", samples > 0 ? round(sumMs / (double) samples, 1) : null);
                item.put("percentage", pct(calls, totalCalls));
                items.add(item);
            }
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("total", totalCalls);
        block.put("items", items);
        block.put("source_tables", List.of("tool_audit"));
        return block;
    }

    // 模型绑定维度：任务数与完成率（不是模型调用成功率，页面分开标注）
    private Map<String, Object> modelBindingDistribution(List<Map<String, Object>> rows, long totalTasks) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (totalTasks > 0) {
            for (Map<String, Object> row : rows) {
                Long configId = longObj(row.get("model_config_id"));
                Integer version = intObj(row.get("model_version"));
                String configName = row.get("model_config_name") == null ? null : String.valueOf(row.get("model_config_name"));
                long taskCount = longVal(row.get("task_count"));
                long concludedCount = longVal(row.get("concluded_count"));
                String label;
                if (configId == null) {
                    label = "历史未绑定";
                } else if (configName == null) {
                    label = "已删除配置 #" + configId + "（v" + version + "）";
                } else {
                    label = configName + "（#" + configId + " / v" + version + "）";
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("label", label);
                item.put("model_config_id", configId);
                item.put("model_version", version);
                item.put("model_config_name", configName);
                item.put("task_count", taskCount);
                item.put("concluded_count", concludedCount);
                item.put("completion_rate", taskCount > 0 ? pct(concludedCount, taskCount) : null);
                item.put("percentage", totalTasks > 0 ? pct(taskCount, totalTasks) : null);
                items.add(item);
            }
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("total", totalTasks);
        block.put("items", items);
        block.put("source_tables", List.of("investigation_task", "model_config"));
        block.put("note", "按任务建单时绑定的 model_config_id/model_version 分组；完成率 = 该组 CONCLUDED 任务数 / 该组任务数，不代表模型调用成功率");
        return block;
    }

    // 百分比率指标：分母为 0 → 暂无数据（value=null）
    private Map<String, Object> rateMetric(String key, String label, long numerator, long denominator,
                                           String unit, String description, List<String> sources,
                                           Map<String, Object> extra) {
        boolean available = denominator > 0;
        Double value = available ? pct(numerator, denominator) : null;
        return metric(key, label, value, numerator, denominator, unit, available,
                available ? null : NO_DATA, description, sources, extra);
    }

    // 均值/比值指标：value 由分子分母算出，分母为 0 或 value 为 null → 暂无数据
    private Map<String, Object> avgMetric(String key, String label, Double value, long numerator, long denominator,
                                          String unit, String description, List<String> sources,
                                          Map<String, Object> extra) {
        boolean available = denominator > 0 && value != null;
        return metric(key, label, available ? value : null, numerator, denominator, unit, available,
                available ? null : NO_DATA, description, sources, extra);
    }

    // 计数指标（无分母）：计数 > 0 才算有数据，count=0 时显示暂无数据
    private Map<String, Object> countMetric(String key, String label, long count, Long denominator, String unit,
                                            String description, List<String> sources,
                                            Map<String, Object> extra) {
        boolean available = count > 0;
        return metric(key, label, available ? (double) count : null, count,
                denominator, unit, available, available ? null : NO_DATA, description, sources, extra);
    }

    // 带样本基底的计数指标：样本 > 0 时可显示真实 0；样本为 0 显示暂无数据
    private Map<String, Object> sampleCountMetric(String key, String label, long count, long sampleBase,
                                                  String unit, String description, List<String> sources,
                                                  Map<String, Object> extra) {
        boolean available = sampleBase > 0;
        return metric(key, label, available ? (double) count : null, count, sampleBase, unit, available,
                available ? null : NO_DATA, description, sources, extra);
    }

    // 未落库指标：value/numerator/denominator 一律 null，reason=NOT_STORED
    private Map<String, Object> notStoredMetric(String key, String label, String unit, String description) {
        return metric(key, label, null, null, null, unit, false, NOT_STORED, description, List.of(), null);
    }

    // 统一指标结构：value/numerator/denominator/available/reason/description/source_tables
    private Map<String, Object> metric(String key, String label, Double value, Number numerator, Number denominator,
                                       String unit, boolean available, String reason, String description,
                                       List<String> sources, Map<String, Object> extra) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("value", value);
        item.put("numerator", numerator);
        item.put("denominator", denominator);
        item.put("unit", unit);
        item.put("available", available);
        item.put("reason", reason);
        item.put("description", description);
        item.put("source_tables", sources);
        if (extra != null) {
            item.put("extra", extra);
        }
        return item;
    }

    private double pct(long numerator, long denominator) {
        return Math.round(numerator * 10000.0 / denominator) / 100.0;
    }

    private Double round(Double value, int digits) {
        if (value == null) {
            return null;
        }
        double factor = Math.pow(10, digits);
        return Math.round(value * factor) / factor;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> safeMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> safeList(Object value) {
        if (value instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return new ArrayList<>();
    }

    private long longVal(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private Long longObj(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer intObj(Object value) {
        Long l = longObj(value);
        return l == null ? null : l.intValue();
    }

    private Double doubleObj(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
