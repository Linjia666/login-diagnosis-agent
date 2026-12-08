package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// agent_memory 表的数据访问接口：SQL 在 resources/mapper/AgentMemoryMapper.xml
@Mapper
public interface AgentMemoryMapper {

    // 查这个 key 当前生效的那一行（同租户、同用户、同 Agent、同 key）
    List<Map<String, Object>> selectActive(@Param("userId") String userId,
                                           @Param("agentId") String agentId,
                                           @Param("key") String key);

    // 有旧版本：标记为 SUPERSEDED（被替代），行保留
    void markSuperseded(@Param("id") long id);

    // 插入新版本行
    void insertMemory(@Param("memoryId") String memoryId,
                      @Param("userId") String userId,
                      @Param("agentId") String agentId,
                      @Param("type") String type,
                      @Param("key") String key,
                      @Param("value") String value,
                      @Param("description") String description,
                      @Param("sourceType") String sourceType,
                      @Param("version") int version);

    // 取某个 key 当前生效的记忆（只认 ACTIVE 且没过期的）
    List<Map<String, Object>> findActive(@Param("userId") String userId,
                                         @Param("agentId") String agentId,
                                         @Param("key") String key);

    // 取某个 key 的完整版本历史（审计和回溯用）
    List<Map<String, Object>> history(@Param("userId") String userId,
                                     @Param("agentId") String agentId,
                                     @Param("key") String key);

    // 取某个用户在某个 Agent 下全部生效的记忆（召回时一次全捞）
    List<Map<String, Object>> findAllActive(@Param("userId") String userId,
                                            @Param("agentId") String agentId);
}
