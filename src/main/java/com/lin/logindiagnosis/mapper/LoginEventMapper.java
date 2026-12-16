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

    // 按 event_id 查：去重/冲突判定与单条查询都用它
    Map<String, Object> selectByEventId(@Param("eventId") String eventId);

    // 某账号最近事件：按收到时间倒序（同秒用 id 兜底）
    List<Map<String, Object>> selectByUsername(@Param("username") String username,
                                               @Param("limit") int limit);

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
