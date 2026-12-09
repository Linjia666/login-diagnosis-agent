package com.lin.authservice.mapper;

import com.lin.authservice.model.AuthToken;
import org.apache.ibatis.annotations.Param;

// 令牌数据访问：签发、按 id 查询、按用户查最新令牌。到期时间由 SQL 按 NOW()+2 小时算，应用层不碰时钟口径
public interface TokenMapper {

    // 签发令牌：issued_at=NOW()，expires_at=NOW()+2 小时，issuedTraceId 关联签发那次登录的 trace
    void insertToken(@Param("id") String id,
                     @Param("username") String username,
                     @Param("issuedTraceId") String issuedTraceId);

    // 按 id 查令牌：查不到返回 null（无效令牌）
    AuthToken selectById(@Param("id") String id);

    // 查某用户最新签发的令牌（内部账号视图推导 tokenExpired 用）：没有返回 null
    AuthToken selectLatestByUsername(@Param("username") String username);

    // 把某用户最新令牌立即置过期（管理员演示口）：返回实际更新行数
    int expireLatestByUsername(@Param("username") String username);
}