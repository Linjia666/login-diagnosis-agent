package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// chat_memory_snapshot 表的数据访问接口：SQL 在 resources/mapper/ChatMemorySnapshotMapper.xml
@Mapper
public interface ChatMemorySnapshotMapper {

    // 取最新版本的消息 JSON（只一行；没有则空列表）
    List<String> selectLatestMessages(@Param("memoryId") String memoryId);

    // 当前最大版本号，无记录时为 0（COALESCE 保证不为 null）
    int maxVersion(@Param("memoryId") String memoryId);

    // 新增一个版本行，永不覆盖旧版本
    void insertSnapshot(@Param("memoryId") String memoryId,
                        @Param("version") int version,
                        @Param("messages") String messages);

    // 删掉这个会话的全部版本
    void deleteByMemoryId(@Param("memoryId") String memoryId);
}
