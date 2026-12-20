package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

// 登录失败事件表的数据访问接口：SQL 在 resources/mapper/LoginEventMapper.xml
// 查询结果统一返回 Map（property 与列名同名），保证 JSON 里的 key 仍是数据库列名
@Mapper
public interface LoginEventMapper {

    // 落一条事件：process_status 由 SQL 常量写 'RECEIVED'，本期不做后续处理
    int insertEvent(@Param("eventId") String eventId,
                    @Param("username") String username,
                    @Param("failReason") String failReason,
                    @Param("tokenId") String tokenId,
                    @Param("traceId") String traceId,
                    @Param("occurredAt") LocalDateTime occurredAt);

    // 按 event_id 查：去重/冲突判定用（基础字段，不含视图计算列）
    Map<String, Object> selectByEventId(@Param("eventId") String eventId);

    // 事件列表（页面用）：username/status 都可空；带 is_merged、reprocess_allowed 计算列；
    // 收到时间倒序，同秒用 id 兜底，保证顺序稳定
    List<Map<String, Object>> selectEvents(@Param("username") String username,
                                           @Param("status") String status,
                                           @Param("limit") int limit);

    // 事件详情（页面用）：在列表字段基础上补 is_merged、reprocess_allowed、关联任务状态/结论
    Map<String, Object> selectEventDetail(@Param("eventId") String eventId);

    // 反查某任务的全部来源事件（同 task_id，按 id 升序，带 is_merged 计算列）：任务详情用
    List<Map<String, Object>> selectEventsByTaskId(@Param("taskId") long taskId);

    // 可靠性统计：各 process_status 计数（由数据库 SQL 聚合，前端不估算）
    List<Map<String, Object>> countByStatus();

    // 可靠性统计：最近一小时收到的事件数（按数据库 received_at 与 NOW() 比较）
    Long countLastHour();

    // 未处理事件：RECEIVED / CREATE_FAILED 且还没挂任务的，按 id 升序（先到先处理）
    List<Map<String, Object>> selectUnprocessed(@Param("limit") int limit);

    // 防风暴查询：同 username + 同 fail_reason 的事件里，已有任务且该任务未完结（不是 CONCLUDED / BUDGET_EXCEEDED）的 task_id
    // 以 login_event 为索引联表核对任务状态，不做 problem 文本模糊匹配
    Long selectActiveTaskId(@Param("username") String username,
                            @Param("failReason") String failReason);

    // 处理结果回写：建单成功（复用或新建）→ TASK_CREATED + 回填 task_id + 记处理时间
    int markTaskCreated(@Param("id") long id, @Param("taskId") long taskId);

    // 处理结果回写：按规则不建单 → IGNORED + 记处理时间
    int markIgnored(@Param("id") long id);

    // 处理结果回写：建单过程异常 → CREATE_FAILED + 错误信息（截断 500）+ 记处理时间
    int markCreateFailed(@Param("id") long id, @Param("processError") String processError);
}
