package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// 工具调用审计表的数据访问接口：SQL 在 resources/mapper/ToolAuditMapper.xml
@Mapper
public interface ToolAuditMapper {

    // 落一行审计：task_id / step_id 允许为空（resume 复查这类非步骤调用 step_id 为 null）
    void insertAudit(@Param("taskId") Long taskId,
                     @Param("stepId") Long stepId,
                     @Param("toolName") String toolName,
                     @Param("target") String target,
                     @Param("status") String status,
                     @Param("durationMs") Long durationMs,
                     @Param("outputSize") Integer outputSize,
                     @Param("error") String error);

    // 任务详情用：某任务的全部审计行，按 id 升序
    List<Map<String, Object>> selectByTaskId(@Param("taskId") long taskId);
}
