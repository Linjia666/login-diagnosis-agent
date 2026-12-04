package com.lin.logindiagnosis.memory.Service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

// 结构化长期记忆的服务：负责 agent_memory 表的写入（带版本流转）和读取
// 核心规则：同一个 key 再次写入时，不修改旧行，而是把旧行标记 SUPERSEDED，再插入新版本行
@Service
@RequiredArgsConstructor
public class AgentMemoryService {

    private final JdbcTemplate jdbcTemplate;

    // 写一条记忆：返回新记忆的 memory_id
// @Transactional：“标记旧行 + 插入新行”必须同生共死，中间失败一起回滚
    @Transactional
    public String save(String userId, String agentId, String type, String key,
                       String value, String description, String sourceType) {
// 先查这个 key 当前生效的那一行（同租户、同用户、同 Agent、同 key）
        List<Map<String, Object>> active = jdbcTemplate.queryForList(
                "SELECT id, version FROM agent_memory " +
                        "WHERE tenant_id = 'default' AND user_id =? AND agent_id =? " +
                        "AND content_key =? AND status = 'ACTIVE'",
                userId, agentId, key);

        int newVersion = 1;
        if (!active.isEmpty()) {
// 有旧版本：标记为 SUPERSEDED（被替代），行保留——这就是不覆盖的写法
            jdbcTemplate.update(
                    "UPDATE agent_memory SET status = 'SUPERSEDED' WHERE id =?",
                    active.get(0).get("id"));
            newVersion = ((Number) active.get(0).get("version")).intValue() + 1;
        }

// 插入新行：状态 ACTIVE，版本号递增
        String memoryId = "mem_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO agent_memory (memory_id, user_id, agent_id, memory_type, " +
                        "content_key, content_value, description, source_type, version) " +
                        "VALUES (?,?,?,?,?,?,?,?,?)",
                memoryId, userId, agentId, type, key, value, description, sourceType, newVersion);
        return memoryId;
    }

    // 读：取某个 key 当前生效的记忆（只认 ACTIVE 且没过期的）
    public List<Map<String, Object>> findActive(String userId, String agentId, String key) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM agent_memory WHERE tenant_id = 'default' AND user_id =? " +
                        "AND agent_id =? AND content_key =? AND status = 'ACTIVE' " +
                        "AND (expires_at IS NULL OR expires_at > NOW())",
                userId, agentId, key);
    }

    // 读：取某个 key 的完整版本历史（审计和回溯用）
    public List<Map<String, Object>> history(String userId, String agentId, String key) {
        return jdbcTemplate.queryForList(
                "SELECT memory_id, content_value, status, version, created_at FROM agent_memory " +
                        "WHERE tenant_id = 'default' AND user_id =? AND agent_id =? AND content_key =? " +
                        "ORDER BY version",
                userId, agentId, key);
    }
    // 读：取某个用户在某个 Agent 下全部生效的记忆（召回时用，一次全捞出来给 Agent 看）
    public List<Map<String, Object>> findAllActive(String userId, String agentId) {
        return jdbcTemplate.queryForList(
                "SELECT content_key, content_value, description FROM agent_memory " +
                        "WHERE tenant_id = 'default' AND user_id = ? AND agent_id = ? AND status = 'ACTIVE' " +
                        "AND (expires_at IS NULL OR expires_at > NOW())",
                userId, agentId);
    }
}