package com.lin.authservice.mapper;

import com.lin.authservice.model.Account;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

// 账号与登录记录的数据访问接口：只声明方法，SQL 全部在 resources/mapper/AccountMapper.xml
@Mapper
public interface AccountMapper {

    // 注册前查重：同名账号数量
    int countByUsername(@Param("username") String username);

    // 注册：密码只存哈希，改密时间/过期时间由数据库 NOW() 计算
    void insertAccount(@Param("username") String username, @Param("passwordHash") String passwordHash);

    // 登录裁决用的账号视图：锁定是否仍有效、密码是否过期都由 SQL 算好
    Account selectAccountView(@Param("username") String username);

    // 锁定已到期：自动解锁，计数清零
    void unlock(@Param("username") String username);

    // 禁用账号：status 置 DISABLED（不动失败计数与锁定时间）。
    // 返回影响行数仅供并发兜底判断，正常路径的成败由调用方按 status 判断
    int disable(@Param("username") String username);

    // 启用账号：仅把 DISABLED 还原为 NORMAL，其他字段不动
    int enable(@Param("username") String username);

    // 第三次错密：当场锁定 30 分钟
    void lock(@Param("username") String username, @Param("failedCount") int failedCount);

    // 未达阈值：只累加失败次数
    void updateFailedCount(@Param("username") String username, @Param("failedCount") int failedCount);

    // 密码正确：失败计数清零
    void resetFailedCount(@Param("username") String username);

    // 每一次登录尝试（成败、含查无此人）都留痕
    void insertLoginRecord(@Param("username") String username,
                           @Param("success") int success,
                           @Param("failReason") String failReason,
                           @Param("ip") String ip,
                           @Param("traceId") String traceId);

    // 写登录记录（带令牌关联）：/me 过期校验与登录成功时用，token_id 串起"令牌—事件"证据链
    void insertLoginRecordWithToken(@Param("username") String username, @Param("success") int success,
                                    @Param("failReason") String failReason, @Param("ip") String ip,
                                    @Param("traceId") String traceId, @Param("tokenId") String tokenId);
    // 查某用户最近 N 条登录记录（内部接口用）：时间倒序，success 以 boolean 返回
    java.util.List<com.lin.authservice.model.LoginRecordView> selectRecentRecords(
            @Param("username") String username, @Param("limit") int limit);

    // 改密：更新哈希并把密码有效期重置为 90 天
    void updatePassword(@Param("username") String username, @Param("passwordHash") String passwordHash);

}
