package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

// 五期运行质量监控：只读聚合查询接口，SQL 全部在 resources/mapper/MetricsMapper.xml
// 约定：start 为 null 表示 range=all（不加起始时间条件）；所有返回字段都是数据库真实统计结果
@Mapper
public interface MetricsMapper {

    // 事件接入聚合：total_events / task_created_events / expected_events / merged_events / auto_created_tasks
    // 时间字段 login_event.received_at（与库内 NOW() 同钟）
    Map<String, Object> selectEventSummary(@Param("start") LocalDateTime start);

    // 事件按 fail_reason 分布（区间内 received_at）
    List<Map<String, Object>> countEventsByFailReason(@Param("start") LocalDateTime start);

    // 事件按 process_status 分布（区间内 received_at）
    List<Map<String, Object>> countEventsByProcessStatus(@Param("start") LocalDateTime start);

    // 任务状态聚合：total_tasks / concluded_tasks / budget_failed_tasks / waiting_tasks / long_waiting_overdue
    // 时间字段 investigation_task.created_at；长期等待超时阈值由 TaskSlaPolicy 传入
    Map<String, Object> selectTaskSummary(@Param("start") LocalDateTime start,
                                          @Param("overdueSeconds") long overdueSeconds);

    // 自动任务聚合（口径 A：user_id='system' AND plan_source LIKE 'PLAYBOOK:%'）
    // auto_task_total / auto_completed（CONCLUDED 且无 HUMAN 步）/ auto_concluded_all / auto_concluded_with_human
    Map<String, Object> selectAutoCompletion(@Param("start") LocalDateTime start);

    // 人工介入聚合：total_tasks / human_intervened（waiting_since 非空 或 存在 HUMAN 步 DONE/WAITING_HUMAN/DENIED）
    Map<String, Object> selectHumanIntervention(@Param("start") LocalDateTime start);

    // 任务当前状态分布（区间内 created_at 的任务）
    List<Map<String, Object>> countTasksByStatus(@Param("start") LocalDateTime start);

    // CONCLUDED 任务诊断时长汇总：concluded_count / duration_sum_seconds（均值由 service 层按分子分母折算）
    // 时长口径：updated_at - created_at（秒），updated_at 为最近更新时间代理
    Map<String, Object> selectConcludedDurationSummary(@Param("start") LocalDateTime start);

    // CONCLUDED 任务诊断时长中位数（MySQL 8+ 窗口函数，奇数取中间，偶数取中间两值均值）
    Map<String, Object> selectConcludedDurationMedian(@Param("start") LocalDateTime start);

    // 按 model_config_id/model_version 分组的任务数与完成数
    List<Map<String, Object>> selectModelBindingStats(@Param("start") LocalDateTime start);

    // 工具调用汇总：tool_calls / tasks_with_tools / tool_failed / duration_sum_ms / duration_samples（均耗由 service 层折算）
    Map<String, Object> selectToolSummary(@Param("start") LocalDateTime start);

    // 按工具名分组的调用数 / 失败数 / 耗时（service 层折算失败率与均耗）
    List<Map<String, Object>> selectToolStatsByName(@Param("start") LocalDateTime start);

    // 护栏触发次数：audit_log 中 GUARDRAIL_OVERRIDE（五期新增落库，历史不回填）
    Long countGuardrailOverrides(@Param("start") LocalDateTime start);

    // 趋势：按天事件数（login_event.received_at）
    List<Map<String, Object>> trendEvents(@Param("start") LocalDateTime start);

    // 趋势：按天建单数（investigation_task.created_at）
    List<Map<String, Object>> trendTasksCreated(@Param("start") LocalDateTime start);

    // 趋势：按天完成数（status='CONCLUDED' 按 updated_at 日期，代理结论时间）
    List<Map<String, Object>> trendTasksConcluded(@Param("start") LocalDateTime start);
}
