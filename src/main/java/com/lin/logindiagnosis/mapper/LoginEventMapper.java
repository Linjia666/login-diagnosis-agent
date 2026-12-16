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
}
