package com.qualipilot.agent.graph;

import com.qualipilot.common.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 基于 PostgreSQL JSONB 的状态机断点持久化实现
 */
@Component
@RequiredArgsConstructor
public class PostgresCheckpointStore implements CheckpointStore {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void save(String threadId, String workflowType, String currentNode, String status, Object state) {
        String checkpointId = "cp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String stateJson = JsonUtil.toJson(state);
        jdbcTemplate.update("""
                INSERT INTO agent_checkpoint (thread_id, checkpoint_id, workflow_type, current_node, status, state_json)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, threadId, checkpointId, workflowType, currentNode, status, stateJson);
    }

    @Override
    public <S> Optional<CheckpointSnapshot<S>> loadLatest(String threadId, Class<S> stateClass) {
        String sql = """
                SELECT thread_id, checkpoint_id, workflow_type, current_node, status, state_json::text AS state_text
                FROM agent_checkpoint
                WHERE thread_id = ?
                ORDER BY created_at DESC
                LIMIT 1
                """;
        List<CheckpointSnapshot<S>> list = jdbcTemplate.query(sql, (rs, rowNum) -> new CheckpointSnapshot<>(
                rs.getString("thread_id"),
                rs.getString("checkpoint_id"),
                rs.getString("workflow_type"),
                rs.getString("current_node"),
                rs.getString("status"),
                JsonUtil.fromJson(rs.getString("state_text"), stateClass)
        ), threadId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }
}
