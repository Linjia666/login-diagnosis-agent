package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

// email_log 表的数据访问接口：SQL 在 resources/mapper/EmailLogMapper.xml
@Mapper
public interface EmailLogMapper {

    // 记一行邮件日志：SENT / FAILED / SKIPPED_DUPLICATE
    void insertLog(@Param("userId") String userId,
                   @Param("recipient") String recipient,
                   @Param("subject") String subject,
                   @Param("conclusionExcerpt") String conclusionExcerpt,
                   @Param("status") String status,
                   @Param("detail") String detail);

    // 防重判断：窗口（分钟）内该用户往该邮箱成功发送的次数
    int countSentRecently(@Param("userId") String userId,
                          @Param("recipient") String recipient,
                          @Param("windowMinutes") int windowMinutes);
}
