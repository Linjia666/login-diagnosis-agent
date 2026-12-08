package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// investigation_step 证据链表的数据访问接口：SQL 在 resources/mapper/InvestigationStepMapper.xml
// 所有标量查询（COUNT / MAX / MIN）返回 Integer，MIN 无数据时返回 null，绝不拆箱成 int
@Mapper
public interface InvestigationStepMapper {

    // 取某任务的全部步骤，按 seq 升序
    List<Map<String, Object>> selectByTaskId(@Param("taskId") long taskId);

    // 取某任务全部 PENDING 步（开局立约的计划快照），按 seq 升序
    List<Map<String, Object>> selectPendingByTaskId(@Param("taskId") long taskId);

    // 取下一个待执行步（LIMIT 1）
    List<Map<String, Object>> selectNextPending(@Param("taskId") long taskId);

    // 取当前步之后的待执行步（LIMIT 1，排除当前步）
    List<Map<String, Object>> selectNextPendingAfter(@Param("taskId") long taskId,
                                                     @Param("currentSeq") int currentSeq);

    // 取当前步之外剩余 PENDING 步的 seq/action/tool_name（给裁判当背景）
    List<Map<String, Object>> selectRemainingSteps(@Param("taskId") long taskId,
                                                   @Param("excludeStepId") long excludeStepId);

    // 取已完成步的 seq/finding（验收背景摘要）
    List<Map<String, Object>> selectDoneFindings(@Param("taskId") long taskId);

    // 按状态统计步数
    Integer countByTaskIdAndStatus(@Param("taskId") long taskId, @Param("status") String status);

    // 某工具已 DONE 或 DENIED 的步数（收尾完整性核对）
    Integer countDoneOrDeniedByTool(@Param("taskId") long taskId, @Param("toolName") String toolName);

    // 某工具已 DONE 的步数（REPLAN 时跳过重复工具）
    Integer countDoneByTool(@Param("taskId") long taskId, @Param("toolName") String toolName);

    // 人工步之前的证据核对：该工具已 DONE，或 PENDING 且 seq 小于人工步序号
    Integer countEvidenceBefore(@Param("taskId") long taskId,
                                @Param("toolName") String toolName,
                                @Param("humanSeq") int humanSeq);

    // 当前最大 seq，无记录时为 0
    Integer maxSeq(@Param("taskId") long taskId);

    // 最靠前的 PENDING 人工步序号，无则为 null
    Integer minPendingHumanSeq(@Param("taskId") long taskId);

    // 插入一步，状态固定 'PENDING'
    void insertPendingStep(@Param("taskId") long taskId,
                           @Param("seq") int seq,
                           @Param("action") String action,
                           @Param("toolName") String toolName,
                           @Param("expected") String expected);

    // 插入完整一步（状态由调用方给定）
    void insertStepFull(@Param("taskId") long taskId,
                        @Param("seq") int seq,
                        @Param("action") String action,
                        @Param("toolName") String toolName,
                        @Param("expected") String expected,
                        @Param("evidence") String evidence,
                        @Param("finding") String finding,
                        @Param("status") String status);

    // 更新一步的执行结果：状态、证据、判断一次写清
    void updateStepResult(@Param("stepId") long stepId,
                          @Param("status") String status,
                          @Param("evidence") String evidence,
                          @Param("finding") String finding);

    // REPLACE_NEXT 落地：只换内容，序号与状态不动
    void updateStepContent(@Param("stepId") long stepId,
                           @Param("action") String action,
                           @Param("toolName") String toolName,
                           @Param("expected") String expected);

    // 后续步序号全体顺延一位（seq > currentSeq）
    void shiftSeqAfter(@Param("taskId") long taskId, @Param("currentSeq") int currentSeq);

    // 指定序号及之后的步全体顺延一位（seq >= fromSeq）
    void shiftSeqAt(@Param("taskId") long taskId, @Param("fromSeq") int fromSeq);

    // 从指定序号起顺延 offset 位（REPLAN 腾位用）
    void shiftSeqFrom(@Param("taskId") long taskId,
                      @Param("offset") int offset,
                      @Param("fromSeq") int fromSeq);

    // 人工回执：等待人工的步全部置 DONE（resume 这个调用本身就是回执）
    void markWaitingHumanDone(@Param("taskId") long taskId);

    // REPLAN：剩余 PENDING 工具步整体作废标 SKIPPED，人工步不动
    void skipPendingNonHuman(@Param("taskId") long taskId);
}
