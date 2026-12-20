package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

// 控制台数据访问接口：sys_user / sys_session / audit_log 的 SQL 全部在 resources/mapper/ConsoleMapper.xml
@Mapper
public interface ConsoleMapper {

    // ===== sys_user =====

    int countUsers();

    // 登录校验用：包含 password_hash，仅在服务端使用，绝不回传前端
    Map<String, Object> selectUserByUsername(@Param("username") String username);

    // 管理视图用：不查 password_hash
    Map<String, Object> selectUserViewById(@Param("id") long id);

    // 用户列表：不查 password_hash
    List<Map<String, Object>> selectUsers();

    // 4b 转派候选人：启用状态的 OPERATOR/ADMIN（只查 username/role，不含密码哈希），供 OPERATOR+ 转派弹窗使用
    List<Map<String, Object>> selectAssignableUsers();

    // 当前启用状态的 ADMIN 数量（用于保护最后一个管理员）
    int countEnabledAdmins();

    int insertUser(Map<String, Object> param);

    int updateUserRole(@Param("id") long id, @Param("role") String role);

    int updateUserEnabled(@Param("id") long id, @Param("enabled") boolean enabled);

    int updateUserPassword(@Param("id") long id, @Param("passwordHash") String passwordHash);

    // ===== sys_session =====

    int insertSession(@Param("tokenHash") String tokenHash,
                      @Param("userId") long userId,
                      @Param("expiresAt") LocalDateTime expiresAt);

    // 校验会话：只返回未过期且用户启用的行（含用户当前角色）
    Map<String, Object> selectSessionWithUser(@Param("tokenHash") String tokenHash);

    int deleteSessionByTokenHash(@Param("tokenHash") String tokenHash);

    int deleteSessionsByUserId(@Param("userId") long userId);

    int deleteExpiredSessions();

    // ===== audit_log =====

    int insertAudit(@Param("operator") String operator,
                    @Param("role") String role,
                    @Param("action") String action,
                    @Param("targetType") String targetType,
                    @Param("targetId") String targetId,
                    @Param("detail") String detail,
                    @Param("result") String result);

    long countAudit(@Param("operator") String operator,
                    @Param("action") String action,
                    @Param("from") LocalDateTime from,
                    @Param("to") LocalDateTime to);

    List<Map<String, Object>> selectAudit(@Param("operator") String operator,
                                          @Param("action") String action,
                                          @Param("from") LocalDateTime from,
                                          @Param("to") LocalDateTime to,
                                          @Param("offset") long offset,
                                          @Param("limit") int limit);
}
