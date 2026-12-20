package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// investigation_task 主表的数据访问接口：SQL 在 resources/mapper/InvestigationTaskMapper.xml
@Mapper
public interface InvestigationTaskMapper {

    // 建任务行；自增主键回填到入参 Map 的 id 键上（useGeneratedKeys）
    int insertTask(Map<String, Object> param);

    // 记录计划来源：PLAYBOOK:剧本编号 / LLM_FREE
    void updatePlanSource(@Param("planSource") String planSource, @Param("id") long id);

    // 状态机推进一步
    void updateStatus(@Param("status") String status, @Param("id") long id);

    // 任务主表一行
    Map<String, Object> selectById(@Param("id") long id);

    // 收尾回填：结论、未完成事项、状态
    void updateConclusion(@Param("conclusion") String conclusion,
                          @Param("openItems") String openItems,
                          @Param("status") String status,
                          @Param("id") long id);

    // 工作台列表：userId / status 可选过滤，按 id 倒序
    List<Map<String, Object>> listTasks(@Param("userId") String userId, @Param("status") String status);

    // 4b 列表筛选版：userId/status 之外支持 assignee（me 已由服务层解析成用户名 / unassigned / 具体用户名）与只查等待人工
    List<Map<String, Object>> listTasksFiltered(@Param("userId") String userId,
                                                @Param("status") String status,
                                                @Param("assignee") String assignee,
                                                @Param("onlyWaiting") boolean onlyWaiting);

    // 4b 认领（条件更新）：仅当 assignee 为空（NULL 或空串）时认领给自己并记 assigned_at；返回 0 表示已被他人抢先认领
    int claimIfUnassigned(@Param("id") long id, @Param("assignee") String assignee);

    // 4b 强制认领（ADMIN）/ 转派共用：直接写 assignee 与 assigned_at
    int updateAssignee(@Param("id") long id, @Param("assignee") String assignee);
}
