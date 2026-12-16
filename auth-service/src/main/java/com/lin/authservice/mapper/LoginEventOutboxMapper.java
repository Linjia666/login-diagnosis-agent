package com.lin.authservice.mapper;

import com.lin.authservice.model.LoginEventOutbox;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 登录失败事件发件箱的数据访问接口：只声明方法，SQL 全部在 resources/mapper/LoginEventOutboxMapper.xml。
 *
 * 注意 markFailed 的口径：newRetryCount / newStatus 由调用方（发送器）在 Java 里算好再传入，
 * 不在 SQL 里做 retry_count = retry_count + 1 之类的自增计算——MySQL 单表 UPDATE 从左到右求值，
 * CASE 里读到的是已经自增过的值，会把第 9 次失败误判成"达到上限"提前标 DEAD。
 */
@Mapper
public interface LoginEventOutboxMapper {

    // 事件入箱：与登录记录同一事务，occurred_at 由 SQL 用 NOW() 生成
    void insertPending(@Param("eventId") String eventId,
                       @Param("eventType") String eventType,
                       @Param("username") String username,
                       @Param("failReason") String failReason,
                       @Param("tokenId") String tokenId,
                       @Param("traceId") String traceId);

    // 取待投递事件：按 id 升序（先发生先投递），最多 limit 条
    List<LoginEventOutbox> selectPending(@Param("limit") int limit);

    // 投递成功：状态置 DELIVERED，记投递时间
    int markDelivered(@Param("id") long id);

    // 投递失败：retry_count 与 status 均由调用方算好传入，last_error 一并写入
    int markFailed(@Param("id") long id,
                   @Param("retryCount") int retryCount,
                   @Param("status") String status,
                   @Param("lastError") String lastError);
}
